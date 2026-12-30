package com.spizganed.mtty

import com.spizganed.mtty.userland.fromOldInstall
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OldInstallTest {
    private val now = "/data/app/~~new==/com.spizganed.mtty-b==/lib/arm64"
    private val gone = "/data/app/~~old==/com.spizganed.mtty-a==/lib/arm64"
    private fun old(vararg args: String) = fromOldInstall(args.joinToString("\u0000") + "\u0000") { it == now }

    @Test fun onlyProgramsOfAnInstallThatIsGone() {
        assertTrue(old("$gone/libsidepod-launch.so", "--exec", "/data/data/x/ld.so", "mtty-ptyhost"))
        assertTrue(old("$gone/libfastroot-launch.so", "x"))
        assertFalse(old("$now/libsidepod-launch.so", "--exec", "mtty-ptyhost"))
        // A program that only names the old folder, the app itself, a program of Android.
        assertFalse(old("$now/libsidepod-launch.so", "ls", "$gone/libsidepod-launch.so"))
        assertFalse(old("com.spizganed.mtty"))
        assertFalse(old("/system/bin/sh", "-c", "true"))
        assertFalse(fromOldInstall("") { false })
    }
}
