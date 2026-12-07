# Artificial Embodiment

An assistive artificial body for people with severe neurological impairment (for example after stroke): the person's
neural or alternative input drives an avatar, robotic arm, telepresence base or humanoid, and the body returns what it
senses. Huzro keeps the person's embodiment profile and audit log and runs the intent and safety layer between the
input channels and the body. Motor control stays in the body's own controller.

It does not claim to cure stroke, restore the biological body or transfer consciousness.

| Path | What it is |
|---|---|
| [`paper/artificial_embodiment.pdf`](paper/artificial_embodiment.pdf) | The paper (v7): evidence review to Dec 2026, architecture, standards and regulation (incl. Indonesia), reference implementation, simulation, a preregistered replay of a real EEG decoder and its follow-ups, and the Indonesian device rules read from Permenkes 5/2026 and Kepmenkes 951/2026 |
| [`../../server/embodiment/`](../../server/embodiment/) | The intent and safety layer (Go, no dependencies) and its tests |
| [`../../server/embodiment_api.go`](../../server/embodiment_api.go) | HTTP interface at `/api/embodiment` |
| [`../../server/embodiment/cmd/embsim/`](../../server/embodiment/cmd/embsim/) | Simulation of a noisy decoder against three policies |
| [`results/embsim.json`](results/embsim.json) | Simulation results (40 runs per setting) |
| [`../../server/embodiment/adapter/`](../../server/embodiment/adapter/) | Reference body adapter: telemetry, next command, local watchdog, halt; with a kinematic stand-in body |
| [`realdata/`](realdata/) | Real-EEG replay: `PREREG.md` (written before decoding), `decode.py`, `analyze.py`, per-subject decoder events, `replay.json`, `summary.json` |
| [`../../server/embodiment/cmd/embreplay/`](../../server/embodiment/cmd/embreplay/) | Replays decoder events through the controller and the baselines |

## What the layer enforces

- High-consequence actions (grasp, release, hand over, open a door, call for help) always wait for the user's
  confirmation on a designated channel (default gaze or switch), however confident the decoder is; 5 s window.
- Standby mode: decoded intents are ignored until the user arms the body with two confirmations within 2 s; back to
  standby after 15 s unused or 120 s idle. Any channel, including a caregiver, can put the body in standby.
- Low-confidence intents are confirmed (below 0.8) or ignored with a request to repeat (below 0.5).
- Safe stop on reported signal quality below 0.6, sensor failure, fault, failed command, or telemetry older than the
  stale limit (default 2 s). While a movement runs, a telemetry gap over 0.25 s stops it (each movement command
  carries `watchdog_ms` so the body can enforce it locally). A physical e-stop is its own channel. The body starts in
  safe stop and only the user can resume it.
- Low battery: reduced mode. High-consequence movement is off, but speaking and calling for help still work.
- Speed and force caps, workspace limits, one movement at a time.
- A caregiver can always stop, but cannot resume, confirm or change the profile; starting actions is off unless the
  user allows it, and caregiver-started actions still need the user's confirmation.
- Every decision goes to a hash-chained audit log, stored per account and continued across restarts.
- Each input device has its own key (`X-Huzro-Channel-Key`); the server stores only its hash. The account token alone
  cannot submit intents, confirm, arm or resume. Stop and standby need no device key.
- Profile and audit entries are sealed with AES-256-GCM (`DATA_KEY`, or a generated `embodiment.key` with owner-only
  permissions). Audit entries older than `EMBODIMENT_RETENTION_DAYS` (default 365), or than the `retention_days` the
  user sets in their own profile, are deleted, keeping an anchor hash so the rest of the chain still verifies.

## API (all routes need the account token; also under `/api/v1/`; actions also need the device key of their channel)

| Route | Use |
|---|---|
| `GET /api/embodiment` | State, profile and action catalogue |
| `POST /api/embodiment/channels` | `{"channel": "gaze", "label": "tablet"}`: issues a device key, shown once |
| `GET /api/embodiment/channels`, `DELETE /api/embodiment/channels/{channel}` | List or revoke device keys |
| `PUT /api/embodiment/profile` | `{"source": "gaze", "profile": {...}}`: user channels only; stops the body first |
| `POST /api/embodiment/telemetry` | `{"signal_quality": 0.9, "sensors_ok": true, "battery": 0.8, "fault": ""}` every ≤250 ms |
| `POST /api/embodiment/resume` | `{"source": "gaze"}` |
| `POST /api/embodiment/arm` | `{"source": "gaze"}`: 202 after the first confirmation, 200 when armed |
| `POST /api/embodiment/standby` | `{"source": "caregiver", "reason": "night"}`: always accepted |
| `POST /api/embodiment/intent` | `{"action": "grasp", "confidence": 0.93, "source": "neural", "target": [x,y,z]}` |
| `POST /api/embodiment/confirm/{id}` | `{"yes": true, "source": "switch"}` |
| `POST /api/embodiment/stop` | `{"source": "caregiver", "reason": "..."}`: always accepted |
| `GET /api/embodiment/next` | Body adapter: next command, or 204 |
| `POST /api/embodiment/done/{id}` | Body adapter: `{"ok": true}`; a failure stops the body |
| `GET /api/embodiment/audit?n=200` | Audit entries and whether the stored chain verifies |

