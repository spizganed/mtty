package com.spizganed.mtty.keys

import android.annotation.SuppressLint
import android.os.Build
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
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Per-run HTTPS CONNECT proxy on 127.0.0.1. For hosts of this run's secrets (port 443 only), it terminates TLS with an
 * in-memory EC P-256 CA and per-host leaf certificate, substitutes placeholders in headers (including Basic auth) and
 * request-line queries, and masks secret values out of response headers and bodies. Other hosts pass through untouched
 * as a plain TCP tunnel. Private, loopback and link-local destinations are refused (403).
 *
 * Lifecycle: `mtty-key` opens one TCP link, sends `MTTY-RUN <password>\n`, reads `ok\n`, and holds the link open while
 * the command runs. Closing that link closes the proxy and all active connections. If no control link arrives within
 * [startTimeoutMs], the proxy closes itself.
 */
class KeyProxy internal constructor(
    private val secrets: List<Secret>,
    private val startTimeoutMs: Long = START_TIMEOUT_MS,
    private val idleTimeoutMs: Int = IDLE_MS,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val upstreamPort: (String, Int) -> Int = { _, p -> p },
    private val allowPrivate: Boolean = false,
    private val upstreamSsl: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) : Closeable {

    class Secret(val name: String, val placeholder: String, val value: String, val hosts: List<String>)

    private val rng = SecureRandom()
    val password: String = randomHex(rng, 16)
    private val passwordBytes = password.toByteArray(Charsets.US_ASCII)
    private val authExpected = "run:$password".toByteArray(Charsets.US_ASCII)

    private val caKey: KeyPair = genEcKey(rng)
    private val caCert: X509Certificate = signCert(rng, caKey, "mtty run CA", caKey.public, ca = true, sanHost = null)
    val caPem: String = toPem(caCert)

    private val leafContexts = ConcurrentHashMap<String, SSLContext>()
    private val maskPatterns: List<Pair<ByteArray, ByteArray>> = buildMaskPatterns(secrets)

    private val server = ServerSocket(0, MAX_LINKS, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort
    val url: String get() = "http://run:$password@127.0.0.1:$port"

    private val closed = AtomicBoolean(false)
    private val controlAttached = AtomicBoolean(false)
    private val open = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val permits = Semaphore(MAX_LINKS)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "mtty-key-proxy").apply { isDaemon = true } }

    init {
        pool.execute { acceptLoop() }
        pool.execute {
            try {
                Thread.sleep(startTimeoutMs)
                if (!controlAttached.get()) close()
            } catch (_: InterruptedException) {
            }
        }
    }

    val isClosed: Boolean get() = closed.get()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        // Not toList(): with one entry that goes away in between, it throws.
        for (s in open) runCatching { s.close() }
        open.clear()
        pool.shutdownNow()
    }

    private fun track(s: Socket) {
        open.add(s) // before the look: close() ends what is in the set
        if (closed.get()) {
            untrack(s)
            throw IOException("closed")
        }
    }

    private fun untrack(s: Socket) {
        open.remove(s)
        runCatching { s.close() }
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val client = try { server.accept() } catch (_: IOException) { break }
            if (closed.get()) { runCatching { client.close() }; break }
            try { pool.execute { handleInitial(client) } } catch (_: java.util.concurrent.RejectedExecutionException) { runCatching { client.close() }; break }
        }
    }

    private fun handleInitial(client: Socket) {
        try {
            track(client)
            client.soTimeout = minOf(idleTimeoutMs, HELLO_MS) // until it shows the password
            val input = client.getInputStream()
            val firstLine = readFirstLine(input) ?: return
            if (firstLine.startsWith(CONTROL_PREFIX)) {
                handleControl(client, input, firstLine.removePrefix(CONTROL_PREFIX))
                return
            }
            if (!permits.tryAcquire()) {
                writeStatus(client.getOutputStream(), 503, "Service Unavailable")
                return
            }
            try {
                handleProxy(client, input, firstLine)
            } finally {
                permits.release()
            }
        } catch (_: Exception) {
            // Never log headers, paths or values.
        } finally {
            untrack(client)
        }
    }

    private fun handleControl(client: Socket, input: InputStream, given: String) {
        val ok = MessageDigest.isEqual(given.toByteArray(Charsets.US_ASCII), passwordBytes)
        if (!ok || !controlAttached.compareAndSet(false, true)) return
        try {
            client.soTimeout = 0 // Command may run longer than the idle timeout.
            val out = client.getOutputStream()
            out.write("ok\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            val buf = ByteArray(64)
            while (!closed.get()) {
                if (input.read(buf) < 0) break
            }
        } catch (_: IOException) {
        } finally {
            close()
        }
    }

    private fun handleProxy(client: Socket, input: InputStream, requestLine: String) {
        val clientOut = client.getOutputStream()
        val headers = readHeaders(input, requestLine.length + 2) ?: run {
            writeStatus(clientOut, 400, "Bad Request")
            return
        }
        val auth = headers.firstOrNull { it.first.equals("Proxy-Authorization", true) }?.second
        if (!checkProxyAuth(auth)) {
            clientOut.write(
                ("HTTP/1.1 407 Proxy Authentication Required\r\n" +
                    "Proxy-Authenticate: Basic realm=\"mtty\"\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
            )
            clientOut.flush()
            return
        }
        client.soTimeout = idleTimeoutMs
        val parts = requestLine.split(' ')
        if (parts.size != 3 || parts[0] != "CONNECT" || (!parts[2].equals("HTTP/1.1", true) && !parts[2].equals("HTTP/1.0", true))) {
            writeStatus(clientOut, 405, "Method Not Allowed")
            return
        }
        val (host, port) = parseAuthority(parts[1]) ?: run {
            writeStatus(clientOut, 400, "Bad Request")
            return
        }
        val active = secretsFor(host)
        if (active.isNotEmpty() && port != 443) {
            writeStatus(clientOut, 403, "Forbidden")
            return
        }
        val resolved = try { resolve(host) } catch (_: Exception) {
            writeStatus(clientOut, 502, "Bad Gateway")
            return
        }
        if (resolved.isEmpty() || (!allowPrivate && resolved.any(::isBlockedAddress))) {
            writeStatus(clientOut, 403, "Forbidden")
            return
        }
        val targetPort = upstreamPort(host, port)
        val rawUpstream = Socket()
        try {
            track(rawUpstream)
            rawUpstream.connect(InetSocketAddress(resolved.first(), targetPort), CONNECT_TIMEOUT_MS)
            rawUpstream.soTimeout = idleTimeoutMs
        } catch (_: IOException) {
            untrack(rawUpstream)
            writeStatus(clientOut, 502, "Bad Gateway")
            return
        }
        try {
            if (active.isEmpty()) {
                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
                clientOut.flush()
                tunnelPlain(client, input, rawUpstream)
            } else {
                mitmHttps(client, clientOut, rawUpstream, host, targetPort, active)
            }
        } finally {
            untrack(rawUpstream)
        }
    }

    private fun tunnelPlain(client: Socket, clientIn: InputStream, upstream: Socket) {
        val upIn = upstream.getInputStream()
        val upOut = upstream.getOutputStream()
        val clientOut = client.getOutputStream()
        // One direction can be quiet for long: a download sends nothing up.
        val last = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
        val t = pool.submit {
            try { copyStream(upIn, clientOut, last) } catch (_: IOException) { } finally { runCatching { client.shutdownOutput() } }
        }
        try {
            copyStream(clientIn, upOut, last)
        } catch (_: IOException) {
        } finally {
            runCatching { upstream.shutdownOutput() }
            runCatching { t.get() }
        }
    }

    private fun mitmHttps(client: Socket, clientOut: OutputStream, rawUpstream: Socket, host: String, port: Int, active: List<Secret>) {
        val upstreamTls = (upstreamSsl.createSocket(rawUpstream, host, port, true) as SSLSocket).apply {
            soTimeout = idleTimeoutMs
            sslParameters = sslParameters.also { sp ->
                sp.endpointIdentificationAlgorithm = "HTTPS"
                if (isDnsHost(host)) sp.serverNames = listOf(SNIHostName(host))
                setAlpnHttp11(sp)
            }
        }
        try {
            upstreamTls.startHandshake()
        } catch (_: Exception) {
            writeStatus(clientOut, 502, "Bad Gateway")
            return
        }
        clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
        clientOut.flush()

        val clientTls = (leafContext(host).socketFactory.createSocket(client, null, client.port, true) as SSLSocket).apply {
            useClientMode = false
            soTimeout = idleTimeoutMs
            sslParameters = sslParameters.also { setAlpnHttp11(it) }
        }
        try {
            clientTls.startHandshake()
            proxyHttp11(clientTls, upstreamTls, host, active)
        } finally {
            runCatching { clientTls.close() }
            runCatching { upstreamTls.close() }
        }
    }

    private fun proxyHttp11(client: SSLSocket, upstream: SSLSocket, connectHost: String, active: List<Secret>) {
        val cIn = BufferedInputStream(client.getInputStream(), 8192)
        val cOut = client.getOutputStream()
        val uIn = BufferedInputStream(upstream.getInputStream(), 8192)
        val uOut = upstream.getOutputStream()

        while (!closed.get()) {
            val reqLine = readStrictLine(cIn, HEADER_MAX) ?: return
            if (reqLine.isEmpty()) { writeStatus(cOut, 400, "Bad Request"); return }
            val parts = reqLine.split(' ')
            if (parts.size != 3) { writeStatus(cOut, 400, "Bad Request"); return }
            val method = parts[0]
            val target = parts[1]
            val version = parts[2]
            if (version != "HTTP/1.1" && version != "HTTP/1.0") { writeStatus(cOut, 505, "HTTP Version Not Supported"); return }
            if (method.isEmpty() || method.any { !isTokenChar(it) }) { writeStatus(cOut, 400, "Bad Request"); return }
            if (method == "TRACE") { writeStatus(cOut, 405, "Method Not Allowed"); return } // it sends the headers back

            val headers = readHeaders(cIn, reqLine.length + 2) ?: run { writeStatus(cOut, 400, "Bad Request"); return }

            // Refuse Upgrade
            if (headers.any { it.first.equals("Upgrade", true) } || hasConnectionToken(headers, "upgrade")) {
                writeStatus(cOut, 501, "Not Implemented")
                return
            }

            // Host must match CONNECT host
            val hostHeaders = headers.filter { it.first.equals("Host", true) }
            if (hostHeaders.size != 1 || !hostHeaderMatches(hostHeaders[0].second, connectHost)) {
                writeStatus(cOut, 421, "Misdirected Request")
                return
            }

            // Request smuggling guards
            val clHeaders = headers.filter { it.first.equals("Content-Length", true) }
            val teHeaders = headers.filter { it.first.equals("Transfer-Encoding", true) }
            if (clHeaders.isNotEmpty() && teHeaders.isNotEmpty()) {
                writeStatus(cOut, 400, "Bad Request")
                return
            }
            var contentLength: Long = -1
            if (clHeaders.isNotEmpty()) {
                val parsed = parseContentLengths(clHeaders.map { it.second })
                if (parsed == null) { writeStatus(cOut, 400, "Bad Request"); return }
                contentLength = parsed
            }
            var chunkedReq = false
            if (teHeaders.isNotEmpty()) {
                if (teHeaders.size != 1 || !teHeaders[0].second.trim().equals("chunked", true)) {
                    writeStatus(cOut, 400, "Bad Request")
                    return
                }
                chunkedReq = true
            }

            val clientWantsClose = version == "HTTP/1.0" && !hasConnectionToken(headers, "keep-alive") || hasConnectionToken(headers, "close")

            // The value goes only where a login belongs: a message, a file name or a note with it would show it to others.
            val newTarget = replaceTarget(connectHost, target, active)
            val reqBuf = StringBuilder()
            reqBuf.append(method).append(' ').append(newTarget).append(' ').append(version).append("\r\n")
            var clWritten = false
            var masks = maskPatterns
            for ((k, v) in headers) {
                when {
                    k.equals("Accept-Encoding", true) -> continue
                    // The body is read before the answer of the service: the client must not wait for its yes.
                    k.equals("Expect", true) -> if (v.trim().equals("100-continue", true)) { cOut.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII)); cOut.flush() }
                    k.equals("Content-Length", true) -> {
                        if (!clWritten) {
                            reqBuf.append("Content-Length: ").append(contentLength).append("\r\n")
                            clWritten = true
                        }
                    }
                    k.equals("Host", true) || k.equals("Transfer-Encoding", true) || k.equals("Connection", true) -> {
                        reqBuf.append(k).append(": ").append(v).append("\r\n")
                    }
                    else -> {
                        val replaced = replaceHeaderValue(k, v, active)
                        if (replaced != v && replaced.startsWith("Basic ")) { // the value with the user before it has another base64
                            val b64 = replaced.substring(6).trimEnd('=')
                            masks = listOf(b64.toByteArray(Charsets.US_ASCII) to "[key]".toByteArray(Charsets.US_ASCII)) + maskPatterns
                        }
                        reqBuf.append(k).append(": ").append(replaced).append("\r\n")
                    }
                }
            }
            reqBuf.append("Accept-Encoding: identity\r\n\r\n")
            uOut.write(reqBuf.toString().toByteArray(Charsets.ISO_8859_1))

            // Stream request body untouched
            if (chunkedReq) {
                if (!forwardChunked(cIn, uOut)) return
            } else if (contentLength > 0) {
                if (!copyExact(cIn, uOut, contentLength)) return
            }
            uOut.flush()

            // Read upstream response (loop over 1xx interim responses)
            var statusCode: Int
            var statusLine: String
            var respHeaders: List<Pair<String, String>>
            while (true) {
                statusLine = readStrictLine(uIn, HEADER_MAX) ?: return
                val sp = statusLine.split(' ', limit = 3)
                statusCode = sp.getOrNull(1)?.toIntOrNull() ?: return
                respHeaders = readHeaders(uIn, statusLine.length + 2) ?: return
                if (statusCode in 100..199 && statusCode != 101) {
                    writeHeaderBlock(cOut, statusLine, maskHeaders(respHeaders, masks))
                    cOut.flush()
                    continue
                }
                break
            }
            if (statusCode == 101) return // Never allow Upgrade

            val upstreamChunked = respHeaders.any { it.first.equals("Transfer-Encoding", true) && it.second.trim().equals("chunked", true) }
            val upstreamCl = if (!upstreamChunked) parseContentLengths(respHeaders.filter { it.first.equals("Content-Length", true) }.map { it.second }) else null
            val noBody = method.equals("HEAD", true) || statusCode in 100..199 || statusCode == 204 || statusCode == 304
            val upstreamClose = hasConnectionToken(respHeaders, "close") || statusLine.startsWith("HTTP/1.0") && !hasConnectionToken(respHeaders, "keep-alive")
            val closeDelimited = !noBody && !upstreamChunked && upstreamCl == null

            val maskedHeaders = maskHeaders(respHeaders, masks)
            if (noBody) {
                writeHeaderBlock(cOut, statusLine, maskedHeaders)
                cOut.flush()
            } else if (version == "HTTP/1.1") {
                val outHeaders = maskedHeaders.filterNot { it.first.equals("Content-Length", true) || it.first.equals("Transfer-Encoding", true) } + ("Transfer-Encoding" to "chunked")
                writeHeaderBlock(cOut, statusLine, outHeaders)
                val mw = MaskingWriter(masks, cOut, chunked = true)
                val ok = when {
                    upstreamChunked -> readChunkedBody(uIn) { buf, off, len -> mw.write(buf, off, len) }
                    upstreamCl != null -> readExactBody(uIn, upstreamCl) { buf, off, len -> mw.write(buf, off, len) }
                    else -> readToEofBody(uIn) { buf, off, len -> mw.write(buf, off, len) }
                }
                if (!ok) return
                mw.finish()
                cOut.flush()
            } else {
                val outHeaders = maskedHeaders.filterNot { it.first.equals("Content-Length", true) || it.first.equals("Transfer-Encoding", true) || it.first.equals("Connection", true) } + ("Connection" to "close")
                writeHeaderBlock(cOut, statusLine, outHeaders)
                val mw = MaskingWriter(masks, cOut, chunked = false)
                val ok = when {
                    upstreamChunked -> readChunkedBody(uIn) { buf, off, len -> mw.write(buf, off, len) }
                    upstreamCl != null -> readExactBody(uIn, upstreamCl) { buf, off, len -> mw.write(buf, off, len) }
                    else -> readToEofBody(uIn) { buf, off, len -> mw.write(buf, off, len) }
                }
                if (!ok) return
                mw.finish()
                cOut.flush()
                return
            }

            if (clientWantsClose || upstreamClose || closeDelimited) return
        }
    }

    private fun maskHeaders(headers: List<Pair<String, String>>, masks: List<Pair<ByteArray, ByteArray>>): List<Pair<String, String>> {
        val maskStrings = masks.map { String(it.first, Charsets.ISO_8859_1) to String(it.second, Charsets.ISO_8859_1) }
        return headers.map { (k, v) ->
            var cur = v
            for ((pat, rep) in maskStrings) {
                if (pat in cur) cur = cur.replace(pat, rep)
            }
            k to cur
        }
    }

    private fun writeHeaderBlock(out: OutputStream, firstLine: String, headers: List<Pair<String, String>>) {
        val sb = StringBuilder()
        sb.append(firstLine).append("\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun checkProxyAuth(header: String?): Boolean {
        if (header == null || !header.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = try { Base64.getDecoder().decode(header.substring(6).trim()) } catch (_: Exception) { return false }
        return MessageDigest.isEqual(decoded, authExpected)
    }

    private fun secretsFor(host: String): List<Secret> = secrets.filter { s -> s.hosts.any { hostMatches(host, it) } }

    private fun leafContext(host: String): SSLContext = leafContexts.computeIfAbsent(host.lowercase(Locale.ROOT)) { h ->
        val kp = genEcKey(rng)
        val leaf = signCert(rng, caKey, h, kp.public, ca = false, sanHost = h)
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("leaf", kp.private, charArrayOf(), arrayOf(leaf, caCert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, charArrayOf()) }
        SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, rng) }
    }

    private fun writeStatus(out: OutputStream, code: Int, reason: String) {
        out.write("HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    companion object {
        const val START_TIMEOUT_MS = 15_000L
        const val IDLE_MS = 300_000
        private const val HELLO_MS = 10_000
        const val HEADER_MAX = 64 * 1024
        const val MAX_LINKS = 64
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val CONTROL_PREFIX = "MTTY-RUN "
        private const val MIN_MASK_LEN = 6

        private val OID_ECDSA_SHA256 = ASN1ObjectIdentifier("1.2.840.10045.4.3.2")
        private val OID_CN = ASN1ObjectIdentifier("2.5.4.3")
        private val OID_BASIC_CONSTRAINTS = ASN1ObjectIdentifier("2.5.29.19")
        private val OID_KEY_USAGE = ASN1ObjectIdentifier("2.5.29.15")
        private val OID_SKI = ASN1ObjectIdentifier("2.5.29.14")
        private val OID_AKI = ASN1ObjectIdentifier("2.5.29.35")
        private val OID_SAN = ASN1ObjectIdentifier("2.5.29.17")
        private val OID_EKU = ASN1ObjectIdentifier("2.5.29.37")
        private val OID_SERVER_AUTH = ASN1ObjectIdentifier("1.3.6.1.5.5.7.3.1")

        fun newPlaceholder(rng: SecureRandom = SecureRandom()): String = "mtty_key_${randomHex(rng, 16)}"

        private fun randomHex(rng: SecureRandom, bytes: Int): String =
            ByteArray(bytes).also(rng::nextBytes).joinToString("") { "%02x".format(it) }

        @SuppressLint("NewApi")
        private fun setAlpnHttp11(sp: javax.net.ssl.SSLParameters) {
            if (Build.VERSION.SDK_INT == 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                sp.applicationProtocols = arrayOf("http/1.1")
            }
        }

        private fun genEcKey(rng: SecureRandom): KeyPair =
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rng) }.generateKeyPair()

        private fun signCert(
            rng: SecureRandom,
            issuerKey: KeyPair,
            cn: String,
            subjectPub: java.security.PublicKey,
            ca: Boolean,
            sanHost: String?,
        ): X509Certificate {
            val now = System.currentTimeMillis()
            val serial = BigInteger(127, rng).add(BigInteger.ONE)
            val sigAlg = DERSequence(OID_ECDSA_SHA256)
            val issuer = cnName("mtty run CA")
            val subject = cnName(cn)
            val validity = DERSequence(arrayOf<ASN1Encodable>(ASN1UTCTime(Date(now - 3_600_000L)), ASN1UTCTime(Date(now + 366 * 86_400_000L))))
            val spki = ASN1Primitive.fromByteArray(subjectPub.encoded)

            // Python 3.13 and newer refuse a certificate with no key identifiers.
            fun id(pub: java.security.PublicKey) = DEROctetString(MessageDigest.getInstance("SHA-1").digest(pub.encoded))
            val exts = ASN1EncodableVector()
            exts.add(ext(OID_SKI, false, id(subjectPub)))
            if (!ca) exts.add(ext(OID_AKI, false, DERSequence(DERTaggedObject(false, 0, id(issuerKey.public)))))
            if (ca) {
                exts.add(ext(OID_BASIC_CONSTRAINTS, true, DERSequence(ASN1Boolean.TRUE)))
                exts.add(ext(OID_KEY_USAGE, true, DERBitString(byteArrayOf(0x04), 2))) // keyCertSign
            } else {
                exts.add(ext(OID_BASIC_CONSTRAINTS, true, DERSequence()))
                exts.add(ext(OID_KEY_USAGE, true, DERBitString(byteArrayOf(0x80.toByte()), 7))) // digitalSignature
                exts.add(ext(OID_EKU, false, DERSequence(OID_SERVER_AUTH)))
                if (sanHost != null) {
                    exts.add(ext(OID_SAN, false, DERSequence(DERTaggedObject(false, 2, DEROctetString(sanHost.toByteArray(Charsets.US_ASCII))))))
                }
            }

            val tbsVec = ASN1EncodableVector().apply {
                add(DERTaggedObject(true, 0, ASN1Integer(2))) // v3
                add(ASN1Integer(serial))
                add(sigAlg)
                add(issuer)
                add(validity)
                add(subject)
                add(spki)
                add(DERTaggedObject(true, 3, DERSequence(exts)))
            }
            val tbs = DERSequence(tbsVec)
            val sig = Signature.getInstance("SHA256withECDSA").run {
                initSign(issuerKey.private, rng)
                update(tbs.encoded)
                sign()
            }
            val cert = DERSequence(arrayOf<ASN1Encodable>(tbs, sigAlg, DERBitString(sig)))
            return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cert.encoded)) as X509Certificate
        }

        private fun cnName(cn: String): DERSequence =
            DERSequence(DERSet(DERSequence(arrayOf<ASN1Encodable>(OID_CN, DERUTF8String(cn)))))

        private fun ext(oid: ASN1ObjectIdentifier, critical: Boolean, value: ASN1Encodable): DERSequence {
            val v = ASN1EncodableVector().apply {
                add(oid)
                if (critical) add(ASN1Boolean.TRUE)
                add(DEROctetString(value.toASN1Primitive().encoded))
            }
            return DERSequence(v)
        }

        private fun toPem(cert: X509Certificate): String {
            val b64 = Base64.getMimeEncoder(64, "\n".toByteArray(Charsets.US_ASCII)).encodeToString(cert.encoded)
            return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n"
        }

        /** True when [addr] is loopback, private, link-local, unspecified, multicast, or reserved. */
        internal fun isBlockedAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress) return true
            val b = addr.address
            return when (addr) {
                is Inet4Address -> {
                    val b0 = b[0].toInt() and 0xFF
                    val b1 = b[1].toInt() and 0xFF
                    val b2 = b[2].toInt() and 0xFF
                    b0 == 0 || b0 == 10 || b0 == 127 ||
                        (b0 == 100 && (b1 and 0xC0) == 64) || // 100.64.0.0/10 CGNAT
                        (b0 == 169 && b1 == 254) || // link-local
                        (b0 == 172 && b1 in 16..31) ||
                        (b0 == 192 && b1 == 168) ||
                        (b0 == 192 && b1 == 0 && b2 == 0) ||
                        (b0 == 198 && (b1 == 18 || b1 == 19)) ||
                        b0 >= 224
                }
                is Inet6Address -> {
                    val b0 = b[0].toInt() and 0xFF
                    val b1 = b[1].toInt() and 0xFF
                    (b0 and 0xFE) == 0xFC || // fc00::/7 unique local
                        (b0 == 0xFE && (b1 and 0xC0) == 0x80) || // fe80::/10 link-local
                        embeddedIpv4(b)?.let(::isBlockedAddress) == true
                }
                else -> true
            }
        }

        /** The IPv4 address that the IPv6 address [b] leads to: mapped (::ffff:), translated (::ffff:0:), compatible (::), NAT64 (64:ff9b::, 64:ff9b:1::) or 6to4 (2002:). */
        private fun embeddedIpv4(b: ByteArray): InetAddress? {
            val head = b.take(12).joinToString("") { "%02x".format(it) }
            val at = if (head.startsWith("2002")) 2 else if (head == "0".repeat(24) || head == "0".repeat(20) + "ffff" || head == "0".repeat(16) + "ffff0000" || head == "0064ff9b" + "0".repeat(16) || head.startsWith("0064ff9b0001")) 12 else return null
            return InetAddress.getByAddress(b.copyOfRange(at, at + 4))
        }

        private fun parseAuthority(authority: String): Pair<String, Int>? {
            if (authority.isEmpty() || authority.any { it <= ' ' }) return null
            val host: String
            val portStr: String
            if (authority.startsWith("[")) {
                val end = authority.indexOf(']')
                if (end < 0 || end + 2 > authority.length || authority[end + 1] != ':') return null
                host = authority.substring(1, end)
                portStr = authority.substring(end + 2)
            } else {
                val colon = authority.lastIndexOf(':')
                if (colon <= 0 || authority.indexOf(':') != colon) return null
                host = authority.substring(0, colon)
                portStr = authority.substring(colon + 1)
            }
            val port = portStr.toIntOrNull() ?: return null
            if (port !in 1..65535 || host.isEmpty()) return null
            return host.lowercase(Locale.ROOT).trimEnd('.') to port
        }

        private fun hostHeaderMatches(headerValue: String, connectHost: String): Boolean {
            val raw = headerValue.trim().lowercase(Locale.ROOT)
            if (raw.isEmpty() || raw.any { it <= ' ' }) return false
            val h = if (raw.endsWith(":443")) raw.dropLast(4) else raw
            return h.trimEnd('.') == connectHost.lowercase(Locale.ROOT).trimEnd('.')
        }

        private fun isDnsHost(host: String): Boolean =
            host.isNotEmpty() && ':' !in host && !host.all { it.isDigit() || it == '.' }

        /** The headers and the names in a query that hold a login. */
        private val LOGIN_HEADERS = setOf("authorization", "x-api-key", "api-key", "apikey", "x-goog-api-key", "xi-api-key", "private-token", "job-token", "deploy-token", "x-auth-token", "x-auth-key", "x-subscription-token")
        private val LOGIN_PARAMS = setOf("key", "api_key", "api-key", "apikey", "token", "access_token", "private_token", "auth_token")

        /** The target of a request with the values in its login parameters. Telegram has its token in the path: /bot<token>/method. */
        private fun replaceTarget(host: String, target: String, active: List<Secret>): String {
            var path = target.substringBefore('?')
            if (host == "api.telegram.org") for (s in active) for (start in listOf("/bot", "/file/bot")) {
                val from = "$start${s.placeholder}/"
                if (path.startsWith(from)) path = "$start${s.value}/" + path.removePrefix(from)
            }
            if ('?' !in target) return path
            return path + "?" + target.substringAfter('?').split('&').joinToString("&") { p ->
                val value = p.substringAfter('=', "")
                val s = if (p.substringBefore('=').lowercase(Locale.ROOT) in LOGIN_PARAMS) active.firstOrNull { it.placeholder == value } else null
                if (s == null) p else p.substringBefore('=') + "=" + encodeQueryValue(s.value)
            }
        }

        private fun encodeQueryValue(value: String): String {
            val sb = StringBuilder(value.length)
            for (b in value.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                if ((c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code) {
                    sb.append(c.toChar())
                } else {
                    sb.append("%%%02X".format(c))
                }
            }
            return sb.toString()
        }

        private fun replaceHeaderValue(name: String, value: String, active: List<Secret>): String {
            if (name.lowercase(Locale.ROOT) !in LOGIN_HEADERS) return value
            if (name.equals("Authorization", true) && value.startsWith("Basic ", ignoreCase = true)) {
                val raw = value.substring(6).trim()
                val decoded = try { String(Base64.getDecoder().decode(raw), Charsets.UTF_8) } catch (_: Exception) { null }
                if (decoded != null) {
                    var replaced: String = decoded
                    for (s in active) {
                        if (s.placeholder in replaced) replaced = replaced.replace(s.placeholder, s.value)
                    }
                    if (replaced != decoded) {
                        return "Basic " + Base64.getEncoder().encodeToString(replaced.toByteArray(Charsets.UTF_8))
                    }
                }
            }
            var cur = value
            for (s in active) {
                if (s.placeholder in cur) cur = cur.replace(s.placeholder, s.value)
            }
            return cur
        }

        private fun buildMaskPatterns(secrets: List<Secret>): List<Pair<ByteArray, ByteArray>> {
            val seen = LinkedHashSet<String>()
            val out = ArrayList<Pair<ByteArray, ByteArray>>()
            for (s in secrets) {
                if (s.value.length < MIN_MASK_LEN) continue
                val rep = "[key ${s.name}]".toByteArray(Charsets.UTF_8)
                val variants = LinkedHashSet<String>()
                variants.add(s.value)
                val url = URLEncoder.encode(s.value, "UTF-8")
                variants.add(url)
                variants.add(url.replace("+", "%20"))
                variants.add(jsonEscape(s.value))
                val b64 = Base64.getEncoder().encodeToString(s.value.toByteArray(Charsets.UTF_8))
                variants.add(b64)
                variants.add(b64.trimEnd('='))
                for (v in variants) {
                    if (v.length >= MIN_MASK_LEN && seen.add(v)) {
                        out.add(v.toByteArray(Charsets.UTF_8) to rep)
                    }
                }
            }
            out.sortByDescending { it.first.size }
            return out
        }

        private fun jsonEscape(s: String): String {
            val sb = StringBuilder(s.length)
            for (c in s) {
                when (c) {
                    '\\' -> sb.append("\\\\")
                    '"' -> sb.append("\\\"")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun parseContentLengths(values: List<String>): Long? {
            if (values.isEmpty()) return null
            var expected: Long? = null
            for (raw in values) {
                for (part in raw.split(',')) {
                    val t = part.trim()
                    if (t.isEmpty() || !t.all(Char::isDigit)) return null
                    val n = t.toLongOrNull() ?: return null
                    if (n < 0) return null
                    if (expected != null && expected != n) return null
                    expected = n
                }
            }
            return expected
        }

        private fun hasConnectionToken(headers: List<Pair<String, String>>, token: String): Boolean =
            headers.any { h -> h.first.equals("Connection", true) && h.second.split(',').any { it.trim().equals(token, true) } }

        private fun isTokenChar(c: Char): Boolean =
            c.code in 0x21..0x7E && c !in "()<>@,;:\\\"/[]?={}"

        /** Reads the very first line on a proxy TCP connection (accepts `\n` for `MTTY-RUN` or `\r\n` for HTTP). */
        private fun readFirstLine(input: InputStream): String? {
            val buf = ByteArrayOutputStream()
            while (buf.size() < HEADER_MAX) {
                val b = input.read()
                if (b < 0) return null
                if (b == '\n'.code) {
                    val arr = buf.toByteArray()
                    val len = if (arr.isNotEmpty() && arr.last() == '\r'.code.toByte()) arr.size - 1 else arr.size
                    return String(arr, 0, len, Charsets.ISO_8859_1)
                }
                buf.write(b)
            }
            return null
        }

        /** Reads one strict CRLF-terminated line up to [maxBytes], returning null on EOF before any byte or error. */
        private fun readStrictLine(input: InputStream, maxBytes: Int): String? {
            val buf = ByteArrayOutputStream()
            var seenAny = false
            while (buf.size() <= maxBytes) {
                val b = input.read()
                if (b < 0) return null
                seenAny = true
                if (b == '\r'.code) {
                    val next = input.read()
                    if (next != '\n'.code) return null
                    return String(buf.toByteArray(), Charsets.ISO_8859_1)
                }
                if (b == '\n'.code) return null
                buf.write(b)
            }
            return if (seenAny) null else null
        }

        /** Reads strict CRLF HTTP headers until the empty line, enforcing [HEADER_MAX] total bytes. */
        private fun readHeaders(input: InputStream, alreadyBytes: Int): List<Pair<String, String>>? {
            var total = alreadyBytes
            val out = ArrayList<Pair<String, String>>()
            while (true) {
                val line = readStrictLine(input, HEADER_MAX - total) ?: return null
                total += line.length + 2
                if (total > HEADER_MAX) return null
                if (line.isEmpty()) return out
                val colon = line.indexOf(':')
                if (colon <= 0) return null
                val name = line.substring(0, colon)
                if (name.any { !isTokenChar(it) }) return null
                val value = line.substring(colon + 1).trim()
                out.add(name to value)
            }
        }

        /** Ends at the end of [input], or when a read timed out and [last], the time of the last byte in both directions, is as old. */
        private fun copyStream(input: InputStream, output: OutputStream, last: java.util.concurrent.atomic.AtomicLong) {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val asked = System.nanoTime()
                val n = try { input.read(buf) } catch (e: java.net.SocketTimeoutException) { if (last.get() > asked) continue else throw e }
                last.set(System.nanoTime())
                if (n < 0) break
                output.write(buf, 0, n)
                output.flush()
            }
        }

        private fun copyExact(input: InputStream, output: OutputStream, length: Long): Boolean {
            val buf = ByteArray(16 * 1024)
            var left = length
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) return false
                output.write(buf, 0, n)
                left -= n
            }
            return true
        }

        /** Strictly parses an HTTP/1.1 chunked body and forwards it untouched. */
        private fun forwardChunked(input: InputStream, output: OutputStream): Boolean {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val sizeLine = readStrictLine(input, 1024) ?: return false
                val size = parseChunkSize(sizeLine) ?: return false
                output.write("$sizeLine\r\n".toByteArray(Charsets.ISO_8859_1))
                if (size == 0L) {
                    val trailers = readHeaders(input, 0) ?: return false
                    for ((k, v) in trailers) output.write("$k: $v\r\n".toByteArray(Charsets.ISO_8859_1))
                    output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                    return true
                }
                var left = size
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) return false
                    output.write(buf, 0, n)
                    left -= n
                }
                if (input.read() != '\r'.code || input.read() != '\n'.code) return false
                output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
            }
        }

        private fun readChunkedBody(input: InputStream, sink: (ByteArray, Int, Int) -> Unit): Boolean {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val sizeLine = readStrictLine(input, 1024) ?: return false
                val size = parseChunkSize(sizeLine) ?: return false
                if (size == 0L) {
                    readHeaders(input, 0) ?: return false
                    return true
                }
                var left = size
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) return false
                    sink(buf, 0, n)
                    left -= n
                }
                if (input.read() != '\r'.code || input.read() != '\n'.code) return false
            }
        }

        private fun readExactBody(input: InputStream, length: Long, sink: (ByteArray, Int, Int) -> Unit): Boolean {
            val buf = ByteArray(16 * 1024)
            var left = length
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) return false
                sink(buf, 0, n)
                left -= n
            }
            return true
        }

        private fun readToEofBody(input: InputStream, sink: (ByteArray, Int, Int) -> Unit): Boolean {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) return true
                sink(buf, 0, n)
            }
        }

        private fun parseChunkSize(line: String): Long? {
            val semi = line.indexOf(';')
            val hex = if (semi >= 0) line.substring(0, semi) else line
            if (hex.isEmpty() || hex.length > 16 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return hex.toLongOrNull(16)?.takeIf { it >= 0 }
        }
    }

    /** Masks a stream. It holds back only what can be the start of a value: the words of a model come at once. */
    private class MaskingWriter(
        private val patterns: List<Pair<ByteArray, ByteArray>>,
        private val out: OutputStream,
        private val chunked: Boolean,
    ) {
        private val hold = (patterns.maxOfOrNull { it.first.size } ?: 1) - 1
        private val pending = ByteArrayOutputStream()
        /** The bytes that a value starts with: nearly every byte of a stream is none of them. */
        private val first = BooleanArray(256).also { f -> patterns.forEach { f[it.first[0].toInt() and 0xFF] = true } }

        fun write(buf: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            if (patterns.isEmpty()) {
                emit(buf, off, len)
                return
            }
            // Nearly every part holds no start of a value: it goes out as it is, with no copy.
            if (pending.size() == 0 && (off until off + len).none { first[buf[it].toInt() and 0xFF] && patterns.any { p -> startsAt(buf, it, p.first, off + len) || matchesAt(buf, it, p.first, off + len) } }) {
                emit(buf, off, len)
                return
            }
            pending.write(buf, off, len)
            drain(final = false)
        }

        fun finish() {
            if (patterns.isNotEmpty()) drain(final = true)
            if (chunked) out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        }

        private fun drain(final: Boolean) {
            val data = pending.toByteArray()
            if (data.isEmpty()) return
            val safeEnd = if (final) data.size else (data.size - hold).coerceAtLeast(0)

            val outBuf = ByteArrayOutputStream(data.size)
            var i = 0
            var from = 0 // what is not in outBuf yet
            while (i < data.size) {
                if (!first[data[i].toInt() and 0xFF]) { i++; continue }
                if (!final && i >= safeEnd && patterns.any { startsAt(data, i, it.first) }) break
                var matched: Pair<ByteArray, ByteArray>? = null
                for (p in patterns) {
                    if (matchesAt(data, i, p.first)) {
                        matched = p
                        break
                    }
                }
                if (matched != null) {
                    outBuf.write(data, from, i - from)
                    outBuf.write(matched.second)
                    i += matched.first.size
                    from = i
                } else i++
            }
            outBuf.write(data, from, i - from)
            val emitted = outBuf.toByteArray()
            if (emitted.isNotEmpty()) emit(emitted, 0, emitted.size)
            pending.reset()
            if (i < data.size) pending.write(data, i, data.size - i)
        }

        private fun emit(buf: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            if (chunked) {
                out.write("${Integer.toHexString(len)}\r\n".toByteArray(Charsets.US_ASCII))
                out.write(buf, off, len)
                out.write("\r\n".toByteArray(Charsets.US_ASCII))
            } else {
                out.write(buf, off, len)
            }
        }

        /** The data ends inside [pat]. */
        private fun startsAt(data: ByteArray, pos: Int, pat: ByteArray, end: Int = data.size): Boolean {
            val n = end - pos
            return n < pat.size && (0 until n).all { data[pos + it] == pat[it] }
        }

        private fun matchesAt(data: ByteArray, pos: Int, pat: ByteArray, end: Int = data.size): Boolean {
            if (pos + pat.size > end) return false
            for (j in pat.indices) if (data[pos + j] != pat[j]) return false
            return true
        }
    }
}
