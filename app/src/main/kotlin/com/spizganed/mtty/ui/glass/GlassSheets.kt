package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The agent asks for permission (Apple: an alert gives critical information needed now; at most 3 buttons; the first choice is the
 * prominent one; no "OK"). A form of questions needs the terminal: this card says so.
 */
/** "18:00" today, "Mon 18:00" on another day. [at]: seconds since 1970. */
private fun limitTime(at: Long): String {
    val ms = at * 1000
    val sameDay = android.text.format.DateUtils.isToday(ms)
    return formatMillis(ms, if (sameDay) "HH:mm" else "EEE HH:mm")
}

/**
 * An agent hit a usage limit. The card says when the chat continues by itself (every limit waits), with Don't Continue.
 * A Claude Code chat also gets each other account: its last seen use, or its own reset when it is at a limit too.
 */
@Composable
internal fun LimitCard(limit: UsageLimit, session: Session, mttyd: Mttyd, onHide: () -> Unit) {
    val p = glassPaletteOf()
    val claude = session.window.startsWith("claude")
    val here = if (claude) ClaudeAccountNames.byHarness[session.window] ?: if (session.window == "claude") "Main" else session.window.removePrefix("claude_") else agentLabel(session.window)
    val at = limit.at ?: limit.resetsAt
    val shape = RoundedCornerShape(GlassTokens.groupRadius)
    val dark = p.content.red < 0.5f
    val cardBg = if (dark) GlassTokens.sheetSurface else p.group
    val cardBorder = if (dark) GlassTokens.sheetBorder else p.separator
    Column(Modifier.fillMaxWidth().clip(shape).background(cardBg, shape).border(1.dp, cardBorder, shape).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Usage Limit Reached", style = GlassTokens.headline, color = p.label)
        // Every limit waits by itself: the last message goes again a minute after the reset, or every 15 minutes when no reset is known.
        Text(
            when {
                limit.wait && at != null && limit.retry -> "$here named no reset time. Continues automatically: the next try is at ${limitTime(at)}."
                limit.wait && at != null -> "Continues automatically at ${limitTime(at)}, when $here can work again."
                limit.resetsAt != null -> "$here can work again at ${limitTime(limit.resetsAt)}."
                else -> "$here is at its usage limit."
            },
            style = GlassTokens.footnote, color = p.secondary,
        )
        if (claude && limit.accounts.isEmpty()) {
            Text("Add a second account in Settings, Claude Code accounts, to go on with this chat now.", style = GlassTokens.footnote, color = p.secondary)
        }
        // A restart ends the shells and subagents that run in the background.
        if (session.shells > 0 && limit.accounts.isNotEmpty()) Text("A switch stops the shells that run in the background.", style = GlassTokens.footnote, color = p.secondary)
        limit.accounts.forEach { a ->
            val blocked = a.resetsAt != null
            val note = when {
                blocked -> "At its limit until ${limitTime(a.resetsAt!!)}"
                !a.signedIn -> "Not signed in yet"
                a.used == null -> "Usage unknown"
                else -> "${a.used} % used"
            }
            Column(
                Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).glassButtonSurface(RoundedCornerShape(GlassTokens.fieldRadius), accent = true, enabled = !blocked)
                    .then(if (blocked) Modifier else Modifier.clickable(role = Role.Button) { mttyd.send("account", "session" to session.name, "to" to a.harness, "retry" to true) })
                    .padding(horizontal = GlassTokens.margin, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text("Continue on ${a.name}", style = GlassTokens.headline, color = if (blocked) p.secondary else p.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(note, style = GlassTokens.footnote, color = p.secondary, maxLines = 1)
            }
        }
        if (limit.wait) {
            GlassButton("Don't Continue", Modifier.fillMaxWidth(), icon = Icons.Rounded.Close) {
                mttyd.send("limit-wait", "session" to session.name, "on" to false)
            }
            Text("A new message of yours also ends the wait.", style = GlassTokens.footnote, color = p.secondary)
        } else {
            val next = limit.resetsAt ?: (System.currentTimeMillis() / 1000 + 15 * 60)
            GlassButton("Continue at ${limitTime(next)}", Modifier.fillMaxWidth(), icon = Icons.Rounded.Schedule) {
                mttyd.send("limit-wait", "session" to session.name, "resetsAt" to next, "on" to true)
            }
        }
        GlassButton("Hide", Modifier.fillMaxWidth(), onClick = onHide)
    }
}

@Composable
internal fun PermissionCard(prompt: Prompt, mttyd: Mttyd, onTerminal: () -> Unit) {
    val p = glassPalette()
    // A text option ("Type something") opens a field; its text goes in with the answer.
    var typing by remember(prompt) { mutableStateOf<Int?>(null) }
    var text by remember(prompt) { mutableStateOf("") }
    val shape = RoundedCornerShape(GlassTokens.groupRadius)
    val dark = p.content.red < 0.5f
    val cardBg = if (dark) GlassTokens.sheetSurface else p.group
    val cardBorder = if (dark) GlassTokens.sheetBorder else p.separator
    Column(Modifier.fillMaxWidth().clip(shape).background(cardBg, shape).border(1.dp, cardBorder, shape).padding(GlassTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (prompt.question.isNotBlank()) Text(prompt.question, style = GlassTokens.headline, color = p.label, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (prompt.detail.isNotBlank()) Text(prompt.detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (prompt.kind == "form") { GlassForm(prompt, mttyd); return@Column }
        fun pick(i: Int, label: String) { if (isTypedOption(label)) typing = i else mttyd.send("answer", "index" to i) }
        val (buttons, rest) = promptLayout(prompt.options)
        buttons.forEach { (i, label) ->
            GlassButton(if (isTypedOption(label)) "Type Something" else label, Modifier.fillMaxWidth(), prominent = i == 0, copy = false) { pick(i, label) }
        }
        // The other choices ("always allow" rules, a long list read from the screen) as small rows in a list that scrolls.
        if (rest.isNotEmpty()) Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
            rest.forEach { (i, label) ->
                GlassRow(if (isTypedOption(label)) "Type Something" else label, copy = false, compact = true) { pick(i, label) }
            }
        }
        typing?.let { i ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Your answer") }, singleLine = true)
                GlassButton("Send", prominent = true, enabled = text.isNotBlank()) { mttyd.send("answer", "index" to i, "text" to text.trim()) }
            }
        }
        // A choice read from the screen can be a picker the app does not know: the terminal shows it whole.
        if (prompt.kind != "permission") GlassButton("Switch to Terminal", Modifier.fillMaxWidth(), onClick = onTerminal)
    }
}

/** "Type something" (Claude Code): the option takes a text answer. */
internal fun isTypedOption(label: String) = label.startsWith("Type something", ignoreCase = true)

/**
 * The buttons and the small rows of a prompt. At most 3 buttons (Apple: an alert has up to 3): with more choices, the first, the
 * second and the last (the way to say no) are buttons, and the others are rows. Every choice stays in reach.
 */
internal fun promptLayout(options: List<String>): Pair<List<Pair<Int, String>>, List<Pair<Int, String>>> {
    val all = options.mapIndexed { i, l -> i to l }
    if (options.size <= 3) return all to emptyList()
    val buttons = listOf(all[0], all[1], all.last())
    return buttons to all.filter { it !in buttons }
}

/**
 * The questions of a form (Claude Code asks several things at once). Each question has its options as capsules; one pick, or many for a
 * multi-select question. "Send" is prominent and needs an answer for every question. "Skip" closes the form with no answer.
 */
@Composable
private fun GlassForm(prompt: Prompt, mttyd: Mttyd) {
    val p = glassPalette()
    var picks by remember(prompt.question) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    val ready = prompt.form.all { picks[it.question].orEmpty().isNotEmpty() }
    Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GlassTokens.gap)) {
        prompt.form.forEach { q ->
            Text(q.question, style = GlassTokens.headline, color = p.label)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                q.options.forEach { o ->
                    val on = o.label in picks[q.question].orEmpty()
                    val bg by androidx.compose.animation.animateColorAsState(if (on) p.accent.copy(alpha = GlassTokens.FILL) else p.label.copy(alpha = 0.10f), GlassMotion.fade(), label = "formOption")
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = GlassTokens.hit).clip(Corners.medium).background(bg)
                            .clickable(role = Role.Checkbox) {
                                val now = picks[q.question].orEmpty()
                                picks = picks + (q.question to if (q.multi) (if (on) now - o.label else now + o.label) else setOf(o.label))
                            }.padding(horizontal = GlassTokens.margin, vertical = GlassTokens.rowPad),
                    ) {
                        Text(o.label, style = GlassTokens.body, color = if (on) p.accentText else p.label)
                        if (o.description.isNotBlank()) Text(o.description, style = GlassTokens.footnote, color = p.secondary)
                    }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassButton("Skip", Modifier.weight(1f)) { mttyd.send("answer", "index" to -1) }
        GlassButton("Send", Modifier.weight(1f), prominent = true, enabled = ready) {
            mttyd.send("answer", "index" to -1, "answers" to org.json.JSONObject(picks.mapValues { it.value.joinToString(", ") }))
        }
    }
}

