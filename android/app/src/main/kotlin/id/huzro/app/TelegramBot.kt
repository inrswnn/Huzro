package id.huzro.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import id.huzro.core.ApprovalLearner
import id.huzro.core.MemoryLayer
import id.huzro.core.SeedMemory
import id.huzro.core.InsightKind
import id.huzro.core.InsightStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Telegram bot straight from the phone (long polling, no server). Modes:
 *  PHONE = bot on the phone; VPS = bot on the VPS (the phone only reports to the VPS); HYBRID = VPS first, the phone takes over if the VPS drops.
 * Serves a single owner (chat ID) only. A regular message = a new task, or an answer when the agent is asking.
 */
object TelegramBot : ApprovalSink {
    private lateinit var app: HuzroApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(70, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private var job: Job? = null
    private var offset = 0L
    val connected = MutableStateFlow(false)
    private val approvalMsg = HashMap<String, Long>()

    private val token get() = app.prefs().getString("tg_token", "").orEmpty().trim()
    private val chatId get() = app.prefs().getString("tg_chat", "").orEmpty().trim()
    fun mode(): String = app.prefs().getString("tg_mode", "PHONE") ?: "PHONE"
    private fun api(m: String) = "https://api.telegram.org/bot$token/$m"

    /** Send directly from the phone? (VPS mode: the server sends; HYBRID: the phone only when the VPS is down.) */
    private fun direct(): Boolean = when (mode()) {
        "VPS" -> false
        "HYBRID" -> !VpsLink.connected.value
        else -> true
    }

    fun install(a: HuzroApp) {
        app = a
        ApprovalCenter.sinks += this
        TaskQueue.reporters += { msg -> if (direct()) scope.launch { send(msg) } }
        UserAsk.listeners += { q -> if (direct()) scope.launch { send("${q.text}\n\n(reply to this message with your answer)") } }
    }

    fun start(a: HuzroApp) {
        app = a
        if (job?.isActive == true) return
        job = scope.launch {
            var backoff = 2000L
            setCommands()
            while (isActive) {
                if (token.isBlank() || !direct()) { connected.value = false; delay(10_000); continue }
                try {
                    poll()
                    if (!connected.value) { connected.value = true; AppLog.i("Telegram connected") }
                    backoff = 2000L
                } catch (e: Exception) {
                    if (!isActive) break
                    if (connected.value) AppLog.w("Telegram disconnected: ${e.message}")
                    connected.value = false
                    delay(if (e.message?.contains("409") == true) 60_000L else backoff)
                    backoff = (backoff * 2).coerceAtMost(60_000L)
                }
            }
        }
    }

    fun restart(a: HuzroApp) { job?.cancel(); job = null; connected.value = false; start(a) }

    // ------------------------------------------------------------ polling
    private fun poll() {
        val url = api("getUpdates") + "?timeout=50&offset=$offset&allowed_updates=" + android.net.Uri.encode("[\"message\",\"callback_query\"]")
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (r.code == 401) error("Wrong Telegram token (401)")
            if (r.code == 409) error("409: bot is in use elsewhere (VPS?)")
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val arr = JSONObject(body).optJSONArray("result") ?: return
            for (i in 0 until arr.length()) {
                val u = arr.getJSONObject(i)
                offset = u.getLong("update_id") + 1
                runCatching { handle(u) }.onFailure { AppLog.e("Failed to process Telegram message", it) }
            }
        }
    }

    private fun handle(u: JSONObject) {
        u.optJSONObject("callback_query")?.let { onCallback(it); return }
        val m = u.optJSONObject("message") ?: return
        val chat = m.getJSONObject("chat")
        val from = chat.getLong("id").toString()
        val text = m.optString("text").trim()
        if (text.isBlank()) return
        // Pairing: the owner proves they hold the phone by sending "/start <code>" with the code shown in the app.
        // Without it, anyone who found the bot first could take control of the phone.
        if (chatId.isBlank()) {
            val code = text.substringAfter("/start", "").trim()
            if (text.startsWith("/start") && chat.optString("type") == "private" && code.isNotEmpty() && TelegramPairing.matches(app, code)) {
                app.prefs().edit().putString("tg_chat", from).apply()
                TelegramPairing.clear(app)
                AppLog.i("Telegram owner paired")
            } else {
                if (code.isNotEmpty()) TelegramPairing.failed(app)
                AppLog.w("Telegram message ignored: bot is not paired yet (send /start with the code shown in Huzro)")
                return
            }
        }
        if (from != chatId) { AppLog.w("Message from unknown chat ignored"); return }
        scope.launch { onCommand(text) }
    }

