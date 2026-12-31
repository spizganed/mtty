package com.spizganed.mtty

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import com.spizganed.mtty.platform.Ears
import com.spizganed.mtty.platform.Heard
import com.spizganed.mtty.platform.Stt
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Dev builds only: a sound file (16 kHz, mono, 16 bit) from the external files folder of the app takes the place of the microphone.
 * `am broadcast -n com.spizganed.mtty.dev/com.spizganed.mtty.DebugVoice --es pcm <name>`: reads it with the recognizer at the pace of
 * real sound (`--ef speed 4`: faster) and writes `<name>.json`. `--es tape <name>`: the next voice chat hears it, then silence. `--ez off
 * true`: the microphone is back. `--es say <text>`: writes what the voice says to `say.wav`, and its times to `say.json`. `--es hold <text>`: plays it
 * whole, with a hold of 1.5 s in it, and with a barge-in after a hold; `hold.json` has how long each took.
 */
class DebugVoice : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val dir = context.getExternalFilesDir(null) ?: return
        fun sound(name: String) = File(dir, name).readBytes().let { b -> ShortArray(b.size / 2) { ((b[2 * it + 1].toInt() shl 8) or (b[2 * it].toInt() and 255)).toShort() } }
        if (intent.getBooleanExtra("off", false)) { Ears.tape = null; return }
        intent.getStringExtra("tape")?.let { Ears.tape = play(sound(it)); return }
        intent.getStringExtra("say")?.let { text -> Thread { runCatching { say(context.applicationContext, text, dir) }.fold({ Log.i(TAG, "Said") }, { Log.e(TAG, "FAILED", it) }) }.start(); return }
        intent.getStringExtra("hold")?.let { text -> Thread { runCatching { hold(context.applicationContext, text, dir) }.fold({ Log.i(TAG, "Held") }, { Log.e(TAG, "FAILED", it) }) }.start(); return }
        val name = intent.getStringExtra("pcm") ?: return
        val speed = intent.getFloatExtra("speed", 1f)
        Thread { runCatching { bench(context.applicationContext, sound(name), speed) }.fold({ File(dir, "$name.json").writeText(it.toString()); Log.i(TAG, "Done") }, { Log.e(TAG, "FAILED", it) }) }.start()
    }

    private fun say(context: Context, text: String, dir: File) {
        val t0 = SystemClock.elapsedRealtime()
        val voice = com.spizganed.mtty.platform.Phonon(context)
        val loaded = SystemClock.elapsedRealtime()
        voice.speak("Warm up.") { _, _ -> true }
        val sound = java.io.ByteArrayOutputStream()
        val began = SystemClock.elapsedRealtime()
        var first = 0L
        voice.speak(text) { pcm, n -> if (first == 0L) first = SystemClock.elapsedRealtime() - began; for (i in 0 until n) { sound.write(pcm[i].toInt()); sound.write(pcm[i].toInt() shr 8) }; true }
        val took = SystemClock.elapsedRealtime() - began
        val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024
        voice.close()
        val rate = com.spizganed.mtty.platform.Phonon.RATE
        val head = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + sound.size()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(sound.size())
        File(dir, "say.wav").writeBytes(head.array() + sound.toByteArray())
        File(dir, "say.json").writeText(JSONObject().put("loadMs", loaded - t0).put("firstMs", first).put("tookMs", took).put("soundMs", sound.size() / 2 * 1000L / rate).put("appMb", memory).toString())
    }

    private fun hold(context: Context, text: String, dir: File) {
        val p = com.spizganed.mtty.platform.VoicePlayer(context)
        while (!p.ready.value) SystemClock.sleep(20)
        fun time(during: () -> Unit): Long {
            val t = SystemClock.elapsedRealtime()
            p.aside(text)
            during()
            while (p.speaking.value) SystemClock.sleep(5)
            SystemClock.sleep(300)
            return SystemClock.elapsedRealtime() - t - 300
        }
        time {}
        val out = JSONObject().put("whole", time {})
            .put("held", time { SystemClock.sleep(1_000); p.hold(); SystemClock.sleep(1_500); p.resume() })
            .put("heldAtStart", time { p.hold(); SystemClock.sleep(1_500); p.resume() })
            .put("bargeIn", time { SystemClock.sleep(1_000); p.hold(); SystemClock.sleep(500); p.bargeIn() })
            .put("after", time {})
        p.close()
        File(dir, "hold.json").writeText(out.toString())
    }

    private fun play(pcm: ShortArray): (ShortArray) -> Int {
        var at = 0
        var next = 0L
        return { out ->
            val now = SystemClock.elapsedRealtime()
            if (next < now - 1_000) next = now
            SystemClock.sleep((next - now).coerceAtLeast(0))
            next += out.size * 1000L / Ears.RATE
            for (i in out.indices) out[i] = pcm.getOrElse(at + i) { 0 }
            at += out.size
            out.size
        }
    }

    private fun bench(context: Context, pcm: ShortArray, speed: Float): JSONObject {
        fun pss() = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024
        val before = pss()
        val lines = JSONArray()
        val events = JSONArray()
        var heardAt = 0L
        val t0 = SystemClock.elapsedRealtime()
        var began = 0L
        var open = false
        val quiet = CountDownLatch(1)
        fun event(kind: String, text: String? = null) { synchronized(events) { events.put(JSONArray(listOfNotNull(((SystemClock.elapsedRealtime() - began) * speed).toLong(), heardAt, kind, text))) } }
        val r = Stt.open(context, object : Heard {
            override fun onStart() { open = true; event("start") }
            override fun onWords(words: String) = event("words", words)
            override fun onLine(words: String) { open = false; event("line", words); lines.put(words) }
            override fun onFail(why: String, e: Throwable?) { event("fail", "$why $e"); quiet.countDown() }
        })
        val loaded = SystemClock.elapsedRealtime() - t0
        began = SystemClock.elapsedRealtime()
        val f = FloatArray(512)
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val slow = JSONArray()
        var worst = 0L
        val frames = pcm.size / 512 + 60
        for (n in 0 until frames) {
            for (i in f.indices) f[i] = pcm.getOrElse(n * 512 + i) { 0 } / 32768f
            val t = System.nanoTime()
            r.feed(f.copyOf())
            val took = System.nanoTime() - t
            worst = maxOf(worst, took)
            if (took > 30_000_000) slow.put(JSONArray(listOf(n, took / 1_000_000)))
            heardAt = (n + 1) * 32L
            SystemClock.sleep((began + (heardAt / speed).toLong() - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
        for (i in 0 until 100) if (open) quiet.await(100, TimeUnit.MILLISECONDS)
        val after = pss()
        r.close()
        return JSONObject().put("lines", lines).put("loadMs", loaded).put("worstFeedUs", worst / 1000).put("mbBefore", before).put("mbAfter", after).put("slowFrames", slow).put("events", events)
    }

    private companion object { const val TAG = "DebugVoice" }
}
