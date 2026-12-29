package com.spizganed.mtty.ui.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.spizganed.mtty.App
import com.spizganed.mtty.Notify
import com.spizganed.mtty.ui.kit.Motion
import com.spizganed.mtty.daemon.LinuxKey
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.keys.ImportResult
import com.spizganed.mtty.keys.KeyContents
import com.spizganed.mtty.keys.KeyDesk
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.KeyField
import com.spizganed.mtty.keys.KeyImport
import com.spizganed.mtty.keys.KeyKind
import com.spizganed.mtty.keys.KeyKinds
import com.spizganed.mtty.keys.KeyReader
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.SshKeys
import com.spizganed.mtty.keys.variableOf
import com.spizganed.mtty.keys.variableProblem
import com.spizganed.mtty.ui.kit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ASK_INFO = "mtty asks you before each use of this key and shows the command, if there is one. The agent waits for your answer, and gets no key while mtty is closed."

/** The pages of Keys. [depth]: a deeper one slides in from the right. */
private enum class KeysAt(val depth: Int) { List(0), Kinds(1), Entry(1), Form(2), Import(2) }

/** Settings, Keys: the entries in mtty, what lies in Linux, the open questions of agents, and the pages under them. It draws its own frames. */
@Composable
internal fun KeysPage(mttyd: Mttyd, scroll: ScrollState, onBack: () -> Unit) {
    val desk = (LocalContext.current.applicationContext as App).keys
    val scope = rememberCoroutineScope()
    var at by remember { mutableStateOf(KeysAt.List) }
    var shown by remember { mutableStateOf(0L) }
    var form by remember { mutableStateOf<KeyForm?>(null) }
    var imported by remember { mutableStateOf<ImportResult?>(null) }
    var kdbxData by remember { mutableStateOf<ByteArray?>(null) }
    /** The list of kinds gives a new one to the open form. */
    var choosing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    fun edit(f: KeyForm) { form = f; choosing = false; at = KeysAt.Form }
    fun back() { at = when (at) { KeysAt.Kinds -> if (choosing) KeysAt.Form else KeysAt.List; KeysAt.Form -> if (form?.added != null) KeysAt.Entry else KeysAt.List; KeysAt.Import -> KeysAt.Kinds; else -> KeysAt.List } }
    /** One entry opens as a form. More of them are kept as they are. */
    fun take(read: () -> List<KeyDraft>) {
        note = null
        scope.launch {
            var got = emptyList<KeyDraft>()
            val error = tryKey { got = read(); if (got.size > 1) got.forEach { desk.vault.put(it) } }
            note = when { error != null -> error to true; got.size > 1 -> "Added ${got.size} keys." to false; else -> null }
            if (error == null && got.size == 1) edit(KeyForm(got[0]).apply { changed = true }) else at = KeysAt.List
        }
    }
    BackHandler(at != KeysAt.List) { back() }
    val reduced = Motion.reduced()
    AnimatedContent(at, transitionSpec = { UiMotion.push(targetState.depth >= initialState.depth, reduced) }, label = "keys") { place ->
        when (place) {
            KeysAt.List -> KeyList(mttyd, desk, scroll, note, onBack, onAdd = { note = null; choosing = false; at = KeysAt.Kinds }, onOpen = { shown = it; at = KeysAt.Entry }, onNote = { note = it }) { l -> take { desk.readLinux(l.path, l.names) } }
            KeysAt.Kinds -> KindList(
                choosing, ::back, onRead = ::take,
                onImport = { res -> imported = res; at = KeysAt.Import },
                onKdbx = { kdbxData = it },
            ) { k ->
                if (choosing) { form?.service = k.id; form?.changed = true; back() } else edit(KeyForm(KeyReader.form(k)))
            }
            KeysAt.Entry -> EntryPage(desk.vault, shown, ::back) { edit(it) }
            KeysAt.Form -> form?.let { f -> FormPage(f, desk.vault, ::back, onKind = { choosing = true; at = KeysAt.Kinds }) { note = null; at = if (f.added != null) KeysAt.Entry else KeysAt.List } }
            KeysAt.Import -> imported?.let { r ->
                KeyImportPage(r, desk.vault, ::back) { words ->
                    imported = null
                    note = words to false
                    at = KeysAt.List
                }
            }
        }
    }
    kdbxData?.let { bytes ->
        KdbxPasswordDialog(bytes, onDismiss = { kdbxData = null }) { res ->
            kdbxData = null
            imported = res
            at = KeysAt.Import
        }
    }
}

