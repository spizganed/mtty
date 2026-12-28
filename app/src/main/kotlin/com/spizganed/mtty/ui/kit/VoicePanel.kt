package com.spizganed.mtty.ui.kit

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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.spizganed.mtty.App
import com.spizganed.mtty.Motion
import com.spizganed.mtty.platform.SpeechModel
import com.spizganed.mtty.platform.VoiceHear
import com.spizganed.mtty.platform.VoiceLevels
import com.spizganed.mtty.platform.VoiceMode
import com.spizganed.mtty.platform.VoicePrefs
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.platform.fastAlways
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Voice mode in the place of the message box: the words of the user as they come, a two-way visualizer showing Doosha above
 * and the user below a living horizon, and three 48 dp controls. The chat over it stays readable. On the first use it asks for
 * the speech model.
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
    val hear = remember(voice) { VoiceHear(voice::hear) }

    LaunchedEffect(Unit) { SpeechModel.checkVoiceUpdate(app) }
    // A short tap in the hand: it hears you from now on.
    val view = LocalView.current
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(state) { if (state == VoiceState.LOADING) waited = true else if (waited && state == VoiceState.LISTENING) { waited = false; Haptic.confirm(view) } }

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
            state, error, micOff, if (quiet) 0 else volume ?: VoicePrefs.VOLUME_NORMAL, hear,
            onMic = { voice.setMic(!micOff) }, onEnd = { voice.stop() },
            onVolume = { VoicePrefs.setVolume(app, it); if (quiet != (it == 0)) voice.setQuiet(it == 0) },
            onMute = { if (volume == 0) VoicePrefs.setVolume(app, VoicePrefs.VOLUME_NORMAL); voice.setQuiet(!quiet && volume != 0) },
        )
    }
}

/** The card of voice mode. [volume] is 0 while the voice is silent. [hear] reads both voices once per frame. */
@Composable
internal fun VoiceCard(
    state: VoiceState, error: String?, micOff: Boolean, volume: Int, hear: VoiceHear,
    onMic: () -> Unit, onEnd: () -> Unit, onVolume: (Int) -> Unit, onMute: () -> Unit,
) {
    val p = uiPaletteOf()
    val red = MaterialTheme.colorScheme.error
    var slider by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(UiTokens.composerRadius)), horizontalAlignment = Alignment.CenterHorizontally) {
        VoiceWave(state, micOff, volume == 0, hear)
        VoiceUpdate()
        UiReveal(slider) { UiVolume(volume, onVolume, Modifier.padding(horizontal = Space.md).padding(top = Space.sm), onMute) }
        // One row, as the foot of the message box: what happens at the start, 48 dp buttons in the corner.
        Row(Modifier.fillMaxWidth().padding(start = UiTokens.margin, end = Space.xs, top = Space.xs, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            UiSwapText(
                error ?: when {
                    state == VoiceState.SPEAKING -> "Talk to interrupt"
                    state == VoiceState.THINKING -> "Thinking"
                    state == VoiceState.LOADING -> "Getting ready"
                    micOff -> "Microphone off"
                    else -> "Listening"
                },
                UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), if (error != null) red else p.secondary, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 2,
            )
            VoiceActionButton(
                icon = if (micOff) UiIcons.MicOff else UiIcons.Mic,
                label = if (micOff) "Unmute microphone" else "Mute microphone",
                tint = if (micOff) p.accentText else p.secondary,
                pill = if (micOff) p.accent.copy(alpha = 0.16f) else Color.Transparent,
                onClick = onMic,
            )
            VoiceActionButton(
                icon = volumeIcon(volume),
                label = if (slider) "Hide volume" else if (volume == 0) "Volume, muted" else "Volume",
                tint = if (slider || volume == 0) p.accentText else p.secondary,
                pill = if (slider) p.accent.copy(alpha = 0.14f) else Color.Transparent,
                onClick = { slider = !slider },
            )
            Box(
                Modifier.size(UiTokens.voiceButton).pressScale().clickable(role = Role.Button, onClick = onEnd).semantics { contentDescription = "End voice mode" },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(UiTokens.composerButton).uiButtonSurface(ButtonKind.Danger), contentAlignment = Alignment.Center) {
                    Icon(UiIcons.Close, null, Modifier.size(UiTokens.rowIcon), tint = buttonColors(ButtonKind.Danger).second)
                }
            }
        }
    }
}

