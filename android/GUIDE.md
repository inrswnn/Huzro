# Huzro — Complete Configuration Guide

Follow it **in order from the top**. Each number = one action. Sections marked ⭐ are required; (optional) sections can be done later.
Target: Android 13+ phone, no root. The phone that acts as the always-on "brain" should ideally be a dedicated phone.

Contents:
- PHASE 1 ⭐ Install the APK
- PHASE 2 ⭐ First-run flow (language, permissions, name, terms)
- PHASE 3 ⭐ Anti-kill accessibility + Shizuku
- PHASE 4 ⭐ AI brain (choose a provider)
- PHASE 5 ⭐ Always on (battery & autostart)
- PHASE 6 (optional) Voice & wake word
- PHASE 7 (optional) Digital twin: record & learn
- PHASE 8 (optional) Device tools, approval rate, schedules
- PHASE 9 (optional) Telegram
- PHASE 10 (optional) VPS server + dashboard + knowledge base
- PHASE 11 ⭐ First test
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

Zuro, the green guide, walks you through 4 steps. The bar at the top shows progress.

**Step A: Welcome & language**
1. Choose **English** or **Bahasa Indonesia** (the phone's language is picked by default; you can change it later in Settings → Display).
2. Tap **Next**.

**Step B: Name**
1. Enter what you want to be called → **Next**.

**Step C: Permissions** (tap the green button on each row; the dot turns green ✓ once granted)

*Needed*
1. **Accessibility service** → tap Open → choose **Huzro** → turn it on → Back.
   The switch is greyed out? Android locks it for apps installed from a file. Tap **Open App info** on the help card →
   ⋮ (top right) → **Allow restricted settings** → confirm with your PIN → come back and turn Accessibility on.
2. **Notifications** → Allow.
3. **Display over other apps** → switch Huzro ON → Back.
4. **Ignore battery optimisation** → Allow (important for always-on).

*Optional*
5. **Notification access** → tap Open → turn on **Huzro** → Back. (This lets the agent read and **reply to chats straight from notifications**.)
6. **Phone, SMS & contacts** → Allow all.
7. **Calendar** → Allow.
8. **Location** → choose **While using the app**.
9. **Microphone** → Allow (for voice commands).
10. **Camera** → Allow.
11. Tap **Next**. (Skipped permissions can be granted later; the related features stay off until then.)

**Step D: Terms**
1. Read the short terms.
2. Tick **"I have read and agree…"**.
3. Tap **Agree & continue**.

---

## PHASE 3 ⭐ Anti-kill accessibility + Shizuku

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

## PHASE 4 ⭐ AI brain (choose at least one)

Open the **Agents** tab → scroll to **AI brain**. Choose one path (more than one is fine; the ★ Primary is tried first, the rest are backups).

**Cloud API path (easiest & smartest):**
1. Tap **Add** → choose a provider (Claude / OpenAI / Gemini / Qwen / OpenRouter / Groq / DeepSeek / xAI / Mistral).
2. Paste that provider's **API key**.
3. (Optional) change the model name if needed.
4. Tap **Test** → it should say **OK**. Make it the **★ Primary**.

**Free path on the phone (Ollama/Termux)**: see `SETUP_OLLAMA.md`. In short: install Termux → `pkg install ollama` → `OLLAMA_CONTEXT_LENGTH=8192 ollama serve &` → `ollama pull qwen2.5:3b` → in the app add **Ollama on the phone** (`http://127.0.0.1:11434/v1`, model `qwen2.5:3b`) → **Test**.

**VPS path**: see PHASE 10.

> To read the screen from images (not just structure/text), turn on the **vision** switch on an AI brain that supports images.

---

## PHASE 5 ⭐ Always on (so it runs 24/7)

Settings → **Control**:
1. Turn on **Always-on service**.
2. Turn on **Start automatically when the phone boots** (autostart).
3. (Optional) **Keep screen on** if you want the agent to work with the screen on.

On the phone (important for itel/Infinix/Tecno):
4. **Phone Master / phone manager** → turn off auto-clean → **Auto-start**: allow **Huzro** (and **Shizuku**, **Termux** if used).
5. Phone settings → Apps → Huzro → **Battery** → **Unrestricted**.
6. Set the screen lock to **Swipe**/**None** so the agent can work while the screen is off.

---

## PHASE 6 (optional) Voice & wake word

1. Quick voice commands: on **Home** or in the **overlay** (floating orb), tap the **microphone** icon, then speak.
2. Voice model settings (STT/TTS) and voice cloning are in Settings → **Voice** (requires your own Voice Server; see `voice-server/README.md`). This part is the most experimental.

---

## PHASE 7 (optional) Digital twin: record & learn

**Memory** tab:
1. Turn on **Record** to start logging habits (apps opened, taps, text, notifications, periodic screenshots). Passwords/OTPs/banking apps are **never** recorded.
2. Choose what gets recorded (Settings → Memory).
3. Choose **where learning happens** (phone / VPS / API); the screen shows the pros and cons of each.
4. Tap **Learn** to build a summary of habits/routines/language style from the logs. Detected routines can run automatically.

---

## PHASE 7b (optional) Customer replies 24/7 and using other apps

**Auto-reply to customers** (WhatsApp, WA Business, Shopee, Tokopedia, TikTok Shop and other chat apps):
1. **Memory** tab → **Auto-reply to customers 24/7** → turn on **Auto-reply to chats**.
2. Tap the apps Huzro should answer (green = on). Only apps installed on the phone are shown.
3. Make sure **Notification access** and **Exempt from battery saver** show as done. On Xiaomi, Oppo, Vivo and Samsung, also set Huzro's battery to "No restrictions" and lock it in Recent apps.
4. When a chat arrives, Huzro waits until you're not using the phone, pauses 20 to 90 seconds like a person, opens the app, reads the conversation and drafts a reply in your style.
5. Choose **How replies are sent**: **Follow main setting**, **Ask me first** (each reply waits for your approval on the phone or in Telegram) or **Automatic** (plain replies go right away; Huzro still asks when a reply mentions money, prices, discounts, refunds, shipping, codes, links or long numbers). Send limits per app (Settings → Limits) still apply against bans.
6. **Stop all** (or the Stop button on Home, or /stop in Telegram) cancels the running reply and drops every waiting message.

**Goals in other apps** (no API needed): type a goal like "open Gemini, make a picture of a coffee shop logo, save it to the gallery". Huzro reads the screen, waits for slow apps (up to 30 seconds per wait, repeated until the result shows), then saves it with the app's own button. Posting it anywhere asks you first.

## PHASE 8 (optional) Device tools, approval rate, schedules

**Device tools**: **Agents → Device tools** tab: turn off the tools you do not want (phone, SMS, contacts, calendar, location, web, files, settings, shell, etc.). Tools marked ⚠ need a permission/Shizuku/notification access first.

**Ask me first or automatic** (Agents tab): one main switch for all of Huzro, plus a choice per feature (**Customer replies**, **Posting**, **Your commands in apps** such as making a picture in Gemini, **Schedules & routines**): Follow main setting, Ask me first, or Automatic. Even in Automatic, Huzro always asks before it:
- pays, buys or moves money;
- deletes anything;
- touches passwords, personal data, permissions or account settings, or does anything that can't be undone;
- sends text with a link, a long number, a code/OTP/PIN, or words about transfers and payments, or text over 2000 characters;
- acts because of someone else's message, other than a plain customer reply (customer replies also ask when they mention prices, discounts, refunds or shipping, are over 600 characters, or come from an app you didn't switch on).
Autonomy **Permission** always asks, whatever you choose here.

**Autonomy mode**: **Agents** tab: Auto / Semi-auto / Permission. Semi-auto = important actions ask for permission, and your answers are learned.

**Approval rate & money**: Settings → **Limits**:
1. **Auto-approve from habits** (on by default), **Threshold** 90%, **Minimum examples** 10.
2. **Money limit per action** Rp500,000, **per day** Rp2,000,000 (change as you like).
3. **Require fingerprint/PIN for money actions**: turn on if you want every money action verified (it cannot be auto-approved).
4. **Apps off-limits to automation** (e.g. `com.bank.app`) and limit zones are also here.

**Local schedules**: via commands ("remind me in 30 minutes…", "every day at 8 open IG and…") or the `schedule.add` tool.

---

## PHASE 9 (optional) Telegram

Settings → **Control → Telegram**:
1. Create a bot with @BotFather → copy the token.
2. Paste the **Bot token** → **Save**.
3. Choose where the bot runs: **PHONE** (from the phone) / **VPS** / **Hybrid**.
4. The Telegram card shows a one-time code. Send **/start CODE** (for example `/start 482913`) to the bot from your own private chat → your chat is linked. A bare `/start`, or a message from any other chat, is ignored.
5. Commands: `/task`, `/status`, `/screenshot`, `/stop`, `/pause`, `/resume`, `/rekam` (record), `/pelajari` (learn), `/autopilot`, `/skills`, `/antrean` (queue).

> Do not use one bot token on the phone and the VPS at the same time. If the bot already runs on the VPS, choose **VPS** mode.

---

## PHASE 10 (optional) VPS server + dashboard + knowledge base

The current server is the Go server in `../server` (see the root `README.md` and `server/deploy/install.sh`). `SETUP_VPS.md` covers
the earlier Python server. In short:
1. Run the server on the VPS with a long random token (`openssl rand -hex 24`).
2. Open the server's port and open the dashboard in a browser (enter the token).
3. In the app: Settings → Control → **VPS server** → enter the server address + token → **Test** → **Connect to VPS**.
4. (Optional) turn on **Send activity logs to the VPS** and **Use the customer-service knowledge base from the VPS**; upload product/price info on the dashboard → Knowledge Base.

---

## PHASE 11 ⭐ First test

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
| "Agree & continue" does nothing | Tick the terms box first |
| Accessibility turns itself off | Install anti-kill (PHASE 3); make sure Shizuku is running |
| Agent stops when the screen is off / the phone is idle | PHASE 5 (unrestricted battery + autostart + Phone Master) |
| "AI brain unreachable" | Wrong API key / quota used up, or Ollama/VPS not running |
| Agent is slow | Use a cloud AI brain as the ★ Primary; phone models are inherently slow |
| A ⚠ tool does not work | Grant the related permission / start Shizuku / enable notification access |

---
⚠️ **Honest note:** the app builds and passes its internal tests, but it **has not been tested on a real phone** yet. If a screen errors out or behaves oddly, please open an issue with a screenshot.
