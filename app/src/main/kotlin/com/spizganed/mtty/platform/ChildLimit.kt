package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*

import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.ContentCopy
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.delay

/**
 * The phantom process killer of Android 12 and later. Above 32 child processes over all apps, Android stops child
 * processes of apps: for mtty that is mttyd, tmux, the PTY host and every job. The app detects it in two ways:
 * it reads the global setting (Android 12L and later, [childLimitOff]), and it records a SIGKILL of mttyd that the
 * app did not send ([killed]). Android 12 keeps the limit in DeviceConfig, which an app cannot read: there only a kill shows it.
 */
internal object ChildLimit {
    /** The Settings page that shows the fix (MainActivity opens it by this name). */
    const val PAGE = "ChildLimit"
    private const val KILLED = "childlimit.killed"
    private const val SEEN = "childlimit.seen"

    /** Android 12 (API 31) has the limit, but no setting that an app can read. */
    val readable get() = Build.VERSION.SDK_INT >= 32

    private fun prefs(context: Context) = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)

    /** Call when mttyd ended by SIGKILL that the app did not send, while the limit is on. */
    fun killed(context: Context) = prefs(context).edit().putLong(KILLED, System.currentTimeMillis()).apply()

    /** The adb commands that lift the limit: a global setting since Android 12L, DeviceConfig on Android 12. */
    val commands get() = if (Build.VERSION.SDK_INT >= 32) listOf("adb shell settings put global settings_enable_monitor_phantom_procs false")
        else listOf("adb shell device_config set_sync_disabled_for_tests persistent", "adb shell device_config put activity_manager max_phantom_processes 2147483647")

    fun lastKill(context: Context) = prefs(context).getLong(KILLED, 0L)

    /** True once for each recorded kill while the limit is still on: the app then opens the page. */
    fun takeUnseen(context: Context): Boolean {
        val p = prefs(context)
        val at = p.getLong(KILLED, 0L)
        if (at == 0L || at <= p.getLong(SEEN, 0L)) return false
        p.edit().putLong(SEEN, at).apply()
        return !childLimitOff(context)
    }
}

/** Settings, Permissions & Setup, Child process limit: the state and the fix for this Android version. */
@Composable
internal fun ChildLimitPanel() {
    val context = LocalContext.current
    var off by remember { mutableStateOf(childLimitOff(context)) }
    // The user switches it in Developer options: read it again when the app comes back.
    ResumeCheck { off = childLimitOff(context) }
    val sdk = Build.VERSION.SDK_INT
    val last = ChildLimit.lastKill(context)
    val state = when {
        sdk < 31 -> "Android 11 and older has no child process limit."
        off -> "Off. Android stops no child process of mtty."
        ChildLimit.readable -> "On. Android can stop mttyd, tmux and every job of the agents."
        else -> "Android 12 does not let apps read this setting. Use the adb commands below."
    }
    GlassGroup(footer = "Android stops the child processes of apps when all apps together have more than 32. The sessions and jobs then end.") {
        row { GlassRow("Child process limit", icon = androidx.compose.material.icons.Icons.Rounded.AccountTree, detail = state, value = when { sdk < 31 -> null; off -> "Off"; ChildLimit.readable -> "On"; else -> "Unknown" }) }
        if (last > 0L) row {
            GlassRow("Last stop by Android", icon = androidx.compose.material.icons.Icons.Rounded.History, value = android.text.format.DateFormat.getDateFormat(context).format(last) + " " + android.text.format.DateFormat.getTimeFormat(context).format(last))
        }
    }
    if (sdk < 31 || off) return
    if (sdk >= 34) GlassGroup(
        header = "On the phone",
        footer = "No Developer options? Open Settings, About phone, and tap Build number 7 times.",
    ) {
        row { GlassRow("Disable child process restrictions", icon = androidx.compose.material.icons.Icons.Rounded.DeveloperMode, detail = "Switch it on in Developer options.", chevron = true) { openSystemPage(context, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } }
    }
    GlassGroup(header = if (sdk >= 34) "Or from a PC with adb" else "From a PC with adb", footer = "The change stays after a restart of the phone.") {
        ChildLimit.commands.forEach { cmd -> row { CommandRow(cmd) } }
    }
}

/** One adb command in monospace, with a Copy button. */
@Composable
private fun CommandRow(command: String) {
    val context = LocalContext.current
    val p = glassPaletteOf()
    GlassRow(
        command, copy = false, mono = true,
        trailing = { GlassButton("Copy", icon = androidx.compose.material.icons.Icons.Rounded.ContentCopy, small = true) { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", command)) } },
    )
}
