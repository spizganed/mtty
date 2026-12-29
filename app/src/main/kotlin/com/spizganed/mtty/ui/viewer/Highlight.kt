package com.spizganed.mtty.ui.viewer
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.SyntaxLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The colours of code: the file viewer, the diffs and the code blocks of a chat. The accent marks keywords. */
class SyntaxColors(val keyword: Color, val string: Color, val number: Color, val comment: Color)

@Composable
fun syntaxColors(): SyntaxColors {
    val keyword = MaterialTheme.colorScheme.primary
    val string = LocalAppColors.current.codeString
    val number = LocalAppColors.current.codeNumber
    val comment = MaterialTheme.colorScheme.onSurfaceVariant
    // One object while the four colours stay: a row of code keys its text on it, and a new copy on each recomposition would rebuild every row.
    return remember(keyword, string, number, comment) { SyntaxColors(keyword, string, number, comment) }
}

/** The kind of a span of code. Each kind has one colour of [SyntaxColors]. */
enum class SyntaxKind { Keyword, String, Number, Comment }

/** One coloured part of a text: [start] inclusive, [end] exclusive. */
data class SyntaxSpan(val start: Int, val end: Int, val kind: SyntaxKind)

/** The languages of Highlights (SnipMeDev/Highlights, Apache-2.0) by file extension or code fence name. */
private val HIGHLIGHTS = mapOf(
    "kt" to SyntaxLanguage.KOTLIN, "kts" to SyntaxLanguage.KOTLIN, "kotlin" to SyntaxLanguage.KOTLIN, "gradle" to SyntaxLanguage.KOTLIN,
    "java" to SyntaxLanguage.JAVA, "js" to SyntaxLanguage.JAVASCRIPT, "mjs" to SyntaxLanguage.JAVASCRIPT, "cjs" to SyntaxLanguage.JAVASCRIPT,
    "jsx" to SyntaxLanguage.JAVASCRIPT, "javascript" to SyntaxLanguage.JAVASCRIPT, "ts" to SyntaxLanguage.TYPESCRIPT, "tsx" to SyntaxLanguage.TYPESCRIPT,
    "typescript" to SyntaxLanguage.TYPESCRIPT, "c" to SyntaxLanguage.C, "h" to SyntaxLanguage.C, "cpp" to SyntaxLanguage.CPP, "cc" to SyntaxLanguage.CPP,
    "hpp" to SyntaxLanguage.CPP, "cs" to SyntaxLanguage.CSHARP, "csharp" to SyntaxLanguage.CSHARP, "go" to SyntaxLanguage.GO, "rs" to SyntaxLanguage.RUST,
    "rust" to SyntaxLanguage.RUST, "swift" to SyntaxLanguage.SWIFT, "py" to SyntaxLanguage.PYTHON, "python" to SyntaxLanguage.PYTHON,
    "rb" to SyntaxLanguage.RUBY, "ruby" to SyntaxLanguage.RUBY, "sh" to SyntaxLanguage.SHELL, "bash" to SyntaxLanguage.SHELL, "zsh" to SyntaxLanguage.SHELL,
    "shell" to SyntaxLanguage.SHELL, "console" to SyntaxLanguage.SHELL, "dart" to SyntaxLanguage.DART, "php" to SyntaxLanguage.PHP,
    "pl" to SyntaxLanguage.PERL, "perl" to SyntaxLanguage.PERL, "coffee" to SyntaxLanguage.COFFEESCRIPT,
)

/** The formats that Highlights has no language for: our own small scan colours them. */
private val HASH = setOf("yml", "yaml", "toml", "conf", "env", "mk", "ini", "fish", "dockerfile")
private val JSON = setOf("json", "jsonc")

private val KEYWORDS = "null true false yes no on off".split(' ').toSet()

// Cached once instead of compiling a Regex on every syntaxSpans call.
// Possessive: a plain "*" keeps one stack frame for each character, and a long string overflows the stack.
private val JSON_RE = Regex(
    listOf(
        """(?<s>"(?:[^"\\\n]++|\\.)*+"|'(?:[^'\\\n]++|\\.)*+')""",
        """(?<n>-?\b\d[\d_.]*(?:[eE][+-]?\d+)?\b)""",
        """(?<k>\b[A-Za-z_]+\b)""",
    ).joinToString("|"),
)
private val HASH_RE = Regex("(?<c>#[^\\n]*)|${JSON_RE.pattern}")

/** Ours: a text longer than this gets no colours. One scan of a huge file costs more than it gives. */
private const val COLOR_MAX = 512 * 1024

/** Ours: the limit for Highlights. Its time grows with the square of the length (400 KB: 10 s), and Back does not stop it. */
private const val HIGHLIGHTS_MAX = 100 * 1024

