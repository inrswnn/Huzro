package id.huzro.core

enum class SkillOrigin { BUILTIN, USER, AGENT }

/** Self-expansion pipeline stage (section 11). */
enum class SkillStage(val label: String) {
    DRAFT("Draf"), SANDBOX_PASSED("Lolos uji sandbox"), VALIDATED("Validated"), SECURITY_PASSED("Passed security check"),
    AWAITING_APPROVAL("Waiting for your approval"), DEPLOYED("Aktif"), REJECTED("Rejected"), DISABLED("Disabled"),
}

/** Skill/tool metadata in the registry (section 10). */
data class SkillMeta(
    val name: String,
    val description: String,
    val version: Int = 1,
    val permissions: Set<ActionKind> = emptySet(),
    val inputSchema: String = "",
    val outputSchema: String = "",
    val origin: SkillOrigin = SkillOrigin.USER,
    val stage: SkillStage = SkillStage.DEPLOYED,
    val runs: Int = 0,
    val successes: Int = 0,
    val lastRunAt: Long = 0,
    val history: List<String> = emptyList(),
    val issues: List<String> = emptyList(),
) {
    /** Reliability score (Laplace): 0..1, 0.5 with no data. */
    val reliability: Double get() = (successes + 1.0) / (runs + 2.0)

    fun ran(ok: Boolean, at: Long, note: String = "") = copy(runs = runs + 1, successes = successes + if (ok) 1 else 0, lastRunAt = at,
        history = (history + "$at|${if (ok) "ok" else "gagal"}|${note.take(80)}").takeLast(20))

    fun toMap() = mapOf("name" to name, "desc" to description, "v" to version, "perm" to permissions.map { it.name }, "in" to inputSchema,
        "out" to outputSchema, "org" to origin, "st" to stage, "runs" to runs, "ok" to successes, "last" to lastRunAt, "hist" to history, "iss" to issues)

    companion object {
        fun fromMap(m: Map<String, Any?>): SkillMeta? = runCatching {
            fun s(k: String) = m[k]?.toString().orEmpty()
            SkillMeta(s("name"), s("desc"), (m["v"] as? Number)?.toInt() ?: 1,
                (m["perm"] as? List<*>)?.mapNotNull { runCatching { ActionKind.valueOf(it.toString()) }.getOrNull() }.orEmpty().toSet(),
                s("in"), s("out"), runCatching { SkillOrigin.valueOf(s("org")) }.getOrDefault(SkillOrigin.USER),
                runCatching { SkillStage.valueOf(s("st")) }.getOrDefault(SkillStage.DEPLOYED), (m["runs"] as? Number)?.toInt() ?: 0,
                (m["ok"] as? Number)?.toInt() ?: 0, (m["last"] as? Number)?.toLong() ?: 0, (m["hist"] as? List<*>)?.map { it.toString() }.orEmpty(),
                (m["iss"] as? List<*>)?.map { it.toString() }.orEmpty())
        }.getOrNull()
    }
}

data class SandboxReport(val ok: Boolean, val rendered: List<String>, val problems: List<String>)

/**
 * Safe self-expansion: new capabilities (made by the owner or proposed by the agent) MUST pass
 * CREATE -> SANDBOX TEST -> VALIDATE -> SECURITY CHECK -> USER APPROVAL (if needed) -> DEPLOY.
 * Capabilities created by the agent never get direct access to sensitive functions.
 */
object SkillForge {
    val allowedTypes = setOf("open_app", "open_url", "tap_text", "type", "key", "scroll", "wait", "http", "notify", "agent")
    private val name = Regex("^[a-z0-9_]{2,40}$")
    private val money = Regex("(?i)\\b(bayar|beli|checkout|transfer|kirim uang|pay|buy|top ?up|tarik tunai|withdraw)\\b")
    private val send = Regex("(?i)\\b(kirim|send|posting|post|publish|unggah|upload|balas|reply)\\b")
    private val credential = Regex("(?i)(password|kata sandi|sandi|pin|otp|token|api.?key)")

    fun permissionsOf(steps: List<Map<String, Any?>>): Set<ActionKind> = steps.flatMap { st ->
        val t = st["type"]?.toString().orEmpty()
        val label = (st["text"] ?: st["label"] ?: st["goal"] ?: "").toString()
        when (t) {
            "open_app", "open_url", "scroll", "key" -> listOf(ActionKind.NAVIGATE)
            "type" -> listOf(ActionKind.FILL)
            "tap_text" -> listOf(when { money.containsMatchIn(label) -> ActionKind.PURCHASE; send.containsMatchIn(label) -> ActionKind.SEND; else -> ActionKind.NAVIGATE })
            "http" -> listOf(if ((st["method"]?.toString() ?: "GET").uppercase() == "GET") ActionKind.READ else ActionKind.SEND)
            "agent" -> listOf(ActionKind.NAVIGATE) + (if (money.containsMatchIn(label)) listOf(ActionKind.PURCHASE) else emptyList()) +
                (if (send.containsMatchIn(label)) listOf(ActionKind.SEND) else emptyList())
            else -> listOf(ActionKind.READ)
        }
    }.toSet()

