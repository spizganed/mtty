package com.spizganed.mtty.backup

import java.io.File

/**
 * The users and groups of a system under a restore. The files of the backup win, but a name that only the system has must stay: its packages
 * need it. Without it: dpkg found no group "crontab" for its list of modes, and installed nothing any more.
 */
internal class Accounts(private val etc: File) {
    private val old = FILES.associateWith(::read)
    private fun read(name: String) = File(etc, name).takeIf { it.isFile }?.readLines().orEmpty().filter { ':' in it }

    /** After the files of the backup are there. */
    fun merge() {
        val now = merged(old, FILES.associateWith(::read))
        for ((name, lines) in now) File(etc, name).takeIf { it.isFile }?.let { if (read(name) != lines) it.writeText(lines.joinToString("\n", postfix = "\n")) } // the file keeps its mode and owner
    }

    companion object {
        private val FILES = listOf("group", "passwd", "gshadow", "shadow")

        /** [new] with the names that only [old] has. An id that another name has now becomes a free one. */
        fun merged(old: Map<String, List<String>>, new: Map<String, List<String>>): Map<String, List<String>> {
            val groups = HashMap<String, String>() // the ids of old groups that changed
            return FILES.associateWith { file ->
                val have = new[file].orEmpty()
                val names = have.mapTo(HashSet()) { it.substringBefore(':') }
                val ids = have.mapNotNullTo(HashSet()) { it.split(':').getOrNull(2) }
                have + old[file].orEmpty().filter { it.substringBefore(':') !in names }.map { line ->
                    val f = line.split(':').toMutableList()
                    if (file == "group" || file == "passwd") {
                        val id = f.getOrNull(2) ?: return@map line
                        if (!ids.add(id)) (999 downTo 100).firstOrNull { "$it" !in ids }?.let { f[2] = "$it"; ids += f[2]; if (file == "group") groups[id] = f[2] }
                        if (file == "passwd") f.getOrNull(3)?.let { f[3] = groups[it] ?: it }
                    }
                    f.joinToString(":")
                }
            }
        }
    }
}
