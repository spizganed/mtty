package com.spizganed.mtty

import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyKinds
import com.spizganed.mtty.keys.KeyReader
import com.spizganed.mtty.keys.SshKeys
import com.spizganed.mtty.keys.variableProblem
import com.spizganed.mtty.ui.kit.KeyForm
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The table of kinds, and what a paste or a file becomes. Values that look like keys are built here: the commit hook takes none. */
class KeyReaderTest {
    private val letters = "aB3dE5fG7hJ9kL2mN4pQ6rS8tU1vW3xY5zA7bC9dE2fG4hJ6kL8mN1pQ3rS5t"
    private val github = "gh" + "p_" + letters.take(36)
    private fun KeyDraft.map() = fields.filter { it.second.isNotEmpty() }.associate { it.first.variable to String(it.second) }
    private fun file(name: String, text: String, names: List<String> = emptyList()) = KeyReader.file(text.toByteArray(), name, names)

    @Test fun eachKindOfTheTableIsValid() {
        assertEquals(KeyKinds.all.size, KeyKinds.all.map { it.id }.toSet().size)
        assertEquals(KeyKinds.all.size, KeyKinds.all.map { it.title.lowercase() }.toSet().size)
        for (k in KeyKinds.all) {
            assertTrue(k.id, k.fields.isNotEmpty() && k.fields.any { it.secret } && k.fields.all { it.label.isNotBlank() && it.label.length <= 40 })
            assertTrue(k.id, k.fields.all { it.ssh || variableProblem(it.variable) == null })
            assertEquals(k.id, k.fields.size, k.fields.map { it.variable }.toSet().size)
            // Its own fields lead back to it.
            if (k.id != KeyKinds.OTHER) assertEquals(k.id, KeyKinds.by(k.fields.map { it.variable })?.id)
        }
        assertEquals("github", KeyKinds.named(" GitHub ")!!.id)
    }

    @Test fun eachKindHasAnExistingIconAndUniqueName() {
        val file = listOf(File("src/main/assets/brands.json"), File("app/src/main/assets/brands.json")).first(File::isFile)
        val brands = JSONObject(file.readText())
        assertEquals(KeyKinds.all.size, KeyKinds.all.map { it.title.lowercase() }.toSet().size)
        for (k in KeyKinds.all) {
            assertTrue("${k.id}: blank icon", k.icon.isNotBlank())
            val inBrands = brands.has(k.icon)
            assertTrue("${k.id}: unknown icon '${k.icon}'", inBrands || k.icon in KeyKinds.GENERAL_ICONS)
            if (inBrands) assertTrue("${k.id}: empty brand path", brands.getJSONObject(k.icon).getString("path").isNotBlank())
        }
        val cf = KeyKinds.of("cloudflare")
        assertTrue("worker search must find cloudflare", listOf(cf.title, cf.words).any { it.contains("worker", ignoreCase = true) })
    }

    @Test fun aTokenKnowsItsService() {
        val d = KeyReader.paste(" $github\n")!!
        assertEquals("github", d.service); assertEquals("GitHub token", d.name); assertEquals(mapOf("GITHUB_TOKEN" to github), d.map())
        for (text in listOf("hello world, how are you", "my password", "https://example.com/a?b=c", "see $github here", "QUJDRA==", "")) assertNull(text, KeyReader.paste(text))
    }

    @Test fun anEnvBlockBecomesFields() {
        val text = """
            # settings
            export API_TOKEN="a \"b\" \${'$'}5\nend"
            DB_USER=bob # the user
            DB_PASSWORD='its # not a comment'
            EMPTY_ONE=
            LONG_TEXT="first
            second"
            DATABASE_URL=postgres://bob:pw@host/db
        """.trimIndent()
        val d = KeyReader.paste(text)!!
        assertEquals(mapOf("API_TOKEN" to "a \"b\" \$5\nend", "DB_USER" to "bob", "DB_PASSWORD" to "its # not a comment", "LONG_TEXT" to "first\nsecond", "DATABASE_URL" to "postgres://bob:pw@host/db"), d.map())
        assertEquals(listOf("DB_USER"), d.fields.filter { !it.first.secret }.map { it.first.variable })
        assertEquals("aws", KeyReader.paste("AWS_ACCESS_KEY_ID=abc\nAWS_SECRET_ACCESS_KEY=def")!!.service)
        // A path is not the file.
        assertEquals("other", KeyReader.paste("KUBECONFIG_KEY=/root/x\nKUBECONFIG=/root/y")!!.service)
        // A shell profile: only the names of the scan, and no command.
        val profile = file(".bashrc", "alias a=b\nif true; then\nexport MY_TOKEN=abc\nexport OTHER_TOKEN=x\nexport RUN_TOKEN=\$(cat x)\nfi\n", listOf("MY_TOKEN", "RUN_TOKEN")).single()
        assertEquals(mapOf("MY_TOKEN" to "abc"), profile.map())
        assertEquals("MY_TOKEN", profile.name)
    }

