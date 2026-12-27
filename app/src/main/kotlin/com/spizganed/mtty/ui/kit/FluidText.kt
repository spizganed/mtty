package com.spizganed.mtty.ui.kit

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import com.spizganed.mtty.Motion
import com.spizganed.mtty.term.GlideCursor
import kotlinx.coroutines.delay

/** What an edit did: [removed] of the old text went, and [added] of the new text came. */
internal data class TextEdit(val removed: IntRange, val added: IntRange)

/** The one place where [old] and [new] differ. */
internal fun textEdit(old: String, new: String): TextEdit {
    val most = minOf(old.length, new.length)
    var head = 0
    while (head < most && old[head] == new[head]) head++
    var tail = 0
    while (tail < most - head && old[old.length - 1 - tail] == new[new.length - 1 - tail]) tail++
    return TextEdit(head until old.length - tail, head until new.length - tail)
}

/**
 * A text field that moves: new letters rise in, deleted ones fade, a message that was sent lifts off, and the cursor glides
 * ([GlideCursor], as in the terminal) and fades in place of a blink. It only draws: the field keeps its text, its keyboard and its handles.
 * The field must not scroll itself (put it in a box that scrolls), so a place in the text is a place on screen.
 */
@Stable
internal class FluidText {
    private class Part(var from: Int, var to: Int) { var age = 0f }
    private class Ghost(val layout: TextLayoutResult, val from: Int, val to: Int, val sent: Boolean) { var age = 0f }

    private var layout: TextLayoutResult? = null
    private val parts = ArrayDeque<Part>()
    private val ghosts = ArrayDeque<Ghost>()
    val cursor = GlideCursor()
    /** Goes up when something has to move. */
    var wake by mutableIntStateOf(0)
    var frame by mutableLongStateOf(0L)
    var focused by mutableStateOf(false)
    val blink = Animatable(1f)
    private var last = 0L

    fun laidOut(now: TextLayoutResult) {
        val before = layout
        layout = now
        val old = before?.layoutInput?.text?.text ?: return cursor.lift()
        val new = now.layoutInput.text.text
        if (old == new) { if (before.size != now.size) wake++; return }
        val e = textEdit(old, new)
        val grew = e.added.count() - e.removed.count()
        // The letters that still rise move along with the text before them.
        parts.removeAll { it.to > e.removed.first && it.from <= e.removed.last }
        parts.forEach { if (it.from >= e.removed.first) { it.from += grew; it.to += grew } }
        if (!e.added.isEmpty()) parts.addLast(Part(e.added.first, e.added.last + 1))
        if (!e.removed.isEmpty()) ghosts.addLast(Ghost(before, e.removed.first, e.removed.last + 1, sent = new.isEmpty() && old.length > 1))
        while (parts.size > MOST) parts.removeFirst()
        while (ghosts.size > MOST) ghosts.removeFirst()
        wake++
    }

    fun place(selection: TextRange): Rect? {
        val l = layout ?: return null
        return l.getCursorRect(selection.end.coerceIn(0, l.layoutInput.text.length))
    }

    /** One frame. True while something moves. */
    fun step(now: Long, selection: TextRange): Boolean {
        val dt = ((now - last) / 1e9f).let { if (it !in 0f..0.05f) 0.008f else it }
        last = now
        parts.forEach { it.age += dt / RISE_S }
        ghosts.forEach { it.age += dt / if (it.sent) SENT_S else FADE_S }
        parts.removeAll { it.age >= 1f }
        ghosts.removeAll { it.age >= 1f }
        val at = place(selection)
        val moves = at != null && cursor.step(at.left, at.top, dt)
        frame = now
        return moves || parts.isNotEmpty() || ghosts.isNotEmpty()
    }

    fun draw(scope: androidx.compose.ui.graphics.drawscope.ContentDrawScope, selection: TextRange, color: Color) = with(scope) {
        frame
        val l = layout
        val length = l?.layoutInput?.text?.length ?: 0
        val rising = parts.filter { it.to <= length }.map { it to l!!.getPathForRange(it.from, it.to) }
        if (rising.isEmpty()) drawContent()
        else {
            val fresh = Path().apply { rising.forEach { addPath(it.second) } }
            clipPath(fresh, ClipOp.Difference) { this@with.drawContent() }
            rising.forEach { (part, path) ->
                val e = ease(part.age)
                translate(0f, (1f - e) * RISE.toPx()) {
                    clipPath(path) {
                        drawIntoCanvas { it.saveLayer(path.getBounds(), Paint().apply { alpha = e }) }
                        this@with.drawContent()
                        drawIntoCanvas { it.restore() }
                    }
                }
            }
        }
        ghosts.forEach { g ->
            val e = ease(g.age)
            translate(0f, -e * (if (g.sent) LIFT else RISE).toPx()) { clipPath(g.layout.getPathForRange(g.from, g.to)) { drawText(g.layout, alpha = 1f - e) } }
        }
        val at = place(selection)
        if (focused && selection.collapsed && at != null) {
            val w = 2.dp.toPx()
            val trim = at.height * 0.08f
            drawRoundRect(color, Offset(cursor.left - w / 2, cursor.top + trim), Size(w + cursor.stretch, at.height - 2 * trim), CornerRadius(w / 2), alpha = blink.value)
        }
    }

    private fun ease(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it * it }

    private companion object {
        const val MOST = 12
        const val RISE_S = 0.16f
        const val FADE_S = 0.12f
        const val SENT_S = 0.22f
        val RISE = 5.dp
        val LIFT = 18.dp
    }
}

/** Null with Calm motion or the animations of the system off: the field is then the plain one. */
@Composable
internal fun rememberFluidText(): FluidText? { val s = remember { FluidText() }; return s.takeIf { !Motion.reduced() } }

@Composable
internal fun Modifier.fluidText(s: FluidText?, selection: TextRange, color: Color): Modifier {
    if (s == null) return this
    LaunchedEffect(s.wake, selection) {
        var on = true
        while (on) withFrameNanos { on = s.step(it, selection) }
    }
    // The blink as a fade. Each edit and each move of the cursor starts it again with the cursor on.
    LaunchedEffect(s.wake, selection, s.focused) {
        s.blink.snapTo(1f)
        while (s.focused) {
            delay(BLINK_ON_MS)
            s.blink.animateTo(0f, tween(BLINK_FADE_MS))
            delay(BLINK_OFF_MS)
            s.blink.animateTo(1f, tween(BLINK_FADE_MS))
        }
    }
    return onFocusChanged { s.focused = it.isFocused }.drawWithContent { s.draw(this, selection, color) }
}

private const val BLINK_ON_MS = 560L
private const val BLINK_OFF_MS = 260L
private const val BLINK_FADE_MS = 170