    private suspend fun onCommand(text: String) {
        val cmd = text.substringBefore(' ').substringBefore('@').lowercase()
        val arg = text.substringAfter(' ', "").trim()
        when (cmd) {
            "/start", "/help" -> send(HELP + "\n\n" + app.statusSummary())
            "/status" -> send(app.statusSummary())
            "/task" -> if (arg.isBlank()) send("Write the task, e.g. /task open WhatsApp and summarize unread chats") else queued(TaskQueue.submit(arg, "telegram"))
            "/stop" -> send(TaskQueue.stop())
            "/pause" -> { app.control.pause(); send("Agent paused. /resume to continue.") }
            "/resume" -> { app.control.resume(); send("Agent resumed.") }
            "/screenshot", "/screen" -> screenshot()
            "/logs" -> send("Latest logs:\n" + AppLog.text(60).takeLast(3800))
            "/rekam", "/record" -> {
                val on = when (arg.lowercase()) { "on", "nyala" -> true; "off", "mati" -> false; else -> !TwinRecorder.recording.value }
                TwinRecorder.setRecording(app, on); send(if (on) "● Activity recording ON" else "○ Activity recording OFF")
            }
            "/pelajari", "/belajar", "/learn" -> { send("Starting to learn from logs…"); send(TwinBrain.learn(app, fullHistory = arg == "semua")) }
            "/rutinitas", "/routines" -> send(TwinBrain.insights(app).filter { it.kind == InsightKind.ROUTINE && it.status != InsightStatus.REJECTED }
                .joinToString("\n") { "• ${it.meta["time"].orEmpty().ifBlank { "--:--" }} ${it.text}${if (it.autoRun) " (otomatis)" else ""}" }
                .ifBlank { "No routines learned yet." })
            "/approval" -> send(app.approvals.all().take(15).joinToString("\n") { (_, s) ->
                "• ${ApprovalLearner.pct(s.rate)} (${s.approved}✓ ${s.denied}✕, auto ${s.auto}) ${s.title.take(70)}"
            }.ifBlank { "No approval data yet." })
            "/autopilot" -> {
                val on = arg.lowercase() in setOf("on", "nyala")
                if (arg.isNotBlank()) app.prefs().edit().putBoolean("autopilot", on).apply()
                send("Autopilot chat replies: " + if (Autopilot.enabled(app)) "ON" else "OFF")
            }
            "/skills" -> send("Skill:\n" + Skills.all(app).joinToString("\n") { "• ${it.optString("name")}: ${it.optString("description")}" } + "\n\nRun: /skill name input")
            "/skill" -> {
                val name = arg.substringBefore(' ')
                if (Skills.find(app, name) == null) send("Skill '$name' not found. See /skills")
                else queued(TaskQueue.submit("skill:$name|${arg.substringAfter(' ', "")}", "telegram", fastPath = false))
            }
            "/ajari", "/lupakan", "/teach", "/remember", "/forget" -> send(TaskQueue.teach(text) ?: "Example: /teach when I say order coffee, open GoFood then pick Kopi Kenangan")
            "/memori", "/memory" -> send("Memory: ${app.memory.all().size} items (starter ${SeedMemory.count(app.memory)}).\n" +
                (if (arg.isBlank()) "Search: /memory keyword" else app.memory.retrieveResolved(arg, MemoryLayer.values().toSet(), 8).joinToString("\n") { "• " + it.text.take(200) }.ifBlank { "No matches." }))
            "/jurnal", "/journal" -> send(app.trades.stats().joinToString("\n") { "• " + it.lesson() }.ifBlank { "Trading journal is empty." } +
                "\n\nOpen positions: " + app.trades.open().joinToString("; ") { it.describe() }.ifBlank { "-" })
            "/catat", "/note" -> send(if (arg.isBlank()) "Example: /note met Budi about the bag order" else LifeSurface.handle(app, "catat: $arg") ?: "Not noted.")
            "/recall" -> send(if (arg.isBlank()) "Ask your memory, e.g. /recall who did I meet last week" else LifeSurface.answer(app, arg))
            "/hariini", "/today" -> send(app.lifelog.day(app.lifelog.dayKey(System.currentTimeMillis())).takeLast(20).joinToString("\n") { "• " + it.line() }.ifBlank { "No moments today yet." })
            "/antrean", "/queue" -> send("Queue: ${TaskQueue.queueSize()}\nNow: ${TaskQueue.current.value?.goal ?: "-"}")
            else -> {
                if (text.startsWith("/")) { send("Unknown command. /help"); return }
                TaskQueue.teach(text)?.let { send(it); return }
                if (UserAsk.answer(text)) { send("Answer forwarded to the agent"); return }
                queued(TaskQueue.submit(text, "telegram"))
            }
        }
    }

