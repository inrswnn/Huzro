package id.huzro.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.huzro.core.*
import kotlinx.coroutines.launch

/** Receive voice messages (Share -> Huzro): transcribe, summarise, draft a reply, decide REPLY/REVIEW/ASK. */
class ShareAudioActivity : ComponentActivity() {
    private lateinit var tts: AndroidTts

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as HuzroApp
        tts = AndroidTts(this)
        @Suppress("DEPRECATION") val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        val mime = intent.type ?: "audio/*"
        setContent {
            MaterialTheme(colorScheme = MonoColors) {
                Surface {
                    val scope = rememberCoroutineScope()
                    var state by remember { mutableStateOf<String?>("Processing voice message…") }
                    var result by remember { mutableStateOf<VoiceMessageResult?>(null) }
                    LaunchedEffect(Unit) {
                        try {
                            val stt = Cloud.stt(app) ?: error("Set an OpenAI-compatible endpoint & key in Huzro for transcription.")
                            val router = AgentRunner(app).buildRouter()
                            val src = uri ?: error("No audio")
                            // Only audio shared by another app: never a raw file path, and never one of Huzro's own files.
                            if (src.scheme != "content" || src.authority?.startsWith(packageName) == true) error("This file can't be opened here.")
                            val bytes = contentResolver.openInputStream(src)!!.use { it.readBytes() }
                            if (bytes.size > 25_000_000) error("Audio too large (max 25 MB).")
                            val h = VoiceMessageHandler(stt, router, PolicyEngine(app.boundaries()), app.callPolicy().config.ownerName)
                            result = h.handle(bytes, mime, "sender", app.autonomy, conv)
                            state = null
                        } catch (e: Exception) { state = "Error: ${e.message}" }
                    }
                    Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState())) {
                        Text(tx("Voice message"), style = MaterialTheme.typography.headlineSmall)
                        state?.let { Text(it) }
                        result?.let { r ->
                            Text("Transkrip: ${r.transcript}", Modifier.padding(top = 8.dp))
                            if (r.summary.isNotBlank()) Text("Summary: ${r.summary}", Modifier.padding(top = 8.dp))
                            Text("Keputusan: ${r.decision} — ${r.reason}", Modifier.padding(top = 8.dp))
                            r.draftReply?.let { d ->
                                Text("Draft reply:\n$d", Modifier.padding(top = 8.dp))
                                Row(Modifier.padding(top = 8.dp)) {
                                    Button(onClick = {
                                        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("reply", d))
                                    }) { Text(tx("Copy")) }
                                    OutlinedButton(onClick = { scope.launch { tts.speak(d) } }, modifier = Modifier.padding(start = 8.dp)) { Text(tx("Read aloud")) }
                                }
                                Text(tx("Sending to the chat app is done by you (paste). Auto-sending needs UI steps that go through the PolicyEngine."),
                                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() { tts.shutdown(); super.onDestroy() }

    companion object { val conv = ConversationState() }
}
