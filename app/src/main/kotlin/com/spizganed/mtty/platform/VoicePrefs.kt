package com.spizganed.mtty.platform

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/** How loud ([rms]) and how long ([frames] of 32 ms) speech must be to stop the voice. */
enum class Interrupt(val rms: Float, val frames: Int) {
    /** Headphones: the microphone hardly hears the voice. */
    EASY(0.045f, 4),
    /** The loudspeaker of the phone: the voice must not stop itself. */
    HARD(0.11f, 8)
}

/** How long mtty waits after speech. [factor] is the share of the normal wait ([turnWaitMs]). */
enum class Patience(val label: String, val factor: Float) { FAST("Faster", 0.8f), NORMAL("Normal", 1f), CALM("More patient", 1.4f) }

/** What the user tunes on the Voice page of Settings. [VoiceMode] reads it at each use, so a change works at once. */
object VoicePrefs {
    const val PATIENCE = "voice_patience"
    const val FILLER = "voice_filler"
    const val LOG = "voice_log"

    private fun prefs(context: Context) = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    fun patience(context: Context) = prefs(context).getString(PATIENCE, null).let { n -> Patience.entries.firstOrNull { it.name == n } } ?: Patience.NORMAL
    /** How long the microphone must be quiet after [words] before they go out. */
    fun quietMs(context: Context, words: String) = (turnWaitMs(words) * patience(context).factor).toLong()
    fun log(context: Context) = prefs(context).getBoolean(LOG, false)
    fun headphones(context: Context) = interrupt(context) == Interrupt.EASY
    fun filler(context: Context) = prefs(context).getBoolean(FILLER, true)

    private val HEADPHONES = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
    )
    fun interrupt(context: Context) = context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .let { out -> if (out.any { it.type in HEADPHONES }) Interrupt.EASY else Interrupt.HARD }
}