/**
 * The head of the chat sheet: the agent mark, the full title and the folder. No usage here: the usage ring in the bar opens
 * the Usage page (the user asked: the tiles only repeated it).
 */
@Composable
private fun ChatSheetHead(s: Session) {
    val p = glassPalette()
    GlassGroup {
        row {
            Row(Modifier.padding(GlassTokens.margin), verticalAlignment = Alignment.CenterVertically) {
                brandOfHarness(s.window)?.takeIf { hasBrandIcon(it) }?.let { BrandIcon(it, p.label, 36.dp); Spacer(Modifier.width(GlassTokens.gap)) }
                Column(Modifier.weight(1f)) {
                    Text(s.title.ifBlank { s.name }, style = GlassTokens.headline, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(agentLabel(s.window), s.path.substringAfterLast('/').ifEmpty { "root" }, if (s.headless) "Chat only" else null).joinToString(" · "),
                        style = GlassTokens.footnote, color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Two sheets of the chat. [focus] "model" (the model pill over the message box): the unified agent strip, model list,
 * effort and permission mode. Hidden models stay out, a long list gets a search field, effort shows only where the harness
 * has it. Else the chat options (the title in the bar): the head, the account and the chat actions.
 */
@Composable
internal fun GlassModels(
    mttyd: Mttyd, window: String, usage: Usage?, models: Models?, levels: List<String>, mode: String?,
    onClose: () -> Unit, onAccounts: (() -> Unit)? = null,
    session: Session? = null,
    agents: List<Agent> = emptyList(), onMove: ((String) -> Unit)? = null, focus: String? = null, onDone: () -> Unit,
) {
    val p = glassPalette()
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val hidden by remember { HiddenModels(prefs) }.map.collectAsState()
    val bypassAllowed by remember { LaunchPrefs(prefs) }.bypass.collectAsState()
    var query by remember { mutableStateOf("") }
    // The model pill over the message box opens the unified agent, model, effort and permission mode sheet.
    val quick = focus == "model"
    // The list can be older than the chat (see SessionLinkEffects): the open sheet asks for the current one.
    if (quick) LaunchedEffect(window) { mttyd.send("models", "harness" to window) }
    if (onMove != null) LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    val others = agents.filter { it.installed && it.caps?.has("chat") != false && brandOfHarness(it.id) != brandOfHarness(window) }
    Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.margin).padding(bottom = Space.lg).verticalScroll(rememberScrollState())) {
        if (!quick) session?.let { ChatSheetHead(it) }
        val choices = models?.list.orEmpty().filter { it.usable && (it.id !in hidden[window].orEmpty() || selected(it, usage?.modelId)) }
        val shown = choices.filter { query.isBlank() || selected(it, usage?.modelId) || it.name.contains(query, true) || it.id.contains(query, true) }
        val pi = isPiHarness(window)
        val hasEffort = quick && levels.isNotEmpty()
        // No effort set: the agent uses its own default, as the bar says ("default").
        val effort = usage?.effort ?: "default"
        var part by remember(focus) { mutableStateOf<String?>(null) }
        fun toggle(k: String) { part = if (part == k) null else k }
        val accounts by mttyd.accountSetup.claudeAccounts.collectAsState()
        val claude = window == "claude" || window.startsWith("claude_")
        if (claude) LaunchedEffect(Unit) { mttyd.accountSetup.refreshClaude() }
        val showAccount = claude && accounts.size > 1 && !quick
        val showMode = mode != null && quick
        if (quick) {
            if (onMove != null && others.isNotEmpty()) {
                Text(glassTitle("Agent"), Modifier.padding(start = GlassTokens.margin, top = GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary)
                AgentStrip(
                    listOf(AgentChipItem(window, agentLabel(window))) + others.map { AgentChipItem(it.id, it.name) },
                    window,
                    Modifier.padding(bottom = GlassTokens.gap),
                ) { onMove(it) }
            }
            if (models == null) {
                GlassNote("Loading")
            } else if (choices.isNotEmpty()) {
                val claudeFooter = "Claude Code also saves the model as the default for new chats.".takeIf { claude }
                if (choices.size > 10) {
                    Text(glassTitle("Model"), Modifier.padding(start = GlassTokens.margin, top = GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary)
                    GlassTheme {
                        GlassField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search models") }, singleLine = true)
                    }
                    Spacer(Modifier.height(GlassTokens.gap))
                }
                GlassGroup(header = if (choices.size > 10) null else "Model", footer = claudeFooter) {
                    shown.forEach { m ->
                        val on = selected(m, usage?.modelId)
                        row {
                            GlassRow(modelName(m.name), detail = m.note.ifBlank { null }, copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                                if (!on) { mttyd.send("model", "model" to m.id); onDone() }
                            }
                        }
                    }
                }
            }
            if (hasEffort) {
                Text(
                    glassTitle(if (pi) "Thinking" else if (window == "opencode" || window == "codex") "Reasoning" else "Effort"),
                    Modifier.padding(start = GlassTokens.margin, top = GlassTokens.gap, bottom = 8.dp), style = GlassTokens.footnote, color = p.secondary,
                )
                GlassSegmented(levels, effort, copy = false) { mttyd.send("effort", "level" to it) }
                Spacer(Modifier.height(GlassTokens.margin))
            }
            if (showMode) {
                GlassGroup(footer = "Bypass is off for this chat. Pick Bypass in New chat to use it in the next one.".takeIf { part == "mode" && !bypassAllowed }) {
                    row {
                        GlassExpandRow("Permission mode", PERMISSION_MODES.firstOrNull { it.first == mode }?.second ?: mode, part == "mode", { toggle("mode") }, Icons.Rounded.Shield) {
                            PERMISSION_MODES.filter { (it.first != "bypassPermissions" || bypassAllowed || mode == it.first) && (window != "antigravity" || it.first != "auto") }.forEach { (id, name) ->
                                GlassRow(name, detail = PERMISSION_HELP[id], trailing = { if (id == mode) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                                    if (id != mode) { mttyd.send("mode", "mode" to id); onDone() }
                                }
                            }
                        }
                    }
                }
            }
            return@Column
        }
        if (showAccount) GlassGroup(
            header = "This chat",
            footer = "The chat goes on with its history under the other account. It waits until the answer ends.".takeIf { part == "account" },
        ) {
            // Claude Code with more than one account: the same chat goes on under another account (mttyd switchAccount).
            row {
                GlassExpandRow("Account", accounts.firstOrNull { it.harness == window }?.name, part == "account", { toggle("account") }, Icons.Rounded.Person) {
                    accounts.forEach { a ->
                        val on = a.harness == window
                        GlassRow(a.name, detail = if (a.signedIn) null else "Not signed in yet", copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                            if (!on) { mttyd.send("account", "to" to a.harness); onDone() }
                        }
                    }
                }
            }
        }
        // Go on with another installed agent: the new chat gets this chat as its first message (Handoff.kt).
        if (onMove != null && others.isNotEmpty()) {
            GlassGroup(footer = "A new chat starts in this folder with the messages of this one. This chat stays open.".takeIf { part == "move" }) {
                row {
                    GlassExpandRow("Continue With Another Agent", null, part == "move", { toggle("move") }, Icons.Rounded.SwapHoriz) {
                        others.forEach { a ->
                            GlassRow(a.name, copy = false, leading = brandOfHarness(a.id)?.takeIf { hasBrandIcon(it) }?.let { b -> { BrandIcon(b, p.label, 22.dp) } }) { onMove(a.id) }
                        }
                    }
                }
            }
        }
        // OpenCode lists the models of the accounts that are connected: its chats get a way to the accounts page.
        if (window == "opencode" && onAccounts != null) GlassGroup(footer = "OpenCode lists the models of the connected accounts.") {
            row { GlassRow("OpenCode Accounts", icon = Icons.Rounded.Key, chevron = true, onClick = onAccounts) }
        }
        // The same action as the long press in Chats (Apple: a context menu item also exists in the main interface).
        GlassGroup(footer = "Ends the agent. The chat stays in History.") { row { GlassActionRow("Close Chat", icon = Icons.Rounded.Close, destructive = true, onClick = onClose) } }
    }
}
