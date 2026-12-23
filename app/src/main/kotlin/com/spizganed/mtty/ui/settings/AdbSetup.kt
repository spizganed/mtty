package com.spizganed.mtty.ui.settings
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/**
 * Always-on ADB for this phone, with no agent and no PC (Settings, Always-on ADB).
 * The user turns on Wireless debugging and taps "Pair device with pairing code". The app finds the pairing port and the connect
 * port of adbd by mDNS (NsdManager: `_adb-tls-pairing._tcp`, `_adb-tls-connect._tcp`), and asks for the code in a notification
 * reply, so the Settings screen with the code stays open. Then the Linux system runs `adb pair`, `adb connect`, `adb tcpip 5555`
 * and `adb connect localhost:5555`. Port 5555 needs no Wi-Fi and stays until the phone restarts.
 */
class AdbSetup(private val app: App) {
    sealed interface Step {
        data object Idle : Step
        /** Discovery runs: the user opens Wireless debugging and taps Pair device with pairing code. */
        data object Waiting : Step
        /** The pairing port is known: the notification asks for the code. */
        data object Code : Step
        data object Pairing : Step
        data object Connecting : Step
        data object Done : Step
        data class Failed(val why: String) : Step
    }

    val step = MutableStateFlow<Step>(Step.Idle)
    /** True: `adb devices` lists a device. Null: not checked yet. */
    val connected = MutableStateFlow<Boolean?>(null)

    private val nsd = app.getSystemService(NsdManager::class.java)
    private var pairPort: Int? = null
    private var connectPort: Int? = null
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()

    /** One resolve at a time: NsdManager fails a second one with FAILURE_ALREADY_ACTIVE. Each item brings the callback for its port. */
    private val resolves = SerialQueue<Pair<NsdServiceInfo, (Int) -> Unit>> { (service, found), done ->
        @Suppress("DEPRECATION")
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { Logs.w("adb", "resolve of ${info.serviceName} failed: $errorCode"); done() }
            override fun onServiceResolved(info: NsdServiceInfo) {
                done()
                // mDNS finds each phone in the network. The port is used on 127.0.0.1, so only a service of this phone counts.
                @Suppress("DEPRECATION") val host = info.host ?: return
                if (runCatching { java.net.NetworkInterface.getByInetAddress(host) }.getOrNull() == null) return
                app.scope.launch { found(info.port) }
            }
        })
    }

    fun developerOptions() = Settings.Global.getInt(app.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** Runs [command] in the Linux system and gives its output, or null with no system. */
    private suspend fun run(command: String): String? = withContext(Dispatchers.IO) {
        val d = app.userland.installed.value ?: return@withContext null
        val out = StringBuilder()
        app.userland.runIn(d, command) { out.appendLine(it) }
        out.toString()
    }

    fun check() = app.scope.launch {
        // "List of devices attached", then one "<serial>\t<state>" line for each device.
        connected.value = run("adb devices 2>&1")?.lines()?.drop(1)?.any { it.trim().split(Regex("\\s+")).getOrNull(1) == "device" }
    }

    /** Starts the setup: discovery, then the developer options page of Android. */
    fun start(context: Context) {
        stopDiscovery()
        pairPort = null; connectPort = null
        // The code goes into a notification: with notifications off there is no place to type it.
        if (!app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            step.value = Step.Failed("Notifications are off for mtty, and you type the code into one. Turn them on, then tap Start.")
            openSystemPage(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
            return
        }
        step.value = Step.Waiting
        // Each new pairing dialog has a new port: it also counts after a wrong or late code.
        discover("_adb-tls-pairing._tcp") { port ->
            val s = step.value
            if (s == Step.Waiting || s == Step.Code || s is Step.Failed) { pairPort = port; step.value = Step.Code; askCode() }
        }
        discover("_adb-tls-connect._tcp") { port -> connectPort = port }
        Logs.tryLog("adb", "open developer options") {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun cancel() { stopDiscovery(); cancelNotice(); step.value = Step.Idle }

    /** The code from the notification reply (NotifyReceiver). */
    fun onCode(code: String) {
        val port = pairPort ?: return
        val digits = code.filter(Char::isDigit)
        cancelNotice()
        if (digits.length != 6) { step.value = Step.Failed("The code has 6 digits. Tap Pair device with pairing code again."); return }
        step.value = Step.Pairing
        app.scope.launch {
            val paired = run("adb pair 127.0.0.1:$port $digits 2>&1").orEmpty()
            if (!paired.contains("Successfully paired")) {
                step.value = Step.Failed(paired.lines().lastOrNull { it.isNotBlank() }?.take(160) ?: "Pairing failed. Try again.")
                return@launch
            }
            step.value = Step.Connecting
            // The connect service shows when Wireless debugging is on; give it a moment after the pairing.
            repeat(20) { if (connectPort == null) kotlinx.coroutines.delay(500) }
            val cp = connectPort
            val script = if (cp != null) "adb connect 127.0.0.1:$cp && adb -s 127.0.0.1:$cp tcpip 5555; sleep 2; adb connect localhost:5555; adb devices"
            else "command -v adb-ready >/dev/null && ADB_READY_ADDR=localhost:5555 adb-ready; adb devices"
            val out = run("$script 2>&1").orEmpty()
            stopDiscovery()
            check().join()
            step.value = if (connected.value == true) Step.Done
            else Step.Failed(out.lines().lastOrNull { it.isNotBlank() && !it.startsWith("List") }?.take(160) ?: "ADB did not connect. Try again.")
        }
    }

    private fun discover(type: String, found: (Int) -> Unit) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Logs.w("adb", "discovery of $serviceType failed: $errorCode") }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                resolves.add(service to found)
            }
        }
        Logs.tryLog("adb", "discover $type") { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener); listeners += listener }
    }

    private fun stopDiscovery() {
        listeners.forEach { l -> Logs.tryLog("adb", "stop discovery") { nsd.stopServiceDiscovery(l) } }
        listeners.clear()
        resolves.clear()
    }

    private fun askCode() {
        val i = Intent(app, NotifyReceiver::class.java).setAction(Notify.ACTION_ADB_CODE)
        val reply = PendingIntent.getBroadcast(app, NOTICE_ID, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val n = Notification.Builder(app, Notify.QUESTIONS)
            .setSmallIcon(R.drawable.ic_notify).setColor(app.getColor(R.color.cat_orange))
            .setContentTitle("Type the pairing code").setContentText("The 6 digits that Wireless debugging shows.")
            .setContentIntent(Notify.open(app, null)).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Enter Code", reply).addRemoteInput(RemoteInput.Builder(Notify.KEY_REPLY).setLabel("Pairing code").build()).build())
            .build()
        app.getSystemService(NotificationManager::class.java).notify(NOTICE_ID, n)
    }

    private fun cancelNotice() = app.getSystemService(NotificationManager::class.java).cancel(NOTICE_ID)

    private companion object { const val NOTICE_ID = 9 }
}

