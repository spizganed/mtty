package com.spizganed.mtty

import com.spizganed.mtty.platform.Stt
import com.spizganed.mtty.platform.TinyAsr
import com.spizganed.mtty.platform.TinyAsrTranscript
import com.spizganed.mtty.platform.turnWaitMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream

class TinyAsrTest {
    @Test fun transcriptParsesStreamingCommitPartialAndEou() {
        val t = TinyAsrTranscript()

        val u1 = t.apply("""[{"type":"partial","open":[{"text":"Hallo"},{"text":"Welt"}],"tail":[]}]""")
        assertTrue(u1.started)
        assertEquals("Hallo Welt", u1.words)
        assertNull(u1.line)

        val u2 = t.apply("""[{"type":"commit","words":[{"text":"Hallo"},{"text":"Welt."}]},{"type":"partial","open":[],"tail":[]},{"type":"eou","at":1.5,"p":0.92}]""")
        assertFalse(u2.started)
        assertNull(u2.words)
        assertEquals("Hallo Welt.", u2.line)
        assertFalse(t.inLine)
    }

    @Test fun transcriptRespectsJoinFlagAndFinish() {
        val t = TinyAsrTranscript()

        val u1 = t.apply("""[{"type":"commit","words":[{"text":"你好"},{"text":"世界","join":true},{"text":"。","join":true}]},{"type":"eou","at":1.0,"p":0.2}]""")
        assertTrue(u1.started)
        assertEquals("你好世界。", u1.words)
        assertNull(u1.line)

        val fin = t.apply("[]", finish = true)
        assertEquals("你好世界。", fin.line)
        assertFalse(t.inLine)
    }

    @Test fun transcriptHandlesMalformedJsonGracefully() {
        val t = TinyAsrTranscript()
        val u = t.apply("not-json")
        assertFalse(u.started)
        assertNull(u.words)
        assertNull(u.line)
        assertEquals("", t.apply("not-json", finish = true).line)
    }

    @Test fun catalogHasPinnedHttpsSha256AndExcludesEnglish() {
        val shaRe = Regex("^[0-9a-f]{64}$")
        val ids = HashSet<String>()
        val langs = HashSet<String>()

        assertTrue(shaRe.matches(TinyAsr.LID_SHA))
        assertTrue(TinyAsr.LID_BYTES > 0L)
        assertNull(TinyAsr.packFor(Stt.ENGLISH))

        for (p in TinyAsr.packs) {
            assertTrue("duplicate pack id ${p.id}", ids.add(p.id))
            assertTrue("https required for ${p.id}", p.url.startsWith("https://"))
            assertTrue("pinned commit required for ${p.id}", p.url.contains(TinyAsr.HF_COMMIT))
            assertTrue("positive size for ${p.id}", p.bytes > 0L)
            assertTrue("valid sha256 for ${p.id}", shaRe.matches(p.sha))
            assertTrue("pack has languages ${p.id}", p.languages.isNotEmpty())
            for (l in p.languages) {
                assertTrue("duplicate lang ${l.code}", langs.add(l.code))
                assertTrue("native name for ${l.code}", l.nativeName.isNotBlank())
                assertEquals(p, TinyAsr.packFor(l.code))
            }
        }
        assertNotNull(TinyAsr.packFor("de"))
        assertEquals("fr-de", TinyAsr.packFor("de")?.id)
        assertEquals("fr-de", TinyAsr.packFor("fr")?.id)
    }

    @Test fun gunzipAtomicReplacesOnSuccessAndPreservesOnCorruption() {
        val dir = File.createTempFile("tinyasr-test", "").apply { delete(); mkdirs() }
        try {
            val gz = File(dir, "sample.tzf.gz")
            val target = File(dir, "sample.tzf")
            GZIPOutputStream(FileOutputStream(gz)).use { it.write("hello tinyasr".toByteArray()) }

            TinyAsr.gunzipAtomic(gz, target)
            assertEquals("hello tinyasr", target.readText())
            assertFalse(gz.exists())

            val badGz = File(dir, "bad.tzf.gz").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            var failed = false
            try {
                TinyAsr.gunzipAtomic(badGz, target)
            } catch (_: Exception) {
                failed = true
            }
            assertTrue(failed)
            assertEquals("hello tinyasr", target.readText())
            assertFalse(File(dir, "sample.tzf.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun turnWaitHandlesMultilingualPunctuation() {
        assertEquals(1_300L, turnWaitMs("Guten Tag, wie geht es dir."))
        assertEquals(1_500L, turnWaitMs("这是一个完整的句子。"))
    }
}