@Composable
private fun Page(title: String, onBack: () -> Unit, scroll: ScrollState = rememberScrollState(), copy: Boolean = true, action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) =
    ScreenFrame(title, onBack, action = action, copy = copy) { Column(Modifier.padding(horizontal = UiTokens.margin).scrollFaded(scroll).padding(bottom = Space.xxl)) { content() } }

private const val SEARCH_FROM = 8

@Composable
private fun KeyList(mttyd: Mttyd, desk: KeyDesk, scroll: ScrollState, note: Pair<String, Boolean>?, onBack: () -> Unit, onAdd: () -> Unit, onOpen: (Long) -> Unit, onNote: (Pair<String, Boolean>) -> Unit, onCopy: (LinuxKey) -> Unit) {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unlock = rememberScreenLock()
    val keys by desk.vault.keys.collectAsState()
    val linux by mttyd.keys.inLinux.collectAsState()
    var query by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var exportConfirm by remember { mutableStateOf(false) }
    var shownLinux by remember { mutableStateOf<LinuxKey?>(null) }
    val saveExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val lost = ArrayList<String>()
            val err = tryKey {
                val bytes = KeyImport.exportBitwarden(desk.vault, lost::add)
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw java.io.IOException()
            }
            onNote(if (err != null) err to true else if (lost.isNotEmpty()) "Exported without ${lost.joinToString()}: cannot be opened." to true else "Exported to Bitwarden JSON." to false)
        }
    }
    LaunchedEffect(Unit) { mttyd.keys.scan() }
    var about by remember { mutableStateOf(false) }
    if (about) UiInfoDialog("Keys", info = "Agents see the names of your keys and use them in commands, and mtty hides the values in the output. SSH keys never leave the app. Other keys can reach Linux, where a harmful program could read them.") { about = false }
    Page("Keys", onBack, scroll, action = {
        Row {
            UiIconButton(UiIcons.Info, "About Keys", { about = true })
            UiIconButton(Icons.Rounded.Add, "Add", onAdd)
            if (keys.any { it.until == null }) {
                Box {
                    UiIconButton(Icons.Rounded.MoreVert, "More", { menuOpen = true })
                    UiDropdownMenu(menuOpen, { menuOpen = false }) {
                        UiMenuItem("Export as Bitwarden JSON", Icons.Rounded.Upload) {
                            menuOpen = false
                            exportConfirm = true
                        }
                    }
                }
            }
        }
    }) {
        Column(Modifier.padding(bottom = UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) { PcCards(); KeyCards(null) }
        if (keys.size >= SEARCH_FROM) UiSearchField(query, { query = it }, Modifier.padding(bottom = UiTokens.gap), placeholder = "Search keys")
        val found = keys.sortedBy { it.name.lowercase() }.filter { k ->
            val kind = KeyKinds.of(k.service)
            keys.size < SEARCH_FROM || (listOf(k.name, kind.title, kind.words) + k.fields.map { it.variable }).any { it.contains(query.trim(), ignoreCase = true) }
        }
        if (keys.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = Space.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(UiTokens.gap),
            ) {
                Box(
                    Modifier.size(52.dp).glass(Corners.row),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Key, null, Modifier.size(UiTokens.rowIcon), tint = p.secondary)
                }
                Text("No keys yet", style = UiTokens.body, color = p.secondary)
                UiButton("Add", icon = Icons.Rounded.Add, prominent = true, onClick = onAdd)
            }
        } else {
            if (found.isNotEmpty()) {
                UiGroup {
                    found.forEach { k -> row { UiRow(k.name, null, copy = false, leading = { KeyMark(k.service) }, value = if (k.until != null) "Only now" else "Asks".takeIf { k.ask }, chevron = true) { onOpen(k.added) } } }
                }
            } else {
                UiNote("No matches.")
            }
        }
        note?.let { UiNote(it.first, error = it.second) }
        linux?.takeIf { it.isNotEmpty() }?.let { all ->
            UiGroup(header = "In Linux") {
                all.forEach { l -> row {
                    val file = l.path.isNotEmpty() && l.service != "gpg"
                    val here = keys.any { it.ssh && it.fingerprint in l.names }
                    val title = l.title.ifEmpty { l.path.trimEnd('/').substringAfterLast('/').ifEmpty { l.what } }
                    val detail = l.detail.ifEmpty { null }
                    val icon = l.icon.ifEmpty { KeyKinds.of(l.service).icon }
                    UiRow(
                        title,
                        detail,
                        copy = false,
                        detailLines = 1,
                        leading = { KeyIcon(icon) },
                        value = "In mtty".takeIf { here },
                        trailing = if (file && !here) ({ UiIconButton(Icons.Rounded.ContentCopy, "Copy into mtty", { onCopy(l) }) }) else null,
                        onClick = { shownLinux = l },
                    )
                } }
            }
        }
    }
    if (exportConfirm) UiAlert(
        { exportConfirm = false },
        { Text("Export Keys") },
        { Text("Anyone with the file can read your keys.") },
        { UiAlertButton("Export") { exportConfirm = false; unlock("Export keys") { saveExport.launch("mtty-keys.json") } } },
        { UiAlertButton("Cancel") { exportConfirm = false } },
    )
    shownLinux?.let { l ->
        val file = l.path.isNotEmpty() && l.service != "gpg"
        val here = keys.any { it.ssh && it.fingerprint in l.names }
        val title = l.title.ifEmpty { l.path.trimEnd('/').substringAfterLast('/').ifEmpty { l.what } }
        val lines = (listOf(l.what.takeIf { it != title }, l.detail, l.path) + l.names).filterNotNull().filter { it.isNotEmpty() }.distinct()
        UiAlert(
            { shownLinux = null },
            { Text(title) },
            { Text(lines.joinToString("\n"), style = UiTokens.footnote.copy(fontFamily = FontFamily.Monospace)) },
            {
                if (file && !here) UiAlertButton("Copy") { shownLinux = null; onCopy(l) }
                else UiAlertButton("Close") { shownLinux = null }
            },
            if (file && !here) ({ UiAlertButton("Close") { shownLinux = null } }) else null,
        )
    }
}

