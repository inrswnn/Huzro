package id.nuckelavee.app

import android.app.Notification
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import id.nuckelavee.core.ActivityEvent
import id.nuckelavee.core.EventKind
import id.nuckelavee.core.EventSource
import id.nuckelavee.core.PrivacyGuard
import id.nuckelavee.core.ScreenContext
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Perekam digital twin. Mencatat: aplikasi yang dibuka, tombol yang ditekan, teks yang diketik, notifikasi masuk,
 * dan tangkapan layar berkala (+ teks OCR). Aksi yang dilakukan agen ditandai AGENT, aksi pemilik ditandai USER.
 * Tidak pernah merekam: kolom sandi, teks berisi rahasia/OTP, aplikasi bank, keyboard, dan aplikasi yang dikecualikan.
 */
object TwinRecorder {
    val recording = MutableStateFlow(false)
    /** Waktu aktivitas pemilik terakhir (dipakai autopilot untuk menunggu HP menganggur). */
    @Volatile var lastUserActivityAt = 0L
        private set

    private data class Opts(
        val apps: Boolean = true, val taps: Boolean = true, val text: Boolean = true,
        val notif: Boolean = true, val shots: Boolean = true, val shotMinutes: Int = 5, val excluded: Set<String> = emptySet(),
    )

    @Volatile private var opts = Opts()
    @Volatile private var imePackages: Set<String> = emptySet()
    private var lastPkg = ""
    private var lastScrollAt = 0L
    @Volatile var lastShotAt = 0L
    private val main = Handler(Looper.getMainLooper())
    private val typing = HashMap<String, Typing>()

    private class Typing(val pkg: String, var text: String, var label: String, var ctx: String?, val task: Runnable)

