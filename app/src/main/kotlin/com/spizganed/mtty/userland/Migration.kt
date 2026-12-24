package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import java.io.File

/**
 * The move from the earlier name of the app. A backup of the earlier app restores into this one with the folders of the
 * earlier name inside each Linux system. At each mttyd start this renames them once. Delete this file, and the old package
 * name in [Backup], when no install of the earlier app is left to move (the user moved on 2026-11-21).
 */
internal object Migration {
    private const val OLD = "meowtty"

    /** Renames the old folders of [root] (a Linux system) and removes the old daemon and its command links. */
    fun moveOldNames(root: File) {
        val home = File(root, "root")
        for (dir in listOf(".config", ".local/share", ".cache")) {
            val old = File(home, "$dir/$OLD")
            val new = File(home, "$dir/mtty")
            if (!old.isDirectory) continue
            if (!new.exists()) old.renameTo(new) else merge(old, new)
        }
        File(home, ".config/mtty/${OLD}d").deleteRecursively() // an old code overlay: it would never load
        File(root, "opt/$OLD").deleteRecursively()
        File(root, "usr/local/bin").listFiles()?.filter { it.name.startsWith("$OLD-") }?.forEach { it.delete() }
        File(root, "usr/local/bin/mtty-sync").delete() // the sync tool of 3.2 and older
    }

    /**
     * Moves what [old] has into [new] when both exist: a system that already had a few files of the new name (a tool
     * of the new app ran in it). An item that [new] lacks moves; folders merge; when both have a file, the one in
     * [new] stays (the app writes those again). Then [old] goes.
     */
    internal fun merge(old: File, new: File) {
        old.listFiles()?.forEach { c ->
            val t = File(new, c.name)
            when {
                !t.exists() -> if (!c.renameTo(t)) c.copyRecursively(t, overwrite = false)
                c.isDirectory && t.isDirectory -> merge(c, t)
            }
        }
        old.deleteRecursively()
    }
}
