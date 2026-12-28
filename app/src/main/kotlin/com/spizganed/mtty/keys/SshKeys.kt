package com.spizganed.mtty.keys

import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.io.IOException
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.security.spec.RSAPrivateCrtKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** An error of the keys whose text the user or the agent can see. It never holds a part of a secret, and it has no cause: a parser puts its input into its message. */
class KeyError(message: String) : IOException(message)

/** A private key that signs for the SSH agent. [blob]: the public key as SSH sends it. */
class SshKey internal constructor(val type: String, val blob: ByteArray, val comment: String, private val signer: (ByteArray, Int) -> ByteArray) {
    val fingerprint: String get() = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))

    /** The line for authorized_keys and GitHub. */
    fun publicLine(comment: String = this.comment) = "$type ${Base64.getEncoder().encodeToString(blob)} $comment".trim()

    /** The signature blob of the SSH agent answer: string algorithm, string signature. [flags]: 2 asks RSA for SHA-256, 4 for SHA-512. */
    fun sign(data: ByteArray, flags: Int): ByteArray = signer(data, flags)
}

/**
 * Reads private keys (OpenSSH and PEM: PKCS#1, SEC1, PKCS#8) with no passphrase, and makes Ed25519 ones. RSA and ECDSA sign with the
 * platform. Android signs Ed25519 only from Android 13 on, so that comes from BouncyCastle.
 */
object SshKeys {
    private const val UNREADABLE = "This is not a private key that mtty can read."
    private const val LOCKED = "This key has a passphrase. Take it off a copy first: ssh-keygen -p -N \"\" -f <file>"
    private const val MAGIC = "openssh-key-v1\u0000"
    private const val SHA256 = 2
    private const val SHA512 = 4
    private const val MAX_RSA_BITS = 16384

    private class Curve(val ssh: String, val jca: String, val hash: String, val oid: String)
    private val CURVES = listOf(
        Curve("nistp256", "secp256r1", "SHA256withECDSA", "2a8648ce3d030107"),
        Curve("nistp384", "secp384r1", "SHA384withECDSA", "2b81040022"),
        Curve("nistp521", "secp521r1", "SHA512withECDSA", "2b81040023"),
    )
    private const val OID_RSA = "2a864886f70d010101"
    private const val OID_EC = "2a8648ce3d0201"
    private const val OID_ED25519 = "2b6570"

    private val BLOCK = Regex("""-----BEGIN ((?:[A-Z0-9]+ )*)PRIVATE KEY-----([\s\S]*?)-----END \1PRIVATE KEY-----""")

    /** The first private key block in [text], or null. */
    internal fun block(text: String): String? = BLOCK.find(text)?.value

    /** Every private key block in [text], in order. */
    internal fun blocks(text: String): List<String> = BLOCK.findAll(text).map { it.value }.toList()

    /** Reads the key in [text]. [check] proves that its public and private part belong together: for an import. */
    fun parse(text: String, check: Boolean = false): SshKey = try {
        val m = BLOCK.find(text) ?: throw KeyError(UNREADABLE)
        val body = m.groupValues[2]
        if ("Proc-Type:" in body || m.groupValues[1] == "ENCRYPTED ") throw KeyError(LOCKED)
        val raw = Base64.getMimeDecoder().decode(body.trim())
        when (m.groupValues[1]) {
            "OPENSSH " -> openSsh(raw, check)
            "RSA " -> pkcs1(raw, check)
            "EC " -> sec1(raw, null, check)
            "" -> pkcs8(raw, check)
            else -> throw KeyError("mtty takes RSA, ECDSA and Ed25519 keys.")
        }
    } catch (e: KeyError) { throw e } catch (_: Exception) { throw KeyError(UNREADABLE) }

