package com.spizganed.mtty.platform

import android.content.Context
import com.spizganed.mtty.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The speech models of voice mode: the recognizer of this build ([Stt], English) and the Doosha 48 kHz voice, whose newest version
 * comes from latest.json on Hugging Face.
 */
object SpeechModel {
    sealed interface State {
        data object Missing : State
        data class Loading(val part: Float) : State
        data object Ready : State
        data class Failed(val why: String) : State
    }

    data class VoiceRelease(
        val version: String,
        val file: String,
        val bytes: Long,
        val sha: String,
        val notes: String,
        val url: String,
    )

    internal class Part(val name: String, val bytes: Long, val sha: String, val url: String)

    private const val DOOSHA_BASE = "https://huggingface.co/spizganed/doosha/resolve/main/"
    private const val DOOSHA_FORMAT = "DSH4"
    private const val VOICE_APPROX_BYTES = 82_475_768L

    val recognizer = Stt.NAME
    val megabytes = ((Stt.parts.sumOf { it.bytes } + VOICE_APPROX_BYTES) / 1_000_000).toInt()

    /** What a download still has to bring, in MB. */
    fun missing(context: Context) = ((Stt.parts.filter { File(dir(context), it.name).length() != it.bytes }.sumOf { it.bytes } + if (voiceFile(context).length() > 1_000_000L) 0 else VOICE_APPROX_BYTES) / 1_000_000).toInt()

    val state = MutableStateFlow<State>(State.Missing)
    val voiceUpdate = MutableStateFlow<VoiceRelease?>(null)
    val voiceUpdating = MutableStateFlow<Float?>(null)
    val voiceVersion = MutableStateFlow<String?>(null)

    private var job: Job? = null
    private var updateJob: Job? = null
    private var lastCheckMs = 0L

    fun dir(context: Context) = File(context.filesDir, "speech/${Stt.FOLDER}")
    fun file(context: Context, name: String) = File(dir(context), name).path
    /** The folder has the name of the recognizer before Parakeet: the voice stays where phones have it. */
    private fun voiceDir(context: Context) = File(context.filesDir, "speech/moonshine-streaming-small-en")
    fun voiceFile(context: Context) = File(voiceDir(context), "model.bin")
    private fun voiceMetaFile(context: Context) = File(voiceDir(context), "voice_meta.json")

    private fun readVoiceMeta(context: Context): Pair<String, String>? = runCatching {
        val f = voiceMetaFile(context)
        if (!f.exists()) return null
        val j = JSONObject(f.readText())
        val v = j.optString("version")
        val s = j.optString("sha256")
        if (v.isNotEmpty() && s.isNotEmpty()) v to s else null
    }.getOrNull()

    private fun writeVoiceMeta(context: Context, rel: VoiceRelease) {
        val j = JSONObject().put("version", rel.version).put("sha256", rel.sha).put("bytes", rel.bytes)
        voiceMetaFile(context).writeText(j.toString())
        voiceVersion.value = rel.version
    }

    /** Looks at the files. Cheap: names and sizes only, the hash was checked at the download. */
    fun look(context: Context): Boolean {
        if (state.value is State.Loading) return false
        val sttOk = Stt.parts.all { File(dir(context), it.name).length() == it.bytes }
        val voiceOk = voiceFile(context).length() > 1_000_000L
        val ok = sttOk && voiceOk
        if (ok) {
            voiceVersion.value = readVoiceMeta(context)?.first
            state.value = State.Ready
            File(context.filesDir, "speech/moonshine-base-en").deleteRecursively() // the models of a version before 3.5.3
        } else if (state.value !is State.Failed) {
            state.value = State.Missing
        }
        return ok
    }

