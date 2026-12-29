package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build

/** Memory of the phone: is it short now, and did Android end the app last time for it (Android 11 and up). One notice for each such end. */
object LowMemory {
    private const val SEEN = "lowMemory.seen"
    /** As `lowMem` in `mttyd-go/procs.go`. */
    private const val LOW = 0.08

    /** True once for a new low-memory exit. The time of the exit is saved, so the next call returns false. */
    fun consume(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        val exit = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()
        }.getOrNull() ?: return false
        if (exit.reason != ApplicationExitInfo.REASON_LOW_MEMORY || exit.timestamp <= prefs.getLong(SEEN, 0L)) return false
        prefs.edit().putLong(SEEN, exit.timestamp).apply()
        return true
    }

    internal fun isLow(avail: Long, total: Long, android: Boolean) = android || total > 0 && avail < total * LOW

    fun isLow(context: Context): Boolean {
        val m = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(m)
        return isLow(m.availMem, m.totalMem, m.lowMemory)
    }
}
