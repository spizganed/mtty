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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The line format and the removal of secrets of [Logs] (docs/LOGS.md). */
class LogsTest {
    @Test fun lineHasTimeLevelAndPart() {
        assertEquals("1970-01-01T00:00:01Z E Mttyd: a b\n", Logs.line('E', "Mttyd", "a\nb", null, 1000))
    }

    @Test fun throwableAddsItsStack() {
        val l = Logs.line('W', "X", "failed", IllegalStateException("boom"), 0)
        assertTrue(l.startsWith("1970-01-01T00:00:00Z W X: failed: java.lang.IllegalStateException: boom\n    at "))
    }

    @Test fun redactRemovesKeysAndTokens() {
        val text = """
            key sk-ant-api03-abcdefghijklmnopqrstuvwxyz
            gh ghp_abcdefghijklmnopqrstuvwxyz0123
            gl glpat-abcdefghijklmnopqrstuv
            Authorization: Bearer abc.def.ghijklmnop
            "token": "0123456789abcdef"
            password=hunter2hunter2
        """.trimIndent()
        val out = Logs.redact(text)
        for (secret in listOf("sk-ant", "ghp_", "glpat-", "abc.def", "0123456789abcdef", "hunter2")) assertFalse(secret, secret in out)
        assertTrue("Bearer [removed]" in out)
        assertTrue("\"token\": \"[removed]" in out)
    }

    @Test fun redactRemovesMoreSecrets() {
        val text = "hf hf_abcdefghijklmnopqrstuvwx\nurl https://me:s3cretpass@host.example/x\n-----BEGIN OPENSSH PRIVATE KEY-----\nAAAAB3\n-----END OPENSSH PRIVATE KEY-----\nafter"
        val out = Logs.redact(text)
        for (secret in listOf("hf_abc", "s3cretpass", "AAAAB3")) assertFalse(secret, secret in out)
        assertTrue("https://me:[removed]@host.example/x" in out)
        assertTrue("after" in out)
    }

    @Test fun redactKeepsNormalText() {
        val text = "2026-11-23T10:00:00Z E mttyd: npm move failed: ENOENT /root/.npm"
        assertEquals(text, Logs.redact(text))
    }

    /** mttyd keeps its log open: a moved file would get the lines to come. */
    @Test fun aLogThatAProgramHoldsOpenIsEmptiedInItsPlace() {
        val f = java.io.File.createTempFile("mttyd", ".log")
        val old = java.io.File(f.path + ".1")
        try {
            java.io.FileOutputStream(f, true).use { mttyd ->
                mttyd.write(ByteArray(1000)); Logs.empty(f); assertEquals(1000, f.length())
                mttyd.write(ByteArray(Logs.MAX.toInt())); Logs.empty(f)
                mttyd.write("next".toByteArray())
            }
            assertEquals("next", f.readText()); assertEquals(Logs.MAX + 1000, old.length())
        } finally { f.delete(); old.delete() }
    }
}
