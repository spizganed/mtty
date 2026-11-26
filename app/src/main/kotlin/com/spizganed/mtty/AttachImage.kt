package com.spizganed.mtty

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

/** The name and bytes to upload for an attached file [name]: a smaller picture, or the file as it is. */
internal fun optimizedAttachment(name: String, bytes: ByteArray): Pair<String, ByteArray> {
    if (!SCALED.containsMatchIn(name)) return name to bytes
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val (w, h) = bounds.outWidth to bounds.outHeight
    if (w <= 0 || h <= 0) return name to bytes
    val (tw, th) = fitInside(w, h)
    if (tw == w && bytes.size <= IMAGE_SMALL) return name to bytes
    var sample = 1
    while (w / (sample * 2) >= tw && h / (sample * 2) >= th) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return name to bytes
    val scaled = if (decoded.width == tw && decoded.height == th) decoded else Bitmap.createScaledBitmap(decoded, tw, th, true)
    val alpha = scaled.hasAlpha()
    val out = ByteArrayOutputStream()
    scaled.compress(if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (alpha) 100 else JPEG_QUALITY, out)
    if (scaled !== decoded) scaled.recycle()
    decoded.recycle()
    val small = out.toByteArray()
    if (small.size >= bytes.size && tw == w) return name to bytes
    return name.substringBeforeLast('.') + (if (alpha) ".png" else ".jpg") to small
}
