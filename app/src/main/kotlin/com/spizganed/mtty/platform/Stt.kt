package com.spizganed.mtty.platform

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Common interface of [TinyAsr] (one language) and [AutoRecognizer] (automatic detection). */
internal interface SpeechRecognizerEngine {
    fun feed(frame: FloatArray)
    /** How sure the voice detector is that the last frame is speech, 0 to 1. */
    val speech: Float
    fun cut()
    fun close()
}

/** The speech recognizer, its files, and the active listening language. */
internal object Stt {
    const val FOLDER = "vad"
    const val ENGLISH = "en"
    const val AUTO = "auto"
    private const val PREF_LANG = "voice_lang"
    private const val PREF_USED = "voice_langs_used"
    /** Silero VAD v5 (MIT): v4 hears a voice in street noise all the time. The language packs are in [TinyAsr]. */
    val parts = listOf(
        SpeechModel.Part("silero_vad_v5.onnx", 2_313_101L, "6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396", "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx"),
    )

    /** Words that the speech recognizer should prefer. Read at each new session. */
    @Volatile var hints: String = DEFAULT_VOICE_HINTS

    private val langNow = MutableStateFlow<String?>(null)

    private fun prefs(context: Context) = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)

    fun language(context: Context): String {
        val v = langNow.value ?: prefs(context).getString(PREF_LANG, ENGLISH).orEmpty().ifBlank { ENGLISH }.also { langNow.value = it }
        return when {
            v == ENGLISH -> ENGLISH
            v == AUTO -> if (TinyAsr.canAuto(context)) AUTO else ENGLISH
            TinyAsr.isLanguageInstalled(context, v) -> v
            else -> ENGLISH
        }
    }

    fun languageFlow(context: Context): StateFlow<String?> {
        if (langNow.value == null) langNow.value = prefs(context).getString(PREF_LANG, ENGLISH).orEmpty().ifBlank { ENGLISH }
        return langNow
    }

    fun setLanguage(context: Context, code: String) {
        langNow.value = code
        prefs(context).edit().putString(PREF_LANG, code).apply()
        if (code != AUTO) markUsed(context, listOf(code))
    }

    /** The languages that the user picked. The pack of English has others in it, and Automatic must not hear one that nobody asked for. */
    fun used(context: Context): Set<String> = prefs(context).getStringSet(PREF_USED, null).orEmpty()
    fun markUsed(context: Context, codes: List<String>) = prefs(context).edit().putStringSet(PREF_USED, used(context) + codes).apply()

    fun languageLabel(context: Context, code: String = language(context)): String = when (code) {
        ENGLISH -> "English"
        AUTO -> "Automatic"
        else -> TinyAsr.languageByCode(code)?.nativeName ?: "English"
    }

    /** Loads the model when it is not loaded: call it off the main thread. */
    fun open(context: Context, heard: Heard): SpeechRecognizerEngine {
        return when (val lang = language(context)) {
            AUTO -> AutoRecognizer.open(context, heard)
            else -> TinyAsr(context, lang, heard)
        }
    }

    fun releaseIfIdle() {
        TinyAsr.releaseIfIdle()
    }
}
