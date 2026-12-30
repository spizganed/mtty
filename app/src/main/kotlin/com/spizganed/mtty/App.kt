package com.spizganed.mtty
import kotlinx.coroutines.flow.first
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import androidx.compose.ui.graphics.asAndroidBitmap
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.app.Application
import android.app.Notification
import android.os.Build
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch


/** The Dev app, whatever its build: with -PmttyProfile it runs at release speed and BuildConfig.DEBUG is false. */
val devApp = BuildConfig.APPLICATION_ID.endsWith(".dev")

/** The version, the commit and the day of the build: two builds of one version look different. */
val buildName = "${BuildConfig.VERSION_NAME} · ${BuildConfig.COMMIT} · ${java.time.LocalDate.parse(BuildConfig.BUILD_DATE).format(java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.US))}"

/** Owns the mttyd link and the userland, so they live on while the app is in the background. */
/** How long the link of a closed bubble stays open. */
private const val BUBBLE_KEEP_MS = 10 * 60 * 1000L

class App : Application() {
    val mttyd by lazy { newLink() }
    val userland by lazy { Userland(this) }
    /** Always-on ADB setup (Settings, Always-on ADB). */
    val adb by lazy { AdbSetup(this) }
    val network by lazy { NetworkState(this) }
    private val localName by lazy { com.spizganed.mtty.platform.LocalName(this) }
    val services by lazy { Services(this, userland) }
    /** The sessions with a reply not seen yet (the menu button and the menu drawer show them). */
    val unread = Unread()
    /** The pinned chats of the menu drawer. */
    val sound by lazy { com.spizganed.mtty.platform.LinuxSound(this) }
    val pins by lazy { Pins(getSharedPreferences("mtty", MODE_PRIVATE)) }

    private fun linuxRoot() = userland.installed.value?.let(userland::root)
    /** The keys of the user, and the questions of agents for one. The first use reads a file. */
    val keys by lazy {
        com.spizganed.mtty.keys.KeyDesk(com.spizganed.mtty.keys.KeyVault(java.io.File(filesDir, com.spizganed.mtty.keys.KeyVault.FILE), com.spizganed.mtty.keys.PhoneSealer), com.spizganed.mtty.keys.KeyFiles(::linuxRoot), ::linuxRoot, scope, answer = mttyd::answerKey)
    }

    /** What the pages of paired PCs ask of the keys. */
    val pcKeys by lazy { com.spizganed.mtty.keys.PcKeys(keys, scope, answer = mttyd::answerKey) }
    val pcSettings by lazy { com.spizganed.mtty.ui.settings.PcSettings(scope, mttyd::answerKey) }

    /** A link of its own to mttyd. A bubble follows one session; the shared link follows the one in the app. */
    fun newLink() = Mttyd("ws://127.0.0.1") { userland.installed.value?.let(userland::mttydSocket) }

    /** Opens [link] with the token of the userland. */
    suspend fun connectLink(link: Mttyd) {
        val token = userland.startMttyd()
        if (!token.isNullOrEmpty()) link.open(token)
    }
    val scope = MainScope()

    // The links of the bubbles, one for each session. A bubble that opens again gets its link back with the chat and
    // the usage already loaded, so it shows at once. A link closes BUBBLE_KEEP_MS after its bubble closed.
    private val bubbleLinks = mutableMapOf<String, Mttyd>()
    private val bubbleClose = mutableMapOf<String, kotlinx.coroutines.Job>()
    private val bubbleAlerts = mutableMapOf<String, kotlinx.coroutines.Job>()

    /** The session state of the app window (drafts, scroll places): it outlives a new MainActivity. */
    val mainWindow = SessionWindow()

    /** The session state of each bubble window, kept as long as its link. */
    private val bubbleWindows = mutableMapOf<String, SessionWindow>()

    /** The session state of the bubble of [session]. Call on the main thread. */
    fun bubbleWindow(session: String): SessionWindow = bubbleWindows.getOrPut(session) { SessionWindow() }

    /** The bubble activities that use the link of each session: a session can have two (documentLaunchMode "always"). */
    private val bubbleUsers = mutableMapOf<String, Int>()

    /** A bubble window of [session] exists, open or folded. */
    fun bubbleLives(session: String) = (bubbleUsers[session] ?: 0) > 0

