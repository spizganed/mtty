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

/** Spinner variants previewable live in the debug Spinner Lab. */
enum class SpinnerStyle(val label: String) {
    WAVE("Wave"),
    SPHERE("Sphere"),
    YARN("Yarn"),
    LASER("Laser"),
    KNOT("Knot"),
    CUBE("Cube"),
    LATTICE("Lattice"),
}

/** Active spinner style (changeable live in the debug Spinner Lab). */
internal val activeSpinnerStyle = mutableStateOf(SpinnerStyle.WAVE)

/**
 * The working mark of mtty. One clock drives it; the draw phase reads it, so a frame redraws and never recomposes.
 * Reduce Motion: one still pose.
 */
@Composable
fun WorkingMark(size: Dp, modifier: Modifier = Modifier, style: SpinnerStyle = activeSpinnerStyle.value) {
    val p = uiPaletteOf()
    val reduced = Motion.reduced()
    val clock = rememberMarkClock(!reduced)
    val rail = Color(0xFF6E7681)
    val accent = p.accent
    val rim = remember(accent) { lerp(accent, Color.White, MARK_RIM) }
    val mod = modifier.size(size).semantics { contentDescription = "Working" }
    when (style) {
        SpinnerStyle.WAVE -> Canvas(mod) {
            drawTokenWave(if (reduced) MARK_STILL else clock.floatValue, accent, rail, rim)
        }
        SpinnerStyle.LASER -> Canvas(mod) {
            drawLaserGrid(if (reduced) MARK_STILL else clock.floatValue, size >= MARK_BIG, accent, rail, rim)
        }
        SpinnerStyle.SPHERE -> {
            val count = if (size < MARK_SMALL) MARK_EMBERS_SMALL else MARK_EMBERS
            val segments = if (size >= MARK_BIG) MARK_SEGMENTS_BIG else MARK_SEGMENTS
            val seeds = remember(count) { fibonacciSphere(count) }
            val poses = remember(count, segments) { Array(segments + 1) { FloatArray(count * 3) } }
            val order = remember(count) { IntArray(count) }
            Canvas(mod) {
                drawEmberSphere(if (reduced) MARK_STILL else clock.floatValue, seeds, poses, order, count, segments, accent, rail, rim)
            }
        }
        SpinnerStyle.YARN -> {
            val steps = if (size >= MARK_BIG) YARN_STEPS_BIG else if (size < MARK_SMALL) YARN_STEPS_SMALL else YARN_STEPS
            val seeds = remember(steps) { yarnBallStrands(steps) }
            val pts = remember(seeds.size) { FloatArray(seeds.size) }
            val segs = remember(seeds.size) { IntArray(seeds.size / 3) }
            Canvas(mod) {
                drawYarnBall(if (reduced) MARK_STILL else clock.floatValue, seeds, pts, segs, steps, size >= MARK_BIG, accent, rail, rim)
            }
        }
        SpinnerStyle.KNOT -> {
            val steps = if (size >= MARK_BIG) KNOT_STEPS_BIG else if (size < MARK_SMALL) KNOT_STEPS_SMALL else KNOT_STEPS
            val seeds = remember(steps) { trefoilKnot(steps) }
            val pts = remember(steps) { FloatArray(steps * 3) }
            val order = remember(steps) { IntArray(steps) }
            Canvas(mod) {
                drawTrefoilKnot(if (reduced) MARK_STILL else clock.floatValue, seeds, pts, order, steps, accent, rail, rim)
            }
        }
        SpinnerStyle.CUBE, SpinnerStyle.LATTICE -> {
            val seeds = remember { cubeVertices() }
            val pts = remember { FloatArray(seeds.size) }
            Canvas(mod) {
                val t = if (reduced) MARK_STILL else clock.floatValue
                if (style == SpinnerStyle.CUBE) drawPulseCube(t, seeds, pts, accent, rail, rim)
                else drawAttentionLattice(t, seeds, pts, accent, rail, rim)
            }
        }
    }
}

