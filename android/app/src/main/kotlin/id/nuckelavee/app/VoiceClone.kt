package id.nuckelavee.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import id.nuckelavee.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Klien ke Huzro Voice Server milik pengguna (self-hosted). */
class VoiceCloneClient(private val baseUrl: String, private val token: String) : CloneEngine {

    override suspend fun enroll(profileId: String, sample: ByteArray, challenge: ByteArray, phrase: String): EnrollProof =
        withContext(Dispatchers.IO) {
            val b = "----nuck" + UUID.randomUUID().toString().replace("-", "")
            val body = ByteArrayOutputStream()
            body.write("--$b\r\nContent-Disposition: form-data; name=\"phrase\"\r\n\r\n$phrase\r\n".toByteArray())
            fun file(name: String, bytes: ByteArray) {
                body.write("--$b\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"$name.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
                body.write(bytes); body.write("\r\n".toByteArray())
            }
            file("sample", sample); file("challenge", challenge)
            body.write("--$b--\r\n".toByteArray())
            val c = open("/v1/profiles/$profileId/enroll", "POST", 300_000)
            try {
                c.setRequestProperty("content-type", "multipart/form-data; boundary=$b")
                c.outputStream.use { it.write(body.toByteArray()) }
                val txt = read(c)
                val m = MiniJson.obj(txt)
                EnrollProof(m["verified"] == true, (m["similarity"] as? Number)?.toDouble() ?: 0.0, m["reason"]?.toString().orEmpty())
            } finally { c.disconnect() }
        }

    override suspend fun synthesize(profileId: String, text: String): ByteArray = withContext(Dispatchers.IO) {
        val c = open("/v1/profiles/$profileId/speak", "POST", 120_000)
        try {
            c.setRequestProperty("content-type", "application/json")
            c.outputStream.use { it.write(toJson(mapOf("text" to text)).toByteArray()) }
            if (c.responseCode !in 200..299) error("Voice server HTTP ${c.responseCode}")
            c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    override suspend fun delete(profileId: String) = withContext(Dispatchers.IO) {
        val c = open("/v1/profiles/$profileId", "DELETE", 30_000)
        try { if (c.responseCode !in 200..299) error("Voice server HTTP ${c.responseCode}") } finally { c.disconnect() }
    }

    private fun open(path: String, method: String, readTimeout: Int): HttpURLConnection {
        val c = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 15_000; c.readTimeout = readTimeout
        c.doOutput = method == "POST"; c.setRequestProperty("authorization", "Bearer $token")
        return c
    }

    private fun read(c: HttpURLConnection): String {
        val code = c.responseCode
        val t = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) error("Voice server HTTP $code: ${t.take(150)}")
        return t
    }

    companion object {
        fun fromPrefs(app: NuckelaveeApp): VoiceCloneClient? {
            val u = app.prefs().getString("clone_url", "").orEmpty(); val t = app.prefs().getString("clone_token", "").orEmpty()
            return if (u.isBlank() || t.isBlank()) null else VoiceCloneClient(u, t)
        }

        fun service(app: NuckelaveeApp): VoiceCloneService? =
            fromPrefs(app)?.let { VoiceCloneService(app.voiceProfiles, it, app.ledger) }
    }
}

/** Sumber audio PCM s16le mono 24 kHz untuk saluran suara. */
interface PcmSynth { suspend fun synthesize(text: String): ByteArray }

/** Suara klon, selalu melewati VoiceCloneService (izin, verifikasi pemilik, pengungkapan AI, audit). */
class ClonedSynth(
    private val service: VoiceCloneService, private val profileId: String,
    private val use: VoiceUse, private val sessionId: String = UUID.randomUUID().toString(),
) : PcmSynth {
    override suspend fun synthesize(text: String): ByteArray = service.synthesize(profileId, text, use, sessionId)
}

/** Perekam WAV 16 kHz mono untuk sampel suara dan frasa tantangan (butuh izin RECORD_AUDIO). */
class WavRecorder {
    private var rec: AudioRecord? = null
    private var thread: Thread? = null
    private val buf = ByteArrayOutputStream()
    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val r = runCatching { AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2) }.getOrNull() ?: return false
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        rec = r; buf.reset(); r.startRecording(); running = true
        thread = Thread {
            val b = ByteArray(min)
            while (running) { val n = r.read(b, 0, b.size); if (n > 0) synchronized(buf) { buf.write(b, 0, n) } }
        }.also { it.start() }
        return true
    }

    fun stop(): ByteArray {
        running = false; thread?.join(500)
        rec?.let { runCatching { it.stop() }; it.release() }; rec = null
        return Cloud.wav(synchronized(buf) { buf.toByteArray() }, 16000)
    }
}

suspend fun playPcm(pcm: ByteArray, rate: Int = 24000) = withContext(Dispatchers.IO) {
    val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val t = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(maxOf(min, 8192)).setTransferMode(AudioTrack.MODE_STREAM).build()
    t.play(); t.write(pcm, 0, pcm.size)
    delay(400); t.stop(); t.release()
}
