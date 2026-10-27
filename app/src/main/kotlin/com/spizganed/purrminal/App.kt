package com.spizganed.purrminal

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

private const val AGENTD_URL = "ws://127.0.0.1:8765"

/** Owns the agentd link and the userland, so they live on while the app is in the background. */
class App : Application() {
    val agentd by lazy { Agentd(AGENTD_URL) }
    val userland by lazy { Userland(this) }
    val scope = MainScope()

    /** Installs [d] and keeps the process alive with the foreground service while it runs. */
    fun install(d: Distro) {
        if (userland.running.value) return
        startForegroundService(Intent(this, LinkService::class.java))
        scope.launch { userland.install(d) }
    }

    /** True while MainActivity is in front. */
    @Volatile
    var foreground = false

    override fun onCreate() {
        super.onCreate()
        Notify.channels(this)
        // An alert for the session in front is no news: the user sees it.
        scope.launch {
            agentd.events.collect { e ->
                if (e is Event.Alert && !(foreground && e.session == agentd.wanted.value)) Notify.alert(this@App, e)
            }
        }
    }
}

object Notify {
    const val ALERTS = "alerts"
    const val LINK = "link"
    const val EXTRA_SESSION = "session"

    fun channels(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(ALERTS, "Agent finished or waits", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(LINK, "Connection to agentd", NotificationManager.IMPORTANCE_MIN),
            ),
        )
    }

    /** Opens MainActivity on [session]. */
    fun open(context: Context, session: String?): PendingIntent = PendingIntent.getActivity(
        context,
        session.hashCode(),
        Intent(context, MainActivity::class.java).putExtra(EXTRA_SESSION, session).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** One notification for each session: a new alert replaces the last one. */
    fun alert(context: Context, a: Event.Alert) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = Notification.Builder(context, ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(a.title.ifBlank { a.session })
            .setContentText(a.text)
            .setCategory(if (a.kind == "waiting") Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS)
            .setContentIntent(open(context, a.session))
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(a.session.hashCode(), n)
    }
}