/**
 * The coloured parts of [text] by its extension or fence name [ext]. Highlights scans the languages it knows; JSON, YAML,
 * TOML and the like get our scan of comments, strings, numbers and a few words. A type that neither knows stays plain.
 */
fun syntaxSpans(text: String, ext: String): List<SyntaxSpan> {
    if (text.isEmpty() || text.length > COLOR_MAX) return emptyList()
    val lower = ext.lowercase()
    val lang = HIGHLIGHTS[lower]
    if (lang != null) {
        if (text.length > HIGHLIGHTS_MAX) return emptyList()
        val s = runCatching { Highlights.Builder(code = text, language = lang).build().getCodeStructure() }.getOrNull() ?: return emptyList()
        val out = ArrayList<SyntaxSpan>()
        fun add(set: Set<dev.snipme.highlights.model.PhraseLocation>, kind: SyntaxKind) =
            set.forEach { if (it.start < it.end && it.end <= text.length) out += SyntaxSpan(it.start, it.end, kind) }
        // The order matters: a later span wins, so a keyword inside a string or a comment takes the colour of the string.
        add(s.keywords, SyntaxKind.Keyword)
        add(s.annotations, SyntaxKind.Keyword)
        add(s.literals, SyntaxKind.Number)
        add(s.strings, SyntaxKind.String)
        add(s.comments, SyntaxKind.Comment)
        add(s.multilineComments, SyntaxKind.Comment)
        return out
    }
    val hash = lower in HASH
    if (!hash && lower !in JSON) return emptyList()
    val re = if (hash) HASH_RE else JSON_RE
    return runCatching { re.findAll(text).mapNotNull { m ->
        val g = m.groups
        val kind = when {
            hash && g["c"] != null -> SyntaxKind.Comment
            g["s"] != null -> SyntaxKind.String
            g["n"] != null -> SyntaxKind.Number
            g["k"] != null && m.value.lowercase() in KEYWORDS -> SyntaxKind.Keyword
            else -> null
        }
        kind?.let { SyntaxSpan(m.range.first, m.range.last + 1, it) }
    }.toList() }.getOrDefault(emptyList())
}

/** True when [ext] gets colours. */
fun hasSyntax(ext: String) = ext.lowercase().let { it in HIGHLIGHTS || it in HASH || it in JSON }

/** [text] with the colours of [spans]. */
fun styled(text: String, spans: List<SyntaxSpan>, c: SyntaxColors): AnnotatedString = buildAnnotatedString {
    append(text)
    for (sp in spans) {
        val style = when (sp.kind) {
            SyntaxKind.Keyword -> SpanStyle(color = c.keyword)
            SyntaxKind.String -> SpanStyle(color = c.string)
            SyntaxKind.Number -> SpanStyle(color = c.number)
            SyntaxKind.Comment -> SpanStyle(color = c.comment, fontStyle = FontStyle.Italic)
        }
        addStyle(style, sp.start.coerceIn(0, text.length), sp.end.coerceIn(0, text.length))
    }
}

/** Colours one text (a line of a diff, a code block). */
fun highlight(text: String, ext: String, c: SyntaxColors): AnnotatedString = styled(text, syntaxSpans(text, ext), c)

/**
 * The colours of a whole file, cut into its lines: one scan, so a comment or a string over several lines keeps its colour.
 * Returns the spans of each line, with offsets inside the line.
 */
fun lineSpans(lines: List<String>, ext: String): List<List<SyntaxSpan>> {
    val text = lines.joinToString("\n")
    val spans = syntaxSpans(text, ext)
    if (spans.isEmpty()) return List(lines.size) { emptyList() }
    val starts = IntArray(lines.size)
    var at = 0
    lines.forEachIndexed { i, l -> starts[i] = at; at += l.length + 1 }
    val out = List(lines.size) { ArrayList<SyntaxSpan>() }
    for (sp in spans) {
        // The first line of the span: a binary search on the line starts.
        var i = starts.binarySearch(sp.start).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
        while (i < lines.size && starts[i] < sp.end) {
            val from = maxOf(sp.start, starts[i]) - starts[i]
            val to = minOf(sp.end, starts[i] + lines[i].length) - starts[i]
            if (to > from) out[i] += SyntaxSpan(from, to, sp.kind)
            i++
        }
    }
    return out
}

/** [lineSpans] on a background thread: a large file never holds the first frame. The caller shows plain text until it returns. */
suspend fun lineSpansOffMain(lines: List<String>, ext: String): List<List<SyntaxSpan>> = withContext(Dispatchers.Default) { lineSpans(lines, ext) }
