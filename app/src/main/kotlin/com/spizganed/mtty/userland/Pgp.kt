package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.RSAPublicKeySpec

/**
 * Checks a detached OpenPGP v4 signature (RFC 4880) with an RSA key: only what the distro images use.
 * The key is the first public key packet of a binary key file. Returns the key fingerprint if the
 * signature is good, else null.
 */
object Pgp {
    private class Packet(val tag: Int, val body: ByteArray)

    /** Thrown inside the parser for any truncated or invalid structure; [verify] turns it into null. */
    private class Malformed(msg: String) : Exception(msg)

    private fun need(ok: Boolean, what: String) { if (!ok) throw Malformed(what) }

    /** Removes the ASCII armor ("-----BEGIN PGP ...") if the data has it. Returns null for an armor without a blank line or with bad Base64. */
    internal fun dearmor(b: ByteArray): ByteArray? {
        if (b.size < 5 || String(b, 0, 5) != "-----") return b
        val lines = String(b).lines()
        // The blank line that ends the armor headers comes before the END line; the blank after END does not count.
        val end = lines.indexOfFirst { it.startsWith("-----END") }.let { if (it < 0) lines.size else it }
        val blank = lines.subList(0, end).indexOfFirst { it.isBlank() }
        if (blank < 0) return null
        val body = lines.drop(blank + 1)
            .takeWhile { !it.startsWith("=") && !it.startsWith("-----") }
            .joinToString("") { it.trim() }
        return try { java.util.Base64.getDecoder().decode(body) } catch (_: IllegalArgumentException) { null }
    }

    private fun packets(a: ByteArray): List<Packet> {
        val b = dearmor(a) ?: throw Malformed("bad armor")
        val out = ArrayList<Packet>()
        var i = 0
        fun byteAt(): Int { need(i < b.size, "truncated"); return b[i++].toInt() and 0xff }
        fun int4(): Int { need(i + 4 <= b.size, "truncated"); return ByteBuffer.wrap(b, i, 4).int.also { i += 4 } }
        while (i < b.size) {
            val h = byteAt()
            need(h and 0x80 != 0, "not OpenPGP")
            val tag: Int; val len: Int
            if (h and 0x40 != 0) {
                tag = h and 0x3f
                val l0 = byteAt()
                len = when {
                    l0 < 192 -> l0
                    l0 < 224 -> ((l0 - 192) shl 8) + byteAt() + 192
                    l0 == 255 -> int4()
                    else -> throw Malformed("partial length")
                }
            } else {
                tag = (h shr 2) and 0x0f
                len = when (h and 3) {
                    0 -> byteAt()
                    1 -> (byteAt() shl 8) or byteAt()
                    2 -> int4()
                    else -> throw Malformed("indeterminate length")
                }
            }
            need(len >= 0 && len <= b.size - i, "packet length")
            out += Packet(tag, b.copyOfRange(i, i + len))
            i += len
        }
        return out
    }

    /** Reads an MPI at [at]; returns the value and the offset after it. */
    private fun mpi(b: ByteArray, at: Int): Pair<BigInteger, Int> {
        need(at >= 0 && at + 2 <= b.size, "mpi header")
        val bytes = ((((b[at].toInt() and 0xff) shl 8) or (b[at + 1].toInt() and 0xff)) + 7) / 8
        need(at + 2 + bytes <= b.size, "mpi body")
        return BigInteger(1, b.copyOfRange(at + 2, at + 2 + bytes)) to at + 2 + bytes
    }

    /** Returns the key fingerprint (hex) if [sig] over [data] is good for the RSA key [key]; null if not or if an input is malformed. */
    fun verify(data: File, sig: ByteArray, key: ByteArray): String? = try {
        verifyChecked(data, sig, key)
    } catch (_: Malformed) { null }

