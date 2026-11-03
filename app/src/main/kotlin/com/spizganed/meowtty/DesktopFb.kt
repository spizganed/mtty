package com.spizganed.meowtty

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
    fun start()
    fun stop()
    fun requestSize(w: Int, h: Int)
    fun move(dx: Float, dy: Float)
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
 * maps the same file, so no pixel goes over a socket. The helper agentd/desktop/fb.py on [port] tells which areas changed
 * and the pointer shape, and takes the input. A change copies the mapped pixels into the next bitmap of [ring] in one call; the bytes stay
 * B G R X, and the draw swaps blue and red with [SWAP] on the GPU: no pixel loop on the CPU.
 */
class FbClient(private val file: File, private val port: Int) : DesktopLink {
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

    /** The pixels of the screen in [file], and where they start. */
    private var pixels: MappedByteBuffer? = null
    private var offset = 0
    private var stride = 0
    /** The picture: the bytes of the file as they are (B G R X), drawn with [SWAP]. No alpha: the X byte does not count. */
    @Volatile var bitmap: Bitmap? = null
        private set
    /**
     * Three bitmaps in turn. A copy goes into the one that is neither shown now nor shown last: the GPU thread can
     * still upload that one. With one bitmap, a copy during the upload shows a frame half new, half old (tearing).
     */
    private var ring: Array<Bitmap> = emptyArray()
    private var next = 0
    /** Changes after each copy into [bitmap]: the Compose draw reads it to redraw. */
    var tick by mutableIntStateOf(0)
        private set
    private var frames = 0
    private var statsAt = System.nanoTime()

    private var socket: Socket? = null
    private var out: OutputStream? = null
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
        // Xvfb writes the file at its start; the helper starts a moment later.
        for (i in 0 until 40) { if (file.length() > 100) break; Thread.sleep(250) }
        map()
        var s: Socket? = null
        for (i in 0 until 40) {
            s = runCatching { Socket().also { it.tcpNoDelay = true; it.connect(InetSocketAddress("127.0.0.1", port), 1000) } }.getOrNull()
            if (s != null) break
            Thread.sleep(250)
        }
        s ?: error("The desktop helper does not answer")
        socket = s
        out = s.getOutputStream()
        status = ""
        val input = DataInputStream(s.getInputStream().buffered(1 shl 16))
        fun u16(): Int { val a = input.readUnsignedByte(); return a or (input.readUnsignedByte() shl 8) }
        while (true) {
            when (input.readUnsignedByte().toChar()) {
                'D' -> {
                    // The area itself does not matter: one copy of the whole screen (10 MB) takes about 3 ms.
                    repeat(4) { u16() }
                    copy()
                }
                'C' -> {
                    val w = u16(); val h = u16(); val hx = u16(); val hy = u16()
                    val name = String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) })
                    val raw = ByteArray(w * h * 4).also { input.readFully(it) }
                    val argb = IntArray(w * h)
                    ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(argb)
                    cursor = if (w * h > 0) Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888) else null
                    hotX = hx; hotY = hy
                    // A text field: the Android keyboard opens with a tap there. The name when the helper has it, else the shape.
                    textCursor = name in TEXT_CURSORS || (name.isEmpty() && isTextShape(argb, w, h, hx, hy))
                    cursorTick++
                }
                else -> error("Unknown message from the desktop helper")
            }
        }
    }

    /** Maps the XWD file of Xvfb: a big-endian header, a colour map, then the pixels (32 bits, low byte first: B G R X). */
    private fun map() {
        RandomAccessFile(file, "r").use { f ->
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
        ring = Array(3) { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) } }
        px = width / 2; py = height / 2
        copy()
    }

    /** Copies the mapped screen into [bitmap] and asks for a redraw. */
    private fun copy() {
        if (ring.isEmpty()) return
        val src = pixels?.duplicate() ?: return
        val b = ring[next]
        next = (next + 1) % ring.size
        src.position(offset)
        b.copyPixelsFromBuffer(src)
        bitmap = b
        tick++
        frames++
        val now = System.nanoTime()
        if (now - statsAt >= 2_000_000_000L) {
            if (BuildConfig.DEBUG) android.util.Log.d("Desktop", "fb %.1f frames/s".format(frames * 1e9 / (now - statsAt)))
            frames = 0; statsAt = now
        }
    }

    private fun send(b: ByteArray) {
        runCatching { writer.execute { runCatching { out?.write(b); out?.flush() } } }
    }

    private fun u16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())

    /** The Xvfb screen has the size that the app gave at the start: no change while it runs. */
    override fun requestSize(w: Int, h: Int) = Unit

    override fun move(dx: Float, dy: Float) {
        px = (px + dx.toInt()).coerceIn(0, (width - 1).coerceAtLeast(0))
        py = (py + dy.toInt()).coerceIn(0, (height - 1).coerceAtLeast(0))
        send(byteArrayOf('M'.code.toByte()) + u16(px) + u16(py))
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
        val mods = listOfNotNull(if (ctrl) RfbClient.KEY_CONTROL else null, if (alt) RfbClient.KEY_ALT else null)
        mods.forEach { key(it, true) }
        key(keysym, true); key(keysym, false)
        mods.forEach { key(it, false) }
        if (mods.isNotEmpty()) { ctrl = false; alt = false }
    }

    override fun type(text: String) {
        for (c in text.codePoints().toArray()) tap(when { c == '\n'.code -> RfbClient.KEY_ENTER; c < 0x100 -> c; else -> 0x01000000 or c })
    }

    companion object {
        /** Draws the B G R X bytes of the bitmap as colours: red and blue change places, the alpha is full. */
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
