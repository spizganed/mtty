package com.spizganed.mtty

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** A service OpenCode can connect to. [keyPage] is where a person gets a key or manages the account. */
private data class Service(val name: String, val about: String, val keyPage: String?)

private val SERVICES = listOf(
    Service("OpenCode Go", "The Go plan models. Paste the key of your OpenCode account.", "https://opencode.ai/auth"),
    Service("OpenCode Console", "OpenCode Zen models. Sign in with your OpenCode account, or paste a service key.", "https://opencode.ai/console"),
    Service("OpenAI", "Sign in with your ChatGPT plan, or paste an API key.", "https://platform.openai.com/api-keys"),
    Service("GitHub Copilot", "Use your Copilot plan. You enter a code on the GitHub page.", "https://github.com/settings/copilot"),
    Service("Anthropic", "Paste an API key.", "https://console.anthropic.com/settings/keys"),
    Service("Google", "Paste a Gemini API key.", "https://aistudio.google.com/apikey"),
)

private fun open(view: android.view.View, url: String) {
    openLink(view.context, url)
}

private fun copy(view: android.view.View, label: String, text: String) {
    view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
    android.widget.Toast.makeText(view.context, "$label copied", android.widget.Toast.LENGTH_SHORT).show()
}

/**
 * The OpenCode accounts page: the accounts that are connected, a row for each service, and the sign-in of one service. OpenCode
 * itself asks the questions (`opencode auth login <service>`): the shared sign-in page shows them (AgentSignIn).
 */
@Composable
fun OpenCodeAccounts(mttyd: Mttyd) {
    val accounts by mttyd.ocAuth.accounts.collectAsState()
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    var signOut by rememberSaveable { mutableStateOf(false) }
    fun start(name: String, out: Boolean = false) { signOut = out; target = name }
    LaunchedEffect(Unit) { mttyd.ocAuth.listAccounts() }

    // The Settings page scrolls: this column does not.
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Spacer(Modifier.height(Space.sm))
        val current = target
        if (current != null) {
            AgentSignIn(
                mttyd, "opencode", current, header = if (signOut) "Sign Out of $current" else "Connect $current", autoStart = true,
                target = current, action = if (signOut) "logout" else "login",
                onDone = { mttyd.ocAuth.listAccounts() }, onCancel = { target = null },
            )
            SERVICES.firstOrNull { it.name == current }?.keyPage?.takeIf { !signOut }?.let { page ->
                val context = androidx.compose.ui.platform.LocalContext.current
                GlassGroup { row { GlassActionRow("Get a Key for $current", icon = Icons.AutoMirrored.Rounded.OpenInNew) { openLink(context, page) } } }
            }
            GlassGroup { row { GlassActionRow("Back to the Accounts", icon = Icons.AutoMirrored.Rounded.ArrowBack) { mttyd.agentSetup.cancelLogin(); target = null } } }
            return@Column
        }
        val list = accounts
        val none = list != null && (list.isEmpty() || list.all { it.startsWith("No authenticated") })
        GlassGroup(header = "Connected", footer = "Free models need no account. Connect a service for its models.") {
            when {
                list == null -> row { GlassRow("Looking for services", trailing = { WorkingSpinner() }) }
                none -> row { GlassRow("Nothing is connected yet", enabled = false) }
                else -> list.forEach { line ->
                    val cols = line.split(Regex("\\s{2,}"))
                    row { GlassRow(cols.first(), copy = false, leading = brandMark(cols.first()), detail = cols.drop(1).joinToString(" · ").ifBlank { null }, trailing = { TextButton({ start(cols.first(), out = true) }) { Text("Sign out") } }) }
                }
            }
        }
        GlassGroup(header = "Connect") {
            SERVICES.forEach { sv -> row { GlassRow(sv.name, leading = brandMark(sv.name), detail = sv.about, chevron = true) { start(sv.name) } } }
        }
        GlassGroup(header = "Another service", footer = "OpenCode knows about 300 services. Type the name, for example Groq or Mistral.") {
            row {
                Row(Modifier.padding(horizontal = GlassTokens.gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { OutlinedTextField(other, { other = it }, Modifier.fillMaxWidth(), placeholder = { Text("Service name") }, singleLine = true) }
                    Spacer(Modifier.width(8.dp))
                    GlassButton("Connect", enabled = other.isNotBlank()) { start(other.trim()) }
                }
            }
        }
    }
}
