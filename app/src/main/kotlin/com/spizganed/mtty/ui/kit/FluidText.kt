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
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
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

/** The signs of Markdown that go from the text when their pair comes. */
private const val SIGNS = "*_`~[](#>|"

/**
 * Where the letters start that [new] has and [old] had not, for a text that grows at its end. Signs of Markdown that went
 * ("**bol" to "bold") are no new letters. A text with other words has only its extra length as new, so nothing on screen moves twice.
 */
internal fun grownFrom(old: String, new: String): Int {
    var at = 0
    for (c in old) {
        if (at < new.length && c == new[at]) at++
        else if (c !in SIGNS) return minOf(old.length, new.length)
    }
    return at
}

/** The letters of a text that rise in, for [FluidText] and [RisingText]. Each frame draws the text again for them only, never the whole text in a layer. */
internal class RisingLetters(private val ms: Int) {
    private class Part(var from: Int, var to: Int) {
        var age = 0f
        var path: Path? = null
    }
    private val parts = ArrayDeque<Part>()
    private var cachedLayout: TextLayoutResult? = null
    private val fresh = Path()
    val moving get() = parts.isNotEmpty()

    fun add(from: Int, to: Int) {
        if (from < to) parts.addLast(Part(from, to))
        while (parts.size > MOST) parts.removeFirst()
    }
    fun drop(range: IntRange) { parts.removeAll { it.to > range.first && it.from <= range.last } }
    /** The letters from [from] on moved [by] places in the text. */
    fun move(from: Int, by: Int) {
        if (by == 0) return
        parts.forEach {
            if (it.from >= from) {
                it.from = maxOf(0, it.from + by)
                it.to += by
                it.path = null
            }
        }
    }
    fun step(dt: Float) {
        parts.forEach { it.age += dt * 1000 / ms }
        parts.removeAll { it.age >= 1f }
    }

    fun draw(scope: ContentDrawScope, layout: TextLayoutResult?, color: Color = Color.Unspecified) = with(scope) {
        val l = layout ?: return@with drawContent()
        val length = l.layoutInput.text.length
        if (cachedLayout !== l) {
            cachedLayout = l
            parts.forEach { it.path = null }
        }
        var any = false
        fresh.rewind()
        for (part in parts) {
            if (part.from < part.to && part.to <= length) {
                val p = part.path ?: l.getPathForRange(part.from, part.to).also { part.path = it }
                fresh.addPath(p)
                any = true
            }
        }
        if (!any) return@with drawContent()
        clipPath(fresh, ClipOp.Difference) { this@with.drawContent() }
        val risePx = UiMotion.lettersRise.toPx()
        for (part in parts) {
            val path = part.path
            if (path != null && part.from < part.to && part.to <= length) {
                val e = UiMotion.riseEase(part.age)
                translate(0f, (1f - e) * risePx) {
                    clipPath(path) { drawText(l, color = color, alpha = e) }
                }
            }
        }
    }

    companion object {
        const val MOST = 12
        /** The seconds since the last frame, at the speed of the chat. The first frame after a rest counts as a short one. */
        fun since(last: Long, now: Long) = ((now - last) / 1e9f).let { if (it !in 0f..0.05f) 0.008f else it } * AppTheme.chatSpeed
    }
}

/**
 * A text on screen that grows at its end: its new letters rise in. It only draws; selection, links and TalkBack see the plain text.
 * [fresh]: the first letters rise too (a new block of a reply that streams). Else the text that is there first does not move.
 */
@Stable
internal class RisingText(private val fresh: Boolean = false) {
    private val letters = RisingLetters(Motion.FADE_IN)
    private var layout: TextLayoutResult? = null
    private var turns = 0
    private var wake by mutableIntStateOf(0)
    private var frame by mutableLongStateOf(0L)

    fun laidOut(now: TextLayoutResult) {
        val old = layout?.layoutInput?.text?.text ?: if (fresh) "" else null
        layout = now
        val new = now.layoutInput.text.text
        if (old == null || old == new) return
        val from = grownFrom(old, new)
        letters.move(0, from - old.length)
        letters.add(from, new.length)
        wake = ++turns // no read: this runs in the layout
    }

    fun draw(scope: ContentDrawScope, color: Color = Color.Unspecified) { frame; letters.draw(scope, layout, color) }

