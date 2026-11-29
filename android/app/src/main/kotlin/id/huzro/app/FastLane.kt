package id.huzro.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import id.huzro.core.*

/**
 * Fast lane: tasks finish in milliseconds to seconds without waiting for an AI model:
 * 1) QuickActions: simple commands go straight to a tool (alarm, timer, reminder, music, route, search, phone status, notifications).
 * 2) DirectPlans: send WhatsApp without AI (open a pre-filled chat -> tap Send), still through the Orchestrator (permission and proof).
 * 3) Replay: repeat a step sequence that previously succeeded for the same command.
 * If the fast lane is unsure, it backs off and the regular AI agent takes over.
 */
object QuickActions {
    private val ALARM = Regex("(?i)^\\s*(?:tolong\\s+)?(?:pasang|set|bikin|buat|pasangin)?\\s*alarm\\s+(?:jam|pukul|pkl)?\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(pagi|siang|sore|malam)?\\s*(.*)$")
    private val TIMER = Regex("(?i)^\\s*(?:tolong\\s+)?(?:pasang|set|bikin|buat)?\\s*(?:timer|hitung mundur)\\s+(\\d+)\\s*(detik|dtk|menit|mnt|jam)\\s*(.*)$")
    private val REMIND_AT = Regex("(?i)^\\s*(?:tolong\\s+)?(?:ingatkan|ingetin|ingatin|remind)(?:\\s+(?:aku|saya|gue|gw))?\\s+(?:untuk\\s+|buat\\s+)?(.+?)\\s+(?:jam|pukul|pkl)\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(pagi|siang|sore|malam)?\\s*$")
    private val REMIND_IN = Regex("(?i)^\\s*(?:tolong\\s+)?(?:ingatkan|ingetin|ingatin|remind)(?:\\s+(?:aku|saya|gue|gw))?\\s+(?:untuk\\s+|buat\\s+)?(.+?)\\s+(?:dalam|dlm|setelah)\\s+(\\d+)\\s*(menit|mnt|jam)(?:\\s+lagi)?\\s*$")
    private val BATTERY = Regex("(?i)^\\s*(?:cek\\s+)?(?:baterai|batre|batrai|battery|status hp|kondisi hp)(?:\\s+(?:berapa|sisa|hp|sekarang))*\\s*\\??$")
    private val MEDIA = Regex("(?i)^\\s*(putar|play|lanjutkan|lanjut|jeda|pause|stop|berhenti|next|skip|lagu berikutnya|sebelumnya|previous|lagu sebelumnya)(?:\\s+(?:musik|lagu|video))?\\s*$")
    private val ROUTE = Regex("(?i)^\\s*(?:tolong\\s+)?(?:rute|arah|navigasi|jalan|antar|petunjuk arah)\\s+(?:ke\\s+)?(.+)$")
    private val SEARCH_SITE = Regex("(?i)^\\s*(?:cari|cariin|search|carikan)\\s+(.+?)\\s+(?:di|pakai|lewat)\\s+(youtube|google|tokopedia|shopee|tiktok|maps|google maps)\\s*$")
    private val NOTIF = Regex("(?i)^\\s*(?:cek|baca|lihat|rangkum|ringkas)\\s+(?:notif|notifikasi|pemberitahuan)(?:\\s+(?:aku|saya|hp|terbaru|masuk))*\\s*$")
    private val SETTINGS = Regex("(?i)^\\s*(?:buka|bukain)\\s+(?:pengaturan|setelan|setting|settings)\\s+(wifi|wi-fi|internet|bluetooth|tampilan|layar|suara|volume|baterai|aplikasi|lokasi|aksesibilitas|notifikasi|penyimpanan|keamanan|tanggal)\\s*$")
    private val TIME = Regex("(?i)^\\s*(?:jam\\s+berapa|sekarang\\s+jam\\s+berapa|tanggal\\s+berapa|hari\\s+apa)(?:\\s+(?:sekarang|ini|hari ini))*\\s*\\??$")

    private fun hour24(h: Int, part: String?): Int = when (part?.lowercase()) {
        "pagi" -> if (h == 12) 0 else h
        "siang" -> if (h in 1..10) h + 12 else h
        "sore", "malam" -> if (h in 1..11) h + 12 else h
        else -> h
    }

    private suspend fun tool(app: HuzroApp, name: String, args: Map<String, String>): ToolOutcome? {
        if (name in DeviceTools.disabled(app)) return null
        val step = Step("q${System.nanoTime()}", name, ActionKind.READ, "quick", args = args + ("op" to "tool") + ("tool" to name))
        DeviceTools.execute(app, step)
        return DeviceTools.outputs[step.id]
    }