/** A 48 dp reachable action button with a compact visual icon (and optional active pill). */
@Composable
private fun VoiceActionButton(icon: ImageVector, label: String, tint: Color, pill: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(UiTokens.voiceButton).pressScale().clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(UiTokens.composerButton).clip(Corners.pill).background(pill), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(UiTokens.rowIcon), tint = tint)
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
    val on = LocalUiEnabled.current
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
            .pointerInput(on) { if (on) detectTapGestures { pick(it.x, size.width) } }
            .pointerInput(on) { if (on) detectHorizontalDragGestures { c, _ -> c.consume(); pick(c.position.x, size.width) } }
            .drawBehind {
                drawRect(p.accent.copy(alpha = 0.38f), size = Size(size.width * now / 100f, size.height))
                val x = size.width * VoicePrefs.VOLUME_NORMAL / 100f
                val h = 5.dp.toPx()
                drawLine(p.label.copy(alpha = 0.4f), Offset(x, size.height - h * 1.8f), Offset(x, size.height - h * 0.8f), 2.dp.toPx(), StrokeCap.Round)
            }
            .semantics {
                contentDescription = "Volume"
                progressBarRangeInfo = ProgressBarRangeInfo(volume.toFloat(), 0f..100f)
                if (on) setProgress { set(it.roundToInt().coerceIn(0, 100)); true } else disabled()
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
        if (now is SpeechModel.State.Failed) now.why else "${SpeechModel.missing(app)} MB, once. English. Your voice stays on this phone.",
        style = UiTokens.footnote, color = if (now is SpeechModel.State.Failed) MaterialTheme.colorScheme.error else p.secondary, textAlign = TextAlign.Center,
    )
    if (now is SpeechModel.State.Loading) { UiBar(now.part, color = p.accent); Text("${(now.part * 100).toInt()}%", style = UiTokens.footnote, color = p.secondary) }
    Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        UiButton("Not Now") { voice.stop() }
        if (now !is SpeechModel.State.Loading) UiButton(if (now is SpeechModel.State.Failed) "Try Again" else "Download", prominent = true) { SpeechModel.download(app) }
    }
}

/**
 * Two-way bar visualizer over the whole width of the card: Doosha rises above the horizon in the text colour, the user rises
 * below it in the accent. The horizon shifts toward the quiet side so whoever has the floor gets room, centres during talk-over,
 * and flows into a travelling crest while thinking or loading. Draw-phase only, zero per-frame allocations, stops when hidden.
 */
