package com.spizganed.mtty.platform

import android.content.Context
import com.spizganed.mtty.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The speech models of voice mode: the recognizer ([Stt], with the pack of English) and the voice ([Phonon]).
 */
object SpeechModel {
    sealed interface State {
        data object Missing : State
        data class Loading(val part: Float) : State
        data object Ready : State
        data class Failed(val why: String) : State
    }

    internal class Part(val name: String, val bytes: Long, val sha: String, val url: String)


    val megabytes = (all().sumOf { it.bytes } / 1_000_000).toInt()

    /** What a download still has to bring, in MB. */
    fun missing(context: Context) = (all().filter { !has(context, it) }.sumOf { it.bytes } / 1_000_000).toInt()

    val state = MutableStateFlow<State>(State.Missing)

    private var job: Job? = null

    fun dir(context: Context) = File(context.filesDir, "speech/${Stt.FOLDER}")
    fun file(context: Context, name: String) = File(dir(context), name).path
    private fun all() = Stt.parts + Phonon.parts + TinyAsr.english
    private fun home(context: Context, p: Part) = if (p in Phonon.parts) Phonon.dir(context) else if (p === TinyAsr.english) TinyAsr.dir(context) else dir(context)
    private fun has(context: Context, p: Part) = if (p === TinyAsr.english) TinyAsr.isLanguageInstalled(context, Stt.ENGLISH) else File(home(context, p), p.name).length() == p.bytes

    /** The recognizer is here: dictation needs no voice. */
    fun hears(context: Context) = (Stt.parts + TinyAsr.english).all { has(context, it) }

    /** Looks at the files. Cheap: names and sizes only, the hash was checked at the download. */
    fun look(context: Context): Boolean {
        if (state.value is State.Loading) return false
        val ok = all().all { has(context, it) } && Phonon.voiceFile(context, Phonon.DEFAULT).isFile
        if (ok) state.value = State.Ready else if (state.value !is State.Failed) state.value = State.Missing
        return ok
    }

    internal class UserError(message: String) : java.io.IOException(message)

    fun download(app: App) {
        if (job?.isActive == true) return
        state.value = State.Loading(0f)
        job = app.scope.launch(Dispatchers.IO) {
            state.value = try {
                val parts = all()
                val sum = parts.sumOf { it.bytes }
                var before = 0L
                // Up to 4.2.0 a pack was here only when the user picked one of its languages.
                val old = File(app.filesDir, "speech/parakeet-110m")
                if (old.exists() && has(app, TinyAsr.english)) Stt.markUsed(app, TinyAsr.packFor(Stt.ENGLISH)!!.languages.map { it.code })
                for (p in parts) {
                    val to = home(app, p).apply { mkdirs() }
                    if (!has(app, p)) {
                        fetch(p, to, forceReplace = false) { state.value = State.Loading((before + it).toFloat() / sum) }
                        if (p === TinyAsr.english) TinyAsr.unpackEnglish(app)
                    }
                    before += p.bytes
                }
                for (id in setOf(Phonon.DEFAULT, VoicePrefs.voice(app).value)) Phonon.fetchVoice(app, id)
                // Older recognizers.
                listOf("parakeet-110m", "moonshine-streaming-small-en", "moonshine-base-en").forEach { File(app.filesDir, "speech/$it").deleteRecursively() }
                State.Ready
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Logs.w("Speech", "download", e)
                State.Failed(if (e is UserError) e.message!! else "The download stopped. Check the internet and try again.")
            }
        }
    }

    fun remove(context: Context) {
        job?.cancel()
        TinyAsr.onAllRemoved(context)
        File(context.filesDir, "speech").deleteRecursively()
        state.value = State.Missing
    }

    /** Goes on where an earlier download stopped. */
    internal fun fetch(p: Part, dir: File, forceReplace: Boolean, onBytes: (Long) -> Unit) {
        val target = File(dir, p.name)
        if (!forceReplace && target.length() == p.bytes) return
        val part = File(dir, p.name + ".part")
        if (forceReplace && part.exists()) part.delete()
        if (part.length() > p.bytes) part.delete()
        if (part.length() < p.bytes) {
            val have = part.length()
            val c = URL(p.url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            try {
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                val goesOn = c.responseCode == 206
                java.io.FileOutputStream(part, goesOn).use { out ->
                    c.inputStream.use { input ->
                        val buf = ByteArray(128 * 1024)
                        var done = if (goesOn) have else 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n; onBytes(done)
                        }
                    }
                }
            } finally { c.disconnect() }
        }
        if (part.length() != p.bytes) { part.delete(); throw UserError("The downloaded file is damaged. Try again.") }
        if (p.sha.isNotEmpty()) {
            val hash = MessageDigest.getInstance("SHA-256")
            part.inputStream().use { i -> val b = ByteArray(128 * 1024); while (true) { val n = i.read(b); if (n < 0) break; hash.update(b, 0, n) } }
            if (hash.digest().joinToString("") { "%02x".format(it) } != p.sha) { part.delete(); throw UserError("The downloaded file is damaged. Try again.") }
        }
        if (target.exists() && !target.delete()) throw UserError("The old file could not be replaced.")
        if (!part.renameTo(target)) throw UserError("The file could not be saved.")
    }
}
