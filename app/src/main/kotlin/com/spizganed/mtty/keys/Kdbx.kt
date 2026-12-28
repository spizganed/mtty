package com.spizganed.mtty.keys

import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.engines.Salsa20Engine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.EntityResolver

/** One entry read from a KeePass KDBX 3.1 or 4.x database. */
internal class KdbxEntry(
    val fields: Map<String, String>,
    val attachments: List<Pair<String, ByteArray>>,
)

/**
 * Reads KeePass KDBX 3.1 and 4.x files (password only; key files are not supported).
 * Supports Argon2d, Argon2id, and AES-KDF; AES-256-CBC and ChaCha20 outer ciphers;
 * Salsa20 and ChaCha20 inner streams; gzip compression; and block hash/HMAC checks.
 */
internal object Kdbx {
    private val MAGIC = byteArrayOf(0x03, 0xD9.toByte(), 0xA2.toByte(), 0x9A.toByte(), 0x67, 0xFB.toByte(), 0x4B, 0xB5.toByte())

    private val CIPHER_AES = bytes("31C1F2E6BF714350BE5805216AFC5AFF")
    private val CIPHER_CHACHA20 = bytes("D6038A2B8B6F4CB5A524339A31DBB59A")

    private val KDF_AES = bytes("C9D9F39A628A4460BF740D08C18A4FEA")
    private val KDF_AES_4 = bytes("7C02BB8279A74AC0927D114A00648238") // KeePassXC, the same steps
    private val KDF_ARGON2D = bytes("EF636DDF8C29444B91F7A9A403E30A0C")
    private val KDF_ARGON2ID = bytes("9E298B1956DB4773B23DFC3EC6F0A1E6")

    private val SALSA20_IV = byteArrayOf(0xE8.toByte(), 0x30, 0x09, 0x4B, 0x97.toByte(), 0x20, 0x5D, 0x2A)

    const val FILE_MAX = 64 * 1024 * 1024
    const val ARGON2_MEM_MAX = 256L * 1024 * 1024
    const val ENTRIES_MAX = 10_000
    private const val AES_ROUNDS_MAX = 50_000_000L
    private const val ARGON2_ITERS_MAX = 1000L
    private const val ARGON2_LANES_MAX = 64

    private const val WRONG_PW = "Wrong password, or this file uses a key file (not supported)."
    private const val BAD_FILE = "This KeePass file could not be read."

    fun isKdbx(data: ByteArray): Boolean = data.size >= MAGIC.size && MAGIC.indices.all { data[it] == MAGIC[it] }

    fun read(data: ByteArray, password: CharArray): List<KdbxEntry> {
        if (data.size > FILE_MAX) throw KeyError("This file is over 64 MB.")
        if (!isKdbx(data)) throw KeyError(BAD_FILE)
        val r = Reader(data)
        r.skip(8)
        r.u16() // minor
        val major = r.u16()
        if (major != 3 && major != 4) throw KeyError("This KeePass file version is not supported.")

        val fields = HashMap<Int, ByteArray>()
        while (true) {
            val id = r.u8()
            val len = if (major == 3) r.u16() else r.u32()
            val body = r.bytes(len)
            if (id == 0) break
            fields[id] = body
        }
        val headerEnd = r.pos
        val headerBytes = data.copyOfRange(0, headerEnd)

        val cipherId = fields[2] ?: throw KeyError(BAD_FILE)
        val compression = fields[3]?.let { leU32(it) } ?: 0
        if (compression != 0 && compression != 1) throw KeyError(BAD_FILE)
        val masterSeed = fields[4] ?: throw KeyError(BAD_FILE)
        val iv = fields[7] ?: throw KeyError(BAD_FILE)

        val pwBytes = String(password).toByteArray(Charsets.UTF_8)
        val composite = try {
            sha256(sha256(pwBytes))
        } finally {
            pwBytes.fill(0)
        }

        return if (major == 3) {
            readV3(data, headerEnd, fields, cipherId, compression, masterSeed, iv, composite)
        } else {
            readV4(data, headerEnd, headerBytes, fields, cipherId, compression, masterSeed, iv, composite)
        }
    }

