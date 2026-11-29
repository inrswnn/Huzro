package id.huzro.core

/**
 * Every "how-to" (PROCEDURAL) memory automatically becomes a tool named "cara.<key>".
 * The agent is only given tools relevant to its task (looked up from memory), so thousands of memories
 * do not flood the prompt. Running a tool = opening its app (if known) + loading its guide.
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

    /** All tools from memory (for display in the UI). */
    fun all(engine: MemoryEngine): List<MemoryItem> = engine.all().filter { it.type == MemoryType.PROCEDURAL }

    fun isAlias(m: MemoryItem) = m.meta.containsKey("for")

    /** Most relevant tools for this task. */
    fun forGoal(engine: MemoryEngine, goal: String, limit: Int = 8): List<ToolSpec> =
        engine.retrieveResolved(goal, setOf(MemoryLayer.PROCEDURE), limit * 2).filter { it.type == MemoryType.PROCEDURAL }.take(limit).map { specOf(it) }

    fun find(engine: MemoryEngine, name: String): MemoryItem? {
        if (!name.startsWith(PREFIX)) return null
        return all(engine).firstOrNull { nameOf(it) == name }
    }

    /** Guide content returned to the agent after the tool runs. */
    fun guidance(m: MemoryItem, opened: String?): String =
        (opened?.let { "$it\n" } ?: "") + "Follow this guide while reading the screen (buttons may differ slightly): ${m.text}"
}
