package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
 * The working mark of mtty: embers on a sphere that tumbles in 3D. Each ember draws its own comet trail: where it was in the
 * last 290 ms. Perspective sets its size, depth sets its alpha, and the front embers
 * catch a light rim. The sphere breathes. One clock drives it; the draw phase reads it, so a frame redraws and never recomposes.
 * Reduce Motion: one still pose.
 */
@Composable
fun WorkingMark(size: Dp, modifier: Modifier = Modifier) {
    val p = glassPaletteOf()
    val reduced = Motion.reduced()
    val clock = rememberMarkClock(!reduced)
    val count = if (size < MARK_SMALL) MARK_EMBERS_SMALL else MARK_EMBERS
    // A big mark (voice mode) needs more strokes per trail, or the trail shows as a row of beads.
    val segments = if (size >= MARK_BIG) MARK_SEGMENTS_BIG else MARK_SEGMENTS
    val seeds = remember(count) { fibonacciSphere(count) }
    // Work arrays made once: a draw allocates nothing.
    val poses = remember(count, segments) { Array(segments + 1) { FloatArray(count * 3) } }
    val order = remember(count) { IntArray(count) }
    val base = p.accent
    val rim = remember(base) { lerp(base, Color.White, MARK_RIM) }
    Canvas(modifier.size(size).semantics { contentDescription = "Working" }) {
        val t = if (reduced) MARK_STILL else clock.floatValue
        val half = this.size.minDimension / 2
        val center = Offset(this.size.width / 2, this.size.height / 2)
        val radius = half * MARK_RADIUS * (1f + MARK_BREATH * sin(2f * PI.toFloat() * MARK_BREATHS * t))
        val stroke = half * MARK_STROKE
        // Pose every ember at now and at a few moments before, then draw each trail back to front: thin and dim at its tail,
        // full at its head.
        for (s in 0..segments) pose(seeds, t - MARK_TRAIL * s / segments, poses[s])
        val now = poses[0]
        // Back to front: an insertion sort of the ember numbers by depth (few embers, no boxing).
        for (j in 0 until count) {
            var k = j
            while (k > 0 && now[order[k - 1] * 3 + 2] > now[j * 3 + 2]) { order[k] = order[k - 1]; k-- }
            order[k] = j
        }
        for (i in order) {
            for (s in segments downTo 1) {
                val a = poses[s]; val b = poses[s - 1]
                val z = b[i * 3 + 2]
                val near = (z + 1f) / 2f
                val k = MARK_FOCAL / (MARK_FOCAL - z)
                val ka = MARK_FOCAL / (MARK_FOCAL - a[i * 3 + 2])
                val fresh = 1f - (s - 1f) / segments
                val from = Offset(center.x + a[i * 3] * radius * ka, center.y + a[i * 3 + 1] * radius * ka)
                val to = Offset(center.x + b[i * 3] * radius * k, center.y + b[i * 3 + 1] * radius * k)
                val ink = lerp(base, rim, near * near).copy(alpha = (MARK_BACK + (1f - MARK_BACK) * near) * fresh)
                // Round ends only at the head and the tail: round joins in the middle stacked their alpha into beads.
                drawLine(ink, from, to, strokeWidth = stroke * k * (MARK_TAIL + (1f - MARK_TAIL) * fresh), cap = if (s == 1 || s == segments) StrokeCap.Round else StrokeCap.Butt)
            }
        }
    }
}

/**
 * The clock of the mark: 0..1 over [MARK_LOOP_MS], stepped at most each [MARK_FRAME_MS] (30 fps). It stops while the
 * lifecycle is below RESUMED, and while [run] is false. The draw phase reads it; a step never recomposes.
 */
@Composable
private fun rememberMarkClock(run: Boolean): androidx.compose.runtime.MutableFloatState {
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
                    if (dt >= MARK_FRAME_MS) {
                        last = now
                        clock.floatValue = (clock.floatValue + dt.toFloat() / MARK_LOOP_MS) % 1f
                    }
                }
            }
        }
    }
    return clock
}

/** Points spread evenly on a unit sphere (the golden angle spiral). */
private fun fibonacciSphere(n: Int): FloatArray {
    val out = FloatArray(n * 3)
    val golden = PI.toFloat() * (3f - sqrt(5f))
    for (i in 0 until n) {
        val y = 1f - 2f * (i + 0.5f) / n
        val r = sqrt(1f - y * y)
        out[i * 3] = cos(golden * i) * r
        out[i * 3 + 1] = y
        out[i * 3 + 2] = sin(golden * i) * r
    }
    return out
}

/** Turns the seeds for clock [t]: a spin around y, a tilt around x that sways, and a slow roll around z. */
private fun pose(seeds: FloatArray, t: Float, out: FloatArray) {
    val tau = 2f * PI.toFloat()
    val spin = tau * MARK_SPINS * t
    val tilt = MARK_TILT + MARK_SWAY * sin(tau * MARK_SWAYS * t)
    val roll = tau * t
    val cs = cos(spin); val ss = sin(spin)
    val ct = cos(tilt); val st = sin(tilt)
    val cr = cos(roll); val sr = sin(roll)
    for (i in 0 until seeds.size / 3) {
        val x0 = seeds[i * 3]; val y0 = seeds[i * 3 + 1]; val z0 = seeds[i * 3 + 2]
        val x1 = x0 * cs + z0 * ss; val z1 = -x0 * ss + z0 * cs
        val y2 = y0 * ct - z1 * st; val z2 = y0 * st + z1 * ct
        out[i * 3] = x1 * cr - y2 * sr
        out[i * 3 + 1] = x1 * sr + y2 * cr
        out[i * 3 + 2] = z2
    }
}

/**
 * A label with a light band that moves across it, for a state that is in progress ("Thinking"). The band is drawn over the
 * text with SrcIn in an offscreen layer; the draw phase reads the clock. Reduce Motion: plain text.
 */
@Composable
fun ShimmerText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val p = glassPaletteOf()
    val sweep = if (Motion.reduced()) null else rememberInfiniteTransition(label = "shimmer").animateFloat(
        -1f, 2f, infiniteRepeatable(tween(SHIMMER_MS, easing = LinearEasing)), label = "shimmerAt",
    )
    Text(
        text,
        modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val at = sweep?.value ?: return@drawWithContent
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

/** Ours. One loop of the clock holds whole numbers of spins, sways and breaths, so it joins without a jump. */
private const val MARK_LOOP_MS = 9600
private const val MARK_FRAME_MS = 33L
private const val MARK_SPINS = 6f
private const val MARK_SWAYS = 3f
private const val MARK_BREATHS = 8f
private const val MARK_TILT = 0.5f
private const val MARK_SWAY = 0.35f
private const val MARK_BREATH = 0.07f
private const val MARK_STILL = 0.04f
/** The trail of an ember, as a part of the loop (about 290 ms), drawn in [MARK_SEGMENTS] strokes that thin to [MARK_TAIL]. */
private const val MARK_TRAIL = 0.03f
private const val MARK_SEGMENTS = 6
private const val MARK_SEGMENTS_BIG = 18
private val MARK_BIG = 64.dp
private const val MARK_TAIL = 0.35f
private const val MARK_RADIUS = 0.62f
private const val MARK_STROKE = 0.13f
private const val MARK_FOCAL = 3.2f
private const val MARK_BACK = 0.25f
private const val MARK_RIM = 0.45f
private const val MARK_EMBERS = 10
private const val MARK_EMBERS_SMALL = 7
private val MARK_SMALL = 24.dp
private const val SHIMMER_MS = 1800
private const val SHIMMER_BAND = 0.35f
