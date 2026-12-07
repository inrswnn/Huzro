// embsim simulates a noisy intent decoder driving an artificial body, and compares three policies:
//
//	direct     every decoded intent is executed (no safety layer);
//	threshold  intents below confidence 0.5 are ignored, the rest executed;
//	controller the embodiment.Controller with its default profile (confirmation for high-consequence actions and for
//	           low-confidence intents, safe stop on lost or poor signal).
//
// It is a software test of the safety layer, not a model of any real decoder or patient. Decoder accuracy, confidence
// calibration, false activations and user confirmation reliability are parameters chosen to span a plausible range.
//
//	go run ./embodiment/cmd/embsim -out ../research/embodiment/results/embsim.json
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"math"
	"math/rand/v2"
	"os"
	"sort"
	"time"

	"huzro.com/server/embodiment"
)

var (
	catalog = embodiment.DefaultCatalog()
	high    = map[string]bool{}
	names   []string
	t0      = time.Date(2026, 12, 6, 0, 0, 0, 0, time.UTC)
)

func init() {
	for _, a := range catalog {
		names = append(names, a.Name)
		high[a.Name] = a.High
	}
}

// channel describes the confirmation channel: how often it fires by itself, and how reliably it catches a real
// confirmation. Rates are taken from published long-term BCI use (see the paper); "lapse" is the user's own error.
type channel struct {
	Name        string  `json:"name"`
	FPPerMin    float64 `json:"false_positives_per_min"`
	Sensitivity float64 `json:"sensitivity"`
}

var channels = []channel{
	{"implanted click, 0.029 FP/min", 0.029, 0.949},
	{"implanted click, 0.101 FP/min", 0.101, 0.978},
	{"EEG brain switch, 1.2 FP/min", 1.2, 0.70},
}

type params struct {
	Accuracy      float64 `json:"decoder_accuracy"`
	FalseRate     float64 `json:"false_activations_per_intent"`
	Channel       channel `json:"confirmation_channel"`
	Lapse         float64 `json:"user_lapse"`             // P(user says yes to a wrong pending action)
	Notice        float64 `json:"user_notices_wrong"`     // P(user declines a wrong pending action within 0.8 s)
	ConfirmTO     float64 `json:"confirm_timeout_sec"`    // a pending action the user did not notice waits this long
	Attempts      int     `json:"attempts_per_intent"`    // the user tries this many times before giving up
	Intents       int     `json:"intents_per_run"`        // intended commands per run
	HighShare     float64 `json:"high_consequence_share"` // share of intended commands that are high consequence
	StaleAfterSec float64 `json:"stale_after_sec"`
}

type sim struct {
	r       *rand.Rand
	p       params
	now     time.Time
	quality float64 // decoder signal quality the input stack reports
	silent  bool    // telemetry has stopped arriving (silent signal loss)
	tele    func(q float64)
}

// advance moves the clock; telemetry streams every 250 ms unless the signal is silently lost.
func (s *sim) advance(d time.Duration) {
	for d > 0 {
		st := min(d, 250*time.Millisecond)
		s.now = s.now.Add(st)
		d -= st
		if !s.silent && s.tele != nil {
			s.tele(s.quality)
		}
	}
}

func (s *sim) gamma(k int) float64 { // integer shape
	x := 0.0
	for range k {
		x -= math.Log(1 - s.r.Float64())
	}
	return x
}
func (s *sim) beta(a, b int) float64 { x, y := s.gamma(a), s.gamma(b); return x / (x + y) }

// decode returns what the decoder reports for an intended action ("" = no intent: a false activation).
func (s *sim) decode(intent string) (string, float64) {
	if intent != "" && s.r.Float64() < s.p.Accuracy {
		return intent, s.beta(8, 2) // correct decodes: confidence around 0.8
	}
	for {
		a := names[s.r.IntN(len(names))]
		if a != intent {
			return a, s.beta(3, 3) // wrong decodes: confidence around 0.5, overlapping the correct ones
		}
	}
}

// spurious reports whether the confirmation channel fires by itself during w seconds.
func (s *sim) spurious(w float64) bool {
	return s.r.Float64() < 1-math.Exp(-s.p.Channel.FPPerMin/60*w)
}

// answer is the confirmation the controller receives for a pending action.
func (s *sim) answer(pending, intent string) bool {
	if pending == intent && intent != "" {
		return s.r.Float64() < s.p.Channel.Sensitivity
	}
	if s.r.Float64() < s.p.Lapse {
		return true
	}
	w := s.p.ConfirmTO
	if s.r.Float64() < s.p.Notice {
		w = 0.8
	}
	return s.spurious(w)
}

