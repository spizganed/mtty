package com.spizganed.mtty.ui.kit

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.spizganed.mtty.App
import com.spizganed.mtty.ui.kit.Motion
import com.spizganed.mtty.platform.Mic
import com.spizganed.mtty.platform.MicKind
import com.spizganed.mtty.platform.Microphones
import com.spizganed.mtty.platform.SpeechModel
import com.spizganed.mtty.platform.VoiceHear
import com.spizganed.mtty.platform.VoiceLevels
import com.spizganed.mtty.platform.VoiceMode
import com.spizganed.mtty.platform.VoicePrefs
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.ui.kit.fastAlways
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Voice mode in the place of the message box: the words of the user as they come, a two-way visualizer showing the voice above
 * and the user below a living horizon, and three 48 dp controls. The chat over it stays readable. On the first use it asks for
 * the speech model.
 */
@Composable
internal fun VoicePanel(voice: VoiceMode) {
    val p = uiPaletteOf()
    val app = LocalContext.current.applicationContext as App
    val nav = LocalSessionNav.current
    val state by voice.state.collectAsState()
    val words by voice.words.collectAsState()
    val error by voice.error.collectAsState()
    val micOff by voice.micOff.collectAsState()
    val quiet by voice.quiet.collectAsState()
    val volume by VoicePrefs.volume(app).collectAsState()
    val micKey by VoicePrefs.micFlow(app).collectAsState()
    var mics by remember { mutableStateOf(Microphones.list(app)) }
    val using by voice.ears.using.collectAsState()
    val hear = remember(voice) { VoiceHear(voice::hear) }

    DisposableEffect(app) {
        val unwatch = Microphones.watch(app) { mics = Microphones.list(app) }
        onDispose { unwatch() }
    }
    // A short tap in the hand: it hears you from now on.
    val view = LocalView.current
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(state) { if (state == VoiceState.LOADING) waited = true else if (waited && state == VoiceState.LISTENING) { waited = false; Haptic.confirm(view) } }

    val cardShape = Corners.box
    val canSpeak = !micOff && state != VoiceState.LOADING && state != VoiceState.MODEL && state != VoiceState.OFF
    Column(verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        if (state != VoiceState.MODEL) VoiceLiveWords(words = words, canSpeak = canSpeak)
        if (state == VoiceState.MODEL) Column(
            Modifier.fillMaxWidth().glass(cardShape).padding(UiTokens.margin),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) { ModelAsk(voice) }
        else VoiceCard(
            state, error, micOff, if (quiet) 0 else volume ?: VoicePrefs.VOLUME_NORMAL, hear,
            micKey = micKey, mics = mics, using = using,
            onPickMic = { key -> VoicePrefs.setMic(app, key); voice.switchMic() },
            // A bubble has no pages of its own: the app opens there.
            onSettings = {
                nav?.settings?.invoke("Voice") ?: app.startActivity(android.content.Intent(app, com.spizganed.mtty.MainActivity::class.java).putExtra(EXTRA_SETTINGS_PAGE, "Voice").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            onMic = { voice.setMic(!micOff) }, onEnd = { voice.stop() },
            onVolume = { VoicePrefs.setVolume(app, it); if (quiet != (it == 0)) voice.setQuiet(it == 0) },
            onMute = { if (volume == 0) VoicePrefs.setVolume(app, VoicePrefs.VOLUME_NORMAL); voice.setQuiet(!quiet && volume != 0) },
        )
    }
}

/**
 * Plain-text live words above the voice card: 1 to 3 rows, then scrolls with a soft fade at the top edge.
 * Uses the same [FluidText] / [GlideCursor] motion as the message box; lifts off when sent.
 */
@Composable
private fun VoiceLiveWords(words: String, canSpeak: Boolean) {
    val p = uiPaletteOf()
    val fluid = rememberFluidText()
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val lineHeight = with(density) { UiTokens.body.lineHeight.toDp() }
    val fadeHeight = lineHeight * 0.75f
    val fadePx = with(density) { fadeHeight.toPx() }.coerceAtLeast(1f)
    val selection = TextRange(words.length)
    val still = Motion.reduced()

    LaunchedEffect(fluid, canSpeak, fluid?.focused) {
        if (fluid != null && fluid.focused != canSpeak) fluid.focused = canSpeak
    }
    LaunchedEffect(words, scroll.maxValue) {
        if (scroll.maxValue > 0) {
            if (still) scroll.scrollTo(scroll.maxValue) else scroll.animateScrollTo(scroll.maxValue)
        }
    }

    Box(Modifier.fillMaxWidth().padding(horizontal = Space.xs)) {
        Box(
            Modifier.fillMaxWidth()
                .animateContentSize(UiMotion.drawerClose(), Alignment.BottomStart)
                .heightIn(min = lineHeight, max = lineHeight * LIVE_WORDS_MAX_LINES)
                .verticalScroll(scroll),
        ) {
            Text(
                words,
                Modifier.fillMaxWidth()
                    // No live region: TalkBack would say the words of the user into the open microphone.
                    .fluidText(fluid, selection, p.accent),
                style = UiTokens.body,
                color = p.label,
                onTextLayout = { fluid?.laidOut(it) },
            )
        }
        val topFade = (scroll.value / fadePx).coerceIn(0f, 1f)
        if (topFade > 0f) Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(fadeHeight)
                .alpha(topFade)
                .background(Brush.verticalGradient(listOf(p.content, p.content.copy(alpha = 0f)))),
        )
    }
}

/** The card of voice mode. [volume] is 0 while the voice is silent. [hear] reads both voices once per frame. */
@Composable
internal fun VoiceCard(
    state: VoiceState, error: String?, micOff: Boolean, volume: Int, hear: VoiceHear,
    micKey: String? = null, mics: List<Mic> = emptyList(), using: android.media.AudioDeviceInfo? = null,
    onPickMic: (String?) -> Unit = {}, onSettings: (() -> Unit)? = null,
    onMic: () -> Unit, onEnd: () -> Unit, onVolume: (Int) -> Unit, onMute: () -> Unit,
) {
    val p = uiPaletteOf()
    val red = MaterialTheme.colorScheme.error
    var slider by remember { mutableStateOf(false) }
    var micMenu by remember { mutableStateOf(false) }
    val cardShape = Corners.box
    Column(
        Modifier.fillMaxWidth().glass(cardShape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(start = Space.xs, end = Space.xs, top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                val currentMic = mics.firstOrNull { it.key == micKey }
                val context = LocalContext.current
                // What Android really uses: a picked one that is gone gives way to another.
                val used = remember(using) { using?.let { Microphones.nameOf(context, it) } }
                val micLabel = if (used == null) Microphones.shortName(currentMic, micKey) else if (micKey == null) "Auto · $used" else used
                Row(
                    Modifier.heightIn(min = UiTokens.voiceButton).pressScale().clip(Corners.pill)
                        .clickable(role = Role.Button, onClickLabel = "Choose microphone") { micMenu = true }
                        .padding(horizontal = Space.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                ) {
                    Icon(micIcon((using ?: currentMic?.device)?.let(Microphones::kind)), null, Modifier.size(UiTokens.rowChevron), tint = p.secondary)
                    Text(micLabel, style = UiTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(UiTokens.rowChevron), tint = p.secondary)
                }
                UiDropdownMenu(expanded = micMenu, onDismissRequest = { micMenu = false }) {
                    val check: @Composable () -> Unit = { Icon(Icons.Rounded.Check, "In use", Modifier.size(UiTokens.rowChevron), tint = p.accent) }
                    UiMenuItem("Automatic", UiIcons.Mic, trailing = if (micKey == null) check else null) { micMenu = false; onPickMic(null) }
                    mics.forEach { m ->
                        UiMenuItem(m.name, micIcon(Microphones.kind(m.device)), trailing = if (micKey == m.key) check else null) { micMenu = false; onPickMic(m.key) }
                    }
                }
            }
            if (onSettings != null) {
                VoiceActionButton(
                    icon = UiIcons.Settings,
                    label = "Voice settings",
                    tint = p.secondary,
                    pill = Color.Transparent,
                    onClick = onSettings,
                )
            }
        }
        VoiceWave(state, micOff, volume == 0, hear)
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

/** Null: nobody knows which one yet. */
private fun micIcon(kind: MicKind?) = when (kind) { MicKind.PHONE -> UiIcons.Phone; MicKind.HEADSET -> UiIcons.Headset; else -> UiIcons.Mic }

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

private fun volumeIcon(volume: Int) = when {
    volume == 0 -> UiIcons.VolumeOff
    volume < VoicePrefs.VOLUME_NORMAL -> UiIcons.VolumeLow
    else -> UiIcons.Volume
}

/**
 * The volume of the voice, 0 to 100: a thin line with a round thumb, a mark at 50 (normal loudness), a light haptic snap near
 * each 5 without hard steps, and a tappable number field. Voice mode and Settings, Voice use it.
 */
@Composable
internal fun UiVolume(volume: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier, onMute: (() -> Unit)? = null) {
    val p = uiPaletteOf()
    val view = LocalView.current
    val on = LocalUiEnabled.current
    val now by rememberUpdatedState(volume)
    val set by rememberUpdatedState(onChange)
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var hadFocus by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val thumbRadius = 8.dp
    val trackHeight = 3.dp

    LaunchedEffect(on) { if (!on) editing = false }
    LaunchedEffect(editing) { if (editing) { hadFocus = false; focusRequester.requestFocus() } }

    fun commit() {
        draft.toIntOrNull()?.coerceIn(0, 100)?.let { if (it != now) set(it) }
        editing = false
    }

    fun pick(x: Float, width: Int, padPx: Float) {
        val span = (width - 2f * padPx).coerceAtLeast(1f)
        val raw = ((x - padPx) / span * 100f).coerceIn(0f, 100f)
        val nearest5 = ((raw / 5f).roundToInt() * 5).coerceIn(0, 100)
        // Light magnetic detent near each multiple of 5 without skipping any whole number 0..100.
        val to = if (abs(raw - nearest5) <= VOLUME_SNAP) nearest5 else raw.roundToInt().coerceIn(0, 100)
        if (to == now) return
        when {
            to == VoicePrefs.VOLUME_NORMAL || to == 0 || to == 100 -> Haptic.threshold(view)
            to % 5 == 0 -> view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        set(to)
    }

    Row(
        modifier.fillMaxWidth().heightIn(min = UiTokens.hit),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Box(
            Modifier.size(UiTokens.hit).clip(Corners.pill)
                .then(if (onMute != null) Modifier.clickable(enabled = on, role = Role.Button, onClickLabel = if (volume == 0) "Voice on" else "Voice off", onClick = onMute) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(volumeIcon(volume), null, Modifier.size(UiTokens.rowIcon), tint = if (volume == 0) p.accentText else p.label)
        }
        val padPx = with(LocalDensity.current) { thumbRadius.toPx() }
        Canvas(
            Modifier.weight(1f).height(UiTokens.hit)
                .pointerInput(on, padPx) { if (on) detectTapGestures { pick(it.x, size.width, padPx) } }
                .pointerInput(on, padPx) { if (on) detectHorizontalDragGestures { c, _ -> c.consume(); pick(c.position.x, size.width, padPx) } }
                .semantics {
                    contentDescription = "Volume, $volume percent"
                    progressBarRangeInfo = ProgressBarRangeInfo(volume.toFloat(), 0f..100f)
                    if (on) setProgress { set(it.roundToInt().coerceIn(0, 100)); true } else disabled()
                },
        ) {
            val r = thumbRadius.toPx()
            val stroke = trackHeight.toPx()
            val y = size.height / 2f
            val startX = r
            val endX = (size.width - r).coerceAtLeast(startX)
            val span = endX - startX
            val thumbX = startX + span * (now / 100f)
            val normalX = startX + span * (VoicePrefs.VOLUME_NORMAL / 100f)
            drawLine(p.edge, Offset(startX, y), Offset(endX, y), stroke, StrokeCap.Round)
            if (thumbX > startX) drawLine(p.accent, Offset(startX, y), Offset(thumbX, y), stroke, StrokeCap.Round)
            val tickHalf = 5.dp.toPx()
            drawLine(p.secondary.copy(alpha = 0.7f), Offset(normalX, y - tickHalf), Offset(normalX, y + tickHalf), 1.5.dp.toPx(), StrokeCap.Round)
            drawCircle(p.accent, r, Offset(thumbX, y))
        }
        if (editing) {
            val fieldShape = Corners.small
            BasicTextField(
                value = draft,
                onValueChange = { s -> draft = s.filter { it.isDigit() }.take(3) },
                modifier = Modifier.widthIn(min = UiTokens.voiceButton, max = 56.dp)
                    .clip(fieldShape).background(p.control).border(UiTokens.windowBorder, p.accent, fieldShape)
                    .padding(horizontal = Space.sm, vertical = Space.xs)
                    .focusRequester(focusRequester)
                    .onFocusChanged { if (it.isFocused) hadFocus = true else if (hadFocus) commit() }
                    .semantics { contentDescription = "Volume value" },
                singleLine = true,
                textStyle = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold, color = p.label, textAlign = TextAlign.Center),
                cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commit() }),
            )
        } else {
            Box(
                Modifier.widthIn(min = UiTokens.hit).height(UiTokens.hit).clip(Corners.small)
                    .clickable(enabled = on, role = Role.Button, onClickLabel = "Edit volume") { draft = "$volume"; editing = true },
                contentAlignment = Alignment.Center,
            ) {
                Text("$volume", style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            }
        }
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
        if (now is SpeechModel.State.Failed) now.why else "${SpeechModel.missing(app)} MB · English",
        style = UiTokens.footnote, color = if (now is SpeechModel.State.Failed) MaterialTheme.colorScheme.error else p.secondary, textAlign = TextAlign.Center,
    )
    if (now is SpeechModel.State.Loading) { UiBar(now.part, color = p.accent); Text("${(now.part * 100).toInt()}%", style = UiTokens.footnote, color = p.secondary) }
    Row(horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
        UiButton("Not Now") { voice.stop() }
        if (now !is SpeechModel.State.Loading) UiButton(if (now is SpeechModel.State.Failed) "Try Again" else "Download", prominent = true) { SpeechModel.download(app) }
    }
}

/**
 * Two-way waves of boxes over the whole width of the card: the voice rises above the horizon in the accent, the user hangs below it in the
 * opposite color. The horizon shifts toward the quiet side, so whoever talks gets the room, and centres during talk-over. A crest travels
 * while the agent thinks. Each side has one flat color. `web/src/voice/pixels.ts` draws the same. Draw-phase only, zero per-frame
 * allocations, stops when hidden.
 */
@Composable
internal fun VoiceWave(state: VoiceState, micOff: Boolean, quiet: Boolean, hear: VoiceHear) {
    val p = uiPaletteOf()
    val still = Motion.off()
    val compact = LocalConfiguration.current.screenHeightDp < COMPACT_HEIGHT_DP
    val waveHeight = if (compact) UiTokens.voiceWaveCompact else UiTokens.voiceWave
    val engine = remember { VoiceVisualEngine() }
    val levels = remember { VoiceLevels() }
    val boxes = remember { BoxField() }
    val userInk = remember(p.accent, p.label) { oppositeOf(p.accent, p.label).toArgb() }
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
                    engine.step(dt, latestState, levels.user, levels.voice, latestMicOff)
                    tick.longValue = now
                }
            }
        }
    }

    val desc = voiceWaveDescription(state, micOff, quiet)
    Canvas(
        Modifier.fillMaxWidth().height(waveHeight)
            .graphicsLayer {}
            .semantics { contentDescription = desc }
            .fastAlways(),
    ) {
        // Reading tick here invalidates only the draw phase; composition never re-runs per frame.
        @Suppress("UNUSED_VARIABLE")
        val frame = tick.longValue
        val dot = UiTokens.voicePixel.toPx()
        val step = dot + UiTokens.voicePixelGap.toPx()
        val half = voiceBarHalf(size.width, step)
        val rows = (size.height / step).toInt().coerceAtLeast(5)
        val left = size.width / 2f - half * step
        val top = (size.height - (rows - 1) * step) / 2f
        val line = (engine.horizon * (rows - 1)).roundToInt()
        boxes.begin((2 * half + 1) * rows)
        for (i in -half..half) {
            val x = left + (i + half) * step
            val up = (engine.voiceBar(i, half) * line).roundToInt()
            val down = (engine.userBar(i, half) * (rows - 1 - line)).roundToInt()
            for (k in 1..up) boxes.add(1, x, top + (line - k) * step)
            for (k in 1..down) boxes.add(2, x, top + (line + k) * step)
            boxes.add(0, x, top + line * step)
        }
        val inks = boxes.inks
        inks[0] = p.secondary.copy(alpha = 0.35f - 0.2f * engine.muteBlend).toArgb()
        inks[1] = p.accent.toArgb()
        inks[2] = userInk
        drawIntoCanvas { boxes.draw(it.nativeCanvas, dot) }
    }
}

