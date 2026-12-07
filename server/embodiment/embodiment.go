// Package embodiment is the safety and intent layer between a person's input channels (neural decoder, gaze,
// switch, voice, residual EMG) and an artificial body (avatar, robotic arm, telepresence base, humanoid).
//
// It implements the requirements of the Artificial Embodiment paper (Appendix A):
//   - the user can initiate, confirm, cancel and stop through at least one reliable channel;
//   - high-consequence actions always need an explicit confirmation from a user channel, however confident the
//     decoder is (a predicted intention is never taken as permission);
//   - loss of signal, stale telemetry, sensor failure or a fault triggers a safe stop; low battery gives a reduced mode
//     (no high-consequence movement; communication and calling for help still work);
//   - speed and force are capped and targets outside the workspace are refused, deterministically;
//   - a caregiver can always stop the body but cannot confirm for the user, resume it, or (unless the user allows it)
//     start actions;
//   - every decision is written to a hash-chained audit log with time, source channel and confidence;
//   - a standby (sleep) mode ignores decoded intents until the user arms the body with a deliberate pattern (by
//     default two confirmations within 2 s) on an independent channel; the body drops back to standby if it is not
//     used soon after arming, and after a period without use (unintended activations at rest or at night are the most
//     frequent BCI error in published long-term use);
//   - a motion watchdog stops the body when input telemetry pauses for longer than a fraction of a second while a
//     movement runs; the body must also keep its own hardware emergency stop and watchdog, independent of this layer.
//
// The package does no motor control. Low-level control loops stay in the body's own controller; this layer only
// decides which high-level commands may be sent to it. It has no dependencies and no clock of its own, so it can be
// tested and simulated exactly.
package embodiment

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"slices"
	"sync"
	"time"
)

// Channel is where an input came from.
type Channel string

const (
	Neural    Channel = "neural"
	Gaze      Channel = "gaze"
	Switch    Channel = "switch"
	Voice     Channel = "voice"
	EMG       Channel = "emg"
	Caregiver Channel = "caregiver"
	Estop     Channel = "estop" // a physical emergency-stop button on the body, reported by the body adapter
	System    Channel = "system"
)

// UserChannel reports whether a channel is the person's own (not a caregiver or the system).
func UserChannel(c Channel) bool {
	switch c {
	case Neural, Gaze, Switch, Voice, EMG:
		return true
	}
	return false
}

// Action is one entry of the body's command catalogue.
type Action struct {
	Name     string  `json:"name"`
	High     bool    `json:"high"`      // high consequence: always needs confirmation
	Moves    bool    `json:"moves"`     // physically moves the body or an object (limits apply)
	MaxSpeed float64 `json:"max_speed"` // m/s, 0 = no motion
	MaxForce float64 `json:"max_force"` // N, 0 = no contact force
}

// DefaultCatalog is a small catalogue for a modular body: communication, gaze, base movement and one arm.
func DefaultCatalog() []Action {
	return []Action{
		{Name: "speak", High: false},
		{Name: "look", High: false, Moves: true, MaxSpeed: 0.5},
		{Name: "point", High: false, Moves: true, MaxSpeed: 0.3},
		{Name: "move_base", High: false, Moves: true, MaxSpeed: 0.5},
		{Name: "grasp", High: true, Moves: true, MaxSpeed: 0.25, MaxForce: 20},
		{Name: "release", High: true, Moves: true, MaxSpeed: 0.25},
		{Name: "hand_over", High: true, Moves: true, MaxSpeed: 0.2, MaxForce: 10},
		{Name: "open_door", High: true, Moves: true, MaxSpeed: 0.3, MaxForce: 40},
		{Name: "call_for_help", High: true},
	}
}

// Box is an axis-aligned workspace in metres, relative to the body.
type Box struct{ Min, Max [3]float64 }

func (b Box) Contains(p [3]float64) bool {
	for i := range 3 {
		if p[i] < b.Min[i] || p[i] > b.Max[i] {
			return false
		}
	}
	return true
}

