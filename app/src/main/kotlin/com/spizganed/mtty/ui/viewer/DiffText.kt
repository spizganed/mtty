package com.spizganed.mtty.ui.viewer
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

/**
 * Pure text helpers of the edit cards and the file viewer: word marks in a diff, the line diff of an edit, find in a
 * text, and the JSON pretty view. No Compose here, so the unit tests reach them.
 */
/** One line of a diff. [k]: ' ', '+' or '-'. [o] and [n]: the old and new line numbers, 0 when the line has none. */
data class DiffLine(val k: Char, val t: String, val o: Int, val n: Int)

object DiffText {
    /** Ours: a line pair with more tokens than this gets only one mark (common start and end). The token match costs n x m. */
    private const val TOKEN_MAX = 300

    private val TOKEN = Regex("""\w+|\s+|[^\w\s]""")

    /**
     * The changed parts of a removed line [a] and the added line [b] that replaces it: character ranges in each.
     * Tokens are words, runs of space and single signs. A pair with nothing in common gets no marks: the whole line is new.
     */
    fun wordMarks(a: String, b: String): Pair<List<IntRange>, List<IntRange>> {
        val ta = TOKEN.findAll(a).toList()
        val tb = TOKEN.findAll(b).toList()
        if (ta.size > TOKEN_MAX || tb.size > TOKEN_MAX) return edgeMarks(a, b)
        // Longest common subsequence of the tokens.
        val n = ta.size; val m = tb.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            dp[i][j] = if (ta[i].value == tb[j].value) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        val keptA = BooleanArray(n); val keptB = BooleanArray(m)
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                ta[i].value == tb[j].value -> { keptA[i] = true; keptB[j] = true; i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        // Only space in common: the lines are different, not edited.
        val common = (0 until n).filter { keptA[it] }.sumOf { ta[it].value.trim().length }
        if (common == 0) return emptyList<IntRange>() to emptyList()
        return ranges(ta, keptA) to ranges(tb, keptB)
    }

    private fun ranges(tokens: List<MatchResult>, kept: BooleanArray): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = -1; var end = -1
        tokens.forEachIndexed { i, t ->
            if (!kept[i]) { if (start < 0) start = t.range.first; end = t.range.last }
            else if (start >= 0) { out += start..end; start = -1 }
        }
        if (start >= 0) out += start..end
        return out
    }

    /** One mark in each line: what lies between the common start and the common end. */
    private fun edgeMarks(a: String, b: String): Pair<List<IntRange>, List<IntRange>> {
        var s = 0
        while (s < a.length && s < b.length && a[s] == b[s]) s++
        var e = 0
        while (e < a.length - s && e < b.length - s && a[a.length - 1 - e] == b[b.length - 1 - e]) e++
        fun r(t: String) = if (s <= t.length - 1 - e) listOf(s..(t.length - 1 - e)) else emptyList()
        return r(a) to r(b)
    }

    /**
     * The word marks of a hunk: for each block of removed lines that an added block follows, line i of one pairs with line i
     * of the other. Returns the marks by line index in [lines].
     */
    fun hunkMarks(lines: List<DiffLine>, deadline: Long = Long.MAX_VALUE): Map<Int, List<IntRange>> {
        val out = HashMap<Int, List<IntRange>>()
        var i = 0
        while (i < lines.size) {
            if (System.currentTimeMillis() >= deadline) return out
            if (lines[i].k != '-') { i++; continue }
            val delStart = i
            while (i < lines.size && lines[i].k == '-') i++
            val addStart = i
            while (i < lines.size && lines[i].k == '+') i++
            // A big block is almost never a line-for-line edit: whole-line colour reads better and costs nothing.
            if (addStart - delStart > PAIR_BLOCK_MAX || i - addStart > PAIR_BLOCK_MAX) continue
            val pairs = minOf(addStart - delStart, i - addStart)
            for (p in 0 until pairs) {
                val old = lines[delStart + p].t
                val new = lines[addStart + p].t
                // Unrelated lines get no marks: the marks would cover most of both lines.
                if (old == new || similarity(old, new) < SIMILAR_MIN) continue
                val (a, b) = wordMarks(old, new)
                if (covered(a, old.length) > COVER_MAX && covered(b, new.length) > COVER_MAX) continue
                if (a.isNotEmpty()) out[delStart + p] = a
                if (b.isNotEmpty()) out[addStart + p] = b
            }
        }
        return out
    }

