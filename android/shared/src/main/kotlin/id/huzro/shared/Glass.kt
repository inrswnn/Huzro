package id.huzro.shared

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Palette: fresh green and white. Light, calm background; white cards; deep green text; one green accent
 * for what you can press and what is switched on. (The object keeps its old name so every screen still compiles.)
 */
object Mono {
    /** App background: white with a hint of green. */
    val Bg = Color(0xFFF2F8F4)
    /** Main text: deep green-black (about 15:1 on the background). */
    val Ink = Color(0xFF0E2A1C)
    /** Secondary text (about 8:1). */
    val Sub = Color(0xFF3D5A4A)
    /** Hints and captions (about 5:1, still readable outdoors). */
    val Dim = Color(0xFF587062)
    /** Brand green: buttons, selected chips, switches, focus. White text on it is about 4.7:1. */
    val Accent = Color(0xFF0F8A45)
    val OnAccent = Color.White
    /** Soft green for highlights and the guide's glow. */
    val Mint = Color(0xFF7FE0A8)
    /** Solid surface for sheets and dialogs. */
    val Surface = Color.White
    val GlassTop = Color.White.copy(alpha = 0.96f)
    val GlassBottom = Color.White.copy(alpha = 0.80f)
    val StrokeHi = Accent.copy(alpha = 0.30f)
    val StrokeLo = Ink.copy(alpha = 0.06f)

    /** A light wash of the text colour: unselected chips, tracks, quiet borders. */
    fun tint(alpha: Float) = Ink.copy(alpha = alpha * 0.7f)
}

// --------------------------------------------------------------------------------- motion system

/**
 * One shared animation clock (0..1, loops every 7 s) for the whole UI. Glass surfaces read it only in
 * their draw phase, so the edge shimmer moves every frame without recomposing anything.
 */
val LocalGlow = compositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/** Hands out entrance order to cards inside one screen so they appear one after another. */
class Stagger { private var n = 0; fun next() = n++ }
val LocalStagger = compositionLocalOf<Stagger?> { null }

private val bouncy = spring<Float>(dampingRatio = 0.45f, stiffness = 650f)

/** Springy shrink while pressed. */
@Composable
fun Modifier.pressScale(source: InteractionSource, down: Float = 0.94f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) down else 1f, bouncy, label = "press")
    return this.graphicsLayer { scaleX = s; scaleY = s }
}

/** Fade + rise + slight zoom the first time something appears. [order] staggers it. */
@Composable
fun Modifier.appear(order: Int = 0, rise: Dp = 40.dp): Modifier {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(order.coerceAtMost(9) * 55L)
        a.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessLow))
    }
    return this.graphicsLayer {
        val v = a.value
        alpha = v.coerceIn(0f, 1f)
        translationY = (1f - v) * rise.toPx()
        val sc = 0.95f + 0.05f * v
        scaleX = sc; scaleY = sc
    }
}

/** Animated page switch: slides in the direction of travel with a soft fade. */
@Composable
fun TabSwitch(target: Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    AnimatedContent(
        targetState = target, modifier = modifier, label = "tabs",
        transitionSpec = {
            val dir = if (targetState >= initialState) 1 else -1
            ((slideInHorizontally(spring(dampingRatio = 0.86f, stiffness = 420f)) { it / 5 * dir }) +
                fadeIn(tween(240)) + scaleIn(tween(300), initialScale = 0.97f))
                .togetherWith(slideOutHorizontally(tween(200)) { -it / 7 * dir } + fadeOut(tween(160)))
                .using(SizeTransform(clip = false))
        },
    ) { t -> content(t) }
}

