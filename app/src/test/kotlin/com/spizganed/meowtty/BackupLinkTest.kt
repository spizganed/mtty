package com.spizganed.meowtty

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupLinkTest {
    @Test fun linkFromReleaseMovesToDev() = assertEquals(
        "/data/data/com.spizganed.meowtty.dev/files/ubuntu/usr/bin/.l2s.x",
        Backup.moveLink("/data/data/com.spizganed.meowtty/files/ubuntu/usr/bin/.l2s.x", "com.spizganed.meowtty.dev"),
    )

    @Test fun linkFromDevMovesToRelease() = assertEquals(
        "/data/data/com.spizganed.meowtty/files/ubuntu/a",
        Backup.moveLink("/data/user/0/com.spizganed.meowtty.dev/files/ubuntu/a", "com.spizganed.meowtty"),
    )

    @Test fun otherLinksStay() {
        assertEquals("../lib/x", Backup.moveLink("../lib/x", "com.spizganed.meowtty.dev"))
        assertEquals("/usr/bin/env", Backup.moveLink("/usr/bin/env", "com.spizganed.meowtty.dev"))
    }
}
