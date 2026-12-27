package com.spizganed.mtty.ui.settings

import com.spizganed.mtty.platform.Microphones
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.BlurOn
import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.spizganed.mtty.App
import com.spizganed.mtty.R
import com.spizganed.mtty.platform.Patience
import com.spizganed.mtty.platform.SpeechModel
import com.spizganed.mtty.platform.VoicePrefs
import com.spizganed.mtty.platform.openLink
import com.spizganed.mtty.ui.kit.*

/** Settings, Voice: the voice (Doosha), its volume, how long it waits for you, and the models on the phone. */
@Composable
internal fun VoiceSettings() {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val app = context.applicationContext as App
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val model by SpeechModel.state.collectAsState()
    val version by SpeechModel.voiceVersion.collectAsState()
    LaunchedEffect(Unit) { SpeechModel.look(context); SpeechModel.checkVoiceUpdate(app) }

    Column(Modifier.fillMaxWidth().padding(vertical = UiTokens.margin), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Image(painterResource(R.drawable.logo_doosha), null, Modifier.size(UiTokens.voiceLogo))
        Text("Doosha", style = UiTokens.title2, color = p.label)
        Text(listOfNotNull(version?.let { "Version $it" }, "Speaks on your phone").joinToString(" · "), style = UiTokens.footnote, color = p.secondary)
    }
    UiGroup {
        row {
            var on by remember { mutableStateOf(prefs.getBoolean(LaunchPrefs.VOICE_MODE, true)) }
            UiToggleRow("Voice mode", "Talk with your agents. Off hides the button in the message box.", on, icon = Icons.Rounded.GraphicEq) { on = it; prefs.edit().putBoolean(LaunchPrefs.VOICE_MODE, it).apply() }
        }
        row {
            var mic by remember { mutableStateOf(prefs.getBoolean(LaunchPrefs.VOICE, true)) }
            UiToggleRow("Microphone button", "Dictate into the message box.", mic, icon = UiIcons.Mic) { mic = it; prefs.edit().putBoolean(LaunchPrefs.VOICE, it).apply() }
        }
    }
    UiGroup(header = "Speaking", footer = "Only the voice, not the volume of your phone. 50 is normal.") {
        row {
            val volume by VoicePrefs.volume(context).collectAsState()
            UiVolume(volume ?: VoicePrefs.VOLUME_NORMAL, { VoicePrefs.setVolume(context, it) }, Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad))
        }
        row {
            var filler by remember { mutableStateOf(VoicePrefs.filler(context)) }
            UiToggleRow("Say when it works", "\"Let me check\" when the agent starts to work without a word.", filler, icon = Icons.Rounded.RecordVoiceOver) { filler = it; prefs.edit().putBoolean(VoicePrefs.FILLER, it).apply() }
        }
    }
    UiGroup(header = "Listening", footer = "The noise filter can cut soft words. Try it off when mtty mishears you. mtty waits longer when your sentence is not finished.") {
        row { MicrophoneRow(prefs) }
        row {
            var filter by remember { mutableStateOf(VoicePrefs.filter(context)) }
            UiToggleRow("Noise filter", "From the next voice chat on.", filter, icon = Icons.Rounded.BlurOn) { filter = it; prefs.edit().putBoolean(VoicePrefs.FILTER, it).apply() }
        }
        row {
            var wait by remember { mutableStateOf(VoicePrefs.patience(context)) }
            UiChoiceRow("Wait before sending", UiIcons.Clock, Patience.entries.map { it.label }, wait.label) { l ->
                wait = Patience.entries.first { it.label == l }
                prefs.edit().putString(VoicePrefs.PATIENCE, wait.name).apply()
            }
        }
    }
    ModelRows(app, model)
    var logSize by remember { mutableLongStateOf(app.userland.voiceLog()?.length() ?: 0L) }
    UiGroup(header = "Voice log", footer = "Helps to tune when mtty sends. It holds your words, their times and how loud the microphone was, no sound. It stays on this phone, in ~/.config/mtty/voice-log.jsonl.") {
        row {
            var log by remember { mutableStateOf(VoicePrefs.log(context)) }
            UiToggleRow("Keep a voice log", "From the next voice chat on.", log, icon = Icons.Rounded.History) { log = it; prefs.edit().putBoolean(VoicePrefs.LOG, it).apply() }
        }
        if (logSize > 0) row {
            UiActionRow("Delete the Log (${(logSize + 999) / 1000} KB)", icon = Icons.Rounded.Delete, destructive = true) { app.userland.voiceLog()?.delete(); logSize = 0 }
        }
    }
    UiGroup(header = "About Doosha") {
        row { UiRow("GitHub", "spizganed/doosha", icon = Icons.Rounded.Code, chevron = true, copy = false) { openLink(context, "https://github.com/spizganed/doosha") } }
        row { UiRow("Hugging Face", "spizganed/doosha", icon = Icons.Rounded.Public, chevron = true, copy = false) { openLink(context, "https://huggingface.co/spizganed/doosha") } }
    }
}

