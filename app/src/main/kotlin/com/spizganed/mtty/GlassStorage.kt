package com.spizganed.mtty

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The one segmented control of Storage: the files of the projects folder, the files of the whole Linux system, the space. */
private val STORAGE_PARTS = listOf("Projects", "Files", "Space")

/**
 * Storage in the Glass style: a large title, one segmented control ([STORAGE_PARTS]), and grouped lists. [onMenu] (the top page of the
 * home, at its top folder) puts the menu button in the bar; else the bar has a back arrow. A file opens as a
 * push. A long press on a row shows its actions (Apple: a context menu). The state and the file work stay in FilesScreen.
 */
@Composable
internal fun GlassStorage(
    tab: Int, onTab: (Int) -> Unit, mttyd: Mttyd, listing: DirListing?, system: Boolean, onSystem: (Boolean) -> Unit,
    open: FileView?, onOpen: (FileEntry) -> Unit, busy: Boolean, message: String?, canEdit: Boolean,
    onNewFile: () -> Unit, onImport: () -> Unit, onExport: (FileEntry) -> Unit, onDelete: (FileEntry) -> Unit,
    recent: List<String> = emptyList(), onOpenPath: (String) -> Unit = {}, startLine: (String) -> Int? = { null },
    searching: Boolean = false, onSearch: (Boolean) -> Unit = {}, onSearchHit: (String, Int) -> Unit = { _, _ -> },
    searchQuery: String = "", onSearchQuery: (String) -> Unit = {}, searchCase: Boolean = false, onSearchCase: (Boolean) -> Unit = {},
    onMenu: (() -> Unit)? = null,
) {
    val reduced = Motion.reduced()
    var editing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    var sort by remember { mutableStateOf(prefs.getString("files_sort", "name") ?: "name") }
    var hidden by remember { mutableStateOf(prefs.getBoolean("files_hidden", true)) }
    var filter by remember(listing?.path) { mutableStateOf("") }
    // The git marks of the rows: the status of the repo that holds the folder.
    val statuses by mttyd.git.status.collectAsState()
    val git = listing?.path?.let { statuses[it] }
    LaunchedEffect(listing?.path, tab) { if (tab == 0) listing?.path?.let { mttyd.git.refresh(it) } }
    val openChanges = LocalOpenChanges.current
    // The projects part: the top folder shows each project with its size, branch, changes and last activity (mttyd, storage-projects).
    val projects by mttyd.storage.projects.collectAsState()
    LaunchedEffect(tab, system) { if (tab == 0 && !system) mttyd.storage.scanProjects() }
    val nav = LocalSessionNav.current
    val launchPrefs = remember { LaunchPrefs(prefs) }
    // New Chat opens with the folder picked: it reads the last project, and keeps the agent and model of the last chat.
    val onNewChat: ((String) -> Unit)? = nav?.let { n ->
        { path: String -> launchPrefs.saveLast(path, launchPrefs.lastHarness ?: "claude", launchPrefs.lastModel, launchPrefs.lastEffort, launchPrefs.lastSource); n.newChat() }
    }
    // Three depths: the list, the search page, a file. A push goes deeper; Back comes up. A folder change is a push of the whole page
    // (bar, title and list move together), the same role as every other push. The first listing (null to a folder) cross-fades.
    val depth = when { open != null -> 2; searching -> 1; else -> 0 }
    AnimatedContent(
        StorageNav(depth, open, listing), transitionSpec = {
            val from = initialState.listing?.path
            val to = targetState.listing?.path
            if (targetState.depth == 0 && initialState.depth == 0 && (from == null || to == null)) GlassMotion.morph()
            // Open or close a file or the search: a scale and fade (the page rises out of the list). A folder change is a push.
            else if (targetState.depth != initialState.depth) depthTransition(forward = targetState.depth > initialState.depth, reduced)
            else GlassMotion.push(forward = (to?.length ?: 0) > (from?.length ?: 0), reduced)
        },
        contentKey = { if (it.depth == 0) it.depth to it.listing?.path else it.depth to it.open?.path }, label = "glassFile",
    ) { (d, f, listing) ->
        if (d == 1 && listing != null) FileSearchPage(mttyd, listing.path, searchQuery, onSearchQuery, searchCase, onSearchCase, onSearchHit)
        else if (f != null) FileViewer(mttyd, f, canEdit, startLine = startLine(f.path), onExport = { onExport(FileEntry(f.path.substringAfterLast('/'), false, f.size)) }, onDelete = { onDelete(FileEntry(f.path.substringAfterLast('/'), false, f.size)) })
        else {
        val folder = listing?.path?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { "/" }?.takeIf { it != "root" && it != PROJECTS_ROOT }
        GlassPage(
            if (tab == 0) folder ?: "Storage" else "Storage", copy = tab != 0 || folder == null, menu = onMenu,
            // Each part scrolls on its own under the fixed part control (a scroll of the whole page could not scroll a part).
            scroll = false, foot = 0.dp,
            actions = if (tab == 1) ({ GlassIconButton(Icons.Rounded.Refresh, "Scan Again", { rescanSpace(mttyd) }) })
            else if (tab == 0 && listing != null) ({
                val fade = GlassMotion.fade<Float>()
                val settle = GlassMotion.settle<androidx.compose.ui.unit.IntSize>()
                androidx.compose.animation.AnimatedVisibility(
                    busy, enter = androidx.compose.animation.fadeIn(fade) + androidx.compose.animation.expandHorizontally(settle),
                    exit = androidx.compose.animation.fadeOut(fade) + androidx.compose.animation.shrinkHorizontally(settle),
                ) { GlassSpinner() }
                if (canEdit) GlassIconButton(Icons.Rounded.Add, "New file", onNewFile)
                if (canEdit) GlassIconButton(Icons.Rounded.Download, "Import files", onImport)
                Box {
                    GlassIconButton(Icons.Rounded.MoreVert, "More actions", { menu = true })
                    GlassDropdownMenu(menu, { menu = false }) {
                        val check: @Composable () -> Unit = { androidx.compose.material3.Icon(Icons.Rounded.Check, "On", tint = glassPaletteOf().accent) }
                        listOf("name" to "Sort by Name", "date" to "Sort by Date", "size" to "Sort by Size").forEach { (key, label) ->
                            GlassMenuItem(label, Icons.AutoMirrored.Rounded.Sort, trailing = if (sort == key) check else null) {
                                menu = false; sort = key; prefs.edit().putString("files_sort", key).apply()
                            }
                        }
                        GlassMenuItem("Show Hidden Files", Icons.Rounded.Visibility, trailing = if (hidden) check else null) {
                            menu = false; hidden = !hidden; prefs.edit().putBoolean("files_hidden", hidden).apply()
                        }
                        GlassMenuItem("Search Files", Icons.Rounded.Search) { menu = false; onSearch(true) }
                        if (git?.repo == true && openChanges != null) GlassMenuItem("Changes", Icons.Rounded.Difference) { menu = false; openChanges(listing.path, null) }
                        // Apple: the actions of a row also live in the main interface. Edit shows them on every row.
                        if (canEdit) GlassMenuItem(if (editing) "Done Editing" else "Edit Rows", Icons.Rounded.Edit) { menu = false; editing = !editing }
                    }
                }
            }) else null,
        ) {
            val part = if (tab == 0) (if (system) "Files" else "Projects") else "Space"
            GlassSegmented(STORAGE_PARTS, part, copy = false) {
                if (it == "Space") onTab(1) else { onTab(0); if ((it == "Files") != system) onSystem(it == "Files") }
            }
            Spacer(Modifier.height(GlassTokens.margin))
            // A change of part cross-fades: the content does not snap (Projects and Files share part 0 and change in place).
            val inSpec = GlassMotion.fade<Float>(Motion.SCREEN)
            val outSpec = GlassMotion.fade<Float>()
            androidx.compose.animation.AnimatedContent(tab, Modifier.weight(1f), label = "storagePart", transitionSpec = {
                androidx.compose.animation.fadeIn(inSpec) togetherWith androidx.compose.animation.fadeOut(outSpec)
            }) { tab ->
            if (tab == 0) {
                // Each folder is its own page (the push above), so it has its own scroll.
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = GlassTokens.margin * 2)) {
                    GlassFilesList(
                        listing, system, onSystem, onOpen, message, busy, canEdit && editing, canEdit, onExport, onDelete,
                        sort, hidden, filter, { filter = it }, git, recent, onOpenPath, onChanges = openChanges?.let { o -> { listing?.path?.let { o(it, null) } } },
                        onUp = { mttyd.files.list(it) }, projects = projects, onNewChat = onNewChat, onProjectChanges = openChanges?.let { o -> { path: String -> o(path, null) } },
                    )
                }
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = GlassTokens.margin * 2)) { StorageSpace(mttyd) }
            }
        }
        }
    }
}