    private suspend fun queued(t: TaskQueue.Task) {
        val busy = TaskQueue.current.value != null && TaskQueue.current.value?.id != t.id
        send("Task #${t.id} received" + if (busy) " (queued #${TaskQueue.queueSize()})" else "")
    }

    private suspend fun screenshot() {
        val bmp = HuzroAccessibilityService.instance?.let { s -> OverlayService.hiddenWhile { s.captureBitmap() } }
            ?: ShizukuBridge.screencapPng()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (bmp == null) { send("Screenshot failed (accessibility/Shizuku not active, or screen off)"); return }
        val bos = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos)
        sendPhoto(bos.toByteArray(), HuzroAccessibilityService.instance?.currentPackage().orEmpty())
    }

    private fun onCallback(cb: JSONObject) {
        val data = cb.optString("data")
        val from = cb.getJSONObject("from").getLong("id").toString()
        val msg = cb.optJSONObject("message")
        scope.launch {
            if (from != chatId) return@launch
            val p = data.split(':')
            var note = "No longer valid"
            if (p.size == 3 && p[0] == "ap" && ApprovalCenter.resolveById(p[1], p[2] == "1")) note = if (p[2] == "1") "Approved" else "Rejected"
            call("answerCallbackQuery", mapOf("callback_query_id" to cb.getString("id"), "text" to note))
            if (msg != null) call("editMessageText", mapOf("chat_id" to chatId, "message_id" to msg.getLong("message_id").toString(), "text" to msg.optString("text") + "\n\n→ $note"))
        }
    }

    // ------------------------------------------------------------ ApprovalSink
    override fun onPending(p: ApprovalCenter.Pending) {
        if (!direct()) return
        scope.launch {
            val kb = JSONObject().put("inline_keyboard", JSONArray().put(JSONArray()
                .put(JSONObject().put("text", "Approve").put("callback_data", "ap:${p.id}:1"))
                .put(JSONObject().put("text", "Reject").put("callback_data", "ap:${p.id}:0"))))
            val auto = "\n" + p.timeoutLine()
            send("Huzro needs approval\n" + p.detail.text() + auto, kb)?.let { approvalMsg[p.id] = it }
        }
    }

    override fun onClosed(p: ApprovalCenter.Pending, result: String) {
        if (!direct()) return
        scope.launch {
            val id = approvalMsg.remove(p.id)
            if (id != null) call("editMessageText", mapOf("chat_id" to chatId, "message_id" to id.toString(), "text" to "Approval: ${p.title}\n→ $result"))
            if (result.startsWith("auto")) send("$result: ${p.title}")
        }
    }

    // ------------------------------------------------------------ send
    /** Returns the message_id of the last message (for editing). */
    suspend fun send(text: String, markup: JSONObject? = null): Long? {
        if (token.isBlank() || chatId.isBlank()) return null
        var last: Long? = null
        for (chunk in text.chunked(4000)) {
            val params = mutableMapOf("chat_id" to chatId, "text" to chunk, "disable_web_page_preview" to "true")
            if (markup != null) params["reply_markup"] = markup.toString()
            last = call("sendMessage", params)?.optJSONObject("result")?.optLong("message_id")
        }
        return last
    }

    private fun sendPhoto(jpg: ByteArray, caption: String) {
        if (token.isBlank() || chatId.isBlank()) return
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId).addFormDataPart("caption", caption.take(1000))
            .addFormDataPart("photo", "screen.jpg", jpg.toRequestBody("image/jpeg".toMediaType())).build()
        runCatching { http.newCall(Request.Builder().url(api("sendPhoto")).post(body).build()).execute().close() }
            .onFailure { AppLog.e("Failed to send photo", it) }
    }

    private fun call(method: String, params: Map<String, String>): JSONObject? {
        val fb = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
        return runCatching {
            http.newCall(Request.Builder().url(api(method)).post(fb).build()).execute().use { r ->
                val t = r.body?.string().orEmpty()
                if (!r.isSuccessful) { AppLog.w("Telegram $method HTTP ${r.code}: ${t.take(150)}"); null } else JSONObject(t)
            }
        }.getOrNull()
    }

    private fun setCommands() {
        if (token.isBlank()) return
        val cmds = JSONArray()
        listOf(
            "task" to "Give a task", "status" to "Phone & agent status", "screenshot" to "Send screen now", "stop" to "Stop task",
            "pause" to "Jeda", "resume" to "Resume", "rekam" to "Turn activity recording on/off", "pelajari" to "Learn from logs",
            "rutinitas" to "Learned routines", "approval" to "Approval rate", "autopilot" to "Autopilot chat replies (on/off)",
            "skills" to "List skills", "skill" to "Run skill", "logs" to "Latest logs", "antrean" to "Task queue",
        ).forEach { (c, d) -> cmds.put(JSONObject().put("command", c).put("description", d)) }
        call("setMyCommands", mapOf("commands" to cmds.toString()))
    }

    private val HELP = """
Huzro — your digital twin on this phone
Teach me: "teach: …", "remember: …", "forget: …" (/memory search, /journal trading)
Send a task as a normal message, e.g.:
"open WhatsApp, find Budi chat, send: your order has shipped"

/status · /screenshot · /stop · /pause · /resume
/record on|off — record activity (learning material)
/learn — learn from logs now
/routines · /approval · /autopilot on|off
/skills · /skill name input · /logs · /queue
""".trim()
}

