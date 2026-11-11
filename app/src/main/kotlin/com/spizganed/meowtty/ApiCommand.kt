package com.spizganed.meowtty

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.widget.Toast
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The calls of `meowtty-api` (agentd/meowtty-api.mjs): the phone from a shell. [run] answers {ok, text?, data?, error?}.
 * Android lets an app read the clipboard only while it is in front, so `clipboard-get` can fail with MeowTTY in the background.
 */
object ApiCommand {
    private val main = Handler(Looper.getMainLooper())

    /** The ids of script notifications: each `notify` call is its own notification. They start above the ids of the app. */
    private val SCRIPT_IDS = java.util.concurrent.atomic.AtomicInteger(1000)

    /** Runs [block] on the main thread and waits for its result. */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        val done = CountDownLatch(1)
        main.post { result = runCatching(block); done.countDown() }
        check(done.await(5, TimeUnit.SECONDS)) { "The app did not answer in time" }
        return result!!.getOrThrow()
    }

    fun run(context: Context, cmd: String, text: String): JSONObject {
        fun ok() = JSONObject().put("ok", true)
        return try {
            when (cmd) {
                "clipboard-get" -> {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    val clip = onMain { cm.primaryClip }
                    val value = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        ?: return JSONObject().put("ok", false).put("error", "The clipboard is empty, or Android blocks the read: open MeowTTY and try again.")
                    ok().put("text", value)
                }
                "clipboard-set" -> {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    onMain { cm.setPrimaryClip(ClipData.newPlainText("meowtty-api", text)) }
                    ok()
                }
                "toast" -> { onMain { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }; ok() }
                "vibrate" -> {
                    val ms = text.trim().toLongOrNull()?.coerceIn(1, 5000) ?: 200L
                    context.getSystemService(VibratorManager::class.java).defaultVibrator
                        .vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                    ok()
                }
                "battery" -> {
                    val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                    val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    ok().put("data", JSONObject()
                        .put("percentage", if (level >= 0) level * 100 / scale else JSONObject.NULL)
                        .put("charging", status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
                        .put("temperature", (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0))
                }
                "open" -> {
                    val uri = Uri.parse(text.trim())
                    if (uri.scheme != "http" && uri.scheme != "https") return JSONObject().put("ok", false).put("error", "Only http and https links open.")
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    ok()
                }
                "notify" -> {
                    val title = text.substringBefore('\n').ifBlank { "MeowTTY" }
                    val body = text.substringAfter('\n', "")
                    val n = android.app.Notification.Builder(context, Notify.SCRIPTS)
                        .setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(body)
                        .setStyle(android.app.Notification.BigTextStyle().bigText(body)).setAutoCancel(true)
                        .setContentIntent(Notify.open(context, null)).build()
                    context.getSystemService(android.app.NotificationManager::class.java).notify(SCRIPT_IDS.getAndIncrement(), n)
                    ok()
                }
                "share" -> {
                    // The file lives in the Linux system: copy it to the share folder of the cache, then hand Android a content link.
                    val app = context.applicationContext as App
                    val distro = app.userland.installed.value ?: return JSONObject().put("ok", false).put("error", "No Linux system is installed.")
                    val src = java.io.File(app.userland.root(distro), text.trimStart('/'))
                    if (!src.isFile) return JSONObject().put("ok", false).put("error", "No such file: $text")
                    val dir = java.io.File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
                    val copy = java.io.File(dir, src.name).also { src.copyTo(it, overwrite = true) }
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", copy)
                    val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(src.extension.lowercase()) ?: "application/octet-stream"
                    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, src.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    ok()
                }
                "share-text" -> {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    ok()
                }
                "torch" -> {
                    val cm = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
                    val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                        ?: return JSONObject().put("ok", false).put("error", "This phone has no flashlight.")
                    cm.setTorchMode(id, text.trim() == "on")
                    ok()
                }
                else -> JSONObject().put("ok", false).put("error", "Unknown command: $cmd")
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: e.toString())
        }
    }
}
