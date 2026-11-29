package id.huzro.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import java.io.ByteArrayOutputStream
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import id.huzro.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** UI Intelligence: reads the screen and performs limited actions for commands that have passed the PolicyEngine. */
class HuzroAccessibilityService : AccessibilityService() {

    private var keepOnView: android.view.View? = null

    override fun onServiceConnected() {
        super.onServiceConnected(); instance = this
        TwinRecorder.reload(HuzroApp.instance)
        if (HuzroApp.instance.prefs().getBoolean("keep_screen_on", false)) setKeepScreenOn(true)
        AppLog.i("Accessibility service on")
    }
    override fun onInterrupt() = Unit
    override fun onDestroy() {
        setKeepScreenOn(false)
        if (instance === this) instance = null
        AppLog.w("Accessibility service stopped")
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.eventType != AccessibilityEvent.TYPE_TOUCH_INTERACTION_START && event.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED)
            lastEventAt = android.os.SystemClock.uptimeMillis()
        runCatching { TwinRecorder.onEvent(this, event) }
        val bus = HuzroApp.instance.bus
        val pkg = event.packageName?.toString().orEmpty()
        when (event.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> bus.post(Interruption(InterruptionType.USER_TOUCH, pkg))
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val text = event.text.joinToString(" ").lowercase()
                when {
                    "permissioncontroller" in pkg -> bus.post(Interruption(InterruptionType.PERMISSION_DIALOG, pkg))
                    listOf("keeps stopping", "has stopped", "terus berhenti", "tidak merespons", "isn't responding").any { it in text } ->
                        bus.post(Interruption(InterruptionType.APP_CRASH, pkg))
                }
            }
        }
    }

    // ---------- wait for the screen to settle (replaces fixed delays: fast when the UI is fast) ----------
    @Volatile var lastEventAt = 0L

    /** Wait until the UI has not changed for [quietMs], at least [minMs], at most [maxMs]. */
    suspend fun awaitSettle(minMs: Long = 90, quietMs: Long = 160, maxMs: Long = 1500) {
        val start = android.os.SystemClock.uptimeMillis()
        kotlinx.coroutines.delay(minMs)
        while (true) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastEventAt >= quietMs || now - start >= maxMs) return
            kotlinx.coroutines.delay(40)
        }
    }

    /** Wait until a given app is in the foreground (max [maxMs]). */
    suspend fun awaitPackage(pkg: String, maxMs: Long = 4000): Boolean {
        val start = android.os.SystemClock.uptimeMillis()
        while (android.os.SystemClock.uptimeMillis() - start < maxMs) {
            if (currentPackage() == pkg) { awaitSettle(); return true }
            kotlinx.coroutines.delay(60)
        }
        return false
    }

    /** Wait for an element with a view id to appear; returns its centre point. */
    suspend fun awaitViewId(viewId: String, maxMs: Long = 4000): Pair<Float, Float>? {
        val start = android.os.SystemClock.uptimeMillis()
        while (android.os.SystemClock.uptimeMillis() - start < maxMs) {
            rootInActiveWindow?.findAccessibilityNodeInfosByViewId(viewId)?.firstOrNull { it.isVisibleToUser }?.let { n ->
                val r = android.graphics.Rect(); n.getBoundsInScreen(r); return r.exactCenterX() to r.exactCenterY()
            }
            kotlinx.coroutines.delay(60)
        }
        return null
    }

    // ---------- reading ----------
    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    fun visibleText(): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        walk(root) { n ->
            if (!n.isPassword) { n.text?.let { out.append(it).append('\n') }; n.contentDescription?.let { out.append(it).append('\n') } }
            false
        }
        return out.toString().trim()
    }

    private fun walk(n: AccessibilityNodeInfo?, depth: Int = 0, visit: (AccessibilityNodeInfo) -> Boolean): Boolean {
        if (n == null || depth > 40) return false
        if (visit(n)) return true
        for (i in 0 until n.childCount) if (walk(n.getChild(i), depth + 1, visit)) return true
        return false
    }

    private fun collect(pred: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        walk(rootInActiveWindow) { if (pred(it)) out += it; false }
        return out
    }

    // ---------- tap / long-press by text ----------
    private fun nodeByText(text: String): AccessibilityNodeInfo? =
        rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.firstOrNull { it.isVisibleToUser }

    fun clickByText(text: String): Boolean {
        val node = nodeByText(text) ?: return false
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        return n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    suspend fun longPressByText(text: String): Boolean {
        val node = nodeByText(text) ?: return false
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isLongClickable) n = n.parent
        if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
        val r = Rect(); node.getBoundsInScreen(r)
        return longPress(r.centerX().toFloat(), r.centerY().toFloat())
    }

    // ---------- typing ----------
    enum class TypeResult { OK, NO_FIELD, PASSWORD_FIELD, FAILED }

    /** Fills an input field. Password fields are NEVER filled. field = optional hint (hint/label/id). */
    fun typeText(text: String, field: String?, append: Boolean, bounds: String? = null): TypeResult {
        val editables = collect { it.isEditable && it.isVisibleToUser }
        val byBounds = bounds?.let { b ->
            editables.firstOrNull { n -> val r = Rect(); n.getBoundsInScreen(r); "${r.left},${r.top},${r.right},${r.bottom}" == b }
        }
        val f = field?.lowercase()?.takeIf { it.isNotBlank() }
        val target = byBounds ?: (if (f != null) editables.firstOrNull { n ->
            listOfNotNull(n.hintText?.toString(), n.text?.toString(), n.contentDescription?.toString(), n.viewIdResourceName).any { f in it.lowercase() }
        } else null)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: editables.firstOrNull()
            ?: return TypeResult.NO_FIELD
        if (target.isPassword) return TypeResult.PASSWORD_FIELD
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val existing = if (append) target.text?.toString().orEmpty() else ""
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text) }
        return if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) TypeResult.OK else TypeResult.FAILED
    }

    // ---------- scroll / swipe / tap ----------
    private fun screen() = resources.displayMetrics.let { it.widthPixels.toFloat() to it.heightPixels.toFloat() }

    /** dir = direction of the CONTENT to reveal (down = further down). */
    suspend fun scroll(dir: String): Boolean {
        val node = collect { it.isScrollable && it.isVisibleToUser }.firstOrNull()
        if (node != null) {
            val act = when (dir) {
                "down" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                "up" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
                "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
                else -> return false
            }
            if (node.performAction(act)) return true
        }
        // Fallback: gesture (finger moves opposite to the content direction).
        return swipe(when (dir) { "down" -> "up"; "up" -> "down"; "left" -> "right"; "right" -> "left"; else -> return false })
    }

    /** dir = direction the FINGER MOVES. */
    suspend fun swipe(dir: String): Boolean {
        val (w, h) = screen(); val cx = w / 2; val cy = h / 2
        val (x1, y1, x2, y2) = when (dir) {
            "up" -> listOf(cx, h * 0.7f, cx, h * 0.3f)
            "down" -> listOf(cx, h * 0.3f, cx, h * 0.7f)
            "left" -> listOf(w * 0.8f, cy, w * 0.2f, cy)
            "right" -> listOf(w * 0.2f, cy, w * 0.8f, cy)
            else -> return false
        }
        return swipe(x1, y1, x2, y2)
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float): Boolean =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 350)

    suspend fun tap(x: Float, y: Float): Boolean = inScreen(x, y) && gesture(Path().apply { moveTo(x, y) }, 60)
    suspend fun longPress(x: Float, y: Float): Boolean = inScreen(x, y) && gesture(Path().apply { moveTo(x, y) }, 900)

    private fun inScreen(x: Float, y: Float): Boolean { val (w, h) = screen(); return x in 0f..w && y in 0f..h }

    private suspend fun gesture(path: Path, durationMs: Long): Boolean {
        // The mascot overlay is made touch-transparent briefly so it does not block the agent's taps.
        OverlayService.setPassThrough(true)
        try { return gestureRaw(path, durationMs) } finally { OverlayService.setPassThrough(false) }
    }

    private suspend fun gestureRaw(path: Path, durationMs: Long): Boolean {
        val d = CompletableDeferred<Boolean>()
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { d.complete(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { d.complete(false) }
        }, null)
        if (!ok) return false
        return withTimeoutOrNull(durationMs + 3000) { d.await() } ?: false
    }

    /** Fallback when the gesture fails: click the smallest clickable node containing the point. */
    fun clickAtPoint(x: Int, y: Int): Boolean {
        val r = Rect()
        val node = collect { n -> n.isClickable && n.isVisibleToUser && run { n.getBoundsInScreen(r); r.contains(x, y) } }
            .minByOrNull { n -> val b = Rect(); n.getBoundsInScreen(b); b.width().toLong() * b.height() } ?: return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** IME action button (Enter/Send) on the focused input field (API 30+). */
    fun enter(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val f = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: return false
        return f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    // ---------- reading the screen ----------
    /** Full-screen bitmap (ARGB_8888) via takeScreenshot (Android 11+). Null on failure. */
    suspend fun captureBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        val d = CompletableDeferred<Bitmap?>()
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                try {
                    val hb = result.hardwareBuffer
                    val soft = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    hb.close()
                    d.complete(soft)
                } catch (e: Exception) { d.complete(null) }
            }
            override fun onFailure(errorCode: Int) { d.complete(null) }
        })
        return withTimeoutOrNull(5000) { d.await() }
    }

    /** Structure of screen elements (TREE level). Password field contents are never read. */
    fun snapshotTree(): ScreenSnapshot? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val (w, h) = screen()
        val els = mutableListOf<ScreenElement>()
        val r = Rect()
        walk(root) { n ->
            if (els.size >= 120) return@walk true
            n.getBoundsInScreen(r)
            val label = if (n.isPassword) "" else (n.text ?: n.contentDescription ?: n.hintText)?.toString().orEmpty()
            val useful = label.isNotBlank() || n.isClickable || n.isEditable || n.isScrollable || n.isPassword
            if (useful && n.isVisibleToUser && r.width() > 0 && r.height() > 0) {
                els += ScreenElement(els.size + 1, label.trim(), n.className?.toString().orEmpty(), n.viewIdResourceName?.substringAfterLast('/').orEmpty(),
                    n.isClickable, n.isEditable, n.isScrollable, n.isPassword, r.left, r.top, r.right, r.bottom)
            }
            false
        }
        return ScreenSnapshot(pkg, w.toInt(), h.toInt(), els)
    }

    // ---------- keep the screen on and awake ----------
    /** 1px overlay with FLAG_KEEP_SCREEN_ON (no extra permission, via the accessibility window). */
    fun setKeepScreenOn(on: Boolean) {
        android.os.Handler(mainLooper).post {
            val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
            if (on && keepOnView == null) {
                val v = android.view.View(this)
                val lp = android.view.WindowManager.LayoutParams(
                    1, 1, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    android.graphics.PixelFormat.TRANSLUCENT,
                ).apply { gravity = android.view.Gravity.TOP or android.view.Gravity.START }
                runCatching { wm.addView(v, lp); keepOnView = v }
            } else if (!on && keepOnView != null) {
                runCatching { wm.removeView(keepOnView) }; keepOnView = null
            }
        }
    }

    /** Turn the screen on and dismiss the swipe lock. Returns an error message, or null when ready. */
    @Suppress("DEPRECATION")
    suspend fun wakeAndUnlock(): String? {
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (!pm.isInteractive) {
            pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "nuck:wake").acquire(5_000)
            kotlinx.coroutines.delay(800)
        }
        val km = getSystemService(KEYGUARD_SERVICE) as android.app.KeyguardManager
        if (km.isKeyguardLocked) {
            if (km.isDeviceSecure) return "Screen is locked with a PIN/pattern — the agent can't unlock it. Set the screen lock to 'Swipe' or 'None'."
            val (w, h) = screen()
            gestureRaw(Path().apply { moveTo(w / 2, h * 0.85f); lineTo(w / 2, h * 0.25f) }, 300)
            kotlinx.coroutines.delay(700)
        }
        return null
    }

    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun recents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun notifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)

    companion object {
        @Volatile var instance: HuzroAccessibilityService? = null
        fun isEnabled() = instance != null
    }
}
