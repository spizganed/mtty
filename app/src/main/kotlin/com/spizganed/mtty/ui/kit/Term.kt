package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.inputmethod.InputMethodManager
import com.spizganed.mtty.term.Keys
import com.spizganed.mtty.term.TermPerf
import com.spizganed.mtty.term.TermView
import com.spizganed.mtty.term.GhosttyTerminal
import com.spizganed.mtty.term.TermCore
import com.spizganed.mtty.term.TerminalHost
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The terminal view and the session it shows. A session attaches to mttyd when the view first
 * reports its size, so tmux starts at the right size.
 */
/** How long a new terminal size must hold before tmux gets it. */
private const val RESIZE_WAIT_MS = 150L

/** Output held during a selection, at most: more ends the selection, so memory stays small. */
private const val HOLD_MAX_BYTES = 4 shl 20

private val LINK = Regex("""https?://[^\s<>"\x60]+""")

class Term(private val context: Context, private val mttyd: Mttyd) : TermView.Client {
    /**
     * The view for a Compose host. There is one terminal view. When the screen tree changes (a style switch), the new host asks for
     * it before the old host lets go: Android then throws "The specified child already has a parent". Take it from the old parent first.
     */
    fun hostView(): TermView {
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        return view
    }

    val view = TermView(context, this)
    val ctrl = MutableStateFlow(false)
    /** True while the search bar of the terminal is open (TermFind.kt). */
    val finding = MutableStateFlow(false)
    val alt = MutableStateFlow(false)
    val shift = MutableStateFlow(false)


    /** The scroll state of the view's own history (rows up from the bottom, history size). A PTY host session scrolls here, not in tmux. */
    val localScroll = MutableStateFlow(0 to 0)
    fun scrollTo(rows: Int) = view.scrollTo(rows)

    private var terminal: TermCore? = null

    /** The output that arrived during a selection (see [onSelectionEnd]). */
    private val held = java.io.ByteArrayOutputStream()
    private class ByteQueue : java.io.ByteArrayOutputStream(8192) {
        fun buffer(): ByteArray = buf
        fun length(): Int = count
    }
    private val pendingLock = Any()
    private var incoming = ByteQueue()
    private var draining = ByteQueue()
    private var frameScheduled = false
    private val choreographer = android.view.Choreographer.getInstance()
    private val frameCallback = android.view.Choreographer.FrameCallback {
        val batch: ByteQueue
        synchronized(pendingLock) {
            frameScheduled = false
            if (incoming.length() == 0) return@FrameCallback
            batch = incoming
            incoming = draining
            draining = batch
            incoming.reset()
        }
        val len = batch.length()
        val buf = batch.buffer()
        val t = terminal
        if (view.hasSelection && t != null) {
            held.write(buf, 0, len)
            if (held.size() > HOLD_MAX_BYTES) view.clearSelection()
        } else if (t != null) {
            val t0 = if (TermPerf.enabled) System.nanoTime() else 0L
            t.feed(buf, 0, len)
            view.onScreenUpdated()
            if (TermPerf.enabled) TermPerf.parse(System.nanoTime() - t0, len)
        }
        batch.reset()
        if (batch.buffer().size > 256 * 1024) {
            synchronized(pendingLock) { draining = ByteQueue() }
        }
    }
    private var name: String? = null
    private var attached: String? = null
    private val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    private val minSize = sp(context, 8f)
    private val maxSize = sp(context, 28f)
    /** The last zoom stays for every session and every start of the app, until the user pinches again. */
    private var textSize = prefs.getInt("term_text_size", sp(context, 15f)).coerceIn(minSize, maxSize)

    /** True when a pinch must not change the zoom. The chip in the terminal sets it ([zoomStamp] shows the chip). */
    val zoomLocked = MutableStateFlow(prefs.getBoolean("term_zoom_locked", false))
    /** The time of the last pinch (also a pinch that the lock ignored): the chip shows for a few seconds after it. */
    val zoomStamp = MutableStateFlow(0L)
    fun lockZoom(on: Boolean) { zoomLocked.value = on; prefs.edit().putBoolean("term_zoom_locked", on).apply(); zoomStamp.value = System.currentTimeMillis() }
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    private val host = object : TerminalHost {
        override fun write(text: String) = mttyd.keys(text.toByteArray())
        override fun clipboard(text: String) = clip(text)
        override fun colorsChanged() = view.invalidateAll()
    }

