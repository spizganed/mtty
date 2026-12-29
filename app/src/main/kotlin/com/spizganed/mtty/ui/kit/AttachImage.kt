package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Attached pictures get smaller before the upload, for every agent: the long edge goes down to [IMAGE_EDGE] and a photo or
 * screenshot becomes a JPEG. The models scale a bigger picture down anyway (Claude at 1568 px), so a big one costs upload
 * time and transcript size and gives the agent nothing more. A small picture, a GIF and a picture with transparency stay
 * as they are, except for the size.
 */
internal const val IMAGE_EDGE = 1568
private const val IMAGE_SMALL = 512 * 1024
private const val JPEG_QUALITY = 85
private val SCALED = Regex("""\.(png|jpe?g|webp|heic|heif)$""", RegexOption.IGNORE_CASE)

/** The size that fits [w] x [h] into [edge] on its long side; the same size when it fits already. */
internal fun fitInside(w: Int, h: Int, edge: Int = IMAGE_EDGE): Pair<Int, Int> {
    val long = maxOf(w, h)
    if (long <= edge || long <= 0) return w to h
    val k = edge.toDouble() / long
    return maxOf(1, Math.round(w * k).toInt()) to maxOf(1, Math.round(h * k).toInt())
}

/** The turn and mirror that show an EXIF orientation upright: degrees clockwise, then a flip across the vertical axis. */
internal data class ExifTurn(val degrees: Int, val flip: Boolean) { val upright get() = degrees == 0 && !flip }

internal fun exifTurn(orientation: Int): ExifTurn = when (orientation) {
    ExifInterface.ORIENTATION_ROTATE_90 -> ExifTurn(90, false)
    ExifInterface.ORIENTATION_ROTATE_180 -> ExifTurn(180, false)
    ExifInterface.ORIENTATION_ROTATE_270 -> ExifTurn(270, false)
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifTurn(0, true)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifTurn(180, true)
    ExifInterface.ORIENTATION_TRANSPOSE -> ExifTurn(270, true)
    ExifInterface.ORIENTATION_TRANSVERSE -> ExifTurn(90, true)
    else -> ExifTurn(0, false)
}

/** True when a pixel of a [w] x [h] picture is not opaque. [read] fills in the row y. */
internal fun seeThrough(w: Int, h: Int, read: (y: Int, row: IntArray) -> Unit): Boolean {
    val row = IntArray(w)
    return (0 until h).any { y -> read(y, row); row.any { it ushr 24 != 0xFF } }
}

private fun readTurn(bytes: ByteArray): ExifTurn = runCatching {
    exifTurn(ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
}.getOrDefault(ExifTurn(0, false))

/** The name and bytes to upload for an attached file [name]: a smaller picture, or the file as it is. */
internal fun optimizedAttachment(name: String, bytes: ByteArray): Pair<String, ByteArray> {
    if (!SCALED.containsMatchIn(name)) return name to bytes
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val (w, h) = bounds.outWidth to bounds.outHeight
    if (w <= 0 || h <= 0) return name to bytes
    val (tw, th) = fitInside(w, h)
    val turn = readTurn(bytes)
    if (tw == w && bytes.size <= IMAGE_SMALL && turn.upright) return name to bytes
    var sample = 1
    while (w / (sample * 2) >= tw && h / (sample * 2) >= th) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return name to bytes
    val scaled = if (decoded.width == tw && decoded.height == th) decoded else Bitmap.createScaledBitmap(decoded, tw, th, true)
    // The re-encoded file has no EXIF: turn the pixels upright, or a portrait photo goes out on its side.
    val upright = if (turn.upright) scaled else Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height,
        Matrix().apply { if (turn.flip) postScale(-1f, 1f); postRotate(turn.degrees.toFloat()) }, true)
    if (upright !== scaled && scaled !== decoded) scaled.recycle()
    // A screenshot can have an alpha channel and no pixel that uses it.
    val alpha = upright.hasAlpha() && seeThrough(upright.width, upright.height) { y, row -> upright.getPixels(row, 0, row.size, 0, y, row.size, 1) }
    val out = ByteArrayOutputStream()
    upright.compress(if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (alpha) 100 else JPEG_QUALITY, out)
    if (upright !== decoded) upright.recycle()
    decoded.recycle()
    val small = out.toByteArray()
    if (small.size >= bytes.size && tw == w && turn.upright) return name to bytes
    return name.substringBeforeLast('.') + (if (alpha) ".png" else ".jpg") to small
}
