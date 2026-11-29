package id.nuckelavee.app

import android.content.Intent
import android.net.Uri
import id.nuckelavee.core.ActionClassifier
import id.nuckelavee.core.ActionKind
import id.nuckelavee.core.Decision
import id.nuckelavee.core.Method
import id.nuckelavee.core.PolicyEngine
import id.nuckelavee.core.Risk
import id.nuckelavee.core.Step
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Skill = otomasi RPA yang pasti jalannya (tanpa AI), disimpan sebagai JSON dan bisa diedit di app.
 * Langkah "agent" menyerahkan bagian yang butuh berpikir ke agen layar → hybrid RPA + AI.
 * Tipe langkah: open_app, open_url, tap_text, type, key, scroll, wait, http, notify, agent.
 * Variabel: {{input}}, {{input.0}}, {{input.1}} (input dipisah |), {{last}} (hasil langkah sebelumnya).
 */
object Skills {
    private fun file(app: NuckelaveeApp) = File(app.filesDir, "skills.json")

    val DEFAULT = """
[
  {
    "name": "send_wa",
    "description": "Send WhatsApp to a number. Input: number|message (e.g. 628123456789|Hi there)",
    "steps": [
      {"type": "open_url", "url": "https://wa.me/{{input.0}}?text={{input.1}}"},
      {"type": "wait", "seconds": 4},
      {"type": "agent", "goal": "In WhatsApp, make sure the message is filled in the chat box, then press the send button."}
    ]
  },
  {
    "name": "check_chats",
    "description": "Summarize unread WhatsApp chats (without replying)",
    "steps": [
      {"type": "open_app", "app": "WhatsApp"},
      {"type": "wait", "seconds": 3},
      {"type": "agent", "goal": "Look at the chat list. Name who has unread messages and their latest text. Don't reply to anything."}
    ]
  },
  {
    "name": "check_ip",
    "description": "Example API step: check the phone's public IP and report",
    "steps": [
      {"type": "http", "method": "GET", "url": "https://api.ipify.org?format=json"},
      {"type": "notify", "text": "Phone public IP: {{last}}"}
    ]
  }
]
""".trim()

    fun raw(app: NuckelaveeApp): String = file(app).takeIf { it.exists() }?.readText() ?: DEFAULT

    /** Simpan; melempar exception bila format salah. */
    fun save(app: NuckelaveeApp, json: String) {
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            require(o.optString("name").isNotBlank()) { "Skill #${i + 1} has no name" }
            o.getJSONArray("steps")
        }
        file(app).writeText(arr.toString(2))
    }

    fun all(app: NuckelaveeApp): List<JSONObject> = runCatching {
        val arr = JSONArray(raw(app)); (0 until arr.length()).map { arr.getJSONObject(it) }
    }.getOrDefault(emptyList())

    fun find(app: NuckelaveeApp, name: String) = all(app).firstOrNull { it.optString("name").equals(name.trim(), true) }
}

class SkillRunner(private val app: NuckelaveeApp) {

    suspend fun run(skill: JSONObject, input: String): String {
        val name = skill.optString("name")
        val steps = skill.getJSONArray("steps")
        val parts = input.split("|").map { it.trim() }
        var last = ""
        AppLog.i("Skill '$name' (${steps.length()} steps)")
        fun sub(s: String): String {
            var t = s.replace("{{input}}", input).replace("{{last}}", last)
            parts.forEachIndexed { i, p -> t = t.replace("{{input.$i}}", Uri.encode(p)) }
            return t
        }
        for (i in 0 until steps.length()) {
            val st = steps.getJSONObject(i)
            val type = st.optString("type")
            val label = "Skill $name #${i + 1} ($type)"
            when (type) {
                "open_app" -> AppResolver.launch(app, sub(st.optString("app"))) ?: error("$label: app not found")
                "open_url" -> {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(sub(st.optString("url")))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    (NuckelaveeAccessibilityService.instance ?: app).startActivity(intent)
                }
                "wait" -> delay((st.optDouble("seconds", 1.0).coerceIn(0.2, 60.0) * 1000).toLong())
                "tap_text" -> ui(label, "click_text", mapOf("text" to sub(st.optString("text"))))
                "type" -> ui(label, "type_text", mapOf("text" to sub(st.optString("text")), "field" to st.optString("field")))
                "key" -> ui(label, st.optString("key", "back"), emptyMap())
                "scroll" -> ui(label, "scroll", mapOf("dir" to st.optString("dir", "down")))
                "http" -> last = http(st, ::sub)
                "notify" -> TaskQueue.report("" + sub(st.optString("text")))
                "agent" -> {
                    val r = AgentRunner(app).run(sub(st.optString("goal")), simple = false) { TaskQueue.status.value = it }
                    last = when (r) {
                        is AgentRunner.Outcome.Done -> r.result.message.also { if (r.result.status != id.nuckelavee.core.TaskStatus.COMPLETED) error("$label: ${r.result.status} ${r.result.message}") }
                        is AgentRunner.Outcome.Clarify -> error("$label: the agent needs an answer: ${r.question}")
                        is AgentRunner.Outcome.Error -> error("$label: ${r.message}")
                    }
                }
                else -> error("$label: unknown step type")
            }
            delay(st.optLong("after_ms", 400))
        }
        AppLog.i("Skill '$name' done")
        return last.ifBlank { "Skill '$name' done" }
    }

    /** Langkah layar tetap lewat PolicyEngine: tombol "Kirim/Bayar/Hapus" otomatis minta izin. */
    private suspend fun ui(label: String, op: String, args: Map<String, String>) {
        val svc = NuckelaveeAccessibilityService.instance
        val pkg = svc?.currentPackage().orEmpty()
        val base = if (op == "type_text") ActionKind.FILL else ActionKind.NAVIGATE
        val action = ActionClassifier.elevate(base, op, args["text"].orEmpty())
        val consequential = action in setOf(ActionKind.SEND, ActionKind.PURCHASE, ActionKind.DELETE, ActionKind.PUBLISH, ActionKind.CONFIGURE)
        val step = Step(
            id = "skill-${System.currentTimeMillis()}", title = "$label: $op ${args["text"].orEmpty().take(60)}".trim(), action = action,
            environment = pkg, risk = if (consequential) Risk.MEDIUM else Risk.LOW, consequential = consequential, args = args + ("op" to op),
        )
        val pol = PolicyEngine(app.boundaries()).decide(step, app.autonomy)
        if (pol.decision == Decision.DENY) error("$label blocked by policy: ${pol.reason}")
        if (pol.decision == Decision.ASK && !ApprovalCenter.approve(step, pol.reason)) error("$label not approved")
        val r = UiExecutor(app).execute(step, Method.UI)
        if (!r.attempted) error("$label failed: ${r.detail.orEmpty()}")
    }

    private suspend fun http(st: JSONObject, sub: (String) -> String): String = withContext(Dispatchers.IO) {
        val c = URL(sub(st.getString("url"))).openConnection() as HttpURLConnection
        try {
            c.requestMethod = st.optString("method", "GET").uppercase(); c.connectTimeout = 15_000; c.readTimeout = 30_000
            st.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> c.setRequestProperty(k, sub(h.getString(k))) } }
            st.opt("body")?.let { b -> c.doOutput = true; c.setRequestProperty("content-type", "application/json"); c.outputStream.use { it.write(sub(b.toString()).toByteArray()) } }
            val code = c.responseCode
            val t = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code: ${t.take(200)}")
            t.take(3000)
        } finally { c.disconnect() }
    }
}