## Rerun

```bash
cd server
go test ./embodiment/ -run . -v
go test . -run Embodiment -v
go run ./embodiment/cmd/embsim -out ../research/embodiment/results/embsim.json

# real-EEG replay (downloads PhysioNet EEGMMIDB, about 1.1 GB for the five runs used, then about 1-2 h on 2 cores)
cd ../research/embodiment/realdata
python3 decode.py /path/to/eegdata events
cd ../../../server && go run ./embodiment/cmd/embreplay -in ../research/embodiment/realdata/events -out ../research/embodiment/realdata/replay.json
cd ../research/embodiment/realdata && python3 analyze.py events replay.json summary.json
```

## Main simulation results

Confirmation-channel false-positive rates are published values (implanted ECoG click 0.029 and 0.101/min; EEG brain
switch 1.2/min); the night test uses 245 spurious decodes per hour, as measured for a daytime decoder at night.

- Daytime, decoder accuracy 0.9: unintended high-consequence actions 92.9 per 1000 commands (direct), 46.5
  (confidence threshold only), 0.7 with the layer, at 0.8 extra user inputs per command.
- 8-hour night: armed all night, about 300 to 420 unintended actions; in standby, 0 to 0.03 with an implanted
  confirmation channel, but about 25 with an EEG switch. An EEG switch alone is not adequate for arming.
- Signal loss: nothing executed when the decoder reports it; 0.37 (2 s stale limit) or 0.15 (0.5 s) noisy decodes per
  silent 3 s loss. The 0.25 s motion watchdog limits uncommanded travel to about 7.5 cm at 0.25 m/s.

These are simulations with assumed decoder and user parameters, not results from any decoder, patient or robot.

## Real-EEG replay (preregistered)

PhysioNet EEG Motor Movement/Imagery Dataset, 105 healthy volunteers; per-subject CSP+LDA decoder (median 3-class
accuracy 0.57), used asynchronously on imagery and rest runs. Confirmation channel simulated at published rates.

- H1 supported: unintended high-consequence executions, median 2.82/min (direct) vs 0.035/min (controller); lower in
  all 101 subjects with a difference; Holm p = 2.7e-18; pooled reduction 98.8%.
- H2 supported: at rest, 0.98 actions/min armed vs 0 in standby (104 of 105 subjects at zero); Holm p = 1.3e-16.
- Completion of cued commands equal to direct execution (median 0.533), at 2.2 confirmation prompts per completed
  command. With an EEG switch: 2.7 times more unintended high-consequence executions and 2.8 false arms per hour.

Healthy volunteers and non-invasive EEG, not patients; the second channel is simulated. See `realdata/PREREG.md`.

Follow-up studies (each preregistered before it was run):
- **Robustness** (`realdata/PREREG_robustness.md`): with a Riemannian decoder instead of CSP, H1 and H2 hold again;
  H1 also holds under every changed user or channel assumption. Residual risk scales with mistaken confirmations.
- **Prompt economy** (`realdata/PREREG_economy.md`): three optional settings that only remove prompts (decline
  cooldown, prompt threshold, no prompts for low-confidence low-consequence decodes). On the development half, no
  setting cut prompts without also cutting completed commands by more than 5%, so the default stands and the test half
  was left untouched. Prompts carry intended commands; the burden must be lowered at the decoder or the gesture.
- **Night** (`realdata/PREREG_night.md`): a real decoder run over whole-night sleep EEG (Sleep-EDF), replayed armed and
  in standby.
- **Threat model**: [`THREAT_MODEL.md`](THREAT_MODEL.md).

## Known gaps

- Device keys are software secrets; a compromised device holds a valid key. Once a confirmation-capable key exists,
  new keys need that device, but the account token can still revoke keys and re-enrol (visible, audited, stops the
  body). Hardware-backed keys and rotation are not implemented.
- The layer has been tested by simulation and replay only: no implanted decoder, real confirmation channel, patient or
  physical robot.
- No independent audit.
