package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffTextTest {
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
