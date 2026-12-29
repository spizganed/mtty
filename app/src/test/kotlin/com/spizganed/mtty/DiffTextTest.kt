package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffTextTest {
    @Test fun editTextsGivesAPairForEditWriteAndMultiEdit() {
        assertEquals("a" to "b", DiffText.editTexts("Edit", mapOf("old_string" to "a", "new_string" to "b")))
        assertEquals("" to "x", DiffText.editTexts("Edit", mapOf("new_string" to "x")))
        assertEquals("" to "new file", DiffText.editTexts("Write", mapOf("content" to "new file")))
        val edits = """[{"old_string":"a","new_string":"b"},{"old_string":"c","new_string":"d\ne"}]"""
        assertEquals("a\nc" to "b\nd\ne", DiffText.editTexts("MultiEdit", mapOf("edits" to edits)))
        assertNull(DiffText.editTexts("MultiEdit", mapOf("edits" to "[]")))
        assertNull(DiffText.editTexts("MultiEdit", mapOf("edits" to "nope")))
        assertNull(DiffText.editTexts("Bash", mapOf("command" to "ls")))
    }

    @Test fun wordMarksFindTheChangedWord() {
        val a = "val x = foo(1)"
        val b = "val x = bar(1)"
        val (ma, mb) = DiffText.wordMarks(a, b)
        assertEquals(listOf(8..10), ma)
        assertEquals(listOf(8..10), mb)
        assertEquals("foo", a.substring(ma[0]))
    }

    @Test fun wordMarksOfUnrelatedLinesAreEmpty() {
        val (ma, mb) = DiffText.wordMarks("alpha beta", "gamma delta")
        assertTrue(ma.isEmpty() && mb.isEmpty())
    }

    @Test fun wordMarksOfAnAddedWord() {
        val (ma, mb) = DiffText.wordMarks("call(a)", "call(a, b)")
        assertTrue(ma.isEmpty())
        assertEquals(", b", "call(a, b)".substring(mb.single()))
    }

    @Test fun hunkMarksPairRemovedAndAddedBlocks() {
        val lines = listOf(
            DiffLine(' ', "keep", 1, 1),
            DiffLine('-', "one two", 2, 0),
            DiffLine('-', "three four", 3, 0),
            DiffLine('+', "one TWO", 0, 2),
            DiffLine(' ', "keep", 4, 3),
        )
        val marks = DiffText.hunkMarks(lines)
        assertEquals(setOf(1, 3), marks.keys)
        assertEquals("TWO", "one TWO".substring(marks[3]!!.single()))
    }

    @Test fun findCountsEveryHitAndHonorsCase() {
        val lines = listOf("Foo foo", "bar", "FOO")
        assertEquals(listOf(0 to 0, 0 to 4, 2 to 0), DiffText.find(lines, "foo", caseSensitive = false))
        assertEquals(listOf(0 to 4), DiffText.find(lines, "foo", caseSensitive = true))
        assertTrue(DiffText.find(lines, "", false).isEmpty())
    }

    private fun words(l: List<DiffLine>) = l.filter { it.k != ' ' }.map { "${it.k}${it.t}" }

    /** A file over 400 lines showed as removed as a whole. */
    @Test fun aSmallChangeInABigFileStaysSmall() {
        val old = List(6000) { "line $it" }
        val new = old.toMutableList().apply { this[4000] = "changed"; add(10, "added"); removeAt(5500) }
        val d = DiffText.lineDiff(old, new)
        assertEquals(listOf("+added", "-line 4000", "+changed", "-line 5499"), words(d))
        assertEquals(4001 to 0, d.first { it.k == '-' }.let { it.o to it.n })
    }

    /** Both texts come back from the diff, for any two texts, with the fewest changes. */
    @Test fun lineDiffKeepsBothTexts() {
        val r = java.util.Random(7)
        repeat(3000) {
            val a = List(r.nextInt(12)) { "" + r.nextInt(4) }; val b = List(r.nextInt(12)) { "" + r.nextInt(4) }
            val d = DiffText.lineDiff(a, b)
            assertEquals(a, d.filter { it.k != '+' }.map { it.t }); assertEquals(b, d.filter { it.k != '-' }.map { it.t })
            val dp = Array(a.size + 1) { IntArray(b.size + 1) }
            for (i in a.indices.reversed()) for (j in b.indices.reversed()) dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            assertEquals("$a $b", dp[0][0], d.count { it.k == ' ' })
        }
        val other = List(4000) { "x$it" }
        assertEquals(8000, DiffText.lineDiff(List(4000) { "y$it" }, other).size)
        assertEquals(4000, DiffText.lineDiff(emptyList(), other).size)
    }

    @Test fun prettyJsonKeepsEveryValue() {
        assertEquals("{\n  \"u\": \"a/b\",\n  \"n\": 12345678901234567890.5,\n  \"e\": {}\n}", DiffText.prettyJson("{\"u\":\"a/b\", \"n\":12345678901234567890.5,\"e\":{ }}"))
        // Comments and text after the value would vanish or change: the source shows instead.
        assertNull(DiffText.prettyJson("{\"a\": 1 // why\n}"))
        assertNull(DiffText.prettyJson("{\"a\": 1} more"))
        assertNull(DiffText.prettyJson("[1 2]"))
    }

    /** 6000 levels are 12 KB of text and 72 MB of indents: the app ran out of memory. */
    @Test fun prettyJsonGivesUpOnADeepNest() {
        for (n in listOf(2000, 6000)) assertNull(DiffText.prettyJson("[".repeat(n) + "]".repeat(n)))
        val deep = "[".repeat(100) + "1" + "]".repeat(100)
        assertEquals(deep, DiffText.prettyJson(deep)!!.filterNot(Char::isWhitespace))
        // Many short numbers in a few levels grow the most of what is real.
        val wide = "[".repeat(6) + "1,".repeat(100_000) + "1" + "]".repeat(6)
        assertEquals(wide, DiffText.prettyJson(wide)!!.filterNot(Char::isWhitespace))
    }

    @Test fun prettyJson() {
        assertEquals("{\"a\": 1}", DiffText.prettyJson("{\"a\":1}")!!.replace("\n", "").replace("  ", ""))
        assertNull(DiffText.prettyJson("not json"))
        assertNull(DiffText.prettyJson("{broken"))
    }

    @Test fun linesDropTheLastEmptyLine() {
        assertEquals(listOf("a", "b"), DiffText.lines("a\nb\n"))
        assertEquals(listOf(""), DiffText.lines(""))
    }
}

