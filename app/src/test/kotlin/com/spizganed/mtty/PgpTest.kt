package com.spizganed.mtty
import com.spizganed.mtty.userland.*

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PgpTest {
    @get:Rule val tmp = TemporaryFolder()

    private val keyId = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)

    /** A subpacket: length byte, type, payload. */
    private fun sub(type: Int, vararg payload: Byte) = byteArrayOf((payload.size + 1).toByte(), type.toByte()) + payload

    @Test fun dearmorWithoutBlankLineIsNull() {
        val armor = "-----BEGIN PGP SIGNATURE-----\nAAAA\n-----END PGP SIGNATURE-----\n"
        assertNull(Pgp.dearmor(armor.toByteArray()))
    }

    @Test fun dearmorReadsBodyAndStopsAtChecksum() {
        val armor = "-----BEGIN PGP SIGNATURE-----\n\nAQID\n=abcd\n-----END PGP SIGNATURE-----\n"
        assertArrayEquals(byteArrayOf(1, 2, 3), Pgp.dearmor(armor.toByteArray()))
    }

    @Test fun dearmorKeepsBinary() {
        val bin = byteArrayOf(0x88.toByte(), 1, 2, 3, 4, 5)
        assertArrayEquals(bin, Pgp.dearmor(bin))
    }

    @Test fun dearmorBadBase64IsNull() {
        val armor = "-----BEGIN PGP SIGNATURE-----\n\n!!!!\n-----END PGP SIGNATURE-----\n"
        assertNull(Pgp.dearmor(armor.toByteArray()))
    }

    @Test fun issuerSubpacketIsFound() {
        assertTrue(Pgp.hasIssuerSubpacket(sub(2, 0, 0, 0, 0) + sub(16, *keyId), keyId))
    }

    @Test fun issuerFingerprintEndsInKeyId() {
        val fp = ByteArray(12) { 9 } + keyId
        assertTrue(Pgp.hasIssuerSubpacket(sub(33, 4, *fp), keyId))
    }

    @Test fun otherIssuerIsNotFound() {
        assertFalse(Pgp.hasIssuerSubpacket(sub(16, 8, 7, 6, 5, 4, 3, 2, 1), keyId))
    }

    @Test fun keyIdBytesInOtherSubpacketDoNotCount() {
        // The old raw search matched these bytes anywhere. Type 2 (creation time) is not an issuer.
        assertFalse(Pgp.hasIssuerSubpacket(sub(2, *keyId), keyId))
    }

    @Test fun malformedSubpacketLengthsReturnFalse() {
        // Length beyond the data.
        assertFalse(Pgp.hasIssuerSubpacket(byteArrayOf(50, 16, 1, 2), keyId))
        // Zero length.
        assertFalse(Pgp.hasIssuerSubpacket(byteArrayOf(0, 16), keyId))
        // Two-byte length with no second byte.
        assertFalse(Pgp.hasIssuerSubpacket(byteArrayOf(200.toByte()), keyId))
        // Five-byte length with missing bytes, and one that is negative.
        assertFalse(Pgp.hasIssuerSubpacket(byteArrayOf(255.toByte(), 0, 0), keyId))
        assertFalse(Pgp.hasIssuerSubpacket(byteArrayOf(255.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 16), keyId))
        assertFalse(Pgp.hasIssuerSubpacket(ByteArray(0), keyId))
    }

    @Test fun truncatedInputsGiveNullNotAnException() {
        val data = tmp.newFile().apply { writeText("data") }
        // Key packet (tag 6, old format, 1-byte length) that claims 200 bytes and has 2.
        assertNull(Pgp.verify(data, byteArrayOf(0x88.toByte(), 2, 0, 0), byteArrayOf(0x98.toByte(), 200.toByte(), 4, 0)))
        // Too short for a version and algorithm.
        assertNull(Pgp.verify(data, ByteArray(0), byteArrayOf(0x98.toByte(), 3, 4, 0, 0)))
        // Not OpenPGP at all.
        assertNull(Pgp.verify(data, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6)))
    }

    @Test fun truncatedSignatureWithRealKeyIsNull() {
        val keyFile = File("src/main/assets/ubuntu-cdimage.gpg")
        // The tests run from the app module folder: elsewhere the test is skipped, not passed.
        org.junit.Assume.assumeTrue(keyFile.isFile)
        val key = keyFile.readBytes()
        assertNotNull(key)
        val data = tmp.newFile().apply { writeText("data") }
        // A signature packet (tag 2) of 40 bytes that is cut after 6.
        assertNull(Pgp.verify(data, byteArrayOf(0x88.toByte(), 40, 4, 0, 1, 8, 0, 10), key))
        // A whole-looking signature packet whose hashed area length runs past its end.
        assertNull(Pgp.verify(data, byteArrayOf(0x88.toByte(), 8, 4, 0, 1, 8, 0x7f, 0xff.toByte(), 0, 0), key))
    }
}
