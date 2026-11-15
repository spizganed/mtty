package com.spizganed.meowtty

import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Dialpad
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.rounded.SportsEsports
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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
class RfbClient(private val port: Int) : DesktopLink {
    @Volatile var bitmap: Bitmap? = null
        private set
    /** Changes after each update of the picture: a Compose draw reads it to redraw. */
    var tick by mutableIntStateOf(0)
        private set
    override var status by mutableStateOf("Connecting…")
        private set

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val writer = Executors.newSingleThreadExecutor()
    private var mask = 0
    /** The pointer position in picture pixels. The app draws the pointer itself, so it moves with no delay. */
    override var px by mutableIntStateOf(0)
        private set
    override var py by mutableIntStateOf(0)
        private set
    /** The pointer shape of the desktop, and the hot spot inside it. */
    @Volatile override var cursor: Bitmap? = null
        private set
    @Volatile override var hotX = 0
        private set
    @Volatile override var hotY = 0
        private set
    /** True when the pointer shape is a text cursor: a tap then opens the Android keyboard. */
    @Volatile override var textCursor = false
        private set
    private var updates = 0
    private var bytes = 0L
    private var statsAt = System.nanoTime()
    private var screenId = -1
    private var screenFlags = 0
    private var wantW = 0
    private var wantH = 0

    override val width get() = bitmap?.width ?: 0
    override val height get() = bitmap?.height ?: 0

    override fun start() {
        Thread({
            try { run() } catch (e: Throwable) {
                status = if (e is java.net.ConnectException) "No desktop runs. Start Xvnc first." else "Disconnected: ${e.message ?: e}"
            }
        }, "rfb").apply { isDaemon = true }.start()
    }

    @Volatile private var stopped = false

    override fun stop() {
        stopped = true
        runCatching { socket?.close() }
        writer.shutdownNow()
    }

