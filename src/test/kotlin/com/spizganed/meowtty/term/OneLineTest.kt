package com.spizganed.meowtty.term

import org.junit.Assert.assertEquals
import org.junit.Test

class OneLineTest {
    @Test fun wordWrapJoinsWithSpace() =
        assertEquals("git commit -m hello world", oneLine("  git commit -m\n  hello world"))

    @Test fun cutWordJoinsWithoutSpace() =
        assertEquals("curl https://example.com/a/very/long/path -o x", oneLine("curl\nhttps://example.com/a/very\n/long/path -o x"))

    @Test fun shellContinuation() =
        assertEquals("apt-get install -y git curl", oneLine("apt-get install -y \\\n    git curl"))

    @Test fun emptyLinesAndTrailingSpacesGo() =
        assertEquals("a b", oneLine("a   \n\n   b  \n"))

    @Test fun bangCommandsStayApart() =
        assertEquals("! git status\n! git log -1 --oneline\n! ls", oneLine("! git status\n! git log -1\n  --oneline\n! ls"))

    @Test fun oneLineStays() = assertEquals("ls -la", oneLine("ls -la"))
}
