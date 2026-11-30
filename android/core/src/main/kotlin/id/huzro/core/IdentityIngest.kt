package id.huzro.core

import java.time.LocalDateTime
import java.time.ZoneOffset

/** One message from a chat export. [line] locates it in the source file. */
data class ChatMessage(val at: Long, val sender: String, val text: String, val chat: String, val line: Int)

/**
 * Parsers for chat exports the owner can make themselves: WhatsApp (.txt, Android and iOS formats), Telegram
 * (result.json), Discord (DiscordChatExporter .json) and plain text. Media placeholders, system lines and deleted
 * messages are dropped.
 */
object ChatImport {
    private val waAndroid = Regex("^(\\d{1,2})[/.](\\d{1,2})[/.](\\d{2,4}),? (\\d{1,2})[:.](\\d{2})(?:[:.](\\d{2}))?(?:\\s?([AaPp][Mm]))? - ([^:]{1,80}): (.*)$")
    private val waIos = Regex("^\\[(\\d{1,2})[/.](\\d{1,2})[/.](\\d{2,4}),? (\\d{1,2})[:.](\\d{2})(?:[:.](\\d{2}))?(?:\\s?([AaPp][Mm]))?\\] ([^:]{1,80}): (.*)$")
    private val waSystem = Regex("^\\[?\\d{1,2}[/.]\\d{1,2}[/.]\\d{2,4},? \\d{1,2}[:.]\\d{2}")
    private val dropped = Regex("(?i)^(<media omitted>|<media tidak disertakan>|this message was deleted|pesan ini telah dihapus|you deleted this message|null|" +
        "<this message was edited>|image omitted|video omitted|sticker omitted|audio omitted|document omitted|.*\\.vcf \\(file attached\\))$")

    /**
     * WhatsApp export. [monthFirst]: the phone's date order (M/D/Y if true, D/M/Y if false, null: detect from the file).
     */
    fun whatsapp(text: String, chat: String, monthFirst: Boolean? = null): List<ChatMessage> {
        val lines = text.replace("‎", "").replace(" ", " ").lines()
        val mf = monthFirst ?: detectMonthFirst(lines)
        val out = mutableListOf<ChatMessage>()
        var cur: ChatMessage? = null
        for ((i, l) in lines.withIndex()) {
            val m = waAndroid.matchEntire(l) ?: waIos.matchEntire(l)
            if (m != null) {
                cur?.let { out += it }
                val g = m.groupValues
                val (mo, d) = if (mf) g[1].toInt() to g[2].toInt() else g[2].toInt() to g[1].toInt()
                var y = g[3].toInt(); if (y < 100) y += 2000
                var h = g[4].toInt(); val ap = g[7].lowercase()
                if (ap == "pm" && h < 12) h += 12; if (ap == "am" && h == 12) h = 0
                val at = runCatching { LocalDateTime.of(y, mo, d, h, g[5].toInt(), g[6].toIntOrNull() ?: 0).toInstant(ZoneOffset.ofHours(7)).toEpochMilli() }.getOrNull()
                cur = if (at == null) null else ChatMessage(at, g[8].trim(), g[9], chat, i + 1)
            } else if (waSystem.containsMatchIn(l)) {
                cur?.let { out += it }; cur = null // a system line ("created group", "added")
            } else if (cur != null) {
                cur = cur.copy(text = cur.text + "\n" + l) // continuation of a multi-line message
            }
        }
        cur?.let { out += it }
        return out.filter { it.text.isNotBlank() && !dropped.matches(it.text.trim()) }
    }

    private fun detectMonthFirst(lines: List<String>): Boolean {
        var a = 0; var b = 0
        for (l in lines) { val m = waAndroid.matchEntire(l) ?: waIos.matchEntire(l) ?: continue
            if (m.groupValues[1].toInt() > 12) b++; if (m.groupValues[2].toInt() > 12) a++ }
        return a >= b
    }

