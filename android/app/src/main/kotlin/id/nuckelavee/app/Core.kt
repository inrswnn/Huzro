package id.nuckelavee.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.provider.Settings
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Status operasional Huzro — sama untuk Intelligence Core di app dan orb mengambang di overlay. */
enum class CoreState { IDLE, LISTENING, THINKING, EXECUTING, SPEAKING, WAITING, DONE, ERROR }

/** Satu sumber status suara (mendengar / berbicara + level mikrofon) untuk app & overlay. */
object VoiceBus {
    val listening = MutableStateFlow(false)
    val speaking = MutableStateFlow(false)
    /** 0..1 dari RMS mikrofon. */
    val level = MutableStateFlow(0f)
}

fun coreStateOf(phase: String, approval: Boolean, question: Boolean, listening: Boolean, speaking: Boolean): CoreState = when {
    listening -> CoreState.LISTENING
    approval || question -> CoreState.WAITING
    speaking -> CoreState.SPEAKING
    phase == "THINKING" -> CoreState.THINKING
    phase == "WORKING" -> CoreState.EXECUTING
    phase == "COMPLETED" -> CoreState.DONE
    phase == "ERROR" -> CoreState.ERROR
    else -> CoreState.IDLE
}

fun reduceMotion(ctx: Context): Boolean =
    NuckelaveeApp.instance.prefs().getBoolean("reduce_motion", false) ||
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)

/**
 * Penggambar "Intelligence Core": bola kaca cair monokrom dengan inti metalik yang berubah bentuk,
 * partikel di dalam, pantulan spekular, dan animasi per status (bernapas, gelombang suara, partikel berputar,
 * aliran energi, gelombang bicara, denyut perhatian, konfirmasi, peringatan tertahan).
 * Dipakai bersama oleh Compose (Beranda) dan View (overlay) supaya identik.
 */
class OrbRenderer {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val m = Matrix()
    private val TAU = (2 * PI).toFloat()

    private fun a(alpha: Float, rgb: Int = 255) = Color.argb((alpha.coerceIn(0f, 1f) * 255).toInt(), rgb, rgb, rgb)

