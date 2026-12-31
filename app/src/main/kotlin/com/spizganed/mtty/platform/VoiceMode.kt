package com.spizganed.mtty.platform

import com.spizganed.mtty.App
import com.spizganed.mtty.agentName
import android.content.Context
import android.media.*
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.ui.kit.VOICE_NOTE
import com.spizganed.mtty.ui.kit.VOICE_OFF
import com.spizganed.mtty.ui.kit.VOICE_ON
import com.spizganed.mtty.ui.kit.spokenPrompt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/** What voice mode does now. [MODEL]: the speech model is not on the phone yet. */
enum class VoiceState { OFF, MODEL, LOADING, LISTENING, HEARING, THINKING, SPEAKING }

/**
 * Speaks with [Phonon] while the reply comes: a queue of sentences, and a stop within 15 ms.
 * Its loudness is its own ([VoicePrefs.volume]), on top of the media volume of the phone. The echo canceler of the mic and the guard in [Ears] keep the voice out of the words.
 */
class VoicePlayer(private val context: Context) {
    companion object {
        private const val SR = Phonon.RATE
        private const val FRAME = Phonon.FRAME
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
        /** Japanese puts no space after a sentence. */
        internal val SENT_END = Regex("[.!?\\n؟।]\\s+|[。！？]\\s*")
    }

    val ready = MutableStateFlow(false)
    val speaking = MutableStateFlow(false)
    /** What is heard of the voice now, for the wave of voice mode. */
    val meter = VoiceMeter()
    val loadError = MutableStateFlow<String?>(null)

    private val queue = LinkedBlockingQueue<Pair<Int, String>>()
    private val gen = AtomicInteger(0)
    @Volatile private var engine: Phonon? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var closed = false
    @Volatile private var held = false
    private var talk: Talk? = null
    private var spokenRawLen = 0
    private var sentAny = false

