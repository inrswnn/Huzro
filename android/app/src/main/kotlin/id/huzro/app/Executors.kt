package id.huzro.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import id.huzro.core.*
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/** Tracks the SMS actionId per step so its result can be verified via the ledger (sentIntent). */
object SmsTracker { val ids = ConcurrentHashMap<String, String>() }

/** List of known ops; other ops are REFUSED (never guessed). */
object Ops {
    const val DESCRIPTION =
        "open_app(package) | click_text(text) | long_press(text) or long_press(x,y) | tap(x,y) | " +
        "type_text(text, field?, append?) | scroll(dir=up|down|left|right; content direction) | swipe(dir; finger direction) | " +
        "back | home | recents | notifications | read_screen | " +
        "send_sms(number,text) with environment=sms action=SEND"
}

/** Native execution (no UI): opening apps and SMS. Anything else is not attempted; the router falls back to the UI. */
class NativeExecutor(private val ctx: Context) : Executor {
    private val recentSms = ArrayDeque<Long>()

    override suspend fun execute(step: Step, method: Method): ExecResult {
        val app = HuzroApp.instance
        return when (step.args["op"]) {
            "open_app" -> {
                val query = step.args["package"].orEmpty()
                val info = AppResolver.resolve(ctx, query) ?: return ExecResult(false, "App '$query' not found")
                if (info.pkg in app.blockedPackages()) return ExecResult(false, "Package blocked by the user")
                val i = ctx.packageManager.getLaunchIntentForPackage(info.pkg) ?: return ExecResult(false, "App can't be opened")
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                // Opened from the accessibility context when available: bypasses the launch-activity-from-background restriction.
                (HuzroAccessibilityService.instance ?: ctx).startActivity(i)
                HuzroAccessibilityService.instance?.awaitPackage(info.pkg, 4000) ?: delay(1500)
                ExecResult(true, info.label)
            }
            "tool" -> DeviceTools.execute(ctx, step)
            "send_sms" -> {
                if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return ExecResult(false, "SEND_SMS permission not granted")
                val number = step.args["number"].orEmpty().filter { it.isDigit() || it == '+' }
                val text = step.args["text"].orEmpty()
                if (number.filter { it.isDigit() }.length <= 6) return ExecResult(false, "Short/premium numbers rejected")
                if (text.isBlank() || text.length > 480) return ExecResult(false, "Text empty or too long")
                if (SecretFilter.containsSecret(text)) return ExecResult(false, "Text contains a secret; not sent")
                val now = System.currentTimeMillis()
                while (recentSms.isNotEmpty() && now - recentSms.first() > 60_000) recentSms.removeFirst()
                if (recentSms.size >= 5) return ExecResult(false, "Limit 5 SMS per minute")
                val id = SmsReplier.sendWithId(ctx, number, text) ?: return ExecResult(false, "Failed to start sending the SMS")
                recentSms.addLast(now); SmsTracker.ids[step.id] = id
                ExecResult(true, id)
            }
            else -> ExecResult(false, "not a native op")
        }
    }
}

/** Execution via the accessibility service. */
class UiExecutor(private val ctx: Context) : Executor {
    override suspend fun execute(step: Step, method: Method): ExecResult {
        val op = step.args["op"]
        val app = HuzroApp.instance
        if (op == "open_app") return NativeExecutor(ctx).execute(step, Method.NATIVE)
        if (op == "tool") return ExecResult(false, "tools only via the native path")
        val svc = HuzroAccessibilityService.instance ?: return shizukuFallback(step)
        if (op == "send_sms") return ExecResult(false, "send_sms only via the native path")
        val pkg = svc.currentPackage()
        if (pkg in app.blockedPackages()) return ExecResult(false, "App '$pkg' is blocked by the user for automation")
        fun f(k: String) = step.args[k]?.toFloatOrNull()
        val a = step.args
        return when (op) {
            "read_screen" -> ExecResult(true)
            "click_text" -> ExecResult(svc.clickByText(a["text"].orEmpty())).also { svc.awaitSettle() }
            "long_press" -> {
                val x = f("x"); val y = f("y")
                ExecResult(if (x != null && y != null) svc.longPress(x, y) else svc.longPressByText(a["text"].orEmpty())).also { svc.awaitSettle() }
            }
            "tap" -> {
                val x = f("x"); val y = f("y")
                if (x == null || y == null) ExecResult(false, "x,y wajib")
                else ExecResult(svc.tap(x, y) || svc.clickAtPoint(x.toInt(), y.toInt())).also { svc.awaitSettle() } // gesture first, node click as fallback
            }
            "enter" -> ExecResult(svc.enter()).also { svc.awaitSettle() }
            "wait" -> { delay((a["seconds"]?.toLongOrNull() ?: 2L).coerceIn(1, 30) * 1000); ExecResult(true) }
            "type_text" -> {
                val t = a["text"].orEmpty()
                if (t.isBlank()) return ExecResult(false, "empty text")
                if (SecretFilter.containsSecret(t)) return ExecResult(false, "Text contains a secret; not typed")
                when (svc.typeText(t, a["field"], a["append"] == "true", a["bounds"]).also { svc.awaitSettle(minMs = 60, quietMs = 120, maxMs = 600) }) {
                    HuzroAccessibilityService.TypeResult.OK -> ExecResult(true)
                    HuzroAccessibilityService.TypeResult.NO_FIELD -> ExecResult(false, "input field not found")
                    HuzroAccessibilityService.TypeResult.PASSWORD_FIELD -> ExecResult(false, "password fields are never auto-filled")
                    HuzroAccessibilityService.TypeResult.FAILED -> ExecResult(true, "set text attempted")
                }
            }
            "scroll" -> ExecResult(svc.scroll(a["dir"].orEmpty())).also { svc.awaitSettle() }
            "swipe" -> {
                val x1 = f("x1"); val y1 = f("y1"); val x2 = f("x2"); val y2 = f("y2")
                ExecResult(if (x1 != null && y1 != null && x2 != null && y2 != null) svc.swipe(x1, y1, x2, y2) else svc.swipe(a["dir"].orEmpty())).also { svc.awaitSettle() }
            }
            "back" -> ExecResult(svc.back()).also { svc.awaitSettle() }
            "home" -> ExecResult(svc.home()).also { svc.awaitSettle() }
            "recents" -> ExecResult(svc.recents())
            "notifications" -> ExecResult(svc.notifications())
            else -> ExecResult(false, "unknown op")
        }
    }
}

