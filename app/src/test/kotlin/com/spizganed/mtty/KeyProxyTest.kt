package com.spizganed.mtty

import com.spizganed.mtty.keys.KeyContents
import com.spizganed.mtty.keys.KeyDesk
import com.spizganed.mtty.keys.KeyDraft
import com.spizganed.mtty.keys.KeyField
import com.spizganed.mtty.keys.KeyFiles
import com.spizganed.mtty.keys.KeyKinds
import com.spizganed.mtty.keys.KeyProxy
import com.spizganed.mtty.keys.KeyVault
import com.spizganed.mtty.keys.Sealer
import com.spizganed.mtty.keys.StoredKey
import com.spizganed.mtty.keys.hostMatches
import com.spizganed.mtty.keys.hostsFor
import com.spizganed.mtty.keys.publicHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.bouncycastle.asn1.ASN1Boolean
import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1UTCTime
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERSet
import org.bouncycastle.asn1.DERTaggedObject
import org.bouncycastle.asn1.DERUTF8String
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

class KeyProxyTest {

    private val secretVal = listOf("mtty", "test", "val", "9x7k2m4p").joinToString("_")
    private val secretWithSpecial = listOf("val", "a+b&c=d", "\"q\"", "998877").joinToString("_")

    private class TestTlsServer(val host: String) : AutoCloseable {
        val cert: X509Certificate
        val trustFactory: SSLSocketFactory
        val server: SSLServerSocket
        val received = CopyOnWriteArrayList<CapturedReq>()
        @Volatile var handler: (CapturedReq, java.io.OutputStream) -> Unit = { req, out ->
            val body = "ok:${req.target}".toByteArray()
            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray())
            out.write(body)
            out.flush()
        }
        private val thread: Thread

        data class CapturedReq(val method: String, val target: String, val headers: Map<String, String>, val body: ByteArray)

