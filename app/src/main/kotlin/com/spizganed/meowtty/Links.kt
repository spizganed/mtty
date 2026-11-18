package com.spizganed.meowtty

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
    Toast.makeText(context, "Android did not let MeowTTY open $url", Toast.LENGTH_LONG).show()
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
    Toast.makeText(context, "This phone has no such settings page. Open Android Settings, Apps, MeowTTY.", Toast.LENGTH_LONG).show()
    return false
}