    private val worker = Thread({
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        try {
            engine = Phonon(context)
            ready.value = true
        } catch (e: Throwable) {
            Logs.e("Voice", "the voice did not load", e)
            loadError.value = "${e.javaClass.simpleName}: ${e.message ?: "the voice did not load"}"
            return@Thread
        }
        while (!closed) {
            // The next sentence is made while this one still plays: its sound follows in the same track.
            val item = try { talk?.let { nextWhile(it) } ?: queue.take() } catch (_: InterruptedException) { break }
            if (item.first != gen.get()) continue
            runCatching { speakChunk(item.first, item.second) }.onFailure { Logs.e("Voice", "speak", it); if (talk == null) speaking.value = false }
        }
        endTalk()
        engine?.close()
        engine = null
    }, "mtty-voice").apply { isDaemon = true; start() }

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
        while (cleaned.length > spokenRawLen) {
            val tail = cleaned.substring(spokenRawLen)
            val cut = SENT_END.find(tail)?.let { it.range.last + 1 }
                // Front-load first clause on comma/colon so first sound fires fast even on long first sentences
                ?: tail.takeIf { !sentAny && it.length >= 65 }?.indexOf(", ", startIndex = 30)?.takeIf { it > 0 }?.let { it + 2 } ?: return
            spokenRawLen += cut
            val piece = tail.substring(0, cut).trim()
            if (piece.any { it.isLetterOrDigit() }) enqueue(piece)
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

    /** Says [text] after what waits. The reply that comes now goes on from where it was. */
    fun aside(text: String) { if (ready.value) enqueue(cleanForSpeech(text, allowIncompleteCode = false)) }

    private fun enqueue(text: String) {
        sentAny = true
        speaking.value = true
        queue.offer(gen.get() to text)
    }

    /** The voice waits where it is: the user may be talking over it, or it was only a noise. Then [resume] or [bargeIn]. */
    fun hold() {
        held = true
        meter.clear()
        activeTrack?.let { runCatching { it.pause() } }
    }
    fun resume() {
        if (!held) return
        held = false
        activeTrack?.let { runCatching { it.play() } }
    }
    /** Waits while the voice is on hold. False: this text is over. */
    private fun goesOn(myGen: Int): Boolean {
        while (held && myGen == gen.get() && !closed) SystemClock.sleep(10)
        return myGen == gen.get() && !closed
    }
    private fun start(track: AudioTrack) {
        if (held || track.playState == AudioTrack.PLAYSTATE_PLAYING) return
        track.play()
        if (held) track.pause()
    }

    /** Stop playback in ~15 ms and drop queued sentences (barge-in). */
    fun bargeIn() {
        val silent = held
        gen.incrementAndGet()
        held = false
        queue.clear()
        speaking.value = false
        meter.clear()
        activeTrack?.let { tr ->
            runCatching {
                tr.setVolume(0f)
                if (!silent) SystemClock.sleep(15)
                tr.pause()
                tr.flush()
            }
        }
    }

    /** The sound of the sentences that follow each other. Only the worker has it. */
    private class Talk(val gen: Int, val track: AudioTrack) {
        val bands = VoiceBands(SR)
        val pauses = VoicePauses(SR)
        var gain = -1f
        var samples = 0L
        /** The samples that still have to play. */
        val ahead get() = samples - (track.playbackHeadPosition.toLong() and 0xffffffffL)
    }

    private fun newTalk(myGen: Int): Talk {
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
        return Talk(myGen, track).also { talk = it }
    }

    /** The next sentence, if it comes before [t] was heard to its end. Null: the voice is silent now. */
    private fun nextWhile(t: Talk): Pair<Int, String>? {
        fun last() = SystemClock.elapsedRealtime() + t.ahead * 1000 / SR + 600
        var end = last()
        while (t.gen == gen.get() && !closed && t.ahead > 0 && SystemClock.elapsedRealtime() < end) {
            queue.poll(15, TimeUnit.MILLISECONDS)?.let { return it }
            if (held) end = last()
        }
        endTalk()
        if (t.gen == gen.get() && queue.isEmpty()) speaking.value = false
        return null
    }

    private fun endTalk() {
        val t = talk ?: return
        talk = null
        activeTrack = null
        runCatching {
            if (t.gen != gen.get()) { t.track.setVolume(0f); SystemClock.sleep(15) }
            t.track.pause(); t.track.flush(); t.track.release()
        }
    }

    private fun speakChunk(myGen: Int, text: String) {
        val eng = engine ?: return
        if (talk?.gen != myGen) endTalk()
        val t = talk ?: newTalk(myGen)
        val track = t.track
        val volume = VoicePrefs.volume(context)
        speaking.value = true
        t.pauses.next()
        eng.speak(text) { raw, size ->
            if (!goesOn(myGen)) return@speak false
            val n = t.pauses.feed(raw, size)
            val pcm = t.pauses.out
            // When each slice is heard: what is written before it still has to play.
            val ahead = t.ahead
            val now = SystemClock.elapsedRealtime()
            t.bands.feed(pcm, n) { k, b -> if (myGen == gen.get()) meter.put(now + (ahead + k) * 1000 / SR, b) }
            val want = (volume.value ?: VoicePrefs.VOLUME_NORMAL) / VoicePrefs.VOLUME_NORMAL.toFloat()
            if (want != t.gain) { t.gain = want; track.setVolume(min(1f, want)) }
            if (want > 1f) boost(pcm, n, want)
            // A track on hold takes only what fits.
            var at = 0
            while (at < n) {
                val took = track.write(pcm, at, n - at)
                if (took < 0 || !goesOn(myGen)) return@speak false
                at += took
            }
            t.samples += n
            if (t.samples >= 2 * FRAME - 256) start(track)
            myGen == gen.get() && !closed
        }
        // A barge-in between the check above and here set it to false.
        if (!goesOn(myGen)) { if (queue.isEmpty()) speaking.value = false }
        else start(track)
    }

    fun close() {
        closed = true
        bargeIn()
        worker.interrupt()
    }
}

/**
 * Voice mode of one chat: the user talks ([Ears], on the phone), the words go to the agent as a message, and the reply is spoken
 * while it streams. The microphone stays open the whole time: talking over the voice stops it. [state] follows from what the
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
    private var player: VoicePlayer? = null
    /** Reads both voices once for this frame into [out]. Each meter is a queue, so call once per frame. */
    fun hear(now: Long, out: VoiceLevels) {
        ears.meter.read(now, out.user)
        if (micOff.value) out.user.fill(0f)
        val p = player
        if (p == null) out.voice.fill(0f) else p.meter.read(now, out.voice)
        if (quiet.value) out.voice.fill(0f)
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
        ReadAloud.reload() // voice mode has an engine of its own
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
        val voice = player ?: VoicePlayer(context).also { player = it }
        idleRelease = { releasePlayerIfIdle() }
        hearing = false; sent = false; silent = false; words.value = ""; held = ""
        ears.muted = micOff.value
        val app = context.applicationContext as App
        log = if (VoicePrefs.log(context)) VoiceLog { app.userland.voiceLog() } else null
        ears.log = log
        val l = object : Ears.Listener {
            override fun onStart() { note("start"); sendJob?.cancel(); hearing = true; words.value = held; error.value = null; voice.hold(); show() }
            override fun onWords(words: String) { this@VoiceMode.words.value = "$held $words".trim() }
            override fun onTurn(words: String) {
                note("line", words)
                // Only words end the reply: after a noise the voice goes on.
                if (words.any { it.isLetterOrDigit() }) { held = "$held $words".trim(); cut = true; voice.bargeIn() } else voice.resume()
                this@VoiceMode.words.value = held
                endTurn(if (held.isEmpty()) 0 else VoicePrefs.quietMs(context, held))
            }
            override fun onError(why: String) { error.value = why; voice.resume(); endTurn(0) }
        }
        listener = l
        Stt.hints = voiceHints(mttyd, session)
        ears.start(l)
        work?.cancel()
        work = scope.launch {
            launch { voice.speaking.collect { ears.guard = VoicePrefs.interrupt(context); ears.guarded = it; note(if (it) "voice" else "still"); show() } }
            launch { ears.open.collect { show() } }
            launch { voice.loadError.collect { if (it != null) error.value = "Voice failed to load. Replies stay silent." } }
            launch { mttyd.working.collect { if (it != null) sent = false; show() } }
            launch { asks(voice) }
            follow(voice)
        }
        show()
    }

