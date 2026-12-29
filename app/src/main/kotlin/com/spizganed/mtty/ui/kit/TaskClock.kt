package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

internal const val LONG_TOOL_MS = 10_000L

private val SLEEP_RE = Regex("""(?:^|[;&|(\n]\s*)sleep\s+([0-9]+(?:\.[0-9]+)?)\s*([smhd]?)(?=\s|[;&|)]|$)""")
private val PY_SLEEP_RE = Regex("""time\.sleep\(\s*([0-9]+(?:\.[0-9]+)?)\s*\)""")
private val TIMEOUT_RE = Regex("""(?:^|[;&|(\n]\s*)timeout\s+(?:-[a-zA-Z]+\s+)*([0-9]+(?:\.[0-9]+)?)\s*([smhd]?)(?=\s|[;&|)]|$)""")

private val WAITS = Regex("""^(?:(?:sleep|timeout)\b|python[0-9.]*\s+-c\b)|^time\.sleep""")

/** A sleep with more commands after it. */
private val SHORT_PAUSE = Regex("""^sleep\s+\S+?\s*(?:;|&&|\|\||\n)\s*\S""")

private fun unitMs(unit: String): Double? = when (unit) {
    "", "s" -> 1_000.0
    "m" -> 60_000.0
    "h" -> 3_600_000.0
    "d" -> 86_400_000.0
    else -> null
}

/** Duration in ms of a wait command (`sleep`, `time.sleep(...)`, `timeout ...`) in [command], or null. */
internal fun sleepDurationMs(command: String): Long? {
    val trimmed = shellParts(command).second
    // Only a command that starts with the wait waits. A `sleep` in the middle of other work does not, and a loop has no known end.
    if (!WAITS.containsMatchIn(trimmed)) return null
    (SLEEP_RE.find(trimmed) ?: TIMEOUT_RE.find(trimmed))?.let { m ->
        val n = m.groupValues[1].toDoubleOrNull() ?: return@let
        val mult = unitMs(m.groupValues[2]) ?: return@let
        val ms = (n * mult).toLong()
        // "sleep 5; make": a short pause before the work, not a wait.
        if (ms < LONG_TOOL_MS && SHORT_PAUSE.containsMatchIn(trimmed)) return null
        return ms.takeIf { it > 0 }
    }
    PY_SLEEP_RE.find(trimmed)?.let { m ->
        val n = m.groupValues[1].toDoubleOrNull() ?: return@let
        return (n * 1_000.0).toLong().takeIf { it > 0 }
    }
    return null
}

/** True for tools that wait or monitor (`Monitor`, `ScheduleWakeup`, or `Bash` running `sleep`). */
internal fun isMonitorTool(t: ChatItem.Tool): Boolean =
    t.name == "Monitor" || t.name == "ScheduleWakeup" || (t.name == "Bash" && sleepDurationMs(t.input["command"].orEmpty()) != null)

/** A tool that waits for a task, a monitor or a helper, in any agent: "wait", "delegate_wait", "wait_agent", "browser_wait_for". */
private val WAIT_TOOL = Regex("""^(?:Monitor|ScheduleWakeup|TaskOutput|BashOutput|AgentOutputTool)$|(?:^|_)wait(?:_|$)""")
/** What may stand before a wait: a time limit, a shell. */
private val WAIT_LEAD = Regex("""^(?:timeout\s+(?:-\S+\s+)*\S+\s+)?(?:(?:ba)?sh\s+-l?c\s+["'])?\s*""")
/** A sleep, `wait`, a loop that sleeps until something is true, the end of a process, a helper. */
private val WAIT_COMMAND = Regex("""^(?:sleep\s+[^\s;&|]+\s*["']?$|wait(?=[\s;&|]|$)|until\b[\s\S]*\bsleep\b|while\b[^\n;]*[\n;]\s*do\s+sleep\b|tail\s[^\n;&|]*--pid\b|mtty-delegate\s+wait\b)""")

/** A step that only waits: its words say Waiting. A pause before work ("sleep 2; make") is work. */
internal fun waits(t: ChatItem.Tool): Boolean {
    if (t.name != "Bash") return WAIT_TOOL.containsMatchIn(t.name.substringAfterLast("__")) || delegateAction(t) == "wait"
    if (isTests(t) || isBuild(t)) return false
    val command = shellParts(t.input["command"].orEmpty()).second.replace(WAIT_LEAD, "")
    return WAIT_COMMAND.containsMatchIn(command) || sleepDurationMs(command) != null
}