    private fun verifyChecked(data: File, sig: ByteArray, key: ByteArray): String? {
        val k = packets(key).firstOrNull { it.tag == 6 }?.body ?: throw Malformed("no key packet")
        need(k.size > 6 && k[0].toInt() == 4 && k[5].toInt() == 1, "need a v4 RSA key")
        val (n, at) = mpi(k, 6)
        val e = mpi(k, at).first
        val fpr = MessageDigest.getInstance("SHA-1").run {
            update(byteArrayOf(0x99.toByte(), (k.size shr 8).toByte(), k.size.toByte())); digest(k)
        }
        val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
        val modLen = (n.bitLength() + 7) / 8
        for (s in packets(sig).filter { it.tag == 2 }.map { it.body }) {
            if (s.size < 6) continue
            if (s[0].toInt() != 4 || s[1].toInt() != 0 || s[2].toInt() != 1) continue // v4, binary, RSA
            val alg = when (s[3].toInt()) { 8 -> "SHA256withRSA"; 10 -> "SHA512withRSA"; else -> continue }
            val hashedLen = ((s[4].toInt() and 0xff) shl 8) or (s[5].toInt() and 0xff)
            val hashedEnd = 6 + hashedLen
            if (hashedEnd + 2 > s.size) continue
            val unhashedLen = ((s[hashedEnd].toInt() and 0xff) shl 8) or (s[hashedEnd + 1].toInt() and 0xff)
            val unhashedEnd = hashedEnd + 2 + unhashedLen
            if (unhashedEnd + 2 > s.size) continue
            // The issuer must be our key: the key ID (subpacket 16) or the fingerprint (33) in either area.
            if (!hasIssuerSubpacket(s.copyOfRange(6, hashedEnd), fpr.copyOfRange(12, 20)) &&
                !hasIssuerSubpacket(s.copyOfRange(hashedEnd + 2, unhashedEnd), fpr.copyOfRange(12, 20))) continue
            val sigVal = mpi(s, unhashedEnd + 2).first.toByteArray().let {
                val t = if (it.size > modLen) it.copyOfRange(it.size - modLen, it.size) else it
                ByteArray(modLen - t.size) + t
            }
            val v = Signature.getInstance(alg)
            v.initVerify(pub)
            data.inputStream().use { i -> val buf = ByteArray(1 shl 16); while (true) { val r = i.read(buf); if (r < 0) break; v.update(buf, 0, r) } }
            v.update(s, 0, hashedEnd)
            v.update(byteArrayOf(4, 0xff.toByte()) + ByteBuffer.allocate(4).putInt(hashedEnd).array())
            if (v.verify(sigVal)) return fpr.joinToString("") { "%02X".format(it) }
        }
        return null
    }

    /** Walks the framed subpackets of [subpackets]; true if one is an issuer (16) or issuer fingerprint (33) that ends in [keyId]. False on any bad length. */
    internal fun hasIssuerSubpacket(subpackets: ByteArray, keyId: ByteArray): Boolean {
        var i = 0
        while (i < subpackets.size) {
            val b0 = subpackets[i].toInt() and 0xFF
            val len: Int
            val hdr: Int
            when {
                b0 < 192 -> { len = b0; hdr = 1 }
                b0 < 255 -> {
                    if (i + 1 >= subpackets.size) return false
                    len = ((b0 - 192) shl 8) + (subpackets[i + 1].toInt() and 0xFF) + 192; hdr = 2
                }
                else -> {
                    if (i + 4 >= subpackets.size) return false
                    len = ((subpackets[i + 1].toInt() and 0xFF) shl 24) or
                        ((subpackets[i + 2].toInt() and 0xFF) shl 16) or
                        ((subpackets[i + 3].toInt() and 0xFF) shl 8) or
                        (subpackets[i + 4].toInt() and 0xFF)
                    hdr = 5
                }
            }
            if (len <= 0 || len > subpackets.size - i - hdr) return false
            val type = subpackets[i + hdr].toInt() and 0x7F
            val payloadStart = i + hdr + 1
            val payloadLen = len - 1
            // Type 16 = Issuer (8-byte key ID), type 33 = Issuer Fingerprint (1-byte version + fingerprint, key ID is its last 8 bytes).
            if (type == 16 && payloadLen == 8 && subpackets.copyOfRange(payloadStart, payloadStart + 8).contentEquals(keyId)) return true
            if (type == 33 && payloadLen >= 9 &&
                subpackets.copyOfRange(payloadStart + payloadLen - 8, payloadStart + payloadLen).contentEquals(keyId)) return true
            i += hdr + len
        }
        return false
    }
}
