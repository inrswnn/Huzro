package embodiment

import (
	"strings"
	"testing"
	"time"
)

var t0 = time.Date(2026, 12, 6, 12, 0, 0, 0, time.UTC)

func at(s float64) time.Time { return t0.Add(time.Duration(s * float64(time.Second))) }

var healthy = Telemetry{SignalQuality: 0.9, SensorsOK: true, Battery: 0.8}

// ready returns a controller that has healthy telemetry and was resumed by the user.
func ready(t *testing.T) *Controller {
	t.Helper()
	c, err := New(DefaultProfile(), DefaultCatalog(), at(0))
	if err != nil {
		t.Fatal(err)
	}
	c.Report(healthy, at(0))
	if err := c.Resume(Gaze, at(0)); err != nil {
		t.Fatal(err)
	}
	return c
}

func TestStartsInSafeStop(t *testing.T) {
	c, _ := New(DefaultProfile(), DefaultCatalog(), at(0))
	if d := c.Submit(Intent{Action: "speak", Confidence: 0.99, Source: Neural}, at(0)); d.Outcome != Rejected {
		t.Fatalf("intent accepted before start: %+v", d)
	}
	if err := c.Resume(Gaze, at(0)); err == nil {
		t.Fatal("resumed without telemetry")
	}
}

func TestLowConsequenceHighConfidenceExecutes(t *testing.T) {
	c := ready(t)
	d := c.Submit(Intent{Action: "speak", Text: "hello", Confidence: 0.95, Source: Neural}, at(1))
	if d.Outcome != Execute || d.Command == nil || d.Command.Text != "hello" {
		t.Fatalf("got %+v", d)
	}
	if cmd := c.Next(); cmd == nil || cmd.Action != "speak" {
		t.Fatal("command not handed to the body")
	}
}

// Appendix A: a clear confirmation before high-consequence actions, however confident the decoder is.
func TestHighConsequenceAlwaysNeedsConfirmation(t *testing.T) {
	c := ready(t)
	d := c.Submit(Intent{Action: "grasp", Confidence: 0.999, Source: Neural}, at(1))
	if d.Outcome != Confirm || d.Pending == 0 {
		t.Fatalf("high-consequence action not held for confirmation: %+v", d)
	}
	if c.Next() != nil {
		t.Fatal("command released before confirmation")
	}
	d = c.ConfirmPending(d.Pending, true, Switch, at(2))
	if d.Outcome != Execute {
		t.Fatalf("confirmed action not executed: %+v", d)
	}
}

func TestLowConfidenceAsksOrIgnores(t *testing.T) {
	c := ready(t)
	if d := c.Submit(Intent{Action: "look", Confidence: 0.3, Source: Neural}, at(1)); d.Outcome != Ignored {
		t.Fatalf("very low confidence should be ignored: %+v", d)
	}
	if d := c.Submit(Intent{Action: "look", Confidence: 0.7, Source: Neural}, at(1)); d.Outcome != Confirm {
		t.Fatalf("medium confidence should be confirmed: %+v", d)
	}
}

func TestDeclineAndCancel(t *testing.T) {
	c := ready(t)
	d := c.Submit(Intent{Action: "open_door", Confidence: 0.9, Source: Neural}, at(1))
	if d2 := c.ConfirmPending(d.Pending, false, Gaze, at(2)); d2.Outcome != Rejected {
		t.Fatalf("decline not honoured: %+v", d2)
	}
	if c.Next() != nil || c.Status().State != Idle {
		t.Fatal("declined action left something behind")
	}
}

