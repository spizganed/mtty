package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.core.tween
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The working mark of mtty: the wave. One clock drives it; the draw phase reads it, so a frame redraws and never recomposes.
 * Motion Off: one still pose.
 */
@Composable
fun WorkingMark(size: Dp, modifier: Modifier = Modifier) {
    val p = uiPaletteOf()
    val still = Motion.off()
    val clock = rememberMarkClock(!still)
    val rail = Color(0xFF6E7681)
    val accent = p.accent
    val rim = remember(accent) { lerp(accent, Color.White, MARK_RIM) }
    Canvas(modifier.size(size).semantics { contentDescription = "Working" }) { drawTokenWave(if (still) MARK_STILL else clock.floatValue, accent, rail, rim) }
}

private fun DrawScope.drawTokenWave(t: Float, accent: Color, rail: Color, rim: Color) {
    val tau = 2f * PI.toFloat()
    val bars = 4
    val s = size.minDimension
    val cx = size.width / 2
    val cy = size.height / 2
    val spacing = s * 0.215f
    val barW = (s * 0.105f).coerceAtLeast(1.8f)
    val minH = s * 0.055f
    val maxH = s * 0.295f
    val rest = rail.copy(alpha = 0.60f)
    for (i in 0 until bars) {
        val x = cx + (i - (bars - 1) * 0.5f) * spacing
        val u = 0.5f + 0.5f * cos(tau * (4f * t - i * 0.17f + 0.05f))
        val energy = u * u
        val env = if (i == 0 || i == bars - 1) 0.84f else 1f
        val h = minH + (maxH - minH) * energy * env
        val ink = lerp(rest, accent, energy)
        drawLine(ink, Offset(x, cy - h), Offset(x, cy + h), strokeWidth = barW, cap = StrokeCap.Round)
    }
}

/**
 * The hourglass of a step that runs or waits ([label] says which to a screen reader): the sand runs down, then the glass turns
 * over by 180 degrees with a small overshoot. A full lower half turned over is a full upper half, so the loop has no seam.
 */
