package com.spizganed.mtty.ui.kit

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.spizganed.mtty.App
import com.spizganed.mtty.Motion
import com.spizganed.mtty.platform.SpeechModel
import com.spizganed.mtty.platform.VoiceMode
import com.spizganed.mtty.platform.VoicePrefs
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.platform.fastAlways
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Voice mode in the place of the message box: the words of the user as they come, a wave in the colour of who talks, and three
 * buttons. The chat over it stays readable. On the first use it asks for the speech model.
 */
@Composable
internal fun VoicePanel(voice: VoiceMode) {
    val p = uiPaletteOf()
    val app = LocalContext.current.applicationContext as App
    val state by voice.state.collectAsState()
    val words by voice.words.collectAsState()
    val error by voice.error.collectAsState()
    val micOff by voice.micOff.collectAsState()
    val quiet by voice.quiet.collectAsState()
    val volume by VoicePrefs.volume(app).collectAsState()

    LaunchedEffect(Unit) { SpeechModel.checkVoiceUpdate(app) }

    Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        // What the user says now, where the sent message will be.
        UiReveal(words.isNotBlank()) {
            val rising = rememberRisingText()
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(
                    words, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.bubble).padding(horizontal = UiTokens.margin, vertical = 10.dp).risingText(rising),
                    style = UiTokens.subhead, color = p.label.copy(alpha = if (state == VoiceState.HEARING) UiTokens.LIVE_WORDS else 1f), onTextLayout = { rising?.laidOut(it) },
                )
            }
        }
        if (state == VoiceState.MODEL) Column(
            Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)).padding(UiTokens.margin),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) { ModelAsk(voice) }
        else VoiceCard(
            state, error, micOff, if (quiet) 0 else volume ?: VoicePrefs.VOLUME_NORMAL, voice::hear,
            onMic = { voice.setMic(!micOff) }, onEnd = { voice.stop() },
            onVolume = { VoicePrefs.setVolume(app, it); if (quiet != (it == 0)) voice.setQuiet(it == 0) },
            onMute = { if (volume == 0) VoicePrefs.setVolume(app, VoicePrefs.VOLUME_NORMAL); voice.setQuiet(!quiet && volume != 0) },
        )
    }
}

/** The card of voice mode. [volume] is 0 while the voice is silent. [hear] gives the loudness at a time ([VoiceMode.hear]), once in each frame. */
@Composable
internal fun VoiceCard(
    state: VoiceState, error: String?, micOff: Boolean, volume: Int, hear: (Long) -> Float,
    onMic: () -> Unit, onEnd: () -> Unit, onVolume: (Int) -> Unit, onMute: () -> Unit,
) {
    val p = uiPaletteOf()
    val red = MaterialTheme.colorScheme.error
    var slider by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)), horizontalAlignment = Alignment.CenterHorizontally) {
        VoiceWave(state, micOff, hear)
        VoiceUpdate()
        UiReveal(slider) { UiVolume(volume, onVolume, Modifier.padding(horizontal = Space.md).padding(top = Space.sm), onMute) }
        // One row, as the foot of the message box: what happens at the start, the small buttons in the corner.
        Row(Modifier.fillMaxWidth().padding(start = UiTokens.margin, end = Space.sm, top = Space.xs, bottom = Space.sm), verticalAlignment = Alignment.CenterVertically) {
            UiSwapText(
                error ?: when {
                    state == VoiceState.SPEAKING -> "Talk to interrupt"
                    state == VoiceState.THINKING -> "Thinking"
                    state == VoiceState.LOADING -> "One moment"
                    micOff -> "Microphone off"
                    else -> "Listening"
                },
                UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), if (error != null) red else p.secondary, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 2,
            )
            UiIconButton(if (micOff) UiIcons.MicOff else UiIcons.Mic, if (micOff) "Unmute" else "Mute", onMic, tint = if (micOff) p.accentText else p.secondary)
            UiIconButton(volumeIcon(volume), "Volume", { slider = !slider }, tint = if (slider || volume == 0) p.accentText else p.secondary)
            Box(
                Modifier.padding(start = Space.xs).pressScale().size(UiTokens.composerButton).uiButtonSurface(Corners.pill, accent = true, tint = red).clickable(role = Role.Button, onClick = onEnd).semantics { contentDescription = "End" },
                contentAlignment = Alignment.Center,
            ) { Icon(UiIcons.Close, null, Modifier.size(UiTokens.rowIcon), tint = red) }
        }
    }
}