    private fun readV3(
        data: ByteArray,
        payloadStart: Int,
        fields: Map<Int, ByteArray>,
        cipherId: ByteArray,
        compression: Int,
        masterSeed: ByteArray,
        iv: ByteArray,
        composite: ByteArray,
    ): List<KdbxEntry> {
        val seed = fields[5] ?: throw KeyError(BAD_FILE)
        val rounds = fields[6]?.let { leU64(it) } ?: throw KeyError(BAD_FILE)
        val startBytes = fields[9] ?: throw KeyError(BAD_FILE)
        val innerStreamId = fields[10]?.let { leU32(it) } ?: 0
        val innerStreamKey = fields[8] ?: ByteArray(0)

        val transformed = aesKdf(composite, seed, rounds)
        val masterKey = sha256(masterSeed + transformed)
        val decrypted = decryptOuter(cipherId, masterKey, iv, data.copyOfRange(payloadStart, data.size))
        if (decrypted.size < startBytes.size || !MessageDigest.isEqual(decrypted.copyOfRange(0, startBytes.size), startBytes)) {
            throw KeyError(WRONG_PW)
        }

        val blocks = readHashedBlocks(decrypted, startBytes.size)
        val xmlBytes = if (compression == 1) gunzipBounded(blocks) else blocks
        return parseXml(xmlBytes, innerStream(innerStreamId, innerStreamKey), emptyList())
    }

    private fun readV4(
        data: ByteArray,
        headerEnd: Int,
        headerBytes: ByteArray,
        fields: Map<Int, ByteArray>,
        cipherId: ByteArray,
        compression: Int,
        masterSeed: ByteArray,
        iv: ByteArray,
        composite: ByteArray,
    ): List<KdbxEntry> {
        val r = Reader(data, headerEnd)
        val headerSha = r.bytes(32)
        val headerHmac = r.bytes(32)
        if (!MessageDigest.isEqual(sha256(headerBytes), headerSha)) throw KeyError(BAD_FILE)

        val kdfRaw = fields[11] ?: throw KeyError(BAD_FILE)
        val kdf = parseVariantDict(kdfRaw)
        val transformed = deriveV4(composite, kdf)

        val masterKey = sha256(masterSeed + transformed)
        val hmacKeyBase = sha512(masterSeed + transformed + byteArrayOf(0x01))
        val headerHmacKey = sha512(leU64Bytes(-1L) + hmacKeyBase)
        if (!MessageDigest.isEqual(hmacSha256(headerHmacKey, headerBytes), headerHmac)) {
            throw KeyError(WRONG_PW)
        }

        val encrypted = readHmacBlocks(r, hmacKeyBase)
        val decrypted = decryptOuter(cipherId, masterKey, iv, encrypted)
        val plain = if (compression == 1) gunzipBounded(decrypted) else decrypted

        val ir = Reader(plain)
        var innerStreamId = 0
        var innerStreamKey = ByteArray(0)
        val binaries = ArrayList<ByteArray>()
        while (true) {
            val id = ir.u8()
            val len = ir.u32()
            val body = ir.bytes(len)
            when (id) {
                0 -> break
                1 -> innerStreamId = leU32(body)
                2 -> innerStreamKey = body
                3 -> if (body.isNotEmpty()) binaries += body.copyOfRange(1, body.size)
            }
        }
        val xmlBytes = plain.copyOfRange(ir.pos, plain.size)
        return parseXml(xmlBytes, innerStream(innerStreamId, innerStreamKey), binaries)
    }

