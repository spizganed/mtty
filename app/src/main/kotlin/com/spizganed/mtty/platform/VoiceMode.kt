package com.spizganed.mtty.platform

import com.spizganed.mtty.App
import android.content.Context
import android.media.*
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.spizganed.doosha.Engine
import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.ui.kit.VOICE_NOTE
import com.spizganed.mtty.ui.kit.VOICE_OFF
import com.spizganed.mtty.ui.kit.VOICE_ON
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/** What voice mode does now. [MODEL]: the speech model is not on the phone yet. */
enum class VoiceState { OFF, MODEL, LOADING, LISTENING, HEARING, THINKING, SPEAKING }

/**
 * In-process 48 kHz Doosha streaming TTS player with sentence queue and ~15 ms barge-in.
 * Its loudness is its own ([VoicePrefs.volume]), on top of the media volume of the phone. The echo canceler of the mic and the guard in [Ears] keep Doosha out of the words.
 */
class DooshaStreamPlayer(private val context: Context) {
    companion object {
        private const val SR = 48000
        private const val FRAME = 3840
        private const val BUFFER = 8 * FRAME
        /** Ours: a boosted sample over this part of full scale is bent, not cut, so a loud voice does not crackle. */
        private const val KNEE = 0.8f

        /** Makes the first [n] samples [gain] times louder. */
        internal fun boost(pcm: ShortArray, n: Int, gain: Float) {
            for (i in 0 until n) {
                val x = pcm[i] / 32768f * gain
                val a = kotlin.math.abs(x)
                val y = if (a <= KNEE) a else KNEE + (1f - KNEE) * kotlin.math.tanh((a - KNEE) / (1f - KNEE))
                pcm[i] = (y * 32767f * kotlin.math.sign(x)).toInt().toShort()
            }
        }
        private val CODE_BLOCK = Regex("```[\\s\\S]*?```")
        private val OPEN_CODE = Regex("```[\\s\\S]*$")
        private val MD_LINK = Regex("\\[([^\\]]+)]\\([^)]+\\)")
        private val URL = Regex("https?://\\S+|file://\\S+")
        private val MD_NOISE = Regex("[`*_~#>]")
        private val SENT_END = Regex("[.!?\\n](?:\\s+|$)")
    }

    val ready = MutableStateFlow(false)
    val speaking = MutableStateFlow(false)
    /** What is heard of the voice now, for the wave of voice mode. */
    val meter = VoiceMeter()
    val loadError = MutableStateFlow<String?>(null)

    private val queue = LinkedBlockingQueue<Pair<Int, String>>()
    private val gen = AtomicInteger(0)
    @Volatile private var engine: Engine? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var closed = false
    private var spokenRawLen = 0
    private var sentAny = false

    private val worker = Thread({
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        try {
            android.util.Log.i("doosha-voice", "Loading Doosha 48 kHz engine...")
            engine = Engine(context.assets, SpeechModel.voiceFile(context))
            ready.value = true
            android.util.Log.i("doosha-voice", "Doosha 48 kHz engine loaded OK")
        } catch (e: Throwable) {
            android.util.Log.e("doosha-voice", "Failed to load Doosha", e)
            loadError.value = "${e.javaClass.simpleName}: ${e.message ?: "Failed to load Doosha"}"
            return@Thread
        }
        val pcm = ShortArray(FRAME)
        val gap = ShortArray(3 * FRAME) // 240 ms inter-sentence pause
        while (!closed) {
            val item = try { queue.take() } catch (_: InterruptedException) { break }
            if (item.first != gen.get()) continue
            speakChunk(item.first, item.second, pcm, gap)
            if (queue.isEmpty() && item.first == gen.get()) {
                speaking.value = false
            }
        }
        engine?.close()
        engine = null
    }, "doosha-voice").apply { isDaemon = true; start() }

    /** The next text is a new reply. What waits to be spoken stays. */
    fun nextReply() { spokenRawLen = 0; sentAny = false }