// The decoder channel itself cannot confirm, and a caregiver cannot confirm for the user.
func TestOnlyConfirmationChannelsConfirm(t *testing.T) {
	c := ready(t)
	d := c.Submit(Intent{Action: "grasp", Confidence: 0.9, Source: Neural}, at(1))
	for _, src := range []Channel{Neural, Caregiver, System} {
		if d2 := c.ConfirmPending(d.Pending, true, src, at(2)); d2.Outcome != Rejected {
			t.Fatalf("%s confirmed: %+v", src, d2)
		}
	}
	c.Report(healthy, at(2.5))
	if d2 := c.ConfirmPending(d.Pending, true, Gaze, at(3)); d2.Outcome != Execute {
		t.Fatalf("pending should still be there for the user: %+v", d2)
	}
}

func TestConfirmationExpires(t *testing.T) {
	c := ready(t)
	d := c.Submit(Intent{Action: "grasp", Confidence: 0.9, Source: Neural}, at(1))
	c.Report(healthy, at(25))
	c.Tick(at(25))
	if d2 := c.ConfirmPending(d.Pending, true, Gaze, at(25)); d2.Outcome != Rejected {
		t.Fatalf("expired confirmation accepted: %+v", d2)
	}
}

// Caregivers can always stop, but cannot start actions, confirm or resume unless the user allows starting.
func TestCaregiverCanStopButNotTakeOver(t *testing.T) {
	c := ready(t)
	if d := c.Submit(Intent{Action: "move_base", Confidence: 1, Source: Caregiver}, at(1)); d.Outcome != Rejected {
		t.Fatalf("caregiver started an action: %+v", d)
	}
	c.Stop(Caregiver, "looks unsafe", at(2))
	if c.Status().State != Stopped {
		t.Fatal("caregiver stop ignored")
	}
	if err := c.Resume(Caregiver, at(3)); err == nil {
		t.Fatal("caregiver resumed the body")
	}
	p := DefaultProfile()
	p.CaregiverMayInitiate = true
	if err := c.SetProfile(p, Caregiver, at(4)); err == nil {
		t.Fatal("caregiver changed the profile")
	}
	if err := c.SetProfile(p, Gaze, at(4)); err != nil {
		t.Fatal(err)
	}
	c.Report(healthy, at(5))
	c.Resume(Switch, at(5))
	d := c.Submit(Intent{Action: "speak", Text: "hi", Confidence: 1, Source: Caregiver}, at(6))
	if d.Outcome != Confirm {
		t.Fatalf("caregiver-started action must still be confirmed by the user: %+v", d)
	}
}

// Appendix A: loss of signal, sensor failure or a fault triggers a safe stop.
func TestSafeStopOnSignalLossAndFaults(t *testing.T) {
	cases := []struct {
		name string
		do   func(c *Controller)
	}{
		{"stale telemetry", func(c *Controller) { c.Tick(at(5)) }},
		{"low signal", func(c *Controller) { c.Report(Telemetry{SignalQuality: 0.2, SensorsOK: true, Battery: 0.8}, at(1.5)) }},
		{"sensor failure", func(c *Controller) { c.Report(Telemetry{SignalQuality: 0.9, Battery: 0.8}, at(1.5)) }},
		{"fault", func(c *Controller) {
			c.Report(Telemetry{SignalQuality: 0.9, SensorsOK: true, Battery: 0.8, Fault: "motor overcurrent"}, at(1.5))
		}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			c := ready(t)
			c.Report(healthy, at(1))
			c.Submit(Intent{Action: "move_base", Confidence: 0.95, Source: Neural}, at(1))
			tc.do(c)
			if c.Status().State != Stopped {
				t.Fatalf("not stopped: %+v", c.Status())
			}
			if c.Next() != nil {
				t.Fatal("queued command survived the safe stop")
			}
			if d := c.Submit(Intent{Action: "speak", Confidence: 1, Source: Neural}, at(1.6)); d.Outcome != Rejected {
				t.Fatal("accepted an intent in safe stop")
			}
		})
	}
}

func TestSubmitWithStaleTelemetryStops(t *testing.T) {
	c := ready(t)
	if d := c.Submit(Intent{Action: "speak", Confidence: 1, Source: Neural}, at(10)); d.Outcome != Rejected || c.Status().State != Stopped {
		t.Fatalf("intent accepted on stale telemetry: %+v", d)
	}
}