/** Fallback when accessibility is off: basic actions via Shizuku (ADB rights). */
private suspend fun shizukuFallback(step: Step): ExecResult {
    if (!ShizukuBridge.granted()) return ExecResult(false, "Accessibility not enabled (and Shizuku not ready)")
    val a = step.args
    fun i(k: String) = a[k]?.toFloatOrNull()?.toInt()
    val ok = when (a["op"]) {
        "tap" -> { val x = i("x"); val y = i("y"); x != null && y != null && ShizukuBridge.tap(x, y) }
        "long_press" -> { val x = i("x"); val y = i("y"); x != null && y != null && ShizukuBridge.longPress(x, y) }
        "back" -> ShizukuBridge.key(4)
        "home" -> ShizukuBridge.key(3)
        "recents" -> ShizukuBridge.key(187)
        "enter" -> ShizukuBridge.key(66)
        "type_text" -> ShizukuBridge.text(a["text"].orEmpty())
        "wait" -> { delay((a["seconds"]?.toLongOrNull() ?: 2L).coerceIn(1, 30) * 1000); true }
        "read_screen" -> true
        else -> return ExecResult(false, "op '${a["op"]}' needs accessibility")
    }
    delay(600)
    return ExecResult(ok, "via Shizuku")
}

/** Chooses the executor according to the method selected by the router. */
class AppExecutor(ctx: Context) : Executor {
    private val native = NativeExecutor(ctx); private val ui = UiExecutor(ctx)
    override suspend fun execute(step: Step, method: Method): ExecResult {
        val app = HuzroApp.instance
        val limited = step.action == ActionKind.SEND || step.action == ActionKind.PUBLISH
        if (limited) {
            // Anti-ban: human-like pauses and limits per minute/hour per app.
            val w = RateLimiter.waitMs(app, step.environment)
            if (w > 90_000) return ExecResult(false, "Send limit for ${step.environment} reached (anti-ban). Try again in ${w / 60_000 + 1} min, or raise the limit in Settings → Limits.")
            if (w > 0) { AppLog.i("Anti-ban: waiting ${w / 1000} s before sending in ${step.environment}"); delay(w) }
        }
        val r = if (method == Method.NATIVE || method == Method.API) native.execute(step, method) else ui.execute(step, method)
        if (limited && r.attempted) RateLimiter.mark(step.environment)
        return r
    }
}

class ScreenObserver : Observer {
    override suspend fun observe(step: Step): Observation {
        if (step.args["op"] == "tool") return Observation("tool:" + DeviceTools.state(step.id))
        if (step.args["op"] == "send_sms") {
            val id = SmsTracker.ids[step.id] ?: return Observation("sms:BELUM_DIKIRIM")
            val ledger = HuzroApp.instance.ledger
            repeat(30) { // wait for carrier status for up to ~15 s
                val st = ledger.stateOf(id)
                if (st == StepState.VERIFIED || st == StepState.FAILED) return Observation("sms:$st")
                delay(500)
            }
            return Observation("sms:MENUNGGU")
        }
        return Observation(HuzroAccessibilityService.instance?.visibleText().orEmpty())
    }
}

/** Verification: SMS via carrier status; screen actions via the expected text becoming visible. */
class AppVerifier : Verifier {
    private val screen = ContainsVerifier()
    override fun verify(step: Step, observation: Observation): Verdict {
        if (step.args["op"] == "tool") return when (observation.snapshot) {
            "tool:OK" -> Verdict(true, "tool ${step.args["tool"]} succeeded")
            "tool:UNKNOWN" -> Verdict(false, "tool ${step.args["tool"]} result uncertain", conclusive = false) // not retried automatically
            else -> Verdict(false, "tool ${step.args["tool"]} failed")
        }
        if (step.args["op"] == "send_sms") return when (observation.snapshot) {
            "sms:VERIFIED" -> Verdict(true, "SMS accepted by the carrier network")
            "sms:FAILED" -> Verdict(false, "Carrier reported the SMS failed")
            else -> Verdict(false, "SMS delivery status not known yet", conclusive = false) // not resent automatically
        }
        return when (step.args["op"]) {
            "back", "home", "recents", "notifications", "scroll", "swipe", "tap", "long_press", "enter", "wait" ->
                when {
                    step.expected.isNotBlank() -> screen.verify(step, observation).let { v ->
                        // Actions with real effects: "not visible" is not proof of failure (it may already have happened) -> inconclusive, not retried.
                        if (!v.matched && step.consequential) v.copy(conclusive = false) else v
                    }
                    step.consequential -> Verdict(false, "No 'expected' criteria for an action with real effects", conclusive = false)
                    else -> Verdict(true, "action performed; no screen criteria")
                }
            else -> screen.verify(step, observation)
        }
    }
}