    /** Strip code blocks, URLs, and markdown noise for spoken delivery. */
    private fun cleanForSpeech(raw: String, allowIncompleteCode: Boolean): String {
        var s = CODE_BLOCK.replace(raw, " ")
        if (allowIncompleteCode) s = OPEN_CODE.replace(s, " ")
        s = MD_LINK.replace(s, "$1")
        s = URL.replace(s, " ")
        s = MD_NOISE.replace(s, "")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /** Feed cumulative assistant text as Claude streams; queues complete sentences immediately. */
    fun feedDelta(rawText: String) {
        if (!ready.value) return
        // Don't speak inside an unclosed fenced code block
        val cleaned = cleanForSpeech(rawText, allowIncompleteCode = true)
        if (cleaned.length <= spokenRawLen) return
        val tail = cleaned.substring(spokenRawLen)
        val m = SENT_END.find(tail)
        if (m != null) {
            val cut = m.range.last + 1
            val piece = tail.substring(0, cut).trim()
            spokenRawLen += cut
            if (piece.any { it.isLetterOrDigit() }) enqueue(piece)
        } else if (!sentAny && tail.length >= 65) {
            // Front-load first clause on comma/colon so first sound fires fast even on long first sentences
            val comma = tail.indexOf(", ", startIndex = 30)
            if (comma > 0) {
                val piece = tail.substring(0, comma + 1).trim()
                spokenRawLen += comma + 2
                if (piece.any { it.isLetterOrDigit() }) enqueue(piece)
            }
        }
    }

    /** Flush any remaining tail when the assistant finishes its turn. */
    fun flush(rawText: String) {
        if (!ready.value) return
        val cleaned = cleanForSpeech(rawText, allowIncompleteCode = false)
        if (cleaned.length > spokenRawLen) {
            val piece = cleaned.substring(spokenRawLen).trim()
            spokenRawLen = cleaned.length
            if (piece.any { it.isLetterOrDigit() }) enqueue(piece)
        }
    }

    private fun enqueue(text: String) {
        sentAny = true
        speaking.value = true
        queue.offer(gen.get() to text)
    }

    /** Stop playback in ~15 ms and drop queued sentences (barge-in). */
    fun bargeIn() {
        gen.incrementAndGet()
        queue.clear()
        speaking.value = false
        meter.clear()
        activeTrack?.let { tr ->
            runCatching {
                tr.setVolume(0f)
                SystemClock.sleep(15)
                tr.pause()
                tr.flush()
            }
        }
    }

    private fun speakChunk(myGen: Int, text: String, pcm: ShortArray, gap: ShortArray) {
        val eng = engine ?: return
        val parts = runCatching { eng.sentences(text) }.getOrNull().orEmpty()
        if (parts.isEmpty()) return

        val attr = AudioAttributes.Builder()
            // With a Bluetooth microphone the headset is in a call: media has no way to it then.
            .setUsage(if (Microphones.picked(context)?.call == true) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val fmt = AudioFormat.Builder()
            .setSampleRate(SR)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attr)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(2 * BUFFER)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(2 * FRAME - 256)
        activeTrack = track
        val volume = VoicePrefs.volume(context)
        val loudness = VoiceLoudness(SR)
        var gain = -1f

        var samples = 0L
        try {
            Engine.reset(eng.handle)
            for (i in parts.indices) {
                if (myGen != gen.get() || closed) break
                if (i > 0) {
                    track.write(gap, 0, gap.size)
                    samples += gap.size
                }
                val s = parts[i]
                val ids = eng.encode(s)
                if (ids.isEmpty()) continue
                val tail = if (s.split(' ').size <= 4) 3 else 2
                if (!Engine.start(eng.handle, ids, tail, SystemClock.elapsedRealtimeNanos())) break
                while (myGen == gen.get() && !closed) {
                    val n = Engine.next(eng.handle, pcm)
                    if (n <= 0) break
                    // When each slice is heard: what is written before it still has to play.
                    val ahead = samples - (track.playbackHeadPosition.toLong() and 0xffffffffL)
                    val now = SystemClock.elapsedRealtime()
                    loudness.feed(pcm, n) { k, b -> if (myGen == gen.get()) meter.put(now + (ahead + k) * 1000 / SR, b) }
                    val want = (volume.value ?: VoicePrefs.VOLUME_NORMAL) / VoicePrefs.VOLUME_NORMAL.toFloat()
                    if (want != gain) { gain = want; track.setVolume(min(1f, gain)) }
                    if (gain > 1f) boost(pcm, n, gain)
                    if (track.write(pcm, 0, n) < 0) break
                    samples += n
                    if (samples >= 2 * FRAME - 256 && track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                }
            }
            if (myGen == gen.get() && !closed && samples > 0) {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                track.stop()
                val end = SystemClock.elapsedRealtime() + 1200
                while (myGen == gen.get() && !closed &&
                    (track.playbackHeadPosition.toLong() and 0xffffffffL) < samples &&
                    SystemClock.elapsedRealtime() < end
                ) {
                    SystemClock.sleep(15)
                }
            }
        } finally {
            activeTrack = null
            runCatching {
                if (myGen != gen.get()) { track.setVolume(0f); SystemClock.sleep(15) }
                track.pause(); track.flush(); track.release()
            }
        }
    }

    fun close() {
        closed = true
        bargeIn()
        worker.interrupt()
    }
}

/**
 * Voice mode of one chat: the user talks ([Ears], on the phone), the words go to the agent as a message, and the reply is spoken
 * while it streams (Doosha). The microphone stays open the whole time: talking over the voice stops it. [state] follows from what the
 * ears, the agent and the voice do. Works for every agent: it only sends messages and reads the chat.
 */
class VoiceMode(private val context: Context, private val mttyd: Mttyd) {
    val state = MutableStateFlow(VoiceState.OFF)
    /** The words of the user so far in this turn. */
    val words = MutableStateFlow("")
    val error = MutableStateFlow<String?>(null)
    val micOff = MutableStateFlow(false)
    /** The replies are not spoken. */
    val quiet = MutableStateFlow(false)
    val ears = Ears(context)
    /** Called when a spoken turn is sent so the chat can scroll to the new message. */
    var onSent: (() -> Unit)? = null
    private var player: DooshaStreamPlayer? = null
    /** A new voice model came while voice mode ran: [stop] drops the player, which the running turn still holds. */
    private var stale = false
    /** Reads both voices once for this frame into [out]. Each meter is a queue, so call once per frame. */
    fun hear(now: Long, out: VoiceLevels) {
        val u = ears.meter.read(now)
        val d = player?.meter?.read(now) ?: 0f
        out.user = if (micOff.value) 0f else u
        out.doosha = if (quiet.value) 0f else d
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private var releaseJob: Job? = null
    private var switchJob: Job? = null
    private var listener: Ears.Listener? = null
    private var session: String? = null
    private var hearing = false
    /** A turn of the user is out and the agent did not start to work on it yet. */
    private var sent = false
    /** The user talked over the reply that comes now: the rest of it stays silent. */
    private var cut = false
    /** The lines of this turn so far. They go out as one message after [VoicePrefs.quietMs] with no voice. */
    private var held = ""
    private var sendJob: Job? = null
    /** Nothing was spoken since the last message of the user. */
    private var silent = false
    private var log: VoiceLog? = null
    private fun note(kind: String, text: String? = null) { log?.event(kind, android.os.SystemClock.elapsedRealtime(), text) }

    fun start(session: String) {
        if (state.value != VoiceState.OFF) return
        DooshaSpeaker.reload() // voice mode has an engine of its own
        _active.value = true
        this.session = session
        error.value = null
        if (!SpeechModel.look(context)) {
            state.value = VoiceState.MODEL
            work = scope.launch { SpeechModel.state.first { it is SpeechModel.State.Ready }; begin(session) }
        } else begin(session)
    }

    private fun begin(session: String) {
        releaseJob?.cancel(); releaseJob = null
        state.value = VoiceState.LOADING
        val voice = player ?: DooshaStreamPlayer(context).also { player = it }
        idleRelease = { releasePlayerIfIdle() }
        // The download calls it from its own thread.
        voiceReload = { scope.launch { if (state.value == VoiceState.OFF) releasePlayerIfIdle() else stale = true } }
        hearing = false; sent = false; silent = false; words.value = ""; held = ""
        ears.muted = micOff.value
        val app = context.applicationContext as App
        log = if (VoicePrefs.log(context)) VoiceLog { app.userland.voiceLog() } else null
        ears.log = log
        val l = object : Ears.Listener {
            override fun onStart() { note("start"); sendJob?.cancel(); hearing = true; cut = true; words.value = held; error.value = null; voice.bargeIn(); show() }
            override fun onWords(words: String) { this@VoiceMode.words.value = "$held $words".trim() }
            override fun onTurn(words: String) {
                note("line", words)
                if (words.any { it.isLetterOrDigit() }) held = "$held $words".trim()
                this@VoiceMode.words.value = held
                endTurn(if (held.isEmpty()) 0 else VoicePrefs.quietMs(context, held))
            }
            override fun onError(why: String) { error.value = why; endTurn(0) }
        }
        listener = l
        ears.start(l)
        work?.cancel()
        work = scope.launch {
            launch { voice.speaking.collect { ears.guard = VoicePrefs.interrupt(context); ears.guarded = it; note(if (it) "voice" else "still"); show() } }
            launch { ears.open.collect { show() } }
            launch { voice.loadError.collect { if (it != null) error.value = "Voice failed to load. Replies stay silent." } }
            launch { mttyd.working.collect { if (it != null) sent = false; show() } }
            follow(voice)
        }
        show()
    }

    /** Speaks each reply of the agent that comes from now on, also those between its steps. */
    private suspend fun follow(voice: DooshaStreamPlayer) {
        fun replies(items: List<ChatItem>) = items.filterIsInstance<ChatItem.Reply>()
        val old = replies(mttyd.chat.value).filter { it.id != LIVE }.mapTo(HashSet()) { it.id }
        var streaming = false
        mttyd.chat.collect { items ->
            if (mttyd.wanted.value != session) return@collect
            val all = replies(items)
            for (r in all) {
                if (r.id == LIVE || !old.add(r.id)) continue
                // The whole reply. What was spoken of it while it came stays spoken.
                if (!streaming) { cut = hearing; voice.nextReply() }
                if (!quiet.value && !cut) voice.flush(r.text)
                streaming = false; silent = false
            }
            all.lastOrNull { it.id == LIVE }?.let { live ->
                if (!streaming) { streaming = true; cut = hearing; voice.nextReply() }
                if (!quiet.value && !cut) voice.feedDelta(live.text)
                silent = false
            }
            // The agent went to its tools without a word.
            if (silent && !hearing && !quiet.value && VoicePrefs.filler(context) && items.takeLastWhile { it !is ChatItem.User }.any { it is ChatItem.Tool }) {
                silent = false
                voice.nextReply(); voice.flush(FILLERS.random())
            }
            show()
        }
    }

    /**
     * Sends the held lines when the microphone heard no voice for [quiet] ms; a new line before that goes on with the same turn. A loud room
     * holds them [NOISE_MAX_MS] longer at the most.
     */
    private fun endTurn(quiet: Long) {
        sendJob?.cancel()
        sendJob = scope.launch {
            val now = android.os.SystemClock::elapsedRealtime
            val latest = now() + quiet + NOISE_MAX_MS
            while (quiet > 0) {
                val wait = minOf(ears.voiceAt + quiet, latest) - now()
                if (wait <= 0L) break
                delay(wait)
            }
            hearing = false
            val text = held; held = ""
            if (text.isNotEmpty()) { say(text); logTurn(quiet) }
            show()
        }
    }

    private fun logTurn(quiet: Long) {
        val l = log ?: return
        val sent = android.os.SystemClock.elapsedRealtime()
        l.event("sent", sent)
        val facts = mapOf("at" to System.currentTimeMillis(), "app" to com.spizganed.mtty.BuildConfig.VERSION_NAME, "headphones" to VoicePrefs.headphones(context), "mic" to ears.mic, "filter" to VoicePrefs.filter(context), "patience" to VoicePrefs.patience(context).name, "quiet" to quiet)
        // Not in [scope]: the last turn before the end of voice mode counts too.
        (context.applicationContext as App).scope.launch(Dispatchers.IO) { delay(VoiceLog.AFTER_MS); l.write(sent, facts) }
    }

    private fun say(text: String) {
        // The words belong to the chat that voice mode started in, never to another one.
        if (mttyd.wanted.value != session) { stop(); return }
        sent = true; silent = true
        words.value = ""
        mttyd.sendMessage(text, emptyList(), text, spoken = true)
        onSent?.invoke()
    }

    private fun show() {
        if (state.value == VoiceState.OFF || state.value == VoiceState.MODEL) return
        state.value = when {
            !ears.open.value -> VoiceState.LOADING
            hearing -> VoiceState.HEARING
            player?.speaking?.value == true -> VoiceState.SPEAKING
            sent || mttyd.working.value != null -> VoiceState.THINKING
            else -> VoiceState.LISTENING
        }
        if (state.value == VoiceState.THINKING || state.value == VoiceState.SPEAKING) words.value = ""
    }

    fun setMic(off: Boolean) { micOff.value = off; ears.muted = off }
    fun setQuiet(on: Boolean) { quiet.value = on; if (on) player?.bargeIn() }

    /** Reopens the microphone with the newly picked device without leaving voice mode. */
    fun switchMic() {
        val l = listener ?: return
        if (state.value == VoiceState.OFF || state.value == VoiceState.MODEL) return
        switchJob?.cancel()
        ears.stop()
        show()
        switchJob = scope.launch {
            delay(MIC_SWITCH_MS)
            if (state.value == VoiceState.OFF || state.value == VoiceState.MODEL) return@launch
            ears.muted = micOff.value
            ears.guard = VoicePrefs.interrupt(context)
            ears.start(l)
            show()
        }
    }

    private fun releasePlayerIfIdle() {
        if (state.value != VoiceState.OFF) return
        releaseJob?.cancel(); releaseJob = null
        player?.close(); player = null
    }

    fun stop() {
        work?.cancel(); work = null
        switchJob?.cancel(); switchJob = null
        sendJob?.cancel(); held = ""; listener = null
        ears.stop()
        player?.bargeIn()
        words.value = ""; error.value = null
        state.value = VoiceState.OFF
        _active.value = false
        if (stale) { stale = false; releasePlayerIfIdle(); return }
        releaseJob?.cancel()
        releaseJob = scope.launch { delay(KEEP_MS); releasePlayerIfIdle() }
    }

    fun destroy() {
        stop()
        releaseJob?.cancel(); releaseJob = null
        scope.cancel()
        player?.close(); player = null
        idleRelease = null
        voiceReload = null
    }

    companion object {
        private const val LIVE = "live"
        private const val NOISE_MAX_MS = 2_500L
        private const val KEEP_MS = 600_000L
        private const val MIC_SWITCH_MS = 120L
        private val FILLERS = listOf("Let me check.", "One moment.", "Let me look.")
        private val _active = MutableStateFlow(false)
        /** True while any voice mode session is active. */
        val active: StateFlow<Boolean> = _active
        @Volatile private var idleRelease: (() -> Unit)? = null
        @Volatile private var voiceReload: (() -> Unit)? = null

        /** Releases the native Doosha TTS engine immediately if voice mode is off. */
        fun releaseIfIdle() { releaseVoice(); DooshaSpeaker.releaseIfIdle() }
        /** Only the engine of voice mode: the speaker button loads one of its own. */
        internal fun releaseVoice() { idleRelease?.invoke() }

        /** Reloads the Doosha engine after a voice model update. */
        fun reloadVoice() { voiceReload?.invoke(); DooshaSpeaker.reload() }
    }
}

/**
 * What the agent of each chat knows of voice mode: the whole note goes with the first spoken message, then a short tag marks each change.
 * In memory only: after a restart of the app the note goes again. The main thread only.
 */
internal object VoiceNotes {
    /** [on]: the last message was spoken. [context]: the most of its context that the chat used since the note, in percent. */
    private class Told(var on: Boolean = true, var context: Float = 0f)
    private val chats = HashMap<String, Told>()

    internal const val HOW = VOICE_NOTE + "on. The user speaks and hears your replies read aloud: reply in 1 to 3 short, natural sentences, a short one first. " +
        "Before you use tools, say in one short sentence what you do. Code, diffs, paths and links stay in the chat: say in words what they are. " +
        "Later messages start with the tag voice mode-on (spoken) or voice mode-off (typed: reply as usual). Speech to text can get words wrong.]\n"

    /** The key of a chat. A new session has no chat id yet: its name stands in until the id comes. */
    fun key(session: String, chat: String?): String {
        if (chat == null) return session
        chats.remove(session)?.let { if (chat !in chats) chats[chat] = it }
        return chat
    }

    /** What goes before the next message of the chat [key]. */
    fun before(key: String, spoken: Boolean): String {
        val told = chats[key]
        return when {
            spoken && told == null -> { chats[key] = Told(); HOW }
            spoken -> { told!!.on = true; VOICE_ON }
            told?.on == true -> { told.on = false; VOICE_OFF }
            else -> ""
        }
    }

    /** The message [text] did not reach the agent: what it said goes again. */
    fun lost(key: String, text: String) {
        if (text.startsWith(VOICE_NOTE)) chats.remove(key) else if (text.startsWith(VOICE_OFF)) chats[key]?.on = true
    }

    /** The chat uses [percent] of its context now. Much less than before: it was compacted, and the note is gone. */
    fun context(key: String, percent: Float) {
        val told = chats[key] ?: return
        if (percent < told.context * COMPACTED) chats.remove(key) else told.context = maxOf(told.context, percent)
    }

    fun forget(key: String) { chats.remove(key) }

    private const val COMPACTED = 0.75f
}

/** Standalone on-demand Doosha reader for per-message speaker buttons in chat. */
object DooshaSpeaker {
    val speakingId = MutableStateFlow<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: DooshaStreamPlayer? = null
    private var watchJob: Job? = null
    private var idleJob: Job? = null

    fun toggle(context: Context, id: String, text: String) {
        if (speakingId.value == id) { stop(); return }
        if (!SpeechModel.look(context)) {
            android.widget.Toast.makeText(context, "Download the voice in Settings, Voice", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        idleJob?.cancel(); idleJob = null
        val p = player ?: DooshaStreamPlayer(context.applicationContext).also { VoiceMode.releaseVoice(); player = it }
        p.bargeIn()
        speakingId.value = id
        watchJob?.cancel()
        watchJob = scope.launch {
            combine(p.ready, p.loadError) { ok, error -> ok || error != null }.first { it }
            if (!p.ready.value) {
                reload() // the next tap loads it again
                android.widget.Toast.makeText(context, "Voice failed to load.", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            p.nextReply()
            p.flush(text)
            // Wait until playback starts then finishes.
            withTimeoutOrNull(3_000L) { p.speaking.first { it } }
            p.speaking.first { !it }
            if (speakingId.value == id) speakingId.value = null
            scheduleIdleRelease()
        }
    }

    fun stop() {
        watchJob?.cancel(); watchJob = null
        player?.bargeIn()
        speakingId.value = null
        scheduleIdleRelease()
    }

    private fun scheduleIdleRelease() {
        idleJob?.cancel()
        idleJob = scope.launch { delay(600_000L); releaseIfIdle() }
    }

    fun releaseIfIdle() {
        if (speakingId.value != null) return
        idleJob?.cancel(); idleJob = null
        player?.close(); player = null
    }

    fun reload() {
        stop()
        idleJob?.cancel(); idleJob = null
        player?.close(); player = null
    }
}
