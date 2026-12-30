package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Starts, monitors, restarts, and stops the mttyd daemon inside the userland.
 */
/** The daemon binary in the userland (`mttyd-go`, packed by setup/pack-mttyd.sh). */
private const val DAEMON = "/opt/mtty/mttyd/mttyd"
/** The pkill pattern of the daemon: the end of its command line. */
private const val DAEMON_PATTERN = "$DAEMON$"

private val INSTALL = Regex("^(/data/app/.+/lib/[^/]+)/lib[^/]+\\.so$")
/** The program with this /proc command line was started from an install of the app that is gone. */
internal fun fromOldInstall(cmdline: String, exists: (String) -> Boolean): Boolean =
    INSTALL.find(cmdline.substringBefore('\u0000'))?.let { !exists(it.groupValues[1]) } == true

internal class DaemonProcess(private val u: Userland) {
    private var mttyd: Process? = null
    /** The mttyd processes that the app ends itself: their SIGKILL is no sign of Android's child process limit. */
    /** Why Linux does not start on this phone (the sidepod self test failed), or null. The main screen shows it. */
    val startProblem = MutableStateFlow<String?>(null)
    private var selfTested = false

    /**
     * Runs /bin/true under sidepod, once in each app process and before the first mttyd start. An Android update can change
     * SELinux or seccomp so that the launcher cannot run: mttyd then never listens, and the app waited 15 s and named no cause.
     * Null: Linux runs. Else the reason, also in [startProblem].
     */
    private fun selfTest(d: Distro): String? {
        if (selfTested) return null
        // An Android update is what breaks the launcher: the test runs once for each Android build (200 to 350 ms), and
        // again after a start that failed.
        val mark = File(u.files, "selftest.fingerprint")
        if (runCatching { mark.readText() }.getOrNull() == Build.FINGERPRINT) { selfTested = true; return null }
        val problem = try {
            val p = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, "/bin/true"))).redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText().take(400)) } }.apply { start() }
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); "Linux did not answer in 5 s." }
            else { reader.join(500); if (p.exitValue() == 0) null else "Linux stopped with code ${p.exitValue()}. ${out.toString().trim().lineSequence().lastOrNull().orEmpty()}".trim() }
        } catch (e: Exception) { "Linux did not start: ${e.message}" }
        if (problem != null) { Logs.e("Userland", "sidepod self test failed: $problem"); mark.delete() }
        else { selfTested = true; Logs.tryLog("Userland", "self test mark") { mark.writeText(Build.FINGERPRINT) } }
        startProblem.value = problem
        return problem
    }

    /**
     * An app update moves the launcher to a new folder. Android ends our programs then, but on some phones the PTY host and its agents
     * live on: they start no program any more ("no such file"), and each new chat ends at once. They end here, before mttyd
     * starts; it opens the saved sessions again, as after every update.
     */
    private fun endOldInstall() {
        Logs.tryLog("Userland", "programs of an old install") {
            fun old() = File("/proc").list().orEmpty().mapNotNull { it.toIntOrNull() }.filter { pid ->
                runCatching { File("/proc/$pid/cmdline").readText() }.getOrNull()?.let { fromOldInstall(it) { dir -> File(dir).exists() } } == true
            }
            fun signal(pids: List<Int>, sig: Int) = pids.forEach { runCatching { android.system.Os.kill(it, sig) } }
            // The daemon first: it must not see its sessions end, or it forgets them.
            val all = old().ifEmpty { return@tryLog }
            Logs.w("Userland", "${all.size} programs of an old install still ran: they end")
            killDaemons()
            Thread.sleep(300)
            signal(old(), android.system.OsConstants.SIGTERM)
            Thread.sleep(500)
            signal(old(), android.system.OsConstants.SIGKILL)
        }
    }

    /** The SHA-1 of the packed mttyd tar, once per process (startMttydOnce). */
    /**
     * Stops the daemon. The pattern ends at the binary name: its bridge children (`mttyd acp-bridge ...`) keep running, as the
     * chats of the PTY host do.
     */
    private fun killDaemons() {
        Logs.tryLog("Userland", "pkill of $DAEMON_PATTERN") { ProcessBuilder("/system/bin/pkill", "-f", DAEMON_PATTERN).start().waitFor() }
    }
    @Volatile private var packedTarSha: ByteArray? = null

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length != 40) return null
        return runCatching { ByteArray(20) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() } }.getOrNull()
    }

    /** mttyd ended by itself (a crash, a kill): App takes it and starts mttyd again. */
    val mttydDied = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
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

    /** True when mttyd answers on its socket. mttyd of a previous run of the app still answers. */
    private fun listens(): Boolean = u.installed.value?.let { answers(u.mttydSocket(it)) } ?: false

    /**
     * Starts mttyd in the installed userland, if it does not run. The app's mttyd (the static binary, its helpers and
     * the shell hooks) is assets/mttyd.tar; each start unpacks it again, so an app update updates it.
     * Returns mttyd's token when mttyd answers on its socket, or null if it does not answer in 15 s.
     */
    suspend fun startMttyd(): String? = mttydLock.withLock { startMttydOnce() }

    /**
     * Settings, Advanced, Restart the engine: a hung mttyd stops and starts again. The sessions keep running: the PTY host
     * is its own process, and the new mttyd finds its sessions. Returns the token, or null when it does not answer.
     */
    suspend fun restartMttyd(): String? = mttydLock.withLock {
        withContext(Dispatchers.IO) {
            mttyd?.let { ownStops += it }
            mttyd = null
            killDaemons()
            var waited = 0
            while (listens() && waited < 40) { Thread.sleep(250); waited++ }
        }
        startMttydOnce()
    }

    /** The app and the restart watch can both start mttyd: one start at a time, or two daemons race for the socket. */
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
    fun syncTimeZoneNow(id: String? = null) { u.installed.value?.let { syncTimeZone(u.root(it), id ?: java.util.TimeZone.getDefault().id) } }

    private suspend fun startMttydOnce(): String? = withContext(Dispatchers.IO) {
        val d = u.installed.value?.takeIf { !u.halted } ?: return@withContext null
        endOldInstall()
        Logs.tryLog("Userland", "chmod 1777 of /tmp") { android.system.Os.chmod(File(u.root(d), "tmp").path, 1023) }
        // A system from an older install or a restore can still have "/" at 0700. Set it again at each start.
        Logs.tryLog("Userland", "mode of /") { u.fixRootMode(u.root(d)) }
        Logs.tryLog("Userland", "move of old names") { Migration.moveOldNames(u.root(d)) }
        syncTimeZone(u.root(d))
        val t0 = android.os.SystemClock.elapsedRealtime()
        if (!listens() && selfTest(d) != null) return@withContext null
        val tTest = android.os.SystemClock.elapsedRealtime()
        val tokenFile = File(u.root(d), "root/.config/mtty/token")
        val versionFile = File(u.files, "mttyd.version")
        // The daemon keeps one version file and one log here. Others are from its older name: they go.
        u.files.listFiles()?.filter { it.isFile && (it.name.endsWith(".version") || it.name.endsWith(".log")) && it.name != "mttyd.version" }?.forEach { it.delete() }
        try {
            // Use the build-time SHA-1 of assets/mttyd.tar so normal cold starts do 0 MB of asset hashing.
            val tarSha = packedTarSha ?: (hexToBytes(BuildConfig.MTTYD_TAR_SHA) ?: u.context.assets.open("mttyd.tar").use { inp ->
                val md = java.security.MessageDigest.getInstance("SHA-1")
                val buf = ByteArray(64 * 1024)
                while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                md.digest()
            }).also { packedTarSha = it }
            // A folder ~/.config/mtty/mttyd in the userland overrides the packed files, so mttyd changes with no
            // reinstall: edit the files there, then `pkill -f 'mttyd/mttyd$'`; the app starts mttyd again within 10 s.
            // The PTY host sessions keep running.
            val overlay = File(u.root(d), "root/.config/mtty/mttyd")
            val overlayFiles = if (overlay.isDirectory) overlay.walkTopDown().filter { it.isFile }.toList() else emptyList()
            val sha = java.security.MessageDigest.getInstance("SHA-1").apply {
                update(tarSha)
                overlayFiles.sortedBy { it.path }.forEach { update("${it.path}:${it.length()}:${it.lastModified()}".toByteArray()) }
            }
            val version = sha.digest().joinToString("") { "%02x".format(it) }
            // A mttyd that outlived the app keeps its sessions, and that is wanted. But after an app update it still runs the
            // old code: when the packed mttyd changed, stop the old one first.
            val changed = versionFile.takeIf { it.exists() }?.readText() != version
            if (changed) {
                mttyd?.let { ownStops += it }
                killDaemons()
                // A new daemon stops when the old one still answers, and the app stays unconnected. Wait for the socket itself,
                // not for a fixed time.
                var waited = 0
                while (listens() && waited < 20) { Thread.sleep(250); waited++ }
            }
            // A mttyd of the same version that still answers is the one to use: a second daemon could not bind anyway.
            if (mttyd?.isAlive != true && !listens()) {
                val dir = File(u.root(d), "opt/mtty/mttyd")
                // /opt/mtty holds only the daemon: a folder of an older name (before the rename to mttyd) goes, and so does
                // a leftover .new or .old of an unpack that stopped half way.
                dir.parentFile?.listFiles()?.filter { it.name != dir.name }?.forEach { it.deleteRecursively() }
                // Unpack beside the daemon folder, then swap: a full disk leaves the old daemon in place.
                val fresh = File(dir.parentFile, "mttyd.new").apply { mkdirs() }
                val old = File(dir.parentFile, "mttyd.old")
                val tarProc = ProcessBuilder("/system/bin/tar", "-xf", "-", "-C", fresh.path).redirectErrorStream(true)
                    .redirectOutput(File("/dev/null")).start()
                try {
                    u.context.assets.open("mttyd.tar").use { inp -> tarProc.outputStream.use { inp.copyTo(it) } }
                } catch (_: java.io.IOException) {
                    // tar may close stdin early on error; waitFor() below checks the exit code.
                }
                val rc = tarProc.waitFor()
                if (rc != 0) { fresh.deleteRecursively(); error("The unpack of mttyd failed (tar code $rc). Free some space.") }
                if (dir.exists() && !dir.renameTo(old)) { fresh.deleteRecursively(); error("The old mttyd folder did not move.") }
                if (!fresh.renameTo(dir)) { old.renameTo(dir); fresh.deleteRecursively(); error("The new mttyd folder did not move.") }
                old.deleteRecursively()
                versionFile.writeText(version) // only after a good unpack: a failed one tries again at the next start
                // copyTo keeps no file mode: a program of the overlay (the daemon binary) gets its exec bit again.
                overlayFiles.forEach { f ->
                    val to = f.copyTo(File(dir, f.relativeTo(overlay).path).apply { parentFile?.mkdirs() }, overwrite = true)
                    if (f.canExecute()) to.setExecutable(true, true)
                }
                mttyd = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, "/bin/bash", "-c", "cd /opt/mtty/mttyd && MTTYD_DIR=/opt/mtty/mttyd exec $DAEMON")))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(Logs.file(u.context, "mttyd.log"))).start()
                    .also { pr ->
                        Thread {
                            val c = pr.waitFor()
                            Logs.w("Mttyd", "mttyd ended with code $c")
                            val own = ownStops.remove(pr)
                            if (c == 137 && !own) phantomKill(u.context)
                            if (!own) mttydDied.trySend(Unit) // App starts it again at once, not after its 10 s wait
                        }.start()
                    }
            }
        } catch (e: Exception) {
            Logs.e("Mttyd", "mttyd did not start", e)
            return@withContext null
        }
        // The token file is there before the new daemon listens: the socket is the sign that mttyd is ready.
        val tSpawn = android.os.SystemClock.elapsedRealtime()
        // A start that never listens tests Linux again at the next start (selfTest).
        // Fast backoff (15 -> 25 -> 50 -> 100 ms) up to 15 s so a quick daemon start connects without waiting 100 ms.
        val deadline = tSpawn + 15_000L
        val backoff = longArrayOf(15L, 25L, 50L, 100L)
        var step = 0
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (listens() && tokenFile.exists() && tokenFile.length() > 0) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - tSpawn > 100) Logs.i("Mttyd", "start: self test ${tTest - t0} ms, unpack and spawn ${tSpawn - tTest} ms, until it listens ${now - tSpawn} ms")
                return@withContext tokenFile.readText().trim()
            }
            Thread.sleep(backoff[minOf(step++, backoff.lastIndex)])
        }
        File(u.files, "selftest.fingerprint").delete(); selfTested = false
        null
    }

    /**
     * Stops mttyd: SIGTERM to the daemon. pkill reaches only the app's own processes.
     */
    fun stopMttyd() {
        val p = mttyd
        mttyd = null
        if (p != null) ownStops += p
        // Always: an mttyd of a previous app process has no Process handle here, and the hung-daemon recovery must reach it too.
        killDaemons()
        if (p != null && !p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
    }

    /**
     * Stops everything this app runs in the userland: mttyd, the PTY host and the agents. Unlike [stopMttyd] it also stops an
     * mttyd that outlived the app. pkill reaches only the app's own processes.
     */
    fun stopAll() {
        mttyd?.let { ownStops += it }
        mttyd = null
        // The native X server is no Linux program: the patterns below do not match it.
        u.killService("desktop")
        // Every Linux program runs under sidepod: ENGINE_PATTERN matches the shim and the launcher, so programs whose parent is gone (a dbus-daemon of the desktop) end too. pkill reaches
        // only the processes of this app. A program that ignores SIGTERM gets SIGKILL after the wait.
        for (pattern in listOf(DAEMON_PATTERN, ENGINE_PATTERN)) Logs.tryLog("Userland", "pkill of $pattern") { ProcessBuilder("/system/bin/pkill", "-f", pattern).start().waitFor() }
        Thread.sleep(500)
        Logs.tryLog("Userland", "pkill -9 of $ENGINE_PATTERN") { ProcessBuilder("/system/bin/pkill", "-9", "-f", ENGINE_PATTERN).start().waitFor() }
    }
}
