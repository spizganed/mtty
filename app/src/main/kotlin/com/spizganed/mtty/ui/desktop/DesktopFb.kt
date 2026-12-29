package com.spizganed.mtty.ui.desktop
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors

/** The pixels of a pointer shape of [w] x [h]. The size comes from the link: a wrong one must not ask for gigabytes. */
internal fun cursorPixels(w: Int, h: Int): Int {
    if (w > CURSOR_MAX || h > CURSOR_MAX) throw java.io.IOException("Invalid pointer size: $w x $h")
    return w * h
}

/** Ours: the longest side of a pointer shape. KDE makes a shaken pointer some hundred pixels big. */
private const val CURSOR_MAX = 2048

/** What the desktop screen needs from a link to the desktop: the VNC client ([RfbClient]) or the mapped screen ([FbClient]). */
interface DesktopLink {
    val status: String
    val width: Int
    val height: Int
    val px: Int
    val py: Int
    val cursor: Bitmap?
    val hotX: Int
    val hotY: Int
    val textCursor: Boolean
    var ctrl: Boolean
    var alt: Boolean
    var shift: Boolean
    fun start()
    fun stop()
    fun requestSize(w: Int, h: Int)
    fun move(dx: Float, dy: Float)
    /** The pointer moves by (dx, dy) in desktop pixels, as a mouse does: for a game camera. */
    fun moveRel(dx: Int, dy: Int)
    fun press()
    fun release()
    fun click(button: Int = 1)
    fun rightClick()
    fun middleClick()
    fun wheel(up: Boolean)
    fun tap(keysym: Int)
    fun type(text: String)
    /** One key down or up, with no latched modifier. */
    fun key(keysym: Int, down: Boolean)
}

/**
 * The fast picture path of the desktop (docs/DESKTOP.md). Xvfb keeps the screen in [file] (an XWD image, -fbdir). The app
 * maps the same file, so no pixel goes over a socket. The helper mttyd/desktop/fb.py on [port] tells which areas changed
 * and the pointer shape, and takes the input. The changed areas add up in [takeDamage]; [FbRenderer] uploads only that
 * area from the mapped file into a GPU texture, once for each display frame. The bytes stay B G R X: the texture has
 * that format, so no copy and no colour swap runs on the CPU.
 *
 * With [buffer] (the native X server, step 3) the server draws into that buffer, and the app draws it as [hwBitmap]:
 * no file, no upload. A change only asks for a redraw ([tick]).
 */
class FbClient(private val file: File?, private val buffer: android.hardware.HardwareBuffer?, private val port: Int, private val token: String) : DesktopLink {
    override var status by mutableStateOf("Connecting…")
        private set
    override var width by mutableIntStateOf(0)
        private set
    override var height by mutableIntStateOf(0)
        private set
    override var px by mutableIntStateOf(0)
        private set
    override var py by mutableIntStateOf(0)
        private set
    @Volatile override var cursor: Bitmap? = null
        private set
    @Volatile override var hotX = 0
        private set
    @Volatile override var hotY = 0
        private set
    @Volatile override var textCursor = false
        private set
    /** Changes with the pointer shape: the Compose layer redraws the pointer. */
    var cursorTick by mutableIntStateOf(0)
        private set
    override var ctrl by mutableStateOf(false)
    override var alt by mutableStateOf(false)
    override var shift by mutableStateOf(false)

