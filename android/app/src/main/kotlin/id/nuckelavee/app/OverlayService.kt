package id.nuckelavee.app

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Overlay maskot Huzro: karakter kecil yang melayang di atas aplikasi lain.
 * Gerak & ekspresinya mengikuti status agen (santai, mikir, kerja, nunggu izin, beres, gagal) + lencana REC saat merekam.
 * Ketuk maskot → panel kaca (status, persetujuan, Pause/Ambil alih/Stop, Rekam). Seret untuk memindah, lepas → menempel ke tepi.
 */
class OverlayService : Service() {

    companion object {
        @Volatile private var inst: OverlayService? = null
        val running get() = inst != null

        fun start(ctx: Context) {
            if (Settings.canDrawOverlays(ctx)) ctx.startForegroundService(Intent(ctx, OverlayService::class.java))
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, OverlayService::class.java)) }

        /** Buat overlay tembus sentuhan sebentar (supaya tidak menghalangi ketukan agen). */
        suspend fun setPassThrough(on: Boolean) {
            val s = inst ?: return
            withContext(Dispatchers.Main) { s.applyTouchable(!on) }
        }

        /** Sembunyikan maskot selama blok berjalan (mis. saat mengambil tangkapan layar). */
        suspend fun <T> hiddenWhile(block: suspend () -> T): T {
            val s = inst ?: return block()
            withContext(Dispatchers.Main) { s.setHidden(true) }
            delay(160)
            try { return block() } finally { withContext(NonCancellable + Dispatchers.Main) { s.setHidden(false) } }
        }
    }

    private enum class Mood { IDLE, THINK, WORK, WAIT, DONE, FAIL }

    private lateinit var wm: WindowManager
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var root: LinearLayout
    private lateinit var row: LinearLayout
    private lateinit var mascot: ImageView
    private lateinit var halo: View
    private lateinit var badge: TextView
    private lateinit var speech: TextView
    private lateinit var panel: LinearLayout
    private lateinit var pTitle: TextView
    private lateinit var pDetail: TextView
    private lateinit var approvalBox: LinearLayout
    private lateinit var approvalText: TextView
    private lateinit var pauseBtn: TextView
    private lateinit var recBtn: TextView
    private lateinit var orb: OrbView
    private lateinit var avatar: FrameLayout
    private var idleAnim: Animator? = null
    private lateinit var cmdInput: EditText
    private lateinit var cmdBox: LinearLayout
    private lateinit var askBox: LinearLayout
    private lateinit var askText: TextView
    private lateinit var askInput: EditText
    private var orbStyle = true
    private var voice: VoiceInput? = null
    private var wake: WakeListener? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var moodAnim: Animator? = null
    private var haloAnim: Animator? = null
    private var mood: Mood? = null
    private var speechJob: Job? = null
    private var onRight = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Int) = v * resources.displayMetrics.density

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        runCatching { startForeground(11, Notify.service(this, "Huzro floating active"), type) }
            .onFailure { startForeground(11, Notify.service(this, "Huzro floating active"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        buildViews()
        lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val pr = NuckelaveeApp.instance.prefs()
            x = pr.getInt("ovl_x", dp(6)); y = pr.getInt("ovl_y", dp(160))
        }
        root.alpha = NuckelaveeApp.instance.prefs().getInt("overlay_alpha", 100).coerceIn(30, 100) / 100f
        wm.addView(root, lp)
        inst = this
        startEntrance()
        observe()
        voice = VoiceInput(this)
        if (NuckelaveeApp.instance.prefs().getBoolean("wake_word", false)) {
            wake = WakeListener(this, onCommand = { c -> runCommand(c) }, onHeard = { togglePanel(true); startMic(cmdInput) }).also { it.start() }
        }
        root.post { onRight = lp.x + dp(36) > resources.displayMetrics.widthPixels / 2; row.layoutDirection = if (onRight) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR }
        say(tr("homeReady"), 3000)
    }

    /** Muncul dengan pop lembut, lalu mengambang pelan terus-menerus supaya tidak terasa statis. */
    private fun startEntrance() {
        avatar.scaleX = 0.4f; avatar.scaleY = 0.4f; avatar.alpha = 0f
        AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(avatar, "scaleX", 0.4f, 1f),
                ObjectAnimator.ofFloat(avatar, "scaleY", 0.4f, 1f),
                ObjectAnimator.ofFloat(avatar, "alpha", 0f, 1f),
            )
            duration = 420; interpolator = OvershootInterpolator(2.2f)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { startIdleFloat() }
            }); start()
        }
    }

    private fun startIdleFloat() {
        if (idleAnim != null) return
        idleAnim = AnimatorSet().apply {
            playTogether(
                loop(avatar, "translationY", 3200, 0f, -dpf(5), 0f),
                loop(avatar, "rotation", 7000, -2.5f, 2.5f, -2.5f),
            ); start()
        }
    }

    override fun onDestroy() {
        inst = null
        scope.cancel(); moodAnim?.cancel(); haloAnim?.cancel(); idleAnim?.cancel(); wake?.stop(); voice?.stop()
        runCatching { wm.removeView(root) }
        super.onDestroy()
    }

    // ------------------------------------------------------------ tampilan
    private fun glass(radius: Float, oval: Boolean = false, strong: Boolean = false): Drawable {
        val base = GradientDrawable().apply {
            if (oval) shape = GradientDrawable.OVAL else cornerRadius = radius
            setColor(Color.argb(if (strong) 235 else 215, 12, 12, 16))
        }
        val sheen = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.argb(70, 255, 255, 255), Color.argb(14, 255, 255, 255))).apply {
            if (oval) shape = GradientDrawable.OVAL else cornerRadius = radius
            setStroke(dp(1), Color.argb(110, 255, 255, 255))
        }
        return LayerDrawable(arrayOf(base, sheen))
    }

    private fun pill(label: String, primary: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; setTypeface(typeface, Typeface.BOLD)
        setTextColor(if (primary) Color.rgb(8, 8, 10) else Color.WHITE)
        background = if (primary) GradientDrawable().apply { cornerRadius = dpf(50); setColor(Color.rgb(245, 245, 247)) } else glass(dpf(50))
        setPadding(dp(12), dp(7), dp(12), dp(7)); gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun buildViews() {
        val app = NuckelaveeApp.instance
        mascot = ImageView(this).apply { setImageResource(R.drawable.logo); scaleType = ImageView.ScaleType.FIT_CENTER }
        halo = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), Color.WHITE); setColor(Color.TRANSPARENT) }
            alpha = 0f
        }
        val bubble = View(this).apply { background = glass(0f, oval = true) }
        badge = TextView(this).apply {
            text = "● REC"; textSize = 8f; setTextColor(Color.rgb(8, 8, 10)); setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = dpf(50); setColor(Color.WHITE) }
            setPadding(dp(5), dp(1), dp(5), dp(1)); visibility = View.GONE
        }
        orbStyle = app.prefs().getString("overlay_style", "orb") != "mascot"
        val size = app.prefs().getInt("overlay_size", 64).coerceIn(44, 110)
        orb = OrbView(this)
        avatar = FrameLayout(this).apply {
            addView(halo, FrameLayout.LayoutParams(dp(size + 6), dp(size + 6), Gravity.CENTER))
            if (orbStyle) addView(orb, FrameLayout.LayoutParams(dp(size + 8), dp(size + 8), Gravity.CENTER))
            else {
                addView(bubble, FrameLayout.LayoutParams(dp(size - 4), dp(size - 4), Gravity.CENTER))
                addView(mascot, FrameLayout.LayoutParams(dp(size * 3 / 4), dp(size * 3 / 4), Gravity.CENTER))
            }
            addView(badge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        }
        speech = TextView(this).apply {
            textSize = 12f; setTextColor(Color.WHITE); maxWidth = dp(220); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            background = glass(dpf(16)); setPadding(dp(12), dp(8), dp(12), dp(8)); visibility = View.GONE
        }
        row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(avatar, LinearLayout.LayoutParams(dp(size + 8), dp(size + 8)))
            addView(speech, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4) })
        }

        pTitle = TextView(this).apply { textSize = 13f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) }
        pDetail = TextView(this).apply { textSize = 12f; setTextColor(Color.rgb(170, 170, 178)); maxLines = 4; ellipsize = TextUtils.TruncateAt.END }
        approvalText = TextView(this).apply { textSize = 12f; setTextColor(Color.WHITE) }
        approvalBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(0, dp(8), 0, 0)
            addView(approvalText)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0)
                addView(pill("Reject") { ApprovalCenter.resolve(false) })
                addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
                addView(pill("Approve", primary = true) { ApprovalCenter.resolve(true) })
            })
        }
        fun field(hint: String) = EditText(this).apply {
            this.hint = hint; textSize = 13f; setTextColor(Color.WHITE); setHintTextColor(Color.rgb(120, 120, 128))
            background = glass(dpf(14)); setPadding(dp(12), dp(8), dp(12), dp(8)); maxLines = 3
            imeOptions = EditorInfo.IME_ACTION_SEND; setSingleLine(false)
        }
        cmdInput = field(tr("homeAsk"))
        cmdInput.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { sendCmd(); true } else false }
        cmdBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0)
            addView(cmdInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(context), LinearLayout.LayoutParams(dp(6), 1))
            addView(pill("Voice") { startMic(cmdInput) })
            addView(View(context), LinearLayout.LayoutParams(dp(6), 1))
            addView(pill("➤", primary = true) { sendCmd() })
        }
        askText = TextView(this).apply { textSize = 12f; setTextColor(Color.WHITE) }
        askInput = field("Answer…")
        askBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(0, dp(8), 0, 0)
            addView(askText)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0)
                addView(askInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(View(context), LinearLayout.LayoutParams(dp(6), 1))
                addView(pill("Voice") { startMic(askInput) })
                addView(View(context), LinearLayout.LayoutParams(dp(6), 1))
                addView(pill("Send", primary = true) { sendAnswer() })
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0)
                addView(pill("Yes") { askInput.setText("Yes"); sendAnswer() })
                addView(View(context), LinearLayout.LayoutParams(dp(6), 1))
                addView(pill("No") { askInput.setText("No"); sendAnswer() })
            })
        }
        pauseBtn = pill("Pause") { if (app.control.paused) app.control.resume() else app.control.pause(); refreshButtons() }
        recBtn = pill("● Rec") { TwinRecorder.setRecording(app, !TwinRecorder.recording.value) }
        fun line(vararg v: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0)
            v.forEachIndexed { i, x -> if (i > 0) addView(View(context), LinearLayout.LayoutParams(dp(6), 1)); addView(x) }
        }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = glass(dpf(22), strong = true); setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(pTitle); addView(pDetail); addView(approvalBox); addView(askBox); addView(cmdBox)
            addView(line(pauseBtn, pill("Take over") { app.control.pause(); app.control.requestTakeover(); say("ok, your turn", 2500) }, pill("Stop") { TaskQueue.stop() }))
            addView(line(recBtn, pill("Open app") {
                startActivity(Intent(this@OverlayService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); togglePanel(false)
            }, pill("Hide") { stopSelf() }))
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row)
            addView(panel, LinearLayout.LayoutParams(dp(300), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        setupDrag(avatar)
    }

    // ------------------------------------------------------------ interaksi
    private fun setupDrag(target: View) {
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        target.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx; val dy = e.rawY - ty
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) { lp.x = sx + dx.toInt(); lp.y = (sy + dy.toInt()).coerceAtLeast(0); runCatching { wm.updateViewLayout(root, lp) } }
                }
                MotionEvent.ACTION_UP -> if (moved) snap() else togglePanel(panel.visibility != View.VISIBLE)
            }
            true
        }
    }

    private fun snap() {
        val w = resources.displayMetrics.widthPixels
        val center = lp.x + dp(36)
        onRight = center > w / 2
        row.layoutDirection = if (onRight) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        root.post {
            val target = if (onRight) w - root.width - dp(6) else dp(6)
            ValueAnimator.ofInt(lp.x, target).apply {
                duration = 260; interpolator = OvershootInterpolator(1.2f)
                addUpdateListener { lp.x = it.animatedValue as Int; runCatching { wm.updateViewLayout(root, lp) } }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { NuckelaveeApp.instance.prefs().edit().putInt("ovl_x", lp.x).putInt("ovl_y", lp.y).apply() }
                })
            }.start()
        }
    }

    private fun togglePanel(show: Boolean) {
        panel.visibility = if (show) View.VISIBLE else View.GONE
        // Panel terbuka → jendela boleh fokus (supaya bisa mengetik); tertutup → tidak mencuri fokus/keyboard aplikasi lain.
        lp.flags = if (show) lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!show) { hideKeyboard(); voice?.stop() }
        runCatching { wm.updateViewLayout(root, lp) }
        refreshButtons()
        if (onRight) root.post {
            lp.x = resources.displayMetrics.widthPixels - root.width - dp(6); runCatching { wm.updateViewLayout(root, lp) }
        }
    }

    private fun refreshButtons() {
        val app = NuckelaveeApp.instance
        pauseBtn.text = if (app.control.paused) "Resume" else "Pause"
        recBtn.text = if (TwinRecorder.recording.value) "■ Stop rec" else "● Rec"
    }

    private fun hideKeyboard() {
        runCatching { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0) }
    }

    private fun sendCmd() {
        val t = cmdInput.text.toString().trim(); if (t.isEmpty()) return
        cmdInput.setText(""); hideKeyboard(); runCommand(t)
    }

    private fun runCommand(t: String) {
        TaskQueue.teach(t)?.let { say(it.take(60), 3500); togglePanel(false); return }
        val task = TaskQueue.submit(t, "overlay")
        say("ok: " + t.take(40), 2500)
        togglePanel(false)
        AppLog.i("Overlay command #${task.id}: $t")
    }

    private fun sendAnswer() {
        val t = askInput.text.toString().trim(); if (t.isEmpty()) return
        askInput.setText(""); hideKeyboard()
        if (UserAsk.answer(t)) { Notify.cancelQuestion(this); say("thanks, continuing", 2000) }
    }

    private fun startMic(target: EditText) {
        val v = voice ?: return
        if (!v.available()) { say("allow the microphone in the app first", 3000); return }
        target.hint = "listening…"
        v.listenOnce(onPartial = { target.setText(it); target.setSelection(target.text.length) }, onFinal = { text, err ->
            target.hint = if (target === cmdInput) tr("homeAsk") else "Answer…"
            when {
                text != null -> { target.setText(text); if (target === cmdInput) sendCmd() else sendAnswer() }
                err != null -> say(err, 3000)
            }
        })
    }

    fun applyTouchable(touchable: Boolean) {
        if (!::lp.isInitialized) return
        lp.flags = if (touchable) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(root, lp) }
    }

    fun setHidden(hidden: Boolean) {
        if (!::root.isInitialized) return
        root.alpha = if (hidden) 0f else 1f
        applyTouchable(!hidden)
    }

    // ------------------------------------------------------------ status & animasi
    private fun observe() {
        val app = NuckelaveeApp.instance
        scope.launch {
            combine(VoiceBus.listening, VoiceBus.speaking, VoiceBus.level) { l, sp, lv -> Triple(l, sp, lv) }.collect { (l, sp, lv) ->
                orb.level = lv
                orb.state = coreStateOf(app.agentState.value.phase, ApprovalCenter.pending.value != null, UserAsk.pending.value != null, l, sp)
            }
        }
        scope.launch {
            combine(app.agentState, ApprovalCenter.pending, UserAsk.pending, TwinRecorder.recording) { s, ap, q, rec -> Quad(s, ap, q, rec) }
                .collectLatest { (s, ap, q, rec) ->
                    orb.state = coreStateOf(s.phase, ap != null, q != null, VoiceBus.listening.value, VoiceBus.speaking.value)
                    askBox.visibility = if (q != null && ap == null) View.VISIBLE else View.GONE
                    cmdBox.visibility = if (q == null && ap == null) View.VISIBLE else View.GONE
                    if (q != null && ap == null) { askText.text = "" + q.text; togglePanel(true) }
                    badge.visibility = if (rec) View.VISIBLE else View.GONE
                    setHalo(rec)
                    refreshButtons()
                    pTitle.text = "NUCKELAVEE • " + when {
                        ap != null -> "NEEDS APPROVAL"; q != null -> "ASKING"; else -> s.phase
                    }
                    pDetail.text = when {
                        ap != null -> ap.reason
                        q != null -> q.text
                        TaskQueue.current.value != null -> "#${TaskQueue.current.value?.id} ${TaskQueue.current.value?.goal.orEmpty()}\n${s.detail}"
                        else -> s.detail.ifBlank { "Idle. Tap me if you need something." }
                    }
                    approvalBox.visibility = if (ap != null) View.VISIBLE else View.GONE
                    if (q != null && ap == null) speechNow("I want to ask something")
                    if (ap != null) {
                        togglePanel(true)
                        approvalText.text = ap.detail.what + "\nConsequence: " + ap.detail.consequences + "\n" + ap.timeoutLine()
                    }
                    val m = when {
                        ap != null || q != null -> Mood.WAIT
                        s.phase == "THINKING" -> Mood.THINK
                        s.phase == "WORKING" -> Mood.WORK
                        s.phase == "COMPLETED" -> Mood.DONE
                        s.phase == "ERROR" -> Mood.FAIL
                        else -> Mood.IDLE
                    }
                    setMood(m, s.detail)
                    if (ap != null) {
                        while (isActive) {
                            val left = ((ap.createdAt + ApprovalCenter.TIMEOUT_MS - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                            speechNow("need your approval, ${left}s left")
                            delay(1000)
                        }
                    }
                }
        }
    }

    private data class Quad(val s: AgentState, val ap: ApprovalCenter.Pending?, val q: UserAsk.Question?, val rec: Boolean)

    private fun setMood(m: Mood, detail: String) {
        if (m == mood && m != Mood.WORK) return
        if (orbStyle) { // orb punya animasi sendiri; cukup kelola gelembung teks
            val prev = mood; mood = m
            when (m) {
                Mood.WORK -> speechNow("working: " + detail.substringAfter(": ").take(60))
                Mood.THINK -> if (prev != Mood.THINK) thinking()
                Mood.DONE -> { say("done", 4000); scope.launch { delay(4200); if (mood == Mood.DONE) mood = null } }
                Mood.FAIL -> { say("failed… check the log", 4500); scope.launch { delay(4800); if (mood == Mood.FAIL) mood = null } }
                Mood.IDLE -> if (prev != null && prev != Mood.DONE && prev != Mood.FAIL) { speechJob?.cancel(); speech.visibility = View.GONE }
                Mood.WAIT -> Unit
            }
            return
        }
        val changed = m != mood
        val previous = mood
        mood = m
        if (m == Mood.IDLE && previous != null && previous != Mood.DONE && previous != Mood.FAIL) { speechJob?.cancel(); speech.visibility = View.GONE }
        if (changed) { moodAnim?.cancel(); mascot.rotation = 0f; mascot.translationX = 0f; mascot.translationY = 0f; mascot.scaleX = 1f; mascot.scaleY = 1f; mascot.alpha = 1f }
        when (m) {
            Mood.IDLE -> { if (changed) moodAnim = together(loop(mascot, "translationY", 2600, 0f, -dpf(5), 0f), loop(mascot, "rotation", 3400, -3f, 3f, -3f)) }
            Mood.THINK -> { if (changed) { moodAnim = together(loop(mascot, "rotation", 1400, 0f, 10f, 0f), loop(mascot, "translationY", 1400, 0f, -dpf(3), 0f)); thinking() } }
            Mood.WORK -> {
                if (changed) moodAnim = together(loop(mascot, "rotation", 280, -9f, 9f, -9f), loop(mascot, "translationY", 280, 0f, -dpf(6), 0f))
                speechNow("working: " + detail.substringAfter(": ").take(60), hideAfter = 0)
            }
            Mood.WAIT -> { if (changed) moodAnim = together(loop(mascot, "scaleX", 520, 1f, 1.12f, 1f), loop(mascot, "scaleY", 520, 1f, 1.12f, 1f)) }
            Mood.DONE -> {
                moodAnim = AnimatorSet().apply {
                    playTogether(ObjectAnimator.ofFloat(mascot, "translationY", 0f, -dpf(26), 0f).setDuration(650),
                        ObjectAnimator.ofFloat(mascot, "rotation", 0f, 360f).setDuration(650))
                    interpolator = AccelerateDecelerateInterpolator(); start()
                }
                say("done", 4000)
                scope.launch { delay(4200); if (mood == Mood.DONE) { mood = null; setMood(Mood.IDLE, "") } }
            }
            Mood.FAIL -> {
                moodAnim = ObjectAnimator.ofFloat(mascot, "translationX", 0f, -dpf(8), dpf(8), -dpf(6), dpf(6), -dpf(3), 0f).setDuration(600).apply { start() }
                mascot.alpha = 0.7f
                say("oops, failed… check the log", 4500)
                scope.launch { delay(4800); if (mood == Mood.FAIL) { mood = null; setMood(Mood.IDLE, "") } }
            }
        }
    }

    private fun loop(v: View, prop: String, ms: Long, vararg values: Float) = ObjectAnimator.ofFloat(v, prop, *values).apply {
        duration = ms; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
    }

    private fun together(vararg a: Animator) = AnimatorSet().apply { playTogether(*a); start() }

    private fun setHalo(on: Boolean) {
        if (on && haloAnim == null) {
            haloAnim = AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(halo, "scaleX", 0.85f, 1.25f).apply { repeatCount = ValueAnimator.INFINITE },
                    ObjectAnimator.ofFloat(halo, "scaleY", 0.85f, 1.25f).apply { repeatCount = ValueAnimator.INFINITE },
                    ObjectAnimator.ofFloat(halo, "alpha", 0.8f, 0f).apply { repeatCount = ValueAnimator.INFINITE },
                )
                duration = 1600; interpolator = LinearInterpolator(); start()
            }
        } else if (!on) { haloAnim?.cancel(); haloAnim = null; halo.alpha = 0f }
    }

    private fun thinking() {
        speechJob?.cancel()
        speechJob = scope.launch {
            var n = 0
            while (isActive && mood == Mood.THINK) { speechNow("thinking" + ".".repeat(n % 4), hideAfter = 0); n++; delay(450) }
        }
    }

    private fun speechNow(text: String, hideAfter: Long = 0) {
        speech.text = text; speech.visibility = View.VISIBLE
        if (hideAfter > 0) scope.launch { delay(hideAfter); if (speech.text == text) speech.visibility = View.GONE }
    }

    private fun say(text: String, ms: Long) { speechJob?.cancel(); speechNow(text, ms) }
}