/** Ours: the size a page has at the start of its open and at the end of its close: a little under full. */
private const val DEPTH_SCALE = 0.94f

/**
 * Opens or closes a page of Storage (a file, the search): the new page scales up from [DEPTH_SCALE] and fades in over the old one,
 * which stays still under it. A close: the page shrinks and fades out over the list. The spring is the push spring ([GlassMotion.reveal]).
 * [reduced] (Reduce Motion): a cross fade.
 */
private fun depthTransition(forward: Boolean, reduced: Boolean): ContentTransform {
    if (reduced) return GlassMotion.push(forward, true)
    val spring = GlassMotion.reveal()
    return if (forward) (fadeIn(spring) + scaleIn(spring, initialScale = DEPTH_SCALE) togetherWith ExitTransition.None).apply { targetContentZIndex = 1f }
    else (EnterTransition.None togetherWith fadeOut(spring) + scaleOut(spring, targetScale = DEPTH_SCALE)).apply { targetContentZIndex = -1f }
}

/** The state of the Storage push: the depth, the open file and the listing of the page. The listing keys the page only at depth 0. */
private data class StorageNav(val depth: Int, val open: FileView?, val listing: DirListing?)

/** The last non-null [value] (empty before the first): a note that fades out keeps its text while it leaves. */
@Composable
internal fun rememberKept(value: String?): String {
    val kept = remember { arrayOf("") }
    if (value != null) kept[0] = value
    return kept[0]
}

