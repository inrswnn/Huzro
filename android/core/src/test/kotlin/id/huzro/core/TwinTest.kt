package id.huzro.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TwinTest {
    private fun send(ctx: String = "Budi") = Step(
        "a1", "Ketuk “Kirim” di com.whatsapp", ActionKind.SEND, "com.whatsapp", Risk.MEDIUM, consequential = true,
        args = mapOf("op" to "tap", "text" to "Kirim", "ctx" to ctx),
    )

    private fun pay(amount: Long?, ctx: String = "Toko Kulit") = Step(
        "a2", "Ketuk “Bayar”", ActionKind.PURCHASE, "com.shopee.id", Risk.HIGH, consequential = true,
        financial = amount, args = mapOf("op" to "tap", "text" to "Bayar", "ctx" to ctx),
    )

    private fun trained(step: Step, approved: Int, denied: Int = 0, l: ApprovalLearner = ApprovalLearner()): ApprovalLearner {
        repeat(approved) { l.record(step, ApprovalOutcome.APPROVED) }
        repeat(denied) { l.record(step, ApprovalOutcome.DENIED) }
        return l
    }

    @Test fun eventRoundTrip() {
        val e = ActivityEvent("e1", 1_700_000_000_000, EventSource.USER, EventKind.TYPE, "com.whatsapp", "Ketik pesan", "oke siap kak 🙏", mapOf("ctx" to "Budi"))
        assertEquals(e, ActivityEvent.fromJsonLine(e.toJsonLine()))
        assertNull(ActivityEvent.fromJsonLine("bukan json"))
    }

    @Test fun privacyGuardBlocksBanksAndOtp() {
        assertTrue(PrivacyGuard.isBankApp("com.bca.mybca.omni.android"))
        assertTrue(PrivacyGuard.isBankApp("id.co.bankfama.android"))
        assertTrue(PrivacyGuard.isBankApp("id.co.bri.brimo"))
        assertFalse(PrivacyGuard.isBankApp("com.whatsapp", "WhatsApp"))
        assertNull(PrivacyGuard.scrub("Kode OTP Anda 482913, jangan berikan ke siapa pun"))
        assertNull(PrivacyGuard.scrub("password saya 1234 ya"))
        assertEquals("ready kak, bisa dikirim hari ini", PrivacyGuard.scrub("ready kak, bisa dikirim hari ini"))
    }

    @Test fun autoApproveNeedsEnoughSamples() {
        val l = trained(send(), approved = 9)
        val d = l.decideOnTimeout(send(), AutoApproveSettings())
        assertFalse(d.approve); assertTrue("minimum" in d.reason)
        l.record(send(), ApprovalOutcome.APPROVED)
        assertTrue(l.decideOnTimeout(send(), AutoApproveSettings()).approve)
    }

    @Test fun autoApproveRespectsThreshold() {
        val l = trained(send(), approved = 17, denied = 3) // 85%
        assertFalse(l.decideOnTimeout(send(), AutoApproveSettings()).approve)
        repeat(13) { l.record(send(), ApprovalOutcome.APPROVED) } // 30/33 overall, but only 17/20 in the recent window
        assertFalse(l.decideOnTimeout(send(), AutoApproveSettings()).approve)
        repeat(5) { l.record(send(), ApprovalOutcome.APPROVED) } // recent window 18/20 = 90%
        assertTrue(l.decideOnTimeout(send(), AutoApproveSettings()).approve)
    }

    @Test fun recentDenialStopsAutoApproval() {
        val l = trained(send(), approved = 30)
        assertTrue(l.decideOnTimeout(send(), AutoApproveSettings()).approve)
        l.record(send(), ApprovalOutcome.DENIED) // the owner changed their mind
        assertFalse(l.decideOnTimeout(send(), AutoApproveSettings()).approve)
    }

    @Test fun timeoutsAndAutoDoNotInflateRate() {
        val l = trained(send(), approved = 2)
        repeat(20) { l.record(send(), ApprovalOutcome.AUTO_APPROVED); l.record(send(), ApprovalOutcome.TIMEOUT_DENIED) }
        assertEquals(2, l.stat(send()).decided)
        assertFalse(l.decideOnTimeout(send(), AutoApproveSettings()).approve)
    }

    @Test fun approvalIsPerKindNotGlobal() {
        val l = trained(send("Budi"), approved = 30)
        // Different recipient = different action kind -> no examples yet
        assertFalse(l.decideOnTimeout(send("Pak RT"), AutoApproveSettings()).approve)
        // The message-sending rate does not apply to payments
        assertFalse(l.decideOnTimeout(pay(50_000), AutoApproveSettings()).approve)
    }

    @Test fun moneyIsNeverAutoApprovedOnTimeout() {
        // NEXT GEN upgrade: financial actions = CRITICAL -> never approved automatically, regardless of rate and history.
        val s = AutoApproveSettings()
        val l = trained(pay(90_000), approved = 50)
        val d = l.decideOnTimeout(pay(90_000), s)
        assertFalse(d.approve)
        assertFalse(l.decideOnTimeout(pay(null), s).approve)
        val now = 1_700_000_000_000L
        val daily = ApprovalLearner(clock = { now })
        repeat(20) { daily.record(pay(100_000), ApprovalOutcome.APPROVED) }
        assertFalse(daily.decideOnTimeout(pay(100_000), s).approve)
        // History is still recorded for statistics
        assertTrue(l.knowsCounterparty(pay(90_000)))
    }

    @Test fun externalOriginNeverAutoApprovesMoney() {
        val l = trained(pay(10_000), approved = 50)
        assertFalse(l.decideOnTimeout(pay(10_000).copy(origin = Origin.EXTERNAL), AutoApproveSettings()).approve)
        // Chat replies from external triggers are allowed, provided the rate is high
        val l2 = trained(send(), approved = 20)
        assertTrue(l2.decideOnTimeout(send().copy(origin = Origin.EXTERNAL), AutoApproveSettings()).approve)
    }

    @Test fun learnerPersists() {
        val l = trained(pay(90_000), approved = 12)
        val copy = ApprovalLearner().apply { load(l.export()) }
        assertEquals(12, copy.stat(pay(90_000)).approved)
        assertTrue(copy.knowsCounterparty(pay(90_000)))
    }

    @Test fun parseInsightsAndDropSecrets() {
        var n = 0
        val raw = """```json
            {"routines":[{"text":"Cek chat WhatsApp tiap pagi","time":"08:00","days":"setiap hari","task":"Buka WhatsApp dan ringkas chat belum dibaca","confidence":0.8},
                         {"text":"lemah","confidence":0.2}],
             "procedures":[{"goal":"Balas chat pelanggan Kypso","app":"com.whatsapp","steps":["Buka chat","Ketik balasan","Kirim"],"confidence":0.9}],
             "style":{"summary":"Santai, sering pakai 'kak' dan 🙏","examples":["siap kak 🙏","OTP 123456"]},
             "preferences":[{"text":"Suka balasan singkat","confidence":0.9}],
             "approval_notes":[]}
            ```"""
        val list = TwinLearner.parse(raw, 0L, { "i${++n}" })
        assertEquals(1, list.count { it.kind == InsightKind.ROUTINE })
        assertEquals("08:00", list.first { it.kind == InsightKind.ROUTINE }.meta["time"])
        assertEquals(3, list.first { it.kind == InsightKind.PROCEDURE }.meta["steps"]!!.split('\n').size)
        val style = list.first { it.kind == InsightKind.STYLE }
        assertFalse("123456" in style.meta["examples"]!!)
        assertNotNull(list.firstOrNull { it.kind == InsightKind.PREFERENCE })
    }

    @Test fun mergeAddsEvidenceInsteadOfDuplicating() {
        val a = TwinInsight("1", InsightKind.ROUTINE, "Cek chat WhatsApp tiap pagi", createdAt = 0)
        val b = TwinInsight("2", InsightKind.ROUTINE, "Setiap pagi cek chat WhatsApp", createdAt = 1)
        val s1 = TwinInsight("3", InsightKind.STYLE, "Santai", mapOf("examples" to "siap kak"), createdAt = 0)
        val s2 = TwinInsight("4", InsightKind.STYLE, "Santai, pakai emoji", mapOf("examples" to "oke kak 🙏"), createdAt = 2)
        val merged = TwinLearner.merge(listOf(a, s1), listOf(b, s2))
        assertEquals(2, merged.size)
        assertEquals(2, merged.first { it.kind == InsightKind.ROUTINE }.evidence)
        assertEquals("Santai, pakai emoji", merged.first { it.kind == InsightKind.STYLE }.text)
        assertEquals(2, merged.first { it.kind == InsightKind.STYLE }.meta["examples"]!!.split('\n').size)
    }

    @Test fun batchesRespectSize() {
        val lines = (1..100).map { "baris nomor $it ".repeat(10) }
        val b = TwinLearner.batches(lines, 2_000)
        assertTrue(b.size > 1)
        assertTrue(b.all { it.length <= 2_200 })
        assertEquals(100, b.sumOf { it.trimEnd().split('\n').size })
    }

    @Test fun screenContextReadsHeaderAndAmount() {
        val els = listOf(
            ScreenElement(1, "Kembali", "ImageButton", "up", true, false, false, false, 0, 50, 100, 150),
            ScreenElement(2, "Budi Santoso", "TextView", "title", false, false, false, false, 120, 50, 600, 120),
            ScreenElement(3, "Total Rp 125.000", "TextView", "", false, false, false, false, 0, 1800, 1080, 1900),
            ScreenElement(4, "Rp150.000", "TextView", "", false, false, false, false, 0, 1700, 1080, 1790),
        )
        val snap = ScreenSnapshot("com.whatsapp", 1080, 2400, els)
        assertEquals("Budi Santoso", ScreenContext.header(snap))
        assertEquals(150_000L, ScreenContext.maxRupiah(snap))
    }
}
