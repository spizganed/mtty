package com.spizganed.mtty.platform

import android.content.Context
import androidx.annotation.Keep
import com.spizganed.doosha.Rules
import org.json.JSONObject
import java.io.File

/** JNI bridge to libmtty-phonon.so (`packages/phonon`). */
internal object PhononNative {
    init { System.loadLibrary("mtty-phonon") }
    /** Gets the first n samples of [speak]. False: no more. */
    @Keep fun interface Out { fun on(pcm: ShortArray, n: Int): Boolean }
    @JvmStatic external fun load(dir: String, lang: String): Long
    @JvmStatic external fun voice(ptr: Long, name: String, path: String)
    @JvmStatic external fun speak(ptr: Long, text: String, buf: ShortArray, out: Out)
    @JvmStatic external fun free(ptr: Long)
}

/**
 * The voice of mtty: Phonon 31m by Gradium (English, 24 kHz, Apache-2.0). It gives sound while it still makes the rest: the first after less
 * than 0.1 s. The text rules of Doosha come first: they say versions, file names and commands as a developer does. One thread uses it.
 */
internal class Phonon(private val context: Context) : AutoCloseable {
    private val rules = context.assets.open("doosha/tokens.txt").use { t -> context.assets.open("doosha/units.txt").use { u -> Rules(t, u) } }
    private var ptr = run { TinyAsrNative.ensureLoaded(); TinyAsrNative.pinBigCores(); PhononNative.load(dir(context).path, "en") }
    private var voice = ""
    private val buf = ShortArray(FRAME)

    fun speak(text: String, out: PhononNative.Out) {
        val words = rules.sentences(text).joinToString(" ")
        if (words.isBlank()) return
        val want = VoicePrefs.voice(context).value.takeIf { voiceFile(context, it).isFile } ?: DEFAULT
        if (want != voice) { PhononNative.voice(ptr, want, voiceFile(context, want).path); voice = want }
        PhononNative.speak(ptr, words, buf, out)
    }

    override fun close() { if (ptr != 0L) PhononNative.free(ptr); ptr = 0L }

    /** A voice of the catalog of Gradium. [gender]: "female", "male" or null. */
    data class Voice(val id: String, val name: String, val gender: String?, val sha: String, val bytes: Long)

    companion object {
        const val RATE = 24_000
        /** 80 ms: what the model makes at once. */
        const val FRAME = 1_920
        private const val HF = "https://huggingface.co/gradium/"
        private const val MODEL = HF + "phonon-31m-en/resolve/a924866d9e6e2ad91fc3c797d3ef28587f021026/"
        /** Zoey. Its file comes with the model. */
        const val DEFAULT = "NbpkqMVS3CJeq2j8"
        internal val parts = listOf(
            SpeechModel.Part("config.json", 4_634L, "b5d0f88353638370d94035b7d73d7d6577c0554d78f8d7ecfd40490aae39ae85", MODEL + "config.json"),
            SpeechModel.Part("tokenizer.json", 277_967L, "691a00068fa7b989f2f3e5ae5daa2d1a5bb319f2d5360deafcfb19a8bb6e7936", MODEL + "tokenizer.json"),
            SpeechModel.Part("model.q8.gguf", 64_512_352L, "a7d9aad2cd6dc66473f24a08bc6d2939030ef4d751ef82349361fbef3272dbae", MODEL + "model.q8.gguf"),
        )
        fun dir(context: Context) = File(context.filesDir, "speech/phonon-31m-en")
        /** Not in `voices/`, which the engine would read as a whole. */
        private fun voicesDir(context: Context) = File(context.filesDir, "speech/phonon-voices")
        fun voiceFile(context: Context, id: String) = File(voicesDir(context), "$id.safetensors")

        @Volatile private var list: Pair<String, List<Voice>>? = null
        private fun catalog(context: Context) = list ?: JSONObject(context.assets.open("speech/voices.json").bufferedReader().use { it.readText() }).let { j ->
            val a = j.getJSONArray("list")
            j.getString("rev") to List(a.length()) { i -> a.getJSONObject(i).run { Voice(getString("id"), getString("name"), if (isNull("gender")) null else getString("gender"), getString("sha"), getLong("bytes")) } }
        }.also { list = it }
        fun voices(context: Context) = catalog(context).second

        /** Brings the file of the voice [id], 0.3 MB, when it is not here. Not on the main thread. */
        fun fetchVoice(context: Context, id: String) {
            val (rev, all) = catalog(context)
            val v = all.first { it.id == id }
            voicesDir(context).mkdirs()
            SpeechModel.fetch(SpeechModel.Part("$id.safetensors", v.bytes, v.sha, HF + "phonon-voices/resolve/$rev/voices/$id.safetensors"), voicesDir(context), forceReplace = false) {}
        }
    }
}
