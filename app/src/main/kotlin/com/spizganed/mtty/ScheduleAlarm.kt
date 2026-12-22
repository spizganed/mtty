package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Scheduled chats with the app closed. One alarm waits for the next run of all schedules. The alarm starts [LinkService],
 * which starts mttyd; the app then sends `schedule-wake` with the alarm time, and mttyd runs each due schedule (a schedule
 * that never ran before is due too, see `schedule-wake` in `settings/mod.rs` of mttyd).
 * With the permission "Alarms and reminders" the alarm is exact and fires in Doze too. Without it Android may delay it by
 * some minutes and refuse the start of the service: a notification then asks the user to open the app. After a restart of the phone no alarm is left until the app opens (mtty has no boot receiver).
 */
object ScheduleAlarm {
    /** The time of the alarm that started the app, until the link to mttyd opens. 0: none. */
    @Volatile var wakeAt = 0L

    /** True when Android lets mtty set exact alarms. */
    fun exact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Sets the one alarm to the next run of [list] (the schedules that are on), or cancels it when nothing runs again. */
    fun arm(context: Context, list: List<Schedule>) {
        val am = context.getSystemService(AlarmManager::class.java)
        val next = list.filter { it.on }.mapNotNull { it.next }.minOrNull()
        val pending = { at: Long ->
            PendingIntent.getBroadcast(context, 0, Intent(context, ScheduleAlarmReceiver::class.java).putExtra(EXTRA_AT, at),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        if (next == null) { am.cancel(pending(0)); return }
        if (exact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending(next))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending(next))
    }

    /** The page of Android where the user allows exact alarms for mtty. */
    fun settingsIntent(context: Context): Intent =
        Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:${context.packageName}"))

    const val EXTRA_AT = "at"
}

/** The alarm of [ScheduleAlarm]: starts the service, and tells mttyd at once when the link is open. */
class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val at = intent.getLongExtra(ScheduleAlarm.EXTRA_AT, System.currentTimeMillis())
        val app = context.applicationContext as App
        // The CPU stays on until mttyd says that no agent works: the scheduled chat must start before the phone sleeps again.
        app.mttyd.agentsBusy.value = true
        if (app.mttyd.connected.value) app.mttyd.send("schedule-wake", "at" to at)
        else ScheduleAlarm.wakeAt = at
        // Android refuses the start after an alarm that is not exact: the user must open the app for this run.
        if (!LinkService.running && Logs.tryLog("Schedules", "start the service from the alarm") {
                context.startForegroundService(Intent(context, LinkService::class.java)); true
            } == null) Notify.scheduleWaits(context)
    }
}
