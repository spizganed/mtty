package com.spizganed.mtty

import android.hardware.HardwareBuffer

/**
 * Sends a [HardwareBuffer] through a connected unix socket: the screen buffer for the native X server
 * (docs/DESKTOP.md, "A native X server", step 3). The JNI library comes from spizganed/mtty-xvfb (xbuf-jni.c).
 */
object XBuffer {
    /** False when the APK has no libmtty-xbuf.so. */
    val loaded = runCatching { System.loadLibrary("mtty-xbuf"); true }.getOrDefault(false)

    @JvmStatic external fun send(buffer: HardwareBuffer, fd: Int): Boolean
}