    /** The link for the bubble of [session]. Call on the main thread, once for each activity; [releaseBubbleLink] gives it back. */
    fun bubbleLink(session: String): Mttyd {
        bubbleClose.remove(session)?.cancel()
        bubbleUsers[session] = (bubbleUsers[session] ?: 0) + 1
        return bubbleLinks.getOrPut(session) {
            newLink().also { link ->
                // mttyd gives the alerts it kept to the first link that connects. When that is a bubble, the main link is down.
                bubbleAlerts[session] = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    link.events.collect { if (it is Event.Alert && !mttyd.connected.value) alertOutside(it, link) }
                }
                link.attach(session)
                scope.launch { connectLink(link) }
            }
        }
    }

    /**
     * A bubble activity of [session] closed. When it was the last one, the link stays for a while, in case the bubble opens again.
     */
    fun releaseBubbleLink(session: String) {
        val left = (bubbleUsers[session] ?: 1) - 1
        if (left > 0) { bubbleUsers[session] = left; return }
        bubbleUsers.remove(session)
        bubbleClose.remove(session)?.cancel()
        bubbleClose[session] = scope.launch {
            kotlinx.coroutines.delay(BUBBLE_KEEP_MS)
            bubbleClose.remove(session)
            bubbleLinks.remove(session)?.close()
            bubbleAlerts.remove(session)?.cancel()
            bubbleWindows.remove(session)
        }
    }

    /**
     * Stops all of the Linux system: the services, the mttyd link, then every program. Nothing starts again in this process
     * ([Userland.halted]), so the caller can replace its files. The app must restart after it. Call off the main thread.
     */
    fun stopLinux() {
        userland.halted = true
        services.stopAll()
        mttyd.close()
        userland.stopAll()
    }

    /** Installs [d] and keeps the process alive with the foreground service while it runs. */
    fun install(d: Distro, modules: Set<String> = emptySet()) {
        if (userland.running.value || installing || userland.halted) return
        installing = true
        if (!LinkService.running) startForegroundService(Intent(this, LinkService::class.java))
        scope.launch { try { userland.install(d, modules) } finally { installing = false } }
    }

    /** True from the tap on Install until the install ends: `userland.running` turns true only later, in the IO thread. */
    private var installing = false

    /** Runs [Notify.sync] again with the chats as they are: after an unlock, or when the app leaves the screen. */
    fun syncOutside() { syncs.value++ }
    private val syncs = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** The started activities of the app: more than none means a window is on the screen. */
    @Volatile
    var onScreen = 0
        private set

    /** An alert of [link] for a chat that no window in front shows. */
    private fun alertOutside(e: Event.Alert, link: Mttyd) {
        if (unread.isShown(e.session)) return
        val s = link.sessions.value.firstOrNull { it.name == e.session }
        // Helpers work on: the chat is not done yet, and its last helper brings the alert.
        if (e.kind != "waiting" && e.helpers > 0) return
        if (e.kind != "waiting") unread.done(e.session)
        if (!foreground) Notify.alert(this, e, s)
    }

    /** True while MainActivity is in front. */
    @Volatile
    var foreground = false

    /**
     * The app went to the background (or Android needs memory): the decoded chat images go first, so Android keeps the process
     * and its sessions longer (LowMemory.kt). A screen that shows an image asks for it again.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) android.os.Handler(mainLooper).post {
            (bubbleLinks.values + mttyd).forEach { it.trimMemory() }
            com.spizganed.mtty.platform.Stt.releaseIfIdle()
            com.spizganed.mtty.platform.VoiceMode.releaseIfIdle()
        }
    }

    /** False from Quit until the user (the app, a widget button) or a schedule starts mtty again: Android makes this process also for a widget update, and nothing may run then. */
    private val awake by lazy { kotlinx.coroutines.flow.MutableStateFlow(!getSharedPreferences("mtty", MODE_PRIVATE).getBoolean(QUIT, false)) }
    fun wake() { if (!awake.value) { getSharedPreferences("mtty", MODE_PRIVATE).edit().remove(QUIT).apply(); awake.value = true } }
    /** Call before the process ends: it writes at once. */
    @android.annotation.SuppressLint("ApplySharedPref")
    fun sleepUntilOpened() { getSharedPreferences("mtty", MODE_PRIVATE).edit().putBoolean(QUIT, true).commit() }

    /** The look that mttyd has. A pick of a PC comes from there and does not go back. */
    private var lookTold: Map<String, Any>? = null

    /** Tells mttyd the look: the page of mtty Remote has the same. */
    private fun tellLook(hello: Boolean = false) {
        com.spizganed.mtty.ui.kit.ChatLook.load(this)
        val now = com.spizganed.mtty.ui.kit.ChatLook.look()
        if (!hello && now == lookTold) return
        lookTold = now
        mttyd.send("look", "set" to org.json.JSONObject(now), "hello" to hello)
    }
    // A pref goes in before the field of AppTheme: the look is read after both. Held here: Android keeps only a weak reference.
    private val lookChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        scope.launch { tellLook(); tellNames(); if (key in WIDGET_PREFS) { ServicesWidget.update(this@App); ScriptsWidget.update(this@App) } }
    }

    /** The names of the chats, for the page of a PC. */
    private var namesTold: Map<String, String>? = null
    private fun tellNames(hello: Boolean = false) {
        val now = com.spizganed.mtty.ui.kit.ChatNames.all()
        if (!hello && now == namesTold) return
        namesTold = now
        mttyd.send("chat-names", "set" to org.json.JSONObject(now), "hello" to hello)
    }

    private var pinsTold: Set<String>? = null
    private fun tellPins(hello: Boolean = false) {
        val now = pins.keys.value
        if (!hello && now == pinsTold) return
        pinsTold = now
        mttyd.send("chat-pins", "list" to org.json.JSONArray(now.sorted()), "hello" to hello)
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { onScreen++ }
            override fun onActivityStopped(a: android.app.Activity) { onScreen-- }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        // First: a crash from here on leaves a report (Crashes).
        Crashes.install(this)
        initBrands(this)
        // Move cold-start disk/Binder setup off the main thread.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            Logs.init(this@App)
            // Android drops the overnight cloud job at a reboot: set it again.
            runCatching { CloudBackup.schedule(this@App) }.onFailure { Logs.w("CloudBackup", "schedule", it) }
            val prefs = getSharedPreferences("mtty", MODE_PRIVATE)
            if (prefs.getInt("channels.ver", 0) != BuildConfig.VERSION_CODE) {
                Notify.channels(this@App)
                prefs.edit().putInt("channels.ver", BuildConfig.VERSION_CODE).apply()
            }
            ScriptsWidget.update(this@App)
        }
        // The Linux system follows the zone of this phone, also when the user changes it or travels.
        registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { val id = i.getStringExtra("time-zone"); scope.launch(kotlinx.coroutines.Dispatchers.IO) { userland.syncTimeZoneNow(id) } }
        }, android.content.IntentFilter(Intent.ACTION_TIMEZONE_CHANGED))
        // The quiet bubbles wait for the unlock (Notify.locked).
        registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                syncOutside()
            }
        }, android.content.IntentFilter(Intent.ACTION_USER_PRESENT))
        // No content capture: Compose then sends no screen text (chats, the terminal) to the system capture service, and a
        // screen change does not walk the semantics tree on the main thread (about 18 ms for each chat switch, Dev build).
        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        androidx.compose.ui.contentcapture.ContentCaptureManager.isEnabled = false
        com.spizganed.mtty.term.TermPerf.enabled = BuildConfig.DEBUG
        packageManager.getPackageInfo(packageName, 0).let { seedMode(getSharedPreferences("mtty", MODE_PRIVATE), it.firstInstallTime == it.lastUpdateTime) }
        // The services of services.toml: the file is watched, and the entries that ask for it start now.
        network.install()
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { awake.first { it }; services.watch() }
        sound.install()
        mttyd.onServices = { cmd, id, lines, chat, entry -> services.handle(cmd, id, lines, chat, entry) }
        mttyd.onKill = { Notify.closeBubble(this, it) }
        ChatNames.load(getSharedPreferences("mtty", MODE_PRIVATE))
        scope.launch { mttyd.sessions.collect(pins::adopt) }
        // The page for the PC has a name in the home network while it is on.
        scope.launch { mttyd.connected.collect { if (it) { mttyd.web.ask(); tellLook(hello = true); tellPins(hello = true); tellNames(hello = true) } } }
        scope.launch { pins.keys.collect { tellPins() } }
        mttyd.web.onNames = { if (it != com.spizganed.mtty.ui.kit.ChatNames.all()) { namesTold = it; com.spizganed.mtty.ui.kit.ChatNames.take(it); mttyd.send("list"); mttyd.send("history") } }
        mttyd.web.onPins = { pinsTold = it; pins.take(it) }
        mttyd.web.onLook = { lookTold = null; com.spizganed.mtty.ui.kit.ChatLook.takeLook(it); lookTold = com.spizganed.mtty.ui.kit.ChatLook.look() }
        getSharedPreferences("mtty", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(lookChanged)
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { mttyd.web.state.collect { localName.turn(it?.on == true) } }
        mttyd.onApi = { cmd, text, who, session -> ApiCommand.run(this, cmd, text, who, session) }
        mttyd.keys.onAsk = {
            val what = it.optString("what")
            if (what == "pc-setting" || what == "pc-gone") pcSettings.take(it)
            if (what != "pc-setting") if (what.startsWith("pc-")) pcKeys.take(it) else keys.take(it)
        }
        mttyd.onSubagentTimeout = { getSharedPreferences("mtty", MODE_PRIVATE).edit().putInt("subagent_perm_timeout_mins", it).apply() }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            keys.sweep()
            launch { mttyd.connected.collect { if (it) mttyd.keys.news() else { keys.drop(); pcKeys.drop(); pcSettings.drop() } } }
            launch { kotlinx.coroutines.flow.combine(keys.vault.keys, keys.asks) { a, b -> a to b }.collect { mttyd.keys.news() } }
            launch {
                var old = emptyList<com.spizganed.mtty.keys.PcAsk>()
                pcKeys.asks.collect { now ->
                    (old - now.toSet()).forEach { Notify.keyDone(this@App, it.req) }
                    (now - old.toSet()).forEach { a -> launch { kotlinx.coroutines.delay(KEY_ALERT_MS); if (!a.seen && a in pcKeys.asks.value) Notify.pcKeyAsk(this@App, a) } }
                    old = now
                }
            }
            launch {
                var old = emptyList<com.spizganed.mtty.ui.settings.PcSettingAsk>()
                pcSettings.asks.collect { now ->
                    (old - now.toSet()).forEach { Notify.keyDone(this@App, it.req) }
                    (now - old.toSet()).forEach { a -> launch { kotlinx.coroutines.delay(KEY_ALERT_MS); if (!a.seen && a in pcSettings.asks.value) Notify.pcSettingAsk(this@App, a) } }
                    old = now
                }
            }
            var before = emptyList<com.spizganed.mtty.keys.KeyAsk>()
            keys.asks.collect { now ->
                (before - now.toSet()).forEach { Notify.keyDone(this@App, it) }
                // A card on screen needs no alert: it says so in its first frames.
                (now - before.toSet()).forEach { a -> launch { kotlinx.coroutines.delay(KEY_ALERT_MS); if (!a.seen && a in keys.asks.value) Notify.keyAsk(this@App, a, mttyd.sessions.value.firstOrNull { it.name == a.session }) } }
                before = now
            }
        }
        mttyd.onRun = { m, out, stop -> RunCommand.run(userland, m, out, stop) }
        // Scheduled chats run with the app closed: each new list of mttyd sets the alarm to the next run.
        scope.launch { Schedules.list.collect { it?.let { l -> ScheduleAlarm.arm(this@App, l) } } }
        // mttyd stopped (a crash, a kill): the link tries again every 2 s, but nothing starts mttyd. Start it again at once
        // when its process ended, else after 10 s with no link. startMttyd does nothing while a mttyd still holds the port:
        // after 90 s with no link a mttyd that holds the port but does not answer (a hung event loop) is stopped first.
        scope.launch {
            awake.first { it }
            mttyd.connected.collectLatest { up ->
                if (up) {
                    val mins = getSharedPreferences("mtty", MODE_PRIVATE).getInt("subagent_perm_timeout_mins", 0)
                    mttyd.setSubagentTimeout(mins)
                    // The programs of the chats can hold the socket of a dead mttyd open: the link itself would notice only at the next
                    // ping. The end of the process says it at once. An end from before this link is old news.
                    userland.mttydDied.tryReceive()
                    userland.mttydDied.receive()
                    userland.mttydDied.trySend(Unit) // for the start below, when the link is down
                    mttyd.lost("mttyd ended")
                    return@collectLatest
                }
                var waited = 0L
                while (true) {
                    // A mttyd that does not start for 5 minutes gets a try each minute.
                    val wait = if (waited < 300_000L) 10_000L else 60_000L
                    val died = kotlinx.coroutines.withTimeoutOrNull(wait) { userland.mttydDied.receive() } != null
                    if (!died) waited += wait
                    // A closed link (Exit in the notification) stays closed.
                    if (!mttyd.linkWanted || userland.installed.value == null || userland.running.value) continue
                    if (!died && waited >= 90_000 && waited % 90_000 == 0L) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { userland.stopMttyd() }
                    userland.startMttyd()?.let { mttyd.open(it) }
                }
            }
        }
        // The home screen widget follows the servers, their states, and the projects (the icons of the chats).
        scope.launch { kotlinx.coroutines.flow.combine(services.list, services.states, mttyd.projects) { l, st, p -> Triple(l, st, p) }.collect { ServicesWidget.update(this@App) } }
        // An alert comes when no window in front shows its chat. With the app in front, a chat that needs you says so inside the app
        // ([Event.Alert] in MainActivity) and a finished one marks the menu button.
        scope.launch {
            mttyd.events.collect { e -> if (e is Event.Alert) alertOutside(e, mttyd) }
        }
        // What is on the phone outside the app follows the chats: a bubble shows its state, an answered question goes away.
        scope.launch {
            val states = kotlinx.coroutines.flow.combine(mttyd.sessions, unread.sessions, mttyd.connected) { l, u, up -> if (up) l.map { it to chatStatus(it, it.name in u) } else null }
                .distinctUntilChanged { a, b -> a?.map { (s, st) -> listOf(s.name, st, s.prompt?.id, s.title) } == b?.map { (s, st) -> listOf(s.name, st, s.prompt?.id, s.title) } }
            kotlinx.coroutines.flow.combine(states, syncs) { l, _ -> l }
                .collect { l -> if (l != null) { Notify.sync(this@App, l); ServicesWidget.update(this@App) } }
        }
    }
}

