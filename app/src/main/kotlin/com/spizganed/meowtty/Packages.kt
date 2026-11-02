package com.spizganed.meowtty

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One search hit: the package name and its one-line description. */
private data class Pkg(val name: String, val line: String)

/** A package name is letters, digits and `+ . _ -` only: it goes into a shell line, so nothing else passes. */
private val PKG_NAME = Regex("[a-z0-9][a-z0-9+._-]*")

/** The commands of the package manager of the system in use. [Distro.Arch] uses pacman; Debian and Ubuntu use apt. */
private class Manager(val arch: Boolean) {
    val search: (String) -> String = { q -> if (arch) "pacman -Ss -- '$q' | paste - - | head -60" else "apt-cache search --names-only -- '$q' | head -60" }
    val installed = if (arch) "pacman -Qq" else "dpkg-query -W -f='\${Package}\\n'"
    val update = if (arch) "pacman -Syu --noconfirm" else "apt-get update && apt-get -y full-upgrade && apt-get clean"
    fun install(n: String) = if (arch) "pacman -S --noconfirm --needed $n" else "apt-get update -qq; apt-get -y install --no-install-recommends $n"
    fun remove(n: String) = if (arch) "pacman -Rns --noconfirm $n" else "apt-get -y remove --purge $n && apt-get -y autoremove --purge"

    /** A line of [search] to a hit. apt: "name - text". pacman: "extra/name 1.0 [installed]<TAB>text". */
    fun parse(l: String): Pkg? =
        if (arch) l.substringBefore('\t').trim().substringAfter('/').substringBefore(' ').takeIf { PKG_NAME.matches(it) }?.let { Pkg(it, l.substringAfter('\t', "").trim()) }
        else l.substringBefore(" - ").trim().takeIf { PKG_NAME.matches(it) }?.let { Pkg(it, l.substringAfter(" - ", "")) }
}

/** The Packages page of Settings: search, install, remove and update the programs of the Linux system in use, then the developer tools. */
@Composable
fun PackagesSettings() {
    val userland = (LocalContext.current.applicationContext as App).userland
    val distro by userland.installed.collectAsState()
    val scope = rememberCoroutineScope()
    val d = distro ?: return
    val mgr = remember(d) { Manager(d == Distro.Arch) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<Pkg>?>(null) }
    var have by remember { mutableStateOf(emptySet<String>()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var log by remember { mutableStateOf("") }

    /** Runs [command] in the system in use; the output fills the log box. [then] runs when it ends. */
    fun run(what: String, command: String, then: suspend () -> Unit = {}) {
        busy = what; log = ""
        scope.launch {
            val rc = withContext(Dispatchers.IO) { userland.runIn(d, command) { l -> log = (log + "\n" + l).takeLast(4000) } }
            log += "\n" + if (rc == 0) "Done." else "Failed (exit code $rc)."
            then(); busy = null
        }
    }
    suspend fun readInstalled() { have = withContext(Dispatchers.IO) { val out = mutableSetOf<String>(); userland.runIn(d, mgr.installed) { out += it.trim() }; out } }
    fun search() {
        val q = query.trim()
        if (!PKG_NAME.matches(q.lowercase())) { log = "Type a package name: letters, digits and + . _ - only."; return }
        busy = "search"; log = ""
        scope.launch {
            readInstalled()
            hits = withContext(Dispatchers.IO) { val out = mutableListOf<String>(); userland.runIn(d, mgr.search(q.lowercase())) { out += it }; out.mapNotNull(mgr::parse) }
            busy = null
        }
    }

    Column {
        Spacer(Modifier.height(Space.sm))
        Text("Programs of ${d.label}, from its package manager (${if (d == Distro.Arch) "pacman" else "apt"}).", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        Spacer(Modifier.height(Space.md))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            OutlinedTextField(
                query, { query = it }, Modifier.weight(1f), singleLine = true, label = { Text("Search packages") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }),
            )
            Button({ search() }, enabled = busy == null) { Text("Search") }
        }
        OutlinedButton({ run("update", mgr.update) }, Modifier.padding(top = Space.sm), enabled = busy == null) { Text("Update all packages") }
        if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Space.sm))
        if (log.isNotBlank()) Text(
            log.trim(), Modifier.fillMaxWidth().padding(top = Space.sm).clip(Corners.medium).background(MaterialTheme.colorScheme.surface)
                .heightIn(max = 180.dp).verticalScroll(rememberScrollState(Int.MAX_VALUE)).padding(Space.sm),
            fontFamily = FontFamily.Monospace, fontSize = TextSize.caption, color = MaterialTheme.colorScheme.onSurface,
        )
        hits?.let { list ->
            if (list.isEmpty()) Text("No package found.", Modifier.padding(top = Space.sm), color = MaterialTheme.colorScheme.onSurfaceVariant)
            list.forEach { p ->
                val has = p.name in have
                Row(Modifier.fillMaxWidth().padding(top = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text(p.line, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (has) OutlinedButton({ run("remove ${p.name}", mgr.remove(p.name)) { readInstalled() } }, enabled = busy == null) { Text("Remove") }
                    else Button({ run("install ${p.name}", mgr.install(p.name)) { readInstalled() } }, enabled = busy == null) { Text("Install") }
                }
            }
        }
        SectionTitle("Developer tools")
        ToolsSettings()
    }
}
