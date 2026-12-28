package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CleanGroupsTest {
    @Test fun buildsByNameAndRiskNotTicked() {
        val groups = cleanGroups(
            listOf(SafeClean("pip", "pip cache", "", 1, 10), SafeClean("gradle-caches", "Gradle caches", "", 1, 50), SafeClean("temp", "Old temp files", "", 3, 5)),
            listOf(
                CacheItem("/root/.cache/pip", "pip cache", null, 10), CacheItem("/root/.gradle/caches", "Gradle cache", null, 50),
                CacheItem("/root/projects/a/node_modules", "node_modules", "a", 100), CacheItem("/root/projects/b/node_modules", "node_modules", "b", 200),
            ),
        )
        // A folder that a safe clean empties shows once.
        assertEquals(listOf("node_modules", "Gradle caches", "pip cache", "Old temp files"), groups.map { it.title })
        assertEquals(300L, groups[0].bytes)
        assertEquals("a, b", groups[0].detail)
        assertEquals(listOf("Needs a rebuild", "Downloads again"), groups.take(2).map { it.risk })
        assertNull(groups[3].risk)
    }
}