/** The name of the agent of a harness, for people: "Claude Code", "Codex", "OpenCode", "Oh My Pi", "pi", "Shell". */
private const val QUIT = "quit"
private const val KEY_ALERT_MS = 700L

fun agentName(harness: String?): String = when (brandOfHarness(harness ?: "") ?: harness) {
    "claudecode" -> "Claude Code"
    "openrouter" -> "Claude"
    "codex" -> "Codex"
    "opencode" -> "OpenCode"
    "omp" -> "Oh My Pi"
    "pimono" -> "pi"
    "hermes" -> "Hermes"
    "antigravity" -> "Antigravity"
    "cursor" -> "Cursor"
    "grok" -> "Grok"
    "deepseek" -> "DeepSeek"
    "shell" -> "Shell"
    else -> "The agent"
}

/** The folder of a session as a name: "QuickBuds", or "Ubuntu" for "/". */
fun projectName(path: String?): String? = path?.trimEnd('/')?.let { if (it.isEmpty()) "Ubuntu" else it.substringAfterLast('/') }

/** "Claude Code · QuickBuds": the title of a session outside the app. Null when the harness is not known. */
fun sessionTitle(harness: String?, path: String?): String? =
    harness?.let { listOfNotNull(agentName(it), projectName(path)).joinToString(" · ") }

