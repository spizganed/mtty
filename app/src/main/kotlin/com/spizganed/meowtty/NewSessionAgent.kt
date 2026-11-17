package com.spizganed.meowtty

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * What the user picked for the new chat: the agent, the Claude Code account, the model with its source, and the effort.
 * One holder, so the screen and [AgentSection] read and change the same choice. Each field is Compose state.
 */
internal class AgentChoice(harness: String, account: String, model: String?, modelSource: String?, effort: String?) {
    var harness by mutableStateOf(harness)
    var account by mutableStateOf(account)
    var model by mutableStateOf(model)
    /** The source of the picked model: the same id can belong to two harnesses, and the tap says which one. */
    var modelSource by mutableStateOf(modelSource)
    var effort by mutableStateOf(effort)

    /** A tap on an agent chip: the model and the effort of the agent before do not carry over. */
    fun pickAgent(h: String) {
        harness = h
        model = null
        modelSource = null
        effort = null
    }

    fun pickModel(id: String?, source: String?) {
        model = id
        modelSource = source
    }
}

/**
 * The Agent part of the New chat screen: the agent chips, the Claude Code account, the model list, the effort, the default of the agent
 * and the permission mode. It reads and changes [choice]; the models come from meowttyd (via the screen).
 */
@Composable
internal fun AgentSection(
    choice: AgentChoice,
    chips: List<String>,
    claudeAccounts: List<ClaudeAccount>,
    models: Map<String, Models>,
    hidden: Map<String, Set<String>>,
    launch: LaunchPrefs,
) {
    val harness = choice.harness
    val account = choice.account
    val model = choice.model
    val modelSource = choice.modelSource
    val effort = choice.effort
    val mode by launch.mode.collectAsState()
    var query by remember { mutableStateOf("") }
    SectionTitle("Agent")
    // The chips come first, so they stay put when the hint under them changes length.
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        chips.forEach { h ->
            Chip(harnessLabel(h), h == harness, brandOfHarness(h)) { choice.pickAgent(h) }
        }
    }
    Text(harnessHint(harness), Modifier.padding(top = Space.sm), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)

    if (harness == "claude" && claudeAccounts.size > 1) {
        SectionTitle("Account")
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            claudeAccounts.forEach { a -> Chip(if (a.signedIn) a.name else "${a.name} · sign in", a.harness == account) { choice.account = a.harness } }
        }
    }

    if (harness == "pi" && listOf("pi", "local").none { models[it]?.list.orEmpty().isNotEmpty() }) {
        // Pi starts without a model: it lists no model until a provider has a key or a Local AI model is installed.
        Text("No model yet. Set a provider key in Settings, Cloud providers, or install a model in Settings, Local AI. Oh My Pi also has /login.", Modifier.padding(top = Space.lg), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
    }
    if (harness != "shell") {
        // Claude Code also runs the OpenRouter models, and pi also runs the models on this phone.
        val sources = modelSources(harness)
        // The same id can sit in two sources (Claude Haiku 5.5 is a Claude model and an OpenCode Go model).
        // Both show, each under its own source, so a tap says which harness serves it.
        val picks = sources.flatMap { h ->
            models[h]?.list.orEmpty().filter { it.usable && it.id !in hidden[h].orEmpty() }.map { h to it }
        }
        // Codex has its own default model, so it shows the effort even with no OpenCode Go model.
        if (picks.isNotEmpty() || harness == "codex") {
          if (picks.isNotEmpty()) {
            SectionTitle("Model")
            var open by remember { mutableStateOf(false) }
            // One row is the picked one: the source of the tap, else the first source that has the model.
            val pickedSource = (picks.firstOrNull { it.second.id == model && it.first == modelSource }
                ?: picks.firstOrNull { it.second.id == model })?.first
            val picked = picks.firstOrNull { it.second.id == model && it.first == pickedSource }?.second
            // The picked model is one row. A tap opens the list of all models.
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Corners.large).background(MaterialTheme.colorScheme.surface)
                    .clickable { open = !open }.padding(horizontal = Space.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val pickedBrand = picked?.let { brandOfModel(it.id + " " + it.name) }
                if (hasBrandIcon(pickedBrand)) {
                    BrandIcon(pickedBrand!!, MaterialTheme.colorScheme.onSurface, 18.dp)
                    Spacer(Modifier.width(Space.md))
                }
                Text(picked?.name ?: "Default", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1)
                val turn by animateFloatAsState(if (open) 180f else 0f, tween(Motion.SMALL), label = "model-arrow")
                Icon(Icons.Rounded.KeyboardArrowDown, if (open) "Hide the models" else "Show the models", Modifier.graphicsLayer { rotationZ = turn }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(open, enter = expandVertically(tween(Motion.SMALL)) + fadeIn(tween(Motion.SMALL)), exit = shrinkVertically(tween(Motion.PRESS)) + fadeOut(tween(Motion.PRESS))) {
                Column(Modifier.padding(top = Space.sm)) {
                    // A long list (pi lists every OpenRouter model) gets a search box. The picked model stays in the list.
                    if (picks.size > 10) {
                        OutlinedTextField(
                            query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search models") }, singleLine = true,
                            shape = Corners.large,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedBorderColor = Color.Transparent,
                            ),
                            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear the search") } },
                        )
                        Spacer(Modifier.height(Space.sm))
                    }
                    val found = picks.filter { (_, m) -> query.isBlank() || m.id == model || m.name.contains(query, true) || m.id.contains(query, true) }
                    if (found.isEmpty()) Text("No model matches.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val listScroll = rememberScrollState()
                    Column(Modifier.heightIn(max = 360.dp).fadeEdges(listScroll, false).verticalScroll(listScroll)) {
                        ModelRow("Default", null, model == null) { choice.pickModel(null, null); open = false }
                        val bySource = found.groupBy { (h, m) -> sourceLabel(h, m) }
                        bySource.entries.forEach { (label, rows) ->
                            if (bySource.size > 1) Row(Modifier.padding(top = Space.md, bottom = Space.xs, start = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                                val brand = rows.firstOrNull()?.first?.let { brandOfHarness(it) }
                                if (hasBrandIcon(brand)) {
                                    BrandIcon(brand!!, MaterialTheme.colorScheme.onSurfaceVariant, 14.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                            }
                            rows.forEach { (h, m) ->
                                val on = m.id == model && h == pickedSource
                                ModelRow(m.name, brandOfModel(m.id + " " + m.name), on) { choice.pickModel(m.id, h); open = false }
                            }
                        }
                    }
                }
            }
          }
            // Each harness has its own levels: Claude effort, pi thinking, OpenCode variants, Codex reasoning.
            // The source of the tap decides when two sources list the same model.
            val owner = (picks.firstOrNull { it.second.id == model && it.first == modelSource } ?: picks.firstOrNull { it.second.id == model })?.first ?: sources.first()
            val levels = newChatEfforts(owner, model, models)
            if (levels.isNotEmpty()) {
                SectionTitle(if (isPiHarness(owner)) "Thinking" else if (owner == "opencode" || owner == "codex") "Reasoning" else "Effort")
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    Chip("Default", effort == null) { choice.effort = null }
                    levels.forEach { e -> Chip(e, e == effort) { choice.effort = e } }
                }
            }
        }
    }
    model?.let { m ->
        val changes by launch.defaultsChanged.collectAsState()
        val saved = remember(harness, changes) { launch.agentDefault(harness) }
        val isDefault = saved != null && saved.model == m && saved.source == modelSource && saved.effort == effort
        TextButton({ launch.setAgentDefault(harness, if (isDefault) null else AgentDefault(m, modelSource, effort)); }, Modifier.padding(top = Space.sm)) {
            Text(if (isDefault) "Default of ${harnessLabel(harness)}: remove" else "Make this the default of ${harnessLabel(harness)}")
        }
    }
    if (harness == "claude") {
        // The mode of the new window. The app keeps the last pick for the next session.
        SectionTitle("Permission mode")
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            PERMISSION_MODES.forEach { (id, label) -> Chip(label, mode == id) { launch.setMode(id); if (id == "bypassPermissions") launch.setBypass(true) } }
        }
        Text(PERMISSION_HELP[mode].orEmpty(), Modifier.padding(top = Space.sm), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
    }

}
