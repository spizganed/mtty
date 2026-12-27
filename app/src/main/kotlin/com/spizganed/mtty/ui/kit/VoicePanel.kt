package com.spizganed.mtty.ui.kit

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Voice mode in the place of the message box: the words of the user as they come, a wave of light in the colour of who talks, and three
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
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(
                    words, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(UiTokens.groupRadius)).background(p.bubble).padding(horizontal = UiTokens.margin, vertical = 10.dp),
                    style = UiTokens.subhead, color = p.label.copy(alpha = if (state == VoiceState.HEARING) UiTokens.LIVE_WORDS else 1f),
                )
            }
        }
        if (state == VoiceState.MODEL) Column(
            Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)).padding(UiTokens.margin),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) { ModelAsk(voice) }
        else VoiceCard(
            state, error, micOff, if (quiet) 0 else volume ?: VoicePrefs.VOLUME_NORMAL, { voice.level.value },
            onMic = { voice.setMic(!micOff) }, onEnd = { voice.stop() },
            onVolume = { VoicePrefs.setVolume(app, it); if (quiet != (it == 0)) voice.setQuiet(it == 0) },
            onMute = { if (volume == 0) VoicePrefs.setVolume(app, VoicePrefs.VOLUME_NORMAL); voice.setQuiet(!quiet && volume != 0) },
        )
    }
}

/** The card of voice mode. [volume] is 0 while the voice is silent. [level] is read in each frame, so a loud word composes nothing. */
@Composable
internal fun VoiceCard(
    state: VoiceState, error: String?, micOff: Boolean, volume: Int, level: () -> Float,
    onMic: () -> Unit, onEnd: () -> Unit, onVolume: (Int) -> Unit, onMute: () -> Unit,
) {
    val p = uiPaletteOf()
    val red = MaterialTheme.colorScheme.error
    var slider by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)), horizontalAlignment = Alignment.CenterHorizontally) {
        VoiceWave(state, micOff, level)
        UiSwapText(
            error ?: when {
                state == VoiceState.SPEAKING -> "Talk to interrupt"
                state == VoiceState.THINKING -> "Thinking"
                state == VoiceState.LOADING -> "One moment"
                micOff -> "Microphone off"
                else -> "Listening"
            },
            UiTokens.headline, if (error != null) red else p.label, Modifier.padding(horizontal = UiTokens.margin).semantics { liveRegion = LiveRegionMode.Polite },
        )
        VoiceUpdate()
        UiReveal(slider) { UiVolume(volume, onVolume, Modifier.padding(horizontal = UiTokens.margin).padding(top = Space.md), onMute) }
        Row(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin, vertical = UiTokens.margin), horizontalArrangement = Arrangement.SpaceEvenly) {
            VoiceButton(if (micOff) Icons.Rounded.MicOff else Icons.Rounded.Mic, if (micOff) "Unmute" else "Mute", if (micOff) p.accentText else p.label, lit = micOff, onClick = onMic)
            VoiceButton(Icons.Rounded.Close, "End", red, lit = true, onClick = onEnd)
            VoiceButton(volumeIcon(volume), if (volume == 0) "Silent" else "Volume", if (slider || volume == 0) p.accentText else p.label, lit = slider || volume == 0) { slider = !slider }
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
    if (part != null) Text("Updating the voice ${(part * 100).toInt()} %", Modifier.padding(top = Space.xs), style = UiTokens.caption1, color = p.accentText)
    else if (next != null) Text(
        "Update the voice",
        Modifier.padding(top = Space.sm).clip(Corners.pill).background(p.control).clickable(role = Role.Button) { SpeechModel.updateVoice(app) }.padding(horizontal = Space.md, vertical = Space.xs),
        style = UiTokens.caption1, color = p.accentText,
    )
}

private fun volumeIcon(volume: Int) = when {
    volume == 0 -> Icons.AutoMirrored.Rounded.VolumeOff
    volume < VoicePrefs.VOLUME_NORMAL -> Icons.AutoMirrored.Rounded.VolumeDown
    else -> Icons.AutoMirrored.Rounded.VolumeUp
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
                contentDescription = "Volume of the voice"
                progressBarRangeInfo = ProgressBarRangeInfo(volume.toFloat(), 0f..100f)
                setProgress { set(it.roundToInt().coerceIn(0, 100)); true }
            },
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).size(UiTokens.hit).clip(Corners.pill)
                .then(if (onMute != null) Modifier.clickable(role = Role.Button, onClickLabel = if (volume == 0) "Turn the voice on" else "Turn the voice off", onClick = onMute) else Modifier),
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
        if (now is SpeechModel.State.Failed) now.why else "${SpeechModel.megabytes} MB, once. It understands English and works on the phone: your voice is not sent anywhere.",
        style = UiTokens.footnote, color = if (now is SpeechModel.State.Failed) MaterialTheme.colorScheme.error else p.secondary, textAlign = TextAlign.Center,
    )
    if (now is SpeechModel.State.Loading) { UiBar(now.part, color = p.accent); Text("${(now.part * 100).toInt()} %", style = UiTokens.footnote, color = p.secondary) }
    Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        UiButton("Not Now") { voice.stop() }
        if (now !is SpeechModel.State.Loading) UiButton(if (now is SpeechModel.State.Failed) "Try Again" else "Download", prominent = true) { SpeechModel.download(app) }
    }
}