    private fun run() {
        val s = Socket().also { it.tcpNoDelay = true; it.connect(InetSocketAddress("127.0.0.1", port), 3000) }
        socket = s
        if (stopped) { runCatching { s.close() }; return } // stop() came while the connection was made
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
        // SetEncodings: CopyRect (1), Raw (0), DesktopSize (-223), ExtendedDesktopSize (-308), Cursor (-239).
        send(byteArrayOf(2, 0, 0, 5, 0, 0, 0, 1, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x21, 0xFF.toByte(), 0xFF.toByte(), 0xFE.toByte(), 0xCC.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x11))
        request(false)
        status = ""
        while (true) {
            when (val type = input.readUnsignedByte()) {
                0 -> {
                    input.readUnsignedByte()
                    var full = false
                    repeat(input.readUnsignedShort()) { if (rect(input)) full = true }
                    tick++
                    updates++
                    stats()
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
                this.bytes += bytes.size
                // Little endian, red shift 16: each int is 0x00RRGGBB. Read them in one call, then set the alpha byte.
                val px = IntArray(w * h)
                java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(px)
                for (i in px.indices) px[i] = px[i] or -0x1000000
                bitmap?.setPixels(px, 0, w, x, y, w, h)
            }
            1 -> {
                val sx = input.readUnsignedShort(); val sy = input.readUnsignedShort()
                val px = IntArray(w * h)
                bitmap?.getPixels(px, 0, w, sx, sy, w, h)
                bitmap?.setPixels(px, 0, w, x, y, w, h)
            }
            -239 -> cursorShape(input, x, y, w, h)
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

    /** Reads the pointer shape: the pixels, then one bit per pixel for the shape. Finds out if it is a text cursor. */
    private fun cursorShape(input: DataInputStream, hx: Int, hy: Int, w: Int, h: Int) {
        val bytes = ByteArray(w * h * 4).also { input.readFully(it) }
        val rowBytes = (w + 7) / 8
        val mask = ByteArray(rowBytes * h).also { input.readFully(it) }
        if (w * h == 0) { cursor = null; textCursor = false; return }
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val on = (mask[y * rowBytes + x / 8].toInt() shr (7 - x % 8)) and 1 == 1
            if (on) { if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y }
            val j = i * 4
            if (on) 0xFF shl 24 or ((bytes[j + 2].toInt() and 255) shl 16) or ((bytes[j + 1].toInt() and 255) shl 8) or (bytes[j].toInt() and 255) else 0
        }
        cursor = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        hotX = hx; hotY = hy
        // A text cursor is a tall thin shape and its hot spot is in the middle. An arrow has its hot spot at a corner.
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        textCursor = bw > 0 && bh >= bw * 1.6 && kotlin.math.abs(hx - minX - bw / 2.0) <= bw * 0.35 && hy >= minY + bh * 0.25 && hy <= minY + bh * 0.75
        if (BuildConfig.DEBUG) android.util.Log.d("Desktop", "cursor ${w}x$h box ${bw}x$bh hot $hx,$hy text=$textCursor")
    }

    private fun stats() {
        val now = System.nanoTime()
        if (now - statsAt < 2_000_000_000L) return
        if (BuildConfig.DEBUG) android.util.Log.d("Desktop", "%.1f updates/s, %.1f MB/s".format(updates * 1e9 / (now - statsAt), bytes / 1048576.0 * 1e9 / (now - statsAt)))
        updates = 0; bytes = 0; statsAt = now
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
    override fun requestSize(w: Int, h: Int) {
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

    override fun move(dx: Float, dy: Float) {
        px = (px + dx.toInt()).coerceIn(0, (width - 1).coerceAtLeast(0))
        py = (py + dy.toInt()).coerceIn(0, (height - 1).coerceAtLeast(0))
        sendPointer()
    }

    override fun moveRel(dx: Int, dy: Int) = move(dx.toFloat(), dy.toFloat())
    override fun press() { mask = 1; sendPointer() }
    override fun release() { mask = 0; sendPointer() }
    override fun click(button: Int) { sendPointer(button); sendPointer(0) }
    override fun rightClick() = click(4)
    override fun middleClick() = click(2)
    /** Button 4 scrolls up, button 5 scrolls down. */
    override fun wheel(up: Boolean) = click(if (up) 8 else 16)

    override fun key(keysym: Int, down: Boolean) {
        send(byteArrayOf(4, if (down) 1 else 0, 0, 0, (keysym shr 24).toByte(), (keysym shr 16).toByte(), (keysym shr 8).toByte(), keysym.toByte()))
    }

    /** The Ctrl, Alt and Shift buttons: they apply to the next key, then let go. */
    override var ctrl by mutableStateOf(false)
    override var alt by mutableStateOf(false)
    override var shift by mutableStateOf(false)

    override fun tap(keysym: Int) {
        val mods = listOfNotNull(if (ctrl) KEY_CONTROL else null, if (alt) KEY_ALT else null, if (shift) KEY_SHIFT else null)
        mods.forEach { key(it, true) }
        key(keysym, true); key(keysym, false)
        mods.forEach { key(it, false) }
        if (mods.isNotEmpty()) { ctrl = false; alt = false; shift = false }
    }

    override fun type(text: String) {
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
        const val KEY_CONTROL = 0xffe3
        const val KEY_ALT = 0xffe9
    }
}

/** The mark of a desktop, by the id of its folder. */
private fun desktopBrand(id: String) = when {
    "plasma" in id || "kde" in id -> "kde"
    "xfce" in id -> "xfce"
    else -> null
}

/**
 * The Desktop page of Settings: installs the desktop, starts it and opens it full screen. The page reads the
 * desktops and what is installed each time it opens. An install shows its output live.
 */
@Composable
fun DesktopSettings(port: Int = DESKTOP_PORT) {
    val userland = (LocalContext.current.applicationContext as App).userland
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    // The first read of the desktops writes files: it runs off the main thread.
    var defs by remember { mutableStateOf(emptyList<DesktopDef>()) }
    var kind by remember { mutableStateOf<DesktopDef?>(null) }
    var installed by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val l = userland.desktopDefs()
            val k = userland.desktopDef()
            val i = k?.let { userland.desktopInstalled(it) } ?: false
            defs = l; kind = k; installed = i
        }
        loaded = true
    }
    var running by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    // The output of the install, or of a start that failed. It comes from a background thread: a state flow takes it.
    val log = remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList<String>()) }
    val lines by log.collectAsState()
    LaunchedEffect(open, busy) { running = withContext(Dispatchers.IO) { userland.desktopRunning() } }
    fun pick(def: DesktopDef) {
        if (busy.isNotEmpty()) return
        if (running) { scope.launch { userland.stopDesktop() }; running = false }
        kind = def; userland.setDesktopDef(def); installed = userland.desktopInstalled(def)
        log.value = emptyList(); error = null
    }
    fun install(k: DesktopDef) {
        error = null; busy = "Installing…"; log.value = emptyList()
        scope.launch { error = userland.installDesktop(k) { line -> busy = line; log.value = (log.value + line).takeLast(LOG_LINES) }; installed = userland.desktopInstalled(k); busy = "" }
    }
    fun start(k: DesktopDef) {
        error = null; busy = "Starting the desktop…"
        scope.launch {
            if (userland.startDesktop(k)) { open = true; log.value = emptyList() }
            else { error = "The desktop did not start. The log is below."; log.value = userland.desktopLog().lines().takeLast(LOG_LINES) }
            busy = ""
        }
    }
    if (LocalGlassStyle.current) Column {
        val k = kind
        if (!loaded) Unit
        else if (k == null) GlassNote("No desktop fits this Linux system. Add a folder in ~/.config/meowtty/desktops (see README.txt there).")
        else {
            if (defs.size > 1) GlassGroup(header = "Desktop", footer = k.line) {
                defs.forEach { def -> row { GlassRow(def.label, value = if (userland.desktopInstalled(def)) "Installed" else null, trailing = { if (def.id == k.id) Icon(Icons.Rounded.Check, "Picked", tint = glassPaletteOf().label) }) { pick(def) } } }
            }
            if (installed) GlassButton("Open the desktop", Modifier.fillMaxWidth(), prominent = true, enabled = busy.isEmpty()) { start(k) }
            else GlassButton("Install ${k.label}", Modifier.fillMaxWidth(), prominent = true, enabled = busy.isEmpty()) { install(k) }
            Spacer(Modifier.height(GlassTokens.margin))
            if (running) GlassGroup { row { GlassActionRow("Stop the desktop", destructive = true) { running = false; scope.launch { userland.stopDesktop() } } } }
            if (busy.isNotEmpty() && lines.isEmpty()) GlassNote(busy)
            error?.let { GlassNote(it, error = true) }
            androidx.compose.animation.AnimatedVisibility(lines.isNotEmpty()) { LogBox(lines, Modifier.padding(bottom = GlassTokens.margin)) }
        }
        GlassNote("A Linux desktop on this phone. It opens in landscape. More desktops: ~/.config/meowtty/desktops (see README.txt).")
    } else
    Column {
        Spacer(Modifier.height(Space.sm))
        Text(
            "A Linux desktop on this phone. It opens in landscape.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
        Spacer(Modifier.height(Space.md))
        val k = kind
        if (!loaded) {
            Unit
        } else if (k == null) {
            Text("No desktop fits this Linux system. Add a folder in ~/.config/meowtty/desktops (see README.txt there).", color = MaterialTheme.colorScheme.onSurface)
        } else {
            if (defs.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    defs.forEach { def ->
                        Chip(def.label, k.id == def.id, brand = desktopBrand(def.id)) {
                            if (busy.isEmpty()) {
                                if (running) { scope.launch { userland.stopDesktop() }; running = false }
                                kind = def; userland.setDesktopDef(def); installed = userland.desktopInstalled(def)
                                log.value = emptyList(); error = null
                            }
                        }
                    }
                }
                Spacer(Modifier.height(Space.md))
            }
            SettingsCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    desktopBrand(k.id)?.let { BrandIcon(it, MaterialTheme.colorScheme.onSurface, 24.dp); Spacer(Modifier.width(Space.md)) }
                    Column(Modifier.weight(1f)) {
                        Text(k.label, color = MaterialTheme.colorScheme.onSurface, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        Text(k.line, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                    }
                    if (installed) Icon(Icons.Rounded.CheckCircle, "Installed", tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(Space.md))
                if (!installed) {
                    Button({
                        error = null; busy = "Installing…"; log.value = emptyList()
                        scope.launch {
                            error = userland.installDesktop(k) { line -> busy = line; log.value = (log.value + line).takeLast(LOG_LINES) }
                            installed = userland.desktopInstalled(k); busy = ""
                        }
                    }, enabled = busy.isEmpty()) { Text("Install ${k.label}") }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
                        Button({
                            error = null; busy = "Starting the desktop…"
                            scope.launch {
                                if (userland.startDesktop(k)) { open = true; log.value = emptyList() }
                                else { error = "The desktop did not start. The log is below."; log.value = userland.desktopLog().lines().takeLast(LOG_LINES) }
                                busy = ""
                            }
                        }, enabled = busy.isEmpty()) { Text("Open the desktop") }
                        if (running) TextButton({ running = false; scope.launch { userland.stopDesktop() } }) { Text("Stop") }
                    }
                }
                if (busy.isNotEmpty() && lines.isEmpty()) { Spacer(Modifier.height(Space.sm)); Text(busy, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small) }
                error?.let { Spacer(Modifier.height(Space.sm)); Text(it, color = MaterialTheme.colorScheme.error, fontSize = TextSize.small) }
                androidx.compose.animation.AnimatedVisibility(lines.isNotEmpty()) { LogBox(lines, Modifier.padding(top = Space.md)) }
            }
        }
        Spacer(Modifier.height(Space.md))
        Text(
            "More desktops: ~/.config/meowtty/desktops (see README.txt).",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small,
        )
    }
    if (open) {
        var link by remember { mutableStateOf<DesktopLink?>(null) }
        LaunchedEffect(Unit) { link = withContext(Dispatchers.IO) { userland.desktopLink(port) } }
        link?.let { DesktopScreen(it) { open = false } }
    }
}

