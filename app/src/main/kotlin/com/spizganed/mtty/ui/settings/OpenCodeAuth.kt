package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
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
fun OpenCodeAccounts(mttyd: Mttyd, onEditProvider: (String) -> Unit = {}) {
    val accounts by mttyd.ocAuth.accounts.collectAsState()
    val customProviders by mttyd.ocAuth.providers.collectAsState()
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    var signOut by rememberSaveable { mutableStateOf(false) }
    fun start(name: String, out: Boolean = false) { signOut = out; target = name }
    LaunchedEffect(Unit) { mttyd.ocAuth.listAccounts(); mttyd.ocAuth.listProviders() }

    // The Settings page scrolls: this column does not.
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        val current = target
        // Connect or sign out of one service: the sign-in sheet over this page. "Get a Key" opens the key page of the service.
        AgentSignInSheet(
            mttyd, current != null, "opencode", current.orEmpty(), title = "Connect ${current.orEmpty()}",
            target = current, action = if (signOut) "logout" else "login",
            onDone = { mttyd.ocAuth.listAccounts() }, onDismiss = { target = null },
            extra = SERVICES.firstOrNull { it.name == current }?.keyPage?.takeIf { !signOut }?.let { page -> {
                val context = androidx.compose.ui.platform.LocalContext.current
                UiButton("Get a Key for $current", androidx.compose.ui.Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Rounded.OpenInNew) { openLink(context, page) }
            } },
        )
        val list = accounts
        val none = list != null && (list.isEmpty() || list.all { it.startsWith("No authenticated") })
        UiGroup(header = "Connected", footer = "Free models need no account. Connect a service for its models.") {
            when {
                list == null -> row { UiEnter { UiRow("Looking for services", trailing = { WorkingSpinner() }) } }
                none -> row { UiRow("Nothing is connected yet", enabled = false) }
                else -> list.forEach { line ->
                    val cols = line.split(Regex("\\s{2,}"))
                    row { UiRow(cols.first(), copy = false, leading = brandMark(cols.first()), detail = cols.drop(1).joinToString(" · ").ifBlank { null }, trailing = { UiButton("Sign out", destructive = true, small = true) { start(cols.first(), out = true) } }) }
                }
            }
        }
        UiGroup(header = "Custom providers (BYOK)", footer = "OpenAI- or Anthropic-compatible endpoints (OpenRouter, Token Harbor, Ollama, etc.). Keys stay in auth.json.") {
            val cp = customProviders
            when {
                cp == null -> row { UiEnter { UiRow("Loading custom providers", trailing = { WorkingSpinner() }) } }
                cp.error != null -> row { UiRow(cp.error, destructive = true, copy = false) }
                cp.providers.isEmpty() -> row { UiRow("No custom providers yet", enabled = false) }
                else -> cp.providers.forEach { pr ->
                    val modelCount = if (pr.models.size == 1) "1 model" else "${pr.models.size} models"
                    val detail = listOfNotNull(pr.baseUrl.ifBlank { null }, modelCount).joinToString(" · ")
                    row {
                        UiRow(
                            pr.name,
                            detail = detail,
                            detailLines = 1,
                            copy = false,
                            chevron = true,
                            trailing = { UiPill(if (pr.hasKey) "Key set" else "No key", if (pr.hasKey) PillTone.Good else PillTone.Neutral) },
                            onClick = { onEditProvider(pr.id) },
                        )
                    }
                }
            }
            row { UiActionRow("Add Custom Provider", icon = Icons.Rounded.Add) { onEditProvider("") } }
        }
        UiGroup(header = "Connect") {
            SERVICES.forEach { sv -> row { UiRow(sv.name, leading = brandMark(sv.name), detail = sv.about, chevron = true) { start(sv.name) } } }
        }
        UiGroup(header = "Another service", footer = "OpenCode knows about 300 services. Type the name, for example Groq or Mistral.") {
            row {
                Row(Modifier.padding(horizontal = UiTokens.gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { UiField(other, { other = it }, Modifier.fillMaxWidth(), placeholder = { Text("Service name") }, singleLine = true) }
                    Spacer(Modifier.width(8.dp))
                    UiButton("Connect", enabled = other.isNotBlank()) { start(other.trim()) }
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
private fun UiEnter(content: @Composable () -> Unit) {
    val shown = androidx.compose.runtime.remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
    androidx.compose.animation.AnimatedVisibility(
        shown,
        enter = androidx.compose.animation.fadeIn(UiMotion.fade()) + androidx.compose.animation.expandVertically(UiMotion.settle()),
    ) { content() }
}
