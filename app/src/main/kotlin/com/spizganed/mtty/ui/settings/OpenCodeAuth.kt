package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** A provider OpenCode can connect to: [about] is what it takes. [keyPage] is where a person gets a key or manages the account. */
private data class Service(val name: String, val about: String, val keyPage: String?)

private val SERVICES = listOf(
    Service("OpenCode Go", "API key", "https://opencode.ai/auth"),
    Service("OpenCode Console", "OpenCode account or API key", "https://opencode.ai/console"),
    Service("OpenAI", "ChatGPT plan or API key", "https://platform.openai.com/api-keys"),
    Service("GitHub Copilot", "Copilot plan", "https://github.com/settings/copilot"),
    Service("Anthropic", "API key", "https://console.anthropic.com/settings/keys"),
    Service("Google", "Gemini API key", "https://aistudio.google.com/apikey"),
)

/**
 * The OpenCode accounts page: the accounts that are connected, a row for each service, and the sign-in of one service. OpenCode
 * itself asks the questions (`opencode auth login <service>`): the shared sign-in page shows them (AgentSignIn).
 */
@Composable
fun OpenCodeAccounts(mttyd: Mttyd) {
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    fun start(name: String) { target = name }
    LaunchedEffect(Unit) { mttyd.accountSetup.refresh("opencode") }
    // The form of an own provider takes the place of the page.
    var form by androidx.compose.runtime.remember { mutableStateOf<Pair<OwnProvider?, Boolean>>(null to false) }
    if (form.second) { ProviderForm(mttyd, form.first) { form = null to false; mttyd.providers.load() }; return }

    // The Settings page scrolls: this column does not.
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        val current = target
        // Connect one service: the sign-in dialog over this page. Each sign-in adds an account. "Get a Key" opens its key page.
        AgentSignInDialog(
            mttyd, current != null, "opencode", current.orEmpty(), title = "Sign In: ${current.orEmpty()}",
            target = current, action = "login",
            onDone = { mttyd.accountSetup.refresh("opencode") }, onDismiss = { target = null },
            extra = SERVICES.firstOrNull { it.name == current }?.keyPage?.let { page -> {
                val context = androidx.compose.ui.platform.LocalContext.current
                UiButton("Get API Key", androidx.compose.ui.Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Rounded.OpenInNew) { openLink(context, page) }
            } },
        )
        AgentAccountsGroup(mttyd, "opencode", "OpenCode")
        UiGroup(header = "Sign In") {
            SERVICES.forEach { sv -> row { UiRow(sv.name, leading = brandMark(sv.name), detail = sv.about, chevron = true) { start(sv.name) } } }
        }
        UiGroup(header = "Other Provider") {
            row {
                Row(Modifier.padding(horizontal = UiTokens.gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { UiField(other, { other = it }, Modifier.fillMaxWidth(), placeholder = { Text("Name, for example Groq") }, singleLine = true) }
                    Spacer(Modifier.width(8.dp))
                    UiButton("Sign In", enabled = other.isNotBlank()) { start(other.trim()) }
                }
            }
        }
        OwnProviders(mttyd) { form = it to true }
    }
}