/** The last lines of a desktop install that the page keeps. */
private const val LOG_LINES = 200

/** True when the chosen desktop is installed: the Desktop shortcut then starts it, not its settings page. */
fun Userland.desktopReady(): Boolean = desktopDef()?.let { desktopInstalled(it) } == true

/** Starts the chosen desktop and shows it full screen. A spinner shows while it starts. */
@Composable
fun DesktopLaunch(onClose: () -> Unit) {
    val context = LocalContext.current
    val userland = (context.applicationContext as App).userland
    var ready by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<DesktopLink?>(null) }
    LaunchedEffect(Unit) {
        val k = withContext(Dispatchers.IO) { userland.desktopDef() }
        // The port check is network work: off the main thread.
        if (k != null && userland.startDesktop(k)) { picked = withContext(Dispatchers.IO) { userland.desktopLink() }; ready = true }
        else {
            android.widget.Toast.makeText(context, "The desktop did not start. Settings, Desktop shows the log.", android.widget.Toast.LENGTH_LONG).show()
            onClose()
        }
    }
    if (ready) {
        // The mapped screen of Xvfb when the desktop runs it (the fast path); else the VNC picture of Xvnc.
        val link = remember { picked ?: RfbClient(DESKTOP_PORT) }
        DesktopScreen(link, onClose)
    }
    else Dialog(onClose) {
        Row(
            Modifier.clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(Space.xl),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(Space.xl), strokeWidth = Space.xxs)
            Spacer(Modifier.width(Space.lg))
            Text("Starting the desktop…", color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** The apps share the network of the phone, so each app takes its own ports and X display (release 0, Dev 10). */
val DESKTOP_PORT = 5902 + BuildConfig.DESKTOP_SLOT
/** Port of the desktop helper of the fast path (meowttyd/desktop/fb.py). */
val DESKTOP_FB_PORT = 5903 + BuildConfig.DESKTOP_SLOT
/** The number of the X display of the desktop. */
val DESKTOP_DISPLAY = 2 + BuildConfig.DESKTOP_SLOT

private const val HOLD_MS = 350L
/** After a change of the shared screen buffer, the desktop redraws at every display frame for this long. */
private const val LIVE_NS = 500_000_000L
/** At most 60 redraws a second: a 120 Hz screen would draw each picture twice, and that takes GPU time from the apps. */
private const val REDRAW_NS = 15_000_000L
/** The pointer moves this many picture pixels for one pixel of finger distance. */
private const val GAIN = 1.5f
/** Finger distance of a two-finger drag for one wheel step. */
private const val SCROLL_STEP = 40f
/** The hidden text field holds this one character: a delete key then makes the text shorter. */
private const val SENTINEL = "\u200B"

@Composable
private fun DesktopScreen(client: DesktopLink, onClose: () -> Unit) {
    remember(client) { client.start(); true }
    // The sound of the desktop: the pipe sink of PulseAudio, played while the desktop shows.
    val audioContext = LocalContext.current
    DisposableEffect(Unit) {
        val audio = (audioContext.applicationContext as App).userland.desktopAudioFile()?.let { DesktopAudio(it) }
        audio?.start()
        onDispose { audio?.stop() }
    }
    DisposableEffect(Unit) { onDispose { client.stop() } }
    // The clipboard both ways: a copy in X goes to Android, and the Android clipboard goes to X (at the start and at each change).
    val clipContext = LocalContext.current
    DisposableEffect(client) {
        val fb = client as? FbClient
        val cm = clipContext.getSystemService(android.content.ClipboardManager::class.java)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        fun push() { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(clipContext)?.toString()?.let { fb?.sendClipboard(it) } }
        val listener = android.content.ClipboardManager.OnPrimaryClipChangedListener { push() }
        if (fb != null) {
            fb.onClipboard = { text -> main.post { cm.setPrimaryClip(android.content.ClipData.newPlainText("Desktop", text)) } }
            cm.addPrimaryClipChangedListener(listener)
            push()
        }
        onDispose { fb?.onClipboard = null; cm.removePrimaryClipChangedListener(listener) }
    }
    var keyboard by remember { mutableStateOf(false) }
    var showKeyboard by remember { mutableIntStateOf(0) }
    var keysShown by remember { mutableStateOf(false) }
    var padShown by remember { mutableStateOf(false) }
    // The keys row of the terminal, as the user set it in Settings, Terminal.
    val keysContext = LocalContext.current
    val keys = remember { KeysPrefs(keysContext.getSharedPreferences("meowtty", android.content.Context.MODE_PRIVATE)) }.keys.collectAsState().value
    // The desktop is landscape only while it is open (the app is portrait only otherwise): it flips between the two landscape sides, never to portrait.
    val context = LocalContext.current
    DisposableEffect(Unit) {
        var c = context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val activity = c as? android.app.Activity
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }
    val focus = remember { FocusRequester() }
    val ime = LocalSoftwareKeyboardController.current
    LaunchedEffect(keyboard, showKeyboard) { if (keyboard) { focus.requestFocus(); ime?.show() } else ime?.hide() }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        // Full screen: hide the status bar and the navigation bar. A swipe from the edge shows them for a moment.
        val dialogView = androidx.compose.ui.platform.LocalView.current
        SideEffect {
            (dialogView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
                androidx.core.view.WindowCompat.getInsetsController(w, dialogView).apply {
                    systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                }
            }
        }
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                var lastW by remember { mutableIntStateOf(0) }
                // The desktop takes the size of this box. The Android keyboard changes the height only: ignore that.
                LaunchedEffect(box) {
                    if (box.width > 0 && (box.width != lastW || !keyboard)) { lastW = box.width; client.requestSize(box.width, box.height) }
                }
                // With the Android keyboard up the picture keeps its width and pans to the pointer; without it the picture fits the box.
                fun scale(): Float {
                    val byWidth = box.width / client.width.coerceAtLeast(1).toFloat()
                    return if (keyboard) byWidth else minOf(byWidth, box.height / client.height.coerceAtLeast(1).toFloat())
                }
                // The fast path: the picture is a GL view under the Canvas. The Canvas then draws only the pointer.
                // The shared buffer shows the newest pixels at each draw. The reports of the helper come late when the
                // CPU is busy (a video): after each report, redraw at every display frame for a while.
                (client as? FbClient)?.takeIf { it.shared }?.let { fb ->
                    LaunchedEffect(fb) {
                        var last = 0L
                        while (true) androidx.compose.runtime.withFrameNanos { now ->
                            if (now - fb.lastChange < LIVE_NS && now - last >= REDRAW_NS) { last = now; fb.redraw() }
                        }
                    }
                }
                // The shared buffer of the native X server needs no GL view: the Canvas draws it.
                val renderer = (client as? FbClient)?.takeIf { !it.shared }?.let { fb -> remember(fb) { FbRenderer(fb) } }
                renderer?.ground = MaterialTheme.colorScheme.background.toArgb()
                if (renderer != null) androidx.compose.ui.viewinterop.AndroidView(
                    { ctx ->
                        android.opengl.GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            setRenderer(renderer)
                            renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
                            (client as FbClient).onFrame = { requestRender() }
                        }
                    },
                    Modifier.fillMaxSize(),
                    onRelease = { (client as FbClient).onFrame = null },
                )
                Canvas(
                    Modifier.fillMaxSize()
                        .onSizeChanged { box = it }
                        .pointerInput(client) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var last = down.position
                                var mode = 0 // 0 waits, 1 moves, 2 holds a button, 3 scrolls
                                var two = false
                                var three = false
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
                                            two -> if (!twoMoved) { if (three) client.middleClick() else client.rightClick() }
                                            mode == 0 -> {
                                                client.click()
                                                if (client.textCursor) { keyboard = true; showKeyboard++ } else keyboard = false
                                            }
                                        }
                                        break
                                    }
                                    if (fingers >= 2 && mode != 2) {
                                        two = true; mode = 3
                                        if (fingers >= 3) three = true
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
                    // Subscribe to the redraw: a new picture, or a new pointer shape.
                    if (client is RfbClient) client.tick else (client as FbClient).let { it.tick; it.cursorTick }
                    if (client.width == 0) return@Canvas
                    val s = scale()
                    drawIntoCanvas { c ->
                        val pictureH = client.height * s
                        val top = if (pictureH <= size.height) (size.height - pictureH) / 2
                        else (size.height / 2 - client.py * s).coerceIn(size.height - pictureH, 0f)
                        val dst = android.graphics.RectF((size.width - client.width * s) / 2, top, (size.width + client.width * s) / 2, top + pictureH)
                        if (client is RfbClient) client.bitmap?.let { c.nativeCanvas.drawBitmap(it, null, dst, null) }
                        else (client as FbClient).hwBitmap?.let { c.nativeCanvas.drawBitmap(it, null, dst, FbClient.SWAP); client.countFrame(0, 0) }
                            ?: run { if (renderer != null && renderer.dst != dst) { renderer.dst = dst; client.onFrame?.invoke() } }
                        client.cursor?.let { cur ->
                            val ox = dst.left + (client.px - client.hotX) * s
                            val oy = dst.top + (client.py - client.hotY) * s
                            c.nativeCanvas.drawBitmap(cur, null, android.graphics.RectF(ox, oy, ox + cur.width * s, oy + cur.height * s), null)
                        }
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
                // The keys row of the terminal floats over the bottom of the desktop. It shows and hides with the button at the side.
                if (keysShown) Box(Modifier.align(Alignment.BottomCenter).padding(end = SIDE_BAR)) {
                    val ctrl = client.ctrl; val alt = client.alt; val shift = client.shift
                    KeysTray(keys, latched = { k -> (k.latch == "ctrl" && ctrl) || (k.latch == "alt" && alt) || (k.latch == "shift" && shift) }, hold = { k -> holdKeysym(k)?.let { sym -> { down: Boolean -> client.key(sym, down) } } }) { k -> desktopKey(client, k) }
                }
                if (padShown) {
                    // The camera: a drag anywhere (under the buttons) moves the pointer by the finger's change, as a mouse does.
                    Box(Modifier.fillMaxSize().padding(end = SIDE_BAR).pointerInput(client) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            client.moveRel((drag.x * LOOK_GAIN).roundToInt(), (drag.y * LOOK_GAIN).roundToInt())
                        }
                    })
                    GamePad(client, Modifier.align(Alignment.BottomCenter).padding(end = SIDE_BAR, bottom = Space.lg))
                }
                Column(
                    Modifier.align(Alignment.CenterEnd).padding(Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    SideButton(Icons.Rounded.Close, "Close the desktop", false, onClose)
                    SideButton(Icons.Rounded.Keyboard, "Android keyboard", keyboard) { keyboard = !keyboard; if (keyboard) showKeyboard++ }
                    SideButton(Icons.Rounded.Dialpad, if (keysShown) "Hide the keys row" else "Show the keys row", keysShown) { keysShown = !keysShown }
                    SideButton(Icons.Rounded.SportsEsports, if (padShown) "Hide the gamepad" else "Show the gamepad", padShown) { padShown = !padShown }
                }
            }
        }
    }
}

