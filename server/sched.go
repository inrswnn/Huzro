package main

import (
	"fmt"
	"log"
	"strconv"
	"strings"
	"time"
)

// isDue reports whether a schedule should run at time t (already in the right time zone).
// Kinds: daily (HH:MM, optional weekdays 1=Mon..7=Sun), once (run_at epoch), interval (every N minutes).
func isDue(s Row, t time.Time) bool {
	if en, _ := num(s["enabled"]); en == 0 {
		return false
	}
	ts := float64(t.UnixNano()) / 1e9
	lastRun, _ := num(s["last_run"])
	switch str(s["kind"]) {
	case "once":
		at, _ := num(s["run_at"])
		return at > 0 && at <= ts && lastRun == 0
	case "interval":
		mins, _ := num(s["interval_min"])
		return mins > 0 && ts-lastRun >= mins*60
	case "daily":
		var h, m int
		if _, err := fmt.Sscanf(str(s["time"]), "%d:%d", &h, &m); err != nil {
			return false
		}
		if days := strings.TrimSpace(str(s["days"])); days != "" {
			wd := int(t.Weekday())
			if wd == 0 {
				wd = 7
			}
			hit := false
			for _, d := range strings.Split(days, ",") {
				if n, err := strconv.Atoi(strings.TrimSpace(d)); err == nil && n == wd {
					hit = true
				}
			}
			if !hit {
				return false
			}
		}
		if str(s["last_day"]) == t.Format("2006-01-02") {
			return false
		}
		cur, want := t.Hour()*60+t.Minute(), h*60+m
		return cur >= want && cur-want < 30
	}
	return false
}

// runScheduler checks schedules every 20 seconds and turns due ones into tasks.
func runScheduler(db *Store, hub *Hub, cfg Config, loc *time.Location, stop <-chan struct{}) {
	tick := time.NewTicker(20 * time.Second)
	defer tick.Stop()
	for {
		func() {
			defer func() {
				if r := recover(); r != nil {
					log.Printf("scheduler: %v", r)
				}
			}()
			rows, err := db.Query(`SELECT * FROM schedules WHERE enabled=1`)
			if err != nil {
				return
			}
			t := time.Now().In(loc)
			for _, s := range rows {
				if !isDue(s, t) {
					continue
				}
				id, _ := num(s["id"])
				_, _ = db.Exec(`UPDATE schedules SET last_run=?, last_day=? WHERE id=?`, now(), t.Format("2006-01-02"), int64(id))
				acctF, _ := num(s["account_id"])
				acct := int64(acctF)
				if acct == 0 {
					acct = ownerID
				}
				dev := str(s["device"]) // plain phone name, scoped to the schedule's account
				if dev == "" && acct == ownerID {
					dev = cfg.DefaultDevice
				}
				hub.CreateTask(acct, str(s["goal"]), dev, fmt.Sprintf("schedule#%d", int64(id)))
			}
		}()
		select {
		case <-stop:
			return
		case <-tick.C:
		}
	}
}