/**
 * Settings, Always-on ADB: the state, then two steps that Android needs, then the one main action (Pair and Connect).
 * The steps read Android again each time the app comes back to the front: the user changes them in the Settings app and returns.
 */
@androidx.compose.runtime.Composable
internal fun AdbSettings() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val adb = (context.applicationContext as App).adb
    val step by adb.step.collectAsState()
    val connected by adb.connected.collectAsState()
    var devOn by remember { mutableStateOf(adb.developerOptions()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { adb.check() }
    // Developer options change in a system screen: read them again when the app comes back.
    ResumeCheck { devOn = adb.developerOptions() }
    fun open(action: String) = Logs.tryLog("adb", "open $action") { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    val working = step == AdbSetup.Step.Waiting || step == AdbSetup.Step.Code || step == AdbSetup.Step.Pairing || step == AdbSetup.Step.Connecting
    UiGroup(footer = "ADB lets agents install, test and read logs of Android apps on this phone, with no PC and no cable (pp of agentADB). " +
        "It uses port 5555 on the phone itself: no Wi-Fi needed after the setup. Only a restart of the phone stops it.") {
        row {
            UiRow("ADB", value = when (connected) { true -> "Connected"; false -> "Not connected"; null -> "Checking" },
                trailing = if (connected == true) ({ InstalledMark() }) else null)
        }
    }
    UiGroup(header = "Before You Start") {
        row {
            UiRow("Developer Options", detail = if (devOn) null else "Tap Build number 7 times in About phone.", icon = androidx.compose.material.icons.Icons.Rounded.Build,
                value = if (devOn) "On" else "Off", chevron = !devOn) { if (!devOn) open(Settings.ACTION_DEVICE_INFO_SETTINGS) }
        }
        row {
            UiRow("Wi-Fi", detail = "Wireless debugging needs Wi-Fi once, for the setup.", icon = androidx.compose.material.icons.Icons.Rounded.Wifi, chevron = true) { open(Settings.ACTION_WIFI_SETTINGS) }
        }
    }
    val detail = when (val s = step) {
        AdbSetup.Step.Idle -> "Opens Developer options. Turn on Wireless debugging, then tap Pair device with pairing code."
        AdbSetup.Step.Waiting -> "Turn on Wireless debugging, then tap Pair device with pairing code."
        AdbSetup.Step.Code -> "Type the 6 digits into the mtty notification. Keep the code on the screen."
        AdbSetup.Step.Pairing -> "Pairing"
        AdbSetup.Step.Connecting -> "Connecting and opening port 5555"
        AdbSetup.Step.Done -> "Done. ADB stays on until the phone restarts."
        is AdbSetup.Step.Failed -> s.why
    }
    UiGroup(header = "Set Up", footer = "After a restart of the phone, turn on Wireless debugging again. pp then connects by itself.") {
        row {
            UiRow(if (connected == true) "Pair Again" else "Pair and Connect", detail = detail, icon = androidx.compose.material.icons.Icons.Rounded.Link,
                trailing = {
                    when {
                        working -> { UiSpinner(); Spacer(Modifier.width(Space.sm)); UiButton("Cancel", icon = androidx.compose.material.icons.Icons.Rounded.Close, small = true) { adb.cancel() } }
                        else -> UiButton("Start", icon = androidx.compose.material.icons.Icons.Rounded.PlayArrow, prominent = connected != true, small = true, enabled = devOn) { adb.start(context) }
                    }
                })
        }
    }
}
