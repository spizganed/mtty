package com.spizganed.mtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One file of `git status`. [kind]: modified, added, deleted, renamed, untracked or conflict. [old]: the name before a rename. */
data class GitFile(val path: String, val kind: String, val staged: Boolean, val unstaged: Boolean, val old: String?)

/** The status of the repo that holds [path]. [repo] false: the folder is not in a git repo, and the other fields are empty. */
data class GitStatus(val path: String, val repo: Boolean, val root: String?, val branch: String?, val ahead: Int, val behind: Int, val files: List<GitFile>)

/** One line of a diff. [k]: ' ', '+' or '-'. [o] and [n]: the old and new line numbers, 0 when the line has none. */
data class DiffLine(val k: Char, val t: String, val o: Int, val n: Int)

/** One hunk: its `@@` line (the key for a hunk action), the function name git puts after it, and the lines. */
data class DiffHunk(val header: String, val section: String, val lines: List<DiffLine>)

/** The diff of one file, as mttyd sends it (docs/PROTOCOL.md, `git-diff`). */
data class FileDiff(
    val root: String, val file: String, val staged: Boolean, val full: Boolean, val truncated: Boolean, val binary: Boolean,
    val added: Int, val removed: Int, val hunks: List<DiffHunk>,
)

/** The last git error: the operation, the folder and the file of the request, and the text of git. */
data class GitError(val op: String, val path: String?, val file: String?, val error: String)

/**
 * The git work of the Changes screen. The screen asks; mttyd answers `git-status`, `git-diff`, `git-applied` and `git-error`.
 * [status] keeps the last status of each folder that asked, so the chat bar and the Changes screen share it.
 */
class GitClient(private val mttyd: Mttyd) {
    val status = MutableStateFlow<Map<String, GitStatus>>(emptyMap())
    val diff = MutableStateFlow<FileDiff?>(null)
    val error = MutableStateFlow<GitError?>(null)
    /** Counts the answers to git-apply: the screen loads the status and the diff again when it changes. */
    val applied = MutableStateFlow(0)

    fun refresh(path: String) = mttyd.send("git-status", "path" to path)

    fun loadDiff(root: String, file: String, staged: Boolean, full: Boolean) {
        mttyd.send("git-diff", "path" to root, "file" to file, "staged" to staged, "full" to full)
    }

    /** [action]: stage, unstage or revert. [hunk] null: the whole file. */
    fun apply(root: String, file: String, action: String, hunk: Int? = null, header: String? = null) {
        mttyd.send("git-apply", "path" to root, "file" to file, "action" to action, "hunk" to hunk, "header" to header)
    }

    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "git-status" -> {
                val s = parseStatus(m)
                status.value = status.value + (s.path to s)
                if (error.value?.op == "status") error.value = null
            }
            "git-diff" -> { diff.value = parseDiff(m); if (error.value?.op == "diff") error.value = null }
            "git-applied" -> { error.value = null; applied.value++ }
            "git-error" -> error.value = GitError(m.optString("op"), m.text("path"), m.text("file"), m.optString("error"))
            else -> return false
        }
        return true
    }

    companion object {
        fun parseStatus(m: JSONObject): GitStatus {
            val files = m.optJSONArray("files") ?: JSONArray()
            return GitStatus(
                m.getString("path"), m.optBoolean("repo"), m.text("root"), m.text("branch"), m.optInt("ahead"), m.optInt("behind"),
                (0 until files.length()).map {
                    val o = files.getJSONObject(it)
                    GitFile(o.getString("path"), o.optString("kind", "modified"), o.optBoolean("staged"), o.optBoolean("unstaged"), o.text("old"))
                },
            )
        }

        fun parseDiff(m: JSONObject): FileDiff {
            val hunks = m.optJSONArray("hunks") ?: JSONArray()
            return FileDiff(
                m.getString("root"), m.getString("file"), m.optBoolean("staged"), m.optBoolean("full"), m.optBoolean("truncated"), m.optBoolean("binary"),
                m.optInt("added"), m.optInt("removed"),
                (0 until hunks.length()).map { i ->
                    val h = hunks.getJSONObject(i)
                    val lines = h.getJSONArray("lines")
                    DiffHunk(h.getString("header"), h.optString("section"), (0 until lines.length()).map { j ->
                        val l = lines.getJSONObject(j)
                        DiffLine(l.optString("k", " ").firstOrNull() ?: ' ', l.optString("t"), l.optInt("o"), l.optInt("n"))
                    })
                },
            )
        }
    }
}
