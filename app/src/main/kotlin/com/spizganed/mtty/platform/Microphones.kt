package com.spizganed.mtty.platform

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** A microphone that Android names now. [key] finds the same one again later. [call]: Android has to open it as for a phone call. */
internal data class Mic(val key: String, val name: String, val call: Boolean, val device: AudioDeviceInfo)

/** What a microphone sits in, for its icon. */
internal enum class MicKind { PHONE, HEADSET, OTHER }

/** The microphones of the phone and of what is connected to it, for voice mode and dictation. */
internal object Microphones {
    private val CALL = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
    private val WIRED = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE)
    @Volatile private var activeCall: Mic? = null

    fun list(context: Context): List<Mic> {
        val am = context.getSystemService(AudioManager::class.java)
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
        val own = inputs.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        val mics = own.map { Mic("phone:${it.address}", phoneMicName(it.address, own.size), false, it) } +
            inputs.filter { it.type in WIRED }.map { Mic("wired:${it.productName}", "${it.productName}", false, it) } +
            // A Bluetooth microphone is a device of a call: only Android 12 and newer opens it with no call.
            (if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices.filter { it.type in CALL }.map { Mic("bluetooth:${it.productName}", "${it.productName}", true, it) } else emptyList())
        return mics.distinctBy { it.key }
    }

    fun kind(device: AudioDeviceInfo) = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> MicKind.PHONE
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET -> MicKind.HEADSET
        else -> MicKind.OTHER
    }

    /** The name of the microphone that Android uses now, as [list] has it. */
    fun nameOf(context: Context, device: AudioDeviceInfo): String =
        if (device.type != AudioDeviceInfo.TYPE_BUILTIN_MIC) "${device.productName}"
        else phoneMicName(device.address, context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS).count { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC })

    /** "bottom" and "back" are the words of Android for the places. */
    internal fun phoneMicName(address: String?, count: Int) = when {
        count < 2 || address.isNullOrBlank() -> "Phone"
        address == "bottom" -> "Phone, bottom"
        address == "back" -> "Phone, top or back"
        else -> "Phone, $address"
    }

    /** Short display name for a picked microphone or automatic fallback. */
    fun shortName(mic: Mic?, savedKey: String?): String = when {
        mic != null -> mic.name
        savedKey == null -> "Automatic"
        else -> savedKey.substringAfter(':')
    }

    /** Watches connected audio devices and invokes [onChange] when the list changes. Returns an unregister callback. */
    fun watch(context: Context, onChange: () -> Unit): () -> Unit {
        val am = context.getSystemService(AudioManager::class.java)
        val seen = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = onChange()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = onChange()
        }
        am.registerAudioDeviceCallback(seen, null)
        return { am.unregisterAudioDeviceCallback(seen) }
    }

    /** The picked one, when it is there now. Null: Android decides. */
    fun picked(context: Context): Mic? = VoicePrefs.mic(context)?.let { key -> list(context).firstOrNull { it.key == key } }

    /** Opens a Bluetooth microphone. Call [release] when the microphone closes. */
    fun open(context: Context, mic: Mic?) {
        if (mic?.call == true && Build.VERSION.SDK_INT >= 31) {
            activeCall = mic
            runCatching { context.getSystemService(AudioManager::class.java).setCommunicationDevice(mic.device) }.onFailure { Logs.w("Microphones", "bluetooth microphone", it) }
        }
    }

    fun release(context: Context, mic: Mic?) {
        if (mic?.call == true && Build.VERSION.SDK_INT >= 31 && activeCall == mic) {
            activeCall = null
            runCatching { context.getSystemService(AudioManager::class.java).clearCommunicationDevice() }
        }
    }
}
