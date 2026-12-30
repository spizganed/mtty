package com.spizganed.mtty.platform

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What a voice sounds like, for the eye: [BANDS] parts from the low to the high sounds, 0 to 1, [PER_SECOND] times a second. Speech is loud in
 * the lows, so the highs are lifted, and each part learns the noise of the room. `web/src/voice/bands.ts` does the same.
 */
internal class VoiceBands(private val rate: Int) {
    private val size = if (rate >= 20_000) 1_024 else 512
    private val half = size / 2
    private val slice = rate / PER_SECOND
    private var fresh = 0
    private val ring = FloatArray(size)
    private var at = 0
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val power = FloatArray(half + 1)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / (size - 1))).toFloat() }
    private val turned = IntArray(size) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(size)) }
    private val cosOf = FloatArray(half) { cos(-2 * PI * it / size).toFloat() }
    private val sinOf = FloatArray(half) { sin(-2 * PI * it / size).toFloat() }
    private val first = IntArray(BANDS)
    private val weights: Array<FloatArray>
    private val lift = FloatArray(BANDS)
    private val noise = FloatArray(BANDS) { -64f }
    private var peak = -26f
    private val out = FloatArray(BANDS)

    init {
        fun mel(hz: Double) = 2595 * log10(1 + hz / 700)
        fun hz(k: Int): Double = mel(LOW).let { l -> 700 * (10.0.pow((l + (mel(HIGH) - l) * k / (BANDS + 1)) / 2595) - 1) }
        val bin = rate.toDouble() / size
        weights = Array(BANDS) { b ->
            val (low, mid, high) = Triple(hz(b), hz(b + 1), hz(b + 2))
            first[b] = max(1, floor(low / bin).toInt())
            val w = FloatArray(min(half, ceil(high / bin).toInt()) - first[b] + 1) { val f = (it + first[b]) * bin; max(0.0, if (f <= mid) (f - low) / (mid - low) else (high - f) / (high - mid)).toFloat() }
            if (w.sum() < 1e-3f) w[(Math.round(mid / bin).toInt() - first[b]).coerceIn(w.indices)] = 1f
            lift[b] = (max(0.75, (mid / 220).pow(0.65)) / sqrt(w.sum())).toFloat()
            w
        }
    }

    /** [gain] brings a quiet microphone to the usual level. [out] gets each finished slice with the sample of [pcm] that ends it; the array is used again. */
    fun feed(pcm: ShortArray, n: Int, gain: Float = 1f, out: (at: Int, bands: FloatArray) -> Unit) {
        for (i in 0 until n) {
            ring[at] = pcm[i] / 32768f * gain
            if (++at == size) at = 0
            if (++fresh == slice) { fresh = 0; look(); out(i, this.out) }
        }
    }

    private fun look() {
        for (i in 0 until size) { val to = turned[i]; re[to] = ring[(at + i) % size] * window[i]; im[to] = 0f }
        var part = 2
        while (part <= size) {
            val h = part / 2
            for (from in 0 until size step part) for (j in 0 until h) {
                val c = cosOf[j * (size / part)]; val s = sinOf[j * (size / part)]
                val u = from + j; val v = u + h
                val r = c * re[v] - s * im[v]; val m = c * im[v] + s * re[v]
                re[v] = re[u] - r; im[v] = im[u] - m
                re[u] += r; im[u] += m
            }
            part *= 2
        }
        val scale = 4f / size / size
        for (k in 0..half) power[k] = (re[k] * re[k] + im[k] * im[k]) * scale
        var top = -120f
        for (b in 0 until BANDS) {
            var e = 0f
            for (j in weights[b].indices) e += power[first[b] + j] * weights[b][j]
            out[b] = 20 * log10(sqrt(e) * lift[b] + 1e-7f)
            top = max(top, out[b])
        }
        if (top > peak) peak += (top - peak) * PEAK_UP else if (top > -60) peak += (top - peak) * PEAK_DOWN
        peak = peak.coerceIn(-38f, -6f)
        for (b in 0 until BANDS) {
            val db = out[b]
            if (db < noise[b]) noise[b] += (db - noise[b]) * NOISE_DOWN else if (db < noise[b] + 10) noise[b] += (db - noise[b]) * NOISE_UP
            noise[b] = noise[b].coerceIn(-74f, -42f)
            val low = max(noise[b] + 8, peak - 34)
            out[b] = ((db - low) / (max(low + 16, peak) - low)).coerceIn(0f, 1f).pow(1.35f)
        }
    }

    companion object {
        const val BANDS = 24
        private const val PER_SECOND = 60
        private const val LOW = 80.0
        private const val HIGH = 6_000.0
        /** The share of the way for one slice, from a rate for a second. */
        private fun share(rate: Float) = 1 - exp(-rate / PER_SECOND)
        private val PEAK_UP = share(12f)
        private val PEAK_DOWN = share(0.35f)
        private val NOISE_UP = share(0.6f)
        private val NOISE_DOWN = share(8f)
    }
}

/** The bands of a voice with the time at which each slice is heard. The sound of the voice is ready up to 0.6 s before it plays. */
class VoiceMeter {
    private class Slice { var at = 0L; val bands = FloatArray(VoiceBands.BANDS) }
    private val line = ArrayDeque<Slice>()
    private val spare = ArrayDeque<Slice>()
    private var last: Slice? = null

    @Synchronized fun put(at: Long, bands: FloatArray) {
        val s = (if (line.size >= MOST) line.removeFirst() else spare.removeLastOrNull()) ?: Slice()
        s.at = at
        bands.copyInto(s.bands)
        line.addLast(s)
    }

    /** Puts what is heard at [now] (elapsedRealtime) in [out]. Between two frames the loudest of each band counts, so no syllable gets lost. */
    @Synchronized fun read(now: Long, out: FloatArray) {
        out.fill(0f)
        var got = false
        while (line.isNotEmpty() && line.first().at <= now) {
            val s = line.removeFirst()
            for (b in out.indices) out[b] = maxOf(out[b], s.bands[b])
            last?.let(spare::addLast)
            last = s
            got = true
        }
        if (!got) last?.takeIf { now - it.at < 90 }?.bands?.copyInto(out)
    }

    @Synchronized fun clear() { line.clear(); last = null }

    private companion object { const val MOST = 300 }
}

/** The bands of both voices at one frame, 0..1. Reused across frames so drawing allocates nothing. */
class VoiceLevels { val user = FloatArray(VoiceBands.BANDS); val voice = FloatArray(VoiceBands.BANDS) }

/** Reads both voice meters once per frame into [out] without boxing. */
fun interface VoiceHear {
    fun hear(now: Long, out: VoiceLevels)
}