@Composable
private fun VoiceButton(icon: ImageVector, label: String, ink: Color, lit: Boolean = false, onClick: () -> Unit) {
    val ground by animateColorAsState(if (lit) ink.copy(alpha = 0.16f) else uiPaletteOf().control, UiMotion.fade(), label = "voiceButton")
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(
            Modifier.pressScale().size(UiTokens.voiceButton).clip(Corners.pill).background(ground).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(UiTokens.barIcon), tint = ink) }
        Text(label, Modifier.clearAndSetSemantics { }, style = UiTokens.caption1, color = uiPaletteOf().secondary)
    }
}

/** One ribbon of light of [VoiceWave]: how many waves it has, how fast it runs, where it starts, how high and how bright it is. */
private class Ribbon(val waves: Float, val speed: Float, val start: Float, val height: Float, val alpha: Float, val deep: Boolean)

/** Ours: the back ones are wide and slow, the front one is the highest. */
private val RIBBONS = listOf(
    Ribbon(1.1f, 1.3f, 0.6f, 0.62f, 0.30f, true), Ribbon(1.7f, -1.9f, 2.1f, 0.78f, 0.34f, false),
    Ribbon(2.3f, 2.5f, 4.0f, 0.66f, 0.34f, true), Ribbon(1.5f, 2.1f, 5.2f, 1f, 0.55f, false),
)
private const val WAVE_POINTS = 56

/**
 * Who talks, as light: ribbons that cross and swell with each syllable. The accent is the user, pink is Doosha. While the agent thinks they
 * sink to a line, and a spark runs along it. Only the draw layer reads the clock and the loudness.
 */
@Composable
private fun VoiceWave(state: VoiceState, micOff: Boolean, level: () -> Float) {
    val p = uiPaletteOf()
    val busy = state == VoiceState.THINKING || state == VoiceState.LOADING
    val deaf = micOff && state == VoiceState.LISTENING
    val still = Motion.reduced()
    val fade = UiMotion.fade<Color>(Motion.SCREEN)
    val light = animateColorAsState(if (state == VoiceState.SPEAKING) UiTokens.dooshaLight else if (deaf) p.secondary else p.accent, fade, label = "voiceLight")
    val deep = animateColorAsState(if (state == VoiceState.SPEAKING) UiTokens.dooshaDeep else if (deaf) p.secondary else lerp(p.accent, UiTokens.dooshaDeep, 0.35f), fade, label = "voiceDeep")
    val think = animateFloatAsState(if (busy) 1f else 0f, UiMotion.settle(), label = "voiceThink")
    val loud = remember { mutableFloatStateOf(0f) }
    val run = remember { mutableFloatStateOf(0f) }
    val clock = remember { mutableFloatStateOf(0f) }
    val heard by rememberUpdatedState { if (busy || deaf) 0f else level() }
    LaunchedEffect(still) {
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            val dt = ((now - last) / 1e9f).coerceAtMost(0.05f)
            last = now
            // Up with the syllable, down softly after it.
            val to = heard()
            loud.floatValue += (to - loud.floatValue) * (1f - exp(-dt * if (to > loud.floatValue) 22f else 6f))
            if (!still) { run.floatValue += dt * (0.9f + 2.4f * loud.floatValue); clock.floatValue += dt }
        }
    }
    val path = remember { Path() }
    val blend = if (p.content.luminance() < 0.5f) BlendMode.Plus else BlendMode.SrcOver
    Canvas(Modifier.fillMaxWidth().height(UiTokens.voiceWave)) {
        val mid = size.height / 2
        val rest = think.value.coerceIn(0f, 1f)
        val swell = (0.10f + 0.90f * loud.floatValue) * (1f - rest) * if (deaf) 0.3f else 1f
        fun glow(at: Offset, w: Float, h: Float, c: Color, alpha: Float) = withTransform({ scale(1f, h / w, at) }) {
            drawCircle(Brush.radialGradient(listOf(c.copy(alpha = alpha), Color.Transparent), at, w), w, at)
        }
        fun across(c: Color, alpha: Float) = Brush.horizontalGradient(0f to Color.Transparent, 0.22f to c.copy(alpha = alpha * 0.8f), 0.5f to c.copy(alpha = alpha), 0.78f to c.copy(alpha = alpha * 0.8f), 1f to Color.Transparent)
        glow(Offset(size.width / 2, mid), size.width * 0.5f, mid, deep.value, 0.08f + 0.30f * swell)
        RIBBONS.forEachIndexed { r, b ->
            val c = if (b.deep) deep.value else light.value
            fun y(i: Int): Float {
                val x = i / WAVE_POINTS.toFloat()
                val hill = 4f * x * (1f - x)
                return sin(x * b.waves * TAU + run.floatValue * b.speed + b.start) * hill * hill * b.height * swell * mid * 0.92f
            }
            path.rewind()
            path.moveTo(0f, mid)
            for (i in 1..WAVE_POINTS) path.lineTo(size.width * i / WAVE_POINTS, mid - y(i))
            // The front ribbon has a bright edge.
            if (r == RIBBONS.lastIndex) drawPath(path, across(lerp(c, Color.White, 0.35f), 0.95f - 0.6f * rest), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = blend)
            for (i in WAVE_POINTS downTo 0) path.lineTo(size.width * i / WAVE_POINTS, mid + y(i) * 0.4f)
            path.close()
            drawPath(path, across(c, b.alpha), blendMode = blend)
        }
        if (rest > 0.01f) {
            val at = Offset(size.width * (0.5f + 0.34f * sin(clock.floatValue * 2.6f)), mid)
            glow(at, 64.dp.toPx(), 26.dp.toPx(), light.value, 0.55f * rest)
            glow(at, 22.dp.toPx(), 3.dp.toPx(), lerp(light.value, Color.White, 0.6f), rest)
        }
    }
}

private const val TAU = 6.2831855f