    /** A new Ed25519 key as the text of an OpenSSH key file. */
    fun create(comment: String): String {
        val random = SecureRandom()
        val seed = ByteArray(32).also(random::nextBytes)
        val public = ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }
        val check = ByteArray(4).also(random::nextBytes)
        val type = "ssh-ed25519".toByteArray()
        var secret = check + check + wire(type, public, seed + public, comment.toByteArray())
        var pad = 1
        while (secret.size % 8 != 0) secret += (pad++).toByte()
        val none = "none".toByteArray()
        val file = MAGIC.toByteArray() + wire(none, none, ByteArray(0)) + byteArrayOf(0, 0, 0, 1) + wire(wire(type, public), secret)
        return "-----BEGIN OPENSSH PRIVATE KEY-----\n" + Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(file) + "\n-----END OPENSSH PRIVATE KEY-----\n"
    }

    private fun openSsh(raw: ByteArray, check: Boolean): SshKey {
        val r = Wire(raw)
        if (String(r.take(MAGIC.length)) != MAGIC) throw KeyError(UNREADABLE)
        val cipher = r.text()
        r.string(); r.string()
        if (cipher != "none") throw KeyError(LOCKED)
        if (r.int() != 1) throw KeyError(UNREADABLE)
        r.string()
        val s = Wire(r.string())
        if (s.int() != s.int()) throw KeyError(UNREADABLE)
        val type = s.text()
        return when {
            type == "ssh-rsa" -> {
                val n = s.number(); val e = s.number(); val d = s.number(); val inverse = s.number(); val p = s.number(); val q = s.number()
                rsa(n, e, d, p, q, inverse, s.text(), check)
            }
            type.startsWith("ecdsa-sha2-") -> {
                val name = s.text()
                val curve = CURVES.firstOrNull { it.ssh == name } ?: throw KeyError(UNREADABLE)
                val point = s.string()
                ec(curve, s.number(), point, s.text(), check)
            }
            type == "ssh-ed25519" -> {
                val public = s.string()
                val secret = s.string()
                if (secret.size != 64) throw KeyError(UNREADABLE)
                ed25519(secret.copyOf(32), public, s.text())
            }
            type.startsWith("sk-") -> throw KeyError("This key needs its hardware token. mtty cannot sign with it.")
            else -> throw KeyError("mtty takes RSA, ECDSA and Ed25519 keys.")
        }
    }

    private fun pkcs1(raw: ByteArray, check: Boolean): SshKey {
        val s = Der(Der(raw).take(0x30))
        s.number()
        val n = s.number(); val e = s.number(); val d = s.number(); val p = s.number(); val q = s.number()
        s.number(); s.number()
        return rsa(n, e, d, p, q, s.number(), "", check)
    }

    private fun sec1(raw: ByteArray, known: Curve?, check: Boolean): SshKey {
        val s = Der(Der(raw).take(0x30))
        s.number()
        val d = BigInteger(1, s.take(0x04))
        var curve = known
        var point: ByteArray? = null
        while (s.more()) when (s.tag()) {
            0xA0 -> { val oid = Der(s.take(0xA0)).take(0x06).hex(); curve = CURVES.firstOrNull { it.oid == oid } }
            0xA1 -> point = Der(s.take(0xA1)).take(0x03).let { it.copyOfRange(1, it.size) }
            else -> s.take(s.tag())
        }
        return ec(curve ?: throw KeyError(UNREADABLE), d, point ?: throw KeyError("This key file has no public part. Convert it with ssh-keygen first."), "", check)
    }

    private fun pkcs8(raw: ByteArray, check: Boolean): SshKey {
        val s = Der(Der(raw).take(0x30))
        s.number()
        val algorithm = Der(s.take(0x30))
        val oid = algorithm.take(0x06).hex()
        val key = s.take(0x04)
        return when (oid) {
            OID_RSA -> pkcs1(key, check)
            OID_EC -> { val name = algorithm.take(0x06).hex(); sec1(key, CURVES.firstOrNull { it.oid == name }, check) }
            OID_ED25519 -> ed25519(Der(key).take(0x04), null, "")
            else -> throw KeyError("mtty takes RSA, ECDSA and Ed25519 keys.")
        }
    }

    private fun rsa(n: BigInteger, e: BigInteger, d: BigInteger, p: BigInteger, q: BigInteger, inverse: BigInteger, comment: String, check: Boolean): SshKey {
        if (n.bitLength() > MAX_RSA_BITS) throw KeyError("This RSA key is too long.")
        val one = BigInteger.ONE
        val factory = KeyFactory.getInstance("RSA")
        val private = factory.generatePrivate(RSAPrivateCrtKeySpec(n, e, d, p, q, d.mod(p - one), d.mod(q - one), inverse))
        if (check) prove("SHA256withRSA", private, factory.generatePublic(RSAPublicKeySpec(n, e)))
        return SshKey("ssh-rsa", wire("ssh-rsa".toByteArray(), e.toByteArray(), n.toByteArray()), comment) { data, flags ->
            val (name, hash) = when {
                flags and SHA512 != 0 -> "rsa-sha2-512" to "SHA512withRSA"
                flags and SHA256 != 0 -> "rsa-sha2-256" to "SHA256withRSA"
                else -> throw KeyError("This server asks for an old SHA-1 signature.")
            }
            wire(name.toByteArray(), platform(hash, private, data))
        }
    }

    private fun ec(curve: Curve, d: BigInteger, point: ByteArray, comment: String, check: Boolean): SshKey {
        val spec = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec(curve.jca)) }.getParameterSpec(ECParameterSpec::class.java)
        val size = (spec.curve.field.fieldSize + 7) / 8
        if (point.size != 1 + 2 * size || point[0] != 4.toByte()) throw KeyError(UNREADABLE)
        val factory = KeyFactory.getInstance("EC")
        val private = factory.generatePrivate(ECPrivateKeySpec(d, spec))
        if (check) {
            val at = ECPoint(BigInteger(1, point.copyOfRange(1, 1 + size)), BigInteger(1, point.copyOfRange(1 + size, point.size)))
            prove(curve.hash, private, factory.generatePublic(ECPublicKeySpec(at, spec)))
        }
        val type = "ecdsa-sha2-${curve.ssh}"
        return SshKey(type, wire(type.toByteArray(), curve.ssh.toByteArray(), point), comment) { data, _ ->
            val s = Der(Der(platform(curve.hash, private, data)).take(0x30))
            wire(type.toByteArray(), wire(s.number().toByteArray(), s.number().toByteArray()))
        }
    }

    private fun ed25519(seed: ByteArray, public: ByteArray?, comment: String): SshKey {
        if (seed.size != 32) throw KeyError(UNREADABLE)
        val own = ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }
        if (public != null && !public.contentEquals(own)) throw KeyError(UNREADABLE)
        val type = "ssh-ed25519".toByteArray()
        return SshKey("ssh-ed25519", wire(type, own), comment) { data, _ ->
            wire(type, ByteArray(64).also { Ed25519.sign(seed, 0, data, 0, data.size, it, 0) })
        }
    }

    private fun platform(hash: String, key: PrivateKey, data: ByteArray): ByteArray = Signature.getInstance(hash).run { initSign(key); update(data); sign() }

    private fun prove(hash: String, private: PrivateKey, public: PublicKey) {
        val data = ByteArray(32)
        if (!Signature.getInstance(hash).run { initVerify(public); update(data); verify(platform(hash, private, data)) }) throw KeyError(UNREADABLE)
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    /** Each part as an SSH string: four bytes of length, then the bytes. */
    internal fun wire(vararg parts: ByteArray): ByteArray = java.io.ByteArrayOutputStream().also { out ->
        java.io.DataOutputStream(out).run { parts.forEach { writeInt(it.size); write(it) } }
    }.toByteArray()

    /** Reads SSH strings. A wrong length throws, and [parse] says [UNREADABLE]. */
    internal class Wire(private val b: ByteArray) {
        private var at = 0
        fun take(n: Int): ByteArray { require(n >= 0 && n <= b.size - at); at += n; return b.copyOfRange(at - n, at) }
        fun int(): Int = java.nio.ByteBuffer.wrap(take(4)).int
        fun string(): ByteArray = take(int())
        fun text() = String(string())
        fun number() = BigInteger(string())
    }

    /** The few parts of DER that a key file has. */
    private class Der(private val b: ByteArray) {
        private var at = 0
        fun more() = at < b.size
        fun tag() = b[at].toInt() and 255
        fun take(tag: Int): ByteArray {
            require(tag() == tag)
            at++
            var n = b[at++].toInt() and 255
            if (n > 127) { val bytes = n and 127; require(bytes in 1..3); n = 0; repeat(bytes) { n = n shl 8 or (b[at++].toInt() and 255) } }
            require(n <= b.size - at)
            at += n
            return b.copyOfRange(at - n, at)
        }
        fun number() = BigInteger(take(0x02))
    }
}
