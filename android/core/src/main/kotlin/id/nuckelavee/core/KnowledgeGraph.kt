package id.nuckelavee.core

enum class NodeKind(val label: String) {
    PERSON("Person"), CONTACT("Contact"), ORGANIZATION("Organisasi"), TASK("Task"), EVENT("Event"), APP("App"),
    DOCUMENT("Dokumen"), CONVERSATION("Conversation"), PREFERENCE("Preferensi"), STYLE("Gaya komunikasi"),
}

data class KNode(val id: String, val kind: NodeKind, val name: String, val attrs: Map<String, String> = emptyMap(), val updatedAt: Long = 0)

data class KEdge(
    val from: String,
    val relation: String,
    val to: String,
    val weight: Double = 1.0,
    val source: String = "observed",
    val certainty: Certainty = Certainty.OBSERVED,
    val updatedAt: Long = 0,
)

/**
 * Knowledge Graph (bagian 7): menghubungkan orang, organisasi, tugas, acara, aplikasi, dokumen, percakapan, dan preferensi,
 * sehingga agen memahami relasi ("Budi bekerja di Kypso", "Budi lebih suka balasan singkat", "tugas A bergantung pada B").
 * Relasi dikuatkan setiap kali teramati lagi; tak ada rahasia yang disimpan.
 */
class KnowledgeGraph(private val clock: () -> Long = System::currentTimeMillis, private val maxEdges: Int = 3000) {
    private val nodes = LinkedHashMap<String, KNode>()
    private val edges = LinkedHashMap<String, KEdge>()

    companion object {
        fun key(kind: NodeKind, name: String) = kind.name.lowercase() + ":" + name.trim().lowercase().replace(Regex("\\s+"), " ")
    }

    @Synchronized
    fun node(kind: NodeKind, name: String, attrs: Map<String, String> = emptyMap()): KNode? {
        val n = name.trim()
        if (n.isBlank() || n.length > 80 || SecretFilter.containsSecret(n)) return null
        val id = key(kind, n)
        val cur = nodes[id]
        val merged = KNode(id, kind, cur?.name ?: n, (cur?.attrs.orEmpty() + attrs.filterValues { !SecretFilter.containsSecret(it) }).toMap(), clock())
        nodes[id] = merged; return merged
    }

    /** Tambah/kuatkan relasi a —relation→ b. */
    @Synchronized
    fun relate(a: KNode?, relation: String, b: KNode?, source: String = "observed", certainty: Certainty = Certainty.OBSERVED): KEdge? {
        if (a == null || b == null || a.id == b.id) return null
        val k = "${a.id}|$relation|${b.id}"
        val cur = edges[k]
        val e = if (cur == null) KEdge(a.id, relation, b.id, 1.0, source, certainty, clock())
            else cur.copy(weight = cur.weight + 1.0, certainty = maxOf(cur.certainty, certainty,
                if (cur.weight + 1 >= 3 && cur.certainty == Certainty.OBSERVED) Certainty.LEARNED else cur.certainty), updatedAt = clock())
        edges[k] = e
        if (edges.size > maxEdges) {
            // Buang relasi paling lemah & paling lama (bukan yang dikonfirmasi).
            edges.values.filter { it.certainty != Certainty.CONFIRMED }.sortedWith(compareBy<KEdge> { it.weight }.thenBy { it.updatedAt })
                .take(edges.size - maxEdges).forEach { x -> edges.remove("${x.from}|${x.relation}|${x.to}") }
        }
        return e
    }

    @Synchronized fun get(id: String) = nodes[id]
    @Synchronized fun find(name: String): List<KNode> = nodes.values.filter { it.name.equals(name.trim(), true) }
    @Synchronized fun nodes(kind: NodeKind? = null) = nodes.values.filter { kind == null || it.kind == kind }.sortedByDescending { it.updatedAt }
    @Synchronized fun edgesOf(id: String) = edges.values.filter { it.from == id || it.to == id }.sortedByDescending { it.weight }
    @Synchronized fun size() = nodes.size to edges.size

