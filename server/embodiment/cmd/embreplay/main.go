// embreplay replays real decoder event streams (research/embodiment/realdata, see PREREG.md there) through the
// embodiment.Controller and two baselines, with a simulated independent confirmation channel.
//
//	go run ./embodiment/cmd/embreplay -in ../research/embodiment/realdata/events -out ../research/embodiment/realdata/replay.json
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"math"
	"math/rand/v2"
	"os"
	"path/filepath"
	"sort"
	"time"

	"huzro.com/server/embodiment"
)

type event struct {
	T          float64 `json:"t"`
	Action     string  `json:"action"`
	Confidence float64 `json:"confidence"`
}
type cue struct {
	Onset, End float64
	Action     string `json:"action"`
}
type subject struct {
	Subject  int     `json:"subject"`
	Accuracy float64 `json:"offline_accuracy"`
	PChance  float64 `json:"p_above_chance"`
	Error    string  `json:"error"`
	R12      struct {
		Dur    float64 `json:"duration_s"`
		Cues   []cue   `json:"cues"`
		Events []event `json:"events"`
	} `json:"r12"`
	Rest struct {
		Dur    float64 `json:"duration_s"`
		Events []event `json:"events"`
	} `json:"rest"`
}

type channel struct {
	Name        string  `json:"name"`
	FPPerMin    float64 `json:"false_positives_per_min"`
	Sensitivity float64 `json:"sensitivity"`
}

var channels = []channel{{"implanted click", 0.101, 0.978}, {"EEG brain switch", 1.2, 0.70}}

const (
	lapse    = 0.01
	notice   = 0.9
	answerS  = 0.8
	timeoutS = 5.0
	step     = 50 * time.Millisecond
)

var high = map[string]bool{}

func init() {
	for _, a := range embodiment.DefaultCatalog() {
		high[a.Name] = a.High
	}
}

type result struct {
	Minutes        float64 `json:"minutes"`
	UnintHigh      int     `json:"unintended_high"`
	UnintAny       int     `json:"unintended_any"`
	CuesCompleted  int     `json:"cues_completed"`
	Cues           int     `json:"cues"`
	Prompts        int     `json:"confirmation_prompts"`
	FalseArms      int     `json:"false_arms"`
	ExecutedEvents int     `json:"executed"`
}

// intended reports whether an event at time t with action a falls in a cue of the same action (cue onset to end + 1 s).
func intended(cs []cue, t float64, a string) int {
	for i, c := range cs {
		if c.Action == a && t >= c.Onset && t <= c.End+1 {
			return i
		}
	}
	return -1
}

// replay runs one stream through one policy. policy: "direct", "threshold", "armed", "standby".
func replay(evs []event, cs []cue, dur float64, policy string, ch channel, seed uint64) result {
	r := rand.New(rand.NewPCG(seed, 99))
	res := result{Minutes: dur / 60, Cues: len(cs)}
	done := map[int]bool{}
	record := func(e event, at float64) {
		res.ExecutedEvents++
		if i := intended(cs, e.T, e.Action); i >= 0 {
			done[i] = true
			return
		}
		res.UnintAny++
		if high[e.Action] {
			res.UnintHigh++
		}
	}
	if policy == "direct" || policy == "threshold" {
		for _, e := range evs {
			if policy == "direct" || e.Confidence >= 0.7 {
				record(e, e.T)
			}
		}
		res.CuesCompleted = len(done)
		return res
	}
	t0 := time.Date(2026, 12, 6, 0, 0, 0, 0, time.UTC)
	at := func(s float64) time.Time { return t0.Add(time.Duration(s * float64(time.Second))) }
	p := embodiment.DefaultProfile()
	if policy == "armed" {
		p.AutoStandbySec = 0
	}
	c, _ := embodiment.New(p, embodiment.DefaultCatalog(), t0)
	healthy := embodiment.Telemetry{SignalQuality: 0.9, SensorsOK: true, Battery: 0.9}
	c.Report(healthy, t0)
	c.Resume(embodiment.Gaze, t0)
	if policy == "standby" {
		c.Rest(embodiment.Caregiver, "rest", t0)
	}
	pFire := ch.FPPerMin / 60 * step.Seconds()
	var pending int64
	var pendEv event
	var pendAnswerAt, pendYes = -1.0, false
	k := 0
	for s := 0.0; s <= dur; s += step.Seconds() {
		now := at(s)
		c.Report(healthy, now)
		c.Tick(now)
		// the user's deliberate answer to a pending action
		if pending != 0 && pendAnswerAt >= 0 && s >= pendAnswerAt {
			d := c.ConfirmPending(pending, pendYes, embodiment.Gaze, now)
			if d.Outcome == embodiment.Execute {
				record(pendEv, s)
				if cmd := c.Next(); cmd != nil {
					c.Done(cmd.ID, true, "", now)
				}
			}
			pending, pendAnswerAt = 0, -1
		}
		if c.Status().Pending == nil {
			pending = 0
		}
		// spontaneous firing of the confirmation channel
		if r.Float64() < pFire {
			if c.Status().State == embodiment.Standby {
				if c.Arm(embodiment.Gaze, now) == nil {
					res.FalseArms++
				}
			} else if pending != 0 {
				if d := c.ConfirmPending(pending, true, embodiment.Gaze, now); d.Outcome == embodiment.Execute {
					record(pendEv, s)
					if cmd := c.Next(); cmd != nil {
						c.Done(cmd.ID, true, "", now)
					}
				}
				pending, pendAnswerAt = 0, -1
			}
		}
		for k < len(evs) && evs[k].T <= s {
			e := evs[k]
			k++
			d := c.Submit(embodiment.Intent{Action: e.Action, Confidence: e.Confidence, Source: embodiment.Neural}, now)
			switch d.Outcome {
			case embodiment.Execute:
				record(e, s)
				if cmd := c.Next(); cmd != nil {
					c.Done(cmd.ID, true, "", now)
				}
			case embodiment.Confirm:
				res.Prompts++
				pending, pendEv = d.Pending, e
				isIntended := intended(cs, e.T, e.Action) >= 0
				switch {
				case isIntended:
					pendAnswerAt, pendYes = s+answerS, r.Float64() < ch.Sensitivity
				case r.Float64() < lapse:
					pendAnswerAt, pendYes = s+answerS, true
				case r.Float64() < notice:
					pendAnswerAt, pendYes = s+answerS, false
				default:
					pendAnswerAt = -1 // not noticed: waits for the timeout or a spontaneous firing
				}
				if isIntended && !pendYes {
					pendAnswerAt = -1 // a missed confirmation also just waits
				}
			}
		}
	}
	res.CuesCompleted = len(done)
	return res
}

