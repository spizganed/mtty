package com.spizganed.meowtty

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * A small VNC (RFB 3.8) client for the desktop of the Linux system. The desktop is Xvnc on 127.0.0.1: it is an X server
 * and a VNC server in one program. The app speaks the protocol itself; no other app is involved.
 * Only what the app needs: no security (the port is loopback only), 32-bit pixels, Raw and CopyRect updates,
 * and ExtendedDesktopSize, so the desktop takes the size of the screen.
 */
class RfbClient(private val port: Int) {
    @Volatile var bitmap: Bitmap? = null
        private set
    /** Changes after each update of the picture: a Compose draw reads it to redraw. */
    var tick by mutableIntStateOf(0)
        private set
    var status by mutableStateOf("Connecting…")
        private set

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val writer = Executors.newSingleThreadExecutor()
    private var mask = 0
    private var px = 0
    private var py = 0
    private var screenId = -1
    private var screenFlags = 0
    private var wantW = 0
    private var wantH = 0

    val width get() = bitmap?.width ?: 0
    val height get() = bitmap?.height ?: 0

    fun start() {
        Thread({
            try { run() } catch (e: Throwable) {
                status = if (e is java.net.ConnectException) "No desktop runs. Start Xvnc first." else "Disconnected: ${e.message ?: e}"
            }
        }, "rfb").apply { isDaemon = true }.start()
    }

    fun stop() {
        runCatching { socket?.close() }
        writer.shutdownNow()
    }

