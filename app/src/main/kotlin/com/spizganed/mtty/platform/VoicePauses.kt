package com.spizganed.mtty.platform

import kotlin.math.min

/**
 * Cuts long pauses of the voice: Phonon ends each text with 0.6 s of silence. A pause keeps [TAIL] at its start and, when speech goes on,
 * [HEAD] at its end, so no sound of a word is lost. `pauses` in `web/src/voice/turns.ts` is the same.
 */
internal class VoicePauses(rate: Int) {
    private val step = rate / 100
    private val held = ShortArray(HEAD * step)
    private var holds = 0
    private var quiet = 0
    /** What [feed] gave. */
    var out = ShortArray(0); private set

    /** The next text begins: what was held is the end of the last one. */
    fun next() { holds = 0; quiet = 0 }

    /** Puts what is to be heard of the first [n] samples in [out], and says how many. */
    fun feed(pcm: ShortArray, n: Int): Int {
        if (out.size < n + held.size) out = ShortArray(n + held.size)
        var to = 0
        var at = 0
        while (at < n) {
            val len = min(step, n - at)
            var sum = 0.0
            for (i in at until at + len) sum += pcm[i].toDouble() * pcm[i]
            if (sum / len >= QUIET * QUIET) {
                held.copyInto(out, to, 0, holds); to += holds
                holds = 0; quiet = 0
            } else quiet += len
            if (quiet <= TAIL * step) { pcm.copyInto(out, to, at, at + len); to += len }
            else {
                val drop = (holds + len - held.size).coerceAtLeast(0)
                held.copyInto(held, 0, drop, holds)
                pcm.copyInto(held, holds - drop, at, at + len)
                holds += len - drop
            }
            at += len
        }
        return to
    }

    private companion object {
        /** In steps of 10 ms. With the 0.13 s before the next sentence a pause is about 0.4 s. */
        const val TAIL = 28
        const val HEAD = 14
        /** 0.004 of full scale. */
        const val QUIET = 131.0
    }
}
