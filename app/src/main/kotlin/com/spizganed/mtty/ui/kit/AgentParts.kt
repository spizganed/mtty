package com.spizganed.mtty.ui.kit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.only
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp


/**
 * The short tag of an effort level for a pill: "min", "low", "med", "high", "xhigh" or "ultra". Null for no level or "default"
 * (the agent's own default). A level the list does not know keeps its own name.
 */
internal fun effortTag(level: String?): String? {
    val l = level?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "default" } ?: return null
    return when (l) {
        "minimal", "min", "none", "off" -> "min"
        "low" -> "low"
        "medium", "med" -> "med"
        "high" -> "high"
        "xhigh", "x-high", "extra-high", "extra high", "very high" -> "xhigh"
        "max", "ultra", "ultrathink", "maximum" -> "ultra"
        else -> l
    }
}

/** Full readable label for an effort level in a pill (matches the pill's regular font). */
internal fun effortText(level: String?): String? {
    val l = level?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "default" } ?: return null
    return when (l) {
        "none", "off" -> "Off"
        "minimal", "min" -> "Minimal"
        "low" -> "Low"
        "medium", "med" -> "Medium"
        "high" -> "High"
        "xhigh", "x-high", "extra-high", "extra high", "very high" -> "XHigh"
        "max", "maximum" -> "Max"
        "ultra", "ultrathink" -> "Ultra"
        else -> l.replaceFirstChar { it.uppercase() }
    }
}

/** The effort level in words, in quiet gray. */
@Composable
internal fun EffortMark(level: String?) {
    val tag = effortTag(level) ?: return
    Text(effortText(level) ?: tag, style = UiTokens.subhead, color = uiPaletteOf().secondary, maxLines = 1, softWrap = false)
}

/**
 * The model pill of New Chat and of the message box: `[agent mark] Short name Effort`, with no line round it: it sits in the message box. A long name gives way to the effort.
 * [harness] gives the single agent mark; a brand with no mark shows nothing. [name] is the short model or agent name.
 * [suffix] follows the name (the permission mode of a chat).
 */
@Composable
fun ModelAgentPill(
    harness: String?, name: String, effort: String?, label: String, modifier: Modifier = Modifier,
    suffix: androidx.compose.ui.text.AnnotatedString? = null, maxWidth: Dp = 160.dp, onClick: () -> Unit,
) {
    val p = uiPaletteOf()
    val harnessMark = harness?.let(::brandOfHarness)?.takeIf { hasBrandIcon(it) }
    val text = androidx.compose.ui.text.buildAnnotatedString { append(name); suffix?.let { append(" · "); append(it) } }
    UiPickPill(
        text, label, modifier, maxWidth = maxWidth, line = false,
        leading = harnessMark?.let { b -> { BrandIcon(b, p.label, UiTokens.pillIcon) } },
        after = effortTag(effort)?.takeIf { ChatLook.effortStyle != EffortStyle.Hidden }?.let { { EffortMark(effort) } }, height = UiTokens.composerButton,
        onClick = onClick,
    )
}

/** One item in [AgentStrip]: its harness id, display name, and brand mark id (defaults to [brandOfHarness]). */
internal data class AgentChipItem(val id: String, val name: String, val brand: String? = brandOfHarness(id))

/**
 * Compact horizontal row of selectable agent chips for the unified agent/model/effort dialog.
 * Shows only the agent's own brand icon and name.
 */
@Composable
internal fun AgentStrip(
    items: List<AgentChipItem>,
    selectedId: String,
    modifier: Modifier = Modifier,
    onPick: (String) -> Unit,
) {
    val p = uiPaletteOf()
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            val selected = item.id == selectedId
            val bg by androidx.compose.animation.animateColorAsState(
                if (selected) p.accent.copy(alpha = UiTokens.BUTTON_LINE) else p.edge,
                UiMotion.fade(), label = "agentChipLine",
            )
            val ink by androidx.compose.animation.animateColorAsState(
                if (selected) p.label else p.secondary,
                UiMotion.fade(), label = "agentChipInk",
            )
            Row(
                Modifier.pressScale(UiMotion.PRESS_PILL).heightIn(min = 40.dp)
                    .pillLine(bg)
                    .selectable(selected, role = Role.RadioButton) { if (!selected) onPick(item.id) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item.brand?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, ink, 16.dp) }
                Text(
                    item.name,
                    style = UiTokens.subhead.copy(fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal),
                    color = ink,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The icon of a project (`Project.icon`, found by mttyd `settings/projecticon.rs`): the picture, cropped to a rounded square. With no
 * icon, or while it loads, [fallback] shows (nothing by default), so a row keeps its look.
 */
@Composable
fun ProjectIcon(path: String?, size: Dp, fallback: (@Composable () -> Unit)? = null) {
    val mttyd = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd
    if (path == null) { fallback?.invoke(); return }
    val pic = mttyd.images[path]
    // The key holds "no picture": a picture that the cache dropped is asked again. The decode runs off the main thread (Mttyd.icon).
    androidx.compose.runtime.LaunchedEffect(path, pic == null) { mttyd.icon(path) }
    when (pic) {
        is Pic.Ready -> androidx.compose.foundation.Image(
            pic.bitmap, null, Modifier.size(size).clip(RoundedCornerShape(size * PROJECT_ICON_ROUND)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        else -> fallback?.invoke()
    }
}

/**
 * The icon of the project that holds [path]: the project folder, its main repo, one repo of a group, or a folder below one
 * (the longest match wins). Null for no match, for "/" and for the home folder.
 */
internal fun projectIconAt(projects: List<Project>, path: String?): String? {
    val at = path?.trimEnd('/')?.takeIf { it.isNotEmpty() && it != "/root" } ?: return null
    var best: String? = null
    var bestLen = -1
    fun test(root: String?, icon: String?) {
        val r = root?.trimEnd('/') ?: return
        if (icon != null && r.length > bestLen && (at == r || at.startsWith("$r/"))) { best = icon; bestLen = r.length }
    }
    projects.forEach { pr ->
        test(pr.path, pr.icon); test(pr.dir, pr.icon)
        // A repo of a group has its own icon, or the one of the group.
        pr.repos.forEach { test(it.path, it.icon ?: pr.icon) }
    }
    return best
}

/** The project icon for [path] (see [projectIconAt]) at [size]. It shows nothing when the project has no icon, so a row keeps its look. */
@Composable
fun ProjectIconAt(path: String?, size: Dp) {
    val projects by (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).mttyd.projects.collectAsState()
    val icon = remember(projects, path) { projectIconAt(projects, path) }
    ProjectIcon(icon, size)
}

/** The icon of the project with the name [name] (a project or one repo of a group), or null. */
internal fun projectIconOf(projects: List<Project>, name: String?): String? =
    name?.let { n -> projects.firstOrNull { it.name == n }?.icon ?: projects.firstOrNull { p -> p.repos.any { it.name == n } }?.icon }

/** Ours: the corner of a project icon, as a part of its size. */
private const val PROJECT_ICON_ROUND = 0.25f

/** The harness id of a plain shell (mttyd: "new" with harness "shell"). */
internal const val SHELL = "shell"
