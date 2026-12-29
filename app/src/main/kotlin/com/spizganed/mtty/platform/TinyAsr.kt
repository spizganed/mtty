package com.spizganed.mtty.platform

import android.content.Context
import android.os.Process
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.spizganed.mtty.App
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

/** JNI bridge to libmtty-tinyasr.so (tinyasr + tinylid). */
internal object TinyAsrNative {
    @Volatile private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                System.loadLibrary("mtty-tinyasr")
                loaded = true
            }
        }
    }

    @JvmStatic external fun pinBigCores(): Int
    @JvmStatic external fun loadModel(asrPath: String, vadPath: String): Long
    @JvmStatic external fun freeModel(modelPtr: Long)
    @JvmStatic external fun sessionNew(modelPtr: Long, lang: String): Long
    @JvmStatic external fun sessionPush(sessionPtr: Long, pcm: FloatArray, len: Int): String?
    @JvmStatic external fun sessionFinish(sessionPtr: Long): String?
    @JvmStatic external fun sessionFree(sessionPtr: Long)
    @JvmStatic external fun loadLid(lidPath: String, vadPath: String): Long
    @JvmStatic external fun freeLid(lidPtr: Long)
    @JvmStatic external fun lidDetect(lidPtr: Long, pcm: FloatArray, len: Int, candidates: String): String?
}

/**
 * Pure parser for tinyasr JSON event arrays (commit, partial, eou).
 * Keeps committed words across streaming pushes until end-of-turn or finish.
 */
internal class TinyAsrTranscript {
    private val committed = StringBuilder()
    var inLine = false
        private set
    private var openEmpty = true

    data class Update(val started: Boolean, val words: String?, val line: String?)

    fun apply(json: String?, finish: Boolean = false): Update {
        if (json.isNullOrBlank()) {
            return if (finish) flush() else Update(false, null, null)
        }
        val arr = runCatching { JSONArray(json) }.getOrNull()
            ?: return if (finish) flush() else Update(false, null, null)
        var started = false
        var live: String? = null
        var eouEnd = false
        for (i in 0 until arr.length()) {
            val ev = arr.optJSONObject(i) ?: continue
            when (ev.optString("type")) {
                "commit" -> {
                    val w = ev.optJSONArray("words")
                    if (w != null && w.length() > 0) {
                        if (!inLine) { inLine = true; started = true }
                        appendWords(committed, w)
                        live = committed.toString()
                    }
                }
                "partial" -> {
                    val open = ev.optJSONArray("open")
                    val tail = ev.optJSONArray("tail")
                    openEmpty = (open == null || open.length() == 0) && (tail == null || tail.length() == 0)
                    if (!openEmpty) {
                        if (!inLine) { inLine = true; started = true }
                        val sb = StringBuilder(committed)
                        if (open != null) appendWords(sb, open)
                        if (tail != null) appendWords(sb, tail)
                        live = sb.toString()
                    }
                }
                "eou" -> {
                    if (ev.optDouble("p", 0.0) > 0.5) eouEnd = true
                }
            }
        }
        if (finish) {
            val text = committed.toString().trim()
            reset()
            return Update(started, null, text)
        }
        if (eouEnd && committed.isNotEmpty() && openEmpty) {
            val text = committed.toString().trim()
            reset()
            return Update(started, null, text)
        }
        return Update(started, live?.trim()?.takeIf { it.isNotEmpty() }, null)
    }

    fun hasCommittedOnly() = committed.isNotEmpty() && openEmpty

    fun flush(): Update {
        val text = committed.toString().trim()
        reset()
        return Update(false, null, text)
    }

    fun reset() {
        committed.setLength(0)
        inLine = false
        openEmpty = true
    }

    companion object {
        internal fun appendWords(sb: StringBuilder, words: JSONArray) {
            for (i in 0 until words.length()) {
                val w = words.optJSONObject(i) ?: continue
                val text = w.optString("text")
                if (text.isEmpty()) continue
                val join = w.optBoolean("join", false)
                if (sb.isNotEmpty() && !join) sb.append(' ')
                sb.append(text)
            }
        }
    }
}

/**
 * TinyASR streaming recognizer (TelegramMessenger/TinyASR, GPL-3.0-or-later).
 * Same [SpeechRecognizerEngine] interface as [Parakeet]: [feed] never blocks the audio thread.
 */
