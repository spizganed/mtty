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

    /** Removes the ASCII armor ("-----BEGIN PGP ...") if the data has it. */
    private fun dearmor(b: ByteArray): ByteArray {
        if (b.size < 5 || String(b, 0, 5) != "-----") return b
        val lines = String(b).lines()
        val body = lines.drop(lines.indexOfFirst { it.isBlank() } + 1)
            .takeWhile { !it.startsWith("=") && !it.startsWith("-----") }
        return java.util.Base64.getDecoder().decode(body.joinToString(""))
    }

    private fun packets(a: ByteArray): List<Packet> {
        val b = dearmor(a)
        val out = ArrayList<Packet>()
        var i = 0
        while (i < b.size) {
            val h = b[i++].toInt() and 0xff
            require(h and 0x80 != 0) { "not OpenPGP" }
            val tag: Int; val len: Int
            if (h and 0x40 != 0) {
                tag = h and 0x3f
                val l0 = b[i++].toInt() and 0xff
                len = when {
                    l0 < 192 -> l0
                    l0 < 224 -> ((l0 - 192) shl 8) + (b[i++].toInt() and 0xff) + 192
                    l0 == 255 -> ByteBuffer.wrap(b, i, 4).int.also { i += 4 }
                    else -> error("partial length")
                }
            } else {
                tag = (h shr 2) and 0x0f
                len = when (h and 3) {
                    0 -> b[i++].toInt() and 0xff
                    1 -> (((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)).also { i += 2 }
                    2 -> ByteBuffer.wrap(b, i, 4).int.also { i += 4 }
                    else -> error("indeterminate length")
                }
            }
            out += Packet(tag, b.copyOfRange(i, i + len))
            i += len
        }
        return out
    }

    /** Reads an MPI at [at]; returns the value and the offset after it. */
    private fun mpi(b: ByteArray, at: Int): Pair<BigInteger, Int> {
        val bytes = ((((b[at].toInt() and 0xff) shl 8) or (b[at + 1].toInt() and 0xff)) + 7) / 8
        return BigInteger(1, b.copyOfRange(at + 2, at + 2 + bytes)) to at + 2 + bytes
    }

    fun verify(data: File, sig: ByteArray, key: ByteArray): String? {
        val k = packets(key).first { it.tag == 6 }.body
        require(k[0].toInt() == 4 && k[5].toInt() == 1) { "need a v4 RSA key" }
        val (n, at) = mpi(k, 6)
        val e = mpi(k, at).first
        val fpr = MessageDigest.getInstance("SHA-1").run {
            update(byteArrayOf(0x99.toByte(), (k.size shr 8).toByte(), k.size.toByte())); digest(k)
        }
        val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
        val modLen = (n.bitLength() + 7) / 8
        for (s in packets(sig).filter { it.tag == 2 }.map { it.body }) {
            if (s[0].toInt() != 4 || s[1].toInt() != 0 || s[2].toInt() != 1) continue // v4, binary, RSA
            val alg = when (s[3].toInt()) { 8 -> "SHA256withRSA"; 10 -> "SHA512withRSA"; else -> continue }
            val hashedLen = ((s[4].toInt() and 0xff) shl 8) or (s[5].toInt() and 0xff)
            val hashedEnd = 6 + hashedLen
            val unhashedLen = ((s[hashedEnd].toInt() and 0xff) shl 8) or (s[hashedEnd + 1].toInt() and 0xff)
            // The issuer must be our key: the key ID (subpacket 16) or the fingerprint (33) in either area.
            val subs = s.copyOfRange(6, hashedEnd) + s.copyOfRange(hashedEnd + 2, hashedEnd + 2 + unhashedLen)
            if (!containsTail(subs, fpr.copyOfRange(12, 20))) continue
            val sigVal = mpi(s, hashedEnd + 2 + unhashedLen + 2).first.toByteArray().let {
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

    private fun containsTail(hay: ByteArray, id: ByteArray): Boolean =
        (0..hay.size - id.size).any { i -> id.indices.all { hay[i + it] == id[it] } }
}
