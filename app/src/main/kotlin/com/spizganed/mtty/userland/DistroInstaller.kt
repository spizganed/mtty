package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Downloads, checks, unpacks, and sets up Ubuntu under fastroot, and fixes the file modes of an older install.
 */
internal class DistroInstaller(private val u: Userland) {
    /** The one system that mtty installs. */
    private val d = Distro.Ubuntu

    /** Runs the install. Returns true when all steps are done. */
    suspend fun install(modules: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        val extra = MODULES.filter { it.id in modules }
        val work = mutableListOf<Pair<String, (Int) -> Unit>>(
            "Download ${d.label}" to { i -> downloadAndUnpack(i) },
            "Unpack" to { i ->
                // A tarball that does not unpack is bad: delete it, so a retry downloads it again.
                try { unpack(i) } catch (e: Exception) { u.tarball(d).delete(); u.mark(d, 0).delete(); throw e }
                u.tarball(d).delete()
            },
            "Set up the package manager" to { i -> shell(i, SETUP) },
            "Update the system, install bash, tmux, node, git, curl, gh, glab, fastfetch, python3 and tools for agents" to { i -> shell(i, PACKAGES) },
        )
        for (m in extra) work += "Optional: ${m.label}" to { i: Int -> shell(i, u.moduleScript(m)) }
        u.steps.value = work.mapIndexed { i, (name, _) -> Step(name, if (u.mark(d, i).exists()) Step.State.Done else Step.State.Waiting) }
        u.running.value = true
        u.log.value = emptyList()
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
            // The first install is the one in use. Beside an older system it waits until the user picks it (Settings, Advanced, Ubuntu).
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

    @Volatile private var totalBytes = 0L

    /**
     * Step [i] is the download, step i + 1 the unpack. The download ends first and checks the signed sum;
     * only a checked tarball is unpacked, into a staging folder that replaces the root folder when it is whole.
     */
    private fun downloadAndUnpack(i: Int) {
        download(i)
        if (u.mark(d, i + 1).exists()) return
        u.updateStep(i + 1) { it.copy(state = Step.State.Running, progress = null, detail = "") }
        try {
            unpack(i + 1)
        } catch (e: Throwable) {
            u.tarball(d).delete(); File(u.tarball(d).path + ".part").delete() // a retry downloads again
            u.updateStep(i + 1) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }
            throw e
        }
        u.tarball(d).delete()
        u.mark(d, i + 1).createNewFile()
        u.updateStep(i + 1) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
    }

    private fun download(i: Int) {
        val base = "https://cdimage.ubuntu.com/ubuntu-base/releases/26.04.1/release"
        val name = "ubuntu-base-26.04.1-base-arm64.tar.gz"
        val sums = File(u.files, "ubuntu.sums").apply { writeBytes(request("$base/SHA256SUMS")) }
        check(sums, request("$base/SHA256SUMS.gpg"), "ubuntu-cdimage.gpg")
        val want = sums.readLines().firstOrNull { it.endsWith(name) }?.take(64) ?: error("$name is not in SHA256SUMS")
        sums.delete()
        val f = fetch("$base/$name", u.tarball(d), i)
        if (sha256(f) != want) { f.delete(); error("The Ubuntu download is damaged. Try again.") }
    }

