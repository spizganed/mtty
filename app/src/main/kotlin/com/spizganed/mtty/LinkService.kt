package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the app process alive in the background: the mttyd link (so alerts reach the user), the install, and
 * mttyd in the userland. A wakelock keeps the CPU on with the screen off. Exit closes the link, stops mttyd
 * in the userland and stops the service.
 */
class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A repeat start must not post the notification again: the user may have dismissed it.
        if (running && intent?.action != ACTION_EXIT) return START_STICKY
        if (intent?.action == ACTION_EXIT) {
            running = false
            // The services stop and wait until each is gone: not on the main thread.
            val app = application as App
            Thread {
                app.services.stopAll()
                app.mttyd.close()
                app.userland.stopMttyd()
            }.start()
            stopSelf()
            return START_NOT_STICKY
        }
        val exit = PendingIntent.getService(
            this, 0, Intent(this, LinkService::class.java).setAction(ACTION_EXIT), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, Notify.LINK)
            .setSmallIcon(R.drawable.ic_notify).setColor(getColor(R.color.cat_orange))
            .setContentTitle(getString(R.string.app_name) + " is running")
            .setContentText("Agents keep working with the screen off.")
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
            .setContentIntent(Notify.open(this, null))
            // Android shows the actions only when the notification is expanded, so a stray tap cannot stop the app.
            .addAction(Notification.Action.Builder(null, "Stop mtty", exit).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, n)
        running = true
        if (lock == null) {
            val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mtty:agents").apply { setReferenceCounted(false) }
            lock = wake
            // The CPU stays on while it has work: an agent works, a service runs (Tailscale, a server), or the link
            // is down (mttyd starts). With all idle for WAKE_GRACE_MS the lock goes, so an idle phone can sleep.
            val app = application as App
            wakeJob = app.scope.launch {
                kotlinx.coroutines.flow.combine(app.mttyd.agentsBusy, app.mttyd.connected, app.services.states) { busy, up, st ->
                    busy || !up || st.values.any { it == SvcState.Running || it == SvcState.Starting }
                }.collectLatest { need ->
                    if (need) { if (!wake.isHeld) wake.acquire() }
                    else { kotlinx.coroutines.delay(WAKE_GRACE_MS); if (wake.isHeld) wake.release() }
                }
            }
        }
        // Without it Android drops multicast packets and .local names fail.
        if (multicast == null) multicast = getSystemService(android.net.wifi.WifiManager::class.java)?.createMulticastLock("mtty")?.apply {
            setReferenceCounted(false)
            Logs.tryLog("Link", "multicast lock") { acquire() }
        }
        // The nightly small backup: every 30 minutes, check if the phone charges and the last backup is old (see SmallBackup).
        if (nightly == null) nightly = Thread {
            while (alive) {
                // A failed backup says why in a notification, and the next check tries again.
                runCatching { if (SmallBackup.due(this)) SmallBackup.run(this) else null }
                    .getOrElse { it.message ?: it.toString() }?.let { Notify.backupFailed(this, it) }
                runCatching { Thread.sleep(30 * 60 * 1000L) }
            }
        }.apply { isDaemon = true; start() }
        // Android can start this service again after it ended the process: nothing else opens the link then, and no alert would arrive.
        val app = application as App
        app.scope.launch { app.userland.startMttyd()?.let { app.mttyd.open(it) } }
        return START_STICKY
    }

    /** False after this service ends: the backup thread of this instance stops, also when a new service already runs. */
    @Volatile private var alive = true

    private var nightly: Thread? = null
    private var lock: PowerManager.WakeLock? = null
    private var wakeJob: kotlinx.coroutines.Job? = null
    private var multicast: android.net.wifi.WifiManager.MulticastLock? = null

    override fun onDestroy() {
        running = false
        alive = false
        nightly?.interrupt()
        wakeJob?.cancel()
        lock?.let { if (it.isHeld) it.release() }
        multicast?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        /** True while the service runs in the foreground. */
        @Volatile var running = false
        private const val ID = 1
        private const val ACTION_EXIT = "exit"
        /** How long all must stay idle before the wake lock goes: a short pause between two turns keeps it. */
        private const val WAKE_GRACE_MS = 2 * 60 * 1000L
    }
}