    private fun fetchLatestVoice(): VoiceRelease? = runCatching {
        val c = URL(DOOSHA_BASE + "latest.json").openConnection() as HttpURLConnection
        c.connectTimeout = 8_000; c.readTimeout = 8_000
        try {
            if (c.responseCode !in 200..299) return null
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if (j.optString("format") != DOOSHA_FORMAT) return null
            val version = j.optString("version")
            val file = j.optString("file")
            val bytes = j.optLong("bytes", 0L)
            val sha = j.optString("sha256")
            if (version.isEmpty() || file.isEmpty() || bytes <= 0L || sha.isEmpty()) return null
            VoiceRelease(version, file, bytes, sha, j.optString("notes"), DOOSHA_BASE + file)
        } finally { c.disconnect() }
    }.getOrNull()

    /** Checks Hugging Face latest.json in the background for a newer compatible Doosha voice. */
    fun checkVoiceUpdate(app: App, force: Boolean = false) {
        if (!look(app) || voiceUpdating.value != null) return
        val now = System.currentTimeMillis()
        if (!force && now - lastCheckMs < 10 * 60_000L) return
        lastCheckMs = now
        app.scope.launch(Dispatchers.IO) {
            val latest = fetchLatestVoice() ?: return@launch
            val installedSha = readVoiceMeta(app)?.second
            voiceUpdate.value = if (installedSha != latest.sha) latest else null
        }
    }

    internal class UserError(message: String) : java.io.IOException(message)

    fun download(app: App) {
        if (job?.isActive == true) return
        state.value = State.Loading(0f)
        job = app.scope.launch(Dispatchers.IO) {
            state.value = try {
                dir(app).mkdirs(); voiceDir(app).mkdirs()
                val latest = fetchLatestVoice()
                    ?: throw UserError("Could not check the latest voice model. Check the internet and try again.")
                val voicePart = Part("model.bin", latest.bytes, latest.sha, latest.url)
                val parts = Stt.parts + voicePart
                val all = parts.sumOf { it.bytes }
                var before = 0L
                for (p in parts) {
                    val forceReplace = p === voicePart && readVoiceMeta(app)?.second != latest.sha
                    fetch(p, if (p === voicePart) voiceDir(app) else dir(app), forceReplace) { state.value = State.Loading((before + it).toFloat() / all) }
                    before += p.bytes
                }
                writeVoiceMeta(app, latest)
                voiceUpdate.value = null
                // The recognizer before Parakeet (142 MB).
                voiceDir(app).listFiles { f -> f.extension == "ort" || f.name == "tokenizer.bin" || f.name == "streaming_config.json" }?.forEach { it.delete() }
                State.Ready
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Logs.w("Speech", "download", e)
                State.Failed(if (e is UserError) e.message!! else "The download stopped. Check the internet and try again.")
            }
        }
    }

    /** Downloads and swaps in the latest Doosha voice model in-place without the recognizer. */
    fun updateVoice(app: App) {
        if (updateJob?.isActive == true || job?.isActive == true) return
        voiceUpdating.value = 0f
        updateJob = app.scope.launch(Dispatchers.IO) {
            try {
                voiceDir(app).mkdirs()
                val latest = voiceUpdate.value ?: fetchLatestVoice()
                    ?: throw java.io.IOException("Could not reach Hugging Face.")
                val voicePart = Part("model.bin", latest.bytes, latest.sha, latest.url)
                fetch(voicePart, voiceDir(app), forceReplace = true) { voiceUpdating.value = (it.toFloat() / latest.bytes).coerceIn(0f, 1f) }
                writeVoiceMeta(app, latest)
                voiceUpdate.value = null
                VoiceMode.reloadVoice()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Logs.w("Speech", "updateVoice", e)
            } finally {
                voiceUpdating.value = null
            }
        }
    }

    fun remove(context: Context) {
        job?.cancel(); updateJob?.cancel()
        TinyAsr.onAllRemoved(context)
        File(context.filesDir, "speech").deleteRecursively()
        voiceUpdate.value = null; voiceUpdating.value = null; voiceVersion.value = null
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