    /** VALIDATE: structure and required fields. */
    @Suppress("UNCHECKED_CAST")
    fun validate(skill: Map<String, Any?>): List<String> {
        val errs = mutableListOf<String>()
        val n = skill["name"]?.toString().orEmpty()
        if (!name.matches(n)) errs += "Name must be lowercase letters/digits/_ (2-40 characters)"
        if (skill["description"]?.toString().isNullOrBlank()) errs += "Deskripsi wajib diisi"
        val steps = skill["steps"] as? List<Map<String, Any?>>
        if (steps.isNullOrEmpty()) return errs + "A skill must have steps"
        if (steps.size > 30) errs += "At most 30 steps"
        steps.forEachIndexed { i, st ->
            val t = st["type"]?.toString().orEmpty()
            val at = "Step ${i + 1} ($t)"
            if (t !in allowedTypes) { errs += "$at: type not allowed"; return@forEachIndexed }
            val need = when (t) { "open_app" -> "app"; "open_url", "http" -> "url"; "tap_text", "type", "notify" -> "text"; "key" -> "key"; "agent" -> "goal"; else -> null }
            if (need != null && st[need]?.toString().isNullOrBlank()) errs += "$at: field \"$need\" required"
            if (t == "wait" && ((st["seconds"] as? Number)?.toDouble() ?: 0.0) !in 0.0..60.0) errs += "$at: wait 0-60 seconds"
        }
        return errs
    }

    /** SECURITY CHECK: secrets, unsafe URLs, money actions, and special restrictions for agent-made skills. */
    @Suppress("UNCHECKED_CAST")
    fun security(skill: Map<String, Any?>, origin: SkillOrigin): List<String> {
        val issues = mutableListOf<String>()
        val steps = skill["steps"] as? List<Map<String, Any?>> ?: return issues
        steps.forEachIndexed { i, st ->
            val all = st.values.joinToString(" ") { it.toString() }
            val at = "Step ${i + 1}"
            if (SecretFilter.containsSecret(all)) issues += "$at contains a secret (password/OTP/key) — forbidden"
            if (credential.containsMatchIn(st["text"]?.toString().orEmpty()) && st["type"] == "type") issues += "$at types credentials — forbidden"
            val url = st["url"]?.toString().orEmpty()
            if (url.isNotBlank() && !url.startsWith("https://") && !url.startsWith("{{")) issues += "$at uses an insecure URL (https required)"
            if (origin == SkillOrigin.AGENT && st["type"] == "http" && (st["method"]?.toString() ?: "GET").uppercase() != "GET")
                issues += "$at: agent-made skills must not send data out (HTTP ${st["method"]})"
        }
        return issues
    }

    /** Security issues that block entirely (vs. those that only need the owner's approval). */
    fun blocking(issues: List<String>) = issues.filter { it.contains("forbidden") || it.contains("must not") || it.contains("dilarang") || it.contains("must not") }

    /** SANDBOX TEST: a "dry" run: fill the template, check variables, no real effects at all. */
    @Suppress("UNCHECKED_CAST")
    fun sandbox(skill: Map<String, Any?>, input: String, appInstalled: (String) -> Boolean = { true }): SandboxReport {
        val steps = skill["steps"] as? List<Map<String, Any?>> ?: return SandboxReport(false, emptyList(), listOf("No steps"))
        val parts = input.split("|")
        val problems = mutableListOf<String>(); val out = mutableListOf<String>()
        fun fill(s: String): String {
            var r = s.replace("{{input}}", input).replace("{{last}}", "<previous result>")
            Regex("\\{\\{input\\.(\\d+)\\}\\}").findAll(s).forEach { m ->
                val idx = m.groupValues[1].toInt()
                if (idx >= parts.size || parts[idx].isBlank()) problems += "Input part ${idx} is empty (separate inputs with |)"
                r = r.replace(m.value, parts.getOrNull(idx).orEmpty())
            }
            if (Regex("\\{\\{[^}]+\\}\\}").containsMatchIn(r)) problems += "Variabel tak dikenal di: $s"
            return r
        }
        steps.forEachIndexed { i, st ->
            val t = st["type"].toString()
            val desc = when (t) {
                "open_app" -> "open ${fill(st["app"].toString())}".also { if (!appInstalled(fill(st["app"].toString()))) problems += "App ${st["app"]} is not installed" }
                "open_url" -> "open ${fill(st["url"].toString())}"
                "http" -> "${(st["method"] ?: "GET")} ${fill(st["url"].toString())}"
                "wait" -> "wait ${st["seconds"]} s"
                "agent" -> "agent: ${fill(st["goal"].toString()).take(80)}"
                else -> "$t ${fill((st["text"] ?: st["key"] ?: "").toString()).take(60)}"
            }
            out += "${i + 1}. $desc"
        }
        return SandboxReport(problems.isEmpty(), out, problems.distinct())
    }

