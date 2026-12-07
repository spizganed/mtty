package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.rounded.Delete
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The Claude Code accounts page of Settings. Each account has its own login and chats and shares the rules, skills and
 * project memory of the main one. New session picks the account for a session. An account signs in at its first session.
 */
@Composable
fun ClaudeAccountsPanel(mttyd: Mttyd, accounts: List<ClaudeAccount>) {
    var name by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<ClaudeAccount?>(null) }
    var signing by remember { mutableStateOf<ClaudeAccount?>(null) }
    GlassGroup(footer = "More Claude subscriptions. Pick one in New chat. Sign In opens the Claude sign-in page in your browser.") {
        accounts.forEach { a ->
            row {
                GlassRow(
                    a.name, copy = false, leading = brandMark("claude"), detail = if (a.signedIn) "Signed in" else "Not signed in", onLongClick = if (a.id != "main") ({ removing = a }) else null,
                    trailing = when {
                        !a.signedIn -> ({ GlassButton("Sign In", small = true) { signing = a } })
                        a.id != "main" -> ({ GlassButton("Remove", icon = androidx.compose.material.icons.Icons.Rounded.Delete, destructive = true, small = true) { removing = a } })
                        else -> null
                    },
                )
            }
        }
        row {
            Row(Modifier.padding(horizontal = GlassTokens.gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { GlassField(name, { name = it }, Modifier.fillMaxWidth(), placeholder = { Text("Name of a new account") }, singleLine = true) }
                Spacer(Modifier.width(8.dp))
                GlassButton("Add", enabled = name.isNotBlank()) { mttyd.accountSetup.addClaude(name.trim()); name = "" }
            }
        }
    }

    // The sign-in of one account: the same sheet as the other agents, keyed by the harness of the account.
    AgentSignInSheet(mttyd, signing != null, signing?.harness ?: "claude", "Claude", title = "Sign In: ${signing?.name.orEmpty()}",
        onDone = { mttyd.accountSetup.refreshClaude() }, onDismiss = { signing = null })

    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("This signs the account out of this phone and deletes its chats here. Your subscription stays. Close its sessions first.") },
            confirmButton = {
                GlassAlertButton("Remove", destructive = true) { mttyd.accountSetup.removeClaude(a.id); removing = null }
            },
            dismissButton = { GlassAlertButton("Cancel") { removing = null } },
        )
    }
}