@Composable
private fun VoiceWave(state: VoiceState, micOff: Boolean, quiet: Boolean, hear: VoiceHear) {
    val p = uiPaletteOf()
    val still = Motion.off()
    val compact = LocalConfiguration.current.screenHeightDp < COMPACT_HEIGHT_DP
    val waveHeight = if (compact) UiTokens.voiceWaveCompact else UiTokens.voiceWave
    val engine = remember { VoiceVisualEngine() }
    val levels = remember { VoiceLevels() }
    val tick = remember { mutableLongStateOf(0L) }
    val latestState by rememberUpdatedState(state)
    val latestMicOff by rememberUpdatedState(micOff)
    val latestHear by rememberUpdatedState(hear)

    if (still) {
        engine.setReduced(state, micOff)
    } else {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var last = withFrameNanos { it }
                while (true) withFrameNanos { now ->
                    val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                    last = now
                    latestHear.hear(android.os.SystemClock.elapsedRealtime(), levels)
                    engine.step(dt, latestState, levels.user, levels.doosha, latestMicOff)
                    tick.longValue = now
                }
            }
        }
    }

    val desc = voiceWaveDescription(state, micOff, quiet)
    Canvas(
        Modifier.fillMaxWidth().height(waveHeight)
            .padding(horizontal = UiTokens.margin, vertical = if (compact) Space.xs else Space.sm)
            .semantics { contentDescription = desc }
            .fastAlways(),
    ) {
        // Reading tick here invalidates only the draw phase; composition never re-runs per frame.
        @Suppress("UNUSED_VARIABLE")
        val frame = tick.longValue
        val w = UiTokens.voiceBarWidth.toPx()
        val step = w + UiTokens.voiceBarGap.toPx()
        val halfGap = UiTokens.voiceHorizonGap.toPx() / 2f
        val half = voiceBarHalf(size.width, step)
        val minH = w * 0.75f
        val horizonY = (size.height * engine.horizon).coerceIn(minH + halfGap, size.height - minH - halfGap)
        val topRoom = (horizonY - halfGap - minH).coerceAtLeast(0f)
        val bottomRoom = (size.height - horizonY - halfGap - minH).coerceAtLeast(0f)
        val centerX = size.width / 2f
        val radius = CornerRadius(w / 2f)

        val dooshaInk = if (engine.loadBlend > 0.5f || (quiet && engine.dooshaLevel < ACTIVE_FLOOR)) p.secondary else p.label
        val userInk = lerp(p.accent, p.secondary, engine.muteBlend)
        val mute = engine.muteBlend

        for (i in -half..half) {
            val x = centerX + i * step - w / 2f

            // Upper bar: Doosha (and thinking / loading waves).
            val dh = engine.dooshaBar(i, half)
            val dBarH = minH + topRoom * dh
            val dAlpha = if (quiet && dh < 0.01f) 0.16f else 0.24f + 0.76f * (dh * 2.4f).coerceAtMost(1f)
            drawRoundRect(dooshaInk.copy(alpha = dAlpha), Offset(x, horizonY - halfGap - dBarH), Size(w, dBarH), radius)

            // Lower bar: the user (dashed dim baseline when muted).
            val uh = engine.userBar(i, half)
            val uBarH = minH + bottomRoom * uh
            val liveAlpha = 0.30f + 0.70f * (uh * 2.4f).coerceAtMost(1f)
            var uAlpha = if (mute > 0.01f) liveAlpha + (0.18f - liveAlpha) * mute else liveAlpha
            if (mute > 0.01f && (i and 1) != 0) uAlpha *= (1f - mute * 0.78f)
            drawRoundRect(userInk.copy(alpha = uAlpha), Offset(x, horizonY + halfGap), Size(w, uBarH), radius)
        }
    }
}

/** Who holds the conversational floor in the two-way visualizer. */
internal enum class VoiceFloor { QUIET, USER, DOOSHA, BOTH, THINKING, LOADING }

/** Pure floor classification from the current state and smoothed levels. */
internal fun voiceFloorOf(state: VoiceState, user: Float, doosha: Float, micOff: Boolean): VoiceFloor {
    val userLive = !micOff && user >= ACTIVE_FLOOR
    val dooshaLive = doosha >= ACTIVE_FLOOR
    return when {
        userLive && dooshaLive -> VoiceFloor.BOTH
        state == VoiceState.LOADING -> VoiceFloor.LOADING
        userLive || (state == VoiceState.HEARING && !micOff) -> VoiceFloor.USER
        dooshaLive || state == VoiceState.SPEAKING -> VoiceFloor.DOOSHA
        state == VoiceState.THINKING -> VoiceFloor.THINKING
        else -> VoiceFloor.QUIET
    }
}

/** Target vertical horizon fraction (0 = top, 1 = bottom) for the active floor. */
internal fun targetHorizonOf(floor: VoiceFloor, user: Float, doosha: Float): Float = when (floor) {
    VoiceFloor.DOOSHA -> HORIZON_DOOSHA
    VoiceFloor.USER -> HORIZON_USER
    VoiceFloor.BOTH -> (0.50f + (doosha - user) * 0.14f).coerceIn(0.38f, 0.62f)
    VoiceFloor.QUIET, VoiceFloor.THINKING, VoiceFloor.LOADING -> 0.50f
}

