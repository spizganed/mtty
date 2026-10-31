package com.spizganed.meowtty

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Where a person makes a token for each host, with the scopes MeowTTY needs filled in. */
private fun tokenPage(id: String) = when (id) {
    "github" -> "https://github.com/settings/tokens/new?description=MeowTTY&scopes=repo,read:org,workflow,gist"
    else -> "https://gitlab.com/-/user_settings/personal_access_tokens?name=MeowTTY&scopes=api,read_user,write_repository"
}

/** The accounts page of Settings: GitHub and GitLab, each with its state and the way to connect. */
@Composable
fun AccountsPanel(agentd: Agentd, accounts: List<Account>) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var tokenFor by remember { mutableStateOf<Account?>(null) }
    Spacer(Modifier.height(8.dp))
    Text(
        "Connect your accounts so agents can clone, push and open pull requests. The gh and glab tools in this Linux system use them.",
        color = muted, fontSize = TextSize.small,
    )
    val missing = accounts.any { !it.installed }
    if (missing) {
        Spacer(Modifier.height(12.dp))
        val installing = accounts.any { it.state == "installing" }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (installing) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Installing gh and glab…", color = muted, fontSize = TextSize.small)
            } else {
                Text("gh and glab are not installed here yet.", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.body)
                Button({ agentd.send("account-install") }) { Text("Install") }
            }
        }
    }
    accounts.forEach { a ->
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        ) {
            Text(a.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.heading)
            Text(a.host, color = muted, fontSize = TextSize.caption)
            Spacer(Modifier.height(12.dp))
            when {
                !a.installed -> Text("Not available until gh and glab are installed.", color = muted, fontSize = TextSize.small)
                a.user != null -> {
                    Text("Signed in as ${a.user}", color = MaterialTheme.colorScheme.onSurface)
                    TextButton({ agentd.send("account-logout", "id" to a.id) }) { Text("Sign out", color = MaterialTheme.colorScheme.error) }
                }
                a.state == "waiting" -> {
                    val uri = LocalUriHandler.current
                    if (a.code == null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WorkingSpinner()
                            Spacer(Modifier.width(10.dp))
                            Text("Asking ${a.name} for a code…", color = muted, fontSize = TextSize.small)
                        }
                    } else {
                        Text("Type this code at ${a.url?.removePrefix("https://")}", color = muted, fontSize = TextSize.small)
                        Text(
                            a.code, Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.primary,
                            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = TextSize.code,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            a.url?.let { u -> Button({ uri.openUri(u) }) { Text("Open ${a.name}") } }
                            CopyText("Copy code", a.code)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WorkingSpinner()
                            Spacer(Modifier.width(10.dp))
                            Text("Waiting for you…", color = muted, fontSize = TextSize.small)
                        }
                    }
                    TextButton({ agentd.send("account-cancel", "id" to a.id) }) { Text("Cancel") }
                }
                a.state == "working" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    WorkingSpinner()
                    Spacer(Modifier.width(10.dp))
                    Text("Signing in…", color = muted, fontSize = TextSize.small)
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (a.id == "github") Button({ agentd.send("account-login", "id" to a.id) }) { Text("Connect with a code") }
                    if (a.id == "github") OutlinedButton({ tokenFor = a }) { Text("Use a token") }
                    else Button({ tokenFor = a }) { Text("Connect with a token") }
                }
            }
            a.error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = TextSize.small)
            }
        }
    }
    tokenFor?.let { a ->
        var token by remember { mutableStateOf("") }
        val uri = LocalUriHandler.current
        val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
        AlertDialog(
            onDismissRequest = { tokenFor = null },
            title = { Text("${a.name} token") },
            text = {
                Column {
                    Text("Make a token with the button below. Then paste it here. It stays in this Linux system.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                    Spacer(Modifier.height(8.dp))
                    if (a.id == "gitlab") {
                        Text(
                            "GitLab sets the token to expire in 30 days. Pick a later date in the form, or the sign-in stops working then.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    OutlinedButton({ uri.openUri(tokenPage(a.id)) }) { Text("Make a token on ${a.host}") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        token, { token = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Token") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    TextButton({ token = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty() }) { Text("Paste") }
                }
            },
            confirmButton = {
                TextButton({ agentd.send("account-token", "id" to a.id, "token" to token); tokenFor = null }, enabled = token.length >= 8) { Text("Connect") }
            },
            dismissButton = { TextButton({ tokenFor = null }) { Text("Cancel") } },
        )
    }
}
