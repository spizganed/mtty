package com.spizganed.mtty.daemon

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/**
 * The socket of mttyd in the private files of the app, as a [Socket] for OkHttp. Any app can listen on a loopback port before
 * mttyd does and read the token of the client that connects; no other app can reach this file. [path] is asked at each connect:
 * another Linux system has another file.
 */
internal class UnixSocketFactory(private val path: () -> File?) : SocketFactory() {
    override fun createSocket(): Socket = UnixSocket(path)
    override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
}

private class UnixSocket(private val path: () -> File?) : Socket() {
    private val s = LocalSocket()
    @Volatile private var closed = false
    private var timeoutMs = 0

    /** [address] is the host of the URL: it names nothing here. */
    override fun connect(address: SocketAddress?, timeout: Int) {
        val file = path() ?: throw java.net.ConnectException("Ubuntu is not installed")
        s.connect(LocalSocketAddress(file.path, LocalSocketAddress.Namespace.FILESYSTEM))
        s.soTimeout = timeoutMs
    }
    override fun connect(address: SocketAddress?) = connect(address, 0)

    override fun getInputStream(): java.io.InputStream = s.inputStream
    override fun getOutputStream(): java.io.OutputStream = s.outputStream
    override fun isConnected() = s.isConnected
    override fun isClosed() = closed
    override fun isInputShutdown() = closed
    override fun isOutputShutdown() = closed
    /** OkHttp sets it before the connect: a [LocalSocket] has no file then and throws. */
    override fun setSoTimeout(timeout: Int) { timeoutMs = timeout; if (s.isConnected) s.soTimeout = timeout }
    override fun getSoTimeout() = timeoutMs
    override fun setTcpNoDelay(on: Boolean) {}

    /** A close alone does not wake a thread that reads: the shutdown does. */
    override fun close() {
        closed = true
        runCatching { s.shutdownInput() }
        runCatching { s.shutdownOutput() }
        s.close()
    }
}

/** True when mttyd answers on its socket [file]. */
internal fun answers(file: File): Boolean =
    runCatching { LocalSocket().use { it.connect(LocalSocketAddress(file.path, LocalSocketAddress.Namespace.FILESYSTEM)) } }.isSuccess
