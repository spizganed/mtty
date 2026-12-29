package com.spizganed.mtty

import com.spizganed.mtty.platform.AutoRecognizer
import com.spizganed.mtty.platform.Heard
import com.spizganed.mtty.platform.SpeechRecognizerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** The automatic language gives each turn to an engine whose voice detector takes one thread and no call after its end. */
class AutoRecognizerTest {
    private val wrong = java.util.Collections.synchronizedList(ArrayList<String>())
    private val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    private val released = AtomicInteger()
    private lateinit var audio: Thread

    private val heard = object : Heard {
        override fun onStart() {}
        override fun onWords(words: String) {}
        override fun onLine(words: String) { lines += words }
        override fun onFail(why: String, e: Throwable?) { wrong += "$why $e" }
    }

    /** As Parakeet: it calls out of its own thread with its lock held. It ends the line after [length] frames, or at a cut. */
    private inner class Engine(private val turn: Heard, private val length: Int) : SpeechRecognizerEngine {
        override val speech = 0f
        private val lock = Object()
        private var frames = 0
        private var last = false
        private var closed = false
        private val reader = Thread { synchronized(lock) { while (!last && !closed) lock.wait(); if (!closed) turn.onLine("$frames") } }.apply { isDaemon = true; start() }
        private fun check(what: String) { if (Thread.currentThread() !== audio) wrong += "$what on ${Thread.currentThread().name}"; if (closed) wrong += "$what after close" }
        override fun feed(frame: FloatArray) { check("feed"); synchronized(lock) { if (++frames >= length) { last = true; lock.notifyAll() } } }
        override fun cut() { check("cut"); synchronized(lock) { last = true; lock.notifyAll() } }
        override fun close() { check("close"); synchronized(lock) { closed = true; lock.notifyAll() }; reader.join() }
    }

    private fun frame(voice: Float) = FloatArray(512) { voice }

    @Test(timeout = 60_000) fun anEngineLivesOnTheAudioThread() {
        audio = Thread.currentThread()
        val auto = AutoRecognizer(heard, { it.last() }, { _, turn -> Engine(turn, 60) }) { released.incrementAndGet() }
        repeat(20_000) { i ->
            auto.feed(frame(if (i % 90 < 70) 0.9f else 0.1f))
            if (i % 137 == 0) auto.cut()
            if (i % 50 == 0) Thread.sleep(1)
        }
        auto.close()
        assertEquals(emptySet<String>(), wrong.toSet())
        assertTrue("${lines.size} lines", lines.size > 20)
        while (released.get() == 0) Thread.sleep(1) // a detection that still ran does it
        assertEquals(1, released.get())
    }

    @Test(timeout = 10_000) fun theFramesOfTheDetectionReachTheEngineInOrder() {
        val go = CountDownLatch(1)
        val got = ArrayList<Float>()
        val picked = CountDownLatch(1)
        val auto = AutoRecognizer(heard, { 0.9f }, { pcm, _ ->
            assertEquals(47 * 512, pcm.size); go.await()
            object : SpeechRecognizerEngine { override val speech = 0f; override fun feed(frame: FloatArray) { got += frame[0] }; override fun cut() { got += -1f }; override fun close() {} }.also { picked.countDown() }
        }) {}
        for (i in 0 until 100) auto.feed(frame(i.toFloat()))
        auto.cut() // while it still looks for the language
        go.countDown(); picked.await()
        var i = 100
        while (got.size < 110) { auto.feed(frame(i++.toFloat())); Thread.sleep(1) }
        val cut = got.indexOf(-1f)
        assertTrue("$cut", cut >= 100)
        assertEquals((0 until got.size - 1).map { it.toFloat() }, got.filter { it >= 0 })
    }

    @Test(timeout = 10_000) fun anEndWhileItLooksForTheLanguageClosesAll() {
        val go = CountDownLatch(1)
        val ended = CountDownLatch(2)
        val auto = AutoRecognizer(heard, { 0.9f }, { _, _ ->
            go.await()
            object : SpeechRecognizerEngine { override val speech = 0f; override fun feed(frame: FloatArray) { wrong += "feed" }; override fun cut() {}; override fun close() { ended.countDown() } }
        }) { ended.countDown() }
        repeat(60) { auto.feed(frame(1f)) }
        auto.close()
        assertEquals(2, ended.count)
        go.countDown(); ended.await()
        assertEquals(emptySet<String>(), wrong.toSet())
    }

    @Test(timeout = 10_000) fun aLineThatEndsWhileItLooksForTheLanguageIsCut() {
        val go = CountDownLatch(1)
        val cuts = AtomicInteger()
        val auto = AutoRecognizer(heard, { it.last() }, { _, _ -> go.await()
            object : SpeechRecognizerEngine { override val speech = 0f; override fun feed(frame: FloatArray) {}; override fun cut() { cuts.incrementAndGet() }; override fun close() {} }
        }) {}
        repeat(60) { auto.feed(frame(0.9f)) }
        repeat(60) { auto.feed(frame(0.1f)) } // the user stopped, the language is not known yet
        go.countDown()
        while (cuts.get() == 0) { auto.feed(frame(0.1f)); Thread.sleep(1) }
        auto.close()
        assertEquals(1, cuts.get())
    }

    @Test(timeout = 10_000) fun aFailedLanguageFailsOnceForEachLine() {
        val tries = AtomicInteger()
        val auto = AutoRecognizer(heard, { it.last() }, { _, _ -> tries.incrementAndGet(); error("no model") }) {}
        repeat(50) { auto.feed(frame(0.9f)) }
        while (wrong.isEmpty()) Thread.sleep(1)
        repeat(200) { auto.feed(frame(0.1f)); Thread.sleep(1) }
        assertEquals(1, tries.get())
        auto.close()
    }

    @Test(timeout = 10_000) fun onSwitchRunsOnAudioThreadBeforeReplayAndAfterTurn() {
        audio = Thread.currentThread()
        val switches = AtomicInteger()
        val auto = AutoRecognizer(heard, { it.last() }, { _, turn -> Engine(turn, 50) }, onSwitch = {
            if (Thread.currentThread() !== audio) wrong += "onSwitch on ${Thread.currentThread().name}"
            switches.incrementAndGet()
        }) { released.incrementAndGet() }
        repeat(150) { i ->
            auto.feed(frame(if (i < 60) 0.9f else 0.1f))
            if (i % 10 == 0) Thread.sleep(1)
        }
        auto.close()
        assertEquals(emptySet<String>(), wrong.toSet())
        assertTrue("expected >= 2 switches (before replay + after turn), got ${switches.get()}", switches.get() >= 2)
    }
}