/** The name of a chat outside the app: its own title, so two chats of one project differ. A chat with none has the agent and folder. */
fun chatName(s: Session?, session: String): String = s?.title?.ifBlank { null } ?: sessionTitle(s?.window, s?.path) ?: session

object Notify {
    /** A chat that needs an answer. [DONE]: a chat that finished or failed. Two channels, so each has its own sound. The dev app is silent: it runs next to the real one. */
    val ALERTS = if (BuildConfig.DEBUG) "alerts_dev" else "alerts"
    val DONE = if (BuildConfig.DEBUG) "done_dev" else "done"
    const val LINK = "link_quiet"
    const val BUBBLES = "bubbles"
    /** Chat bubbles are on until the user turns them off. */
    const val BUBBLES_DEFAULT = true
    const val OPENED = "opened"
    const val EXTRA_SESSION = "session"
    const val EXTRA_SERVICES = "services"
    /** Notifications that a script posts with `mtty-api notify`. */
    const val SCRIPTS = "scripts"

    /** The tag of every script notification (mtty-api notify, dialog): its ids never collide with the ids of sessions. */
    const val SCRIPT_TAG = "script"
    /** Questions that a script asks with `mtty-api dialog`: heads-up, because the script waits. */
    const val QUESTIONS = "questions"
    /** Android stopped a process of the Linux system (the child process limit). */
    const val STOPPED = "stopped"
    private const val STOPPED_ID = 3
    private const val SCHEDULE_ID = 5
    private const val STOPPED_AT = "stopped.at"

    /**
     * mttyd ended by SIGKILL while the app ran on: Android's child process limit is the likely cause (low memory ends the
     * whole app). One notice a day; a tap opens Developer options ("Disable child process restrictions", Android 14 and up).
     */
    private const val BACKUP_FAILED_ID = 4