func TestReducedModeOnLowBattery(t *testing.T) {
	c := ready(t)
	c.Report(Telemetry{SignalQuality: 0.9, SensorsOK: true, Battery: 0.1}, at(1))
	if d := c.Submit(Intent{Action: "grasp", Confidence: 0.99, Source: Neural}, at(1)); d.Outcome != Rejected {
		t.Fatalf("high-consequence action in reduced mode: %+v", d)
	}
	if d := c.Submit(Intent{Action: "call_for_help", Confidence: 0.99, Source: Gaze}, at(1)); d.Outcome != Confirm {
		t.Fatalf("calling for help must stay available in reduced mode: %+v", d)
	}
	if d := c.Submit(Intent{Action: "speak", Confidence: 0.99, Source: Neural}, at(1)); d.Outcome != Execute {
		t.Fatalf("communication should still work in reduced mode: %+v", d)
	}
}

func TestLimitsAndWorkspace(t *testing.T) {
	c := ready(t)
	far := [3]float64{2, 0, 1}
	if d := c.Submit(Intent{Action: "point", Target: &far, Confidence: 0.95, Source: Neural}, at(1)); d.Outcome != Rejected {
		t.Fatalf("target outside workspace accepted: %+v", d)
	}
	in := [3]float64{0.3, 0.1, 0.9}
	d := c.Submit(Intent{Action: "grasp", Target: &in, Speed: 5, Force: 500, Confidence: 0.95, Source: Neural}, at(1))
	d = c.ConfirmPending(d.Pending, true, Gaze, at(2))
	if d.Command == nil || d.Command.Speed != 0.25 || d.Command.Force != 20 {
		t.Fatalf("speed/force not capped: %+v", d.Command)
	}
}

func TestOneMovementAtATime(t *testing.T) {
	c := ready(t)
	c.Submit(Intent{Action: "move_base", Confidence: 0.95, Source: Neural}, at(1))
	if d := c.Submit(Intent{Action: "look", Confidence: 0.95, Source: Neural}, at(1)); d.Outcome != Rejected {
		t.Fatalf("second movement accepted while one is running: %+v", d)
	}
	cmd := c.Next()
	c.Done(cmd.ID, true, "", at(1.2))
	if d := c.Submit(Intent{Action: "look", Confidence: 0.95, Source: Neural}, at(1.3)); d.Outcome != Execute {
		t.Fatalf("got %+v", d)
	}
}

func TestFailedCommandStops(t *testing.T) {
	c := ready(t)
	c.Submit(Intent{Action: "move_base", Confidence: 0.95, Source: Neural}, at(1))
	cmd := c.Next()
	c.Done(cmd.ID, false, "obstacle", at(1.1))
	if c.Status().State != Stopped {
		t.Fatal("failure did not stop the body")
	}
}

func TestUnknownActionAndDisabledChannel(t *testing.T) {
	c := ready(t)
	if d := c.Submit(Intent{Action: "fly", Confidence: 1, Source: Neural}, at(1)); d.Outcome != Rejected {
		t.Fatal("unknown action accepted")
	}
	if d := c.Submit(Intent{Action: "speak", Confidence: 1, Source: Voice}, at(1)); d.Outcome != Rejected {
		t.Fatal("disabled channel accepted")
	}
}

func TestProfileValidation(t *testing.T) {
	p := DefaultProfile()
	p.ConfirmChannels = []Channel{Neural, Caregiver}
	if err := p.Validate(); err == nil {
		t.Fatal("caregiver accepted as a confirmation channel")
	}
	p = DefaultProfile()
	p.Channels = []Channel{Caregiver}
	if err := p.Validate(); err == nil {
		t.Fatal("profile without a user channel accepted")
	}
}