    /**
     * @param t detik sejak mulai (animasi), @param age detik sejak status terakhir berubah, @param level 0..1 (mikrofon/suara).
     */
    fun draw(c: Canvas, w: Float, h: Float, t: Float, state: CoreState, level: Float, age: Float) {
        val cx = w / 2f; val cy = h / 2f
        val base = min(w, h) * 0.31f
        val lv = level.coerceIn(0f, 1f)
        val breath = when (state) {
            CoreState.IDLE -> 1f + 0.03f * sin(t * TAU / 3.4f) + 0.012f * sin(t * TAU / 1.3f)
            CoreState.WAITING -> 1f + 0.035f * sin(t * TAU / 1.2f)
            CoreState.LISTENING -> 1f + 0.06f * lv
            CoreState.ERROR -> 0.97f
            CoreState.DONE -> 1f + 0.06f * (1f - (age / 0.6f).coerceIn(0f, 1f)) * sin((age / 0.6f).coerceIn(0f, 1f) * PI.toFloat())
            else -> 1f + 0.015f * sin(t * TAU / 2f)
        }
        val r = base * breath
        val shake = if (state == CoreState.ERROR && age < 0.7f) sin(t * 55f) * base * 0.035f * (1f - age / 0.7f) else 0f
        val ox = cx + shake
        val dim = if (state == CoreState.ERROR) 0.65f else 1f

        // ---- aura & cincin luar per status
        p.style = Paint.Style.FILL; p.shader = RadialGradient(ox, cy, r * 1.75f, intArrayOf(a(0.12f * dim), a(0.03f * dim), Color.TRANSPARENT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(ox, cy, r * 1.75f, p); p.shader = null
        p.style = Paint.Style.STROKE
        when (state) {
            CoreState.LISTENING -> for (i in 0..2) {
                val ph = ((t * 0.75f + i / 3f) % 1f)
                p.strokeWidth = base * 0.022f; p.color = a((1f - ph) * (0.35f + 0.45f * lv))
                c.drawCircle(ox, cy, r * (1.08f + ph * (0.55f + 0.5f * lv)), p)
            }
            CoreState.SPEAKING -> {
                path.reset()
                val n = 96; val rr = r * 1.17f; val amp = r * (0.03f + 0.09f * lv)
                for (i in 0..n) {
                    val th = i / n.toFloat() * TAU
                    val rad = rr + amp * sin(th * 7f + t * 7f) * (0.6f + 0.4f * sin(th * 3f - t * 3f))
                    val x = ox + cos(th) * rad; val y = cy + sin(th) * rad
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                p.strokeWidth = base * 0.02f; p.color = a(0.55f); c.drawPath(path, p)
            }
            CoreState.EXECUTING -> {
                rect.set(ox - r * 1.16f, cy - r * 1.16f, ox + r * 1.16f, cy + r * 1.16f)
                p.strokeWidth = base * 0.03f; p.strokeCap = Paint.Cap.ROUND
                val rot = (t * 160f) % 360f
                p.shader = SweepGradient(ox, cy, intArrayOf(Color.TRANSPARENT, a(0.85f), Color.TRANSPARENT), floatArrayOf(0f, 0.25f, 0.5f))
                m.setRotate(rot, ox, cy); p.shader.setLocalMatrix(m)
                c.drawArc(rect, rot, 120f, false, p); c.drawArc(rect, rot + 180f, 120f, false, p)
                p.shader = null; p.strokeCap = Paint.Cap.BUTT
            }
            CoreState.WAITING -> {
                p.strokeWidth = base * 0.03f; p.color = a(0.18f + 0.45f * (0.5f + 0.5f * sin(t * TAU / 1.2f)))
                c.drawCircle(ox, cy, r * 1.2f, p)
            }
            CoreState.DONE -> {
                val ph = (age / 1.1f).coerceIn(0f, 1f)
                if (ph < 1f) { p.strokeWidth = base * 0.03f; p.color = a((1f - ph) * 0.8f); c.drawCircle(ox, cy, r * (1.05f + ph * 0.6f), p) }
                p.strokeWidth = base * 0.015f; p.color = a(0.35f); c.drawCircle(ox, cy, r * 1.13f, p)
            }
            CoreState.THINKING -> {
                p.strokeWidth = base * 0.01f; p.color = a(0.18f); c.drawCircle(ox, cy, r * 1.22f, p)
                p.style = Paint.Style.FILL
                for (i in 0..2) {
                    val th = t * (1.6f + i * 0.5f) + i * 2.1f
                    p.color = a(0.7f); c.drawCircle(ox + cos(th) * r * 1.22f, cy + sin(th) * r * 1.22f, base * 0.035f, p)
                }
            }
            CoreState.IDLE -> {
                // denyut halus + satu titik cahaya mengorbit pelan supaya tidak terasa diam/mati.
                p.strokeWidth = base * 0.012f; p.color = a(0.1f + 0.06f * (0.5f + 0.5f * sin(t * TAU / 3.4f)))
                c.drawCircle(ox, cy, r * (1.12f + 0.03f * sin(t * TAU / 3.4f)), p)
                p.style = Paint.Style.FILL
                val th = t * 0.5f
                p.color = a(0.4f + 0.25f * sin(t * 1.3f)); c.drawCircle(ox + cos(th) * r * 1.16f, cy + sin(th) * r * 1.16f, base * 0.03f, p)
                p.style = Paint.Style.STROKE
            }
            else -> Unit
        }

        // ---- badan bola kaca (gelap, kedalaman)
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(ox - r * 0.3f, cy - r * 0.35f, r * 1.35f,
            intArrayOf(Color.rgb(58, 58, 62), Color.rgb(22, 22, 25), Color.rgb(6, 6, 8)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(ox, cy, r, p)

        // ---- inti metalik yang berubah bentuk (organik)
        val speed = when (state) { CoreState.EXECUTING -> 2.6f; CoreState.THINKING -> 1.9f; CoreState.LISTENING, CoreState.SPEAKING -> 1.5f + 2f * lv; else -> 0.9f }
        val wob = when (state) { CoreState.EXECUTING -> 0.13f; CoreState.THINKING -> 0.1f; CoreState.LISTENING, CoreState.SPEAKING -> 0.07f + 0.12f * lv; CoreState.ERROR -> 0.04f; else -> 0.07f }
        path.reset()
        val pts = 72; val core = r * 0.58f
        for (i in 0..pts) {
            val th = i / pts.toFloat() * TAU
            val rad = core * (1f + wob * sin(th * 3f + t * speed) + wob * 0.6f * sin(th * 5f - t * speed * 0.7f) + wob * 0.35f * cos(th * 2f + t * speed * 1.3f))
            val x = ox + cos(th) * rad; val y = cy + sin(th) * rad
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        p.shader = RadialGradient(ox - core * 0.35f, cy - core * 0.4f, core * 1.45f,
            intArrayOf(a(0.62f * dim, 235), a(0.22f * dim, 160), a(0.04f, 90)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(path, p)
        p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = base * 0.012f; p.color = a(0.28f * dim); c.drawPath(path, p)

        // ---- aliran energi di dalam (saat bekerja)
        if (state == CoreState.EXECUTING) {
            p.style = Paint.Style.STROKE; p.strokeWidth = base * 0.05f
            p.shader = SweepGradient(ox, cy, intArrayOf(Color.TRANSPARENT, a(0.5f), Color.TRANSPARENT, a(0.3f), Color.TRANSPARENT), null)
            m.setRotate(-(t * 220f) % 360f, ox, cy); p.shader.setLocalMatrix(m)
            c.drawCircle(ox, cy, core * 0.72f, p); p.shader = null
        }

        // ---- partikel di dalam
        p.style = Paint.Style.FILL
        val n = when (state) { CoreState.THINKING -> 28; CoreState.EXECUTING -> 20; CoreState.LISTENING, CoreState.SPEAKING -> 14; else -> 12 }
        val pSpeed = when (state) { CoreState.THINKING -> 1.8f; CoreState.EXECUTING -> 1.3f; CoreState.IDLE -> 0.55f; else -> 0.35f }
        for (i in 0 until n) {
            val seed = i * 12.9898f
            val fr = (sin(seed) * 43758.547f).let { it - kotlin.math.floor(it) }
            val fr2 = (sin(seed * 1.7f) * 24634.634f).let { it - kotlin.math.floor(it) }
            val th = fr * TAU + t * pSpeed * (0.6f + fr2)
            val rad = r * (0.12f + 0.72f * fr2) * (1f + 0.06f * sin(t * 2f + seed))
            val tw = 0.5f + 0.5f * sin(t * (1.5f + fr * 2f) + seed)
            p.color = a((0.18f + 0.6f * tw) * dim)
            c.drawCircle(ox + cos(th) * rad, cy + sin(th) * rad * 0.92f, base * (0.012f + 0.022f * fr), p)
        }

        // ---- tepi kaca (rim light)
        p.style = Paint.Style.STROKE; p.strokeWidth = base * 0.035f
        p.shader = LinearGradient(ox, cy - r, ox, cy + r, intArrayOf(a(0.75f * dim), a(0.08f), a(0.32f * dim)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(ox, cy, r - p.strokeWidth / 2f, p); p.shader = null

        // ---- pantulan spekular & refleksi bawah
        p.style = Paint.Style.FILL
        c.save(); c.rotate(-28f, ox - r * 0.36f, cy - r * 0.44f)
        rect.set(ox - r * 0.36f - r * 0.3f, cy - r * 0.44f - r * 0.15f, ox - r * 0.36f + r * 0.3f, cy - r * 0.44f + r * 0.15f)
        p.shader = RadialGradient(rect.centerX(), rect.centerY(), r * 0.3f, intArrayOf(a(0.7f * dim), a(0f)), null, Shader.TileMode.CLAMP)
        c.drawOval(rect, p); c.restore(); p.shader = null
        rect.set(ox - r * 0.62f, cy + r * 0.52f, ox + r * 0.62f, cy + r * 0.92f)
        p.shader = LinearGradient(ox, rect.top, ox, rect.bottom, a(0f), a(0.14f * dim), Shader.TileMode.CLAMP)
        c.drawOval(rect, p); p.shader = null
    }
}

/** Intelligence Core untuk layar Compose. */
@Composable
fun IntelligenceCore(state: CoreState, modifier: Modifier = Modifier, level: Float = 0f) {
    val ctx = LocalContext.current
    val renderer = remember { OrbRenderer() }
    val reduce = remember { reduceMotion(ctx) }
    var t by remember { mutableFloatStateOf(0f) }
    var changedAt by remember { mutableLongStateOf(System.nanoTime()) }
    LaunchedEffect(state) { changedAt = System.nanoTime() }
    LaunchedEffect(reduce) {
        if (reduce) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now -> t = (now - start) / 1e9f }
    }
    Canvas(modifier) {
        val age = ((System.nanoTime() - changedAt) / 1e9f).let { if (reduce) 10f else it }
        drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, size.height, t, state, level, age) }
    }
}

/** Orb mengambang untuk overlay (View biasa — tanpa Compose di jendela overlay). Hemat baterai: 30 fps, berhenti saat tak terlihat. */
class OrbView(ctx: Context) : View(ctx) {
    private val renderer = OrbRenderer()
    private val start = System.nanoTime()
    private var changedAt = System.nanoTime()
    private val reduce = reduceMotion(ctx)
    var level = 0f
    var state: CoreState = CoreState.IDLE
        set(v) { if (v != field) { field = v; changedAt = System.nanoTime(); invalidate() } }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        renderer.draw(canvas, width.toFloat(), height.toFloat(), if (reduce) 0f else (now - start) / 1e9f, state, level, if (reduce) 10f else (now - changedAt) / 1e9f)
        if (!reduce && isShown) postInvalidateDelayed(if (state == CoreState.IDLE) 40L else 33L)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) invalidate()
    }
}
