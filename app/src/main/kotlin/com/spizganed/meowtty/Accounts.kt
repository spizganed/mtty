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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
    if (LocalGlassStyle.current) GlassGitAccounts(agentd, accounts) { tokenFor = it } else {
    Spacer(Modifier.height(Space.sm))
    Text(
        "Agents can then clone, push and open pull requests.",
        color = muted, fontSize = TextSize.small,
    )
    val missing = accounts.any { !it.installed }
    if (missing) {
        Spacer(Modifier.height(Space.md))
        val installing = accounts.any { it.state == "installing" }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (installing) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Installing gh and glab…", color = muted, fontSize = TextSize.small)
            } else {
                Text("gh and glab are not installed here yet.", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.body)
                Button({ agentd.accountSetup.installGit() }) { Text("Install") }
            }
        }
    }
    accounts.forEach { a ->
        Column(
            Modifier.fillMaxWidth().padding(top = Space.md).clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(Space.lg),
        ) {
            Text(a.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.heading)
            Text(a.host, color = muted, fontSize = TextSize.caption)
            Spacer(Modifier.height(Space.md))
            when {
                !a.installed -> Text("Not available until gh and glab are installed.", color = muted, fontSize = TextSize.small)
                a.user != null -> {
                    Text("Signed in as ${a.user}", color = MaterialTheme.colorScheme.onSurface)
                    TextButton({ agentd.accountSetup.logout(a.id) }) { Text("Sign out", color = MaterialTheme.colorScheme.error) }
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
                            a.code, Modifier.padding(vertical = Space.sm), color = MaterialTheme.colorScheme.primary,
                            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = TextSize.code,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                            a.url?.let { u -> Button({ uri.openUri(u) }) { Text("Open ${a.name}") } }
                            CopyText("Copy code", a.code)
                        }
                        Spacer(Modifier.height(Space.sm))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WorkingSpinner()
                            Spacer(Modifier.width(10.dp))
                            Text("Waiting for you…", color = muted, fontSize = TextSize.small)
                        }
                    }
                    TextButton({ agentd.accountSetup.cancel(a.id) }) { Text("Cancel") }
                }
                a.state == "working" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    WorkingSpinner()
                    Spacer(Modifier.width(10.dp))
                    Text("Signing in…", color = muted, fontSize = TextSize.small)
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    if (a.id == "github") Button({ agentd.accountSetup.login(a.id) }) { Text("Connect with a code") }
                    if (a.id == "github") OutlinedButton({ tokenFor = a }) { Text("Use a token") }
                    else Button({ tokenFor = a }) { Text("Connect with a token") }
                }
            }
            a.error?.let {
                Spacer(Modifier.height(Space.sm))
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = TextSize.small)
            }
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
                    Spacer(Modifier.height(Space.sm))
                    if (a.id == "gitlab") {
                        Text(
                            "GitLab sets the token to expire in 30 days. Pick a later date in the form, or the sign-in stops working then.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
                        )
                        Spacer(Modifier.height(Space.sm))
                    }
                    OutlinedButton({ uri.openUri(tokenPage(a.id)) }) { Text("Make a token on ${a.host}") }
                    Spacer(Modifier.height(Space.sm))
                    OutlinedTextField(
                        token, { token = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Token") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    TextButton({ token = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty() }) { Text("Paste") }
                }
            },
            confirmButton = {
                TextButton({ agentd.accountSetup.loginWithToken(a.id, token); tokenFor = null }, enabled = token.length >= 8) { Text("Connect") }
            },
            dismissButton = { TextButton({ tokenFor = null }) { Text("Cancel") } },
        )
    }
}

/** GitHub and GitLab in the Glass style: one group for each, with its state and its actions as rows. */
@Composable
private fun GlassGitAccounts(agentd: Agentd, accounts: List<Account>, onToken: (Account) -> Unit) {
    val uri = LocalUriHandler.current
    if (accounts.any { !it.installed }) GlassGroup(footer = "Agents can then clone, push and open pull requests.") {
        row {
            if (accounts.any { it.state == "installing" }) GlassRow("Installing gh and glab", trailing = { WorkingSpinner() })
            else GlassRow("gh and glab are not installed", trailing = { GlassButton("Install") { agentd.accountSetup.installGit() } })
        }
    }
    accounts.forEach { a ->
        GlassGroup(header = "${a.name} · ${a.host}", footer = a.error) {
            when {
                !a.installed -> row { GlassRow("Not available until gh and glab are installed", enabled = false) }
                a.user != null -> {
                    row { GlassRow("Signed in", value = a.user) }
                    row { GlassActionRow("Sign out", destructive = true) { agentd.accountSetup.logout(a.id) } }
                }
                a.state == "waiting" -> {
                    if (a.code == null) row { GlassRow("Asking ${a.name} for a code", trailing = { WorkingSpinner() }) }
                    else {
                        row {
                            Column(Modifier.padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Type this code at ${a.url?.removePrefix("https://")}", style = GlassTokens.footnote, color = glassPaletteOf().secondary)
                                Text(a.code, style = GlassTokens.title2.copy(fontFamily = FontFamily.Monospace), color = glassPaletteOf().label)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    a.url?.let { u -> GlassButton("Open ${a.name}", prominent = true) { uri.openUri(u) } }
                                    CopyText("Copy code", a.code)
                                }
                            }
                        }
                        row { GlassRow("Waiting for you", trailing = { WorkingSpinner() }) }
                    }
                    row { GlassActionRow("Cancel") { agentd.accountSetup.cancel(a.id) } }
                }
                a.state == "working" -> row { GlassRow("Signing in", trailing = { WorkingSpinner() }) }
                else -> {
                    if (a.id == "github") row { GlassActionRow("Connect with a code") { agentd.accountSetup.login(a.id) } }
                    row { GlassActionRow(if (a.id == "github") "Use a token" else "Connect with a token") { onToken(a) } }
                }
            }
        }
    }
}