    private fun deriveV4(composite: ByteArray, kdf: Map<String, Any>): ByteArray {
        val uuid = kdf["\$UUID"] as? ByteArray ?: throw KeyError(BAD_FILE)
        return when {
            uuid.contentEquals(KDF_AES) || uuid.contentEquals(KDF_AES_4) -> {
                val seed = kdf["S"] as? ByteArray ?: throw KeyError(BAD_FILE)
                val rounds = (kdf["R"] as? Number)?.toLong() ?: throw KeyError(BAD_FILE)
                aesKdf(composite, seed, rounds)
            }
            uuid.contentEquals(KDF_ARGON2D) || uuid.contentEquals(KDF_ARGON2ID) -> {
                val type = if (uuid.contentEquals(KDF_ARGON2D)) Argon2Parameters.ARGON2_d else Argon2Parameters.ARGON2_id
                val salt = kdf["S"] as? ByteArray ?: throw KeyError(BAD_FILE)
                val lanes = (kdf["P"] as? Number)?.toInt() ?: throw KeyError(BAD_FILE)
                val memoryBytes = (kdf["M"] as? Number)?.toLong() ?: throw KeyError(BAD_FILE)
                val iters = (kdf["I"] as? Number)?.toLong() ?: throw KeyError(BAD_FILE)
                val version = (kdf["V"] as? Number)?.toInt() ?: Argon2Parameters.ARGON2_VERSION_13
                if (memoryBytes < 8192L || memoryBytes > ARGON2_MEM_MAX) throw KeyError("This KeePass file asks for too much memory.")
                if (iters < 1L || iters > ARGON2_ITERS_MAX || lanes < 1 || lanes > ARGON2_LANES_MAX) throw KeyError(BAD_FILE)
                val b = Argon2Parameters.Builder(type)
                    .withSalt(salt)
                    .withParallelism(lanes)
                    .withMemoryAsKB((memoryBytes / 1024L).toInt())
                    .withIterations(iters.toInt())
                    .withVersion(version)
                (kdf["K"] as? ByteArray)?.takeIf { it.isNotEmpty() }?.let { b.withSecret(it) }
                (kdf["A"] as? ByteArray)?.takeIf { it.isNotEmpty() }?.let { b.withAdditional(it) }
                val gen = Argon2BytesGenerator()
                gen.init(b.build())
                ByteArray(32).also { gen.generateBytes(composite, it) }
            }
            else -> throw KeyError("This KeePass key derivation is not supported.")
        }
    }