private fun DrawScope.drawEmberSphere(
    t: Float, seeds: FloatArray, poses: Array<FloatArray>, order: IntArray, count: Int, segments: Int,
    accent: Color, rail: Color, rim: Color,
) {
    val half = size.minDimension / 2
    val center = Offset(size.width / 2, size.height / 2)
    val radius = half * MARK_RADIUS * (1f + MARK_BREATH * sin(2f * PI.toFloat() * MARK_BREATHS * t))
    val stroke = half * MARK_STROKE
    for (s in 0..segments) pose(seeds, t - MARK_TRAIL * s / segments, poses[s])
    val now = poses[0]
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
            val base = lerp(rail, accent, (near * 1.35f).coerceIn(0f, 1f))
            val ink = lerp(base, rim, near * near * 0.7f).copy(alpha = (MARK_BACK + (1f - MARK_BACK) * near) * fresh)
            drawLine(ink, from, to, strokeWidth = stroke * k * (MARK_TAIL + (1f - MARK_TAIL) * fresh), cap = if (s == 1 || s == segments) StrokeCap.Round else StrokeCap.Butt)
        }
    }
}

private fun DrawScope.drawYarnBall(
    t: Float, strands: FloatArray, pts: FloatArray, segs: IntArray, steps: Int, big: Boolean,
    accent: Color, rail: Color, rim: Color,
) {
    val tau = 2f * PI.toFloat()
    val batPhase = (t * YARN_BATS_PER_LOOP) % 1f
    val hop = sin(batPhase * PI.toFloat()).let { it * it } * YARN_HOP
    val half = size.minDimension / 2
    val center = Offset(size.width / 2, size.height / 2 - half * hop)
    val radius = half * 0.58f * (1f + MARK_BREATH * sin(tau * MARK_BREATHS * t))
    val stroke = half * YARN_STROKE
    pose(strands, t, pts)
    var segTotal = 0
    for (s in YARN_TILTS.indices) {
        val base = s * steps
        for (k in 0 until steps) segs[segTotal++] = base + k
    }
    for (j in 0 until segTotal) {
        val idx = segs[j]
        val sBase = (idx / steps) * steps
        val nxt = sBase + ((idx - sBase + 1) % steps)
        val zj = (pts[idx * 3 + 2] + pts[nxt * 3 + 2]) * 0.5f
        var k = j
        while (k > 0) {
            val pIdx = segs[k - 1]
            val pBase = (pIdx / steps) * steps
            val pNxt = pBase + ((pIdx - pBase + 1) % steps)
            val zp = (pts[pIdx * 3 + 2] + pts[pNxt * 3 + 2]) * 0.5f
            if (zp <= zj) break
            segs[k] = pIdx
            k--
        }
        segs[k] = idx
    }
    for (q in 0 until segTotal) {
        val i = segs[q]
        val s = i / steps
        val sBase = s * steps
        val j = sBase + ((i - sBase + 1) % steps)
        val za = pts[i * 3 + 2]; val zb = pts[j * 3 + 2]
        val near = (((za + zb) * 0.5f) + 1f) * 0.5f
        val ka = MARK_FOCAL / (MARK_FOCAL - za)
        val kb = MARK_FOCAL / (MARK_FOCAL - zb)
        val from = Offset(center.x + pts[i * 3] * radius * ka, center.y + pts[i * 3 + 1] * radius * ka)
        val to = Offset(center.x + pts[j * 3] * radius * kb, center.y + pts[j * 3 + 1] * radius * kb)
        val isOrange = s == 0
        val base = if (isOrange) accent else rail
        val ink = (if (isOrange && near > 0.55f) lerp(base, rim, (near - 0.55f) * 0.8f) else base)
            .copy(alpha = (if (isOrange) 0.42f + 0.58f * near else YARN_RAIL_BACK + (YARN_RAIL_FRONT - YARN_RAIL_BACK) * near).coerceIn(0f, 1f))
        val width = stroke * ((ka + kb) * 0.5f) * (YARN_WIDTH_BACK + (1f - YARN_WIDTH_BACK) * near) * (if (isOrange) 1.15f else 1f)
        drawLine(ink, from, to, strokeWidth = width, cap = StrokeCap.Round)
    }
    val tailSegs = if (big) 14 else 8
    val startX = center.x + radius * 0.62f
    val startY = center.y + radius * 0.52f
    var prev = Offset(startX, startY)
    for (i in 1..tailSegs) {
        val u = i.toFloat() / tailSegs
        val wave = sin(tau * (YARN_BATS_PER_LOOP * t - u * 1.1f)) * radius * 0.24f * u
        val next = Offset(startX + radius * 0.58f * u, startY + radius * 0.22f * u + wave)
        drawLine(accent.copy(alpha = (1f - u * 0.78f).coerceIn(0f, 1f)), prev, next, strokeWidth = stroke * (1.05f - 0.55f * u), cap = StrokeCap.Round)
        prev = next
    }
}

