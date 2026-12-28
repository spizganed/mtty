package com.spizganed.mtty.platform

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.File
import java.io.FileDescriptor

/**
 * Plays the sound of a PulseAudio in the Linux system: the desktop (docs/DESKTOP.md) or the one that
 * mttyd runs for every other program ([LinuxSound], docs/SERVICES.md, "Sound"). PulseAudio has a pipe sink: it writes raw PCM (16 bit, 48 kHz, stereo) into the FIFO [fifo].
 * The FIFO can come later, or go and come back with a restart of PulseAudio: the player waits and opens it again.
 */
class PipeAudio(private val fifo: File) {
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        Thread({
            while (running) {
                if (fifo.exists()) runCatching { play() }.onFailure { Logs.w("PipeAudio", fifo.name, it) }
                if (running) Thread.sleep(RETRY_MS)
            }
        }, "pipe-audio").apply { isDaemon = true }.start()
    }

    /** The thread ends at the next data, at the end of PulseAudio, or after [IDLE_POLL_MS]. */
    fun stop() { running = false }

    /** Plays until PulseAudio closes the FIFO or [stop]. */
    private fun play() {
        // Non-blocking: a normal open waits until a writer is there, and [stop] could not end it.
        val fd = Os.open(fifo.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK, 0)
        var track: AudioTrack? = null
        try {
            // A small pipe: the delay of the sound is about the size of the pipe (64 KB by default: 340 ms).
            if (android.os.Build.VERSION.SDK_INT >= 30) runCatching { Os.fcntlInt(fd, F_SETPIPE_SZ, PIPE_BYTES) }
            val buf = ByteArray(CHUNK)
            val poll = arrayOf(StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() })
            var playing = false
            val limiter = Limiter()
            // A read can end in the middle of a frame: the rest waits for the next one.
            var kept = 0
            while (running) {
                poll[0].revents = 0
                if (Os.poll(poll, if (playing) SILENCE_MS else IDLE_POLL_MS) <= 0) {
                    // No data: PulseAudio suspended the sink. The track stops too, so the phone's audio can sleep.
                    if (playing) { track?.stop(); playing = false; limiter.rest() }
                    continue
                }
                val got = Os.read(fd, buf, kept, buf.size - kept)
                if (got <= 0) break
                val n = (kept + got) / FRAME * FRAME
                val rest = kept + got - n
                // Only now: a FIFO with no writer ends at once, and each new track asks the sound system of the phone.
                val out = track ?: newTrack().also { track = it }
                if (!playing) { out.play(); playing = true }
                limiter.run(buf, n)
                out.write(buf, 0, n)
                buf.copyInto(buf, 0, n, n + rest); kept = rest
            }
            if (playing) track?.stop()
        } finally {
            track?.release()
            runCatching { Os.close(fd) }
        }
    }

    private fun newTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(min * 2)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private companion object {
        const val RATE = 48_000
        /** 20 ms of sound. */
        const val CHUNK = 3840
        /** One sample of both channels. */
        const val FRAME = 4
        const val PIPE_BYTES = 16384
        const val SILENCE_MS = 500
        const val IDLE_POLL_MS = 5000
        const val RETRY_MS = 500L
        /** fcntl F_SETPIPE_SZ of Linux. */
        const val F_SETPIPE_SZ = 1031
    }
}