    private fun aesKdf(composite: ByteArray, seed: ByteArray, rounds: Long): ByteArray {
        if (seed.size != 32 || rounds < 1L || rounds > AES_ROUNDS_MAX) throw KeyError(BAD_FILE)
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(seed, "AES"))
        val state = composite.copyOf()
        val out = ByteArray(32)
        for (i in 0 until rounds) {
            cipher.update(state, 0, 32, out, 0)
            System.arraycopy(out, 0, state, 0, 32)
        }
        return sha256(state)
    }

    private fun decryptOuter(cipherId: ByteArray, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray = try {
        when {
            cipherId.contentEquals(CIPHER_AES) -> {
                val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                c.doFinal(data)
            }
            cipherId.contentEquals(CIPHER_CHACHA20) -> {
                if (iv.size != 12) throw KeyError(BAD_FILE)
                val engine = ChaCha7539Engine()
                engine.init(false, ParametersWithIV(KeyParameter(key), iv))
                ByteArray(data.size).also { engine.processBytes(data, 0, data.size, it, 0) }
            }
            else -> throw KeyError("This KeePass cipher is not supported.")
        }
    } catch (e: KeyError) {
        throw e
    } catch (_: Exception) {
        throw KeyError(WRONG_PW)
    }

    private fun readHashedBlocks(data: ByteArray, offset: Int): ByteArray {
        val r = Reader(data, offset)
        val out = ByteArrayOutputStream()
        var index = 0
        while (true) {
            val id = r.u32()
            if (id != index++) throw KeyError(BAD_FILE)
            val hash = r.bytes(32)
            val size = r.u32()
            if (size == 0) {
                if (hash.any { it != 0.toByte() }) throw KeyError(BAD_FILE)
                break
            }
            if (out.size() + size > FILE_MAX) throw KeyError("This KeePass file is too large.")
            val block = r.bytes(size)
            if (!MessageDigest.isEqual(sha256(block), hash)) throw KeyError(BAD_FILE)
            out.write(block)
        }
        return out.toByteArray()
    }

    private fun readHmacBlocks(r: Reader, hmacKeyBase: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var index = 0L
        while (true) {
            val expected = r.bytes(32)
            val size = r.u32()
            if (out.size() + size > FILE_MAX) throw KeyError("This KeePass file is too large.")
            val block = r.bytes(size)
            val idxBytes = leU64Bytes(index)
            val blockKey = sha512(idxBytes + hmacKeyBase)
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(blockKey, "HmacSHA256")) }
            mac.update(idxBytes)
            mac.update(leU32Bytes(size))
            mac.update(block)
            if (!MessageDigest.isEqual(mac.doFinal(), expected)) throw KeyError(BAD_FILE)
            if (size == 0) break
            out.write(block)
            index++
        }
        return out.toByteArray()
    }

    private fun gunzipBounded(data: ByteArray): ByteArray = try {
        GZIPInputStream(ByteArrayInputStream(data)).use { readMax(it, FILE_MAX) }
    } catch (e: KeyError) {
        throw e
    } catch (_: Exception) {
        throw KeyError(BAD_FILE)
    }

    private fun readMax(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw KeyError("This KeePass file is too large.")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private class InnerCipher(private val decrypt: (ByteArray) -> ByteArray) {
        fun next(b64: String): String = String(nextBytes(b64), Charsets.UTF_8)
        fun nextBytes(b64: String): ByteArray = decrypt(try { Base64.getMimeDecoder().decode(b64.trim()) } catch (_: IllegalArgumentException) { throw KeyError(BAD_FILE) })
    }

    private fun innerStream(id: Int, key: ByteArray): InnerCipher = when (id) {
        0 -> InnerCipher { it }
        2 -> {
            val engine = Salsa20Engine()
            engine.init(false, ParametersWithIV(KeyParameter(sha256(key)), SALSA20_IV))
            InnerCipher { input -> ByteArray(input.size).also { engine.processBytes(input, 0, input.size, it, 0) } }
        }
        3 -> {
            val h = sha512(key)
            val engine = ChaCha7539Engine()
            engine.init(false, ParametersWithIV(KeyParameter(h.copyOfRange(0, 32)), h.copyOfRange(32, 44)))
            InnerCipher { input -> ByteArray(input.size).also { engine.processBytes(input, 0, input.size, it, 0) } }
        }
        else -> throw KeyError("This KeePass stream cipher is not supported.")
    }

    private val FORBIDDEN_XML = Regex("""<!(?:DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE)

    private fun parseXml(xmlBytes: ByteArray, cipher: InnerCipher, v4Binaries: List<ByteArray>): List<KdbxEntry> {
        // Reject DTD and external entities before DOM parsing (works identically on Android and JVM).
        val headCheck = String(xmlBytes, Charsets.UTF_8)
        if (FORBIDDEN_XML.containsMatchIn(headCheck)) throw KeyError(BAD_FILE)

        val doc = try {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = false
            f.isValidating = false
            f.isExpandEntityReferences = false
            listOf(
                XMLConstants.FEATURE_SECURE_PROCESSING to true,
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
            ).forEach { (feat, value) -> try { f.setFeature(feat, value) } catch (_: Exception) {} }
            f.newDocumentBuilder().apply {
                setEntityResolver(EntityResolver { _, _ -> throw KeyError(BAD_FILE) })
            }.parse(ByteArrayInputStream(xmlBytes))
        } catch (e: KeyError) {
            throw e
        } catch (_: Exception) {
            throw KeyError(BAD_FILE)
        }

        val root = doc.documentElement ?: throw KeyError(BAD_FILE)
        val meta = childElement(root, "Meta")
        val recycleEnabled = meta?.let { childText(it, "RecycleBinEnabled") }?.equals("true", ignoreCase = true) == true
        val recycleUuid = if (recycleEnabled) meta?.let { childText(it, "RecycleBinUUID") }?.trim().orEmpty() else ""

        // Build attachment map: ID string -> raw bytes (from KDBX 3 Meta/Binaries or KDBX 4 Inner Header).
        val binaries = HashMap<String, ByteArray>()
        v4Binaries.forEachIndexed { i, b -> binaries[i.toString()] = b }
        meta?.let { childElement(it, "Binaries") }?.let { bins ->
            for (el in childElements(bins, "Binary")) {
                val id = el.getAttribute("ID")
                if (id.isNotEmpty()) {
                    // It is part of the inner stream: without it each later password is wrong.
                    val raw = if (el.getAttribute("Protected").equals("True", ignoreCase = true)) cipher.nextBytes(el.textContent) else try { Base64.getMimeDecoder().decode(el.textContent.trim()) } catch (_: IllegalArgumentException) { throw KeyError(BAD_FILE) }
                    binaries[id] = if (el.getAttribute("Compressed").equals("True", ignoreCase = true)) gunzipBounded(raw) else raw
                }
            }
        }

        val entries = ArrayList<KdbxEntry>()
        val rootEl = childElement(root, "Root") ?: return emptyList()

        // Walk in document order so every Protected="True" value advances the inner stream cipher in order.
        fun walkGroup(group: Element, inTrash: Boolean) {
            val uuid = childText(group, "UUID").trim()
            val trash = inTrash || (recycleUuid.isNotEmpty() && uuid == recycleUuid)
            for (child in childElements(group)) {
                when (child.tagName) {
                    "Group" -> walkGroup(child, trash)
                    "Entry" -> {
                        val entry = readEntry(child, cipher, binaries)
                        if (!trash) {
                            if (entries.size >= ENTRIES_MAX) throw KeyError("This file has more than $ENTRIES_MAX entries.")
                            entries += entry
                        }
                    }
                }
            }
        }

        for (child in childElements(rootEl, "Group")) walkGroup(child, false)
        return entries
    }

    private fun readEntry(el: Element, cipher: InnerCipher, binaries: Map<String, ByteArray>): KdbxEntry {
        val fields = LinkedHashMap<String, String>()
        val attachments = ArrayList<Pair<String, ByteArray>>()
        for (child in childElements(el)) {
            when (child.tagName) {
                "String" -> {
                    val key = childText(child, "Key")
                    val valEl = childElement(child, "Value")
                    val value = if (valEl != null) {
                        if (valEl.getAttribute("Protected").equals("True", ignoreCase = true)) cipher.next(valEl.textContent)
                        else valEl.textContent
                    } else ""
                    if (key.isNotEmpty()) fields[key] = value
                }
                "Binary" -> {
                    val name = childText(child, "Key")
                    val ref = childElement(child, "Value")?.getAttribute("Ref").orEmpty()
                    val data = binaries[ref]
                    if (name.isNotEmpty() && data != null) attachments += name to data
                }
                "History" -> {
                    // Advance the inner stream cipher through history entries in document order, then discard them.
                    for (hist in childElements(child, "Entry")) readEntry(hist, cipher, binaries)
                }
            }
        }
        return KdbxEntry(fields, attachments)
    }

    private fun childElements(parent: Element, tag: String? = null): List<Element> {
        val list = ArrayList<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n is Element && (tag == null || n.tagName == tag)) list += n
        }
        return list
    }

    private fun childElement(parent: Element, tag: String): Element? = childElements(parent, tag).firstOrNull()
    private fun childText(parent: Element, tag: String): String = childElement(parent, tag)?.textContent.orEmpty()

    private fun parseVariantDict(data: ByteArray): Map<String, Any> {
        val r = Reader(data)
        val version = r.u16()
        if ((version and 0xFF00) != 0x0100) throw KeyError(BAD_FILE)
        val map = HashMap<String, Any>()
        while (true) {
            val type = r.u8()
            if (type == 0) break
            val keyLen = r.u32()
            val key = String(r.bytes(keyLen), Charsets.UTF_8)
            val valLen = r.u32()
            val raw = r.bytes(valLen)
            map[key] = when (type) {
                0x04 -> leU32(raw).toLong() and 0xFFFFFFFFL
                0x05 -> leU64(raw)
                0x08 -> raw.isNotEmpty() && raw[0] != 0.toByte()
                0x0C -> leU32(raw)
                0x0D -> leU64(raw)
                0x18 -> String(raw, Charsets.UTF_8)
                0x42 -> raw
                else -> raw
            }
        }
        return map
    }

    private class Reader(private val data: ByteArray, var pos: Int = 0) {
        private fun need(n: Int) { if (n < 0 || pos + n > data.size) throw KeyError(BAD_FILE) }
        fun skip(n: Int) { need(n); pos += n }
        fun u8(): Int { need(1); return data[pos++].toInt() and 0xFF }
        fun u16(): Int { need(2); val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8); pos += 2; return v }
        fun u32(): Int {
            need(4)
            val v = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.LITTLE_ENDIAN).int
            pos += 4
            if (v < 0) throw KeyError(BAD_FILE)
            return v
        }
        fun bytes(n: Int): ByteArray { need(n); return data.copyOfRange(pos, pos + n).also { pos += n } }
    }

    private fun leU32(b: ByteArray): Int = if (b.size < 4) throw KeyError(BAD_FILE) else ByteBuffer.wrap(b, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
    private fun leU64(b: ByteArray): Long = if (b.size < 8) throw KeyError(BAD_FILE) else ByteBuffer.wrap(b, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
    private fun leU32Bytes(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun leU64Bytes(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()

    private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    private fun sha512(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(b)
    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    private fun bytes(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
