package com.spizganed.mtty.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.spizganed.mtty.App
import com.spizganed.mtty.platform.Logs
import com.spizganed.mtty.ui.kit.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the user lets agents do with `pp`. The file is read by packages/agentADB/pp/limits.go. */
internal data class PpLimits(val anyScreen: Boolean = false, val anyApp: Boolean = false, val allow: List<String> = emptyList(), val freeAdb: Boolean = false) {
    fun json(): String = JSONObject().put("screen", if (anyScreen) "any" else "hidden").put("apps", if (anyApp) "any" else "project").put("allow", JSONArray(allow)).put("adb", if (freeAdb) "free" else "guard").toString()

    companion object {
        fun of(text: String?): PpLimits = runCatching {
            val o = JSONObject(text!!)
            val list = o.optJSONArray("allow")
            PpLimits(o.optString("screen") == "any", o.optString("apps") == "any", (0 until (list?.length() ?: 0)).map { list!!.getString(it) }, o.optString("adb") == "free")
        }.getOrDefault(PpLimits())
    }
}

/** Settings, agentADB: what it is, if ADB is on, and its limits. */
@Composable
internal fun PpSettings(onAdb: () -> Unit) {
    val app = LocalContext.current.applicationContext as App
    val connected by app.adb.connected.collectAsState()
    LaunchedEffect(Unit) { app.adb.check() }
    val dir = remember { app.userland.installed.value?.let { File(app.userland.root(it), "root/.config/agentADB") } }
    var now by remember { mutableStateOf(PpLimits.of(dir?.let { File(it, "limits.json") }?.takeIf { it.exists() }?.readText())) }
    var asked by remember { mutableStateOf(dir?.let { File(it, "asked") }?.takeIf { it.exists() }?.readLines().orEmpty().filter { it.isNotBlank() }) }
    fun save(next: PpLimits) {
        now = next
        Logs.tryLog("pp", "save the limits") { dir?.mkdirs(); File(dir ?: return@tryLog, "limits.json").writeText(next.json()) }
    }
    UiGroup(footer = "Your agents open an Android app on a hidden screen, tap, type, read it and take pictures, so they can test what they build while you keep using the phone. " +
        "agentADB is the command pp. It is part of mtty and needs Always-on ADB: the debug bridge of this phone to itself, with no PC and no cable.") {
        row { UiRow("Always-on ADB", value = when (connected) { true -> "Connected"; false -> "Not connected"; null -> "Checking" }, icon = Icons.Rounded.Android, chevron = true, onClick = onAdb) }
    }
    UiGroup(header = "What agents may use", footer = "Guarded: adb still installs, reads logs and copies files. For taps, pictures and changes to the phone it sends the agent to pp, or to you. A determined agent can get around it. Your own terminal is never guarded.") {
        row {
            UiChoiceRow("Screen", Icons.Rounded.Smartphone, listOf("Hidden only", "Mine too"), if (now.anyScreen) "Mine too" else "Hidden only", detail = "\"Mine too\" lets agents tap on the screen that you see.") { save(now.copy(anyScreen = it == "Mine too")) }
        }
        row {
            UiChoiceRow("Apps", Icons.Rounded.Android, listOf("Of the project", "Any app"), if (now.anyApp) "Any app" else "Of the project", detail = "\"Of the project\": only the apps that the folder of the chat builds.") { save(now.copy(anyApp = it == "Any app")) }
        }
        row {
            UiChoiceRow("Plain adb", UiIcons.Terminal, listOf("Guarded", "Free"), if (now.freeAdb) "Free" else "Guarded") { save(now.copy(freeAdb = it == "Free")) }
        }
    }
    val apps = (now.allow + asked).distinct()
    if (!now.anyApp && apps.isNotEmpty()) UiGroup(header = "Apps an agent asked for", footer = "On: agents may use this app from every project.") {
        apps.forEach { id -> row { UiToggleRow(id, null, id in now.allow) { on -> save(now.copy(allow = if (on) now.allow + id else now.allow - id)); if (!on && id !in asked) asked = asked + id } } }
    }
}
