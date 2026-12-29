package com.spizganed.mtty

import com.spizganed.mtty.platform.nameAnswer
import com.spizganed.mtty.platform.packets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalNameTest {
    private val ip = byteArrayOf(192.toByte(), 168.toByte(), 1, 20)
    private fun ask(name: String, type: Int = 1, flags: Int = 0) = byteArrayOf(0x12, 0x34, (flags shr 8).toByte(), flags.toByte(), 0, 1, 0, 0, 0, 0, 0, 0) +
        name.split('.').map { byteArrayOf(it.length.toByte()) + it.toByteArray() }.reduce(ByteArray::plus) + byteArrayOf(0, 0, type.toByte(), 0, 1)

    @Test fun itAnswersForItsNameOnly() {
        val a = nameAnswer(ask("MTTY.local"), "mtty", ip, mdns = true, plain = false)!!
        assertEquals(listOf(0, 0, 0x84, 0, 0, 0, 0, 1), a.take(8).map { it.toInt() and 255 })
        assertArrayEquals(ip, a.takeLast(4).toByteArray())
        val w = nameAnswer(ask("mtty"), "mtty", ip, mdns = false, plain = true)!!
        assertEquals(listOf(0x12, 0x34, 0x80, 0, 0, 1, 0, 1), w.take(8).map { it.toInt() and 255 })
        assertArrayEquals(ip, w.takeLast(4).toByteArray())
        for (n in listOf("mtty2.local", "a.mtty.local", "mtty", "printer.local")) assertNull(n, nameAnswer(ask(n), "mtty", ip, mdns = true, plain = false))
        assertNull(nameAnswer(ask("mtty.local", type = 28), "mtty", ip, true, false)) // IPv6
        assertNull(nameAnswer(ask("mtty.local", flags = 0x8400), "mtty", ip, true, false)) // an answer of another device
    }

    @Test fun aBrokenMessageIsNoCrash() {
        val q = ask("mtty.local")
        for (n in q.indices) nameAnswer(q.copyOf(n), "mtty", ip, true, false)
        assertNull(nameAnswer(ByteArray(40) { -1 }, "mtty", ip, true, false))
        assertNull(nameAnswer(byteArrayOf(0, 0, 0, 0, 0, 9, 0, 0, 0, 0, 0, 0, 60, 1), "mtty", ip, true, false))
    }

    /** Other devices ask all the time, so the socket is never quiet: the new address must count all the same. */
    @Test(timeout = 15_000) fun aBusyNetworkDoesNotHideANewAddress() {
        java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress()).use { s ->
            s.soTimeout = 20_000
            var same = true
            var seen = 0
            val asker = Thread {
                java.net.DatagramSocket().use { o -> while (!s.isClosed) { runCatching { o.send(java.net.DatagramPacket(ByteArray(20), 20, s.localAddress, s.localPort)) }; Thread.sleep(20) } }
            }.apply { isDaemon = true; start() }
            packets(s, { same }) { if (++seen == 5) same = false }
            assertEquals(true, seen >= 5)
            s.close(); asker.join()
        }
    }
}