/** The color of the user in voice mode: across the color wheel from the accent. An accent with no color gives [plain]. */
internal fun oppositeOf(accent: Color, plain: Color): Color {
    val max = maxOf(accent.red, accent.green, accent.blue)
    val min = minOf(accent.red, accent.green, accent.blue)
    // The same lightness and saturation, half a turn on: each part changes sides between the darkest and the brightest.
    return if (max - min < 0.12f) plain else Color(max + min - accent.red, max + min - accent.green, max + min - accent.blue)
}

/** The boxes of one frame, by ink: 0 the horizon, 1 the voice, 2 the user. */
private class BoxField {
    val inks = IntArray(3)
    private var points = Array(3) { FloatArray(0) }
    private val counts = IntArray(3)
    private val paint = android.graphics.Paint().apply { strokeCap = android.graphics.Paint.Cap.SQUARE }
    fun begin(most: Int) {
        if (points[0].size < most * 2) points = Array(3) { FloatArray(most * 2) }
        counts.fill(0)
    }
    fun add(ink: Int, x: Float, y: Float) { val n = counts[ink]; points[ink][n] = x; points[ink][n + 1] = y; counts[ink] = n + 2 }
    fun draw(canvas: android.graphics.Canvas, dot: Float) {
        paint.strokeWidth = dot
        for (k in inks.indices) if (counts[k] > 0) { paint.color = inks[k]; canvas.drawPoints(points[k], 0, counts[k], paint) }
    }
}

