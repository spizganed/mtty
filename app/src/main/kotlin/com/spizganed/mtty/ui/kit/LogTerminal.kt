package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import com.spizganed.mtty.term.TermView
import com.spizganed.mtty.term.GhosttyTerminal
import com.spizganed.mtty.term.TerminalHost

/**
 * A read-only terminal window for the output of a job (an install, an update). It is a real terminal: colors, progress
 * bars that redraw one line, and the newest line always at the bottom. Touch scrolls the history; nothing goes to a program.
 * Hold a word to select text, then Copy. A touch that starts in the window belongs to it: the page around it does not scroll.
 */
internal class LogTerm(context: Context) : TermView.Client {
    val view = TermView(context, this)
    private var terminal: GhosttyTerminal? = null
    private var pending = ""
    private val textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics).toInt()

    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    init {
        @SuppressLint("ClickableViewAccessibility")
        view.setOnTouchListener { v, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
        Fonts.faces(context, Fonts.picked)?.let { view.setFaces(it.regular, it.bold) } ?: view.setTypeface(Typeface.MONOSPACE)
        view.setTextSize(textSize)
    }

    private var shown: List<String> = emptyList()

    /** Shows [lines]. A log that only grew gets its new lines: a scroll back or a selection stays. Else the terminal is cleared first. */
    fun show(lines: List<String>) {
        val fresh = grownBy(shown, lines)
        shown = lines
        val t = terminal
        if (t == null || fresh == null) {
            pending = "\u001bc" + lines.joinToString("\r\n")
            if (t == null) return
        }
        if (fresh != null) {
            if (fresh.isEmpty()) return
            t.feed(fresh.joinToString("") { "\r\n$it" }.toByteArray())
        } else {
            t.feed(pending.toByteArray())
        }
        view.onScreenUpdated()
    }

    override fun onResize(columns: Int, rows: Int) {
        val t = terminal
        if (t == null) {
            terminal = GhosttyTerminal(columns, rows, 2000, object : TerminalHost {}).also { view.terminal = it; it.feed(pending.toByteArray()) }
        } else t.resize(columns, rows)
        view.onScreenUpdated()
    }

    /** Frees the native terminal. Call when the window leaves the screen. */
    fun close() { view.terminal = null; terminal?.close(); terminal = null }

    override fun write(text: String) {}
    override fun onTap(column: Int, row: Int) {}
    override fun onLongPress(column: Int, row: Int) = false
    override fun zoomSize(scale: Float) = textSize
    override fun zoomTo(px: Int) {}
    override fun latchedModifiers() = 0
    override fun onTyped() {}
    override fun copy(text: String) = clipboard.setPrimaryClip(ClipData.newPlainText("log", text))
    override fun paste() {}
    override fun copyOneLineLabel(): String = view.context.getString(R.string.copy_one_line)
    override fun canPaste() = false
    override fun onSelectionEnd() {}
}

/** The lines that [new] has after [old], also when the first lines of [old] left it (a log keeps its newest lines). Null: another text. */
internal fun grownBy(old: List<String>, new: List<String>): List<String>? {
    if (old.isEmpty() || new.isEmpty()) return null
    for (from in old.indices) {
        val kept = old.size - from
        if (kept <= new.size && old[from] == new[0] && old.subList(from, old.size) == new.subList(0, kept)) return new.subList(kept, new.size)
    }
    return null
}
