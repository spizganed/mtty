package com.spizganed.mtty

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

/** The web page port of Syncthing in the Linux system. Not 8384, the default of Syncthing. Each build has its own: both apps can run. */
const val SYNC_PORT = BuildConfig.SYNC_PORT

/** The SOCKS5 proxy of Tailscale in the Linux system. */
const val TS_SOCKS = BuildConfig.TS_SOCKS_PORT

/** The Syncthing release the app installs. The same version runs on the computers, so the database format fits. */
private const val SYNC_VERSION = "2.1.7"

/** The package manager of a distro. */

/**
 * A distro the app can install. [size] is the download in MB. Each image comes from the distro itself (docs/DISTROS.md).
 * [listed]: false for a distro that the app no longer offers; an installed one still shows, so the user can use or remove it.
 * Do not rename an entry: the name is the folder and the saved choice of an existing install.
 */
enum class Distro(val label: String, val line: String, val size: Int, val listed: Boolean = true) {
    Ubuntu("Ubuntu 26.04 LTS", "Stable, with 5 years of updates. The most guides.", 35),
    Debian("Debian 13", "Stable and slow to change.", 50),
    Fedora("Fedora 45", "New packages, a new release each 6 months.", 68),
    Arch("Arch Linux", "Rolling release: the newest packages, updated all the time.", 171),
    ;

    /** The key of its mark in Brands.kt. */
    val brand get() = name.lowercase()

    companion object {
        /** The pick for most people: stable, long support, the most guides. It comes first in each list. */
        val RECOMMENDED = Ubuntu
        /** The distros in the order of a list: the recommended one first. */
        val ordered get() = entries.sortedBy { it != RECOMMENDED }
    }
}

/** A desktop of the desktop module. It is a folder of files in the Linux system (see assets/desktops/README.txt). */
data class DesktopDef(val id: String, val label: String, val line: String, val sizeMb: Int, val probe: String)

/**
 * An optional module: a big install that the user picks at setup or later in Settings. The script is
 * assets/modules/<id>.sh (copied from mttyd/modules by setup/pack-mttyd.sh). [probe] is a path from the root of the
 * system that exists when the module is installed. [distros] lists the distro ids it supports.
 */
data class ModuleDef(val id: String, val label: String, val line: String, val sizeMb: Int, val probe: String, val distros: Set<Distro>)

val MODULES = listOf(
    ModuleDef(
        "android-builds", "Android app builds",
        "JDK 21, the Android command line tools, the SDK licenses and an aapt2 that runs on ARM. Build apps with gradlew. No Gradle is installed.",
        700, "root/android-sdk/cmdline-tools/latest/bin/sdkmanager", setOf(Distro.Debian, Distro.Ubuntu),
    ),
    ModuleDef(
        "agentadb", "agentADB",
        "ADB (Android Debug Bridge) is the tool that lets a program press buttons, read the screen and install apps on an Android phone. agentADB lets your agents test Android apps on this phone, on a second hidden screen, while you keep using it.",
        1, "root/.local/share/agentADB/bin/pp", Distro.entries.toSet(),
    ),
)

/** What [Userland.copyHome] copies. */
enum class CopyWhat { Everything, Projects, Logins }

/** One step of the install. [progress] is 0 to 1, or null when the step cannot measure it. */
data class Step(val name: String, val state: State = State.Waiting, val progress: Float? = null, val detail: String = "") {
    enum class State { Waiting, Running, Done, Failed }
}

/**
 * The Linux userland under fastroot: install (download, check, unpack, set up, packages, Claude Code) and mttyd.
 * The distro lives in files/<distro>; its /root is the user's home. Each finished step leaves a mark file, so a
 * new start after a failure goes on from the failed step.
 */
