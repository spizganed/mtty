package com.spizganed.mtty.platform
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow

/**
 * Dictation for the message box, with no system dialog: the speech model of voice mode when it is on the phone ([SpeechModel]), else the
 * speech service of the phone. The text comes back while the user speaks. It stops after a pause in the speech, or on [stop].
 * Call every function on the main thread.
 */
/**
 * The text of the message box while the user dictates: each line goes after the ones before it. What the user types between two lines stays.
 */
internal class DictatedText(private var base: String) {
    /** The words of the line that the user speaks now, as they are in the box. */
    private var line = ""

    private fun joined() = if (base.isBlank()) line else if (line.isEmpty() || base.last().isWhitespace()) base + line else "$base $line"

    /** [now]: the box before the new words. Gives the box with them. */
    fun put(now: String, words: String, done: Boolean): String {
        if (now != joined()) { base = now.removeSuffix(line); if (base == now) line = "" }
        if (words.isNotBlank() || !done) line = words
        return joined().also { if (done) { base = it; line = "" } }
    }
}

class Dictation(private val context: Context) {
    val listening = MutableStateFlow(false)
    /** It hears the user now. False while the speech model loads. */
    val ready = MutableStateFlow(false)
    /** The loudness of the voice, 0 to 1: the mic button pulses with it. */
    val level = MutableStateFlow(0f)
    private var recognizer: SpeechRecognizer? = null
    private var loud: kotlinx.coroutines.CoroutineScope? = null

    private var ears: Ears? = null
    /** The user tapped Stop: the next line is the last one. */
    private var stopping = false

    val available get() = SpeechModel.hears(context) || SpeechRecognizer.isRecognitionAvailable(context)

    /** [onText] gets the words of a line so far ([done] false) and then the whole line ([done] true). With the speech model more lines follow until [stop]. */
    fun start(onText: (text: String, done: Boolean) -> Unit, onError: (String) -> Unit) {
        destroy()
        if (SpeechModel.hears(context)) {
            val e = Ears(context); ears = e
            var quiet: kotlinx.coroutines.Job? = null
            val scope = kotlinx.coroutines.MainScope().also { loud = it }
            // A microphone that the user forgot does not stay open.
            fun heard() { quiet?.cancel(); quiet = scope.launch { kotlinx.coroutines.delay(QUIET_MS); stop() } }
            e.start(object : Ears.Listener {
                override fun onWords(words: String) { heard(); onText(words, false) }
                // A line ends at each short pause: only the user ends the dictation.
                override fun onTurn(words: String) { if (words.isNotBlank()) heard(); onText(words, true); if (stopping) destroy() }
                override fun onError(why: String) { destroy(); onError(why) }
            })
            listening.value = true
            scope.launch { e.level.collect { level.value = it } }
            scope.launch { e.open.collect { ready.value = it; if (it) heard() } }
            return
        }
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening.value = true; ready.value = true }
            override fun onBeginningOfSpeech() {}
            // The value goes from about -2 (quiet) to 10 (loud).
            override fun onRmsChanged(rmsdB: Float) { level.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { level.value = 0f }
            override fun onError(error: Int) {
                end()
                when (error) {
                    // No words, or a pause before the first word: nothing to say.
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT -> {}
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onError("mtty needs the microphone permission.")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> onError("The speech service needs the internet.")
                    else -> onError("The speech service failed (error $error).")
                }
            }
            override fun onResults(results: Bundle?) {
                words(results)?.let { onText(it, true) }
                end()
            }
            override fun onPartialResults(partialResults: Bundle?) { words(partialResults)?.let { onText(it, false) } }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
        listening.value = true
    }

    /** Stops listening. The words so far still come as the end result. */
    fun stop() {
        stopping = true
        ears?.finish()
        recognizer?.stopListening()
    }

    fun destroy() {
        loud?.cancel(); loud = null
        stopping = false
        ears?.stop(); ears = null
        ready.value = false
        recognizer?.destroy()
        recognizer = null
        listening.value = false
        level.value = 0f
    }

    private fun end() {
        listening.value = false
        level.value = 0f
        recognizer?.destroy()
        recognizer = null
    }

    private fun words(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    private companion object { const val QUIET_MS = 60_000L }
}