/** A newer voice, or its download. */
@Composable
private fun VoiceUpdate() {
    val p = uiPaletteOf()
    val app = LocalContext.current.applicationContext as App
    val next = SpeechModel.voiceUpdate.collectAsState().value
    val part = SpeechModel.voiceUpdating.collectAsState().value
    if (part != null) Text("Updating voice ${(part * 100).toInt()}%", Modifier.padding(top = Space.xs), style = UiTokens.caption1, color = p.accentText)
    else if (next != null) Text(
        "Update Voice",
        Modifier.padding(top = Space.sm).clip(Corners.pill).background(p.control).clickable(role = Role.Button) { SpeechModel.updateVoice(app) }.padding(horizontal = Space.md, vertical = Space.xs),
        style = UiTokens.caption1, color = p.accentText,
    )
}

private fun volumeIcon(volume: Int) = when {
    volume == 0 -> UiIcons.VolumeOff
    volume < VoicePrefs.VOLUME_NORMAL -> UiIcons.VolumeLow
    else -> UiIcons.Volume
}

/**
 * The volume of the voice, 0 to 100: a wide bar that fills under the finger, with a tick at the normal loudness. Voice mode and
 * Settings, Voice use it. [onMute]: what a tap on the speaker does.
 */
@Composable
internal fun UiVolume(volume: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier, onMute: (() -> Unit)? = null) {
    val p = uiPaletteOf()
    val view = LocalView.current
    val now by rememberUpdatedState(volume)
    val set by rememberUpdatedState(onChange)
    fun pick(x: Float, width: Int) {
        val at = (x / width * 100).roundToInt().coerceIn(0, 100)
        // It holds on to the normal loudness for a moment.
        val to = if (abs(at - VoicePrefs.VOLUME_NORMAL) <= 2) VoicePrefs.VOLUME_NORMAL else at
        if (to == now) return
        if (to == VoicePrefs.VOLUME_NORMAL || to == 0 || to == 100) Haptic.threshold(view)
        set(to)
    }
    Box(
        modifier.fillMaxWidth().height(UiTokens.hit).clip(Corners.pill).background(p.control)
            .pointerInput(Unit) { detectTapGestures { pick(it.x, size.width) } }
            .pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> c.consume(); pick(c.position.x, size.width) } }
            .drawBehind {
                drawRect(p.accent.copy(alpha = 0.38f), size = Size(size.width * now / 100f, size.height))
                val x = size.width * VoicePrefs.VOLUME_NORMAL / 100f
                val h = 5.dp.toPx()
                drawLine(p.label.copy(alpha = 0.4f), Offset(x, size.height - h * 1.8f), Offset(x, size.height - h * 0.8f), 2.dp.toPx(), StrokeCap.Round)
            }
            .semantics {
                contentDescription = "Volume"
                progressBarRangeInfo = ProgressBarRangeInfo(volume.toFloat(), 0f..100f)
                setProgress { set(it.roundToInt().coerceIn(0, 100)); true }
            },
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).size(UiTokens.hit).clip(Corners.pill)
                .then(if (onMute != null) Modifier.clickable(role = Role.Button, onClickLabel = if (volume == 0) "Voice on" else "Voice off", onClick = onMute) else Modifier),
            contentAlignment = Alignment.Center,
        ) { Icon(volumeIcon(volume), null, Modifier.size(UiTokens.rowIcon), tint = p.label) }
        Text("$volume", Modifier.align(Alignment.CenterEnd).padding(end = UiTokens.margin), style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
    }
}

