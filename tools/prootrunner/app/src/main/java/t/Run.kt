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
import java.net.URL

/**
 * Test runner. Gets fetch.txt ("url name" lines) and run.sh from Termux on 127.0.0.1:8899, downloads the
 * files that are missing, then runs run.sh with sh. Every output line goes to 127.0.0.1:9999.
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
                    val (url, name) = line.trim().split(Regex("\\s+"))
                    val f = File(filesDir, name)
                    if (f.exists()) { log("have $name ${f.length()}"); continue }
                    log("download $url")
                    val t0 = System.currentTimeMillis()
                    val c = URL(url).openConnection().apply { connectTimeout = 15000; readTimeout = 60000 }
                    val total = c.contentLengthLong
                    val part = File(filesDir, "$name.part")
                    var done = 0L; var step = 0L
                    c.getInputStream().use { i -> part.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16)
                        while (true) { val r = i.read(buf); if (r < 0) break; o.write(buf, 0, r); done += r
                            if (total > 0 && done * 10 / total > step) { step = done * 10 / total; log("  ${step * 10}% of ${total / 1048576} MB") } }
                    } }
                    part.renameTo(f)
                    log("  done in ${(System.currentTimeMillis() - t0) / 1000} s")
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
}