/** Odd bar grid half-count across [widthPx] at column pitch [stepPx]. */
internal fun voiceBarHalf(widthPx: Float, stepPx: Float): Int =
    if (stepPx <= 0f) 1 else ((widthPx / stepPx - 1f) / 2f).toInt().coerceAtLeast(1)

/** Accessibility description of the visualizer for TalkBack. */
internal fun voiceWaveDescription(state: VoiceState, micOff: Boolean, quiet: Boolean): String = when (state) {
    VoiceState.LOADING -> "Getting ready"
    VoiceState.THINKING -> "Thinking"
    VoiceState.SPEAKING -> if (micOff) "Doosha speaking, microphone muted" else "Doosha speaking, talk to interrupt"
    VoiceState.HEARING -> "Listening to you"
    else -> when {
        micOff -> "Microphone muted"
        quiet -> "Listening, voice muted"
        else -> "Listening"
    }
}

/**
 * Pure, zero-allocation state machine and bar shaper for the two-way visualizer.
 * Holds 0.25 s loudness trails for both voices, smooth horizon hand-over, and thinking/loading/reduced-motion shapes.
 */
internal class VoiceVisualEngine {
    private val userTrail = FloatArray(TRAIL)
    private val dooshaTrail = FloatArray(TRAIL)
    private var shift = 0f

    var userLevel = 0f; private set
    var dooshaLevel = 0f; private set
    var horizon = 0.50f; private set
    var thinkBlend = 0f; private set
    var loadBlend = 0f; private set
    var muteBlend = 0f; private set
    var clock = 0f; private set
    var floor = VoiceFloor.QUIET; private set

    fun step(dt: Float, state: VoiceState, rawUser: Float, rawDoosha: Float, micOff: Boolean) {
        val stepDt = dt.coerceIn(0f, 0.05f)
        val uTarget = if (micOff) 0f else rawUser.coerceIn(0f, 1f)
        val dTarget = rawDoosha.coerceIn(0f, 1f)
        userLevel += (uTarget - userLevel) * (1f - exp(-stepDt * if (uTarget > userLevel) UiMotion.VOICE_USER_ATTACK else UiMotion.VOICE_DECAY))
        dooshaLevel += (dTarget - dooshaLevel) * (1f - exp(-stepDt * if (dTarget > dooshaLevel) UiMotion.VOICE_ATTACK else UiMotion.VOICE_DECAY))

        shift += stepDt
        while (shift >= TRAIL_STEP) {
            shift -= TRAIL_STEP
            userTrail.copyInto(userTrail, 1, 0, TRAIL - 1)
            userTrail[0] = userLevel
            dooshaTrail.copyInto(dooshaTrail, 1, 0, TRAIL - 1)
            dooshaTrail[0] = dooshaLevel
        }

        floor = voiceFloorOf(state, userLevel, dooshaLevel, micOff)
        val targetH = targetHorizonOf(floor, userLevel, dooshaLevel)
        horizon += (targetH - horizon) * (1f - exp(-stepDt * UiMotion.VOICE_HORIZON_RATE))

        val blendRate = 1f - exp(-stepDt * UiMotion.VOICE_BLEND_RATE)
        thinkBlend += ((if (floor == VoiceFloor.THINKING) 1f else 0f) - thinkBlend) * blendRate
        loadBlend += ((if (floor == VoiceFloor.LOADING) 1f else 0f) - loadBlend) * blendRate
        muteBlend += ((if (micOff) 1f else 0f) - muteBlend) * blendRate
        clock = (clock + stepDt) % 60f
    }

