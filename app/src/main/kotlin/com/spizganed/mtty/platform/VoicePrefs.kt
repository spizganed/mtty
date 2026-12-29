package com.spizganed.mtty.platform

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * How easily the user talks over the voice of the phone. EASY: headphones, the microphone hears nothing of it. HARD: the loudspeaker, where
 * an echo is left and the voice must not stop itself ([TalkOver]).
 */
enum class Interrupt { EASY, HARD }

/** How long mtty waits after speech. [factor] is the share of the normal wait ([turnWaitMs]). */
enum class Patience(val label: String, val factor: Float) { FAST("Faster", 0.8f), NORMAL("Normal", 1f), CALM("More patient", 1.4f) }

/** What the user tunes on the Voice page of Settings. [VoiceMode] reads it at each use, so a change works at once. */
object VoicePrefs {
    const val PATIENCE = "voice_patience"
    const val FILLER = "voice_filler"
    const val LOG = "voice_log"
    const val MIC = "voice_mic"
    const val FILTER = "voice_filter"
    private const val VOLUME = "voice_volume"
    private const val VOICE = "voice_id"
    /** The volume of the voice at which it plays as it is. Over it the voice is made louder, up to twice. */
    const val VOLUME_NORMAL = 50
    private val volumeNow = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    private val micNow = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    private var micLoaded = false

    private fun prefs(context: Context) = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
    fun patience(context: Context) = prefs(context).getString(PATIENCE, null).let { n -> Patience.entries.firstOrNull { it.name == n } } ?: Patience.NORMAL
    /** How long the microphone must be quiet after [words] before they go out. */
    fun quietMs(context: Context, words: String) = (turnWaitMs(words) * patience(context).factor).toLong()
    /** The volume of the voice, 0 to 100. Every player follows it at once. The volume of the phone is not touched. */
    fun volume(context: Context): kotlinx.coroutines.flow.StateFlow<Int?> {
        if (volumeNow.value == null) volumeNow.value = prefs(context).getInt(VOLUME, VOLUME_NORMAL)
        return volumeNow
    }
    fun setVolume(context: Context, to: Int) { volumeNow.value = to; prefs(context).edit().putInt(VOLUME, to).apply() }
    /** The id of the picked voice ([Phonon.voices]). The next sentence has it. */
    fun voice(context: Context): kotlinx.coroutines.flow.StateFlow<String> = voiceNow ?: kotlinx.coroutines.flow.MutableStateFlow(prefs(context).getString(VOICE, null) ?: Phonon.DEFAULT).also { voiceNow = it }
    @Volatile private var voiceNow: kotlinx.coroutines.flow.MutableStateFlow<String>? = null
    fun setVoice(context: Context, id: String) { voice(context); voiceNow!!.value = id; prefs(context).edit().putString(VOICE, id).apply() }
    /** The key of the picked microphone ([Microphones]). Null: Android decides. */
    fun mic(context: Context) = prefs(context).getString(MIC, null)
    /** Live key of the picked microphone so voice mode and Settings stay in sync. */
    fun micFlow(context: Context): kotlinx.coroutines.flow.StateFlow<String?> {
        if (!micLoaded) { micNow.value = prefs(context).getString(MIC, null); micLoaded = true }
        return micNow
    }
    fun setMic(context: Context, key: String?) {
        micLoaded = true; micNow.value = key
        prefs(context).edit().putString(MIC, key).apply()
    }
    /**
     * Android takes noise out of the microphone. It cuts soft starts and ends of words too (9 % wrong words with it, 5 % without, in a loud
     * street). Until the user picks: off with headphones, on with the loudspeaker, where the voice of the phone comes back into the microphone.
     */
    fun filter(context: Context) = prefs(context).run { if (contains(FILTER)) getBoolean(FILTER, true) else !headphones(context) }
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