/** X keysyms of the gamepad buttons. */
private const val KEY_CONTROL_L = 0xffe3
private const val KEY_SPACE = 0x20

/** How many desktop pixels a finger pixel turns: the camera speed of the gamepad. */
private const val LOOK_GAIN = 1.5f

/**
 * A gamepad over the desktop: W, A, S, D on the left; fire (the left mouse button), jump, crouch, run, use and reload on the right.
 * Each button holds its key while the finger is down. The fingers work at the same time.
 */
@Composable
private fun GamePad(client: DesktopLink, modifier: Modifier) {
    fun key(sym: Int): (Boolean) -> Unit = { down -> client.key(sym, down) }
    Row(modifier.fillMaxWidth().padding(horizontal = Space.lg), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            PadButton("W", key('w'.code))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                PadButton("A", key('a'.code)); PadButton("S", key('s'.code)); PadButton("D", key('d'.code))
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                PadButton("E", key('e'.code)); PadButton("R", key('r'.code)); PadButton("Run", key(KEY_SHIFT))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                PadButton("Duck", key(KEY_CONTROL_L)); PadButton("Jump", key(KEY_SPACE))
                PadButton("Fire") { down -> if (down) client.press() else client.release() }
            }
        }
    }
}

/** A round gamepad button: [hold] gets true when a finger goes down and false when it lifts. */
@Composable
private fun PadButton(label: String, hold: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val view = androidx.compose.ui.platform.LocalView.current
    var down by remember { mutableStateOf(false) }
    Box(
        Modifier.size(56.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(if (down) cs.primary else cs.surface.copy(alpha = 0.7f))
            .pointerInput(hold) {
                detectTapGestures(onPress = {
                    down = true
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    hold(true)
                    try { tryAwaitRelease() } finally { hold(false); down = false }
                })
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (down) cs.onPrimary else cs.onSurface, fontSize = TextSize.small, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

/** The width of the column of buttons at the right edge of the desktop. */
private val SIDE_BAR = 56.dp

/** A round button at the side of the desktop, on a dim disc so it shows on any picture. [on]: filled with the accent. */
@Composable
private fun SideButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.material3.FilledIconButton(
        onClick, Modifier.size(48.dp),
        colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
            containerColor = if (on) cs.primary else cs.surface.copy(alpha = 0.8f),
            contentColor = if (on) cs.onPrimary else cs.onSurface,
        ),
    ) { Icon(icon, label) }
}

/** The X keysyms of the named keys of a combo (see [Combo.NAMED]). */
private val NAMED_KEYSYMS = mapOf(
    "esc" to 0xff1b, "tab" to 0xff09, "enter" to 0xff0d, "backspace" to 0xff08, "up" to 0xff52, "down" to 0xff54, "left" to 0xff51,
    "right" to 0xff53, "home" to 0xff50, "end" to 0xff57, "pgup" to 0xff55, "pgdn" to 0xff56, "insert" to 0xff63, "delete" to 0xffff, "space" to 0x20,
) + (1..12).associate { "f$it" to 0xffbe + it - 1 }

/** The terminal sequences of the default keys, as X keys. */
private val SEQUENCES = mapOf("\\e[A" to 0xff52, "\\e[B" to 0xff54, "\\e[C" to 0xff53, "\\e[D" to 0xff51)

/** Presses [keysym] with the modifiers [mods] down. */
private fun chord(link: DesktopLink, mods: List<Int>, keysym: Int) {
    mods.forEach { link.key(it, true) }
    link.key(keysym, true); link.key(keysym, false)
    mods.reversed().forEach { link.key(it, false) }
}

/** A key of the keys row on the desktop: the latches, the combos, and the text or terminal sequence of the key as X keys. */
private fun desktopKey(link: DesktopLink, k: KeyDef) {
    when {
        k.latch == "ctrl" -> link.ctrl = !link.ctrl
        k.latch == "alt" -> link.alt = !link.alt
        k.latch == "shift" -> link.shift = !link.shift
        k.combo != null -> {
            val parts = k.combo.split('+')
            val mods = parts.dropLast(1).mapNotNull { mapOf("ctrl" to RfbClient.KEY_CONTROL, "alt" to RfbClient.KEY_ALT, "shift" to KEY_SHIFT)[it] }
            val base = parts.last()
            (NAMED_KEYSYMS[base] ?: base.singleOrNull()?.code)?.let { chord(link, mods, it) }
        }
        k.send in SEQUENCES -> link.tap(SEQUENCES.getValue(k.send))
        k.send == "\\e[Z" -> chord(link, listOf(KEY_SHIFT), RfbClient.KEY_TAB)
        else -> for (b in String(keyBytes(k.send)).codePoints().toArray()) when {
            b == 27 -> link.tap(RfbClient.KEY_ESCAPE)
            b == 9 -> link.tap(RfbClient.KEY_TAB)
            b == 13 || b == 10 -> link.tap(RfbClient.KEY_ENTER)
            b == 127 -> link.tap(RfbClient.KEY_BACKSPACE)
            // A control character (^C): Ctrl and its letter.
            b < 32 -> chord(link, listOf(RfbClient.KEY_CONTROL), b + 0x60)
            else -> link.type(String(Character.toChars(b)))
        }
    }
}

internal const val KEY_SHIFT = 0xffe1

/** The X key of a key of the row that stays down while the finger does (arrows, named keys, one letter); else null. */
private fun holdKeysym(k: KeyDef): Int? {
    if (k.latch != null || k.combo != null) return null
    SEQUENCES[k.send]?.let { return it }
    val cp = k.send.codePoints().toArray()
    return when {
        cp.size != 1 -> null
        cp[0] == 27 -> RfbClient.KEY_ESCAPE
        cp[0] == 9 -> RfbClient.KEY_TAB
        cp[0] == 13 || cp[0] == 10 -> RfbClient.KEY_ENTER
        cp[0] == 127 -> RfbClient.KEY_BACKSPACE
        cp[0] in 33..126 -> cp[0]
        else -> null
    }
}

/** The Developer tools page of Settings: the optional modules of [MODULES], each with its install button. */
@Composable
fun ToolsSettings() {
    val userland = (LocalContext.current.applicationContext as App).userland
    val scope = rememberCoroutineScope()
    val distro by userland.installed.collectAsState()
    val liveLog by userland.log.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var line by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var log by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet()) }
    fun install(m: ModuleDef) {
        error = null; busy = m.id; line = "Starting…"
        scope.launch { error = userland.installModule(m) { line = it }; done = MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet(); busy = null }
    }
    if (LocalGlassStyle.current) Column {
        GlassGroup(header = "Modules", footer = "Big optional installs for the Linux system in use. Run an installed one again to update it.") {
            MODULES.forEach { m ->
                val fits = distro?.let { it in m.distros } ?: false
                row {
                    GlassRow(
                        m.label,
                        detail = when { busy == m.id -> line; !fits -> "Needs ${m.distros.joinToString(" or ") { it.label }}."; else -> "${m.line} About ${m.sizeMb} MB." },
                        trailing = {
                            when {
                                busy == m.id -> WorkingSpinner()
                                fits -> { if (m.id in done) InstalledMark(); GlassButton(if (m.id in done) "Update" else "Install", enabled = busy == null) { install(m) } }
                            }
                        },
                    )
                }
            }
        }
        error?.let { GlassNote(it, error = true) }
        // The output of the install, live and after a failure.
        androidx.compose.animation.AnimatedVisibility(liveLog.isNotEmpty() && (busy != null || error != null)) { LogBox(liveLog, Modifier.padding(bottom = GlassTokens.margin)) }
        GlassGroup { row { GlassRow("Install log", chevron = true) { log = userland.moduleLog() } } }
    } else
    Column {
        Spacer(Modifier.height(Space.sm))
        Text("Big optional installs for the Linux system in use.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        Spacer(Modifier.height(Space.md))
        MODULES.forEach { m ->
            val fits = distro?.let { it in m.distros } ?: false
            Column(Modifier.fillMaxWidth().clip(Corners.large).background(MaterialTheme.colorScheme.surface).padding(Space.lg)) {
                Text(m.label, color = MaterialTheme.colorScheme.onSurface, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                Text("${m.line} About ${m.sizeMb} MB.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                Spacer(Modifier.height(Space.sm))
                when {
                    m.id in done -> Text("Installed. Run it again to update.", color = MaterialTheme.colorScheme.primary, fontSize = TextSize.small)
                    !fits -> Text("Needs ${m.distros.joinToString(" or ") { it.label }}. Switch in Settings, Linux systems.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
                }
                if (fits) {
                    Spacer(Modifier.height(Space.xs))
                    Button({
                        error = null; busy = m.id; line = "Starting…"
                        scope.launch {
                            error = userland.installModule(m) { line = it }
                            done = MODULES.filter { userland.moduleInstalled(it) }.map { it.id }.toSet(); busy = null
                        }
                    }, enabled = busy == null) { Text(if (m.id in done) "Run again" else "Install") }
                }
                if (busy == m.id) { Spacer(Modifier.height(Space.sm)); androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth()); Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption, maxLines = 2) }
            }
            Spacer(Modifier.height(Space.sm))
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        androidx.compose.animation.AnimatedVisibility(liveLog.isNotEmpty() && (busy != null || error != null)) { LogBox(liveLog, Modifier.padding(top = Space.md)) }
        TextButton({ log = userland.moduleLog() }) { Text("Show the log") }
    }
    log?.let { text ->
        AlertDialog(
            onDismissRequest = { log = null },
            title = { Text("Install log") },
            text = { Text(text, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = TextSize.small, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ log = null }) { Text("Close") } },
        )
    }
}
