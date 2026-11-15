package com.spizganed.meowtty

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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

/**
 * The Workspace part of the New chat screen: the folder, the list of folders, the folder path of "Other folder" and the branch.
 * It owns the state of its own widgets (the create form, the open list). The choice (project, path, branch) belongs to the screen:
 * this part reads it and reports a change through the callbacks.
 */
@Composable
internal fun WorkspaceSection(
    meowttyd: Meowttyd,
    projects: List<Project>,
    project: String?,
    onProject: (String?) -> Unit,
    otherPath: String,
    onOtherPath: (String) -> Unit,
    branches: BranchInfo?,
    branchPick: String?,
    onBranchOpen: () -> Unit,
    busyPaths: Set<String>,
    onTrash: (Project) -> Unit,
    onClone: () -> Unit,
    onFind: () -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Workspace", Modifier.weight(1f).padding(top = Space.sm, bottom = Space.sm),
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
        )
        IconButton({ creating = !creating }) { Icon(Icons.Rounded.Add, "New project", tint = MaterialTheme.colorScheme.primary) }
    }
    AnimatedVisibility(creating) {
        Column(Modifier.padding(bottom = Space.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it.trim() }, Modifier.weight(1f), label = { Text("New project name") }, singleLine = true)
                Spacer(Modifier.width(Space.sm))
                Button({
                    meowttyd.send("project-new", "name" to name)
                    name = ""
                    creating = false
                }, enabled = name.isNotEmpty()) { Text("Create") }
            }
            TextButton({
                creating = false
                onClone()
            }) { Text("Clone from GitHub") }
            TextButton({ onFind() }) { Text("Find repos") }
        }
    }
    if (projects.isEmpty()) {
        Text("No workspaces yet. Tap + to make one, find repos, or start in the Linux system.", Modifier.padding(vertical = Space.md), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
    }
    // The picked folder is one row. The list of all folders starts closed; a tap on the row opens it, a pick closes it.
    var folderOpen by remember { mutableStateOf(false) }
    val pickedProject = projects.firstOrNull { it.path == project }
    // "Other folder" keeps its field open while the user types, also when the text is "/" or a known folder for a moment.
    var otherMode by remember { mutableStateOf(false) }
    val otherOn = otherMode || (project != null && project != "/" && pickedProject == null)
    FolderRow(
        when { project == "/" -> Icons.Rounded.Dns; otherOn -> Icons.Rounded.FolderOpen; else -> Icons.Rounded.Folder },
        when { project == "/" -> "Linux system"; pickedProject != null -> pickedProject.name; project != null -> project!!.substringAfterLast('/').ifEmpty { "/" }; else -> "Pick a workspace" },
        when {
            project == "/" -> "The whole system, from /"
            pickedProject != null -> when { pickedProject.branch == null -> "folder, no git"; pickedProject.changed == 0 -> pickedProject.branch; else -> "${pickedProject.branch} · ${pickedProject.changed} changed" }
            project != null -> project!!
            else -> "Tap to choose"
        },
        on = false, arrow = folderOpen,
    ) { folderOpen = !folderOpen }
    AnimatedVisibility(folderOpen, enter = expandVertically(tween(Motion.SMALL)) + fadeIn(tween(Motion.SMALL)), exit = shrinkVertically(tween(Motion.PRESS)) + fadeOut(tween(Motion.PRESS))) {
        val folderScroll = rememberScrollState()
        Column(Modifier.padding(top = Space.sm).heightIn(max = 320.dp).fadeEdges(folderScroll, false).verticalScroll(folderScroll), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            projects.forEach { p ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Corners.medium).background(MaterialTheme.colorScheme.surface)
                        .clickable { onProject(p.path); otherMode = false; folderOpen = false }.padding(start = Space.lg),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = Space.xs)) {
                        Text(p.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when { p.branch == null -> "folder, no git"; p.changed == 0 -> p.branch; else -> "${p.branch} · ${p.changed} changed" },
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption,
                        )
                    }
                    if (p.path == project) Icon(Icons.Rounded.Check, "Picked", tint = MaterialTheme.colorScheme.primary)
                    if (p.saved) IconButton({ meowttyd.send("workspace-remove", "path" to p.path) }) { Icon(Icons.Rounded.Close, "Remove ${p.name} from the list", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    else IconButton({ onTrash(p) }) { Icon(Icons.Rounded.Delete, "Move ${p.name} to trash", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            // Not only projects: the whole Linux system, so an agent can set up or repair it, and any other folder.
            FolderRow(Icons.Rounded.Dns, "Linux system", "The whole system, from /", project == "/", compact = true) { onProject("/"); otherMode = false; folderOpen = false }
            FolderRow(Icons.Rounded.FolderOpen, "Other folder", "Any folder of the Linux system", otherOn, compact = true) {
                otherMode = true
                onProject(otherPath.ifBlank { "/root" })
                if (otherPath.isBlank()) onOtherPath("/root")
                folderOpen = false
            }
        }
    }
    AnimatedVisibility(otherOn) {
        OutlinedTextField(
            otherPath, { onOtherPath(it.trim()); if (it.isNotBlank()) onProject(it.trim()) },
            Modifier.fillMaxWidth().padding(top = Space.xs), label = { Text("Folder path") }, singleLine = true, shape = Corners.large,
        )
        TextButton({ meowttyd.send("workspace-add", "path" to otherPath) }, enabled = otherPath.startsWith("/")) { Text("Save as a workspace") }
    }
    // The branch. A pick other than the checked-out one changes the folder at Start.
    if (branches != null && branches.list.size > 1) {
        SectionTitle("Branch")
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Chip(branchPick ?: branches.current, true) { onBranchOpen() }
        }
        val other = branchPick != null && branchPick != branches.current
        if (other) Text(
            if (project in busyPaths) "Another chat uses this workspace. A worktree gives this chat its own folder."
            else if (branches.dirty) "This workspace has changes. Start asks what to do." else "Start switches the workspace to this branch.",
            Modifier.padding(top = Space.sm), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
    }

}