    /** The byte sink that this terminal set on the link: [release] removes only its own. */
    private var sink: ((ByteArray) -> Unit)? = null

    init {
        // The default font at once, so the first layout measures the cells of the right font. MainActivity sets the pick.
        Fonts.faces(context, Fonts.picked)?.let { view.setFaces(it.regular, it.bold) } ?: view.setTypeface(Typeface.MONOSPACE)
        view.setTextSize(textSize)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.contentDescription = "Terminal"
        view.onScroll = { rows, history -> localScroll.value = rows to history }
        val feed: (ByteArray) -> Unit = { bytes ->
            if (bytes.isNotEmpty()) {
                val schedule: Boolean
                synchronized(pendingLock) {
                    incoming.write(bytes)
                    schedule = !frameScheduled
                    if (schedule) frameScheduled = true
                }
                if (schedule) choreographer.postFrameCallback(frameCallback)
            }
        }
        sink = feed
        mttyd.onBytes = feed
    }


    /** Lets go of the link and the native terminal. A bubble calls it when it closes: its link lives on for a while. */
    fun release() {
        if (mttyd.onBytes === sink) mttyd.onBytes = {}
        sink = null
        choreographer.removeFrameCallback(frameCallback)
        synchronized(pendingLock) { incoming.reset(); frameScheduled = false }
        (terminal as? GhosttyTerminal)?.close()
        terminal = null
        view.terminal = null
    }

    /** Shows the named session. Call again after a reconnect. */
    fun show(name: String) {
        this.name = name
        held.reset()
        choreographer.removeFrameCallback(frameCallback)
        synchronized(pendingLock) { incoming.reset(); frameScheduled = false }
        attached = null
        (terminal as? GhosttyTerminal)?.close()
        val cols = maxOf(view.columns, 2)
        val rows = maxOf(view.rows, 1)
        val t: TermCore = GhosttyTerminal(cols, rows, 2000, host)
        terminal = t
        view.terminal = t
        if (view.columns > 0) onResize(view.columns, view.rows)
    }

    /** Hides the keyboard when the terminal has it, and takes the focus away. */
    fun hideKeyboard() {
        if (!view.hasFocus()) return
        view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }

    /** Types a key combo of the keys row ("ctrl+shift+t"), with the latched Ctrl, Alt and Shift, encoded for the key modes of the program. */
    fun combo(combo: String) {
        val t = terminal ?: return
        Combo.encode(t, combo, latchedModifiers())?.let { mttyd.keys(it.toByteArray()); view.scrollToBottom(); onTyped() }
    }

    /** Sends bytes as if typed. Ctrl, Alt and Shift stay latched for the next typed key only. */
    /** Keys of the tray: the view goes to the live end, as for a key of the keyboard. */
    fun type(bytes: ByteArray) { mttyd.keys(bytes); view.scrollToBottom() }

    private fun sp(context: Context, v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics).toInt()

    // TermView.Client

    private var pending: Pair<Int, Int>? = null
    private val resizeLater = Runnable { pending?.let { (c, r) -> pending = null; resize(c, r) } }

    /**
     * The first size attaches at once. A later size waits until the view keeps it for [RESIZE_WAIT_MS]: a layout
     * that animates sends many sizes, and each resize makes tmux redraw the whole screen.
     */
    override fun onResize(columns: Int, rows: Int) {
        val n = name ?: return
        view.removeCallbacks(resizeLater)
        if (attached != n) { pending = null; resize(columns, rows); return }
        pending = columns to rows
        view.postDelayed(resizeLater, RESIZE_WAIT_MS)
    }

    private fun resize(columns: Int, rows: Int) {
        val t = terminal ?: return
        val n = name ?: return
        t.resize(columns, rows)
        t.cellWidth = view.cellWidth.toInt()
        t.cellHeight = view.cellHeight
        view.invalidateAll()
        if (attached == n) {
            mttyd.send("resize", "cols" to columns, "rows" to rows)
        } else {
            attached = n
            mttyd.send("attach", "session" to n, "cols" to columns, "rows" to rows)
        }
    }