internal class TinyAsr(context: Context, private val lang: String, private val heard: Heard) : SpeechRecognizerEngine {
    private val pack = packFor(lang) ?: error("Unknown language: $lang")
    private val handle = takeModel(context, pack)
    private val lock = Object()
    private val queue = ArrayDeque<FloatArray>()
    private var live = true
    private var cutting = false

    private val worker = Thread(::run, "mtty-tinyasr").apply { isDaemon = true; start() }

    override fun feed(frame: FloatArray) = synchronized(lock) {
        if (!live) return@synchronized
        queue.addLast(frame)
        lock.notifyAll()
    }

    override fun cut() = synchronized(lock) {
        if (!live) return@synchronized
        cutting = true
        lock.notifyAll()
    }

    override fun close() = synchronized(lock) {
        live = false
        lock.notifyAll()
    }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        TinyAsrNative.pinBigCores()
        var session = 0L
        val transcript = TinyAsrTranscript()
        var quietAfterCommit = 0
        try {
            session = TinyAsrNative.sessionNew(handle.ptr, lang)
            val batch = ArrayList<FloatArray>(16)
            while (true) {
                val doCut: Boolean
                synchronized(lock) {
                    while (live && queue.isEmpty() && !cutting) lock.wait()
                    if (!live) return
                    while (queue.isNotEmpty()) batch.add(queue.removeFirst())
                    doCut = cutting
                    cutting = false
                }
                if (batch.isNotEmpty()) {
                    val total = batch.sumOf { it.size }
                    val pcm = FloatArray(total)
                    var off = 0
                    for (f in batch) { f.copyInto(pcm, off); off += f.size }
                    batch.clear()
                    val json = TinyAsrNative.sessionPush(session, pcm, total)
                    val u = transcript.apply(json)
                    if (u.started) heard.onStart()
                    if (u.line != null) {
                        quietAfterCommit = 0
                        heard.onLine(u.line)
                    } else {
                        if (u.words != null) { quietAfterCommit = 0; heard.onWords(u.words) }
                        else if (transcript.hasCommittedOnly()) {
                            quietAfterCommit += total
                            if (quietAfterCommit >= QUIET_FLUSH_SAMPLES) {
                                quietAfterCommit = 0
                                heard.onLine(transcript.flush().line.orEmpty())
                            }
                        }
                    }
                }
                if (doCut) {
                    val fin = TinyAsrNative.sessionFinish(session)
                    val u = transcript.apply(fin, finish = true)
                    quietAfterCommit = 0
                    heard.onLine(u.line.orEmpty())
                    TinyAsrNative.sessionFree(session)
                    session = 0L // sessionNew can throw: never free the old one twice
                    session = TinyAsrNative.sessionNew(handle.ptr, lang)
                }
            }
        } catch (e: Throwable) {
            heard.onFail("Voice recognition error.", e)
        } finally {
            if (session != 0L) runCatching { TinyAsrNative.sessionFree(session) }
            giveBackModel(handle)
        }
    }

    /** Pack metadata: one .tzf.gz file on Hugging Face covers one or more languages. */
    data class Pack(
        val id: String,
        val file: String,
        val bytes: Long,
        val sha: String,
        val languages: List<Lang>,
    ) {
        val megabytes: Int get() = ((bytes + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)
        val url: String get() = HF_BASE + file
    }

    data class Lang(val code: String, val nativeName: String, val search: String)

    sealed interface DownloadState {
        data object Idle : DownloadState
        data class Loading(val id: String, val part: Float) : DownloadState
        data class Failed(val id: String, val why: String) : DownloadState
    }

    internal class ModelHandle(val packId: String, val ptr: Long)

    companion object {
        private const val QUIET_FLUSH_SAMPLES = Ears.RATE / 2 // 500 ms of silence after a commit with no open words
        const val HF_COMMIT = "fd84d0d9d53869464859e521b7e783ddae89f056"
        private const val HF_BASE = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/$HF_COMMIT/models/"
        const val LID_ID = "tinylid"
        private const val LID_FILE = "tinylid.bin.gz"
        const val LID_BYTES = 3_877_996L
        internal const val LID_SHA = "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876"
        val lidMegabytes: Int = ((LID_BYTES + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)

        /** All TinyASR language packs (excluding English, which stays on Parakeet). Pinned sizes and SHA-256 at [HF_COMMIT]. */
        val packs: List<Pack> = listOf(
            Pack("fr-de", "fr-de.tzf.gz", 32_274_593L, "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226", listOf(
                Lang("de", "Deutsch", "German"),
                Lang("fr", "Français", "French"),
            )),
            Pack("en-es-it-pt", "en-es-it-pt.tzf.gz", 32_201_841L, "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20", listOf(
                Lang("es", "Español", "Spanish"),
                Lang("it", "Italiano", "Italian"),
                Lang("pt", "Português", "Portuguese"),
            )),
            Pack("en-ru-uk", "en-ru-uk.tzf.gz", 33_400_935L, "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53", listOf(
                Lang("ru", "Русский", "Russian"),
                Lang("uk", "Українська", "Ukrainian"),
            )),
            Pack("zh", "zh.tzf.gz", 37_248_428L, "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59", listOf(
                Lang("zh-Hans", "中文（简体）", "Chinese Simplified Mandarin"),
                Lang("zh-Hant", "中文（繁體）", "Chinese Traditional Mandarin"),
            )),
            Pack("yue", "yue.tzf.gz", 39_728_127L, "8e7cce5aed5c546930259bb7f0eb5073b72194c2a403775b5b30e00c32fec29e", listOf(
                Lang("yue", "粵語", "Cantonese"),
            )),
            Pack("ja", "ja.tzf.gz", 38_764_152L, "a45ae9ceefd835f445129186d305162ee40a2c7603b2c8bd762e4a51cbb303d7", listOf(
                Lang("ja", "日本語", "Japanese"),
            )),
            Pack("ko", "ko.tzf.gz", 37_771_646L, "90628502ceb88b0d06f7d47a0d01f2a2c5be7ff5df940050c8a58837396a24f0", listOf(
                Lang("ko", "한국어", "Korean"),
            )),
            Pack("ar", "ar.tzf.gz", 31_288_180L, "ab77dcb6a17fd2b4b0d0ecf1534f6b1147ab28dbabcd6e5a4c4340bdd5eeb4e3", listOf(
                Lang("ar", "العربية", "Arabic"),
            )),
            Pack("hi-mr-ur", "hi-mr-ur.tzf.gz", 31_845_582L, "e3e961db0dfb0fc7508b70015280a1e7aae97d5a458840ca08b7d475e59a94ed", listOf(
                Lang("hi", "हिन्दी", "Hindi"),
                Lang("mr", "मराठी", "Marathi"),
                Lang("ur", "اردو", "Urdu"),
            )),
            Pack("tr-az", "tr-az.tzf.gz", 31_313_496L, "8c24de3262e4615cb0734a32be7ebf9e48eaddf60d9a9bfd4f95d16bb0691a78", listOf(
                Lang("tr", "Türkçe", "Turkish"),
                Lang("az", "Azərbaycan", "Azerbaijani"),
            )),
            Pack("pl-cs-sk", "pl-cs-sk.tzf.gz", 31_813_763L, "66ecf9a7b787e9dc77e8b1eb56357e38f309101ea8c531825b34961f8da891fd", listOf(
                Lang("pl", "Polski", "Polish"),
                Lang("cs", "Čeština", "Czech"),
                Lang("sk", "Slovenčina", "Slovak"),
            )),
            Pack("nl-sv-no-da-is-af", "nl-sv-no-da-is-af.tzf.gz", 38_278_216L, "f3953e13b986071c11fc333ae6d9ca973fc0a67e9364fb5203e4ac7082e8d234", listOf(
                Lang("nl", "Nederlands", "Dutch"),
                Lang("sv", "Svenska", "Swedish"),
                Lang("no-Bokmål", "Norsk bokmål", "Norwegian Bokmal"),
                Lang("no-Nynorsk", "Norsk nynorsk", "Norwegian Nynorsk"),
                Lang("da", "Dansk", "Danish"),
                Lang("is", "Íslenska", "Icelandic"),
                Lang("af", "Afrikaans", "Afrikaans"),
            )),
            Pack("id-ms", "id-ms.tzf.gz", 31_307_736L, "5f4dc3a9a59b4ffbac3dfcef3cbd487c1859cb3967f38c1400e7a85230ae7eac", listOf(
                Lang("id", "Bahasa Indonesia", "Indonesian"),
                Lang("ms", "Bahasa Melayu", "Malay"),
            )),
            Pack("vi", "vi.tzf.gz", 36_794_068L, "57435cb0ccc03aabd571b15fe550dcb5474f7abc75d4e7f541aaa7d5cf6d25fe", listOf(
                Lang("vi", "Tiếng Việt", "Vietnamese"),
            )),
            Pack("th-lo", "th-lo.tzf.gz", 36_804_870L, "0293cfe94a3a344c308365e348570427d6436f7bcc737da961d69eedc4c2b7d8", listOf(
                Lang("th", "ไทย", "Thai"),
                Lang("lo", "ລາວ", "Lao"),
            )),
            Pack("fa", "fa.tzf.gz", 35_815_690L, "88dce8f9af55e337f325834222808017fe5764a35e5a8ac52375b4779808e71f", listOf(
                Lang("fa", "فارسی", "Persian Farsi"),
            )),
            Pack("he", "he.tzf.gz", 37_799_563L, "dcda824d137c690816796803af6dfccaab82beb3a1d9387e446803b12aa2d365", listOf(
                Lang("he", "עברית", "Hebrew"),
            )),
            Pack("el", "el.tzf.gz", 35_845_004L, "d3f8672c1908d2bcc34c92ee33b32ea89deea0c0e94559b923d5b4a7f3cc2361", listOf(
                Lang("el", "Ελληνικά", "Greek"),
            )),
            Pack("hu-fi-et", "hu-fi-et.tzf.gz", 37_774_766L, "1a9748a89206e1dd0d34111d36e9c26e6ce81118da9258287601adcaaebca353", listOf(
                Lang("hu", "Magyar", "Hungarian"),
                Lang("fi", "Suomi", "Finnish"),
                Lang("et", "Eesti", "Estonian"),
            )),
            Pack("ro-sq", "ro-sq.tzf.gz", 36_809_390L, "3ded1e7a2330cf38ebabbf1521d90f91ab6f3c32fbf01be009910fc190546d91", listOf(
                Lang("ro", "Română", "Romanian"),
                Lang("sq", "Shqip", "Albanian"),
            )),
            Pack("bg-sr-hr-bs-sl-mk", "bg-sr-hr-bs-sl-mk.tzf.gz", 36_792_910L, "5a0818f88129b4ca15a6e5684901329a056661d9b8b8025d69ac8bb242d9d189", listOf(
                Lang("bg", "Български", "Bulgarian"),
                Lang("sr", "Српски", "Serbian Cyrillic"),
                Lang("sr_latn", "Srpski", "Serbian Latin"),
                Lang("hr", "Hrvatski", "Croatian"),
                Lang("bs", "Bosanski", "Bosnian"),
                Lang("sl", "Slovenščina", "Slovenian"),
                Lang("mk", "Македонски", "Macedonian"),
            )),
            Pack("lt-lv", "lt-lv.tzf.gz", 36_807_639L, "908d833e27a77289c20ff114b9567e45836d33eb7b79af037df649906b7d6991", listOf(
                Lang("lt", "Lietuvių", "Lithuanian"),
                Lang("lv", "Latviešu", "Latvian"),
            )),
            Pack("be", "be.tzf.gz", 36_771_925L, "550c75a2e67f7d9a8f9a294a30d174ea3d4e6823035ce7905581f034c406f744", listOf(
                Lang("be", "Беларуская", "Belarusian"),
            )),
            Pack("ka-hy", "ka-hy.tzf.gz", 36_813_389L, "28977ea8f4dae34968e1bc8f717dc8c34773fdbad97e5991c4fa369e22e5d73b", listOf(
                Lang("ka", "ქართული", "Georgian"),
                Lang("hy", "Հայերեն", "Armenian"),
            )),
            Pack("kk-ky", "kk-ky.tzf.gz", 37_766_858L, "9af0bc3bb49824d7c5e02a9f81118b19d5d8984af75479a8ab18e8e0ccc7bd12", listOf(
                Lang("kk", "Қазақша", "Kazakh"),
                Lang("ky", "Кыргызча", "Kyrgyz"),
            )),
            Pack("uz", "uz.tzf.gz", 34_192_838L, "28593eb4d94907077162a508c3953913e25ee1ae7e1c49888812e86e4a955546", listOf(
                Lang("uz-Latn", "Oʻzbekcha", "Uzbek Latin"),
                Lang("uz-Cyrl", "Ўзбекча", "Uzbek Cyrillic"),
            )),
            Pack("tg", "tg.tzf.gz", 36_742_394L, "362f72d70df36b7c7dfeb78b440165d2c3035468dcb39eed0997aa371ebe2f69", listOf(
                Lang("tg", "Тоҷикӣ", "Tajik"),
            )),
            Pack("tk", "tk.tzf.gz", 36_778_359L, "17c8a03f92f6a80f3d20536fea81b685b8fe801f7b2226c767cf0f27fb27c967", listOf(
                Lang("tk", "Türkmençe", "Turkmen"),
            )),
            Pack("tt-ba", "tt-ba.tzf.gz", 37_754_681L, "3417ec872ce7cd9fff0935534a01d788d05b66d5c3e1b6c84f2b46d020442052", listOf(
                Lang("tt", "Татарча", "Tatar"),
                Lang("ba", "Башҡортса", "Bashkir"),
            )),
            Pack("mn", "mn.tzf.gz", 36_715_471L, "4ad0c074a4996f2e7de27a96504b5967fb53dc218b1c701c7c7b34d87f50f295", listOf(
                Lang("mn", "Монгол", "Mongolian"),
            )),
            Pack("ku", "ku.tzf.gz", 36_787_158L, "142e1985f19571e75761fecd7d40d27d67f6c21090e4245cdebbb28205b08ae8", listOf(
                Lang("ku-Kurmanji", "Kurmancî", "Kurdish Kurmanji"),
                Lang("ku-Sorani", "سۆرانی", "Kurdish Sorani"),
            )),
            Pack("bn", "bn.tzf.gz", 35_834_382L, "acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791", listOf(
                Lang("bn", "বাংলা", "Bengali"),
            )),
            Pack("gu-bn-pa-si-or-as", "gu-bn-pa-si-or-as.tzf.gz", 38_290_793L, "5199fb8981ed019731d7baa1b078043607814b9c10ee76f0ef741a4583d9c83d", listOf(
                Lang("gu", "ગુજરાતી", "Gujarati"),
                Lang("pa", "ਪੰਜਾਬੀ", "Punjabi"),
                Lang("si", "සිංහල", "Sinhala"),
                Lang("or", "ଓଡ଼ିଆ", "Odia"),
                Lang("as", "অসমীয়া", "Assamese"),
            )),
            Pack("ta-te-kn-ml", "ta-te-kn-ml.tzf.gz", 38_749_394L, "650a602c38c3472f0edc7aed79419fa059dc1b8887dc2e49e2333503add04853", listOf(
                Lang("ta", "தமிழ்", "Tamil"),
                Lang("te", "తెలుగు", "Telugu"),
                Lang("kn", "ಕನ್ನಡ", "Kannada"),
                Lang("ml", "മലയാളം", "Malayalam"),
            )),
            Pack("en-km", "en-km.tzf.gz", 30_127_841L, "3c967ecf85208ef859f8610084df306b844f01a82f072aeda1413f960774d590", listOf(
                Lang("km", "ភាសាខ្មែរ", "Khmer"),
            )),
            Pack("my", "my.tzf.gz", 35_838_550L, "d0deec7b8c745e5f66424c3b98e745d300b0c5f881372a040216dfcbdffda7ce", listOf(
                Lang("my", "မြန်မာ", "Burmese Myanmar"),
            )),
            Pack("en-fa", "en-fa.tzf.gz", 30_111_631L, "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411", listOf(
                Lang("fa", "فارسی", "Persian Farsi"),
            )),
            Pack("am", "am.tzf.gz", 36_730_123L, "51a75b6df8bdc1b1d220015c5a9849499dfe63b8e1c59b7e9d4fa5777f6bb827", listOf(
                Lang("am", "አማርኛ", "Amharic"),
            )),
        )

        val languages: List<Lang> = packs.flatMap { it.languages }
        private val langToPack: Map<String, Pack> = buildMap {
            for (p in packs) for (l in p.languages) put(l.code, p)
        }
        private val langMap: Map<String, Lang> = languages.associateBy { it.code }

        fun packFor(code: String): Pack? = langToPack[code]
        fun languageByCode(code: String): Lang? = langMap[code]

        fun dir(context: Context) = File(context.filesDir, "speech/tinyasr")
        fun packFile(context: Context, packId: String) = File(dir(context), "$packId.tzf")
        fun lidFile(context: Context) = File(dir(context), "$LID_ID.bin")

        fun isPackInstalled(context: Context, packId: String) = packFile(context, packId).length() > 0L
        fun isLanguageInstalled(context: Context, code: String) = packFor(code)?.let { isPackInstalled(context, it.id) } ?: false
        fun isLidInstalled(context: Context) = lidFile(context).length() > 0L

        fun installedPacks(context: Context): List<Pack> = packs.filter { isPackInstalled(context, it.id) }
        fun installedLanguages(context: Context): List<String> = buildList {
            add(Stt.ENGLISH)
            for (p in installedPacks(context)) for (l in p.languages) add(l.code)
        }
        /** Automatic detection needs at least one installed TinyASR pack alongside English, plus tinylid.bin. */
        fun hasExtraPacks(context: Context) = installedPacks(context).isNotEmpty()
        fun canAuto(context: Context) = hasExtraPacks(context) && isLidInstalled(context)

        val downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
        val installedTick = MutableStateFlow(0)
        private var dlJob: Job? = null

        fun downloadPack(app: App, pack: Pack, selectLang: String? = null) {
            if (dlJob?.isActive == true) return
            downloadState.value = DownloadState.Loading(pack.id, 0f)
            dlJob = app.scope.launch(Dispatchers.IO) {
                try {
                    val d = dir(app).apply { mkdirs() }
                    val part = SpeechModel.Part(pack.file, pack.bytes, pack.sha, pack.url)
                    SpeechModel.fetch(part, d, forceReplace = false) { done ->
                        downloadState.value = DownloadState.Loading(pack.id, (done.toFloat() / pack.bytes).coerceIn(0f, 0.95f))
                    }
                    gunzipAtomic(File(d, pack.file), packFile(app, pack.id))
                    if (selectLang != null) Stt.setLanguage(app, selectLang)
                    installedTick.value++
                    downloadState.value = DownloadState.Idle
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w("TinyAsr", "download ${pack.id}", e)
                    val why = if (e is SpeechModel.UserError) e.message!! else "The download stopped. Check the internet and try again."
                    downloadState.value = DownloadState.Failed(pack.id, why)
                }
            }
        }

        fun downloadLid(app: App, selectAuto: Boolean = false) {
            if (dlJob?.isActive == true) return
            downloadState.value = DownloadState.Loading(LID_ID, 0f)
            dlJob = app.scope.launch(Dispatchers.IO) {
                try {
                    val d = dir(app).apply { mkdirs() }
                    val part = SpeechModel.Part(LID_FILE, LID_BYTES, LID_SHA, HF_BASE + LID_FILE)
                    SpeechModel.fetch(part, d, forceReplace = false) { done ->
                        downloadState.value = DownloadState.Loading(LID_ID, (done.toFloat() / LID_BYTES).coerceIn(0f, 0.95f))
                    }
                    gunzipAtomic(File(d, LID_FILE), lidFile(app))
                    if (selectAuto && hasExtraPacks(app)) Stt.setLanguage(app, Stt.AUTO)
                    installedTick.value++
                    downloadState.value = DownloadState.Idle
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w("TinyAsr", "download tinylid", e)
                    val why = if (e is SpeechModel.UserError) e.message!! else "The download stopped. Check the internet and try again."
                    downloadState.value = DownloadState.Failed(LID_ID, why)
                }
            }
        }

        fun deletePack(context: Context, pack: Pack) {
            dropModel(pack.id)
            packFile(context, pack.id).delete()
            File(dir(context), pack.file).delete()
            File(dir(context), pack.file + ".part").delete()
            val cur = Stt.languageFlow(context).value
            if (cur != null && packFor(cur)?.id == pack.id) Stt.setLanguage(context, Stt.ENGLISH)
            if (cur == Stt.AUTO && !hasExtraPacks(context)) Stt.setLanguage(context, Stt.ENGLISH)
            installedTick.value++
        }

        fun deleteLid(context: Context) {
            lidModel.drop()
            lidFile(context).delete()
            File(dir(context), LID_FILE).delete()
            File(dir(context), LID_FILE + ".part").delete()
            if (Stt.languageFlow(context).value == Stt.AUTO) Stt.setLanguage(context, Stt.ENGLISH)
            installedTick.value++
        }

        fun onAllRemoved(context: Context) {
            dlJob?.cancel(); dlJob = null
            releaseIfIdle()
            Stt.setLanguage(context, Stt.ENGLISH)
            downloadState.value = DownloadState.Idle
            installedTick.value++
        }

        internal fun gunzipAtomic(gz: File, target: File) {
            val tmp = File(target.parentFile, target.name + ".tmp")
            try {
                GZIPInputStream(FileInputStream(gz)).use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                if (target.exists() && !target.delete()) throw SpeechModel.UserError("The old file could not be replaced.")
                if (!tmp.renameTo(target)) throw SpeechModel.UserError("The file could not be saved.")
                gz.delete()
            } catch (e: Exception) {
                tmp.delete()
                throw e
            }
        }

        // Keep at most one loaded TinyASR pack in RAM at a time to stay light on memory.
        private val cacheLock = Object()
        private var cached: ModelHandle? = null
        private var cachedUsers = 0

        internal fun takeModel(context: Context, pack: Pack): ModelHandle = synchronized(cacheLock) {
            val cur = cached
            if (cur != null && cur.packId == pack.id) {
                cachedUsers++
                return cur
            }
            if (cur != null && cachedUsers == 0) {
                runCatching { TinyAsrNative.freeModel(cur.ptr) }
                cached = null
            }
            TinyAsrNative.ensureLoaded()
            val ptr = TinyAsrNative.loadModel(packFile(context, pack.id).path, SpeechModel.file(context, "silero_vad_v5.onnx"))
            val h = ModelHandle(pack.id, ptr)
            if (cached == null) { cached = h; cachedUsers = 1 }
            return h
        }

        internal fun giveBackModel(h: ModelHandle) = synchronized(cacheLock) {
            if (cached === h) {
                cachedUsers = (cachedUsers - 1).coerceAtLeast(0)
            } else {
                runCatching { TinyAsrNative.freeModel(h.ptr) }
            }
        }

        private fun dropModel(packId: String) = synchronized(cacheLock) {
            val cur = cached
            if (cur != null && cur.packId == packId && cachedUsers == 0) {
                runCatching { TinyAsrNative.freeModel(cur.ptr) }
                cached = null
            }
        }

        internal val lidModel = SharedModel({ context ->
            TinyAsrNative.ensureLoaded()
            TinyAsrNative.loadLid(lidFile(context).path, SpeechModel.file(context, "silero_vad_v5.onnx"))
        }, { ptr -> runCatching { TinyAsrNative.freeLid(ptr) } })

        fun releaseIfIdle() {
            synchronized(cacheLock) {
                val cur = cached
                if (cur != null && cachedUsers == 0) {
                    runCatching { TinyAsrNative.freeModel(cur.ptr) }
                    cached = null
                }
            }
            lidModel.drop()
        }
    }
}

/**
 * Automatic language recognizer: buffers the start of speech, runs tinylid over installed packs
 * (plus English), and delegates the turn to [Parakeet] or [TinyAsr].
 */
internal class AutoRecognizer(private val context: Context, private val heard: Heard) : SpeechRecognizerEngine {
    private val lidPtr = TinyAsr.lidModel.take(context)
    private val vad = try {
        Vad(null, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = SpeechModel.file(context, "silero_vad_v5.onnx"), windowSize = FRAME), sampleRate = Ears.RATE, numThreads = 1))
    } catch (e: Throwable) { TinyAsr.lidModel.giveBack(); throw e }
    private val window = FloatArray(CONTEXT + FRAME)
    private val edges = SpeechEdges()
    private val lock = Object()
    private val preRoll = ArrayDeque<FloatArray>()
    private val probe = ArrayList<FloatArray>()
    private var delegate: SpeechRecognizerEngine? = null
    private var detecting = false
    private var pendingCut = false
    private var closed = false

    private val forward = object : Heard {
        override fun onStart() {}
        override fun onWords(words: String) = heard.onWords(words)
        override fun onLine(words: String) {
            synchronized(lock) {
                delegate?.close()
                delegate = null
                edges.reset()
            }
            heard.onLine(words)
        }
        override fun onFail(why: String, e: Throwable?) = heard.onFail(why, e)
    }

    override fun feed(frame: FloatArray) {
        val active = synchronized(lock) { if (closed) return else delegate }
        if (active != null) { active.feed(frame); return }
        window.copyInto(window, 0, FRAME)
        frame.copyInto(window, CONTEXT)
        val edge = edges.feed(vad.compute(window))
        synchronized(lock) {
            if (closed) return
            val d = delegate
            if (d != null) { d.feed(frame); return }
            if (edge == SpeechEdges.Edge.START && probe.isEmpty()) {
                probe.addAll(preRoll)
                preRoll.clear()
                heard.onStart()
            }
            if (probe.isEmpty() && !edges.open) {
                if (preRoll.size >= BEFORE) preRoll.removeFirst()
                preRoll.addLast(frame)
                return
            }
            probe.add(frame)
            val samples = probe.size * FRAME
            if (!detecting && (samples >= DETECT_SAMPLES || edge == SpeechEdges.Edge.END)) {
                launchDetect(endNow = edge == SpeechEdges.Edge.END)
            }
        }
    }

    override fun cut() = synchronized(lock) {
        if (closed) return
        val d = delegate
        if (d != null) { d.cut(); return }
        if (probe.isEmpty()) {
            edges.reset()
            heard.onLine("")
            return
        }
        pendingCut = true
        if (!detecting) launchDetect(endNow = true)
    }

    override fun close() {
        val d: SpeechRecognizerEngine?
        val giveBackNow: Boolean
        synchronized(lock) {
            if (closed) return
            closed = true
            d = delegate
            delegate = null
            giveBackNow = !detecting
        }
        d?.close()
        vad.release()
        if (giveBackNow) TinyAsr.lidModel.giveBack()
    }

    private fun launchDetect(endNow: Boolean) {
        detecting = true
        val snapshot = ArrayList(probe)
        val cutAfter = endNow || pendingCut
        Thread({
            var giveBackAfter = false
            try {
                TinyAsrNative.pinBigCores()
                val total = snapshot.sumOf { it.size }
                val pcm = FloatArray(total)
                var off = 0
                for (f in snapshot) { f.copyInto(pcm, off); off += f.size }
                val candidates = TinyAsr.installedLanguages(context).joinToString(",")
                val picked = TinyAsrNative.lidDetect(lidPtr, pcm, total, candidates) ?: Stt.ENGLISH
                val engine: SpeechRecognizerEngine = when {
                    picked == Stt.ENGLISH || !TinyAsr.isLanguageInstalled(context, picked) -> Parakeet(context, forward)
                    else -> TinyAsr(context, picked, forward)
                }
                val extra: List<FloatArray>
                val doCut: Boolean
                synchronized(lock) {
                    detecting = false
                    if (closed) { giveBackAfter = true; engine.close(); return@Thread }
                    delegate = engine
                    extra = if (probe.size > snapshot.size) probe.subList(snapshot.size, probe.size).toList() else emptyList()
                    probe.clear()
                    doCut = cutAfter || pendingCut
                    pendingCut = false
                }
                for (f in snapshot) engine.feed(f)
                for (f in extra) engine.feed(f)
                if (doCut) engine.cut()
            } catch (e: Throwable) {
                synchronized(lock) {
                    detecting = false
                    probe.clear()
                    if (closed) giveBackAfter = true
                }
                heard.onFail("Voice recognition error.", e)
            } finally {
                if (giveBackAfter) TinyAsr.lidModel.giveBack()
            }
        }, "mtty-tinylid").apply { isDaemon = true; start() }
    }

    private companion object {
        private const val FRAME = 512
        private const val CONTEXT = 64
        private const val BEFORE = 16
        /** ~1.5 s of speech before running tinylid. */
        private const val DETECT_SAMPLES = Ears.RATE * 3 / 2
    }
}