    /** Asks for frames only while letters rise. */
    suspend fun run() = snapshotFlow { wake }.collect {
        var last = 0L
        while (letters.moving) withFrameNanos { letters.step(RisingLetters.since(last, it)); last = it; frame = it }
    }
}

/** Null with Calm motion or the animations of the system off. */
@Composable
internal fun rememberRisingText(): RisingText? { val s = remember { RisingText() }; return s.takeIf { !Motion.reduced() } }

/** Goes last, on the text itself. The text gives its layout to [RisingText.laidOut]. */
@Composable
internal fun Modifier.risingText(s: RisingText?, color: Color = Color.Unspecified): Modifier {
    if (s == null) return this
    LaunchedEffect(s) { s.run() }
    return graphicsLayer {}.drawWithContent { s.draw(this, color) }
}

/**
 * The [RisingText] of each block of one reply on screen, by its place in the reply. A block keeps it when it is complete and when the
 * final reply takes over, so its last letters finish their rise. The blocks that were there first do not move.
 */
@Stable
internal class RisingBlocks {
    private val all = HashMap<Int, RisingText>()
    var started = false
    fun of(place: Int, live: Boolean): RisingText? = if (live) all.getOrPut(place) { RisingText(fresh = started) } else all[place]
}

/**
 * A text field that moves: new letters rise in, deleted ones fade, a message that was sent lifts off, and the cursor glides
 * ([GlideCursor], as in the terminal) and fades in place of a blink. It only draws: the field keeps its text, its keyboard and its handles.
 * The field must not scroll itself (put it in a box that scrolls), so a place in the text is a place on screen.
 */
@Stable
internal class FluidText {
    private class Ghost(val layout: TextLayoutResult, val from: Int, val to: Int, val sent: Boolean) { var age = 0f }

    private var layout: TextLayoutResult? = null
    private val letters = RisingLetters(UiMotion.LETTERS_MS)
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
        letters.drop(e.removed)
        letters.move(e.removed.first, grew)
        letters.add(e.added.first, e.added.last + 1)
        if (!e.removed.isEmpty()) ghosts.addLast(Ghost(before, e.removed.first, e.removed.last + 1, sent = new.isEmpty() && old.length > 1))
        while (ghosts.size > RisingLetters.MOST) ghosts.removeFirst()
        wake++
    }

    fun place(selection: TextRange): Rect? {
        val l = layout ?: return null
        return l.getCursorRect(selection.end.coerceIn(0, l.layoutInput.text.length))
    }

    /** One frame. True while something moves. */
    fun step(now: Long, selection: TextRange): Boolean {
        val dt = RisingLetters.since(last, now)
        last = now
        letters.step(dt)
        ghosts.forEach { it.age += dt / if (it.sent) UiMotion.ROW_MS / 1000f else FADE_S }
        ghosts.removeAll { it.age >= 1f }
        val at = place(selection)
        val moves = at != null && cursor.step(at.left, at.top, dt)
        frame = now
        return moves || letters.moving || ghosts.isNotEmpty()
    }

    fun draw(scope: ContentDrawScope, selection: TextRange, color: Color) = with(scope) {
        frame
        letters.draw(scope, layout)
        ghosts.forEach { g ->
            val e = UiMotion.riseEase(g.age)
            translate(0f, -e * (if (g.sent) UiMotion.rowRise else UiMotion.lettersRise).toPx()) { clipPath(g.layout.getPathForRange(g.from, g.to)) { drawText(g.layout, alpha = 1f - e) } }
        }
        val at = place(selection)
        if (focused && selection.collapsed && at != null) {
            val w = 2.dp.toPx()
            val trim = at.height * 0.08f
            drawRoundRect(color, Offset(cursor.left - w / 2, cursor.top + trim), Size(w + cursor.stretch, at.height - 2 * trim), CornerRadius(w / 2), alpha = blink.value)
        }
    }

    private companion object { const val FADE_S = 0.12f }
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
    return onFocusChanged { s.focused = it.isFocused }.graphicsLayer {}.drawWithContent { s.draw(this, selection, color) }
}

private const val BLINK_ON_MS = 560L
private const val BLINK_OFF_MS = 260L
private const val BLINK_FADE_MS = 170
