package com.spizganed.meowtty

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Environment
import android.widget.EditText
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The QA report (both builds). A shake asks for a note and saves the note, the logcat, the errors of meowttyd
 * and the sessions to `Download/meowTTY/reports/<time>/`. `pt report` copies the newest report to the agent.
 * Was: a screen recording of the last 15 s. Is: no recording; the screen capture permission makes Play Protect warn.
 */
/** The switch in Settings, Developer tools. On until the user turns it off. */
object QaShake {
    const val PREF = "qa_shake"
    const val DEFAULT = true
    const val HELP = "Shake the phone to save a report with a note and the log to Download/meowTTY/reports."
}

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

    /** A shake: ask for a note, then save a report. [state] describes the sessions. */
    fun onShake(activity: Activity, state: () -> String) {
        val note = EditText(activity).apply { hint = "What went wrong?" }
        AlertDialog.Builder(activity)
            .setTitle("Save a QA report")
            .setMessage("It keeps the log of the app and your note.")
            .setView(note)
            .setPositiveButton("Save") { _, _ ->
                val dir = save(activity, note.text.toString(), state())
                android.widget.Toast.makeText(activity, if (dir != null) "Report saved: ${dir.name}" else "Report failed", android.widget.Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Write the note and the logs to a new report folder. Null on failure. */
    private fun save(context: Context, note: String, state: String): File? = runCatching {
        val base = if (Environment.isExternalStorageManager()) File(Environment.getExternalStorageDirectory(), "Download/meowTTY/reports")
        else File(context.getExternalFilesDir(null), "reports")
        val out = File(base, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())).apply { mkdirs() }
        File(out, "note.txt").writeText(note + "\n")
        File(out, "state.txt").writeText(state)
        val log = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "4000", "--pid=${android.os.Process.myPid()}").redirectErrorStream(true).start()
        File(out, "logcat.txt").writeBytes(log.inputStream.readBytes())
        val errors = (context.applicationContext as App).userland.errorLines().takeLast(50)
        File(out, "errors.txt").writeText(errors.joinToString("\n"))
        out
    }.onFailure { android.util.Log.e("QaReport", "save failed", it) }.getOrNull()
}
