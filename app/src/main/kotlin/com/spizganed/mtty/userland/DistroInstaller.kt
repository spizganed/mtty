package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads, checks, unpacks, and sets up Linux distros under fastroot, and fixes file modes for older installs.
 */
internal class DistroInstaller(private val u: Userland) {
    /** Runs the install of [d]. Returns true when all steps are done. */
    suspend fun install(d: Distro, modules: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        val extra = MODULES.filter { it.id in modules && d in it.distros }
        val work = mutableListOf<Pair<String, (Int) -> Unit>>(
            "Download ${d.label}" to { i -> downloadAndUnpack(d, i) },
            "Unpack" to { i ->
                // A tarball that does not unpack is bad: delete it, so a retry downloads it again.
                try { unpack(d, i) } catch (e: Exception) { u.tarball(d).delete(); u.mark(d, 0).delete(); throw e }
                u.tarball(d).delete()
            },
            "Set up the package manager" to { i -> shell(i, d, setupScript(d)) },
            "Update the system, install bash, tmux, node, git, curl, gh, glab, fastfetch, python3 and tools for agents" to { i -> shell(i, d, packagesScript(d)) },
        )
        for (m in extra) work += "Optional: ${m.label}" to { i: Int -> shell(i, d, u.moduleScript(m)) }
        u.steps.value = work.mapIndexed { i, (name, _) -> Step(name, if (u.mark(d, i).exists()) Step.State.Done else Step.State.Waiting) }
        u.running.value = true
        u.log.value = emptyList()
        downloadDone = u.mark(d, 0).exists()
        stopUnpack = false
        try {
            for ((i, w) in work.withIndex()) {
                if (u.mark(d, i).exists()) continue
                u.updateStep(i) { it.copy(state = Step.State.Running, progress = null, detail = "") }
                try {
                    w.second(i)
                } catch (e: Throwable) {
                    u.updateStep(i) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }
                    return@withContext false
                }
                u.mark(d, i).createNewFile()
                u.updateStep(i) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
            }
            // The first install is the one in use. A second one waits until the user picks it (Settings, Linux systems).
            if (u.installed.value == null) {
                u.prefs.edit().putString("distro", d.name).apply()
                u.installed.value = d
            }
            // Open Files apps list the new Linux system at once.
            notifySystemFilesRoots(u.context)
            true
        } finally {
            u.running.value = false
        }
    }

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
        if (u.mark(d, i + 1).exists()) { download(d, i); return }
        var failure: Throwable? = null
        u.updateStep(i + 1) { it.copy(state = Step.State.Running, progress = null, detail = "") }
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
            u.tarball(d).delete(); File(u.tarball(d).path + ".part").delete() // a retry downloads again
            u.updateStep(i + 1) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }
            throw e
        }
        u.tarball(d).delete()
        u.mark(d, i + 1).createNewFile()
        u.updateStep(i + 1) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
    }

    private fun download(d: Distro, i: Int) {
        when (d) {
            // The LXC image server (linuxcontainers.org) builds Arch arm64 each day: rootfs.tar.xz, about 170 MB, no kernel.
            // SHA256SUMS has a signature of the key "LXC pre-built images" (assets/lxc-images.gpg); the file must match its sum.
            Distro.Arch -> {
                val path = "os/ArchLinuxARM-aarch64-latest.tar.gz"
                val mirror = fastestMirror(path)
                u.prefs.edit().putString("archMirror", mirror).apply()
                lxcImage("archlinux", d, i)
            }
            // The official Docker image of Fedora (made by the Fedora project): one layer.
            Distro.Fedora -> dockerLayer("library/fedora", "45", d, i)
            Distro.Ubuntu -> {
                val base = "https://cdimage.ubuntu.com/ubuntu-base/releases/26.04.1/release"
                val name = "ubuntu-base-26.04.1-base-arm64.tar.gz"
                val sums = File(u.files, "ubuntu.sums").apply { writeBytes(request("$base/SHA256SUMS", emptyMap())) }
                check(sums, request("$base/SHA256SUMS.gpg", emptyMap()), "ubuntu-cdimage.gpg")
                val want = sums.readLines().firstOrNull { it.endsWith(name) }?.take(64) ?: error("$name is not in SHA256SUMS")
                sums.delete()
                val f = fetch("$base/$name", u.tarball(d), i)
                if (sha256(f) != want) { f.delete(); error("The Ubuntu download is damaged. Try again.") }
            }
            // Debian's official Docker rootfs has no signature of its own: HTTPS from GitHub is the check.
            Distro.Debian -> fetch(
                "https://github.com/debuerreotype/docker-debian-artifacts/raw/dist-arm64v8/trixie/oci/blobs/rootfs.tar.gz",
                u.tarball(d), i,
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
        val f = fetch("$reg/blobs/$layer", u.tarball(d), i, auth)
        if (sha256(f) != layer.removePrefix("sha256:")) { f.delete(); error("The ${d.label} download is damaged. Try again.") }
    }

    /** Downloads the newest arm64 rootfs of [name] from the LXC image server to the tarball of [d], after the signature and sum checks. */
    private fun lxcImage(name: String, d: Distro, i: Int) {
        val host = "https://images.linuxcontainers.org"
        val dir = String(request("$host/meta/1.0/index-system", emptyMap())).lines()
            .firstOrNull { it.startsWith("$name;current;arm64;default;") }?.substringAfterLast(';') ?: error("The LXC server has no arm64 image of $name.")
        val sums = File(u.files, "$name.sums").apply { writeBytes(request("$host$dir" + "SHA256SUMS", emptyMap())) }
        check(sums, request("$host$dir" + "SHA256SUMS.asc", emptyMap()), "lxc-images.gpg")
        val want = sums.readLines().firstOrNull { it.endsWith(" rootfs.tar.xz") }?.take(64) ?: error("rootfs.tar.xz is not in SHA256SUMS")
        sums.delete()
        val f = fetch("$host${dir}rootfs.tar.xz", u.tarball(d), i)
        if (sha256(f) != want) { f.delete(); error("The ${d.label} download is damaged. Try again.") }
    }

    /** The unpacked stream of the tarball of [d]: Arch comes as xz (the LXC image), the others as gzip. */
    private fun unzip(d: Distro, input: java.io.InputStream): java.io.InputStream =
        if (d == Distro.Arch) org.tukaani.xz.XZInputStream(java.io.BufferedInputStream(input, 1 shl 16)) else java.util.zip.GZIPInputStream(input, 1 shl 16)

    /** MB/s of a 1 MB request; 0 if the mirror fails. The order is right, the value is low (TCP slow start). */
    /** Probes all [ARCH_MIRRORS] at once (3 s each) and returns the fastest that answered; the first one when none did. */
    private fun fastestMirror(path: String): String {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(ARCH_MIRRORS.size)
        try {
            val jobs = ARCH_MIRRORS.map { m -> m to pool.submit<Double> { speed("http://$m.mirror.archlinuxarm.org/$path", 3000) } }
            return jobs.maxBy { (_, f) -> runCatching { f.get() }.getOrDefault(0.0) }.first
        } finally { pool.shutdownNow() }
    }

    private fun speed(url: String, timeoutMs: Int = 10000): Double = runCatching {
        val t0 = System.nanoTime()
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = minOf(5000, timeoutMs); readTimeout = timeoutMs; setRequestProperty("Range", "bytes=0-1048575")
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
                        u.stepProgress(i, done, total, "${done shr 20} of ${total shr 20} MB")
                    }
                }
            }
        }
        if (total > 0 && done != total) error("The download stopped at ${done shr 20} of ${total shr 20} MB. Try again.")
        part.renameTo(f)
        return f
    }

    private fun check(f: File, sig: ByteArray, key: String) {
        if (Pgp.verify(f, sig, u.context.assets.open(key).readBytes()) == null) {
            f.delete()
            error("The signature of ${f.name} is bad. The file is deleted. Try again.")
        }
    }

    private fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").run {
        f.inputStream().use { i -> val buf = ByteArray(1 shl 16); while (true) { val r = i.read(buf); if (r < 0) break; update(buf, 0, r) } }
        digest().joinToString("") { "%02x".format(it) }
    }

    // Unpack and mode fix ---------------------------------------------------------------------------------------

    /** Reads the tarball of [d] as it grows. It ends when the download is done; it fails when the download stops. */
    private inner class TailStream(private val d: Distro) : java.io.InputStream() {
        private var file: java.io.FileInputStream? = null
        var pos = 0L

        private fun open(): java.io.FileInputStream {
            while (true) {
                if (stopUnpack) throw java.io.IOException("The download stopped.")
                for (f in listOf(u.tarball(d), File(u.tarball(d).path + ".part"))) {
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

    /** Unpacks the tarball with [TarExtract], with plain file calls of the app: no program of the system runs yet. */
    private fun unpack(d: Distro, i: Int) {
        val root = u.root(d)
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
                    if (now - shown > 200_000_000L) { shown = now; u.stepProgress(i, tail.pos, totalBytes, if (totalBytes > 0) "${tail.pos * 100 / totalBytes}%" else "") }
                }
            }
        }
        if (!File(root, "usr/bin/bash").exists()) error("The unpack failed. Free some space, then try again.")
        u.fixRootMode(root)
        // /tmp is 1777: without the sticky bit Claude Code turns cross-session messaging off and warns about it.
        File(root, "tmp").apply { mkdirs(); android.system.Os.chmod(path, 1023) }
        File(u.files, "shm").apply { mkdirs(); setWritable(true, false) }
        File(root, "etc/resolv.conf").apply { delete(); writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n") }
        File(root, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        for (f in listOf("etc/resolv.conf", "etc/hosts")) android.system.Os.chmod(File(root, f).path, 420) // 0644: every user reads them
        Owners.markModesKept(root)
    }

    /**
     * Downloads the tarball of [d] again and gives each file that the old unpack left at 0600
     * the mode and the owner of the tarball. Files of later packages have their modes already: dpkg sets them. Then the
     * system is marked (Owners.modesFile), and fastroot checks the rights of fake users there. Returns the number of files.
     */
    suspend fun fixModes(d: Distro): Int? = withContext(Dispatchers.IO) {
        u.steps.value = listOf(Step("Download ${d.label}"), Step("Fix the file modes"))
        u.log.value = emptyList()
        u.running.value = true
        downloadDone = true
        try {
            u.updateStep(0) { it.copy(state = Step.State.Running) }
            try { download(d, 0) } catch (e: Exception) { u.updateStep(0) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }; return@withContext null }
            u.updateStep(0) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
            u.updateStep(1) { it.copy(state = Step.State.Running) }
            var n = 0
            var miss = 0
            var all = 0
            try {
                unzip(d, u.tarball(d).inputStream()).use { gz ->
                    TarExtract.extract(gz, u.root(d), emptyList(), owners = true, fixModes = true, onFixed = { if (it) n++ else miss++ }, onEntry = { all++ })
                }
            } catch (e: Exception) { u.updateStep(1) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }; return@withContext null }
            u.tarball(d).delete()
            n += guessModes(File(u.root(d), "usr"))
            u.fixRootMode(u.root(d))
            for (f in listOf("etc/hosts", "etc/resolv.conf")) File(u.root(d), f).takeIf { it.isFile }?.let { android.system.Os.chmod(it.path, 420) }
            // A tarball much newer than the install: the modes by path are a poor guess. The rights checks stay off then.
            // Ubuntu has a pinned release, so a mismatch is rare. The Debian tarball is a moving branch: a point release
            // changes many files, but the mode of a path hardly ever changes, so Debian gets a wider limit.
            val limit = if (d == Distro.Debian) all / 2 else all / 10
            if (miss > limit) {
                u.updateStep(1) { it.copy(state = Step.State.Failed, detail = "The download is newer than this system: $miss files do not match. The modes are set, but not marked.") }
                return@withContext null
            }
            Owners.markModesKept(u.root(d))
            u.updateStep(1) { it.copy(state = Step.State.Done, progress = 1f, detail = "$n files") }
            n
        } finally {
            u.running.value = false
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
        val p = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, sh, "-c", "set -e\n$script"))).redirectErrorStream(true).start()
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { line ->
            val l = line.substringAfterLast('\r').trim()
            if (l.isEmpty()) return@forEachLine
            tail.addLast(l); if (tail.size > 8) tail.removeFirst()
            u.logLine(l)
            u.updateStep(i) { it.copy(detail = l.take(120)) }
        }
        val rc = p.waitFor()
        if (rc != 0) error("Exit code $rc: ${tail.joinToString(" / ")}")
    }

    private fun mirrorList(): String {
        val first = u.prefs.getString("archMirror", "de4")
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

    private companion object {
        /** Arch Linux ARM mirrors that answered in a test. */
        val ARCH_MIRRORS = listOf("de4", "dk", "fr", "gr", "hu", "tw2", "ca.us", "fl.us")
    }
}
