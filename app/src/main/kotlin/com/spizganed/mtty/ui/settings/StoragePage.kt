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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * The Storage tab: the entries that open the files of the app in the system Files app ([openSystemFiles]), then the space
 * (phone storage, caches, cleaning). [active]: only the tab in view takes Back.
 */
@Composable
internal fun GlassStorage(mttyd: Mttyd, active: Boolean, onBack: () -> Unit, onMenu: () -> Unit) {
    val context = LocalContext.current
    var filesMissing by remember { mutableStateOf(false) }
    BackHandler(enabled = active, onBack = onBack)
    GlassPage(
        "Storage", menu = onMenu,
        actions = { GlassIconButton(Icons.Rounded.Refresh, "Scan Again", { rescanSpace(mttyd) }) },
    ) {
        GlassGroup(
            header = "Browse files",
            footer = if (filesMissing) "No Files app can open it. Install one, or open mtty Linux from the menu of any app that picks files." else null,
        ) {
            row { GlassRow("Home folder", icon = Icons.Rounded.Home, detail = "Your projects and notes.", chevron = true) { filesMissing = !openSystemFiles(context, "home") } }
            row { GlassRow("Linux system", icon = Icons.Rounded.FolderOpen, detail = "Every folder of the Linux system.", chevron = true) { filesMissing = !openSystemFiles(context, "linux") } }
            row { GlassRow("Logs", icon = Icons.Rounded.Description, detail = "The logs of the app.", chevron = true) { filesMissing = !openSystemFiles(context, "logs") } }
        }
        Spacer(androidx.compose.ui.Modifier.height(GlassTokens.gap))
        StorageSpace(mttyd)
    }
}

/** The last non-null [value] (empty before the first): a note that fades out keeps its text while it leaves. */
@Composable
internal fun rememberKept(value: String?): String {
    val kept = remember { arrayOf("") }
    if (value != null) kept[0] = value
    return kept[0]
}