private fun DrawScope.drawLaserGrid(t: Float, big: Boolean, accent: Color, rail: Color, rim: Color) {
    val half = size.minDimension / 2
    val cx = size.width / 2
    val cy = size.height / 2
    val span = half * 0.72f
    val dotR = (half * 0.055f).coerceAtLeast(1f)
    for (gy in 0..3) {
        val v = gy / 3f * 2f - 1f
        val persp = 0.68f + 0.32f * ((v + 1f) * 0.5f)
        val py = cy + span * (v * 0.44f + 0.14f)
        for (gx in 0..3) {
            val u = gx / 3f * 2f - 1f
            drawCircle(rail.copy(alpha = 0.24f + 0.28f * ((v + 1f) * 0.5f)), dotR * persp, Offset(cx + span * u * persp, py))
        }
    }
    fun laserAt(time: Float): Offset {
        val a = 2f * PI.toFloat() * time
        val lx = sin(a * 4f) * 0.85f + sin(a * 6f + 0.7f) * 0.15f
        val ly = sin(a * 6f) * 0.78f + cos(a * 2f) * 0.22f
        val persp = 0.68f + 0.32f * ((ly + 1f) * 0.5f)
        return Offset(cx + span * lx * persp, cy + span * (ly * 0.44f + 0.14f))
    }
    val trailSegs = if (big) 24 else 14
    val baseStroke = (half * 0.14f).coerceAtLeast(1.5f)
    var prev = laserAt(t - 0.048f)
    for (i in 1..trailSegs) {
        val u = i.toFloat() / trailSegs
        val next = laserAt(t - 0.048f * (1f - u))
        val ink = lerp(accent, rim, u * u * 0.6f).copy(alpha = (u * u * 0.92f).coerceIn(0f, 1f))
        drawLine(ink, prev, next, strokeWidth = baseStroke * (0.28f + 0.72f * u), cap = StrokeCap.Round)
        prev = next
    }
    val headR = (half * 0.16f).coerceAtLeast(2f)
    drawCircle(accent.copy(alpha = 0.28f), headR * 1.65f, prev)
    drawCircle(accent, headR, prev)
    drawCircle(rim, headR * 0.48f, prev)
}