@Composable
private fun ModelRows(app: App, model: SpeechModel.State) {
    val update by SpeechModel.voiceUpdate.collectAsState()
    val updating by SpeechModel.voiceUpdating.collectAsState()
    val ready = model is SpeechModel.State.Ready
    UiGroup(header = "Models", footer = "${SpeechModel.recognizer} understands your speech, Doosha speaks. English. Without them the microphone uses the speech service of the phone.") {
        when (model) {
            is SpeechModel.State.Ready -> row { UiActionRow("Delete Models (${SpeechModel.megabytes} MB)", icon = Icons.Rounded.Delete, destructive = true) { SpeechModel.remove(app) } }
            is SpeechModel.State.Loading -> row { UiRow("Downloading", "${(model.part * 100).toInt()} %", icon = Icons.Rounded.Download, copy = false) }
            else -> row { UiRow("Download", (model as? SpeechModel.State.Failed)?.why ?: "${SpeechModel.megabytes} MB", icon = Icons.Rounded.Download, copy = false) { SpeechModel.download(app) } }
        }
        val part = updating
        val next = update
        if (part != null) row { UiRow("Updating Doosha", "${(part * 100).toInt()} %", icon = Icons.Rounded.Download, copy = false) }
        else if (next != null && ready) row { UiRow("Update Doosha to ${next.version}", "${next.notes.ifBlank { "A newer voice." }} ${next.bytes / 1_000_000} MB", icon = Icons.Rounded.Download, copy = false) { SpeechModel.updateVoice(app) } }
    }
}

/** The microphone for voice mode and dictation. The list follows what is plugged in. */
@Composable
private fun MicrophoneRow(prefs: android.content.SharedPreferences) {
    val p = uiPaletteOf()
    val context = LocalContext.current
    var mics by remember { mutableStateOf(Microphones.list(context)) }
    var pick by remember { mutableStateOf(VoicePrefs.mic(context)) }
    var open by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val am = context.getSystemService(android.media.AudioManager::class.java)
        val seen = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) { mics = Microphones.list(context) }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) { mics = Microphones.list(context) }
        }
        am.registerAudioDeviceCallback(seen, null)
        onDispose { am.unregisterAudioDeviceCallback(seen) }
    }
    val now = mics.firstOrNull { it.key == pick }
    // A picked one that is not there now: Android decides until it is back.
    UiExpandRow("Microphone", now?.name ?: if (pick == null) "Automatic" else "${pick!!.substringAfter(':')} (not connected)", open, { open = !open }, UiIcons.Mic) {
        fun choose(key: String?) { pick = key; prefs.edit().putString(VoicePrefs.MIC, key).apply(); open = false }
        val check: @Composable () -> Unit = { Icon(Icons.Rounded.Check, "In use", Modifier.size(UiTokens.rowChevron), tint = p.accent) }
        UiRow("Automatic", detail = "Android picks one", copy = false, trailing = { if (pick == null) check() }) { choose(null) }
        mics.forEach { m -> UiRow(m.name, detail = if (m.call) "The voice sounds like a phone call then" else null, copy = false, trailing = { if (pick == m.key) check() }) { choose(m.key) } }
    }
}
