package com.spizganed.mtty.backup

import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * One ordinary gzip file, packed on [threads] cores: each block of 512 KB is a part of its own that ends on a whole byte, and knows the last
 * 32 KB before it. Not many small gzip files behind each other, which would be simpler: GZIPInputStream stops after the first one when its
 * source says that nothing is available, so an older mtty would lose files in silence.
 */
internal class ParallelGzip(private val out: OutputStream, level: Int, threads: Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)) : OutputStream() {
    private class Block { val data = ByteArray(SIZE); var n = 0; val before = ByteArray(WINDOW); var known = 0; var packed = ByteArray(SIZE / 2); var size = 0 }

    private val pool = Executors.newFixedThreadPool(threads) { r -> Thread(r, "gzip").apply { isDaemon = true } }
    private val packers = ArrayBlockingQueue<Deflater>(threads).apply { repeat(threads) { add(Deflater(level, true)) } }
    private val free = ArrayDeque<Block>()
    private val waiting = ArrayDeque<Future<Block>>()
    private val most = threads * 2
    private val crc = CRC32()
    private var total = 0L
    private var now = Block()
    private var ended = false

    init { out.write(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0, 0, 0, 0, 0, 0, 0)) }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        crc.update(b, off, len)
        total += len
        var at = off
        while (at < off + len) {
            if (now.n == SIZE) send(false)
            val k = minOf(SIZE - now.n, off + len - at)
            b.copyInto(now.data, now.n, at, at + k)
            now.n += k
            at += k
        }
    }

    private fun send(last: Boolean) {
        val b = now
        if (!last) {
            while (waiting.size >= most) take()
            now = free.removeLastOrNull() ?: Block()
            now.n = 0
            now.known = WINDOW
            b.data.copyInto(now.before, 0, SIZE - WINDOW, SIZE)
        }
        waiting += pool.submit<Block> { pack(b, last); b }
    }

    private fun pack(b: Block, last: Boolean) {
        val d = packers.take()
        try {
            d.reset()
            if (b.known > 0) d.setDictionary(b.before, 0, b.known)
            d.setInput(b.data, 0, b.n)
            if (last) d.finish()
            b.size = 0
            while (true) {
                if (b.size == b.packed.size) b.packed = b.packed.copyOf(b.packed.size * 2)
                val room = b.packed.size - b.size
                val k = d.deflate(b.packed, b.size, room, if (last) Deflater.NO_FLUSH else Deflater.SYNC_FLUSH)
                b.size += k
                if (if (last) d.finished() else k < room) break
            }
        } finally { packers.add(d) }
    }

    private fun take() {
        val b = try { waiting.removeFirst().get() } catch (e: ExecutionException) { throw IOException(e.cause ?: e) }
        out.write(b.packed, 0, b.size)
        free += b
    }

    /** Writes the end of the file, and leaves [out] open. */
    fun finish() {
        if (ended) return
        ended = true
        send(true)
        while (waiting.isNotEmpty()) take()
        for (v in longArrayOf(crc.value, total)) out.write(ByteArray(4) { (v shr (8 * it)).toByte() })
        out.flush()
    }

    /** Also after an error: the threads end and [out] closes. */
    override fun close() {
        try { finish() } finally {
            pool.shutdownNow()
            pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)
            packers.forEach { it.end() }
            out.close()
        }
    }

    private companion object { const val SIZE = 512 * 1024; const val WINDOW = 32 * 1024 }
}
