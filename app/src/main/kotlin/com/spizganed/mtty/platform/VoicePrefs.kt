package com.spizganed.mtty.platform

import android.content.Context

/** How loud ([rms]) and how long ([frames] of 32 ms) speech must be to stop the voice. */
enum class Interrupt(val label: String, val rms: Float, val frames: Int) {
    EASY("Easily", 0.035f, 3), NORMAL("Normal", 0.055f, 4), HARD("Loud only", 0.11f, 8)
}

/** What the user tunes on the Voice page of Settings. [VoiceMode] reads it at each use, so a change works at once. */
object VoicePrefs {
    /** The quiet time after speech before it is sent, in seconds. */
    const val WAIT = "voice_wait"
    const val WAIT_DEFAULT = 2f
    const val INTERRUPT = "voice_interrupt"
    const val FILLER = "voice_filler"
    /** The recognizer ends a line only after this much quiet ([Moonshine], vad_window_duration). */
    private const val LINE_MS = 450L

    private fun prefs(context: Context) = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    fun holdMs(context: Context) = ((prefs(context).getFloat(WAIT, WAIT_DEFAULT) * 1000).toLong() - LINE_MS).coerceAtLeast(0L)
    fun interrupt(context: Context) = prefs(context).getString(INTERRUPT, null).let { n -> Interrupt.entries.firstOrNull { it.name == n } } ?: Interrupt.NORMAL
    fun filler(context: Context) = prefs(context).getBoolean(FILLER, true)
}
