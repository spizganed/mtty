package t

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import java.io.PrintWriter
import java.net.Socket
import java.net.HttpURLConnection
import java.net.URL

/**
 * Test runner. Gets fetch.txt ("url name" lines) and run.sh from Termux on 127.0.0.1:8899, downloads the
 * files that are missing, then runs run.sh with sh. A fetch.txt line: "url[|url...] name [sig-url key-asset]".
 * More than one URL: the fastest in a 1 MB test wins. With a signature URL, the file must pass Pgp.verify.
 * Every output line goes to 127.0.0.1:9999.
 * Env for the script: NLD (native lib dir: proot), FILES (app files dir).
 */
class Run : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("run", "run", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "run").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("proot test runs").build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "runner:test")
        lock.acquire(3 * 3600_000L)
        Thread {
            val out = runCatching { PrintWriter(Socket("127.0.0.1", 9999).getOutputStream(), true) }.getOrNull()
            fun log(s: String) { out?.println(s) }
            try {
                val base = "http://127.0.0.1:8899"
                for (line in URL("$base/fetch.txt").readText().lines().filter { it.isNotBlank() }) {
                    val w = line.trim().split(Regex("\\s+"))
                    val name = w[1]
                    val f = File(filesDir, name)
                    if (f.exists()) log("have $name ${f.length()}") else fetch(w[0].split("|"), f, ::log)
                    if (w.size > 2) {
                        // w[2]: the signature URL, w[3]: the key file in assets.
                        val key = assets.open(w[3]).readBytes()
                        val t0 = System.currentTimeMillis()
                        val fpr = Pgp.verify(f, URL(w[2]).readBytes(), key)
                        log("  signature ${if (fpr != null) "good $fpr" else "BAD"} (${System.currentTimeMillis() - t0} ms)")
                        if (fpr == null) { f.delete(); throw Exception("bad signature: $name") }
                    }
                }
                File(filesDir, "run.sh").writeText(URL("$base/run.sh").readText())
                val p = ProcessBuilder("/system/bin/sh", File(filesDir, "run.sh").path).redirectErrorStream(true)
                    .directory(filesDir).apply {
                        environment()["NLD"] = applicationInfo.nativeLibraryDir
                        environment()["FILES"] = filesDir.path
                        environment()["TMPDIR"] = cacheDir.path
                    }.start()
                p.inputStream.bufferedReader().forEachLine { log(it) }
                log("EXIT ${p.waitFor()}")
            } catch (e: Exception) {
                log("RUNNER ERROR $e")
            }
            out?.close()
            lock.release()
            stopSelf()
        }.start()
        return START_NOT_STICKY
    }

    /** Picks the fastest of [urls] with a 1 MB test, then downloads to [f]. Resumes a .part file with HTTP Range. */
    private fun fetch(urls: List<String>, f: File, log: (String) -> Unit) {
        val url = if (urls.size == 1) urls[0] else urls.maxBy { u ->
            val speed = runCatching {
                val t0 = System.nanoTime()
                val c = (URL(u).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000; readTimeout = 10000; setRequestProperty("Range", "bytes=0-1048575")
                }
                val n = c.inputStream.use { it.readBytes().size }
                n / ((System.nanoTime() - t0) / 1e9) / 1048576
            }.getOrDefault(0.0)
            log("  mirror %.1f MB/s %s".format(speed, u))
            speed
        }
        val part = File(f.path + ".part")
        val have = part.length()
        log("download $url" + if (have > 0) " from ${have / 1048576} MB" else "")
        val t0 = System.currentTimeMillis()
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        val append = c.responseCode == 206
        val total = c.contentLengthLong + if (append) have else 0
        var done = if (append) have else 0L
        var step = done * 10 / maxOf(total, 1)
        c.inputStream.use { i -> java.io.FileOutputStream(part, append).use { o ->
            val buf = ByteArray(1 shl 16)
            while (true) { val r = i.read(buf); if (r < 0) break; o.write(buf, 0, r); done += r
                if (total > 0 && done * 10 / total > step) { step = done * 10 / total; log("  ${step * 10}% of ${total / 1048576} MB") } }
        } }
        if (total > 0 && done != total) throw Exception("short download: $done of $total")
        part.renameTo(f)
        log("  done in ${(System.currentTimeMillis() - t0) / 1000} s")
    }
}
