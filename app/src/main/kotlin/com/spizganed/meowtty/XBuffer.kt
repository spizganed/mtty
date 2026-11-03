package com.spizganed.meowtty

import android.hardware.HardwareBuffer

/**
 * Sends a [HardwareBuffer] through a connected unix socket: the screen buffer for the native X server
 * (docs/DESKTOP.md, "A native X server", step 3). The JNI library comes from spizganed/meowtty-xvfb (xbuf-jni.c).
 */
object XBuffer {
    /** False when the APK has no libmeowtty-xbuf.so. */
    val loaded = runCatching { System.loadLibrary("meowtty-xbuf"); true }.getOrDefault(false)

    @JvmStatic external fun send(buffer: HardwareBuffer, fd: Int): Boolean
}