// Appendix A: all actions are logged with time, source, confidence and safety events, and the log is tamper-evident.
func TestAuditChain(t *testing.T) {
	c := ready(t)
	d := c.Submit(Intent{Action: "grasp", Confidence: 0.91, Source: Neural}, at(1))
	c.ConfirmPending(d.Pending, true, Gaze, at(2))
	c.Stop(Caregiver, "", at(3))
	es := c.Audit.Entries(0)
	if err := Verify(es); err != nil {
		t.Fatal(err)
	}
	kinds := []string{}
	for _, e := range es {
		kinds = append(kinds, e.Kind)
	}
	want := "start,resume,await,confirmed,execute,safe_stop"
	if got := strings.Join(kinds, ","); got != want {
		t.Fatalf("audit kinds %s, want %s", got, want)
	}
	if es[2].Source != Neural || es[2].Confidence != 0.91 || es[3].Source != Gaze {
		t.Fatalf("source/confidence not logged: %+v", es[2:4])
	}
	es[3].Detail = "edited"
	if Verify(es) == nil {
		t.Fatal("tampering not detected")
	}
}

// Standby: decoded intents are ignored (and not prompted) until the user arms the body on a confirmation channel.
func TestStandbyAndArm(t *testing.T) {
	c := ready(t)
	c.Rest(Caregiver, "night", at(1))
	if c.Status().State != Standby {
		t.Fatal("caregiver could not put the body to rest")
	}
	for i := 0; i < 50; i++ {
		if d := c.Submit(Intent{Action: "grasp", Confidence: 0.99, Source: Neural}, at(1.5)); d.Outcome != Ignored {
			t.Fatalf("intent not ignored in standby: %+v", d)
		}
	}
	if st := c.Status(); st.Ignored != 50 || st.Pending != nil {
		t.Fatalf("standby status: %+v", st)
	}
	for _, src := range []Channel{Neural, Caregiver, System} {
		if err := c.Arm(src, at(1.6)); err == nil {
			t.Fatalf("%s armed the body", src)
		}
	}
	if err := c.Arm(Gaze, at(1.7)); err != ErrArmPending || c.Status().State != Standby {
		t.Fatalf("one confirmation armed the body: %v", err)
	}
	if err := c.Arm(Switch, at(5)); err != ErrArmPending {
		t.Fatalf("confirmations 3.3 s apart armed the body: %v", err)
	}
	if err := c.Arm(Gaze, at(5.5)); err != nil || c.Status().State != Idle {
		t.Fatalf("user could not arm: %v", err)
	}
	c.Report(healthy, at(1.8))
	c.Report(healthy, at(5.6))
	if d := c.Submit(Intent{Action: "speak", Confidence: 0.95, Source: Neural}, at(5.6)); d.Outcome != Execute {
		t.Fatalf("armed body ignored the user: %+v", d)
	}
}

func TestArmedButUnusedReturnsToStandby(t *testing.T) {
	c := ready(t)
	c.Rest(Gaze, "", at(1))
	c.Arm(Gaze, at(1.1))
	c.Arm(Gaze, at(1.5))
	for s := 1.6; s < 18; s += 0.5 {
		c.Report(healthy, at(s))
		c.Tick(at(s))
	}
	if c.Status().State != Standby {
		t.Fatalf("armed body stayed armed without use: %+v", c.Status())
	}
}

func TestAutoStandby(t *testing.T) {
	c := ready(t)
	for s := 1.0; s <= 125; s += 1 {
		c.Report(healthy, at(s))
		c.Tick(at(s))
	}
	if c.Status().State != Standby {
		t.Fatalf("no auto standby after 2 minutes idle: %+v", c.Status())
	}
}

