package id.nuckelavee.core

/**
 * Setiap memori "cara melakukan" (PROCEDURAL) otomatis menjadi tool bernama "cara.<kunci>".
 * Agen hanya diberi tool yang relevan dengan tugasnya (dicari dari memori), supaya ribuan memori
 * tidak membanjiri prompt. Menjalankan tool = membuka aplikasinya (bila diketahui) + memuat panduannya.
 */
object MemoryTools {
    const val PREFIX = "cara."

    fun nameOf(m: MemoryItem): String {
        val base = m.id.removePrefix("seed:").lowercase().replace(Regex("[^a-z0-9._]+"), "_").trim('_', '.')
        return PREFIX + base.ifBlank { m.id }
    }

    fun specOf(m: MemoryItem): ToolSpec {
        val app = m.meta["app"].orEmpty()
        val desc = "Saved guide: " + m.text.take(110).let { if (m.text.length > 110) "$it…" else it } +
            if (app.isNotBlank()) " (opens $app)" else ""
        return ToolSpec(nameOf(m), desc, emptyList(), if (app.isNotBlank()) ActionKind.NAVIGATE else ActionKind.READ,
            if (app.isNotBlank()) app else "memory")
    }

    /** Semua tool dari memori (untuk ditampilkan di UI). */
    fun all(engine: MemoryEngine): List<MemoryItem> = engine.all().filter { it.type == MemoryType.PROCEDURAL }

    fun isAlias(m: MemoryItem) = m.meta.containsKey("for")

    /** Tool paling relevan untuk tugas ini. */
    fun forGoal(engine: MemoryEngine, goal: String, limit: Int = 8): List<ToolSpec> =
        engine.retrieveResolved(goal, setOf(MemoryLayer.PROCEDURE), limit * 2).filter { it.type == MemoryType.PROCEDURAL }.take(limit).map { specOf(it) }

    fun find(engine: MemoryEngine, name: String): MemoryItem? {
        if (!name.startsWith(PREFIX)) return null
        return all(engine).firstOrNull { nameOf(it) == name }
    }

    /** Isi panduan yang dikembalikan ke agen setelah tool dijalankan. */
    fun guidance(m: MemoryItem, opened: String?): String =
        (opened?.let { "$it\n" } ?: "") + "Follow this guide while reading the screen (buttons may differ slightly): ${m.text}"
}