/** One-time pairing code shown in the app; the owner sends "/start <code>" to the bot to link their chat. */
object TelegramPairing {
    private const val KEY = "tg_pair_code"

    /** Current code, created on first use. Six digits, random, single use. */
    fun code(app: HuzroApp): String {
        app.prefs().getString(KEY, null)?.takeIf { it.length == 6 }?.let { return it }
        val c = (java.security.SecureRandom().nextInt(900_000) + 100_000).toString()
        app.prefs().edit().putString(KEY, c).apply()
        return c
    }

    fun matches(app: HuzroApp, sent: String): Boolean {
        val want = app.prefs().getString(KEY, null) ?: return false
        return java.security.MessageDigest.isEqual(want.toByteArray(), sent.trim().toByteArray())
    }

    /** After 5 wrong codes the code is replaced, so it cannot be guessed by trying many numbers. */
    fun failed(app: HuzroApp) {
        val n = app.prefs().getInt("tg_pair_fail", 0) + 1
        if (n >= 5) { app.prefs().edit().remove(KEY).putInt("tg_pair_fail", 0).apply(); AppLog.w("Telegram pairing code replaced after wrong attempts") }
        else app.prefs().edit().putInt("tg_pair_fail", n).apply()
    }

    fun clear(app: HuzroApp) { app.prefs().edit().remove(KEY).remove("tg_pair_fail").apply() }
}
