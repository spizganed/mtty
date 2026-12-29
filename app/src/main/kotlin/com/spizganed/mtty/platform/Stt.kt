package com.spizganed.mtty.platform

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Common interface of Parakeet (English) and TinyASR (other languages and automatic detection). */
internal interface SpeechRecognizerEngine {
    fun feed(frame: FloatArray)
    /** How sure the voice detector is that the last frame is speech, 0 to 1. */
    val speech: Float
    fun cut()
    fun close()
}

/** The speech recognizer, its files, and the active listening language. */
internal object Stt {
    const val NAME = "Parakeet"
    const val FOLDER = "parakeet-110m"
    const val ENGLISH = "en"
    const val AUTO = "auto"
    private const val PREF_LANG = "voice_lang"
    private const val MODEL = "https://huggingface.co/punitd/sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8/resolve/66a4fa70643dc7ce25c9b38b2f87e1b35ddad33d/"
    /** NVIDIA parakeet-tdt_ctc-110m (CC-BY-4.0) as int8 ONNX, and Silero VAD v5 (MIT): v4 hears a voice in street noise all the time. */
    val parts = listOf(
        SpeechModel.Part("encoder.int8.onnx", 131_113_202L, "0f35509ddeb9b39002fb077d979a9fe74f06eb0bc4dd5c34f512f82e5111d657", MODEL + "encoder.int8.onnx"),
        SpeechModel.Part("decoder.int8.onnx", 3_955_863L, "f7c331c5504c2e593c76ed22b728e3f554af6c4a383dde862e719ced08b1da19", MODEL + "decoder.int8.onnx"),
        SpeechModel.Part("joiner.int8.onnx", 1_411_403L, "bf7dff69e9f2cdbe9943d70da358f38b361c115ba0105bae7e908e0d6ec782f6", MODEL + "joiner.int8.onnx"),
        SpeechModel.Part("tokens.txt", 9_953L, "450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10", MODEL + "tokens.txt"),
        SpeechModel.Part("silero_vad_v5.onnx", 2_313_101L, "6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396", "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx"),
    )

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
    }

    fun languageLabel(context: Context, code: String = language(context)): String = when (code) {
        ENGLISH -> "English"
        AUTO -> "Automatic"
        else -> TinyAsr.languageByCode(code)?.nativeName ?: "English"
    }

    /** Loads the model when it is not loaded: call it off the main thread. */
    fun open(context: Context, heard: Heard): SpeechRecognizerEngine {
        return when (val lang = language(context)) {
            ENGLISH -> Parakeet(context, heard)
            AUTO -> AutoRecognizer.open(context, heard)
            else -> TinyAsr(context, lang, heard)
        }
    }

    fun releaseIfIdle() {
        Parakeet.model.drop()
        TinyAsr.releaseIfIdle()
    }
}
