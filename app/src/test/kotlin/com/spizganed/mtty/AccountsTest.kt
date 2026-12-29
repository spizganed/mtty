package com.spizganed.mtty

import com.spizganed.mtty.backup.Accounts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccountsTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun put(name: String, vararg lines: String) = File(tmp.root, name).writeText(lines.joinToString("\n", postfix = "\n"))
    private fun lines(name: String) = File(tmp.root, name).readLines()

    @Test fun whatOnlyTheSystemHasStays() {
        put("group", "root:x:0:", "crontab:x:995:", "cups:x:994:"); put("passwd", "root:x:0:0:root:/root:/bin/bash", "cups:x:990:994::/:/usr/sbin/nologin")
        put("gshadow", "root:*::", "crontab:!::", "cups:!::"); put("shadow", "root:*:1::::::", "cups:!:1::::::")
        val a = Accounts(tmp.root)
        // The backup: another shell for root, a user of its own, and "render" has the id of "cups".
        put("group", "root:x:0:me", "me:x:1000:", "render:x:994:"); put("passwd", "root:x:0:0:root:/root:/usr/bin/fish", "me:x:1000:1000::/home/me:/bin/bash")
        put("gshadow", "root:*::me", "me:!::", "render:!::"); put("shadow", "root:*:2::::::", "me:!:2::::::")
        a.merge()
        assertEquals(listOf("root:x:0:me", "me:x:1000:", "render:x:994:", "crontab:x:995:", "cups:x:999:"), lines("group"))
        assertEquals(listOf("root:x:0:0:root:/root:/usr/bin/fish", "me:x:1000:1000::/home/me:/bin/bash", "cups:x:990:999::/:/usr/sbin/nologin"), lines("passwd"))
        assertEquals(listOf("root:*::me", "me:!::", "render:!::", "crontab:!::", "cups:!::"), lines("gshadow"))
        assertEquals(listOf("root:*:2::::::", "me:!:2::::::", "cups:!:1::::::"), lines("shadow"))
    }

    @Test fun aBackupWithNoAccountsChangesNothing() {
        put("group", "root:x:0:", "crontab:x:995:")
        Accounts(tmp.root).merge()
        assertEquals(listOf("root:x:0:", "crontab:x:995:"), lines("group"))
    }
}
