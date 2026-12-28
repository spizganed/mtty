package com.spizganed.mtty

import com.spizganed.mtty.ui.kit.atTokenOf
import com.spizganed.mtty.ui.kit.filterProjectFiles
import com.spizganed.mtty.ui.kit.isAgentLoginPath
import com.spizganed.mtty.ui.kit.replaceAtToken
import com.spizganed.mtty.ui.kit.resolveChatFile
import com.spizganed.mtty.ui.kit.runAgainPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatFeaturesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun atTokenExtractionAndReplacement() {
        assertEquals("@log", atTokenOf("check @log"))
        assertEquals("@", atTokenOf("line1\n@"))
        assertNull(atTokenOf("no mention here"))
        assertEquals("check src/login.kt ", replaceAtToken("check @log", "src/login.kt"))
        assertEquals("check \"my dir/a b.kt\" ", replaceAtToken("check @a", "my dir/a b.kt"))
        assertEquals("unchanged", replaceAtToken("unchanged", "src/login.kt"))
    }

    @Test fun filterProjectFilesMatchesCaseInsensitively() {
        val list = listOf("src/Login.kt", "src/UiDialog.kt", "README.md")
        assertEquals(listOf("src/Login.kt", "src/UiDialog.kt"), filterProjectFiles(list, "log"))
        assertEquals(list, filterProjectFiles(list, ""))
    }

    @Test fun runAgainPromptWrapsCommandInFence() {
        assertEquals("Run this command again:\n```sh\ngo test ./...\n```", runAgainPrompt("  go test ./...  "))
        assertEquals("Run this command again:\n````sh\necho ```hi```\n````", runAgainPrompt("echo ```hi```"))
    }

    @Test fun resolveChatFileBlocksMissingTraversalAndLoginFiles() {
        val root = tmp.newFolder("rootfs")
        val proj = File(root, "root/projects/app").apply { mkdirs() }
        val ok = File(proj, "out.txt").apply { writeText("hello") }
        val creds = File(proj, ".credentials.json").apply { writeText("{}") }
        val auth = File(proj, "auth.json").apply { writeText("{}") }
        val outside = tmp.newFile("outside.txt").apply { writeText("secret") }

        assertNotNull(resolveChatFile(root, "/root/projects/app", "out.txt"))
        assertEquals(ok.canonicalPath, resolveChatFile(root, "/root/projects/app", "out.txt")?.canonicalPath)
        assertNull(resolveChatFile(root, "/root/projects/app", "deleted.txt"))
        assertNull(resolveChatFile(root, "/root/projects/app", creds.name))
        assertNull(resolveChatFile(root, "/root/projects/app", auth.name))
        assertNull(resolveChatFile(root, "/root/projects/app", "../../../../../${outside.name}"))
        assertTrue(isAgentLoginPath("/root/.claude/.credentials.json"))
        assertTrue(isAgentLoginPath("oauth_creds.json"))
        assertFalse(isAgentLoginPath("src/login.kt"))
    }
}
