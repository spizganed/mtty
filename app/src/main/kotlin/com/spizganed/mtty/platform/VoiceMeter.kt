package com.spizganed.mtty.platform

import kotlin.math.pow
import kotlin.math.sqrt

/** The loudness of a voice for the eye, 0 to 1, about 90 times a second. [user]: how loud the user is at this microphone, so a quiet one shows as well. */
internal class VoiceLoudness(rate: Int, private val user: SpeechLevel? = null) {
    private val slice = rate / 90
    private var count = 0
    private var sum = 0f
    private var tail = 0f

    /**
     * [x]: 1 is a loud syllable of this user. The noise of the room is under [ROOM] and shows nothing. It falls softly: the noise filter
     * of Android makes the gaps between words fully silent, and the bars would drop to nothing in the middle of a sentence.
     */
    private fun ofUser(x: Float): Float {
        val now = (((x - ROOM) / (1f - ROOM)).coerceAtLeast(0f) * 0.7f).pow(0.55f).coerceAtMost(1f)
        tail = maxOf(now, tail * FALL)
        return tail
    }

    private companion object {
        const val ROOM = 0.12f
        /** For each slice of 11 ms: to a third in 0.11 s. */
        const val FALL = 0.9f
    }

    /** [out] gets each finished slice with the sample of [pcm] that ends it. */
    fun feed(pcm: ShortArray, n: Int, out: (at: Int, loud: Float) -> Unit) {
        for (i in 0 until n) {
            val x = pcm[i] / 32768f
            sum += x * x
            if (++count < slice) continue
            val rms = sqrt(sum / slice)
            out(i, if (user != null) ofUser(rms / user.usual) else (rms * 9.5f).pow(0.58f).coerceAtMost(1f))
            count = 0; sum = 0f
        }
    }
}

/** The loudness of a voice with the time at which each part is heard. The sound of the voice is ready up to 0.6 s before it plays. */
class VoiceMeter {
    private class Slice(val at: Long, val loud: Float)
    private val line = ArrayDeque<Slice>()
    private var last: Slice? = null

    @Synchronized fun put(at: Long, loud: Float) { if (line.size >= 400) line.removeFirst(); line.addLast(Slice(at, loud)) }

    /** What is heard at [now] (elapsedRealtime). Between two frames the loudest counts, so no syllable gets lost. */
    @Synchronized fun read(now: Long): Float {
        var most = -1f
        while (line.isNotEmpty() && line.first().at <= now) { val s = line.removeFirst(); most = maxOf(most, s.loud); last = s }
        return if (most >= 0f) most else last?.takeIf { now - it.at < 90 }?.loud ?: 0f
    }

    @Synchronized fun clear() { line.clear(); last = null }
}

/** The loudness of both voices at one frame, 0..1. Reused across frames so drawing allocates nothing. */
class VoiceLevels(var user: Float = 0f, var voice: Float = 0f)

/** Reads both voice meters once per frame into [out] without boxing. */
fun interface VoiceHear {
    fun hear(now: Long, out: VoiceLevels)
}
