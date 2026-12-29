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
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightTest {
    private fun kinds(text: String, ext: String) = syntaxSpans(text, ext).associate { text.substring(it.start, it.end) to it.kind }

    @Test fun kotlinKeywordsStringsAndComments() {
        val k = kinds("fun main() { val s = \"hi\" } // note", "kt")
        assertEquals(SyntaxKind.Keyword, k["fun"])
        assertEquals(SyntaxKind.Keyword, k["val"])
        assertTrue(k.entries.any { it.value == SyntaxKind.String && it.key.contains("hi") })
        assertTrue(k.entries.any { it.value == SyntaxKind.Comment && it.key.contains("note") })
    }

    @Test fun aVeryLongStringKeepsItsColour() {
        val long = "\"" + "a".repeat(200_000) + "\""
        assertEquals(SyntaxKind.String, syntaxSpans("{\"k\": $long}", "json").last().kind)
    }

    @Test fun moreLanguagesThanBefore() {
        listOf("rs" to "fn main() {}", "py" to "def f(): pass", "swift" to "func f() {}", "php" to "<?php function f() {}", "dart" to "void main() {}")
            .forEach { (ext, code) -> assertTrue("$ext has a keyword", syntaxSpans(code, ext).any { it.kind == SyntaxKind.Keyword }) }
    }

    @Test fun jsonAndYamlUseTheOwnScan() {
        val j = kinds("{\"a\": 12, \"b\": true}", "json")
        assertEquals(SyntaxKind.Number, j["12"])
        assertEquals(SyntaxKind.Keyword, j["true"])
        assertEquals(SyntaxKind.Comment, kinds("a: 1 # c", "yaml")["# c"])
        assertTrue(syntaxSpans("plain words", "txt").isEmpty())
    }

    @Test fun lineSpansKeepABlockCommentOverLines() {
        val lines = listOf("val a = 1 /* one", "two */ val b = 2")
        val spans = lineSpans(lines, "kt")
        assertTrue(spans[1].any { it.kind == SyntaxKind.Comment && lines[1].substring(it.start, it.end).contains("two") })
        assertTrue(spans[1].any { it.kind == SyntaxKind.Keyword && lines[1].substring(it.start, it.end) == "val" })
    }

    @Test fun uppercaseJsonAndYamlExtensionsGetColoured() {
        assertEquals(SyntaxKind.Number, kinds("{\"a\": 42}", "JSON")["42"])
        assertEquals(SyntaxKind.Comment, kinds("k: v # note", "YAML")["# note"])
    }
}
