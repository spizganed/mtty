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
import androidx.compose.ui.graphics.lerp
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
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Voice mode in the place of the message box: the words of the user as they come, one line that shows who talks, that it thinks
 * and that it loads, and a row of 48 dp controls. The chat over it stays readable. On the first use it asks for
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
 * Plain-text live words above the voice card: 1 to 2 rows, then scrolls with a soft fade at the top edge.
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
            if (still) scroll.scrollTo(scroll.maxValue) else scroll.animateScrollTo(scroll.maxValue, UiMotion.follow())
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
    var slider by remember { mutableStateOf(false) }
    var micMenu by remember { mutableStateOf(false) }
    val cardShape = Corners.box
    Column(
        Modifier.fillMaxWidth().glass(cardShape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VoiceWave(state, micOff, volume == 0, hear)
        UiReveal(slider) { UiVolume(volume, onVolume, Modifier.padding(horizontal = Space.md).padding(top = Space.sm), onMute) }
        if (error != null) Text(
            error, Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(top = Space.sm).semantics { liveRegion = LiveRegionMode.Polite },
            style = UiTokens.footnote, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center,
        )
        // What it is set to at the start, what a talk needs at the end.
        Row(Modifier.fillMaxWidth().padding(Space.xs), verticalAlignment = Alignment.CenterVertically) {
            if (onSettings != null) VoiceActionButton(UiIcons.Settings, "Voice settings", p.secondary, Color.Transparent, onSettings)
            Box {
                val context = LocalContext.current
                // What Android really uses: a picked one that is gone gives way to another.
                val used = remember(using) { using?.let { Microphones.nameOf(context, it) } }
                val picked = mics.firstOrNull { it.key == micKey }
                VoiceActionButton(
                    icon = micIcon((using ?: picked?.device)?.let(Microphones::kind) ?: MicKind.PHONE),
                    label = "Choose microphone, ${used ?: Microphones.shortName(picked, micKey)}",
                    tint = p.secondary, pill = Color.Transparent, onClick = { micMenu = true },
                )
                UiDropdownMenu(expanded = micMenu, onDismissRequest = { micMenu = false }) {
                    val check: @Composable () -> Unit = { Icon(Icons.Rounded.Check, "In use", Modifier.size(UiTokens.rowChevron), tint = p.accent) }
                    UiMenuItem(if (micKey == null && used != null) "Automatic · $used" else "Automatic", UiIcons.Mic, trailing = if (micKey == null) check else null) { micMenu = false; onPickMic(null) }
                    mics.forEach { m ->
                        UiMenuItem(m.name, micIcon(Microphones.kind(m.device)), trailing = if (micKey == m.key) check else null) { micMenu = false; onPickMic(m.key) }
                    }
                }
            }
            Box(Modifier.weight(1f))
            VoiceActionButton(
                icon = volumeIcon(volume),
                label = if (slider) "Hide volume" else if (volume == 0) "Volume, muted" else "Volume",
                tint = if (slider || volume == 0) p.accentText else p.secondary,
                pill = if (slider) p.accent.copy(alpha = UiTokens.BUTTON_LINE) else Color.Transparent,
                onClick = { slider = !slider },
            )
            VoiceActionButton(
                icon = if (micOff) UiIcons.MicOff else UiIcons.Mic,
                label = if (micOff) "Unmute microphone" else "Mute microphone",
                tint = if (micOff) p.accentText else p.secondary,
                pill = if (micOff) p.accent.copy(alpha = UiTokens.BUTTON_LINE) else Color.Transparent,
                onClick = onMic,
            )
            Box(
                Modifier.size(UiTokens.voiceButton).pressScale().clickable(role = Role.Button, onClick = onEnd).semantics { contentDescription = "End voice mode" },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(UiTokens.composerButton).uiButtonSurface(ButtonKind.Danger), contentAlignment = Alignment.Center) {
                    Icon(UiIcons.Close, null, Modifier.size(UiTokens.rowIcon), tint = buttonInk(ButtonKind.Danger))
                }
            }
        }
    }
}

private fun micIcon(kind: MicKind) = when (kind) { MicKind.PHONE -> UiIcons.Phone; MicKind.HEADSET -> UiIcons.Headset; else -> UiIcons.Mic }

