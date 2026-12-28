package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier

/*
 * The skills of an agent in Settings (Agents, an agent, Skills): the SKILL.md folders that the agent reads (mttyd `settings/skills.rs`).
 * A skill page shows who starts it, the switch "only by /name" where the agent reads it (Claude Code), and the SKILL.md text.
 * Reference: the skills page of claude.ai (Customize, Skills): a list with a switch for each skill and a "..." menu.
 */

/** The skills of [harness]: one row each with its description and who starts it; Hermes skills in their category groups. */
@Composable
internal fun SkillsPage(mttyd: Mttyd, harness: String, onSkill: (SkillInfo) -> Unit) {
    LaunchedEffect(harness) { mttyd.send("skills", "harness" to harness) }
    val all by mttyd.skills.collectAsState()
    val s = all?.takeIf { it.harness == harness }
    // Loading, empty and the list cross-fade.
    androidx.compose.animation.Crossfade(if (s == null) 0 else if (s.list.isEmpty()) 1 else 2, animationSpec = UiMotion.fade(), label = "skillsState") { _ ->
    if (s == null) UiSkeletonRows()
    else if (s.list.isEmpty()) UiNote(if (s.shared) "No skills of its own. The Claude Code skills work here too: type /name." else "No skills.")
    else Column { s.list.groupBy { it.group }.forEach { (group, list) ->
        UiGroup(
            header = group,
            footer = "The Claude Code skills work here too: type /name.".takeIf { s.shared && group == s.list.last().group },
        ) {
            list.forEach { k ->
                row {
                    UiRow(
                        k.name, detail = k.description.ifBlank { null }, copy = false, chevron = true,
                        value = if (k.commandOnly) "Only /${k.name}" else "Auto",
                    ) { onSkill(k) }
                }
            }
        }
    } }
    }
}

/**
 * One skill: who starts it (a choice of two where the agent reads the switch), when it changed, and its SKILL.md as a
 * document. Edit opens the file in the file viewer. Remove deletes its folder; [onRemoved] runs when the skill left the list.
 */
@Composable
internal fun SkillPage(mttyd: Mttyd, harness: String, path: String, onRemoved: () -> Unit) {
    LaunchedEffect(harness) { mttyd.send("skills", "harness" to harness) }
    val all by mttyd.skills.collectAsState()
    val s = all?.takeIf { it.harness == harness }
    var asking by remember(path) { mutableStateOf(false) }
    var removed by remember(path) { mutableStateOf(false) }
    val k = s?.list?.firstOrNull { it.path == path } ?: run {
        if (s == null) UiSkeletonRows() else if (removed) LaunchedEffect(Unit) { onRemoved() } else UiNote("This skill is gone.")
        return
    }
    LaunchedEffect(path, k.modified) { mttyd.send("skill-text", "path" to path) }
    val text by mttyd.skillText.collectAsState()
    if (k.description.isNotBlank()) UiNote(k.description)
    s.error?.let { UiNote(it, error = true) }
    if (s.canCommandOnly) {
        UiGroup(header = "Who Starts It", footer = "Changed ${ago(k.modified)}.") {
            row { InvocationChoice("The agent and /${k.name}", "The agent starts it when the task fits the description.", !k.commandOnly) { set(mttyd, harness, k, false) } }
            row { InvocationChoice("Only /${k.name}", "The agent never starts it on its own.", k.commandOnly) { set(mttyd, harness, k, true) } }
        }
    } else UiNote("Type /${k.name} to start it yourself. Changed ${ago(k.modified)}.")
    UiGroup {
        row { UiActionRow("Edit file", icon = UiIcons.Pen) { mttyd.events.tryEmit(Event.Opened(path, false)) } }
        row { UiActionRow("Remove", icon = Icons.Rounded.Delete, destructive = true) { asking = true } }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Remove ${k.name}?") },
        text = { Text("Its folder is deleted." + if ("/.agents/skills/" in path) " Several agents read ~/.agents/skills: all of them lose it." else "") },
        confirmButton = { UiAlertButton("Remove", destructive = true) { mttyd.send("skill-remove", "harness" to harness, "path" to path); removed = true; asking = false } },
        dismissButton = { UiAlertButton("Cancel") { asking = false } },
    )
    val body = text?.takeIf { it.first == path }
    androidx.compose.animation.Crossfade(body, animationSpec = UiMotion.fade(), label = "skillBody") { b ->
        when {
            b == null -> UiSkeletonRows(2)
            b.second == null -> UiNote("Cannot read ${path.substringAfterLast("/skills/")}.", error = true)
            else -> Column(Modifier.padding(top = UiTokens.margin)) { MarkdownDocument(b.second!!.replace(Regex("^---\\n[\\s\\S]*?\\n---\\n?"), "")) }
        }
    }
}

private fun set(mttyd: Mttyd, harness: String, k: SkillInfo, on: Boolean) {
    if (k.commandOnly != on) mttyd.send("skill-command-only", "harness" to harness, "path" to k.path, "on" to on)
}

/** One option of the choice "who starts it": a row with a check on the picked one. */
@Composable
private fun InvocationChoice(title: String, detail: String, on: Boolean, onClick: () -> Unit) {
    UiRow(title, detail = detail, copy = false, trailing = if (on) ({ Icon(Icons.Rounded.Check, "Picked", tint = uiPaletteOf().accent) }) else null, onClick = onClick)
}
