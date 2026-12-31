package com.spizganed.mtty

import com.spizganed.mtty.platform.DEFAULT_VOICE_HINTS
import com.spizganed.mtty.platform.voiceHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class VoiceHintsTest {
    private val fixed = DEFAULT_VOICE_HINTS.split(", ")

    @Test fun defaultsAndOrder() {
        assertEquals(DEFAULT_VOICE_HINTS, voiceHints(null, null, emptyList()))
        assertEquals(
            fixed + listOf("sidepod", "feat/voice-hints", "VoiceHints", "asr.worker", "my-cool_file", ".gitignore", "Makefile"),
            voiceHints(
                "sidepod",
                "feat/voice-hints",
                listOf("app/src/VoiceHints.kt", "web\\src\\asr.worker.ts", "dir/my-cool_file.kt", "repo/.gitignore", "Makefile"),
            ).split(", "),
        )
    }

    @Test fun dedupeIgnoreCaseAndKeepNewest() {
        assertEquals(
            fixed + listOf("sidepod", "Foo", "bar"),
            voiceHints("MTTY", "main", listOf("src/sidepod.kt", "src/Foo.kt", "test/foo.ts", "a/b/bar.kt", "src/Bar.ts")).split(", "),
        )
        assertEquals(
            fixed + listOf("sidepod", "Foo", "bar"),
            voiceHints("sidepod", "MAIN", listOf("src/Foo.kt", "test/foo.ts", "src/MTTY.kt", "a/bar.kt", "b/Bar.ts")).split(", "),
        )
    }

    @Test fun filtersAndBranches() {
        assertEquals(
            fixed + listOf("facade", "decade", "main"),
            voiceHints(
                "ab",
                "master",
                listOf("a/io.kt", "a/123.kt", "a/2026.txt", "a/a1b2c3d.log", "a/deadbeef.bin", "a/0123456789abcdef.dat", "a/facade.kt", "a/decade.ts", "a/main.kt", "a/---.txt"),
            ).split(", "),
        )
        assertEquals(fixed, voiceHints("12", "Main", listOf("x/y.kt", "a/42.txt", "a/1234567")).split(", "))
        assertEquals(fixed, voiceHints("a", "Master", emptyList()).split(", "))
    }

    @Test fun stripsCommasAndLineBreaks() {
        val got = voiceHints("my,proj\nname", "feat,\r\nbranch", listOf("dir/one,two\nthree.kt"))
        assertFalse(got.contains('\n'))
        assertFalse(got.contains('\r'))
        assertEquals(fixed + listOf("my proj name", "feat branch", "one two three"), got.split(", "))
    }

    @Test fun capsAtThirtyNames() {
        val files = (1..25).map { "dir/module_$it.kt" }
        val got = voiceHints("sidepod", "voice-hints", files).split(", ")
        assertEquals(30, got.size)
        val room = 30 - fixed.size - 2
        assertEquals(fixed + listOf("sidepod", "voice-hints") + (1..room).map { "module_$it" }, got)
    }
}
