package id.nuckelavee.core

/**
 * Jalur cepat "ulangi cara yang terbukti": tugas yang pernah berhasil disimpan sebagai urutan langkah.
 * Saat perintah yang sama diberikan lagi, langkah diputar ulang langsung (tanpa bertanya ke model AI) —
 * tiap langkah tetap lewat Orchestrator (kebijakan, persetujuan, bukti). Bila satu langkah tidak cocok
 * dengan layar, pemutaran berhenti dan agen AI melanjutkan dari layar saat itu.
 */
data class MacroStep(val op: String, val title: String, val action: ActionKind, val env: String, val args: Map<String, String>) {
    fun toMap() = mapOf("op" to op, "t" to title, "a" to action.name, "e" to env, "x" to args)
    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): MacroStep? = runCatching {
            MacroStep(m["op"].toString(), m["t"].toString(), ActionKind.valueOf(m["a"].toString()), m["e"].toString(),
                (m["x"] as? Map<String, Any?>)?.mapValues { it.value.toString() } ?: emptyMap())
        }.getOrNull()
    }
}

data class Macro(val key: String, val goal: String, val steps: List<MacroStep>, val ok: Int = 1, val fail: Int = 0, val updatedAt: Long = 0) {
    fun toMap() = mapOf("k" to key, "g" to goal, "s" to steps.map { it.toMap() }, "ok" to ok, "fail" to fail, "at" to updatedAt)
    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): Macro? = runCatching {
            Macro(m["k"].toString(), m["g"].toString(), (m["s"] as List<Map<String, Any?>>).mapNotNull { MacroStep.fromMap(it) },
                (m["ok"] as? Number)?.toInt() ?: 1, (m["fail"] as? Number)?.toInt() ?: 0, (m["at"] as? Number)?.toLong() ?: 0)
        }.getOrNull()
    }
}

class MacroStore(private val read: () -> String?, private val write: (String) -> Unit, private val clock: () -> Long = System::currentTimeMillis, private val keep: Int = 300) {
    private val macros = LinkedHashMap<String, Macro>()

    init {
        @Suppress("UNCHECKED_CAST")
        runCatching { (MiniJson.parse(read() ?: "[]") as List<Map<String, Any?>>).mapNotNull { Macro.fromMap(it) }.forEach { macros[it.key] = it } }
    }

    private fun save() = write(toJson(macros.values.toList().takeLast(keep).map { it.toMap() }))

    companion object {
        private val REPLAYABLE = setOf("tap", "long_press", "type_text", "enter", "scroll", "swipe", "back", "home", "open_app", "tool", "wait", "send_sms")
        fun keyOf(goal: String) = goal.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")

        /** Langkah bisa diputar ulang bila tidak bergantung koordinat buta (tap harus punya label) dan bukan tugas tanya-jawab. */
        fun replayable(steps: List<Step>, readToolNames: Set<String>): Boolean {
            if (steps.isEmpty() || steps.size > 40) return false
            if (steps.any { it.args["op"] !in REPLAYABLE }) return false
            if (steps.any { it.args["op"] == "tool" && it.args["tool"] in readToolNames }) return false
            if (steps.any { (it.args["op"] == "tap" || it.args["op"] == "long_press") && it.args["text"].isNullOrBlank() && it.args["label"].isNullOrBlank() }) return false
            if (steps.any { SecretFilter.containsSecret(it.args["text"].orEmpty()) }) return false
            return steps.any { it.action != ActionKind.READ }
        }
    }

    @Synchronized fun get(goal: String): Macro? = macros[keyOf(goal)]?.takeIf { it.fail < 2 }
    @Synchronized fun all(): List<Macro> = macros.values.toList()
    @Synchronized fun remove(key: String) { macros.remove(key); save() }

    @Synchronized
    fun record(goal: String, steps: List<Step>, readToolNames: Set<String>): Macro? {
        if (!replayable(steps, readToolNames)) return null
        val k = keyOf(goal); if (k.length < 3) return null
        val ms = steps.map { s ->
            MacroStep(s.args["op"].orEmpty(), s.title, s.action, s.environment,
                s.args.filterKeys { it !in setOf("x", "y", "bounds", "ctx") })
        }
        val old = macros[k]
        val m = Macro(k, goal.trim(), ms, (old?.ok ?: 0) + 1, 0, clock())
        macros.remove(k); macros[k] = m; save(); return m
    }

    @Synchronized
    fun result(goal: String, ok: Boolean) {
        val k = keyOf(goal); val m = macros[k] ?: return
        macros[k] = if (ok) m.copy(ok = m.ok + 1, fail = 0, updatedAt = clock()) else m.copy(fail = m.fail + 1, updatedAt = clock())
        save()
    }

    /** Ubah langkah makro menjadi Step untuk layar saat ini. tap dicari ulang berdasarkan label (posisi bisa bergeser). */
    fun materialize(ms: MacroStep, snap: ScreenSnapshot?, id: String): Step? {
        val args = ms.args.toMutableMap()
        if (ms.op == "tap" || ms.op == "long_press") {
            val s = snap ?: return null
            val want = (ms.args["text"].orEmpty().ifBlank { ms.args["label"].orEmpty() }).trim().lowercase()
            if (want.isBlank()) return null
            val e = s.elements.filter { !it.password }.let { els ->
                els.firstOrNull { it.label.trim().lowercase() == want }
                    ?: els.firstOrNull { (it.label + " " + it.idName).trim().lowercase() == want }
                    ?: els.firstOrNull { it.idName.isNotBlank() && want.endsWith(it.idName.lowercase()) }
            } ?: return null
            args["x"] = e.centerX.toString(); args["y"] = e.centerY.toString()
        }
        val consequential = ms.action in setOf(ActionKind.SEND, ActionKind.PURCHASE, ActionKind.DELETE, ActionKind.PUBLISH, ActionKind.CONFIGURE)
        return RiskClassifier.elevate(Step(id, ms.title, ms.action, ms.env,
            risk = when (ms.action) { ActionKind.PURCHASE, ActionKind.DELETE -> Risk.HIGH; ActionKind.SEND, ActionKind.PUBLISH, ActionKind.CONFIGURE -> Risk.MEDIUM; else -> Risk.LOW },
            consequential = consequential, args = args,
            financial = if (ms.action == ActionKind.PURCHASE) snap?.let { ScreenContext.maxRupiah(it) } else null))
    }
}