    /** Ours: a diff of more changed lines than this shows the changed part as all old lines removed, then all new lines added. */
    private const val CHANGES_MAX = 1500

    /**
     * The line diff of an edit: [a] (the old text) against [b] (the new text), as diff lines with numbers from 1.
     * Common lines stay as context. Used for the Edit and Write cards of a chat and the files of a turn, which carry the two texts, not a patch.
     * The algorithm of Myers: its work grows with the changes, not with the file.
     */
    fun lineDiff(a: List<String>, b: List<String>): List<DiffLine> {
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        val n = a.size - head - tail; val m = b.size - head - tail
        val sameA = BooleanArray(n); val sameB = BooleanArray(m)
        if (n > 0 && m > 0) markSame(a.subList(head, head + n), b.subList(head, head + m), sameA, sameB)
        val out = ArrayList<DiffLine>(a.size + m)
        fun same(i: Int, j: Int) { out += DiffLine(' ', a[i], i + 1, j + 1) }
        for (i in 0 until head) same(i, i)
        var i = 0; var j = 0
        while (i < n || j < m) {
            // In one change the removed lines come first.
            while (i < n && !sameA[i]) { out += DiffLine('-', a[head + i], head + i + 1, 0); i++ }
            while (j < m && !sameB[j]) { out += DiffLine('+', b[head + j], 0, head + j + 1); j++ }
            while (i < n && j < m && sameA[i] && sameB[j]) { same(head + i, head + j); i++; j++ }
        }
        for (k in 0 until tail) same(head + n + k, head + m + k)
        return out
    }

    /** Marks the lines that [a] and [b] have in common, in order. More than [CHANGES_MAX] changes: none. */
    private fun markSame(a: List<String>, b: List<String>, sameA: BooleanArray, sameB: BooleanArray) {
        val n = a.size; val m = b.size
        val max = minOf(n + m, CHANGES_MAX)
        val v = IntArray(2 * max + 2) // the furthest line of a on each diagonal, at index max + k
        val steps = ArrayList<IntArray>() // v before each step, only the diagonals that it can read
        fun down(v: IntArray, mid: Int, k: Int, d: Int) = k == -d || k != d && v[mid + k - 1] < v[mid + k + 1]
        for (d in 0..max) {
            steps += v.copyOfRange(max - d, max + d + 2)
            for (k in -d..d step 2) {
                var x = if (down(v, max, k, d)) v[max + k + 1] else v[max + k - 1] + 1
                while (x < n && x - k < m && a[x] == b[x - k]) x++
                v[max + k] = x
                if (x < n || x - k < m) continue
                // The end: back along the steps.
                var y = m
                x = n
                for (e in d downTo 0) {
                    val old = steps[e]
                    val from = x - y
                    val prev = if (down(old, e, from, e)) from + 1 else from - 1
                    val px = if (e == 0) 0 else old[e + prev]
                    val py = if (e == 0) 0 else px - prev
                    while (x > px && y > py) { x--; y--; sameA[x] = true; sameB[y] = true }
                    x = px; y = py
                }
                return
            }
        }
    }

    // The three gates of the word marks. The values follow the intraline engine of slopus/happy (MIT); the code is ours.
    /** A changed block with more lines than this on a side gets no word marks. */
    private const val PAIR_BLOCK_MAX = 60
    /** Two lines with less in common than this (shared start and end over the longer length) are not one edit. */
    private const val SIMILAR_MIN = 0.34
    /** Marks that cover more than this part of both lines add nothing. */
    private const val COVER_MAX = 0.9