/** The order of the rows: folders first, then by [sort] (name, date: newest first, size: largest first). Hidden: names with a dot. */
internal fun sortedEntries(entries: List<FileEntry>, sort: String, hidden: Boolean, filter: String): List<FileEntry> {
    val shown = entries.filter { (hidden || !it.name.startsWith(".")) && (filter.isBlank() || it.name.contains(filter.trim(), ignoreCase = true)) }
    val by: Comparator<FileEntry> = when (sort) {
        "date" -> compareByDescending { it.mtime }
        "size" -> compareByDescending { it.size }
        else -> compareBy { it.name.lowercase() }
    }
    return shown.sortedWith(compareBy<FileEntry> { !it.dir }.then(by))
}

/** The git kind of a row: the file itself, or for a folder the first changed file in it. Null: no change. */
internal fun gitKind(git: GitStatus?, folder: String, e: FileEntry): String? {
    val root = git?.root ?: return null
    val full = folder.trimEnd('/') + "/" + e.name
    if (full != root && !full.startsWith("$root/")) return null
    val rel = full.removePrefix("$root/")
    return if (e.dir) git.files.firstOrNull { it.path.startsWith("$rel/") }?.let { "modified" }
    else git.files.firstOrNull { it.path == rel }?.kind
}

/** The folders from the start of the tab to [path], each with its full path: the breadcrumbs. */
internal fun crumbs(path: String, system: Boolean): List<Pair<String, String>> {
    val parts = path.trimEnd('/').split('/').filter { it.isNotEmpty() }
    val all = parts.indices.map { i -> parts[i] to "/" + parts.take(i + 1).joinToString("/") }
    val from = if (system) 0 else all.indexOfFirst { it.first == PROJECTS_ROOT }.coerceAtLeast(0)
    return (if (system) listOf("/" to "/") else emptyList()) + all.drop(from)
}

