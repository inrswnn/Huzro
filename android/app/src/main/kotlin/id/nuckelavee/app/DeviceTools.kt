package id.nuckelavee.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.telecom.TelecomManager
import android.text.Html
import android.view.KeyEvent
import id.nuckelavee.core.ActionKind
import id.nuckelavee.core.Certainty
import id.nuckelavee.core.MemoryTools
import id.nuckelavee.core.MemoryType
import id.nuckelavee.core.Privacy
import id.nuckelavee.core.Trade
import id.nuckelavee.core.TradeMode
import id.nuckelavee.core.TradeRejected
import id.nuckelavee.core.TradeSide
import id.nuckelavee.core.TradeStatus
import id.nuckelavee.core.ExecResult
import id.nuckelavee.core.PrivacyGuard
import id.nuckelavee.core.Risk
import id.nuckelavee.core.SecretFilter
import id.nuckelavee.core.Step
import id.nuckelavee.core.ToolOutcome
import id.nuckelavee.core.ToolParam
import id.nuckelavee.core.ToolSpec
import id.nuckelavee.core.VoiceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Satu tool perangkat: spesifikasi untuk model + syarat (izin/Shizuku/akses notifikasi) + implementasi. */
class DeviceTool(
    val spec: ToolSpec,
    val perms: List<String> = emptyList(),
    val shizuku: Boolean = false,
    val notifAccess: Boolean = false,
    val run: suspend (Context, Map<String, String>) -> ToolOutcome,
)

/**
 * Katalog tool perangkat Huzro — gabungan kapabilitas CellClaw (33 tool) dan Mika (web, shell, berkas),
 * disesuaikan untuk HP tanpa root: API Android resmi, aksesibilitas, akses notifikasi, dan Shizuku (hak ADB) bila ada.
 */
object DeviceTools {
    /** Keluaran per langkah (step.id) — dibaca loop agen untuk dimasukkan ke riwayat sebagai HASIL. */
    val outputs = ConcurrentHashMap<String, ToolOutcome>()
    private const val PREF_OFF = "tools_off"

    private fun ok(s: String) = ToolOutcome(true, s)
    private fun fail(s: String) = ToolOutcome(false, s)
    private val dt get() = SimpleDateFormat("EEE dd/MM HH:mm", Locale("id", "ID"))
    private fun p(name: String, desc: String, required: Boolean = false) = ToolParam(name, desc, required)

