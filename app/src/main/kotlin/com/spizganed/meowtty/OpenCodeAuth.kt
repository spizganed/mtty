package com.spizganed.meowtty

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.compose.foundation.shape.RoundedCornerShape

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
    view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun copy(view: android.view.View, label: String, text: String) {
    view.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
    android.widget.Toast.makeText(view.context, "$label copied", android.widget.Toast.LENGTH_SHORT).show()
}

/**
 * The OpenCode accounts page: the accounts that are connected, a tile for each service, and the steps of a sign-in as cards.
 * OpenCode itself asks the questions (`opencode auth login`): agentd turns its prompts into the cards here.
 */
@Composable
fun OpenCodeAccounts(agentd: Agentd) {
    val step by agentd.ocAuth.collectAsState()
    val accounts by agentd.ocAccounts.collectAsState()
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    var signOut by rememberSaveable { mutableStateOf(false) }
    fun start(name: String, out: Boolean = false) {
        agentd.ocAuth.value = null
        agentd.send("oc-auth-start", "target" to name, "action" to if (out) "logout" else "login")
        signOut = out
        target = name
    }
    LaunchedEffect(Unit) { agentd.send("oc-auth-list") }
    // While a sign-in shows, ask for its step every second: the page of the browser sign-in finishes by itself.
    LaunchedEffect(target) {
        while (target != null) {
            agentd.send("oc-auth-state")
            delay(1000)
        }
    }
    LaunchedEffect(step?.kind) { if (step?.kind == "done") agentd.send("oc-auth-list") }

    // The Settings page scrolls: this column does not.
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.height(8.dp))
        val current = target
        if (current != null) {
            SignInCard(
                current, step, SERVICES.firstOrNull { it.name == current }?.keyPage,
                onChoose = { agentd.send("oc-auth-choose", "index" to it) },
                onText = { agentd.send("oc-auth-text", "text" to it) },
                onCancel = { agentd.send("oc-auth-cancel"); target = null },
                onAgain = { start(current, signOut) },
                signOut = signOut,
            )
            return@Column
        }
        Text(
            "Free OpenCode models need no account. Connect a service to use its models in OpenCode. OpenCode keeps the keys on this phone.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
        Text("Connected", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
        val list = accounts
        when {
            list == null -> Text("Looking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            list.isEmpty() || list.all { it.startsWith("No authenticated") } ->
                Text("Nothing is connected yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> list.forEach { line ->
                // OpenCode lists "service  account  status" with two or more spaces between the columns.
                val cols = line.split(Regex("\\s{2,}"))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(cols.first(), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        if (cols.size > 1) Text(cols.drop(1).joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                    }
                    TextButton({ start(cols.first(), out = true) }) { Text("Sign out") }
                }
            }
        }
        Text("Connect", Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
        SERVICES.forEach { s ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)
                    .clickable { start(s.name) }.padding(16.dp),
            ) {
                Text(s.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Text(s.about, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
            }
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Another service", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text("OpenCode knows about 300 services. Type the name, for example Groq or Mistral.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
            OutlinedTextField(
                other, { other = it }, Modifier.fillMaxWidth(), label = { Text("Service name") }, singleLine = true,
                trailingIcon = { TextButton({ if (other.isNotBlank()) start(other.trim()) }) { Text("Connect") } },
            )
        }
    }
}

/** One step of a sign-in. */
@Composable
private fun SignInCard(
    name: String, step: OcAuth?, keyPage: String?, signOut: Boolean,
    onChoose: (Int) -> Unit, onText: (String) -> Unit, onCancel: () -> Unit, onAgain: () -> Unit,
) {
    val view = LocalView.current
    var field by remember(step?.kind, step?.title) { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (signOut) "Sign out of $name" else "Connect $name", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.title)
        when (step?.kind) {
            "choice" -> {
                Text(step.title ?: "", color = MaterialTheme.colorScheme.onSurfaceVariant)
                step.options.forEachIndexed { i, option ->
                    Text(
                        option,
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM); onChoose(i) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurface, fontSize = TextSize.body,
                    )
                }
            }
            "text" -> {
                Text(step.title ?: "", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (keyPage != null && step.secret) {
                    TextButton({ open(view, keyPage) }) { Text("Get a key") }
                }
                OutlinedTextField(
                    field, { field = it }, Modifier.fillMaxWidth(), label = { Text(if (step.secret) "Key" else "Answer") }, singleLine = true,
                    visualTransformation = if (step.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    trailingIcon = { TextButton({ if (field.isNotBlank()) onText(field.trim()) }) { Text("Save") } },
                )
            }
            "link" -> {
                // OpenCode's own "Waiting..." line is shown below as the spinner text.
                val hint = step.hint?.takeUnless { it.startsWith("Waiting") }
                Text(
                    hint ?: if (step.code != null) "Open the page, sign in, and enter this code." else "Open the page and sign in.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                step.code?.let { code ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.background).clickable { copy(view, "Code", code) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(code, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, fontSize = TextSize.code, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Text("Tap to copy", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                    }
                }
                step.url?.let { url ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button({ open(view, url) }) { Text("Open page") }
                        TextButton({ copy(view, "Link", url) }) { Text("Copy link") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Waiting for you to finish on the page", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                }
            }
            "done" -> {
                Text(
                    if (signOut) "Signed out of $name." else "Connected. The models of $name are in the OpenCode model list.",
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Button(onCancel) { Text("Done") }
                return@Column
            }
            "error" -> {
                Text(step.text ?: "The sign-in did not finish.", color = MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onAgain) { Text("Try again") }
                    OutlinedButton(onCancel) { Text("Back") }
                }
                return@Column
            }
            else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Starting…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TextButton(onCancel) { Text("Cancel") }
    }
}
