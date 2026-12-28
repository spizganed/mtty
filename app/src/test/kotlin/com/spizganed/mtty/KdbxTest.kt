package com.spizganed.mtty

import com.spizganed.mtty.keys.Kdbx
import com.spizganed.mtty.keys.KeyError
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.engines.Salsa20Engine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class KdbxTest {
    private val magic = byteArrayOf(0x03, 0xD9.toByte(), 0xA2.toByte(), 0x9A.toByte(), 0x67, 0xFB.toByte(), 0x4B, 0xB5.toByte())
    private val cipherAes = hex("31C1F2E6BF714350BE5805216AFC5AFF")
    private val cipherChaCha = hex("D6038A2B8B6F4CB5A524339A31DBB59A")
    private val kdfArgon2d = hex("EF636DDF8C29444B91F7A9A403E30A0C")
    private val kdfArgon2id = hex("9E298B1956DB4773B23DFC3EC6F0A1E6")
    private val salsaIv = byteArrayOf(0xE8.toByte(), 0x30, 0x09, 0x4B, 0x97.toByte(), 0x20, 0x5D, 0x2A)

    @Test fun kdbx31AesSalsaGzipHistoryAndTrash() {
        val pw = "test-pass-31"
        val innerKey = ByteArray(32) { (it + 1).toByte() }
        val salsa = Salsa20Engine().apply { init(true, ParametersWithIV(KeyParameter(sha256(innerKey)), salsaIv)) }
        fun prot(s: String): String {
            val raw = s.toByteArray()
            val out = ByteArray(raw.size)
            salsa.processBytes(raw, 0, raw.size, out, 0)
            return Base64.getEncoder().encodeToString(out)
        }
        val p1 = prot("first-secret")
        val pHist = prot("old-secret-in-history")
        val pTrash = prot("trashed-secret")
        val p2 = prot("second-secret")
        val xml = """
            <KeePassFile>
              <Meta>
                <RecycleBinEnabled>True</RecycleBinEnabled>
                <RecycleBinUUID>TRASH-UUID</RecycleBinUUID>
                <Binaries><Binary ID="0" Compressed="True">${Base64.getEncoder().encodeToString(gzip("attach-bytes".toByteArray()))}</Binary></Binaries>
              </Meta>
              <Root>
                <Group><UUID>ROOT</UUID>
                  <Entry>
                    <String><Key>Title</Key><Value>One</Value></String>
                    <String><Key>UserName</Key><Value>alice</Value></String>
                    <String><Key>Password</Key><Value Protected="True">$p1</Value></String>
                    <Binary><Key>key.pem</Key><Value Ref="0"/></Binary>
                    <History><Entry><String><Key>Password</Key><Value Protected="True">$pHist</Value></String></Entry></History>
                  </Entry>
                  <Group><UUID>TRASH-UUID</UUID>
                    <Entry>
                      <String><Key>Title</Key><Value>Deleted</Value></String>
                      <String><Key>Password</Key><Value Protected="True">$pTrash</Value></String>
                    </Entry>
                  </Group>
                  <Entry>
                    <String><Key>Title</Key><Value>Two</Value></String>
                    <String><Key>Password</Key><Value Protected="True">$p2</Value></String>
                  </Entry>
                </Group>
              </Root>
            </KeePassFile>
        """.trimIndent()

        val file = buildKdbx31(pw, xml, innerKey, gzip = true)
        assertTrue(Kdbx.isKdbx(file))
        val entries = Kdbx.read(file, pw.toCharArray())
        assertEquals(2, entries.size)
        assertEquals("One", entries[0].fields["Title"])
        assertEquals("alice", entries[0].fields["UserName"])
        assertEquals("first-secret", entries[0].fields["Password"])
        assertEquals("key.pem", entries[0].attachments[0].first)
        assertEquals("attach-bytes", String(entries[0].attachments[0].second))
        assertEquals("Two", entries[1].fields["Title"])
        assertEquals("second-secret", entries[1].fields["Password"])

        // Wrong password mentions key file not supported
        val err = runCatching { Kdbx.read(file, "wrong".toCharArray()) }.exceptionOrNull()
        assertTrue(err is KeyError && err.message!!.contains("key file"))
    }

    @Test fun kdbx4Argon2dAesAndChaChaInner() {
        val pw = "test-pass-4d"
        val innerKey = ByteArray(64) { (it + 7).toByte() }
        val h = sha512(innerKey)
        val chacha = ChaCha7539Engine().apply { init(true, ParametersWithIV(KeyParameter(h.copyOfRange(0, 32)), h.copyOfRange(32, 44))) }
        fun prot(s: String): String {
            val raw = s.toByteArray()
            val out = ByteArray(raw.size)
            chacha.processBytes(raw, 0, raw.size, out, 0)
            return Base64.getEncoder().encodeToString(out)
        }
        val xml = """
            <KeePassFile><Meta/><Root><Group><UUID>R</UUID>
              <Entry>
                <String><Key>Title</Key><Value>FourD</Value></String>
                <String><Key>Password</Key><Value Protected="True">${prot("secret-4d")}</Value></String>
                <Binary><Key>id.key</Key><Value Ref="0"/></Binary>
              </Entry>
            </Group></Root></KeePassFile>
        """.trimIndent()

        val file = buildKdbx4(pw, xml, innerKey, argon2Id = false, outerChaCha = false, gzip = true, attachments = listOf("bin-data".toByteArray()))
        val entries = Kdbx.read(file, pw.toCharArray())
        assertEquals(1, entries.size)
        assertEquals("FourD", entries[0].fields["Title"])
        assertEquals("secret-4d", entries[0].fields["Password"])
        assertEquals("bin-data", String(entries[0].attachments[0].second))

        // Tampered block HMAC fails
        val tampered = file.copyOf()
        tampered[tampered.size - 5] = (tampered[tampered.size - 5].toInt() xor 0xFF).toByte()
        assertThrowsKeyError { Kdbx.read(tampered, pw.toCharArray()) }
    }

    @Test fun kdbx4Argon2idChaChaOuter() {
        val pw = "test-pass-4id"
        val innerKey = ByteArray(64) { (it + 19).toByte() }
        val h = sha512(innerKey)
        val chacha = ChaCha7539Engine().apply { init(true, ParametersWithIV(KeyParameter(h.copyOfRange(0, 32)), h.copyOfRange(32, 44))) }
        fun prot(s: String): String {
            val raw = s.toByteArray()
            val out = ByteArray(raw.size)
            chacha.processBytes(raw, 0, raw.size, out, 0)
            return Base64.getEncoder().encodeToString(out)
        }
        val xml = """
            <KeePassFile><Meta/><Root><Group><UUID>R</UUID>
              <Entry>
                <String><Key>Title</Key><Value>ChaCha</Value></String>
                <String><Key>Password</Key><Value Protected="True">${prot("chacha-secret")}</Value></String>
              </Entry>
            </Group></Root></KeePassFile>
        """.trimIndent()

        val file = buildKdbx4(pw, xml, innerKey, argon2Id = true, outerChaCha = true, gzip = false)
        val entries = Kdbx.read(file, pw.toCharArray())
        assertEquals(1, entries.size)
        assertEquals("chacha-secret", entries[0].fields["Password"])
    }

    @Test fun rejectsArgon2OverMemoryLimitAndXxe() {
        // Argon2 memory > 256 MB
        val hugeMem = buildKdbx4("pw", "<KeePassFile><Meta/><Root/></KeePassFile>", ByteArray(64), argon2Id = true, outerChaCha = false, gzip = false, memoryBytes = 300L * 1024 * 1024, skipKdf = true)
        assertThrowsKeyError { Kdbx.read(hugeMem, "pw".toCharArray()) }

        // XML with DOCTYPE / ENTITY
        val xxeXml = """<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><KeePassFile><Meta/><Root/></KeePassFile>"""
        val xxeFile = buildKdbx4("pw", xxeXml, ByteArray(64), argon2Id = true, outerChaCha = false, gzip = false)
        assertThrowsKeyError { Kdbx.read(xxeFile, "pw".toCharArray()) }
    }

    @Test fun kdbx4KeePassXcAesKdfId() {
        val pw = "xc-aes-pass"
        val innerKey = ByteArray(64) { (it + 7).toByte() }
        val kdfAes4 = hex("7C02BB8279A74AC0927D114A00648238")
        val masterSeed = ByteArray(32) { 0x51 }
        val seed = ByteArray(32) { 0x62 }
        val iv = ByteArray(16) { 0x73 }
        val rounds = 10L

        val vd = ByteArrayOutputStream()
        vd.write(u16(0x0100))
        fun vEntry(type: Int, k: String, v: ByteArray) {
            vd.write(type)
            val kb = k.toByteArray()
            vd.write(u32(kb.size)); vd.write(kb)
            vd.write(u32(v.size)); vd.write(v)
        }
        vEntry(0x42, "\$UUID", kdfAes4)
        vEntry(0x42, "S", seed)
        vEntry(0x05, "R", u64(rounds))
        vd.write(0)

        val header = ByteArrayOutputStream()
        header.write(magic)
        header.write(u16(0))
        header.write(u16(4))
        fun field(id: Int, data: ByteArray) { header.write(id); header.write(u32(data.size)); header.write(data) }
        field(2, cipherAes)
        field(3, u32(0))
        field(4, masterSeed)
        field(7, iv)
        field(11, vd.toByteArray())
        field(0, byteArrayOf(0x0D, 0x0A, 0x0D, 0x0A))
        val headerBytes = header.toByteArray()

        val composite = sha256(sha256(pw.toByteArray()))
        val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(seed, "AES")) }
        var st = composite.copyOf()
        val tmp = ByteArray(32)
        repeat(rounds.toInt()) { aes.update(st, 0, 32, tmp, 0); st = tmp.copyOf() }
        val transformed = sha256(st)

        val masterKey = sha256(masterSeed + transformed)
        val hmacBase = sha512(masterSeed + transformed + byteArrayOf(0x01))
        val headerHmacKey = sha512(u64(-1L) + hmacBase)

        val h = sha512(innerKey)
        val cc = ChaCha7539Engine().apply { init(true, ParametersWithIV(KeyParameter(h.copyOfRange(0, 32)), h.copyOfRange(32, 44))) }
        val pwRaw = "xc-secret".toByteArray()
        val pwEnc = ByteArray(pwRaw.size).also { cc.processBytes(pwRaw, 0, pwRaw.size, it, 0) }
        val xml = """<KeePassFile><Meta/><Root><Group><Entry>
            <String><Key>Title</Key><Value>XC</Value></String>
            <String><Key>Password</Key><Value Protected="True">${Base64.getEncoder().encodeToString(pwEnc)}</Value></String>
        </Entry></Group></Root></KeePassFile>"""

        val inner = ByteArrayOutputStream()
        fun iField(id: Int, data: ByteArray) { inner.write(id); inner.write(u32(data.size)); inner.write(data) }
        iField(1, u32(3))
        iField(2, innerKey)
        iField(0, ByteArray(0))
        inner.write(xml.toByteArray())

        val encrypted = Cipher.getInstance("AES/CBC/PKCS5Padding")
            .apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv)) }
            .doFinal(inner.toByteArray())

        val out = ByteArrayOutputStream()
        out.write(headerBytes)
        out.write(sha256(headerBytes))
        out.write(hmacSha256(headerHmacKey, headerBytes))
        fun writeBlock(index: Long, data: ByteArray) {
            val idx = u64(index)
            val key = sha512(idx + hmacBase)
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
            mac.update(idx); mac.update(u32(data.size)); mac.update(data)
            out.write(mac.doFinal()); out.write(u32(data.size)); out.write(data)
        }
        writeBlock(0L, encrypted)
        writeBlock(1L, ByteArray(0))

        val entries = Kdbx.read(out.toByteArray(), pw.toCharArray())
        assertEquals(1, entries.size)
        assertEquals("XC", entries[0].fields["Title"])
        assertEquals("xc-secret", entries[0].fields["Password"])
    }

    @Test fun kdbx31ProtectedBinaryInMetaBeforeProtectedPasswords() {
        val pw = "prot-bin-31"
        val innerKey = ByteArray(32) { (it + 9).toByte() }
        val salsa = Salsa20Engine().apply { init(true, ParametersWithIV(KeyParameter(sha256(innerKey)), salsaIv)) }
        fun protBytes(raw: ByteArray): String {
            val out = ByteArray(raw.size)
            salsa.processBytes(raw, 0, raw.size, out, 0)
            return Base64.getEncoder().encodeToString(out)
        }
        val binEnc = protBytes("secret-binary-content".toByteArray())
        val pwEnc = protBytes("after-binary-secret".toByteArray())
        val xml = """
            <KeePassFile>
              <Meta>
                <Binaries><Binary ID="0" Protected="True">$binEnc</Binary></Binaries>
              </Meta>
              <Root>
                <Group><UUID>ROOT</UUID>
                  <Entry>
                    <String><Key>Title</Key><Value>WithBin</Value></String>
                    <String><Key>Password</Key><Value Protected="True">$pwEnc</Value></String>
                    <Binary><Key>secret.bin</Key><Value Ref="0"/></Binary>
                  </Entry>
                </Group>
              </Root>
            </KeePassFile>
        """.trimIndent()

        val entries = Kdbx.read(buildKdbx31(pw, xml, innerKey, gzip = false), pw.toCharArray())
        assertEquals(1, entries.size)
        assertEquals("after-binary-secret", entries[0].fields["Password"])
        assertEquals("secret-binary-content", String(entries[0].attachments.single().second))
    }

    private fun buildKdbx31(pw: String, xml: String, innerKey: ByteArray, gzip: Boolean): ByteArray {
        val masterSeed = ByteArray(32) { 0x11 }
        val transformSeed = ByteArray(32) { 0x22 }
        val iv = ByteArray(16) { 0x33 }
        val startBytes = ByteArray(32) { 0x44 }
        val rounds = 10L

        val out = ByteArrayOutputStream()
        out.write(magic)
        out.write(u16(1))
        out.write(u16(3))
        fun field(id: Int, data: ByteArray) { out.write(id); out.write(u16(data.size)); out.write(data) }
        field(2, cipherAes)
        field(3, u32(if (gzip) 1 else 0))
        field(4, masterSeed)
        field(5, transformSeed)
        field(6, u64(rounds))
        field(7, iv)
        field(8, innerKey)
        field(9, startBytes)
        field(10, u32(2)) // Salsa20
        field(0, byteArrayOf(0x0D, 0x0A, 0x0D, 0x0A))

        val composite = sha256(sha256(pw.toByteArray()))
        val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(transformSeed, "AES")) }
        var st = composite.copyOf()
        val tmp = ByteArray(32)
        repeat(rounds.toInt()) { aes.update(st, 0, 32, tmp, 0); st = tmp.copyOf() }
        val masterKey = sha256(masterSeed + sha256(st))

        val payloadXml = if (gzip) gzip(xml.toByteArray()) else xml.toByteArray()
        val blocks = ByteArrayOutputStream()
        blocks.write(startBytes)
        blocks.write(u32(0))
        blocks.write(sha256(payloadXml))
        blocks.write(u32(payloadXml.size))
        blocks.write(payloadXml)
        blocks.write(u32(1))
        blocks.write(ByteArray(32))
        blocks.write(u32(0))

        val c = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv)) }
        out.write(c.doFinal(blocks.toByteArray()))
        return out.toByteArray()
    }

    private fun buildKdbx4(
        pw: String,
        xml: String,
        innerKey: ByteArray,
        argon2Id: Boolean,
        outerChaCha: Boolean,
        gzip: Boolean,
        attachments: List<ByteArray> = emptyList(),
        memoryBytes: Long = 64L * 1024,
        skipKdf: Boolean = false,
    ): ByteArray {
        val masterSeed = ByteArray(32) { 0x55 }
        val salt = ByteArray(32) { 0x66 }
        val iv = ByteArray(if (outerChaCha) 12 else 16) { 0x77 }

        val vd = ByteArrayOutputStream()
        vd.write(u16(0x0100))
        fun vEntry(type: Int, k: String, v: ByteArray) {
            vd.write(type)
            val kb = k.toByteArray()
            vd.write(u32(kb.size)); vd.write(kb)
            vd.write(u32(v.size)); vd.write(v)
        }
        vEntry(0x42, "\$UUID", if (argon2Id) kdfArgon2id else kdfArgon2d)
        vEntry(0x42, "S", salt)
        vEntry(0x04, "P", u32(1))
        vEntry(0x05, "M", u64(memoryBytes))
        vEntry(0x05, "I", u64(2))
        vEntry(0x04, "V", u32(0x13))
        vd.write(0)

        val header = ByteArrayOutputStream()
        header.write(magic)
        header.write(u16(0))
        header.write(u16(4))
        fun field(id: Int, data: ByteArray) { header.write(id); header.write(u32(data.size)); header.write(data) }
        field(2, if (outerChaCha) cipherChaCha else cipherAes)
        field(3, u32(if (gzip) 1 else 0))
        field(4, masterSeed)
        field(7, iv)
        field(11, vd.toByteArray())
        field(0, byteArrayOf(0x0D, 0x0A, 0x0D, 0x0A))
        val headerBytes = header.toByteArray()

        val composite = sha256(sha256(pw.toByteArray()))
        val transformed = if (skipKdf) ByteArray(32) else {
            val params = Argon2Parameters.Builder(if (argon2Id) Argon2Parameters.ARGON2_id else Argon2Parameters.ARGON2_d)
                .withSalt(salt).withParallelism(1).withMemoryAsKB((memoryBytes / 1024).toInt()).withIterations(2).withVersion(0x13).build()
            ByteArray(32).also { Argon2BytesGenerator().apply { init(params) }.generateBytes(composite, it) }
        }
        val masterKey = sha256(masterSeed + transformed)
        val hmacBase = sha512(masterSeed + transformed + byteArrayOf(0x01))
        val headerHmacKey = sha512(u64(-1L) + hmacBase)

        val inner = ByteArrayOutputStream()
        fun iField(id: Int, data: ByteArray) { inner.write(id); inner.write(u32(data.size)); inner.write(data) }
        iField(1, u32(3)) // ChaCha20
        iField(2, innerKey)
        attachments.forEach { iField(3, byteArrayOf(0) + it) }
        iField(0, ByteArray(0))
        inner.write(xml.toByteArray())

        val plain = if (gzip) gzip(inner.toByteArray()) else inner.toByteArray()
        val encrypted = if (outerChaCha) {
            val eng = ChaCha7539Engine().apply { init(true, ParametersWithIV(KeyParameter(masterKey), iv)) }
            ByteArray(plain.size).also { eng.processBytes(plain, 0, plain.size, it, 0) }
        } else {
            Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv)) }.doFinal(plain)
        }

        val out = ByteArrayOutputStream()
        out.write(headerBytes)
        out.write(sha256(headerBytes))
        out.write(hmacSha256(headerHmacKey, headerBytes))

        fun writeHmacBlock(index: Long, data: ByteArray) {
            val idx = u64(index)
            val key = sha512(idx + hmacBase)
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
            mac.update(idx); mac.update(u32(data.size)); mac.update(data)
            out.write(mac.doFinal())
            out.write(u32(data.size))
            out.write(data)
        }
        writeHmacBlock(0L, encrypted)
        writeHmacBlock(1L, ByteArray(0))
        return out.toByteArray()
    }

    private fun assertThrowsKeyError(block: () -> Unit) {
        try { block(); fail("expected KeyError") } catch (_: KeyError) {}
    }

    private fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
    private fun u32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun u64(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun sha512(b: ByteArray) = MessageDigest.getInstance("SHA-512").digest(b)
    private fun hmacSha256(k: ByteArray, d: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k, "HmacSHA256")) }.doFinal(d)
    private fun gzip(b: ByteArray) = ByteArrayOutputStream().also { GZIPOutputStream(it).use { g -> g.write(b) } }.toByteArray()
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
