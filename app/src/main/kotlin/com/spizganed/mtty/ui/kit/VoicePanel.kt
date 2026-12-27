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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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
import com.spizganed.mtty.platform.VoiceBands
import com.spizganed.mtty.platform.VoiceMode
import com.spizganed.mtty.platform.VoicePrefs
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.platform.fastAlways
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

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
            state, error, micOff, if (quiet) 0 else volume ?: VoicePrefs.VOLUME_NORMAL, voice::hear,
            onMic = { voice.setMic(!micOff) }, onEnd = { voice.stop() },
            onVolume = { VoicePrefs.setVolume(app, it); if (quiet != (it == 0)) voice.setQuiet(it == 0) },
            onMute = { if (volume == 0) VoicePrefs.setVolume(app, VoicePrefs.VOLUME_NORMAL); voice.setQuiet(!quiet && volume != 0) },
        )
    }
}

/** The card of voice mode. [volume] is 0 while the voice is silent. [hear] fills the bands of the sound at a time ([VoiceMode.hear]), once in each frame. */
@Composable
internal fun VoiceCard(
    state: VoiceState, error: String?, micOff: Boolean, volume: Int, hear: (Long, FloatArray) -> Unit,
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
                Modifier.padding(start = Space.xs).pressScale().size(UiTokens.composerButton).uiButtonSurface(Corners.pill, accent = true, tint = red).clickable(role = Role.Button, onClick = onEnd).semantics { contentDescription = "End voice mode" },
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
    if (part != null) Text("Updating the voice ${(part * 100).toInt()} %", Modifier.padding(top = Space.xs), style = UiTokens.caption1, color = p.accentText)
    else if (next != null) Text(
        "Update the voice",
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

/** One ribbon of light of [VoiceWave]: the [band] of the voice that moves it, how many waves it has, how fast it runs, and how high and bright it is. */
private class Ribbon(val band: Int, val waves: Float, val speed: Float, val start: Float, val height: Float, val alpha: Float, val deep: Boolean)

/** Ours: a vowel lifts the wide ones, a consonant the fine ones. The last one is in front, with the bright edge. */
private val RIBBONS = listOf(
    Ribbon(1, 1.0f, 1.1f, 0.6f, 0.95f, 0.26f, true), Ribbon(4, 4.6f, -4.4f, 1.3f, 0.55f, 0.34f, false), Ribbon(3, 3.3f, 3.5f, 4.0f, 0.68f, 0.32f, true),
    Ribbon(2, 2.2f, -2.4f, 2.1f, 0.85f, 0.34f, false), Ribbon(0, 1.5f, 1.9f, 5.2f, 1f, 0.46f, false),
)
private const val WAVE_POINTS = 72

/**
 * What the wave remembers between two frames. A syllable starts in the middle and runs to both ends: [past] keeps the bands of the last
 * moments, and a point far from the middle shows an older one. A loud start throws [sparks][spark].
 */
private class WaveState {
    val now = FloatArray(VoiceBands.BANDS)
    val band = FloatArray(VoiceBands.BANDS)
    val past = Array(PAST) { FloatArray(VoiceBands.BANDS) }
    var head = 0
    var run = 0f
    var clock = 0f
    var loud = 0f
    var slow = 0f
    var hit = 0f
    /** x, y (-1 to 1 of the half height), their speeds, and the life left. */
    val spark = Array(SPARKS) { FloatArray(5) }
    private var nextSpark = 0
    private var rest = 0f
    private var wait = 0f

    /** [soft]: the user talks. Their sound has holes between the words, so it goes down slower. */
    fun step(dt: Float, still: Boolean, soft: Boolean) {
        var sum = 0f
        for (b in band.indices) {
            // Up with the syllable, down softly after it.
            band[b] += (now[b] - band[b]) * (1f - exp(-dt * if (now[b] > band[b]) (if (soft) 34f else 48f) else if (soft) 5.5f else 9f))
            sum += band[b]
        }
        loud = (sum / band.size * 1.5f).coerceAtMost(1f)
        slow += (loud - slow) * (1f - exp(-dt * 4f))
        val kick = ((loud - slow) * 3f - 0.25f).coerceIn(0f, 1f)
        hit = maxOf(hit * exp(-dt * 7f), kick)
        rest += dt
        while (rest >= PAST_STEP) { rest -= PAST_STEP; head = (head + 1) % PAST; band.copyInto(past[head]) }
        if (still) return
        run += dt * (0.8f + 3.6f * loud)
        clock += dt
        wait -= dt
        if (kick > 0.3f && wait <= 0f) { wait = 0.09f; repeat(3 + (kick * 4).toInt()) { throwSpark(kick) } }
        for (s in spark) if (s[4] > 0f) { s[0] += s[2] * dt; s[1] += s[3] * dt; s[3] *= 1f - 1.8f * dt; s[4] -= dt * 1.5f }
    }

    private fun throwSpark(kick: Float) {
        val s = spark[nextSpark]; nextSpark = (nextSpark + 1) % SPARKS
        val side = if (Random.nextBoolean()) 1f else -1f
        s[0] = 0.5f + (Random.nextFloat() - 0.5f) * 0.5f
        s[1] = side * 0.15f
        s[2] = (s[0] - 0.5f) * 0.7f
        s[3] = side * (0.6f + 1.1f * Random.nextFloat()) * (0.6f + kick)
        s[4] = 1f
    }

    /** The band [b] at [far] (0 the middle, 1 an end). */
    fun at(b: Int, far: Float): Float {
        // Between two moments it blends, so the line has no corners.
        val back = far * (PAST - 2) + rest / PAST_STEP
        val i = back.toInt().coerceAtMost(PAST - 2)
        val part = (back - i).coerceIn(0f, 1f)
        val soft = part * part * (3f - 2f * part)
        return past[(head - i + PAST) % PAST][b] * (1f - soft) + past[(head - i - 1 + PAST) % PAST][b] * soft
    }

    /** The top edge of ribbon [b] at [x] (0 to 1), from -1 to 1. */
    fun height(b: Ribbon, x: Float): Float {
        val far = abs(2f * x - 1f)
        val hill = 1f - far * far
        val e = 0.07f + 0.93f * at(b.band, far) * (1f + 0.25f * hit)
        // The hiss of the voice trembles on every ribbon.
        val fine = sin(x * b.waves * 4.3f * TAU - run * b.speed * 2.1f) * at(4, far) * 0.22f
        return (sin(x * b.waves * TAU + run * b.speed + b.start) * e + fine) * hill * sqrt(hill) * b.height * 0.9f
    }

    private companion object {
        const val PAST = 32
        const val PAST_STEP = 0.009f
        const val SPARKS = 40
    }
}

/**
 * Who talks, as light. The accent is the user, pink is Doosha. While the agent thinks the ribbons sink to a line, and a spark runs along it.
 * Only the draw layer reads the clock and the sound. From Android 13 on the ribbons are liquid light ([LiquidWave]), else they are flat.
 */
@Composable
private fun VoiceWave(state: VoiceState, micOff: Boolean, hear: (Long, FloatArray) -> Unit) {
    val p = uiPaletteOf()
    val busy = state == VoiceState.THINKING || state == VoiceState.LOADING
    val deaf = micOff && state == VoiceState.LISTENING
    val still = Motion.reduced()
    val fade = UiMotion.fade<Color>(Motion.SCREEN)
    val light = animateColorAsState(if (state == VoiceState.SPEAKING) UiTokens.dooshaLight else if (deaf) p.secondary else p.accent, fade, label = "voiceLight")
    val deep = animateColorAsState(if (state == VoiceState.SPEAKING) UiTokens.dooshaDeep else if (deaf) p.secondary else lerp(p.accent, UiTokens.dooshaDeep, 0.35f), fade, label = "voiceDeep")
    val think = animateFloatAsState(if (busy) 1f else 0f, UiMotion.settle(), label = "voiceThink")
    val wave = remember { WaveState() }
    val frame = remember { mutableLongStateOf(0L) }
    val listen by rememberUpdatedState { if (busy || deaf) wave.now.fill(0f) else hear(android.os.SystemClock.elapsedRealtime(), wave.now) }
    val mine by rememberUpdatedState(state != VoiceState.SPEAKING)
    LaunchedEffect(still) {
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            listen()
            wave.step(((now - last) / 1e9f).coerceIn(0f, 0.05f), still, mine)
            last = now
            frame.longValue = now
        }
    }
    val liquid = remember { if (android.os.Build.VERSION.SDK_INT >= 33) LiquidWave.make() else null }
    val path = remember { Path() }
    val blend = if (p.content.luminance() < 0.5f) BlendMode.Plus else BlendMode.SrcOver
    Canvas(Modifier.fillMaxWidth().height(UiTokens.voiceWave).fastAlways()) {
        frame.longValue
        val mid = size.height / 2
        val rest = think.value.coerceIn(0f, 1f)
        val live = (1f - rest) * if (deaf) 0.3f else 1f
        fun glow(at: Offset, w: Float, h: Float, c: Color, alpha: Float) = withTransform({ scale(1f, h / w, at) }) {
            drawCircle(Brush.radialGradient(listOf(c.copy(alpha = alpha.coerceIn(0f, 1f)), Color.Transparent), at, w), w, at)
        }
        fun across(c: Color, alpha: Float) = Brush.horizontalGradient(0f to Color.Transparent, 0.16f to c.copy(alpha = alpha * 0.8f), 0.5f to c.copy(alpha = alpha), 0.84f to c.copy(alpha = alpha * 0.8f), 1f to Color.Transparent)
        val center = Offset(size.width / 2, mid)
        glow(center, size.width * 0.5f, mid, deep.value, 0.07f + live * (0.24f * wave.loud + 0.22f * wave.hit))
        glow(center, size.width * (0.18f + 0.14f * wave.hit), mid * 0.8f, light.value, live * 0.34f * wave.hit)
        if (android.os.Build.VERSION.SDK_INT >= 33 && liquid != null) {
            liquid.draw(
                drawContext.canvas.nativeCanvas, size.width, size.height, light.value.toArgb(), deep.value.toArgb(), wave.run, wave.loud * live, wave.hit * live, rest,
                (2.2f + 1.6f * wave.hit).dp.toPx(), if (blend == BlendMode.Plus) android.graphics.BlendMode.PLUS else android.graphics.BlendMode.SRC_OVER,
            ) { r, x -> wave.height(RIBBONS[r], x) * live }
        } else RIBBONS.forEachIndexed { r, b ->
            val c = if (b.deep) deep.value else light.value
            fun y(i: Int) = wave.height(b, i / WAVE_POINTS.toFloat()) * live * mid
            path.rewind()
            path.moveTo(0f, mid)
            for (i in 1..WAVE_POINTS) path.lineTo(size.width * i / WAVE_POINTS, mid - y(i))
            if (r == RIBBONS.lastIndex) drawPath(path, across(lerp(c, Color.White, 0.35f + 0.5f * wave.hit), 0.95f - 0.6f * rest), style = Stroke((2.2f + 1.6f * wave.hit).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = blend)
            for (i in WAVE_POINTS downTo 0) path.lineTo(size.width * i / WAVE_POINTS, mid + y(i) * 0.45f)
            path.close()
            drawPath(path, across(c, b.alpha), blendMode = blend)
        }
        for (s in wave.spark) if (s[4] > 0f && live > 0f) {
            val at = Offset(size.width * s[0], mid - s[1] * mid * 0.85f)
            drawCircle(light.value.copy(alpha = 0.22f * s[4] * live), 4.dp.toPx(), at, blendMode = blend)
            drawCircle(lerp(light.value, Color.White, 0.5f).copy(alpha = s[4] * live), 1.3.dp.toPx(), at, blendMode = blend)
        }
        if (rest > 0.01f) {
            val at = Offset(size.width * (0.5f + 0.34f * sin(wave.clock * 2.6f)), mid)
            glow(at, 64.dp.toPx(), 26.dp.toPx(), light.value, 0.55f * rest)
            glow(at, 22.dp.toPx(), 3.dp.toPx(), lerp(light.value, Color.White, 0.6f), rest)
        }
    }
}

private const val TAU = 6.2831855f
