package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * True while the agents need the CPU: with the link up, while one works. With the link down nobody knows, so for [downMs] only.
 * [busy] turns true while it is down (the alarm of a schedule): [downMs] again from there. The first message of a new link sets [busy].
 */
internal fun agentsNeedCpu(connected: StateFlow<Boolean>, busy: MutableStateFlow<Boolean>, downMs: Long): Flow<Boolean> = channelFlow {
    connected.collectLatest { up ->
        if (up) busy.collect { send(it) }
        else while (true) {
            send(true)
            do { busy.value = false } while (withTimeoutOrNull(downMs) { busy.first { it } } != null)
            send(false)
            busy.first { it }
        }
    }
}

/**
 * Keeps the app process alive in the background: the mttyd link (so alerts reach the user), the install, and
 * mttyd in the userland. A wakelock keeps the CPU on with the screen off. [quit] (the notification action Quit, Settings, the
 * drawer shortcut) ends the app: it closes every window, stops the services, the link and the userland, then ends the process.
 */
class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A repeat start must not post the notification again: the user may have dismissed it.
        if (running && intent?.action != ACTION_EXIT) return START_STICKY
        if (intent?.action == ACTION_EXIT) {
            quit(application as App)
            return START_NOT_STICKY
        }
        val exit = PendingIntent.getService(
            this, 0, Intent(this, LinkService::class.java).setAction(ACTION_EXIT), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, Notify.LINK)
            .setSmallIcon(R.drawable.ic_notify).setColor(getColor(R.color.cat_orange))
            .setContentTitle(getString(R.string.app_name) + " is running")
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setCategory(Notification.CATEGORY_SERVICE)
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED) }
            .setContentIntent(Notify.open(this, null))
            // Android shows the actions only when the notification is expanded, so a stray tap cannot stop the app.
            .addAction(Notification.Action.Builder(null, "Quit", exit).build())
            .setOngoing(true)
            .build()
        // Android can refuse it when it starts this service again in the background: the app then waits for the user.
        val shown = Logs.tryLog("Link", "foreground start") {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, n)
        }
        if (shown == null) { stopSelf(); return START_NOT_STICKY }
        running = true
        (application as App).wake()
        if (lock == null) {
            val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mtty:agents").apply { setReferenceCounted(false) }
            lock = wake
            // The CPU stays on while it has work: an agent works, a service runs (Tailscale, a server), or the link
            // is down (mttyd starts; for a few minutes, not for ever when it cannot start). With all idle for WAKE_GRACE_MS the lock goes, so an idle phone can sleep.
            val app = application as App
            wakeJob = app.scope.launch {
                kotlinx.coroutines.flow.combine(agentsNeedCpu(app.mttyd.connected, app.mttyd.agentsBusy, LINK_DOWN_MS), app.services.states) { agents, st ->
                    agents || st.values.any { it == SvcState.Running || it == SvcState.Starting }
                }.collectLatest { need ->
                    if (need) { if (!wake.isHeld) wake.acquire(); multicast(true) }
                    else { kotlinx.coroutines.delay(WAKE_GRACE_MS); if (wake.isHeld) wake.release(); multicast(false) }
                }
            }
        }
        // The nightly small backup: every 30 minutes, check if the phone charges and the last backup is old (see SmallBackup). The same check runs the new backup (PhoneBackup.tick).
        if (nightly == null) nightly = Thread {
            while (alive) {
                // A failed backup says why in a notification. The next try is hours later: the cause (a folder that is gone) stays, and so would the alerts.
                val error = runCatching { if (SmallBackup.due(this)) SmallBackup.run(this) else null }.getOrElse { it.message ?: it.toString() }
                error?.let { Notify.backupFailed(this, it) }
                runCatching { PhoneBackup.tick(application as App) }.onFailure { Logs.w("Backup", "nightly check", it) }
                runCatching { Thread.sleep(if (error == null) 30 * 60 * 1000L else 6 * 3600 * 1000L) }
            }
        }.apply { isDaemon = true; start() }
        // Android can start this service again after it ended the process: nothing else opens the link then, and no alert would arrive.
        val app = application as App
        app.scope.launch { app.userland.startMttyd()?.let { app.mttyd.open(it) } }
        return START_STICKY
    }

    /** The multicast lock goes with the wake lock: without it Android drops multicast packets and .local names fail. */
    private fun multicast(on: Boolean) {
        val m = multicast ?: getSystemService(android.net.wifi.WifiManager::class.java)?.createMulticastLock("mtty")?.apply { setReferenceCounted(false) } ?: return
        multicast = m
        Logs.tryLog("Link", "multicast lock") { if (on) m.acquire() else if (m.isHeld) m.release() }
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
        internal const val ID = 1
        /** The CPU stays on this long for a link that is down. */
        private const val LINK_DOWN_MS = 5 * 60_000L
        private val quitting = java.util.concurrent.atomic.AtomicBoolean(false)
        /** The longest wait for the services and the link in [quit]: the userland stop gets its own wait after it. */
        private const val QUIT_SERVICES_MS = 6_000L
        /** The longest wait for the userland stop in [quit]: a hung step does not hold the quit. */
        private const val QUIT_USERLAND_MS = 4_000L

        /**
         * Quits the app: closes every window (also bubbles), stops the services, closes the mttyd link, stops mttyd and the
         * other userland programs (the PTY host ends the sessions), removes the notification, then ends the process.
         * Each cleanup part has its own wait limit, so the userland stop always runs. A second call does nothing. Every entry point calls this one.
         */
        fun quit(app: App) {
            if (!quitting.compareAndSet(false, true)) return
            running = false
            app.sleepUntilOpened()
            android.os.Handler(app.mainLooper).post {
                runCatching { app.getSystemService(android.app.ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() } }
                    .onFailure { Logs.w("Quit", "close the windows", it) }
            }
            Thread {
                val services = Thread {
                    runCatching { app.services.stopAll() }.onFailure { Logs.w("Quit", "stop the services", it) }
                    runCatching { app.mttyd.close() }.onFailure { Logs.w("Quit", "close the link", it) }
                }.apply { isDaemon = true; start() }
                runCatching { services.join(QUIT_SERVICES_MS) }
                val userland = Thread {
                    runCatching { app.userland.stopAll() }.onFailure { Logs.w("Quit", "stop the userland", it) }
                }.apply { isDaemon = true; start() }
                runCatching { userland.join(QUIT_USERLAND_MS) }
                runCatching {
                    app.stopService(Intent(app, LinkService::class.java))
                    // Every notice of the app goes: the link notice and the others (background work, the quiet link notice).
                    app.getSystemService(android.app.NotificationManager::class.java).cancelAll()
                }
                android.os.Process.killProcess(android.os.Process.myPid())
            }.start()
        }
        private const val ACTION_EXIT = "exit"
        /** How long all must stay idle before the wake lock goes: a short pause between two turns keeps it. */
        private const val WAKE_GRACE_MS = 2 * 60 * 1000L
    }
}
