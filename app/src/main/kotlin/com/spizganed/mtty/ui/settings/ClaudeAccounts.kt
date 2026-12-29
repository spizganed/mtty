package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Delete
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The Claude Code accounts page of Settings. Each account has its own login and chats and shares the rules, skills and
 * project memory of the main one. New session picks the account for a session. An account signs in at its first session.
 */
@Composable
fun ClaudeAccountsPanel(mttyd: Mttyd, accounts: List<ClaudeAccount>) {
    var name by remember { mutableStateOf("") }
    // The typed name stays until mttyd took it: a refused one can be changed.
    var added by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(accounts) { if (accounts.any { it.name == added }) { name = ""; added = null } }
    var removing by remember { mutableStateOf<ClaudeAccount?>(null) }
    var signing by remember { mutableStateOf<ClaudeAccount?>(null) }
    var renaming by remember { mutableStateOf<ClaudeAccount?>(null) }
    UiGroup {
        accounts.forEach { a ->
            row {
                UiRow(
                    a.name, copy = false, leading = brandMark("claude"), detail = if (a.signedIn) "Signed in" else null,
                    trailing = {
                        if (!a.signedIn) UiButton("Sign In", small = true) { signing = a }
                        if (a.id != "main") UiIconButton(UiIcons.Pen, "Rename ${a.name}", { renaming = a })
                        if (a.id != "main") UiIconButton(androidx.compose.material.icons.Icons.Rounded.Delete, "Remove ${a.name}", { removing = a }, tint = androidx.compose.material3.MaterialTheme.colorScheme.error)
                    },
                )
            }
        }
        row {
            Row(Modifier.padding(horizontal = UiTokens.gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { UiField(name, { name = it }, Modifier.fillMaxWidth(), placeholder = { Text("Name of a new account") }, singleLine = true) }
                Spacer(Modifier.width(8.dp))
                UiButton("Add", enabled = name.isNotBlank()) { added = name.trim(); mttyd.accountSetup.addClaude(name.trim()) }
            }
        }
    }

    // The sign-in of one account: the same dialog as the other agents, keyed by the harness of the account.
    AgentSignInDialog(mttyd, signing != null, signing?.harness ?: "claude", "Claude", title = "Sign In: ${signing?.name.orEmpty()}",
        onDone = { mttyd.accountSetup.refreshClaude() }, onDismiss = { signing = null })

    renaming?.let { a -> RenameAccountDialog(a.name, { mttyd.accountSetup.renameClaude(a.id, it) }) { renaming = null } }

    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("Signs out and deletes its chats on this phone.") },
            confirmButton = {
                UiAlertButton("Remove", destructive = true) { mttyd.accountSetup.removeClaude(a.id); removing = null }
            },
            dismissButton = { UiAlertButton("Cancel") { removing = null } },
        )
    }
}
