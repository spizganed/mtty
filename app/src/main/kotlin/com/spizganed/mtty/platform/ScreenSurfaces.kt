package com.spizganed.mtty.platform

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.view.Surface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Hands a surface of a view of mtty to the process of agentADB that makes the hidden screens (packages/agentADB/server/LockedDisplay.java).
 * It runs as the shell user, started through adb; only that user (and root) gets an answer, and only for the token of a view that shows now.
 */
class ScreenSurfaces : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.SHELL_UID && Binder.getCallingUid() != Process.ROOT_UID) throw SecurityException("not for this app")
        val surface = open[arg ?: return null]?.takeIf { method == "surface" && it.isValid } ?: return null
        return Bundle().apply { putParcelable("surface", surface) }
    }

    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        private val open = ConcurrentHashMap<String, Surface>()

        /** Offers [surface] and gives its token. */
        fun offer(surface: Surface): String = UUID.randomUUID().toString().also { open[it] = surface }
        fun drop(token: String) { open.remove(token)?.release() }
    }
}
