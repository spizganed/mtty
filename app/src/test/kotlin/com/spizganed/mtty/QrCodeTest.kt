package com.spizganed.mtty

import com.spizganed.mtty.ui.settings.QrCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {
    @Test
    fun formatInfoMatchesIsoTableForLevelM() {
        val expected = intArrayOf(
            0x5412, // mask 0
            0x5125, // mask 1
            0x5E7C, // mask 2
            0x5B4B, // mask 3
            0x45F9, // mask 4
            0x40CE, // mask 5
            0x4F97, // mask 6
            0x4AA0, // mask 7
        )
        for (mask in 0..7) {
            assertEquals("mask $mask", expected[mask], QrCode.formatBits(mask))
        }
    }

    @Test
    fun versionInfoMatchesIsoTable() {
        assertEquals(0x07C94, QrCode.versionBits(7))
        assertEquals(0x085BC, QrCode.versionBits(8))
    }

    @Test
    fun reedSolomonMatchesHelloWorldV1MVector() {
        // ISO/IEC 18004 "HELLO WORLD" style known vector for V1-M (16 data, 10 EC).
        // Payload: "Hello, world!" (13 bytes).
        val data = QrCode.encodeData("Hello, world!".toByteArray(Charsets.UTF_8), 16)
        assertArrayEquals(
            byteArrayOf(
                0x40, 0xD4.toByte(), 0x86.toByte(), 0x56, 0xC6.toByte(), 0xC6.toByte(), 0xF2.toByte(), 0xC2.toByte(),
                0x07, 0x76, 0xF7.toByte(), 0x26, 0xC6.toByte(), 0x42, 0x10, 0xEC.toByte(),
            ),
            data,
        )
        val ec = QrCode.reedSolomon(data, 10)
        assertArrayEquals(
            byteArrayOf(
                0x9C.toByte(), 0x4D, 0x2E, 0x6D, 0x6C,
                0xEC.toByte(), 0x9B.toByte(), 0x4B, 0x30, 0x5E,
            ),
            ec,
        )
        // The data of "12345" in numeric mode, V1-M.
        val v1m = byteArrayOf(
            0x10, 0x20, 0x0C, 0x56, 0x61, 0x80.toByte(), 0xEC.toByte(), 0x11,
            0xEC.toByte(), 0x11, 0xEC.toByte(), 0x11, 0xEC.toByte(), 0x11, 0xEC.toByte(), 0x11,
        )
        val v1mEc = QrCode.reedSolomon(v1m, 10)
        // Standard Thonky / ISO V1-M EC codewords for that exact 16-byte message:
        assertArrayEquals(
            byteArrayOf(
                0xA5.toByte(), 0x24, 0xD4.toByte(), 0xC1.toByte(), 0xED.toByte(),
                0x36, 0xC7.toByte(), 0x87.toByte(), 0x2C, 0x55,
            ),
            v1mEc,
        )
    }

    @Test
    fun versionSizingAndStructuralPatterns() {
        val qr1 = QrCode.encode("hello")
        assertEquals(21, qr1.size)

        val qr3 = QrCode.encode("https://mtty.local:7777#pair=123456")
        assertEquals(29, qr3.size) // 35 bytes -> version 3 (capacity 42)

        val qr4 = QrCode.encode("https://my-phone.tail12345.ts.net:17777#pair=123456")
        assertEquals(33, qr4.size) // 51 bytes -> version 4 (capacity 62)

        val qr8 = QrCode.encode("a".repeat(152))
        assertEquals(49, qr8.size) // 152 bytes -> version 8 (max capacity)

        for (qr in listOf(qr1, qr3, qr4, qr8)) {
            assertFinderAt(qr, 0, 0)
            assertFinderAt(qr, qr.size - 7, 0)
            assertFinderAt(qr, 0, qr.size - 7)
            // Timing patterns.
            for (i in 8 until qr.size - 8) {
                assertEquals(i % 2 == 0, qr[i, 6])
                assertEquals(i % 2 == 0, qr[6, i])
            }
            // Dark module at (8, size - 8).
            assertTrue(qr[8, qr.size - 8])
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTextOverMaxCapacity() {
        QrCode.encode("a".repeat(153))
    }

    private fun assertFinderAt(qr: QrCode, ox: Int, oy: Int) {
        for (y in 0..6) {
            for (x in 0..6) {
                val border = x == 0 || x == 6 || y == 0 || y == 6
                val center = x in 2..4 && y in 2..4
                val want = border || center
                if (want) assertTrue("($ox+$x,$oy+$y)", qr[ox + x, oy + y])
                else assertFalse("($ox+$x,$oy+$y)", qr[ox + x, oy + y])
            }
        }
    }
}
