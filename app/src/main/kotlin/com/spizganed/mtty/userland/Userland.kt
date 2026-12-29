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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/** The SOCKS5 proxy of Tailscale in the Linux system. */
const val TS_SOCKS = BuildConfig.TS_SOCKS_PORT

/**
 * A Linux system. mtty installs only Ubuntu (docs/DISTROS.md). The others are old: a phone that has one keeps it, with no way to install it.
 * Do not rename or remove an entry: the name is the folder and the saved choice of an existing install.
 */
enum class Distro(val label: String) {
    Ubuntu("Ubuntu 26.04 LTS"),
    Debian("Debian 13"),
    Fedora("Fedora 45"),
    Arch("Arch Linux"),
    ;

    /** The key of its mark in Brands.kt. */
    val brand get() = name.lowercase()
}

/** A desktop of the desktop module. It is a folder of files in the Linux system (see assets/desktops/README.txt). */
data class DesktopDef(val id: String, val label: String, val line: String, val sizeMb: Int, val probe: String)

/** How a desktop looks: the [size] of what is on it (1: normal), and the [width] of its screen in pixels (null: that of the phone). */
data class DesktopLook(val size: Float = 1f, val width: Int? = null) {
    companion object {
        val SIZES = listOf("Small" to 0.75f, "Normal" to 1f, "Large" to 1.25f)
        val WIDTHS = listOf("Full" to null, "Medium" to 1600, "Low" to 1280)
        /** The normal scale at a screen width: the rule of assets/desktops/screen.sh. */
        fun scaleAt(width: Int?) = minOf(2f, 2f * (width ?: 2400) / 2400)
    }
}

/**
 * An optional module: a big install that the user picks at setup or later in Settings. The script is
 * assets/modules/<id>.sh (copied from mttyd/modules by setup/pack-mttyd.sh). [probe] is a path from the root of the
 * system that exists when the module is installed. [distros] lists the distro ids it supports.
 */
data class ModuleDef(val id: String, val label: String, val line: String, val sizeMb: Int, val probe: String, val distros: Set<Distro>)

val MODULES = listOf(
    ModuleDef(
        "android-builds", "Android app builds",
        "JDK 21 and Android SDK, without Gradle.",
        700, "root/android-sdk/cmdline-tools/latest/bin/sdkmanager", setOf(Distro.Debian, Distro.Ubuntu),
    ),
)

/** What [Userland.copyHome] copies. */
enum class CopyWhat { Everything, Projects, Logins }

/** One step of the install. [progress] is 0 to 1, or null when the step cannot measure it. */
data class Step(val name: String, val state: State = State.Waiting, val progress: Float? = null, val detail: String = "") {
    enum class State { Waiting, Running, Done, Failed }
}

/**
 * Each Linux program has this in its command line: the shim (libsidepod.so) and the launcher (libsidepod-launch.so). libfastroot is the
 * name up to 3.9.0: a program of the old build can still run after an app update.
 */
internal const val ENGINE_PATTERN = "lib(sidepod|fastroot)"

/**
 * The Linux userland under sidepod: install (download, check, unpack, set up, packages, Claude Code) and mttyd.
 * The distro lives in files/<distro>; its /root is the user's home. Each finished step leaves a mark file, so a
 * new start after a failure goes on from the failed step.
 */
