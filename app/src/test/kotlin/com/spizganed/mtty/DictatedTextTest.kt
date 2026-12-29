package com.spizganed.mtty

import com.spizganed.mtty.platform.DictatedText
import org.junit.Assert.assertEquals
import org.junit.Test

class DictatedTextTest {
    private var box = ""
    private fun DictatedText.say(words: String, done: Boolean = false) { box = put(box, words, done) }

    @Test fun linesFollowEachOther() {
        val d = DictatedText(box)
        d.say("bon"); d.say("bonjour"); d.say("Bonjour.", true)
        d.say("", true) // a noise
        d.say("ça"); d.say("Ça va ?", true)
        assertEquals("Bonjour. Ça va ?", box)
    }

    @Test fun theTextBeforeStays() {
        box = "Fix this:\n"
        DictatedText(box).say("now", true)
        assertEquals("Fix this:\nnow", box)
        DictatedText(box).say("please", true)
        assertEquals("Fix this:\nnow please", box)
    }

    @Test fun whatTheUserTypesStays() {
        val d = DictatedText(box)
        d.say("one", true)
        box = "one, typed"
        d.say("two"); d.say("two three", true)
        assertEquals("one, typed two three", box)
        d.say("fo")
        box = "changed fo" // in front of the line that still grows
        d.say("four", true)
        assertEquals("changed four", box)
        box = ""
        d.say("new", true)
        assertEquals("new", box)
    }

    @Test fun aBlankEndKeepsTheWordsOnScreen() {
        val d = DictatedText(box)
        d.say("hello"); d.say("", true); d.say("you", true)
        assertEquals("hello you", box)
    }
}
