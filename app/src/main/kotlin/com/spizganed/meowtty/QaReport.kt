package com.spizganed.meowtty

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The QA report (both builds). A shake starts a screen recording that keeps the last 15 s.
 * The next shake asks for a note and saves the video, the logcat, the errors of meowttyd, the sessions and the note
 * to `Download/meowTTY/reports/<time>/`. `pt report` copies the newest report to the agent.
 */
/** The switch in Settings, Developer tools. On until the user turns it off. Outside [QaReport]: it needs no Android 14. */
object QaShake {
    const val PREF = "qa_shake"
    const val DEFAULT = true
    const val HELP = "Shake the phone to record the screen. Shake again to save the last 15 s with a note to Download/meowTTY/reports."
}

@androidx.annotation.RequiresApi(34)
object QaReport {
    /** Shake detector of one activity. [onShake] runs on the main thread. */
    class Shake(private val activity: Activity, private val onShake: () -> Unit) : SensorEventListener {
        // Lazy: the activity makes this object before it has a context.
        private val sensors by lazy { activity.getSystemService(SensorManager::class.java) }
        private val peaks = ArrayDeque<Long>()
        private var lastShake = 0L

        fun start() { sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) } }
        fun stop() = sensors.unregisterListener(this)

        override fun onSensorChanged(e: SensorEvent) {
            val g = Math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()) / SensorManager.GRAVITY_EARTH
            if (g < 2.7) return
            val now = System.currentTimeMillis()
            // 3 strong peaks within 1 s are a shake: a pick-up or a phone put down on a table gives 1 or 2.
            // Peaks less than 100 ms apart are one movement. A pause of 3 s between shakes stops a double trigger.
            if (peaks.isNotEmpty() && now - peaks.last() < 100) return
            peaks.addLast(now)
            while (now - peaks.first() > 1000) peaks.removeFirst()
            if (peaks.size >= 3 && now - lastShake > 3000) { lastShake = now; peaks.clear(); onShake() }
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** A shake: start the recording, or save a report when it runs. [state] describes the sessions. */
    fun onShake(activity: Activity, askCapture: (Intent) -> Unit, state: () -> String) {
        if (Recorder.running) {
            val note = EditText(activity).apply { hint = "What went wrong?" }
            AlertDialog.Builder(activity)
                .setTitle("Save a QA report")
                .setMessage("It keeps the last 15 s of the screen, the log and your note.")
                .setView(note)
                .setPositiveButton("Save") { _, _ ->
                    val dir = Recorder.save(activity, note.text.toString(), state())
                    android.widget.Toast.makeText(activity, if (dir != null) "Report saved: ${dir.name}" else "Report failed", android.widget.Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Stop recording") { _, _ -> activity.stopService(Intent(activity, Recorder::class.java)) }
                .show()
        } else {
            AlertDialog.Builder(activity)
                .setTitle("Start QA recording?")
                .setMessage("The app records the screen and keeps only the last 15 s. Shake again to save a report with a note.")
                .setPositiveButton("Start") { _, _ -> askCapture(activity.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** The user allowed the capture: start the recorder service with the grant. */
    fun start(context: Context, resultCode: Int, data: Intent) {
        context.startForegroundService(Intent(context, Recorder::class.java).putExtra("code", resultCode).putExtra("data", data))
    }

    /** Records the screen in parts of 5 s and keeps the last 3, so a report holds the last 10 to 15 s. */
    class Recorder : Service() {
        companion object {
            @Volatile var running = false
            @Volatile private var instance: Recorder? = null
            private const val PART_MS = 5000L
            private const val KEEP = 3

            /** Close the current part, copy the parts and the logs to a new report folder. Null on failure. */
            fun save(context: Context, note: String, state: String): File? = runCatching {
                val r = instance
                // Close the open part first. The new open part is the last file: leave it out.
                val parts = r?.let { rec -> rec.handler.runSync { rec.nextPart() }; rec.dir.listFiles()?.sortedBy { it.name }?.dropLast(1) }
                    .orEmpty().filter { it.length() > 0 }
                val base = if (Environment.isExternalStorageManager()) File(Environment.getExternalStorageDirectory(), "Download/meowTTY/reports")
                else File(context.getExternalFilesDir(null), "reports")
                val out = File(base, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())).apply { mkdirs() }
                parts.forEachIndexed { i, f -> f.copyTo(File(out, "screen-${i + 1}.mp4")) }
                File(out, "note.txt").writeText(note + "\n")
                File(out, "state.txt").writeText(state)
                val log = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "4000", "--pid=${android.os.Process.myPid()}").redirectErrorStream(true).start()
                File(out, "logcat.txt").writeBytes(log.inputStream.readBytes())
                val errors = (context.applicationContext as App).userland.errorLines().takeLast(50)
                File(out, "errors.txt").writeText(errors.joinToString("\n"))
                out
            }.onFailure { android.util.Log.e("QaReport", "save failed", it) }.getOrNull()
        }

        val handler = Handler(Looper.getMainLooper())
        val dir by lazy { File(cacheDir, "qa").apply { deleteRecursively(); mkdirs() } }
        private var projection: MediaProjection? = null
        private var display: VirtualDisplay? = null
        private var recorder: MediaRecorder? = null
        private var part = 0
        private var w = 0
        private var h = 0
        private val tick = object : Runnable { override fun run() { nextPart(); handler.postDelayed(this, PART_MS) } }

        override fun onBind(intent: Intent?) = null

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
            val stop = PendingIntent.getService(this, 0, Intent(this, Recorder::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, Notify.LINK)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("QA recording: last 15 s")
                .setContentText("Shake the app to save a report.")
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .build()
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            if (projection != null) return START_NOT_STICKY
            val data = intent?.getParcelableExtra("data", Intent::class.java) ?: run { stopSelf(); return START_NOT_STICKY }
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra("code", 0), data)
                ?: run { stopSelf(); return START_NOT_STICKY }
            projection = p
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, handler)
            // Half the screen width is enough to see a flash, and it keeps the encoder cheap. The encoder wants sizes in steps of 16.
            val m = resources.displayMetrics
            w = (m.widthPixels / 2) / 16 * 16
            h = (m.heightPixels * w / m.widthPixels) / 16 * 16
            display = p.createVirtualDisplay("qa", w, h, m.densityDpi / 2, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, handler)
            running = true
            instance = this
            handler.post(tick)
            return START_NOT_STICKY
        }

        /** Start a new part, then close the last one. Delete the parts older than [KEEP]. */
        fun nextPart() {
            val vd = display ?: return
            val old = recorder
            part++
            val rec = MediaRecorder(this).apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(w, h)
                setVideoFrameRate(30)
                setVideoEncodingBitRate(2_000_000)
                setOutputFile(File(dir, "part-%05d.mp4".format(part)).path)
                prepare()
            }
            vd.surface = rec.surface
            rec.start()
            recorder = rec
            // A part with no new frame (a still screen) fails to stop: it is an empty file, and save() skips it.
            old?.let { runCatching { it.stop() }; it.release() }
            dir.listFiles()?.sortedBy { it.name }?.dropLast(KEEP + 1)?.forEach { it.delete() }
        }

        override fun onDestroy() {
            running = false
            instance = null
            handler.removeCallbacks(tick)
            recorder?.let { runCatching { it.stop() }; it.release() }
            display?.release()
            projection?.stop()
            super.onDestroy()
        }
    }
}

/** Run [block] on this handler's thread and wait for it. On that thread already: run it now. */
private fun Handler.runSync(block: () -> Unit) {
    if (Looper.myLooper() == looper) { block(); return }
    val done = java.util.concurrent.CountDownLatch(1)
    post { try { block() } finally { done.countDown() } }
    done.await(3, java.util.concurrent.TimeUnit.SECONDS)
}