/** "Liquid" backdrop: soft grey light blobs drifting over black, plus slow floating dust. */
@Composable
fun LiquidBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val t = rememberInfiniteTransition(label = "liquid")
    val a = t.animateFloat(0f, 1f, infiniteRepeatable(tween(11_000, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    val b = t.animateFloat(0f, 1f, infiniteRepeatable(tween(15_000, easing = LinearEasing), RepeatMode.Reverse), label = "b")
    val c = t.animateFloat(0f, 1f, infiniteRepeatable(tween(26_000, easing = LinearEasing), RepeatMode.Restart), label = "c")
    val glow = t.animateFloat(0f, 1f, infiniteRepeatable(tween(7_000, easing = LinearEasing), RepeatMode.Restart), label = "glow")
    CompositionLocalProvider(LocalGlow provides glow) {
        Box(
            modifier.fillMaxSize().background(Mono.Bg).drawBehind {
                val av = a.value; val bv = b.value; val cv = c.value
                fun blob(cx: Float, cy: Float, r: Float, alpha: Float) = drawCircle(
                    Brush.radialGradient(listOf(Mono.Mint.copy(alpha = alpha * 1.4f), Color.Transparent), center = Offset(cx, cy), radius = r),
                    radius = r, center = Offset(cx, cy),
                )
                val w = size.width; val h = size.height
                val pulse = 1f + 0.06f * sin(cv * 2f * PI.toFloat())
                blob(w * (0.08f + 0.36f * av), h * (0.10f + 0.14f * bv), w * 0.85f * pulse, 0.12f)
                blob(w * (0.96f - 0.40f * bv), h * (0.48f + 0.18f * av), w * 0.72f, 0.075f)
                blob(w * (0.22f + 0.50f * bv), h * (0.98f - 0.24f * av), w * 0.92f / pulse, 0.065f)
                val ang = cv * 2f * PI.toFloat()
                blob(w * (0.5f + 0.32f * cos(ang)), h * (0.42f + 0.22f * sin(ang)), w * 0.45f, 0.045f)
                // floating dust
                for (i in 0 until 26) {
                    val seed = i * 37.77f
                    val px = ((seed * 13.1f) % w + cv * w * (0.15f + (i % 5) * 0.05f)) % w
                    val py = (h - ((seed * 29.3f) % h + cv * h * (0.25f + (i % 3) * 0.12f)) % h)
                    val tw = 0.5f + 0.5f * sin(ang * (1 + i % 3) + seed)
                    drawCircle(Mono.Accent.copy(alpha = 0.04f + 0.08f * tw), radius = 1.2f + (i % 3) * 0.7f, center = Offset(px, py))
                }
            },
            content = content,
        )
    }
}

/** Glass card: translucent gradient + a highlight that travels around its edge, springs in on appear. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    corner: Dp = 26.dp,
    padding: Dp = 18.dp,
    highlight: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(corner)
    val top = if (highlight) Color(0xFFE6F6EC) else Mono.GlassTop
    val order = LocalStagger.current.let { s -> remember { s?.next() ?: 0 } }
    val glow = LocalGlow.current
    val src = remember { MutableInteractionSource() }
    Column(
        modifier.fillMaxWidth()
            .appear(order)
            .then(if (onClick != null) Modifier.pressScale(src, 0.975f) else Modifier)
            .animateContentSize(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
            .clip(shape)
            .background(Brush.verticalGradient(listOf(top, Mono.GlassBottom)))
            .border(1.dp, Brush.linearGradient(listOf(if (highlight) Mono.Accent.copy(alpha = 0.55f) else Mono.StrokeHi, Mono.StrokeLo, Mono.tint(0.10f))), shape)
            .drawWithContent {
                drawContent()
                val p = (glow.value + order * 0.137f) % 1f
                val ang = p * 2f * PI.toFloat()
                val cx = size.width / 2; val cy = size.height / 2
                val dx = cos(ang) * size.width * 0.7f; val dy = sin(ang) * size.height * 0.7f
                val hi = if (highlight) 0.75f else 0.42f
                // travelling edge highlight
                drawRoundRect(
                    Brush.linearGradient(
                        listOf(Color.Transparent, Mono.Accent.copy(alpha = hi * 0.6f), Color.Transparent),
                        start = Offset(cx + dx, cy + dy), end = Offset(cx + dx * 0.2f, cy + dy * 0.2f),
                    ),
                    cornerRadius = CornerRadius(corner.toPx()), style = Stroke(1.2.dp.toPx()),
                )
                // faint sheen sweeping across the glass
                val sx = (p * 2.4f - 0.7f) * size.width
                drawRect(Brush.linearGradient(
                    listOf(Color.Transparent, Mono.Mint.copy(alpha = 0.06f), Color.Transparent),
                    start = Offset(sx, 0f), end = Offset(sx + size.width * 0.35f, size.height),
                ))
            }
            .then(if (onClick != null) Modifier.clickable(src, LocalIndication.current) { onClick() } else Modifier)
            .padding(padding),
        content = content,
    )
}

@Composable
fun PillButton(text: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val src = remember { MutableInteractionSource() }
    val glow = LocalGlow.current
    val bg = if (primary) Modifier.background(Mono.Accent.copy(alpha = if (enabled) 1f else 0.35f))
    else Modifier.background(Color.White)
        .border(1.dp, Mono.Accent.copy(alpha = if (enabled) 0.55f else 0.15f), shape)
    Box(
        modifier.pressScale(src, 0.92f).clip(shape).then(bg)
            .drawWithContent {
                drawContent()
                if (enabled) {
                    val sx = ((glow.value * 1.6f) % 1.6f - 0.3f) * size.width
                    drawRect(Brush.linearGradient(
                        listOf(Color.Transparent, (if (primary) Color.White else Mono.Mint).copy(alpha = if (primary) 0.16f else 0.10f), Color.Transparent),
                        start = Offset(sx, 0f), end = Offset(sx + size.height * 1.6f, size.height),
                    ))
                }
            }
            .clickable(src, LocalIndication.current, enabled = enabled) { onClick() }
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            tx(text), color = if (primary) Mono.OnAccent else (if (enabled) Mono.Accent else Mono.Dim),
            fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun GlassChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val src = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) Mono.Accent else Color.White, tween(260), label = "chipBg")
    val fg by animateColorAsState(if (selected) Mono.OnAccent else Mono.Ink, tween(260), label = "chipFg")
    val edge by animateFloatAsState(if (selected) 0f else 0.18f, tween(260), label = "chipEdge")
    val lift by animateFloatAsState(if (selected) 1.04f else 1f, bouncy, label = "chipLift")
    Box(
        modifier.pressScale(src, 0.9f).graphicsLayer { scaleX = lift; scaleY = lift }.clip(shape)
            .background(bg)
            .border(1.dp, Mono.tint(edge * 1.2f), shape)
            .clickable(src, LocalIndication.current) { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(tx(text), color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
}

@Composable
fun ChipRow(content: @Composable () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
fun GlassToggle(title: String, subtitle: String = "", checked: Boolean, onChange: (Boolean) -> Unit) {
    val src = remember { MutableInteractionSource() }
    val ink by animateColorAsState(if (checked) Mono.Ink else Mono.Sub, tween(250), label = "toggleInk")
    Row(
        Modifier.fillMaxWidth().pressScale(src, 0.98f).clickable(src, LocalIndication.current) { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tx(title), color = ink, fontSize = 15.sp)
            if (subtitle.isNotBlank()) Text(tx(subtitle), color = Mono.Dim, fontSize = 13.sp, lineHeight = 17.sp)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Mono.OnAccent, checkedTrackColor = Mono.Accent, checkedBorderColor = Mono.Accent,
                uncheckedThumbColor = Mono.Dim, uncheckedTrackColor = Mono.tint(0.08f), uncheckedBorderColor = Mono.tint(0.35f),
            ),
        )
    }
}

@Composable
fun GlassField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    secret: Boolean = false, singleLine: Boolean = true, minLines: Int = 1, number: Boolean = false, placeholder: String = "",
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, label = { Text(tx(label)) },
        placeholder = if (placeholder.isNotBlank()) ({ Text(tx(placeholder), color = Mono.Dim) }) else null,
        singleLine = singleLine, minLines = minLines,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Mono.Ink, unfocusedTextColor = Mono.Ink, cursorColor = Mono.Accent,
            focusedBorderColor = Mono.Accent, unfocusedBorderColor = Mono.tint(0.25f),
            focusedLabelColor = Mono.Accent, unfocusedLabelColor = Mono.Sub,
            focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
        ),
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp).animateContentSize(),
    )
}

@Composable fun Title(text: String) = Text(tx(text), color = Mono.Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
@Composable fun Caption(text: String, modifier: Modifier = Modifier) = Text(tx(text), color = Mono.Dim, fontSize = 13.sp, lineHeight = 18.sp, modifier = modifier)
@Composable fun Body(text: String, modifier: Modifier = Modifier, color: Color = Mono.Sub) = Text(tx(text), color = color, fontSize = 15.sp, lineHeight = 21.sp, modifier = modifier)
@Composable fun Gap(h: Dp = 12.dp) = Spacer(Modifier.height(h))

/** Monochrome microphone icon drawn by hand (no emoji). */
@Composable
fun MicGlyph(color: Color, size: Dp = 20.dp) {
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.09f
        drawRoundRect(color, topLeft = androidx.compose.ui.geometry.Offset(w * 0.34f, h * 0.06f),
            size = androidx.compose.ui.geometry.Size(w * 0.32f, h * 0.52f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.16f))
        drawArc(color, 0f, 180f, false, topLeft = androidx.compose.ui.geometry.Offset(w * 0.2f, h * 0.22f),
            size = androidx.compose.ui.geometry.Size(w * 0.6f, h * 0.5f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
        drawLine(color, androidx.compose.ui.geometry.Offset(w / 2, h * 0.72f), androidx.compose.ui.geometry.Offset(w / 2, h * 0.9f), sw)
        drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.34f, h * 0.92f), androidx.compose.ui.geometry.Offset(w * 0.66f, h * 0.92f), sw)
    }
}

/** Status dot; when on it breathes with a soft halo. */
@Composable
fun Dot(on: Boolean, size: Dp = 10.dp) {
    val glow = LocalGlow.current
    val fill by animateColorAsState(if (on) Mono.Accent else Color.Transparent, tween(300), label = "dot")
    Box(
        Modifier.size(size)
            .drawBehind {
                if (on) {
                    val p = (glow.value * 2f) % 1f
                    drawCircle(Mono.Accent.copy(alpha = 0.35f * (1f - p)), radius = this.size.minDimension / 2 * (1f + p * 1.3f))
                }
            }
            .clip(CircleShape)
            .background(fill)
            .border(1.5.dp, if (on) Mono.Accent else Mono.Dim, CircleShape),
    )
}

/** Status row: dot + title + description + action button (when not yet done). */
@Composable
fun StatusLine(ok: Boolean, title: String, desc: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp).animateContentSize(), verticalAlignment = Alignment.CenterVertically) {
        Dot(ok); Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(tx(title), color = if (ok) Mono.Ink else Mono.Sub, fontSize = 15.sp)
            Text(tx(desc), color = Mono.Dim, fontSize = 13.sp, lineHeight = 17.sp)
        }
        if (!ok && action != null && onAction != null) {
            val src = remember { MutableInteractionSource() }
            Box(
                Modifier.pressScale(src, 0.9f).clip(RoundedCornerShape(50)).background(Mono.Accent)
                    .clickable(src, LocalIndication.current) { onAction() }.padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(tx(action), color = Mono.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Floating glass navigation bar with a sliding selection pill. */
@Composable
fun GlassTabBar(items: List<Pair<ImageVector, String>>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    val pos by animateFloatAsState(selected.toFloat(), spring(dampingRatio = 0.7f, stiffness = 380f), label = "tabPos")
    val glow = LocalGlow.current
    Box(
        modifier.padding(horizontal = 14.dp).fillMaxWidth().appear(0, rise = 24.dp).clip(shape)
            .background(Color.White)
            .border(1.dp, Brush.linearGradient(listOf(Mono.StrokeHi, Mono.StrokeLo, Mono.tint(0.12f))), shape)
            .padding(6.dp),
    ) {
        BoxWithConstraints(Modifier.matchParentSize()) {
            val n = items.size.coerceAtLeast(1)
            val wPx = constraints.maxWidth / n
            Box(
                Modifier.offset { IntOffset((wPx * pos).roundToInt(), 0) }
                    .width(maxWidth / n).fillMaxHeight()
                    .clip(RoundedCornerShape(24.dp))
                    .background(Mono.Accent.copy(alpha = 0.12f))
                    .drawWithContent {
                        drawContent()
                        val sx = (glow.value * 1.5f - 0.25f) * size.width
                        drawRect(Brush.linearGradient(
                            listOf(Color.Transparent, Mono.Mint.copy(alpha = 0.12f), Color.Transparent),
                            start = Offset(sx, 0f), end = Offset(sx + size.width * 0.5f, size.height),
                        ))
                    },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            items.forEachIndexed { i, (icon, label) ->
                val sel = i == selected
                val tint by animateColorAsState(if (sel) Mono.Accent else Mono.Sub, tween(260), label = "tabTint")
                val pop by animateFloatAsState(if (sel) 1.16f else 1f, spring(dampingRatio = 0.38f, stiffness = 520f), label = "tabPop")
                val src = remember { MutableInteractionSource() }
                Column(
                    Modifier.weight(1f).pressScale(src, 0.9f).clip(RoundedCornerShape(24.dp))
                        .clickable(src, LocalIndication.current) { onSelect(i) }.padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp).graphicsLayer {
                        scaleX = pop; scaleY = pop; translationY = -(pop - 1f) * 10.dp.toPx()
                    })
                    Text(label, color = tint, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

/** Standard page body: scrolling column with spacing; cards inside it enter one after another. */
@Composable
fun ScreenColumn(content: @Composable ColumnScope.() -> Unit) {
    val stagger = remember { Stagger() }
    CompositionLocalProvider(LocalStagger provides stagger) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = content,
        )
    }
}
