package id.nuckelavee.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import id.nuckelavee.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID

/** STT/TTS awan lewat endpoint kompatibel OpenAI (pengaturan: oa_url, oa_key). Audio dikirim ke penyedia yang Anda pilih. */
object Cloud {
    fun stt(app: NuckelaveeApp): CloudStt? {
        val p = app.prefs(); val url = p.getString("oa_url", "").orEmpty(); val key = p.getString("oa_key", "").orEmpty()
        return if (url.isBlank() || key.isBlank()) null else CloudStt(url, key, p.getString("stt_model", "whisper-1")!!)
    }

    fun tts(app: NuckelaveeApp): CloudTts? {
        val p = app.prefs(); val url = p.getString("oa_url", "").orEmpty(); val key = p.getString("oa_key", "").orEmpty()
        return if (url.isBlank() || key.isBlank()) null else CloudTts(url, key, p.getString("tts_model", "tts-1")!!, p.getString("tts_voice", "alloy")!!)
    }

    /** Bungkus PCM 16-bit mono menjadi WAV. */
    fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) { out.write(v and 255); out.write(v shr 8 and 255); out.write(v shr 16 and 255); out.write(v shr 24 and 255) }
        fun le16(v: Int) { out.write(v and 255); out.write(v shr 8 and 255) }
        out.write("RIFF".toByteArray()); le32(36 + pcm.size); out.write("WAVEfmt ".toByteArray())
        le32(16); le16(1); le16(1); le32(rate); le32(rate * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(pcm.size); out.write(pcm)
        return out.toByteArray()
    }
}

class CloudStt(private val baseUrl: String, private val key: String, private val model: String) : SpeechToText {
    @Suppress("UNCHECKED_CAST")
    override suspend fun transcribe(audio: ByteArray, mime: String, language: String?): Transcript = withContext(Dispatchers.IO) {
        val boundary = "----nuck" + UUID.randomUUID().toString().replace("-", "")
        val ext = when { "wav" in mime -> "wav"; "mpeg" in mime || "mp3" in mime -> "mp3"; "ogg" in mime || "opus" in mime -> "ogg"; "m4a" in mime || "mp4" in mime -> "m4a"; else -> "bin" }
        val body = ByteArrayOutputStream()
        fun field(n: String, v: String) { body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$v\r\n".toByteArray()) }
        field("model", model); field("response_format", "verbose_json"); language?.let { field("language", it) }
        body.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.$ext\"\r\nContent-Type: $mime\r\n\r\n".toByteArray())
        body.write(audio); body.write("\r\n--$boundary--\r\n".toByteArray())
        val c = URL(baseUrl.trimEnd('/') + "/audio/transcriptions").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15_000; c.readTimeout = 120_000
            c.setRequestProperty("authorization", "Bearer $key"); c.setRequestProperty("content-type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("STT HTTP $code: ${text.take(200)}")
            val m = MiniJson.obj(text)
            val segs = (m["segments"] as? List<Map<String, Any?>>).orEmpty()
            val lp = segs.mapNotNull { (it["avg_logprob"] as? Number)?.toDouble() }
            val conf = if (lp.isEmpty()) 0.8 else kotlin.math.exp(lp.average()).coerceIn(0.0, 1.0)
            Transcript((m["text"] as? String).orEmpty().trim(), conf)
        } finally { c.disconnect() }
    }
}

/** Mengembalikan PCM s16le mono 24 kHz. */
class CloudTts(private val baseUrl: String, private val key: String, private val model: String, private val voice: String) : PcmSynth {
    override suspend fun synthesize(text: String): ByteArray = withContext(Dispatchers.IO) {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        val c = URL(baseUrl.trimEnd('/') + "/audio/speech").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15_000; c.readTimeout = 60_000
            c.setRequestProperty("authorization", "Bearer $key"); c.setRequestProperty("content-type", "application/json")
            c.outputStream.use { it.write("""{"model":"${esc(model)}","input":"${esc(text)}","voice":"${esc(voice)}","response_format":"pcm"}""".toByteArray()) }
            if (c.responseCode !in 200..299) error("TTS HTTP ${c.responseCode}")
            c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }
}

/** Suara bawaan Android (offline). Profil suara pribadi memerlukan penyedia kloning; lihat README. */
class AndroidTts(ctx: Context) : SpeechSynthesizer {
    private val ready = CompletableDeferred<Boolean>()
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { st ->
        ready.complete(st == TextToSpeech.SUCCESS)
    }

    override suspend fun speak(text: String, voice: VoiceSettings): Boolean {
        if (!ready.await()) return false
        tts.language = Locale("id", "ID"); tts.setSpeechRate(voice.rate); tts.setPitch(voice.pitch)
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Boolean>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(true) }
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { done.complete(false) }
            override fun onError(utteranceId: String?, errorCode: Int) { done.complete(false) }
        })
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        return withTimeoutOrNull(60_000) { done.await() } ?: false
    }

    fun shutdown() { tts.shutdown() }
}