/** Who holds the conversational floor in the two-way visualizer. */
internal enum class VoiceFloor { QUIET, USER, VOICE, BOTH, THINKING, LOADING }

/** Pure floor classification from the current state and smoothed levels. */
internal fun voiceFloorOf(state: VoiceState, user: Float, voice: Float, micOff: Boolean): VoiceFloor {
    val userLive = !micOff && user >= ACTIVE_FLOOR
    val voiceLive = voice >= ACTIVE_FLOOR
    return when {
        userLive && voiceLive -> VoiceFloor.BOTH
        state == VoiceState.LOADING -> VoiceFloor.LOADING
        userLive || (state == VoiceState.HEARING && !micOff) -> VoiceFloor.USER
        voiceLive || state == VoiceState.SPEAKING -> VoiceFloor.VOICE
        state == VoiceState.THINKING -> VoiceFloor.THINKING
        else -> VoiceFloor.QUIET
    }
}

/** Target vertical horizon fraction (0 = top, 1 = bottom) for the active floor. */
internal fun targetHorizonOf(floor: VoiceFloor, user: Float, voice: Float): Float = when (floor) {
    VoiceFloor.VOICE -> HORIZON_VOICE
    VoiceFloor.USER -> HORIZON_USER
    VoiceFloor.BOTH -> (0.50f + (voice - user) * 0.14f).coerceIn(0.38f, 0.62f)
    VoiceFloor.QUIET, VoiceFloor.THINKING, VoiceFloor.LOADING -> 0.50f
}

