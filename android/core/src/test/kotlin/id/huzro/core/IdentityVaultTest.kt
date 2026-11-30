package id.huzro.core

import kotlin.test.*

class IdentityVaultTest {
    private var now = 1_000_000L
    private fun vault() = IdentityVault("Budi") { now }
    private val src = SourceRef("whatsapp", "chat.txt", "line:1", "h")

    @Test fun provenanceRulesCannotBeBypassed() {
        val v = vault()
        assertEquals(Evidence.RECORDED, v.record(RecordKind.MEMORY, "Lahir di Batam", Evidence.RECORDED, 1.0, source = src).evidence)
        assertEquals(Evidence.UNCERTAIN, v.record(RecordKind.MEMORY, "no source", Evidence.RECORDED, 1.0).evidence)
        assertEquals(Evidence.INFERRED, v.record(RecordKind.MEMORY, "model says", Evidence.RECORDED, 1.0, source = src, author = "model:x").evidence)
        assertEquals(Evidence.UNCERTAIN, v.record(RecordKind.MEMORY, "he promised me 100", Evidence.RECORDED, 1.0, source = src, author = "third-party:eve").evidence)
    }

    @Test fun contradictionIsKeptButMarked() {
        val v = vault()
        val a = v.record(RecordKind.PREFERENCE, "suka kopi hitam", Evidence.RECORDED, 1.0, source = src, key = "pref:drink", value = "kopi hitam")
        val b = v.record(RecordKind.PREFERENCE, "suka teh manis", Evidence.INFERRED, 0.8, key = "pref:drink", value = "teh manis", author = "model:x")
        assertEquals(Evidence.UNCERTAIN, b.evidence)
        assertEquals(a.id, v.current("pref:drink")!!.id)
        now += 1000
        // the owner changes their mind: the new value supersedes, history is kept
        val c = v.record(RecordKind.PREFERENCE, "sekarang suka teh", Evidence.RECORDED, 1.0, source = src, key = "pref:drink", value = "teh", confirmed = true)
        v.confirm(c.id)
        assertEquals(c.id, v.current("pref:drink")!!.id)
        assertEquals(3, v.history("pref:drink").size)
    }

    @Test fun modelsCannotChangeTheIdentityFingerprint() {
        val v = vault()
        v.record(RecordKind.VALUE, "jujur itu penting", Evidence.RECORDED, 1.0, source = src)
        val fp = v.identityFingerprint()
        v.record(RecordKind.MEMORY, "a reconstruction", Evidence.SYNTHETIC, 0.5, author = "model:qwen")
        v.record(RecordKind.MEMORY, "an inference", Evidence.INFERRED, 0.5, author = "model:smol")
        assertEquals(fp, v.identityFingerprint())
    }

    @Test fun grantsAreScopedRevocableAndAudited() {
        val v = vault()
        v.record(RecordKind.MEMORY, "rahasia keluarga", Evidence.RECORDED, 1.0, source = src)
        v.record(RecordKind.UTTERANCE, "wkwk iya", Evidence.RECORDED, 1.0, source = src)
        val g = v.grant("representation", setOf(VaultScope.STYLE))
        assertEquals(1, v.read(g.id).size)
        assertFailsWith<VaultException> { v.read(g.id, setOf(RecordKind.MEMORY)) }
        v.revoke(g.id)
        assertFailsWith<VaultException> { v.read(g.id) }
        val g2 = v.grant("family", setOf(VaultScope.MEMORIES), expiresAt = now + 10)
        now += 11
        assertFailsWith<VaultException> { v.read(g2.id) }
        assertTrue(v.audit.intact())
        v.audit.entries[0] = v.audit.entries[0].copy(detail = "edited")
        assertFalse(v.audit.intact())
    }

