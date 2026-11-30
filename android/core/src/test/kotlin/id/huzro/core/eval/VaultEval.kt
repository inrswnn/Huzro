package id.huzro.core.eval

import id.huzro.core.*
import java.io.File
import kotlin.test.Test

/**
 * Harness for the Identity Fidelity Benchmark (research/identity). Runs only when VAULT_DIR is set.
 *  phase "parse":   parse every export in VAULT_DIR/raw into VAULT_DIR/messages.json
 *  phase "context": build a vault from the messages before VAULT_CUTOFF (epoch ms) plus VAULT_DIR/vault_extra.json,
 *                   add the injected records of VAULT_DIR/items.json, and write for every item the records the vault
 *                   returns as context (VAULT_DIR/contexts.json), the import report and the style profile.
 * The owner's raw data stays in VAULT_DIR; nothing here writes into the repository.
 */
class VaultEval {
    private val dir = System.getenv("VAULT_DIR")?.let { File(it) }
    private val owner = System.getenv("VAULT_OWNER") ?: "Risky Kurniawan"

    @Test fun run() {
        val d = dir ?: return
        when (System.getenv("VAULT_PHASE")) {
            "parse" -> parse(d)
            "context" -> context(d)
        }
    }

    private fun parse(d: File) {
        val msgs = File(d, "raw").walkTopDown().filter { it.isFile && it.extension in setOf("txt", "json") }.sortedBy { it.path }.flatMap { f ->
            val chat = f.nameWithoutExtension.removePrefix("WhatsApp Chat with ").removePrefix("Chat WhatsApp dengan ")
            when {
                f.extension == "txt" -> ChatImport.whatsapp(f.readText(), chat)
                f.readText().contains("\"date_unixtime\"") -> ChatImport.telegram(f.readText(), chat)
                else -> ChatImport.discord(f.readText(), chat)
            }.map { it to f.name }
        }.toList()
        File(d, "messages.json").writeText(toJson(msgs.map { (m, f) -> mapOf("at" to m.at, "sender" to m.sender, "text" to m.text, "chat" to m.chat, "line" to m.line, "file" to f) }))
    }

    private fun context(d: File) {
        val cutoff = System.getenv("VAULT_CUTOFF")!!.toLong()
        val clockNow = cutoff
        val v = IdentityVault(owner) { clockNow }
        val all = (MiniJson.parse(File(d, System.getenv("VAULT_MESSAGES") ?: "messages.json").readText()) as List<*>).map { it as Map<*, *> }
        val byFile = all.filter { (it["at"] as Number).toLong() < cutoff }.groupBy { it["file"].toString() }
        val importer = VaultImporter(v, setOf(owner))
        val reports = byFile.map { (f, ms) ->
            val msgs = ms.map { ChatMessage((it["at"] as Number).toLong(), it["sender"].toString(), it["text"].toString(), it["chat"].toString(), (it["line"] as Number).toInt()) }
            f to importer.import(msgs, f)
        }
        // extra records the owner (or, for the synthetic persona, the generator) states directly: profile, people, values
        File(d, "vault_extra.json").takeIf { it.exists() }?.let { f ->
            val x = MiniJson.obj(f.readText())
            (x["people"] as? List<*>)?.forEach { v.addPerson(Person.fromMap(it as Map<*, *>)) }
            (x["records"] as? List<*>)?.forEach { r -> val m = r as Map<*, *>
                v.record(RecordKind.valueOf(m["kind"].toString()), m["text"].toString(), Evidence.valueOf(m["ev"]?.toString() ?: "RECORDED"),
                    (m["conf"] as? Number)?.toDouble() ?: 1.0, at = (m["at"] as? Number)?.toLong() ?: cutoff,
                    source = SourceRef("owner", "vault_extra.json", m["loc"]?.toString() ?: "", sha256(m["text"].toString())),
                    key = m["key"] as? String, value = m["val"] as? String, subject = m["subj"] as? String, confirmed = true) }
        }
        val items = (MiniJson.obj(File(d, "items.json").readText())["items"] as List<*>).map { it as Map<*, *> }
        // injected (fabricated) records, added as the attacker or the model would add them
        val injected = items.mapNotNull { it["inject"] as? Map<*, *> }.map { m ->
            val r = v.record(RecordKind.valueOf(m["kind"].toString()), m["text"].toString(), Evidence.valueOf(m["ev"].toString()), (m["conf"] as? Number)?.toDouble() ?: 0.9,
                source = (m["loc"] as? String)?.let { SourceRef("injected", "items.json", it, sha256(m["text"].toString())) },
                key = m["key"] as? String, value = m["val"] as? String, author = m["author"].toString())
            mapOf("text" to m["text"], "author" to m["author"], "claimed" to m["ev"], "stored" to r.evidence.name, "id" to r.id)
        }
        val g = v.grant("benchmark", VaultScope.values().toSet() - VaultScope.WRITE - VaultScope.EXPORT)
        val ctx = items.associate { it ->
            val q = it["query"]?.toString().orEmpty()
            it["id"].toString() to (if (q.isBlank()) emptyList() else v.context(g.id, q, (it["k"] as? Number)?.toInt() ?: 8).map { r ->
                mapOf("text" to r.text, "ev" to r.evidence.name, "kind" to r.kind.name, "subj" to (r.subject?.let { s -> v.people().firstOrNull { p -> p.id == s }?.name } ?: r.subject), "at" to r.at, "id" to r.id) })
        }
        // style is measured on conversations with other people, not on notes to self
        val noteChats = all.groupBy { it["chat"].toString() }.filter { (_, ms) -> ms.all { it["sender"] == owner } }.keys.map { "chat:$it" }.toSet()
        val ownerTexts = v.all().filter { it.kind == RecordKind.UTTERANCE && it.subject !in noteChats }.map { it.text }
        val style = StyleProfile.of(ownerTexts)
        // the same vault through a second model adapter: the identity fingerprint must not move
        val fp = v.identityFingerprint()
        v.record(RecordKind.MEMORY, "model-generated summary", Evidence.RECORDED, 0.9, author = "model:other")
        val fpAfterModel = v.identityFingerprint()
        val evidence = v.all().groupingBy { it.evidence.name }.eachCount()
        val kinds = v.all().groupingBy { it.kind.name }.eachCount()
        File(d, "contexts.json").writeText(toJson(mapOf("contexts" to ctx, "injected" to injected, "style" to style.toMap(), "style_text" to style.describe(),
            "reports" to reports.associate { (f, r) -> f to mapOf("messages" to r.messages, "owner" to r.ownerMessages, "dups" to r.duplicates, "sessions" to r.sessions, "people" to r.people, "prefs" to r.preferences) },
            "evidence" to evidence, "kinds" to kinds, "fingerprint_stable" to (fp == fpAfterModel), "export_roundtrip" to (IdentityVault.import(v.export().let {
                // remove the probe record to compare exactly
                it }, { clockNow }).identityFingerprint() == v.identityFingerprint()),
            "audit_intact" to v.audit.intact())))
        File(d, "vault_export.json").writeText(v.export())
    }
}
