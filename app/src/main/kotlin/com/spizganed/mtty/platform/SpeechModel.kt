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
 * The speech model of voice mode: Moonshine Base for English (MIT), from Hugging Face. It runs on the phone: no sound leaves it.
 * The user downloads it once, on the first use of voice.
 */
object SpeechModel {
    sealed interface State {
        data object Missing : State
        data class Loading(val part: Float) : State
        data object Ready : State
        data class Failed(val why: String) : State
    }

    private class Part(val name: String, val bytes: Long, val sha: String, val url: String = BASE + name)

    private const val BASE = "https://huggingface.co/csukuangfj2/sherpa-onnx-moonshine-base-en-quantized-2026-02-27/resolve/main/"
    private val PARTS = listOf(
        Part("encoder_model.ort", 31_326_816, "7c66495948d0d08ec1af454cd4b5514862ae6511e94712a60e6d83eaec8dc8cf"),
        Part("decoder_model_merged.ort", 109_424_400, "d9d7b333af34bc552580576ddcf248a1c6c839e0d3b43b09afb9376ed009899d"),
        Part("tokens.txt", 549_350, "2870d843e14c1e187bf1913a521562a63b53933814bd7f2145120468f494a049"),
        Part("model.bin", 82_475_768, "2fe30d46a627e662c333febe838723bc989ebbd9af1bf0b51fc42566a1a2b766", "https://huggingface.co/spizganed/doosha/resolve/main/model.bin"),
    )
    val megabytes = (PARTS.sumOf { it.bytes } / 1_000_000).toInt()

    val state = MutableStateFlow<State>(State.Missing)
    private var job: Job? = null

    fun dir(context: Context) = File(context.filesDir, "speech/moonshine-base-en")
    fun file(context: Context, name: String) = File(dir(context), name).path
    fun voiceFile(context: Context) = File(dir(context), "model.bin")

    /** Looks at the files. Cheap: names and sizes only, the hash was checked at the download. */
    fun look(context: Context): Boolean {
        if (state.value is State.Loading) return false
        val ok = PARTS.all { File(dir(context), it.name).length() == it.bytes }
        if (ok) state.value = State.Ready else if (state.value !is State.Failed) state.value = State.Missing
        return ok
    }

    fun download(app: App) {
        if (job?.isActive == true) return
        state.value = State.Loading(0f)
        job = app.scope.launch(Dispatchers.IO) {
            val all = PARTS.sumOf { it.bytes }
            var before = 0L
            state.value = try {
                dir(app).mkdirs()
                for (p in PARTS) {
                    fetch(p, dir(app)) { state.value = State.Loading((before + it).toFloat() / all) }
                    before += p.bytes
                }
                State.Ready
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Logs.w("Speech", "download", e)
                State.Failed(if (e is java.io.IOException && e.message?.startsWith("The file") == true) e.message!! else "The download stopped. Check the internet and try again.")
            }
        }
    }

    fun remove(context: Context) { job?.cancel(); dir(context).deleteRecursively(); state.value = State.Missing }

    /** Goes on where an earlier download stopped. */
    private fun fetch(p: Part, dir: File, onBytes: (Long) -> Unit) {
        val target = File(dir, p.name)
        if (target.length() == p.bytes) return
        val part = File(dir, p.name + ".part")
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
        val hash = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { i -> val b = ByteArray(128 * 1024); while (true) { val n = i.read(b); if (n < 0) break; hash.update(b, 0, n) } }
        if (part.length() != p.bytes || hash.digest().joinToString("") { "%02x".format(it) } != p.sha) { part.delete(); throw java.io.IOException("The file came damaged. Try again.") }
        if (!part.renameTo(target)) throw java.io.IOException("The file could not be saved.")
    }
}
