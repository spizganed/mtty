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
        val n1 = AppUpdate.versionCode("v1.0.2-beta.1")!!
        val n2 = AppUpdate.versionCode("v1.0.2-beta.2")!!
        val stable102 = AppUpdate.versionCode("1.0.2")!!
        val n3 = AppUpdate.versionCode("1.0.3-beta.12")!!
        val stable110 = AppUpdate.versionCode("1.1.0")!!
        val codes = listOf(legacy101, stable101, n1, n2, stable102, n3, stable110)
        assertEquals(codes.sorted(), codes)
        assertEquals(codes.size, codes.toSet().size)
        assertEquals(100_029_999L, stable102)
        assertEquals(100_020_001L, n1)
        // Android takes a code up to 2,100,000,000: versions up to 20.99.99 fit.
        assertTrue(AppUpdate.versionCode("20.99.99")!! < 2_100_000_000L)
    }

    @Test fun versionCodeRefusesOtherNames() {
        assertNull(AppUpdate.versionCode("fastroot-v2"))
        assertNull(AppUpdate.versionCode("v1.0"))
        assertNull(AppUpdate.versionCode("v1.0.2-beta.0"))
        assertNull(AppUpdate.versionCode("v1.0.2-beta.9999")) // the stable code
        assertNull(AppUpdate.versionCode("v1.0.2-nightly.20261126")) // the old channel
    }

    private val list = JSONArray(
        """[
          {"tag_name":"v1.0.3-beta.2","prerelease":true,"body":"- a fix","assets":[{"browser_download_url":"https://x/mtty-1.0.3-beta.2.apk"}]},
          {"tag_name":"v1.3.0","prerelease":true,"assets":[{"browser_download_url":"https://x/mtty-1.3.0.apk"}]},
          {"tag_name":"v1.2.5","draft":true,"assets":[{"browser_download_url":"https://x/mtty-1.2.5.apk"}]},
          {"tag_name":"v1.0.4-beta.1","prerelease":false,"assets":[{"browser_download_url":"https://x/n.apk"}]},
          {"tag_name":"v1.0.5-nightly.20261129","prerelease":true,"assets":[{"browser_download_url":"https://x/old.apk"}]},
          {"tag_name":"fastroot-v2","assets":[{"browser_download_url":"https://x/f.apk"}]},
          {"tag_name":"v1.0.2","body":"Fixes.","assets":[{"browser_download_url":"https://x/a.zip"},{"browser_download_url":"https://x/mtty-1.0.2.apk"}]},
          {"tag_name":"v1.0.1","assets":[{"browser_download_url":"https://x/mtty-1.0.1.apk"}]}
        ]""",
    )

    @Test fun stableSkipsPreReleasesDraftsBetasAndOtherTags() {
        val r = AppUpdate.newest(list, beta = false)!!
        assertEquals("v1.0.2", r.tag)
        assertEquals("https://x/mtty-1.0.2.apk", r.apkUrl)
        assertEquals("Fixes.", r.notes)
        assertNull(AppUpdate.newest(JSONArray("[]")))
    }

    @Test fun betaTakesTheNewestOfBothChannels() {
        val r = AppUpdate.newest(list, beta = true)!!
        assertEquals("v1.0.3-beta.2", r.tag) // a beta that is not a pre-release does not count, nor an old nightly
        assertTrue(r.beta)
        // A newer stable wins over an older beta.
        val withStable = JSONArray(list.toString()).put(org.json.JSONObject("""{"tag_name":"v1.0.3","assets":[{"browser_download_url":"https://x/mtty-1.0.3.apk"}]}"""))
        assertEquals("v1.0.3", AppUpdate.newest(withStable, beta = true)!!.tag)
    }

    @Test fun aBetaOnTheStableChannelGetsNoDowngrade() {
        val stable = AppUpdate.newest(list, beta = false)!!
        val installed = AppUpdate.versionCode("1.0.3-beta.2")!!
        val line = checkLine(stable, beta = false, installed = installed, version = "1.0.3-beta.2")!!
        assertTrue(line.contains("Android cannot go back"))
        assertNull(checkLine(stable, beta = false, installed = AppUpdate.versionCode("1.0.1")!!, version = "1.0.1"))
    }

    @Test fun dexMetadataMatchesTheAndroidVersion() {
        val urls = listOf("https://x/mtty-1.0.12.apk", "https://x/mtty-1.0.12.dm", "https://x/mtty-1.0.12-api28.dm")
        assertEquals("https://x/mtty-1.0.12.dm", AppUpdate.dmFor(urls, 31))
        assertEquals("https://x/mtty-1.0.12.dm", AppUpdate.dmFor(urls, 36))
        assertEquals("https://x/mtty-1.0.12-api28.dm", AppUpdate.dmFor(urls, 30))
        assertNull(AppUpdate.dmFor(urls.take(1), 36))
        assertNull(AppUpdate.dmFor(urls.take(2), 28))
    }
}