/** What the pages of PCs want with a key. Each yes goes behind the screen lock. */
@Composable
private fun PcCards() {
    val context = LocalContext.current
    val desk = (context.applicationContext as App).pcKeys
    val asks by desk.asks.collectAsState()
    val p = uiPaletteOf()
    asks.forEach { a -> key(a) {
        val unlock = rememberScreenLock()
        // The card can land under a finger: its buttons wait half a second.
        var armed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { kotlinx.coroutines.delay(500); armed = true }
        LifecycleResumeEffect(a) { a.seen = true; Notify.keyDone(context, a.req); onPauseOrDispose {} }
        Column(Modifier.fillMaxWidth().glass(Corners.row).padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                KeyMark(a.key.service)
                Text(a.title, Modifier.weight(1f), style = UiTokens.headline, color = p.label)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Icon(UiIcons.Laptop, null, Modifier.size(16.dp), tint = p.secondary)
                Text(a.pc, style = UiTokens.footnote, color = p.secondary)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                UiButton("No", Modifier.weight(1f)) { if (armed) desk.refuse(a) }
                UiButton("Allow", Modifier.weight(1f), prominent = true) { if (armed) unlock("${a.title} ${a.pc}") { desk.allow(a) } }
            }
        }
    } }
}

/** What a new entry can be. [choosing]: only the service of the open form. */
@Composable
private fun KindList(
    choosing: Boolean,
    onBack: () -> Unit,
    onRead: (() -> List<KeyDraft>) -> Unit,
    onImport: (ImportResult) -> Unit,
    onKdbx: (ByteArray) -> Unit,
    onPick: (KeyKind) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }
    val file = rememberKeyFile { name, data -> onRead { KeyReader.file(data, name) } }
    val importFile = rememberImportFile(
        onPicked = { data ->
            importError = null
            if (KeyImport.isKdbx(data)) {
                onKdbx(data)
            } else {
                scope.launch {
                    var res: ImportResult? = null
                    val err = tryKey { res = KeyImport.read(data) }
                    if (err != null) importError = err else res?.let(onImport)
                }
            }
        },
        onError = { importError = it },
    )
    Page(if (choosing) "Service" else "Add", onBack) {
        if (!choosing) {
            Row(Modifier.fillMaxWidth().padding(bottom = UiTokens.gap), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                UiButton("Paste", Modifier.weight(1f), icon = Icons.Rounded.ContentPaste, small = true) {
                    val text = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    onRead { if (text.isBlank()) throw KeyError("The clipboard is empty."); listOf(KeyReader.paste(text) ?: KeyReader.form(KeyKinds.other, mapOf(KeyKinds.other.fields[0].variable to text.trim()))) }
                }
                UiButton("File", Modifier.weight(1f), icon = Icons.Rounded.Description, small = true, onClick = file)
                UiButton("Import", Modifier.weight(1f), icon = Icons.Rounded.Download, small = true, onClick = importFile)
            }
        }
        UiSearchField(query, { query = it }, Modifier.padding(bottom = UiTokens.gap), placeholder = "Search services")
        importError?.let { UiNote(it, error = true) }
        val words = query.trim()
        val found = KeyKinds.all.filter { k -> k.id != KeyKinds.OTHER && (words.isEmpty() || (listOf(k.title, k.words) + k.fields.map { it.variable }).any { it.contains(words, ignoreCase = true) }) }
        UiGroup {
            found.forEach { k -> row { UiRow(k.title, copy = false, leading = { KeyMark(k.id) }, chevron = true) { onPick(k) } } }
            if (words.isEmpty() || found.isEmpty() || "other".contains(words, ignoreCase = true)) {
                row { UiRow("Other", leading = { KeyMark(KeyKinds.OTHER) }, chevron = true) { onPick(KeyKinds.other) } }
            }
        }
    }
}

