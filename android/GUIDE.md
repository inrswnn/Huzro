# Huzro — Complete Configuration Guide

Follow it **in order from the top**. Each number = one action. Sections marked ⭐ are required; (optional) sections can be done later.
Target: Android 13+ phone, no root. The phone that acts as the always-on "brain" should ideally be a dedicated phone.

Contents:
- PHASE 1 ⭐ Install the APK
- PHASE 2 ⭐ First-run flow (language, permissions, name, licence)
- PHASE 3 ⭐ Activate the licence
- PHASE 4 ⭐ Anti-kill accessibility + Shizuku
- PHASE 5 ⭐ AI brain (choose a provider)
- PHASE 6 ⭐ Always on (battery & autostart)
- PHASE 7 (optional) Voice & wake word
- PHASE 8 (optional) Digital twin: record & learn
- PHASE 9 (optional) Device tools, approval rate, schedules
- PHASE 10 (optional) Telegram
- PHASE 11 (optional) VPS server + dashboard + knowledge base
- PHASE 12 ⭐ First test
- Quick Settings tile & overlay
- Common problems

---

## PHASE 1 ⭐ Install the APK

1. Copy the Huzro APK to the phone (e.g. the Download folder).
2. Tap the APK file.
3. If "for your security, your phone is not allowed to install unknown apps from this source" appears → tap **Settings** → turn on **Allow from this source** → go back.
4. If **Play Protect** warns you → tap **Install anyway** (or **More details → Install anyway**).
5. Wait until it says **Installed**. (An older version is replaced automatically if it was signed with the same key.)
6. Do not open it from there yet; open it from the Huzro icon on the home screen.

> Updating from a build that used the old package name (`id.nuckelavee.app`): the package and service names changed, so the app
> installs as a new app. Re-enable the accessibility service and notification access for Huzro afterwards.

---

## PHASE 2 ⭐ First-run flow (shown once at the start)

The first time you open it, 4 steps appear. The bar at the top shows progress.

**Step A: Language**
1. Choose a language (English, Indonesia, 中文, ไทย, Русский, Español, Français, हिन्दी). It is marked ✓.
2. Tap **Next**.

**Step B: Permissions** (tap the button on each row; the dot lights up/✓ once granted)
1. **Notifications** → Allow.
2. **Display over other apps** → switch Huzro ON → Back.
3. **Accessibility service** → tap Open → choose **Huzro** → turn it on → (if "Allow restricted settings" appears, first open App info → ⋮ → **Allow restricted settings**) → Back.
4. **Notification access** → tap Open → turn on **Huzro** → Back. (This lets the agent read and **reply to chats straight from notifications**.)
5. **Phone, SMS & contacts** → Allow all.
6. **Calendar** → Allow.
7. **Location** → choose **While using the app** (for 24/7 use, later change it to **Allow all the time** in phone settings).
8. **Microphone** → Allow (for voice commands; can be skipped).
9. **Camera** → Allow (can be skipped).
10. **Ignore battery optimisation** → Allow (important for always-on).
11. Tap **Next**. (Skipped permissions can be granted later; the related features stay off until then.)

**Step C: Name**
1. Enter what you want to be called → **Next**.

**Step D: Terms & Licence**
1. Read the short terms (licence, no spying/illegal use, no decompiling).
2. Continue to **PHASE 3** to activate the licence, then come back here.
3. Tick **"I have read and agree…"**.
4. Tap **Agree & continue**. (The button only becomes active once the licence is active + the box is ticked.)

---

## PHASE 3 ⭐ Activate the licence

Licence keys are signed with the creator's private key; the APK contains only the matching public key (`CREATOR_PUBLIC_KEY` in
`app/src/main/kotlin/id/huzro/app/License.kt`). If you build your own APK, replace that public key with your own and sign keys with
your own private key.

Still in Step D (the Licence screen):
1. Note the **Device ID** (format `XXXX-XXXX-XXXX`). Tap **Copy**.
2. Generate a key for that device ID with the licence generator that belongs to the private key.
3. Go back to Huzro → paste it into the **Licence key** field → tap **Activate**. **Licence active** appears.