/** The columns on each side of the middle one, across [widthPx] at the pitch [stepPx]. */
internal fun voiceBarHalf(widthPx: Float, stepPx: Float): Int =
    if (stepPx <= 0f) 1 else ((widthPx / stepPx - 1f) / 2f).toInt().coerceAtLeast(1)

/** Accessibility description of the visualizer for TalkBack. */
internal fun voiceWaveDescription(state: VoiceState, micOff: Boolean, quiet: Boolean): String = when (state) {
    VoiceState.LOADING -> "Getting ready"
    VoiceState.THINKING -> "Thinking"
    VoiceState.SPEAKING -> if (micOff) "Speaking, microphone muted" else "Speaking, talk to interrupt"
    VoiceState.HEARING -> "Listening to you"
    else -> when {
        micOff -> "Microphone muted"
        quiet -> "Listening, voice muted"
        else -> "Listening"
    }
}

/**
 * Pure, zero-allocation state machine and bar shaper for the two-way visualizer.
 * Holds 0.25 s loudness trails for both voices, and thinking/loading/reduced-motion shapes.
 */
internal class VoiceVisualEngine {
    private val userTrail = FloatArray(TRAIL)
    private val voiceTrail = FloatArray(TRAIL)
    private var shift = 0f

    var userLevel = 0f; private set
    var voiceLevel = 0f; private set
    var horizon = 0.50f; private set
    var thinkBlend = 0f; private set
    var loadBlend = 0f; private set
    var muteBlend = 0f; private set
    var clock = 0f; private set
    var floor = VoiceFloor.QUIET; private set

