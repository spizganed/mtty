package com.spizganed.mtty.platform

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What happened around each spoken turn, to tune when a turn ends ([turnWaitMs], [VoiceGate]): the lines and when they came, the loudness of
 * the microphone (32 ms steps, no sound), when it was sent and what came in the [AFTER_MS] after that (speech right after a send: cut off).
 * One JSON line for each turn. Off by default (Settings, Voice).
 */
class VoiceLog(private val file: () -> File?) {
    private class Event(val at: Long, val kind: String, val text: String?)

    private val loud = ShortArray(FRAMES)
    private var frames = 0L
    private var lastFrame = 0L
    private val events = ArrayDeque<Event>()

    /** The loudness of one frame. Any thread. */
    @Synchronized fun frame(rms: Float, now: Long) {
        loud[(frames++ % FRAMES).toInt()] = (rms * SCALE).toInt().coerceIn(0, Short.MAX_VALUE.toInt()).toShort()
        lastFrame = now
    }

    /** [kind]: "start" (the recognizer heard speech), "line" (it wrote a line), "sent", "voice" (the voice of the agent speaks), "still". */
    @Synchronized fun event(kind: String, now: Long, text: String? = null) {
        events += Event(now, kind, text)
        while (events.size > EVENTS_MAX) events.removeFirst()
    }

    /** The line for the turn that went out at [sent], or null when nothing of it is known. Times are ms from the first frame. */
    @Synchronized internal fun entry(sent: Long, facts: Map<String, Any?>): JSONObject? {
        val before = events.lastOrNull { it.kind == "sent" && it.at < sent }?.at ?: 0L
        val first = events.firstOrNull { it.at > before && it.kind != "sent" }?.at ?: return null
        val all = minOf(frames, FRAMES.toLong()).toInt()
        val from = maxOf(first - BEFORE_MS, lastFrame - all * FRAME_MS)
        val n = ((lastFrame - from) / FRAME_MS).toInt().coerceIn(0, all)
        val o = JSONObject().put("v", 1)
        facts.forEach { (k, v) -> o.put(k, v) }
        o.put("sent", sent - from)
        o.put("events", JSONArray().also { l -> events.filter { it.at >= from }.forEach { e -> l.put(JSONArray().put(e.at - from).put(e.kind).also { if (e.text != null) it.put(e.text) }) } })
        return o.put("loud", JSONArray().also { l -> for (i in frames - n until frames) l.put(loud[(i % FRAMES).toInt()].toInt()) })
    }

    /** Writes the turn that went out at [sent]. Call it [AFTER_MS] later, off the main thread. */
    fun write(sent: Long, facts: Map<String, Any?>) {
        val line = entry(sent, facts) ?: return
        val f = file() ?: return
        runCatching {
            f.parentFile?.mkdirs()
            f.appendText("$line\n")
            // Keeps the newer half.
            if (f.length() > BYTES_MAX) f.readLines().let { l -> f.writeText(l.drop(l.size / 2).joinToString("\n", postfix = "\n")) }
        }.onFailure { Logs.w("VoiceLog", "not written", it) }
    }

    companion object {
        const val AFTER_MS = 4_000L
        /** The file in the home of the Linux system, so an agent can read it. */
        const val PATH = "root/.config/mtty/voice-log.jsonl"
        private const val BEFORE_MS = 1_500L
        private const val FRAME_MS = 32L
        private const val FRAMES = 2_800 // 90 s
        private const val EVENTS_MAX = 200
        private const val SCALE = 10_000f
        private const val BYTES_MAX = 4_000_000L
    }
}
