package com.spizganed.meowtty

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences

/**
 * After a phone start: when the user turned "Start at phone boot" on (Servers and services), start the app service.
 * The process starts with it, and the services of services.toml that have "Start with the app" come up.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("meowtty", Context.MODE_PRIVATE)
        if (!enabled(prefs)) return
        runCatching { context.startForegroundService(Intent(context, LinkService::class.java)) }
    }

    companion object {
        private const val KEY = "boot_start"
        fun enabled(prefs: SharedPreferences) = prefs.getBoolean(KEY, false)
        fun enable(prefs: SharedPreferences, on: Boolean) = prefs.edit().putBoolean(KEY, on).apply()
    }
}
