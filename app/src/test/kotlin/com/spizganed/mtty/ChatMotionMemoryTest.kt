package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMotionMemoryTest {
    @Test fun aRowPopsOnlyOnce() {
        assertTrue(ChatMotionMemory.firstPop("t1", "r1"))
        assertFalse(ChatMotionMemory.firstPop("t1", "r1"))
        assertTrue(ChatMotionMemory.firstPop("t2", "r1"))
    }

    @Test fun seenRowsNeverPop() {
        ChatMotionMemory.seen("t3", listOf("a", "b"))
        assertFalse(ChatMotionMemory.firstPop("t3", "a"))
        assertTrue(ChatMotionMemory.firstPop("t3", "c"))
    }

    @Test fun revealCountIsKept() {
        val k = ChatMotionMemory.rowKey("t4", "live-1")
        assertNull(ChatMotionMemory.revealed(k))
        ChatMotionMemory.reveal(k, 42)
        assertEquals(42, ChatMotionMemory.revealed(k))
    }
}
