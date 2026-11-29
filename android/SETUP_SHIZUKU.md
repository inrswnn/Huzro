# Shizuku / wireless ADB (no PC, no split screen)

**What it does for Huzro:**
1. **Accessibility that cannot be killed**: the phone's system (especially itel/Infinix/Tecno) often kills the accessibility service. With a
   permission granted through Shizuku, Huzro turns it back on by itself within a few seconds.
2. **Fallback executor**: while accessibility is off, the agent can still tap, swipe, type, open apps
   and take screenshots through ADB-level commands.

Requires: Android 11+ (Huzro itself needs Android 13+) and **Wi-Fi** (Wireless debugging only works on Wi-Fi; Wi-Fi without
internet is fine, e.g. another phone's hotspot).

---

## Step 1: Install Shizuku
Huzro app → **Settings → Control → Shizuku / wireless ADB** → tap **Install Shizuku** (opens the Play Store).
Once installed, open Shizuku once and **allow notifications** (required for pairing).

## Step 2: Turn on Developer options
**Phone settings → About phone** → tap **Build number** 7 times until "You are now a developer" appears.
(On itel it may also be under *Settings → About phone → Version*.)

## Step 3: Turn on Wireless debugging
**Settings → System → Developer options** → turn on **Wireless debugging** → **Allow** for this Wi-Fi network.

## Step 4: Pair through the notification
1. Open **Shizuku** → under *Start via Wireless debugging* tap **Pairing**. Shizuku posts a "Pairing" notification.
2. Go back to **Developer options → Wireless debugging** → tap **Pair device with pairing code**. A **6-digit code** appears.
3. **Pull down the notification shade** (keep the code visible) → in the Shizuku notification tap **Enter pairing code** → type
   the 6 digits → send. "Pairing successful" appears.

No split screen needed: the code is typed straight from the notification shade.

## Step 5: Start
Go back to Shizuku → tap **Start** (under *Start via Wireless debugging*). Wait until it says **Shizuku is running**.

## Step 6: Allow Huzro
Huzro app → **Settings → Control → Shizuku / wireless ADB**:
1. Tap **Request permission** → **Allow all the time**.
2. Tap **Install anti-kill accessibility** → it should show **Success ✓**.

This anti-kill permission is **stored permanently** (it survives restarts and APK updates) and is only lost when the app is uninstalled.
So even if Shizuku stops later, accessibility is still turned back on automatically.

## Step 7: Keep Shizuku from being killed
- **itel/Infinix/Tecno**: open **Phone Master** → turn off auto-clean, then under *Auto-start* allow **Shizuku** and **Huzro**.
- **Settings → Apps → Shizuku → Battery** → *Unrestricted*.

---

## After a phone restart
Shizuku without root stops on every restart. Pick one:
- Open Shizuku → **Start** again (no need to pair again; Wi-Fi + Wireless debugging must be on).
- Or in **Shizuku settings** turn on **Start on boot** if available (Shizuku 13.6+ on Android 13+): Shizuku waits for Wi-Fi and
  starts by itself.

Still works without Shizuku: the anti-kill accessibility (its permission is permanent). Needs Shizuku running: the fallback executor.

## Alternative: from a PC (once)
If you would rather not use Shizuku, connect the phone to a PC with USB debugging and run:
```
adb shell pm grant id.huzro.app android.permission.WRITE_SECURE_SETTINGS
```
This grants the same anti-kill accessibility (without the fallback executor).

## Common problems
| Symptom | Fix |
|---|---|
| Pairing notification does not appear | Allow notifications for Shizuku (Settings → Apps → Shizuku → Notifications) |
| "Pairing failed" | The code expired; tap *Pair device with pairing code* again and type the new code quickly |
| Wireless debugging turns itself off | It needs a Wi-Fi connection; turn Wireless debugging off and on again |
| **Request permission** button is greyed out | Shizuku is not *running* yet; repeat Step 5 |
| **Install anti-kill accessibility** fails | Make sure Huzro's Shizuku permission is *Allow all the time*, then try again |
| Accessibility stays off | Open Settings → Accessibility → Huzro → turn it on once manually; if blocked, open App info → ⋮ → *Allow restricted settings* |

Security: Wireless debugging gives ADB-level access to the phone. Do not pair devices you do not recognise, and
avoid turning it on over public Wi-Fi.
