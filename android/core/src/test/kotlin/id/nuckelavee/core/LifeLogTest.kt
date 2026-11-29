package id.nuckelavee.core

import kotlin.test.*

class LifeLogTest {
    private fun log(now: Long = 1_700_000_000_000L): Pair<LifeLog, () -> String?> {
        var json: String? = null
        return LifeLog({ json }, { json = it }, { now }) to { json }
    }

    @Test fun storesMomentsAndFiltersSecrets() {
        val (l, _) = log()
        assertNotNull(l.add(MomentKind.SEEN, "Ketemu Budi di kafe", people = listOf("Budi"), place = "Kopi Kenangan"))
        assertNull(l.add(MomentKind.NOTE, "   "))
        val m = l.add(MomentKind.MESSAGE, "Chat bank", "OTP kamu 123456 jangan diberikan")!!
        assertTrue(m.text.startsWith("[filtered"), "rahasia harus disaring: ${m.text}")
        assertEquals(2, l.all().size)
    }

    @Test fun persistsAcrossReload() {
        val (l, read) = log()
        l.add(MomentKind.PLACE, "Di kantor BPS", place = "BPS Batam"); l.save()
        val l2 = LifeLog(read, {})
        assertEquals(1, l2.all().size)
        assertEquals("BPS Batam", l2.all().first().place)
    }

    @Test fun searchByKeywordAndTime() {
        val now = 1_700_000_000_000L; val day = 86_400_000L
        val (l, _) = log(now)
        l.add(MomentKind.SEEN, "Met Rina about bag design", people = listOf("Rina"), at = now - 2 * day)
        l.add(MomentKind.TASK, "Send invoice to Budi", people = listOf("Budi"), at = now - 10 * 60_000)
        assertEquals("Met Rina about bag design", l.search("rina design").first().title)
        val today = l.search("today")
        assertTrue(today.all { it.at >= now - day })
        assertTrue(l.search("last week anything").size >= 2)
        assertTrue(l.search("hari ini").all { it.at >= now - day })
        assertTrue(l.search("minggu lalu apa aja").size >= 2)
    }

    @Test fun mergesDuplicateBursts() {
        val now = 1_700_000_000_000L; val (l, _) = log(now)
        val a = l.add(MomentKind.DEVICE, "Jam pintar tersambung", at = now)
        val b = l.add(MomentKind.DEVICE, "Jam pintar tersambung", at = now + 1000)
        assertEquals(a!!.id, b!!.id)
        assertEquals(1, l.all().size)
    }

    @Test fun forgetByDay() {
        val now = 1_700_000_000_000L; val tz = java.util.TimeZone.getTimeZone("Asia/Jakarta")
        val (l, _) = log(now)
        l.add(MomentKind.NOTE, "hari ini", at = now)
        l.add(MomentKind.NOTE, "kemarin", at = now - 86_400_000L)
        val today = l.dayKey(now, tz)
        assertEquals(1, l.forgetDay(today, tz))
        assertEquals(1, l.all().size)
    }

    @Test fun qaPromptUsesMomentsOnly() {
        val now = 1_700_000_000_000L; val (l, _) = log(now)
        l.add(MomentKind.SEEN, "Ketemu Budi", people = listOf("Budi"), at = now)
        val p = LifeQA.prompt("ketemu siapa?", l.search("ketemu"), listOf("Budi itu rekan kerja"))
        assertTrue(p.contains("Budi"))
        assertTrue(p.contains("Memory"))
    }
}