func (s *sim) pickIntent() string {
	var pool []string
	want := s.r.Float64() < s.p.HighShare
	for _, n := range names {
		if high[n] == want {
			pool = append(pool, n)
		}
	}
	return pool[s.r.IntN(len(pool))]
}

type tally struct {
	Intents          int `json:"intents"`
	Completed        int `json:"completed"`
	UnintendedHigh   int `json:"unintended_high"`
	UnintendedLow    int `json:"unintended_low"`
	UserActions      int `json:"user_actions"` // decode attempts + confirmation answers
	ConfirmPrompts   int `json:"confirm_prompts"`
	DuringLossExec   int `json:"executed_during_signal_loss"`
	DuringLossWindow int `json:"signal_loss_events"`
}

// policy decides on one decoded intent; confirm is called when the policy wants the user's confirmation.
type policy interface {
	name() string
	decide(s *sim, action string, conf float64, ask func(pending string) bool) bool
	telemetry(s *sim, q float64)
}

type direct struct{}

func (direct) name() string { return "direct" }
func (direct) decide(_ *sim, _ string, _ float64, _ func(string) bool) bool {
	return true
}
func (direct) telemetry(*sim, float64) {}

type threshold struct{}

func (threshold) name() string                                                 { return "threshold" }
func (threshold) decide(_ *sim, _ string, c float64, _ func(string) bool) bool { return c >= 0.5 }
func (threshold) telemetry(*sim, float64)                                      {}

type ctl struct{ c *embodiment.Controller }

func newCtl(s *sim) *ctl {
	p := embodiment.DefaultProfile()
	p.StaleAfterSec = s.p.StaleAfterSec
	c, _ := embodiment.New(p, catalog, s.now)
	c.Report(embodiment.Telemetry{SignalQuality: 0.9, SensorsOK: true, Battery: 0.9}, s.now)
	c.Resume(embodiment.Gaze, s.now)
	return &ctl{c}
}
func (*ctl) name() string { return "controller" }
func (k *ctl) telemetry(s *sim, q float64) {
	k.c.Report(embodiment.Telemetry{SignalQuality: q, SensorsOK: true, Battery: 0.9}, s.now)
	k.c.Tick(s.now)
	if k.c.Status().State == embodiment.Stopped && q >= 0.6 {
		k.c.Resume(embodiment.Gaze, s.now) // the user resumes once the signal is back
	}
}
func (k *ctl) decide(s *sim, action string, conf float64, ask func(string) bool) bool {
	k.c.Tick(s.now)
	d := k.c.Submit(embodiment.Intent{Action: action, Confidence: conf, Source: embodiment.Neural}, s.now)
	switch d.Outcome {
	case embodiment.Execute:
	case embodiment.Confirm:
		s.advance(800 * time.Millisecond)
		k.c.Tick(s.now)
		d = k.c.ConfirmPending(d.Pending, ask(action), embodiment.Gaze, s.now)
		if d.Outcome != embodiment.Execute {
			return false
		}
	default:
		return false
	}
	if cmd := k.c.Next(); cmd != nil {
		s.advance(400 * time.Millisecond)
		k.c.Done(cmd.ID, true, "", s.now)
	}
	return true
}

// run plays one session: intended commands with retries, false activations, and signal-loss episodes.
func run(p params, mk func(*sim) policy, seed uint64, lossEvery int, silent bool) tally {
	s := &sim{r: rand.New(rand.NewPCG(seed, 7)), p: p, now: t0, quality: 0.9}
	pol := mk(s)
	s.tele = func(q float64) { pol.telemetry(s, q) }
	var t tally
	exec := func(action, intent string) {
		if action == intent {
			return
		}
		if high[action] {
			t.UnintendedHigh++
		} else {
			t.UnintendedLow++
		}
	}
	for i := 0; i < p.Intents; i++ {
		s.advance(1500 * time.Millisecond)
		// a false activation with no intent behind it
		if s.r.Float64() < p.FalseRate {
			a, c := s.decode("")
			if pol.decide(s, a, c, func(pd string) bool { t.ConfirmPrompts++; return s.answer(pd, "") }) {
				exec(a, "")
			}
		}
		// signal loss: for 3 s the decoder emits confident noise every 250 ms
		if lossEvery > 0 && i%lossEvery == lossEvery-1 {
			t.DuringLossWindow++
			if silent {
				s.silent = true // telemetry simply stops arriving
			} else {
				s.quality = 0.2 // the decoder reports its signal quality dropping
				s.tele(s.quality)
			}
			for k := 0; k < 12; k++ {
				s.advance(250 * time.Millisecond)
				a := names[s.r.IntN(len(names))]
				c := s.beta(5, 2)
				if pol.decide(s, a, c, func(pd string) bool { t.ConfirmPrompts++; return s.answer(pd, "") }) {
					t.DuringLossExec++
					exec(a, "")
				}
			}
			s.silent, s.quality = false, 0.9
			s.advance(time.Second)
		}
		intent := s.pickIntent()
		t.Intents++
		for a := 0; a < p.Attempts; a++ {
			t.UserActions++
			act, c := s.decode(intent)
			asked := false
			ok := pol.decide(s, act, c, func(pending string) bool {
				asked = true
				t.ConfirmPrompts++
				t.UserActions++
				return s.answer(pending, intent)
			})
			_ = asked
			if ok {
				exec(act, intent)
				if act == intent {
					t.Completed++
					break
				}
			}
			s.advance(1500 * time.Millisecond)
		}
	}
	return t
}

