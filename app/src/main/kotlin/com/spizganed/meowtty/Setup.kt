package com.spizganed.meowtty

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private enum class Page { Welcome, KeepAlive, Install }

/**
 * First start: pick a distro, keep the app alive, install. The install runs in the app (the foreground service
 * keeps the process), so the user can leave this screen. [onInstall] starts it; [onTermux] uses agentd in Termux.
 */
@Composable
fun SetupScreen(userland: Userland, onInstall: (Distro) -> Unit, onTermux: () -> Unit) {
    val running by userland.running.collectAsState()
    val steps by userland.steps.collectAsState()
    var page by remember { mutableStateOf(if (running || steps.isNotEmpty()) Page.Install else Page.Welcome) }
    var distro by remember { mutableStateOf(Distro.Debian) }
    BackHandler(page == Page.KeepAlive) { page = Page.Welcome }
    BackHandler(page == Page.Install && !running) { page = Page.KeepAlive }

    AnimatedContent(
        page,
        transitionSpec = {
            if (targetState > initialState) {
                slideInHorizontally(tween(Motion.SCREEN, easing = LinearOutSlowInEasing)) { it } togetherWith fadeOut(tween(Motion.SMALL))
            } else {
                fadeIn(tween(Motion.SMALL)) togetherWith slideOutHorizontally(tween(Motion.SMALL, easing = FastOutLinearInEasing)) { it }
            }
        },
        label = "setup",
    ) { p ->
        when (p) {
            Page.Welcome -> Welcome(userland, distro, { distro = it }, onTermux) { page = Page.KeepAlive }
            Page.KeepAlive -> KeepAlive {
                onInstall(distro)
                page = Page.Install
            }
            Page.Install -> Install(steps, running) { onInstall(distro) }
        }
    }
}

/** A setup page: black, in the safe area, the content scrolls, the main action is at the bottom. */
@Composable
private fun SetupFrame(action: String?, enabled: Boolean = true, onAction: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Column(Modifier.weight(1f).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()).padding(top = 24.dp, bottom = 16.dp)) {
            content()
        }
        if (action != null) {
            Button(onAction, Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 52.dp), enabled = enabled) { Text(action) }
        }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun Body(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.body)

/** Free space in the app's files, in MB. */
private fun freeMb(context: Context) = context.filesDir.usableSpace shr 20

/** MB the install needs: the download, the unpacked distro, the packages and Claude Code. */
private fun needMb(d: Distro) = if (d == Distro.Arch) 3000 else 1000

