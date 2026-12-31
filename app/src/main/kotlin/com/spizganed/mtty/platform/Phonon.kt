package com.spizganed.mtty.platform

import android.content.Context
import androidx.annotation.Keep
import com.spizganed.doosha.Rules
import com.spizganed.mtty.App
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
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
 * The voice of mtty: Phonon by Gradium, 24 kHz. English is the model 31m (Apache-2.0), the other languages are 40m (CC BY-NC 4.0), each brought
 * when the user wants it. It gives sound while it still makes the rest: the first after less than 0.1 s. For English the text rules of Doosha come
 * first: they say versions, file names and commands as a developer does. One thread uses it.
 */
internal class Phonon(private val context: Context) : AutoCloseable {
    private val rules by lazy { context.assets.open("doosha/tokens.txt").use { t -> context.assets.open("doosha/units.txt").use { u -> Rules(t, u) } } }
    private var ptr = 0L
    private var lang = ""
    private var voice = ""
    private val buf = ShortArray(FRAME)

    init { TinyAsrNative.ensureLoaded(); TinyAsrNative.pinBigCores(); use(picked(context)) }

    private fun use(v: Voice) {
        if (v.lang != lang) {
            close()
            ptr = PhononNative.load(dir(context, language(context, v.lang).model).path, v.lang)
            lang = v.lang
        }
        if (v.id != voice) { PhononNative.voice(ptr, v.id, voiceFile(context, v.id).path); voice = v.id }
    }

    fun speak(text: String, out: PhononNative.Out) {
        use(picked(context))
        val words = if (lang == "en") rules.sentences(text).joinToString(" ") else text
        if (words.isNotBlank()) PhononNative.speak(ptr, words, buf, out)
    }

    override fun close() { if (ptr != 0L) PhononNative.free(ptr); ptr = 0L; lang = ""; voice = "" }

    /** A voice of the catalog of Gradium. [gender]: "female", "male" or null. */
    data class Voice(val id: String, val lang: String, val name: String, val gender: String?, val sha: String, val bytes: Long)
    /** [sample] is what a voice says when it is picked, [fillers] are said when the agent starts to work without a word, [ask] when it waits for an approval. */
    class Language(val code: String, val name: String, val model: String, val sample: String, val fillers: List<String>, val ask: String)
    /** `assets/speech/voices.json`. `local/tools/dev/phonon-voices.py` writes it. */
    private class Catalog(val rev: String, val languages: List<Language>, val models: Map<String, List<SpeechModel.Part>>, val voices: List<Voice>)

    companion object {
        const val RATE = 24_000
        /** 80 ms: what the model makes at once. */
        const val FRAME = 1_920
        /** Zoey, English. */
        const val DEFAULT = "NbpkqMVS3CJeq2j8"

        @Volatile private var read: Catalog? = null
        private fun catalog(context: Context) = read ?: JSONObject(context.assets.open("speech/voices.json").bufferedReader().use { it.readText() }).run {
            Catalog(
                getString("rev"),
                getJSONArray("languages").each { l -> Language(l.getString("code"), l.getString("name"), l.getString("model"), l.getString("sample"), l.getJSONArray("fillers").let { f -> List(f.length(), f::getString) }, l.getString("ask")) },
                getJSONArray("models").each { m -> m.getString("id") to m.getJSONArray("files").each { SpeechModel.Part(it.getString("name"), it.getLong("bytes"), it.getString("sha"), m.getString("url") + it.getString("name")) } }.toMap(),
                getJSONArray("list").each { v -> Voice(v.getString("id"), v.getString("lang"), v.getString("name"), if (v.isNull("gender")) null else v.getString("gender"), v.getString("sha"), v.getLong("bytes")) },
            )
        }.also { read = it }
        private fun <T> JSONArray.each(make: (JSONObject) -> T) = List(length()) { make(getJSONObject(it)) }

        fun languages(context: Context) = catalog(context).languages
        fun language(context: Context, code: String) = languages(context).first { it.code == code }
        fun voices(context: Context) = catalog(context).voices
        /** The voice of the user. */
        fun picked(context: Context) = voices(context).run { val id = VoicePrefs.voice(context).value; firstOrNull { it.id == id } ?: first { it.id == DEFAULT } }

        fun dir(context: Context, model: String) = File(context.filesDir, "speech/$model")
        /** Not in `voices/`, which the engine would read as a whole. */
        private fun voicesDir(context: Context) = File(context.filesDir, "speech/phonon-voices")
        fun voiceFile(context: Context, id: String) = File(voicesDir(context), "$id.safetensors")

        /** The files of [model] that are not here yet. */
        fun missing(context: Context, model: String) = catalog(context).models.getValue(model).filter { File(dir(context, model), it.name).length() != it.bytes }

        /** Brings the model of a language. Not on the main thread. */
        fun fetchModel(context: Context, model: String, onBytes: (Long) -> Unit) {
            var before = 0L
            val to = dir(context, model).apply { mkdirs() }
            for (p in missing(context, model)) { SpeechModel.fetch(p, to, forceReplace = false) { onBytes(before + it) }; before += p.bytes }
        }

        /** Brings the file of a voice, 0.3 MB, when it is not here. Not on the main thread. */
        fun fetchVoice(context: Context, v: Voice) {
            voicesDir(context).mkdirs()
            SpeechModel.fetch(SpeechModel.Part("${v.id}.safetensors", v.bytes, v.sha, "https://huggingface.co/gradium/phonon-voices/resolve/${catalog(context).rev}/voices/${v.id}.safetensors"), voicesDir(context), forceReplace = false) {}
        }

        /** The model that loads now, and how much of it is here, 0 to 1. */
        val loading = MutableStateFlow<Pair<String, Float>?>(null)
        /** Why the last [download] stopped. */
        val failed = MutableStateFlow<String?>(null)
        private var job: Job? = null

        /** Brings [model] for the page of the voices. It goes on when the page closes. */
        fun download(app: App, model: String) {
            if (job?.isActive == true) return
            failed.value = null
            loading.value = model to 0f
            job = app.scope.launch(Dispatchers.IO) {
                try {
                    val sum = missing(app, model).sumOf { it.bytes }.coerceAtLeast(1)
                    fetchModel(app, model) { ensureActive(); loading.value = model to it.toFloat() / sum }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Logs.w("Speech", "voice model", e)
                    failed.value = if (e is SpeechModel.UserError) e.message else "The download stopped. Check the internet and try again."
                } finally { loading.value = null }
            }
        }
        internal fun cancel() { job?.cancel() }
    }
}
