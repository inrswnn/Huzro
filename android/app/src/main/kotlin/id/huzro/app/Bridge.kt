package id.huzro.app

import android.util.Base64
import id.huzro.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress

/** WebSocket server on the phone for the Bluetooth bridge (path B). Shared-token authentication; TLS is future work. */
class BridgeServer(port: Int, private val token: String, private val selector: PathSelector) : WebSocketServer(InetSocketAddress(port)) {
    @Volatile var conn: WebSocket? = null
    @Volatile var lastPingAt = 0L
    @Volatile var channel: BridgeCallChannel? = null

    override fun onOpen(c: WebSocket, h: ClientHandshake) = Unit
    override fun onClose(c: WebSocket, code: Int, reason: String?, remote: Boolean) { if (conn === c) conn = null }
    override fun onError(c: WebSocket?, ex: Exception) = Unit
    override fun onStart() = Unit

    override fun onMessage(c: WebSocket, message: String) {
        val m = runCatching { MiniJson.obj(message) }.getOrNull() ?: return
        when (m["type"]) {
            BridgeProtocol.HELLO ->
                if (BridgeAuth.matches(token, m["token"]?.toString().orEmpty())) { conn = c; c.send(BridgeProtocol.msg(BridgeProtocol.HELLO, "ok" to true)) }
                else c.close(1008, "auth")
            BridgeProtocol.PING -> if (conn === c) { lastPingAt = System.currentTimeMillis(); selector.onPong(); c.send(BridgeProtocol.msg(BridgeProtocol.PONG)) }
            BridgeProtocol.AUDIO_IN -> if (conn === c) {
                val pcm = runCatching { Base64.decode(m["pcm"].toString(), Base64.NO_WRAP) }.getOrNull() ?: return
                channel?.onAudio(pcm)
            }
        }
    }
}

class BridgeCallChannel(private val ws: WebSocket, private val stt: SpeechToText, private val tts: PcmSynth, private val fallback: PcmSynth? = null) : CallChannel {
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)
    fun onAudio(pcm: ByteArray) { inbox.trySend(pcm) }

    override suspend fun listen(timeoutMs: Long): Utterance? {
        val pcm = withTimeoutOrNull(timeoutMs) { inbox.receive() } ?: return null
        val t = runCatching { stt.transcribe(Cloud.wav(pcm, 16_000), "audio/wav", null) }.getOrNull() ?: return null
        return if (t.text.isBlank()) null else Utterance(t.text, t.confidence)
    }

    /** true = audio sent to the bridge; NOT proof that the other party heard it. */
    override suspend fun speak(text: String): Boolean {
        if (!ws.isOpen) return false
        val pcm = runCatching { tts.synthesize(text) }.getOrNull()
            ?: fallback?.let { f -> runCatching { f.synthesize(text) }.getOrNull() } ?: return false
        val chunk = 16_000
        var i = 0
        while (i < pcm.size) {
            val end = minOf(i + chunk, pcm.size)
            ws.send(BridgeProtocol.msg(BridgeProtocol.AUDIO_OUT, "pcm" to Base64.encodeToString(pcm.copyOfRange(i, end), Base64.NO_WRAP),
                "rate" to 24_000, "last" to (end == pcm.size)))
            i = end
        }
        return ws.isOpen
    }

    override fun isConnected() = ws.isOpen
    override suspend fun hangUp() { runCatching { ws.send(BridgeProtocol.msg(BridgeProtocol.CALL_STATE, "state" to "hangup")) } }
}

object BridgeController {
    private var server: BridgeServer? = null
    private var health: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile var selector = PathSelector(BridgeConfig())

    fun isRunning() = server != null
    fun isOnline() = selector.bridgeOnline()

    fun start(app: HuzroApp): String {
        stop()
        val cfg = app.bridgeConfig().copy(enabled = true)
        val token = app.prefs().getString("bridge_token", "").orEmpty()
        if (token.length < 16) return "Token jembatan minimal 16 karakter."
        selector = PathSelector(cfg)
        val s = BridgeServer(cfg.port, token, selector)
        s.isReuseAddr = true
        s.start(); server = s
        health = scope.launch {
            while (true) {
                delay(cfg.pingIntervalSec * 1000L)
                val last = server?.lastPingAt ?: 0L
                if (System.currentTimeMillis() - last > cfg.pingIntervalSec * 1500L) selector.onPingTimeout()
            }
        }
        return "Bridge server running on port ${cfg.port}."
    }

    fun stop() { health?.cancel(); runCatching { server?.stop(500) }; server = null; selector = PathSelector(BridgeConfig()) }

    /** Cloned voice only when the profile is active, verified by its owner, and allowed for CALL_ASSISTANCE. */
    private fun clonedSynth(app: HuzroApp): PcmSynth? {
        val pid = app.prefs().getString("active_voice_profile", "").orEmpty()
        if (pid.isBlank() || !app.voiceProfiles.mayUseCloned(pid, VoiceUse.CALL_ASSISTANCE)) return null
        val svc = VoiceCloneClient.service(app) ?: return null
        return ClonedSynth(svc, pid, VoiceUse.CALL_ASSISTANCE)
    }

    /** Waits for the bridge to connect and opens a voice channel for one call. */
    suspend fun openChannel(app: HuzroApp, waitMs: Long): BridgeCallChannel? {
        val stt = Cloud.stt(app) ?: return null
        val generic = Cloud.tts(app)
        val cloned = clonedSynth(app)
        val tts: PcmSynth = cloned ?: generic ?: return null
        val s = server ?: return null
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            val c = s.conn
            if (c != null && c.isOpen) { val ch = BridgeCallChannel(c, stt, tts, if (cloned != null) generic else null); s.channel = ch; return ch }
            delay(200)
        }
        return null
    }
}
