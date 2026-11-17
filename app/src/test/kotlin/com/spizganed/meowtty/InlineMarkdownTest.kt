package com.spizganed.meowtty

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Test

/** Inline code inside bold text loses its backticks (finding T-16 of the wipe test). */
class InlineMarkdownTest {
    private fun render(md: String) = buildAnnotatedString { appendInline(md, Color.Red, TextLinkStyles(SpanStyle())) }.text

    @Test fun codeInsideBold() {
        assertEquals("Files in /usr/bin", render("**Files in `/usr/bin`**"))
        assertEquals("man tar in 3 lines", render("**`man tar` in 3 lines**"))
        assertEquals("a b", render("*a* `b`"))
    }
}