    /** Telegram Desktop export (result.json of one chat). */
    fun telegram(json: String, chat: String): List<ChatMessage> {
        val m = MiniJson.obj(json)
        return (m["messages"] as? List<*>).orEmpty().mapIndexedNotNull { i, x ->
            val o = x as? Map<*, *> ?: return@mapIndexedNotNull null
            if (o["type"] != "message") return@mapIndexedNotNull null
            val t = when (val tx = o["text"]) { is String -> tx; is List<*> -> tx.joinToString("") { (it as? String) ?: ((it as? Map<*, *>)?.get("text")?.toString() ?: "") }; else -> "" }
            val at = (o["date_unixtime"]?.toString()?.toLongOrNull() ?: return@mapIndexedNotNull null) * 1000
            if (t.isBlank()) null else ChatMessage(at, o["from"]?.toString() ?: "?", t, chat, i)
        }
    }

    /** Discord export made with DiscordChatExporter (JSON). */
    fun discord(json: String, chat: String): List<ChatMessage> {
        val m = MiniJson.obj(json)
        return (m["messages"] as? List<*>).orEmpty().mapIndexedNotNull { i, x ->
            val o = x as? Map<*, *> ?: return@mapIndexedNotNull null
            val t = o["content"]?.toString().orEmpty()
            val at = runCatching { java.time.OffsetDateTime.parse(o["timestamp"].toString()).toInstant().toEpochMilli() }.getOrNull() ?: return@mapIndexedNotNull null
            val who = ((o["author"] as? Map<*, *>)?.get("nickname") ?: (o["author"] as? Map<*, *>)?.get("name"))?.toString() ?: "?"
            if (t.isBlank()) null else ChatMessage(at, who, t, chat, i)
        }
    }

    /** Plain text written by the owner: one note per paragraph. */
    fun plain(text: String, chat: String, owner: String, at: Long): List<ChatMessage> =
        text.split(Regex("\\n\\s*\\n")).mapIndexedNotNull { i, p -> p.trim().takeIf { it.isNotEmpty() }?.let { ChatMessage(at, owner, it, chat, i) } }
}

/** Measurable features of how the owner writes. */
data class StyleProfile(
    val messages: Int, val meanWords: Double, val emojiRate: Double, val questionRate: Double, val lowercaseStart: Double,
    val laughRate: Double, val englishShare: Double, val topWords: List<String>,
) {
    fun toMap() = mapOf("n" to messages, "words" to meanWords, "emoji" to emojiRate, "q" to questionRate, "lower" to lowercaseStart,
        "laugh" to laughRate, "en" to englishShare, "top" to topWords)

    /** A short description a model can follow, built only from measurements. */
    fun describe(): String = buildString {
        append("Writes short messages (about ${"%.0f".format(meanWords)} words)")
        if (lowercaseStart > 0.6) append(", usually all lowercase")
        if (laughRate > 0.05) append(", laughs with 'wkwk'-style tokens")
        if (emojiRate < 0.05) append(", rarely uses emoji") else append(", uses emoji in ${"%.0f".format(100 * emojiRate)}% of messages")
        if (englishShare > 0.15) append(", mixes in English")
        append(". Frequent words: ${topWords.take(15).joinToString(", ")}.")
    }

    companion object {
        private val emoji = Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}]")
        private val laugh = Regex("(?i)\\b(wk(wk)+|wkw\\w*|haha\\w*|hehe\\w*|awok\\w*|kwkw\\w*)\\b")
        private val function = setOf("dan", "yang", "dengan", "ini", "itu", "dalam", "atau", "tidak", "untuk", "dari", "ada", "bahwa", "akan", "pada",
            "juga", "karena", "sudah", "the", "and", "for", "you", "that", "this", "with")
        private val en = setOf("the", "and", "is", "it", "you", "i", "to", "of", "for", "this", "that", "with", "ok", "yes", "no", "what", "why", "how", "please", "thanks")
        fun of(texts: List<String>): StyleProfile {
            val n = texts.size.coerceAtLeast(1)
            val words = texts.map { it.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { w -> w.isNotEmpty() } }
            val all = words.flatten()
            val freq = all.groupingBy { it }.eachCount()
            return StyleProfile(texts.size, words.map { it.size }.average().takeIf { !it.isNaN() } ?: 0.0,
                texts.count { emoji.containsMatchIn(it) }.toDouble() / n, texts.count { it.trim().endsWith("?") }.toDouble() / n,
                texts.count { t -> t.firstOrNull { it.isLetter() }?.isLowerCase() == true }.toDouble() / n,
                texts.count { laugh.containsMatchIn(it) }.toDouble() / n, all.count { it in en }.toDouble() / all.size.coerceAtLeast(1),
                freq.entries.filter { it.key.length > 2 && it.key !in function }.sortedByDescending { it.value }.take(30).map { it.key })
        }
    }
}