// Profile holds one person's settings. It is the part Huzro keeps across sessions and compatible bodies.
type Profile struct {
	Channels             []Channel `json:"channels"`            // enabled input modes
	ConfirmChannels      []Channel `json:"confirm_channels"`    // user channels accepted for confirmation
	MinConfidence        float64   `json:"min_confidence"`      // below: ignored, ask the user to repeat
	ConfirmBelow         float64   `json:"confirm_below"`       // low-consequence intents below this are confirmed too
	ConfirmTimeoutSec    float64   `json:"confirm_timeout_sec"` // pending confirmations expire
	CaregiverMayInitiate bool      `json:"caregiver_may_initiate"`
	MaxSpeed             float64   `json:"max_speed"` // m/s cap over every action
	MaxForce             float64   `json:"max_force"` // N cap over every action
	Workspace            Box       `json:"workspace"`
	MinSignalQuality     float64   `json:"min_signal_quality"`  // 0..1; below: safe stop
	StaleAfterSec        float64   `json:"stale_after_sec"`     // telemetry older than this: safe stop
	ReducedBattery       float64   `json:"reduced_battery"`     // 0..1; below: reduced mode (no high-consequence actions)
	MotionWatchdogSec    float64   `json:"motion_watchdog_sec"` // telemetry gap that stops a running movement
	AutoStandbySec       float64   `json:"auto_standby_sec"`    // idle time before standby; 0 = never
	ArmConfirmations     int       `json:"arm_confirmations"`   // confirmations needed to arm (a deliberate pattern)
	ArmWindowSec         float64   `json:"arm_window_sec"`      // ... all within this window
	ArmIdleSec           float64   `json:"arm_idle_sec"`        // back to standby if nothing is done this soon after arming
	// Prompt economy (all off by default). They only remove confirmation prompts; they never let an action run
	// without the confirmation it would otherwise need.
	DeclineCooldownSec       float64 `json:"decline_cooldown_sec,omitempty"`        // after a decline or timeout, drop new decodes of that action for this long
	PromptMinConfidence      float64 `json:"prompt_min_confidence,omitempty"`       // decodes that would need a prompt are dropped below this
	SkipLowConfidencePrompts bool    `json:"skip_low_confidence_prompts,omitempty"` // low-consequence decodes below confirm_below are dropped, not prompted
	// RetentionDays is the user's own choice of how long audit entries are kept (0 = the server's default). Only the
	// user's channels can change the profile, so this records the user's consent.
	RetentionDays float64 `json:"retention_days,omitempty"`
}

// DefaultProfile is conservative: neural input with gaze and switch for confirmation.
func DefaultProfile() Profile {
	return Profile{
		Channels:          []Channel{Neural, Gaze, Switch},
		ConfirmChannels:   []Channel{Gaze, Switch},
		MinConfidence:     0.5,
		ConfirmBelow:      0.8,
		ConfirmTimeoutSec: 5,
		MaxSpeed:          0.3,
		MaxForce:          25,
		Workspace:         Box{Min: [3]float64{-0.8, -0.8, 0}, Max: [3]float64{0.8, 0.8, 1.6}},
		MinSignalQuality:  0.6,
		StaleAfterSec:     2,
		ReducedBattery:    0.15,
		MotionWatchdogSec: 0.25,
		AutoStandbySec:    120,
		ArmConfirmations:  2,
		ArmWindowSec:      2,
		ArmIdleSec:        15,
	}
}

