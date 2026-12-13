package id.huzro.shared

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Zuro, Huzro's guide: a small round helper with an antenna who explains each step in plain words.
 * Drawn entirely in code (no image files), so it stays sharp at any size and costs almost nothing in the APK.
 * It bobs gently, blinks and waves; with reduced motion it simply stands still.
 */
enum class GuideMood { HAPPY, THINKING, CHEER }

private val Body1 = Color(0xFF5EE39A)
private val Body2 = Color(0xFF12A150)
private val Ink = Color(0xFF0E2A1C)
private val Cheek = Color(0xFFFF7A59)

@Composable
fun GuideBuddy(mood: GuideMood = GuideMood.HAPPY, size: Dp = 96.dp, modifier: Modifier = Modifier) {
    val still = reducedMotion()
    val t = rememberInfiniteTransition(label = "guide")
    val bob by t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (mood == GuideMood.CHEER) 700 else 1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bob")
    val blink by t.animateFloat(1f, 1f, infiniteRepeatable(keyframes {
        durationMillis = 4200
        1f at 0; 1f at 3900; 0.1f at 4000; 1f at 4200
    }), label = "blink")
    val wave by t.animateFloat(-1f, 1f, infiniteRepeatable(tween(520, easing = LinearEasing), RepeatMode.Reverse), label = "wave")
    val glow by t.animateFloat(0.4f, 1f, infiniteRepeatable(tween(1300), RepeatMode.Reverse), label = "glow")

    Canvas(modifier.size(size).semantics { contentDescription = "Zuro, your Huzro guide" }) {
        val w = this.size.width
        val h = this.size.height
        val lift = if (still) 0f else bob * h * (if (mood == GuideMood.CHEER) 0.08f else 0.04f)
        val cx = w * 0.5f
        val cy = h * 0.56f - lift
        val r = w * 0.32f

        // ground shadow
        drawOval(Color.Black.copy(alpha = 0.10f), topLeft = Offset(cx - r * 0.8f, h * 0.9f), size = Size(r * 1.6f, h * 0.06f))

        // antenna with a glowing tip
        drawLine(Body2, Offset(cx, cy - r * 0.95f), Offset(cx + r * 0.12f, cy - r * 1.42f), strokeWidth = w * 0.025f, cap = StrokeCap.Round)
        val tip = Offset(cx + r * 0.12f, cy - r * 1.48f)
        drawCircle(Mono.Accent.copy(alpha = 0.35f * (if (still) 0.7f else glow)), radius = w * 0.07f, center = tip)
        drawCircle(Color(0xFFE6FFF0), radius = w * 0.035f, center = tip)

        // arms: the right one waves when happy or cheering
        arm(cx - r * 0.95f, cy + r * 0.15f, -20f, w)
        val waveAngle = when {
            still || mood == GuideMood.THINKING -> 20f
            else -> -35f + wave * 22f
        }
        arm(cx + r * 0.95f, cy + r * 0.1f, waveAngle, w, mirrored = true)

        // body
        drawCircle(Brush.radialGradient(listOf(Body1, Body2), center = Offset(cx - r * 0.3f, cy - r * 0.4f), radius = r * 1.6f), radius = r, center = Offset(cx, cy))
        drawCircle(Color.White.copy(alpha = 0.35f), radius = r * 0.16f, center = Offset(cx - r * 0.45f, cy - r * 0.5f))

        // eyes (look up a little while thinking)
        val eyeY = cy - r * (if (mood == GuideMood.THINKING) 0.22f else 0.12f)
        val open = if (still) 1f else blink
        listOf(-1f, 1f).forEach { side ->
            val ex = cx + side * r * 0.36f
            drawOval(Ink, topLeft = Offset(ex - r * 0.12f, eyeY - r * 0.17f * open), size = Size(r * 0.24f, r * 0.34f * open))
            if (open > 0.5f) drawCircle(Color.White, radius = r * 0.045f, center = Offset(ex + r * 0.04f, eyeY - r * 0.07f))
        }

        // cheeks
        listOf(-1f, 1f).forEach { side ->
            drawOval(Cheek.copy(alpha = 0.45f), topLeft = Offset(cx + side * r * 0.62f - r * 0.12f, cy + r * 0.12f), size = Size(r * 0.24f, r * 0.12f))
        }

        // mouth
        val mouthTop = cy + r * 0.2f
        when (mood) {
            GuideMood.THINKING -> drawLine(Ink, Offset(cx - r * 0.12f, mouthTop + r * 0.12f), Offset(cx + r * 0.14f, mouthTop + r * 0.08f), strokeWidth = w * 0.025f, cap = StrokeCap.Round)
            else -> drawArc(Ink, 15f, 150f, useCenter = mood == GuideMood.CHEER,
                topLeft = Offset(cx - r * 0.22f, mouthTop - r * 0.1f), size = Size(r * 0.44f, r * 0.34f),
                style = if (mood == GuideMood.CHEER) androidx.compose.ui.graphics.drawscope.Fill else Stroke(w * 0.025f, cap = StrokeCap.Round))
        }
    }
}

private fun DrawScope.arm(x: Float, y: Float, angle: Float, w: Float, mirrored: Boolean = false) {
    val len = w * 0.16f
    rotate(angle, pivot = Offset(x, y)) {
        val end = Offset(x + (if (mirrored) len else -len) * 0.6f, y - len * 0.8f)
        drawLine(Body2, Offset(x, y), end, strokeWidth = w * 0.06f, cap = StrokeCap.Round)
        drawCircle(Body1, radius = w * 0.04f, center = end)
    }
}

/** Zuro with a speech bubble. Use it at the top of a step or an empty screen to say what happens next. */
@Composable
fun GuideTip(message: String, modifier: Modifier = Modifier, mood: GuideMood = GuideMood.HAPPY, size: Dp = 72.dp, onDismiss: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GuideBuddy(mood, size)
        Spacer(Modifier.width(10.dp))
        Column(
            Modifier.weight(1f)
                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp))
                .background(Color.White.copy(alpha = 0.09f))
                .border(1.dp, Mono.Accent.copy(alpha = 0.35f), RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(tx(message), color = Mono.Ink, fontSize = 15.sp, lineHeight = 21.sp)
            if (onDismiss != null) Text(
                tx("Got it"), color = Mono.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { onDismiss() }.padding(vertical = 4.dp),
            )
        }
    }
}

/** Respect the phone's "remove animations" setting. */
@Composable
private fun reducedMotion(): Boolean {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return runCatching {
        android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
}

@Suppress("unused")
private val unusedBoxForPreview: @Composable () -> Unit = { Box {} }