/** Expiry timestamp in ms of [t] when stated in its arguments, or null. */
internal fun taskExpiryMs(t: ChatItem.Tool, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? = when (t.name) {
    "Monitor" -> t.ts?.let { ts -> t.input["timeout_ms"]?.toLongOrNull()?.takeIf { it > 0 }?.let { ts + it } }
    "ScheduleWakeup" -> t.ts?.let { ts ->
        (t.input["delaySeconds"] ?: t.input["delay_seconds"])?.toDoubleOrNull()?.takeIf { it > 0 }?.let { ts + (it * 1000).toLong() }
    }
    "Bash" -> t.ts?.let { ts -> (sleepDurationMs(t.input["command"].orEmpty()) ?: t.input["timeout"]?.toLongOrNull()?.takeIf { it > 0 })?.let { ts + it } }
    "CronCreate" -> t.input["next"]?.toLongOrNull()
        ?: t.input["cron"]?.let { cronNext(it, ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone))?.toInstant()?.toEpochMilli() }
    else -> null
}

/** Formats an expiry timestamp [expiryMs] relative to [now] (`ends HH:MM:SS` within an hour, `ends HH:MM` today, else `Mon HH:MM`). */
internal fun formatExpiry(expiryMs: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val at = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(expiryMs), zone)
    val today = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone).toLocalDate()
    return when {
        at.toLocalDate() != today -> "%s %02d:%02d".format(at.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH), at.hour, at.minute)
        expiryMs - now < 3_600_000 -> "ends %02d:%02d:%02d".format(at.hour, at.minute, at.second)
        else -> "ends %02d:%02d".format(at.hour, at.minute)
    }
}

/**
 * The time of a background task or monitor (the timer of the pill, card, and dialog). When an expiry is stated it uses the compact
 * `20/30s` (under a minute) or `01:10/02:10` (elapsed / total) form; else elapsed alone (`42 s`, `12:05`, `1 h 05 min`).
 * A recurring cron shows its next run.
 */
internal fun taskClock(t: ChatItem.Tool, now: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
    if (t.name == "CronCreate") {
        val nextMs = taskExpiryMs(t, now, zone) ?: return null
        val recurring = t.input["recurring"] == "true" || (t.input["recurring"] != "false" && !t.input["cron"].isNullOrBlank())
        if (t.ts != null && !recurring && nextMs > t.ts) {
            return compactPair(now - t.ts, nextMs - t.ts)
        }
        return nextRun(ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nextMs), zone), now)
    }
    val start = t.ts ?: return null
    val expiryMs = taskExpiryMs(t, now, zone)
    // Past its stated end it does something else ("sleep 60; make"): only the time so far is true then.
    return if (expiryMs != null && expiryMs > start && now <= expiryMs) {
        compactPair(now - start, expiryMs - start)
    } else {
        taskElapsed(now - start)
    }
}

/** Compact elapsed/total duration for [taskClock]: `20/30s`, `10s/3m`, `1m30s/5m`, `1h10m/2h`. */
private fun compactPair(elapsedMs: Long, totalMs: Long): String {
    val e = (elapsedMs / 1000).coerceAtLeast(0)
    val t = (totalMs / 1000).coerceAtLeast(0)
    return if (t < 60 && e < 60) "$e/${t}s"
    else "${shortDur(e)}/${shortDur(t)}"
}

/** Ultra-short duration (`30s`, `3m`, `1m30s`, `2h`, `1h10m`) for [compactPair]. */
private fun shortDur(s: Long): String = when {
    s < 60 -> "${s}s"
    s < 3600 -> if (s % 60 == 0L) "${s / 60}m" else "${s / 60}m${s % 60}s"
    else -> if (s % 3600 == 0L) "${s / 3600}h" else "${s / 3600}h${(s % 3600) / 60}m"
}

/** How long a task runs, in the form of [taskClock]. */
internal fun taskElapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "%d:%02d".format(s / 60, s % 60)
        else -> "%d h %02d min".format(s / 3600, s % 3600 / 60)
    }
}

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

private val BLANKS = Regex("\\s+")

/**
 * The next time after [from] that the 5-field cron [expr] (minute, hour, day of month, month, day of week) fires, in the zone of
 * [from]. Each field takes `*`, a number, a range `a-b`, a step `*\/n` or `a-b/n`, and lists of them. Day of week 0 and 7 are
 * Sunday. When both day fields are set, either one matches (as cron does). Null for an expression it cannot read, or with no run
 * in the next 366 days.
 */
internal fun cronNext(expr: String, from: ZonedDateTime): ZonedDateTime? {
    val f = expr.trim().split(BLANKS)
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
