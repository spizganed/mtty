package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Test

/** Inline code inside bold text loses its backticks (finding T-16 of the wipe test). */
class InlineMarkdownTest {
    private fun styled(md: String) = buildAnnotatedString { appendInline(md, Color.Red, TextLinkStyles(SpanStyle())) }
    private fun render(md: String) = styled(md).text
    private fun urls(md: String) = styled(md).let { s -> s.getLinkAnnotations(0, s.length).map { (it.item as LinkAnnotation.Url).url } }

    @Test fun codeInsideBold() {
        assertEquals("Files in /usr/bin", render("**Files in `/usr/bin`**"))
        assertEquals("man tar in 3 lines", render("**`man tar` in 3 lines**"))
        assertEquals("a b", render("*a* `b`"))
    }

    @Test fun fileLinksRenderLabelAndOpenInFiles() {
        assertEquals("Updated Subagent.kt and GlassChat.kt", render("Updated [Subagent.kt](file:///root/projects/mtty/mtty/app/Subagent.kt) and [`GlassChat.kt`](file:///root/projects/mtty/mtty/app/GlassChat.kt#L10-L20)"))
        assertEquals(
            listOf("mtty-file:/root/projects/mtty/mtty/app/Subagent.kt", "mtty-file:/root/projects/mtty/mtty/app/GlassChat.kt:10"),
            urls("Updated [Subagent.kt](file:///root/projects/mtty/mtty/app/Subagent.kt) and [`GlassChat.kt`](file:///root/projects/mtty/mtty/app/GlassChat.kt#L10-L20)"),
        )
        assertEquals("See README.md", render("See [README.md](docs/README.md#L5)"))
        assertEquals(listOf("mtty-file:docs/README.md:5"), urls("See [README.md](docs/README.md#L5)"))
        assertEquals("Site", render("[Site](https://example.com)"))
        assertEquals(listOf("https://example.com"), urls("[Site](https://example.com)"))
    }
}
