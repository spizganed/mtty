package com.spizganed.mtty

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test fun newerComparesEachNumber() {
        assertTrue(AppUpdate.isNewer("v1.10.0", "1.9.9"))
        assertTrue(AppUpdate.isNewer("v1.0.1", "1.0.0"))
        assertFalse(AppUpdate.isNewer("v1.0.0", "1.0.0"))
        assertFalse(AppUpdate.isNewer("v1.0.0", "1.0.1-dev"))
        assertTrue(AppUpdate.isNewer("v2", "1.9.9"))
    }

    @Test fun newestSkipsPreReleasesDraftsOtherTagsAndReleasesWithNoApk() {
        val list = JSONArray(
            """[
              {"tag_name":"v1.3.0","prerelease":true,"assets":[{"browser_download_url":"https://x/mtty-1.3.0.apk"}]},
              {"tag_name":"v1.2.5","draft":true,"assets":[{"browser_download_url":"https://x/mtty-1.2.5.apk"}]},
              {"tag_name":"fastroot-v2","assets":[{"browser_download_url":"https://x/f.apk"}]},
              {"tag_name":"v1.2.1","assets":[{"browser_download_url":"https://x/notes.txt"}]},
              {"tag_name":"v1.2.0","body":"Fixes.","assets":[{"browser_download_url":"https://x/a.zip"},{"browser_download_url":"https://x/mtty-1.2.0.apk"}]}
            ]""",
        )
        val r = AppUpdate.newest(list)!!
        assertEquals("v1.2.0", r.tag)
        assertEquals("1.2.0", r.version)
        assertEquals("https://x/mtty-1.2.0.apk", r.apkUrl)
        assertEquals("Fixes.", r.notes)
        assertNull(AppUpdate.newest(JSONArray("[]")))
    }
}
