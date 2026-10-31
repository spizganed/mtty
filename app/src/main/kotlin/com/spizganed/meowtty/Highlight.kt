package com.spizganed.meowtty

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle

/** The colours of the code in the file viewer. The accent marks keywords; the other tones stay quiet on the black screen. */
class SyntaxColors(val keyword: Color, val string: Color, val number: Color, val comment: Color)

@Composable
fun syntaxColors() = SyntaxColors(
    keyword = MaterialTheme.colorScheme.primary,
    string = LocalAppColors.current.codeString,
    number = LocalAppColors.current.codeNumber,
    comment = MaterialTheme.colorScheme.onSurfaceVariant,
)

private val C_LIKE = setOf("kt", "kts", "java", "js", "mjs", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "cs", "go", "rs", "swift", "gradle")
private val HASH = setOf("py", "sh", "bash", "zsh", "rb", "yml", "yaml", "toml", "conf", "env", "mk")
private val JSON = setOf("json")

private val KEYWORDS = (
    "fun val var class object interface data sealed enum override private public protected internal if else when for while do return break continue " +
        "import package null true false in is as try catch finally throw new this super static final const let function async await export default " +
        "def elif lambda with pass from None True False and or not fn mut pub impl struct trait use match loop func go defer select " +
        "then fi esac done case echo local"
    ).split(' ').toSet()

/**
 * Colours the source of a file by its extension: comments, strings, numbers and keywords. One scan with one regular expression,
 * no parser. A file type it does not know stays plain.
 */
fun highlight(text: String, ext: String, c: SyntaxColors): AnnotatedString {
    val cLike = ext in C_LIKE
    val hash = ext in HASH
    val json = ext in JSON
    if (!cLike && !hash && !json) return AnnotatedString(text)
    val comment = when {
        cLike -> """//[^\n]*|/\*[\s\S]*?\*/"""
        hash -> """#[^\n]*"""
        else -> null
    }
    val parts = listOfNotNull(
        comment?.let { "(?<c>$it)" },
        """(?<s>"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|`[^`]*`)""",
        """(?<n>\b\d[\d_.]*(?:[eE][+-]?\d+)?\b)""",
        """(?<k>\b[A-Za-z_][A-Za-z0-9_]*\b)""",
    )
    val re = Regex(parts.joinToString("|"))
    return buildAnnotatedString {
        append(text)
        for (m in re.findAll(text)) {
            val g = m.groups
            val range = m.range
            when {
                comment != null && g["c"] != null -> addStyle(SpanStyle(color = c.comment, fontStyle = FontStyle.Italic), range.first, range.last + 1)
                g["s"] != null -> addStyle(SpanStyle(color = c.string), range.first, range.last + 1)
                g["n"] != null -> addStyle(SpanStyle(color = c.number), range.first, range.last + 1)
                g["k"] != null && m.value in KEYWORDS -> addStyle(SpanStyle(color = c.keyword), range.first, range.last + 1)
            }
        }
    }
}