> A key is bound to one phone (it cannot be copied to another). Keep the private key safe and never share it. To license another phone, repeat with that phone's device ID.

---

## PHASE 4 ⭐ Anti-kill accessibility + Shizuku

Without this, the phone (especially itel) often kills the accessibility service, and the agent stops. Shizuku (ADB rights without root, without a PC) lets Huzro turn it back on by itself, and acts as a fallback executor.

Open **Settings → Control → Shizuku / wireless ADB**. The detailed guide is in `SETUP_SHIZUKU.md`; in short:
1. Tap **Install Shizuku** → install from the Play Store → open it once and allow its notifications.
2. Turn on **Developer options**: phone settings → About phone → tap **Build number** 7×.
3. Settings → System → Developer options → turn on **Wireless debugging**.
4. In Shizuku tap **Pairing** (a notification appears) → in Wireless debugging tap **Pair device with pairing code** → pull down the Shizuku notification **Enter pairing code** → type the 6 digits → send.
5. In Shizuku tap **Start** → until **Shizuku is running**.
6. Go back to Huzro → **Request permission** → Allow all the time.
7. Tap **Install anti-kill accessibility** → **Success ✓** appears.

> After a phone restart, open Shizuku → **Start** again (no need to pair again), or turn on **Start on boot** in Shizuku if available.

---

## PHASE 5 ⭐ AI brain (choose at least one)

Open the **Agents** tab → scroll to **AI brain**. Choose one path (more than one is fine; the ★ Primary is tried first, the rest are backups).

**Cloud API path (easiest & smartest):**
1. Tap **Add** → choose a provider (Claude / OpenAI / Gemini / Qwen / OpenRouter / Groq / DeepSeek / xAI / Mistral).
2. Paste that provider's **API key**.
3. (Optional) change the model name if needed.
4. Tap **Test** → it should say **OK**. Make it the **★ Primary**.

**Free path on the phone (Ollama/Termux)**: see `SETUP_OLLAMA.md`. In short: install Termux → `pkg install ollama` → `OLLAMA_CONTEXT_LENGTH=8192 ollama serve &` → `ollama pull qwen2.5:3b` → in the app add **Ollama on the phone** (`http://127.0.0.1:11434/v1`, model `qwen2.5:3b`) → **Test**.

**VPS path**: see PHASE 11.

> To read the screen from images (not just structure/text), turn on the **vision** switch on an AI brain that supports images.

---

## PHASE 6 ⭐ Always on (so it runs 24/7)

Settings → **Control**:
1. Turn on **Always-on service**.
2. Turn on **Start automatically when the phone boots** (autostart).
3. (Optional) **Keep screen on** if you want the agent to work with the screen on.