@Composable
private fun GlassFilesList(
    listing: DirListing?, system: Boolean, onSystem: (Boolean) -> Unit, onOpen: (FileEntry) -> Unit, message: String?, busy: Boolean,
    editing: Boolean, canEdit: Boolean, onExport: (FileEntry) -> Unit, onDelete: (FileEntry) -> Unit,
    sort: String, hidden: Boolean, filter: String, onFilter: (String) -> Unit, git: GitStatus?,
    recent: List<String>, onOpenPath: (String) -> Unit, onChanges: (() -> Unit)?, onUp: (String) -> Unit,
    projects: ProjectList? = null, onNewChat: ((String) -> Unit)? = null, onProjectChanges: ((String) -> Unit)? = null,
) {
    val p = glassPaletteOf()
    // Breadcrumbs: a tap goes to that folder.
    // One crumb only (the top folder) says nothing the title does not: no row.
    val settle = GlassMotion.settle<Float>()
    GlassReveal(listing != null && crumbs(listing.path, system).size > 1) {
        listing?.let { l ->
            val list = crumbs(l.path, system)
            val scroll = rememberScrollState()
            LaunchedEffect(l.path) { scroll.animateScrollTo(scroll.maxValue, settle) }
            Row(Modifier.fillMaxWidth().horizontalScroll(scroll), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                list.forEachIndexed { i, (name, path) ->
                    val last = i == list.lastIndex
                    Box(
                        Modifier.pressScale(GlassMotion.PRESS_PILL).heightIn(min = GlassTokens.hit).clip(Corners.pill).clickable(enabled = !last, role = androidx.compose.ui.semantics.Role.Button) { onUp(path) }.padding(horizontal = GlassTokens.gap),
                        contentAlignment = androidx.compose.ui.Alignment.Center,
                    ) {
                        Text(if (name == "root" && path == "/root") "~" else name, style = GlassTokens.subhead, color = if (last) p.label else p.accentText, maxLines = 1)
                    }
                    if (!last) androidx.compose.material3.Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = p.secondary)
                }
            }
        }
    }
    GlassSearchField(filter, onFilter, placeholder = "Filter by name")
    Spacer(Modifier.height(GlassTokens.gap))
    val noteText = rememberKept(message)
    GlassReveal(message != null) { GlassNote(noteText, error = !busy) }
    if (listing == null) { GlassSkeletonRows(6); return }
    // A repo with changes: one row opens the Changes screen.
    val changed = git?.files?.size ?: 0
    if (onChanges != null && git?.repo == true && changed > 0) GlassGroup {
        row { GlassRow("Changes", detail = "${git.branch ?: "HEAD"} · $changed ${if (changed == 1) "file" else "files"} changed", icon = Icons.Rounded.Difference, chevron = true, onClick = onChanges) }
    }
    // The recent files: at the top folders only, and with no filter.
    val top = listing.path.trimEnd('/').let { it.endsWith("/$PROJECTS_ROOT") || it == "/root" || it.isEmpty() }
    if (top && filter.isBlank() && recent.isNotEmpty()) GlassGroup("Recent", flat = true) {
        recent.take(5).forEach { path ->
            row { GlassRow(path.substringAfterLast('/'), detail = shortPath(path.substringBeforeLast('/')), copy = false, icon = Icons.Rounded.History, onClick = { onOpenPath(path) }) }
        }
    }
    val rows = sortedEntries(listing.entries, sort, hidden, filter)
    val empty = listing.entries.isEmpty()
    GlassReveal(empty) { GlassNote("This folder is empty.") }
    val noneText = if (filter.isNotBlank()) "No name in this folder has \"${filter.trim()}\"." else "This folder has only hidden files. Show them in the menu."
    GlassReveal(!empty && rows.isEmpty()) { GlassNote(noneText) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    // The top folder of the projects: a folder row shows what mttyd knows about the project.
    val projectsTop = !system && listing.path.trimEnd('/').endsWith("/$PROJECTS_ROOT")
    // The group fades in and out when no row is left; while the filter changes, GlassGroup animates its size.
    GlassReveal(rows.isNotEmpty()) { GlassGroup(flat = true) {
        rows.forEach { e ->
            row {
                Box {
                    val kind = gitKind(git, listing.path, e)
                    if (projectsTop && e.dir && !editing) {
                        val full = listing.path.trimEnd('/') + "/" + e.name
                        ProjectRow(e.name, full, projects?.items?.firstOrNull { it.path == full }, onNewChat, onProjectChanges, onClick = { onOpen(e) },
                            menu = if (!canEdit) emptyList() else listOf(
                                RowAction("Export as .tar", Icons.Rounded.Download) { onExport(e) },
                                RowAction("Delete", Icons.Rounded.Delete, destructive = true) { onDelete(e) },
                            ))
                    } else GlassRow(
                        e.name, copy = false, icon = if (e.dir) Icons.Rounded.Folder else Icons.Rounded.Description, value = if (e.dir || editing) null else sizeText(e.size),
                        chevron = e.dir && !editing, onLongClick = if (canEdit) ({ menuFor = e.name }) else null,
                        trailing = if (editing) ({
                            GlassIconButton(Icons.Rounded.Download, if (e.dir) "Export ${e.name} as .tar" else "Export ${e.name}", { onExport(e) })
                            Spacer(Modifier.width(Space.sm))
                            GlassIconButton(Icons.Rounded.Delete, "Delete ${e.name}", { onDelete(e) })
                        }) else if (canEdit) ({
                            kind?.let { KindBadge(it); Spacer(Modifier.width(Space.sm)) }
                            RowMoreButton("More for ${e.name}") { menuFor = e.name }
                        }) else kind?.let { k -> { KindBadge(k) } },
                        onClick = { onOpen(e) },
                    )
                    GlassDropdownMenu(menuFor == e.name, { menuFor = null }) {
                        GlassMenuItem(if (e.dir) "Export as .tar" else "Export", Icons.Rounded.Download) { menuFor = null; onExport(e) }
                        GlassMenuItem("Delete", Icons.Rounded.Delete, destructive = true) { menuFor = null; onDelete(e) }
                    }
                }
            }
        }
    } }
}