    /** Static, readable snapshot for Reduce Motion: stands still while clearly showing who talks. */
    fun setReduced(state: VoiceState, micOff: Boolean) {
        val u = if (state == VoiceState.HEARING && !micOff) REDUCED_LEVEL else 0f
        val d = if (state == VoiceState.SPEAKING) REDUCED_LEVEL else 0f
        userLevel = u
        dooshaLevel = d
        userTrail.fill(u)
        dooshaTrail.fill(d)
        floor = voiceFloorOf(state, u, d, micOff)
        horizon = targetHorizonOf(floor, u, d)
        thinkBlend = if (floor == VoiceFloor.THINKING) 1f else 0f
        loadBlend = if (floor == VoiceFloor.LOADING) 1f else 0f
        muteBlend = if (micOff) 1f else 0f
        clock = REDUCED_CLOCK
    }

    /** Normalized height (0..1) of Doosha's upper bar at column [i] in -[half]..[half]. */
    fun dooshaBar(i: Int, half: Int): Float {
        val safeHalf = half.coerceAtLeast(1)
        val far = abs(i) / safeHalf.toFloat()
        val older = sampleTrail(dooshaTrail, far)
        val energy = (0.52f * dooshaLevel + 0.48f * older).coerceIn(0f, 1f)
        val ripple = 0.68f + 0.32f * sin(clock * 14f - far * 7f + i * 0.35f)
        val envelope = (1f - 0.68f * far * far) * (0.84f + 0.16f * sin(i * 2.3f))
        // tanh: a loud voice comes near the edge and keeps its peaks.
        val voiceH = tanh(energy * envelope * ripple * 1.95f)

        val thinkH = if (thinkBlend > 0.005f) {
            val pos = (i + safeHalf) / (2f * safeHalf)
            val center = 0.14f + 0.72f * (0.5f - 0.5f * cos(clock * 3.4f))
            val d = abs(pos - center)
            val u = (1f - (d / 0.22f).coerceAtMost(1f))
            val crest = u * u * (3f - 2f * u)
            thinkBlend * (0.06f + 0.56f * crest)
        } else 0f

        val loadH = if (loadBlend > 0.005f) {
            val breath = 0.5f + 0.5f * sin(clock * 3.0f - far * 2.4f)
            loadBlend * (0.04f + 0.28f * (1f - 0.70f * far * far) * breath)
        } else 0f

        return maxOf(voiceH, thinkH, loadH).coerceIn(0f, 1f)
    }

    /** Normalized height (0..1) of the user's lower bar at column [i] in -[half]..[half]. */
    fun userBar(i: Int, half: Int): Float {
        val safeHalf = half.coerceAtLeast(1)
        val far = abs(i) / safeHalf.toFloat()
        val older = sampleTrail(userTrail, far)
        val energy = (0.58f * userLevel + 0.42f * older).coerceIn(0f, 1f)
        val ripple = 0.70f + 0.30f * sin(clock * 16f - far * 6.2f - i * 0.42f)
        val envelope = (1f - 0.62f * far * far) * (0.85f + 0.15f * sin(i * 2.7f + 0.9f))
        val voiceH = tanh(energy * envelope * ripple * 2.05f) * (1f - muteBlend)
        val thinkEcho = if (thinkBlend > 0.005f && muteBlend < 0.99f) {
            thinkBlend * (1f - muteBlend) * 0.08f * (1f - far * far)
        } else 0f
        return maxOf(voiceH, thinkEcho).coerceIn(0f, 1f)
    }

    private fun sampleTrail(trail: FloatArray, far: Float): Float {
        val at = (far * (TRAIL - 1)).coerceIn(0f, (TRAIL - 1).toFloat())
        val idx = at.toInt()
        val next = minOf(idx + 1, TRAIL - 1)
        return trail[idx] + (trail[next] - trail[idx]) * (at - idx)
    }
}

/** Ours: the loudness of the last 0.25 s, from the middle to the ends. */
private const val TRAIL = 20
private const val TRAIL_STEP = 0.0125f
private const val ACTIVE_FLOOR = 0.06f
private const val HORIZON_DOOSHA = 0.70f
private const val HORIZON_USER = 0.30f
private const val COMPACT_HEIGHT_DP = 520
private const val REDUCED_LEVEL = 0.62f
private const val REDUCED_CLOCK = 0.46f