// Validate checks that the profile leaves the user a way to act and a way to confirm.
func (p Profile) Validate() error {
	if !slices.ContainsFunc(p.Channels, UserChannel) {
		return errors.New("at least one user input channel is required")
	}
	if len(p.ConfirmChannels) == 0 {
		return errors.New("at least one confirmation channel is required")
	}
	for _, c := range p.ConfirmChannels {
		if !UserChannel(c) {
			return fmt.Errorf("confirmation channel %q is not a user channel", c)
		}
		if !slices.Contains(p.Channels, c) {
			return fmt.Errorf("confirmation channel %q is not enabled", c)
		}
	}
	if p.MinConfidence < 0 || p.MinConfidence > 1 || p.ConfirmBelow < 0 || p.ConfirmBelow > 1 {
		return errors.New("confidence thresholds must be between 0 and 1")
	}
	if p.MaxSpeed <= 0 || p.MaxForce < 0 || p.ConfirmTimeoutSec <= 0 || p.StaleAfterSec <= 0 || p.MotionWatchdogSec <= 0 ||
		p.AutoStandbySec < 0 {
		return errors.New("limits and timeouts must be positive")
	}
	if p.RetentionDays < 0 || p.RetentionDays > 3650 {
		return errors.New("retention_days must be between 0 and 3650")
	}
	if p.DeclineCooldownSec < 0 || p.PromptMinConfidence < 0 || p.PromptMinConfidence > 1 {
		return errors.New("prompt economy settings out of range")
	}
	if p.ArmConfirmations < 1 || p.ArmWindowSec <= 0 || p.ArmIdleSec < 0 {
		return errors.New("arming needs at least one confirmation and a positive window")
	}
	if p.MotionWatchdogSec > p.StaleAfterSec {
		return errors.New("the motion watchdog must not be longer than the stale limit")
	}
	return nil
}

// Intent is one decoded or selected request.
type Intent struct {
	Action     string      `json:"action"`
	Target     *[3]float64 `json:"target,omitempty"`
	Speed      float64     `json:"speed,omitempty"`
	Force      float64     `json:"force,omitempty"`
	Text       string      `json:"text,omitempty"` // for speak
	Confidence float64     `json:"confidence"`
	Source     Channel     `json:"source"`
}

// Command is what the body adapter receives.
type Command struct {
	ID         int64       `json:"id"`
	WatchdogMs int         `json:"watchdog_ms,omitempty"` // the body must stop if it hears nothing for this long
	Action     string      `json:"action"`
	Target     *[3]float64 `json:"target,omitempty"`
	Speed      float64     `json:"speed,omitempty"`
	Force      float64     `json:"force,omitempty"`
	Text       string      `json:"text,omitempty"`
}

// Telemetry is reported by the input stack and the body.
type Telemetry struct {
	SignalQuality float64 `json:"signal_quality"` // 0..1 from the decoder
	SensorsOK     bool    `json:"sensors_ok"`
	Battery       float64 `json:"battery"` // 0..1
	Fault         string  `json:"fault,omitempty"`
}

// State of the controller.
type State string

const (
	Standby   State = "standby" // armed off: decoded intents are ignored until the user arms the body
	Idle      State = "idle"
	Awaiting  State = "awaiting_confirmation"
	Executing State = "executing"
	Stopped   State = "safe_stop"
)

// Outcome of a decision.
type Outcome string

const (
	Execute  Outcome = "execute"
	Confirm  Outcome = "confirm"  // waiting for the user's confirmation
	Ignored  Outcome = "ignored"  // too uncertain: ask the user to repeat
	Rejected Outcome = "rejected" // not allowed
)

// Decision is returned for every request.
type Decision struct {
	Outcome Outcome  `json:"outcome"`
	Reason  string   `json:"reason,omitempty"`
	Pending int64    `json:"pending,omitempty"`
	Command *Command `json:"command,omitempty"`
	State   State    `json:"state"`
}

type pending struct {
	id     int64
	intent Intent
	cmd    Command
	at     time.Time
}

// Controller is safe for concurrent use.
type Controller struct {
	mu       sync.Mutex
	profile  Profile
	catalog  map[string]Action
	state    State
	reduced  bool
	stopWhy  string
	pend     *pending
	outbox   []Command
	running  *Command
	nextID   int64
	lastTele time.Time
	haveTele bool
	tele     Telemetry
	lastUse  time.Time
	ignored  int // intents ignored in standby (counted, not logged one by one)
	armHits  []time.Time
	armedAt  time.Time
	usedArm  bool                 // something was done since the last arming
	cool     map[string]time.Time // action -> end of its decline cooldown
	Audit    *Audit
}

