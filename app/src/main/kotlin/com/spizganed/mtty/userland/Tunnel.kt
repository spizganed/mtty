package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.File

/** A tunnel program that can reach this phone from other devices. [probes] are paths in the Linux system. */
private enum class Tunnel(val label: String, val probes: List<String>) {
    WireGuard("WireGuard", listOf("usr/bin/wg", "usr/bin/wireguard-go", "usr/local/bin/wireguard-go")),
    ZeroTier("ZeroTier", listOf("usr/sbin/zerotier-one", "usr/bin/zerotier-cli", "usr/local/bin/zerotier-one")),
    Cloudflare("Cloudflare Tunnel", listOf("usr/bin/cloudflared", "usr/local/bin/cloudflared")),
    NetBird("NetBird", listOf("usr/bin/netbird", "usr/local/bin/netbird")),
}

/**
 * The Tunnel page: Tailscale first (install, start, sign in, address: [TailscaleSettings]), then the other tunnels that are
 * in the Linux system. Only Tailscale has its own page; run another tunnel as a service (Servers) with its own start command.
 */
@Composable
internal fun TunnelSettings() {
    val context = LocalContext.current
    val userland = remember { (context.applicationContext as App).userland }
    var found by remember { mutableStateOf<Set<Tunnel>>(emptySet()) }
    LaunchedEffect(userland.installed.value) {
        val d = userland.installed.value
        found = if (d == null) emptySet() else Tunnel.entries.filter { t -> t.probes.any { File(userland.root(d), it).exists() } }.toSet()
    }
    TailscaleSettings()
    GlassGroup(
        header = "Other Tunnels",
        footer = "mtty finds these in the Linux system. To run one, add it in Servers with its own start command; its sign-in stays in its own tool.",
    ) {
        Tunnel.entries.forEach { t ->
            val here = t in found
            row { GlassRow(t.label, icon = if (t == Tunnel.WireGuard) Icons.Rounded.Lan else Icons.Rounded.VpnLock, value = if (here) "Installed" else "Not found", copy = false) }
        }
    }
}
