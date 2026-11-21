package com.spizganed.mtty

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
