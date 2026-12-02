package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * The time of a background task (the timer of the tasks pill and sheet). A shell or a monitor shows how long it runs: seconds
 * under a minute ("42 s"), minutes and seconds under an hour ("12:05", it ticks each second), then hours and minutes
 * ("1 h 05 min", seconds do not help there). A scheduled job shows its next run (`next`, ms, of an agent that names the time, else its cron): "in 3 min" within the hour, else the hour
 * ("at 14:07"), or the day too ("Mon 09:00"). Null when the time is not known (no start time, a cron the app cannot read).
 */
internal fun taskClock(t: ChatItem.Tool, now: Long, zone: ZoneId = ZoneId.systemDefault()): String? =
    if (t.name == "CronCreate") (t.input["next"]?.toLongOrNull()?.let { ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), zone) }
        ?: t.input["cron"]?.let { cronNext(it, ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone)) })?.let { nextRun(it, now) }
    else t.ts?.let { taskElapsed(now - it) }

/** How long a task runs, in the form of [taskClock]. */
internal fun taskElapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "%d:%02d".format(s / 60, s % 60)
        else -> "%d h %02d min".format(s / 3600, s % 3600 / 60)
    }
}

/** True while [t] needs a tick each second (a running task under an hour); else each 30 s is enough. */
internal fun taskTicksFast(t: ChatItem.Tool, now: Long) = t.name != "CronCreate" && t.ts != null && now - t.ts < 3_600_000

/** The next run of a scheduled job, in the form of [taskClock]. */
private fun nextRun(at: ZonedDateTime, now: Long): String {
    val min = (at.toInstant().toEpochMilli() - now + 59_999) / 60_000
    val today = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), at.zone).toLocalDate()
    return when {
        min <= 1 -> "in 1 min"
        min < 60 -> "in $min min"
        at.toLocalDate() == today -> "at %02d:%02d".format(at.hour, at.minute)
        else -> "%s %02d:%02d".format(at.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH), at.hour, at.minute)
    }
}

/**
 * The next time after [from] that the 5-field cron [expr] (minute, hour, day of month, month, day of week) fires, in the zone of
 * [from]. Each field takes `*`, a number, a range `a-b`, a step `*\/n` or `a-b/n`, and lists of them. Day of week 0 and 7 are
 * Sunday. When both day fields are set, either one matches (as cron does). Null for an expression it cannot read, or with no run
 * in the next 366 days.
 */
internal fun cronNext(expr: String, from: ZonedDateTime): ZonedDateTime? {
    val f = expr.trim().split(Regex("\\s+"))
    if (f.size != 5) return null
    val minute = cronField(f[0], 0, 59) ?: return null
    val hour = cronField(f[1], 0, 23) ?: return null
    val dom = cronField(f[2], 1, 31) ?: return null
    val month = cronField(f[3], 1, 12) ?: return null
    val dow = cronField(f[4], 0, 7)?.map { it % 7 }?.toSet() ?: return null
    val domAll = f[2] == "*"
    val dowAll = f[4] == "*"
    var t = from.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
    val end = from.plusDays(366)
    while (t.isBefore(end)) {
        if (t.monthValue !in month) { t = t.withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS).plusMonths(1); continue }
        val dayOk = when {
            domAll && dowAll -> true
            domAll -> t.dayOfWeek.value % 7 in dow
            dowAll -> t.dayOfMonth in dom
            else -> t.dayOfMonth in dom || t.dayOfWeek.value % 7 in dow
        }
        if (!dayOk) { t = t.truncatedTo(ChronoUnit.DAYS).plusDays(1); continue }
        if (t.hour !in hour) { t = t.truncatedTo(ChronoUnit.HOURS).plusHours(1); continue }
        if (t.minute !in minute) { t = t.plusMinutes(1); continue }
        return t
    }
    return null
}

/** The values of one cron field between [lo] and [hi], or null when it does not read. */
private fun cronField(s: String, lo: Int, hi: Int): Set<Int>? {
    val out = HashSet<Int>()
    for (part in s.split(',')) {
        val (range, step) = part.split('/').let { it[0] to (it.getOrNull(1)?.toIntOrNull() ?: if (it.size > 1) return null else 1) }
        if (step < 1) return null
        val (a, b) = when {
            range == "*" -> lo to hi
            '-' in range -> range.split('-').let { (it[0].toIntOrNull() ?: return null) to (it[1].toIntOrNull() ?: return null) }
            else -> (range.toIntOrNull() ?: return null).let { it to if ('/' in part) hi else it }
        }
        if (a < lo || b > hi || a > b) return null
        out += (a..b step step)
    }
    return out
}