/**
 * A project in the top folder of Projects: the name, the last activity, a pill for the changes (orange: you have work to commit;
 * green: clean), the branch and the size, and the actions New Chat and Changes. [info] null or loading: grey bars until mttyd answers.
 */
@Composable
private fun ProjectRow(
    name: String, path: String, info: ProjectInfo?, onNewChat: ((String) -> Unit)?, onChanges: ((String) -> Unit)?,
    onClick: () -> Unit, menu: List<RowAction>,
) {
    val loading = info == null || info.loading
    val changed = info?.changed
    val repo = info?.branch != null
    GlassInfoRow(
        name, icon = Icons.Rounded.Folder, chevron = true, onClick = onClick, menu = menu,
        detail = if (info == null) null else if (info.last > 0) "Last activity ${ago(info.last)}" else "No activity yet",
        status = when { loading || changed == null -> null; changed > 0 -> "$changed changed"; else -> "Clean" },
        tone = if ((changed ?: 0) > 0) PillTone.Act else PillTone.Good,
        statusIcon = if (!loading && changed == 0) Icons.Rounded.Check else null,
        facts = if (info == null || info.loading) emptyList() else listOfNotNull(
            info.branch, if (info.repos > 0) "${info.repos} repos" else null, bytesText(info.bytes),
        ),
        loading = loading,
        actions = if (loading) emptyList() else listOfNotNull(
            onNewChat?.let { n -> RowAction("New Chat", Icons.Rounded.Forum) { n(path) } },
            if (onChanges != null && repo && (changed ?: 0) > 0) RowAction("Changes", Icons.Rounded.Difference) { onChanges(path) } else null,
        ),
    )
}
