package id.huzro.app

import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Phone <-> VPS bridge (hybrid mode). The phone opens the outbound connection (no port forwarding / public IP on the phone).
 * The VPS can: send tasks and schedules, request screenshots, answer approvals, show logs on the dashboard,
 * run the Telegram bot, and provide the customer-service knowledge base. If the VPS is down, the phone keeps working on its own (local mode).
 */
object VpsLink : ApprovalSink {
    private lateinit var app: HuzroApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS).build()
    private var job: Job? = null
    @Volatile private var ws: WebSocket? = null
    @Volatile private var closed: CompletableDeferred<Unit>? = null
    val connected = MutableStateFlow(false)

    private fun p() = app.prefs()
    /** Huzro Digital Home: where the representation lives beyond this phone. Defaults to the official home. */
    const val DEFAULT_HOME = "https://api.huzro.com"
    fun baseUrl() = p().getString("vps_url", "").orEmpty().trim().trimEnd('/').ifBlank { DEFAULT_HOME }
    /** Last time this phone's memory was preserved in the Digital Home (0 = never). */
    fun lastPreserved(): Long = if (::app.isInitialized) p().getLong("mem_preserved_at", 0L) else 0L
    private const val PRESERVE_EVERY = 6 * 60 * 60_000L
    private fun token() = p().getString("vps_token", "").orEmpty().trim()
    fun enabled() = p().getBoolean("vps_on", false) && baseUrl().isNotBlank() && token().isNotBlank()

    fun install(a: HuzroApp) {
        app = a
        ApprovalCenter.sinks += this
        TaskQueue.reporters += { msg -> sendJson(JSONObject().put("type", "report").put("text", msg)) }
        UserAsk.listeners += { q -> sendJson(JSONObject().put("type", "question").put("id", q.id).put("text", q.text)) }
        TaskQueue.lifecycle += { t, state, msg ->
            if (t.remoteId > 0) sendReliable(JSONObject().put("type", "task_update").put("task_id", t.remoteId).put("status", state).put("result", msg))
        }
    }

    fun start(a: HuzroApp) {
        app = a
        if (job?.isActive == true) return
        job = scope.launch {
            var backoff = 3000L
            while (isActive) {
                if (!enabled()) { connected.value = false; delay(10_000); continue }
                val done = CompletableDeferred<Unit>()
                closed = done
                val url = baseUrl().replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") +
                    "/ws/device?name=" + android.net.Uri.encode(Build.MANUFACTURER + " " + Build.MODEL)
                val startedAt = System.currentTimeMillis()
                // the token goes in a header, never in the URL, so proxies and logs never see it
                ws = http.newWebSocket(Request.Builder().url(url).header("authorization", "Bearer ${token()}").build(), listener)
                val statusJob = launch {
                    while (isActive) {
                        delay(20_000); sendStatus(); syncEvents()
                        // Keep the representation preserved in the Digital Home, not only on this phone.
                        if (memAiOn() && System.currentTimeMillis() - lastPreserved() > PRESERVE_EVERY) runCatching { pushMemory(app, app.memory.export()) }
                    }
                }
                done.await()
                statusJob.cancel()
                connected.value = false
                // A connection that lasted a while -> retry quickly; repeated failures -> increasingly long backoff.
                backoff = if (System.currentTimeMillis() - startedAt > 60_000) 3000L else (backoff * 2).coerceAtMost(60_000L)
                delay(backoff)
            }
        }
    }

    fun reconnect() { ws?.cancel() }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            connected.value = true
            AppLog.i("VPS connected")
            sendStatus()
            while (true) { val m = outbox.poll() ?: break; if (!webSocket.send(m)) { outbox.add(m); break } }
            if (memAiOn()) app?.let { a -> scope.launch { runCatching { pushMemory(a, a.memory.export()) } } }
        }
        override fun onMessage(webSocket: WebSocket, text: String) { runCatching { handle(JSONObject(text)) }.onFailure { AppLog.e("Corrupt VPS message", it) } }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { finish("closed: $reason") }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            finish(if (response?.code == 401 || response?.code == 403) "VPS token rejected" else (t.message ?: "failed"))
        }
    }

    private fun finish(why: String) {
        if (connected.value) AppLog.w("VPS disconnected ($why) — phone continues in local mode")
        connected.value = false
        closed?.complete(Unit)
    }

    private fun sendJson(o: JSONObject) { if (connected.value) ws?.send(o.toString()) }

    /** Important messages (task status) are queued while the VPS is disconnected, then sent once reconnected. */
    private val outbox = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private fun sendReliable(o: JSONObject) {
        val s = o.toString()
        if (connected.value && ws?.send(s) == true) return
        outbox.add(s)
        while (outbox.size > 200) outbox.poll()
    }

    private fun handle(m: JSONObject) {
        when (m.optString("type")) {
            "task" -> TaskQueue.submit(m.optString("goal"), "vps:" + m.optString("source", "dashboard"), remoteId = m.optLong("task_id"))
            "skill" -> TaskQueue.submit("skill:${m.optString("name")}|${m.optString("input")}", "vps", fastPath = false)
            "stop" -> TaskQueue.stop()
            "pause" -> app.control.pause()
            "resume" -> app.control.resume()
            "approval_answer" -> ApprovalCenter.resolveById(m.optString("id"), m.optBoolean("ok"))
            "answer" -> UserAsk.answer(m.optString("text"))
            "record" -> TwinRecorder.setRecording(app, m.optBoolean("on"))
            "autopilot" -> app.prefs().edit().putBoolean("autopilot", m.optBoolean("on")).apply()
            "learn" -> scope.launch { TaskQueue.report("" + TwinBrain.learn(app)) }
            "screenshot" -> scope.launch { sendScreenshot(m.optString("req")) }
            "ping" -> sendJson(JSONObject().put("type", "pong"))
        }
    }

    private fun sendStatus() {
        val b = app.battery()
        sendJson(JSONObject().put("type", "status").put("data", JSONObject()
            .put("battery", b?.first ?: -1).put("charging", b?.second ?: false).put("temp", app.batteryTemp())
            .put("online", app.online()).put("network", app.networkType())
            .put("a11y", HuzroAccessibilityService.isEnabled()).put("shizuku", ShizukuBridge.status(app))
            .put("recording", TwinRecorder.recording.value).put("autopilot", Autopilot.enabled(app))
            .put("current", TaskQueue.current.value?.let { "#${it.id} ${it.goal}" } ?: "").put("step", TaskQueue.status.value)
            .put("queue", TaskQueue.queueSize()).put("phase", app.agentState.value.phase)
            .put("version", BuildConfigCompat.versionName(app))
            .put("log", JSONArray(AppLog.recent(40)))))
    }

    /** Send new activity logs to the VPS (if the owner allows) for the dashboard and backup. */
    private fun syncEvents() {
        if (!p().getBoolean("vps_sync_logs", false)) return
        val since = p().getLong("vps_synced_at", System.currentTimeMillis() - 86_400_000L)
        val now = System.currentTimeMillis()
        val events = runCatching { app.twin.readRange(since + 1, now) }.getOrDefault(emptyList())
        if (events.isEmpty()) return
        events.chunked(300).forEach { chunk ->
            sendJson(JSONObject().put("type", "events").put("items", JSONArray(chunk.map { JSONObject(it.toJsonLine()) })))
        }
        p().edit().putLong("vps_synced_at", events.maxOf { it.at }).apply()
    }

    private suspend fun sendScreenshot(req: String) {
        val bmp = HuzroAccessibilityService.instance?.let { s -> OverlayService.hiddenWhile { s.captureBitmap() } } ?: return
        val s = 900f / maxOf(bmp.width, bmp.height)
        val small = if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true) else bmp
        val bos = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, 70, bos)
        sendJson(JSONObject().put("type", "screenshot").put("req", req).put("b64", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)))
    }

    // ------------------------------------------------------------ ApprovalSink
    override fun onPending(p: ApprovalCenter.Pending) {
        sendJson(JSONObject().put("type", "approval_request").put("id", p.id).put("title", p.title).put("reason", p.reason)
            .put("timeout_ms", ApprovalCenter.TIMEOUT_MS).put("auto", p.preview?.let { if (it.approve) "auto-approved: ${it.reason}" else "rejected: ${it.reason}" } ?: ""))
    }

    override fun onClosed(p: ApprovalCenter.Pending, result: String) {
        sendJson(JSONObject().put("type", "approval_closed").put("id", p.id).put("result", result))
    }

    // ------------------------------------------------------------ REST
    /** Search the customer-service knowledge base on the VPS (used by the agent when replying to customers). */
    suspend fun kbSearch(a: HuzroApp, q: String, k: Int = 3): List<String> = withContext(Dispatchers.IO) {
        app = a
        if (baseUrl().isBlank() || token().isBlank()) return@withContext emptyList()
        withTimeoutOrNull(8_000) {
            runCatching {
                val body = JSONObject().put("q", q).put("k", k).toString().toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url(baseUrl() + "/api/kb/search").header("authorization", "Bearer ${token()}").post(body).build()
                OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                    val arr = JSONObject(r.body?.string().orEmpty()).optJSONArray("results") ?: JSONArray()
                    (0 until arr.length()).map { arr.getJSONObject(it).optString("text").take(600) }.filter { it.isNotBlank() }
                }
            }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    /** Store memory in the AI (back up / sync this phone's memory to your server so learning persists). */
    fun memAiOn() = p().getBoolean("mem_ai", false)
    suspend fun pushMemory(a: HuzroApp, exportJson: String): String = withContext(Dispatchers.IO) {
        app = a
        if (baseUrl().isBlank() || token().isBlank()) return@withContext "No Digital Home linked"
        withTimeoutOrNull(15_000) {
            runCatching {
                val body = exportJson.toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url(baseUrl() + "/api/memory/push").header("authorization", "Bearer ${token()}").post(body).build()
                OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                    if (r.isSuccessful) { p().edit().putLong("mem_preserved_at", System.currentTimeMillis()).apply(); "Preserved in Digital Home" } else "HTTP ${r.code}"
                }
            }.getOrElse { "Failed: ${it.message}" }
        } ?: "Timed out"
    }
    suspend fun pullMemory(a: HuzroApp): String? = withContext(Dispatchers.IO) {
        app = a
        if (baseUrl().isBlank() || token().isBlank()) return@withContext null
        withTimeoutOrNull(15_000) {
            runCatching {
                val req = Request.Builder().url(baseUrl() + "/api/memory/pull").header("authorization", "Bearer ${token()}").build()
                OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                    if (r.isSuccessful) r.body?.string() else null
                }
            }.getOrNull()
        }
    }

    /** The Huzro Digital World as seen from the Digital Home (null when not linked or unreachable). */
    suspend fun world(a: HuzroApp): JSONObject? = withContext(Dispatchers.IO) {
        app = a
        if (token().isBlank()) return@withContext null
        withTimeoutOrNull(15_000) {
            runCatching {
                val req = Request.Builder().url(baseUrl() + "/api/v1/world?events=30").header("authorization", "Bearer ${token()}").build()
                OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                    if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null
                }
            }.getOrNull()
        }
    }

    /** REST connection test to VPS. */
    suspend fun ping(a: HuzroApp): String = withContext(Dispatchers.IO) {
        app = a
        runCatching {
            val req = Request.Builder().url(baseUrl() + "/api/health").header("authorization", "Bearer ${token()}").build()
            OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                if (r.isSuccessful) "VPS OK: " + r.body?.string().orEmpty().take(120) else "HTTP ${r.code}"
            }
        }.getOrElse { "Failed: ${it.message}" }
    }
}

object BuildConfigCompat {
    fun versionName(a: HuzroApp): String =
        runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName.orEmpty() }.getOrDefault("?")
}