private fun DrawScope.drawTrefoilKnot(
    t: Float, seeds: FloatArray, pts: FloatArray, order: IntArray, count: Int,
    accent: Color, rail: Color, rim: Color,
) {
    val half = size.minDimension / 2
    val center = Offset(size.width / 2, size.height / 2)
    val radius = half * 0.66f * (1f + MARK_BREATH * sin(2f * PI.toFloat() * MARK_BREATHS * t))
    val stroke = half * 0.14f
    pose(seeds, t, pts)
    for (j in 0 until count) {
        val zj = (pts[j * 3 + 2] + pts[((j + 1) % count) * 3 + 2]) * 0.5f
        var k = j
        while (k > 0) {
            val pi = order[k - 1]
            val zp = (pts[pi * 3 + 2] + pts[((pi + 1) % count) * 3 + 2]) * 0.5f
            if (zp <= zj) break
            order[k] = pi
            k--
        }
        order[k] = j
    }
    val phase = (t * 6f) % 1f
    for (i in order) {
        val j = (i + 1) % count
        val za = pts[i * 3 + 2]; val zb = pts[j * 3 + 2]
        val near = (((za + zb) * 0.5f) + 1f) * 0.5f
        val ka = MARK_FOCAL / (MARK_FOCAL - za)
        val kb = MARK_FOCAL / (MARK_FOCAL - zb)
        val from = Offset(center.x + pts[i * 3] * radius * ka, center.y + pts[i * 3 + 1] * radius * ka)
        val to = Offset(center.x + pts[j * 3] * radius * kb, center.y + pts[j * 3 + 1] * radius * kb)
        val u = i.toFloat() / count
        val tail = minOf((phase - u + 1f) % 1f, (phase + 0.5f - u + 1f) % 1f)
        val pulse = if (tail < 0.22f) 1f - tail / 0.22f else 0f
        val heat = pulse * pulse
        val ink = lerp(
            rail.copy(alpha = 0.28f + 0.54f * near),
            lerp(accent, rim, heat * heat).copy(alpha = (MARK_BACK + (1f - MARK_BACK) * near).coerceAtLeast(0.75f)),
            heat,
        )
        drawLine(ink, from, to, strokeWidth = stroke * ((ka + kb) * 0.5f) * (0.62f + 0.38f * near) * (1f + 0.55f * heat), cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawPulseCube(
    t: Float, seeds: FloatArray, pts: FloatArray, accent: Color, rail: Color, rim: Color,
) {
    val half = size.minDimension / 2
    val center = Offset(size.width / 2, size.height / 2)
    val radius = half * 0.52f
    val stroke = (half * 0.11f).coerceAtLeast(1.3f)
    pose(seeds, t, pts)
    for ((a, b) in CUBE_EDGES) {
        val za = pts[a * 3 + 2]; val zb = pts[b * 3 + 2]
        val near = (((za + zb) * 0.5f) + 1.5f) / 3f
        val ka = MARK_FOCAL / (MARK_FOCAL - za)
        val kb = MARK_FOCAL / (MARK_FOCAL - zb)
        val from = Offset(center.x + pts[a * 3] * radius * ka, center.y + pts[a * 3 + 1] * radius * ka)
        val to = Offset(center.x + pts[b * 3] * radius * kb, center.y + pts[b * 3 + 1] * radius * kb)
        drawLine(rail.copy(alpha = (0.30f + 0.60f * near).coerceIn(0f, 1f)), from, to, strokeWidth = stroke * (0.7f + 0.4f * near), cap = StrokeCap.Round)
    }
    val beat = 0.72f + 0.28f * sin(2f * PI.toFloat() * MARK_BREATHS * t)
    val coreR = (half * 0.20f * beat).coerceAtLeast(2f)
    drawCircle(accent.copy(alpha = 0.30f), coreR * 1.6f, center)
    drawCircle(accent, coreR, center)
    drawCircle(rim, coreR * 0.45f, center)
}

private fun DrawScope.drawTokenWave(t: Float, accent: Color, rail: Color, rim: Color) {
    val tau = 2f * PI.toFloat()
    val bars = 5
    val half = size.minDimension / 2
    val cx = size.width / 2
    val cy = size.height / 2
    val spacing = size.minDimension * 0.165f
    val barW = (size.minDimension * 0.095f).coerceAtLeast(1.8f)
    val maxH = half * 0.78f
    val minH = half * 0.20f
    for (i in 0 until bars) {
        val x = cx + (i - (bars - 1) * 0.5f) * spacing
        val env = 1f - 0.18f * kotlin.math.abs(i - 2f)
        val w1 = sin(tau * (t * 10f - i * 0.19f))
        val w2 = sin(tau * (t * 5f + i * 0.31f))
        val energy = ((0.55f * w1 + 0.45f * w2) * 0.5f + 0.5f).coerceIn(0f, 1f) * env
        val h = minH + (maxH - minH) * energy
        val ink = lerp(rail.copy(alpha = 0.55f), lerp(accent, rim, energy * energy * 0.5f), (energy * 1.25f).coerceIn(0f, 1f))
        drawLine(ink, Offset(x, cy - h), Offset(x, cy + h), strokeWidth = barW, cap = StrokeCap.Round)
    }
}

/** Animated swinging hammer for running tool calls. */
@Composable
fun ToolHammerMark(size: Dp, modifier: Modifier = Modifier) {
    val p = uiPaletteOf()
    val reduced = Motion.reduced()
    val swing = if (reduced) null else rememberMarkClock(true, 680)
    Canvas(modifier.size(size).semantics { contentDescription = "Running step" }) {
        val s = swing?.value ?: 0.5f
        // Quick wind-up, crisp tap down.
        val angleDeg = if (s < 0.45f) -36f * (s / 0.45f) else -36f + 62f * ((s - 0.45f) / 0.25f).coerceAtMost(1f)
        val pivot = Offset(this.size.width * 0.34f, this.size.height * 0.78f)
        val len = this.size.minDimension * 0.58f
        val rad = Math.toRadians(angleDeg.toDouble() - 35.0)
        val headCenter = Offset(pivot.x + (cos(rad) * len).toFloat(), pivot.y + (sin(rad) * len).toFloat())
        val stroke = (this.size.minDimension * 0.12f).coerceAtLeast(1.6f)
        drawLine(Color(0xFF6E7681), pivot, headCenter, strokeWidth = stroke, cap = StrokeCap.Round)
        val perp = rad + PI / 2.0
        val hw = this.size.minDimension * 0.21f
        val h1 = Offset(headCenter.x - (cos(perp) * hw).toFloat(), headCenter.y - (sin(perp) * hw).toFloat())
        val h2 = Offset(headCenter.x + (cos(perp) * hw).toFloat(), headCenter.y + (sin(perp) * hw).toFloat())
        drawLine(p.accent, h1, h2, strokeWidth = stroke * 1.65f, cap = StrokeCap.Round)
    }
}

/**
 * The hourglass of a step that waits, in the place, the lines and the colours of [ToolHammerMark]: the sand runs, then the glass turns
 * over with a small overshoot. A full lower half turned over is a full upper half, so the loop has no seam.
 */
@Composable
fun HourglassMark(size: Dp, modifier: Modifier = Modifier) {
    val p = uiPaletteOf()
    val clock = if (Motion.reduced()) null else rememberMarkClock(true, 2400)
    val sand = remember { androidx.compose.ui.graphics.Path() }
    Canvas(modifier.size(size).semantics { contentDescription = "Waiting" }) {
        val t = clock?.value ?: (HOURGLASS_RUN / 2)
        val run = (t / HOURGLASS_RUN).coerceAtMost(1f)
        val back = ((t - HOURGLASS_RUN) / (1f - HOURGLASS_RUN)).coerceAtLeast(0f) - 1f
        val turn = 180f * (1f + 2.4f * back * back * back + 1.4f * back * back)
        val s = this.size.minDimension
        val c = center
        val stroke = (s * 0.12f).coerceAtLeast(1.6f)
        val rail = Color(0xFF6E7681)
        val slope = 0.72f // the half width of the glass at a distance from its neck
        val deep = s * 0.32f
        val level = deep * sqrt(1f - run) // both halves: the area goes with the square of the height
        fun sandBetween(a: Float, b: Float) {
            sand.rewind()
            sand.moveTo(c.x - a * slope, c.y + a); sand.lineTo(c.x + a * slope, c.y + a)
            sand.lineTo(c.x + b * slope, c.y + b); sand.lineTo(c.x - b * slope, c.y + b)
            sand.close()
            drawPath(sand, p.accent)
        }
        rotate(turn) {
            if (run < 1f) sandBetween(-level, 0f)
            if (run > 0f) sandBetween(level, deep)
            val y = s * 0.38f
            val x = y * slope
            drawLine(rail, Offset(c.x - x, c.y - y), Offset(c.x + x, c.y + y), strokeWidth = stroke * 0.8f, cap = StrokeCap.Round)
            drawLine(rail, Offset(c.x + x, c.y - y), Offset(c.x - x, c.y + y), strokeWidth = stroke * 0.8f, cap = StrokeCap.Round)
            for (side in floatArrayOf(-y, y)) drawLine(rail, Offset(c.x - x, c.y + side), Offset(c.x + x, c.y + side), strokeWidth = stroke, cap = StrokeCap.Round)
            if (run > 0f && run < 1f) drawLine(p.accent, c, Offset(c.x, c.y + deep - stroke * 0.3f), strokeWidth = stroke * 0.6f, cap = StrokeCap.Round)
        }
    }
}

/** The part of the loop of [HourglassMark] in which the sand runs. In the rest the glass turns. */
private const val HOURGLASS_RUN = 0.74f

/** Animated green checkmark that draws itself left -> corner -> right once when [animate] is true. */
@Composable
fun AnimatedCheckMark(size: Dp, color: Color, modifier: Modifier = Modifier, animate: Boolean = false) {
    val reduced = Motion.reduced()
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
    val reduced = Motion.reduced()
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
    val reduced = Motion.reduced()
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
    val reduced = Motion.reduced()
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

private fun DrawScope.drawAttentionLattice(
    t: Float, seeds: FloatArray, pts: FloatArray, accent: Color, rail: Color, rim: Color,
) {
    val half = size.minDimension / 2
    val center = Offset(size.width / 2, size.height / 2)
    val radius = half * 0.52f
    val stroke = (half * 0.085f).coerceAtLeast(1.1f)
    pose(seeds, t, pts)
    val edgePos = (t * 12f) % CUBE_EDGES.size
    val activeIdx = edgePos.toInt()
    val frac = edgePos - activeIdx
    val (aa, ab) = CUBE_EDGES[activeIdx]
    for (idx in CUBE_EDGES.indices) {
        val (a, b) = CUBE_EDGES[idx]
        val za = pts[a * 3 + 2]; val zb = pts[b * 3 + 2]
        val near = (((za + zb) * 0.5f) + 1.5f) / 3f
        val ka = MARK_FOCAL / (MARK_FOCAL - za)
        val kb = MARK_FOCAL / (MARK_FOCAL - zb)
        val from = Offset(center.x + pts[a * 3] * radius * ka, center.y + pts[a * 3 + 1] * radius * ka)
        val to = Offset(center.x + pts[b * 3] * radius * kb, center.y + pts[b * 3 + 1] * radius * kb)
        val active = idx == activeIdx
        drawLine(
            if (active) accent.copy(alpha = 0.92f) else rail.copy(alpha = (0.24f + 0.48f * near).coerceIn(0f, 1f)),
            from, to, strokeWidth = stroke * (if (active) 1.5f else 0.9f), cap = StrokeCap.Round,
        )
    }
    for (i in 0 until 8) {
        val z = pts[i * 3 + 2]
        val near = ((z + 1.5f) / 3f).coerceIn(0f, 1f)
        val k = MARK_FOCAL / (MARK_FOCAL - z)
        val pt = Offset(center.x + pts[i * 3] * radius * k, center.y + pts[i * 3 + 1] * radius * k)
        val lit = i == aa || i == ab
        drawCircle(if (lit) accent else rail.copy(alpha = 0.45f + 0.45f * near), (half * if (lit) 0.11f else 0.075f).coerceAtLeast(1.3f), pt)
    }
    val ka = MARK_FOCAL / (MARK_FOCAL - pts[aa * 3 + 2])
    val kb = MARK_FOCAL / (MARK_FOCAL - pts[ab * 3 + 2])
    val fx = center.x + pts[aa * 3] * radius * ka
    val fy = center.y + pts[aa * 3 + 1] * radius * ka
    val tx = center.x + pts[ab * 3] * radius * kb
    val ty = center.y + pts[ab * 3 + 1] * radius * kb
    val pulse = Offset(fx + (tx - fx) * frac, fy + (ty - fy) * frac)
    val hr = (half * 0.14f).coerceAtLeast(1.8f)
    drawCircle(accent.copy(alpha = 0.30f), hr * 1.6f, pulse)
    drawCircle(rim, hr * 0.55f, pulse)
}

/** The clock of every moving mark: 0 to 1 in [loopMs], at 30 fps, and it stands still while the app is not resumed. Marks sit under the blur, so each step can cost a blur. */
@Composable
internal fun rememberMarkClock(run: Boolean, loopMs: Int = MARK_LOOP_MS): androidx.compose.runtime.MutableFloatState {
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
                        clock.floatValue = (clock.floatValue + dt.toFloat() / loopMs) % 1f
                    }
                }
            }
        }
    }
    return clock
}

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

