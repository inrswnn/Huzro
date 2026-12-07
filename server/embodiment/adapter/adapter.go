// Package adapter is a reference body adapter for the Huzro embodiment API. It reports telemetry, takes goal-level
// commands from /api/embodiment/next, runs them on a Body and reports the result. It keeps its own watchdog: if a
// movement runs and the server cannot be reached for the command's watchdog_ms, the body is stopped locally, without
// waiting for the server. A real robot or avatar implements Body; SimBody is a kinematic stand-in for tests and demos.
package adapter

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"math"
	"net/http"
	"sync"
	"time"
)

// Command mirrors embodiment.Command.
type Command struct {
	ID         int64       `json:"id"`
	WatchdogMs int         `json:"watchdog_ms"`
	Action     string      `json:"action"`
	Target     *[3]float64 `json:"target,omitempty"`
	Speed      float64     `json:"speed,omitempty"`
	Force      float64     `json:"force,omitempty"`
	Text       string      `json:"text,omitempty"`
}

// Body is what a robot, avatar or telepresence base implements.
type Body interface {
	// Step advances the running command by dt and reports whether it has finished.
	Step(c Command, dt time.Duration) (done bool, err error)
	// Halt stops all motion at once (local emergency stop).
	Halt(reason string)
	// Health returns the body's own telemetry.
	Health() (sensorsOK bool, battery float64, fault string)
}

// Client talks to one Huzro account with the body's channel key.
type Client struct {
	Base, Token, Key string
	HTTP             *http.Client
}

func (c Client) do(ctx context.Context, method, path string, body any, out any) (int, error) {
	var rd *bytes.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rd = bytes.NewReader(b)
	} else {
		rd = bytes.NewReader(nil)
	}
	req, err := http.NewRequestWithContext(ctx, method, c.Base+path, rd)
	if err != nil {
		return 0, err
	}
	req.Header.Set("authorization", "Bearer "+c.Token)
	req.Header.Set("X-Huzro-Channel-Key", c.Key)
	hc := c.HTTP
	if hc == nil {
		hc = &http.Client{Timeout: 2 * time.Second}
	}
	resp, err := hc.Do(req)
	if err != nil {
		return 0, err
	}
	defer resp.Body.Close()
	if out != nil && resp.StatusCode == 200 {
		_ = json.NewDecoder(resp.Body).Decode(out)
	}
	return resp.StatusCode, nil
}

// Run loops until ctx ends: telemetry every period, poll for a command, run it with a local watchdog.
// quality is called for the decoder's current signal quality (the input stack's figure, passed through).
func Run(ctx context.Context, c Client, b Body, period time.Duration, quality func() float64, log func(string)) {
	if log == nil {
		log = func(string) {}
	}
	var cur *Command
	lastOK := time.Now()
	t := time.NewTicker(period)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			b.Halt("adapter stopped")
			return
		case <-t.C:
		}
		ok, batt, fault := b.Health()
		code, err := c.do(ctx, "POST", "/api/embodiment/telemetry",
			map[string]any{"signal_quality": quality(), "sensors_ok": ok, "battery": batt, "fault": fault}, nil)
		if err == nil && code == 200 {
			lastOK = time.Now()
		}
		if cur != nil {
			// local watchdog: no contact with the server for longer than the command allows
			if cur.WatchdogMs > 0 && time.Since(lastOK) > time.Duration(cur.WatchdogMs)*time.Millisecond {
				b.Halt("local watchdog: server unreachable")
				log(fmt.Sprintf("halted command %d: server unreachable", cur.ID))
				cur = nil
				continue
			}
			done, err := b.Step(*cur, period)
			if err != nil || done {
				res := map[string]any{"ok": err == nil}
				if err != nil {
					res["detail"] = err.Error()
					b.Halt(err.Error())
				}
				c.do(ctx, "POST", fmt.Sprintf("/api/embodiment/done/%d", cur.ID), res, nil)
				log(fmt.Sprintf("command %d %s finished ok=%v", cur.ID, cur.Action, err == nil))
				cur = nil
			}
			continue
		}
		var cmd Command
		if code, err := c.do(ctx, "GET", "/api/embodiment/next", nil, &cmd); err == nil && code == 200 {
			cur = &cmd
			log(fmt.Sprintf("command %d %s", cmd.ID, cmd.Action))
		}
	}
}

// SimBody is a kinematic stand-in: an end effector that moves toward targets at the commanded speed, never faster
// than MaxSpeed, inside a box; speech and non-moving actions finish at once.
type SimBody struct {
	mu       sync.Mutex
	Pos      [3]float64
	MaxSpeed float64
	Battery  float64
	Fault    string
	Log      []string
	Halts    int
}

func (s *SimBody) Step(c Command, dt time.Duration) (bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if c.Target == nil {
		s.Log = append(s.Log, c.Action)
		return true, nil
	}
	v := c.Speed
	if s.MaxSpeed > 0 && v > s.MaxSpeed {
		v = s.MaxSpeed
	}
	d := 0.0
	for i := range 3 {
		d += (c.Target[i] - s.Pos[i]) * (c.Target[i] - s.Pos[i])
	}
	d = math.Sqrt(d)
	step := v * dt.Seconds()
	if d <= step || d < 1e-6 {
		s.Pos = *c.Target
		s.Log = append(s.Log, c.Action)
		return true, nil
	}
	for i := range 3 {
		s.Pos[i] += (c.Target[i] - s.Pos[i]) * step / d
	}
	return false, nil
}

func (s *SimBody) Halt(reason string) { s.mu.Lock(); s.Halts++; s.mu.Unlock() }

func (s *SimBody) Health() (bool, float64, string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.Battery == 0 {
		s.Battery = 0.9
	}
	return s.Fault == "", s.Battery, s.Fault
}

// Done returns the actions the body completed.
func (s *SimBody) Done() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]string(nil), s.Log...)
}
