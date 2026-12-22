package com.spizganed.mtty

import com.spizganed.mtty.platform.Logs
import android.hardware.HardwareBuffer

/**
 * Sends a [HardwareBuffer] through a connected unix socket: the screen buffer for the native X server
 * (docs/DESKTOP.md, "A native X server", step 3). The JNI library comes from spizganed/mtty-xvfb (xbuf-jni.c). It looks for this
 * class by its full name, so the class stays in this package.
 */
object XBuffer {
    /** False when the APK has no libmtty-xbuf.so. */
    val loaded = runCatching { System.loadLibrary("mtty-xbuf"); true }.getOrElse { Logs.e("Desktop", "libmtty-xbuf does not load", it); false }

    @JvmStatic external fun send(buffer: HardwareBuffer, fd: Int): Boolean
}
