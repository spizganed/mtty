package com.spizganed.mtty.ui.kit

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.DialogProperties
import com.spizganed.mtty.ui.viewer.CodeStyle
import com.spizganed.mtty.ui.viewer.ListFoot
import com.spizganed.mtty.ui.viewer.monoWidth

/** The colors and the cursor moves that a program writes for a terminal. */
private val TERMINAL_CODES = Regex("\u001B(\\[[0-9;?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(\u0007|\u001B\\\\)|[()][0-9A-Z]|[@-Z\\\\^_])")

/** [line] as a reader sees it: no terminal codes, and only the last state of a progress bar. */
internal fun plainLogLine(line: String): String = line.replace(TERMINAL_CODES, "").trimEnd('\r').substringAfterLast('\r')

/** The log of a job that failed, with its [error] as the last line. */
internal fun logOf(error: String?, log: List<String>): List<String> = log + listOfNotNull(error?.takeIf { it !in log })

/** The log of a step that failed: a full screen over the page, in the look of the file viewer. It opens at the end, where the error is. */
@Composable
internal fun UiLogScreen(title: String, lines: List<String>, onBack: () -> Unit) {
    FadeDialog(onBack, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false), page = true) { close ->
        val p = uiPaletteOf()
        val context = LocalContext.current
        val shown = remember(lines) { lines.map(::plainLogLine) }
        val style = CodeStyle
        val gutter = monoWidth(shown.size.toString().length, style) + Space.md + Space.sm
        UiFrame(title, subtitle = "${shown.size} ${if (shown.size == 1) "line" else "lines"}", onBack = close, actions = {
            UiIconButton(Icons.Rounded.ContentCopy, "Copy all", {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("log", shown.joinToString("\n")))
            })
        }) {
            if (shown.isEmpty()) UiNote("The log is empty.")
            else SelectionContainer {
                LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(shown.lastIndex)) {
                    items(shown.size) { i ->
                        Row(Modifier.fillMaxWidth()) {
                            DisableSelection { Text("${i + 1}", Modifier.width(gutter).padding(end = Space.sm), style = style, color = p.secondary, textAlign = TextAlign.End) }
                            Text(shown[i], Modifier.weight(1f).padding(end = UiTokens.margin), style = style, color = p.label)
                        }
                    }
                    item { Spacer(Modifier.height(ListFoot)) }
                }
            }
        }
    }
}

private const val LOG_FAILED = "Failed. Tap for log"

/** The row of a step that failed, in the place of its button. A tap opens [lines]; the button at the end ([again]) runs the step once more. */
@Composable
internal fun UiFailedRow(title: String, lines: List<String>, detail: String? = null, again: String? = null, onAgain: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    UiRow(
        LOG_FAILED, detail, icon = UiIcons.Warning, destructive = true, copy = false,
        trailing = again?.let { label -> { UiButton(label, small = true, onClick = onAgain) } },
    ) { open = true }
    if (open) UiLogScreen(title, lines) { open = false }
}

/** The small button of a step that failed, in a list. A tap opens [lines]. */
@Composable
internal fun UiFailedButton(title: String, lines: List<String>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    UiButton(LOG_FAILED, modifier, destructive = true, small = true, copy = false) { open = true }
    if (open) UiLogScreen(title, lines) { open = false }
}