    /** The pixels of the screen in [file], and where they start. */
    @Volatile private var pixels: MappedByteBuffer? = null
    private var glView: ByteBuffer? = null
    val hasPixels get() = pixels != null
    private var offset = 0
    private var stride = 0
    /** The shared screen buffer as a bitmap, when the server draws into [buffer]. Bytes B G R X: draw it with [SWAP]. */
    @Volatile var hwBitmap: Bitmap? = null
        private set
    /** Changes after each change of [hwBitmap]: the Compose draw reads it to redraw. */
    var tick by mutableIntStateOf(0)
        private set
    /** When the helper last reported a change of the shared buffer (System.nanoTime). */
    @Volatile var lastChange = 0L
        private set
    /** Asks for a redraw: the view calls it at each display frame while the picture changes (see [lastChange]). */
    fun redraw() { tick++ }
    /** True when the picture is the shared buffer: the GL view is not needed. */
    val shared get() = buffer != null
    /** Called with the text that a program in X copied. Set by the view, called on the fb thread. */
    @Volatile var onClipboard: ((String) -> Unit)? = null
    /** The last clipboard text that went either way: a text that comes back is not sent again. */
    @Volatile private var clipText: String? = null

    /** Gives [text] (the Android clipboard) to the programs in X. */
    fun sendClipboard(text: String) {
        if (text == clipText) return
        val b = text.toByteArray()
        if (b.size > CLIP_MAX) return // the helper takes at most this much and ends the link on more
        clipText = text
        send(byteArrayOf('P'.code.toByte(), b.size.toByte(), (b.size shr 8).toByte(), (b.size shr 16).toByte(), (b.size shr 24).toByte()) + b)
    }

    /** Called after a change of the screen: the view asks for a new frame. Set by the view, called on the fb thread. */
    @Volatile var onFrame: (() -> Unit)? = null
    /** The changed area that waits for the next frame: x0, y0, x1, y1. Empty when x1 <= x0. */
    private val damage = IntArray(4)
    private val damageLock = Any()
    private var frames = 0
    private var statsAt = System.nanoTime()

    private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null
    private val writer = Executors.newSingleThreadExecutor()
    @Volatile private var stopped = false

    override fun start() {
        Thread({
            try { run() } catch (e: Throwable) {
                if (!stopped) status = "Disconnected: ${e.message ?: e}"
            }
        }, "fb").apply { isDaemon = true }.start()
    }

    override fun stop() {
        stopped = true
        runCatching { socket?.close() }
        writer.shutdownNow()
    }