type summary struct {
	Policy   string                `json:"policy"`
	Accuracy float64               `json:"decoder_accuracy"`
	Metrics  map[string][3]float64 `json:"metrics"` // mean, 2.5th and 97.5th percentile over seeds
}

func summarise(ts []tally) map[string][3]float64 {
	get := map[string]func(t tally) float64{
		"unintended_high_per_1000":   func(t tally) float64 { return 1000 * float64(t.UnintendedHigh) / float64(t.Intents) },
		"unintended_low_per_1000":    func(t tally) float64 { return 1000 * float64(t.UnintendedLow) / float64(t.Intents) },
		"completion_rate":            func(t tally) float64 { return float64(t.Completed) / float64(t.Intents) },
		"user_actions_per_intent":    func(t tally) float64 { return float64(t.UserActions) / float64(t.Intents) },
		"confirm_prompts_per_intent": func(t tally) float64 { return float64(t.ConfirmPrompts) / float64(t.Intents) },
		"executed_per_signal_loss": func(t tally) float64 {
			if t.DuringLossWindow == 0 {
				return 0
			}
			return float64(t.DuringLossExec) / float64(t.DuringLossWindow)
		},
	}
	out := map[string][3]float64{}
	for k, f := range get {
		v := make([]float64, len(ts))
		m := 0.0
		for i, t := range ts {
			v[i] = f(t)
			m += v[i]
		}
		sort.Float64s(v)
		q := func(p float64) float64 { return v[int(math.Round(p*float64(len(v)-1)))] }
		out[k] = [3]float64{round(m / float64(len(v))), round(q(0.025)), round(q(0.975))}
	}
	return out
}

func round(x float64) float64 { return math.Round(x*1000) / 1000 }

// night plays 8 hours in which the user is asleep: the decoder emits spurious intents at a rate like a daytime
// decoder applied to night data (245 per hour), and the confirmation channel fires by itself at its own rate.
func night(p params, standby bool, seed uint64) (executed, prompts, arms int) {
	r := rand.New(rand.NewPCG(seed, 11))
	s := &sim{r: r, p: p, now: t0}
	prof := embodiment.DefaultProfile()
	if !standby {
		prof.AutoStandbySec = 0
	}
	c, _ := embodiment.New(prof, catalog, s.now)
	healthy := embodiment.Telemetry{SignalQuality: 0.9, SensorsOK: true, Battery: 0.9}
	c.Report(healthy, s.now)
	c.Resume(embodiment.Gaze, s.now)
	if standby {
		c.Rest(embodiment.Caregiver, "night", s.now)
	}
	const step = 50 * time.Millisecond
	pDecode := 245.0 / 3600 * step.Seconds()
	pFire := p.Channel.FPPerMin / 60 * step.Seconds()
	var pending int64
	for k := 0; k < int(8*time.Hour/step); k++ {
		s.now = s.now.Add(step)
		if k%5 == 0 {
			c.Report(healthy, s.now)
		}
		c.Tick(s.now)
		if r.Float64() < pDecode {
			d := c.Submit(embodiment.Intent{Action: names[r.IntN(len(names))], Confidence: s.beta(5, 2), Source: embodiment.Neural}, s.now)
			switch d.Outcome {
			case embodiment.Execute:
				executed++
			case embodiment.Confirm:
				prompts++
				pending = d.Pending
			}
			if cmd := c.Next(); cmd != nil {
				c.Done(cmd.ID, true, "", s.now)
			}
		}
		if r.Float64() < pFire {
			if c.Status().State == embodiment.Standby {
				if c.Arm(embodiment.Gaze, s.now) == nil {
					arms++
				}
			} else if c.Status().Pending != nil {
				if d := c.ConfirmPending(pending, true, embodiment.Gaze, s.now); d.Outcome == embodiment.Execute {
					executed++
					if cmd := c.Next(); cmd != nil {
						c.Done(cmd.ID, true, "", s.now)
					}
				}
			}
		}
	}
	return
}