On the phone (important for itel/Infinix/Tecno):
4. **Phone Master / phone manager** → turn off auto-clean → **Auto-start**: allow **Huzro** (and **Shizuku**, **Termux** if used).
5. Phone settings → Apps → Huzro → **Battery** → **Unrestricted**.
6. Set the screen lock to **Swipe**/**None** so the agent can work while the screen is off.

---

## PHASE 7 (optional) Voice & wake word

1. Quick voice commands: on **Home** or in the **overlay** (floating orb), tap the **microphone** icon, then speak.
2. Voice model settings (STT/TTS) and voice cloning are in Settings → **Voice** (requires your own Voice Server; see `voice-server/README.md`). This part is the most experimental.

---

## PHASE 8 (optional) Digital twin: record & learn

**Memory** tab:
1. Turn on **Record** to start logging habits (apps opened, taps, text, notifications, periodic screenshots). Passwords/OTPs/banking apps are **never** recorded.
2. Choose what gets recorded (Settings → Memory).
3. Choose **where learning happens** (phone / VPS / API); the screen shows the pros and cons of each.
4. Tap **Learn** to build a summary of habits/routines/language style from the logs. Detected routines can run automatically.

---

## PHASE 9 (optional) Device tools, approval rate, schedules

**Device tools**: **Agents → Device tools** tab: turn off the tools you do not want (phone, SMS, contacts, calendar, location, web, files, settings, shell, etc.). Tools marked ⚠ need a permission/Shizuku/notification access first.

**Autonomy mode**: **Agents** tab: Auto / Semi-auto / Permission. Semi-auto = important actions ask for permission, and your answers are learned.

**Approval rate & money**: Settings → **Limits**:
1. **Auto-approve from habits** (on by default), **Threshold** 90%, **Minimum examples** 10.
2. **Money limit per action** Rp500,000, **per day** Rp2,000,000 (change as you like).
3. **Require fingerprint/PIN for money actions**: turn on if you want every money action verified (it cannot be auto-approved).
4. **Apps off-limits to automation** (e.g. `com.bank.app`) and limit zones are also here.

**Local schedules**: via commands ("remind me in 30 minutes…", "every day at 8 open IG and…") or the `schedule.add` tool.

---

## PHASE 10 (optional) Telegram

Settings → **Control → Telegram**:
1. Create a bot with @BotFather → copy the token.
2. Paste the **Bot token** → **Save**.
3. Choose where the bot runs: **PHONE** (from the phone) / **VPS** / **Hybrid**.
4. Send **/start** to the bot → the owner's chat ID is filled in automatically.
5. Commands: `/task`, `/status`, `/screenshot`, `/stop`, `/pause`, `/resume`, `/rekam` (record), `/pelajari` (learn), `/autopilot`, `/skills`, `/antrean` (queue).

> Do not use one bot token on the phone and the VPS at the same time. If the bot already runs on the VPS, choose **VPS** mode.

---

## PHASE 11 (optional) VPS server + dashboard + knowledge base

The current server is the Go server in `../server` (see the root `README.md` and `server/deploy/install.sh`). `SETUP_VPS.md` covers
the earlier Python server. In short:
1. Run the server on the VPS with a long random token (`openssl rand -hex 24`).
2. Open the server's port and open the dashboard in a browser (enter the token).
3. In the app: Settings → Control → **VPS server** → enter the server address + token → **Test** → **Connect to VPS**.
4. (Optional) turn on **Send activity logs to the VPS** and **Use the customer-service knowledge base from the VPS**; upload product/price info on the dashboard → Knowledge Base.

---

## PHASE 12 ⭐ First test

1. **Home** tab → type a simple command: **"open WhatsApp"** → **Run**. WhatsApp should open.
2. Try a tool: **"where am I right now?"** (uses location) or **"what was the last SMS?"**.
3. Try an action that needs permission: **"call 08xxxx"** → a permission request appears (in the app, a notification and the overlay). Approve/Reject.
4. Try replying to a chat: when a chat comes in, ask **"reply to chat X: ..."** → if it arrived as a notification, the agent replies without opening the app.

---

## Quick Settings tile & overlay
- Pull down Quick Settings → **Edit** → add the **Huzro** tile to show/hide the orb or trigger an **emergency STOP** while the agent is working.
- Floating orb: drag to move (it snaps to the edge), tap for the panel (command, mic, answer questions, Pause/Stop/Take over).

## Common problems
| Symptom | Fix |
|---|---|
| "Agree & continue" button disabled at the start | The licence is not active yet or the terms box is not ticked (PHASE 3) |
| "Invalid licence key" | The device ID in the generator differs from the one in the app; copy it again exactly |
| Accessibility turns itself off | Install anti-kill (PHASE 4); make sure Shizuku is running |
| Agent stops when the screen is off / the phone is idle | PHASE 6 (unrestricted battery + autostart + Phone Master) |
| "AI brain unreachable" | Wrong API key / quota used up, or Ollama/VPS not running |
| Agent is slow | Use a cloud AI brain as the ★ Primary; phone models are inherently slow |
| A ⚠ tool does not work | Grant the related permission / start Shizuku / enable notification access |

---
⚠️ **Honest note:** the app builds and passes its internal tests, but it **has not been tested on a real phone** yet. If a screen errors out or behaves oddly, please open an issue with a screenshot.
