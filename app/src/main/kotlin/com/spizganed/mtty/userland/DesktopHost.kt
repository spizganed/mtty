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
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Installs, starts, links, and stops the X/Xvfb desktop session and its native X server.
 */
internal class DesktopHost(private val u: Userland) {
    companion object {
        /** The last [n] lines of [f], from its last 64 KB: a session can write a lot. */
        internal fun lastLines(f: File, n: Int): String = java.io.RandomAccessFile(f, "r").use { r ->
            val size = r.length()
            val from = maxOf(0L, size - (1 shl 16))
            r.seek(from)
            // A start of the desktop can cut the file now: what is there counts.
            val b = ByteArray((size - from).toInt())
            var got = 0
            while (got < b.size) { val n = r.read(b, got, b.size - got); if (n < 0) break; got += n }
            val lines = String(b, 0, got, Charsets.UTF_8).trimEnd('\n').split('\n')
            lines.drop(if (from > 0) 1 else 0).takeLast(n).joinToString("\n") // the first line can be cut
        }
    }

    private fun desktopsDir(d: Distro) = File(u.root(d), "root/.config/mtty/desktops")

    /**
     * Copies the built-in desktops (assets/desktops) into the Linux system. A built-in folder has a `.default` file: the app
     * replaces it at each start. A folder with no `.default` file is the user's own and stays as it is.
     */
    @Volatile private var desktopsSeeded = false

    private fun seedDesktops(d: Distro) {
        if (desktopsSeeded) return // once for each start of the app: the screens ask often, and the files do not change
        val assets = u.context.assets
        // The shared files: the README and screen.sh (the X screen and the environment that each start.sh sources).
        for (name in listOf("README.txt", "screen.sh", "firefox.sh", "gpu.sh")) File(desktopsDir(d), name).apply { parentFile?.mkdirs(); writeBytes(assets.open("desktops/$name").readBytes()) }
        for (id in assets.list("desktops").orEmpty().filter { assets.list("desktops/$it").orEmpty().isNotEmpty() }) {
            val dir = File(desktopsDir(d), id)
            if (dir.exists() && !File(dir, ".default").exists()) continue
            dir.mkdirs()
            for (name in assets.list("desktops/$id").orEmpty()) File(dir, name).writeBytes(assets.open("desktops/$id/$name").readBytes())
            File(dir, ".default").writeText("")
        }
        // A built-in desktop that the app no longer has leaves the list (XFCE).
        desktopsDir(d).listFiles().orEmpty().filter { File(it, ".default").exists() && assets.list("desktops/${it.name}").isNullOrEmpty() }.forEach { it.deleteRecursively() }
        desktopsSeeded = true
    }

    /** The desktops that fit the Linux system in use: the built-in ones and the user's own folders. */
    fun defs(): List<DesktopDef> {
        val d = u.installed.value ?: return emptyList()
        Logs.tryLog("Desktop", "seed of the desktop folders") { seedDesktops(d) }
        fun text(dir: File, name: String) = File(dir, name).takeIf { it.isFile }?.readText()?.trim()
        return desktopsDir(d).listFiles().orEmpty().filter { it.isDirectory && File(it, "start.sh").isFile }
            .filter { dir -> text(dir, "distros")?.split(Regex("\\s+"))?.contains(d.name.lowercase()) ?: true }
            .sortedBy { text(it, "order")?.toIntOrNull() ?: 50 }
            .map { DesktopDef(it.name, text(it, "label") ?: it.name, text(it, "line") ?: "", text(it, "size")?.toIntOrNull() ?: 0, text(it, "probe") ?: "") }
    }

    /** The desktop the user chose: one of [defs]. */
    fun def(): DesktopDef? = defs().let { l -> l.firstOrNull { it.id == u.prefs.getString("desktopId", null) } ?: l.firstOrNull() }

    fun setDef(k: DesktopDef) { u.prefs.edit().putString("desktopId", k.id).apply() }

    /** True when the programs of the desktop [k] are installed in the Linux system in use. */
    fun installed(k: DesktopDef): Boolean = u.installed.value?.let { k.probe.isNotBlank() && File(u.root(it), k.probe).exists() } ?: false

    private fun conf(name: String) = u.installed.value?.let { File(u.root(it), "root/.config/mtty/$name") }

    /** How the desktop looks, from the two files that a start reads. */
    fun look(): DesktopLook {
        val width = conf("desktop-width")?.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
        val scale = conf("desktop-scale")?.takeIf { it.isFile }?.readText()?.trim()?.toFloatOrNull() ?: return DesktopLook(width = width)
        return DesktopLook(DesktopLook.SIZES.map { it.second }.minBy { kotlin.math.abs(it * DesktopLook.scaleAt(width) - scale) }, width)
    }

