package com.spizganed.mtty

import com.spizganed.mtty.keys.KeyError
import com.spizganed.mtty.keys.SshKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Keys that ssh-keygen makes, read by the app, and each signature proven by ssh-keygen and by the JDK. */
class SshKeysTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun run(vararg cmd: String, input: ByteArray = ByteArray(0)): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).directory(tmp.root).redirectErrorStream(true).start()
        p.outputStream.use { it.write(input) }
        return p.inputStream.readBytes().decodeToString().let { p.waitFor() to it }
    }

    @Before fun tools() = assumeTrue(listOf("/usr/bin/ssh-keygen", "/usr/bin/openssl").all { File(it).canExecute() })

    private fun make(name: String, vararg how: String): File {
        val (code, said) = run("ssh-keygen", "-q", "-N", "", "-C", "me@phone", "-f", name, *how)
        assertEquals(said, 0, code)
        return File(tmp.root, name)
    }

    private val message = "a message to sign".toByteArray()
    private fun strings(b: ByteArray) = SshKeys.Wire(b)

    /** The public key as the JDK reads it, from the .pub file: a check that shares no code with the app. */
    private fun jdk(pub: File, algorithm: String) = run("ssh-keygen", "-e", "-m", "PKCS8", "-f", pub.path).second.let { pem ->
        KeyFactory.getInstance(algorithm).generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(pem.lines().filter { "-----" !in it }.joinToString(""))))
    }

    /** [flags] to the algorithm name in the answer and the JDK name. */
    private fun proves(file: File, flags: Int, name: String, jdkName: String, algorithm: String, pub: File = File(file.path + ".pub")) {
        val key = SshKeys.parse(file.readText(), check = true)
        val line = pub.readText().trim().split(' ')
        assertEquals(line[0], key.type)
        assertEquals(line[1], Base64.getEncoder().encodeToString(key.blob))
        assertTrue(run("ssh-keygen", "-l", "-f", pub.path).second.contains(key.fingerprint + " "))
        // The whole answer of the agent (SSH_AGENT_SIGN_RESPONSE), as mttyd builds it: 14, then the blob as one string.
        val answer = byteArrayOf(14) + SshKeys.wire(key.sign(message, flags))
        assertEquals(answer.size - 5, ByteBuffer.wrap(answer, 1, 4).int)
        val r = strings(answer.copyOfRange(5, answer.size))
        assertEquals(name, r.text())
        val raw = r.string()
        assertThrows(IllegalArgumentException::class.java) { r.take(1) }
        val der = if (algorithm == "EC") strings(raw).let { s -> val a = s.number(); val b = s.number(); assertTrue(a.signum() > 0 && b.signum() > 0); derPair(a, b) } else raw
        if (algorithm == "RSA") assertEquals(File(file.path).let { (jdk(pub, "RSA") as java.security.interfaces.RSAPublicKey).modulus.bitLength() / 8 }, raw.size)
        assertTrue(Signature.getInstance(jdkName).run { initVerify(jdk(pub, algorithm)); update(message); verify(der) })
    }

    private fun derPair(a: BigInteger, b: BigInteger): ByteArray {
        fun part(tag: Int, d: ByteArray) = byteArrayOf(tag.toByte()) + (if (d.size > 127) byteArrayOf(0x81.toByte()) else ByteArray(0)) + d.size.toByte() + d
        return part(0x30, part(2, a.toByteArray()) + part(2, b.toByteArray()))
    }

    /** ssh-keygen itself takes the signature in the SSHSIG format. */
    private fun sshKeygenAgrees(file: File, flags: Int, pub: File = File(file.path + ".pub")) {
        val key = SshKeys.parse(file.readText())
        fun b(s: String) = s.toByteArray()
        val hash = MessageDigest.getInstance("SHA-512").digest(message)
        val signed = b("SSHSIG") + SshKeys.wire(b("file"), ByteArray(0), b("sha512"), hash)
        val sig = b("SSHSIG") + byteArrayOf(0, 0, 0, 1) + SshKeys.wire(key.blob, b("file"), ByteArray(0), b("sha512"), key.sign(signed, flags))
        File(tmp.root, "m.sig").writeText("-----BEGIN SSH SIGNATURE-----\n" + Base64.getMimeEncoder(70, b("\n")).encodeToString(sig) + "\n-----END SSH SIGNATURE-----\n")
        File(tmp.root, "allowed").writeText("me " + pub.readText())
        val (code, said) = run("ssh-keygen", "-Y", "verify", "-f", "allowed", "-I", "me", "-n", "file", "-s", "m.sig", input = message)
        assertEquals(said, 0, code)
    }

    private fun rsaProves(f: File, pub: File = File(f.path + ".pub")) {
        proves(f, 2, "rsa-sha2-256", "SHA256withRSA", "RSA", pub)
        proves(f, 4, "rsa-sha2-512", "SHA512withRSA", "RSA", pub)
        proves(f, 6, "rsa-sha2-512", "SHA512withRSA", "RSA", pub)
        sshKeygenAgrees(f, 4, pub)
    }

    @Test fun rsaInOpenSshAndPem() {
        val f = make("rsa", "-t", "rsa", "-b", "2048")
        assertEquals("me@phone", SshKeys.parse(f.readText()).comment)
        rsaProves(f)
        rsaProves(make("rsa1", "-t", "rsa", "-b", "2048", "-m", "PEM").also { assertTrue(it.readText().startsWith("-----BEGIN RSA PRIVATE KEY")) })
        rsaProves(make("rsa8", "-t", "rsa", "-b", "3072", "-m", "PKCS8").also { assertTrue(it.readText().startsWith("-----BEGIN PRIVATE KEY")) })
        // With no flag a server wants SHA-1: refused, not signed.
        assertThrows(KeyError::class.java) { SshKeys.parse(f.readText()).sign(message, 0) }
    }

    @Test fun ecdsaInOpenSshAndPem() {
        for ((bits, hash) in listOf("256" to "SHA256withECDSA", "384" to "SHA384withECDSA", "521" to "SHA512withECDSA")) for (format in listOf("RFC4716", "PEM", "PKCS8")) {
            val f = make("ec$bits$format", "-t", "ecdsa", "-b", bits, "-m", format)
            // Many signatures: r and s with a leading zero or a high bit must keep the SSH number format.
            repeat(8) { proves(f, 0, "ecdsa-sha2-nistp$bits", hash, "EC") }
            sshKeygenAgrees(f, 0)
        }
    }

    @Test fun ed25519InOpenSshAndPem() {
        val f = make("ed", "-t", "ed25519")
        edProves(f, File(f.path + ".pub"))
        // OpenSSL writes PKCS#8 with the seed alone. Its public key comes from OpenSSL too.
        assertEquals(0, run("openssl", "genpkey", "-algorithm", "ed25519", "-out", "ed8").first)
        val key = SshKeys.parse(File(tmp.root, "ed8").readText(), check = true)
        run("openssl", "pkey", "-in", "ed8", "-pubout", "-outform", "DER", "-out", "ed8.der")
        assertArrayEquals(File(tmp.root, "ed8.der").readBytes().takeLast(32).toByteArray(), key.blob.takeLast(32).toByteArray())
    }

    private fun edProves(f: File, pub: File) {
        val key = SshKeys.parse(f.readText(), check = true)
        assertEquals(pub.readText().trim().split(' ')[1], key.publicLine().split(' ')[1])
        val sig = key.sign(message, 0)
        val r = strings(sig)
        assertEquals("ssh-ed25519", r.text())
        val raw = r.string()
        assertEquals(64, raw.size)
        val x509 = byteArrayOf(0x30, 0x2a, 0x30, 5, 6, 3, 0x2b, 0x65, 0x70, 3, 0x21, 0) + key.blob.takeLast(32).toByteArray()
        assertTrue(Signature.getInstance("Ed25519").run { initVerify(KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(x509))); update(message); verify(raw) })
        sshKeygenAgrees(f, 0, pub)
    }

    @Test fun aNewKeyIsAnOpenSshFile() {
        for (comment in listOf("", "a", "phone", "a longer name")) {
            val f = File(tmp.root, "new${comment.length}").apply { writeText(SshKeys.create(comment)); setReadable(false, false); setReadable(true, true) }
            val (code, line) = run("ssh-keygen", "-y", "-f", f.path)
            assertEquals(line, 0, code)
            assertEquals(comment, SshKeys.parse(f.readText()).comment)
            edProves(f, File(tmp.root, "p").apply { writeText(line) })
        }
        assertFalse(SshKeys.create("a") == SshKeys.create("a"))
    }

    @Test fun aPassphraseIsRefusedWithTheWayOut() {
        for (format in listOf("RFC4716", "PEM", "PKCS8")) {
            val (code, said) = run("ssh-keygen", "-q", "-t", "rsa", "-b", "2048", "-m", format, "-N", "secret words", "-f", "locked$format")
            assertEquals(said, 0, code)
            val e = assertThrows(KeyError::class.java) { SshKeys.parse(File(tmp.root, "locked$format").readText(), check = true) }
            assertTrue(e.message!!, "ssh-keygen -p" in e.message!!)
        }
    }

    @Test fun brokenKeysGiveNoPartOfThemselves() {
        val text = make("ed", "-t", "ed25519").readText()
        val lines = text.lines()
        val broken = listOf("", "hello", lines.first() + "\n" + lines[1] + "\n" + lines.last { it.isNotBlank() }, text.replace(lines[2].take(12), "AAAAAAAAAAAA"), "-----BEGIN PRIVATE KEY-----\nMII=\n-----END PRIVATE KEY-----", "-----BEGIN DSA PRIVATE KEY-----\nMIIB\n-----END DSA PRIVATE KEY-----")
        for (b in broken) {
            val e = assertThrows(KeyError::class.java) { SshKeys.parse(b, check = true) }
            assertEquals(null, e.cause)
            assertFalse(lines[1].take(12) in e.message!!)
        }
        // The public part of another key.
        val a = make("ra", "-t", "ecdsa", "-m", "PEM").readText()
        val b = make("rb", "-t", "ecdsa", "-m", "PEM").readText()
        fun der(s: String) = Base64.getMimeDecoder().decode(s.lines().filter { "-----" !in it }.joinToString(""))
        val mixed = der(a).let { it.copyOf(it.size - 64) + der(b).takeLast(64) }
        assertThrows(KeyError::class.java) { SshKeys.parse("-----BEGIN EC PRIVATE KEY-----\n${Base64.getEncoder().encodeToString(mixed)}\n-----END EC PRIVATE KEY-----", check = true) }
    }
}