    @Test fun filesFillTheForm() {
        val account = JSONObject().put("type", "service_account").put("project_id", "shop").put("private_key", "x").toString()
        for (d in listOf(KeyReader.paste(account)!!, file("shop-1.json", account).single())) assertEquals("google-service" to "shop", d.service to d.name)
        val bytes = byteArrayOf(-2, -19, 0, 1)
        val store = KeyReader.file(bytes, "release.jks").single()
        assertEquals("signing" to "release", store.service to store.name)
        assertArrayEquals(bytes, store.fields[0].second); assertEquals("release.jks", store.fields[0].first.file)
        assertEquals("certificate", KeyReader.file(bytes, "a.p12").single().service)
        assertEquals("ABC123", file("AuthKey_ABC123.p8", "x").single().map()["APPLE_KEY_ID"])
        assertEquals("wireguard", file("wg0.conf", "[Interface]\nPrivateKey = x\n[Peer]\n").single().service)
        assertEquals("kubernetes", file("config", "apiVersion: v1\nkind: Config\nclusters: []\n").single().service)
        assertEquals("file", KeyReader.file(bytes, "what").single().service)
        val ssh = SshKeys.create("me@phone")
        for (d in listOf(KeyReader.paste(ssh)!!, file("id_ed25519", ssh).single())) { assertEquals("ssh" to "me@phone", d.service to d.name); assertNotNull(SshKeys.parse(d.map().getValue("ssh"))) }
    }

    @Test fun theLoginFilesOfOtherTools() {
        val got = file(".git-credentials", "https://bob:$github@github.com\nhttps://a%40b:p%2Bw+x@git.example.com/\nnonsense\n")
        assertEquals(listOf("github", "login"), got.map { it.service })
        assertEquals(mapOf("LOGIN_URL" to "https://git.example.com", "LOGIN_USER" to "a@b", "LOGIN_PASSWORD" to "p+w+x"), got[1].map())
        assertEquals(listOf("api.example.com", "b.example.com"), file(".netrc", "machine api.example.com login bob password pw\n# x\nmachine b.example.com\n  login c\n  password d\n").map { it.name })
        val aws = file("credentials", "[default]\naws_access_key_id = a\naws_secret_access_key = b\n\n[work]\naws_access_key_id=c\naws_secret_access_key=d\nregion=eu-1\n")
        assertEquals(listOf("AWS", "AWS work"), aws.map { it.name })
        assertEquals(mapOf("AWS_ACCESS_KEY_ID" to "c", "AWS_SECRET_ACCESS_KEY" to "d", "AWS_REGION" to "eu-1"), aws[1].map())
        assertEquals("github", file("hosts.yml", "github.com:\n    user: bob\n    oauth_token: $github\n").single().service)
    }

    @Test fun aPasteFillsAnEmptyForm() {
        val form = KeyForm(KeyReader.form(KeyKinds.other))
        form.type(form.fields[0], github)
        assertEquals("github" to "GitHub token", form.service to form.name)
        assertEquals(github, String(form.draft().fields.single().second))
        // A kind that the user picked stays, and so does a form with a value.
        val stripe = KeyForm(KeyReader.form(KeyKinds.of("stripe")))
        stripe.type(stripe.fields[0], github); assertEquals("stripe", stripe.service); assertEquals(github, stripe.fields[0].text)
        val file = KeyForm(KeyReader.form(KeyKinds.of("file")))
        file.pick(file.fields[0], "app.jks", byteArrayOf(0, 1)); assertEquals("signing", file.service)
        assertEquals("KEY_ALIAS", file.fields[1].variable)
    }
}
