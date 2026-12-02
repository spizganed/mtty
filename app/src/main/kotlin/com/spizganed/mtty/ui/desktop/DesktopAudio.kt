package com.spizganed.mtty.ui.desktop
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import java.io.FileInputStream

/**
 * The sound of the desktop on the phone (docs/DESKTOP.md). PulseAudio in the Linux system has a pipe sink: it writes raw
 * PCM (16 bit, 48 kHz, stereo) into the FIFO [fifo]. This class reads the FIFO and plays it with an AudioTrack.
 * PulseAudio writes silence when nothing plays, so the track stays fed.
 */
class DesktopAudio(private val fifo: File) {
    @Volatile private var running = false
    private var input: FileInputStream? = null

    fun start() {
        if (running || !fifo.exists()) return
        running = true
        Thread({ runCatching { play() }.onFailure { if (BuildConfig.DEBUG) android.util.Log.d("Desktop", "audio stopped: $it") } }, "desktop-audio")
            .apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        runCatching { input?.close() }
        // The player can wait in open(): a FIFO opens for reading only when a writer is there. A quick open for writing wakes it.
        if (input == null) runCatching {
            android.system.Os.close(android.system.Os.open(fifo.path, android.system.OsConstants.O_WRONLY or android.system.OsConstants.O_NONBLOCK, 0))
        }
    }

    private fun play() {
        val s = FileInputStream(fifo).also { input = it }
        if (!running) { runCatching { s.close() }; return } // stop() came while open() waited
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(min * 2)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        // A small pipe: the delay of the sound is about the size of the pipe (64 KB by default: 340 ms).
        runCatching { android.system.Os.fcntlInt(s.fd, F_SETPIPE_SZ, PIPE_BYTES) }
        track.play()
        val buf = ByteArray(CHUNK)
        var bytes = 0L
        var at = System.nanoTime()
        try {
            while (running) {
                val n = s.read(buf)
                if (n <= 0) break
                track.write(buf, 0, n)
                bytes += n
                val now = System.nanoTime()
                if (BuildConfig.DEBUG && now - at > 5_000_000_000L) {
                    android.util.Log.d("Desktop", "audio %.0f KB/s, head %d".format(bytes / 1024.0 * 1e9 / (now - at), track.playbackHeadPosition))
                    bytes = 0; at = now
                }
            }
        } finally {
            runCatching { track.stop() }
            track.release()
            runCatching { s.close() }
        }
    }

    private companion object {
        const val RATE = 48_000
        /** 20 ms of sound. */
        const val CHUNK = 3840
        const val PIPE_BYTES = 16384
        /** fcntl F_SETPIPE_SZ of Linux. */
        const val F_SETPIPE_SZ = 1031
    }
}