    fun step(dt: Float, state: VoiceState, rawUser: Float, rawVoice: Float, micOff: Boolean) {
        val stepDt = dt.coerceIn(0f, 0.05f)
        val uTarget = if (micOff) 0f else rawUser.coerceIn(0f, 1f)
        val dTarget = rawVoice.coerceIn(0f, 1f)
        userLevel += (uTarget - userLevel) * (1f - exp(-stepDt * if (uTarget > userLevel) UiMotion.VOICE_USER_ATTACK else UiMotion.VOICE_DECAY))
        voiceLevel += (dTarget - voiceLevel) * (1f - exp(-stepDt * if (dTarget > voiceLevel) UiMotion.VOICE_ATTACK else UiMotion.VOICE_DECAY))

        shift += stepDt
        while (shift >= TRAIL_STEP) {
            shift -= TRAIL_STEP
            userTrail.copyInto(userTrail, 1, 0, TRAIL - 1)
            userTrail[0] = userLevel
            voiceTrail.copyInto(voiceTrail, 1, 0, TRAIL - 1)
            voiceTrail[0] = voiceLevel
        }

        floor = voiceFloorOf(state, userLevel, voiceLevel, micOff)

        val targetH = targetHorizonOf(floor, userLevel, voiceLevel)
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
        voiceLevel = d
        userTrail.fill(u)
        voiceTrail.fill(d)
        floor = voiceFloorOf(state, u, d, micOff)
        horizon = targetHorizonOf(floor, u, d)
        thinkBlend = if (floor == VoiceFloor.THINKING) 1f else 0f
        loadBlend = if (floor == VoiceFloor.LOADING) 1f else 0f
        muteBlend = if (micOff) 1f else 0f
        clock = REDUCED_CLOCK
    }