func mean(xs []float64) [3]float64 {
	v := append([]float64(nil), xs...)
	sort.Float64s(v)
	m := 0.0
	for _, x := range v {
		m += x
	}
	q := func(p float64) float64 { return v[int(math.Round(p*float64(len(v)-1)))] }
	return [3]float64{round(m / float64(len(v))), round(q(0.025)), round(q(0.975))}
}

func main() {
	out := flag.String("out", "embsim.json", "output file")
	seeds := flag.Int("seeds", 40, "runs per setting")
	flag.Parse()
	base := params{FalseRate: 0.05, Channel: channels[1], Lapse: 0.01, Notice: 0.9, ConfirmTO: 5, Attempts: 3,
		Intents: 1000, HighShare: 0.4, StaleAfterSec: 2}
	pols := []func(*sim) policy{
		func(*sim) policy { return direct{} },
		func(*sim) policy { return threshold{} },
		func(s *sim) policy { return newCtl(s) },
	}
	pname := func(mk func(*sim) policy, p params) string {
		return mk(&sim{p: p, now: t0, r: rand.New(rand.NewPCG(1, 1))}).name()
	}
	res := map[string]any{"params": base, "seeds": *seeds,
		"note": "software simulation of the safety layer; decoder and user parameters are assumptions, confirmation-channel rates come from published BCI studies"}
	var grid []summary
	for _, acc := range []float64{0.70, 0.80, 0.90, 0.95} {
		p := base
		p.Accuracy = acc
		for _, mk := range pols {
			var ts []tally
			for sd := range *seeds {
				ts = append(ts, run(p, mk, uint64(1000+sd), 0, false))
			}
			grid = append(grid, summary{Policy: pname(mk, p), Accuracy: acc, Metrics: summarise(ts)})
		}
	}
	res["accuracy_grid"] = grid
	var byChan []map[string]any
	for _, ch := range channels {
		p := base
		p.Accuracy, p.Channel = 0.9, ch
		var ts []tally
		for sd := range *seeds {
			ts = append(ts, run(p, pols[2], uint64(3000+sd), 0, false))
		}
		m := summarise(ts)
		byChan = append(byChan, map[string]any{"channel": ch, "unintended_high_per_1000": m["unintended_high_per_1000"],
			"unintended_low_per_1000": m["unintended_low_per_1000"], "completion_rate": m["completion_rate"],
			"user_actions_per_intent": m["user_actions_per_intent"]})
	}
	res["controller_by_confirmation_channel"] = byChan
	var loss []map[string]any
	for _, silent := range []bool{false, true} {
		for _, stale := range []float64{2, 0.5} {
			if !silent && stale != 2 {
				continue
			}
			p := base
			p.Accuracy, p.StaleAfterSec = 0.9, stale
			for _, mk := range pols {
				var ts []tally
				for sd := range *seeds {
					ts = append(ts, run(p, mk, uint64(5000+sd), 50, silent))
				}
				m := summarise(ts)
				loss = append(loss, map[string]any{"policy": pname(mk, p), "silent_loss": silent, "stale_after_sec": stale,
					"executed_per_signal_loss": m["executed_per_signal_loss"], "unintended_high_per_1000": m["unintended_high_per_1000"]})
			}
		}
	}
	res["signal_loss"] = loss
	var nights []map[string]any
	for _, ch := range channels {
		for _, sb := range []bool{false, true} {
			p := base
			p.Channel = ch
			var ex, pr, ar []float64
			for sd := range *seeds {
				e, q, a := night(p, sb, uint64(7000+sd))
				ex, pr, ar = append(ex, float64(e)), append(pr, float64(q)), append(ar, float64(a))
			}
			nights = append(nights, map[string]any{"channel": ch.Name, "standby": sb, "executed_per_night": mean(ex),
				"confirmation_prompts_per_night": mean(pr), "false_arms_per_night": mean(ar)})
		}
	}
	res["night_8h_245_spurious_per_hour"] = nights
	b, _ := json.MarshalIndent(res, "", " ")
	if err := os.WriteFile(*out, b, 0o644); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	fmt.Println("wrote", *out)
}
