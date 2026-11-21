package com.spizganed.mtty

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
            if (old.isDirectory && !new.exists()) old.renameTo(new)
        }
        File(home, ".config/mtty/${OLD}d").deleteRecursively() // an old code overlay: it would never load
        File(root, "opt/$OLD").deleteRecursively()
        File(root, "usr/local/bin").listFiles()?.filter { it.name.startsWith("$OLD-") }?.forEach { it.delete() }
    }
}
