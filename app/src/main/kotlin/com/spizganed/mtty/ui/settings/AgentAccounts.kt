package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The agents that get another folder for each account (mttyd accounts.go). OpenCode keeps its accounts itself. */
internal val FOLDER_ACCOUNT_AGENTS = setOf("codex", "antigravity", "pi", "pimono", "grok", "hermes")
private val ACCOUNT_AGENTS = FOLDER_ACCOUNT_AGENTS + "opencode"

/**
 * The accounts of [agent]: the one in use has a check once it is signed in, a tap on another one takes it. A folder agent adds an account by name
 * and signs it in; OpenCode adds one at each sign-in (its page has them).
 */
@Composable
fun AgentAccountsGroup(mttyd: Mttyd, agent: String, agentName: String) {
    val all by mttyd.accountSetup.agentAccounts.collectAsState()
    val accounts = all[agent]
    val folders = agent in FOLDER_ACCOUNT_AGENTS
    var name by remember(agent) { mutableStateOf("") }
    // The typed name stays until mttyd took it: a refused one can be changed.
    var added by remember(agent) { mutableStateOf<String?>(null) }
    LaunchedEffect(accounts) { if (accounts?.any { it.name == added } == true) { name = ""; added = null } }
    var removing by remember { mutableStateOf<AgentAccount?>(null) }
    var renaming by remember { mutableStateOf<AgentAccount?>(null) }
    var signing by remember { mutableStateOf<AgentAccount?>(null) }
    LaunchedEffect(agent) { mttyd.accountSetup.refresh(agent) }

    UiGroup(header = "Accounts") {
        if (accounts == null) row { UiRow("Loading accounts", trailing = { WorkingSpinner() }) }
        else if (accounts.isEmpty()) row { UiRow("Not signed in to any provider", enabled = false) }
        accounts.orEmpty().forEach { a ->
            row {
                UiRow(
                    a.name, copy = false, leading = brandMark(if (folders) agent else a.serviceName),
                    detail = when {
                        folders -> if (a.signedIn == true) "Signed in" else null
                        a.id.isEmpty() -> "From the environment"
                        else -> a.serviceName.takeIf { it != a.name }
                    },
                    // A tap on the account in use signs it in again, where mttyd starts the sign-in.
                    onClick = when {
                        a.id.isEmpty() -> null
                        !a.active -> ({ mttyd.accountSetup.use(agent, a) })
                        folders -> ({ signing = a })
                        else -> null
                    },
                    trailing = {
                        if (a.active && (!folders || a.signedIn == true)) Icon(Icons.Rounded.Check, "In use", Modifier.size(UiTokens.rowChevron), tint = uiPaletteOf().accent)
                        if (folders && a.signedIn != true) UiButton("Sign In", small = true) { signing = a }
                        if (a.id.isNotEmpty()) UiIconButton(UiIcons.Pen, "Rename ${a.name}", { renaming = a })
                        if (a.id.isNotEmpty() && !(folders && a.id == "main")) UiIconButton(Icons.Rounded.Delete, "Remove ${a.name}", { removing = a }, tint = MaterialTheme.colorScheme.error)
                    },
                )
            }
        }
        if (folders) row {
            Row(Modifier.padding(horizontal = UiTokens.gap, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { UiField(name, { name = it }, Modifier.fillMaxWidth(), placeholder = { Text("Name of a new account") }, singleLine = true) }
                Spacer(Modifier.width(8.dp))
                UiButton("Add", enabled = name.isNotBlank()) { added = name.trim(); mttyd.accountSetup.add(agent, name.trim()) }
            }
        }
    }

    if (folders) AgentSignInDialog(
        mttyd, signing != null, agent, agentName, title = "Sign In: ${signing?.name.orEmpty()}", target = signing?.id,
        onDone = { mttyd.accountSetup.refresh(agent) }, onDismiss = { signing = null },
    )
    renaming?.let { a -> RenameAccountDialog(a.name, { mttyd.accountSetup.rename(agent, a, it) }) { renaming = null } }
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("Its sign-in on this phone goes. Chats stay.") },
            confirmButton = { UiAlertButton("Remove", destructive = true) { mttyd.accountSetup.remove(agent, a); removing = null } },
            dismissButton = { UiAlertButton("Cancel") { removing = null } },
        )
    }
}

@Composable
internal fun RenameAccountDialog(old: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember(old) { mutableStateOf(old) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Account") },
        text = { UiField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true) },
        confirmButton = { UiAlertButton("Rename") { if (name.isNotBlank()) { onRename(name.trim()); onDismiss() } } },
        dismissButton = { UiAlertButton("Cancel", onClick = onDismiss) },
    )
}

/** The accounts of the agent of a new chat, where there is more than one. A pick holds for all chats that start from then on. */
@Composable
fun AgentAccountPick(mttyd: Mttyd, harness: String) {
    if (harness !in ACCOUNT_AGENTS) return
    LaunchedEffect(harness) { mttyd.accountSetup.refresh(harness) }
    val all by mttyd.accountSetup.agentAccounts.collectAsState()
    val list = pickableAccounts(all[harness].orEmpty()).filter { it.active || it.signedIn != false }
    if (list.size < 2) return
    UiGroup(header = "Account") {
        list.forEach { a -> row { PickRow(a.name, a.serviceName.takeIf { it.isNotEmpty() && it != a.name }, a.active, null) { mttyd.accountSetup.use(harness, a) } } }
    }
}

/** The "Switch to ..." items of the title menu of a chat of [window]. [pick] closes the menu, then runs. */
@Composable
fun AgentSwitchItems(mttyd: Mttyd, window: String?, pick: (() -> Unit) -> (() -> Unit)) {
    if (window == null || window !in ACCOUNT_AGENTS) return
    LaunchedEffect(window) { mttyd.accountSetup.refresh(window) }
    val all by mttyd.accountSetup.agentAccounts.collectAsState()
    switchTargets(all[window].orEmpty()).forEach { a ->
        UiMenuItem("Switch to ${a.name}", Icons.Rounded.Person, onClick = pick { mttyd.accountSetup.switchChat(a) })
    }
}
