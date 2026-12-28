package com.spizganed.mtty.ui.settings

import android.content.Context
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Height
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.spizganed.mtty.KeysTray
import com.spizganed.mtty.term.GhosttyTerminal
import com.spizganed.mtty.term.TermView
import com.spizganed.mtty.ui.kit.*

/** Settings, Terminal: a real terminal on top, then the text, the behavior, the keys and the shell. Each open terminal follows a change at once ([TermPrefs]). */
@Composable
internal fun TerminalSettings(launch: LaunchPrefs, shells: List<String>, onKeys: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    @Composable fun toggle(title: String, key: String, default: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, info: String? = null) =
        UiToggleRow(title, null, rememberPref(prefs, key) { it.getBoolean(key, default) }, icon = icon, info = info) { prefs.edit().putBoolean(key, it).apply() }
    TermPreview(rememberPref(prefs, TermPrefs.SIZE) { TermPrefs.px(context, it) })
    Spacer(Modifier.height(UiTokens.margin))
    UiGroup(header = "Text") {
        row { TermSizeRow(prefs) }
        row { toggle("Lock zoom", TermPrefs.ZOOM_LOCK, false, UiIcons.Lock, "Two fingers in the terminal make the text larger or smaller. With the lock on, only the buttons change the size.") }
        row { toggle("Blinking cursor", TermPrefs.BLINK, true, UiIcons.Terminal, "On, the cursor always blinks, so it is easy to find. Off, it blinks only when a program asks for it.") }
    }
    UiGroup(header = "Behavior") {
        row {
            val rows = rememberPref(prefs, TermPrefs.HISTORY) { it.getInt(TermPrefs.HISTORY, TermPrefs.HISTORY_ROWS) }
            UiChoiceRow(
                "Scroll-back lines", Icons.Rounded.Height, HISTORY_CHOICES.map { "%,d".format(java.util.Locale.US, it) }, "%,d".format(java.util.Locale.US, rows),
                info = "How far up you can scroll and search. More lines take more memory. An open terminal gets the new value when you open it again.",
            ) { l -> prefs.edit().putInt(TermPrefs.HISTORY, l.replace(",", "").toInt()).apply() }
        }
        row { toggle("Keep screen on", TermPrefs.AWAKE, false, Icons.Rounded.LightMode, "The screen stays on while a terminal shows. It turns off as usual everywhere else.") }
        row { toggle("Vibrate on bell", TermPrefs.BELL, false, Icons.Rounded.Vibration, "Programs ring the terminal bell when something needs you, for example at the end of a long job. The phone vibrates then, while the terminal shows.") }
    }
    UiGroup(header = "Keys") {
        row { Box(Modifier.padding(UiTokens.gap)) { KeysTray(launch.keys.keys.collectAsState().value, onPaste = onKeys, onHideKeyboard = onKeys, shape = Corners.row, repeat = false) { onKeys() } } }
        row { UiRow("Edit Keys", icon = Icons.Rounded.Keyboard, chevron = true, onClick = onKeys) }
    }
    if (shells.isNotEmpty()) UiGroup(header = "Shell") {
        row {
            val shell by launch.shell.collectAsState()
            val ordered = shells.sortedBy { it != Defaults.SHELL }
            UiChoiceRow(
                "New terminals", UiIcons.Terminal, ordered, shell?.takeIf { it in shells } ?: ordered.first(),
                info = "The shell reads your commands and runs them. fish suggests as you type; bash is the one most guides use. Open terminals keep their shell.",
            ) { launch.setShell(it) }
        }
    }
}

/** The host keeps 5,000 lines of each terminal (tools/ptyhost, HISTORY): more would be gone after a reconnect. */
private val HISTORY_CHOICES = listOf(1000, TermPrefs.HISTORY_ROWS, 5000)

/** A terminal of the app itself with made-up text, in the font, the colors and the size [px] of now. */
@Composable
private fun TermPreview(px: Int) {
    if (!GhosttyTerminal.available) return
    val accent = uiPaletteOf().accent.toArgb()
    Box(Modifier.fillMaxWidth().height(PREVIEW_HEIGHT).glass().background(LocalAppColors.current.terminal).padding(UiTokens.margin).clearAndSetSemantics { }) {
        AndroidView({ PreviewTerm(it) }, Modifier.fillMaxWidth().height(PREVIEW_HEIGHT - UiTokens.margin * 2), onRelease = { it.close() }) { it.look(px, accent) }
    }
}

private val PREVIEW_HEIGHT = 152.dp

/** The view of [TermPreview]. It takes no touch: the page scrolls under the finger. */
private class PreviewTerm(context: Context) : FrameLayout(context), TermView.Client {
    private val view = TermView(context, this)
    private var core: GhosttyTerminal? = null
    private var accent = 0

    init {
        view.isFocusable = false
        addView(view)
    }

    fun look(px: Int, accent: Int) {
        if (accent != this.accent) { this.accent = accent; draw() }
        view.setTextSize(px)
    }

    override fun onResize(columns: Int, rows: Int) = draw()

    private fun draw() {
        if (view.columns == 0) return
        val old = core
        val new = GhosttyTerminal(view.columns, view.rows, 0)
        core = new
        view.terminal = new
        old?.close()
        // The cursor of a view with no focus is hollow: a cell in the accent stands for it.
        val block = "\u001b[48;2;${accent shr 16 and 255};${accent shr 8 and 255};${accent and 255}m \u001b[0m"
        new.feed((TEXT + block).toByteArray())
        view.onScreenUpdated()
    }

    fun close() { view.terminal = null; core?.close(); core = null }

    override fun dispatchTouchEvent(e: android.view.MotionEvent) = false
    override fun write(text: String) {}
    override fun onTap(column: Int, row: Int) {}
    override fun onLongPress(column: Int, row: Int) = false
    override fun zoomSize(scale: Float) = 0
    override fun zoomTo(px: Int) {}
    override fun latchedModifiers() = 0
    override fun onTyped() {}
    override fun copy(text: String) {}
    override fun paste() {}
    override fun copyOneLineLabel() = ""
    override fun onSelectionEnd() {}

    private companion object {
        /** No wrap and no cursor, then a few commands with colors. */
        const val TEXT = "\u001b[?7l\u001b[?25l" +
            "\u001b[34m~/app\u001b[0m \u001b[32mmain\u001b[0m > git status -s\r\n" +
            " \u001b[31mM\u001b[0m Timer.kt\r\n" +
            "\u001b[32mA\u001b[0m  Clock.kt\r\n" +
            "\u001b[34m~/app\u001b[0m \u001b[32mmain\u001b[0m > make test\r\n" +
            "\u001b[1;32m42 passed\u001b[0m in \u001b[33m1.8s\u001b[0m\r\n" +
            "\u001b[34m~/app\u001b[0m \u001b[32mmain\u001b[0m > "
    }
}
