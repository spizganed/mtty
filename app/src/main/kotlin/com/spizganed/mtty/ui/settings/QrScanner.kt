@file:Suppress("DEPRECATION") // android.hardware.Camera: a preview and its frames in a few lines, on every phone

package com.spizganed.mtty.ui.settings

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.TextureView
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.spizganed.mtty.platform.Logs
import com.spizganed.mtty.ui.kit.Corners
import com.spizganed.mtty.ui.kit.UiNote
import com.spizganed.mtty.ui.kit.trayColor

/** The camera in a square, which reads QR codes until it leaves the screen. [onText] gets each new text. It needs the camera permission. */
@Composable
internal fun QrScanner(modifier: Modifier = Modifier, onText: (String) -> Unit) {
    val context = LocalContext.current
    val found by rememberUpdatedState(onText)
    var failed by remember { mutableStateOf(false) }
    var ratio by remember { mutableFloatStateOf(9f / 16f) }
    val view = remember { TextureView(context) }
    // Only while the screen is in front: another app gets the camera.
    LifecycleResumeEffect(Unit) {
        val camera = QrCamera(context, view, { ratio = it }, { failed = true }) { found(it) }
        onPauseOrDispose { camera.close() }
    }
    if (failed) UiNote("The camera does not open.", error = true)
    else Box(modifier.fillMaxWidth().aspectRatio(1f).clip(Corners.box).background(trayColor()), contentAlignment = Alignment.Center) {
        AndroidView({ view }, Modifier.fillMaxWidth().wrapContentHeight(unbounded = true).aspectRatio(ratio))
    }
}

/** The camera on a thread of its own: it opens, shows its picture in [view] and reads one frame after the other. The callbacks run on the main thread. */
private class QrCamera(
    private val context: Context, private val view: TextureView, private val onRatio: (Float) -> Unit, private val onFail: () -> Unit, private val onText: (String) -> Unit,
) : TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("mtty-qr").apply { start() }
    private val work = Handler(thread.looper)
    private var camera: Camera? = null
    @Volatile private var closed = false
    private var last: String? = null

    init {
        view.surfaceTextureListener = this
        view.surfaceTexture?.let(::open)
    }

    private fun open(surface: SurfaceTexture) = work.post {
        if (closed || camera != null) return@post
        try {
            val info = Camera.CameraInfo()
            val id = (0 until Camera.getNumberOfCameras()).firstOrNull { Camera.getCameraInfo(it, info); info.facing == Camera.CameraInfo.CAMERA_FACING_BACK } ?: 0
            Camera.getCameraInfo(id, info)
            val c = Camera.open(id)
            camera = c
            val p = c.parameters
            // Enough points for a code on a screen, and not more to read for each frame.
            p.supportedPreviewSizes.minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 720) }?.let { p.setPreviewSize(it.width, it.height) }
            if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in p.supportedFocusModes.orEmpty()) p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            c.parameters = p
            val turned = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation * 90
            val angle = if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) (info.orientation - turned + 360) % 360 else (720 - info.orientation - turned) % 360
            c.setDisplayOrientation(angle)
            c.setPreviewTexture(surface)
            c.startPreview()
            val size = p.previewSize
            main.post { onRatio(if (angle % 180 == 0) size.width.toFloat() / size.height else size.height.toFloat() / size.width) }
            read(c, size.width, size.height)
        } catch (e: Exception) { // another app has it, or a phone without one
            Logs.w("QrScanner", "camera: ${e.message}")
            main.post { if (!closed) onFail() }
        }
    }

    private fun read(c: Camera, w: Int, h: Int) {
        if (!closed) c.setOneShotPreviewCallback { frame, _ ->
            val text = readQr(frame, w, h)
            if (text != null && text != last) { last = text; main.post { if (!closed) onText(text) } }
            read(c, w, h)
        }
    }

    fun close() {
        closed = true
        view.surfaceTextureListener = null
        work.post { camera?.run { setOneShotPreviewCallback(null); stopPreview(); release() }; camera = null; thread.quitSafely() }
    }

    override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { open(s) }
    override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
    override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
}

/** The text of the QR code in a picture whose first [w] * [h] bytes are its brightness, or null. */
internal fun readQr(luma: ByteArray, w: Int, h: Int): String? {
    val picture = PlanarYUVLuminanceSource(luma, w, h, 0, 0, w, h, false)
    // The first reads uneven light, the second a big code with camera noise.
    return listOf(HybridBinarizer(picture), GlobalHistogramBinarizer(picture)).firstNotNullOfOrNull {
        try { QRCodeReader().decode(BinaryBitmap(it), mapOf(DecodeHintType.TRY_HARDER to true)).text } catch (_: ReaderException) { null }
    }
}

private const val PAIR_TEXT = "mtty:pair:"

/** The question that the page of a PC put into its QR code ([text]), or null: another QR code. */
internal fun pairAsk(text: String): String? = text.takeIf { it.startsWith(PAIR_TEXT) }?.removePrefix(PAIR_TEXT)?.takeIf { it.isNotEmpty() && it.all { c -> c in "0123456789abcdef" } }