private fun yarnBallStrands(steps: Int): FloatArray {
    val out = FloatArray(YARN_TILTS.size * steps * 3)
    val tau = 2f * PI.toFloat()
    var o = 0
    for ((tiltX, tiltZ) in YARN_TILTS) {
        val cx = cos(tiltX); val sx = sin(tiltX)
        val cz = cos(tiltZ); val sz = sin(tiltZ)
        for (i in 0 until steps) {
            val u = tau * i / steps
            val x0 = cos(u); val y0 = sin(u)
            val y1 = y0 * cx; val z1 = y0 * sx
            out[o++] = x0 * cz - y1 * sz
            out[o++] = x0 * sz + y1 * cz
            out[o++] = z1
        }
    }
    return out
}

private fun trefoilKnot(n: Int): FloatArray {
    val out = FloatArray(n * 3)
    val tau = 2f * PI.toFloat()
    val norm = 1f / 3f
    for (i in 0 until n) {
        val u = tau * i / n
        out[i * 3] = (sin(u) + 2f * sin(2f * u)) * norm
        out[i * 3 + 1] = (cos(u) - 2f * cos(2f * u)) * norm
        out[i * 3 + 2] = -sin(3f * u) * 0.85f
    }
    return out
}

private fun cubeVertices(): FloatArray = floatArrayOf(
    -1f, -1f, -1f,  1f, -1f, -1f,  1f,  1f, -1f, -1f,  1f, -1f,
    -1f, -1f,  1f,  1f, -1f,  1f,  1f,  1f,  1f, -1f,  1f,  1f,
)