@Composable
private fun FormPage(form: KeyForm, vault: KeyVault, onBack: () -> Unit, onKind: () -> Unit, onSaved: () -> Unit) {
    val p = uiPaletteOf()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<FormField?>(null) }
    val leave = discardGuard(form.changed, onBack)
    fun touch() { form.changed = true; error = null }
    Page(if (form.added == null) "Add" else "Edit", leave) {
        UiGroup {
            row { Column(Modifier.padding(UiTokens.gap)) { PlainField(form.name, "Name") { form.rename(it); touch() } } }
            row { UiRow("Service", leading = { KeyMark(form.service) }, value = KeyKinds.of(form.service).title, chevron = true, onClick = onKind) }
        }
        form.fields.toList().forEach { f ->
            UiGroup {
                row {
                    Column(Modifier.padding(UiTokens.gap), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                        if (!f.ssh) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (f.file == null) f.label else "", Modifier.weight(1f), style = UiTokens.footnote, color = p.secondary)
                                Row(
                                    Modifier.clip(Corners.small).background(p.control).clickable { open = if (open === f) null else f }.padding(horizontal = Space.sm, vertical = Space.xs),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                                ) {
                                    Text(f.variable, style = UiTokens.caption1.copy(fontFamily = FontFamily.Monospace), color = if (open === f) p.accent else p.secondary)
                                    Icon(Icons.Rounded.Tune, "Field options", Modifier.size(14.dp), tint = if (open === f) p.accent else p.secondary)
                                }
                            }
                        }
                        KeyFieldInput(f, { form.type(f, it); touch() }, if (f.ssh) f.label else "") { name, data -> form.pick(f, name, data); touch() }
                        if (!f.ssh) {
                            UiReveal(open === f) {
                                Column(Modifier.padding(top = Space.xs), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                                    PlainField(f.label, "Label") { f.label = it; touch() }
                                    val problem = variableProblem(f.variable)
                                    PlainField(f.variable, "Variable", problem) { f.variable = it.uppercase().replace(' ', '_'); touch() }
                                    UiToggleRow("Secret", null, f.secret) { f.secret = it; touch() }
                                    UiToggleRow("File", null, f.file != null) { f.asFile(it); touch() }
                                    if (form.fields.size > 1) UiActionRow("Remove Field", icon = Icons.Rounded.Delete, destructive = true) { form.fields.remove(f); touch() }
                                }
                            }
                        }
                    }
                }
                if (f.ssh) {
                    row { UiActionRow("Create New", icon = Icons.Rounded.Key) { f.text = SshKeys.create(form.name.trim()); touch() } }
                    row { val file = rememberKeyFile { name, data -> form.pick(f, name, data); touch() }; UiActionRow("Choose a File", icon = Icons.Rounded.Description, onClick = file) }
                }
            }
        }
        UiGroup { row { UiActionRow("Add Field", icon = Icons.Rounded.Add) { form.fields += FormField(KeyField("Value", variableOf("VALUE", form.fields.map { it.variable })), ByteArray(0)).also { open = it }; touch() } } }
        UiGroup {
            row { Column(Modifier.padding(UiTokens.gap)) { PlainField(form.note, "Note", lines = true) { form.note = it; touch() } } }
            row { UiToggleRow("Ask each time", null, form.ask, icon = UiIcons.Ask, info = ASK_INFO) { form.ask = it; touch() } }
        }
        error?.let { UiNote(it, error = true) }
        UiButton("Save", Modifier.fillMaxWidth(), prominent = true, enabled = form.name.isNotBlank() && form.fields.any { it.full }) {
            scope.launch {
                val d = form.draft()
                error = tryKey { if (form.added == null) vault.put(d) else vault.replace(form.added, d) }
                if (error == null) { form.changed = false; onSaved() }
            }
        }
    }
}

