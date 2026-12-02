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

import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/** Where a person makes a token for each host, with the scopes mtty needs filled in. */
private fun tokenPage(id: String) = when (id) {
    "github" -> "https://github.com/settings/tokens/new?description=mtty&scopes=repo,read:org,workflow,gist"
    else -> "https://gitlab.com/-/user_settings/personal_access_tokens?name=mtty&scopes=api,read_user,write_repository"
}

/** The accounts page of Settings: GitHub and GitLab, each with its state and the way to connect. */
@Composable
fun AccountsPanel(mttyd: Mttyd, accounts: List<Account>) {
    var tokenFor by remember { mutableStateOf<Account?>(null) }
    GlassGitAccounts(mttyd, accounts) { tokenFor = it }
    tokenFor?.let { a ->
        var token by remember { mutableStateOf("") }
        val uri = LocalUriHandler.current
        val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
        AlertDialog(
            onDismissRequest = { tokenFor = null },
            title = { Text("${a.name} token") },
            text = {
                Column {
                    Text("Make a token with the button below. Then paste it here. It stays in this Linux system.", style = GlassTokens.footnote, color = glassPaletteOf().secondary)
                    Spacer(Modifier.height(Space.sm))
                    if (a.id == "gitlab") {
                        Text(
                            "GitLab sets the token to expire in 30 days. Pick a later date in the form, or the sign-in stops working then.",
                            style = GlassTokens.footnote, color = glassPaletteOf().secondary,
                        )
                        Spacer(Modifier.height(Space.sm))
                    }
                    GlassButton("Make a token on ${a.host}", Modifier.fillMaxWidth()) { uri.openUri(tokenPage(a.id)) }
                    Spacer(Modifier.height(Space.sm))
                    GlassField(
                        token, { token = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Token") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    GlassButton("Paste", Modifier.padding(top = Space.sm), icon = androidx.compose.material.icons.Icons.Rounded.ContentPaste) { token = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty() }
                }
            },
            confirmButton = {
                GlassAlertButton("Connect", main = true, enabled = token.length >= 8) { mttyd.accountSetup.loginWithToken(a.id, token); tokenFor = null }
            },
            dismissButton = { GlassAlertButton("Cancel") { tokenFor = null } },
        )
    }
}

/** GitHub and GitLab in the Glass style: one group for each, with its state and its actions as rows. */
@Composable
private fun GlassGitAccounts(mttyd: Mttyd, accounts: List<Account>, onToken: (Account) -> Unit) {
    val uri = LocalUriHandler.current
    if (accounts.any { !it.installed }) GlassGroup(footer = "Agents can then clone, push and open pull requests.") {
        row {
            if (accounts.any { it.state == "installing" }) GlassEnter { GlassRow("Installing gh and glab", trailing = { WorkingSpinner() }) }
            else GlassRow("gh and glab are not installed", trailing = { GlassButton("Install") { mttyd.accountSetup.installGit() } })
        }
    }
    accounts.forEach { a ->
        GlassGroup(header = "${a.name} · ${a.host}", footer = a.error) {
            when {
                !a.installed -> row { GlassRow("Not available until gh and glab are installed", enabled = false) }
                a.user != null -> {
                    row { GlassRow("Signed in", value = a.user, leading = brandMark(a.name)) }
                    row { GlassActionRow("Sign out", icon = androidx.compose.material.icons.Icons.AutoMirrored.Rounded.Logout, destructive = true) { mttyd.accountSetup.logout(a.id) } }
                }
                a.state == "waiting" -> {
                    if (a.code == null) row { GlassEnter { GlassRow("Asking ${a.name} for a code", trailing = { WorkingSpinner() }) } }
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
                        row { GlassEnter { GlassRow("Waiting for you", trailing = { WorkingSpinner() }) } }
                    }
                    row { GlassActionRow("Cancel", icon = androidx.compose.material.icons.Icons.Rounded.Close) { mttyd.accountSetup.cancel(a.id) } }
                }
                a.state == "working" -> row { GlassEnter { GlassRow("Signing in", trailing = { WorkingSpinner() }) } }
                else -> {
                    if (a.id == "github") row { GlassActionRow("Connect with a code") { mttyd.accountSetup.login(a.id) } }
                    row { GlassActionRow(if (a.id == "github") "Use a token" else "Connect with a token") { onToken(a) } }
                }
            }
        }
    }
}

/**
 * A part that fades and grows in when it first shows (a row with a spinner while a sign-in or an install runs). The caller
 * decides when it shows; it leaves with its group, which animates its size.
 */
@Composable
internal fun GlassEnter(content: @Composable () -> Unit) {
    val shown = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
    androidx.compose.animation.AnimatedVisibility(
        shown,
        enter = androidx.compose.animation.fadeIn(GlassMotion.fade()) + androidx.compose.animation.expandVertically(GlassMotion.settle()),
    ) { content() }
}