class Userland(internal val context: Context) {
    internal val files = context.filesDir
    internal val nld = context.applicationInfo.nativeLibraryDir
    internal val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)

    /** The installed distro, or null before the install ends. */
    val installed = MutableStateFlow(prefs.getString("distro", null)?.let { n -> Distro.entries.firstOrNull { it.name == n } })

    val steps = MutableStateFlow<List<Step>>(emptyList())
    val running = MutableStateFlow(false)
    /** The output of the install steps and of a module install, the last 200 lines: the app shows it when a step fails ([UiLogScreen]). */
    val log = MutableStateFlow<List<String>>(emptyList())
    internal fun logLine(l: String) { log.value = (log.value + l).takeLast(200) }

    /** True from [App.stopLinux] until the app restarts: no program of the Linux system starts. */
    @Volatile var halted = false

    private val installer = DistroInstaller(this)
    private val daemon = DaemonProcess(this)
    private val tailscale = TailscaleHost(this)
    private val desktop = DesktopHost(this)

    fun root(d: Distro) = File(files, d.name.lowercase())

    /** The socket of mttyd: the link of the app. The port is for the programs of the Linux system. */
    fun mttydSocket(d: Distro) = File(root(d), "root/.config/mtty/mttyd.sock")

    internal fun mark(d: Distro, step: Int) = File(files, "${d.name.lowercase()}.step$step")

    internal fun tarball(d: Distro) = File(files, "${d.name.lowercase()}.tar.gz")

    /** The tarball has no entry for "/" itself, so it keeps the 0700 of the host folder. A fake user needs x on "/": set 0755. */
    internal fun fixRootMode(root: File) { android.system.Os.chmod(root.path, 493) }

    /** True when every install step of [d] is done. */
    fun isInstalled(d: Distro) = mark(d, 3).exists()

    /** Makes [d] the system in use at the next start of the app. The caller stops everything and restarts the app. */
    fun use(d: Distro) {
        invalidateLibCache(d)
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
        invalidateLibCache(d)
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
        // The Android SDK has no Process.pid(): read the field of the libcore implementation (ProcessImpl.pid).
        val pid = runCatching { p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p) }.getOrNull()
        val all = if (pid != null) {
            val children = HashMap<Int, ArrayList<Int>>()
            File("/proc").list()?.forEach { name ->
                val child = name.toIntOrNull() ?: return@forEach
                val stat = runCatching { File("/proc/$name/stat").readText() }.getOrNull() ?: return@forEach
                val rp = stat.lastIndexOf(')')
                if (rp < 0 || rp + 2 >= stat.length) return@forEach
                // After ") ": state (0), ppid (1)
                val rest = stat.substring(rp + 2)
                val sp1 = rest.indexOf(' ')
                if (sp1 < 0) return@forEach
                val sp2 = rest.indexOf(' ', sp1 + 1)
                val ppid = (if (sp2 < 0) rest.substring(sp1 + 1) else rest.substring(sp1 + 1, sp2)).toIntOrNull() ?: return@forEach
                children.getOrPut(ppid) { ArrayList() }.add(child)
            }
            val out = ArrayList<Int>()
            val queue = ArrayDeque<Int>()
            queue.add(pid)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                children[cur]?.forEach { c -> out.add(c); queue.add(c) }
            }
            out
        } else emptyList()
        p.destroyForcibly()
        all.forEach { runCatching { android.os.Process.killProcess(it) } }
    }

    /**
     * Runs [command] with bash inside [d] and sends each output line to [onLine]. [started] gets the process,
     * so the caller can stop it. [extra]: more "host:guest" folders. Returns the exit code, or -1 when the process did not start.
     */
    fun runIn(d: Distro, command: String, started: (Process) -> Unit = {}, extra: List<String> = emptyList(), onLine: (String) -> Unit): Int = runCatching {
        val p = nativeEnv(ProcessBuilder(linuxCmd(d, "/bin/bash", "-c", command, extra = extra))).redirectErrorStream(true).start()
        started(p)
        // [onLine] throws to cancel: the program must end with it.
        try { p.inputStream.bufferedReader().forEachLine { onLine(it) } } catch (e: Exception) { killTree(p); throw e }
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
            trap 'rm -rf "${'$'}keep"' EXIT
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
            # --hard-dereference stores each hard link as a file, symlinks stay links. sidepod keeps a hard link as a symlink
            # to a hidden .l2s.* file (packages/sidepod/docs/GAPS.md): those helper files stay out.
            if [ ${'$'}# -gt 0 ]; then
              # tar exits 1 when a file changed while it read it (an agent writes): the copy is still good. 2 and more fail.
              { r=0; tar --hard-dereference --exclude='.l2s.*' -cvf - "${'$'}@" || r=${'$'}?; [ ${'$'}r -le 1 ]; } | tar -xpf - -C /mnt/mtty-to
            fi
            # Such a system can keep a hard link as a symlink to a hidden .l2s.* file with an absolute path. The tar above leaves the
            # .l2s files out, so such a link breaks in the target: store the content of the file in its place.
            if [ ${'$'}# -gt 0 ]; then
              find "${'$'}@" -type l -lname '*/.l2s.*' -print0 2>/dev/null | tar --null -T - -chf - | tar -xpf - -C /mnt/mtty-to || true
            fi
            # The session folders of Claude can be symlinks into a sync folder. A part copy has no sync folder: it copies
            # their current files, not the links. The whole setup brings the sync folder, so the links stay links.
            if [ -d .claude/projects ] && [ "$what" != Everything ]; then
              { r=0; tar --exclude='.l2s.*' -chvf - .claude/projects || r=${'$'}?; [ ${'$'}r -le 1 ]; } | tar -xpf - -C /mnt/mtty-to
            fi
            for k in token mttyd.port; do
              if [ -e ${'$'}keep/${'$'}k ]; then cp -p ${'$'}keep/${'$'}k /mnt/mtty-to/.config/mtty/; fi
            done
            ${if (what == CopyWhat.Everything) """
            # The programs that the app installed from a release (they are not in the home folder): without them Tailscale does not start in the target.
            for f in tailscale tailscaled; do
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

    /** Runs the install of [d], which must be Ubuntu. Returns true when all steps are done. */
    suspend fun install(d: Distro, modules: Set<String> = emptySet()): Boolean {
        require(d == Distro.Ubuntu) { "mtty does not install ${d.label}." }
        return installer.install(modules).also { invalidateLibCache(d) }
    }

    /** The script of a module, from the assets. */
    internal fun moduleScript(m: ModuleDef) = context.assets.open("modules/${m.id}.sh").bufferedReader().readText()

    /** True when the module [m] is installed in the Linux system in use. */
    fun moduleInstalled(m: ModuleDef): Boolean = installed.value?.let { File(root(it), m.probe).exists() } ?: false

    /** Runs the script of [m] in the Linux system. [onLine] gets the output; /tmp/mtty-module-install.log keeps all of it. Returns an error text, or null. */
    suspend fun installModule(m: ModuleDef, onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = installed.value ?: return@withContext "Ubuntu is not installed."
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
            invalidateLibCache(d)
            if (p.waitFor() != 0) last.ifBlank { "Install failed" } + " (see log)." else null
        }.getOrElse { it.message ?: it.toString() }
    }

    internal fun updateStep(i: Int, f: (Step) -> Step) {
        steps.value = steps.value.toMutableList().also { it[i] = f(it[i]) }
    }

    internal fun stepProgress(i: Int, done: Long, total: Long, detail: String) =
        updateStep(i) { it.copy(progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null, detail = detail) }

    /** The native library folder in the library path: the programs of the APK (the X server) find their libraries there. */
    internal fun nativeEnv(pb: ProcessBuilder) = pb.apply { environment()["LD_LIBRARY_PATH"] = nld }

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
     * "Quick reactions": the file `~/.config/mtty/reactions` in the Linux system. mttyd reads it when it starts a chat and
     * adds a few lines to the agent notes (see REACT_NOTES in mttyd). It costs tokens, so it is off by default. New chats use a change.
     */
    var quickReactions: Boolean
        get() = installed.value?.let { File(root(it), "root/.config/mtty/reactions").exists() } ?: false
        set(v) {
            val f = File(root(installed.value ?: return), "root/.config/mtty/reactions")
            if (v) { f.parentFile?.mkdirs(); f.createNewFile() } else f.delete()
        }

    /** Settings, Look: agents may offer to make an icon for a project with none (the flag file that mttyd reads). */
    var projectIconOffer: Boolean
        get() = installed.value?.let { File(root(it), "root/.config/mtty/project-icons").exists() } ?: false
        set(v) {
            val f = File(root(installed.value ?: return), "root/.config/mtty/project-icons")
            if (v) { f.parentFile?.mkdirs(); f.createNewFile() } else f.delete()
        }

    /** The file of [com.spizganed.mtty.platform.VoiceLog] in the Linux system in use. */
    fun voiceLog(): File? = installed.value?.let { File(root(it), com.spizganed.mtty.platform.VoiceLog.PATH) }

    /**
     * The sweep of sidepod in the hard link store of [d] (packages/sidepod/sweep.c), in the log. "counts" does nothing while a Linux program runs.
     * [mode] "due": files that no name leads to go aside, and the next sweep some days later deletes them. "counts": gives the files their link counts back.
     */
    internal fun sweep(d: Distro, mode: String) = Logs.tryLog("Userland", "sweep of the hard link store") {
        sweeping?.run { destroyForcibly(); waitFor() } // it counts as a program that runs
        val p = ProcessBuilder("$nld/libsidepod-launch.so", "--sweep", root(d).canonicalPath, File(context.applicationInfo.dataDir).canonicalPath, mode).redirectErrorStream(true).start()
        sweeping = p
        p.outputStream.close()
        val text = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        if ("not due" !in text) Logs.i("Userland", text.takeLast(400))
    }

    @Volatile private var sweeping: Process? = null

    /** The systems that ran a program in this app process. */
    private val used = HashSet<Distro>()

    /** Before the first Linux program of this app process: /dev/shm is empty as after a start of Linux. Each other start waits for it. The sweep comes when the start is over. */
    private fun beforeFirst(d: Distro) = synchronized(used) {
        if (d in used || !File(root(d), "usr").isDirectory) return@synchronized
        used += d
        kotlin.concurrent.thread(isDaemon = true, name = "sweep") { Thread.sleep(60_000); if (!halted) sweep(d, "due") }
        val shm = File(files, "shm")
        // rm, not deleteRecursively: that one follows symbolic links out of the folder. pgrep gives 1 when no Linux program runs.
        if (used.size == 1 && shm.list()?.isNotEmpty() == true) Logs.tryLog("Userland", "empty /dev/shm") {
            if (ProcessBuilder("/system/bin/pgrep", "-f", ENGINE_PATTERN).start().run { inputStream.readBytes(); waitFor() } == 1) {
                ProcessBuilder("/system/bin/rm", "-rf", shm.path).start().waitFor()
                shm.mkdirs()
                android.system.Os.chmod(shm.path, 1023) // 1777: the fake users write there too
            }
        }
    }

    /** The loader of a glibc system, relative to its root: Debian and Ubuntu, Fedora (usr/lib), or usr/lib64. */
    private fun loader(d: Distro) = listOf("usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1", "usr/lib/ld-linux-aarch64.so.1", "usr/lib64/ld-linux-aarch64.so.1")
        .firstOrNull { File(root(d), it).exists() }

    /** Cached library search path per distro to avoid walking /usr/lib on every subprocess spawn. */
    private val libPathCache = java.util.concurrent.ConcurrentHashMap<Distro, String>()

    internal fun invalidateLibCache(d: Distro? = null) {
        if (d == null) libPathCache.clear() else libPathCache.remove(d)
    }

    /**
     * The command line that runs [cmd] in [d] under sidepod (packages/sidepod, packages/sidepod/docs/ARCHITECTURE.md).
     * [extra] are "host:guest" folders. Every system of [Distro] is glibc, so it has a loader.
     */
    internal fun linuxCmd(d: Distro, vararg cmd: String, extra: List<String> = emptyList()): List<String> {
        if (!halted) beforeFirst(d)
        if (halted) return listOf("/system/bin/sh", "-c", "echo 'Ubuntu is stopped. Restart the app.'; exit 1")
        val ld = loader(d) ?: error("${d.label} has no glibc loader: the system is broken. Restore a backup.")
        val r = root(d).canonicalPath // the kernel shows /data/data/..., not /data/user/0/...: sidepod compares strings
        // The shim starts after ld.so has found the libraries of a program, so an absolute RUNPATH such as /usr/lib/aarch64-linux-gnu/libproxy
        // is not translated: the folders with libraries of their own are in the search path (after the main folders: they never shadow).
        // The main library folder: usr/lib/aarch64-linux-gnu (Debian, Ubuntu) or usr/lib64 (Fedora).
        val lib = libPathCache.getOrPut(d) {
            val mains = listOf("usr/lib/aarch64-linux-gnu", "usr/lib64", "usr/lib").filter { File(r, it).isDirectory }.map { "$r/$it" }
            val main = mains.firstOrNull() ?: error("${d.label} is broken: no usr/lib folder in ${r}. Restore a backup.")
            val sub = File(main).listFiles { f -> f.isDirectory && f.list { _, n -> n.startsWith("lib") && ".so" in n }?.isNotEmpty() == true }
                ?.map { it.path }?.sorted().orEmpty()
            (mains + sub).joinToString(":")
        }
        val shim = "$nld/libsidepod.so"
        val binds = listOf("/dev/shm=${files.canonicalPath}/shm", "/dev/fd=/proc/self/fd",
            "/dev/stdin=/proc/self/fd/0", "/dev/stdout=/proc/self/fd/1", "/dev/stderr=/proc/self/fd/2")
            .plus(if (phoneStorage) listOf("/sdcard=/storage/emulated/0", "/storage=/storage") else emptyList())
            .plus(fakeProc.map { (guest, host) -> "$guest=$host" })
            .plus(extra.map { it.substringAfter(':') + "=" + File(it.substringBefore(':')).canonicalPath }).joinToString(";") // "host:guest"; the host path is canonical: the kernel shows canonical paths and sidepod compares strings
        return listOf("/system/bin/env", "-u", "LD_LIBRARY_PATH", "POD_ROOT=$r", "POD_SHIM=$shim", "POD_LIBPATH=$lib", "POD_BINDS=$binds",
            "POD_LAUNCH=$nld/libsidepod-launch.so", "POD_EXE=/usr/bin/env", "POD_LOG=${Logs.file(context, "sidepod.log").canonicalPath}", "POD_DAC=${if (Owners.modesFile(root(d)).exists()) 1 else 0}",
            "/system/bin/sh", "-c", "cd \"\$POD_ROOT/root\" && exec \"\$@\"", "sh",
            "$nld/libsidepod-launch.so", "$r/$ld", "--library-path", lib, "--preload", shim, "$r/usr/bin/env", "-i") + env + cmd
    }

    /** True when Ubuntu came from an old unpack, which made each file without an x bit 0600. The fix needs its tarball, so an old system has none. */
    fun needsModeFix() = isInstalled(Distro.Ubuntu) && !Owners.modesFile(root(Distro.Ubuntu)).exists()

    /**
     * Downloads the tarball of Ubuntu again and gives each file that the old unpack left at 0600
     * the mode and the owner of the tarball. Files of later packages have their modes already: dpkg sets them. Then the
     * system is marked (Owners.modesFile), and sidepod checks the rights of fake users there. Returns the number of files.
     */
    suspend fun fixModes(): Int? = installer.fixModes().also { invalidateLibCache(Distro.Ubuntu) }

    // mttyd ----------------------------------------------------------------------------------------------------

    val startProblem get() = daemon.startProblem
    val mttydDied get() = daemon.mttydDied

    /**
     * Starts mttyd in the installed userland, if it does not run. The app's mttyd (the static binary and its helpers,
     * the shell hooks) is assets/mttyd.tar; each start unpacks it again, so an app update updates it.
     * Returns mttyd's token when mttyd answers on its port, or null if it does not answer in 15 s.
     */
    suspend fun startMttyd(): String? = daemon.startMttyd()

    /**
     * Settings, Advanced, Restart the engine: a hung mttyd stops and starts again. The sessions keep running: the PTY host
     * is its own process, and the new mttyd finds its sessions. Returns the token, or null when it does not answer.
     */
    suspend fun restartMttyd(): String? = daemon.restartMttyd()

    /** Copies the zone [id] of the phone (default: the zone of the app now) into the system in use. App calls it on a zone change. */
    fun syncTimeZoneNow(id: String? = null) = daemon.syncTimeZoneNow(id)

    /**
     * Stops mttyd: SIGTERM to the daemon. pkill reaches only the app's own processes.
     */
    fun stopMttyd() = daemon.stopMttyd()

    /**
     * Stops everything this app runs in the userland: mttyd, the PTY host and the agents. Unlike [stopMttyd] it also stops an
     * mttyd that outlived the app. pkill reaches only the app's own processes.
     */
    fun stopAll() = daemon.stopAll()

    // Tailscale in userspace mode ------------------------------------------------------------------------------------

    /** What `tailscale status` says: the backend state ("NeedsLogin", "Running" ...), the address and the name; null when tailscaled does not answer. */
    data class TsStatus(val state: String, val ip: String?, val name: String?, val ssh: Boolean)

    fun tailscaleInstalled() = tailscale.installed()

    /** Installs the current stable Tailscale (a static program, for every distro). Returns an error text, or null when done. */
    suspend fun installTailscale(onLine: (String) -> Unit): String? = tailscale.install(onLine)

    /**
     * The command of the Tailscale service: Services runs it, so it has one start, one stop and one log. It starts tailscaled
     * without a network device (the app cannot make one). Programs in the Linux system reach the tailnet through
     * the SOCKS5 proxy on 127.0.0.1:[TS_SOCKS]. Other apps do not use it: the Tailscale app does that.
     */
    val tailscaledCommand get() = tailscale.command

    /** Ends a sign-in that waits: the Tailscale service stopped. */
    fun stopTailscaleLogin() = tailscale.stopLogin()

    /** Switches Tailscale SSH on or off: `ssh root@<name>` from the tailnet opens a shell in the Linux system. Returns an error text, or null. */
    suspend fun tailscaleSsh(on: Boolean): String? = tailscale.ssh(on)

    suspend fun tailscaleStatus(): TsStatus? = tailscale.status()

    /** Runs `tailscale up`. [onUrl] gets the sign-in link; the call returns when the sign-in ends. Returns an error text, or null. */
    suspend fun tailscaleLogin(onUrl: (String) -> Unit): String? = tailscale.login(onUrl)

    // Background services (services.toml): the same sidepod start that Tailscale uses --------------------------

    /**
     * Starts [s] in the Linux system. Its environment is clean plus the entry's own variables, and MTTY_SVC
     * marks the process, so [killService] finds it. The output goes to the caller.
     */
    fun serviceProcess(s: SvcEntry): Process? {
        val d = installed.value?.takeIf { !halted } ?: return null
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

    /**
     * Ends every process of the service [id]: SIGTERM first, so a database or a state file closes clean, then SIGKILL for
     * each process that still runs after 1.5 s.
     */
    fun killService(id: String) {
        for (pid in servicePids(id)) runCatching { android.os.Process.sendSignal(pid, 15) }
        awaitServiceGone(id, 1500)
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

    /** The desktops that fit the Linux system in use: the built-in ones and the user's own folders. */
    fun desktopDefs(): List<DesktopDef> = desktop.defs()

    /** The desktop the user chose: one of [desktopDefs]. */
    fun desktopDef(): DesktopDef? = desktop.def()

    fun setDesktopDef(k: DesktopDef) = desktop.setDef(k)

    /** True when the programs of the desktop [k] are installed in the Linux system in use. */
    fun desktopInstalled(k: DesktopDef): Boolean = desktop.installed(k)

    fun desktopLook(): DesktopLook = desktop.look()
    fun setDesktopLook(v: DesktopLook) = desktop.setLook(v)

    /** True when the desktop answers on its port: Xvnc, or the helper of the mapped screen. */
    fun desktopRunning(): Boolean = desktop.running()

    /** The FIFO of the pipe sink of PulseAudio in the desktop (screen.sh), or null when it does not exist. */
    fun desktopAudioFile(): File? = desktop.audioFile()

    /** The screen file of Xvfb (the fast path) when the running desktop has one, else null (Xvnc). */
    fun desktopFbFile(): File? = desktop.fbFile()

    /** The logs of the last install and of the last start of a desktop: the end of each file. */
    fun desktopLog(): String = desktop.log()

    /**
     * Runs `install.sh` of the desktop [k] in the Linux system. [onLine] gets the output; the whole output goes to
     * /tmp/mtty-desktop-install.log. Returns an error text, or null.
     */
    suspend fun installDesktop(k: DesktopDef, onLine: (String) -> Unit): String? = desktop.install(k, onLine)

    /** Starts `start.sh` of the desktop [k] and waits until its port answers. The output goes to /tmp/mtty-desktop.log. */
    suspend fun startDesktop(k: DesktopDef): Boolean = desktop.start(k)

    /** The link to the running desktop: the shared buffer of the native X server, the screen file of Xvfb, or VNC on [port]. */
    fun desktopLink(port: Int = DESKTOP_PORT): DesktopLink = desktop.link(port)

    /** Stops the desktop and waits until its port is closed: a new start must not find the old one. */
    suspend fun stopDesktop() = desktop.stop()

    internal fun sh(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
