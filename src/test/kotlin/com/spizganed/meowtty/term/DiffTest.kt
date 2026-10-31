package com.spizganed.meowtty.term

import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Test
import kotlin.random.Random

/**
 * Feeds the same random byte streams to our core and to the old port, and compares the screen text and the
 * cursor. The port is only the reference: this test goes away with it.
 * It is a tool, not a gate: the port breaks the spec in some places (VPA in origin mode, IL and DL outside
 * the margins, RI above the region, DECRC restores DECAWM), so read each difference. Run it with
 * `sh gradlew :app:testDebugUnitTest --tests '*DiffTest*'` after you remove the @Ignore.
 */
class DiffTest {
    private class NoOutput : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) {}
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }

    private val cols = 12
    private val rows = 6

    private fun ours(input: String): String {
        val t = Terminal(cols, rows, 100)
        t.feed(input.toByteArray())
        return t.screenText() + "\ncursor ${t.cursorY},${t.cursorX}"
    }

    private fun port(input: String): String {
        val e = TerminalEmulator(NoOutput(), cols, rows, 1, 1, 100, null)
        val b = input.toByteArray()
        e.append(b, b.size)
        val text = (0 until rows).joinToString("\n") { e.screen.getSelectedText(0, it, cols, it, false).trimEnd() }
        return text + "\ncursor ${e.cursorRow},${e.cursorCol}"
    }

    private val pieces = listOf(
        "a", "b", "xyz", "hello ", "日", "本", "é", "e\u0301", "🐱",
        "\r", "\n", "\r\n", "\b", "\t",
        // Not here, because the port does not follow the spec: CUU and CUD at the margins, DECOM reset,
        // the column after IL and DL. Our unit tests cover them.
        "\u001b[H", "\u001b[2;3H", "\u001b[5;10H", "\u001b[3C", "\u001b[D", "\u001b[4G", "\u001b[3d",
        "\u001b[J", "\u001b[1J", "\u001b[2J", "\u001b[K", "\u001b[1K", "\u001b[2K",
        "\r\u001b[L", "\r\u001b[2M", "\u001b[@", "\u001b[3P", "\u001b[2X",
        "\u001b[S", "\u001b[T", "\u001bM", "\u001bD", "\u001bE", "\u001b7", "\u001b8",
        "\u001b[2;5r", "\u001b[r", "\u001b[1;31m", "\u001b[0m", "\u001b[4h", "\u001b[4l",
        "\u001b[?7l", "\u001b[?7h", "\u001b[?6h", "a\u001b[3b", "\u001b[I", "\u001b[Z",
        "\u001b(0lqk\u001b(B", "\u001b[?1049h", "\u001b[?1049l",
    )

    @Ignore("A tool: run it by hand")
    @Test fun randomStreams() {
        val failures = ArrayList<String>()
        for (seed in 0 until 3000) {
            val rnd = Random(seed)
            val parts = List(rnd.nextInt(5, 40)) { pieces[rnd.nextInt(pieces.size)] }
            val input = parts.joinToString("")
            if (ours(input) != port(input)) failures += shrink(parts)
            if (failures.size >= 8) break
        }
        if (failures.isNotEmpty()) fail(failures.distinct().joinToString("\n\n"))
    }

    /** Removes pieces while the screens still differ, so the report shows a short input. */
    private fun shrink(parts0: List<String>): String {
        var parts = parts0
        var changed = true
        while (changed) {
            changed = false
            for (i in parts.indices) {
                val shorter = parts.toMutableList().also { it.removeAt(i) }
                val s = shorter.joinToString("")
                if (ours(s) != port(s)) { parts = shorter; changed = true; break }
            }
        }
        val s = parts.joinToString("")
        return "input: " + s.replace("\u001b", "ESC").replace("\r", "\\r").replace("\n", "\\n").replace("\b", "\\b").replace("\t", "\\t") +
            "\nours:\n${ours(s)}\nport:\n${port(s)}"
    }
}