@Composable
private fun Welcome(userland: Userland, distro: Distro, onDistro: (Distro) -> Unit, onTermux: () -> Unit, onNext: () -> Unit) {
    val context = LocalContext.current
    val free = remember { freeMb(context) }
    SetupFrame("Continue", enabled = free >= needMb(distro), onAction = onNext) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LogoHead(100) }
        Spacer(Modifier.height(16.dp))
        Title("Welcome to MeowTTY")
        Body("MeowTTY runs coding agents, such as Claude Code, on a Linux system inside the app. Pick the Linux system to install.")
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Distro.entries.forEach { d ->
                val on = d == distro
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable { onDistro(d) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(d.label, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("${d.line} ${d.size} MB download.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.caption)
                    }
                    if (on) Icon(Icons.Rounded.Check, "Picked", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val need = needMb(distro)
        Body(
            if (free >= need) "Needs about ${need / 1000} GB. Free: ${free / 1000} GB."
            else "Needs about ${need / 1000} GB, but only ${free / 1000} GB is free. Free some space, then open the app again.",
        )
        Body("Programs only for x86 PCs do not run: the phone is ARM.", Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(16.dp))
        TextButton(onTermux) { Text("Connect to agentd in Termux") }
    }
}

/** Notifications, the battery exemption and the child process limit: without them Android stops the agents. */
@Composable
private fun KeepAlive(onNext: () -> Unit) {
    val context = LocalContext.current
    val power = context.getSystemService(PowerManager::class.java)
    var notify by remember { mutableStateOf(notifyAllowed(context)) }
    var battery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    // The answers come from system screens: read them again while this page shows.
    LaunchedEffect(Unit) {
        while (true) {
            notify = notifyAllowed(context)
            battery = power.isIgnoringBatteryOptimizations(context.packageName)
            delay(1000)
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notify = it }

    SetupFrame("Install", onAction = onNext) {
        Title("Keep the agents running")
        Body("Agents work for minutes or hours. Android stops apps in the background to save power. Allow these, so an agent runs on with the screen off.")
        Spacer(Modifier.height(8.dp))
        if (Build.VERSION.SDK_INT >= 33) {
            Permission("Notifications", "An alert comes when an agent finishes or waits for you.", notify, "Allow") {
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // Optional: the answer is saved in the same place as the switch in Settings.
        val prefs = remember { context.getSharedPreferences("meowtty", Context.MODE_PRIVATE) }
        var bubbles by remember { mutableStateOf(prefs.getBoolean(Notify.BUBBLES, false)) }
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Chat bubbles (optional)", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Text("An alert shows as a floating bubble. You can answer an agent from any app. Change it later in Settings.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
            }
            androidx.compose.material3.Switch(bubbles, { bubbles = it; prefs.edit().putBoolean(Notify.BUBBLES, it).apply() })
        }
        Permission("No battery limit", "Android does not stop MeowTTY to save power.", battery, "Allow") {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            )
        }
        when {
            Build.VERSION.SDK_INT >= 34 -> Permission(
                "No child process limit",
                "Android stops the processes of an app above a limit. Open Developer options and switch on " +
                    "\"Disable child process restrictions\". Developer options: tap Build number 7 times in About phone.",
                null, "Open",
            ) { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            Build.VERSION.SDK_INT >= 31 -> {
                Permission(
                    "No child process limit",
                    "Android stops the processes of an app above a limit. Run this from a PC with adb:",
                    null, null,
                ) {}
                Text(
                    "adb shell device_config set_sync_disabled_for_tests persistent\n" +
                        "adb shell device_config put activity_manager max_phantom_processes 2147483647",
                    Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
                    color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, fontSize = TextSize.caption,
                )
            }
        }
    }
}

private fun notifyAllowed(context: Context) =
    Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** One item: [done] true shows a checkmark, false the button, null (the app cannot read it) the button too. */
@Composable
private fun Permission(title: String, text: String, done: Boolean?, button: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = TextSize.small)
        }
        if (done == true) Icon(Icons.Rounded.Check, "Done", tint = MaterialTheme.colorScheme.primary)
        else if (button != null) OutlinedButton(onClick) { Text(button) }
    }
}

@Composable
private fun Install(steps: List<Step>, running: Boolean, onRetry: () -> Unit) {
    val failed = steps.any { it.state == Step.State.Failed }
    SetupFrame(if (failed && !running) "Try again" else null, onAction = onRetry) {
        Title("Installing")
        Body("This takes 5 to 20 minutes. You can leave the app: the install goes on.")
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            steps.forEach { StepRow(it) }
        }
    }
}

@Composable
private fun StepRow(s: Step) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (s.state) {
                Step.State.Done -> Icon(Icons.Rounded.Check, "Done", tint = MaterialTheme.colorScheme.primary)
                Step.State.Failed -> Icon(Icons.Rounded.Close, "Failed", tint = MaterialTheme.colorScheme.error)
                Step.State.Running -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Step.State.Waiting -> Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.outline))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                s.name,
                color = if (s.state == Step.State.Waiting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (s.state == Step.State.Running) {
                Spacer(Modifier.height(6.dp))
                if (s.progress != null) LinearProgressIndicator({ s.progress }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (s.detail.isNotEmpty() && s.state != Step.State.Done) {
                Text(
                    s.detail, Modifier.padding(top = 4.dp), maxLines = 3,
                    color = if (s.state == Step.State.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = TextSize.caption,
                )
            }
        }
    }
}
