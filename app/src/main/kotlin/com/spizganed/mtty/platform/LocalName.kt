package com.spizganed.mtty.platform

import android.content.Context
import android.net.wifi.WifiManager
import com.spizganed.mtty.BuildConfig
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * The name of the phone in the home network, so a PC needs no IP address: [NAME].local for each system (mDNS, RFC 6762), and [NAME] alone for
 * Windows and systemd-resolved (LLMNR, RFC 4795). It answers only questions for this name, with the address in the home network. It runs only
 * while the page for the PC is on.
 */
class LocalName(private val context: Context) {
    private var run: Run? = null

    @Synchronized fun turn(on: Boolean) {
        if (on == (run != null)) return
        run?.end()
        run = if (on) Run() else null
    }

    private inner class Run {
        @Volatile private var live = true
        private val open = java.util.Collections.synchronizedSet(HashSet<MulticastSocket>())
        // Android drops multicast on the Wi-Fi without it.
        private val lock = context.getSystemService(WifiManager::class.java)?.createMulticastLock("mtty-name")?.apply { setReferenceCounted(false); acquire() }

        init { for ((group, port) in listOf(MDNS, LLMNR)) Thread({ serve(group, port) }, "mtty-name-$port").apply { isDaemon = true }.start() }

        fun end() { live = false; synchronized(open) { open.forEach { it.close() } }; runCatching { lock?.release() } }

        private fun serve(group: String, port: Int) {
            while (live) {
                val home = homeNetwork()
                if (home != null) try { listen(InetAddress.getByName(group), port, home.first, home.second); continue } catch (e: Exception) { if (live) Logs.w("LocalName", "port $port", e) }
                if (live) Thread.sleep(LOOK_MS.toLong())
            }
        }

        /** Until the phone has another address. */
        private fun listen(group: InetAddress, port: Int, link: NetworkInterface, address: Inet4Address) = MulticastSocket(null).use { s ->
            open += s
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(port))
                s.networkInterface = link
                s.timeToLive = 255
                s.joinGroup(InetSocketAddress(group, port), link)
                s.soTimeout = LOOK_MS
                val mdns = port == MDNS.second
                packets(s, { live && homeNetwork()?.second == address }) { p ->
                    // Only the home network may ask, never a sender from outside.
                    if (!p.address.isSiteLocalAddress && !p.address.isLinkLocalAddress) return@packets
                    val answer = nameAnswer(p.data.copyOf(p.length), NAME, address.address, mdns, plain = !mdns || p.port != port) ?: return@packets
                    s.send(if (mdns && p.port == port) DatagramPacket(answer, answer.size, group, port) else DatagramPacket(answer, answer.size, p.address, p.port))
                }
            } finally { open -= s }
        }
    }

    companion object {
        /** "mtty", and "mtty-dev" for the Dev app: both can run on one phone. */
        val NAME = BuildConfig.APPLICATION_ID.removePrefix("com.spizganed.").replace('.', '-')
        private val MDNS = "224.0.0.251" to 5353
        private val LLMNR = "224.0.0.252" to 5355
        private const val LOOK_MS = 20_000

        /** The links that a PC can be on with the phone: Wi-Fi, the hotspot, a cable, USB. Mobile data (rmnet, ccmni) and a VPN (tun) are not. */
        private val HOME_LINKS = listOf("wlan", "ap", "swlan", "softap", "eth", "rndis", "usb")

        /** The link of the home network and the IPv4 address of the phone there, or null. */
        fun homeNetwork(): Pair<NetworkInterface, Inet4Address>? = runCatching {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { n -> n.isUp && HOME_LINKS.any(n.name::startsWith) }
                .firstNotNullOfOrNull { n -> n.inetAddresses.asSequence().filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.let { n to it } }
        }.getOrNull()
    }
}

/** Gives each packet of [s] to [on] while [same] holds. It asks [same] after a quiet time of the socket, and every [LOOK_AGAIN_NS] in a busy network. */
internal fun packets(s: DatagramSocket, same: () -> Boolean, on: (DatagramPacket) -> Unit) {
    val p = DatagramPacket(ByteArray(1500), 1500)
    var looked: Long? = null
    while (true) {
        p.length = p.data.size
        val got = try { s.receive(p); true } catch (_: SocketTimeoutException) { false }
        if (!got || looked.let { it == null || System.nanoTime() - it > LOOK_AGAIN_NS }) { if (!same()) return; looked = System.nanoTime() }
        if (got) on(p)
    }
}
private const val LOOK_AGAIN_NS = 2_000_000_000L

/**
 * The answer to the DNS message [q] when it asks for the IPv4 address of [name] (with .local in [mdns]), else null. [plain]: the sender is a
 * plain DNS client, which wants its id and its question back.
 */
internal fun nameAnswer(q: ByteArray, name: String, ip: ByteArray, mdns: Boolean, plain: Boolean): ByteArray? {
    fun u16(i: Int) = (q[i].toInt() and 255 shl 8) or (q[i + 1].toInt() and 255)
    if (q.size < 12 || u16(2) and 0xF800 != 0) return null // an answer, or no plain question
    val labels = if (mdns) listOf(name, "local") else listOf(name)
    var i = 12
    repeat(u16(4)) {
        val start = i
        val got = ArrayList<String>()
        while (true) {
            val n = q.getOrNull(i)?.toInt()?.and(255) ?: return null
            if (n == 0) { i++; break }
            if (n >= 0xC0) { i += 2; got += ""; break } // a pointer to an earlier name: not ours
            if (n > 63 || i + 1 + n > q.size) return null
            got += String(q, i + 1, n, Charsets.UTF_8)
            i += n + 1
        }
        if (i + 4 > q.size) return null
        val type = u16(i); val kind = u16(i + 2) and 0x7FFF
        i += 4
        if (kind != 1 || type != 1 && type != 255 || got.size != labels.size || got.zip(labels).any { (a, b) -> !a.equals(b, ignoreCase = true) }) return@repeat
        val out = ByteArrayOutputStream()
        fun put(vararg v: Int) = v.forEach { out.write(it shr 8); out.write(it) }
        put(if (plain) u16(0) else 0, if (mdns) 0x8400 else 0x8000, if (plain) 1 else 0, 1, 0, 0)
        if (plain) out.write(q, start, i - start)
        labels.forEach { l -> out.write(l.length); out.write(l.toByteArray()) }
        out.write(0)
        // mDNS: the top bit says that this phone is the only owner of the name.
        put(1, if (mdns && !plain) 0x8001 else 1, 0, if (plain) 30 else 120, ip.size)
        out.write(ip)
        return out.toByteArray()
    }
    return null
}