    /** The shared start and end of [a] and [b], over the longer length: 1 for equal lines, near 1 for one small edit. */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val max = maxOf(a.length, b.length)
        if (max == 0) return 1.0
        val min = minOf(a.length, b.length)
        var s = 0
        while (s < min && a[s] == b[s]) s++
        var e = 0
        while (e < min - s && a[a.length - 1 - e] == b[b.length - 1 - e]) e++
        return (s + e).toDouble() / max
    }

    private fun covered(r: List<IntRange>, length: Int) = if (length == 0) 1.0 else r.sumOf { it.last - it.first + 1 }.toDouble() / length

    /** Every place of [query] in [lines]: (line index, start column). [caseSensitive] false finds any case. */
    fun find(lines: List<String>, query: String, caseSensitive: Boolean): List<Pair<Int, Int>> {
        if (query.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Int, Int>>()
        lines.forEachIndexed { li, line ->
            var at = line.indexOf(query, 0, !caseSensitive)
            while (at >= 0) {
                out += li to at
                if (out.size >= FIND_MAX) return out
                at = line.indexOf(query, at + query.length, !caseSensitive)
            }
        }
        return out
    }

    /** Ours: the most hits that find counts. More show as "1000+". */
    const val FIND_MAX = 1000

    /**
     * The JSON text indented by 2 spaces, or null when it is not one object or array. Only the space between the parts changes:
     * each string and number stays as the file has it. A text with comments gives null, and one nested so deep that the indents would
     * fill the memory.
     */
    fun prettyJson(text: String): String? {
        val t = text.trim()
        if (!t.startsWith("{") && !t.startsWith("[")) return null
        val out = StringBuilder(t.length * 2)
        val open = ArrayDeque<Char>() // the closing sign of each open bracket
        val max = t.length * 16L + 64 * 1024
        fun newline() { out.append('\n'); repeat(open.size) { out.append("  ") } }
        fun literal(c: Char) = c.isLetterOrDigit() || c == '.' || c == '-' || c == '+'
        fun skipSpace(from: Int): Int { var j = from; while (j < t.length && t[j].isWhitespace()) j++; return j }
        var i = 0
        while (i < t.length) {
            val c = t[i]
            when {
                c == '"' -> {
                    var j = i + 1
                    while (j < t.length && t[j] != '"') j += if (t[j] == '\\') 2 else 1
                    if (j >= t.length) return null
                    out.append(t, i, j + 1)
                    i = j
                }
                c == '{' || c == '[' -> {
                    val end = if (c == '{') '}' else ']'
                    val j = skipSpace(i + 1)
                    out.append(c)
                    if (t.getOrNull(j) == end) { out.append(end); i = j } else { open.addLast(end); newline() }
                }
                c == '}' || c == ']' -> { if (open.removeLastOrNull() != c) return null; newline(); out.append(c) }
                c == ',' -> { out.append(c); newline() }
                c == ':' -> out.append(": ")
                c == '/' -> return null
                c.isWhitespace() -> {
                    val j = skipSpace(i)
                    if (literal(out.last()) && j < t.length && literal(t[j])) return null
                    i = j - 1
                }
                else -> out.append(c)
            }
            i++
            if (out.length > max) return null
            // Nothing may follow the first value.
            if (open.isEmpty() && i < t.length) return null
        }
        return if (open.isEmpty()) out.toString() else null
    }

    /** The lines of a text. A last line end gives no empty last line. */
    fun lines(text: String): List<String> = text.split('\n').let { if (it.size > 1 && it.last().isEmpty()) it.dropLast(1) else it }

    /**
     * The old and new text of an edit tool call, or null for another tool. Edit: old_string and new_string. Write: no old text.
     * MultiEdit: the old texts and the new texts of [edits] (a JSON array text), each side joined by a line end.
     * mttyd maps the edit calls of every agent to these three (`acp_bridge/pure.rs`, `chat/tools.rs`).
     */
    fun editTexts(name: String, input: Map<String, String>): Pair<String, String>? = when (name) {
        "Edit" -> input["new_string"]?.let { (input["old_string"] ?: "") to it }
        "Write" -> input["content"]?.let { "" to it }
        "MultiEdit" -> try {
            val arr = org.json.JSONArray(input["edits"] ?: "[]")
            val pairs = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { it.optString("old_string", "") to it.optString("new_string", "") }
            if (pairs.isEmpty()) null else pairs.joinToString("\n") { it.first } to pairs.joinToString("\n") { it.second }
        } catch (_: Exception) { null }
        else -> null
    }
}
