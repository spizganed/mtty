package com.spizganed.mtty.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.spizganed.mtty.platform.Phonon
import com.spizganed.mtty.platform.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.spizganed.mtty.App
import com.spizganed.mtty.platform.ReadAloud
import com.spizganed.mtty.platform.Ears
import com.spizganed.mtty.platform.Microphones
import com.spizganed.mtty.platform.Patience
import com.spizganed.mtty.platform.SpeechModel
import com.spizganed.mtty.platform.Stt
import com.spizganed.mtty.platform.TinyAsr
import com.spizganed.mtty.platform.VoiceHear
import com.spizganed.mtty.platform.VoiceMode
import com.spizganed.mtty.platform.VoicePrefs
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.platform.openLink
import com.spizganed.mtty.platform.rememberPermissionAsk
import com.spizganed.mtty.ui.kit.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Settings, Voice: the voice with its download, its volume, how long it waits for you, and the models on the phone. */
@Composable
internal fun VoiceSettings() {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val app = context.applicationContext as App
    val prefs = remember { context.getSharedPreferences("mtty", Context.MODE_PRIVATE) }
    val model by SpeechModel.state.collectAsState()
    LaunchedEffect(Unit) { SpeechModel.look(context) }

    val ready = model is SpeechModel.State.Ready
    val loading = model as? SpeechModel.State.Loading
    if (!ready) UiDownloadHead(
        null, null,
        if (loading != null) null else "Download · ${SpeechModel.missing(app)} MB", loading?.part, (model as? SpeechModel.State.Failed)?.why, { SpeechModel.download(app) },
    )
    UiGroup {
        row {
            var mic by remember { mutableStateOf(prefs.getBoolean(LaunchPrefs.VOICE, true)) }
            UiToggleRow("Microphone button", null, mic, icon = UiIcons.Mic) { mic = it; prefs.edit().putBoolean(LaunchPrefs.VOICE, it).apply() }
        }
        row {
            UiEnabled(ready) {
                var on by remember { mutableStateOf(prefs.getBoolean(LaunchPrefs.VOICE_MODE, true)) }
                UiToggleRow("Voice mode", null, on, icon = UiIcons.Voice) { on = it; prefs.edit().putBoolean(LaunchPrefs.VOICE_MODE, it).apply() }
            }
        }
    }
    UiEnabled(ready) { VoiceRows(app, prefs) }
    if (ready) ModelRows(app)
    UiGroup(header = "About") {
        row { UiRow("Phonon", "By Gradium. English: Apache-2.0, others: CC BY-NC 4.0", icon = UiIcons.Voice, chevron = true, copy = false) { openLink(context, "https://github.com/gradium-ai/xn-ptts") } }
        row { UiRow("TinyASR", "Speech to text in 70 languages, from Telegram", icon = UiIcons.Mic, chevron = true, copy = false) { openLink(context, "https://github.com/dkaraush/tinyasr") } }
    }
}

