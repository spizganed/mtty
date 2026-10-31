package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
    Spacer(Modifier.height(8.dp))
    Text(
        "Add a second Claude subscription. Pick the account for each session in New session. The app remembers the last pick.",
        color = muted, fontSize = TextSize.small,
    )
    accounts.forEach { a ->
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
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
        name, { name = it }, Modifier.fillMaxWidth().padding(top = 16.dp), label = { Text("Name of a new account") }, singleLine = true,
        shape = RoundedCornerShape(16.dp),
    )
    Button(
        { agentd.send("claude-account-add", "name" to name.trim()); name = "" },
        Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 52.dp), enabled = name.isNotBlank(),
    ) { Text("Add account") }

    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("This signs the account out of this phone and deletes its chats here. Your subscription stays. Close its sessions first.") },
            confirmButton = {
                TextButton({ agentd.send("claude-account-remove", "id" to a.id); removing = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
}