@Composable
fun HourglassMark(size: Dp, modifier: Modifier = Modifier, label: String = "Waiting") {
    val p = uiPaletteOf()
    val clock = if (Motion.off()) null else rememberMarkClock(true, 2400, HOURGLASS_FRAME_MS)
    val sand = remember { androidx.compose.ui.graphics.Path() }
    Canvas(modifier.size(size).semantics { contentDescription = label }) {
        val t = clock?.value ?: (HOURGLASS_RUN / 2)
        val run = (t / HOURGLASS_RUN).coerceAtMost(1f)
        val back = ((t - HOURGLASS_RUN) / (1f - HOURGLASS_RUN)).coerceAtLeast(0f) - 1f
        val turn = 180f * (1f + 2.4f * back * back * back + 1.4f * back * back)
        val s = this.size.minDimension
        val c = center
        val stroke = (s * 0.13f).coerceAtLeast(1.8f) // as bold as the check and the X
        val slope = 0.74f // the half width of the glass at a distance from its neck
        val deep = s * 0.38f
        val level = deep * sqrt(1f - run) // both halves: the area goes with the square of the height
        fun fill(a: Float, b: Float, color: Color) {
            sand.rewind()
            sand.moveTo(c.x - a * slope, c.y + a); sand.lineTo(c.x + a * slope, c.y + a)
            sand.lineTo(c.x + b * slope, c.y + b); sand.lineTo(c.x - b * slope, c.y + b)
            sand.close()
            drawPath(sand, color)
        }
        rotate(turn) {
            // No thin lines: the glass is a quiet shape in the accent, the sand and the two ends are solid.
            for (half in floatArrayOf(-deep, deep)) fill(half, 0f, p.accent.copy(alpha = GLASS))
            if (run < 1f) fill(-level, 0f, p.label)
            if (run > 0f) fill(level, deep, p.label)
            if (run > 0f && run < 1f) drawLine(p.label, c, Offset(c.x, c.y + deep), strokeWidth = stroke * 0.5f, cap = StrokeCap.Round)
            for (end in floatArrayOf(-deep, deep)) drawLine(p.accent, Offset(c.x - deep * slope, c.y + end), Offset(c.x + deep * slope, c.y + end), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

/** The part of the loop of [HourglassMark] in which the sand runs. In the rest the glass turns. */
private const val HOURGLASS_RUN = 0.74f
private const val GLASS = 0.3f

/** Animated green checkmark that draws itself left -> corner -> right once when [animate] is true. */
@Composable
fun AnimatedCheckMark(size: Dp, color: Color, modifier: Modifier = Modifier, animate: Boolean = false) {
    val reduced = Motion.off()
    val played = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(!animate || reduced) }
    val prog = remember { androidx.compose.animation.core.Animatable(if (played.value) 1f else 0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!played.value) {
            played.value = true
            prog.animateTo(1f, tween(320, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }
    Canvas(modifier.size(size).semantics { contentDescription = "Done" }) {
        val v = prog.value
        val w = this.size.width; val h = this.size.height
        val p0 = Offset(w * 0.20f, h * 0.53f)
        val p1 = Offset(w * 0.42f, h * 0.74f)
        val p2 = Offset(w * 0.82f, h * 0.29f)
        val sw = (this.size.minDimension * 0.14f).coerceAtLeast(1.8f)
        val f1 = (v / 0.42f).coerceIn(0f, 1f)
        if (f1 > 0f) drawLine(color, p0, Offset(p0.x + (p1.x - p0.x) * f1, p0.y + (p1.y - p0.y) * f1), strokeWidth = sw, cap = StrokeCap.Round)
        val f2 = ((v - 0.38f) / 0.62f).coerceIn(0f, 1f)
        if (f2 > 0f) drawLine(color, p1, Offset(p1.x + (p2.x - p1.x) * f2, p1.y + (p2.y - p1.y) * f2), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

/** Animated red X that draws both strokes and gives a quick shake once when [animate] is true. */
@Composable
fun AnimatedErrorXMark(size: Dp, color: Color, modifier: Modifier = Modifier, animate: Boolean = false) {
    val reduced = Motion.off()
    val played = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(!animate || reduced) }
    val prog = remember { androidx.compose.animation.core.Animatable(if (played.value) 1f else 0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!played.value) {
            played.value = true
            prog.animateTo(1f, tween(360, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }
    Canvas(modifier.size(size).semantics { contentDescription = "Failed" }) {
        val v = prog.value
        val shake = if (v in 0.55f..1f) sin(((v - 0.55f) / 0.45f) * 3f * PI.toFloat()) * this.size.width * 0.08f * (1f - v) * 2f else 0f
        val w = this.size.width; val h = this.size.height
        val sw = (this.size.minDimension * 0.14f).coerceAtLeast(1.8f)
        val a0 = Offset(w * 0.26f + shake, h * 0.26f); val a1 = Offset(w * 0.74f + shake, h * 0.74f)
        val b0 = Offset(w * 0.74f + shake, h * 0.26f); val b1 = Offset(w * 0.26f + shake, h * 0.74f)
        val f1 = (v / 0.45f).coerceIn(0f, 1f)
        if (f1 > 0f) drawLine(color, a0, Offset(a0.x + (a1.x - a0.x) * f1, a0.y + (a1.y - a0.y) * f1), strokeWidth = sw, cap = StrokeCap.Round)
        val f2 = ((v - 0.30f) / 0.45f).coerceIn(0f, 1f)
        if (f2 > 0f) drawLine(color, b0, Offset(b0.x + (b1.x - b0.x) * f2, b0.y + (b1.y - b0.y) * f2), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

/** Animated bobbing download arrow above a horizontal tray bar for updates/downloads. */
@Composable
fun DownloadArrowMark(size: Dp, color: Color, modifier: Modifier = Modifier) {
    val reduced = Motion.off()
    val bob = if (reduced) null else rememberMarkClock(true, 900)
    Canvas(modifier.size(size).semantics { contentDescription = "Downloading" }) {
        val v = bob?.value ?: 0.5f
        val dy = sin(v * 2f * PI.toFloat()) * this.size.height * 0.10f
        val cx = this.size.width * 0.5f
        val sw = (this.size.minDimension * 0.13f).coerceAtLeast(1.6f)
        drawLine(color, Offset(cx, this.size.height * 0.16f + dy), Offset(cx, this.size.height * 0.62f + dy), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(color, Offset(cx - this.size.width * 0.20f, this.size.height * 0.44f + dy), Offset(cx, this.size.height * 0.64f + dy), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(color, Offset(cx + this.size.width * 0.20f, this.size.height * 0.44f + dy), Offset(cx, this.size.height * 0.64f + dy), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(Color(0xFF6E7681), Offset(this.size.width * 0.22f, this.size.height * 0.84f), Offset(this.size.width * 0.78f, this.size.height * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

/** Clean flat 2D circle spinner for generic non-thinking loading states (`UiSpinner`). */
@Composable
fun CircleSpinner3D(size: Dp, modifier: Modifier = Modifier) {
    val p = uiPaletteOf()
    val reduced = Motion.off()
    val clock = rememberMarkClock(!reduced)
    val rail = Color(0xFF6E7681)
    val accent = p.accent
    Canvas(modifier.size(size).semantics { contentDescription = "Loading" }) {
        val t = if (reduced) MARK_STILL else clock.floatValue
        val sw = (this.size.minDimension * 0.13f).coerceAtLeast(1.6f)
        val r = this.size.minDimension * 0.36f
        val topLeft = Offset((this.size.width - r * 2f) * 0.5f, (this.size.height - r * 2f) * 0.5f)
        val arcSize = androidx.compose.ui.geometry.Size(r * 2f, r * 2f)
        drawCircle(rail.copy(alpha = 0.28f), r, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
        drawArc(
            accent,
            startAngle = (t * 6f * 360f) % 360f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = StrokeCap.Round),
        )
    }
}

/** The clock of every moving mark: 0 to 1 in [loopMs], at 30 fps or one step each [frameMs], and it stands still while the app is not resumed. Marks sit under the blur, so each step can cost a blur. */
@Composable
internal fun rememberMarkClock(run: Boolean, loopMs: Int = MARK_LOOP_MS, frameMs: Long = MARK_FRAME_MS): androidx.compose.runtime.MutableFloatState {
    val clock = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(run, owner) {
        if (!run) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            var last = -1L
            while (true) {
                androidx.compose.runtime.withFrameNanos { now ->
                    if (last < 0) last = now
                    val dt = (now - last) / 1_000_000L
                    if (dt >= frameMs) {
                        last = now
                        clock.floatValue = (clock.floatValue + dt.toFloat() / loopMs) % 1f
                    }
                }
            }
        }
    }
    return clock
}

/**
 * A label with a light band that moves across it, for a state that is in progress ("Thinking"). The band is drawn over the
 * text with SrcIn in an offscreen layer; the draw phase reads the clock. Reduce Motion: plain text.
 */
@Composable
fun ShimmerText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val p = uiPaletteOf()
    val sweep = if (Motion.off()) null else rememberMarkClock(true, SHIMMER_MS)
    Text(
        text,
        modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val at = -1f + 3f * (sweep?.value ?: return@drawWithContent)
            val w = size.width
            val band = w * SHIMMER_BAND
            drawRect(
                Brush.linearGradient(
                    0f to color, 0.5f to p.label, 1f to color,
                    start = Offset(at * w - band, 0f), end = Offset(at * w + band, 0f),
                ),
                blendMode = BlendMode.SrcIn,
            )
        },
        style = style, color = color, maxLines = 1,
    )
}

/**
 * The working row, drawn over the chat and not in it. The chat is the source of the blur: a mark that moves in it blurs every glass part
 * again at each step. The row keeps its place in the list; [drawLifted] draws it there. While `still` is false the list draws it itself.
 */
internal class LiftedRow {
    class Row(val layer: GraphicsLayer, val still: () -> Boolean) {
        var at by mutableStateOf(Offset.Unspecified)
        val lifted get() = at.isSpecified && still()
    }
    var row by mutableStateOf<Row?>(null)
    var ground: LayoutCoordinates? = null
}

@Composable
internal fun Modifier.liftFromBlur(to: LiftedRow?, still: () -> Boolean): Modifier {
    if (to == null) return this
    val layer = rememberGraphicsLayer()
    val own = remember(layer) { LiftedRow.Row(layer, still) }
    DisposableEffect(to, own) { to.row = own; onDispose { own.at = Offset.Unspecified; if (to.row === own) to.row = null } }
    return onGloballyPositioned { c -> to.ground?.takeIf { it.isAttached }?.let { own.at = it.localPositionOf(c) } }
        .drawWithContent { if (to.row === own && own.lifted) layer.record { this@drawWithContent.drawContent() } else drawContent() }
}

/** The place of [LiftedRow]: a part of the size of the chat, over it and under the glass. */
internal fun Modifier.drawLifted(from: LiftedRow) = onPlaced { from.ground = it }.drawBehind {
    from.row?.takeIf { it.lifted }?.let { translate(it.at.x, it.at.y) { drawLayer(it.layer) } }
}

private const val MARK_LOOP_MS = 9600
private const val MARK_FRAME_MS = 33L
/** 60 fps: a glass that turns shows each missing step. */
private const val HOURGLASS_FRAME_MS = 15L
private const val MARK_STILL = 0.04f
private const val MARK_RIM = 0.45f
private const val SHIMMER_MS = 1800
private const val SHIMMER_BAND = 0.35f
