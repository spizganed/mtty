package com.spizganed.mtty

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Dev builds only: runs the install session of the updater on files in the external files folder of the app
 * (`/sdcard/Android/data/com.spizganed.mtty.dev/files`, adb can push there), for a test on the phone (docs/RELEASES.md):
 * `am broadcast -n com.spizganed.mtty.dev/com.spizganed.mtty.DebugInstall --es apk <name> --es dm <name>`.
 */
class DebugInstall : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val dir = context.getExternalFilesDir(null) ?: return
        val apk = File(dir, intent.getStringExtra("apk") ?: return)
        val dm = intent.getStringExtra("dm")?.let { File(dir, it) }
        Thread { AppUpdate.installSession(context.applicationContext, apk, dm) }.start()
    }
}
