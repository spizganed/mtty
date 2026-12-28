package com.spizganed.mtty

import androidx.compose.runtime.saveable.SaverScope
import com.spizganed.mtty.daemon.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenedSaverTest {
    private fun save(o: Event.Opened?) = with(OpenedSaver) { SaverScope { true }.save(o) }

    @Test fun theFileOfTheViewerComesBack() {
        for (o in listOf(Event.Opened("/root/a.kt", false, 12), Event.Opened("b", true, null))) assertEquals(o, OpenedSaver.restore(save(o)!!))
        assertNull(save(null))
    }
}