    /** null = not a quick command (leave it to the AI agent). */
    suspend fun handle(app: HuzroApp, goal: String): String? {
        val g = goal.trim()
        ALARM.matchEntire(g)?.let { m ->
            val h = hour24(m.groupValues[1].toInt(), m.groupValues[3].ifBlank { null }); val mi = m.groupValues[2].ifBlank { "00" }.toInt()
            if (h !in 0..23 || mi !in 0..59) return null
            return tool(app, "alarm.set", mapOf("time" to "%02d:%02d".format(h, mi), "label" to m.groupValues[4].trim()))?.output
        }
        TIMER.matchEntire(g)?.let { m ->
            val n = m.groupValues[1].toLong(); val sec = when (m.groupValues[2].lowercase()) { "jam" -> n * 3600; "menit", "mnt" -> n * 60; else -> n }
            return tool(app, "timer.set", mapOf("seconds" to sec.toString(), "label" to m.groupValues[3].trim()))?.output
        }
        REMIND_AT.matchEntire(g)?.let { m ->
            val h = hour24(m.groupValues[2].toInt(), m.groupValues[4].ifBlank { null }); val mi = m.groupValues[3].ifBlank { "00" }.toInt()
            return tool(app, "schedule.add", mapOf("task" to m.groupValues[1].trim(), "at" to "%02d:%02d".format(h, mi), "notify_only" to "true"))?.output
        }
        REMIND_IN.matchEntire(g)?.let { m ->
            val unit = if (m.groupValues[3].lowercase() == "jam") "h" else "m"
            return tool(app, "schedule.add", mapOf("task" to m.groupValues[1].trim(), "at" to "+${m.groupValues[2]}$unit", "notify_only" to "true"))?.output
        }
        if (BATTERY.matches(g) || TIME.matches(g)) return tool(app, "device.status", emptyMap())?.output
        MEDIA.matchEntire(g)?.let { m ->
            val a = when (m.groupValues[1].lowercase()) {
                "putar", "play", "lanjutkan", "lanjut" -> "play"; "jeda", "pause" -> "pause"; "stop", "berhenti" -> "stop"
                "next", "skip", "next song" -> "next"; else -> "previous"
            }
            return tool(app, "media.control", mapOf("action" to a))?.output
        }
        SEARCH_SITE.matchEntire(g)?.let { m ->
            val q = Uri.encode(m.groupValues[1].trim())
            val url = when (m.groupValues[2].lowercase()) {
                "youtube" -> "https://www.youtube.com/results?search_query=$q"
                "tokopedia" -> "https://www.tokopedia.com/search?q=$q"
                "shopee" -> "https://shopee.co.id/search?keyword=$q"
                "tiktok" -> "https://www.tiktok.com/search?q=$q"
                "maps", "google maps" -> return tool(app, "maps.open", mapOf("query" to m.groupValues[1].trim()))?.output
                else -> "https://www.google.com/search?q=$q"
            }
            return tool(app, "browser.open", mapOf("url" to url))?.output
        }
        ROUTE.matchEntire(g)?.let { m -> if (m.groupValues[1].length in 2..80) return tool(app, "maps.open", mapOf("query" to m.groupValues[1].trim(), "mode" to "navigate"))?.output }
        if (NOTIF.matches(g)) return tool(app, "notif.list", emptyMap())?.output
        SETTINGS.matchEntire(g)?.let { m ->
            val page = when (m.groupValues[1].lowercase()) {
                "wi-fi", "wifi" -> "wifi"; "tampilan", "layar" -> "display"; "suara" -> "sound"; "baterai" -> "battery"; "aplikasi" -> "apps"
                "lokasi" -> "location"; "aksesibilitas" -> "accessibility"; "notifikasi" -> "notifications"; "penyimpanan" -> "storage"
                "keamanan" -> "security"; "tanggal" -> "date"; else -> m.groupValues[1].lowercase()
            }
            return tool(app, "settings.open", mapOf("page" to page))?.output
        }
        return null
    }
}

object DirectPlans {
    private val WA = Regex(
        "(?i)^\\s*(?:tolong\\s+)?(?:kirim(?:in|kan)?|chat(?:in)?|wa(?:in)?|whatsapp(?:in)?|pesan(?:in)?|bilang(?:in)?|kabarin|japri)\\s+" +
            "(?:pesan\\s+)?(?:(?:wa|whatsapp)(?:\\s+(?:business|bisnis))?\\s+)?(?:ke\\s+)?(.+?)\\s*" +
            "(?:(?:di|lewat|via|pakai|pake)\\s+(?:wa|whatsapp)(?:\\s+(?:business|bisnis))?\\s*)?" +
            "(?::|,|\\s+(?:bilang(?:in)?|isinya|pesannya|yang isinya|kalau|kalo|bahwa)\\s+)\\s*(.+)$",
    )
    private val MENTIONS_WA = Regex("(?i)\\b(wa|whatsapp|whatsappin|wain)\\b")

    data class WaIntent(val who: String, val text: String, val business: Boolean)

    fun parseWa(goal: String): WaIntent? {
        if (!MENTIONS_WA.containsMatchIn(goal)) return null
        val m = WA.matchEntire(goal.trim()) ?: return null
        val who = m.groupValues[1].trim().removePrefix("si ").trim()
        val text = m.groupValues[2].trim().trim('"', '“', '”')
        if (who.isBlank() || who.length > 40 || text.isBlank() || Regex("(?i)\\b(lalu|terus|kemudian|setelah itu)\\b").containsMatchIn(text)) return null
        return WaIntent(who, text, Regex("(?i)business|bisnis").containsMatchIn(goal))
    }

