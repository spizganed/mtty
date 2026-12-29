package com.spizganed.mtty

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Loads what native code finds by name, where R8 can break it: the log says "ok", or what failed. */
class SelfTest : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val bad = listOf(
            "speech" to { fields("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig", "modelConfig", "hotwordsFile"); fields("com.k2fsa.sherpa.onnx.VadModelConfig", "sileroVadModelConfig"); System.loadLibrary("sherpa-onnx-jni") },
            "languages" to { com.spizganed.mtty.platform.TinyAsrNative.run { ensureLoaded(); check(pinBigCores() >= 0) } },
            "voice" to { Class.forName("com.spizganed.mtty.platform.PhononNative"); Unit },
            "terminal" to { Class.forName("com.spizganed.mtty.term.GhosttyNative"); System.loadLibrary("mtty-vt") },
            "desktop" to { check(XBuffer.loaded) },
        ).mapNotNull { (name, load) -> try { load(); null } catch (e: Throwable) { "$name: $e" } }
        Log.i("SelfTest", if (bad.isEmpty()) "ok" else bad.joinToString("; "))
    }

    private fun fields(type: String, vararg names: String) { val c = Class.forName(type); names.forEach { c.getDeclaredField(it) } }
}
