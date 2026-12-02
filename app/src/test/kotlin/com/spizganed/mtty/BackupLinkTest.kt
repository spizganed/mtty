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

class BackupLinkTest {
    @Test fun linkFromReleaseMovesToDev() = assertEquals(
        "/data/data/com.spizganed.mtty.dev/files/ubuntu/usr/bin/.l2s.x",
        Backup.moveLink("/data/data/com.spizganed.mtty/files/ubuntu/usr/bin/.l2s.x", "com.spizganed.mtty.dev"),
    )

    @Test fun linkFromDevMovesToRelease() = assertEquals(
        "/data/data/com.spizganed.mtty/files/ubuntu/a",
        Backup.moveLink("/data/user/0/com.spizganed.mtty.dev/files/ubuntu/a", "com.spizganed.mtty"),
    )

    @Test fun otherLinksStay() {
        assertEquals("../lib/x", Backup.moveLink("../lib/x", "com.spizganed.mtty.dev"))
        assertEquals("/usr/bin/env", Backup.moveLink("/usr/bin/env", "com.spizganed.mtty.dev"))
    }
}