    /**
     * Full pipeline. Skills made by the AGENT or containing money/send actions always stop at AWAITING_APPROVAL;
     * safe skills made by the owner go live immediately.
     */
    @Suppress("UNCHECKED_CAST")
    fun pipeline(skill: Map<String, Any?>, origin: SkillOrigin, sampleInput: String, now: Long, appInstalled: (String) -> Boolean = { true },
                 previous: SkillMeta? = null): SkillMeta {
        val steps = skill["steps"] as? List<Map<String, Any?>> ?: emptyList()
        val perms = permissionsOf(steps)
        var meta = SkillMeta(skill["name"].toString(), skill["description"]?.toString().orEmpty(), (previous?.version ?: 0) + 1, perms,
            skill["input"]?.toString().orEmpty(), skill["output"]?.toString().orEmpty(), origin, SkillStage.DRAFT,
            previous?.runs ?: 0, previous?.successes ?: 0, previous?.lastRunAt ?: 0, previous?.history.orEmpty())
        fun step(st: SkillStage, note: String) { meta = meta.copy(stage = st, history = (meta.history + "$now|${st.name}|$note").takeLast(20)) }
        step(SkillStage.DRAFT, "created (${origin.name.lowercase()})")
        val sb = sandbox(skill, sampleInput, appInstalled)
        if (!sb.ok && sb.problems.any { !it.startsWith("Input part") }) { step(SkillStage.REJECTED, "sandbox failed"); return meta.copy(issues = sb.problems) }
        step(SkillStage.SANDBOX_PASSED, "${sb.rendered.size} steps simulated")
        val v = validate(skill)
        if (v.isNotEmpty()) { step(SkillStage.REJECTED, "validation failed"); return meta.copy(issues = v) }
        step(SkillStage.VALIDATED, "structure OK")
        val sec = security(skill, origin)
        if (blocking(sec).isNotEmpty()) { step(SkillStage.REJECTED, "security check failed"); return meta.copy(issues = sec) }
        step(SkillStage.SECURITY_PASSED, if (sec.isEmpty()) "safe" else "${sec.size} notes")
        val sensitive = perms.any { it in setOf(ActionKind.SEND, ActionKind.PURCHASE, ActionKind.DELETE, ActionKind.PUBLISH, ActionKind.CONFIGURE) }
        if (origin == SkillOrigin.AGENT || sensitive) { step(SkillStage.AWAITING_APPROVAL, if (origin == SkillOrigin.AGENT) "agent-made" else "contains sensitive actions"); return meta.copy(issues = sec) }
        step(SkillStage.DEPLOYED, "aktif")
        return meta.copy(issues = sec)
    }

    fun approve(m: SkillMeta, ok: Boolean, now: Long) = m.copy(stage = if (ok) SkillStage.DEPLOYED else SkillStage.REJECTED,
        history = (m.history + "$now|${if (ok) "DEPLOYED|disetujui pemilik" else "REJECTED|ditolak pemilik"}").takeLast(20))

    /**
     * The agent proposes new automations from procedures already VERIFIED as successful (section 11):
     * screen steps become deterministic RPA steps; the parts that need thinking become "agent" steps.
     */
    fun fromProcedure(goal: String, steps: List<Step>): Map<String, Any?>? {
        val out = mutableListOf<Map<String, Any?>>()
        for (s in steps) {
            val a = s.args
            when (a["op"]) {
                "open_app" -> out += mapOf("type" to "open_app", "app" to (a["name"] ?: a["package"] ?: continue))
                "type_text" -> { val t = a["text"] ?: continue; if (SecretFilter.containsSecret(t)) return null; out += mapOf("type" to "type", "text" to "{{input}}") }
                "tap_element", "tap_text" -> { val l = a["label"] ?: continue; out += mapOf("type" to "tap_text", "text" to l) }
                "scroll" -> out += mapOf("type" to "scroll", "direction" to (a["direction"] ?: "down"))
                "key", "press_key" -> out += mapOf("type" to "key", "key" to (a["key"] ?: "back"))
                "wait" -> out += mapOf("type" to "wait", "seconds" to (a["seconds"]?.toDoubleOrNull() ?: 2.0))
                else -> Unit
            }
            if (a["op"] == "open_app" || a["op"] == "tap_element" || a["op"] == "tap_text") out += mapOf("type" to "wait", "seconds" to 2)
        }
        if (out.count { it["type"] != "wait" } < 2) return null
        val slug = goal.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(30).ifBlank { "otomasi" }
        return mapOf("name" to "auto_$slug", "description" to "Made by the agent from a successful task: ${goal.take(100)}",
            "input" to "typed text (if any)", "steps" to out)
    }
}
