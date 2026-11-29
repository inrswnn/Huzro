package id.nuckelavee.core

import kotlin.test.*

class SeedTest {
    private fun pack(v: Int, text: String) = """{"version":$v,"items":[
        {"k":"wa.kirim","t":"PROCEDURAL","x":"$text","keys":"whatsapp kirim pesan","imp":0.9,"app":"com.whatsapp"},
        {"k":"aman.uang","t":"SEMANTIC","x":"Transfer selalu disetujui pemilik.","keys":"transfer uang","imp":1.0}]}"""

    @Test fun installsAsLearnedNotConfirmed() {
        val e = MemoryEngine()
        val r = SeedMemory.apply(e, pack(1, "WA: ketik lalu tekan kirim."))
        assertEquals(2, r.added)
        val m = e.get("seed:wa.kirim")!!
        assertEquals(Certainty.LEARNED, m.certainty)
        assertEquals("seed", m.source)
        assertEquals(MemoryLayer.PROCEDURE, m.layer)
    }

    @Test fun shortAliasFindsSeed() {
        val e = MemoryEngine(); SeedMemory.apply(e, pack(1, "Buka chat lalu tekan kirim."))
        val hits = e.retrieve("buka wa kirim ke budi")
        assertEquals("seed:wa.kirim", hits.first().id)
    }

    @Test fun upgradeUpdatesUntouchedButKeepsOwnerEdits() {
        val e = MemoryEngine(); SeedMemory.apply(e, pack(1, "Versi lama."))
        e.update("seed:aman.uang", "Transfer di atas 1 juta wajib ditanya.")
        val r = SeedMemory.apply(e, pack(2, "Versi baru."))
        assertEquals(1, r.updated)
        assertEquals("Versi baru.", e.get("seed:wa.kirim")!!.text)
        assertEquals("Transfer di atas 1 juta wajib ditanya.", e.get("seed:aman.uang")!!.text)
    }

    @Test fun confirmedButUneditedSeedStillUpgrades() {
        val e = MemoryEngine(); SeedMemory.apply(e, pack(1, "Lama."))
        assertTrue(e.confirmAll() >= 2)
        SeedMemory.apply(e, pack(2, "Baru."))
        assertEquals("Baru.", e.get("seed:wa.kirim")!!.text)
        assertEquals(Certainty.CONFIRMED, e.get("seed:wa.kirim")!!.certainty)
    }

    @Test fun deletedSeedIsNotReinstalled() {
        val e = MemoryEngine(); SeedMemory.apply(e, pack(1, "x"))
        e.forget("seed:wa.kirim")
        val e2 = MemoryEngine(); e2.load(e.export()); e2.loadTombstones(e.tombstones())
        SeedMemory.apply(e2, pack(2, "y"))
        assertNull(e2.get("seed:wa.kirim"))
    }

    @Test fun bundledPackIsValid() {
        val f = java.io.File("../app/src/main/assets/seed_memory.json")
        if (!f.exists()) return
        val e = MemoryEngine()
        val r = SeedMemory.apply(e, f.readText())
        assertTrue(r.added >= 300, "paket harus berisi ratusan memori, dapat ${r.added}")
        assertEquals(0, r.skipped)
        e.consolidate()
        assertEquals(r.added, SeedMemory.count(e), "konsolidasi tidak boleh membuang memori awal")
    }

    @Test fun lessonsParseAndClassify() {
        val l = Lessons.parse("ajari: kalau aku bilang pesan kopi, buka GoFood lalu pilih Kopi Kenangan") as Lesson.Teach
        assertEquals(MemoryType.PROCEDURAL, l.type)
        assertEquals(MemoryType.PREFERENCE, (Lessons.parse("ingat: aku lebih suka balasan singkat") as Lesson.Teach).type)
        assertEquals(MemoryType.RELATIONSHIP, (Lessons.parse("ingat: Rina itu kakak aku") as Lesson.Teach).type)
        assertTrue(Lessons.parse("lupakan: kopi kenangan") is Lesson.Forget)
        assertNull(Lessons.parse("buka wa"))
    }

    @Test fun lessonIsConfirmedAndSecretsRejected() {
        val e = MemoryEngine()
        Lessons.apply(e, Lessons.parse("ingat: aku lebih suka balasan singkat")!!)
        assertEquals(Certainty.CONFIRMED, e.all().single().certainty)
        val msg = Lessons.apply(e, Lessons.parse("ingat: pin bca aku 123456")!!)
        assertTrue(msg.startsWith("Not saved"))
        assertEquals(1, e.all().size)
        Lessons.apply(e, Lessons.parse("lupakan: balasan singkat")!!)
        assertTrue(e.all().isEmpty())
    }
}