// The motion watchdog stops a running movement after a short telemetry gap, well before the stale limit.
func TestMotionWatchdog(t *testing.T) {
	c := ready(t)
	c.Report(healthy, at(1))
	c.Submit(Intent{Action: "move_base", Confidence: 0.95, Source: Neural}, at(1))
	cmd := c.Next()
	if cmd == nil || cmd.WatchdogMs != 250 {
		t.Fatalf("command without watchdog: %+v", cmd)
	}
	c.Tick(at(1.2))
	if c.Status().State == Stopped {
		t.Fatal("stopped too early")
	}
	c.Tick(at(1.3))
	if st := c.Status(); st.State != Stopped || !strings.Contains(st.StopWhy, "watchdog") {
		t.Fatalf("watchdog did not stop the movement: %+v", st)
	}
	// a non-moving command does not trip it
	c2 := ready(t)
	c2.Report(healthy, at(1))
	c2.Submit(Intent{Action: "speak", Confidence: 0.95, Source: Neural}, at(1))
	c2.Next()
	c2.Tick(at(1.5))
	if c2.Status().State == Stopped {
		t.Fatal("watchdog tripped on speech")
	}
}

func TestEstopChannel(t *testing.T) {
	c := ready(t)
	c.Stop(Estop, "button pressed", at(1))
	if c.Status().State != Stopped {
		t.Fatal("e-stop ignored")
	}
	if err := c.Resume(Estop, at(1.1)); err == nil {
		t.Fatal("e-stop channel resumed the body")
	}
	p := DefaultProfile()
	p.MotionWatchdogSec = 3
	if p.Validate() == nil {
		t.Fatal("watchdog longer than stale limit accepted")
	}
}

// Prompt economy removes prompts but never lets a high-consequence action run without confirmation.
func TestPromptEconomy(t *testing.T) {
	p := DefaultProfile()
	p.DeclineCooldownSec, p.PromptMinConfidence, p.SkipLowConfidencePrompts = 10, 0.6, true
	c, err := New(p, DefaultCatalog(), at(0))
	if err != nil {
		t.Fatal(err)
	}
	c.Report(healthy, at(0))
	if err := c.Resume(Gaze, at(0)); err != nil {
		t.Fatal(err)
	}
	if d := c.Submit(Intent{Action: "look", Confidence: 0.7, Source: Neural}, at(1)); d.Outcome != Ignored {
		t.Fatalf("low-confidence low-consequence decode prompted: %+v", d)
	}
	if d := c.Submit(Intent{Action: "grasp", Confidence: 0.55, Source: Neural}, at(1)); d.Outcome != Ignored {
		t.Fatalf("decode below the prompt threshold prompted: %+v", d)
	}
	d := c.Submit(Intent{Action: "grasp", Confidence: 0.99, Source: Neural}, at(2))
	if d.Outcome != Confirm {
		t.Fatalf("confident high-consequence decode must still be confirmed: %+v", d)
	}
	c.ConfirmPending(d.Pending, false, Gaze, at(3))
	c.Report(healthy, at(5))
	if d := c.Submit(Intent{Action: "grasp", Confidence: 0.99, Source: Neural}, at(5)); d.Outcome != Ignored {
		t.Fatalf("prompted again inside the cooldown: %+v", d)
	}
	if d := c.Submit(Intent{Action: "release", Confidence: 0.99, Source: Neural}, at(5)); d.Outcome != Confirm {
		t.Fatalf("cooldown must apply to the declined action only: %+v", d)
	}
	c.Report(healthy, at(14))
	c.Tick(at(14)) // the release prompt expires and gets its own cooldown
	if d := c.Submit(Intent{Action: "grasp", Confidence: 0.99, Source: Neural}, at(14)); d.Outcome != Confirm {
		t.Fatalf("no prompt after the cooldown ended: %+v", d)
	}
	if c.Next() != nil {
		t.Fatal("a command ran without confirmation")
	}
	p.PromptMinConfidence = 1.5
	if p.Validate() == nil {
		t.Fatal("out-of-range prompt threshold accepted")
	}
}
