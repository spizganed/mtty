package com.spizganed.mtty

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test fun versionCodesAlwaysRise() {
        // The releases before the channels had x * 10000 + y * 100 + z: 1.0.1 was 10001.
        val legacy101 = 10001L
        val stable101 = AppUpdate.versionCode("v1.0.1")!!
        val n1 = AppUpdate.versionCode("v1.0.2-nightly.20261126")!!
        val n2 = AppUpdate.versionCode("v1.0.2-nightly.20261127")!!
        val stable102 = AppUpdate.versionCode("1.0.2")!!
        val n3 = AppUpdate.versionCode("1.0.3-nightly.20261201")!!
        val stable110 = AppUpdate.versionCode("1.1.0")!!
        val codes = listOf(legacy101, stable101, n1, n2, stable102, n3, stable110)
        assertEquals(codes.sorted(), codes)
        assertEquals(codes.size, codes.toSet().size)
        assertEquals(100_029_999L, stable102)
        assertEquals(100_020_329L, n1) // 329 days after 2026-01-01
        // Android takes a code up to 2,100,000,000: versions up to 20.99.99 fit.
        assertTrue(AppUpdate.versionCode("20.99.99")!! < 2_100_000_000L)
    }

    @Test fun versionCodeRefusesOtherNames() {
        assertNull(AppUpdate.versionCode("fastroot-v2"))
        assertNull(AppUpdate.versionCode("v1.0"))
        assertNull(AppUpdate.versionCode("v1.0.2-nightly.2026112"))
        assertNull(AppUpdate.versionCode("v1.0.2-nightly.20251231")) // before day zero
    }

    private val list = JSONArray(
        """[
          {"tag_name":"v1.0.3-nightly.20261128","prerelease":true,"body":"- a fix","assets":[{"browser_download_url":"https://x/mtty-1.0.3-nightly.20261128.apk"}]},
          {"tag_name":"v1.3.0","prerelease":true,"assets":[{"browser_download_url":"https://x/mtty-1.3.0.apk"}]},
          {"tag_name":"v1.2.5","draft":true,"assets":[{"browser_download_url":"https://x/mtty-1.2.5.apk"}]},
          {"tag_name":"v1.0.4-nightly.20261129","prerelease":false,"assets":[{"browser_download_url":"https://x/n.apk"}]},
          {"tag_name":"fastroot-v2","assets":[{"browser_download_url":"https://x/f.apk"}]},
          {"tag_name":"v1.0.2","body":"Fixes.","assets":[{"browser_download_url":"https://x/a.zip"},{"browser_download_url":"https://x/mtty-1.0.2.apk"}]},
          {"tag_name":"v1.0.1","assets":[{"browser_download_url":"https://x/mtty-1.0.1.apk"}]}
        ]""",
    )

    @Test fun stableSkipsPreReleasesDraftsNightliesAndOtherTags() {
        val r = AppUpdate.newest(list, nightly = false)!!
        assertEquals("v1.0.2", r.tag)
        assertEquals("https://x/mtty-1.0.2.apk", r.apkUrl)
        assertEquals("Fixes.", r.notes)
        assertNull(AppUpdate.newest(JSONArray("[]")))
    }

    @Test fun nightlyTakesTheNewestOfBothChannels() {
        val r = AppUpdate.newest(list, nightly = true)!!
        assertEquals("v1.0.3-nightly.20261128", r.tag) // a nightly that is not a pre-release does not count
        assertTrue(r.nightly)
        // A newer stable wins over an older nightly.
        val withStable = JSONArray(list.toString()).put(org.json.JSONObject("""{"tag_name":"v1.0.3","assets":[{"browser_download_url":"https://x/mtty-1.0.3.apk"}]}"""))
        assertEquals("v1.0.3", AppUpdate.newest(withStable, nightly = true)!!.tag)
    }

    @Test fun aNightlyOnTheStableChannelGetsNoDowngrade() {
        val stable = AppUpdate.newest(list, nightly = false)!!
        val installed = AppUpdate.versionCode("1.0.3-nightly.20261128")!!
        val line = checkLine(stable, nightly = false, installed = installed, version = "1.0.3-nightly.20261128")!!
        assertTrue(line.contains("Android cannot go back"))
        assertNull(checkLine(stable, nightly = false, installed = AppUpdate.versionCode("1.0.1")!!, version = "1.0.1"))
    }
}