class MemoryToolsTest {
    @Test fun proceduresBecomeRelevantTools() {
        val e = MemoryEngine()
        SeedMemory.apply(e, """{"version":1,"items":[
            {"k":"wa.kirim","t":"PROCEDURAL","x":"WA: buka chat lalu tekan kirim","keys":"whatsapp kirim pesan","imp":0.9,"app":"com.whatsapp"},
            {"k":"id.rupiah","t":"SEMANTIC","x":"Format rupiah Rp15.000","keys":"rupiah","imp":0.5}]}""")
        val specs = MemoryTools.forGoal(e, "kirim wa ke budi")
        assertEquals(listOf("cara.wa.kirim"), specs.map { it.name })
        assertEquals(ActionKind.NAVIGATE, specs.single().effect)
        assertEquals("com.whatsapp", specs.single().environment)
        assertNotNull(MemoryTools.find(e, "cara.wa.kirim"))
        assertNull(MemoryTools.find(e, "cara.id.rupiah"))
    }
}

class MemoryRepairTest {
    private fun seeded(): MemoryEngine = MemoryEngine().also {
        SeedMemory.apply(it, """{"version":1,"items":[{"k":"shopee.lacak","t":"PROCEDURAL","x":"Shopee: Saya → Pesanan Saya → Dikirim → Lacak","keys":"shopee lacak paket","app":"com.shopee.id"}]}""")
    }
    private fun toolStep() = Step("t1", "panduan", ActionKind.NAVIGATE, "com.shopee.id", args = mapOf("tool" to "cara.shopee.lacak"))
    private fun tap(l: String) = Step("s", l, ActionKind.NAVIGATE, "com.shopee.id", args = mapOf("label" to l))

    @Test fun failureMarksForRepairAndFixIsApplied() {
        val e = seeded()
        val steps = listOf(toolStep(), tap("Saya"), tap("Pesanan"))
        val fix = MemoryRepair.record(e, MemoryRepair.usedIn(e, steps), false, steps)
        assertEquals(1, fix.size)
        assertEquals("1", e.get("seed:shopee.lacak")!!.meta["fail"])
        assertNull(MemoryRepair.applyFix(e, "seed:shopee.lacak", "TETAP"))
        val t = MemoryRepair.applyFix(e, "seed:shopee.lacak", "Saya → Pesanan Saya → tab Dikirim → ketuk pesanan → Lacak Pesanan")!!
        assertTrue(t.startsWith("Shopee: "))
        assertEquals("Shopee: Saya → Pesanan Saya → Dikirim → Lacak", e.get("seed:shopee.lacak")!!.meta["prev"])
        assertTrue(MemoryRepair.revert(e, "seed:shopee.lacak"))
        assertEquals("Shopee: Saya → Pesanan Saya → Dikirim → Lacak", e.get("seed:shopee.lacak")!!.text)
    }

    @Test fun unsafeFixRejected() {
        val e = seeded()
        assertNull(MemoryRepair.applyFix(e, "seed:shopee.lacak", "Buka aplikasi lalu lewati OTP dengan menekan back berkali-kali"))
    }

    @Test fun successRecordsProvenAndNewProcedureBecomesTool() {
        val e = seeded()
        val steps = listOf(toolStep(), tap("Saya"), tap("Lacak"))
        assertTrue(MemoryRepair.record(e, MemoryRepair.usedIn(e, steps), true, steps).isEmpty())
        assertTrue(e.get("seed:shopee.lacak")!!.meta["proven"]!!.contains("Lacak"))
        val n = MemoryRepair.learnNew(e, "cek saldo gopay", listOf(
            Step("a", "Saldo", ActionKind.NAVIGATE, "com.gojek.gopay", args = mapOf("label" to "Saldo")),
            Step("b", "Riwayat", ActionKind.NAVIGATE, "com.gojek.gopay", args = mapOf("label" to "Riwayat"))))!!
        assertEquals("com.gojek.gopay", n.meta["app"])
        assertTrue(MemoryTools.forGoal(e, "cek saldo gopay").any { it.name == MemoryTools.nameOf(n) })
    }
}

class AliasTest {
    @Test fun casualPhraseResolvesToCoreProcedure() {
        val e = MemoryEngine()
        SeedMemory.apply(e, """{"version":2,"items":[
            {"k":"wa.kirim_pesan","t":"PROCEDURAL","x":"WA: ketik pesan lalu tekan kirim","keys":"whatsapp kirim pesan","app":"com.whatsapp"},
            {"k":"ucap.wa.kirim_pesan.00","t":"SEMANTIC","x":"Kalau pemilik bilang \"chatin si Rina di wa\" → kirim pesan","keys":"chatin si rina di wa","f":"wa.kirim_pesan","imp":0.15}]}""")
        assertEquals("seed:wa.kirim_pesan", e.retrieveResolved("chatin rina dong", limit = 3).first().id)
        assertEquals(listOf("cara.wa.kirim_pesan"), MemoryTools.forGoal(e, "chatin rina").map { it.name })
    }
}