private val CUBE_EDGES = arrayOf(
    0 to 1, 1 to 2, 2 to 3, 3 to 0,
    4 to 5, 5 to 6, 6 to 7, 7 to 4,
    0 to 4, 1 to 5, 2 to 6, 3 to 7,
)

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
    val p = uiPaletteOf()
    val sweep = if (Motion.reduced()) null else rememberMarkClock(true, SHIMMER_MS)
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
private const val MARK_SPINS = 6f
private const val MARK_SWAYS = 3f
private const val MARK_BREATHS = 8f
private const val MARK_TILT = 0.5f
private const val MARK_SWAY = 0.35f
private const val MARK_BREATH = 0.07f
private const val MARK_STILL = 0.04f
private const val MARK_TRAIL = 0.03f
private const val MARK_SEGMENTS = 6
private const val MARK_SEGMENTS_BIG = 18
private const val MARK_TAIL = 0.35f
private const val MARK_RADIUS = 0.62f
private const val MARK_STROKE = 0.13f
private const val MARK_FOCAL = 3.2f
private const val MARK_BACK = 0.25f
private const val MARK_RIM = 0.45f
private const val MARK_EMBERS = 10
private const val MARK_EMBERS_SMALL = 7
private val MARK_BIG = 64.dp
private val MARK_SMALL = 24.dp
private val YARN_TILTS = arrayOf(
    0.45f to 0.25f,
    1.15f to -0.35f,
    -0.55f to 0.95f,
    0.85f to 1.45f,
)
private const val YARN_STEPS = 20
private const val YARN_STEPS_SMALL = 16
private const val YARN_STEPS_BIG = 32
private const val YARN_STROKE = 0.11f
private const val YARN_WIDTH_BACK = 0.58f
private const val YARN_RAIL_BACK = 0.26f
private const val YARN_RAIL_FRONT = 0.82f
private const val YARN_BATS_PER_LOOP = 6f
private const val YARN_HOP = 0.08f
private const val KNOT_STEPS = 48
private const val KNOT_STEPS_SMALL = 32
private const val KNOT_STEPS_BIG = 72
private const val SHIMMER_MS = 1800
private const val SHIMMER_BAND = 0.35f
