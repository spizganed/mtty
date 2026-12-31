package com.spizganed.mtty.platform

import com.spizganed.mtty.daemon.ChatItem
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.daemon.Project
import java.util.Locale

/** Names that a coding agent hears all the time. `web/src/voice/hints.ts` has the same. */
private val FIXED_VOICE_HINTS = listOf(
    "Claude", "Claude Code", "OpenCode", "Codex", "Gemini", "Antigravity",
    "GitHub", "Kotlin", "Gradle", "APK", "CLI", "Tailscale", "mtty", "Doosha",
)
internal val DEFAULT_VOICE_HINTS: String = FIXED_VOICE_HINTS.joinToString(", ")

private const val MAX_VOICE_HINTS = 30
private val SEPARATORS = Regex("[,\\r\\n\\t]+")
private val SPACES = Regex(" {2,}")
private val HAS_LETTER = Regex("\\p{L}")
private val HEX_HASH = Regex("^[0-9a-fA-F]{7,}$")

private fun cleanHint(raw: String): String =
    raw.replace(SEPARATORS, " ").replace(SPACES, " ").trim()

private fun keepHint(name: String): Boolean =
    name.length >= 3 && HAS_LETTER.containsMatchIn(name) && !HEX_HASH.matches(name)

private fun fileStem(path: String): String {
    val trimmed = path.trimEnd('/', '\\')
    val base = trimmed.substringAfterLast('/').substringAfterLast('\\')
    val dot = base.lastIndexOf('.')
    return if (dot > 0) base.substring(0, dot) else base
}

/**
 * Hint words for the speech recognizer: the fixed names, then [project], [branch] (not main/master),
 * and the base names of [paths] without folder or extension. [paths] are newest first.
 */
internal fun voiceHints(project: String?, branch: String?, paths: List<String>): String {
    val out = ArrayList<String>(MAX_VOICE_HINTS)
    val seen = HashSet<String>(MAX_VOICE_HINTS * 2)
    fun add(raw: String?) {
        if (out.size >= MAX_VOICE_HINTS || raw == null) return
        val name = cleanHint(raw)
        if (!keepHint(name)) return
        if (seen.add(name.lowercase(Locale.ROOT))) out.add(name)
    }
    FIXED_VOICE_HINTS.forEach(::add)
    add(project)
    branch?.let {
        val b = cleanHint(it).lowercase(Locale.ROOT)
        if (b != "main" && b != "master") add(it)
    }
    for (p in paths) {
        if (out.size >= MAX_VOICE_HINTS) break
        add(fileStem(p))
    }
    return out.joinToString(", ")
}

private fun branchAt(projects: List<Project>, path: String?): String? {
    val at = path?.trimEnd('/')?.takeIf { it.isNotEmpty() && it != "/root" } ?: return null
    var best: String? = null
    var bestLen = -1
    fun check(root: String?, branch: String?) {
        val r = root?.trimEnd('/') ?: return
        if (branch != null && r.length > bestLen && (at == r || at.startsWith("$r/"))) {
            best = branch
            bestLen = r.length
        }
    }
    for (pr in projects) {
        check(pr.path, pr.branch)
        check(pr.dir, pr.branch)
        for (repo in pr.repos) check(repo.path, repo.branch ?: pr.branch)
    }
    return best
}

/** Collects hint words from [session] and its live chat in [mttyd]. */
internal fun voiceHints(mttyd: Mttyd, session: String): String {
    val s = mttyd.sessions.value.firstOrNull { it.name == session }
    val branch = branchAt(mttyd.projects.value, s?.path)
    val paths = ArrayList<String>()
    if (mttyd.wanted.value == session) {
        val items = mttyd.chat.value
        for (i in items.lastIndex downTo 0) {
            val t = items[i] as? ChatItem.Tool ?: continue
            val p = t.input["file_path"] ?: t.input["notebook_path"]
            if (!p.isNullOrBlank()) paths.add(p)
        }
    }
    return voiceHints(s?.project, branch, paths)
}