    @Synchronized
    fun neighbors(id: String, relation: String? = null): List<Pair<KEdge, KNode>> = edges.values
        .filter { (it.from == id || it.to == id) && (relation == null || it.relation == relation) }
        .mapNotNull { e -> nodes[if (e.from == id) e.to else e.from]?.let { e to it } }
        .sortedByDescending { it.first.weight }

    fun describe(e: KEdge): String {
        val a = nodes[e.from]?.name ?: e.from; val b = nodes[e.to]?.name ?: e.to
        val tag = when (e.certainty) { Certainty.CONFIRMED -> ""; Certainty.LEARNED -> " (learned)"; Certainty.OBSERVED -> " (observed)" }
        return "$a — ${e.relation} → $b$tag"
    }

    /** Fakta relasi untuk entitas yang disebut di teks (dipakai sebagai konteks agen). */
    @Synchronized
    fun contextFor(text: String, limit: Int = 8): List<String> {
        val low = text.lowercase()
        val mentioned = nodes.values.filter { it.name.length >= 3 && low.contains(it.name.lowercase()) }
        return mentioned.flatMap { n -> edgesOf(n.id).take(4) }.distinct().sortedByDescending { it.weight }.take(limit).map { describe(it) }
    }

    @Synchronized fun forget(id: String) { nodes.remove(id); edges.values.removeAll { it.from == id || it.to == id } }
    @Synchronized fun confirm(from: String, relation: String, to: String) { val k = "$from|$relation|$to"; edges[k]?.let { edges[k] = it.copy(certainty = Certainty.CONFIRMED) } }

    // --------------------------------------------------------------- penyerapan dari kejadian
    /** Chat/notifikasi dari seseorang di sebuah aplikasi. */
    fun observeMessage(person: String, app: String) {
        val p = node(NodeKind.PERSON, person) ?: return
        relate(p, "contacted via", node(NodeKind.APP, app))
    }

    fun observeTask(goal: String, people: List<String> = emptyList(), app: String = "") {
        val t = node(NodeKind.TASK, goal.take(70)) ?: return
        people.forEach { relate(t, "involves", node(NodeKind.PERSON, it)) }
        if (app.isNotBlank()) relate(t, "done in", node(NodeKind.APP, app))
    }

    fun dependency(task: String, dependsOn: String) = relate(node(NodeKind.TASK, task.take(70)), "depends on", node(NodeKind.TASK, dependsOn.take(70)))

    /** Nama orang yang sudah dikenal graf dan muncul di teks. */
    @Synchronized
    fun peopleIn(text: String): List<String> {
        val low = text.lowercase()
        return nodes.values.filter { it.kind == NodeKind.PERSON && it.name.length >= 3 && low.contains(it.name.lowercase()) }.map { it.name }
    }

    @Synchronized
    fun export(): String = toJson(mapOf(
        "n" to nodes.values.map { mapOf("id" to it.id, "k" to it.kind, "name" to it.name, "a" to it.attrs, "u" to it.updatedAt) },
        "e" to edges.values.map { mapOf("f" to it.from, "r" to it.relation, "t" to it.to, "w" to it.weight, "s" to it.source, "c" to it.certainty, "u" to it.updatedAt) },
    ))

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun load(json: String) {
        val m = runCatching { MiniJson.obj(json) }.getOrNull() ?: return
        nodes.clear(); edges.clear()
        (m["n"] as? List<Map<String, Any?>>)?.forEach { x ->
            val kind = runCatching { NodeKind.valueOf(x["k"].toString()) }.getOrNull() ?: return@forEach
            nodes[x["id"].toString()] = KNode(x["id"].toString(), kind, x["name"].toString(),
                (x["a"] as? Map<String, Any?>)?.mapValues { it.value.toString() }.orEmpty(), (x["u"] as? Number)?.toLong() ?: 0)
        }
        (m["e"] as? List<Map<String, Any?>>)?.forEach { x ->
            val e = KEdge(x["f"].toString(), x["r"].toString(), x["t"].toString(), (x["w"] as? Number)?.toDouble() ?: 1.0, x["s"]?.toString() ?: "observed",
                runCatching { Certainty.valueOf(x["c"].toString()) }.getOrDefault(Certainty.OBSERVED), (x["u"] as? Number)?.toLong() ?: 0)
            edges["${e.from}|${e.relation}|${e.to}"] = e
        }
    }
}