/** A 48 dp reachable action button with a compact visual icon (and optional active pill). */
@Composable
private fun VoiceActionButton(icon: ImageVector, label: String, tint: Color, pill: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(UiTokens.voiceButton).pressScale().clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(UiTokens.composerButton).pillLine(pill), contentAlignment = Alignment.Center) {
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
 * The slider of the app: a thin line with a round thumb at [fraction] (0 to 1), and a tick at [mark]. A tap or a drag gives [onPick]
 * the fraction under the finger. The caller gives its semantics in [modifier].
 */
@Composable
internal fun UiThinSlider(fraction: Float, onPick: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, mark: Float? = null) {
    val p = uiPaletteOf()
    val pick by rememberUpdatedState(onPick)
    val thumbRadius = 8.dp
    val trackHeight = 3.dp
    val padPx = with(LocalDensity.current) { thumbRadius.toPx() }
    fun at(x: Float, width: Int) = pick(((x - padPx) / (width - 2f * padPx).coerceAtLeast(1f)).coerceIn(0f, 1f))
    Canvas(
        modifier.height(UiTokens.hit)
            .pointerInput(enabled, padPx) { if (enabled) detectTapGestures { at(it.x, size.width) } }
            .pointerInput(enabled, padPx) { if (enabled) detectHorizontalDragGestures { c, _ -> c.consume(); at(c.position.x, size.width) } },
    ) {
        val r = thumbRadius.toPx()
        val stroke = trackHeight.toPx()
        val y = size.height / 2f
        val startX = r
        val endX = (size.width - r).coerceAtLeast(startX)
        val span = endX - startX
        val thumbX = startX + span * fraction.coerceIn(0f, 1f)
        drawLine(p.edge, Offset(startX, y), Offset(endX, y), stroke, StrokeCap.Round)
        if (thumbX > startX) drawLine(p.accent, Offset(startX, y), Offset(thumbX, y), stroke, StrokeCap.Round)
        if (mark != null) {
            val markX = startX + span * mark
            val tickHalf = 5.dp.toPx()
            drawLine(p.secondary.copy(alpha = 0.7f), Offset(markX, y - tickHalf), Offset(markX, y + tickHalf), 1.5.dp.toPx(), StrokeCap.Round)
        }
        drawCircle(p.accent, r, Offset(thumbX, y))
    }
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

    LaunchedEffect(on) { if (!on) editing = false }
    LaunchedEffect(editing) { if (editing) { hadFocus = false; focusRequester.requestFocus() } }

    fun commit() {
        draft.toIntOrNull()?.coerceIn(0, 100)?.let { if (it != now) set(it) }
        editing = false
    }

    fun pick(fraction: Float) {
        val raw = fraction * 100f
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
        // With no mute it is a row of Settings: its icon stands and looks as in the other rows.
        if (onMute == null) Icon(volumeIcon(volume), null, Modifier.size(UiTokens.rowIcon), tint = if (on) p.accent else p.secondary)
        else Box(
            Modifier.size(UiTokens.hit).clip(Corners.pill)
                .clickable(enabled = on, role = Role.Button, onClickLabel = if (volume == 0) "Voice on" else "Voice off", onClick = onMute),
            contentAlignment = Alignment.Center,
        ) {
            Icon(volumeIcon(volume), null, Modifier.size(UiTokens.rowIcon), tint = if (volume == 0) p.accentText else p.label)
        }
        UiThinSlider(
            volume / 100f, ::pick,
            Modifier.weight(1f).semantics {
                contentDescription = "Volume, $volume percent"
                progressBarRangeInfo = ProgressBarRangeInfo(volume.toFloat(), 0f..100f)
                if (on) setProgress { set(it.roundToInt().coerceIn(0, 100)); true } else disabled()
            },
            enabled = on, mark = VoicePrefs.VOLUME_NORMAL / 100f,
        )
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
 * One thin line over the whole width of the card. Each sound pushes hills of its own up out of it: in the color of the text for the user, in the accent
 * for the voice, and the color spreads from the middle to the ends. A hill walks from side to side while the agent thinks, a light runs
 * along the line while it loads. `web/src/voice/hills.ts` draws the same. Draw phase only, stops when hidden.
 */
@Composable
internal fun VoiceWave(state: VoiceState, micOff: Boolean, quiet: Boolean, hear: VoiceHear) {
    val p = uiPaletteOf()
    val still = Motion.off()
    val compact = LocalConfiguration.current.screenHeightDp < COMPACT_HEIGHT_DP
    val waveHeight = if (compact) UiTokens.voiceWaveCompact else UiTokens.voiceWave
    val engine = remember { VoiceVisualEngine() }
    val levels = remember { VoiceLevels() }
    val line = remember { HillLine() }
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
            .semantics { contentDescription = desc; liveRegion = LiveRegionMode.Polite }
            .fastAlways(),
    ) {
        // Reading tick here invalidates only the draw phase; composition never re-runs per frame.
        @Suppress("UNUSED_VARIABLE")
        val frame = tick.longValue
        val ground = lerp(p.content, p.secondary, if (micOff) 0.25f else 0.5f)
        drawIntoCanvas { line.draw(it.nativeCanvas, engine, size.width, size.height, density, ground, p.label, p.accent) }
    }
}

/** The path and the inks of one frame. */
private class HillLine {
    private val path = android.graphics.Path()
    private val inks = IntArray(INKS + 1)
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeJoin = android.graphics.Paint.Join.ROUND
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    fun draw(canvas: android.graphics.Canvas, engine: VoiceVisualEngine, wide: Float, high: Float, dp: Float, ground: Color, user: Color, voice: Color) {
        if (wide <= 0f) return
        val base = lerp(ground, user, engine.live)
        for (i in 0..INKS) inks[i] = lerp(base, voice, engine.accentAt(2f * i / INKS - 1f)).toArgb()
        paint.shader = android.graphics.LinearGradient(0f, 0f, wide, 0f, inks, null, android.graphics.Shader.TileMode.CLAMP)
        paint.strokeWidth = UiTokens.voiceLine.value * dp
        val groundY = high - 6f * dp
        val room = (groundY - 6f * dp).coerceAtLeast(0f)
        path.rewind()
        var px = 0f
        var py = groundY - engine.heightAt(-1f) * room
        path.moveTo(px, py)
        for (i in 1..SEGMENTS) {
            val x = wide * i / SEGMENTS
            val y = groundY - engine.heightAt(2f * i / SEGMENTS - 1f) * room
            path.quadTo(px, py, (px + x) * 0.5f, (py + y) * 0.5f)
            px = x
            py = y
        }
        path.lineTo(px, py)
        canvas.drawPath(path, paint)
    }
}

/** Who holds the conversational floor in voice mode. */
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
 * What the line of voice mode looks like, from the bands of both voices ([com.spizganed.mtty.platform.VoiceBands]) and the state. Each hill belongs to a
 * part of the sound: the lows stand in the middle, the highs at the ends, so each sound has a shape of its own. Allocates nothing for a frame.
 */
internal class VoiceVisualEngine {
    private val userNow = FloatArray(BANDS)
    private val voiceNow = FloatArray(BANDS)
    private val now = FloatArray(BANDS)
    private val raw = FloatArray(PLACE.size)
    private val place = PLACE.copyOf()
    private val wide = WIDE.copyOf()
    private val tall = FloatArray(PLACE.size)
    private var think = 0f
    private var load = 0f
    private var clock = 0f

    /** 0 the ground is dim, 1 someone has it. */
    var live = 0f; private set
    /** 0 the color of the user, 1 the accent: it spreads from the middle to the ends. */
    var tint = 0f; private set
    var floor = VoiceFloor.QUIET; private set

    fun step(dt: Float, state: VoiceState, user: FloatArray, voice: FloatArray, micOff: Boolean) {
        val t = dt.coerceIn(0f, 0.05f)
        for (b in 0 until BANDS) {
            // Soft rise, long soft fall; the highs move a little quicker than the lows.
            val high = b / (BANDS - 1f)
            val up = 1f - exp(-t * (UiMotion.VOICE_ATTACK + 6f * high))
            val down = 1f - exp(-t * (UiMotion.VOICE_DECAY + 2.5f * high))
            val u = if (micOff) 0f else user[b]
            userNow[b] += (u - userNow[b]) * if (u > userNow[b]) up else down
            voiceNow[b] += (voice[b] - voiceNow[b]) * if (voice[b] > voiceNow[b]) up else down
            now[b] = maxOf(userNow[b], voiceNow[b])
        }
        clock = (clock + t) % CLOCK
        settle(
            state, micOff,
            1f - exp(-t * UiMotion.VOICE_BLEND_RATE),
            1f - exp(-t * GLIDE),
            1f - exp(-t * HILL_RISE),
            1f - exp(-t * HILL_FALL),
            MAX_RISE * t,
            MAX_FALL * t,
        )
    }

    /** One still picture for Reduce Motion that shows who talks. */
    fun setReduced(state: VoiceState, micOff: Boolean) {
        for (b in 0 until BANDS) {
            val x = 0.4f + 0.35f * sin(b * 0.9f)
            userNow[b] = if (state == VoiceState.HEARING && !micOff) x else 0f
            voiceNow[b] = if (state == VoiceState.SPEAKING) x else 0f
            now[b] = maxOf(userNow[b], voiceNow[b])
        }
        clock = REDUCED_CLOCK
        settle(state, micOff, 1f, 1f, 1f, 1f, Float.MAX_VALUE, Float.MAX_VALUE)
    }

    private fun settle(state: VoiceState, micOff: Boolean, blend: Float, glide: Float, rise: Float, fall: Float, maxUp: Float, maxDn: Float) {
        var mine = 0f
        var its = 0f
        for (b in 0 until BANDS) { mine = maxOf(mine, userNow[b]); its = maxOf(its, voiceNow[b]) }
        floor = voiceFloorOf(state, mine, its, micOff)
        val accent = floor == VoiceFloor.VOICE || floor == VoiceFloor.THINKING || (floor == VoiceFloor.BOTH && its >= mine)
        tint += ((if (accent) 1f else 0f) - tint) * blend
        live += ((if (floor == VoiceFloor.QUIET || floor == VoiceFloor.LOADING) 0f else 1f) - live) * blend
        think += ((if (floor == VoiceFloor.THINKING) 1f else 0f) - think) * blend
        load += ((if (floor == VoiceFloor.LOADING) 1f else 0f) - load) * blend
        for (i in PLACE.indices) {
            val from = FROM[i]
            val to = TO[i]
            var sum = 0f
            var lean = 0f
            var peak = 0f
            for (b in from until to) {
                val x = now[b]
                val w = x * x
                sum += w
                lean += w * (b - 0.5f * (from + to - 1)) / maxOf(1f, 0.5f * (to - from))
                if (x > peak) peak = x
            }
            if (sum > 1e-5f) lean /= sum else lean = 0f
            place[i] += (PLACE[i] + (if (PLACE[i] < 0f) -LEAN else LEAN) * lean - place[i]) * glide
            raw[i] = (0.62f * peak + 0.38f * sqrt(sum / (to - from))) * GAIN[i]
        }
        for (i in PLACE.indices) {
            val left = if (i > 0) raw[i - 1] else 0f
            val right = if (i + 1 < PLACE.size) raw[i + 1] else 0f
            val target = maxOf(raw[i], COUPLE * maxOf(left, right))
            val diff = target - tall[i]
            val delta = (diff * if (diff > 0f) rise else fall).coerceIn(-maxDn, maxUp)
            tall[i] = (tall[i] + delta).coerceAtLeast(0f)
            wide[i] += (WIDE[i] * (1f + 0.06f * tall[i]) - wide[i]) * glide
        }
    }

    /** The height 0 to 1 at [x], -1 to 1. */
    fun heightAt(x: Float): Float {
        // The root of the squares: two hills that meet make a round valley, no flat top.
        var sum = 0f
        for (i in tall.indices) { val h = tall[i] * bell((x - place[i]) / wide[i]); sum += h * h }
        val edge = ((1f - x * x) * 3f).coerceIn(0f, 1f)
        var y = tanh(sqrt(sum) * 1.15f) * edge * edge * (3f - 2f * edge)
        // A hill that walks from side to side, with two smaller ones behind it: they meet where it turns.
        if (think > 0.01f) for (k in 0..2) y += think * (0.42f - 0.13f * k) * bell((x - 0.62f * sin(2f * clock - 0.45f * k)) / 0.095f)
        if (load > 0.01f) y += load * 0.12f * bell((x - glint()) / 0.16f)
        return y.coerceIn(0f, 1f)
    }

    /** How much of the ink at [x] is the accent. */
    fun accentAt(x: Float): Float = maxOf(live * ((tint * 1.4f - abs(x)) / 0.4f).coerceIn(0f, 1f), load * bell((x - glint()) / 0.3f))

    /** Where the light of loading is: it runs to the right, again and again. */
    private fun glint() = ((clock * 2f / Math.PI.toFloat()) % 1f) * 3f - 1.5f

    private fun bell(x: Float) = exp(-x * x)
}

private const val BANDS = com.spizganed.mtty.platform.VoiceBands.BANDS
private const val ACTIVE_FLOOR = 0.06f
/** Five wide overlapping hills from left to right: lows in the middle, mids on the inner flanks, highs on the ends. Interleaved bands keep both sides balanced without mirroring. */
private val PLACE = floatArrayOf(-0.66f, -0.33f, 0f, 0.33f, 0.66f)
private val WIDE = floatArrayOf(0.135f, 0.150f, 0.165f, 0.150f, 0.135f)
private val FROM = intArrayOf(14, 5, 0, 7, 16)
private val TO = intArrayOf(21, 13, 6, 15, 24)
private val GAIN = floatArrayOf(0.80f, 0.94f, 0.98f, 0.94f, 0.78f)
private const val LEAN = 0.07f
private const val COUPLE = 0.08f
private const val HILL_RISE = 16f
private const val HILL_FALL = 7.5f
private const val GLIDE = 8f
private const val MAX_RISE = 3.2f
private const val MAX_FALL = 2.4f
private const val SEGMENTS = 64
/** Every part of the clock goes round a whole number of times in it. Only thinking and loading use it. */
private const val CLOCK = 20f * Math.PI.toFloat()
private const val INKS = 32
private const val COMPACT_HEIGHT_DP = 520
private const val REDUCED_CLOCK = 0.46f
private const val LIVE_WORDS_MAX_LINES = 2
private const val VOLUME_SNAP = 0.6f
