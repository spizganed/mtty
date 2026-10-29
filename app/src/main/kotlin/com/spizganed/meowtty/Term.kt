package com.spizganed.meowtty

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.RemoteSession
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The terminal view and the session it shows. A session attaches to agentd when the view first
 * reports its size, so tmux starts at the right size.
 */
private val LINK = Regex("""https?://[^\s<>"\x60]+""")

class Term(context: Context, private val agentd: Agentd) : TerminalViewClient, TerminalSessionClient {
    val view = TerminalView(context, null)
    val ctrl = MutableStateFlow(false)
    val alt = MutableStateFlow(false)

    /** True: the keyboard shows suggestions and corrects words (the user's choice in Settings). */
    var suggestions = false
        set(on) {
            field = on
            // The keyboard reads the input type again.
            view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(view)
        }

    private var session: RemoteSession? = null
    private var attached: String? = null
    private var textSize = sp(context, 13f)
    private val minSize = sp(context, 8f)
    private val maxSize = sp(context, 28f)
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    init {
        view.setTerminalViewClient(this)
        view.setTextSize(textSize)
        view.setTypeface(Typeface.MONOSPACE)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        agentd.onBytes = { session?.feed(it) }
    }

    /** Shows the named session. Call again after a reconnect. */
    fun show(name: String) {
        attached = null
        val s = RemoteSession(2000, this, object : RemoteSession.Sink {
            override fun keys(data: ByteArray) = agentd.keys(data)
            override fun resize(columns: Int, rows: Int) {
                if (attached == name) {
                    agentd.send("resize", "cols" to columns, "rows" to rows)
                } else {
                    attached = name
                    agentd.send("attach", "session" to name, "cols" to columns, "rows" to rows)
                }
            }
        })
        session = s
        view.attachSession(s)
        // A view that already has a size does not call updateSize on attach.
        view.post { view.updateSize() }
    }

    /** Sends bytes as if typed. Ctrl and Alt stay latched for the next typed key only. */
    fun type(bytes: ByteArray) = agentd.keys(bytes)

    private fun sp(context: Context, v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics).toInt()

    // TerminalViewClient

    override fun onScale(scale: Float): Float {
        if (scale < 0.9f || scale > 1.1f) {
            textSize = (textSize * scale).toInt().coerceIn(minSize, maxSize)
            view.setTextSize(textSize)
            return 1f
        }
        return scale
    }

    override fun onSingleTapUp(e: MotionEvent) {
        // A tap on a link opens it in the browser. Any other tap brings up the keyboard.
        linkAt(e)?.let {
            runCatching { view.context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(it)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        view.requestFocus()
        view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    /**
     * The link under a touch, or null. A link that wraps over several rows counts as one: the rows that continue
     * each other are joined, and the touch is turned into an offset in the joined text.
     */
    private fun linkAt(e: MotionEvent): String? {
        val emulator = view.mEmulator ?: return null
        val (col, row) = view.getColumnAndRow(e, true).let { it[0] to it[1] }
        val screen = emulator.screen
        val columns = emulator.mColumns
        // tmux redraws long lines without the wrap flag: a row that is full to the last column also continues.
        fun continues(r: Int) = screen.getLineWrap(r) || screen.getSelectedText(0, r, columns, r, false).length >= columns
        var first = row
        while (first > -screen.activeTranscriptRows && continues(first - 1)) first--
        var last = row
        while (last < emulator.mRows - 1 && continues(last)) last++
        val text = screen.getSelectedText(0, first, columns, last, true, true) // the end row counts too; full rows join without a newline
        val at = (row - first) * columns + col
        return LINK.findAll(text).firstOrNull { at in it.range }?.value?.trimEnd('.', ',', ')', ';', ':', '\'', '"')
    }

    override fun onLongPress(event: MotionEvent): Boolean {
        // A long press on a link copies it. Elsewhere the press starts the text selection.
        val link = linkAt(event) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("Link", link))
        view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        android.widget.Toast.makeText(view.context, "Link copied", android.widget.Toast.LENGTH_SHORT).show()
        return true
    }

    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = !suggestions
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
    override fun readControlKey() = ctrl.value
    override fun readAltKey() = alt.value
    override fun readShiftKey() = false
    override fun readFnKey() = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
        ctrl.value = false
        alt.value = false
        return false
    }

    override fun onEmulatorSet() {}

    // TerminalSessionClient

    override fun onTextChanged(changedSession: TerminalSession) = view.onScreenUpdated()
    override fun onTitleChanged(changedSession: TerminalSession) {}
    override fun onSessionFinished(finishedSession: TerminalSession) {}

    override fun onCopyTextToClipboard(session: TerminalSession, text: String) =
        clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))

    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(view.context)?.toString() ?: return
        session?.emulator?.paste(text)
    }

    override fun onBell(session: TerminalSession) {}
    override fun onColorsChanged(session: TerminalSession) {}
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = null

    override fun logError(tag: String, message: String) { Log.e(tag, message) }
    override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
    override fun logInfo(tag: String, message: String) {}
    override fun logDebug(tag: String, message: String) {}
    override fun logVerbose(tag: String, message: String) {}
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { Log.e(tag, message, e) }
    override fun logStackTrace(tag: String, e: Exception) { Log.e(tag, "error", e) }
}
