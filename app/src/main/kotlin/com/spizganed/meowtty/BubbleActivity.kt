package com.spizganed.meowtty

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The bubble of one session: its chat and a box to answer, floating over any app. */
class BubbleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val agentd = (application as App).agentd
        intent.getStringExtra(Notify.EXTRA_SESSION)?.let { agentd.attach(it) }
        setContent {
            MaterialTheme(colorScheme = Colors) {
                val chat by agentd.chat.collectAsState()
                val sessions by agentd.sessions.collectAsState()
                val wanted by agentd.wanted.collectAsState()
                val current = sessions.firstOrNull { it.name == wanted }
                var draft by remember { mutableStateOf("") }
                Column(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
                    Text(
                        current?.name ?: "", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Column(Modifier.weight(1f)) { ChatView(agentd, chat, current?.busy == true, current?.path, ready = current?.ready == true) }
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(draft, { draft = it }, Modifier.weight(1f), placeholder = { Text("Answer") }, maxLines = 4)
                        IconButton({
                            if (draft.isNotBlank()) { agentd.echo(draft); agentd.send("send", "text" to draft); draft = "" }
                        }) { Icon(Icons.AutoMirrored.Rounded.Send, "Send", tint = MaterialTheme.colorScheme.primary) }
                    }
                }
            }
        }
    }
}
