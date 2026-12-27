package com.spizganed.mtty.daemon
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/**
 * The calls of `mtty-api` (`mttyd-go/cli.go`): the phone from a shell. [run] answers {ok, text?, data?, error?}.
 * Android lets an app read the clipboard only while it is in front, so `clipboard-get` can fail with mtty in the background.
 */
object ApiCommand {
    private val main = Handler(Looper.getMainLooper())

    /** The ids of script notifications: each `notify` call is its own notification. They start above the ids of the app. */
    private val SCRIPT_IDS = java.util.concurrent.atomic.AtomicInteger(1000)

    /** The questions of `dialog` that wait for the user: notification id to the answer (null: dismissed). */
    private val asked = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.CompletableFuture<String?>>()

    /** From [NotifyReceiver]: the answer to the question with notification id [id]. */
    fun answer(id: Int, text: String?) { asked.remove(id)?.complete(text) }

    /**
     * `dialog`: a heads-up notification that asks, and waits up to 5 minutes. A notification works with the app in the
     * background too; Android does not let a background app open a window. [spec]: {kind: confirm|choice|text, question, options}.
     */
    private fun dialog(context: Context, spec: JSONObject, who: String): JSONObject {
        val id = SCRIPT_IDS.getAndIncrement()
        val kind = spec.optString("kind", "confirm")
        val question = spec.optString("question").ifBlank { return JSONObject().put("ok", false).put("error", "dialog needs a question") }
        fun pending(code: Int, pick: String?, mutable: Boolean = false): android.app.PendingIntent {
            val i = Intent(context, NotifyReceiver::class.java).setAction(Notify.ACTION_DIALOG).putExtra(Notify.EXTRA_DIALOG, id)
            if (pick != null) i.putExtra(Notify.EXTRA_PICK, pick)
            val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) android.app.PendingIntent.FLAG_MUTABLE else android.app.PendingIntent.FLAG_IMMUTABLE
            return android.app.PendingIntent.getBroadcast(context, id * 8 + code, i, flags)
        }
        val b = Notify.builder(context, Notify.QUESTIONS).setContentTitle("$who asks").setContentText(question)
            .setStyle(android.app.Notification.BigTextStyle().bigText(question))
            .setContentIntent(Notify.open(context, null)).setDeleteIntent(pending(7, null)).setOngoing(false)
        when (kind) {
            "text" -> b.addAction(
                android.app.Notification.Action.Builder(null, "Answer", pending(1, null, mutable = true))
                    .addRemoteInput(android.app.RemoteInput.Builder(Notify.KEY_REPLY).setLabel("Your answer").build()).build(),
            )
            "choice" -> {
                val options = spec.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                if (options.isEmpty() || options.size > 3) return JSONObject().put("ok", false).put("error", "choice needs 1 to 3 options (Android shows 3 buttons)")
                options.forEachIndexed { i, o -> b.addAction(android.app.Notification.Action.Builder(null, o, pending(1 + i, o)).build()) }
            }
            else -> {
                b.addAction(android.app.Notification.Action.Builder(null, "Yes", pending(1, "yes")).build())
                b.addAction(android.app.Notification.Action.Builder(null, "No", pending(2, "no")).build())
            }
        }
        val wait = java.util.concurrent.CompletableFuture<String?>()
        asked[id] = wait
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        if (!Notify.post(context, id, b, Notify.SCRIPT_TAG)) {
            asked.remove(id)
            return JSONObject().put("ok", false).put("error", OFF)
        }
        val got = runCatching { wait.get(DIALOG_WAIT_S, TimeUnit.SECONDS) }.getOrNull()
        asked.remove(id)
        nm.cancel(Notify.SCRIPT_TAG, id)
        return if (got == null) JSONObject().put("ok", false).put("error", "No answer") else JSONObject().put("ok", true).put("text", got)
    }
    private const val DIALOG_WAIT_S = 300L
    private const val OFF = "Notifications are off for mtty. Allow them in Android Settings, Apps, mtty."

    /**
     * Opens [intent]. With no window of mtty on the screen Android drops the start and says nothing: a notification
     * waits for the tap of the user then, and the answer says so.
     */
    private fun show(context: Context, intent: Intent, title: String): JSONObject {
        if ((context.applicationContext as App).onScreen > 0) {
            context.startActivity(intent)
            return JSONObject().put("ok", true)
        }
        val id = SCRIPT_IDS.getAndIncrement()
        val tap = android.app.PendingIntent.getActivity(context, id, intent, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notify.builder(context, Notify.QUESTIONS).setContentTitle(title).setContentText("Tap to continue.").setContentIntent(tap).setAutoCancel(true)
        return if (Notify.post(context, id, b, Notify.SCRIPT_TAG)) JSONObject().put("ok", true).put("text", "mtty is not on the screen: a notification waits for a tap.")
        else JSONObject().put("ok", false).put("error", OFF)
    }

    /** Runs [block] on the main thread and waits for its result. */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        val done = CountDownLatch(1)
        main.post { result = runCatching(block); done.countDown() }
        check(done.await(5, TimeUnit.SECONDS)) { "The app did not answer in time" }
        return result!!.getOrThrow()
    }

    /** The speech engine of the phone, from the first `speak` until its last text ends. Guarded by [speechLock]. */
    private var speech: TextToSpeech? = null
    private val speechLock = Any()

    /** `speak`: reads [text] aloud after the texts before it. An empty text stops the speech. It returns when the engine took the text. */
    private fun speak(context: Context, text: String): Unit = synchronized(speechLock) {
        if (text.isBlank()) { speech?.shutdown(); speech = null; return }
        val tts = speech ?: run {
            val ready = java.util.concurrent.CompletableFuture<Int>()
            val fresh = TextToSpeech(context.applicationContext) { ready.complete(it) }
            if (runCatching { ready.get(10, TimeUnit.SECONDS) }.getOrNull() != TextToSpeech.SUCCESS) {
                fresh.shutdown()
                error("The phone has no speech engine that works (Android Settings, Text-to-speech output).")
            }
            fresh.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) = end()
                @Deprecated("Deprecated in Java") override fun onError(id: String) = end()
                // The engine is a program of its own with a big voice in memory: let it go when nothing waits.
                // Not on the main thread: a `speak` holds the lock while it waits for its engine.
                private fun end() {
                    (context.applicationContext as App).scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        kotlinx.coroutines.delay(1000)
                        synchronized(speechLock) { if (speech === fresh && !fresh.isSpeaking) { fresh.shutdown(); speech = null } }
                    }
                }
            })
            fresh.also { speech = it }
        }
        // The engine takes a limited length: a long text goes in parts, cut at a space.
        var rest = text
        while (rest.isNotBlank()) {
            val max = TextToSpeech.getMaxSpeechInputLength() - 1
            val cut = if (rest.length <= max) rest.length else rest.lastIndexOf(' ', max).takeIf { it > 0 } ?: max
            check(tts.speak(rest.take(cut), TextToSpeech.QUEUE_ADD, null, "mtty") == TextToSpeech.SUCCESS) { "The speech engine refused the text." }
            rest = rest.drop(cut)
        }
    }

    fun run(context: Context, cmd: String, text: String, who: String = "A script", session: String = ""): JSONObject {
        fun ok() = JSONObject().put("ok", true)
        return try {
            when (cmd) {
                "clipboard-get" -> {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    val clip = onMain { cm.primaryClip }
                    val value = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        ?: return JSONObject().put("ok", false).put("error", "The clipboard is empty, or Android blocks the read: open mtty and try again.")
                    ok().put("text", value)
                }
                "clipboard-set" -> {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    onMain { cm.setPrimaryClip(ClipData.newPlainText("mtty-api", text)) }
                    ok()
                }
                "dialog" -> dialog(context, JSONObject(text), who)
                "speak" -> { speak(context, text); ok() }
                "toast" -> { onMain { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }; ok() }
                "vibrate" -> {
                    val ms = text.trim().toLongOrNull()?.coerceIn(1, 5000) ?: 200L
                    @Suppress("DEPRECATION")
                    val vibrator = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).defaultVibrator
                        else context.getSystemService(android.os.Vibrator::class.java)
                    vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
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
                    val view = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { show(context, view, "$who opens a link") } catch (e: android.content.ActivityNotFoundException) {
                        JSONObject().put("ok", false).put("error", "No app on the phone opens the link.")
                    }
                }
                "notify" -> {
                    val title = text.substringBefore('\n').ifBlank { "mtty" }
                    val body = text.substringAfter('\n', "")
                    val n = Notify.builder(context, Notify.SCRIPTS).setContentTitle(title).setContentText(body)
                        .setStyle(android.app.Notification.BigTextStyle().bigText(body)).setAutoCancel(true)
                        // A tap opens the chat that sent it. The chat takes it away once its end was seen ([Notify.seen]).
                        .addExtras(android.os.Bundle().apply { putString(Notify.EXTRA_SESSION, session) })
                        .setContentIntent(Notify.open(context, session.ifBlank { null }))
                    if (Notify.post(context, SCRIPT_IDS.getAndIncrement(), n, Notify.SCRIPT_TAG)) ok() else JSONObject().put("ok", false).put("error", OFF)
                }
                "share" -> {
                    // The file lives in the Linux system: copy it to the share folder of the cache, then hand Android a content link.
                    val app = context.applicationContext as App
                    val distro = app.userland.installed.value ?: return JSONObject().put("ok", false).put("error", "No Linux system is installed.")
                    // resolveInRoot keeps a ".." or an absolute link inside the Linux system: no other file of the app leaves it.
                    val src = resolveInRoot(app.userland.root(distro), text) ?: return JSONObject().put("ok", false).put("error", "No such file: $text")
                    if (!src.isFile) return JSONObject().put("ok", false).put("error", "No such file: $text")
                    // A folder for each share: the app of an earlier share can still read its file. After a day it goes.
                    val shares = java.io.File(context.cacheDir, "share")
                    shares.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.deleteRecursively() }
                    val dir = java.io.File(shares, System.nanoTime().toString()).apply { mkdirs() }
                    val copy = java.io.File(dir, src.name).also { src.copyTo(it, overwrite = true) }
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", copy)
                    val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(src.extension.lowercase()) ?: "application/octet-stream"
                    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri(src.name, uri)
                    show(context, Intent.createChooser(send, src.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION), "$who shares ${src.name}")
                }
                "share-text" -> {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    show(context, Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "$who shares a text")
                }
                "network" -> {
                    val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                    val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                    fun has(c: Int) = caps?.hasCapability(c) == true
                    val transport = when {
                        caps == null -> JSONObject.NULL
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                        else -> "other"
                    }
                    ok().put("data", JSONObject()
                        .put("connected", caps != null)
                        .put("transport", transport)
                        .put("internet", has(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                        .put("metered", caps != null && !has(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                        .put("downKbps", caps?.linkDownstreamBandwidthKbps ?: JSONObject.NULL)
                        .put("upKbps", caps?.linkUpstreamBandwidthKbps ?: JSONObject.NULL))
                }
                "location" -> {
                    // A script cannot answer a permission dialog: the user allows it once in the Android settings of the app.
                    val fine = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    val coarse = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (!fine && !coarse) return JSONObject().put("ok", false).put("error", "mtty has no location access. Allow it in Android Settings, Apps, mtty, Permissions, Location.")
                    val lm = context.getSystemService(android.location.LocationManager::class.java)
                    val provider = listOf(android.location.LocationManager.FUSED_PROVIDER, android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
                        .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
                        ?: return JSONObject().put("ok", false).put("error", "Location is off on the phone.")
                    var loc: android.location.Location? = null
                    val done = CountDownLatch(1)
                    val cancel = android.os.CancellationSignal()
                    // Before Android 11 there is only the last known place.
                    if (Build.VERSION.SDK_INT >= 30) {
                        lm.getCurrentLocation(provider, cancel, context.mainExecutor) { loc = it; done.countDown() }
                        if (!done.await(8, TimeUnit.SECONDS)) cancel.cancel()
                    }
                    val l = loc ?: lm.getLastKnownLocation(provider) ?: return JSONObject().put("ok", false).put("error", "No location fix in 8s.")
                    // The user always sees who read the location.
                    Notify.post(context, SCRIPT_IDS.getAndIncrement(), Notify.builder(context, Notify.SCRIPTS)
                        .setContentTitle("$who read your location").setContentIntent(Notify.open(context, null)).setAutoCancel(true), Notify.SCRIPT_TAG)
                    ok().put("data", JSONObject().put("latitude", l.latitude).put("longitude", l.longitude)
                        .put("accuracy", l.accuracy.toDouble()).put("altitude", if (l.hasAltitude()) l.altitude else JSONObject.NULL)
                        .put("provider", l.provider).put("time", l.time))
                }
                else -> JSONObject().put("ok", false).put("error", "Unknown command: $cmd")
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: e.toString())
        }
    }
}