    private fun request(url: String): ByteArray {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000 // no timeout would hang the install for ever
        }
        try {
            val code = c.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code for $url")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    /** Downloads [url] to [f]. A .part file from a broken download resumes with HTTP Range. */
    private fun fetch(url: String, f: File, i: Int): File {
        if (f.exists()) { totalBytes = f.length(); return f }
        val part = File(f.path + ".part")
        val have = part.length()
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        try {
            val code = c.responseCode
            // 416: the .part file is no good for a range (it is as long as the file, or longer). Start again at the next try.
            if (code == 416) { part.delete(); error("The partial download did not fit. Try again.") }
            if (code !in 200..299) throw java.io.IOException("HTTP $code for $url")
            val append = code == 206
            val total = if (c.contentLengthLong >= 0) c.contentLengthLong + (if (append) have else 0) else -1L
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
                            u.stepProgress(i, done, total, if (total > 0) "${done shr 20} of ${total shr 20} MB" else "${done shr 20} MB")
                        }
                    }
                }
            }
            if (total > 0 && done != total) error("The download stopped at ${done shr 20} of ${total shr 20} MB. Try again.")
        } finally { c.disconnect() }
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

    /** Counts the bytes read from [input]: the position in the tarball for the progress bar. */
    private class CountingStream(private val input: java.io.InputStream) : java.io.InputStream() {
        @Volatile var pos = 0L
        override fun read(): Int = input.read().also { if (it >= 0) pos++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) pos += it }
        override fun close() = input.close()
    }

    /** Deletes [dir] with all below it. The tarballs have read-only folders: they are made writable first. */
    private fun wipe(dir: File) {
        if (!dir.exists()) return
        dir.walkTopDown().forEach { it.setWritable(true) }
        dir.deleteRecursively()
    }

    /**
     * Unpacks the tarball with [TarExtract], with plain file calls of the app: no program of the system runs yet. It unpacks into
     * a staging folder beside the root folder; only a whole unpack replaces the root folder, so a failure leaves nothing half done.
     */
    private fun unpack(i: Int) {
        val root = u.root(d)
        val staging = File(root.parentFile, root.name + ".staging")
        wipe(staging)
        staging.mkdirs()
        try {
            var shown = 0L
            val total = u.tarball(d).length()
            totalBytes = total
            CountingStream(java.io.FileInputStream(u.tarball(d))).use { tail ->
                GZIPInputStream(tail, 1 shl 16).use { gz ->
                    TarExtract.extract(gz, staging, emptyList(), owners = true) {
                        val now = System.nanoTime()
                        if (now - shown > 200_000_000L) { shown = now; u.stepProgress(i, tail.pos, total, if (total > 0) "${tail.pos * 100 / total}%" else "") }
                    }
                }
            }
            if (!File(staging, "usr/bin/bash").exists()) error("The unpack failed. Free some space, then try again.")
            u.fixRootMode(staging)
            // /tmp is 1777: without the sticky bit Claude Code turns cross-session messaging off and warns about it.
            File(staging, "tmp").apply { mkdirs(); android.system.Os.chmod(path, 1023) }
            File(u.files, "shm").apply { mkdirs(); android.system.Os.chmod(path, 1023) }
            File(staging, "etc/resolv.conf").apply { delete(); writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n") }
            File(staging, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
            for (f in listOf("etc/resolv.conf", "etc/hosts")) android.system.Os.chmod(File(staging, f).path, 420) // 0644: every user reads them
            Owners.markModesKept(staging)
            wipe(root)
            if (!staging.renameTo(root)) error("The new system folder did not move into place. Free some space, then try again.")
        } catch (e: Throwable) {
            wipe(staging)
            throw e
        }
    }

    /**
     * Downloads the tarball again and gives each file that the old unpack left at 0600
     * the mode and the owner of the tarball. Files of later packages have their modes already: dpkg sets them. Then the
     * system is marked (Owners.modesFile), and fastroot checks the rights of fake users there. Returns the number of files.
     */
    suspend fun fixModes(): Int? = withContext(Dispatchers.IO) {
        u.steps.value = listOf(Step("Download ${d.label}"), Step("Fix the file modes"))
        u.log.value = emptyList()
        u.running.value = true
        try {
            u.updateStep(0) { it.copy(state = Step.State.Running) }
            try { download(0) } catch (e: Exception) { u.updateStep(0) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }; return@withContext null }
            u.updateStep(0) { it.copy(state = Step.State.Done, progress = 1f, detail = "") }
            u.updateStep(1) { it.copy(state = Step.State.Running) }
            var n = 0
            var miss = 0
            var all = 0
            try {
                GZIPInputStream(u.tarball(d).inputStream(), 1 shl 16).use { gz ->
                    TarExtract.extract(gz, u.root(d), emptyList(), owners = true, fixModes = true, onFixed = { if (it) n++ else miss++ }, onEntry = { all++ })
                }
            } catch (e: Exception) { u.updateStep(1) { it.copy(state = Step.State.Failed, detail = e.message ?: e.toString()) }; return@withContext null }
            u.tarball(d).delete()
            n += guessModes(File(u.root(d), "usr"))
            u.fixRootMode(u.root(d))
            for (f in listOf("etc/hosts", "etc/resolv.conf")) File(u.root(d), f).takeIf { it.isFile }?.let { android.system.Os.chmod(it.path, 420) }
            // A tarball much newer than the install: the modes by path are a poor guess. The rights checks stay off then.
            // The release is pinned, so a mismatch is rare.
            if (miss > all / 10) {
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

    /** Runs [script] with bash inside the system. The last output line is the step detail. */
    private fun shell(i: Int, script: String) {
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

    private companion object {
        // No download sandbox: its user _apt cannot read the lists folder in the Linux system of the app, and every update
        // warned "Download is performed unsandboxed as root" (T-04).
        val SETUP = """
            echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/90mtty-sandbox
            apt-get update
        """.trimIndent()

        /** Tools that agents (Claude Code, Codex) call often: python, search, JSON, archives, network, processes, an editor. */
        const val AGENT_TOOLS = "python3 python3-venv python3-pip ripgrep fd-find jq unzip zip xz-utils file wget openssh-client rsync sqlite3 psmisc lsof iproute2 iputils-ping bind9-dnsutils nano patch bc htop"

        // Skip docs, info files and non-English locales (dpkg excludes them for this and later installs), then clean the cache.
        // Man pages stay. The Ubuntu image skips them in its own excludes file: that one goes.
        // /bin/sh is dash: scripts start 3 times faster than with bash.
        // A name of AGENT_TOOLS that a release lacks must not stop the setup: the script then tries one by one.
        val PACKAGES = """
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
            T="$AGENT_TOOLS"; apt-get -y install --no-install-recommends ${'$'}T || for p in ${'$'}T; do apt-get -y install --no-install-recommends ${'$'}p || true; done
            # Ubuntu's base packages came without their man pages: install the ones of the common commands again.
            [ ${'$'}minimized = 1 ] && apt-get -y install --reinstall --no-install-recommends coreutils bash grep sed findutils tar gzip util-linux diffutils procps
            rm -rf /usr/share/doc/* /usr/share/info/*
            find /usr/share/locale -mindepth 1 -maxdepth 1 ! -name 'en*' ! -name locale.alias -exec rm -rf {} +
            apt-get clean
        """.trimIndent()
    }
}
