package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small backup leaves out every login, key and token file (finding T-31 of the wipe test). */
class SmallBackupSecretsTest {
    @Test fun keyFilesAreSecrets() {
        listOf(
            ".config/mtty/pi-agent/auth.json", ".config/mtty/omp.env", ".config/mtty/opencode.env", ".pi/agent/auth.json",
            ".omp/run/daemons/abc/broker.token", ".claude/.credentials.json", ".claude-second/.credentials.json", ".codex/auth.json",
            ".config/mtty/token", ".config/mtty/pi-agent/agent.db", ".config/mtty/pi-agent/models.json", ".hermes/.env", ".claude.json", ".claude-second/.claude.json",
            ".claude/projects/-root-x/token.txt", ".codex/credentials/",
        ).forEach { assertTrue(it, SmallBackup.isSecret(it)) }
    }

    @Test fun chatsAndSettingsStay() {
        listOf(
            ".claude/projects/-root/5e2fc35a.jsonl", ".config/mtty/services.toml", ".config/mtty/", ".codex/config.toml",
            ".config/mtty/pi-agent/settings.json", ".cache/mtty-small/git/app.bundle", ".gitconfig",
            ".cache/mtty-small/git/my-token-app.bundle", ".claude/projects/-root-projects-my-token-app/", ".claude/projects/-root-projects-my-token-app/5e2fc35a.jsonl",
        ).forEach { assertFalse(it, SmallBackup.isSecret(it)) }
    }

    @Test fun smallBackupIsFoundByItsGzipHead() {
        assertTrue(SmallBackup.isSmall(byteArrayOf(0x1f, 0x8b.toByte(), 8)))
        assertFalse(SmallBackup.isSmall("MEOWBAK2".toByteArray()))
        assertFalse(SmallBackup.isSmall(byteArrayOf(0x1f)))
    }
}