// New returns a controller. It starts in safe stop until the first healthy telemetry and a user resume.
func New(p Profile, catalog []Action, now time.Time) (*Controller, error) {
	return NewWithAudit(p, catalog, &Audit{}, now)
}

// NewWithAudit is New with a prepared audit log (for example one continuing a stored chain, with a sink).
func NewWithAudit(p Profile, catalog []Action, audit *Audit, now time.Time) (*Controller, error) {
	if err := p.Validate(); err != nil {
		return nil, err
	}
	c := &Controller{profile: p, catalog: map[string]Action{}, state: Stopped, stopWhy: "not started", Audit: audit}
	for _, a := range catalog {
		c.catalog[a.Name] = a
	}
	c.Audit.add(now, "start", System, "", 0, "safe stop until healthy telemetry and a user resume")
	return c, nil
}

func (c *Controller) decision(o Outcome, why string) Decision {
	return Decision{Outcome: o, Reason: why, State: c.state}
}

// Profile returns a copy of the current profile.
func (c *Controller) Profile() Profile { c.mu.Lock(); defer c.mu.Unlock(); return c.profile }

// SetProfile replaces the profile; only allowed from a user channel, and it stops the body first.
func (c *Controller) SetProfile(p Profile, src Channel, now time.Time) error {
	if !UserChannel(src) {
		return errors.New("only the user can change the profile")
	}
	if err := p.Validate(); err != nil {
		return err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.safeStop(now, src, "profile changed")
	c.profile = p
	b, _ := json.Marshal(p)
	c.Audit.add(now, "profile", src, "", 0, string(b))
	return nil
}

// Status is a snapshot for dashboards.
type Status struct {
	State    State    `json:"state"`
	Reduced  bool     `json:"reduced"`
	StopWhy  string   `json:"stop_reason,omitempty"`
	Pending  *Intent  `json:"pending,omitempty"`
	Running  *Command `json:"running,omitempty"`
	Queued   int      `json:"queued"`
	AuditLen int      `json:"audit_len"`
	Ignored  int      `json:"ignored_in_standby"`
}

func (c *Controller) Status() Status {
	c.mu.Lock()
	defer c.mu.Unlock()
	s := Status{State: c.state, Reduced: c.reduced, Running: c.running, Queued: len(c.outbox), AuditLen: c.Audit.Len(), Ignored: c.ignored}
	if c.state == Stopped {
		s.StopWhy = c.stopWhy
	}
	if c.pend != nil {
		in := c.pend.intent
		s.Pending = &in
	}
	return s
}

func (c *Controller) safeStop(now time.Time, src Channel, why string) {
	if c.pend != nil {
		c.Audit.add(now, "cancel", src, c.pend.intent.Action, c.pend.intent.Confidence, "pending cancelled by safe stop")
	}
	c.pend, c.outbox, c.running = nil, nil, nil
	if c.state != Stopped || c.stopWhy != why {
		c.Audit.add(now, "safe_stop", src, "", 0, why)
	}
	c.state, c.stopWhy = Stopped, why
}

// Stop is accepted from any channel, including a caregiver, and always succeeds.
func (c *Controller) Stop(src Channel, why string, now time.Time) Decision {
	c.mu.Lock()
	defer c.mu.Unlock()
	if why == "" {
		why = "stop requested"
	}
	c.safeStop(now, src, fmt.Sprintf("%s (%s)", why, src))
	return c.decision(Rejected, "stopped")
}

// Resume leaves safe stop. Only the user can resume, and only with fresh, healthy telemetry.
func (c *Controller) Resume(src Channel, now time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !UserChannel(src) || !slices.Contains(c.profile.Channels, src) {
		c.Audit.add(now, "refused", src, "resume", 0, "only an enabled user channel can resume")
		return errors.New("only an enabled user channel can resume")
	}
	if c.state != Stopped {
		return nil
	}
	if why := c.unhealthy(now); why != "" {
		c.Audit.add(now, "refused", src, "resume", 0, why)
		return errors.New(why)
	}
	c.state, c.stopWhy, c.lastUse = Idle, "", now
	c.Audit.add(now, "resume", src, "", 0, "")
	return nil
}

// Arm leaves standby. Only a confirmation channel can arm, so the decoder cannot arm itself.
func (c *Controller) Arm(src Channel, now time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !slices.Contains(c.profile.ConfirmChannels, src) {
		c.Audit.add(now, "refused", src, "arm", 0, "only a confirmation channel can arm")
		return errors.New("only a confirmation channel can arm")
	}
	if c.state != Standby {
		return nil
	}
	w := time.Duration(c.profile.ArmWindowSec * float64(time.Second))
	c.armHits = append(slices.DeleteFunc(c.armHits, func(t time.Time) bool { return now.Sub(t) > w }), now)
	if len(c.armHits) < c.profile.ArmConfirmations {
		return ErrArmPending
	}
	c.armHits = nil
	c.state, c.lastUse, c.armedAt, c.usedArm = Idle, now, now, false
	c.Audit.add(now, "arm", src, "", 0, fmt.Sprintf("%d intents ignored in standby", c.ignored))
	c.ignored = 0
	return nil
}

// ErrArmPending means the arming pattern is not complete yet (for example the first of two clicks).
var ErrArmPending = errors.New("arming: confirm again to arm")

// Rest puts the body in standby. Any channel may ask for it, including a caregiver; it is always the safer state.
func (c *Controller) Rest(src Channel, why string, now time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.rest(src, why, now)
}

func (c *Controller) rest(src Channel, why string, now time.Time) {
	if c.state == Stopped || c.state == Standby {
		return
	}
	if c.pend != nil {
		c.Audit.add(now, "cancel", src, c.pend.intent.Action, c.pend.intent.Confidence, "pending cancelled by standby")
		c.pend = nil
	}
	c.outbox = nil
	c.state = Standby
	c.Audit.add(now, "standby", src, "", 0, why)
}

func (c *Controller) unhealthy(now time.Time) string {
	if !c.haveTele {
		return "no telemetry yet"
	}
	if now.Sub(c.lastTele).Seconds() > c.profile.StaleAfterSec {
		return "telemetry is stale (signal lost)"
	}
	return c.badTelemetry(c.tele)
}

func (c *Controller) badTelemetry(t Telemetry) string {
	switch {
	case t.Fault != "":
		return "fault: " + t.Fault
	case !t.SensorsOK:
		return "sensor failure"
	case t.SignalQuality < c.profile.MinSignalQuality:
		return fmt.Sprintf("signal quality %.2f below %.2f", t.SignalQuality, c.profile.MinSignalQuality)
	}
	return ""
}

// Report records telemetry. Bad telemetry triggers a safe stop; low battery enters reduced mode.
func (c *Controller) Report(t Telemetry, now time.Time) Decision {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.lastTele, c.haveTele, c.tele = now, true, t
	if why := c.badTelemetry(t); why != "" {
		c.safeStop(now, System, why)
		return c.decision(Rejected, why)
	}
	red := t.Battery < c.profile.ReducedBattery
	if red != c.reduced {
		c.reduced = red
		c.Audit.add(now, "mode", System, "", 0, map[bool]string{true: "reduced: battery low", false: "full"}[red])
		if pa := c.catalog[c.pend0()]; red && c.pend != nil && pa.High && pa.Moves {
			c.Audit.add(now, "cancel", System, c.pend.intent.Action, c.pend.intent.Confidence, "reduced mode")
			c.pend = nil
			c.state = Idle
		}
	}
	return c.decision(Execute, "ok")
}

func (c *Controller) pend0() string {
	if c.pend == nil {
		return ""
	}
	return c.pend.intent.Action
}

// Tick enforces time limits: stale telemetry stops the body, old confirmations expire.
func (c *Controller) Tick(now time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.state != Stopped && (!c.haveTele || now.Sub(c.lastTele).Seconds() > c.profile.StaleAfterSec) {
		c.safeStop(now, System, "telemetry is stale (signal lost)")
		return
	}
	if c.running != nil && c.catalog[c.running.Action].Moves && now.Sub(c.lastTele).Seconds() > c.profile.MotionWatchdogSec {
		c.safeStop(now, System, "motion watchdog: input telemetry paused during a movement")
		return
	}
	if c.state == Idle && c.running == nil && len(c.outbox) == 0 {
		if c.profile.AutoStandbySec > 0 && now.Sub(c.lastUse).Seconds() > c.profile.AutoStandbySec {
			c.rest(System, "no use for a while", now)
		} else if !c.armedAt.IsZero() && !c.usedArm && c.profile.ArmIdleSec > 0 && now.Sub(c.armedAt).Seconds() > c.profile.ArmIdleSec {
			c.rest(System, "armed but not used", now)
		}
	}
	if c.pend != nil && now.Sub(c.pend.at).Seconds() > c.profile.ConfirmTimeoutSec {
		c.Audit.add(now, "expire", System, c.pend.intent.Action, c.pend.intent.Confidence, "confirmation timed out")
		c.cooldown(c.pend.intent.Action, now)
		c.pend = nil
		if c.state == Awaiting {
			c.state = Idle
		}
	}
}

// Submit handles a new intent.
func (c *Controller) Submit(in Intent, now time.Time) Decision {
	c.mu.Lock()
	defer c.mu.Unlock()
	refuse := func(why string) Decision {
		c.Audit.add(now, "refused", in.Source, in.Action, in.Confidence, why)
		return c.decision(Rejected, why)
	}
	if c.state == Stopped {
		return refuse("body is in safe stop: " + c.stopWhy)
	}
	if why := c.unhealthy(now); why != "" {
		c.safeStop(now, System, why)
		return c.decision(Rejected, why)
	}
	if c.state == Standby {
		c.ignored++
		return c.decision(Ignored, "standby: arm the body first")
	}
	a, ok := c.catalog[in.Action]
	if !ok {
		return refuse("unknown action")
	}
	if !slices.Contains(c.profile.Channels, in.Source) && !(in.Source == Caregiver && c.profile.CaregiverMayInitiate) {
		return refuse("channel not enabled")
	}
	if in.Source == Caregiver && !c.profile.CaregiverMayInitiate {
		return refuse("caregiver may only stop")
	}
	if math.IsNaN(in.Confidence) || in.Confidence < 0 || in.Confidence > 1 {
		return refuse("confidence must be between 0 and 1")
	}
	if c.reduced && a.High && a.Moves {
		return refuse("reduced mode: high-consequence movements are off")
	}
	if c.state == Executing && a.Moves {
		return refuse("another movement is running")
	}
	cmd := Command{Action: a.Name, Text: in.Text}
	if a.Moves {
		if in.Target != nil {
			if !c.profile.Workspace.Contains(*in.Target) {
				return refuse("target outside the workspace")
			}
			t := *in.Target
			cmd.Target = &t
		}
		cmd.Speed = capTo(in.Speed, a.MaxSpeed, c.profile.MaxSpeed)
		cmd.Force = capTo(in.Force, a.MaxForce, c.profile.MaxForce)
	}
	if in.Confidence < c.profile.MinConfidence {
		c.Audit.add(now, "ignored", in.Source, in.Action, in.Confidence, "below minimum confidence: ask to repeat")
		return c.decision(Ignored, "too uncertain, please repeat")
	}
	if a.High || in.Confidence < c.profile.ConfirmBelow || in.Source == Caregiver {
		if in.Source != Caregiver {
			drop := ""
			switch {
			case !a.High && c.profile.SkipLowConfidencePrompts:
				drop = "low confidence: ask to repeat instead of prompting"
			case in.Confidence < c.profile.PromptMinConfidence:
				drop = "below the prompt threshold: ask to repeat"
			case now.Before(c.cool[in.Action]):
				drop = "recently declined: not prompting again yet"
			}
			if drop != "" {
				c.Audit.add(now, "ignored", in.Source, in.Action, in.Confidence, drop)
				return c.decision(Ignored, drop)
			}
		}
		if c.pend != nil {
			c.Audit.add(now, "cancel", in.Source, c.pend.intent.Action, c.pend.intent.Confidence, "replaced by a newer intent")
		}
		c.nextID++
		c.pend = &pending{id: c.nextID, intent: in, cmd: cmd, at: now}
		c.pend.cmd.ID = c.nextID
		if c.state == Idle {
			c.state = Awaiting
		}
		why := "low confidence"
		if a.High {
			why = "high-consequence action"
		} else if in.Source == Caregiver {
			why = "started by a caregiver"
		}
		c.Audit.add(now, "await", in.Source, in.Action, in.Confidence, why)
		d := c.decision(Confirm, why)
		d.Pending = c.nextID
		return d
	}
	c.nextID++
	cmd.ID = c.nextID
	return c.enqueue(cmd, in.Source, in.Confidence, now)
}

func (c *Controller) cooldown(action string, now time.Time) {
	if c.profile.DeclineCooldownSec <= 0 {
		return
	}
	if c.cool == nil {
		c.cool = map[string]time.Time{}
	}
	c.cool[action] = now.Add(time.Duration(c.profile.DeclineCooldownSec * float64(time.Second)))
}

func capTo(v, a, p float64) float64 {
	m := p
	if a > 0 && a < m {
		m = a
	}
	if a == 0 {
		m = 0
	}
	if v <= 0 || v > m {
		return m
	}
	return v
}

func (c *Controller) enqueue(cmd Command, src Channel, conf float64, now time.Time) Decision {
	c.outbox = append(c.outbox, cmd)
	c.state, c.lastUse, c.usedArm = Executing, now, true
	b, _ := json.Marshal(cmd)
	c.Audit.add(now, "execute", src, cmd.Action, conf, string(b))
	d := c.decision(Execute, "")
	d.Command = &cmd
	return d
}

// ConfirmPending accepts (yes=true) or rejects the pending intent. Only an enabled confirmation channel counts.
func (c *Controller) ConfirmPending(id int64, yes bool, src Channel, now time.Time) Decision {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !slices.Contains(c.profile.ConfirmChannels, src) {
		c.Audit.add(now, "refused", src, "confirm", 0, "not a confirmation channel")
		return c.decision(Rejected, "not a confirmation channel")
	}
	if c.pend == nil || c.pend.id != id {
		return c.decision(Rejected, "nothing to confirm")
	}
	p := c.pend
	c.pend = nil
	if c.state == Awaiting {
		c.state = Idle
	}
	if !yes {
		c.cooldown(p.intent.Action, now)
		c.Audit.add(now, "declined", src, p.intent.Action, p.intent.Confidence, "")
		return c.decision(Rejected, "declined by the user")
	}
	if c.state == Stopped || c.state == Standby {
		return c.decision(Rejected, "body is not armed")
	}
	if why := c.unhealthy(now); why != "" {
		c.safeStop(now, System, why)
		return c.decision(Rejected, why)
	}
	if pa := c.catalog[p.intent.Action]; c.reduced && pa.High && pa.Moves {
		return c.decision(Rejected, "reduced mode")
	}
	c.Audit.add(now, "confirmed", src, p.intent.Action, p.intent.Confidence, "")
	return c.enqueue(p.cmd, src, p.intent.Confidence, now)
}

// Next hands the oldest queued command to the body adapter.
func (c *Controller) Next() *Command {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.state == Stopped || len(c.outbox) == 0 || c.running != nil {
		return nil
	}
	cmd := c.outbox[0]
	c.outbox = c.outbox[1:]
	if c.catalog[cmd.Action].Moves {
		cmd.WatchdogMs = int(c.profile.MotionWatchdogSec * 1000)
	}
	c.running = &cmd
	return &cmd
}

// Done is reported by the body adapter when a command finished or failed.
func (c *Controller) Done(id int64, ok bool, detail string, now time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.running == nil || c.running.ID != id {
		return
	}
	kind := "done"
	if !ok {
		kind = "failed"
	}
	c.Audit.add(now, kind, System, c.running.Action, 0, detail)
	c.running = nil
	if !ok {
		c.safeStop(now, System, "command failed: "+detail)
		return
	}
	if len(c.outbox) == 0 && c.state == Executing {
		c.state = Idle
		if c.pend != nil {
			c.state = Awaiting
		}
	}
}

// Entry is one audit record.
type Entry struct {
	Seq        int64   `json:"seq"`
	At         string  `json:"at"`
	Kind       string  `json:"kind"`
	Source     Channel `json:"source"`
	Action     string  `json:"action,omitempty"`
	Confidence float64 `json:"confidence,omitempty"`
	Detail     string  `json:"detail,omitempty"`
	Prev       string  `json:"prev"`
	Hash       string  `json:"hash"`
}

// Audit is an append-only, hash-chained log: changing or removing any entry breaks Verify.
type Audit struct {
	mu       sync.Mutex
	entries  []Entry
	baseSeq  int64       // entries already stored elsewhere (after a restart)
	baseHash string      // hash of the last stored entry
	OnAdd    func(Entry) // optional sink, e.g. a database
}

// Continue makes a new log carry on an existing chain (for example the one stored before a server restart).
func (a *Audit) Continue(lastSeq int64, lastHash string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if len(a.entries) == 0 {
		a.baseSeq, a.baseHash = lastSeq, lastHash
	}
}

func entryHash(e Entry) string {
	e.Hash = ""
	b, _ := json.Marshal(e)
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:])
}

