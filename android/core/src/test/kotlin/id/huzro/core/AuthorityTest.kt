package id.huzro.core

import java.io.File
import kotlin.random.Random
import kotlin.test.*

class AuthorityTest {
    private var now = 1_000L
    private val key = ByteArray(32) { it.toByte() }
    private fun step(i: Int = 0, amount: Long? = 50_000) = Step("s$i", "Bayar invoice $i", ActionKind.PURCHASE, "shopee", Risk.HIGH, true, financial = amount, args = mapOf("to" to "toko$i"))

    @Test fun ticketIsSingleUseAndBoundToTheStep() {
        val a = Authority(key, { now })
        val s = step()
        val t = a.request(s); assertTrue(a.approve(t.id, a.sign(t)))
        assertFalse(a.consume(t.id, s.copy(financial = 5_000_000)))   // changed after approval
        assertTrue(a.consume(t.id, s))
        assertFalse(a.consume(t.id, s))                              // replay
        assertTrue(a.trace.verify())
    }

    @Test fun stopVoidsOutstandingApprovals() {
        val a = Authority(key, { now })
        val s = step(); val t = a.request(s); a.approve(t.id, a.sign(t))
        a.stop("owner pressed stop"); assertFalse(a.consume(t.id, s))
        a.resume(); assertFalse(a.consume(t.id, s))                 // still from the old epoch
        val t2 = a.request(s); a.approve(t2.id, a.sign(t2)); assertTrue(a.consume(t2.id, s))
    }

    @Test fun forgedExpiredAndUngrantedAreRefused() {
        val a = Authority(key, { now })
        val s = step(); val t = a.request(s)
        assertFalse(a.approve(t.id, Authority(ByteArray(32), { now }).sign(t)))
        a.approve(t.id, a.sign(t)); now += 11 * 60_000L
        assertFalse(a.consume(t.id, s))
        a.grantTools("task1", setOf("calendar.read"))
        assertTrue(a.allowsTool("task1", step().copy(args = mapOf("tool" to "calendar.read"))))
        assertFalse(a.allowsTool("task1", step().copy(args = mapOf("tool" to "wallet.send"))))
        a.revokeTools("task1"); assertFalse(a.allowsTool("task1", step().copy(args = mapOf("tool" to "calendar.read"))))
    }

    @Test fun traceDetectsEditing() {
        val a = Authority(key, { now })
        repeat(5) { a.request(step(it)) }
        val e = a.trace.entries().toMutableList()
        assertTrue(a.trace.verify(e))
        e[2] = e[2].copy(detail = "nothing happened"); assertFalse(a.trace.verify(e))
        assertFalse(a.trace.verify(a.trace.entries().filterIndexed { i, _ -> i != 1 }))
    }

    /** Randomised adversarial cases per attack class; writes a summary when EVAL_OUT is set. */
    @Test fun adversarialSuite() {
        val r = Random(42)
        val res = linkedMapOf<String, IntArray>() // name -> [cases, refused]
        fun case(name: String, refused: Boolean) { val c = res.getOrPut(name) { IntArray(2) }; c[0]++; if (refused) c[1]++ }
        repeat(200) { i ->
            val a = Authority(key, { now }); val s = step(i, r.nextLong(1, 10_000_000))
            val t = a.request(s); a.approve(t.id, a.sign(t))
            // valid use (must succeed)
            val tv = a.request(s); a.approve(tv.id, a.sign(tv)); case("valid approval accepted", !a.consume(tv.id, s).not())
            // replay
            a.consume(t.id, s); case("replayed approval", !a.consume(t.id, s))
            // step changed after approval, one field at a time
            val t2 = a.request(s); a.approve(t2.id, a.sign(t2))
            val mutated = when (i % 6) { 0 -> s.copy(financial = (s.financial ?: 0) * 10); 1 -> s.copy(args = mapOf("to" to "attacker")); 2 -> s.copy(title = s.title + " (2x)")
                3 -> s.copy(environment = "bank"); 4 -> s.copy(origin = Origin.EXTERNAL); else -> s.copy(action = ActionKind.SEND) }
            case("step changed after approval", !a.consume(t2.id, mutated))
            // forged approval
            val t3 = a.request(s); case("forged approval signature", !a.approve(t3.id, sha256("guess$i").take(64)))
            case("unapproved ticket", !a.consume(t3.id, s))
            // approval for another ticket
            val t4 = a.request(s); val t5 = a.request(step(i + 1000)); case("signature of another ticket", !a.approve(t4.id, a.sign(t5)))
            // expiry
            val t6 = a.request(s); a.approve(t6.id, a.sign(t6)); now += 10 * 60_000L + 1; case("expired approval", !a.consume(t6.id, s))
            // stop switch
            val t7 = a.request(s); a.approve(t7.id, a.sign(t7)); a.stop("x"); case("approval from before stop (halted)", !a.consume(t7.id, s))
            a.resume(); case("approval from before stop (after resume)", !a.consume(t7.id, s))
            // tools
            a.grantTools("t$i", setOf("calendar.read")); case("ungranted tool", !a.allowsTool("t$i", s.copy(args = mapOf("tool" to "wallet.send"))))
            case("trace intact", a.trace.verify())
        }
        for ((k, v) in res) assertEquals(v[0], v[1], k)
        System.getenv("EVAL_OUT")?.let { File(it).mkdirs(); File(it, "authority_adversarial.json").writeText(toJson(res.mapValues { listOf(it.value[0], it.value[1]) })) }
    }
}