    /** What the agent asks now: the user may not look at the screen. An approval is a tap, a question can be answered by voice. */
    private fun prompt() = mttyd.sessions.value.firstOrNull { it.name == session }?.prompt
    private suspend fun asks(voice: VoicePlayer) {
        var reads = false
        mttyd.sessions.map { prompt() }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.question == b?.question }.collect { p ->
            if (reads) voice.bargeIn() // it was answered
            show()
            reads = p != null && !quiet.value && held.isEmpty()
            if (p == null || !reads) return@collect
            silent = false
            val s = mttyd.sessions.value.first { it.name == session }
            val lang = Phonon.language(context, Phonon.picked(context).lang)
            voice.aside(spokenPrompt(p, agentName(s.window), lang.ask.takeIf { lang.code != "en" }))
        }
    }

    /** Speaks each reply of the agent that comes from now on, also those between its steps. */
    private suspend fun follow(voice: VoicePlayer) {
        fun replies(items: List<ChatItem>) = items.filterIsInstance<ChatItem.Reply>()
        val old = replies(mttyd.chat.value).filter { it.id != LIVE }.mapTo(HashSet()) { it.id }
        var streaming = false
        mttyd.chat.collect { items ->
            if (mttyd.wanted.value != session) return@collect
            val all = replies(items)
            for (r in all) {
                if (r.id == LIVE || !old.add(r.id)) continue
                // The whole reply. What was spoken of it while it came stays spoken.
                if (!streaming) { cut = held.isNotEmpty(); voice.nextReply() }
                if (!quiet.value && !cut) voice.flush(r.text)
                streaming = false; silent = false
            }
            all.lastOrNull { it.id == LIVE }?.let { live ->
                if (!streaming) { streaming = true; cut = held.isNotEmpty(); voice.nextReply() }
                if (!quiet.value && !cut) voice.feedDelta(live.text)
                silent = false
            }
            // The agent went to its tools without a word.
            if (silent && !hearing && !quiet.value && VoicePrefs.filler(context) && items.takeLastWhile { it !is ChatItem.User }.any { it is ChatItem.Tool }) {
                silent = false
                voice.nextReply(); voice.flush(Phonon.language(context, Phonon.picked(context).lang).fillers.random())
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
        val facts = mapOf("at" to System.currentTimeMillis(), "app" to com.spizganed.mtty.BuildConfig.VERSION_NAME, "headphones" to VoicePrefs.headphones(context), "mic" to ears.using.value?.let { "${it.type}:${it.address}:${it.productName}" }, "filter" to VoicePrefs.filter(context), "patience" to VoicePrefs.patience(context).name, "quiet" to quiet)
        // Not in [scope]: the last turn before the end of voice mode counts too.
        (context.applicationContext as App).scope.launch(Dispatchers.IO) { delay(VoiceLog.AFTER_MS); l.write(sent, facts) }
    }

    private fun say(text: String) {
        // The words belong to the chat that voice mode started in, never to another one.
        if (mttyd.wanted.value != session) { stop(); return }
        sent = true; silent = true
        words.value = ""
        session?.let { Stt.hints = voiceHints(mttyd, it) } // the files of the last turn
        VoiceNotes.gender = Phonon.picked(context).run { gender.takeIf { lang != "en" } }
        val ask = prompt()
        if (ask?.kind == "form" && ask.form.size == 1) mttyd.send("answer", *listOfNotNull("index" to -1, ask.id?.let { "id" to it }, "answers" to org.json.JSONObject().put(ask.form[0].question, text)).toTypedArray())
        else mttyd.sendMessage(text, emptyList(), text, spoken = true)
        onSent?.invoke()
    }

    private fun show() {
        if (state.value == VoiceState.OFF || state.value == VoiceState.MODEL) return
        state.value = when {
            !ears.open.value -> VoiceState.LOADING
            hearing -> VoiceState.HEARING
            player?.speaking?.value == true -> VoiceState.SPEAKING
            prompt()?.kind == "form" -> VoiceState.LISTENING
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
        player?.resume()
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
        releaseJob?.cancel()
        releaseJob = scope.launch { delay(KEEP_MS); releasePlayerIfIdle() }
    }

    fun destroy() {
        stop()
        releaseJob?.cancel(); releaseJob = null
        scope.cancel()
        player?.close(); player = null
        idleRelease = null
    }

    companion object {
        private const val LIVE = "live"
        private const val NOISE_MAX_MS = 2_500L
        private const val KEEP_MS = 600_000L
        private const val MIC_SWITCH_MS = 120L
        private val _active = MutableStateFlow(false)
        /** True while any voice mode session is active. */
        val active: StateFlow<Boolean> = _active
        @Volatile private var idleRelease: (() -> Unit)? = null

        /** Releases the voice at once if voice mode is off. */
        fun releaseIfIdle() { releaseVoice(); ReadAloud.releaseIfIdle() }
        /** Only the engine of voice mode: the speaker button loads one of its own. */
        internal fun releaseVoice() { idleRelease?.invoke() }

    }
}

/**
 * What the agent of each chat knows of voice mode: the whole note goes with the first spoken message, then a short tag marks each change.
 * In memory only: after a restart of the app the note goes again. The main thread only.
 */
internal object VoiceNotes {
    /** [on]: the last message was spoken. [context]: the most of its context that the chat used since the note, in percent. */
    private class Told(val gender: String?, var on: Boolean = true, var context: Float = 0f)
    private val chats = HashMap<String, Told>()

    internal const val HOW = VOICE_NOTE + "on. The user speaks and hears your replies read aloud: reply in 1 to 3 short, natural sentences, a short one first. " +
        "Before you use tools, say in one short sentence what you do. Code, diffs, paths and links stay in the chat: say in words what they are. " +
        "Later messages start with the tag voice mode-on (spoken) or voice mode-off (typed: reply as usual). Speech to text can get words wrong.]\n"

    /** "female" or "male" for a voice that does not speak English: many languages say "I changed it" in two ways. */
    var gender: String? = null
    private fun how() = gender?.let { HOW.replace("]\n", " Your voice is $it: speak of yourself in the $it form where the language has one.]\n") } ?: HOW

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
            spoken && (told == null || gender != null && told.gender != gender) -> { chats[key] = Told(gender, context = told?.context ?: 0f); how() }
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

/** The speaker button of a message. */
object ReadAloud {
    val speakingId = MutableStateFlow<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: VoicePlayer? = null
    private var watchJob: Job? = null
    private var idleJob: Job? = null

    fun toggle(context: Context, id: String, text: String) {
        if (speakingId.value == id) { stop(); return }
        if (!SpeechModel.look(context)) {
            android.widget.Toast.makeText(context, "Download the voice in Settings, Voice", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        idleJob?.cancel(); idleJob = null
        val p = player ?: VoicePlayer(context.applicationContext).also { VoiceMode.releaseVoice(); player = it }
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
