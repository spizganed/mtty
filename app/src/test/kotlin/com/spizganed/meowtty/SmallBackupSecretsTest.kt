package com.spizganed.meowtty

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small backup leaves out every login, key and token file (finding T-31 of the wipe test). */
class SmallBackupSecretsTest {
    @Test fun keyFilesAreSecrets() {
        listOf(
            ".config/meowtty/pi-agent/auth.json", ".config/meowtty/omp.env", ".config/meowtty/opencode.env", ".pi/agent/auth.json",
            ".omp/run/daemons/abc/broker.token", ".claude/.credentials.json", ".claude-second/.credentials.json", ".codex/auth.json",
            ".config/meowtty/token", ".config/meowtty/pi-agent/agent.db", ".config/meowtty/pi-agent/models.json", ".hermes/.env", ".claude.json", ".claude-second/.claude.json",
        ).forEach { assertTrue(it, SmallBackup.isSecret(it)) }
    }

    @Test fun chatsAndSettingsStay() {
        listOf(
            ".claude/projects/-root/5e2fc35a.jsonl", ".config/meowtty/services.toml", ".config/meowtty/", ".codex/config.toml",
            ".config/meowtty/pi-agent/settings.json", ".cache/meowtty-small/git/app.bundle", ".gitconfig",
        ).forEach { assertFalse(it, SmallBackup.isSecret(it)) }
    }

    @Test fun smallBackupIsFoundByItsGzipHead() {
        assertTrue(SmallBackup.isSmall(byteArrayOf(0x1f, 0x8b.toByte(), 8)))
        assertFalse(SmallBackup.isSmall("MEOWBAK2".toByteArray()))
        assertFalse(SmallBackup.isSmall(byteArrayOf(0x1f)))
    }
}
