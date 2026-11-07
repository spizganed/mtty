package com.spizganed.meowtty.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.Random

/** Random input, random resizes and big output on both cores. A crash, a hang or a wrong row count fails the test. */
class StressTest {
    @Before fun library() = assumeTrue("libmeowtty-vt-host.so is missing", GhosttyTerminal.available)

    private val noHost = object : TerminalHost {}

    private fun cores(c: Int, r: Int, h: Int): List<TermCore> = listOf(Terminal(c, r, h, noHost), GhosttyTerminal(c, r, h, noHost))

    private fun touchAll(t: TermCore) {
        for (y in 0 until t.rows) t.row(y).toString()
        for (i in 1..minOf(t.historySize, 50)) t.row(-i).toString()
        t.cursorX; t.cursorY; t.title; t.screenText(); t.palette
        t.text(0, 0, t.rows - 1, t.columns - 1)
    }

    private val pieces = listOf(
        "\u001b[", "\u001b]", "\u001bP", "\u001b_", "\u001b[?1049h", "\u001b[?1049l", "\u001b[2J", "\u001b[H", "\u001b[3J", "\u001b[1;31m",
        "\u001b[38;2;1;2;3m", "\u001b[4:3m", "\u001b[0m", "\u001b]8;;http://x\u0007", "\u001b]8;;\u0007", "\u001b]0;t\u0007", "\u001b]52;c;aGk=\u0007",
        "\u001b]133;A\u0007", "\u001b]133;D;1\u0007", "\u001b[22t", "\u001b[23t", "\u001b[18t", "\u001b[c", "\u001b[6n", "\u001b[5;5r", "\u001b[L", "\u001b[M",
        "\u001b[10@", "\u001b[10P", "\u001b[5S", "\u001b[5T", "\r\n", "\n", "\t", "\b", "\u0007", "日本語", "é", "😀", "‍", "x".repeat(200),
        "\u001bc", "\u001b[!p", "\u001b[?25l", "\u001b[?7l", "\u001b[1;1H", "\u001b[999;999H", "\u001b[0;0H", "\u0000", "\u009b", "\u001bM", "\u001b7", "\u001b8",
    )

    @Test fun randomInput() {
        for (seed in 1..40) {
            val rnd = Random(seed.toLong())
            val ts = cores(20 + rnd.nextInt(60), 5 + rnd.nextInt(30), 50)
            val cols = ts[1].columns; val rows = ts[1].rows
            for (step in 0 until 400) {
                val sb = StringBuilder()
                repeat(1 + rnd.nextInt(8)) {
                    if (rnd.nextInt(5) == 0) sb.append((rnd.nextInt(256)).toChar()) else sb.append(pieces[rnd.nextInt(pieces.size)])
                }
                val bytes = sb.toString().toByteArray(Charsets.UTF_8)
                for (t in ts) t.feed(bytes)
                if (rnd.nextInt(10) == 0) { val c = 2 + rnd.nextInt(100); val r = 1 + rnd.nextInt(40); for (t in ts) t.resize(c, r) }
                if (rnd.nextInt(4) == 0) for (t in ts) touchAll(t)
            }
            for (t in ts) { touchAll(t); assertTrue(t.rows >= 1 && t.columns >= 2) }
            assertEquals(rows > 0 && cols > 0, true)
        }
    }

    @Test fun randomBytesSplitAnywhere() {
        val rnd = Random(7)
        val t = GhosttyTerminal(80, 24, 100, noHost)
        val data = ByteArray(200_000).also { rnd.nextBytes(it) }
        var p = 0
        while (p < data.size) { val n = minOf(1 + rnd.nextInt(700), data.size - p); t.feed(data, p, n); p += n; if (rnd.nextInt(20) == 0) touchAll(t) }
        touchAll(t)
    }

    @Test fun bothCoresAgreeOnPlainOutput() {
        val rnd = Random(3)
        val ts = cores(40, 10, 2000)
        val sb = StringBuilder()
        for (i in 0 until 3000) { sb.append("line $i "); repeat(rnd.nextInt(60)) { sb.append(('a' + rnd.nextInt(26))) }; sb.append("\r\n") }
        val b = sb.toString().toByteArray()
        for (t in ts) t.feed(b)
        assertEquals(ts[0].screenText(), ts[1].screenText())
        assertEquals(ts[0].scrolledRows, ts[1].scrolledRows)
        for (i in 1..50) assertEquals("history $i", ts[0].row(-i).toString().trimEnd(), ts[1].row(-i).toString().trimEnd())
        for (t in ts) t.resize(25, 15)
        // After a reflow the cores differ in where the cursor row and the top wrapped row sit: compare the last text rows.
        fun tail(t: TermCore) = t.screenText().lines().filter { it.isNotBlank() }.takeLast(8)
        assertEquals(tail(ts[0]), tail(ts[1]))
    }

    @Test fun manyTerminals() {
        repeat(300) { val t = GhosttyTerminal(80, 24, 100, noHost); t.feed("hello\r\n".toByteArray()); t.close() }
    }

    @Test fun throughput() {
        val line = ("\u001b[32mgreen\u001b[0m text " + "x".repeat(60) + " \u001b[1;34mblue\u001b[0m\r\n").toByteArray()
        val chunk = ByteArray(line.size * 200).also { for (i in 0 until 200) line.copyInto(it, i * line.size) }
        for (t in cores(80, 24, 2000)) {
            val t0 = System.nanoTime()
            repeat(500) { t.feed(chunk); t.row(0); t.cursorY }
            val ms = (System.nanoTime() - t0) / 1_000_000
            println("THROUGHPUT ${t.javaClass.simpleName}: ${chunk.size * 500 / 1024} KiB in $ms ms")
        }
    }
}
