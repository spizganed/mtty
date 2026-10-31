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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.input.pointer.PointerEventType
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
 * Only what the app needs: no security (the port is loopback only), 32-bit pixels, Raw and CopyRect updates.
 */
class RfbClient(private val port: Int) {
    var bitmap: Bitmap? = null
        private set
    /** Changes after each update of the picture: a Compose draw reads it to redraw. */
    var tick by mutableIntStateOf(0)
        private set
    var status by mutableStateOf("Connecting…")
        private set
    var failed by mutableStateOf(false)
        private set

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val writer = Executors.newSingleThreadExecutor()
    private var buttons = 0

    val width get() = bitmap?.width ?: 0
    val height get() = bitmap?.height ?: 0

    fun start() {
        Thread({
            try { run() } catch (e: Throwable) {
                failed = true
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
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap = bmp
        // SetPixelFormat: 32 bpp, depth 24, little endian, true colour, red shift 16, green 8, blue 0.
        send(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(), 16, 8, 0, 0, 0, 0))
        // SetEncodings: CopyRect (1), Raw (0).
        send(byteArrayOf(2, 0, 0, 2, 0, 0, 0, 1, 0, 0, 0, 0))
        request(false)
        status = ""
        while (true) {
            when (val type = input.readUnsignedByte()) {
                0 -> {
                    input.readUnsignedByte()
                    repeat(input.readUnsignedShort()) { rect(input, bmp) }
                    tick++
                    request(true)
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

    private fun rect(input: DataInputStream, bmp: Bitmap) {
        val x = input.readUnsignedShort(); val y = input.readUnsignedShort()
        val w = input.readUnsignedShort(); val h = input.readUnsignedShort()
        when (val enc = input.readInt()) {
            0 -> {
                val bytes = ByteArray(w * h * 4).also { input.readFully(it) }
                val px = IntArray(w * h) { i ->
                    val j = i * 4
                    0xFF shl 24 or ((bytes[j + 2].toInt() and 255) shl 16) or ((bytes[j + 1].toInt() and 255) shl 8) or (bytes[j].toInt() and 255)
                }
                bmp.setPixels(px, 0, w, x, y, w, h)
            }
            1 -> {
                val sx = input.readUnsignedShort(); val sy = input.readUnsignedShort()
                val px = IntArray(w * h)
                bmp.getPixels(px, 0, w, sx, sy, w, h)
                bmp.setPixels(px, 0, w, x, y, w, h)
            }
            else -> error("Unknown picture encoding $enc")
        }
    }

    private fun request(incremental: Boolean) {
        val w = width; val h = height
        send(byteArrayOf(3, if (incremental) 1 else 0, 0, 0, 0, 0, (w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte()))
    }

    private fun send(b: ByteArray) {
        runCatching { writer.execute { runCatching { out?.write(b); out?.flush() } } }
    }

    /** A touch or mouse move at picture pixel ([x], [y]); [down] is the left button. */
    fun pointer(x: Int, y: Int, down: Boolean) {
        buttons = if (down) 1 else 0
        val cx = x.coerceIn(0, width - 1); val cy = y.coerceIn(0, height - 1)
        send(byteArrayOf(5, buttons.toByte(), (cx shr 8).toByte(), cx.toByte(), (cy shr 8).toByte(), cy.toByte()))
    }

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
        const val KEY_LEFT = 0xff51
        const val KEY_UP = 0xff52
        const val KEY_RIGHT = 0xff53
        const val KEY_DOWN = 0xff54
    }
}

/** The Desktop page of Settings: opens the desktop of the Linux system full screen. */
@Composable
fun DesktopSettings(port: Int = DESKTOP_PORT) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(Space.sm))
        Text(
            "A desktop runs in the Linux system as Xvnc on 127.0.0.1:$port. This screen shows it and sends touch and keys. " +
                "Start it from the Servers, services and scripts screen, or with the script in docs/DESKTOP.md.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
        Spacer(Modifier.height(Space.md))
        Button({ open = true }) { Text("Open the desktop") }
    }
    if (open) DesktopScreen(port) { open = false }
}

/** Port of Xvnc in the Linux system. */
const val DESKTOP_PORT = 5902

@Composable
private fun DesktopScreen(port: Int, onClose: () -> Unit) {
    val client = remember { RfbClient(port).also { it.start() } }
    DisposableEffect(Unit) { onDispose { client.stop() } }
    var typing by remember { mutableStateOf(false) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                // The picture fits the box; the offset and scale map a touch back to a picture pixel.
                fun scale() = minOf(box.width / client.width.coerceAtLeast(1).toFloat(), box.height / client.height.coerceAtLeast(1).toFloat())
                fun toPicture(p: Offset): Pair<Int, Int> {
                    val s = scale()
                    val ox = (box.width - client.width * s) / 2; val oy = (box.height - client.height * s) / 2
                    return ((p.x - ox) / s).toInt() to ((p.y - oy) / s).toInt()
                }
                Canvas(
                    Modifier.fillMaxSize()
                        .onSizeChanged { box = it }
                        .pointerInput(client) {
                            awaitEachGesture {
                                if (client.width == 0) return@awaitEachGesture
                                val down = awaitFirstDown()
                                var last = down.position
                                toPicture(last).let { client.pointer(it.first, it.second, true) }
                                do {
                                    val e = awaitPointerEvent()
                                    val c = e.changes.first()
                                    last = c.position
                                    toPicture(last).let { client.pointer(it.first, it.second, c.pressed) }
                                    c.consume()
                                } while (c.pressed && e.type != PointerEventType.Release)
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
            }
            Row(Modifier.fillMaxWidth().padding(Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                TextButton({ typing = true }) { Text("Type") }
                TextButton({ client.tap(RfbClient.KEY_ESCAPE) }) { Text("Esc") }
                TextButton({ client.tap(RfbClient.KEY_TAB) }) { Text("Tab") }
                TextButton({ client.tap(RfbClient.KEY_BACKSPACE) }) { Text("Bksp") }
                TextButton({ client.tap(RfbClient.KEY_ENTER) }) { Text("Enter") }
                Spacer(Modifier.weight(1f))
                TextButton(onClose) { Text("Close") }
            }
        }
    }
    if (typing) {
        var text by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { typing = false },
            title = { Text("Type into the desktop") },
            text = { OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton({ client.type(text); typing = false }) { Text("Send") } },
            dismissButton = { TextButton({ typing = false }) { Text("Cancel") } },
        )
    }
}