class Userland(private val context: Context) {
    private val files = context.filesDir
    private val nld = context.applicationInfo.nativeLibraryDir
    private val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)

    /** The installed distro, or null before the install ends. */
    val installed = MutableStateFlow(prefs.getString("distro", null)?.let { n -> Distro.entries.firstOrNull { it.name == n } })

    val steps = MutableStateFlow<List<Step>>(emptyList())
    val running = MutableStateFlow(false)
    /** The output of the install steps and of a module install, the last 200 lines: the app shows it in a small terminal ([LogBox]). */
    val log = MutableStateFlow<List<String>>(emptyList())
    private fun logLine(l: String) { log.value = (log.value + l).takeLast(200) }

    fun root(d: Distro) = File(files, d.name.lowercase())

    private fun mark(d: Distro, step: Int) = File(files, "${d.name.lowercase()}.step$step")

    /** True when every install step of [d] is done. */
    fun isInstalled(d: Distro) = mark(d, 3).exists()

    /** Makes [d] the system in use at the next start of the app. The caller stops everything and restarts the app. */
    fun use(d: Distro) {
        prefs.edit().putString("distro", d.name).commit()
    }

    /**
     * Deletes [d], which must not be in use. chmod first: a system can hold folders without write access.
     * Returns null when [d] is gone, or the error: a folder that rm could not delete keeps the system installed.
     */
    suspend fun remove(d: Distro): String? = withContext(Dispatchers.IO) {
        if (d == installed.value) return@withContext "${d.label} is in use. Use another system first."
        runCatching { ProcessBuilder("/system/bin/chmod", "-R", "u+rwX", root(d).path).start().waitFor() }
        val rm = runCatching { ProcessBuilder("/system/bin/rm", "-rf", root(d).path).redirectErrorStream(true).start() }.getOrElse { return@withContext "rm did not start: ${it.message}" }
        val out = rm.inputStream.bufferedReader().readText().trim()
        if (rm.waitFor() != 0 || root(d).exists()) return@withContext "Some files of ${d.label} could not be deleted" + (out.lineSequence().firstOrNull()?.let { ": $it" } ?: ".")
        for (i in 0..3 + MODULES.size) mark(d, i).delete() // steps 0..3, then one step for each module
        tarball(d).delete(); File(tarball(d).path + ".part").delete()
        null
    }

    /**
     * Copies a part of the home of [from] into the home of [to]: everything (the whole setup, but not ~/.cache),
     * the projects, or the agent logins and git settings. Programs installed with the package manager are not copied.
     * The copy runs in [from]; the target is bound in.
     * Existing files in [to] are replaced. Returns an error text, or null.
     */
    @Volatile private var copyProcess: Process? = null
    @Volatile private var copyCancelled = false

    /** Stops a running [copyHome]. The files that tar wrote stay. */
    fun cancelCopy() { copyProcess?.let { copyCancelled = true; killTree(it) } }

    /** Stops [p] and the programs under it: they do not end with it. */
    fun killTree(p: Process) {
        val pid = runCatching { p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p) }.getOrNull()
        fun children(parent: Int): List<Int> = runCatching {
            val q = ProcessBuilder("/system/bin/pgrep", "-P", parent.toString()).start()
            q.inputStream.bufferedReader().readLines().mapNotNull { it.trim().toIntOrNull() }.also { q.waitFor() }
        }.getOrDefault(emptyList())
        fun tree(parent: Int): List<Int> = children(parent).flatMap { listOf(it) + tree(it) }
        val all = pid?.let { tree(it) }.orEmpty()
        p.destroyForcibly()
        all.forEach { runCatching { android.os.Process.killProcess(it) } }
    }

    /**
     * Runs [command] with bash inside [d] and sends each output line to [onLine]. [started] gets the process,
     * so the caller can stop it. Returns the exit code, or -1 when the process did not start.
     */
    fun runIn(d: Distro, command: String, started: (Process) -> Unit = {}, onLine: (String) -> Unit): Int = runCatching {
        val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", command))).redirectErrorStream(true).start()
        started(p)
        p.inputStream.bufferedReader().forEachLine { onLine(it) }
        p.waitFor()
    }.getOrElse { onLine(it.message ?: it.toString()); -1 }

    suspend fun copyHome(from: Distro, to: Distro, what: CopyWhat, onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val parts = when (what) {
            CopyWhat.Logins -> ".claude .claude-* .claude.json .local/share/claude .local/bin/claude .codex .config/opencode .local/share/opencode .config/gh .config/glab-cli .gitconfig .ssh"
            CopyWhat.Projects -> "projects"
            // Every entry of the home folder (the loop below skips the caches: they are not part of a setup).
            CopyWhat.Everything -> ".[!.]* ..?* *"
        }
        // The token and the port of the running mttyd stay those of the target: the app holds them.
        val script = """
            what=${what.name}
            cd /root
            keep=/tmp/mtty-keep; mkdir -p ${'$'}keep
            for k in token mttyd.port; do
              if [ -e /mnt/mtty-to/.config/mtty/${'$'}k ]; then cp -p /mnt/mtty-to/.config/mtty/${'$'}k ${'$'}keep/; fi
            done
            set --
            for p in $parts; do
              case "${'$'}p" in .cache|.npm|.gradle) continue ;; esac
              if [ -e "${'$'}p" ] || [ -L "${'$'}p" ]; then
                case "${'$'}p" in -*) p="./${'$'}p" ;; esac
                set -- "${'$'}@" "${'$'}p"
              fi
            done
            echo "Copying: ${'$'}*"
            # --hard-dereference stores each hard link as a file, symlinks stay links. fastroot keeps a hard link as a symlink
            # to a hidden .l2s.* file (tools/fastroot/docs/GAPS.md): those helper files stay out.
            if [ ${'$'}# -gt 0 ]; then
              # tar exits 1 when a file changed while it read it (an agent writes): the copy is still good. 2 and more fail.
              { r=0; tar --hard-dereference --exclude='.l2s.*' -cvf - "${'$'}@" || r=${'$'}?; [ ${'$'}r -le 1 ]; } | tar -xpf - -C /mnt/mtty-to
            fi
            # Such a system can keep a hard link as a symlink to a hidden .l2s.* file with an absolute path. The tar above leaves the
            # .l2s files out, so such a link breaks in the target: store the content of the file in its place.
            if [ ${'$'}# -gt 0 ]; then
              find "${'$'}@" -type l -lname '*/.l2s.*' -print0 2>/dev/null | tar --null -T - -chf - | tar -xpf - -C /mnt/mtty-to || true
            fi
            # The session folders of Claude can be symlinks into a Syncthing folder. A part copy has no Syncthing folder: it copies
            # their current files, not the links. The whole setup brings the Syncthing folder, so the links stay links.
            if [ -d .claude/projects ] && [ "$what" != Everything ]; then
              { r=0; tar --exclude='.l2s.*' -chvf - .claude/projects || r=${'$'}?; [ ${'$'}r -le 1 ]; } | tar -xpf - -C /mnt/mtty-to
            fi
            for k in token mttyd.port; do
              if [ -e ${'$'}keep/${'$'}k ]; then cp -p ${'$'}keep/${'$'}k /mnt/mtty-to/.config/mtty/; fi
            done
            ${if (what == CopyWhat.Everything) """
            # The programs that the app installed from a release (they are not in the home folder): without them Syncthing and Tailscale do not start in the target.
            for f in syncthing tailscale tailscaled; do
              if [ -x /usr/local/bin/${'$'}f ]; then cp -p /usr/local/bin/${'$'}f /mnt/mtty-to-bin/${'$'}f; fi
            done""" else ""}
            echo Done
        """.trimIndent()
        runCatching {
            val p = nativeEnv(ProcessBuilder(linuxCmd(from, "/bin/bash", "-c", "set -e -o pipefail\n$script", extra = listOf("${root(to).path}/root:/mnt/mtty-to", "${root(to).path}/usr/local/bin:/mnt/mtty-to-bin"))))
                .redirectErrorStream(true).start()
            copyCancelled = false
            copyProcess = p
            var last = ""
            // tar -v prints one file name per line: the caller counts them and shows the last one.
            p.inputStream.bufferedReader().forEachLine { last = it; onLine(it) }
            val rc = p.waitFor()
            copyProcess = null
            when {
                copyCancelled -> { copyCancelled = false; "Cancelled. Some files are copied already." }
                rc != 0 -> last.ifBlank { "The copy failed." }
                else -> null
            }
        }.getOrElse { it.message ?: it.toString() }
    }

    /** Runs the install of [d]. Returns true when all steps are done. */
    suspend fun install(d: Distro, modules: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        val extra = MODULES.filter { it.id in modules && d in it.distros }
        val work = mutableListOf<Pair<String, (Int) -> Unit>>(
            "Download ${d.label}" to { i -> downloadAndUnpack(d, i) },
            "Unpack" to { i ->
                // A tarball that does not unpack is bad: delete it, so a retry downloads it again.
                try { unpack(d, i) } catch (e: Exception) { tarball(d).delete(); mark(d, 0).delete(); throw e }
                tarball(d).delete()
            },
            "Set up the package manager" to { i -> shell(i, d, setupScript(d)) },
            "Update the system, install bash, tmux, node, git, curl, gh, glab, fastfetch, python3 and tools for agents" to { i -> shell(i, d, packagesScript(d)) },
        )
        for (m in extra) work += "Optional: ${m.label}" to { i: Int -> shell(i, d, moduleScript(m)) }
        steps.value = work.mapIndexed { i, (name, _) -> Step(name, if (mark(d, i).exists()) Step.State.Done else Step.State.Waiting) }
        running.value = true
        log.value = emptyList()
        downloadDone = mark(d, 0).exists()
        stopUnpack = false
        try {
            for ((i, w) in work.withIndex()) {
                if (mark(d, i).exists()) continue
                update(i) { it.copy(state = Step.State.Running, progress = null, detail = "") }
                try {
                    w.second(i)
                } catch (e: Throwable) {
                    update(i) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }
                    return@withContext false
                }
                mark(d, i).createNewFile()
                update(i) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
            }
            // The first install is the one in use. A second one waits until the user picks it (Settings, Linux systems).
            if (installed.value == null) {
                prefs.edit().putString("distro", d.name).apply()
                installed.value = d
            }
            // Open Files apps list the new Linux system at once.
            notifySystemFilesRoots(context)
            true
        } finally {
            running.value = false
        }
    }

    /** The script of a module, from the assets. */
    private fun moduleScript(m: ModuleDef) = context.assets.open("modules/${m.id}.sh").bufferedReader().readText()

    /** True when the module [m] is installed in the Linux system in use. */
    fun moduleInstalled(m: ModuleDef): Boolean = installed.value?.let { File(root(it), m.probe).exists() } ?: false

    /** Runs the script of [m] in the Linux system. [onLine] gets the output; /tmp/mtty-module-install.log keeps all of it. Returns an error text, or null. */
    suspend fun installModule(m: ModuleDef, onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext "No Linux system is installed."
        if (d !in m.distros) return@withContext "${m.label} needs ${m.distros.joinToString(" or ") { it.label }}."
        runCatching {
            val file = File(root(d), "tmp/mtty-module-install.log").apply { parentFile?.mkdirs(); writeText("") }
            log.value = emptyList()
            val script = File(root(d), "tmp/mtty-module.sh").apply { writeText(moduleScript(m)) }
            val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/sh", "/tmp/mtty-module.sh"))).redirectErrorStream(true).start()
            var last = ""
            p.inputStream.bufferedReader().forEachLine { line ->
                file.appendText(line + "\n")
                line.substringAfterLast('\r').trim().takeIf { it.isNotEmpty() }?.let { last = it; logLine(it); onLine(it.take(120)) }
            }
            script.delete()
            if (p.waitFor() != 0) last.ifBlank { "The install failed." } + " (see the log)" else null
        }.getOrElse { it.message ?: it.toString() }
    }

    /** The end of the log of the last module install. */
    fun moduleLog(): String {
        val d = installed.value ?: return ""
        return File(root(d), "tmp/mtty-module-install.log").takeIf { it.isFile }?.readLines()?.takeLast(80)?.joinToString("\n").orEmpty()
    }

    private fun update(i: Int, f: (Step) -> Step) {
        steps.value = steps.value.toMutableList().also { it[i] = f(it[i]) }
    }

    private fun progress(i: Int, done: Long, total: Long, detail: String) =
        update(i) { it.copy(progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null, detail = detail) }

    // Download --------------------------------------------------------------------------------------------------

    // The unpack reads the tarball while the download still writes it.
    @Volatile private var downloadDone = false
    @Volatile private var stopUnpack = false
    @Volatile private var totalBytes = 0L

    /**
     * Step [i] is the download, step i + 1 the unpack. Both run at once: the unpack reads the .part file as it grows.
     * The signature check ends the download. If it fails, the unpack stops or its result is void.
     */
    private fun downloadAndUnpack(d: Distro, i: Int) {
        if (mark(d, i + 1).exists()) { download(d, i); return }
        var failure: Throwable? = null
        update(i + 1) { it.copy(state = Step.State.Running, progress = null, detail = "") }
        val t = Thread {
            try { unpack(d, i + 1) } catch (e: Throwable) { failure = e }
        }.also { it.start() }
        try {
            download(d, i)
            downloadDone = true
        } catch (e: Throwable) {
            stopUnpack = true
            t.join()
            throw e
        }
        t.join()
        failure?.let { e ->
            tarball(d).delete(); File(tarball(d).path + ".part").delete() // a retry downloads again
            update(i + 1) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }
            throw e
        }
        tarball(d).delete()
        mark(d, i + 1).createNewFile()
        update(i + 1) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
    }

    private fun download(d: Distro, i: Int) {
        when (d) {
            // The LXC image server (linuxcontainers.org) builds Arch arm64 each day: rootfs.tar.xz, about 170 MB, no kernel.
            // SHA256SUMS has a signature of the key "LXC pre-built images" (assets/lxc-images.gpg); the file must match its sum.
            Distro.Arch -> {
                val path = "os/ArchLinuxARM-aarch64-latest.tar.gz"
                val mirror = ARCH_MIRRORS.maxBy { speed("http://$it.mirror.archlinuxarm.org/$path") }
                prefs.edit().putString("archMirror", mirror).apply()
                lxcImage("archlinux", d, i)
            }
            // The official Docker image of Fedora (made by the Fedora project): one layer.
            Distro.Fedora -> dockerLayer("library/fedora", "45", d, i)
            Distro.Ubuntu -> {
                val base = "https://cdimage.ubuntu.com/ubuntu-base/releases/26.04.1/release"
                val name = "ubuntu-base-26.04.1-base-arm64.tar.gz"
                val sums = File(files, "ubuntu.sums").apply { writeBytes(request("$base/SHA256SUMS", emptyMap())) }
                check(sums, request("$base/SHA256SUMS.gpg", emptyMap()), "ubuntu-cdimage.gpg")
                val want = sums.readLines().firstOrNull { it.endsWith(name) }?.take(64) ?: error("$name is not in SHA256SUMS")
                sums.delete()
                val f = fetch("$base/$name", tarball(d), i)
                if (sha256(f) != want) { f.delete(); error("The Ubuntu download is damaged. Try again.") }
            }
            // Debian's official Docker rootfs has no signature of its own: HTTPS from GitHub is the check.
            Distro.Debian -> fetch(
                "https://github.com/debuerreotype/docker-debian-artifacts/raw/dist-arm64v8/trixie/oci/blobs/rootfs.tar.gz",
                tarball(d), i,
            )
        }
    }

    /**
     * Downloads the first layer of the arm64 image [repo]:[tag] from Docker Hub to the tarball of [d]. The sha256 of the
     * layer comes from the registry manifest. A second layer, if any, is small (os-release, a keyring) and is not needed.
     */
    private fun dockerLayer(repo: String, tag: String, d: Distro, i: Int) {
        val reg = "https://registry-1.docker.io/v2/$repo"
        val token = JSONObject(String(request("https://auth.docker.io/token?service=registry.docker.io&scope=repository:$repo:pull", emptyMap()))).getString("token")
        val auth = mapOf("Authorization" to "Bearer $token")
        fun manifest(ref: String, type: String) = JSONObject(String(request("$reg/manifests/$ref", auth + ("Accept" to type))))
        val index = manifest(tag, "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json")
        val entries = index.getJSONArray("manifests")
        val digest = (0 until entries.length()).map { entries.getJSONObject(it) }
            .first { it.optJSONObject("platform")?.optString("architecture") == "arm64" }.getString("digest")
        val layer = manifest(digest, "application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json")
            .getJSONArray("layers").getJSONObject(0).getString("digest")
        val f = fetch("$reg/blobs/$layer", tarball(d), i, auth)
        if (sha256(f) != layer.removePrefix("sha256:")) { f.delete(); error("The ${d.label} download is damaged. Try again.") }
    }

    /** Downloads the newest arm64 rootfs of [name] from the LXC image server to the tarball of [d], after the signature and sum checks. */
    private fun lxcImage(name: String, d: Distro, i: Int) {
        val host = "https://images.linuxcontainers.org"
        val dir = String(request("$host/meta/1.0/index-system", emptyMap())).lines()
            .firstOrNull { it.startsWith("$name;current;arm64;default;") }?.substringAfterLast(';') ?: error("The LXC server has no arm64 image of $name.")
        val sums = File(files, "$name.sums").apply { writeBytes(request("$host$dir" + "SHA256SUMS", emptyMap())) }
        check(sums, request("$host$dir" + "SHA256SUMS.asc", emptyMap()), "lxc-images.gpg")
        val want = sums.readLines().firstOrNull { it.endsWith(" rootfs.tar.xz") }?.take(64) ?: error("rootfs.tar.xz is not in SHA256SUMS")
        sums.delete()
        val f = fetch("$host${dir}rootfs.tar.xz", tarball(d), i)
        if (sha256(f) != want) { f.delete(); error("The ${d.label} download is damaged. Try again.") }
    }

    private fun tarball(d: Distro) = File(files, "${d.name.lowercase()}.tar.gz")

    /** The unpacked stream of the tarball of [d]: Arch comes as xz (the LXC image), the others as gzip. */
    private fun unzip(d: Distro, input: java.io.InputStream): java.io.InputStream =
        if (d == Distro.Arch) org.tukaani.xz.XZInputStream(java.io.BufferedInputStream(input, 1 shl 16)) else java.util.zip.GZIPInputStream(input, 1 shl 16)

    /** MB/s of a 1 MB request; 0 if the mirror fails. The order is right, the value is low (TCP slow start). */
    private fun speed(url: String): Double = runCatching {
        val t0 = System.nanoTime()
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000; readTimeout = 10000; setRequestProperty("Range", "bytes=0-1048575")
        }
        val n = c.inputStream.use { it.readBytes().size }
        n / ((System.nanoTime() - t0) / 1e9) / 1048576
    }.getOrDefault(0.0)

    private fun request(url: String, headers: Map<String, String>): ByteArray =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000 // no timeout would hang the install for ever
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }.inputStream.use { it.readBytes() }

    /** Downloads [url] to [f]. A .part file from a broken download resumes with HTTP Range. */
    private fun fetch(url: String, f: File, i: Int, headers: Map<String, String> = emptyMap()): File {
        if (f.exists()) { totalBytes = f.length(); return f }
        val part = File(f.path + ".part")
        val have = part.length()
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        // 416: the .part file is no good for a range (it is as long as the file, or longer). Start again at the next try.
        if (c.responseCode == 416) { part.delete(); error("The partial download did not fit. Try again.") }
        val append = c.responseCode == 206
        val total = c.contentLengthLong + if (append) have else 0
        var done = if (append) have else 0L
        totalBytes = total
        var shown = 0L
        c.inputStream.use { input ->
            FileOutputStream(part, append).use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    done += r
                    if (done - shown > 1 shl 20) {
                        shown = done
                        progress(i, done, total, "${done shr 20} of ${total shr 20} MB")
                    }
                }
            }
        }
        if (total > 0 && done != total) error("The download stopped at ${done shr 20} of ${total shr 20} MB. Try again.")
        part.renameTo(f)
        return f
    }

    private fun check(f: File, sig: ByteArray, key: String) {
        if (Pgp.verify(f, sig, context.assets.open(key).readBytes()) == null) {
            f.delete()
            error("The signature of ${f.name} is bad. The file is deleted. Try again.")
        }
    }

    private fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").run {
        f.inputStream().use { i -> val buf = ByteArray(1 shl 16); while (true) { val r = i.read(buf); if (r < 0) break; update(buf, 0, r) } }
        digest().joinToString("") { "%02x".format(it) }
    }

    // Unpack and run --------------------------------------------------------------------------------------------

    /** The native library folder in the library path: the programs of the APK (the X server) find their libraries there. */
    private fun nativeEnv(pb: ProcessBuilder) = pb.apply { environment()["LD_LIBRARY_PATH"] = nld }

    /** Reads the tarball of [d] as it grows. It ends when the download is done; it fails when the download stops. */
    private inner class TailStream(private val d: Distro) : java.io.InputStream() {
        private var file: java.io.FileInputStream? = null
        var pos = 0L

        private fun open(): java.io.FileInputStream {
            while (true) {
                if (stopUnpack) throw java.io.IOException("The download stopped.")
                for (f in listOf(tarball(d), File(tarball(d).path + ".part"))) {
                    try { return java.io.FileInputStream(f) } catch (_: java.io.IOException) { }
                }
                if (downloadDone) throw java.io.IOException("The download file is missing.")
                Thread.sleep(100)
            }
        }

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val f = file ?: open().also { file = it }
            while (true) {
                if (stopUnpack) throw java.io.IOException("The download stopped.")
                // Read the flag before the size: the size can only grow after it.
                val finished = downloadDone
                val avail = f.channel.size() - pos
                if (avail < 0) throw java.io.IOException("The download started again. Try again.") // the file got shorter
                if (avail > 0) {
                    val n = f.read(b, off, minOf(len.toLong(), avail).toInt())
                    if (n > 0) { pos += n; return n }
                } else if (finished) return -1
                Thread.sleep(50)
            }
        }

        override fun close() { file?.close() }
    }

    /** The tarball has no entry for "/" itself, so it keeps the 0700 of the host folder. A fake user needs x on "/": set 0755. */
    private fun fixRootMode(root: File) { android.system.Os.chmod(root.path, 493) }

    /** Unpacks the tarball with [TarExtract], with plain file calls of the app: no program of the system runs yet. */
    private fun unpack(d: Distro, i: Int) {
        val root = root(d)
        if (root.exists()) {
            // The tarballs have read-only folders: make them writable, then delete.
            root.walkTopDown().forEach { it.setWritable(true) }
            root.deleteRecursively()
        }
        root.mkdirs()
        // Arch: no kernel and no firmware, the system does not use them.
        val skip = if (d == Distro.Arch) listOf("boot", "usr/lib/firmware", "usr/lib/modules") else emptyList()
        var shown = 0L
        TailStream(d).use { tail ->
            unzip(d, tail).use { gz ->
                TarExtract.extract(gz, root, skip, owners = true) {
                    val now = System.nanoTime()
                    if (now - shown > 200_000_000L) { shown = now; progress(i, tail.pos, totalBytes, if (totalBytes > 0) "${tail.pos * 100 / totalBytes}%" else "") }
                }
            }
        }
        if (!File(root, "usr/bin/bash").exists()) error("The unpack failed. Free some space, then try again.")
        fixRootMode(root)
        // /tmp is 1777: without the sticky bit Claude Code turns cross-session messaging off and warns about it.
        File(root, "tmp").apply { mkdirs(); android.system.Os.chmod(path, 1023) }
        File(files, "shm").apply { mkdirs(); setWritable(true, false) }
        File(root, "etc/resolv.conf").apply { delete(); writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n") }
        File(root, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        for (f in listOf("etc/resolv.conf", "etc/hosts")) android.system.Os.chmod(File(root, f).path, 420) // 0644: every user reads them
        Owners.markModesKept(root)
    }

    /**
     * Android does not let an app read /proc/stat, loadavg, uptime and version. A program then breaks: node os.cpus() is empty,
     * and npm runs 0 install scripts at a time ("Exit handler never called"). So a bind puts a fake file there.
     * The files are written once for each start of the app. Map: the path in the guest to the file in the app folder.
     */
    private val fakeProc: Map<String, String> by lazy {
        val dir = File(files, "fakeproc").apply { mkdirs() }
        val cpus = Runtime.getRuntime().availableProcessors()
        val up = android.os.SystemClock.elapsedRealtime() / 1000
        val text = mapOf(
            "stat" to buildString {
                append("cpu  ${cpus * 100} 0 ${cpus * 100} ${cpus * 1000} 0 0 0 0 0 0\n")
                for (i in 0 until cpus) append("cpu$i 100 0 100 1000 0 0 0 0 0 0\n")
                append("intr 0\nctxt 0\nbtime ${System.currentTimeMillis() / 1000 - up}\nprocesses 1\nprocs_running 1\nprocs_blocked 0\nsoftirq 0\n")
            },
            "loadavg" to "0.10 0.10 0.10 1/100 1\n",
            "uptime" to "$up.00 ${up * cpus}.00\n",
            "version" to "Linux version ${System.getProperty("os.version")} (mtty) #1 SMP PREEMPT\n",
        )
        text.entries.associate { (name, body) -> File(dir, name).writeText(body); "/proc/$name" to File(dir, name).path }
    }

    private val env = listOf(
        "HOME=/root", "MTTY_PORT=${BuildConfig.MTTYD_PORT}", "TERM=xterm-256color", "LANG=C.UTF-8", "DEBIAN_FRONTEND=noninteractive",
        "PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
    )

    /**
     * "Agents can use phone storage": the shared Android storage (/sdcard, /storage) is in the Linux system only when the file `phone-storage`
     * is in the files folder. Off by default: a wrong agent command could delete the photos and files of the user. Android also checks
     * "All files access" at each read. Sessions start again after a change.
     */
    var phoneStorage: Boolean
        get() = File(files, "phone-storage").exists()
        set(v) { val f = File(files, "phone-storage"); if (v) f.createNewFile() else f.delete() }

    /**
     * "Quick reactions": the file `~/.config/mtty/reactions` in the Linux system. mttyd reads it when it starts a Claude Code window and
     * adds a few lines to the prompt (see REACT_NOTES in mttyd). It costs tokens, so it is off by default. New chats use a change.
     */
    var quickReactions: Boolean
        get() = installed.value?.let { File(root(it), "root/.config/mtty/reactions").exists() } ?: false
        set(v) {
            val f = File(root(installed.value ?: return), "root/.config/mtty/reactions")
            if (v) { f.parentFile?.mkdirs(); f.createNewFile() } else f.delete()
        }

    /** Settings, Appearance: agents may offer to make an icon for a project with none (the flag file that mttyd reads). */
    var projectIconOffer: Boolean
        get() = installed.value?.let { File(root(it), "root/.config/mtty/project-icons").exists() } ?: false
        set(v) {
            val f = File(root(installed.value ?: return), "root/.config/mtty/project-icons")
            if (v) { f.parentFile?.mkdirs(); f.createNewFile() } else f.delete()
        }

    /** The lines of `errors.log` of mttyd (a line starts with an ISO time), newest last. */
    fun errorLines(): List<String> = installed.value?.let { File(root(it), "root/.config/mtty/errors.log") }
        ?.takeIf { it.exists() }?.readLines()?.filter { it.length > 24 && it[4] == '-' }.orEmpty()

    /** The lines of the last [hours] hours. */
    fun recentErrors(hours: Int = 24): List<String> {
        val from = System.currentTimeMillis() - hours * 3_600_000L
        return errorLines().filter { runCatching { java.time.Instant.parse(it.substringBefore(' ')).toEpochMilli() >= from }.getOrDefault(false) }
    }

    /** The loader of a glibc system, relative to its root: Debian and Ubuntu, Fedora (usr/lib), or usr/lib64. */
    private fun loader(d: Distro) = listOf("usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1", "usr/lib/ld-linux-aarch64.so.1", "usr/lib64/ld-linux-aarch64.so.1")
        .firstOrNull { File(root(d), it).exists() }

    /**
     * The command line that runs [cmd] in [d] under fastroot (tools/fastroot, tools/fastroot/docs/ARCHITECTURE.md).
     * [extra] are "host:guest" folders. Every system of [Distro] is glibc, so it has a loader.
     */
    private fun linuxCmd(d: Distro, vararg cmd: String, extra: List<String> = emptyList()): List<String> {
        val ld = loader(d) ?: error("${d.label} has no glibc loader: the system is broken. Install it again.")
        val r = root(d).canonicalPath // the kernel shows /data/data/..., not /data/user/0/...: fastroot compares strings
        // The shim starts after ld.so has found the libraries of a program, so an absolute RUNPATH such as /usr/lib/aarch64-linux-gnu/libproxy
        // is not translated: the folders with libraries of their own are in the search path (after the main folders: they never shadow).
        // The main library folder: usr/lib/aarch64-linux-gnu (Debian, Ubuntu) or usr/lib64 (Fedora).
        val mains = listOf("usr/lib/aarch64-linux-gnu", "usr/lib64", "usr/lib").filter { File(r, it).isDirectory }.map { "$r/$it" }
        val sub = File(mains.first()).listFiles { f -> f.isDirectory && f.list { _, n -> n.startsWith("lib") && ".so" in n }?.isNotEmpty() == true }
            ?.map { it.path }?.sorted().orEmpty()
        val lib = (mains + sub).joinToString(":")
        val shim = "$nld/libfastroot.so"
        val binds = listOf("/dev/shm=${files.canonicalPath}/shm", "/dev/fd=/proc/self/fd",
            "/dev/stdin=/proc/self/fd/0", "/dev/stdout=/proc/self/fd/1", "/dev/stderr=/proc/self/fd/2")
            .plus(if (phoneStorage) listOf("/sdcard=/storage/emulated/0", "/storage=/storage") else emptyList())
            .plus(fakeProc.map { (guest, host) -> "$guest=$host" })
            .plus(extra.map { it.substringAfter(':') + "=" + File(it.substringBefore(':')).canonicalPath }).joinToString(";") // "host:guest"; the host path is canonical: the kernel shows canonical paths and fastroot compares strings
        return listOf("/system/bin/env", "-u", "LD_LIBRARY_PATH", "FR_ROOT=$r", "FR_SHIM=$shim", "FR_LIBPATH=$lib", "FR_BINDS=$binds",
            "FR_LAUNCH=$nld/libfastroot-launch.so", "FR_EXE=/usr/bin/env", "FR_LOG=${Logs.file(context, "fastroot.log").canonicalPath}", "FR_DAC=${if (Owners.modesFile(root(d)).exists()) 1 else 0}",
            "/system/bin/sh", "-c", "cd \"\$FR_ROOT/root\" && exec \"\$@\"", "sh",
            "$nld/libfastroot-launch.so", "$r/$ld", "--library-path", lib, "--preload", shim, "$r/usr/bin/env", "-i") + env + cmd
    }

    /** True when [d] came from an old unpack, which made each file without an x bit 0600. */
    fun needsModeFix(d: Distro) = isInstalled(d) && !Owners.modesFile(root(d)).exists()

    /**
     * Downloads the tarball of [d] again and gives each file that the old unpack left at 0600
     * the mode and the owner of the tarball. Files of later packages have their modes already: dpkg sets them. Then the
     * system is marked (Owners.modesFile), and fastroot checks the rights of fake users there. Returns the number of files.
     */
    suspend fun fixModes(d: Distro): Int? = withContext(Dispatchers.IO) {
        steps.value = listOf(Step("Download ${d.label}"), Step("Fix the file modes"))
        log.value = emptyList()
        running.value = true
        downloadDone = true
        try {
            update(0) { it.copy(state = Step.State.Running) }
            try { download(d, 0) } catch (e: Exception) { update(0) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }; return@withContext null }
            update(0) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
            update(1) { it.copy(state = Step.State.Running) }
            var n = 0
            var miss = 0
            var all = 0
            try {
                unzip(d, tarball(d).inputStream()).use { gz ->
                    TarExtract.extract(gz, root(d), emptyList(), owners = true, fixModes = true, onFixed = { if (it) n++ else miss++ }, onEntry = { all++ })
                }
            } catch (e: Exception) { update(1) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }; return@withContext null }
            tarball(d).delete()
            n += guessModes(File(root(d), "usr"))
            fixRootMode(root(d))
            for (f in listOf("etc/hosts", "etc/resolv.conf")) File(root(d), f).takeIf { it.isFile }?.let { android.system.Os.chmod(it.path, 420) }
            // A tarball much newer than the install: the modes by path are a poor guess. The rights checks stay off then.
            // Ubuntu has a pinned release, so a mismatch is rare. The Debian tarball is a moving branch: a point release
            // changes many files, but the mode of a path hardly ever changes, so Debian gets a wider limit.
            val limit = if (d == Distro.Debian) all / 2 else all / 10
            if (miss > limit) {
                update(1) { it.copy(state = Step.State.Failed, detail = "The download is newer than this system: $miss files do not match. The modes are set, but not marked.") }
                return@withContext null
            }
            Owners.markModesKept(root(d))
            update(1) { it.copy(state = Step.State.Done, progress = 1f, detail = "$n files") }
            n
        } finally {
            running.value = false
        }
    }

    /**
     * Gives a file of /usr that is still at 0600 a mode from its content: 0755 for a program or a script (an ELF file that is not
     * a library, or a "#!" start), 0644 for the rest. This covers files that the tarball does not have (a newer package version
     * has other library names). usr/local is left alone: its files belong to the user. Returns the number of files.
     */
    private fun guessModes(usr: File): Int {
        var n = 0
        val head = ByteArray(4)
        java.nio.file.Files.walkFileTree(usr.toPath(), object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            override fun preVisitDirectory(dir: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
                if (dir.endsWith("local") && dir.parent == usr.toPath()) java.nio.file.FileVisitResult.SKIP_SUBTREE else java.nio.file.FileVisitResult.CONTINUE

            override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                try {
                    if (attrs.isRegularFile && android.system.Os.lstat(file.toString()).st_mode and 511 == 384) {
                        val got = file.toFile().inputStream().use { it.read(head) }
                        val elf = got == 4 && head[0] == 0x7F.toByte() && head[1] == 'E'.code.toByte() && head[2] == 'L'.code.toByte() && head[3] == 'F'.code.toByte()
                        val script = got >= 2 && head[0] == '#'.code.toByte() && head[1] == '!'.code.toByte()
                        val lib = ".so" in file.fileName.toString()
                        android.system.Os.chmod(file.toString(), if ((elf && !lib) || script) 493 else 420)
                        n++
                    }
                } catch (_: Exception) { }
                return java.nio.file.FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: java.nio.file.Path, exc: java.io.IOException) = java.nio.file.FileVisitResult.CONTINUE
        })
        return n
    }

    /** Runs [script] with bash inside [d]. The last output line is the step detail. */
    private fun shell(i: Int, d: Distro, script: String) {
        val sh = "/bin/bash"
        val p = nativeEnv(ProcessBuilder(linuxCmd(d, sh, "-c", "set -e\n$script"))).redirectErrorStream(true).start()
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { line ->
            val l = line.substringAfterLast('\r').trim()
            if (l.isEmpty()) return@forEachLine
            tail.addLast(l); if (tail.size > 8) tail.removeFirst()
            logLine(l)
            update(i) { it.copy(detail = l.take(120)) }
        }
        val rc = p.waitFor()
        if (rc != 0) error("Exit code $rc: ${tail.joinToString(" / ")}")
    }

    private fun mirrorList(): String {
        val first = prefs.getString("archMirror", "de4")
        return (listOf(first) + ARCH_MIRRORS.filter { it != first }).joinToString("\n") {
            "Server = http://$it.mirror.archlinuxarm.org/${'$'}arch/${'$'}repo"
        }
    }

    private fun setupScript(d: Distro) = when (d) {
        Distro.Arch -> """
            # pacman: no download sandbox (it changes user and uses Landlock), no space check (no mount table).
            sed -i 's/^#\?DisableSandbox.*/DisableSandbox/; s/^DownloadUser/#DownloadUser/; s/^CheckSpace/#CheckSpace/' /etc/pacman.conf
            grep -q '^DisableSandbox' /etc/pacman.conf || sed -i '/^\[options\]/a DisableSandbox' /etc/pacman.conf
            # The chosen mirror first, then the others: a mirror can lag behind its own database (404 for a package).
            printf '%s\n' '${mirrorList()}' > /etc/pacman.d/mirrorlist
            # gpg locks its files with hard links, and Android allows none in app storage: lock-never. pacman-key keeps an existing gpg.conf.
            rm -rf /etc/pacman.d/gnupg; mkdir -p -m 700 /etc/pacman.d/gnupg; echo lock-never > /etc/pacman.d/gnupg/gpg.conf
            pacman-key --init
            pacman-key --populate archlinuxarm
            # The unpack left out the kernel and the firmware: remove only their package entries.
            pacman -Rdd --dbonly --noconfirm linux-aarch64 linux-firmware || true
        """.trimIndent()
        // The container image skips docs and man pages (tsflags=nodocs): man pages stay. No weak dependencies: a smaller install.
        Distro.Fedora -> """
            sed -i '/^tsflags=nodocs/d' /etc/dnf/dnf.conf
            grep -q '^install_weak_deps' /etc/dnf/dnf.conf || echo 'install_weak_deps=False' >> /etc/dnf/dnf.conf
            dnf -y makecache
        """.trimIndent()
        // apt: no download sandbox, as for pacman above. Its user _apt cannot read the lists folder in the Linux system of the
        // app, and every update warned "Download is performed unsandboxed as root" (T-04).
        Distro.Ubuntu, Distro.Debian -> """
            echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/90mtty-sandbox
            apt-get update
        """.trimIndent()
    }

    /**
     * Tools that agents (Claude Code, Codex) call often: python, search, JSON, archives, network, processes, an editor.
     * The names for each package manager. A name that a release lacks must not stop the setup: [agentTools] then tries one by one.
     */
    private fun agentToolNames(d: Distro) = when (d) {
        Distro.Ubuntu, Distro.Debian -> "python3 python3-venv python3-pip ripgrep fd-find jq unzip zip xz-utils file wget openssh-client rsync sqlite3 psmisc lsof iproute2 iputils-ping bind9-dnsutils nano patch bc htop"
        Distro.Arch -> "python python-pip ripgrep fd jq unzip zip xz file wget openssh rsync sqlite psmisc lsof iproute2 iputils bind nano patch bc htop"
        Distro.Fedora -> "python3 python3-pip ripgrep fd-find jq unzip zip xz file wget openssh-clients rsync sqlite psmisc lsof iproute iputils bind-utils nano patch bc htop"
    }

    private fun agentTools(d: Distro, install: String) =
        "T=\"${agentToolNames(d)}\"; $install ${'$'}T || for p in ${'$'}T; do $install ${'$'}p || true; done"

    private fun packagesScript(d: Distro) = when (d) {
        // Man pages stay: man is a basic tool (the user, 2026-11-01). A container image can skip them with NoExtract.
        Distro.Arch -> """
            sed -i '/^NoExtract.*usr\/share\/man/d' /etc/pacman.conf
            pacman -Syu --noconfirm --needed bash fish tmux nodejs git curl ca-certificates tzdata github-cli glab man-db man-pages less tree sl fastfetch
            ${agentTools(d, "pacman -S --noconfirm --needed")}
        """.trimIndent()
        Distro.Fedora -> """
            dnf -y upgrade
            dnf -y install bash fish tmux nodejs npm git curl ca-certificates tzdata procps-ng gh glab man-db man-pages less tree sl fastfetch
            ${agentTools(d, "dnf -y install")}
            dnf clean all
        """.trimIndent()
        // Debian and Ubuntu: skip docs, info files and non-English locales (dpkg excludes them for this and later installs), then clean the cache.
        // Man pages stay. The Ubuntu image skips them in its own excludes file: that one goes.
        // /bin/sh is dash in both: scripts start 3 times faster than with bash.
        Distro.Ubuntu, Distro.Debian -> """
            printf 'path-exclude /usr/share/doc/*\npath-exclude /usr/share/info/*\npath-exclude /usr/share/locale/*\npath-include /usr/share/locale/en*\npath-include /usr/share/locale/locale.alias\npath-exclude /usr/share/man/??/*\npath-exclude /usr/share/man/??_*/*\n' > /etc/dpkg/dpkg.cfg.d/01_nodoc
            minimized=0; [ -f /etc/dpkg/dpkg.cfg.d/excludes ] && minimized=1
            rm -f /etc/dpkg/dpkg.cfg.d/excludes
            # Ubuntu's minimized image puts a stub in place of man: take the stub away before man-db comes.
            if [ -f /usr/bin/man.REAL ] || dpkg-divert --list /usr/bin/man | grep -q .; then rm -f /usr/bin/man; dpkg-divert --quiet --remove --rename /usr/bin/man; fi
            export DEBIAN_FRONTEND=noninteractive
            apt-get -y -o Dpkg::Options::=--force-confold full-upgrade
            apt-get -y install --no-install-recommends bash fish tmux nodejs git curl ca-certificates tzdata procps gh glab man-db less tree sl
            # fastfetch is in universe on Ubuntu: a failure here must not stop the install.
            apt-get -y install --no-install-recommends fastfetch || true
            ${agentTools(d, "apt-get -y install --no-install-recommends")}
            # Ubuntu's base packages came without their man pages: install the ones of the common commands again.
            [ ${'$'}minimized = 1 ] && apt-get -y install --reinstall --no-install-recommends coreutils bash grep sed findutils tar gzip util-linux diffutils procps
            rm -rf /usr/share/doc/* /usr/share/info/*
            find /usr/share/locale -mindepth 1 -maxdepth 1 ! -name 'en*' ! -name locale.alias -exec rm -rf {} +
            apt-get clean
        """.trimIndent()
    }

    // mttyd ----------------------------------------------------------------------------------------------------

    private var mttyd: Process? = null
    /** The mttyd processes that the app ends itself: their SIGKILL is no sign of Android's child process limit. */
    /** Why Linux does not start on this phone (the fastroot self test failed), or null. The main screen shows it. */
    val startProblem = MutableStateFlow<String?>(null)
    private var selfTested = false

    /**
     * Runs /bin/true under fastroot, once in each app process and before the first mttyd start. An Android update can change
     * SELinux or seccomp so that the launcher cannot run: mttyd then never listens, and the app waited 15 s and named no cause.
     * Null: Linux runs. Else the reason, also in [startProblem].
     */
    private fun selfTest(d: Distro): String? {
        if (selfTested) return null
        // An Android update is what breaks the launcher: the test runs once for each Android build (200 to 350 ms), and
        // again after a start that failed.
        val mark = File(files, "selftest.fingerprint")
        if (runCatching { mark.readText() }.getOrNull() == Build.FINGERPRINT) { selfTested = true; return null }
        val problem = try {
            val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/true"))).redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText().take(400)) } }.apply { start() }
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); "Linux did not answer in 5 s." }
            else { reader.join(500); if (p.exitValue() == 0) null else "Linux stopped with code ${p.exitValue()}. ${out.toString().trim().lineSequence().lastOrNull().orEmpty()}".trim() }
        } catch (e: Exception) { "Linux did not start: ${e.message}" }
        if (problem != null) { Logs.e("Userland", "fastroot self test failed: $problem"); mark.delete() }
        else { selfTested = true; Logs.tryLog("Userland", "self test mark") { mark.writeText(Build.FINGERPRINT) } }
        startProblem.value = problem
        return problem
    }

    /** The SHA-1 of the packed mttyd tar, once per process (startMttydOnce). */
    @Volatile private var packedTarSha: ByteArray? = null

    /** True after mttyd ended by itself (a crash, a kill), until App starts it again. */
    val mttydDied = java.util.concurrent.atomic.AtomicBoolean(false)
    private val ownStops: MutableSet<Process> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    /**
     * mttyd ended by SIGKILL that the app did not send. With the child process limit on (Android 12 and later), this is
     * the phantom process killer: record it, so the app shows the fix, and post the notice. With the limit off, the kill
     * came from somewhere else (low memory, a kill by hand): no notice.
     */
    private fun phantomKill(context: Context) {
        if (Build.VERSION.SDK_INT < 31 || childLimitOff(context)) return
        ChildLimit.killed(context)
        Notify.stopped(context)
    }

    /** True when mttyd answers on its port. mttyd of a previous run of the app keeps the port open. */
    private fun portOpen(): Boolean = runCatching {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", BuildConfig.MTTYD_PORT), 250) }
        true
    }.getOrDefault(false)

    /**
     * Starts mttyd in the installed userland, if it does not run. The app's mttyd (server.js and node_modules,
     * node-pty built for arm64 glibc) is assets/mttyd.tar; each start unpacks it again, so an app update updates it.
     * Returns mttyd's token when mttyd answers on its port, or null if it does not answer in 15 s.
     */
    suspend fun startMttyd(): String? = mttydLock.withLock { startMttydOnce() }

    /**
     * Settings, Restart mttyd: a hung mttyd stops and starts again. The sessions keep running: tmux and the PTY host
     * are their own processes, and the new mttyd finds them. Returns the token, or null when it does not answer.
     */
    suspend fun restartMttyd(): String? = mttydLock.withLock {
        withContext(Dispatchers.IO) {
            mttyd?.let { ownStops += it }
            mttyd = null
            Logs.tryLog("Userland", "pkill of mttyd") { ProcessBuilder("/system/bin/pkill", "-f", "node server.js").start().waitFor() }
            var waited = 0
            while (portOpen() && waited < 40) { Thread.sleep(250); waited++ }
        }
        startMttydOnce()
    }

    /** The app and the restart watch can both start mttyd: one start at a time, or two nodes race for the port. */
    private val mttydLock = kotlinx.coroutines.sync.Mutex()

    /**
     * The Linux system uses the time zone of the phone: /etc/localtime points to its zone file, /etc/timezone names it.
     * It runs at each mttyd start and when the phone changes its zone (App). glibc reads /etc/localtime again, so running
     * programs follow too. The base install has tzdata, so a new system has the zone files from the first start.
     */
    private fun syncTimeZone(root: File, id: String = java.util.TimeZone.getDefault().id) = Logs.tryLog("Userland", "time zone $id") {
        if (!File(root, "usr/share/zoneinfo/$id").isFile) return@tryLog
        val link = File(root, "etc/localtime")
        val target = "/usr/share/zoneinfo/$id"
        if (runCatching { android.system.Os.readlink(link.path) }.getOrNull() != target) {
            link.delete()
            android.system.Os.symlink(target, link.path)
        }
        File(root, "etc/timezone").takeIf { !it.isFile || it.readText().trim() != id }?.writeText("$id\n")
    }

    /** Copies the zone [id] of the phone (default: the zone of the app now) into the system in use. App calls it on a zone change. */
    fun syncTimeZoneNow(id: String? = null) { installed.value?.let { syncTimeZone(root(it), id ?: java.util.TimeZone.getDefault().id) } }

    private suspend fun startMttydOnce(): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext null
        Logs.tryLog("Userland", "chmod 1777 of /tmp") { android.system.Os.chmod(File(root(d), "tmp").path, 1023) }
        // A system from an older install or a restore can still have "/" at 0700. Set it again at each start.
        Logs.tryLog("Userland", "mode of /") { fixRootMode(root(d)) }
        Logs.tryLog("Userland", "move of old names") { Migration.moveOldNames(root(d)) }
        syncTimeZone(root(d))
        val t0 = android.os.SystemClock.elapsedRealtime()
        if (!portOpen() && selfTest(d) != null) return@withContext null
        val tTest = android.os.SystemClock.elapsedRealtime()
        val tokenFile = File(root(d), "root/.config/mtty/token")
        val versionFile = File(files, "mttyd.version")
        // The daemon keeps one version file and one log here. Others are from its older name: they go.
        files.listFiles()?.filter { it.isFile && (it.name.endsWith(".version") || it.name.endsWith(".log")) && it.name != "mttyd.version" }?.forEach { it.delete() }
        try {
            // The packed tar cannot change while the app runs: it is read and hashed once in each process, not at each start
            // check (the watchdog asks every 10 s while the link is down).
            val tarSha = packedTarSha ?: context.assets.open("mttyd.tar").use { inp ->
                val md = java.security.MessageDigest.getInstance("SHA-1")
                val buf = ByteArray(64 * 1024)
                while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                md.digest()
            }.also { packedTarSha = it }
            // A folder ~/.config/mtty/mttyd in the userland overrides the packed files, so mttyd changes with no
            // reinstall: edit the files there, then `pkill -f "node server.js"`; the app starts mttyd again within 10 s.
            // The tmux sessions keep running. node_modules stays the packed one.
            val overlay = File(root(d), "root/.config/mtty/mttyd")
            val overlayFiles = if (overlay.isDirectory) overlay.walkTopDown().filter { it.isFile && "node_modules" !in it.path }.toList() else emptyList()
            val sha = java.security.MessageDigest.getInstance("SHA-1").apply {
                update(tarSha)
                overlayFiles.sortedBy { it.path }.forEach { update("${it.path}:${it.length()}:${it.lastModified()}".toByteArray()) }
            }
            val version = sha.digest().joinToString("") { "%02x".format(it) }
            // A mttyd that outlived the app keeps its sessions, and that is wanted. But after an app update it still runs the
            // old code and holds the port: when the packed mttyd changed, stop the old one first.
            val changed = versionFile.takeIf { it.exists() }?.readText() != version
            if (changed) {
                mttyd?.let { ownStops += it }
                Logs.tryLog("Userland", "pkill of mttyd") { ProcessBuilder("/system/bin/pkill", "-f", "node server.js").start().waitFor() }
                // A new node that binds before the old one let go of the port stops with "address in use", and the app
                // stays unconnected. Wait for the port itself, not for a fixed time.
                var waited = 0
                while (portOpen() && waited < 20) { Thread.sleep(250); waited++ }
            }
            // A mttyd of the same version that still answers is the one to use: a second node could not bind anyway.
            if (mttyd?.isAlive != true && !portOpen()) {
                val dir = File(root(d), "opt/mtty/mttyd").apply { deleteRecursively(); mkdirs() }
                // /opt/mtty holds only the daemon: a folder of an older name (before the rename to mttyd) goes.
                dir.parentFile?.listFiles()?.filter { it.name != dir.name }?.forEach { it.deleteRecursively() }
                val tar = File(context.cacheDir, "mttyd.tar")
                context.assets.open("mttyd.tar").use { inp -> tar.outputStream().use { inp.copyTo(it) } }
                val rc = ProcessBuilder("/system/bin/tar", "-xf", tar.path, "-C", dir.path).redirectErrorStream(true)
                    .redirectOutput(File("/dev/null")).start().waitFor()
                tar.delete()
                if (rc != 0) error("The unpack of mttyd failed (tar code $rc). Free some space.")
                versionFile.writeText(version) // only after a good unpack: a failed one tries again at the next start
                overlayFiles.forEach { f -> f.copyTo(File(dir, f.relativeTo(overlay).path).apply { parentFile?.mkdirs() }, overwrite = true) }
                mttyd = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", "cd /opt/mtty/mttyd && exec node server.js")))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(Logs.file(context, "mttyd.log"))).start()
                    .also { pr ->
                        Thread {
                            val c = pr.waitFor()
                            Logs.w("Mttyd", "mttyd ended with code $c")
                            val own = ownStops.remove(pr)
                            if (c == 137 && !own) phantomKill(context)
                            if (!own) mttydDied.set(true) // App starts it again at once, not after its 10 s wait
                        }.start()
                    }
            }
        } catch (e: Exception) {
            Logs.e("Mttyd", "mttyd did not start", e)
            return@withContext null
        }
        // The token file is there before the new node listens: the port is the sign that mttyd is ready.
        val tSpawn = android.os.SystemClock.elapsedRealtime()
        // A start that never listens tests Linux again at the next start (selfTest).
        // Checked every 100 ms for up to 15 s: a check every 500 ms lost up to half a second of each start.
        repeat(150) {
            if (portOpen() && tokenFile.exists() && tokenFile.length() > 0) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - tSpawn > 100) Logs.i("Mttyd", "start: self test ${tTest - t0} ms, unpack and spawn ${tSpawn - tTest} ms, until it listens ${now - tSpawn} ms")
                return@withContext tokenFile.readText().trim()
            }
            Thread.sleep(100)
        }
        File(files, "selftest.fingerprint").delete(); selfTested = false
        null
    }

    /**
     * Stops mttyd and its tmux sessions: SIGTERM to node. pkill reaches only the app's own processes.
     */
    fun stopMttyd() {
        val p = mttyd ?: return
        ownStops += p
        ProcessBuilder("/system/bin/pkill", "-f", "node server.js").start().waitFor()
        if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
        mttyd = null
    }

    /**
     * Stops everything this app runs in the userland: mttyd, tmux and the agents. Unlike [stopMttyd] it also stops an
     * mttyd that outlived the app. pkill reaches only the app's own processes.
     */
    fun stopAll() {
        mttyd?.let { ownStops += it }
        mttyd = null
        for (pattern in listOf("node server.js", "libfastroot.so")) Logs.tryLog("Userland", "pkill of $pattern") { ProcessBuilder("/system/bin/pkill", "-f", pattern).start().waitFor() }
        Thread.sleep(500)
    }

    // Syncthing (a temporary sync between the machines) ----------------------------------------------------------


    fun syncthingInstalled() = installed.value?.let { File(root(it), "usr/local/bin/syncthing").exists() } == true

    /**
     * Installs Syncthing from the official release (a static program, the same for every distro). The package of Debian is
     * too old: Syncthing 2 changed the database and a 1.x program cannot read it. [onLine] gets the last output line.
     * Returns an error text, or null when done.
     */
    suspend fun installSyncthing(onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext "The Linux system is not installed."
        val script = """
            V=$SYNC_VERSION
            B=https://github.com/syncthing/syncthing/releases/download/v${'$'}V
            cd /tmp
            echo "Downloading Syncthing ${'$'}V"
            curl -fsSL -o st.tgz ${'$'}B/syncthing-linux-arm64-v${'$'}V.tar.gz
            echo "Checking the download"
            curl -fsSL ${'$'}B/sha256sum.txt.asc | grep " syncthing-linux-arm64-v${'$'}V.tar.gz" | sed 's/ .*/  st.tgz/' | sha256sum -c -
            tar -xzf st.tgz --strip-components=1 syncthing-linux-arm64-v${'$'}V/syncthing
            install -m 755 syncthing /usr/local/bin/syncthing
            rm -f st.tgz syncthing
        """.trimIndent()
        val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", "set -e\n$script"))).redirectErrorStream(true).start()
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { line ->
            val l = line.substringAfterLast('\r').trim()
            if (l.isEmpty()) return@forEachLine
            tail.addLast(l); if (tail.size > 6) tail.removeFirst()
            onLine(l.take(120))
        }
        if (p.waitFor() != 0) "Exit code ${p.exitValue()}: ${tail.joinToString(" / ")}" else null
    }

    // Tailscale in userspace mode ------------------------------------------------------------------------------------

    private var loginProcess: Process? = null

    private val tsDir = "/root/.local/share/tailscale"
    private val tsCli = "tailscale --socket=$tsDir/tailscaled.sock"

    fun tailscaleInstalled() = installed.value?.let { File(root(it), "usr/local/bin/tailscaled").exists() } == true

    /** Installs the current stable Tailscale (a static program, for every distro). Returns an error text, or null when done. */
    suspend fun installTailscale(onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext "The Linux system is not installed."
        val script = """
            cd /tmp
            echo "Looking for the current version"
            F=${'$'}(curl -fsSL "https://pkgs.tailscale.com/stable/?mode=json" | tr ',' '\n' | sed -n 's/.*"arm64": *"\(tailscale_[^"]*_arm64\.tgz\)".*/\1/p' | head -1)
            [ -n "${'$'}F" ] || { echo "No Tailscale release found"; exit 1; }
            echo "Downloading ${'$'}F"
            curl -fsSL -o ts.tgz "https://pkgs.tailscale.com/stable/${'$'}F"
            D=${'$'}{F%.tgz}
            tar -xzf ts.tgz "${'$'}D/tailscale" "${'$'}D/tailscaled"
            install -m 755 "${'$'}D/tailscale" "${'$'}D/tailscaled" /usr/local/bin/
            rm -rf ts.tgz "${'$'}D"
        """.trimIndent()
        val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", "set -e\n$script"))).redirectErrorStream(true).start()
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { line ->
            val l = line.substringAfterLast('\r').trim()
            if (l.isEmpty()) return@forEachLine
            tail.addLast(l); if (tail.size > 6) tail.removeFirst()
            onLine(l.take(120))
        }
        if (p.waitFor() != 0) "Exit code ${p.exitValue()}: ${tail.joinToString(" / ")}" else null
    }

    /**
     * The command of the Tailscale service: Services runs it, so it has one start, one stop and one log. It starts tailscaled
     * without a network device (the app cannot make one). Programs in the Linux system reach the tailnet through
     * the SOCKS5 proxy on 127.0.0.1:[TS_SOCKS]. Other apps do not use it: the Tailscale app does that.
     */
    // --no-logs-no-support: no upload of logs to Tailscale (it fails in the app anyway). The local log stays on the page.
    // The watchdog: tailscaled hung for ever in a netlink read under proot. fastroot fakes netlink in its own way
    // (translate.c), so the watchdog is only a guard now. When `tailscale status` gives no answer 2 times in a row, the watchdog ends
    // tailscaled. The shell then exits, and Services starts the service again (restart = true).
    val tailscaledCommand get() = "mkdir -p $tsDir; tailscaled --tun=userspace-networking --no-logs-no-support --state=$tsDir/tailscaled.state " +
        "--socket=$tsDir/tailscaled.sock --socks5-server=127.0.0.1:$TS_SOCKS & d=\$!; " +
        "( n=0; while sleep 20; do if timeout 10 $tsCli status --json 2>/dev/null | grep -q BackendState; then n=0; else n=\$((n+1)); fi; " +
        "if [ \$n -ge 2 ]; then echo 'mtty: tailscaled does not answer. It starts again.'; kill -9 \$d; exit; fi; done ) & w=\$!; " +
        "trap 'kill \$w \$d 2>/dev/null' TERM INT; wait \$d; s=\$?; kill \$w 2>/dev/null; exit \$s"

    /** Ends a sign-in that waits: the Tailscale service stopped. */
    fun stopTailscaleLogin() { runCatching { loginProcess?.destroy() } }

    /** What `tailscale status` says: the backend state ("NeedsLogin", "Running" ...), the address and the name; null when tailscaled does not answer. */
    data class TsStatus(val state: String, val ip: String?, val name: String?, val ssh: Boolean)


    /** Switches Tailscale SSH on or off: `ssh root@<name>` from the tailnet opens a shell in the Linux system. Returns an error text, or null. */
    suspend fun tailscaleSsh(on: Boolean): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext "The Linux system is not installed."
        runCatching {
            val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", "$tsCli set --ssh=$on 2>&1"))).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText().trim()
            if (p.waitFor() != 0) text.ifEmpty { "tailscale set failed" } else null
        }.getOrElse { it.message }
    }

    suspend fun tailscaleStatus(): TsStatus? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext null
        runCatching {
            val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", "$tsCli status --json 2>/dev/null; echo; echo '#prefs'; $tsCli debug prefs 2>/dev/null"))).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor()
            val (status, prefs) = text.split("#prefs").let { it[0] to it.getOrElse(1) { "" } }
            val j = org.json.JSONObject(status)
            val self = j.optJSONObject("Self")
            val ssh = runCatching { org.json.JSONObject(prefs).optBoolean("RunSSH") }.getOrDefault(false)
            TsStatus(j.optString("BackendState"), self?.optJSONArray("TailscaleIPs")?.optString(0)?.ifEmpty { null }, self?.optString("DNSName")?.trimEnd('.'), ssh)
        }.getOrNull()
    }

    /** Runs `tailscale up`. [onUrl] gets the sign-in link; the call returns when the sign-in ends. Returns an error text, or null. */
    suspend fun tailscaleLogin(onUrl: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext "The Linux system is not installed."
        val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", "$tsCli up --hostname=${BuildConfig.TS_HOSTNAME} --accept-dns=false 2>&1")))
            .redirectErrorStream(true).start()
        loginProcess = p
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { line ->
            Regex("https://\\S+").find(line)?.let { onUrl(it.value) }
            if (line.isNotBlank()) { tail.addLast(line.trim()); if (tail.size > 4) tail.removeFirst() }
        }
        if (p.waitFor() != 0) tail.joinToString(" / ") else null
    }


    /** The device ID of the running Syncthing, or null when it does not answer. Reads the API key from its config. */
    suspend fun syncthingId(): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext null
        val xml = File(root(d), "root/.config/syncthing/config.xml").takeIf { it.exists() }?.readText() ?: return@withContext null
        val key = Regex("<apikey>([^<]+)</apikey>").find(xml)?.groupValues?.get(1) ?: return@withContext null
        runCatching {
            // system/status can hang for many seconds. Every answer carries the ID in a header.
            val c = URL("http://127.0.0.1:$SYNC_PORT/rest/system/ping").openConnection() as HttpURLConnection
            c.setRequestProperty("X-API-Key", key); c.connectTimeout = 1500; c.readTimeout = 2500
            c.getHeaderField("X-Syncthing-Id")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    // Background services (services.toml): the same fastroot start that Syncthing uses --------------------------

    /**
     * Starts [s] in the Linux system. Its environment is clean plus the entry's own variables, and MTTY_SVC
     * marks the process, so [killService] finds it. The output goes to the caller.
     */
    fun serviceProcess(s: SvcEntry): Process? {
        val d = installed.value ?: return null
        // PYTHONUNBUFFERED: Python writes each line at once, so the log shows it while the service runs (not when its buffer fills).
        val env = (mapOf("PYTHONUNBUFFERED" to "1") + s.env + mapOf("MTTY_SVC" to s.id)).entries.joinToString(" ") { "${it.key}=${sh(it.value)}" }
        val script = "cd ${sh(s.cwd.ifBlank { "/root" })} 2>/dev/null || cd /root; $env exec /bin/bash -c ${sh(s.command)}"
        return nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", script))).redirectErrorStream(true).start()
    }

    /**
     * Every process of the service [id]: the first process (its command line holds the id) and each process under it (they have
     * MTTY_SVC=<id> in their environment, see [serviceProcess]). An orphan of an earlier stop counts too: SIGKILL on
     * the shell does not end the program under it, which then lives on with parent 1. The app reads only its own processes.
     */
    fun servicePids(id: String): Set<Int> {
        val marker = "MTTY_SVC='$id'"
        val env = "MTTY_SVC=$id"
        val self = android.os.Process.myPid()
        val out = mutableSetOf<Int>()
        File("/proc").listFiles()?.forEach { f ->
            val pid = f.name.toIntOrNull() ?: return@forEach
            if (pid == self) return@forEach
            val cmd = runCatching { File(f, "cmdline").readBytes() }.getOrNull() ?: return@forEach
            if (String(cmd).replace('\u0000', ' ').contains(marker)) { out += pid; return@forEach }
            val vars = runCatching { File(f, "environ").readBytes() }.getOrNull() ?: return@forEach
            if (String(vars).split('\u0000').any { it == env }) out += pid
        }
        return out
    }

    /** Ends every process of the service [id] at once (SIGKILL). */
    fun killService(id: String) {
        for (pid in servicePids(id)) runCatching { android.os.Process.sendSignal(pid, 9) }
    }

    /** True when a process of the service [id] runs, also an orphan of an earlier app process or stop. */
    fun serviceRunning(id: String): Boolean = servicePids(id).isNotEmpty()

    /** Waits until no process of the service [id] runs. False when one still runs after [ms]. */
    fun awaitServiceGone(id: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (!serviceRunning(id)) return true
            Thread.sleep(100)
        }
        return !serviceRunning(id)
    }

    // The desktop module: a desktop is a folder of files in the Linux system, shown by Desktop.kt ---------------------

    private fun desktopsDir(d: Distro) = File(root(d), "root/.config/mtty/desktops")

    /**
     * Copies the built-in desktops (assets/desktops) into the Linux system. A built-in folder has a `.default` file: the app
     * replaces it at each start. A folder with no `.default` file is the user's own and stays as it is.
     */
    @Volatile private var desktopsSeeded = false

    private fun seedDesktops(d: Distro) {
        if (desktopsSeeded) return // once for each start of the app: the screens ask often, and the files do not change
        val assets = context.assets
        // The shared files: the README and screen.sh (the X screen and the environment that each start.sh sources).
        for (name in listOf("README.txt", "screen.sh", "firefox.sh", "gpu.sh")) File(desktopsDir(d), name).apply { parentFile?.mkdirs(); writeBytes(assets.open("desktops/$name").readBytes()) }
        for (id in assets.list("desktops").orEmpty().filter { assets.list("desktops/$it").orEmpty().isNotEmpty() }) {
            val dir = File(desktopsDir(d), id)
            if (dir.exists() && !File(dir, ".default").exists()) continue
            dir.mkdirs()
            for (name in assets.list("desktops/$id").orEmpty()) File(dir, name).writeBytes(assets.open("desktops/$id/$name").readBytes())
            File(dir, ".default").writeText("")
        }
        desktopsSeeded = true
    }

    /** The desktops that fit the Linux system in use: the built-in ones and the user's own folders. */
    fun desktopDefs(): List<DesktopDef> {
        val d = installed.value ?: return emptyList()
        Logs.tryLog("Desktop", "seed of the desktop folders") { seedDesktops(d) }
        fun text(dir: File, name: String) = File(dir, name).takeIf { it.isFile }?.readText()?.trim()
        return desktopsDir(d).listFiles().orEmpty().filter { it.isDirectory && File(it, "start.sh").isFile }
            .filter { dir -> text(dir, "distros")?.split(Regex("\\s+"))?.contains(d.name.lowercase()) ?: true }
            .sortedBy { text(it, "order")?.toIntOrNull() ?: 50 }
            .map { DesktopDef(it.name, text(it, "label") ?: it.name, text(it, "line") ?: "", text(it, "size")?.toIntOrNull() ?: 0, text(it, "probe") ?: "") }
    }

    /** The desktop the user chose: one of [desktopDefs]. */
    fun desktopDef(): DesktopDef? = desktopDefs().let { l -> l.firstOrNull { it.id == prefs.getString("desktopId", null) } ?: l.firstOrNull() }

    fun setDesktopDef(k: DesktopDef) { prefs.edit().putString("desktopId", k.id).apply() }

    /** True when the programs of the desktop [k] are installed in the Linux system in use. */
    fun desktopInstalled(k: DesktopDef): Boolean = installed.value?.let { k.probe.isNotBlank() && File(root(it), k.probe).exists() } ?: false

    /** True when the desktop answers on its port: Xvnc, or the helper of the mapped screen. */
    fun desktopRunning(): Boolean = listOf(DESKTOP_PORT, DESKTOP_FB_PORT).any { port ->
        runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 250) }; true }.getOrDefault(false)
    }

    /** The FIFO of the pipe sink of PulseAudio in the desktop (screen.sh), or null when it does not exist. */
    fun desktopAudioFile(): File? = installed.value?.let { File(root(it), "tmp/mtty-audio") }?.takeIf { it.exists() }

    /** The screen file of Xvfb (the fast path) when the running desktop has one, else null (Xvnc). */
    fun desktopFbFile(): File? {
        val d = installed.value ?: return null
        val f = File(root(d), "tmp/mtty-fb/Xvfb_screen0")
        val helper = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", DESKTOP_FB_PORT), 250) }; true }.getOrDefault(false)
        return f.takeIf { helper && it.isFile }
    }

    /** The logs of the last install and of the last start of a desktop: the end of each file. */
    fun desktopLog(): String {
        val d = installed.value ?: return ""
        fun tail(name: String) = File(root(d), "tmp/$name").takeIf { it.isFile }?.readLines()?.takeLast(60)?.joinToString("\n").orEmpty()
        return "== install\n" + tail("mtty-desktop-install.log") + "\n\n== start\n" + tail("mtty-desktop.log")
    }

    /**
     * Runs `install.sh` of the desktop [k] in the Linux system. [onLine] gets the output; the whole output goes to
     * /tmp/mtty-desktop-install.log. Returns an error text, or null.
     */
    suspend fun installDesktop(k: DesktopDef, onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext "No Linux system is installed."
        runCatching {
            val log = File(root(d), "tmp/mtty-desktop-install.log").apply { parentFile?.mkdirs(); writeText("") }
            val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/sh", "/root/.config/mtty/desktops/${k.id}/install.sh"))).redirectErrorStream(true).start()
            var last = ""
            p.inputStream.bufferedReader().forEachLine { line ->
                log.appendText(line + "\n")
                line.substringAfterLast('\r').trim().takeIf { it.isNotEmpty() }?.let { last = it; onLine(it.take(120)) }
            }
            if (p.waitFor() != 0) last.ifBlank { "The install failed." } + " (see the log)" else null
        }.getOrElse { it.message ?: it.toString() }
    }

    /** Starts `start.sh` of the desktop [k] and waits until its port answers. The output goes to /tmp/mtty-desktop.log. */
    suspend fun startDesktop(k: DesktopDef): Boolean = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext false
        if (desktopRunning()) {
            // A desktop on the shared buffer of an earlier app process: this process has no handle to that buffer.
            val lost = desktopBuffer == null && desktopFbFile() == null && File(root(d), "tmp/.X11-unix/X$DESKTOP_DISPLAY").exists() &&
                !runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", DESKTOP_PORT), 250) }; true }.getOrDefault(false)
            if (!lost) return@withContext true
            killService("desktop")
            for (i in 0 until 20) { if (!desktopRunning()) break; Thread.sleep(250) }
        }
        // GTK (Arch, Ubuntu 26.04) starts bwrap to load icons, and bwrap does not run under fastroot: a stand-in runs the loader with no sandbox.
        File(root(d), "usr/local/bin").mkdirs()
        File(root(d), "usr/local/bin/bwrap").apply { writeBytes(context.assets.open("bwrap").readBytes()); setExecutable(true, false) }
        File(root(d), "root/.local/share/mtty").mkdirs()
        File(root(d), "root/.local/share/mtty/wallpaper.png").writeBytes(context.assets.open("wallpaper.png").readBytes())
        // The screen size for Xvfb: the whole phone screen in landscape (the real size, not the window). The keys row floats over the desktop.
        val m = android.util.DisplayMetrics().also {
            @Suppress("DEPRECATION") context.getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(it)
        }
        // desktop-width: a smaller X screen with the same shape. The app scales the picture up; fewer pixels cost less CPU (video).
        val cap = File(root(d), "root/.config/mtty/desktop-width").takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()?.takeIf { it >= 640 }
        val full = maxOf(m.widthPixels, m.heightPixels)
        val w = if (cap != null && cap < full) cap else full
        val h = (minOf(m.widthPixels, m.heightPixels).toLong() * w / full).toInt()
        // The native X server when the APK has it; else screen.sh starts Xvfb in the Linux system.
        val native = startNativeX(d, w and 1.inv(), h and 1.inv())
        // The secret of the desktop: the helper and the VNC server refuse a client that does not know it. Only this app reads the file.
        val tokenFile = File(root(d), "root/.config/mtty/desktop-token").apply { parentFile?.mkdirs() }
        val secret = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        tokenFile.writeText(secret)
        tokenFile.setReadable(false, false); tokenFile.setReadable(true, true)
        val cmd = "${if (native) "MTTY_NATIVE_X=1 " else ""}MTTY_DISPLAY=$DESKTOP_DISPLAY MTTY_FB_PORT=$DESKTOP_FB_PORT MTTY_VNC_PORT=$DESKTOP_PORT MTTY_W=${w and 1.inv()} MTTY_H=${h and 1.inv()} sh /root/.config/mtty/desktops/${k.id}/start.sh > /tmp/mtty-desktop.log 2>&1"
        // The native X server is not a child of this process: a failed start ends it (killService) so it does not stay as an orphan.
        val p = serviceProcess(SvcEntry("desktop", "Desktop", cmd, "/root", DESKTOP_PORT, false, false, emptyMap())) ?: run { killService("desktop"); return@withContext false }
        Thread { runCatching { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.apply { isDaemon = true }.start()
        for (i in 0 until 90) { if (desktopRunning()) return@withContext true; Thread.sleep(500) }
        killService("desktop")
        false
    }

    /**
     * Starts the native X server of the APK (`libmtty-xvfb.so`, built by spizganed/mtty-xvfb) on display :$DESKTOP_DISPLAY (:2 in the release app), outside
     * fastroot (docs/DESKTOP.md, "A native X server"). It runs in the root folder of [d]: its socket and its screen file are
     * in the /tmp of the Linux system, where the clients under fastroot find them. It has MTTY_SVC=desktop, so a stop of
     * the desktop service ends it too. False when the APK has no server or it does not start in 10 s.
     */
    private fun startNativeX(d: Distro, w: Int, h: Int): Boolean {
        val bin = File(nld, "libmtty-xvfb.so")
        val root = root(d)
        // /etc/mtty-xvfb in the Linux system: Xvfb in the Linux system (screen.sh) in place of the native server.
        if (!bin.exists() || File(root, "etc/mtty-xvfb").exists()) return false
        File(root, "tmp/.X11-unix").apply { mkdirs(); android.system.Os.chmod(path, 1023) }
        File(root, "tmp/.X11-unix/X$DESKTOP_DISPLAY").delete()
        val fb = File(root, "tmp/mtty-fb").apply { deleteRecursively(); mkdirs() }
        // The screen in a buffer of the app (step 3): the server draws into it, the app shows it with no copy. The
        // JNI library sends it when the server connects to the socket. Without the library: the screen file.
        xbufServer?.let { runCatching { it.close() } }
        xbufLink?.let { runCatching { it.close() } }
        desktopBuffer?.close()
        desktopBuffer = null
        val buffer = if (XBuffer.loaded && android.os.Build.VERSION.SDK_INT >= 29) Logs.tryLog("Desktop", "screen buffer ${w}x$h") {
            android.hardware.HardwareBuffer.create(w, h, android.hardware.HardwareBuffer.RGBX_8888, 1,
                android.hardware.HardwareBuffer.USAGE_CPU_READ_OFTEN or android.hardware.HardwareBuffer.USAGE_CPU_WRITE_OFTEN or
                    android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
        } else null
        val name = "mtty-xbuf-${context.packageName}"
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        if (buffer != null) {
            val server = android.net.LocalServerSocket(name).also { xbufServer = it }
            Thread({
                Logs.tryLog("Desktop", "screen buffer hand-over") {
                    val link = server.accept()
                    xbufLink = link
                    android.os.ParcelFileDescriptor.dup(link.fileDescriptor).use { sent.set(XBuffer.send(buffer, it.fd)) }
                }
                runCatching { server.close() }
            }, "xbuf").apply { isDaemon = true }.start()
        }
        // The server runs xkbcomp for the keymap. xkbcomp is in the Linux system: run it through fastroot. The server
        // gives paths of this side (the root folder of the system in front): they lose that part.
        val xkbcomp = File(files, "xkbcomp.sh")
        xkbcomp.writeText(
            "R=${sh(root.path)}\n" +
                "for a; do shift; case \$a in \"-R\$R\"*) a=\"-R\${a#-R\$R}\" ;; \"\$R\"*) a=\"\${a#\$R}\" ;; esac; set -- \"\$@\" \"\$a\"; done\n" +
                "exec ${linuxCmd(d, "/usr/bin/xkbcomp").joinToString(" ") { sh(it) }} \"\$@\"\n",
        )
        // -noreset: without it, the server resets when its last client closes and sets up the screen again. The
        // setup asks for the buffer again, but the app sends it once. At a cold start a short client (dbus-launch)
        // can close before fb.py connects: the reset found no buffer and the server stopped after 5 s (Task V).
        val pb = nativeEnv(ProcessBuilder(
            bin.path, ":$DESKTOP_DISPLAY", "-nolock", "-noreset", "-screen", "0", "${w}x${h}x24", *(if (buffer != null) emptyArray() else arrayOf("-fbdir", fb.path)),
            "-dpi", "144", "-nolisten", "tcp",
            "+extension", "DAMAGE", "+extension", "XFIXES", "+extension", "XTEST",
            "-xkbdir", "${root.path}/usr/share/X11/xkb", "-fp", "${root.path}/usr/share/fonts/X11/misc,built-ins",
        )).directory(root).redirectErrorStream(true).redirectOutput(File(root, "tmp/mtty-xserver.log"))
        pb.environment()["MTTY_SVC"] = "desktop"
        pb.environment()["MTTY_XKBCOMP"] = "sh ${xkbcomp.path}"
        pb.environment()["MTTY_XKM_DIR"] = "${root.path}/tmp"
        if (buffer != null) pb.environment()["MTTY_XBUF"] = name
        // A failed start frees the screen buffer and the socket of the buffer.
        fun fail(): Boolean { runCatching { xbufServer?.close() }; buffer?.close(); return false }
        val p = runCatching { pb.start() }.getOrElse { Logs.e("Desktop", "The native X server did not start", it); null } ?: return fail()
        // Ready: the socket exists, and the buffer went to the server (else the screen file exists).
        for (i in 0 until 40) {
            if (!p.isAlive) { Logs.w("Desktop", "The native X server stopped: /tmp/mtty-xserver.log"); return fail() }
            if (File(root, "tmp/.X11-unix/X$DESKTOP_DISPLAY").exists() && (if (buffer != null) sent.get() else File(fb, "Xvfb_screen0").exists())) {
                desktopBuffer = buffer
                return true
            }
            Thread.sleep(250)
        }
        p.destroy()
        return fail()
    }

    /** The screen buffer that the native X server draws into, while the desktop of this app process runs. */
    @Volatile private var desktopBuffer: android.hardware.HardwareBuffer? = null
    private var xbufServer: android.net.LocalServerSocket? = null
    /** The socket of the server to the app: it stays open while the server runs. */
    private var xbufLink: android.net.LocalSocket? = null

    /** The secret that the last desktop start wrote (see [startDesktop]); empty with no desktop. */
    private fun desktopToken(): String = installed.value?.let { runCatching { File(root(it), "root/.config/mtty/desktop-token").readText().trim() }.getOrNull() }.orEmpty()

    /** The link to the running desktop: the shared buffer of the native X server, the screen file of Xvfb, or VNC on [port]. */
    fun desktopLink(port: Int = DESKTOP_PORT): DesktopLink {
        val b = desktopBuffer
        val helper = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", DESKTOP_FB_PORT), 250) }; true }.getOrDefault(false)
        if (b != null && !b.isClosed && helper) return FbClient(null, b, DESKTOP_FB_PORT, desktopToken())
        desktopFbFile()?.let { return FbClient(it, null, DESKTOP_FB_PORT, desktopToken()) }
        return RfbClient(port, desktopToken())
    }

    /** Stops the desktop and waits until its port is closed: a new start must not find the old one. */
    suspend fun stopDesktop() = withContext(Dispatchers.IO) {
        killService("desktop")
        for (i in 0 until 20) { if (!desktopRunning()) break; Thread.sleep(250) }
    }

    internal fun sh(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private companion object {
        /** Arch Linux ARM mirrors that answered in a test. */
        val ARCH_MIRRORS = listOf("de4", "dk", "fr", "gr", "hu", "tw2", "ca.us", "fl.us")
    }
}
