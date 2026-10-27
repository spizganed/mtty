package com.spizganed.purrminal

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Keeps the app process, and with it the agentd link, alive in the background, so alerts reach the user.
 * Its notification has an Exit action that closes the link and stops the service.
 */
class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT) {
            (application as App).agentd.close()
            stopSelf()
            return START_NOT_STICKY
        }
        val exit = PendingIntent.getService(
            this, 0, Intent(this, LinkService::class.java).setAction(ACTION_EXIT), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, Notify.LINK)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Purrminal is connected")
            .setContentText("Alerts come when an agent finishes or waits")
            .setContentIntent(Notify.open(this, null))
            .addAction(Notification.Action.Builder(null, "Exit", exit).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, n)
        return START_STICKY
    }

    private companion object {
        const val ID = 1
        const val ACTION_EXIT = "exit"
    }
}
