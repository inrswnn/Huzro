package id.nuckelavee.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CallPolicyTest {
    private val yaml = """
call_handling:
  owner_name: "Budi"
  hard_rules: { max_call_seconds: 120, record_audio: false }
  caller_classes:
    vip: { action: ring }
    contact: { action: ring_then_path, ring_seconds: 15 }
    unknown: { action: silent_then_path }
    suspected_spam: { action: reject }
    blocked: { action: reject }
  topic_zones:
    autonomous: [take_message]
    approval: [schedule_callback]
    restricted: [otp, pin]
  path_a:
    auto_reply:
      once_per_number_hours: 6
      template: >
        Halo, ini asisten digital {owner_name}.
"""

    @Test fun parsesConfig() {
        val c = CallConfigLoader.parse(yaml)
        assertEquals("Budi", c.ownerName)
        assertEquals(120, c.maxCallSeconds)
        assertEquals(15, c.ringSeconds)
        assertEquals(CallAction.REJECT, c.actions[CallerClass.SUSPECTED_SPAM])
    }

    @Test fun topicZones() {
        val p = CallPolicy(CallConfigLoader.parse(yaml))
        assertEquals(Zone.RESTRICTED, p.topicZone("otp"))
        assertEquals(Zone.APPROVAL, p.topicZone("schedule_callback"))
        assertEquals(Zone.AUTONOMOUS, p.topicZone("take_message"))
        assertEquals(Zone.APPROVAL, p.topicZone("topik_baru"))
    }

    @Test fun autoReplyDisclosesAiAndUsesOwnerName() {
        val t = CallPolicy(CallConfigLoader.parse(yaml)).autoReplyText()
        assertTrue(t.contains("asisten digital Budi"))
    }

    @Test fun skipsShortcodeAndUnknownInternational() {
        val p = CallPolicy(CallConfig())
        assertFalse(p.isEligibleForAutoReply("1234", false))
        assertFalse(p.isEligibleForAutoReply("+14155550123", false))
        assertTrue(p.isEligibleForAutoReply("+628123456789", false))
        assertTrue(p.isEligibleForAutoReply("+14155550123", true))
    }

    @Test fun limiterAllowsOncePerWindow() {
        var now = 0L
        val l = AutoReplyLimiter(6) { now }
        assertTrue(l.tryAcquire("+628111"))
        assertFalse(l.tryAcquire("+628111"))
        now += 7 * 3_600_000L
        assertTrue(l.tryAcquire("+628111"))
    }
}
