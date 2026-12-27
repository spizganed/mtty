package com.spizganed.mtty.platform

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Splits a voice into [BANDS] bands, from the hum of a vowel to the hiss of an "s", each 0 to 1, about 90 times a second. It follows how
 * loud the speaker is, so a quiet voice fills the range too, and the noise of the room stays at 0.
 * [user]: how loud the user is at the microphone. Their sound can come with silence cut out between the words, so the whole loudness counts in steps as the ear
 * hears it, against how loud the user was in the last seconds, so a breath stays small and a shout is large.
 */
internal class VoiceBands(rate: Int, private val user: SpeechLevel? = null) {
    private class Filter(rate: Int, hz: Float) {
        private val w = 2 * PI.toFloat() * hz / rate
        private val alpha = sin(w) / (2 * Q)
        private val b0 = alpha / (1 + alpha)
        private val a1 = -2 * cos(w) / (1 + alpha)
        private val a2 = (1 - alpha) / (1 + alpha)
        private var x1 = 0f; private var x2 = 0f; private var y1 = 0f; private var y2 = 0f
        var sum = 0f
        var peak = QUIET
        fun feed(x: Float) {
            val y = b0 * (x - x2) - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            sum += y * y
        }
    }

    private val filters = HZ.map { Filter(rate, it) }
    private val slice = rate / 90
    private var count = 0
    private var sum = 0f
    private var noise = 0.002f
    private var usual = SpeechLevel.NORMAL

    /** [out] gets each finished slice with the sample of [pcm] that ends it. */
    fun feed(pcm: ShortArray, n: Int, out: (at: Int, bands: FloatArray) -> Unit) {
        for (i in 0 until n) {
            val x = pcm[i] / 32768f
            sum += x * x
            for (f in filters) f.feed(x)
            if (++count < slice) continue
            val rms = sqrt(sum / slice)
            noise = if (rms > noise) minOf(rms, noise * 1.006f + 1e-6f) else rms * 0.2f + noise * 0.8f
            val gate = ((rms / maxOf(noise, 0.0008f) - 1.6f) / 2.4f).coerceIn(0f, 1f)
            usual = maxOf(rms, usual * USUAL_FORGET, (user?.usual ?: SpeechLevel.NORMAL) * 1.3f)
            val size = if (user != null && rms > 0.0006f) (1f + 20f * log10(rms / usual) / RANGE_DB).coerceIn(0f, 1f).pow(1.3f) * minOf(1f, gate * 1.5f) else 0f
            out(i, FloatArray(BANDS) { b ->
                val f = filters[b]
                val e = sqrt(f.sum / slice)
                f.sum = 0f
                f.peak = maxOf(e, f.peak * FORGET, QUIET)
                val part = (e / f.peak).pow(0.75f)
                if (user != null) size * (0.4f + 0.6f * part) else part * gate
            })
            count = 0; sum = 0f
        }
    }

    companion object {
        const val BANDS = 5
        private val HZ = floatArrayOf(170f, 420f, 950f, 2000f, 4200f)
        private const val Q = 1.1f
        /** Ours: a band under this is quiet, however long it was so. */
        private const val QUIET = 0.006f
        /** Ours: the loudest moment of the user counts for about 12 s, and never less than how loud they are as a rule ([SpeechLevel]). */
        private const val USUAL_FORGET = 0.9991f
        /** Ours: a voice this much under the usual one shows nothing. */
        private const val RANGE_DB = 30f
        /** Ours: the loudest moment counts for about 3 s. */
        private const val FORGET = 0.9963f
    }
}

/** The bands of a voice with the time at which each is heard. The sound of Doosha is ready up to 0.6 s before it plays. */
class VoiceMeter {
    private class Slice(val at: Long, val bands: FloatArray)
    private val line = ArrayDeque<Slice>()
    private var last: Slice? = null

    @Synchronized fun put(at: Long, bands: FloatArray) { if (line.size >= 400) line.removeFirst(); line.addLast(Slice(at, bands)) }

    /** Fills [into] with what is heard at [now] (elapsedRealtime). Between two frames the loudest counts, so no syllable gets lost. */
    @Synchronized fun read(now: Long, into: FloatArray) {
        var fresh = false
        while (line.isNotEmpty() && line.first().at <= now) {
            val s = line.removeFirst()
            for (b in into.indices) into[b] = if (fresh) maxOf(into[b], s.bands[b]) else s.bands[b]
            last = s; fresh = true
        }
        if (fresh) return
        val s = last?.takeIf { now - it.at < 90 }
        for (b in into.indices) into[b] = s?.bands?.get(b) ?: 0f
    }

    @Synchronized fun clear() { line.clear(); last = null }
}
