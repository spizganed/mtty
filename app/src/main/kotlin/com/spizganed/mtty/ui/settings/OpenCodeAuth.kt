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
import androidx.compose.runtime.collectAsState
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
    val accounts by mttyd.ocAuth.accounts.collectAsState()
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    var signOut by rememberSaveable { mutableStateOf(false) }
    fun start(name: String, out: Boolean = false) { signOut = out; target = name }
    LaunchedEffect(Unit) { mttyd.ocAuth.listAccounts() }
    // The form of an own provider takes the place of the page.
    var form by androidx.compose.runtime.remember { mutableStateOf<Pair<OwnProvider?, Boolean>>(null to false) }
    if (form.second) { ProviderForm(mttyd, form.first) { form = null to false; mttyd.providers.load() }; return }

    // The Settings page scrolls: this column does not.
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        val current = target
        // Connect or sign out of one service: the sign-in sheet over this page. "Get a Key" opens the key page of the service.
        AgentSignInSheet(
            mttyd, current != null, "opencode", current.orEmpty(), title = "Sign In: ${current.orEmpty()}",
            target = current, action = if (signOut) "logout" else "login",
            onDone = { mttyd.ocAuth.listAccounts() }, onDismiss = { target = null },
            extra = SERVICES.firstOrNull { it.name == current }?.keyPage?.takeIf { !signOut }?.let { page -> {
                val context = androidx.compose.ui.platform.LocalContext.current
                UiButton("Get API Key", androidx.compose.ui.Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Rounded.OpenInNew) { openLink(context, page) }
            } },
        )
        val list = accounts
        val none = list != null && (list.isEmpty() || list.all { it.startsWith("No authenticated") })
        UiGroup(header = "Signed In", footer = "Free models need no account.") {
            when {
                list == null -> row { UiEnter { UiRow("Loading providers", trailing = { WorkingSpinner() }) } }
                none -> row { UiRow("Not signed in to any provider", enabled = false) }
                else -> list.forEach { line ->
                    val cols = line.split(Regex("\\s{2,}"))
                    row { UiRow(cols.first(), copy = false, leading = brandMark(cols.first()), detail = cols.drop(1).joinToString(" · ").ifBlank { null }, trailing = { UiButton("Sign Out", destructive = true, small = true) { start(cols.first(), out = true) } }) }
                }
            }
        }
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