    fun setLook(v: DesktopLook) {
        fun put(name: String, text: String?) { val f = conf(name) ?: return; if (text == null) f.delete() else { f.parentFile?.mkdirs(); f.writeText(text) } }
        put("desktop-width", v.width?.toString())
        // No file: screen.sh takes the normal size for the width.
        put("desktop-scale", if (v.size == 1f) null else String.format(java.util.Locale.ROOT, "%.2f", v.size * DesktopLook.scaleAt(v.width)))
    }

    /** True when the desktop answers on its port: Xvnc, or the helper of the mapped screen. */
    fun running(): Boolean = listOf(DESKTOP_PORT, DESKTOP_FB_PORT).any { port ->
        runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 250) }; true }.getOrDefault(false)
    }

    /** The FIFO of the pipe sink of PulseAudio in the desktop (screen.sh), or null when it does not exist. */
    fun audioFile(): File? = u.installed.value?.let { File(u.root(it), "tmp/mtty-audio") }?.takeIf { it.exists() }

    /** The screen file of Xvfb (the fast path) when the running desktop has one, else null (Xvnc). */
    fun fbFile(): File? {
        val d = u.installed.value ?: return null
        val f = File(u.root(d), "tmp/mtty-fb/Xvfb_screen0")
        val helper = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", DESKTOP_FB_PORT), 250) }; true }.getOrDefault(false)
        return f.takeIf { helper && it.isFile }
    }

    /** The logs of the last install and of the last start of a desktop: the end of each file. */
    fun log(): String {
        val d = u.installed.value ?: return ""
        fun tail(name: String) = File(u.root(d), "tmp/$name").takeIf { it.isFile }?.let { lastLines(it, 60) }.orEmpty()
        return "== install\n" + tail("mtty-desktop-install.log") + "\n\n== start\n" + tail("mtty-desktop.log")
    }

    /**
     * Runs `install.sh` of the desktop [k] in the Linux system. [onLine] gets the output; the whole output goes to
     * /tmp/mtty-desktop-install.log. Returns an error text, or null.
     */
    suspend fun install(k: DesktopDef, onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = u.installed.value ?: return@withContext "Ubuntu is not installed."
        runCatching {
            val log = File(u.root(d), "tmp/mtty-desktop-install.log").apply { parentFile?.mkdirs(); writeText("") }
            val p = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, "/bin/sh", "/root/.config/mtty/desktops/${k.id}/install.sh"))).redirectErrorStream(true).start()
            var last = ""
            p.inputStream.bufferedReader().forEachLine { line ->
                log.appendText(line + "\n")
                line.substringAfterLast('\r').trim().takeIf { it.isNotEmpty() }?.let { last = it; onLine(it.take(120)) }
            }
            if (p.waitFor() != 0) last.ifBlank { "Install failed" } + " (see log)." else null
        }.getOrElse { it.message ?: it.toString() }
    }

    /** Starts `start.sh` of the desktop [k] and waits until its port answers. The output goes to /tmp/mtty-desktop.log. */
    suspend fun start(k: DesktopDef): Boolean = turn.withLock { startNow(k) }

    /** A start waits for a stop that still runs: else it finds the old desktop and reports success. */
    private val turn = kotlinx.coroutines.sync.Mutex()

    private suspend fun startNow(k: DesktopDef): Boolean = withContext(Dispatchers.IO) {
        val d = u.installed.value ?: return@withContext false
        if (running()) {
            // A desktop on the shared buffer of an earlier app process: this process has no handle to that buffer.
            val lost = desktopBuffer == null && fbFile() == null && File(u.root(d), "tmp/.X11-unix/X$DESKTOP_DISPLAY").exists() &&
                !runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", DESKTOP_PORT), 250) }; true }.getOrDefault(false)
            if (!lost) return@withContext true
            u.killService("desktop")
            for (i in 0 until 20) { if (!running()) break; Thread.sleep(250) }
        }
        // GTK (Arch, Ubuntu 26.04) starts bwrap to load icons, and bwrap does not run under fastroot: a stand-in runs the loader with no sandbox.
        File(u.root(d), "usr/local/bin").mkdirs()
        File(u.root(d), "usr/local/bin/bwrap").apply { writeBytes(u.context.assets.open("bwrap").readBytes()); setExecutable(true, false) }
        File(u.root(d), "root/.local/share/mtty").mkdirs()
        File(u.root(d), "root/.local/share/mtty/wallpaper.png").writeBytes(u.context.assets.open("wallpaper.png").readBytes())
        // The screen size for Xvfb: the whole phone screen in landscape (the real size, not the window). The keys row floats over the desktop.
        val m = android.util.DisplayMetrics().also {
            @Suppress("DEPRECATION") u.context.getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(it)
        }
        // desktop-width: a smaller X screen with the same shape. The app scales the picture up; fewer pixels cost less CPU (video).
        val cap = File(u.root(d), "root/.config/mtty/desktop-width").takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()?.takeIf { it >= 640 }
        val full = maxOf(m.widthPixels, m.heightPixels)
        val w = if (cap != null && cap < full) cap else full
        val h = (minOf(m.widthPixels, m.heightPixels).toLong() * w / full).toInt()
        // The native X server when the APK has it; else screen.sh starts Xvfb in the Linux system.
        val native = startNativeX(d, w and 1.inv(), h and 1.inv())
        // The secret of the desktop: the helper and the VNC server refuse a client that does not know it. Only this app reads the file.
        val tokenFile = File(u.root(d), "root/.config/mtty/desktop-token").apply { parentFile?.mkdirs() }
        val secret = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        // Owner-only before the secret is in the file: writeText keeps the mode of an existing file.
        tokenFile.writeText("")
        tokenFile.setReadable(false, false); tokenFile.setReadable(true, true)
        tokenFile.writeText(secret)
        // The log keeps its last 0.4 MB when it passes 4 MB: a session runs for days. "$$" is this shell, and start.sh runs as long as the session.
        val keep = "L=/tmp/mtty-desktop.log; : > \$L; ( while kill -0 \$\$ && sleep 60; do [ \$(stat -c %s \$L) -gt 4000000 ] && tail -c 400000 \$L > \$L.1 && cat \$L.1 > \$L; done; rm -f \$L.1 ) >/dev/null 2>&1 & "
        val cmd = "$keep${if (native) "MTTY_NATIVE_X=1 " else ""}MTTY_DISPLAY=$DESKTOP_DISPLAY MTTY_FB_PORT=$DESKTOP_FB_PORT MTTY_VNC_PORT=$DESKTOP_PORT MTTY_W=${w and 1.inv()} MTTY_H=${h and 1.inv()} sh /root/.config/mtty/desktops/${k.id}/start.sh >> \$L 2>&1"
        // The native X server is not a child of this process: a failed start ends it (killService) so it does not stay as an orphan.
        val p = u.serviceProcess(SvcEntry("desktop", "Desktop", cmd, "/root", DESKTOP_PORT, false, false, emptyMap())) ?: run { u.killService("desktop"); return@withContext false }
        Thread { runCatching { p.inputStream.drain() } }.apply { isDaemon = true }.start()
        // A start.sh that ended with an error starts nothing more.
        for (i in 0 until 90) { if (running()) return@withContext true; if (!p.isAlive && p.exitValue() != 0) break; Thread.sleep(500) }
        u.killService("desktop")
        false
    }

    /**
     * Starts the native X server of the APK (`libmtty-xvfb.so`, built by spizganed/mtty-xvfb) on display :$DESKTOP_DISPLAY (:2 in the release app), outside
     * fastroot (docs/DESKTOP.md, "A native X server"). It runs in the root folder of [d]: its socket and its screen file are
     * in the /tmp of the Linux system, where the clients under fastroot find them. It has MTTY_SVC=desktop, so a stop of
     * the desktop service ends it too. False when the APK has no server or it does not start in 10 s.
     */
    private fun startNativeX(d: Distro, w: Int, h: Int): Boolean {
        val bin = File(u.nld, "libmtty-xvfb.so")
        val root = u.root(d)
        // /etc/mtty-xvfb in the Linux system: Xvfb in the Linux system (screen.sh) in place of the native server.
        if (!bin.exists() || File(root, "etc/mtty-xvfb").exists()) return false
        File(root, "tmp/.X11-unix").apply { mkdirs(); android.system.Os.chmod(path, 1023) }
        File(root, "tmp/.X11-unix/X$DESKTOP_DISPLAY").delete()
        val fb = File(root, "tmp/mtty-fb").apply { deleteRecursively(); mkdirs() }
        // The screen in a buffer of the app (step 3): the server draws into it, the app shows it with no copy. The
        // JNI library sends it when the server connects to the socket. Without the library: the screen file.
        closeXbufServer()
        xbufLink?.let { runCatching { it.close() } }
        desktopBuffer?.close()
        desktopBuffer = null
        val buffer = if (XBuffer.loaded && android.os.Build.VERSION.SDK_INT >= 29) Logs.tryLog("Desktop", "screen buffer ${w}x$h") {
            android.hardware.HardwareBuffer.create(w, h, android.hardware.HardwareBuffer.RGBX_8888, 1,
                android.hardware.HardwareBuffer.USAGE_CPU_READ_OFTEN or android.hardware.HardwareBuffer.USAGE_CPU_WRITE_OFTEN or
                    android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
        } else null
        val name = "mtty-xbuf-${u.context.packageName}"
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        if (buffer != null) {
            val server = Logs.tryLog("Desktop", "screen buffer socket") { android.net.LocalServerSocket(name) } ?: run { buffer.close(); return false }
            xbufServer = server
            Thread({
                Logs.tryLog("Desktop", "screen buffer hand-over") {
                    // Every app can connect to this name: only our own server gets the screen, and a stranger does not end the wait.
                    var link = server.accept()
                    while (link.peerCredentials.uid != android.os.Process.myUid()) { link.close(); link = server.accept() }
                    xbufLink = link
                    android.os.ParcelFileDescriptor.dup(link.fileDescriptor).use { sent.set(XBuffer.send(buffer, it.fd)) }
                }
                runCatching { server.close() }
            }, "xbuf").apply { isDaemon = true }.start()
        }
        // The server runs xkbcomp for the keymap. xkbcomp is in the Linux system: run it through fastroot. The server
        // gives paths of this side (the root folder of the system in front): they lose that part.
        val xkbcomp = File(u.files, "xkbcomp.sh")
        xkbcomp.writeText(
            "R=${u.sh(root.path)}\n" +
                "for a; do shift; case \$a in \"-R\$R\"*) a=\"-R\${a#-R\$R}\" ;; \"\$R\"*) a=\"\${a#\$R}\" ;; esac; set -- \"\$@\" \"\$a\"; done\n" +
                "exec ${u.linuxCmd(d, "/usr/bin/xkbcomp").joinToString(" ") { u.sh(it) }} \"\$@\"\n",
        )
        // -noreset: without it, the server resets when its last client closes and sets up the screen again. The
        // setup asks for the buffer again, but the app sends it once. At a cold start a short client (dbus-launch)
        // can close before fb.py connects: the reset found no buffer and the server stopped after 5 s (Task V).
        val pb = u.nativeEnv(ProcessBuilder(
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
        fun fail(): Boolean { closeXbufServer(); buffer?.close(); return false }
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

    /** Ends a thread that waits in accept() too: a plain close leaves it there, and the name stays taken. */
    private fun closeXbufServer() {
        val s = xbufServer ?: return
        xbufServer = null
        runCatching { android.system.Os.shutdown(s.fileDescriptor, android.system.OsConstants.SHUT_RDWR) }
        runCatching { s.close() }
    }
    /** The socket of the server to the app: it stays open while the server runs. */
    private var xbufLink: android.net.LocalSocket? = null

    /** The secret that the last desktop start wrote (see [start]); empty with no desktop. */
    private fun desktopToken(): String = u.installed.value?.let { runCatching { File(u.root(it), "root/.config/mtty/desktop-token").readText().trim() }.getOrNull() }.orEmpty()

    /** The link to the running desktop: the shared buffer of the native X server, the screen file of Xvfb, or VNC on [port]. */
    fun link(port: Int = DESKTOP_PORT): DesktopLink {
        val b = desktopBuffer
        val helper = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", DESKTOP_FB_PORT), 250) }; true }.getOrDefault(false)
        if (b != null && !b.isClosed && helper) return FbClient(null, b, DESKTOP_FB_PORT, desktopToken())
        fbFile()?.let { return FbClient(it, null, DESKTOP_FB_PORT, desktopToken()) }
        return RfbClient(port, desktopToken())
    }

    /** Stops the desktop and waits until its port is closed: a new start must not find the old one. */
    suspend fun stop() = turn.withLock { stopNow() }

    private suspend fun stopNow() = withContext(Dispatchers.IO) {
        u.killService("desktop")
        for (i in 0 until 20) { if (!running()) break; Thread.sleep(250) }
        // The server is gone: free its screen buffer and sockets now, not at the next start.
        closeXbufServer()
        runCatching { xbufLink?.close() }
        runCatching { desktopBuffer?.close() }
        xbufServer = null
        xbufLink = null
        desktopBuffer = null
    }
}