@Composable
private fun PlainField(value: String, label: String, problem: String? = null, lines: Boolean = false, onChange: (String) -> Unit) = UiField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !lines, isError = problem != null, supportingText = problem?.let { { Text(it) } },
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = if (lines) KeyboardCapitalization.Sentences else KeyboardCapitalization.None),
)

private const val DOTS = "••••••••"
private const val VALUE_LINES = 12
/** `mtty-key run` hides no shorter value: it would hide normal words too. */
private const val HIDDEN_FROM = 6

@Composable
private fun EntryPage(vault: KeyVault, added: Long, onBack: () -> Unit, onEdit: (KeyForm) -> Unit) {
    val keys by vault.keys.collectAsState()
    val k = keys.firstOrNull { it.added == added }
    // Removed, or its hour is over.
    LaunchedEffect(k == null) { if (k == null) onBack() }
    if (k == null) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unlock = rememberScreenLock()
    var contents by remember { mutableStateOf<KeyContents?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var visible by remember { mutableStateOf(false) }
    var unlocked by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(k) { error = tryKey { contents = vault.open(k.name) } }
    // The next look needs the screen lock again. The lock screen itself pauses this page, and its answer comes after that.
    LifecycleResumeEffect(Unit) { onPauseOrDispose { visible = false; unlocked = false } }
    if (visible) SecureWindow()
    val c = contents?.takeIf { it.values.size == k.fields.size }
    fun text(i: Int): String? = c?.values?.get(i)?.let { if (k.fields[i].file != null) "${k.fields[i].file} · ${it.size} bytes" else String(it) }
    /** [go] runs behind the screen lock. It shows nothing by itself. */
    fun locked(go: () -> Unit) { if (unlocked) go() else unlock("Show ${k.name}") { unlocked = true; go() } }
    Page(k.name, onBack, copy = false, action = {
        if (c != null) UiIconButton(UiIcons.Pen, "Edit", { locked { onEdit(KeyForm(KeyDraft(k.name, k.service, k.fields.zip(c.values), c.note, k.ask), k.added)) } })
    }) {
        UiGroup(header = KeyKinds.of(k.service).title, footer = k.fingerprint.ifEmpty { null }) {
            k.fields.forEachIndexed { i, f -> row {
                val open = !f.secret || visible || f.file != null
                UiRow(f.label, if (open) text(i) else DOTS, copy = false, detailLines = VALUE_LINES, onClick = if (open) null else ({ locked { visible = true } }),
                    trailing = if (f.file != null) null else ({ UiIconButton(Icons.Rounded.ContentCopy, "Copy ${f.label}", {
                        if (f.secret) locked { text(i)?.let { copyKey(context, it, sensitive = true) } } else text(i)?.let { copyKey(context, it, sensitive = false) }
                    }) }))
            } }
            if (k.ssh) row { UiActionRow("Copy Public Key", icon = Icons.Rounded.ContentCopy) { copyKey(context, k.public, sensitive = false) } }
        }
        val short = k.fields.filterIndexed { i, f -> f.secret && f.file == null && !f.ssh && (c?.values?.get(i)?.let { String(it).length } ?: HIDDEN_FROM) < HIDDEN_FROM }
        if (short.isNotEmpty()) UiNote("Too short to hide in output: ${short.joinToString { it.label }}.", error = true)
        c?.note?.takeIf { it.isNotEmpty() }?.let { UiGroup { row { UiRow("Note", it, detailLines = VALUE_LINES) } } }
        error?.let { UiNote(it, error = true) }
        UiGroup {
            row { UiToggleRow("Ask each time", null, k.ask, icon = UiIcons.Ask, info = ASK_INFO) { on -> scope.launch { error = tryKey { vault.setAsk(k.added, on) } } } }
        }
        UiGroup {
            row { UiActionRow("Remove", icon = Icons.Rounded.Delete, destructive = true) { removing = true } }
        }
    }
    if (removing) UiAlert(
        { removing = false }, { Text("Remove ${k.name}?") }, { Text("mtty cannot bring it back.") },
        { UiAlertButton("Remove", destructive = true) { removing = false; scope.launch { error = tryKey { vault.remove(k.added) } } } }, { UiAlertButton("Cancel") { removing = false } },
    )
}

/** Runs [work] off the main thread. Gives the text of what went wrong, or null. */
private suspend fun tryKey(work: () -> Unit): String? = withContext(Dispatchers.IO) {
    try { work(); null } catch (e: KeyError) { e.message } catch (_: java.io.IOException) { "The key could not be saved. Is the phone full?" }
}

/** [sensitive]: the preview of the clipboard shows dots. */
private fun copyKey(context: Context, text: String, sensitive: Boolean) {
    val clip = ClipData.newPlainText("key", text)
    if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
