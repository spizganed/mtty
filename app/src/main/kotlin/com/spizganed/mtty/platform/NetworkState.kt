package com.spizganed.mtty.platform
import com.spizganed.mtty.*

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow

/** Tells if the phone is online. */
class NetworkState(private val app: App) {
    /** True while the phone has a network that reaches the internet (Android checked it). The chat says when it is false. */
    val online = MutableStateFlow(true)

    fun install() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        online.value = cm.getNetworkCapabilities(cm.activeNetwork)?.let(::reachesInternet) ?: false
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { online.value = reachesInternet(caps) }
                // The default network is gone and no other took its place: the phone is offline.
                override fun onLost(network: Network) { online.value = false }
            })
        }.onFailure { Logs.w("NetworkState", "no network callback", it) }
    }
}

/** A network that Android checked can reach the internet (a captive portal or a dead Wi-Fi is not one). */
private fun reachesInternet(caps: NetworkCapabilities) =
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