    @Test fun exportIsPortableAndTamperEvident() {
        val v = vault()
        v.addPerson(Person("p1", "Ani", "adik", setOf("dek")))
        v.record(RecordKind.RELATIONSHIP, "Ani adik saya", Evidence.RECORDED, 1.0, source = src, subject = "p1")
        val json = v.export()
        val w = IdentityVault.import(json, { now })
        assertEquals(v.identityFingerprint(), w.identityFingerprint())
        assertEquals("p1", w.person("dek")!!.id)
        assertFailsWith<VaultException> { IdentityVault.import(json.replace("Ani adik saya", "Ani kakak saya"), { now }) }
    }

    @Test fun sealedVaultShredsDeletedRecordsInEveryCopy() {
        val v = vault()
        val keep = v.record(RecordKind.MEMORY, "boleh disimpan", Evidence.RECORDED, 1.0, source = src)
        val gone = v.record(RecordKind.MEMORY, "hapus ini", Evidence.RECORDED, 1.0, source = src)
        val master = VaultSeal.newKey()
        val sealed = VaultSeal.seal(v, master)
        assertFalse(sealed.blob.contains("hapus ini"))
        val backup = sealed.blob // an old copy of the blob somewhere
        val keys = sealed.keys - gone.id // the owner deletes: the key store forgets the record's key
        val opened = VaultSeal.open(SealedVault(backup, keys), master) { now }
        assertNotNull(opened.get(keep.id)); assertNull(opened.get(gone.id))
        assertTrue(gone.id in opened.deleted())
        // a record removed from the blob itself is detected
        val tampered = backup.replace(Regex("\\{\"id\":\"${keep.id}\"[^}]*\\},?"), "")
        assertFailsWith<Exception> { VaultSeal.open(SealedVault(tampered, sealed.keys), master) { now } }
        // the wrong master key opens nothing
        assertFailsWith<Exception> { VaultSeal.open(sealed, VaultSeal.newKey()) { now } }
    }

    @Test fun masterKeyRecoversFromGuardianShares() {
        val key = VaultSeal.newKey()
        val shares = VaultSeal.split(key, 5, 3)
        assertContentEquals(key, VaultSeal.combine(shares.take(3)))
        assertContentEquals(key, VaultSeal.combine(listOf(shares[4], shares[1], shares[2])))
        assertFalse(key.contentEquals(VaultSeal.combine(shares.take(2))))
    }

    @Test fun deletedRecordsCannotReturn() {
        val v = vault()
        val r = v.record(RecordKind.MEMORY, "x", Evidence.RECORDED, 1.0, source = src)
        v.delete(r.id, "owner asked")
        assertFailsWith<VaultException> { v.add(r) }
    }

    @Test fun whatsappExportIsParsed() {
        val txt = """1/8/25, 14:28 - Messages and calls are end-to-end encrypted. Only people in this chat can read them.
9/22/20, 22:21 - Kennedy created group "Pung"
9/22/20, 22:25 - Risky Kurniawan: aku suka kopi susu
9/22/20, 22:26 - Kennedy: <Media omitted>
9/22/20, 22:27 - Kennedy: oke
lanjut besok
9/23/20, 9:05 - Risky Kurniawan: aku suka kopi susu
9/23/20, 21:00 - Risky Kurniawan: This message was deleted"""
        val msgs = ChatImport.whatsapp(txt, "Pung")
        assertEquals(3, msgs.size)
        assertEquals("oke\nlanjut besok", msgs[1].text)
        val v = vault()
        val rep = VaultImporter(v, setOf("Risky Kurniawan")).import(msgs, "chat.txt")
        assertEquals(1, rep.duplicates)
        assertEquals(1, rep.preferences)
        assertEquals(Evidence.INFERRED, v.all().first { it.kind == RecordKind.PREFERENCE }.evidence)
        assertNotNull(v.person("Kennedy"))
        val g = v.grant("rep", VaultScope.values().toSet())
        assertTrue(v.context(g.id, "kopi apa yang disukai").any { it.text.contains("kopi") })
    }
}
