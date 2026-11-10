package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.sp

/**
 * The Claude Code accounts page of Settings. Each account has its own login and chats and shares the rules, skills and
 * project memory of the main one. New session picks the account for a session. An account signs in at its first session.
 */
@Composable
fun ClaudeAccountsPanel(agentd: Agentd, accounts: List<ClaudeAccount>) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var name by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<ClaudeAccount?>(null) }
    if (LocalGlassStyle.current) {
        GlassGroup(footer = "More Claude subscriptions. Pick one in New chat. An account signs in at its first chat.") {
            accounts.forEach { a ->
                row {
                    GlassRow(
                        a.name, copy = false, detail = if (a.signedIn) "Signed in" else "Not signed in", onLongClick = if (a.id != "main") ({ removing = a }) else null,
                        trailing = if (a.id != "main") ({ androidx.compose.material3.TextButton({ removing = a }) { Text("Remove", color = MaterialTheme.colorScheme.error) } }) else null,
                    )
                }
            }
            row {
                Row(Modifier.padding(horizontal = GlassTokens.gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), placeholder = { Text("Name of a new account") }, singleLine = true) }
                    Spacer(Modifier.width(8.dp))
                    GlassButton("Add", enabled = name.isNotBlank()) { agentd.accountSetup.addClaude(name.trim()); name = "" }
                }
            }
        }
    } else {
    Spacer(Modifier.height(Space.sm))
    Text(
        "More Claude subscriptions. Pick one in New chat.",
        color = muted, fontSize = TextSize.small,
    )
    accounts.forEach { a ->
        Row(
            Modifier.fillMaxWidth().padding(top = Space.sm).heightIn(min = 64.dp).clip(Corners.large)
                .background(MaterialTheme.colorScheme.surface).padding(start = Space.lg, end = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = Space.sm)) {
                Text(a.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Text(
                    if (a.signedIn) "Signed in" else "Not signed in. Start a session on it to sign in.",
                    color = if (a.signedIn) MaterialTheme.colorScheme.primary else muted, fontSize = TextSize.caption,
                )
            }
            if (a.id != "main") TextButton({ removing = a }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
        }
    }
    OutlinedTextField(
        name, { name = it }, Modifier.fillMaxWidth().padding(top = Space.lg), label = { Text("Name of a new account") }, singleLine = true,
        shape = Corners.large,
    )
    Button(
        { agentd.accountSetup.addClaude(name.trim()); name = "" },
        Modifier.fillMaxWidth().padding(top = Space.sm).heightIn(min = 52.dp), enabled = name.isNotBlank(),
    ) { Text("Add account") }
    }

    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("This signs the account out of this phone and deletes its chats here. Your subscription stays. Close its sessions first.") },
            confirmButton = {
                TextButton({ agentd.accountSetup.removeClaude(a.id); removing = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
}
