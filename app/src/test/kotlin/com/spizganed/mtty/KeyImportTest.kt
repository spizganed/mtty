package com.spizganed.mtty

import com.spizganed.mtty.keys.ImportResult
import com.spizganed.mtty.keys.KdbxEntry
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.KeyField
import com.spizganed.mtty.keys.KeyImport
import com.spizganed.mtty.keys.KeyKinds
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.Sealer
import com.spizganed.mtty.keys.SshKeys
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class KeyImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val plainSealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain.copyOf()
        override fun open(sealed: ByteArray) = sealed.copyOf()
    }

    @Test fun bitwardenPlainAndEncrypted() {
        val sshPem = SshKeys.create("bw-ssh")
        val json = JSONObject().put("encrypted", false).put(
            "items",
            JSONArray()
                .put(
                    JSONObject().put("type", 1).put("name", "Example")
                        .put("login", JSONObject()
                            .put("username", "alice")
                            .put("password", "hunter2-pass")
                            .put("totp", "JBSWY3DPEHPK3PXP")
                            .put("uris", JSONArray().put(JSONObject().put("uri", "https://example.com"))))
                        .put("fields", JSONArray().put(JSONObject().put("name", "Org").put("value", "acme").put("type", 0))),
                )
                .put(JSONObject().put("type", 3).put("name", "Visa"))
                .put(JSONObject().put("type", 4).put("name", "Me"))
                .put(JSONObject().put("type", 5).put("name", "Deploy").put("sshKey", JSONObject().put("privateKey", sshPem))),
        ).toString()

        val res = KeyImport.read(json.toByteArray())
        assertEquals(2, res.entries.size)
        assertEquals(2, res.skippedItems)
        assertEquals(1, res.skippedTotp)
        assertEquals("Example", res.entries[0].name)
        assertEquals("login", res.entries[0].service)
        assertEquals(4, res.entries[0].fields.size) // url, user, pass, Org
        assertEquals("Deploy", res.entries[1].name)
        assertEquals(KeyKinds.SSH, res.entries[1].service)

        // Encrypted Bitwarden JSON gives exact guidance
        val enc = JSONObject().put("encrypted", true).put("items", JSONArray()).toString()
        val err = runCatching { KeyImport.read(enc.toByteArray()) }.exceptionOrNull()
        assertTrue(err is KeyError && err.message!!.contains("Export it again as .json"))
    }

    @Test fun onePassword1puxAndZipLimit() {
        val sshPem = SshKeys.create("1p-ssh")
        val exportData = JSONObject().put(
            "accounts",
            JSONArray().put(
                JSONObject().put(
                    "vaults",
                    JSONArray().put(
                        JSONObject().put(
                            "items",
                            JSONArray()
                                .put(
                                    JSONObject().put("categoryUuid", "001").put("state", "active")
                                        .put("overview", JSONObject().put("title", "Site").put("url", "https://site.test"))
                                        .put("details", JSONObject()
                                            .put("loginFields", JSONArray()
                                                .put(JSONObject().put("designation", "username").put("value", "bob"))
                                                .put(JSONObject().put("designation", "password").put("value", "pw-123456")))
                                            .put("sections", JSONArray().put(
                                                JSONObject().put("fields", JSONArray().put(
                                                    JSONObject().put("title", "OTP").put("value", JSONObject().put("totp", "otpauth://totp/x")),
                                                )),
                                            ))),
                                )
                                .put(JSONObject().put("categoryUuid", "002").put("state", "active").put("overview", JSONObject().put("title", "Card")))
                                .put(JSONObject().put("categoryUuid", "004").put("state", "active").put("overview", JSONObject().put("title", "ID")))
                                .put(
                                    JSONObject().put("categoryUuid", "114").put("state", "active")
                                        .put("overview", JSONObject().put("title", "Prod SSH"))
                                        .put("details", JSONObject().put("sections", JSONArray().put(
                                            JSONObject().put("fields", JSONArray().put(
                                                JSONObject().put("title", "private key").put("value", JSONObject().put("sshKey", JSONObject().put("privateKey", sshPem))),
                                            )),
                                        ))),
                                ),
                        ),
                    ),
                ),
            ),
        ).toString()

        val zipBytes = zipOf("export.data" to exportData.toByteArray())
        val res = KeyImport.read(zipBytes)
        assertEquals(2, res.entries.size)
        assertEquals(2, res.skippedItems)
        assertEquals(1, res.skippedTotp)
        assertEquals("Site", res.entries[0].name)
        assertEquals(KeyKinds.SSH, res.entries[1].service)
    }

    @Test fun csvDialects() {
        // Chrome / Google
        val chrome = "name,url,username,password,note\nGit,https://git.test,dev,secret-chrome,hi\n"
        val rChrome = KeyImport.read(chrome.toByteArray())
        assertEquals(1, rChrome.entries.size)
        assertEquals("Git", rChrome.entries[0].name)

        // Bitwarden CSV
        val bw = """
            folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp
            ,,login,App,,"env: prod",0,https://app.test,u,p-bw-123,TOTP123
            ,,card,MyCard,,,,,,,,
        """.trimIndent()
        val rBw = KeyImport.read(bw.toByteArray())
        assertEquals(1, rBw.entries.size)
        assertEquals(1, rBw.skippedItems)
        assertEquals(1, rBw.skippedTotp)

        // KeePassXC CSV
        val kpxc = "Group,Title,Username,Password,URL,Notes,TOTP\nRoot,KP,u,pw-kp,https://kp.test,,otpauth://totp/kp\n"
        val rKp = KeyImport.read(kpxc.toByteArray())
        assertEquals(1, rKp.entries.size)
        assertEquals(1, rKp.skippedTotp)

        // 1Password CSV with SSH key in notes
        val sshPem = SshKeys.create("csv-ssh")
        val oneP = "Title,Url,Username,Password,Notes,Type,otpauth\nMySSH,,,,\"$sshPem\",SSH Key,\nCard1,,,,,Credit Card,\n"
        val r1p = KeyImport.read(oneP.toByteArray())
        assertEquals(1, r1p.entries.size)
        assertEquals(KeyKinds.SSH, r1p.entries[0].service)
        assertEquals(1, r1p.skippedItems)

        // Proton Pass CSV
        val proton = "name,url,username,password,note,totp,type\nMail,https://mail.test,me,pw-proton,,SECRET,login\nAlias1,,,,,,alias\n"
        val rPr = KeyImport.read(proton.toByteArray())
        assertEquals(1, rPr.entries.size)
        assertEquals(1, rPr.skippedItems)
        assertEquals(1, rPr.skippedTotp)
    }

    @Test fun exportBitwardenRoundTrip() {
        val vault = KeyVault(File(tmp.root, "keys.json"), plainSealer)
        val sshPem = SshKeys.create("export-ssh")
        vault.put(KeyDraft("Web", "login", listOf(
            KeyField("Address", "LOGIN_URL", secret = false) to "https://web.test".toByteArray(),
            KeyField("User", "LOGIN_USER", secret = false) to "u1".toByteArray(),
            KeyField("Password", "LOGIN_PASSWORD", secret = true) to "p1-secret".toByteArray(),
        ), note = "my note"))
        vault.put(KeyDraft("Server", KeyKinds.SSH, listOf(KeyKinds.of(KeyKinds.SSH).fields[0] to sshPem.toByteArray())))
        vault.put(KeyDraft("Temp", KeyKinds.OTHER, listOf(KeyField("Key", "KEY") to "temp-val".toByteArray())), onlyNow = true)

        val exported = KeyImport.exportBitwarden(vault)
        val parsed = JSONObject(String(exported))
        assertFalse(parsed.getBoolean("encrypted"))
        assertEquals(2, parsed.getJSONArray("items").length()) // Temp excluded

        // Re-import into a fresh vault
        val imported = KeyImport.read(exported)
        assertEquals(2, imported.entries.size)
        val vault2 = KeyVault(File(tmp.root, "keys2.json"), plainSealer)
        imported.entries.forEach { vault2.put(it) }
        assertEquals(2, vault2.keys.value.size)
        // Re-putting the same entries does not double them
        imported.entries.forEach { vault2.put(it) }
        assertEquals(2, vault2.keys.value.size)
    }

    @Test fun loginWithSshGivesBothAndPassphraseSshStaysText() {
        val sshPem = SshKeys.create("combo-ssh")
        val lockedPem = "-----BEGIN ENCRYPTED " + "PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED " + "PRIVATE KEY-----\n"
        val json = JSONObject().put("encrypted", false).put(
            "items",
            org.json.JSONArray()
                .put(
                    JSONObject().put("type", 1).put("name", "Box")
                        .put("login", JSONObject().put("username", "root").put("password", "pw1"))
                        .put("fields", org.json.JSONArray().put(JSONObject().put("name", "SSH").put("value", sshPem).put("type", 1)))
                )
                .put(
                    JSONObject().put("type", 5).put("name", "Locked")
                        .put("sshKey", JSONObject().put("privateKey", lockedPem))
                )
        ).toString()

        val res = KeyImport.read(json.toByteArray())
        assertEquals(3, res.entries.size)
        val boxSsh = res.entries.single { it.name == "Box" && it.service == KeyKinds.SSH }
        assertTrue(boxSsh.fields.single().first.ssh)
        val boxLogin = res.entries.single { it.name == "Box" && it.service == "login" }
        assertEquals("root", String(boxLogin.fields.first { it.first.variable == "LOGIN_USER" }.second))
        assertEquals("pw1", String(boxLogin.fields.first { it.first.variable == "LOGIN_PASSWORD" }.second))

        val locked = res.entries.single { it.name == "Locked" }
        assertTrue(locked.service != KeyKinds.SSH)
        assertFalse(locked.fields.single().first.ssh)
        assertEquals(lockedPem.trim(), String(locked.fields.single().second))
    }

    @Test fun protonPassEmailFallbackAndPasswordSpacesPreserved() {
        val proton = "name,url,username,password,note,totp,type,email\nMail,https://mail.test,,\"  sp pw  \",,,login,me@proton.test\n"
        val rCsv = KeyImport.read(proton.toByteArray())
        assertEquals(1, rCsv.entries.size)
        val csvFields = rCsv.entries[0].fields.associate { it.first.variable to String(it.second) }
        assertEquals("me@proton.test", csvFields["LOGIN_USER"])
        assertEquals("  sp pw  ", csvFields["LOGIN_PASSWORD"])

        val bw = JSONObject().put("encrypted", false).put(
            "items",
            org.json.JSONArray().put(
                JSONObject().put("type", 1).put("name", "Spaced")
                    .put("login", JSONObject().put("username", "u").put("password", "  json pw  "))
                    .put("fields", org.json.JSONArray().put(JSONObject().put("name", "Tok").put("value", "  tok  ").put("type", 1)))
            )
        ).toString()
        val rJson = KeyImport.read(bw.toByteArray())
        assertEquals(1, rJson.entries.size)
        val jsonFields = rJson.entries[0].fields.associate { it.first.variable to String(it.second) }
        assertEquals("  json pw  ", jsonFields["LOGIN_PASSWORD"])
        assertEquals("  tok  ", jsonFields["TOK"])
    }

    @Test fun exportSshEntryWithExtraFields() {
        val vault = KeyVault(File(tmp.root, "keys-ssh-extra.json"), plainSealer)
        val sshPem = SshKeys.create("extra-ssh")
        vault.put(
            KeyDraft(
                "Prod",
                KeyKinds.SSH,
                listOf(
                    KeyKinds.of(KeyKinds.SSH).fields[0] to sshPem.toByteArray(),
                    KeyField("Host", "SSH_HOST", secret = false) to "prod.example.test".toByteArray(),
                ),
            )
        )
        val exported = KeyImport.exportBitwarden(vault)
        val item = JSONObject(String(exported)).getJSONArray("items").getJSONObject(0)
        assertEquals(5, item.getInt("type"))
        val extra = item.getJSONArray("fields")
        assertEquals(1, extra.length())
        assertEquals("Host", extra.getJSONObject(0).getString("name"))
        assertEquals("prod.example.test", extra.getJSONObject(0).getString("value"))

        val reimported = KeyImport.read(exported)
        assertEquals(2, reimported.entries.size)
        assertTrue(reimported.entries.any { it.service == KeyKinds.SSH })
        assertTrue(reimported.entries.any { it.fields.any { f -> String(f.second) == "prod.example.test" } })
    }

    @Test fun sshKeyStrippedFromFieldKeepsRestAndSecondKeyBecomesOwnEntry() {
        val ssh1 = SshKeys.create("key-one")
        val ssh2 = SshKeys.create("key-two")
        val json = JSONObject().put("encrypted", false).put(
            "items",
            JSONArray().put(
                JSONObject().put("type", 1).put("name", "Dual")
                    .put("login", JSONObject().put("username", "dev").put("password", "pw-keep\n$ssh1"))
                    .put("fields", JSONArray()
                        .put(JSONObject().put("name", "Mixed").put("value", "before\n${ssh1.trim()}\nafter").put("type", 1))
                        .put(JSONObject().put("name", "OnlyKey").put("value", "  $ssh1  ").put("type", 1))
                        .put(JSONObject().put("name", "Second").put("value", ssh2).put("type", 1))),
            ),
        ).toString()

        val res = KeyImport.read(json.toByteArray())
        assertEquals(3, res.entries.size)
        val sshEntries = res.entries.filter { it.service == KeyKinds.SSH }
        assertEquals(2, sshEntries.size)
        assertEquals(setOf(ssh1.trim(), ssh2.trim()), sshEntries.map { String(it.fields.single().second).trim() }.toSet())

        val login = res.entries.single { it.service == "login" }
        val fields = login.fields.associate { it.first.variable to String(it.second) }
        assertEquals("pw-keep", fields["LOGIN_PASSWORD"])
        assertEquals("before\n\nafter", fields["MIXED"])
        assertFalse("ONLYKEY" in fields)
        assertFalse("SECOND" in fields)
    }

    @Test fun kdbxMultipleSshAttachmentsAndSkippedAttachments() {
        val ssh1 = SshKeys.create("kdbx-one")
        val ssh2 = SshKeys.create("kdbx-two")
        val res = KeyImport.fromKdbx(
            listOf(
                KdbxEntry(
                    fields = mapOf("Title" to "Box", "UserName" to "ops", "Password" to "pw"),
                    attachments = listOf(
                        "id_ed25519" to ssh1.toByteArray(),
                        "id_backup" to ssh2.toByteArray(),
                        "photo.png" to byteArrayOf(0, 1, 2, 3),
                        "readme.txt" to "not a key".toByteArray(),
                    ),
                ),
            ),
        )
        assertEquals(3, res.entries.size)
        val sshEntries = res.entries.filter { it.service == KeyKinds.SSH }
        assertEquals(2, sshEntries.size)
        assertEquals(setOf(ssh1.trim(), ssh2.trim()), sshEntries.map { String(it.fields.single().second).trim() }.toSet())
        assertEquals(2, res.skippedAttachments)
        assertEquals("Left out 2 attachments.", res.skippedText())
        assertEquals("Left out 1 card or identity, 1 TOTP secret and 1 attachment.", ImportResult(emptyList(), 1, 1, 1).skippedText())
    }

    private fun zipOf(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
    }.toByteArray()
}
