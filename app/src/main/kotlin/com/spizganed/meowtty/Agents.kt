package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The agents page of Settings: each agent is installed or removed here. A new app has none installed. */
@Composable
fun AgentsPanel(agentd: Agentd, agents: List<Agent>) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val system by agentd.system.collectAsState()
    LaunchedEffect(Unit) { agentd.send("system") }
    var removing by remember { mutableStateOf<Agent?>(null) }
    Spacer(Modifier.height(8.dp))
    Text("Choose the agents you want. Each one downloads on its own. You can remove one at any time. Pi is the best fit for models on this phone.", color = muted, fontSize = TextSize.small)
    agents.forEach { a ->
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                brandOfHarness(a.id)?.let { b ->
                    if (hasBrandIcon(b)) {
                        BrandIcon(b, MaterialTheme.colorScheme.primary, 18.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                }
                Text(a.name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = TextSize.heading)
                when {
                    a.busy != null -> WorkingSpinner()
                    a.installed -> OutlinedButton({ removing = a }) { Text("Remove") }
                    else -> Button({ agentd.send("agent-install", "id" to a.id) }) { Text("Install") }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(a.about, color = muted, fontSize = TextSize.small)
            if (a.busy != null) Text(
                (if (a.busy == "install") "Installing: " else "Removing: ") + a.line, Modifier.padding(top = 6.dp),
                color = muted, fontSize = TextSize.caption, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (a.installed && a.busy == null) Text("Installed", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary, fontSize = TextSize.caption)
            a.error?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error, fontSize = TextSize.small, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
    // Update everything: the distro packages and each installed agent.
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        if (system.running) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WorkingSpinner()
                Spacer(Modifier.width(10.dp))
                Text(system.line, color = muted, fontSize = TextSize.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        } else {
            OutlinedButton({ agentd.send("system-update") }, Modifier.fillMaxWidth()) { Text("Update the Linux system and the agents") }
            system.error?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error, fontSize = TextSize.small, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${a.name}?") },
            text = { Text("The program is deleted from the Linux system. Your chats and settings stay. You can install it again later.") },
            confirmButton = { TextButton({ agentd.send("agent-remove", "id" to a.id); removing = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
}
