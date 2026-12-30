package com.spizganed.mtty.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.spizganed.mtty.App
import com.spizganed.mtty.platform.Stt
import com.spizganed.mtty.platform.TinyAsr
import com.spizganed.mtty.ui.kit.*

/** Full-screen picker for the speech-to-text listening language: English, the other packs, and Automatic (tinylid). */
@Composable
internal fun SpeechLanguagePage(app: App, onDismiss: () -> Unit) {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val tick by TinyAsr.installedTick.collectAsState()
    val dl by TinyAsr.downloadState.collectAsState()
    val rawLang by Stt.languageFlow(context).collectAsState()
    val current = remember(rawLang, tick) { Stt.language(context) }
    val hasExtra = remember(rawLang, tick) { TinyAsr.hasExtraPacks(context) }
    val lidInstalled = remember(tick) { TinyAsr.isLidInstalled(context) }
    val installedIds = remember(tick) { TinyAsr.installedPacks(context).mapTo(HashSet()) { it.id } }

    var query by remember { mutableStateOf("") }
    var askPack by remember { mutableStateOf<Pair<TinyAsr.Pack, TinyAsr.Lang>?>(null) }
    var askLid by remember { mutableStateOf(false) }
    var deletePack by remember { mutableStateOf<TinyAsr.Pack?>(null) }
    var deleteLid by remember { mutableStateOf(false) }

    val q = query.trim()
    val showEnglish = q.isEmpty() || "English".contains(q, ignoreCase = true) || "en".equals(q, ignoreCase = true)
    val showAuto = hasExtra && (q.isEmpty() || "Automatic".contains(q, ignoreCase = true))
    val filtered = remember(q) {
        if (q.isEmpty()) TinyAsr.packs.flatMap { pack -> pack.languages.filter { it.code != Stt.ENGLISH }.map { pack to it } }
        else TinyAsr.packs.flatMap { pack ->
            pack.languages.filter { it.code != Stt.ENGLISH }.filter { it.nativeName.contains(q, ignoreCase = true) || it.search.contains(q, ignoreCase = true) || it.code.equals(q, ignoreCase = true) }
                .map { pack to it }
        }
    }

    val check: @Composable () -> Unit = { Icon(Icons.Rounded.Check, "In use", Modifier.size(UiTokens.rowChevron), tint = p.accent) }
    val busy = dl is TinyAsr.DownloadState.Loading

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(p.content)) {
            CompositionLocalProvider(LocalPageMenu provides null) {
                UiFrame("Language", onBack = onDismiss) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(horizontal = UiTokens.margin).navigationBarsPadding().padding(bottom = UiTokens.margin),
                    ) {
                        UiSearchField(query, { query = it }, Modifier.padding(bottom = UiTokens.gap), placeholder = "Search languages")
                        val loading = dl as? TinyAsr.DownloadState.Loading
                        if (loading != null) {
                            UiBar(loading.part, Modifier.padding(bottom = UiTokens.gap), color = p.accent)
                        }
                        if (showEnglish || showAuto) {
                            UiGroup {
                                if (showEnglish) row {
                                    UiRow("English", copy = false, trailing = { if (current == Stt.ENGLISH) check() }) {
                                        Stt.setLanguage(context, Stt.ENGLISH)
                                    }
                                }
                                if (showAuto) row {
                                    val lidLoading = loading?.takeIf { it.id == TinyAsr.LID_ID }
                                    val lidFail = (dl as? TinyAsr.DownloadState.Failed)?.takeIf { it.id == TinyAsr.LID_ID }
                                    UiRow(
                                        "Automatic",
                                        detail = lidFail?.why,
                                        detailColor = if (lidFail != null) MaterialTheme.colorScheme.error else null,
                                        value = when {
                                            lidLoading != null -> "${(lidLoading.part * 100).toInt()}%"
                                            !lidInstalled -> "${TinyAsr.lidMegabytes} MB"
                                            else -> null
                                        },
                                        copy = false,
                                        enabled = !busy || lidLoading != null,
                                        trailing = {
                                            if (current == Stt.AUTO) check()
                                            if (lidInstalled && lidLoading == null) {
                                                DeletePackIcon("Delete automatic language detector") { deleteLid = true }
                                            }
                                        },
                                    ) {
                                        if (lidInstalled) Stt.setLanguage(context, Stt.AUTO)
                                        else if (!busy) askLid = true
                                    }
                                }
                            }
                        }
                        if (filtered.isNotEmpty()) {
                            UiGroup {
                                filtered.forEach { (pack, lang) ->
                                    row {
                                        val installed = pack.id in installedIds
                                        val packLoading = loading?.takeIf { it.id == pack.id }
                                        val packFail = (dl as? TinyAsr.DownloadState.Failed)?.takeIf { it.id == pack.id }
                                        UiRow(
                                            lang.nativeName,
                                            detail = packFail?.why,
                                            detailColor = if (packFail != null) MaterialTheme.colorScheme.error else null,
                                            value = when {
                                                packLoading != null -> "${(packLoading.part * 100).toInt()}%"
                                                !installed -> "${pack.megabytes} MB"
                                                else -> null
                                            },
                                            copy = false,
                                            enabled = !busy || packLoading != null,
                                            trailing = {
                                                if (current == lang.code) check()
                                                if (installed && packLoading == null && pack != TinyAsr.packFor(Stt.ENGLISH)) { // that one goes with Delete Models
                                                    DeletePackIcon("Delete ${lang.nativeName} pack") { deletePack = pack }
                                                }
                                            },
                                        ) {
                                            if (installed) Stt.setLanguage(context, lang.code)
                                            else if (!busy) askPack = pack to lang
                                        }
                                    }
                                }
                            }
                        } else if (!showEnglish && !showAuto) {
                            UiNote("No matches.")
                        }
                    }
                }
            }
        }
    }

    askPack?.let { (pack, lang) ->
        val others = if (pack.languages.size > 1) " Includes ${pack.languages.joinToString(", ") { it.nativeName }}." else ""
        UiAlert(
            { askPack = null },
            { Text("Download ${lang.nativeName}?") },
            { Text("${pack.megabytes} MB.$others") },
            { UiAlertButton("Download", main = true) { askPack = null; TinyAsr.downloadPack(app, pack, selectLang = lang.code) } },
            { UiAlertButton("Cancel") { askPack = null } },
        )
    }

    if (askLid) {
        UiAlert(
            { askLid = false },
            { Text("Download Automatic?") },
            { Text("${TinyAsr.lidMegabytes} MB.") },
            { UiAlertButton("Download", main = true) { askLid = false; TinyAsr.downloadLid(app, selectAuto = true) } },
            { UiAlertButton("Cancel") { askLid = false } },
        )
    }

    deletePack?.let { pack ->
        val names = pack.languages.joinToString(", ") { it.nativeName }
        UiAlert(
            { deletePack = null },
            { Text("Delete Pack?") },
            { Text("Frees ${pack.megabytes} MB ($names).") },
            { UiAlertButton("Delete", destructive = true, main = true) { deletePack = null; TinyAsr.deletePack(context, pack) } },
            { UiAlertButton("Cancel") { deletePack = null } },
        )
    }

    if (deleteLid) {
        UiAlert(
            { deleteLid = false },
            { Text("Delete Automatic?") },
            { Text("Frees ${TinyAsr.lidMegabytes} MB.") },
            { UiAlertButton("Delete", destructive = true, main = true) { deleteLid = false; TinyAsr.deleteLid(context) } },
            { UiAlertButton("Cancel") { deleteLid = false } },
        )
    }
}

@Composable
private fun DeletePackIcon(label: String, onClick: () -> Unit) {
    Box(
        Modifier.padding(start = Space.xs).size(48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Icon(Icons.Rounded.Delete, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
    }
}