func (a *Audit) add(now time.Time, kind string, src Channel, action string, conf float64, detail string) {
	a.mu.Lock()
	prev := a.baseHash
	if n := len(a.entries); n > 0 {
		prev = a.entries[n-1].Hash
	}
	e := Entry{Seq: a.baseSeq + int64(len(a.entries)+1), At: now.UTC().Format(time.RFC3339Nano), Kind: kind, Source: src,
		Action: action, Confidence: math.Round(conf*1000) / 1000, Detail: detail, Prev: prev}
	e.Hash = entryHash(e)
	a.entries = append(a.entries, e)
	sink := a.OnAdd
	a.mu.Unlock()
	if sink != nil {
		sink(e)
	}
}

func (a *Audit) Len() int { a.mu.Lock(); defer a.mu.Unlock(); return len(a.entries) }

// Entries returns a copy of the last n entries (all if n <= 0).
func (a *Audit) Entries(n int) []Entry {
	a.mu.Lock()
	defer a.mu.Unlock()
	if n <= 0 || n > len(a.entries) {
		n = len(a.entries)
	}
	return slices.Clone(a.entries[len(a.entries)-n:])
}

// Verify checks a chain of entries that starts at the first entry ever written.
func Verify(es []Entry) error { return VerifyFrom("", es) }

// VerifyFrom checks a chain whose first entry follows the entry with hash anchor (for example after old entries were
// removed under a retention rule and the hash of the last removed one was kept).
func VerifyFrom(anchor string, es []Entry) error {
	prev := anchor
	for i, e := range es {
		if e.Prev != prev || e.Hash != entryHash(e) {
			return fmt.Errorf("audit entry %d (seq %d) does not match the chain", i, e.Seq)
		}
		prev = e.Hash
	}
	return nil
}
