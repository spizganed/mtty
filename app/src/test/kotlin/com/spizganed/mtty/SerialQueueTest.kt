package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Test

class SerialQueueTest {
    @Test fun nextStartsOnlyAfterDone() {
        val started = mutableListOf<Int>()
        val dones = mutableListOf<() -> Unit>()
        val q = SerialQueue<Int> { i, done -> started += i; dones += done }
        q.add(1); q.add(2); q.add(3)
        assertEquals(listOf(1), started)
        dones[0](); dones[0]()
        assertEquals(listOf(1, 2), started)
        dones[1]()
        assertEquals(listOf(1, 2, 3), started)
        dones[2]()
        q.add(4)
        assertEquals(listOf(1, 2, 3, 4), started)
    }

    @Test fun clearDropsWaitingAndOldDone() {
        val started = mutableListOf<Int>()
        val dones = mutableListOf<() -> Unit>()
        val q = SerialQueue<Int> { i, done -> started += i; dones += done }
        q.add(1); q.add(2)
        q.clear()
        dones[0]()
        assertEquals(listOf(1), started)
        q.add(3)
        assertEquals(listOf(1, 3), started)
    }

    @Test fun throwingStartMovesOn() {
        val started = mutableListOf<Int>()
        val q = SerialQueue<Int> { i, _ -> started += i; if (i == 1) error("x") }
        q.add(1); q.add(2)
        assertEquals(listOf(1, 2), started)
    }
}