    private fun run() {
        if (buffer != null && android.os.Build.VERSION.SDK_INT >= 29) { // DesktopHost makes no buffer below 29
            width = buffer.width; height = buffer.height
            px = width / 2; py = height / 2
            hwBitmap = Bitmap.wrapHardwareBuffer(buffer, android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                ?: error("The screen buffer does not make a bitmap")
        } else {
            // Xvfb writes the file at its start; the helper starts a moment later.
            for (i in 0 until 40) { if (stopped) return; if (file!!.length() > 100) break; Thread.sleep(250) }
            map()
        }
        var s: Socket? = null
        for (i in 0 until 40) {
            if (stopped) return
            s = runCatching { Socket().also { it.tcpNoDelay = true; it.connect(InetSocketAddress("127.0.0.1", port), 1000) } }.getOrNull()
            if (s != null) break
            Thread.sleep(250)
        }
        s ?: error("Desktop service did not answer")
        socket = s
        if (stopped) { runCatching { s.close() }; return } // stop() came while the connection was made
        out = s.getOutputStream()
        // The login: the secret comes before any other byte (fbauth.py).
        out!!.write(token.toByteArray()); out!!.flush()
        status = ""
        // The Android clipboard that the view gave before the connection.
        clipText?.let { clipText = null; sendClipboard(it) }
        val input = DataInputStream(s.getInputStream().buffered(1 shl 16))
        fun u16(): Int { val a = input.readUnsignedByte(); return a or (input.readUnsignedByte() shl 8) }
        while (true) {
            when (input.readUnsignedByte().toChar()) {
                'D' -> {
                    val x = u16(); val y = u16(); val w = u16(); val h = u16()
                    if (hwBitmap != null) { lastChange = System.nanoTime(); tick++ } else addDamage(x, y, x + w, y + h)
                }
                'C' -> {
                    val w = u16(); val h = u16(); val hx = u16(); val hy = u16()
                    val name = String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) })
                    val raw = ByteArray(cursorPixels(w, h) * 4).also { input.readFully(it) }
                    val argb = IntArray(w * h)
                    ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(argb)
                    cursor = if (w * h > 0) Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888) else null
                    hotX = hx; hotY = hy
                    // A text field: the Android keyboard opens with a tap there. The name when the helper has it, else the shape.
                    textCursor = name in TEXT_CURSORS || (name.isEmpty() && isTextShape(argb, w, h, hx, hy))
                    cursorTick++
                }
                'P' -> {
                    val n = input.readUnsignedByte() or (input.readUnsignedByte() shl 8) or (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 24)
                    if (n < 0 || n > CLIP_MAX) throw java.io.IOException("Invalid clipboard size: $n")
                    val text = String(ByteArray(n).also { input.readFully(it) })
                    if (text != clipText) { clipText = text; onClipboard?.invoke(text) }
                }
                else -> error("Unknown desktop message")
            }
        }
    }

    /** Maps the XWD file of Xvfb: a big-endian header, a colour map, then the pixels (32 bits, low byte first: B G R X). */
    private fun map() {
        RandomAccessFile(file!!, "r").use { f ->
            val head = ByteBuffer.allocate(100).order(ByteOrder.BIG_ENDIAN)
            f.channel.read(head, 0)
            fun field(i: Int) = head.getInt(i * 4)
            val headerSize = field(0)
            width = field(4); height = field(5)
            val bpp = field(11)
            stride = field(12)
            val ncolors = field(19)
            if (bpp != 32 || field(7) != 0) error("The screen file has $bpp bits per pixel; the app needs 32, low byte first")
            offset = headerSize + ncolors * 12
            pixels = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, offset.toLong() + stride.toLong() * height)
        }
        if (stride != width * 4) error("The screen file has padded rows; the app needs $width x 4 bytes a row")
        px = width / 2; py = height / 2
        addDamage(0, 0, width, height)
    }

    private fun addDamage(x0: Int, y0: Int, x1: Int, y1: Int) {
        synchronized(damageLock) {
            if (damage[2] <= damage[0]) { damage[0] = x0; damage[1] = y0; damage[2] = x1; damage[3] = y1 }
            else { damage[0] = minOf(damage[0], x0); damage[1] = minOf(damage[1], y0); damage[2] = maxOf(damage[2], x1); damage[3] = maxOf(damage[3], y1) }
        }
        onFrame?.invoke()
    }

    /** The changed area since the last call, clipped to the screen, or null. [all] asks for the whole screen. */
    fun takeDamage(all: Boolean): android.graphics.Rect? = synchronized(damageLock) {
        val r = if (all) android.graphics.Rect(0, 0, width, height)
        else android.graphics.Rect(damage[0].coerceAtLeast(0), damage[1].coerceAtLeast(0), damage[2].coerceAtMost(width), damage[3].coerceAtMost(height))
        damage[2] = 0; damage[0] = 0
        if (r.width() > 0 && r.height() > 0) r else null
    }

    /** The mapped pixels from row [y], column [x]; null before the map. The renderer reads it on its own thread. */
    fun pixelsAt(x: Int, y: Int): java.nio.ByteBuffer? {
        val src = glView ?: pixels?.duplicate()?.also { glView = it } ?: return null
        src.position(offset + y * stride + x * 4)
        return src
    }

    /** Counts one uploaded frame; the debug log shows the rate (tools/desktop-bench.sh reads it). */
    fun countFrame(uploadNs: Long, area: Int) {
        frames++
        uploadSum += uploadNs
        areaSum += area
        val now = System.nanoTime()
        if (now - statsAt >= 2_000_000_000L) {
            if (BuildConfig.DEBUG) android.util.Log.d("Desktop", "fb %.1f frames/s, upload %.1f ms, %.0f%% of the screen".format(
                frames * 1e9 / (now - statsAt), uploadSum / 1e6 / frames, areaSum * 100.0 / frames / (width * height).coerceAtLeast(1)))
            frames = 0; statsAt = now; uploadSum = 0; areaSum = 0
        }
    }
    private var uploadSum = 0L
    private var areaSum = 0L

    private fun send(b: ByteArray) {
        runCatching { writer.execute { runCatching { out?.write(b); out?.flush() } } }
    }

    private fun u16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())

    /** The Xvfb screen has the size that the app gave at the start: no change while it runs. */
    override fun requestSize(w: Int, h: Int) = Unit

    /** The part of a pixel that slow finger moves leave: it counts for the next move. */
    private var restX = 0f
    private var restY = 0f

    override fun move(dx: Float, dy: Float) {
        restX += dx; restY += dy
        val x = restX.toInt(); val y = restY.toInt()
        restX -= x; restY -= y
        if (x == 0 && y == 0) return
        px = (px + x).coerceIn(0, (width - 1).coerceAtLeast(0))
        py = (py + y).coerceIn(0, (height - 1).coerceAtLeast(0))
        send(byteArrayOf('M'.code.toByte()) + u16(px) + u16(py))
    }

    override fun moveRel(dx: Int, dy: Int) {
        send(byteArrayOf('R'.code.toByte()) + u16(dx.coerceIn(-32768, 32767)) + u16(dy.coerceIn(-32768, 32767)))
    }

    private fun button(b: Int, down: Boolean) = send(byteArrayOf('B'.code.toByte(), b.toByte(), if (down) 1 else 0))

    override fun press() = button(1, true)
    override fun release() = button(1, false)
    /** [button] is the VNC button mask of [RfbClient]: 1 left, 2 middle, 4 right, 8 wheel up, 16 wheel down. */
    override fun click(button: Int) {
        val b = when (button) { 2 -> 2; 4 -> 3; 8 -> 4; 16 -> 5; else -> 1 }
        button(b, true); button(b, false)
    }
    override fun rightClick() = click(4)
    override fun middleClick() = click(2)
    override fun wheel(up: Boolean) = click(if (up) 8 else 16)

    override fun key(keysym: Int, down: Boolean) {
        send(byteArrayOf('K'.code.toByte(), keysym.toByte(), (keysym shr 8).toByte(), (keysym shr 16).toByte(), (keysym shr 24).toByte(), if (down) 1 else 0))
    }

    override fun tap(keysym: Int) {
        val mods = listOfNotNull(if (ctrl) RfbClient.KEY_CONTROL else null, if (alt) RfbClient.KEY_ALT else null, if (shift) KEY_SHIFT else null)
        mods.forEach { key(it, true) }
        key(keysym, true); key(keysym, false)
        mods.forEach { key(it, false) }
        if (mods.isNotEmpty()) { ctrl = false; alt = false; shift = false }
    }

    override fun type(text: String) {
        for (c in text.codePoints().toArray()) tap(when { c == '\n'.code -> RfbClient.KEY_ENTER; c < 0x100 -> c; else -> 0x01000000 or c })
    }

    companion object {
        /** The largest clipboard text that the helper (fb.py CLIP_MAX) takes. */
        const val CLIP_MAX = 1 shl 20
        /** Draws B G R X bytes as colours: red and blue change places, the alpha is full. */
        val SWAP = android.graphics.Paint().apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(
                0f, 0f, 1f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 255f,
            ))
            isFilterBitmap = true
        }
        private val TEXT_CURSORS = setOf("xterm", "text", "ibeam")

        /** A text cursor is a tall thin shape with its hot spot in the middle; an arrow has its hot spot at a corner. */
        fun isTextShape(argb: IntArray, w: Int, h: Int, hx: Int, hy: Int): Boolean {
            var minX = w; var maxX = -1; var minY = h; var maxY = -1
            for (i in argb.indices) if (argb[i] ushr 24 != 0) {
                val x = i % w; val y = i / w
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            return bw > 0 && bh >= bw * 1.6 && kotlin.math.abs(hx - minX - bw / 2.0) <= bw * 0.35 && hy >= minY + bh * 0.25 && hy <= minY + bh * 0.75
        }
    }
}
