package com.spizganed.mtty.ui.desktop
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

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