    // ------------------------------------------------------------------ katalog
    val ALL: List<DeviceTool> by lazy {
        listOf(
            // ---------- info & status (READ) ----------
            DeviceTool(ToolSpec("device.status", "Current time/date, battery, network, storage, RAM, volume, brightness, silent mode")) { c, _ -> deviceStatus(c) },
            DeviceTool(ToolSpec("location.get", "Current phone location: coordinates, approximate address, map link", environment = "location"),
                perms = listOf(Manifest.permission.ACCESS_COARSE_LOCATION)) { c, _ -> location(c) },
            DeviceTool(ToolSpec("sensor.read", "Read a sensor once", listOf(p("type", "light|pressure|proximity|accelerometer|gyroscope|magnetic|humidity|temperature|gravity", true)), environment = "sensors")) { c, a -> sensor(c, a["type"].orEmpty()) },
            DeviceTool(ToolSpec("apps.list", "Installed apps (name & package)", listOf(p("query", "filter by name, optional")), environment = "apps")) { c, a -> appsList(c, a["query"]) },

            // ---------- komunikasi ----------
            DeviceTool(ToolSpec("sms.read", "Read the latest incoming SMS (OTP codes hidden)", listOf(p("limit", "count, default 10"), p("from", "filter by sender number/name")), environment = "sms"),
                perms = listOf(Manifest.permission.READ_SMS)) { c, a -> smsRead(c, a) },
            DeviceTool(ToolSpec("calllog.read", "Call history (incoming/outgoing/missed)", listOf(p("limit", "count, default 10")), environment = "phone"),
                perms = listOf(Manifest.permission.READ_CALL_LOG)) { c, a -> callLog(c, a) },
            DeviceTool(ToolSpec("phone.call", "Call a number (starts a voice call)", listOf(p("number", "destination number", true)), ActionKind.SEND, "phone", counterpartyParam = "number"),
                perms = listOf(Manifest.permission.CALL_PHONE)) { c, a -> call(c, a["number"].orEmpty()) },
            DeviceTool(ToolSpec("phone.end", "End the current call", effect = ActionKind.CONFIGURE, environment = "phone"),
                perms = listOf(Manifest.permission.ANSWER_PHONE_CALLS)) { c, _ -> endCall(c) },
            DeviceTool(ToolSpec("wa.open", "Open a WhatsApp chat to a number with the message prefilled (you still need to tap Send on screen)",
                listOf(p("phone", "number, 08xx or 62xx", true), p("text", "message to prefill"), p("business", "true for WhatsApp Business")), ActionKind.NAVIGATE, "whatsapp")) { c, a -> waOpen(c, a) },
            DeviceTool(ToolSpec("email.compose", "Open the email composer with recipient/subject/body prefilled (you still need to tap Send)",
                listOf(p("to", "email address", true), p("subject", ""), p("body", "")), ActionKind.NAVIGATE, "email")) { c, a -> email(c, a) },

            // ---------- kontak & kalender ----------
            DeviceTool(ToolSpec("contacts.search", "Search contacts (name or number)", listOf(p("query", "name/number", true)), environment = "contacts"),
                perms = listOf(Manifest.permission.READ_CONTACTS)) { c, a -> contactsSearch(c, a["query"].orEmpty()) },
            DeviceTool(ToolSpec("contacts.add", "Save a new contact", listOf(p("name", "", true), p("number", "", true)), ActionKind.CONFIGURE, "contacts", counterpartyParam = "name"),
                perms = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)) { c, a -> contactsAdd(c, a["name"].orEmpty(), a["number"].orEmpty()) },
            DeviceTool(ToolSpec("calendar.list", "Upcoming calendar events", listOf(p("days", "how many days ahead, default 7")), environment = "calendar"),
                perms = listOf(Manifest.permission.READ_CALENDAR)) { c, a -> calendarList(c, a) },
            DeviceTool(ToolSpec("calendar.add", "Add a calendar event",
                listOf(p("title", "", true), p("start", "\"YYYY-MM-DD HH:mm\", \"HH:mm\" or \"+2h\"", true), p("end", "same format, default +1 hour"), p("location", ""), p("description", "")),
                ActionKind.CONFIGURE, "calendar"),
                perms = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) { c, a -> calendarAdd(c, a) },
            DeviceTool(ToolSpec("alarm.set", "Set an alarm in the Clock app", listOf(p("time", "HH:mm", true), p("label", "")), ActionKind.CONFIGURE, "alarm")) { c, a -> alarm(c, a) },
            DeviceTool(ToolSpec("timer.set", "Set a timer", listOf(p("seconds", "duration in seconds", true), p("label", "")), ActionKind.CONFIGURE, "alarm")) { c, a -> timer(c, a) },

            // ---------- notifikasi (akses notifikasi) ----------
            DeviceTool(ToolSpec("notif.list", "Active notifications (id N1, N2…; shows whether they can be replied to)", listOf(p("app", "filter by app, optional")), environment = "notifications"),
                notifAccess = true) { _, a -> notifList(a["app"]) },
            DeviceTool(ToolSpec("notif.reply", "Reply directly from a notification without opening the app",
                listOf(p("id", "id from notif.list", true), p("text", "reply text", true), p("to", "sender name (for confirmation)")), ActionKind.SEND, "notifications", counterpartyParam = "to"),
                notifAccess = true) { c, a -> notifKey(a["id"])?.let { ok(NuckelaveeNotificationListener.reply(c, it, a["text"].orEmpty())) } ?: notifGone() },
            DeviceTool(ToolSpec("notif.open", "Open a notification (like tapping it)", listOf(p("id", "", true)), ActionKind.NAVIGATE, "notifications"),
                notifAccess = true) { _, a -> notifKey(a["id"])?.let { ok(NuckelaveeNotificationListener.open(it)) } ?: notifGone() },
            DeviceTool(ToolSpec("notif.action", "Press an action button on a notification (e.g. Mark as read)", listOf(p("id", "", true), p("title", "button title", true)), ActionKind.SEND, "notifications"),
                notifAccess = true) { c, a -> notifKey(a["id"])?.let { ok(NuckelaveeNotificationListener.tapAction(c, it, a["title"].orEmpty())) } ?: notifGone() },
            DeviceTool(ToolSpec("notif.dismiss", "Dismiss a notification from the panel", listOf(p("id", "", true)), ActionKind.NAVIGATE, "notifications"),
                notifAccess = true) { _, a -> notifKey(a["id"])?.let { ok(NuckelaveeNotificationListener.dismiss(it)) } ?: notifGone() },

            // ---------- web & navigasi ----------
            DeviceTool(ToolSpec("web.search", "Search the internet, return title+link+snippet", listOf(p("query", "", true)), environment = "web")) { _, a -> webSearch(a["query"].orEmpty()) },
            DeviceTool(ToolSpec("web.fetch", "Fetch the text content of a web page", listOf(p("url", "http/https", true)), environment = "web")) { _, a -> webFetch(a["url"].orEmpty()) },
            DeviceTool(ToolSpec("browser.open", "Open a URL in the browser", listOf(p("url", "", true)), ActionKind.NAVIGATE, "browser")) { c, a -> browser(c, a["url"].orEmpty()) },
            DeviceTool(ToolSpec("maps.open", "Search a place or start navigation in the maps app", listOf(p("query", "place/address", true), p("mode", "search|navigate")), ActionKind.NAVIGATE, "maps")) { c, a -> maps(c, a) },
            DeviceTool(ToolSpec("settings.open", "Open a Settings page",
                listOf(p("page", "wifi|internet|bluetooth|display|sound|volume|battery|apps|app|location|accessibility|developer|date|nfc|notifications|storage|security", true), p("package", "for page=app")),
                ActionKind.NAVIGATE, "settings")) { c, a -> settingsOpen(c, a) },
            DeviceTool(ToolSpec("camera.open", "Open the camera (photo/video); shoot by tapping the button on screen", listOf(p("mode", "photo|video")), ActionKind.NAVIGATE, "camera")) { c, a -> camera(c, a["mode"]) },

            // ---------- kontrol perangkat ----------
            DeviceTool(ToolSpec("settings.set", "Change device settings",
                listOf(p("name", "volume_media|volume_ring|volume_alarm|ringer|torch|brightness|auto_brightness|rotation|screen_timeout|wifi|bluetooth|mobile_data|airplane|location|dnd|dark_mode|nfc", true),
                    p("value", "on/off, 0-100, normal|vibrate|silent, or seconds (screen_timeout)", true)),
                ActionKind.CONFIGURE, "settings")) { c, a -> settingsSet(c, a["name"].orEmpty().lowercase(Locale.ROOT), a["value"].orEmpty().lowercase(Locale.ROOT)) },
            DeviceTool(ToolSpec("media.control", "Kendali pemutar musik/video", listOf(p("action", "play_pause|play|pause|next|previous|stop", true)), ActionKind.NAVIGATE, "media")) { c, a -> media(c, a["action"].orEmpty()) },
            DeviceTool(ToolSpec("tts.speak", "Speak text with the phone's voice", listOf(p("text", "", true)), environment = "voice")) { c, a -> speak(c, a["text"].orEmpty()) },
            DeviceTool(ToolSpec("clipboard.set", "Copy text to the clipboard (so it can be pasted)", listOf(p("text", "", true)), ActionKind.FILL, "clipboard")) { c, a -> clip(c, a["text"].orEmpty()) },
            DeviceTool(ToolSpec("app.stop", "Force-stop an app", listOf(p("app", "nama/paket", true)), ActionKind.CONFIGURE, "apps"), shizuku = true) { c, a -> appStop(c, a["app"].orEmpty()) },

            // ---------- berkas ----------
            DeviceTool(ToolSpec("files.list", "List files in storage (default /sdcard/Download)", listOf(p("path", "under /sdcard")), environment = "files"), shizuku = true) { _, a -> filesList(a["path"]) },
            DeviceTool(ToolSpec("files.read", "Read a text file (max 20 KB)", listOf(p("path", "", true)), environment = "files"), shizuku = true) { _, a -> filesRead(a["path"]) },
            DeviceTool(ToolSpec("files.write", "Save text as a file in Download/Huzro", listOf(p("name", "file name", true), p("text", "", true)), ActionKind.FILL, "files")) { c, a -> filesWrite(c, a) },

            // ---------- memori & jadwal ----------
            DeviceTool(ToolSpec("memory.recall", "Search long-term memory & the owner's habits", listOf(p("query", "", true)), environment = "memory")) { _, a -> recall(a["query"].orEmpty()) },
            DeviceTool(ToolSpec("memory.learn", "Save something you learned yourself (how to use an app, a pattern, a strategy). Saved as LEARNED, not as an owner fact",
                listOf(p("text", "short, specific lesson", true), p("type", "procedural | semantic | preference"), p("keys", "search keywords")),
                ActionKind.FILL, "memory")) { _, a -> memoryLearn(a) },
            // ---------- jurnal trading (tidak mengeksekusi order) ----------
            DeviceTool(ToolSpec("trade.plan", "Log a trading idea/position in the journal (paper trade by default). Does NOT place a real order",
                listOf(p("symbol", "mis. BBCA, XAUUSD, BTC/IDR", true), p("side", "buy | sell", true), p("entry", "entry price", true),
                    p("stop", "stop loss (wajib)", true), p("target", "take profit"), p("strategy", "nama strategi, mis. global macro / breakout", true),
                    p("thesis", "short reason"), p("market", "saham | forex | kripto | reksadana"), p("mode", "paper | real (real only after the owner executed it themselves)"),
                    p("size", "number of units/lots")), ActionKind.FILL, "trading")) { _, a -> tradePlan(a) },
            DeviceTool(ToolSpec("trade.close", "Close a trade in the journal with exit price & lesson", listOf(p("id", "trade number", true), p("exit", "exit price", true), p("lesson", "what was learned")),
                ActionKind.FILL, "trading")) { _, a -> tradeClose(a) },
            DeviceTool(ToolSpec("trade.list", "Open & recent trades in the journal", environment = "trading")) { _, _ ->
                val app = NuckelaveeApp.instance
                val l = app.trades.open() + app.trades.all().filter { it.status != TradeStatus.OPEN }.takeLast(10)
                ok(if (l.isEmpty()) "Journal is empty." else l.joinToString("\n") { it.describe() })
            },
            DeviceTool(ToolSpec("trade.stats", "Strategy stats (winrate, R, expectancy) for learning", listOf(p("strategy", "leave empty for all")), environment = "trading")) { _, a ->
                val st = NuckelaveeApp.instance.trades.stats(a["strategy"]?.takeIf { it.isNotBlank() })
                ok(if (st.isEmpty()) "No closed trades yet." else st.joinToString("\n") { it.lesson() })
            },
            DeviceTool(ToolSpec("trade.size", "Calculate position size from capital, % risk, entry, stop", listOf(p("equity", "capital", true), p("risk_pct", "default 1"),
                p("entry", "", true), p("stop", "", true)), environment = "trading")) { _, a ->
                val n = { k: String -> a[k]?.replace(",", ".")?.filter { it.isDigit() || it == '.' }?.toDoubleOrNull() }
                val eq = n("equity") ?: return@DeviceTool fail("invalid capital"); val en = n("entry") ?: return@DeviceTool fail("invalid entry")
                val sl = n("stop") ?: return@DeviceTool fail("invalid stop"); val r = n("risk_pct") ?: 1.0
                val u = NuckelaveeApp.instance.trades.positionSize(eq, r, en, sl)
                ok("Risiko ${Trade.fmt(r)}% = ${Trade.fmt(eq * r / 100)}; ukuran ≈ ${Trade.fmt(u)} unit" + if (u >= 100) " (≈ ${Trade.fmt(Math.floor(u / 100))} lot saham)" else "")
            },
            DeviceTool(ToolSpec("schedule.add", "Schedule a task/reminder on the phone",
                listOf(p("task", "command to run / reminder text", true), p("at", "\"+30m\", \"HH:mm\", \"YYYY-MM-DD HH:mm\""), p("every", "\"30m\", \"2h\", \"daily\" for recurring"), p("notify_only", "true = reminder only"), p("when", "optional condition: while charging | while online | battery > 50 | while the phone is idle")),
                ActionKind.CONFIGURE, "schedule")) { _, a -> scheduleAdd(a) },
            DeviceTool(ToolSpec("schedule.list", "Local schedules", environment = "schedule")) { _, _ ->
                val l = LocalSchedules.all(NuckelaveeApp.instance); ok(if (l.isEmpty()) "No schedules." else l.joinToString("\n") { LocalSchedules.describe(it) })
            },
            DeviceTool(ToolSpec("schedule.cancel", "Cancel a local schedule", listOf(p("id", "schedule number", true)), ActionKind.CONFIGURE, "schedule")) { _, a ->
                val id = a["id"].orEmpty().filter { it.isDigit() }.toIntOrNull() ?: return@DeviceTool fail("invalid id")
                if (LocalSchedules.cancel(NuckelaveeApp.instance, id)) ok("Schedule #$id cancelled") else fail("Schedule #$id not found")
            },

            // ---------- tingkat lanjut (selalu minta izin) ----------
            DeviceTool(ToolSpec("shell.run", "Run an ADB-level shell command via Shizuku (always asks permission)", listOf(p("command", "", true)),
                ActionKind.CONFIGURE, "shell", risk = Risk.HIGH), shizuku = true) { _, a -> shell(a["command"].orEmpty()) },
        )
    }

    // ------------------------------------------------------------------ katalog untuk agen
    fun disabled(app: NuckelaveeApp): Set<String> = app.prefs().getStringSet(PREF_OFF, emptySet()).orEmpty()
    fun setEnabled(app: NuckelaveeApp, name: String, on: Boolean) {
        val s = disabled(app).toMutableSet(); if (on) s.remove(name) else s.add(name)
        app.prefs().edit().putStringSet(PREF_OFF, s).apply()
    }

    /** Alasan tool belum bisa dipakai (null = siap). */
    fun blocker(ctx: Context, t: DeviceTool): String? = when {
        t.perms.any { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } -> "permission not granted"
        t.shizuku && !ShizukuBridge.granted() -> "needs Shizuku"
        t.notifAccess && NuckelaveeNotificationListener.instance == null -> "notification access not enabled"
        else -> null
    }

    /** Hanya tool yang aktif & siap dipakai yang diperkenalkan ke model (prompt tetap ringkas). */
    fun specs(app: NuckelaveeApp, goal: String = ""): List<ToolSpec> {
        val off = disabled(app)
        val base = ALL.filter { it.spec.name !in off && blocker(app, it) == null }.map { it.spec }
        if (goal.isBlank() || !app.prefs().getBoolean("memory_tools", true)) return base
        return base + runCatching { MemoryTools.forGoal(app.memory, goal, 8) }.getOrDefault(emptyList())
    }

    /** Jalankan tool hasil memori: buka aplikasinya bila ada, lalu kembalikan panduan ke agen. */
    private fun runMemoryTool(ctx: Context, step: Step, name: String): ExecResult {
        val app = NuckelaveeApp.instance
        val m = MemoryTools.find(app.memory, name)
        if (m == null) { outputs[step.id] = fail("Guide $name no longer exists"); return ExecResult(false, "guide not found") }
        val pkg = m.meta["app"].orEmpty()
        var opened: String? = null
        if (pkg.isNotBlank()) {
            val launch = ctx.packageManager.getLaunchIntentForPackage(pkg)
            opened = if (launch != null) {
                runCatching { ctx.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .fold({ "App $pkg opened." }, { "Failed to open $pkg: ${it.message}" })
            } else "App $pkg is not installed — find a similar app with app.open or tell the owner."
        }
        app.memory.retrieve(m.text, setOf(id.nuckelavee.core.MemoryLayer.PROCEDURE), 1) // tandai sering dipakai
        val out = ok(MemoryTools.guidance(m, opened))
        outputs[step.id] = out
        AppLog.i("tool $name (memori) → ${opened ?: "panduan"}")
        return ExecResult(true, out.output.take(200))
    }

    suspend fun execute(ctx: Context, step: Step): ExecResult {
        val app = NuckelaveeApp.instance
        val name = step.args["tool"].orEmpty()
        if (name.startsWith(MemoryTools.PREFIX)) return runMemoryTool(ctx, step, name)
        val t = ALL.firstOrNull { it.spec.name == name } ?: return ExecResult(false, "unknown tool")
        fun no(msg: String): ExecResult { outputs[step.id] = fail(msg); return ExecResult(false, msg) }
        if (name in disabled(app)) return no("Tool $name was disabled by the owner in Agents → Tools")
        blocker(ctx, t)?.let { return no("Tool $name can't be used yet: $it") }
        val out = try {
            t.run(ctx, step.args)
        } catch (e: SecurityException) {
            fail("Rejected by the system: ${e.message}")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Tool berefek nyata yang melempar: efeknya tidak pasti → jangan diulang otomatis.
            ToolOutcome(if (t.spec.consequential) null else false, "Error: ${e.message ?: e.javaClass.simpleName}")
        }
        outputs[step.id] = out
        AppLog.i("tool $name → ${if (out.ok == true) "ok" else if (out.ok == null) "tidak pasti" else "gagal"}: ${out.output.take(120)}")
        return ExecResult(true, out.output.take(200))
    }

    fun state(stepId: String): String = when (outputs[stepId]?.ok) { true -> "OK"; false -> "FAIL"; null -> if (outputs.containsKey(stepId)) "UNKNOWN" else "FAIL" }

    // ------------------------------------------------------------------ util
    private fun launch(ctx: Context, i: Intent): Boolean = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Dari konteks aksesibilitas: lolos batasan "buka aktivitas dari latar".
        (NuckelaveeAccessibilityService.instance ?: ctx).startActivity(i); true
    } catch (e: ActivityNotFoundException) { false }

    private fun granted(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private val nameCache = ConcurrentHashMap<String, String>()
    private fun contactName(ctx: Context, number: String): String? {
        if (number.isBlank() || !granted(ctx, Manifest.permission.READ_CONTACTS)) return null
        nameCache[number]?.let { return it.ifBlank { null } }
        val n = runCatching {
            ctx.contentResolver.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        nameCache[number] = n.orEmpty(); return n
    }

    // ------------------------------------------------------------------ implementasi
    private fun deviceStatus(ctx: Context): ToolOutcome {
        val app = NuckelaveeApp.instance
        val b = app.battery()
        val st = StatFs(Environment.getDataDirectory().path)
        val mi = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val au = ctx.getSystemService(AudioManager::class.java)
        fun vol(s: Int) = au.getStreamVolume(s) * 100 / au.getStreamMaxVolume(s).coerceAtLeast(1)
        val bright = runCatching { Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS) * 100 / 255 }.getOrNull()
        val ringer = when (au.ringerMode) { AudioManager.RINGER_MODE_SILENT -> "silent"; AudioManager.RINGER_MODE_VIBRATE -> "vibrate"; else -> "normal" }
        val dnd = ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        return ok(buildString {
            append("Time: ").append(SimpleDateFormat("EEEE, dd MMMM yyyy HH:mm zzz", Locale("id", "ID")).format(Date())).append('\n')
            append("Battery: ${b?.first ?: "?"}%${if (b?.second == true) " (charging)" else ""}, temp ${app.batteryTemp()}°C\n")
            append("Network: ${if (app.online()) "online" else "OFFLINE"} via ${app.networkType()}\n")
            append("Storage: %.1f GB free of %.1f GB\n".format(st.availableBytes / 1e9, st.totalBytes / 1e9))
            append("RAM: %.1f GB available of %.1f GB\n".format(mi.availMem / 1e9, mi.totalMem / 1e9))
            append("Volume: media ${vol(AudioManager.STREAM_MUSIC)}%, ring ${vol(AudioManager.STREAM_RING)}%, alarm ${vol(AudioManager.STREAM_ALARM)}%; mode $ringer${if (dnd) ", Do Not Disturb on" else ""}\n")
            if (bright != null) append("Brightness: $bright%\n")
            append("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}; ${ShizukuBridge.status(ctx)}")
        })
    }

    @SuppressLint("MissingPermission")
    private suspend fun location(ctx: Context): ToolOutcome {
        val lm = ctx.getSystemService(LocationManager::class.java)
        if (!lm.isLocationEnabled) return fail("Phone location is off. Turn it on in Settings (or settings.set name=location value=on if Shizuku is active).")
        var loc: Location? = null
        for (prov in listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (!runCatching { lm.allProviders.contains(prov) && lm.isProviderEnabled(prov) }.getOrDefault(false)) continue
            loc = withTimeoutOrNull(12_000) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val sig = CancellationSignal(); cont.invokeOnCancellation { sig.cancel() }
                    try { lm.getCurrentLocation(prov, sig, ctx.mainExecutor) { l -> if (cont.isActive) cont.resume(l) } }
                    catch (e: Exception) { if (cont.isActive) cont.resume(null) }
                }
            }
            if (loc != null) break
        }
        if (loc == null) loc = lm.allProviders.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        loc ?: return fail("Couldn't get a location (weak signal, or location permission isn't 'Allow all the time').")
        val addr = reverseGeocode(ctx, loc)
        val age = (System.currentTimeMillis() - loc.time) / 60_000
        return ok("Koordinat: %.6f, %.6f (akurasi ±%.0f m%s)\nAlamat: %s\nPeta: https://maps.google.com/?q=%.6f,%.6f".format(
            Locale.ROOT, loc.latitude, loc.longitude, loc.accuracy, if (age > 2) ", data from $age min ago" else "", addr, loc.latitude, loc.longitude))
    }

    private suspend fun reverseGeocode(ctx: Context, l: Location): String {
        if (!Geocoder.isPresent()) return "(not available on this phone)"
        return withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine<String> { cont ->
                Geocoder(ctx, Locale("id", "ID")).getFromLocation(l.latitude, l.longitude, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        val a = addresses.firstOrNull()
                        if (cont.isActive) cont.resume(a?.let { x -> (0..x.maxAddressLineIndex).joinToString(", ") { x.getAddressLine(it) } } ?: "(not found)")
                    }
                    override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume("(failed: $errorMessage)") }
                })
            }
        } ?: "(timed out)"
    }

    private suspend fun sensor(ctx: Context, type: String): ToolOutcome {
        val sm = ctx.getSystemService(SensorManager::class.java)
        val (t, unit) = when (type.lowercase(Locale.ROOT)) {
            "light", "cahaya" -> Sensor.TYPE_LIGHT to "lux"
            "pressure", "tekanan" -> Sensor.TYPE_PRESSURE to "hPa"
            "proximity", "jarak" -> Sensor.TYPE_PROXIMITY to "cm"
            "accelerometer" -> Sensor.TYPE_ACCELEROMETER to "m/s² (x,y,z)"
            "gyroscope" -> Sensor.TYPE_GYROSCOPE to "rad/s (x,y,z)"
            "magnetic" -> Sensor.TYPE_MAGNETIC_FIELD to "µT (x,y,z)"
            "humidity" -> Sensor.TYPE_RELATIVE_HUMIDITY to "%"
            "temperature", "suhu" -> Sensor.TYPE_AMBIENT_TEMPERATURE to "°C"
            "gravity" -> Sensor.TYPE_GRAVITY to "m/s² (x,y,z)"
            else -> return fail("Unknown sensor type: $type")
        }
        val s = sm.getDefaultSensor(t) ?: return fail("This phone has no $type sensor")
        val v = withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine<FloatArray> { cont ->
                val l = object : SensorEventListener {
                    override fun onSensorChanged(e: SensorEvent) { sm.unregisterListener(this); if (cont.isActive) cont.resume(e.values.clone()) }
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                cont.invokeOnCancellation { sm.unregisterListener(l) }
                sm.registerListener(l, s, SensorManager.SENSOR_DELAY_NORMAL)
            }
        } ?: return fail("Sensor $type returned no data")
        val shown = if (t in setOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD, Sensor.TYPE_GRAVITY))
            v.take(3).joinToString(", ") { "%.2f".format(Locale.ROOT, it) } else "%.1f".format(Locale.ROOT, v[0])
        return ok("${s.name}: $shown $unit")
    }

    private fun appsList(ctx: Context, query: String?): ToolOutcome {
        val pm = ctx.packageManager
        val all = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinctBy { it.second }
            .filter { query.isNullOrBlank() || it.first.contains(query, true) || it.second.contains(query, true) }
            .sortedBy { it.first.lowercase() }
        return ok(if (all.isEmpty()) "No matching apps." else "${all.size} apps:\n" + all.take(80).joinToString("\n") { "${it.first} (${it.second})" })
    }

    private fun smsRead(ctx: Context, a: Map<String, String>): ToolOutcome {
        val limit = a["limit"]?.toIntOrNull()?.coerceIn(1, 30) ?: 10
        val from = a["from"].orEmpty().trim()
        val rows = mutableListOf<String>()
        ctx.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.READ),
            null, null, Telephony.Sms.DEFAULT_SORT_ORDER)?.use { c ->
            var scanned = 0
            while (c.moveToNext() && rows.size < limit && scanned++ < 500) {
                val addr = c.getString(0).orEmpty(); val name = contactName(ctx, addr)
                if (from.isNotBlank() && !addr.contains(from, true) && name?.contains(from, true) != true) continue
                val body = PrivacyGuard.scrub(c.getString(1).orEmpty()) ?: "[contains a code/OTP — hidden]"
                rows += "${dt.format(c.getLong(2))} ${name ?: addr}${if (c.getInt(3) == 0) " (belum dibaca)" else ""}: ${body.take(300)}"
            }
        }
        return ok(if (rows.isEmpty()) "No SMS${if (from.isNotBlank()) " from '$from'" else ""}." else rows.joinToString("\n"))
    }

    private fun callLog(ctx: Context, a: Map<String, String>): ToolOutcome {
        val limit = a["limit"]?.toIntOrNull()?.coerceIn(1, 30) ?: 10
        val rows = mutableListOf<String>()
        ctx.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
            null, null, CallLog.Calls.DEFAULT_SORT_ORDER)?.use { c ->
            while (c.moveToNext() && rows.size < limit) {
                val type = when (c.getInt(2)) {
                    CallLog.Calls.INCOMING_TYPE -> "incoming"; CallLog.Calls.OUTGOING_TYPE -> "outgoing"; CallLog.Calls.MISSED_TYPE -> "TAK TERJAWAB"
                    CallLog.Calls.REJECTED_TYPE -> "rejected"; CallLog.Calls.BLOCKED_TYPE -> "blocked"; else -> "other"
                }
                val who = c.getString(0)?.takeIf { it.isNotBlank() } ?: c.getString(1).orEmpty()
                rows += "${dt.format(c.getLong(3))} $type $who (${c.getLong(4)} dtk)"
            }
        }
        return ok(if (rows.isEmpty()) "Call history is empty." else rows.joinToString("\n"))
    }

    private fun call(ctx: Context, number: String): ToolOutcome {
        val n = number.filter { it.isDigit() || it == '+' }
        if (n.count { it.isDigit() } < 5) return fail("Number too short; emergency/short-code numbers must be dialed by the owner")
        return if (launch(ctx, Intent(Intent.ACTION_CALL, Uri.fromParts("tel", n, null)))) ok("Calling $n…") else fail("Phone app not available")
    }

    @Suppress("DEPRECATION")
    private suspend fun endCall(ctx: Context): ToolOutcome {
        val tm = ctx.getSystemService(TelecomManager::class.java)
        if (runCatching { tm.endCall() }.getOrDefault(false)) return ok("Call ended")
        if (ShizukuBridge.granted() && ShizukuBridge.key(KeyEvent.KEYCODE_ENDCALL)) return ok("Call ended (Shizuku)")
        return fail("No active call, or the system refused")
    }

    private fun normalizePhoneId(raw: String): String {
        var n = raw.filter { it.isDigit() }
        if (n.startsWith("0")) n = "62" + n.drop(1) // nomor Indonesia lokal → internasional
        return n
    }

    private fun waOpen(ctx: Context, a: Map<String, String>): ToolOutcome {
        val n = normalizePhoneId(a["phone"].orEmpty())
        if (n.length < 8) return fail("Invalid WhatsApp number")
        val text = a["text"].orEmpty()
        if (SecretFilter.containsSecret(text)) return fail("Message contains a secret; not filled in")
        val uri = Uri.parse("https://wa.me/$n" + if (text.isNotBlank()) "?text=" + Uri.encode(text) else "")
        val pkg = if (a["business"] == "true") "com.whatsapp.w4b" else "com.whatsapp"
        val i = Intent(Intent.ACTION_VIEW, uri)
        val installed = runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
        if (installed) i.setPackage(pkg)
        return if (launch(ctx, i)) ok("WhatsApp chat to +$n opened${if (text.isNotBlank()) " with the message filled in; check the recipient, then tap Send" else ""}.") else fail("WhatsApp can't be opened")
    }

    private fun email(ctx: Context, a: Map<String, String>): ToolOutcome {
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(a["to"].orEmpty())).putExtra(Intent.EXTRA_SUBJECT, a["subject"].orEmpty()).putExtra(Intent.EXTRA_TEXT, a["body"].orEmpty())
        return if (launch(ctx, i)) ok("Email composer open for ${a["to"]}; check it, then tap Send.") else fail("No email app")
    }

    private fun contactsSearch(ctx: Context, query: String): ToolOutcome {
        if (query.isBlank()) return fail("empty query")
        val rows = linkedSetOf<String>()
        ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?",
            arrayOf("%$query%", "%$query%"), ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { c ->
            while (c.moveToNext() && rows.size < 20) rows += "${c.getString(0)}: ${c.getString(1)?.replace(" ", "")}"
        }
        return ok(if (rows.isEmpty()) "Contact '$query' not found." else rows.joinToString("\n"))
    }

    private fun contactsAdd(ctx: Context, name: String, number: String): ToolOutcome {
        if (name.isBlank() || number.count { it.isDigit() } < 5) return fail("Invalid name/number")
        val D = ContactsContract.Data.CONTENT_URI
        val ops = arrayListOf(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null).withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build(),
            ContentProviderOperation.newInsert(D).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build(),
            ContentProviderOperation.newInsert(D).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build(),
        )
        ctx.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        nameCache.clear()
        return ok("Contact '$name' ($number) saved")
    }

    private fun calendarList(ctx: Context, a: Map<String, String>): ToolOutcome {
        val days = a["days"]?.toIntOrNull()?.coerceIn(1, 60) ?: 7
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 3_600_000); ContentUris.appendId(it, now + days * 86_400_000L)
        }.build()
        val rows = mutableListOf<String>()
        ctx.contentResolver.query(uri, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.ALL_DAY), null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext() && rows.size < 40) {
                val allDay = c.getInt(4) == 1
                val time = if (allDay) SimpleDateFormat("EEE dd/MM", Locale("id", "ID")).format(c.getLong(1)) + " (seharian)"
                    else dt.format(c.getLong(1)) + "–" + SimpleDateFormat("HH:mm", Locale.ROOT).format(c.getLong(2))
                rows += "$time ${c.getString(0).orEmpty()}${c.getString(3)?.takeIf { it.isNotBlank() }?.let { " @ $it" }.orEmpty()}"
            }
        }
        return ok(if (rows.isEmpty()) "No events in the next $days days." else rows.joinToString("\n"))
    }

    private fun calendarAdd(ctx: Context, a: Map<String, String>): ToolOutcome {
        val start = LocalSchedules.parseAt(a["start"].orEmpty()) ?: return fail("Unknown start format: ${a["start"]}")
        val end = a["end"]?.takeIf { it.isNotBlank() }?.let { LocalSchedules.parseAt(it) } ?: (start + 3_600_000)
        if (end <= start) return fail("End time must be after start")
        val calId = ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY),
            "${CalendarContract.Calendars.VISIBLE}=1 AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}",
            null, null)?.use { c ->
            var first: Long? = null; var primary: Long? = null
            while (c.moveToNext()) { if (first == null) first = c.getLong(0); if (c.getInt(1) == 1) primary = c.getLong(0) }
            primary ?: first
        } ?: return fail("No writable calendar (add a Google account in Settings)")
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId); put(CalendarContract.Events.TITLE, a["title"].orEmpty())
            put(CalendarContract.Events.DTSTART, start); put(CalendarContract.Events.DTEND, end)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            a["location"]?.takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            a["description"]?.takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
        val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: return fail("Failed to save the event")
        runCatching {
            ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, ContentUris.parseId(uri)); put(CalendarContract.Reminders.MINUTES, 10)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            })
        }
        return ok("Event '${a["title"]}' added: ${dt.format(start)}–${SimpleDateFormat("HH:mm", Locale.ROOT).format(end)} (reminder 10 min)")
    }

    private fun alarm(ctx: Context, a: Map<String, String>): ToolOutcome {
        val m = Regex("^(\\d{1,2})[:.](\\d{2})$").find(a["time"].orEmpty().trim()) ?: return fail("Format jam harus HH:mm")
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
        if (h > 23 || min > 59) return fail("Invalid time")
        val i = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, min)
            .putExtra(AlarmClock.EXTRA_MESSAGE, a["label"].orEmpty().ifBlank { "Huzro" }).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (launch(ctx, i)) ok("Alarm %02d:%02d sent to the Clock app (check the screen if Clock asks for confirmation)".format(h, min)) else fail("Clock app not supported")
    }

    private fun timer(ctx: Context, a: Map<String, String>): ToolOutcome {
        val s = a["seconds"]?.toDoubleOrNull()?.toInt()?.coerceIn(1, 86_400) ?: return fail("invalid seconds")
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, s)
            .putExtra(AlarmClock.EXTRA_MESSAGE, a["label"].orEmpty().ifBlank { "Huzro" }).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (launch(ctx, i)) ok("Timer $s s sent to the Clock app") else fail("Clock app doesn't support timers")
    }

    // ---- notifikasi: id pendek N1.. supaya model tidak salah menyalin kunci panjang
    private val notifAlias = ConcurrentHashMap<String, String>()
    private fun notifKey(id: String?): String? { val k = id?.trim().orEmpty(); return notifAlias[k.uppercase(Locale.ROOT)] ?: k.takeIf { it.contains('|') } }
    private fun notifGone() = fail("Notification not found; call notif.list first")
    private fun notifList(app: String?): ToolOutcome {
        val list = NuckelaveeNotificationListener.list(25, app)
        notifAlias.clear()
        if (list.isEmpty()) return ok("No notifications${if (!app.isNullOrBlank()) " from $app" else ""}.")
        return ok(list.mapIndexed { i, n ->
            val id = "N${i + 1}"; notifAlias[id] = n.key
            "[$id] ${n.app} · ${dt.format(n.at)} · ${n.title}: ${n.text.take(200)}" + (if (n.canReply) " (can reply)" else "") +
                (if (n.actions.isNotEmpty()) " [actions: ${n.actions.joinToString()}]" else "")
        }.joinToString("\n"))
    }

    // ---- web
    private val http by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).followRedirects(true).build() }
    private const val UA = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Mobile Safari/537.36 Huzro"

    private suspend fun get(url: String, maxBytes: Int = 1_500_000): Pair<Int, String> = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "id,en;q=0.8").build()).execute().use { r ->
            val bytes = r.body?.byteStream()?.use { s ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16_384)
                while (out.size() < maxBytes) { val n = s.read(buf, 0, minOf(buf.size, maxBytes - out.size())); if (n <= 0) break; out.write(buf, 0, n) }
                out.toByteArray()
            } ?: ByteArray(0)
            r.code to String(bytes, Charsets.UTF_8)
        }
    }

    private fun htmlToText(html: String): String {
        val noScript = html.replace(Regex("(?is)<(script|style|noscript|svg|template)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>|</tr>"), "\n")
        @Suppress("DEPRECATION")
        val plain = Html.fromHtml(noScript, Html.FROM_HTML_MODE_LEGACY).toString()
        return plain.replace('\u00A0', ' ').replace(Regex("[ \\t\\x0B\\f\\r]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()
    }

    private suspend fun webFetch(url0: String): ToolOutcome {
        val url = url0.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        val (code, body) = get(url)
        if (code !in 200..299) return fail("HTTP $code from $url")
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(body)?.groupValues?.get(1)?.let { htmlToText(it) }.orEmpty()
        val text = htmlToText(body)
        return ok((if (title.isNotBlank()) "Title: $title\n" else "") + text.take(3500) + if (text.length > 3500) "\n…(truncated)" else "")
    }

    private suspend fun webSearch(query: String): ToolOutcome {
        if (query.isBlank()) return fail("empty query")
        val (code, body) = get("https://html.duckduckgo.com/html/?q=" + Uri.encode(query))
        if (code !in 200..299) return fail("Search failed (HTTP $code); try browser.open")
        val links = Regex("(?is)class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>").findAll(body).toList()
        val snippets = Regex("(?is)class=\"result__snippet\"[^>]*>(.*?)</a>").findAll(body).map { htmlToText(it.groupValues[1]) }.toList()
        if (links.isEmpty()) return fail("No results (maybe blocked); try browser.open https://www.google.com/search?q=…")
        return ok(links.take(6).mapIndexed { i, m ->
            var href = m.groupValues[1]
            Regex("uddg=([^&]+)").find(href)?.let { href = URLDecoder.decode(it.groupValues[1], "UTF-8") }
            if (href.startsWith("//")) href = "https:$href"
            "${i + 1}. ${htmlToText(m.groupValues[2])} — $href" + (snippets.getOrNull(i)?.let { "\n   $it" } ?: "")
        }.joinToString("\n"))
    }

    private fun browser(ctx: Context, url0: String): ToolOutcome {
        val url = url0.trim().let { if (it.contains("://")) it else "https://$it" }
        if (!url.startsWith("http://") && !url.startsWith("https://")) return fail("Only http/https")
        return if (launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)))) ok("Opened: $url") else fail("No browser")
    }

    private fun maps(ctx: Context, a: Map<String, String>): ToolOutcome {
        val qy = a["query"].orEmpty()
        val nav = a["mode"] == "navigate"
        val primary = Intent(Intent.ACTION_VIEW, Uri.parse(if (nav) "google.navigation:q=" + Uri.encode(qy) else "geo:0,0?q=" + Uri.encode(qy)))
        if (launch(ctx, primary)) return ok(if (nav) "Navigation to '$qy' started" else "Maps searching '$qy'")
        return if (launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/" + Uri.encode(qy))))) ok("Map opened in the browser") else fail("No maps app")
    }

    private fun settingsOpen(ctx: Context, a: Map<String, String>): ToolOutcome {
        val pkg = a["package"].orEmpty()
        val i = when (a["page"].orEmpty().lowercase(Locale.ROOT)) {
            "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
            "internet" -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "volume" -> Intent(Settings.Panel.ACTION_VOLUME)
            "battery" -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            "apps" -> Intent(Settings.ACTION_APPLICATION_SETTINGS)
            "app" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + (AppResolver.resolve(ctx, pkg)?.pkg ?: pkg)))
            "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "developer" -> Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            "date" -> Intent(Settings.ACTION_DATE_SETTINGS)
            "nfc" -> Intent(Settings.ACTION_NFC_SETTINGS)
            "notifications" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, AppResolver.resolve(ctx, pkg)?.pkg ?: ctx.packageName)
            "storage" -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            "security" -> Intent(Settings.ACTION_SECURITY_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }
        return if (launch(ctx, i)) ok("Settings '${a["page"]}' opened") else fail("That settings page isn't available on this phone")
    }

    private fun camera(ctx: Context, mode: String?): ToolOutcome {
        val i = Intent(if (mode == "video") MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        return if (launch(ctx, i)) ok("Camera opened; tap the shutter button on screen to take a ${if (mode == "video") "video" else "photo"}") else fail("No camera app")
    }

    // ---- setelan perangkat (tanpa root: API resmi → izin tulis setelan → Shizuku)
    private fun onOff(v: String): Boolean? = when (v) { "on", "true", "1", "nyala", "aktif", "enable", "yes", "ya" -> true; "off", "false", "0", "mati", "nonaktif", "disable", "no", "tidak" -> false; else -> null }

    private suspend fun shizukuSet(cmd: String, okMsg: String, hint: String): ToolOutcome {
        if (!ShizukuBridge.granted()) return fail("Needs Shizuku for this. $hint")
        val (code, out) = ShizukuBridge.exec("$cmd 2>&1")
        return if (code == 0) ok(okMsg) else fail("Failed ($code): ${out.take(200)}")
    }

    private suspend fun systemSetting(ctx: Context, key: String, value: Int, okMsg: String): ToolOutcome {
        if (Settings.System.canWrite(ctx)) {
            if (key == Settings.System.SCREEN_BRIGHTNESS) Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(ctx.contentResolver, key, value); return ok(okMsg)
        }
        val pre = if (key == Settings.System.SCREEN_BRIGHTNESS) "settings put system screen_brightness_mode 0; " else ""
        return shizukuSet("${pre}settings put system $key $value", okMsg, "Or grant 'Modify system settings' to Huzro (settings.open page=app).")
    }

    private suspend fun settingsSet(ctx: Context, name: String, value: String): ToolOutcome {
        val au = ctx.getSystemService(AudioManager::class.java)
        fun pct(): Int? = value.removeSuffix("%").toIntOrNull()?.coerceIn(0, 100)
        val on = onOff(value)
        return when (name) {
            "volume_media", "volume_ring", "volume_alarm", "volume_notification" -> {
                val stream = when (name) { "volume_media" -> AudioManager.STREAM_MUSIC; "volume_ring" -> AudioManager.STREAM_RING; "volume_alarm" -> AudioManager.STREAM_ALARM; else -> AudioManager.STREAM_NOTIFICATION }
                val v = pct() ?: return fail("Value 0-100")
                val idx = Math.round(v / 100f * au.getStreamMaxVolume(stream))
                au.setStreamVolume(stream, idx, AudioManager.FLAG_SHOW_UI); ok("${name.removePrefix("volume_")} = $v%")
            }
            "ringer" -> {
                val mode = when (value) { "normal" -> AudioManager.RINGER_MODE_NORMAL; "vibrate", "getar" -> AudioManager.RINGER_MODE_VIBRATE; "silent", "senyap" -> AudioManager.RINGER_MODE_SILENT; else -> return fail("normal|vibrate|silent") }
                try { au.ringerMode = mode; ok("Ringer mode: $value") } catch (e: SecurityException) { fail("The system refused to change silent mode (needs Do Not Disturb access)") }
            }
            "torch", "flashlight", "senter" -> {
                val cm = ctx.getSystemService(CameraManager::class.java)
                val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return fail("This phone has no flashlight")
                cm.setTorchMode(id, on ?: return fail("on/off")); ok("Senter ${if (on) "nyala" else "mati"}")
            }
            "brightness" -> { val v = pct() ?: return fail("Value 0-100"); systemSetting(ctx, Settings.System.SCREEN_BRIGHTNESS, v * 255 / 100, "Brightness $v%") }
            "auto_brightness" -> systemSetting(ctx, Settings.System.SCREEN_BRIGHTNESS_MODE, if (on ?: return fail("on/off")) 1 else 0, "Auto brightness ${if (on) "on" else "off"}")
            "rotation" -> systemSetting(ctx, Settings.System.ACCELEROMETER_ROTATION, if (on ?: (value == "auto")) 1 else 0, "Auto-rotate ${if (on ?: (value == "auto")) "on" else "off"}")
            "screen_timeout" -> { val s = value.filter { it.isDigit() }.toIntOrNull()?.coerceIn(15, 1800) ?: return fail("seconds"); systemSetting(ctx, Settings.System.SCREEN_OFF_TIMEOUT, s * 1000, "Screen turns off after $s s") }
            "wifi" -> shizukuSet("svc wifi ${if (on ?: return fail("on/off")) "enable" else "disable"}", "Wi-Fi ${if (on) "nyala" else "mati"}", "Without Shizuku: settings.open page=internet, then tap the toggle.")
            "bluetooth" -> {
                val o = on ?: return fail("on/off")
                shizukuSet("cmd bluetooth_manager ${if (o) "enable" else "disable"} || svc bluetooth ${if (o) "enable" else "disable"}", "Bluetooth ${if (o) "nyala" else "mati"}", "Without Shizuku: settings.open page=bluetooth.")
            }
            "mobile_data", "data" -> shizukuSet("svc data ${if (on ?: return fail("on/off")) "enable" else "disable"}", "Data seluler ${if (on) "nyala" else "mati"}", "Without Shizuku: settings.open page=internet.")
            "airplane" -> shizukuSet("cmd connectivity airplane-mode ${if (on ?: return fail("on/off")) "enable" else "disable"}", "Mode pesawat ${if (on) "nyala" else "mati"}", "")
            "location" -> shizukuSet("cmd location set-location-enabled ${on ?: return fail("on/off")}", "Location ${if (on) "on" else "off"}", "Without Shizuku: settings.open page=location.")
            "nfc" -> shizukuSet("svc nfc ${if (on ?: return fail("on/off")) "enable" else "disable"}", "NFC ${if (on) "nyala" else "mati"}", "")
            "dark_mode" -> shizukuSet("cmd uimode night ${if (on ?: return fail("on/off")) "yes" else "no"}", "Mode gelap ${if (on) "nyala" else "mati"}", "Without Shizuku: settings.open page=display.")
            "dnd" -> {
                val o = on ?: return fail("on/off")
                val listener = NuckelaveeNotificationListener.instance
                if (listener != null) {
                    listener.requestInterruptionFilter(if (o) NotificationListenerService.INTERRUPTION_FILTER_PRIORITY else NotificationListenerService.INTERRUPTION_FILTER_ALL)
                    ok("Do Not Disturb ${if (o) "on" else "off"}")
                } else shizukuSet("cmd notification set_dnd ${if (o) "priority" else "off"}", "Do Not Disturb ${if (o) "on" else "off"}", "Or enable notification access for Huzro.")
            }
            else -> fail("Unknown setting '$name'")
        }
    }

    private fun media(ctx: Context, action: String): ToolOutcome {
        val code = when (action) {
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; "play" -> KeyEvent.KEYCODE_MEDIA_PLAY; "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT; "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS; "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return fail("Unknown media action")
        }
        val au = ctx.getSystemService(AudioManager::class.java)
        au.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); au.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return ok("Media: $action")
    }

    @Volatile private var tts: AndroidTts? = null
    private suspend fun speak(ctx: Context, text: String): ToolOutcome {
        if (text.isBlank()) return fail("empty text")
        val t = tts ?: AndroidTts(ctx.applicationContext).also { tts = it }
        return if (t.speak(text.take(600), VoiceSettings())) ok("Spoken") else fail("Voice engine (TTS) not ready")
    }

    private suspend fun clip(ctx: Context, text: String): ToolOutcome {
        if (SecretFilter.containsSecret(text)) return fail("Text contains a secret; not copied")
        withContext(Dispatchers.Main) { ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Huzro", text)) }
        return ok("Copied to clipboard (${text.length} characters)")
    }

    private suspend fun appStop(ctx: Context, app: String): ToolOutcome {
        val pkg = AppResolver.resolve(ctx, app)?.pkg ?: app.takeIf { it.contains('.') } ?: return fail("App '$app' not found")
        if (pkg == ctx.packageName || pkg == ShizukuBridge.PKG) return fail("Can't stop itself / Shizuku")
        if (!Regex("^[A-Za-z0-9._]+$").matches(pkg)) return fail("Nama paket tidak valid")
        return shizukuSet("am force-stop $pkg", "App $pkg stopped", "")
    }

    // ---- berkas
    private fun safePath(p: String?): String? {
        val raw = p?.trim().orEmpty().ifBlank { "/sdcard/Download" }
        val norm = raw.replace(Regex("/+"), "/").let { if (it.length > 1) it.removeSuffix("/") else it }
        if (".." in norm || norm.any { it == '\n' || it == '\u0000' }) return null
        val okRoot = norm == "/sdcard" || norm.startsWith("/sdcard/") || norm == "/storage/emulated/0" || norm.startsWith("/storage/emulated/0/")
        return norm.takeIf { okRoot && !norm.contains("/Android/data") && !norm.contains("/Android/obb") }
    }

    private suspend fun filesList(path: String?): ToolOutcome {
        val p = safePath(path) ?: return fail("Path must be under /sdcard (not Android/data)")
        val (code, out) = ShizukuBridge.exec("ls -la ${q(p)} 2>&1 | head -n 120")
        return if (code == 0) ok("$p:\n$out") else fail(out.take(200))
    }

    private suspend fun filesRead(path: String?): ToolOutcome {
        val p = safePath(path) ?: return fail("Path must be under /sdcard (not Android/data)")
        val bytes = ShizukuBridge.execBytes("head -c 20000 ${q(p)}") ?: return fail("Can't read $p")
        if (bytes.take(2000).count { it in 0..8 || it in 14..31 } > 20) return fail("File isn't text (binary)")
        val text = String(bytes, Charsets.UTF_8)
        if (SecretFilter.containsSecret(text)) return ok("(File contains secret data; content not shown to the model.)")
        return ok(text + if (bytes.size >= 20000) "\n…(truncated at 20 KB)" else "")
    }

    private fun filesWrite(ctx: Context, a: Map<String, String>): ToolOutcome {
        val name = a["name"].orEmpty().replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "catatan.txt" }
            .let { if (it.contains('.')) it else "$it.txt" }
        val text = a["text"].orEmpty()
        if (SecretFilter.containsSecret(text)) return fail("Text contains a secret; not saved")
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Huzro")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return fail("Failed to create the file")
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: return fail("Failed to write the file")
        return ok("Saved: Download/Huzro/$name (${text.length} characters)")
    }

    // ---- memori & jadwal
    private fun recall(query: String): ToolOutcome {
        val app = NuckelaveeApp.instance
        val mem = app.memory.retrieveResolved(query, limit = 8).map { "• ${it.text}" }
        val words = query.lowercase().split(Regex("\\W+")).filter { it.length > 2 }.toSet()
        val ins = TwinBrain.insights(app).filter { i -> words.any { w -> i.text.lowercase().contains(w) } }.take(8).map { "• [${it.kind.name.lowercase()}] ${it.text}" }
        val all = mem + ins
        return ok(if (all.isEmpty()) "No memory matches '$query'." else all.joinToString("\n"))
    }

    private fun memoryLearn(a: Map<String, String>): ToolOutcome {
        val app = NuckelaveeApp.instance
        val type = when (a["type"]?.lowercase()?.trim()) { "semantic", "fakta" -> MemoryType.SEMANTIC; "preference", "preferensi" -> MemoryType.PREFERENCE; else -> MemoryType.PROCEDURAL }
        val m = app.memory.rememberTyped(type, a["text"].orEmpty(), "agent", Certainty.LEARNED, 0.6, 0.5, Privacy.PERSONAL,
            meta = a["keys"]?.takeIf { it.isNotBlank() }?.let { mapOf("keys" to it) } ?: emptyMap()) ?: return fail("Rejected: empty or contains a secret")
        app.saveMemory()
        return ok("Learned (${m.type.label}, reinforced ${m.reinforced}×): ${m.text.take(160)}")
    }

    private fun num(v: String?) = v?.replace(",", ".")?.filter { it.isDigit() || it == '.' }?.toDoubleOrNull()

    private fun tradePlan(a: Map<String, String>): ToolOutcome = try {
        val app = NuckelaveeApp.instance
        val t = app.trades.plan(a["symbol"].orEmpty(), if (a["side"]?.lowercase()?.startsWith("s") == true) TradeSide.SELL else TradeSide.BUY,
            num(a["entry"]) ?: 0.0, num(a["stop"]) ?: 0.0, num(a["target"]), a["strategy"].orEmpty(), a["thesis"].orEmpty(), a["market"].orEmpty(),
            if (a["mode"]?.lowercase() == "real") TradeMode.REAL else TradeMode.PAPER, num(a["size"]) ?: 0.0)
        ok("Logged: ${t.describe()}" + (t.plannedRR?.let { if (it < 2) " RR below 1:2" else "" } ?: " (no target)"))
    } catch (e: TradeRejected) { fail("Rejected: ${e.message}") }

    private fun tradeClose(a: Map<String, String>): ToolOutcome = try {
        val app = NuckelaveeApp.instance
        val t = app.trades.close(a["id"].orEmpty().filter { it.isDigit() }, num(a["exit"]) ?: 0.0, a["lesson"].orEmpty())
        app.learnFromTrades()
        ok("Closed: ${t.describe()}\n" + app.trades.stats(t.strategy).joinToString("\n") { it.lesson() })
    } catch (e: TradeRejected) { fail("Rejected: ${e.message}") }

    private fun scheduleAdd(a: Map<String, String>): ToolOutcome {
        val app = NuckelaveeApp.instance
        val task = a["task"].orEmpty().trim()
        if (task.isBlank()) return fail("empty task")
        val every = LocalSchedules.parseEvery(a["every"].orEmpty()) ?: return fail("Unknown 'every' format: ${a["every"]}")
        val at = a["at"]?.takeIf { it.isNotBlank() }?.let { LocalSchedules.parseAt(it) ?: return fail("Unknown 'at' format: $it") }
            ?: if (every > 0) System.currentTimeMillis() + every else return fail("Fill in 'at' or 'every'")
        val s = LocalSchedules.add(app, task, at, every, a["notify_only"]?.let { onOff(it.lowercase(Locale.ROOT)) } ?: false, a["when"].orEmpty())
        return ok("Scheduled: " + LocalSchedules.describe(s))
    }

    // ---- shell (Shizuku, selalu lewat persetujuan; perintah perusak ditolak)
    private val destructive = Regex("(?i)(\\brm\\s+-[a-z]*r|\\bwipe\\b|\\bmkfs|\\bdd\\s+if=|\\breboot\\b|\\bpm\\s+(uninstall|clear)|\\bsettings\\s+delete|>\\s*/dev/|\\bformat\\b|\\bsetprop\\b|\\bsu\\b)")
    private suspend fun shell(command: String): ToolOutcome {
        if (command.isBlank()) return fail("empty command")
        if (destructive.containsMatchIn(command)) return fail("Command could damage/delete data, rejected; run it yourself if really needed")
        val (code, out) = ShizukuBridge.exec("$command 2>&1", timeoutSec = 30)
        return ToolOutcome(code == 0, "exit $code\n" + out.take(3000))
    }
}
