package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.json.JSONObject

/**
 * The commands of `mtty-run`. The request has `op`: `list`, `exec` (distro, command) or `copy` (distro, what).
 * Each output line goes to [out] as {line}; the end is {done, code, error?}. [stop] gets the function that cancels it.
 */
object RunCommand {
    private fun distro(name: String) = Distro.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** Runs the request [m] on the calling thread. */
    fun run(userland: Userland, m: JSONObject, out: (JSONObject) -> Unit, stop: (() -> Unit) -> Unit) {
        fun line(text: String) = out(JSONObject().put("line", text))
        fun end(code: Int, error: String? = null) = out(JSONObject().put("done", true).put("code", code).apply { if (error != null) put("error", error) })
        val inUse = userland.installed.value
        when (m.optString("op")) {
            "list" -> {
                Distro.entries.filter { userland.isInstalled(it) }.forEach { line(it.name.lowercase() + if (it == inUse) " (in use)" else "") }
                end(0)
            }
            "copy" -> {
                val from = distro(m.optString("distro")) ?: return end(1, "Unknown system: ${m.optString("distro")}")
                if (inUse == null || from == inUse || !userland.isInstalled(from)) return end(1, "${from.name.lowercase()} is not another installed system.")
                val what = CopyWhat.entries.firstOrNull { it.name.equals(m.optString("what"), ignoreCase = true) } ?: return end(1, "Use: everything, projects or logins.")
                stop { userland.cancelCopy() }
                var files = 0
                val error = kotlinx.coroutines.runBlocking {
                    // tar -v prints one name per file: report every 500th.
                    userland.copyHome(from, inUse, what) { l ->
                        if (l.startsWith("Copying") || l == "Done") line(l)
                        else if (++files % 500 == 0) line("$files files, now $l")
                    }
                }
                line("$files files")
                end(if (error == null) 0 else 1, error)
            }
            "exec" -> {
                val d = distro(m.optString("distro")) ?: return end(1, "Unknown system: ${m.optString("distro")}")
                if (!userland.isInstalled(d)) return end(1, "${d.name.lowercase()} is not installed.")
                val command = m.optString("command")
                if (command.isBlank()) return end(1, "No command.")
                end(userland.runIn(d, command, started = { p -> stop { userland.killTree(p) } }) { line(it) })
            }
            else -> end(1, "Unknown op: ${m.optString("op")}")
        }
    }
}
