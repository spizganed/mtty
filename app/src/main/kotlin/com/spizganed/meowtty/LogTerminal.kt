package com.spizganed.meowtty

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import com.spizganed.meowtty.term.TermView
import com.spizganed.meowtty.term.GhosttyTerminal
import com.spizganed.meowtty.term.TerminalHost

/**
 * A read-only terminal window for the output of a job (an install, an update). It is a real terminal: colors, progress
 * bars that redraw one line, and the newest line always at the bottom. Touch scrolls the history; nothing goes to a program.
 */
internal class LogTerm(context: Context) : TermView.Client {
    val view = TermView(context, this)
    private var terminal: GhosttyTerminal? = null
    private var pending = ""
    private val textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics).toInt()

    init {
        Fonts.faces(context, Fonts.picked)?.let { view.setFaces(it.regular, it.bold) } ?: view.setTypeface(Typeface.MONOSPACE)
        view.setTextSize(textSize)
    }

    /** Shows [lines] from the top: the terminal is cleared first, so the window always matches the list. */
    fun show(lines: List<String>) {
        pending = "\u001bc" + lines.joinToString("\r\n")
        val t = terminal ?: return
        t.feed(pending.toByteArray())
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
    fun close() { terminal?.close(); terminal = null }

    override fun write(text: String) {}
    override fun onTap(column: Int, row: Int) {}
    override fun onLongPress(column: Int, row: Int) = false
    override fun zoomSize(scale: Float) = textSize
    override fun zoomTo(px: Int) {}
    override fun latchedModifiers() = 0
    override fun onTyped() {}
    override fun copy(text: String) {}
    override fun paste() {}
    override fun copyOneLineLabel() = ""
    override fun onSelectionEnd() {}
}