/**
 * Turns chat exports into vault records. The owner's own messages become RECORDED utterances (with file and line);
 * duplicates are dropped; conversations are segmented by gaps; people the owner talks to become relationship records
 * whose relation stays unknown until the owner says it; simple first-person statements of preference become INFERRED
 * preference records linked to the utterance they came from.
 */
class VaultImporter(private val vault: IdentityVault, private val ownerNames: Set<String>) {
    data class Report(val messages: Int, val ownerMessages: Int, val duplicates: Int, val sessions: Int, val people: Int, val preferences: Int)

    private val prefPattern = Regex("(?i)\\b(aku|saya|gw|gue|ak)\\s+(lebih\\s+)?(suka|gak suka|nggak suka|ga suka|tidak suka|benci|prefer|lebih pilih|pengen|mau)\\s+([^.,!?\\n]{2,60})")

    private fun shingles(s: String): Set<String> { val t = IdentityVault.norm(s); return if (t.length < 5) setOf(t) else (0..t.length - 5).map { t.substring(it, it + 5) }.toSet() }

    // kept across imports, so the same message in two exports is stored once
    private val seen = HashMap<String, Set<String>>() // normalized text -> shingles of kept messages
    private val recent = ArrayDeque<Set<String>>()     // shingles of recent messages, for near duplicates

    fun import(messages: List<ChatMessage>, file: String, kind: String = "whatsapp", sessionGapMs: Long = 6 * 3600_000L): Report {
        val owner = messages.filter { it.sender in ownerNames }
        var dups = 0; var prefs = 0
        var sessions = 0; var last = Long.MIN_VALUE
        val others = messages.filter { it.sender !in ownerNames }.groupingBy { it.sender }.eachCount()
        val chatName = messages.firstOrNull()?.chat ?: file
        val partners = others.keys
        for (p in partners) if (vault.person(p) == null) {
            val id = "person-" + sha256(p).take(8)
            vault.addPerson(Person(id, p, "unknown"))
            vault.record(RecordKind.RELATIONSHIP, "$p appears in chat '$chatName' (${others[p]} messages)", Evidence.RECORDED, 1.0,
                at = messages.first { it.sender == p }.at, source = SourceRef(kind, file, "sender:$p", sha256(p)), key = "rel:$id:chat:${sha256(chatName).take(6)}",
                value = chatName, subject = id, author = "importer")
        }
        for (m in messages.sortedBy { it.at }) {
            if (m.at - last > sessionGapMs) sessions++
            last = m.at
            if (m.sender !in ownerNames) continue
            val t = m.text.trim()
            val norm = IdentityVault.norm(t)
            if (norm.length >= 12) { // short replies ("ok", "wkwk") repeat naturally and are not duplicates
                val sh = shingles(t)
                val dup = norm in seen || recent.any { r -> val inter = r.intersect(sh).size; inter.toDouble() / (r.size + sh.size - inter).coerceAtLeast(1) >= 0.9 }
                if (dup) { dups++; continue }
                seen[norm] = sh; recent.addLast(sh); if (recent.size > 200) recent.removeFirst()
            }
            val partner = partners.singleOrNull()?.let { vault.person(it)?.id }
            val u = vault.record(RecordKind.UTTERANCE, t, Evidence.RECORDED, 1.0, at = m.at, source = SourceRef(kind, file, "line:${m.line}", sha256(t)),
                subject = partner ?: "chat:$chatName", author = "importer")
            prefPattern.find(t)?.let { pm ->
                val obj = pm.groupValues[4].trim()
                val neg = pm.groupValues[3].lowercase().let { it.contains("gak") || it.contains("ga ") || it.startsWith("ga") || it.contains("nggak") || it.contains("tidak") || it.contains("benci") }
                vault.record(RecordKind.PREFERENCE, "Owner ${if (neg) "dislikes" else "likes/wants"}: $obj", Evidence.INFERRED, 0.6, at = m.at,
                    key = "pref:" + IdentityVault.norm(obj).take(40), value = if (neg) "no" else "yes", derivedFrom = listOf(u.id), author = "importer")
                prefs++
            }
        }
        return Report(messages.size, owner.size, dups, sessions, partners.size, prefs)
    }
}
