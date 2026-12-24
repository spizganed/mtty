package com.spizganed.mtty.sync
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Wi-Fi only for sync (docs/SERVICES.md): mtty sync runs only on a network that is not metered (Wi-Fi,
 * Ethernet), unless the user allows mobile data. On a metered network this stops it and remembers it; on Wi-Fi it
 * starts it again. A start on a metered network waits for Wi-Fi.
 */
class SyncNetwork(private val app: App) {
    private val prefs = app.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE)
    /** True on a metered network (mobile data, a hotspot that says so). */
    val metered = MutableStateFlow(false)
    /** True while the phone has a network that reaches the internet (Android checked it). The chat says when it is false. */
    val online = MutableStateFlow(true)
    /** The syncs that wait for Wi-Fi: "mtty-sync". */
    private val waiting = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    var mobileData: Boolean
        get() = prefs.getBoolean(PREF, false)
        set(v) { prefs.edit().putBoolean(PREF, v).apply(); apply() }

    /** True when a sync must not run now. */
    fun blocked() = metered.value && !mobileData

    /** Marks [id] to start when Wi-Fi comes. */
    fun wait(id: String) { waiting += id }

    fun install() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val now = cm.getNetworkCapabilities(cm.activeNetwork)
        metered.value = now?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) } ?: false
        online.value = now?.let(::reachesInternet) ?: false
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    online.value = reachesInternet(caps)
                    val m = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    if (m != metered.value) { metered.value = m; apply() }
                }
                // The default network is gone and no other took its place: the phone is offline.
                override fun onLost(network: Network) { online.value = false }
            })
        }.onFailure { Logs.w("SyncNetwork", "no network callback", it) }
    }

    /** Stops or starts the syncs for the network now. Off the main thread. */
    fun apply() {
        order.execute {
            if (blocked()) {
                if (app.mttySync.running()) { waiting += "mtty-sync"; app.mttySync.stop() }
                if (waiting.isNotEmpty()) Logs.i("SyncNetwork", "mobile data: paused ${waiting.joinToString()}")
            } else {
                val ids = waiting.toList(); waiting.clear()
                if ("mtty-sync" in ids && app.mttySync.wanted) app.mttySync.start() // the user can turn it off while it waits
                if (ids.isNotEmpty()) Logs.i("SyncNetwork", "Wi-Fi: started ${ids.joinToString()}")
            }
        }
    }

    /** One thread: two network changes in a row run in their order, so an old stop does not win over a new start. */
    private val order = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }

    companion object {
        const val PREF = "sync_mobile_data"
        const val WAIT_TEXT = "Waits for Wi-Fi. Allow mobile data on its page."
    }
}

/** The "Use mobile data" row of a sync page: off, the sync runs on Wi-Fi only. */
@androidx.compose.runtime.Composable
internal fun MobileDataRow() {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App
    var on by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(app.syncNetwork.mobileData) }
    val metered by app.syncNetwork.metered.collectAsState()
    UiGroup(footer = if (on) "It syncs on mobile data too: that can use much of your data plan." else if (metered) "On mobile data now: the sync waits for Wi-Fi." else "Off: the sync runs on Wi-Fi only, and waits on mobile data.") {
        row {
            UiToggleRow("Use mobile data", checked = on, icon = androidx.compose.material.icons.Icons.Rounded.SignalCellularAlt) {
                on = it; app.syncNetwork.mobileData = it
            }
        }
    }
}

/** A network that Android checked can reach the internet (a captive portal or a dead Wi-Fi is not one). */
private fun reachesInternet(caps: NetworkCapabilities) =
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