    private fun run() {
        val s = Socket().also { it.tcpNoDelay = true; it.connect(InetSocketAddress("127.0.0.1", port), 3000) }
        socket = s
        val input = DataInputStream(s.getInputStream().buffered(1 shl 16))
        val o = s.getOutputStream().also { out = it }
        input.readFully(ByteArray(12)) // "RFB 003.008\n"
        o.write("RFB 003.008\n".toByteArray()); o.flush()
        val n = input.readUnsignedByte()
        if (n == 0) error("The server refused the connection")
        val types = ByteArray(n).also { input.readFully(it) }
        if (1.toByte() !in types) error("The server needs a login; the app supports none")
        o.write(1); o.flush()
        if (input.readInt() != 0) error("The security check failed")
        o.write(1); o.flush() // ClientInit: shared
        val w = input.readUnsignedShort()
        val h = input.readUnsignedShort()
        input.readFully(ByteArray(16)) // the server pixel format: replaced below
        input.readFully(ByteArray(input.readInt())) // the desktop name
        bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        px = w / 2; py = h / 2
        // SetPixelFormat: 32 bpp, depth 24, little endian, true colour, red shift 16, green 8, blue 0.
        send(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(), 16, 8, 0, 0, 0, 0))
        // SetEncodings: CopyRect (1), Raw (0), DesktopSize (-223), ExtendedDesktopSize (-308).
        send(byteArrayOf(2, 0, 0, 4, 0, 0, 0, 1, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x21, 0xFF.toByte(), 0xFF.toByte(), 0xFE.toByte(), 0xCC.toByte()))
        request(false)
        status = ""
        while (true) {
            when (val type = input.readUnsignedByte()) {
                0 -> {
                    input.readUnsignedByte()
                    var full = false
                    repeat(input.readUnsignedShort()) { if (rect(input)) full = true }
                    tick++
                    request(!full)
                }
                1 -> { // colour map: not used with true colour; skip it
                    input.readUnsignedByte(); input.readUnsignedShort()
                    input.skipBytes(input.readUnsignedShort() * 6)
                }
                2 -> Unit // bell
                3 -> { input.skipBytes(3); input.skipBytes(input.readInt()) } // clipboard of the server: not used yet
                else -> error("Unknown server message $type")
            }
        }
    }

    /** Reads one rectangle. Returns true when the picture changed size: ask for the whole picture then. */
    private fun rect(input: DataInputStream): Boolean {
        val x = input.readUnsignedShort(); val y = input.readUnsignedShort()
        val w = input.readUnsignedShort(); val h = input.readUnsignedShort()
        when (val enc = input.readInt()) {
            0 -> {
                val bytes = ByteArray(w * h * 4).also { input.readFully(it) }
                val px = IntArray(w * h) { i ->
                    val j = i * 4
                    0xFF shl 24 or ((bytes[j + 2].toInt() and 255) shl 16) or ((bytes[j + 1].toInt() and 255) shl 8) or (bytes[j].toInt() and 255)
                }
                bitmap?.setPixels(px, 0, w, x, y, w, h)
            }
            1 -> {
                val sx = input.readUnsignedShort(); val sy = input.readUnsignedShort()
                val px = IntArray(w * h)
                bitmap?.getPixels(px, 0, w, sx, sy, w, h)
                bitmap?.setPixels(px, 0, w, x, y, w, h)
            }
            -223 -> return resize(w, h)
            -308 -> { // x is the reason, y is the status (0 is good)
                val count = input.readUnsignedByte(); input.skipBytes(3)
                repeat(count) {
                    val id = input.readInt(); input.skipBytes(8); val flags = input.readInt()
                    if (screenId < 0) { screenId = id; screenFlags = flags }
                }
                if (screenId >= 0 && wantW > 0 && x == 0) setSize()
                return y == 0 && w > 0 && h > 0 && resize(w, h)
            }
            else -> error("Unknown picture encoding $enc")
        }
        return false
    }

    private fun resize(w: Int, h: Int): Boolean {
        if (w == width && h == height) return false
        bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        px = px.coerceIn(0, w - 1); py = py.coerceIn(0, h - 1)
        return true
    }

    private fun request(incremental: Boolean) {
        val w = width; val h = height
        send(byteArrayOf(3, if (incremental) 1 else 0, 0, 0, 0, 0, (w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte()))
    }

    /** Asks the desktop to take this size. It waits until the server told its screen id. */
    fun requestSize(w: Int, h: Int) {
        wantW = w and 1.inv(); wantH = h and 1.inv()
        if (screenId >= 0) setSize()
    }

    private fun setSize() {
        val w = wantW; val h = wantH
        if (w < 320 || h < 320 || (w == width && h == height)) return
        val id = screenId; val f = screenFlags
        send(byteArrayOf(
            251.toByte(), 0, (w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte(), 1, 0,
            (id shr 24).toByte(), (id shr 16).toByte(), (id shr 8).toByte(), id.toByte(), 0, 0, 0, 0,
            (w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte(),
            (f shr 24).toByte(), (f shr 16).toByte(), (f shr 8).toByte(), f.toByte(),
        ))
        wantW = 0
    }

    private fun send(b: ByteArray) {
        runCatching { writer.execute { runCatching { out?.write(b); out?.flush() } } }
    }

    // The pointer works like a trackpad: it moves by the finger distance and stays where it is.

    private fun sendPointer(m: Int = mask) {
        send(byteArrayOf(5, m.toByte(), (px shr 8).toByte(), px.toByte(), (py shr 8).toByte(), py.toByte()))
    }

    fun move(dx: Float, dy: Float) {
        px = (px + dx.toInt()).coerceIn(0, (width - 1).coerceAtLeast(0))
        py = (py + dy.toInt()).coerceIn(0, (height - 1).coerceAtLeast(0))
        sendPointer()
    }

    fun press() { mask = 1; sendPointer() }
    fun release() { mask = 0; sendPointer() }
    fun click(button: Int = 1) { sendPointer(button); sendPointer(0) }
    fun rightClick() = click(4)
    /** Button 4 scrolls up, button 5 scrolls down. */
    fun wheel(up: Boolean) = click(if (up) 8 else 16)

    fun key(keysym: Int, down: Boolean) {
        send(byteArrayOf(4, if (down) 1 else 0, 0, 0, (keysym shr 24).toByte(), (keysym shr 16).toByte(), (keysym shr 8).toByte(), keysym.toByte()))
    }

    fun tap(keysym: Int) { key(keysym, true); key(keysym, false) }

    fun type(text: String) {
        for (c in text.codePoints().toArray()) {
            val sym = when {
                c == '\n'.code -> KEY_ENTER
                c < 0x100 -> c
                else -> 0x01000000 or c
            }
            tap(sym)
        }
    }

    companion object {
        const val KEY_BACKSPACE = 0xff08
        const val KEY_TAB = 0xff09
        const val KEY_ENTER = 0xff0d
        const val KEY_ESCAPE = 0xff1b
    }
}

/** The Desktop page of Settings: opens the desktop of the Linux system full screen. */
@Composable
fun DesktopSettings(port: Int = DESKTOP_PORT) {
    var open by remember { mutableStateOf(false) }
    Column {
        Spacer(Modifier.height(Space.sm))
        Text(
            "A desktop runs in the Linux system as Xvnc on 127.0.0.1:$port. This screen shows it. " +
                "Drag to move the pointer, tap to click, tap twice to double click, hold and drag to move a window, " +
                "drag with two fingers to scroll, tap with two fingers to right click. " +
                "Start the desktop with the script in docs/DESKTOP.md.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
        Spacer(Modifier.height(Space.md))
        Button({ open = true }) { Text("Open the desktop") }
    }
    if (open) DesktopScreen(port) { open = false }
}

/** Port of Xvnc in the Linux system. */
const val DESKTOP_PORT = 5902

private const val HOLD_MS = 350L
/** The pointer moves this many picture pixels for one pixel of finger distance. */
private const val GAIN = 1.5f
/** Finger distance of a two-finger drag for one wheel step. */
private const val SCROLL_STEP = 40f
/** The hidden text field holds this one character: a delete key then makes the text shorter. */
private const val SENTINEL = "\u200B"

@Composable
private fun DesktopScreen(port: Int, onClose: () -> Unit) {
    val client = remember { RfbClient(port).also { it.start() } }
    DisposableEffect(Unit) { onDispose { client.stop() } }
    var keyboard by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val ime = LocalSoftwareKeyboardController.current
    LaunchedEffect(keyboard) { if (keyboard) { focus.requestFocus(); ime?.show() } else ime?.hide() }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                var sized by remember { mutableStateOf(false) }
                // The desktop takes the size of this box once. The picture still fits the box if the sizes differ.
                LaunchedEffect(box) { if (!sized && box.width > 0) { sized = true; client.requestSize(box.width, box.height) } }
                fun scale() = minOf(box.width / client.width.coerceAtLeast(1).toFloat(), box.height / client.height.coerceAtLeast(1).toFloat())
                Canvas(
                    Modifier.fillMaxSize()
                        .onSizeChanged { box = it }
                        .pointerInput(client) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var last = down.position
                                var mode = 0 // 0 waits, 1 moves, 2 holds a button, 3 scrolls
                                var two = false
                                var twoMoved = false
                                var acc = 0f
                                val deadline = System.currentTimeMillis() + HOLD_MS
                                while (true) {
                                    val e = if (mode == 0) withTimeoutOrNull((deadline - System.currentTimeMillis()).coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
                                    if (e == null) { mode = 2; client.press(); continue }
                                    val fingers = e.changes.count { it.pressed }
                                    if (fingers == 0) {
                                        when {
                                            mode == 2 -> client.release()
                                            two -> if (!twoMoved) client.rightClick()
                                            mode == 0 -> client.click()
                                        }
                                        break
                                    }
                                    if (fingers >= 2 && mode != 2) {
                                        two = true; mode = 3
                                        val dy = e.changes.filter { it.pressed }.map { it.position.y - it.previousPosition.y }.average().toFloat()
                                        if (kotlin.math.abs(dy) > 1f) twoMoved = true
                                        acc += dy
                                        while (kotlin.math.abs(acc) >= SCROLL_STEP) { client.wheel(acc > 0); acc -= if (acc > 0) SCROLL_STEP else -SCROLL_STEP }
                                        e.changes.forEach { it.consume() }
                                        continue
                                    }
                                    if (mode == 3) { e.changes.forEach { it.consume() }; continue }
                                    val c = e.changes.firstOrNull { it.pressed } ?: continue
                                    if (mode == 0 && (c.position - down.position).getDistance() > viewConfiguration.touchSlop) mode = 1
                                    if (mode == 1 || mode == 2) {
                                        val d = c.position - last
                                        val s = scale()
                                        client.move(d.x / s * GAIN, d.y / s * GAIN)
                                    }
                                    last = c.position
                                    c.consume()
                                }
                            }
                        },
                ) {
                    client.tick // subscribe to the redraw
                    val bmp = client.bitmap ?: return@Canvas
                    val s = scale()
                    drawIntoCanvas { c ->
                        val dst = android.graphics.RectF(
                            (size.width - bmp.width * s) / 2, (size.height - bmp.height * s) / 2,
                            (size.width + bmp.width * s) / 2, (size.height + bmp.height * s) / 2,
                        )
                        c.nativeCanvas.drawBitmap(bmp, null, dst, null)
                    }
                }
                if (client.status.isNotEmpty()) {
                    Text(client.status, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(Space.lg))
                }
                if (keyboard) {
                    // Hidden field: it only collects what the Android keyboard types and sends it to the desktop.
                    var field by remember { mutableStateOf(TextFieldValue(SENTINEL, TextRange(SENTINEL.length))) }
                    BasicTextField(
                        field,
                        { v ->
                            // Send the difference to the text before: the deleted characters, then the new ones.
                            val before = field.text
                            val common = before.commonPrefixWith(v.text).length
                            repeat(before.length - common) { client.tap(RfbClient.KEY_BACKSPACE) }
                            client.type(v.text.substring(common))
                            field = if (v.text.length > 40 || v.text.isEmpty()) TextFieldValue(SENTINEL, TextRange(SENTINEL.length)) else v
                        },
                        Modifier.size(1.dp).focusRequester(focus),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Send, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onSend = { client.tap(RfbClient.KEY_ENTER) }),
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                TextButton({ keyboard = !keyboard }) { Text("Keyboard") }
                TextButton({ client.tap(RfbClient.KEY_ESCAPE) }) { Text("Esc") }
                TextButton({ client.tap(RfbClient.KEY_TAB) }) { Text("Tab") }
                TextButton({ client.tap(RfbClient.KEY_ENTER) }) { Text("Enter") }
                Spacer(Modifier.weight(1f))
                TextButton(onClose) { Text("Close") }
            }
        }
    }
}