/** The first use: the model is a download, so it asks, with its size. */
@Composable
private fun ModelAsk(voice: VoiceMode) {
    val p = uiPaletteOf()
    val app = LocalContext.current.applicationContext as App
    val model by SpeechModel.state.collectAsState()
    val now = model
    Text("Voice needs a speech model", style = UiTokens.headline, color = p.label)
    Text(
        if (now is SpeechModel.State.Failed) now.why else "${SpeechModel.megabytes} MB, once. English. Your voice stays on this phone.",
        style = UiTokens.footnote, color = if (now is SpeechModel.State.Failed) MaterialTheme.colorScheme.error else p.secondary, textAlign = TextAlign.Center,
    )
    if (now is SpeechModel.State.Loading) { UiBar(now.part, color = p.accent); Text("${(now.part * 100).toInt()}%", style = UiTokens.footnote, color = p.secondary) }
    Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        UiButton("Not Now") { voice.stop() }
        if (now !is SpeechModel.State.Loading) UiButton(if (now is SpeechModel.State.Failed) "Try Again" else "Download", prominent = true) { SpeechModel.download(app) }
    }
}

/** Bars over the whole width of the card that ripple out from the middle with every syllable. */
@Composable
private fun VoiceWave(state: VoiceState, micOff: Boolean, hear: (Long) -> Float) {
    val p = uiPaletteOf()
    if (state == VoiceState.THINKING || state == VoiceState.LOADING) {
        Box(Modifier.height(UiTokens.voiceWave), contentAlignment = Alignment.Center) { WorkingMark(UiTokens.voiceWave / 3) }
        return
    }
    val deaf = micOff && state != VoiceState.SPEAKING
    val color by animateColorAsState(if (state == VoiceState.SPEAKING) p.label else if (deaf) p.secondary else p.accent, UiMotion.fade(), label = "voiceInk")
    val still = Motion.reduced()
    // The loudness of the last moments: a bar far from the middle shows an older one.
    val trail = remember { FloatArray(TRAIL) }
    val level = remember { mutableFloatStateOf(0f) }
    val clock = remember { mutableFloatStateOf(0f) }
    val sound by rememberUpdatedState { if (deaf) 0f else hear(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        var shift = 0f
        while (true) withFrameNanos { now ->
            val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
            last = now
            val to = sound()
            level.floatValue += (to - level.floatValue) * (1f - exp(-dt * if (to > level.floatValue) 40f else 14f))
            shift += dt
            while (shift >= TRAIL_STEP) { shift -= TRAIL_STEP; trail.copyInto(trail, 1, 0, TRAIL - 1); trail[0] = level.floatValue }
            if (!still) clock.floatValue = (clock.floatValue + dt) % 60f
        }
    }
    Canvas(Modifier.fillMaxWidth().height(UiTokens.voiceWave).padding(horizontal = UiTokens.margin, vertical = Space.sm).fastAlways()) {
        val w = 5.dp.toPx(); val step = w * 2
        // An odd number, so one bar is the middle.
        val half = ((size.width / step - 1) / 2).toInt()
        for (i in -half..half) {
            val far = abs(i) / half.toFloat()
            val at = far * (TRAIL - 1)
            val older = trail[at.toInt()] + (trail[minOf(at.toInt() + 1, TRAIL - 1)] - trail[at.toInt()]) * (at % 1f)
            val energy = (0.5f * level.floatValue + 0.5f * older).coerceIn(0f, 1f)
            val ripple = 0.65f + 0.35f * sin(clock.floatValue * 14f - far * 7f + i * 0.35f)
            // Uneven, as a voice is, and lower to the ends.
            val shape = (1f - 0.75f * far * far) * (0.82f + 0.18f * sin(i * 2.4f))
            val h = w + (size.height - w) * (energy * (0.4f + 0.85f * shape) * shape * ripple * 2.1f).coerceIn(0f, 1f)
            drawRoundRect(color, Offset(size.width / 2 + i * step - w / 2, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
        }
    }
}

/** Ours: the loudness of the last 0.25 s, from the middle to the ends. */
private const val TRAIL = 20
private const val TRAIL_STEP = 0.0125f
