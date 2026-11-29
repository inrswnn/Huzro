# Huzro — Android app

An autonomous agent that operates an Android phone the way a person does, plus a **digital twin (User 2.0)** that learns from how
you use your phone. It can run **entirely on the phone**, **entirely through a VPS server**, or **both (hybrid)**.

Workflow: **Understand → Contextualize → Plan → Assess → Govern → Act → Observe → Verify → Learn**.
An attempted action is not a completed action; only verified evidence counts.

## Honest status
- The APK **compiles** (minimum Android 13), and the `core` test suite passes.
- **Not yet tested on a real phone for this version.** Expect per-brand/ROM adjustments (especially itel/Infinix/Tecno, which kill background apps aggressively).
- The server now lives in [`../server`](../server) (Go + SQLite). `SETUP_VPS.md` and part of `SETUP_OLLAMA.md` still describe the
  earlier Python/Docker server, which is not included in this repository.

## Features
**Screen agent**
- Tiered screen perception: accessibility UI structure → on-phone OCR → vision model (only when needed).
- Executors: accessibility service (gestures, typing, screenshots), with **Shizuku** as a fallback (ADB-level `input`/`screencap` commands).
- Every action goes through the PolicyEngine: Auto / Semi-auto / Permission modes + Limit zones. "Send/Pay/Delete" buttons always ask for approval.
- A fast lane without AI for simple commands ("open WA", home, back) and **Skills** (deterministic step sequences: `kirim_wa`, `cek_chat`, `cek_ip`).

**Choice of AI brain** (*Agents* tab): Claude, OpenAI, Gemini, Qwen, OpenRouter, Groq, DeepSeek, xAI, Mistral, Ollama on the phone (Termux),
**My VPS server**, or Custom (OpenAI-compatible). Several can be active at once; if one fails, the next one is used automatically.

**Digital twin (*Memory* tab)**
- **Records**: apps opened, taps, typed text, notifications, periodic screenshots (OCR). Stored encrypted with
  AES-256-GCM (key in the Android Keystore), kept until you delete it, and viewable/searchable/deletable/exportable in the *Activity* tab.
- **Never recorded**: password fields, text containing OTPs/PINs, banking apps, keyboards, and Huzro itself.
- **Learns** (choose where: phone / VPS / API; the app shows the pros and cons of each): routines, procedures, language style,
  preferences and approval habits. Tasks done by the agent are also recorded as habits.
- **Approval rate**: every Approve/Reject answer is learned per action kind. If a routine action is not answered within **2 minutes** and
  its approval rate is **≥ 90%**, the agent approves it by itself. Built-in safeguards (adjustable in Settings): at least 10 data points,
  a maximum of Rp500,000 per action and Rp2,000,000 per day, and the recipient must already be known. Commands that come from external
  content (e.g. an incoming chat) are **never** auto-approved for money. Financial actions are classed as CRITICAL and are never auto-approved.
- Detected **routines** can run automatically; **Autopilot** (optional) replies to chats in your language style while the phone is idle.

**Always on**: foreground service + wake lock + Wi-Fi lock, watchdog, start on boot, and an accessibility service that turns itself
back on (via Shizuku, see `SETUP_SHIZUKU.md`).

**Remote control**: a Telegram bot (on the phone, on the VPS, or hybrid) and a web dashboard on the VPS.

**Look**: monochrome (black/grey/white) *liquid glass*, with a floating overlay orb that shows states
(idle, thinking, working, waiting for permission, success, failure) and a glass panel: Approve/Reject, Pause, Take over, Stop, Record.

## Hybrid architecture
| Part | On the phone | On the VPS (optional) |
|---|---|---|
| AI brain | Your chosen cloud API / Ollama in Termux | Ollama on CPU or GPU, or forwarded to an API (the key stays on the server) |
| Telegram + schedules + queue | Bot from the phone | Bot on the server; schedules keep running; tasks queue while the phone is offline |
| Customer-service knowledge base | — | Upload product/price/FAQ info (txt, md, csv, pdf); used when replying to customers |
| Dashboard & logs | Activity tab in the app | Web dashboard: phone status, screenshots, tasks, schedules, logs, approvals, analytics |

The phone opens an outbound connection to the VPS (WebSocket), so the phone needs no public IP or port forwarding. **If the VPS is down,
the phone keeps working on its own.** Each part can be moved over one at a time.

## Telegram commands
From the phone: `/task <command>` (or send plain text) · `/status` · `/screenshot` · `/stop` · `/pause` · `/resume` · `/logs` · `/rekam on|off` (record)
· `/pelajari` (learn) · `/rutinitas` (routines) · `/approval` · `/autopilot on|off` · `/skills` · `/skill <name> <input>` · `/antrean` (queue)

From the VPS: `/task` · `/status` · `/stop` · `/pause` · `/resume` · `/screenshot` · `/rekam` · `/pelajari` · `/autopilot` · `/jadwal` (schedule) · `/logs`

## Layout
- `core/`: pure Kotlin + tests: Intent Engine, PolicyEngine, Orchestrator, Evidence Ledger, Model Router, ScreenAgentLoop,
  digital twin (`Twin.kt`: PrivacyGuard, ApprovalLearner, TwinLearner).
- `app/`: the Android app (Compose): Home / Activity / Agents / Memory / Settings, overlay orb, accessibility service,
  always-on service, Telegram, VPS bridge, Shizuku, twin recorder and learner.
- `bridge/`, `voice-server/`: skeletons for the voice bridge and voice cloning from the early version (⚠ untested).

## Guides
- `GUIDE.md`: complete step-by-step configuration guide.
- `SETUP_SHIZUKU.md`: Shizuku over Wireless debugging (no PC, no split screen) + an accessibility service that cannot be killed.
- `SETUP_OLLAMA.md`: local models on the phone (Termux) or on a VPS, CPU vs GPU model choices.
- `SETUP_VPS.md`: the earlier Python VPS server (see the note above).

## Build
```
./gradlew :core:test                 # core tests
./gradlew assembleAppDebug           # app/build/outputs/apk/app/debug/
```
JDK 17+ and Android SDK 35. Release signing reads an untracked `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`,
`keyPassword`); without it, release builds are unsigned. Use your own keystore.

## Privacy & security
- API keys are stored in the app's private storage. Twin logs on the phone are encrypted.
- If "Send activity logs to the VPS" is on, a copy of the logs is stored **unencrypted** in the server database.
  Use HTTPS and secure access to your VPS.
- Screen text/screenshots sent for decisions or learning go to the model you choose (the cloud, if that is what you use).
- **Auto** mode can send messages without asking; use Semi-auto/Permission or Limit zones if you always want to be asked.

## Limitations
- Many banking apps block accessibility; they cannot be read or controlled (and are excluded from recording anyway).
- Shizuku without root must be started again after a phone restart (the anti-kill permission already granted stays).
- Answering calls and two-way voice (path B) depend heavily on the ROM; if it fails, the flow falls back to SMS (path A).
- Intended for personal sideloading, not Google Play.