/** The voices of Phonon, one language at a time, with the download of its model. A tap brings the voice (0.3 MB), takes it and lets it say a sentence. */
@Composable
private fun VoicePage(onDismiss: () -> Unit) {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val app = context.applicationContext as App
    val now by VoicePrefs.voice(context).collectAsState()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var lang by remember { mutableStateOf(Phonon.language(context, Phonon.picked(context).lang)) }
    var open by remember { mutableStateOf(false) }
    val voices = remember(lang) { Phonon.voices(context).filter { it.lang == lang.code } }
    val model by Phonon.loading.collectAsState()
    val failed by Phonon.failed.collectAsState()
    val missing = remember(lang, model == null) { Phonon.missing(context, lang.model).sumOf { it.bytes } }
    DisposableEffect(Unit) { onDispose { if (ReadAloud.speakingId.value == TRY_SAMPLE_ID) ReadAloud.stop() } }
    fun pick(v: Phonon.Voice) {
        if (loading != null) return
        loading = v.id; error = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { Phonon.fetchVoice(app, v) }.onFailure { Logs.w("Speech", "voice", it) }.isSuccess }
            loading = null
            if (!ok) { error = "The voice did not download. Check the internet and try again."; return@launch }
            VoicePrefs.setVoice(context, v.id)
            ReadAloud.stop()
            if (!VoiceMode.active.value) ReadAloud.toggle(context, TRY_SAMPLE_ID, lang.sample)
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(p.content)) {
            CompositionLocalProvider(LocalPageMenu provides null) {
                UiFrame("Voice", onBack = onDismiss) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = UiTokens.margin).navigationBarsPadding().padding(bottom = UiTokens.margin)) {
                        UiGroup {
                            row {
                                UiExpandRow("Language", lang.name, open, { open = !open }, Icons.Rounded.Public) {
                                    Phonon.languages(context).forEach { l ->
                                        UiRow(l.name, copy = false, trailing = { if (l === lang) Icon(Icons.Rounded.Check, "Shown", Modifier.size(UiTokens.rowChevron), tint = p.accent) }) { lang = l; open = false; error = null; Phonon.failed.value = null }
                                    }
                                }
                            }
                        }
                        if (missing > 0) UiDownloadHead(
                            null, null, if (model != null) null else "Download · ${missing / 1_000_000} MB", model?.takeIf { it.first == lang.model }?.second, failed, { Phonon.download(app, lang.model) },
                        )
                        UiReveal(error != null) { UiNote(error.orEmpty(), error = true) }
                        UiEnabled(missing == 0L) {
                            listOf("Female" to "female", "Male" to "male", "Characters" to null).forEach { (title, gender) ->
                                val some = voices.filter { it.gender == gender }
                                if (some.isNotEmpty()) UiGroup(header = title) {
                                    some.forEach { v ->
                                        row {
                                            UiRow(v.name, copy = false, trailing = {
                                                if (loading == v.id) UiSpinner() else if (now == v.id) Icon(Icons.Rounded.Check, "In use", Modifier.size(UiTokens.rowChevron), tint = p.accent)
                                            }) { pick(v) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How the voice speaks and listens. */
@Composable
private fun VoiceRows(app: App, prefs: android.content.SharedPreferences) {
    val context = LocalContext.current
    var openVoices by remember { mutableStateOf(false) }
    val voice by VoicePrefs.voice(context).collectAsState()
    UiGroup(header = "Speaking") {
        row { UiRow("Voice", icon = UiIcons.Voice, value = remember(voice) { Phonon.picked(context).run { if (lang == "en") name else "$name, ${Phonon.language(context, lang).name}" } }, chevron = true, copy = false) { openVoices = true } }
        row {
            val volume by VoicePrefs.volume(context).collectAsState()
            UiVolume(volume ?: VoicePrefs.VOLUME_NORMAL, { VoicePrefs.setVolume(context, it) }, Modifier.padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad))
        }
        row {
            var filler by remember { mutableStateOf(VoicePrefs.filler(context)) }
            UiToggleRow("Say when working", null, filler, icon = Icons.Rounded.RecordVoiceOver, info = "If the agent starts on a task without a word, voice mode says a short phrase. So you know that it heard you.") { filler = it; prefs.edit().putBoolean(VoicePrefs.FILLER, it).apply() }
        }
    }
    var openLanguage by remember { mutableStateOf(false) }
    val langFlow by Stt.languageFlow(context).collectAsState()
    val langTick by TinyAsr.installedTick.collectAsState()
    val currentLang = remember(langFlow, langTick) { Stt.languageLabel(context) }
    UiGroup(header = "Listening") {
        row { UiRow("Language", icon = Icons.Rounded.Public, value = currentLang, chevron = true, copy = false) { openLanguage = true } }
        row { MicrophoneRow() }
        row {
            var filter by remember { mutableStateOf(VoicePrefs.filter(context)) }
            UiToggleRow("Noise filter", null, filter, icon = Icons.Rounded.BlurOn, info = "Takes background noise out of the microphone before your words are read. Turn it off if your words get lost. Until you choose, it is off with headphones.") { filter = it; prefs.edit().putBoolean(VoicePrefs.FILTER, it).apply() }
        }
        row {
            var wait by remember { mutableStateOf(VoicePrefs.patience(context)) }
            UiChoiceRow("Wait before sending", UiIcons.Clock, Patience.entries.map { it.label }, wait.label) { l ->
                wait = Patience.entries.first { it.label == l }
                prefs.edit().putString(VoicePrefs.PATIENCE, wait.name).apply()
            }
        }
    }
    TryItGroup()
    var logSize by remember { mutableLongStateOf(app.userland.voiceLog()?.length() ?: 0L) }
    UiGroup(header = "Voice log") {
        row {
            var log by remember { mutableStateOf(VoicePrefs.log(context)) }
            UiToggleRow("Save voice log", null, log, icon = Icons.Rounded.History, info = "Keeps your spoken words, their times and the microphone loudness on this phone, to find voice problems. No sound is saved, and nothing is sent.") { log = it; prefs.edit().putBoolean(VoicePrefs.LOG, it).apply() }
        }
        if (logSize > 0) row {
            UiActionRow("Delete Log (${(logSize + 999) / 1000} KB)", icon = Icons.Rounded.Delete, destructive = true) { app.userland.voiceLog()?.delete(); logSize = 0 }
        }
    }
    if (openLanguage) SpeechLanguagePage(app) { openLanguage = false }
    if (openVoices) VoicePage { openVoices = false }
}

/** The way to get the space of the models back. */
@Composable
private fun ModelRows(app: App) {
    var confirmDelete by remember { mutableStateOf(false) }
    val loading by Phonon.loading.collectAsState()
    val packs by TinyAsr.installedTick.collectAsState()
    val size = remember(loading == null, packs) { SpeechModel.megabytes(app) }
    UiGroup(header = "Models") {
        row { UiActionRow("Delete Models ($size MB)", icon = Icons.Rounded.Delete, destructive = true) { confirmDelete = true } }
    }
    if (confirmDelete) UiAlert(
        { confirmDelete = false },
        { Text("Delete Models?") },
        { Text("Frees $size MB. Voice mode needs a download again.") },
        { UiAlertButton("Delete", destructive = true, main = true) { confirmDelete = false; SpeechModel.remove(app) } },
        { UiAlertButton("Cancel") { confirmDelete = false } },
    )
}

/** The microphone for voice mode and dictation. The list follows what is plugged in. */
@Composable
private fun MicrophoneRow() {
    val p = uiPaletteOf()
    val context = LocalContext.current
    var mics by remember { mutableStateOf(Microphones.list(context)) }
    val pick by VoicePrefs.micFlow(context).collectAsState()
    var open by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val unwatch = Microphones.watch(context) { mics = Microphones.list(context) }
        onDispose { unwatch() }
    }
    val now = mics.firstOrNull { it.key == pick }
    // A picked one that is not there now: Android decides until it is back.
    UiExpandRow("Microphone", now?.name ?: if (pick == null) "Automatic" else "${pick!!.substringAfter(':')} (not connected)", open, { open = !open }, UiIcons.Mic) {
        fun choose(key: String?) { VoicePrefs.setMic(context, key); open = false }
        val check: @Composable () -> Unit = { Icon(Icons.Rounded.Check, "In use", Modifier.size(UiTokens.rowChevron), tint = p.accent) }
        UiRow("Automatic", copy = false, trailing = { if (pick == null) check() }) { choose(null) }
        mics.forEach { m -> UiRow(m.name, detail = null, copy = false, trailing = { if (pick == m.key) check() }) { choose(m.key) } }
    }
}

/** Play a the voice sample at the set volume or test the set microphone locally without sending anything. */
@Composable
private fun TryItGroup() {
    val p = uiPaletteOf()
    val context = LocalContext.current
    val enabled = LocalUiEnabled.current
    val voiceActive by VoiceMode.active.collectAsState()
    val speakingId by ReadAloud.speakingId.collectAsState()
    val playing = speakingId == TRY_SAMPLE_ID
    val micKey by VoicePrefs.micFlow(context).collectAsState()
    val ears = remember { Ears(context.applicationContext) }
    val earsOpen by ears.open.collectAsState()
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var hearing by remember { mutableStateOf(false) }
    var heard by remember { mutableStateOf("") }
    var done by remember { mutableStateOf("") }
    var testError by remember { mutableStateOf<String?>(null) }
    var switchJob by remember { mutableStateOf<Job?>(null) }

    fun stopTest() {
        switchJob?.cancel(); switchJob = null
        testing = false; hearing = false
        ears.stop()
    }

    fun stopAll() {
        stopTest()
        if (ReadAloud.speakingId.value == TRY_SAMPLE_ID) ReadAloud.stop()
    }

    val listener = remember {
        object : Ears.Listener {
            override fun onStart() { hearing = true; testError = null }
            override fun onWords(words: String) { heard = "$done $words".trim() }
            override fun onTurn(words: String) {
                hearing = false
                if (words.any { it.isLetterOrDigit() }) done = "$done $words".trim()
                heard = done
            }
            override fun onError(why: String) { hearing = false; testError = why; stopTest() }
        }
    }

    fun startTest() {
        if (playing) ReadAloud.stop()
        done = ""; heard = ""; testError = null; hearing = false; testing = true
        ears.muted = false; ears.guarded = false
        ears.start(listener)
    }

    val askMic = rememberPermissionAsk(Manifest.permission.RECORD_AUDIO) { ok ->
        if (ok) startTest() else testError = "Microphone permission is needed."
    }

    LaunchedEffect(micKey) {
        if (!testing) return@LaunchedEffect
        switchJob?.cancel()
        ears.stop()
        switchJob = scope.launch {
            delay(120L)
            if (!testing) return@launch
            ears.start(listener)
        }
    }

    LaunchedEffect(voiceActive, enabled) { if (voiceActive || !enabled) stopAll() }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stopAll() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stopAll() }
    }

    val hear = remember(ears) { VoiceHear { now, out -> ears.meter.read(now, out.user) } }
    val canRun = enabled && !voiceActive
    UiGroup(header = "Try it") {
        row {
            UiActionRow(if (playing) "Stop Voice" else "Play Voice", if (playing) null else UiIcons.Volume, enabled = canRun) {
                if (playing) ReadAloud.stop() else { stopTest(); ReadAloud.toggle(context, TRY_SAMPLE_ID, Phonon.language(context, Phonon.picked(context).lang).sample) }
            }
        }
        row {
            UiActionRow(if (testing) "Stop Test" else "Test Microphone", if (testing) null else UiIcons.Mic, enabled = canRun) {
                if (testing) stopTest()
                else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startTest()
                else askMic()
            }
        }
        if (testing || testError != null || heard.isNotBlank()) row {
            Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.rowPad), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                UiReveal(testing) {
                    VoiceWave(
                        state = if (!earsOpen) VoiceState.LOADING else if (hearing) VoiceState.HEARING else VoiceState.LISTENING,
                        micOff = false,
                        quiet = true,
                        hear = hear,
                    )
                }
                when {
                    testError != null -> Text(testError!!, style = UiTokens.footnote, color = MaterialTheme.colorScheme.error)
                    heard.isNotBlank() -> Text(heard, style = UiTokens.body, color = p.label)
                    testing -> Text(if (earsOpen) "Say something…" else "Getting ready…", style = UiTokens.footnote, color = p.secondary)
                }
            }
        }
    }
}

private const val TRY_SAMPLE_ID = "voice_settings_sample"