class LineDiffTest {
    @Test fun lineDiffKeepsCommonLines() {
        val d = DiffText.lineDiff(listOf("a", "b", "c"), listOf("a", "B", "c", "d"))
        assertEquals(listOf(' ', '-', '+', ' ', '+'), d.map { it.k })
        assertEquals(listOf(1, 2, 0, 3, 0), d.map { it.o })
        assertEquals(listOf(1, 0, 2, 3, 4), d.map { it.n })
    }

    @Test fun lineDiffOfANewFile() {
        assertEquals(listOf('+', '+'), DiffText.lineDiff(emptyList(), listOf("x", "y")).map { it.k })
    }
}

class HunkGateTest {
    private fun del(t: String) = DiffLine('-', t, 1, 0)
    private fun add(t: String) = DiffLine('+', t, 0, 1)

    @Test fun unrelatedLinesGetNoMarks() {
        assertTrue(DiffText.hunkMarks(listOf(del("val a = compute(x)"), add("return listOf(1, 2)"))).isEmpty())
    }

    @Test fun aBigBlockGetsNoMarks() {
        val lines = List(61) { del("line $it value") } + List(61) { add("line $it VALUE") }
        assertTrue(DiffText.hunkMarks(lines).isEmpty())
        val small = List(3) { del("line $it value") } + List(3) { add("line $it VALUE") }
        assertEquals(6, DiffText.hunkMarks(small).size)
    }

    @Test fun similarityOfOneEdit() {
        assertTrue(DiffText.similarity("val x = foo(1)", "val x = bar(1)") > 0.7)
        assertTrue(DiffText.similarity("abc", "xyz") < 0.34)
    }
}