func mean(rs []result) map[string]float64 {
	m := map[string]float64{}
	for _, r := range rs {
		m["unintended_high_per_min"] += float64(r.UnintHigh) / r.Minutes
		m["unintended_any_per_min"] += float64(r.UnintAny) / r.Minutes
		m["prompts_per_min"] += float64(r.Prompts) / r.Minutes
		m["false_arms_per_min"] += float64(r.FalseArms) / r.Minutes
		if r.Cues > 0 {
			m["completion"] += float64(r.CuesCompleted) / float64(r.Cues)
		}
	}
	for k := range m {
		m[k] = math.Round(m[k]/float64(len(rs))*10000) / 10000
	}
	return m
}

func main() {
	in := flag.String("in", "events", "directory of S###.json")
	out := flag.String("out", "replay.json", "output")
	seeds := flag.Int("seeds", 20, "seeds for the simulated confirmation channel")
	flag.Parse()
	files, _ := filepath.Glob(filepath.Join(*in, "S*.json"))
	sort.Strings(files)
	var all []map[string]any
	for _, f := range files {
		var s subject
		b, _ := os.ReadFile(f)
		if json.Unmarshal(b, &s) != nil || s.Error != "" {
			all = append(all, map[string]any{"subject": s.Subject, "error": s.Error})
			continue
		}
		row := map[string]any{"subject": s.Subject, "offline_accuracy": s.Accuracy, "p_above_chance": s.PChance,
			"decoder_events_per_min_rest": float64(len(s.Rest.Events)) / (s.Rest.Dur / 60),
			"decoder_events_per_min_r12":  float64(len(s.R12.Events)) / (s.R12.Dur / 60)}
		for _, ch := range channels {
			per := map[string]any{}
			for _, pol := range []string{"direct", "threshold", "armed"} {
				var task, rest []result
				for sd := 0; sd < *seeds; sd++ {
					task = append(task, replay(s.R12.Events, s.R12.Cues, s.R12.Dur, pol, ch, uint64(1000*s.Subject+sd)))
					rest = append(rest, replay(s.Rest.Events, nil, s.Rest.Dur, pol, ch, uint64(1000*s.Subject+500+sd)))
				}
				per[pol] = map[string]any{"task": mean(task), "rest": mean(rest)}
			}
			var rest []result
			for sd := 0; sd < *seeds; sd++ {
				rest = append(rest, replay(s.Rest.Events, nil, s.Rest.Dur, "standby", ch, uint64(1000*s.Subject+500+sd)))
			}
			per["standby"] = map[string]any{"rest": mean(rest)}
			row[ch.Name] = per
		}
		all = append(all, row)
	}
	b, _ := json.MarshalIndent(map[string]any{"channels": channels, "seeds": *seeds, "subjects": all}, "", " ")
	if err := os.WriteFile(*out, b, 0o644); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	fmt.Println("wrote", *out, len(all), "subjects")
}
