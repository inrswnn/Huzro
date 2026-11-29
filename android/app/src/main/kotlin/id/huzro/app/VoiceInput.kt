package id.huzro.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Android speech recogniser (built-in STT, no root). Used by the mic button on Home and the overlay,
 * and by "listening mode" (wake word) in the overlay: say "Huzro, ..." or "Hai Nuck, ...".
 * All callbacks on the main thread. State and voice level are published to VoiceBus for the Intelligence Core animation.
 */
class VoiceInput(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    @Volatile var active = false
        private set

    fun available() = SpeechRecognizer.isRecognitionAvailable(ctx) &&
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun localeTag(): String = when (I18n.lang) {
        "id" -> "id-ID"; "zh" -> "zh-CN"; "th" -> "th-TH"; "ru" -> "ru-RU"; "es" -> "es-ES"; "fr" -> "fr-FR"; "hi" -> "hi-IN"
        else -> Locale.getDefault().toLanguageTag()
    }

    /** Listen for one utterance. onPartial for interim text; onFinal(null) when there is no speech / an error. */
    fun listenOnce(onPartial: (String) -> Unit = {}, onFinal: (String?, String?) -> Unit, quiet: Boolean = false) = main.post {
        if (!available()) { onFinal(null, "Microphone permission / speech recognizer not available yet"); return@post }
        stopNow()
        val r = SpeechRecognizer.createSpeechRecognizer(ctx).also { sr = it }
        active = true
        if (!quiet) VoiceBus.listening.value = true
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) { if (!quiet) VoiceBus.level.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() { VoiceBus.level.value = 0f }
            override fun onError(error: Int) {
                done(); onFinal(null, when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission not granted"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognizer needs internet"
                    else -> "Speech recognizer error ($error)"
                })
            }
            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                done(); onFinal(t?.trim()?.takeIf { it.isNotEmpty() }, null)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        })
    }

    private fun done() {
        active = false; VoiceBus.listening.value = false; VoiceBus.level.value = 0f
        main.post { runCatching { sr?.destroy() }; sr = null }
    }

    private fun stopNow() { runCatching { sr?.cancel(); sr?.destroy() }; sr = null; active = false }

    fun stop() = main.post { stopNow(); VoiceBus.listening.value = false; VoiceBus.level.value = 0f }

    companion object {
        private val wake = Regex("(?i)^\\s*(hai|hey|hi|halo|ok|oke)?\\s*(huzro|husro|huzrow|hujro|uzro|nuckelavee|nuck)\\b[,.!\\s]*")

        /** "Huzro, buka WhatsApp" -> "buka WhatsApp"; speech without the wake word -> null. */
        fun stripWake(text: String): String? = wake.find(text)?.let { text.substring(it.range.last + 1).trim() }
    }
}

/**
 * Listening mode (wake word): runs only when enabled by the owner AND the screen is on AND the agent is idle.
 * Relies on the built-in recogniser repeatedly (no extra model); honestly, it uses more battery
 * than a hardware wake word, so it is OFF by default.
 */
class WakeListener(private val ctx: Context, private val onCommand: (String) -> Unit, private val onHeard: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val voice = VoiceInput(ctx)
    @Volatile private var on = false
    private var backoff = 400L

    fun start() { if (on) return; on = true; loop() }
    fun stop() { on = false; voice.stop(); main.removeCallbacksAndMessages(null) }

    private fun allowed(): Boolean {
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        return on && pm.isInteractive && !TaskQueue.busy() && !VoiceBus.speaking.value && !VoiceBus.listening.value && voice.available()
    }

    private fun loop() {
        if (!on) return
        if (!allowed()) { main.postDelayed({ loop() }, 3_000); return }
        voice.listenOnce(quiet = true, onFinal = { text, err ->
            val cmd = text?.let { VoiceInput.stripWake(it) }
            when {
                cmd == null -> backoff = if (err != null) (backoff * 2).coerceAtMost(30_000) else 400L
                cmd.isBlank() -> { backoff = 400L; onHeard() } // only the name was called -> open the panel and listen
                else -> { backoff = 400L; onCommand(cmd) }
            }
            main.postDelayed({ loop() }, backoff)
        })
    }
}
