package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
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

/** The Skills row of an agent page: the count, a tap opens the list. Hidden when the agent has no skills and takes none. */
@Composable
internal fun AgentSkillsRow(mttyd: Mttyd, harness: String, onOpen: () -> Unit) {
    LaunchedEffect(harness) { mttyd.send("skills", "harness" to harness) }
    val all by mttyd.skills.collectAsState()
    val s = all?.takeIf { it.harness == harness } ?: return
    if (s.list.isEmpty() && !s.shared) return
    GlassGroup(header = "Skills", footer = if (s.list.isEmpty()) "The Claude Code skills work here by /name: mtty sends their text." else null) {
        row { GlassRow("Skills", icon = Icons.Rounded.AutoAwesome, value = "${s.list.size}", chevron = true, onClick = onOpen) }
    }
}

/** The skills of [harness]: one row each with its description and who starts it; Hermes skills in their category groups. */
@Composable
internal fun SkillsPage(mttyd: Mttyd, harness: String, onSkill: (SkillInfo) -> Unit) {
    LaunchedEffect(harness) { mttyd.send("skills", "harness" to harness) }
    val all by mttyd.skills.collectAsState()
    val s = all?.takeIf { it.harness == harness }
    // Loading, empty and the list cross-fade.
    androidx.compose.animation.Crossfade(if (s == null) 0 else if (s.list.isEmpty()) 1 else 2, animationSpec = GlassMotion.fade(), label = "skillsState") { _ ->
    if (s == null) GlassSkeletonRows()
    else if (s.list.isEmpty()) GlassNote("No skills. A skill is a folder with a SKILL.md file in the skill folder of the agent.")
    else Column { s.list.groupBy { it.group }.forEach { (group, list) ->
        GlassGroup(
            header = group ?: "Skills",
            footer = if (group == s.list.last().group) listOfNotNull(
                "Auto: the agent starts the skill when the task fits its description; you can also type /name. Only /name: only you start it.",
                if (s.shared) "The Claude Code skills work here by /name too: mtty sends their text." else null,
            ).joinToString(" ") else null,
        ) {
            list.forEach { k ->
                row {
                    GlassRow(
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
 * document. Edit opens the file in the file viewer.
 */
@Composable
internal fun SkillPage(mttyd: Mttyd, harness: String, path: String) {
    val all by mttyd.skills.collectAsState()
    val s = all?.takeIf { it.harness == harness }
    val k = s?.list?.firstOrNull { it.path == path } ?: run { GlassSkeletonRows(); return }
    LaunchedEffect(path, k.modified) { mttyd.send("skill-text", "path" to path) }
    val text by mttyd.skillText.collectAsState()
    if (k.description.isNotBlank()) GlassNote(k.description)
    s.error?.let { GlassNote(it, error = true) }
    if (s.canCommandOnly) {
        GlassGroup(header = "Who Starts It", footer = "Changed ${ago(k.modified)}. The switch writes disable-model-invocation in the SKILL.md.") {
            row { InvocationChoice("The agent and /${k.name}", "The agent starts it when the task fits the description.", !k.commandOnly) { set(mttyd, harness, k, false) } }
            row { InvocationChoice("Only /${k.name}", "The agent never starts it on its own.", k.commandOnly) { set(mttyd, harness, k, true) } }
        }
    } else GlassNote("This agent starts a skill when the task fits its description; type /${k.name} to start it yourself. It has no setting for only /name. Changed ${ago(k.modified)}.")
    GlassGroup {
        row { GlassActionRow("Edit file", icon = Icons.Rounded.Edit) { mttyd.events.tryEmit(Event.Opened(path, false)) } }
    }
    val body = text?.takeIf { it.first == path }
    androidx.compose.animation.Crossfade(body, animationSpec = GlassMotion.fade(), label = "skillBody") { b ->
        when {
            b == null -> GlassSkeletonRows(2)
            b.second == null -> GlassNote("Cannot read ${path.substringAfterLast("/skills/")}.", error = true)
            else -> Column(Modifier.padding(top = GlassTokens.margin)) { MarkdownDocument(b.second!!.replace(Regex("^---\\n[\\s\\S]*?\\n---\\n?"), "")) }
        }
    }
}

private fun set(mttyd: Mttyd, harness: String, k: SkillInfo, on: Boolean) {
    if (k.commandOnly != on) mttyd.send("skill-command-only", "harness" to harness, "path" to k.path, "on" to on)
}

/** One option of the choice "who starts it": a row with a check on the picked one. */
@Composable
private fun InvocationChoice(title: String, detail: String, on: Boolean, onClick: () -> Unit) {
    GlassRow(title, detail = detail, copy = false, trailing = if (on) ({ Icon(Icons.Rounded.Check, "Picked", tint = glassPaletteOf().accentText) }) else null, onClick = onClick)
}