    /** Exactly one number for this name; null if none/ambiguous (the AI agent will ask). */
    fun resolveNumber(app: HuzroApp, who: String): Pair<String, String>? {
        val digits = who.filter { it.isDigit() }
        if (digits.length >= 8 && digits.length >= who.count { !it.isWhitespace() } - 2) return who to digits
        if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(who))
        val rows = mutableListOf<Pair<String, String>>()
        app.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
            while (c.moveToNext() && rows.size < 10) rows += c.getString(0).orEmpty() to c.getString(1).orEmpty()
        }
        val exact = rows.filter { it.first.equals(who, true) }.ifEmpty { rows }
        val byNumber = exact.distinctBy { it.second.filter { ch -> ch.isDigit() }.takeLast(9) }
        val names = byNumber.map { it.first.lowercase() }.distinct()
        return if (byNumber.size == 1 && names.size == 1) byNumber.first().let { it.first to it.second } else null
    }

    /** Send WhatsApp without AI. null = cannot be confirmed -> use the AI agent. */
    suspend fun waSend(app: HuzroApp, goal: String, origin: Origin, orch: Orchestrator, onStep: (String) -> Unit): TaskResult? {
        val w = parseWa(goal) ?: return null
        if (SecretFilter.containsSecret(w.text)) return null
        val (name, number) = resolveNumber(app, w.who) ?: return null
        val svc = HuzroAccessibilityService.instance ?: return null
        val pkg = if (w.business) "com.whatsapp.w4b" else "com.whatsapp"
        val intent = IntentContract(goal, "WhatsApp message sent to $name")
        val id = "wa-${System.currentTimeMillis()}"
        onStep("Opening WhatsApp chat $name")
        val open = Step("$id.1", "wa.open($name)", ActionKind.NAVIGATE, "whatsapp",
            args = mapOf("op" to "tool", "tool" to "wa.open", "phone" to number, "text" to w.text, "business" to w.business.toString(), "ctx" to name))
        val r1 = orch.run(TaskContract("$id.1", intent, listOf(open), maxAttemptsPerStep = 1))
        if (r1.status != TaskStatus.COMPLETED) return null
        if (!svc.awaitPackage(pkg, 6000)) return null
        val (x, y) = svc.awaitViewId("$pkg:id/send", 5000) ?: return null
        onStep("Sending to $name")
        val send = RiskClassifier.elevate(Step("$id.2", "Send WhatsApp to $name — message: “${w.text.take(80)}”", ActionKind.SEND, pkg,
            risk = Risk.MEDIUM, consequential = true, origin = origin, expected = w.text.take(30),
            args = mapOf("op" to "tap", "x" to x.toInt().toString(), "y" to y.toInt().toString(), "text" to "Kirim", "label" to "Kirim send", "ctx" to name)))
        val r2 = orch.run(TaskContract("$id.2", intent, listOf(send), maxAttemptsPerStep = 1))
        // Once the Send button has been tried, do not hand over to the AI agent (it could be sent twice): report as is.
        return if (r2.status == TaskStatus.COMPLETED) TaskResult(TaskStatus.COMPLETED, id, listOf(open.id, send.id), "WhatsApp message sent to $name (fast lane).")
            else r2
    }
}

object Replay {
    /** Replay a macro. null = failed midway (the AI agent continues from the current screen). */
    suspend fun run(app: HuzroApp, m: Macro, orch: Orchestrator, origin: Origin, onStep: (String) -> Unit): TaskResult? {
        val src = AccessibilityScreenSource(app)
        val intent = IntentContract(m.goal, m.goal)
        val done = mutableListOf<String>()
        var effects = 0
        m.steps.forEachIndexed { i, ms ->
            if (app.control.stopRequested) return TaskResult(TaskStatus.STOPPED, "replay", done, "Stopped by the user")
            val snap = if (ms.op == "tap" || ms.op == "long_press") src.capture(Perception.TREE) else null
            val step0 = app.macros.materialize(ms, snap, "r$i") ?: return null
            val step = if (step0.consequential) step0.copy(origin = origin) else step0
            onStep(step.title)
            val r = orch.run(TaskContract("replay.$i", intent, listOf(step), maxAttemptsPerStep = 1))
            when (r.status) {
                TaskStatus.COMPLETED -> { done += step.id; if (step.consequential) effects++ }
                TaskStatus.DENIED_BY_USER, TaskStatus.STOPPED, TaskStatus.BLOCKED -> return r
                // A real-effect action already happened: do not let the AI agent repeat it, just report.
                else -> return if (effects > 0) r else null
            }
        }
        return TaskResult(TaskStatus.COMPLETED, "replay", done, "Done via fast lane (replayed ${m.steps.size} steps that worked before).")
    }
}
