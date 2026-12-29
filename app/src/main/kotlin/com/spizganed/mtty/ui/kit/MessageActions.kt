package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.platform.*

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/**
 * What a message can do with its chat: [pick] opens the dialog that selects a part of a text, [quote] puts a text in the message box as a
 * quote. By the id of the message: [startHere] starts a new chat with the messages up to it, [rewind] takes the files, the chat or both back to before it.
 * [runAgain] asks the agent of the chat to run a command step again.
 */
internal class ChatTextActions(
    val pick: (String) -> Unit, val quote: ((String) -> Unit)? = null, val startHere: ((String) -> Unit)? = null, val rewind: ((String) -> Unit)? = null,
    val runAgain: ((String) -> Unit)? = null,
)

/** What an action is null for has no menu item: the page of a helper has no message box, so only [ChatTextActions.pick]. */
internal val LocalChatText = staticCompositionLocalOf<ChatTextActions?> { null }

/** [text] as a Markdown quote, with an empty line for the answer. */
internal fun quoted(text: String) = text.trim().lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" } + "\n\n"

/** The buttons under a message: Copy, and a menu with the rest. [md]: the text is Markdown, so it can go out as plain text too.
 * [id]: the message, null while it is on its way. [rewind]: the chat can go back to before it. */
@Composable
internal fun MessageActions(text: String, md: Boolean, label: String, id: String? = null, rewind: Boolean = false, afterCopy: @Composable () -> Unit = {}) {
    val chat = LocalChatText.current
    val view = LocalView.current
    val p = uiPaletteOf()
    var menu by remember { mutableStateOf(false) }
    fun plain() = if (md) plainText(text) else text
    Row(verticalAlignment = Alignment.CenterVertically) {
        CopyButton(text, label)
        afterCopy()
        if (chat != null) Box {
            Box(
                Modifier.pressScale().size(32.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "More") { menu = true }
                    .semantics { contentDescription = "More" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.MoreHoriz, null, Modifier.size(16.dp), tint = p.secondary) }
            UiDropdownMenu(menu, { menu = false }) {
                UiMenuItem("Select Text", Icons.Rounded.TextFields) { menu = false; chat.pick(plain()) }
                chat.quote?.let { quote -> UiMenuItem("Quote", Icons.Rounded.FormatQuote) { menu = false; quote(plain()) } }
                if (md) UiMenuItem("Copy as Plain Text", Icons.Rounded.ContentCopy) {
                    menu = false
                    view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Reply", plain()))
                }
                chat.startHere?.let { start -> if (id != null) UiMenuItem("New Chat from Here", UiIcons.Branch) { menu = false; start(id) } }
                chat.rewind?.let { back -> if (id != null && rewind) UiMenuItem("Rewind to Here", UiIcons.Rewind) { menu = false; back(id) } }
                UiMenuItem("Share", Icons.Rounded.Share) {
                    menu = false
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, plain())
                    Logs.tryLog("chat", "share of a message") { view.context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
        }
    }
}

/** The dialog that selects a part of a message: one field of plain text, so the handles scroll and cross every paragraph. With no selection the buttons take all of it. */
@Composable
internal fun PickText(text: String, onQuote: ((String) -> Unit)?) {
    val p = uiPaletteOf()
    var field by remember(text) { mutableStateOf(TextFieldValue(text)) }
    val part = if (field.selection.collapsed) text else text.substring(field.selection.min, field.selection.max)
    val some = !field.selection.collapsed
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Text(if (some) "${part.length} selected" else "Hold a word to select", Modifier.weight(1f), style = UiTokens.subhead, color = p.secondary)
            if (onQuote != null) UiButton(if (some) "Quote" else "Quote All", icon = Icons.Rounded.FormatQuote, small = true) { onQuote(part) }
            CopyText(if (some) "Copy" else "Copy All", part, small = true)
        }
        BasicTextField(field, { if (it.text == text) field = it }, Modifier.fillMaxWidth(), readOnly = true, textStyle = UiTokens.body.copy(color = p.label))
    }
}
