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

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * Opens [url] in the app that takes it (a browser). Returns false and shows a short message when no app takes it, so a
 * tap never does nothing and never stops the app (ActivityNotFoundException). Every link of the app opens through here.
 */
internal fun openLink(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: ActivityNotFoundException) {
    Toast.makeText(context, "No app on this phone opens $url", Toast.LENGTH_LONG).show()
    false
} catch (e: SecurityException) {
    Toast.makeText(context, "Android did not let mtty open $url", Toast.LENGTH_LONG).show()
    false
}

/**
 * Opens a page of Android Settings. Some phones do not have every page: then the app's own settings page opens, where
 * the user finds the same switch. Returns false and shows a message when neither opens.
 */
internal fun openSystemPage(context: Context, intent: Intent): Boolean {
    for (i in listOf(intent, Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))) {
        try { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
    }
    Toast.makeText(context, "This phone has no such settings page. Open Android Settings, Apps, mtty.", Toast.LENGTH_LONG).show()
    return false
}

/**
 * Asks for the runtime permission [permission]. After a denial for good, Android shows no dialog and the answer comes back at
 * once: then the settings page of the app opens, where the user allows it. Without this, the Allow button did nothing.
 */
@androidx.compose.runtime.Composable
internal fun rememberPermissionAsk(permission: String, onResult: (Boolean) -> Unit): () -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val asked = androidx.compose.runtime.remember { longArrayOf(0L) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok && android.os.SystemClock.elapsedRealtime() - asked[0] < NO_DIALOG_MS) {
            openSystemPage(context, Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
        onResult(ok)
    }
    return { asked[0] = android.os.SystemClock.elapsedRealtime(); launcher.launch(permission) }
}

/** Ours: an answer faster than this came with no dialog (no person taps that fast). */
private const val NO_DIALOG_MS = 400L

/**
 * Runs [check] when the screen shows and each time the app comes back to the front. For a state that only a system screen
 * changes (a permission, a setting): a 1 s poll kept the CPU awake while the page was open.
 */
@androidx.compose.runtime.Composable
internal fun ResumeCheck(check: () -> Unit) {
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { check(); onPauseOrDispose { } }
}