    fun reload(app: NuckelaveeApp) {
        val p = app.prefs()
        recording.value = p.getBoolean("twin_rec", false)
        opts = Opts(
            apps = p.getBoolean("twin_rec_apps", true), taps = p.getBoolean("twin_rec_taps", true),
            text = p.getBoolean("twin_rec_text", true), notif = p.getBoolean("twin_rec_notif", true),
            shots = p.getBoolean("twin_rec_shots", true),
            shotMinutes = p.getString("twin_shot_min", "5")?.toIntOrNull()?.coerceIn(1, 120) ?: 5,
            excluded = p.getString("twin_excluded", "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
        )
        imePackages = runCatching {
            app.getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
    }

    fun setRecording(app: NuckelaveeApp, on: Boolean) {
        app.prefs().edit().putBoolean("twin_rec", on).apply()
        reload(app)
        AppLog.i(if (on) "● Activity recording TURNED ON" else "Activity recording turned off")
        log(EventKind.NOTE, EventSource.SYSTEM, app.packageName, if (on) "Recording started" else "Recording stopped", force = true)
    }

    private fun source() = if (TaskQueue.agentRunning) EventSource.AGENT else EventSource.USER

    fun excluded(pkg: String, label: String = ""): Boolean {
        val app = NuckelaveeApp.instance
        return pkg.isBlank() || pkg == app.packageName || pkg in imePackages || pkg in opts.excluded ||
            pkg in app.blockedPackages() || PrivacyGuard.isBankApp(pkg, label)
    }

    /** Catat satu kejadian (dipakai juga oleh agen, persetujuan, dan tugas). */
    fun log(
        kind: EventKind, source: EventSource, pkg: String, label: String = "", text: String = "",
        meta: Map<String, String> = emptyMap(), force: Boolean = false,
    ) {
        if (!recording.value && !force) return
        val app = NuckelaveeApp.instance
        val cleanText = PrivacyGuard.scrub(text) ?: "[filtered: contains a secret]"
        val cleanLabel = PrivacyGuard.scrub(label) ?: "[filtered]"
        app.twin.append(ActivityEvent(
            UUID.randomUUID().toString().take(10), System.currentTimeMillis(), source, kind, pkg,
            cleanLabel.take(200), cleanText.take(4000), meta.filterValues { it.isNotBlank() },
        ))
    }

    // ------------------------------------------------------------ kejadian aksesibilitas
    fun onEvent(svc: NuckelaveeAccessibilityService, e: AccessibilityEvent) {
        val pkg = e.packageName?.toString().orEmpty()
        val src = source()
        if (src == EventSource.USER && e.eventType in USER_TYPES && pkg.isNotEmpty() && pkg !in imePackages) {
            lastUserActivityAt = System.currentTimeMillis()
        }
        if (e.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) { onNotification(e); return }
        if (!recording.value) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (!opts.apps || excluded(pkg) || pkg == lastPkg) return
                flushAll()
                lastPkg = pkg
                if (pkg == "com.android.systemui") return
                log(EventKind.APP_OPEN, src, pkg, AppResolver.label(svc, pkg), e.text.joinToString(" ").take(120))
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                if (!opts.taps || e.isPassword || excluded(pkg)) return
                flushAll()
                val label = e.text.joinToString(" ").ifBlank { e.contentDescription?.toString().orEmpty() }
                    .ifBlank { e.source?.viewIdResourceName?.substringAfter(":id/").orEmpty() }
                val kind = if (e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) EventKind.TAP else EventKind.LONG_PRESS
                log(kind, src, pkg, label.take(120), meta = mapOf("ctx" to header(svc)))
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (!opts.text || e.isPassword || excluded(pkg)) return
                val text = e.text.joinToString("")
                val key = pkg + "|" + (e.source?.viewIdResourceName ?: e.className?.toString().orEmpty())
                val t = typing[key]
                if (t == null) {
                    val r = Runnable { flush(key) }
                    typing[key] = Typing(pkg, text, e.contentDescription?.toString().orEmpty(), header(svc), r)
                    main.postDelayed(r, 2500)
                } else {
                    t.text = text; main.removeCallbacks(t.task); main.postDelayed(t.task, 2500)
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (!opts.taps || excluded(pkg)) return
                val now = System.currentTimeMillis()
                if (now - lastScrollAt < 10_000) return
                lastScrollAt = now
                log(EventKind.SCROLL, src, pkg)
            }
        }
    }

    private fun header(svc: NuckelaveeAccessibilityService): String =
        runCatching { svc.snapshotTree()?.let { ScreenContext.header(it) } }.getOrNull().orEmpty()

    private fun flush(key: String) {
        val t = typing.remove(key) ?: return
        val text = t.text.trim()
        if (text.isEmpty()) return
        log(EventKind.TYPE, if (TaskQueue.agentRunning) EventSource.AGENT else EventSource.USER, t.pkg, t.label, text, mapOf("ctx" to t.ctx.orEmpty()))
    }

    private fun flushAll() { typing.keys.toList().forEach { k -> typing[k]?.let { main.removeCallbacks(it.task) }; flush(k) } }

    private fun onNotification(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString().orEmpty()
        val n = e.parcelableData as? Notification
        val title = n?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = (n?.extras?.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n?.extras?.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty().ifBlank { e.text.joinToString(" ") }
        if (excluded(pkg, title) || (title.isBlank() && body.isBlank())) return
        val isGroupSummary = n != null && (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (recording.value && opts.notif && !isGroupSummary) {
            log(EventKind.NOTIFICATION, EventSource.SYSTEM, pkg, title, body, mapOf("ctx" to title))
        }
        val isMessage = n?.category == Notification.CATEGORY_MESSAGE || n?.extras?.containsKey(Notification.EXTRA_MESSAGES) == true
        if (!isGroupSummary && isMessage) {
            Autopilot.onMessage(NuckelaveeApp.instance, pkg, title, body)
        }
    }

    // ------------------------------------------------------------ tangkapan layar berkala
    fun shotDue(): Boolean = recording.value && opts.shots && System.currentTimeMillis() - lastShotAt >= opts.shotMinutes * 60_000L

    /** Ambil tangkapan layar + OCR, simpan terenkripsi. Dilewati pada layar sandi/aplikasi terlarang. */
    suspend fun captureScreen(app: NuckelaveeApp) {
        lastShotAt = System.currentTimeMillis()
        val svc = NuckelaveeAccessibilityService.instance ?: return
        val tree = svc.snapshotTree() ?: return
        if (tree.hasPasswordField || excluded(tree.packageName)) return
        val bmp = OverlayService.hiddenWhile { svc.captureBitmap() } ?: return
        val small = scale(bmp, 720)
        val bos = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, 60, bos)
        val shot = app.twin.saveShot(bos.toByteArray())
        val text = runCatching { OcrEngine.read(scale(bmp, 1600)).joinToString("\n") { it.text } }.getOrDefault("")
        log(EventKind.SCREEN, source(), tree.packageName, AppResolver.label(app, tree.packageName), text.take(3000),
            mapOf("shot" to shot, "ctx" to ScreenContext.header(tree).orEmpty()))
    }

    private fun scale(b: Bitmap, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / maxOf(b.width, b.height)
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
    }

    private val USER_TYPES = setOf(
        AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED,
    )
}