        init {
            val rng = SecureRandom()
            val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rng) }.generateKeyPair()
            cert = selfSigned(rng, kp, host)

            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setKeyEntry("s", kp.private, charArrayOf(), arrayOf(cert))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, charArrayOf()) }
            val srvCtx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, rng) }
            server = (srvCtx.serverSocketFactory.createServerSocket(0, 16, InetAddress.getByName("127.0.0.1")) as SSLServerSocket)

            val ts = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("srv", cert)
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ts) }
            val cliCtx = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, rng) }
            trustFactory = cliCtx.socketFactory

            thread = Thread {
                while (!server.isClosed) {
                    val sock = try { server.accept() as SSLSocket } catch (_: Exception) { break }
                    Thread { handleClient(sock) }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true; start() }
        }

        val port: Int get() = server.localPort

        private fun handleClient(sock: SSLSocket) {
            try {
                sock.soTimeout = 5000
                sock.startHandshake()
                val inp = BufferedInputStream(sock.inputStream)
                val out = sock.outputStream
                while (true) {
                    val line = readLineCrlf(inp) ?: break
                    val parts = line.split(' ')
                    if (parts.size < 3) break
                    val headers = LinkedHashMap<String, String>()
                    while (true) {
                        val h = readLineCrlf(inp) ?: return
                        if (h.isEmpty()) break
                        val c = h.indexOf(':')
                        if (c > 0) headers[h.substring(0, c).lowercase()] = h.substring(c + 1).trim()
                    }
                    val body = when {
                        headers["transfer-encoding"]?.equals("chunked", true) == true -> readChunked(inp)
                        headers["content-length"] != null -> readExact(inp, headers["content-length"]!!.toInt())
                        else -> ByteArray(0)
                    }
                    val req = CapturedReq(parts[0], parts[1], headers, body)
                    received.add(req)
                    handler(req, out)
                    if (headers["connection"]?.equals("close", true) == true) break
                }
            } catch (_: Exception) {
            } finally {
                runCatching { sock.close() }
            }
        }

        override fun close() {
            runCatching { server.close() }
        }
    }

    private fun trustPem(pem: String): SSLSocketFactory {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.toByteArray()))
        val ts = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("ca", cert)
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ts) }
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, SecureRandom()) }.socketFactory
    }

    private fun connectThroughProxy(proxy: KeyProxy, host: String, port: Int, sslFactory: SSLSocketFactory, password: String = proxy.password): Pair<String, SSLSocket?> {
        val sock = Socket("127.0.0.1", proxy.port).apply { soTimeout = 5000 }
        val auth = Base64.getEncoder().encodeToString("run:$password".toByteArray())
        val out = sock.getOutputStream()
        out.write("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\nProxy-Authorization: Basic $auth\r\n\r\n".toByteArray())
        out.flush()
        val inp = sock.getInputStream()
        val status = readLineCrlf(inp) ?: ""
        while (true) {
            val h = readLineCrlf(inp) ?: break
            if (h.isEmpty()) break
        }
        if (!status.contains(" 200 ")) {
            sock.close()
            return status to null
        }
        val tls = (sslFactory.createSocket(sock, host, port, true) as SSLSocket).apply {
            soTimeout = 5000
            sslParameters = sslParameters.also {
                it.endpointIdentificationAlgorithm = "HTTPS"
                it.serverNames = listOf(SNIHostName(host))
            }
            startHandshake()
        }
        return status to tls
    }

    private data class HttpResp(val statusLine: String, val headers: Map<String, String>, val body: String)

    private fun readHttpResp(inp: InputStream): HttpResp {
        val status = readLineCrlf(inp) ?: error("EOF")
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val h = readLineCrlf(inp) ?: break
            if (h.isEmpty()) break
            val c = h.indexOf(':')
            if (c > 0) headers[h.substring(0, c).lowercase()] = h.substring(c + 1).trim()
        }
        val bodyBytes = when {
            headers["transfer-encoding"]?.equals("chunked", true) == true -> readChunked(inp)
            headers["content-length"] != null -> readExact(inp, headers["content-length"]!!.toInt())
            else -> inp.readBytes()
        }
        return HttpResp(status, headers, String(bodyBytes, Charsets.UTF_8))
    }

    @Test
    fun headerBasicQueryAndKeepAliveAndBodyUntouched() {
        val placeholder = KeyProxy.newPlaceholder()
        TestTlsServer("api.example.com").use { srv ->
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("MyKey", placeholder, secretVal, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> srv.port },
                allowPrivate = true,
                upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                val (status, tls) = connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem))
                assertTrue(status.contains("200"))
                tls!!.use { sock ->
                    val out = sock.outputStream
                    val inp = BufferedInputStream(sock.inputStream)

                    // 1. Header + query + body (placeholder in body MUST stay a placeholder)
                    val body1 = "body=$placeholder"
                    out.write(
                        ("POST /v1/test?key=$placeholder&text=$placeholder HTTP/1.1\r\n" +
                            "Host: api.example.com\r\n" +
                            "Authorization: Bearer $placeholder\r\n" +
                            "X-Audit-Log-Reason: $placeholder\r\n" +
                            "Accept-Encoding: gzip\r\n" +
                            "Content-Length: ${body1.length}\r\n\r\n" +
                            body1).toByteArray()
                    )
                    out.flush()
                    val r1 = readHttpResp(inp)
                    assertTrue(r1.statusLine.contains("200"))

                    // 2. Second request on same keep-alive link: Basic auth
                    val basicIn = Base64.getEncoder().encodeToString("user:$placeholder".toByteArray())
                    out.write(
                        ("GET /v1/basic HTTP/1.1\r\n" +
                            "Host: api.example.com:443\r\n" +
                            "Authorization: Basic $basicIn\r\n" +
                            "Connection: close\r\n\r\n").toByteArray()
                    )
                    out.flush()
                    val r2 = readHttpResp(inp)
                    assertTrue(r2.statusLine.contains("200"))
                }

                assertEquals(2, srv.received.size)
                val req1 = srv.received[0]
                assertEquals("Bearer $secretVal", req1.headers["authorization"])
                assertEquals("/v1/test?key=$secretVal&text=$placeholder", req1.target)
                assertEquals(placeholder, req1.headers["x-audit-log-reason"])
                assertEquals("identity", req1.headers["accept-encoding"])
                assertEquals("body=$placeholder", String(req1.body))

                val req2 = srv.received[1]
                val expectedBasic = "Basic " + Base64.getEncoder().encodeToString("user:$secretVal".toByteArray())
                assertEquals(expectedBasic, req2.headers["authorization"])
            }
        }
    }

    @Test
    fun wrongPasswordRejectedWith407() {
        val placeholder = KeyProxy.newPlaceholder()
        KeyProxy(
            secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
            allowPrivate = true,
        ).use { proxy ->
            val (status, sock) = connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem), password = "wrong")
            assertTrue("expected 407, got $status", status.contains("407"))
            assertNull(sock)
        }
    }

    @Test
    fun otherHostPassesThroughUntouchedAndPlaceholderStays() {
        val placeholder = KeyProxy.newPlaceholder()
        TestTlsServer("other.example.org").use { otherSrv ->
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> otherSrv.port },
                allowPrivate = true,
                upstreamSsl = otherSrv.trustFactory,
            ).use { proxy ->
                // Client trusts otherSrv directly (NOT proxy.caPem) — proves proxy did NOT terminate TLS!
                val (status, tls) = connectThroughProxy(proxy, "other.example.org", 443, otherSrv.trustFactory)
                assertTrue(status.contains("200"))
                tls!!.use { sock ->
                    sock.outputStream.write(
                        ("GET /leak?k=$placeholder HTTP/1.1\r\n" +
                            "Host: other.example.org\r\n" +
                            "Authorization: Bearer $placeholder\r\n" +
                            "Connection: close\r\n\r\n").toByteArray()
                    )
                    sock.outputStream.flush()
                    val r = readHttpResp(BufferedInputStream(sock.inputStream))
                    assertTrue(r.statusLine.contains("200"))
                }
                assertEquals(1, otherSrv.received.size)
                assertEquals("Bearer $placeholder", otherSrv.received[0].headers["authorization"])
                assertEquals("/leak?k=$placeholder", otherSrv.received[0].target)
            }
        }
    }

    @Test
    fun echoMaskedInHeadersAndBodyAcrossSplitWritesAndEncodings() {
        val placeholder = KeyProxy.newPlaceholder()
        val urlEnc = URLEncoder.encode(secretWithSpecial, "UTF-8")
        val b64 = Base64.getEncoder().encodeToString(secretWithSpecial.toByteArray())
        val jsonEsc = secretWithSpecial.replace("\"", "\\\"")

        TestTlsServer("api.example.com").use { srv ->
            srv.handler = { _, out ->
                val splitAt = secretWithSpecial.length / 2
                val part1 = "plain=" + secretWithSpecial.substring(0, splitAt)
                val part2 = secretWithSpecial.substring(splitAt) + " url=$urlEnc json=$jsonEsc b64=$b64"
                out.write(
                    ("HTTP/1.1 200 OK\r\n" +
                        "X-Echo: $secretWithSpecial\r\n" +
                        "Transfer-Encoding: chunked\r\n\r\n").toByteArray()
                )
                out.write("${Integer.toHexString(part1.length)}\r\n$part1\r\n".toByteArray())
                out.flush()
                Thread.sleep(20)
                out.write("${Integer.toHexString(part2.length)}\r\n$part2\r\n0\r\n\r\n".toByteArray())
                out.flush()
            }
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("Tok", placeholder, secretWithSpecial, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> srv.port },
                allowPrivate = true,
                upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                val (_, tls) = connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem))
                tls!!.use { sock ->
                    sock.outputStream.write("GET /echo HTTP/1.1\r\nHost: api.example.com\r\nConnection: close\r\n\r\n".toByteArray())
                    sock.outputStream.flush()
                    val r = readHttpResp(BufferedInputStream(sock.inputStream))
                    assertEquals("[key Tok]", r.headers["x-echo"])
                    assertEquals("chunked", r.headers["transfer-encoding"])
                    assertFalse("plain leaked: ${r.body}", secretWithSpecial in r.body)
                    assertFalse("url leaked: ${r.body}", urlEnc in r.body)
                    assertFalse("json leaked: ${r.body}", jsonEsc in r.body)
                    assertFalse("b64 leaked: ${r.body}", b64 in r.body)
                    assertEquals("plain=[key Tok] url=[key Tok] json=[key Tok] b64=[key Tok]", r.body)
                }
            }
        }
    }

    @Test
    fun chunkedBothWaysWorks() {
        val placeholder = KeyProxy.newPlaceholder()
        TestTlsServer("api.example.com").use { srv ->
            srv.handler = { req, out ->
                val resp = "got:${String(req.body)}"
                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${resp.length}\r\n\r\n$resp".toByteArray())
                out.flush()
            }
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> srv.port },
                allowPrivate = true,
                upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                val (_, tls) = connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem))
                tls!!.use { sock ->
                    sock.outputStream.write(
                        ("POST /chunk HTTP/1.1\r\n" +
                            "Host: api.example.com\r\n" +
                            "Transfer-Encoding: chunked\r\n" +
                            "Connection: close\r\n\r\n" +
                            "5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n").toByteArray()
                    )
                    sock.outputStream.flush()
                    val r = readHttpResp(BufferedInputStream(sock.inputStream))
                    assertTrue(r.statusLine.contains("200"))
                    assertEquals("chunked", r.headers["transfer-encoding"])
                    assertEquals("got:hello world", r.body)
                }
            }
        }
    }

    @Test
    fun smugglingHostMismatchAndUpgradeRefused() {
        val placeholder = KeyProxy.newPlaceholder()
        TestTlsServer("api.example.com").use { srv ->
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> srv.port },
                allowPrivate = true,
                upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                fun sendRaw(raw: String): String {
                    val (_, tls) = connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem))
                    return tls!!.use { sock ->
                        sock.outputStream.write(raw.toByteArray())
                        sock.outputStream.flush()
                        readLineCrlf(sock.inputStream) ?: ""
                    }
                }
                // Both Content-Length and Transfer-Encoding -> 400
                assertTrue(sendRaw("POST / HTTP/1.1\r\nHost: api.example.com\r\nContent-Length: 5\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n").contains("400"))
                // Two different Content-Lengths -> 400
                assertTrue(sendRaw("POST / HTTP/1.1\r\nHost: api.example.com\r\nContent-Length: 5\r\nContent-Length: 10\r\n\r\n").contains("400"))
                // Host mismatch -> 421
                assertTrue(sendRaw("GET / HTTP/1.1\r\nHost: evil.example.com\r\n\r\n").contains("421"))
                // Upgrade -> 501
                assertTrue(sendRaw("GET / HTTP/1.1\r\nHost: api.example.com\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n").contains("501"))
                // Non-443 port for secret's host -> 403
                val (s403, _) = connectThroughProxy(proxy, "api.example.com", 8443, trustPem(proxy.caPem))
                assertTrue("expected 403, got $s403", s403.contains("403"))
                // Upstream should never have received any of the refused requests
                assertEquals(0, srv.received.size)
            }
        }
    }

    @Test
    fun privateAndLoopbackAddressesRefusedWith403() {
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("10.0.0.1")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("172.16.0.1")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("192.168.1.1")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("169.254.169.254")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("100.64.0.1")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("::1")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("fc00::1")))
        assertTrue(KeyProxy.isBlockedAddress(InetAddress.getByName("fe80::1")))
        // An IPv4 address in an IPv6 one: NAT64, 6to4, compatible, mapped.
        for (a in listOf("64:ff9b::a00:1", "64:ff9b::7f00:1", "2002:a00:1::", "::10.0.0.1", "::ffff:10.0.0.1", "::ffff:0:7f00:1", "::ffff:0:a9fe:a9fe", "64:ff9b:1::7f00:1", "64:ff9b:1::a00:1")) assertTrue(a, KeyProxy.isBlockedAddress(InetAddress.getByName(a)))
        for (a in listOf("64:ff9b::101:101", "2002:101:101::", "2606:4700::1111")) assertFalse(a, KeyProxy.isBlockedAddress(InetAddress.getByName(a)))
        assertFalse(KeyProxy.isBlockedAddress(InetAddress.getByName("1.1.1.1")))
        assertFalse(KeyProxy.isBlockedAddress(InetAddress.getByName("93.184.216.34")))

        KeyProxy(
            secrets = emptyList(),
            resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
            allowPrivate = false,
        ).use { proxy ->
            val (status, sock) = connectThroughProxy(proxy, "internal.example.com", 443, trustPem(proxy.caPem))
            assertTrue("expected 403, got $status", status.contains("403"))
            assertNull(sock)
        }
    }

    @Test
    fun telegramHasItsTokenInThePath() {
        val placeholder = KeyProxy.newPlaceholder()
        TestTlsServer("api.telegram.org").use { srv ->
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("Bot", placeholder, secretVal, listOf("api.telegram.org"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) }, upstreamPort = { _, _ -> srv.port }, allowPrivate = true, upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                connectThroughProxy(proxy, "api.telegram.org", 443, trustPem(proxy.caPem)).second!!.use { sock ->
                    sock.outputStream.write("GET /bot$placeholder/sendMessage?text=$placeholder HTTP/1.1\r\nHost: api.telegram.org\r\nConnection: close\r\n\r\n".toByteArray())
                    sock.outputStream.flush()
                    readHttpResp(BufferedInputStream(sock.inputStream))
                }
                assertEquals("/bot$secretVal/sendMessage?text=$placeholder", srv.received.single().target)
            }
        }
    }

    @Test
    fun controlLinkLifecycleAndStartupTimeout() {
        // 1. Control link holds proxy open and closes it on EOF
        val proxy = KeyProxy(secrets = emptyList(), startTimeoutMs = 5_000L)
        try {
            // Wrong password does not attach or close proxy
            Socket("127.0.0.1", proxy.port).use { bad ->
                bad.soTimeout = 1000
                bad.getOutputStream().write("MTTY-RUN wrong\n".toByteArray())
                bad.getOutputStream().flush()
                assertEquals(-1, bad.getInputStream().read())
            }
            assertFalse(proxy.isClosed)

            val ctrl = Socket("127.0.0.1", proxy.port)
            ctrl.soTimeout = 2000
            ctrl.getOutputStream().write("MTTY-RUN ${proxy.password}\n".toByteArray())
            ctrl.getOutputStream().flush()
            val line = ByteArray(3)
            assertEquals(3, ctrl.getInputStream().read(line))
            assertEquals("ok\n", String(line))
            assertFalse(proxy.isClosed)

            ctrl.close()
            val deadline = System.currentTimeMillis() + 2000
            while (!proxy.isClosed && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertTrue(proxy.isClosed)
        } finally {
            proxy.close()
        }

        // 2. Startup timeout closes proxy when no control link arrives
        val orphan = KeyProxy(secrets = emptyList(), startTimeoutMs = 150L)
        try {
            val deadline = System.currentTimeMillis() + 2000
            while (!orphan.isClosed && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertTrue(orphan.isClosed)
        } finally {
            orphan.close()
        }
    }

    @Test
    fun keyKindsHostsAndPublicHostValidation() {
        assertTrue(KeyKinds.of("github").hosts.contains("api.github.com"))
        assertTrue(KeyKinds.of("openai").hosts.contains("api.openai.com"))
        assertTrue(KeyKinds.of("aws").hosts.isEmpty())
        assertTrue(KeyKinds.of("tailscale").hosts.isEmpty())
        assertTrue(KeyKinds.of("database").hosts.isEmpty())
        assertTrue(KeyKinds.of("signing").hosts.isEmpty())

        assertTrue(hostMatches("api.huggingface.co", "*.huggingface.co"))
        assertFalse(hostMatches("evilhuggingface.co", "*.huggingface.co"))
        assertTrue(hostMatches("API.GITHUB.COM", "api.github.com"))

        assertEquals("git.corp.example", publicHost("https://git.corp.example/org/repo"))
        assertEquals("abc.supabase.co", publicHost("https://abc.supabase.co:443"))
        assertNull(publicHost("http://127.0.0.1"))
        assertNull(publicHost("https://192.168.1.5"))
        assertNull(publicHost("https://mybox.local"))
        assertNull(publicHost("https://localhost"))
        assertNull(publicHost("https://git.corp.example:8443"))

        val supa = StoredKey("S", "supabase", 1L, "", "", false, listOf(KeyField("URL", "SUPABASE_URL", false), KeyField("Key", "SUPABASE_SERVICE_ROLE_KEY", true)))
        val hosts = hostsFor(supa, KeyContents("", listOf("https://proj.supabase.co".toByteArray(), secretVal.toByteArray())))
        assertTrue("proj.supabase.co" in hosts)
        assertTrue("api.supabase.com" in hosts)
    }

    @Test
    fun keyDeskRunUsesProxyAndDirectFlagAndCardLabel() {
        val dir = Files.createTempDirectory("mtty-keyproxy-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val sealer = object : Sealer {
                override fun seal(plain: ByteArray) = plain.copyOf()
                override fun open(sealed: ByteArray) = sealed.copyOf()
            }
            val vault = KeyVault(File(dir, "keys.json"), sealer)
            vault.put(KeyDraft("GH", "github", listOf(KeyField("Token", "GITHUB_TOKEN") to secretVal.toByteArray()), ask = true))
            vault.put(KeyDraft("AWS", "aws", listOf(KeyField("ID", "AWS_ACCESS_KEY_ID", false) to "id1".toByteArray(), KeyField("Secret", "AWS_SECRET_ACCESS_KEY", true) to secretVal.toByteArray()), ask = true))

            val lastAnswer = AtomicReference<JSONObject>()
            var latch = CountDownLatch(1)
            val desk = KeyDesk(vault, KeyFiles { dir }, { dir }, scope, Dispatchers.IO) { ans ->
                lastAnswer.set(ans)
                latch.countDown()
            }

            // 1. Proxied run with "Ask each time": card says staysInMtty = true, run file has placeholder + proxy
            desk.take(JSONObject().put("req", 1).put("what", "run").put("names", "GH").put("command", "curl https://api.github.com"))
            waitUntil { desk.asks.value.size == 1 }
            val ask1 = desk.asks.value.single()
            assertEquals(true, ask1.staysInMtty)
            desk.allow(ask1)
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            val path1 = lastAnswer.get().getString("path")
            val json1 = JSONObject(File(dir, path1.removePrefix("/")).readText())
            val field1 = json1.getJSONArray("keys").getJSONObject(0).getJSONArray("fields").getJSONObject(0)
            assertTrue(field1.optBoolean("placeholder"))
            assertTrue(field1.getString("value").startsWith("mtty_key_"))
            assertFalse(field1.getString("value") == secretVal)
            val proxyObj = json1.getJSONObject("proxy")
            assertTrue(proxyObj.getString("url").startsWith("http://run:"))
            assertTrue(proxyObj.getString("ca").contains("BEGIN CERTIFICATE"))

            // 2. Direct run: card says staysInMtty = false, run file has real value and no proxy
            latch = CountDownLatch(1)
            desk.take(JSONObject().put("req", 2).put("what", "run").put("names", "GH").put("direct", true).put("command", "curl https://api.github.com"))
            waitUntil { desk.asks.value.size == 1 }
            val ask2 = desk.asks.value.single()
            assertEquals(false, ask2.staysInMtty)
            desk.allow(ask2)
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            val path2 = lastAnswer.get().getString("path")
            val json2 = JSONObject(File(dir, path2.removePrefix("/")).readText())
            val field2 = json2.getJSONArray("keys").getJSONObject(0).getJSONArray("fields").getJSONObject(0)
            assertFalse(field2.optBoolean("placeholder"))
            assertEquals(secretVal, field2.getString("value"))
            assertFalse(json2.has("proxy"))

            // 3. AWS key (no https hosts): card says staysInMtty = false
            desk.take(JSONObject().put("req", 3).put("what", "run").put("names", "AWS").put("command", "aws s3 ls"))
            waitUntil { desk.asks.value.size == 1 }
            assertEquals(false, desk.asks.value.single().staysInMtty)
            latch = CountDownLatch(1)
            desk.refuse(desk.asks.value.single())
            assertTrue(latch.await(3, TimeUnit.SECONDS)) // its answer must not count for the next step

            // 4. Value with a line end: not a placeholder and card does not say "stays"
            val multiline = "line1\nline2"
            vault.put(KeyDraft("GHNL", "github", listOf(KeyField("Token", "GITHUB_TOKEN") to multiline.toByteArray()), ask = true))
            latch = CountDownLatch(1)
            desk.take(JSONObject().put("req", 4).put("what", "run").put("names", "GHNL").put("command", "curl https://api.github.com"))
            waitUntil { desk.asks.value.size == 1 }
            val ask4 = desk.asks.value.single()
            assertEquals(false, ask4.staysInMtty)
            desk.allow(ask4)
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            val json4 = JSONObject(File(dir, lastAnswer.get().getString("path").removePrefix("/")).readText())
            val field4 = json4.getJSONArray("keys").getJSONObject(0).getJSONArray("fields").getJSONObject(0)
            assertFalse(field4.optBoolean("placeholder"))
            assertEquals(multiline, field4.getString("value"))
            assertFalse(json4.has("proxy"))
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun certChainHasMatchingSkiAkiAndPassesStrictVerify() {
        val placeholder = KeyProxy.newPlaceholder()
        TestTlsServer("api.example.com").use { srv ->
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> srv.port },
                allowPrivate = true,
                upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                val (_, tls) = connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem))
                val leaf = tls!!.use { it.session.peerCertificates[0] as X509Certificate }
                val ca = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(proxy.caPem.toByteArray())) as X509Certificate

                val caSkiExt = ca.getExtensionValue("2.5.29.14")
                val leafAkiExt = leaf.getExtensionValue("2.5.29.35")
                assertNotNull("CA missing SKI", caSkiExt)
                assertNotNull("leaf missing AKI", leafAkiExt)
                val ski = org.bouncycastle.asn1.ASN1OctetString.getInstance(
                    ASN1Primitive.fromByteArray(org.bouncycastle.asn1.ASN1OctetString.getInstance(caSkiExt).octets)
                ).octets
                val akiSeq = org.bouncycastle.asn1.ASN1Sequence.getInstance(
                    ASN1Primitive.fromByteArray(org.bouncycastle.asn1.ASN1OctetString.getInstance(leafAkiExt).octets)
                )
                val aki = org.bouncycastle.asn1.ASN1OctetString.getInstance(
                    org.bouncycastle.asn1.ASN1TaggedObject.getInstance(akiSeq.getObjectAt(0)), false
                ).octets
                assertTrue("CA SKI and leaf AKI differ", ski.contentEquals(aki))

                val dir = Files.createTempDirectory("mtty-x509-strict").toFile()
                try {
                    val caFile = File(dir, "ca.pem").apply { writeText(proxy.caPem) }
                    val leafPem = "-----BEGIN CERTIFICATE-----\n" +
                        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(leaf.encoded) +
                        "\n-----END CERTIFICATE-----\n"
                    val leafFile = File(dir, "leaf.pem").apply { writeText(leafPem) }
                    val p = ProcessBuilder("openssl", "verify", "-x509_strict", "-CAfile", caFile.path, leafFile.path)
                        .redirectErrorStream(true).start()
                    val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
                    assertEquals("openssl verify -x509_strict failed: $out", 0, p.waitFor())
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    }

    @Test
    fun traceRefusedWith405AndExpect100ContinueHandledLocally() {
        val placeholder = KeyProxy.newPlaceholder()
        TestTlsServer("api.example.com").use { srv ->
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> srv.port },
                allowPrivate = true,
                upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                // TRACE -> 405, never forwarded
                connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem)).second!!.use { sock ->
                    sock.outputStream.write("TRACE /echo HTTP/1.1\r\nHost: api.example.com\r\n\r\n".toByteArray())
                    sock.outputStream.flush()
                    assertTrue(readLineCrlf(BufferedInputStream(sock.inputStream))!!.contains("405"))
                }
                assertTrue(srv.received.isEmpty())

                // Expect: 100-continue gets 100 immediately before body, and header is not forwarded
                connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem)).second!!.use { sock ->
                    sock.soTimeout = 3000
                    val inp = BufferedInputStream(sock.inputStream)
                    sock.outputStream.write(
                        ("POST /up HTTP/1.1\r\nHost: api.example.com\r\nExpect: 100-continue\r\n" +
                            "Content-Length: 5\r\nConnection: close\r\n\r\n").toByteArray()
                    )
                    sock.outputStream.flush()
                    val interim = readLineCrlf(inp)!!
                    assertTrue("expected 100 Continue, got $interim", interim.contains("100"))
                    while (true) { val l = readLineCrlf(inp); if (l.isNullOrEmpty()) break }

                    sock.outputStream.write("hello".toByteArray())
                    sock.outputStream.flush()
                    val finalResp = readHttpResp(inp)
                    assertTrue(finalResp.statusLine.contains("200"))
                }
                assertEquals(1, srv.received.size)
                assertEquals("hello", String(srv.received[0].body))
                assertNull(srv.received[0].headers["expect"])
            }
        }
    }

    @Test
    fun rebuiltBasicHeaderEchoMasked() {
        val placeholder = KeyProxy.newPlaceholder()
        val rebuiltB64 = Base64.getEncoder().encodeToString("user:$secretVal".toByteArray()).trimEnd('=')
        TestTlsServer("api.example.com").use { srv ->
            srv.handler = { req, out ->
                val auth = req.headers["authorization"].orEmpty()
                val body = "echo=$auth"
                out.write(
                    ("HTTP/1.1 200 OK\r\nX-Echo: $auth\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray()
                )
                out.flush()
            }
            KeyProxy(
                secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> srv.port },
                allowPrivate = true,
                upstreamSsl = srv.trustFactory,
            ).use { proxy ->
                connectThroughProxy(proxy, "api.example.com", 443, trustPem(proxy.caPem)).second!!.use { sock ->
                    val basicIn = Base64.getEncoder().encodeToString("user:$placeholder".toByteArray())
                    sock.outputStream.write(
                        ("GET /basic HTTP/1.1\r\nHost: api.example.com\r\nAuthorization: Basic $basicIn\r\nConnection: close\r\n\r\n").toByteArray()
                    )
                    sock.outputStream.flush()
                    val r = readHttpResp(BufferedInputStream(sock.inputStream))
                    assertFalse("rebuilt Basic leaked in header: ${r.headers["x-echo"]}", rebuiltB64 in r.headers["x-echo"].orEmpty())
                    assertFalse("rebuilt Basic leaked in body: ${r.body}", rebuiltB64 in r.body)
                    assertTrue(r.headers["x-echo"].orEmpty().contains("[key]"))
                    assertTrue(r.body.contains("[key]"))
                }
            }
        }
    }

    @Test
    fun plainTunnelOneSidedTrafficOutlivesIdleAndEndsWhenBothQuiet() {
        val placeholder = KeyProxy.newPlaceholder()
        val releaseServer = CountDownLatch(1)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { plainSrv ->
            val srvThread = Thread {
                try {
                    plainSrv.accept().use { s ->
                        repeat(6) { i ->
                            s.outputStream.write('a'.code + i)
                            s.outputStream.flush()
                            Thread.sleep(70)
                        }
                        releaseServer.await(5, TimeUnit.SECONDS)
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            KeyProxy(
                secrets = listOf(KeyProxy.Secret("K", placeholder, secretVal, listOf("api.example.com"))),
                idleTimeoutMs = 200,
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                upstreamPort = { _, _ -> plainSrv.localPort },
                allowPrivate = true,
            ).use { proxy ->
                Socket("127.0.0.1", proxy.port).use { raw ->
                    raw.soTimeout = 2000
                    val creds = Base64.getEncoder().encodeToString("run:${proxy.password}".toByteArray())
                    raw.outputStream.write(
                        ("CONNECT other.example.org:443 HTTP/1.1\r\nHost: other.example.org:443\r\nProxy-Authorization: Basic $creds\r\n\r\n").toByteArray()
                    )
                    raw.outputStream.flush()
                    val inp = BufferedInputStream(raw.inputStream)
                    assertTrue(readLineCrlf(inp)!!.contains("200"))
                    while (true) { val l = readLineCrlf(inp); if (l.isNullOrEmpty()) break }

                    // Client sends nothing; server drips 6 bytes over ~420ms (> 200ms idle timeout).
                    val got = ByteArray(6)
                    for (i in got.indices) {
                        val b = inp.read()
                        assertTrue("tunnel closed early at byte $i", b >= 0)
                        got[i] = b.toByte()
                    }
                    assertEquals("abcdef", String(got))

                    // Both sides now quiet -> tunnel closes after idle timeout.
                    assertEquals(-1, inp.read())
                }
            }
            releaseServer.countDown()
            srvThread.join(1000)
        }
    }

    private fun waitUntil(cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3000
        while (!cond() && System.currentTimeMillis() < deadline) Thread.sleep(15)
        assertTrue(cond())
    }

    companion object {
        private fun readLineCrlf(inp: InputStream): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = inp.read()
                if (b < 0) return null
                if (b == '\r'.code) {
                    if (inp.read() != '\n'.code) return null
                    return String(buf.toByteArray(), Charsets.ISO_8859_1)
                }
                buf.write(b)
            }
        }

        private fun readExact(inp: InputStream, len: Int): ByteArray {
            val out = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = inp.read(out, off, len - off)
                if (n < 0) break
                off += n
            }
            return out
        }

        private fun readChunked(inp: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                val line = readLineCrlf(inp) ?: break
                val size = line.substringBefore(';').trim().toInt(16)
                if (size == 0) {
                    while (true) {
                        val t = readLineCrlf(inp) ?: break
                        if (t.isEmpty()) break
                    }
                    break
                }
                out.write(readExact(inp, size))
                readLineCrlf(inp)
            }
            return out.toByteArray()
        }

        private fun selfSigned(rng: SecureRandom, kp: java.security.KeyPair, host: String): X509Certificate {
            val now = System.currentTimeMillis()
            val sigAlg = DERSequence(ASN1ObjectIdentifier("1.2.840.10045.4.3.2"))
            val name = DERSequence(DERSet(DERSequence(arrayOf<ASN1Encodable>(ASN1ObjectIdentifier("2.5.4.3"), DERUTF8String(host)))))
            val san = DERSequence(arrayOf<ASN1Encodable>(
                ASN1ObjectIdentifier("2.5.29.17"),
                DEROctetString(DERSequence(DERTaggedObject(false, 2, DEROctetString(host.toByteArray(Charsets.US_ASCII)))).encoded),
            ))
            val tbs = DERSequence(ASN1EncodableVector().apply {
                add(DERTaggedObject(true, 0, ASN1Integer(2)))
                add(ASN1Integer(BigInteger(64, rng).add(BigInteger.ONE)))
                add(sigAlg)
                add(name)
                add(DERSequence(arrayOf<ASN1Encodable>(ASN1UTCTime(Date(now - 3_600_000L)), ASN1UTCTime(Date(now + 86_400_000L)))))
                add(name)
                add(ASN1Primitive.fromByteArray(kp.public.encoded))
                add(DERTaggedObject(true, 3, DERSequence(san)))
            })
            val sig = Signature.getInstance("SHA256withECDSA").run {
                initSign(kp.private, rng); update(tbs.encoded); sign()
            }
            val cert = DERSequence(arrayOf<ASN1Encodable>(tbs, sigAlg, DERBitString(sig)))
            return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cert.encoded)) as X509Certificate
        }
    }
}