    /** A notification with the icon and the colour of the app. */
    fun builder(context: Context, channel: String): Notification.Builder =
        Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_notify).setColor(context.getColor(R.color.cat_orange))

    /** Posts [b]. False when the notifications of the app are off: nothing shows then. */
    fun post(context: Context, id: Int, b: Notification.Builder, tag: String? = null): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return false
        nm.notify(tag, id, b.build())
        return true
    }

    // Request codes of the PendingIntents that open MainActivity. Each its own: two with one code and one target are one,
    // and the last extras win. [open] with no chat takes 0, and STOPPED_ID to SCHEDULE_ID are taken too.
    const val WIDGET_SERVICES_CODE = 6
    const val WIDGET_SCRIPTS_CODE = 7
    private const val KEYS_CODE = 8
    private const val UPDATE_ID = 10 // 9 is the notice of AdbSetup

    /** The update is on the phone and waits for the user. A tap opens [confirm], the screen of the Android installer. */
    fun updateReady(context: Context, confirm: Intent) {
        val tap = PendingIntent.getActivity(context, UPDATE_ID, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        post(context, UPDATE_ID, builder(context, ALERTS).setContentTitle("mtty update ready").setContentText("Tap to install.").setContentIntent(tap).setAutoCancel(true))
    }

    /** The nightly small backup failed: say why. A tap opens the app. The next failure replaces this alert. */
    fun backupFailed(context: Context, error: String) {
        val target = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(context, BACKUP_FAILED_ID, target, PendingIntent.FLAG_IMMUTABLE)
        post(context, BACKUP_FAILED_ID, builder(context, ALERTS).setContentTitle("The backup failed")
            .setContentText(error).setStyle(Notification.BigTextStyle().bigText(error)).setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(true))
    }

    fun stopped(context: Context) {
        if (Build.VERSION.SDK_INT < 31 || !notifyAllowed(context)) return
        val prefs = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(STOPPED_AT, 0L) < 24 * 3600_000L) return
        prefs.edit().putLong(STOPPED_AT, System.currentTimeMillis()).apply()
        // The tap opens the page with the fix for this Android version (ChildLimitPanel).
        val target = Intent(context, MainActivity::class.java).putExtra(EXTRA_SETTINGS_PAGE, ChildLimit.PAGE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(context, STOPPED_ID, target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val text = "mtty started it again. Tap to see how to lift the child process limit, so agents keep running."
        post(context, STOPPED_ID, builder(context, STOPPED).setContentTitle("Android stopped Ubuntu")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(tap).setAutoCancel(true))
    }

    /** The time of a schedule came, and Android did not let the closed app start. A tap opens the app, which runs it. */
    fun scheduleWaits(context: Context) {
        val tap = PendingIntent.getActivity(context, SCHEDULE_ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        post(context, SCHEDULE_ID, builder(context, ALERTS).setContentTitle("Scheduled chat waiting")
            .setContentText("Tap to open mtty and run it.").setContentIntent(tap).setAutoCancel(true))
    }

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (BuildConfig.DEBUG) listOf("alerts", "done").forEach(nm::deleteNotificationChannel)
        listOf("link", "services").forEach(nm::deleteNotificationChannel)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(ALERTS, "An agent needs you", NotificationManager.IMPORTANCE_HIGH).apply { if (BuildConfig.DEBUG) setSound(null, null) },
                NotificationChannel(DONE, "An agent is done", NotificationManager.IMPORTANCE_HIGH).apply { if (BuildConfig.DEBUG) setSound(null, null) },
                NotificationChannel(OPENED, "Bubbles of open chats", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
                NotificationChannel(SCRIPTS, "From your scripts", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(QUESTIONS, "Questions from your scripts", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(STOPPED, "Server or Ubuntu stopped", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(LINK, "Background service", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                    setSound(null, null)
                    enableVibration(false)
                },
            ),
        )
    }

    /** A service crashed for good. The button opens a new chat with the request to fix it, ready to send ([fixRequest]). */
    fun serviceFailed(context: Context, s: SvcEntry, reason: String?) {
        fun to(code: Int, fill: Intent.() -> Unit) = PendingIntent.getActivity(
            context, code, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK).apply(fill),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = reason ?: "Stopped with an error."
        post(context, s.id.hashCode(),
            builder(context, STOPPED).setContentTitle("${s.label} stopped")
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
                .setContentIntent(to(s.id.hashCode()) {
                    when {
                        s.feature -> putExtra(EXTRA_SETTINGS_PAGE, "Tunnel")
                        s.id == HERMES_ID -> putExtra(EXTRA_SETTINGS_PAGE, "Hermes")
                        else -> putExtra(EXTRA_SERVICES, true)
                    }
                })
                // Its own action: the hash of "web2" is the hash of "web1" plus one, so the code alone does not tell them apart.
                .addAction(Notification.Action.Builder(null, "Fix with Agent", to(s.id.hashCode()) { setAction(EXTRA_FIX).putExtra(EXTRA_FIX, s.id) }).build()),
            tag = SERVICE_TAG,
        )
    }

    /** The service runs again: its alert is old news. */
    fun serviceFine(context: Context, id: String) = context.getSystemService(NotificationManager::class.java).cancel(SERVICE_TAG, id.hashCode())

    private const val SERVICE_TAG = "service"
    const val EXTRA_FIX = "fix"

    private const val KEY_TAG = "key"

    /** An agent asks for a key. A tap opens the card: in its chat, or on the page Keys when no chat shows it. Nothing is typed here. */
    fun keyAsk(context: Context, a: com.spizganed.mtty.keys.KeyAsk, chat: Session?) {
        val tap = if (chat != null && chat.window != SHELL) open(context, chat.name) else keysPage(context)
        val text = com.spizganed.mtty.ui.kit.keyAskWords(a) + "\nTap to answer."
        post(context, a.req, builder(context, ALERTS).setContentTitle(com.spizganed.mtty.ui.kit.keyAskTitle(a)).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(tap).setAutoCancel(true), KEY_TAG)
    }

    private fun keysPage(context: Context) = PendingIntent.getActivity(
        context, KEYS_CODE, Intent(context, MainActivity::class.java).putExtra(EXTRA_SETTINGS_PAGE, "Keys").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The page of a PC wants something with a key: the card is on the page Keys. */
    fun pcKeyAsk(context: Context, a: com.spizganed.mtty.keys.PcAsk) = post(context, a.req, builder(context, ALERTS).setContentTitle(a.title).setContentText("${a.pc}. Tap to answer.").setContentIntent(keysPage(context)).setAutoCancel(true), KEY_TAG)

    /** The page of a PC wants a setting that lets an agent do more: the app shows the question on any screen. */
    fun pcSettingAsk(context: Context, a: com.spizganed.mtty.ui.settings.PcSettingAsk) = post(context, a.req, builder(context, ALERTS).setContentTitle(com.spizganed.mtty.ui.settings.pcSettingTitle(a)).setContentText("${a.pc}. Tap to answer.").setContentIntent(open(context, null)).setAutoCancel(true), KEY_TAG)

    fun keyDone(context: Context, a: com.spizganed.mtty.keys.KeyAsk) = keyDone(context, a.req)
    fun keyDone(context: Context, req: Int) = context.getSystemService(NotificationManager::class.java).cancel(KEY_TAG, req)

    /** The tap on a notification: the app, or with a [session] its chat, as a bubble when they are on ([OpenChat]). */
    fun open(context: Context, session: String?): PendingIntent = PendingIntent.getActivity(
        context,
        session.hashCode(),
        if (session == null) Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        else Intent(context, OpenChat::class.java).putExtra(EXTRA_SESSION, session),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Chat bubbles are on in mtty and Android allows them. */
    fun bubblesOn(context: Context): Boolean = Build.VERSION.SDK_INT >= 30 && notifyAllowed(context) &&
        context.getSharedPreferences("mtty", Context.MODE_PRIVATE).getBoolean(BUBBLES, BUBBLES_DEFAULT) &&
        context.getSystemService(NotificationManager::class.java).areBubblesAllowed()

    /** Opens the bubble of [s], expanded. Android expands it only while an activity of the app is in front. The bubble that floats already keeps its tag, so there is no second one. */
    @androidx.annotation.RequiresApi(30)
    fun openBubble(context: Context, s: Session) {
        val nm = context.getSystemService(NotificationManager::class.java)
        dismissed -= s.name
        post(nm, bubbleOf(nm, s.name)?.tag, s.name.hashCode(), quietBubble(context, s, chatStatus(s, false), expand = true))
    }

    /** True when Android shows the notification of [session] as a bubble: it takes the flag off one that it does not allow. */
    fun isBubble(context: Context, session: String): Boolean =
        bubbleOf(context.getSystemService(NotificationManager::class.java), session)?.let { it.notification.flags and Notification.FLAG_BUBBLE != 0 } == true

    private fun bubbleOf(nm: NotificationManager, session: String) = nm.activeNotifications.firstOrNull { it.id == session.hashCode() && (it.tag == null || it.tag == BACKGROUND) }

    /** The bubble of a chat with no news: its state in words and as a ring, no entry in the shade and no sound. */
    @androidx.annotation.RequiresApi(30)
    private fun quietBubble(context: Context, s: Session, status: ChatStatus, expand: Boolean = false): Notification {
        val text = statusWords(s, status) ?: "Ready"
        val b = Notification.Builder(context, OPENED)
            .setSmallIcon(R.drawable.ic_notify).setColor(context.getColor(R.color.cat_orange))
            .setContentTitle(chatName(s, s.name)).setContentText(text).setSubText(sessionTitle(s.window, s.path))
            .setContentIntent(open(context, s.name)).setOnlyAlertOnce(true)
            .addExtras(android.os.Bundle().apply { putString(STATE, stateOf(s.name, status)) })
        bubble(context, b, s, s.name, text, status, expand = expand, suppress = true)
        return b.build()
    }

    /**
     * The lock screen can hide silent entries, and Android removes a bubble whose entry changes while it is hidden
     * ("no longer a bubble"). So no quiet bubble is posted then: the next [sync] is after the unlock. The lock comes up to a second
     * after the screen went off, and the unfolded bubble stops in between: a screen that is off counts too.
     */
    private fun locked(context: Context) = context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked ||
        !context.getSystemService(android.os.PowerManager::class.java).isInteractive

    /** The extra of a notification that names the [ChatStatus] it shows. */
    private const val STATE = "mtty.state"
    const val BACKGROUND = "bg"

    /** The chat whose bubble is unfolded now. Its icon has a thick ring: the arrow of Android under it is too small to see. */
    @Volatile private var unfolded: String? = null

    fun unfolded(app: App, session: String, on: Boolean) {
        if (on) unfolded = session else if (unfolded == session) unfolded = null else return
        app.syncOutside()
    }

    /** What [STATE] says of a chat: a bubble gets a new icon when it changes. */
    private fun stateOf(session: String, status: ChatStatus) = status.name + if (session == unfolded) "+" else ""

    /** MainActivity is on screen: no chat floats. */
    @Volatile
    var appShows = false
        private set

    /** The bubbles that the user dragged away, and how often each chat got its bubble since the app left the screen. */
    private val dismissed = java.util.Collections.synchronizedSet(HashSet<String>())
    private val posts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private const val POSTS_MAX = 3
    private const val BUBBLE_CHECK_MS = 3_000L

    /**
     * When a bubble of each chat went away. Android closes it with an animation (0.7 s seen). The same bubble posted again in that time
     * leaves a dead icon next to the new one, which opens nothing and cannot be dragged away.
     */
    private val droppedAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private const val BUBBLE_GONE_MS = 1_500L

    /** When each chat got its last notification. Android sets the bubble flag only a moment after the post. */
    private val postedAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private const val BUBBLE_FLAG_MS = 1_000L

    /** Posts a notification that can be a bubble. */
    private fun post(nm: NotificationManager, tag: String?, id: Int, n: Notification) { postedAt[id] = android.os.SystemClock.elapsedRealtime(); nm.notify(tag, id, n) }

    /** Takes a notification away. Every one that can be a bubble goes through here. */
    fun drop(nm: NotificationManager, tag: String?, id: Int) { droppedAt[id] = android.os.SystemClock.elapsedRealtime(); nm.cancel(tag, id) }

    /**
     * The user dragged the bubble of [session] away: it stays away until the chat has news or the user opens it, also in the app. Android says the same when
     * it takes a bubble away itself behind the lock screen, where nobody can drag one: that bubble comes back after the unlock.
     */
    fun dismissed(context: Context, session: String) {
        droppedAt[session.hashCode()] = android.os.SystemClock.elapsedRealtime()
        if (!locked(context)) dismissed += session
    }

    fun appOnScreen(context: Context, on: Boolean) {
        appShows = on
        posts.clear()
        if (on) return hideBubbles(context)
        val app = context.applicationContext as App
        // The user had this chat open in the app: it floats again, also when its bubble was away.
        app.mttyd.wanted.value?.let { dismissed -= it }
        app.syncOutside()
    }

    /**
     * Each open chat floats as a folded bubble while the app is not on screen, with no entry in the shade: also a chat that starts
     * later, and one whose bubble Android took away. A look after [BUBBLE_CHECK_MS] finds those; [POSTS_MAX] ends a loop.
     */
    @androidx.annotation.RequiresApi(30)
    private fun keepBubbles(context: Context, nm: NotificationManager, states: List<Pair<Session, ChatStatus>>) {
        if (appShows || locked(context) || !bubblesOn(context)) return
        val app = context.applicationContext as App
        var again = 0L
        states.forEach { (s, status) ->
            if (s.window == "shell" || s.name in dismissed || (posts[s.name] ?: 0) >= POSTS_MAX) return@forEach
            val now = bubbleOf(nm, s.name)
            // An alert stays as it is. A quiet entry without the flag is a bubble that Android took away.
            if (now != null && (now.notification.channelId != OPENED || now.notification.flags and Notification.FLAG_BUBBLE != 0)) return@forEach
            // Its window still lives, or the post is so new that Android did not set the flag yet: nothing was taken away. To cancel it here
            // closed the bubble under the finger of the user after each message.
            if (now != null && app.bubbleLives(s.name)) return@forEach
            if (now != null && android.os.SystemClock.elapsedRealtime() - (postedAt[now.id] ?: 0L) < BUBBLE_FLAG_MS) { again = maxOf(again, BUBBLE_FLAG_MS); return@forEach }
            if (now != null) drop(nm, now.tag, now.id)
            val left = BUBBLE_GONE_MS - (android.os.SystemClock.elapsedRealtime() - (droppedAt[s.name.hashCode()] ?: -BUBBLE_GONE_MS))
            if (left > 0) { again = maxOf(again, left); return@forEach }
            posts.merge(s.name, 1, Int::plus)
            runCatching { post(nm, BACKGROUND, s.name.hashCode(), quietBubble(context, s, status)) }
                .onSuccess { again = maxOf(again, BUBBLE_CHECK_MS) }.onFailure { Logs.e("Notify", "background bubble failed", it) }
        }
        if (again > 0) app.scope.launch { kotlinx.coroutines.delay(again); app.syncOutside() }
    }

    /**
     * Brings what is on the phone outside the app in line with the chats: a question that got its answer (in the app, in a bubble, by
     * a timeout) loses its alert with the dead buttons, a chat that was seen is no news any more, and a bubble shows the state now.
     * Silent. An alert that is still true stays as it is. [states]: every open chat with its status.
     */
    fun sync(context: Context, states: List<Pair<Session, ChatStatus>>) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val on = nm.activeNotifications.filter { it.tag == null || it.tag == BACKGROUND }
        // A chat that ended leaves no alert and no bubble with a dead Reply button.
        val open = states.mapTo(HashSet()) { it.first.name.hashCode() }
        if (open.isNotEmpty()) on.filter { it.id !in open && it.notification.extras.getString(STATE) != null }.forEach { drop(nm, it.tag, it.id) }
        states.forEach { (s, status) ->
            val n = on.firstOrNull { it.id == s.name.hashCode() } ?: return@forEach
            val shown = n.notification.extras.getString(STATE) ?: return@forEach
            if (shown == status.name + s.prompt?.id.orEmpty() || shown == stateOf(s.name, status)) return@forEach
            // The alert itself comes with its own event: only the way back to quiet is done here.
            if (status == ChatStatus.NeedsYou) return@forEach
            if (Build.VERSION.SDK_INT >= 30 && n.notification.bubbleMetadata != null) {
                if (!locked(context)) runCatching { post(nm, n.tag, n.id, quietBubble(context, s, status)) }.onFailure { Logs.e("Notify", "bubble update failed", it) }
            } else drop(nm, n.tag, n.id)
        }
        if (Build.VERSION.SDK_INT >= 30) keepBubbles(context, nm, states)
    }

    private fun isBubble(n: Notification) = Build.VERSION.SDK_INT >= 29 && n.bubbleMetadata != null

    /** A closed session: its bubble and its alerts go away. They all use the id of the session, with or without a tag. */
    fun closeBubble(context: Context, session: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter { it.id == session.hashCode() }.forEach { drop(nm, it.tag, it.id) }
    }

    /**
     * The user sees the end of the chat [session]: what it sent to the shade is old news. That is its "done" alert and each `mtty-api notify` of its
     * agent. A question (`dialog`) stays: the agent waits for its answer. A bubble stays too, [sync] makes it quiet.
     */
    fun seen(context: Context, session: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter {
            if (it.tag == SCRIPT_TAG) it.notification.extras.getString(EXTRA_SESSION) == session
            else it.id == session.hashCode() && it.notification.channelId == DONE && !isBubble(it.notification)
        }.forEach { nm.cancel(it.tag, it.id) }
    }

    private fun hideBubbles(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter { (it.tag == null || it.tag == BACKGROUND) && isBubble(it.notification) }.forEach { drop(nm, it.tag, it.id) }
    }

    /**
     * The user is back in the app: the alerts are old news. [appOnScreen] takes the bubbles away.
     */
    fun clearAlerts(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.activeNotifications
            .filter { (it.tag == null || it.tag == BACKGROUND) && (it.notification.channelId == ALERTS || it.notification.channelId == DONE) && !isBubble(it.notification) }
            .forEach { nm.cancel(it.tag, it.id) }
    }

    const val ACTION_REPLY = "com.spizganed.mtty.REPLY"
    const val ACTION_ANSWER = "com.spizganed.mtty.ANSWER"
    const val ACTION_DISMISSED = "com.spizganed.mtty.DISMISSED"
    private const val DISMISS_CODE = 30
    const val ACTION_DIALOG = "com.spizganed.mtty.DIALOG"
    /** The reply of the pairing code notification (AdbSetup). */
    const val ACTION_ADB_CODE = "com.spizganed.mtty.ADB_CODE"
    const val EXTRA_DIALOG = "dialog"
    const val EXTRA_PICK = "pick"
    const val KEY_REPLY = "reply"
    const val EXTRA_INDEX = "index"
    const val EXTRA_REQUEST_ID = "request_id"

    /** A broadcast to [NotifyReceiver]. [code] makes each button of a session its own PendingIntent. */
    private fun receiver(context: Context, session: String, action: String, code: Int, extra: Int = 0, mutable: Boolean = false, requestId: String? = null): PendingIntent {
        val intent = Intent(context, NotifyReceiver::class.java).setAction(action).putExtra(EXTRA_SESSION, session).putExtra(EXTRA_INDEX, extra)
        if (requestId != null) intent.putExtra(EXTRA_REQUEST_ID, requestId)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, session.hashCode() * 31 + code, intent, flags)
    }

    /** The most characters of a command in an alert. */
    private const val ALERT_DETAIL = 300

    /** One notification for each session: a new alert replaces the last one. [s]: the session, null when the list does not have it yet. */
    fun alert(context: Context, a: Event.Alert, s: Session?) {
        if (!notifyAllowed(context)) return
        // The chat is the sender, by its title. The agent and the folder are the sub text.
        val prompt = s?.prompt
        val waiting = a.kind == "waiting"
        val status = if (waiting) ChatStatus.NeedsYou else if (a.kind == "failed") ChatStatus.Failed else ChatStatus.Done
        val agent = agentName(s?.window)
        val tool = a.tool ?: prompt?.tool
        val detail = a.detail.ifBlank { prompt?.detail.orEmpty() }
        val options = a.options.ifEmpty { prompt?.options.orEmpty() }
        val requestId = a.id ?: prompt?.id
        val permission = waiting && tool != null && a.title.endsWith("Allow $tool?")
        // A command too long for the shade gets no buttons here: the user must see all of what they allow, in the chat.
        val cut = permission && detail.trim().length > ALERT_DETAIL
        // The same plain words as the card in the chat, then the command itself. A done alert shows the reply: the user reads and answers it from the shade.
        val body = when {
            permission -> askPhrase((a.agent ?: prompt?.agent)?.let { "$it, a subagent of $agent," } ?: agent, tool!!, detail) + detail.trim().let { if (it.isEmpty()) "" else "\n${it.take(ALERT_DETAIL)}" + if (cut) "…\nOpen the chat to see all of it and answer." else "" }
            // A form with more than one question: the shade shows the first, the chat has all of them.
            waiting && !prompt?.form.isNullOrEmpty() -> prompt.form.let { f -> f.first().question + if (f.size > 1) "\n+${f.size - 1} more" else "" }
            waiting -> listOf(a.title, detail).filter { it.isNotBlank() }.joinToString("\n").ifBlank { "Needs your answer" }
            status == ChatStatus.Failed -> a.reply?.let { "Failed\n$it" } ?: "Failed"
            else -> a.reply ?: "Done"
        }
        val b = Notification.Builder(context, if (waiting) ALERTS else DONE)
            .setSmallIcon(R.drawable.ic_notify).setColor(context.getColor(R.color.cat_orange))
            .setContentTitle(chatName(s, a.session))
            .setContentText(body)
            .setSubText(sessionTitle(s?.window, s?.path))
            .setCategory(if (waiting) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS)
            .setContentIntent(open(context, a.session))
            .setAutoCancel(true)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .addExtras(android.os.Bundle().apply { putString(STATE, status.name + if (waiting) requestId.orEmpty() else "") })
        // The first and the last answer of a question (the rest are in the app). A typed reply only where text is an answer: not on an approval.
        if (waiting && !cut) listOf(0, options.lastIndex).filter { it in options.indices && !isTypedOption(options[it]) }.distinct().forEach { i ->
            b.addAction(Notification.Action.Builder(null, askLabel(options[i]).take(24), receiver(context, a.session, ACTION_ANSWER, i + 1, extra = i, requestId = requestId)).build())
        }
        if (!permission) b.addAction(
            Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_notify), "Reply", receiver(context, a.session, ACTION_REPLY, 0, mutable = true))
                .addRemoteInput(android.app.RemoteInput.Builder(KEY_REPLY).setLabel("Reply to $agent").build())
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).build(),
        )
        // A bubble that fails must not lose the alert: the plain notification still goes out.
        if (Build.VERSION.SDK_INT >= 30 && context.getSharedPreferences("mtty", Context.MODE_PRIVATE).getBoolean(BUBBLES, BUBBLES_DEFAULT)) {
            runCatching { bubble(context, b, s, a.session, body, status) }.onFailure { Logs.e("Notify", "bubble failed", it) }
        }
        // The app was in the background: the session floats already as a background bubble. Update that one in place.
        // A second notification (another tag) for the same conversation shows a second bubble.
        dismissed -= a.session
        val nm = context.getSystemService(NotificationManager::class.java)
        val floating = nm.activeNotifications.any { it.tag == BACKGROUND && it.id == a.session.hashCode() }
        post(nm, if (floating) BACKGROUND else null, a.session.hashCode(), b.build())
    }

    /** The alert becomes a conversation with a bubble: a tap opens [BubbleActivity] on the session, over any app. */
    @androidx.annotation.RequiresApi(30)
    private fun bubble(context: Context, b: Notification.Builder, s: Session?, session: String, text: String, status: ChatStatus, expand: Boolean = false, suppress: Boolean = expand) {
        val harness = s?.window
        val path = s?.path
        // Each session is a person of its own, by the title of the chat. The face is the project (its initials
        // and colour, projectBitmap), so two bubbles of one agent differ at a glance.
        // A project with its own icon (Project.icon) shows that. Not loaded yet: it loads now for the next alert, this one keeps the agent face.
        val m = (context.applicationContext as App).mttyd
        val src = projectIconAt(m.projects.value, path)
        val pic = src?.let { m.images[it] } as? Pic.Ready
        if (src != null && pic == null) m.icon(src)
        val face = pic?.let { iconBitmap(it.bitmap.asAndroidBitmap(), 288) } ?: projectBitmap(brandOfHarness(harness ?: ""), path?.let { folderName(it) }, 288)
        val icon = android.graphics.drawable.Icon.createWithAdaptiveBitmap(face)
        val name = chatName(s, session)
        val person = android.app.Person.Builder().setKey(session).setName(name).setIcon(icon).build()
        val shortcut = android.content.pm.ShortcutInfo.Builder(context, session)
            .setShortLabel(name).setLongLived(true)
            .setLocusId(android.content.LocusId(session))
            .setIcon(icon)
            .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(EXTRA_SESSION, session))
            .setPerson(person)
            .build()
        context.getSystemService(android.content.pm.ShortcutManager::class.java).pushDynamicShortcut(shortcut)
        val intent = PendingIntent.getActivity(
            context, session.hashCode(), Intent(context, BubbleActivity::class.java).putExtra(EXTRA_SESSION, session),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // A conversation with one person has no title of its own: the person names it.
        b.setStyle(Notification.MessagingStyle(person).addMessage(text, System.currentTimeMillis(), person))
        b.setLargeIcon(icon).setShortcutId(session).setLocusId(android.content.LocusId(session))
        b.setDeleteIntent(receiver(context, session, ACTION_DISMISSED, DISMISS_CODE))
        // The tallest bubble that fits: the whole screen with the keyboard down. With the keyboard up, Android shrinks it.
        b.setBubbleMetadata(
            Notification.BubbleMetadata.Builder(intent, android.graphics.drawable.Icon.createWithAdaptiveBitmap(statusFace(face, status, open = session == unfolded)))
                .setDesiredHeight(4000).setAutoExpandBubble(expand).setSuppressNotification(suppress).build(),
        )
    }
}