    /** Normalized height (0..1) of the voice at column [i] in -[half]..[half]. */
    fun voiceBar(i: Int, half: Int): Float {
        val far = abs(i) / half.coerceAtLeast(1).toFloat()
        val spoken = column(i, far, voiceLevel, voiceTrail)
        // Both breathe in the middle: nothing in here runs sideways.
        val thinks = thinkBlend * (0.46f + 0.2f * sin(clock * 2.6f)) * hump(far / 0.55f)
        val loads = loadBlend * (0.2f + 0.1f * sin(clock * 3.0f)) * hump(far)
        return maxOf(spoken, thinks, loads).coerceIn(0f, 1f)
    }

    /** Normalized height (0..1) of the user at column [i] in -[half]..[half]. */
    fun userBar(i: Int, half: Int): Float =
        (column(i, abs(i) / half.coerceAtLeast(1).toFloat(), userLevel, userTrail) * (1f - muteBlend)).coerceIn(0f, 1f)

    /** A column grows and shrinks in its place. Only the sound moves it: each one follows it a little later, up to 0.25 s, and with a share of its own. */
    private fun column(i: Int, far: Float, level: Float, trail: FloatArray): Float {
        val own = 0.5f + 0.3f * sin(abs(i) * 0.47f + 1.1f) + 0.2f * sin(abs(i) * 0.21f + 2f)
        val energy = 0.4f * level + 0.6f * sampleTrail(trail, 0.55f * far + 0.45f * own)
        // tanh: a loud voice comes near the edge and keeps its peaks.
        return tanh(energy * (1f - 0.6f * far * far) * (0.35f + 0.65f * own) * 2.3f)
    }

    private fun hump(x: Float): Float { val u = (1f - x).coerceIn(0f, 1f); return u * u * (3f - 2f * u) }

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
private const val HORIZON_VOICE = 0.82f
private const val HORIZON_USER = 0.18f
private const val COMPACT_HEIGHT_DP = 520
private const val REDUCED_LEVEL = 0.62f
private const val REDUCED_CLOCK = 0.46f
private const val LIVE_WORDS_MAX_LINES = 3
private const val VOLUME_SNAP = 0.6f