    override fun write(text: String) = mttyd.keys(text.toByteArray())

    override fun zoomSize(scale: Float): Int {
        zoomStamp.value = System.currentTimeMillis()
        return if (zoomLocked.value) textSize else (textSize * scale).toInt().coerceIn(minSize, maxSize)
    }

    override fun zoomTo(px: Int) {
        if (!zoomLocked.value) setSize(px)
    }

    /** The A- and A+ buttons: [step] is -1 or 1, for 2 sp. The lock only stops a pinch. */
    fun zoomBy(step: Int) = setSize(textSize + sp(context, 2f) * step)

    private fun setSize(px: Int) {
        textSize = px.coerceIn(minSize, maxSize)
        view.setTextSize(textSize)
        prefs.edit().putInt("term_text_size", textSize).apply()
    }

    override fun onTap(column: Int, row: Int) {
        // A tap on a link opens it in the browser. Any other tap brings up the keyboard.
        linkAt(column, row)?.let {
            openLink(view.context, it)
            return
        }
        // A tap leaves the scroll-back (tmux copy mode): in it, the keys would go to tmux, not to the program.
        mttyd.send("scroll-end")
        view.requestFocus()
        if (!onTestDisplay(view)) view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    /**
     * The link at the cell, or null. A link that wraps over several rows counts as one: the rows that continue
     * each other are joined, and the cell is turned into an offset in the joined text.
     */
    private fun linkAt(col: Int, row: Int): String? {
        val t = terminal ?: return null
        // An OSC 8 hyperlink from the program comes first. Only web links: output must not fire tel:, file: or intent: links.
        t.row(row).linkAt(col).takeIf { it != 0 }?.let { id ->
            t.hyperlink(id)?.takeIf { it.trim().lowercase(java.util.Locale.ROOT).let { u -> u.startsWith("http://") || u.startsWith("https://") } }?.let { return it }
        }
        val columns = t.columns
        // tmux redraws long lines without the wrap flag: a row that is full to the last column also continues.
        fun continues(r: Int) = t.row(r).wrapped || t.row(r).usedColumns() >= columns
        var first = row
        while (first > -t.historySize && continues(first - 1)) first--
        var last = row
        while (last < t.rows - 1 && continues(last)) last++
        // Join the rows with no newlines.
        val text = StringBuilder()
        var at = 0 // the place of the tap in the text: a wide character takes two cells and one place
        for (r in first..last) { if (r == row) at = text.length + t.row(r).text(0, col).length; t.row(r).text(out = text) }
        return LINK.findAll(text).firstOrNull { at in it.range }?.value?.trimEnd('.', ',', ')', ';', ':', '\'', '"')
    }

    override fun onLongPress(column: Int, row: Int): Boolean {
        // A long press on a link copies it. Elsewhere the press starts the text selection.
        val link = linkAt(column, row) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("Link", link))
        view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        android.widget.Toast.makeText(view.context, "Link copied", android.widget.Toast.LENGTH_SHORT).show()
        return true
    }

    override fun latchedModifiers(): Int = (if (ctrl.value) Keys.CTRL else 0) or (if (alt.value) Keys.ALT else 0) or (if (shift.value) Keys.SHIFT else 0)

    override fun onTyped() {
        ctrl.value = false
        alt.value = false
        shift.value = false
    }

    override fun copy(text: String) = clip(text)

    /** Android refuses a text of about 1 MB with an exception: a program in the terminal must not end the app with one (OSC 52). */
    private fun clip(text: String) { Logs.tryLog("term", "copy of ${text.length} characters") { clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text)) } }

    override fun copyOneLineLabel(): String = context.getString(R.string.copy_one_line)

    override fun onSelectionEnd() {
        if (held.size() == 0) return
        val bytes = held.toByteArray()
        held.reset()
        terminal?.feed(bytes)
        view.onScreenUpdated()
    }

    override fun paste() {
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(view.context)?.toString() ?: return
        terminal?.paste(text)
    }
}
