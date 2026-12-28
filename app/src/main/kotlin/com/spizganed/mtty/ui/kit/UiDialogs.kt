package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The agent asks for permission (Apple: an alert gives critical information needed now; at most 3 buttons; the first choice is the
 * prominent one; no "OK"). A form of questions needs the terminal: this card says so.
 */
/** "18:00" today, "Mon 18:00" on another day. [at]: seconds since 1970. */
internal fun limitTime(at: Long): String {
    val ms = at * 1000
    val sameDay = android.text.format.DateUtils.isToday(ms)
    return formatMillis(ms, if (sameDay) "HH:mm" else "EEE HH:mm")
}

/** Short remaining time until [at] (epoch seconds), or null once reached. */
internal fun limitCountdown(at: Long, nowSec: Long): String? {
    val left = at - nowSec
    if (left <= 0L) return null
    val h = left / 3600
    val m = (left % 3600) / 60
    val s = left % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        m > 0 -> "${m}m"
        else -> "${s}s"
    }
}

private val LIMIT_MODES = listOf("auto" to "Auto", "same" to "Same chat", "new" to "New chat")

/**
 * On-demand dialog for an active usage limit (opened from the compact limit pill above the composer).
 * Controls auto-resume, same-chat vs new-chat handoff mode, account switching (Claude Code), and Try Now / Dismiss.
 */
@Composable
internal fun LimitDialog(limit: UsageLimit, session: Session, mttyd: Mttyd, onDismiss: () -> Unit) {
    val p = uiPalette()
    val now by rememberNow(true)
    val warn = p.accent
    val resetText = when {
        limit.resetsAt != null -> {
            val left = limitCountdown(limit.resetsAt, now)
            if (left != null) "Resets at ${limitTime(limit.resetsAt)} (in $left)" else "Resets at ${limitTime(limit.resetsAt)}"
        }
        limit.wait && limit.at != null -> {
            val left = limitCountdown(limit.at, now)
            if (left != null) "No reset time reported · next try at ${limitTime(limit.at)} (in $left)" else "No reset time reported · next try at ${limitTime(limit.at)}"
        }
        else -> "No reset time reported"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = Space.lg).verticalScroll(rememberScrollState())) {
        Text("Usage Limit", style = UiTokens.headline, color = p.label)
        Text(
            resetText,
            Modifier.padding(top = Space.xxs),
            style = UiTokens.footnote.copy(fontFeatureSettings = "tnum"),
            color = p.secondary,
        )
        if (limit.coldTokens != null || limit.resetsAt != null) {
            Spacer(Modifier.height(Space.sm))
            if (limit.coldTokens != null) {
                Row(
                    Modifier.clip(Corners.pill).background(warn.copy(alpha = 0.16f)).padding(horizontal = Space.sm, vertical = Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val cold = if (limit.coldTokens < 1000) "<1k" else "${limit.coldTokens / 1000}k"
                    Text("Cache will be cold · $cold ctx", style = UiTokens.caption1, color = warn, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                UiPill("Cache stays warm", tone = PillTone.Good)
            }
        }
        Spacer(Modifier.height(UiTokens.gap))
        UiGroup {
            row {
                UiToggleRow(
                    title = "Resume automatically",
                    detail = if (limit.willHandOff) "Starts a new chat with a summary." else "Continues in this chat.",
                    checked = limit.wait,
                ) { on ->
                    mttyd.send("limit-wait", "session" to session.name, "on" to on, "resetsAt" to limit.resetsAt)
                }
            }
            if (limit.wait) {
                row {
                    val selectedLabel = LIMIT_MODES.firstOrNull { it.first == limit.mode }?.second ?: "Auto"
                    UiChoiceRow(
                        title = "When it resumes",
                        icon = null,
                        options = LIMIT_MODES.map { it.second },
                        selected = selectedLabel,
                        detail = null,
                    ) { picked ->
                        val wire = LIMIT_MODES.firstOrNull { it.second == picked }?.first ?: "auto"
                        mttyd.send("limit-wait", "session" to session.name, "mode" to wire)
                    }
                }
            }
        }
        if (limit.accounts.isNotEmpty()) {
            UiGroup(
                header = "Switch account",
                footer = "Switching stops running background shells.".takeIf { session.shells > 0 },
            ) {
                limit.accounts.forEach { a ->
                    val resetAt = a.resetsAt
                    val blocked = resetAt != null
                    val detail = when {
                        resetAt != null -> "At limit until ${limitTime(resetAt)}"
                        !a.signedIn -> "Not signed in"
                        a.used != null -> "${a.used}% used"
                        else -> "Usage unknown"
                    }
                    row {
                        UiRow(
                            title = a.name,
                            detail = detail,
                            icon = Icons.Rounded.Person,
                            enabled = !blocked,
                            copy = false,
                            chevron = !blocked,
                            compact = true,
                            onClick = if (blocked) null else {
                                {
                                    mttyd.send("account", "session" to session.name, "to" to a.harness, "retry" to true)
                                    onDismiss()
                                }
                            },
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
            UiButton("Try Now", Modifier.weight(1f), prominent = true) {
                mttyd.send("limit-wait", "session" to session.name, "retryNow" to true)
                onDismiss()
            }
            UiButton("Dismiss", Modifier.weight(1f)) {
                mttyd.send("limit-wait", "session" to session.name, "dismiss" to true)
                onDismiss()
            }
        }
    }
}

@Composable
internal fun PermissionCard(prompt: Prompt, mttyd: Mttyd, agent: String, onTerminal: () -> Unit) {
    val p = uiPalette()
    // A text option ("Type something") opens a field; its text goes in with the answer.
    var typing by remember(prompt) { mutableStateOf<Int?>(null) }
    var text by remember(prompt) { mutableStateOf("") }
    val cardBorder = p.edge
    val insetBg = p.content.copy(alpha = if (p.isDark) 0.45f else 0.7f)
    val chipShape = Corners.pill
    val isPermission = prompt.kind == "permission" || prompt.agent != null || prompt.tool != null || prompt.expiresAt != null
    val simple = AppTheme.detail == DetailLevel.Simple
    // "Claude Code wants to delete files": only for the plain "Allow TOOL?" of mttyd. A plan or a question of the agent keeps its words.
    val asks = prompt.tool?.takeIf { prompt.kind == "permission" && it.isNotBlank() && prompt.question.endsWith("Allow $it?") }
        ?.let { askPhrase(prompt.agent?.let { a -> "$a, a subagent of $agent," } ?: agent, it, prompt.detail) }
    var showDetail by remember(prompt) { mutableStateOf(!simple) }
    // The card can land under a finger that types or scrolls: its buttons wait half a second.
    var armed by remember(prompt) { mutableStateOf(false) }
    LaunchedEffect(prompt) { kotlinx.coroutines.delay(ARM_MS); armed = true }
    // Optional countdown when an auto-deny timeout is armed for a subagent prompt.
    var remainingSec by remember(prompt.id, prompt.expiresAt) { mutableStateOf<Long?>(null) }
    LaunchedEffect(prompt.id, prompt.expiresAt) {
        val exp = prompt.expiresAt ?: run { remainingSec = null; return@LaunchedEffect }
        val expMs = if (exp < 10_000_000_000L) exp * 1000L else exp
        while (true) {
            val left = ((expMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            remainingSec = left
            if (left == 0L) break
            kotlinx.coroutines.delay(1000L)
        }
    }
    Column(Modifier.fillMaxWidth().glass().padding(UiTokens.margin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (isPermission) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.clip(chipShape).background(p.accent.copy(alpha = 0.16f), chipShape).padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(if (prompt.agent != null) UiIcons.Helper else Icons.Rounded.Shield, null, Modifier.size(13.dp), tint = p.accentText)
                    Text(
                        prompt.agent?.let { "$it subagent" } ?: if (prompt.kind == "form") "Question" else "Approval needed",
                        style = UiTokens.caption2.copy(fontWeight = FontWeight.SemiBold), color = p.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!simple) prompt.tool?.takeIf { it.isNotBlank() }?.let { tool ->
                    Text(
                        tool,
                        Modifier.clip(chipShape).background(insetBg, chipShape).border(1.dp, cardBorder, chipShape).padding(horizontal = 8.dp, vertical = 3.dp),
                        style = UiTokens.caption2.copy(fontFamily = FontFamily.Monospace), color = p.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.weight(1f))
                remainingSec?.let { sec ->
                    val clock = if (sec >= 60) "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}" else "${sec}s"
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(UiIcons.Clock, null, Modifier.size(13.dp), tint = p.secondary)
                        Text(clock, style = UiTokens.caption2.copy(fontFamily = FontFamily.Monospace), color = p.secondary)
                    }
                }
            }
        }
        if (prompt.question.isNotBlank()) Text(asks ?: prompt.question, style = UiTokens.headline, color = p.label, maxLines = 3, overflow = TextOverflow.Ellipsis)
        prompt.reason?.takeIf { it.isNotBlank() }?.let { reason ->
            Box(Modifier.fillMaxWidth().clip(Corners.small).background(p.accent.copy(alpha = 0.10f)).padding(horizontal = 10.dp, vertical = 7.dp)) {
                Text(reason, style = UiTokens.footnote, color = p.label)
            }
        }
        if (prompt.detail.isNotBlank()) {
            val detailShape = Corners.small
            // Simple: the last line of the command, cut. The sentence above is a reading of it, so the real text is never out of sight.
            Box(
                Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(detailShape).background(insetBg, detailShape).border(1.dp, cardBorder, detailShape)
                    .animateContentSize(UiMotion.settle())
                    .then(if (showDetail) Modifier.verticalScroll(rememberScrollState()) else Modifier.clickable(role = Role.Button, onClickLabel = "Expand") { showDetail = true })
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    if (showDetail) prompt.detail else prompt.detail.trim().lineSequence().joinToString(" "),
                    style = UiTokens.footnote.copy(fontFamily = FontFamily.Monospace), color = if (showDetail) p.label else p.secondary,
                    maxLines = if (showDetail) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (prompt.kind == "form") { UiForm(prompt, armed, mttyd); return@Column }
        fun sendAnswer(i: Int, extraText: String? = null) {
            val fields = buildList<Pair<String, Any?>> {
                add("index" to i)
                if (extraText != null) add("text" to extraText)
                if (prompt.id != null) add("id" to prompt.id)
            }
            mttyd.send("answer", *fields.toTypedArray())
        }
        fun pick(i: Int, label: String) { if (!armed) return; if (isTypedOption(label)) typing = i else sendAnswer(i) }
        if (prompt.kind == "permission" && prompt.options.size >= 2 && prompt.options.none(::isTypedOption)) {
            // The rules ("Always allow ...") as rows, then No and Allow side by side.
            val last = prompt.options.lastIndex
            if (last > 1) Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                (1 until last).forEach { i -> UiRow(askLabel(prompt.options[i]), copy = false, compact = true) { pick(i, prompt.options[i]) } }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiButton(askLabel(prompt.options[last]), Modifier.weight(1f), copy = false) { pick(last, prompt.options[last]) }
                UiButton(askLabel(prompt.options[0]), Modifier.weight(1f), prominent = true, copy = false) { pick(0, prompt.options[0]) }
            }
        } else {
            val (buttons, rest) = promptLayout(prompt.options)
            buttons.forEach { (i, label) ->
                UiButton(if (isTypedOption(label)) "Type Something" else label, Modifier.fillMaxWidth(), prominent = i == 0, copy = false) { pick(i, label) }
            }
            // The other choices ("always allow" rules, a long list read from the screen) as small rows in a list that scrolls.
            if (rest.isNotEmpty()) Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                rest.forEach { (i, label) ->
                    UiRow(if (isTypedOption(label)) "Type Something" else label, copy = false, compact = true) { pick(i, label) }
                }
            }
        }
        typing?.let { i ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Your answer") }, singleLine = true)
                UiButton("Send", prominent = true, enabled = text.isNotBlank()) { sendAnswer(i, text.trim()) }
            }
        }
        // A choice read from the screen can be a picker the app does not know: the terminal shows it whole.
        if (prompt.kind != "permission") UiButton("Switch to Terminal", Modifier.fillMaxWidth(), onClick = onTerminal)
    }
}

/** How long the buttons of a new approval take no tap. */
private const val ARM_MS = 500L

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

/** What the user picked and typed in a form, by the id of its prompt: it stays when the chat leaves the screen. One form for each chat waits, so few are here. */
private class FormDraft {
    var at by androidx.compose.runtime.mutableIntStateOf(0)
    var picks by mutableStateOf<Map<String, Set<String>>>(emptyMap())
    /** "Something else": the questions that take own words, with the words typed so far. */
    var own by mutableStateOf<Map<String, String>>(emptyMap())
    companion object {
        val kept = object : LinkedHashMap<String, FormDraft>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FormDraft>?) = size > 16
        }
    }
}

/**
 * The questions of a form (Claude Code asks several things at once), one at a time: its pill on top, the question, the options as rows. One pick
 * goes on to the next question by itself; a multi-select one waits for Next. "Send" needs an answer for every question. "Skip" closes the form
 * with no answer.
 */
@Composable
private fun UiForm(prompt: Prompt, armed: Boolean, mttyd: Mttyd) {
    val p = uiPalette()
    val form = prompt.form
    if (form.isEmpty()) return
    val draft = remember(prompt.id) { prompt.id?.let { FormDraft.kept.getOrPut(it, ::FormDraft) } ?: FormDraft() }
    // One answer for each form, with its id: a fast second tap must not close the next question.
    var sent by remember(prompt) { mutableStateOf(false) }
    fun answer(answers: org.json.JSONObject?) {
        if (!armed || sent) return
        sent = true
        prompt.id?.let(FormDraft.kept::remove)
        mttyd.send("answer", *listOfNotNull("index" to -1, prompt.id?.let { "id" to it }, answers?.let { "answers" to it }).toTypedArray())
    }
    fun done(q: FormQuestion) = formAnswers(listOf(q.question), draft.picks, draft.own) != null
    val at = draft.at.coerceIn(form.indices)
    val answers = formAnswers(form.map { it.question }, draft.picks, draft.own)
    if (form.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        form.forEachIndexed { i, q -> UiChip(q.header.ifBlank { "${i + 1}" }, i == at, null, if (done(q)) Icons.Rounded.Check else null) { draft.at = i } }
    }
    val reduced = Motion.reduced()
    androidx.compose.animation.AnimatedContent(at, transitionSpec = { UiMotion.push(targetState > initialState, reduced) }, label = "formQuestion") { shown ->
        val q = form[shown.coerceIn(form.indices)]
        Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Text(q.question, style = UiTokens.headline, color = p.label)
            q.options.forEach { o ->
                val on = o.label in draft.picks[q.question].orEmpty()
                FormOption(o.label, o.description, on, q.multi) {
                    val now = draft.picks[q.question].orEmpty()
                    draft.picks += q.question to if (q.multi) (if (on) now - o.label else now + o.label) else setOf(o.label)
                    if (!q.multi) { draft.own -= q.question; if (shown < form.lastIndex) draft.at = shown + 1 }
                }
            }
            val typing = q.question in draft.own
            FormOption("Something else", "", typing, q.multi) {
                if (typing) draft.own -= q.question
                else {
                    draft.own += q.question to ""
                    if (!q.multi) draft.picks -= q.question
                }
            }
            if (typing) UiField(draft.own[q.question].orEmpty(), { draft.own += q.question to it }, Modifier.fillMaxWidth(), placeholder = { Text("Your answer") })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        UiButton("Skip", Modifier.weight(1f)) { answer(null) }
        // The last answer can come before the others: Send shows as soon as all are there; on the last question with earlier ones open, Next jumps to the first unanswered one.
        val missing = form.indexOfFirst { !done(it) }
        if (answers != null || (at == form.lastIndex && missing == at)) UiButton("Send", Modifier.weight(1f), prominent = true, enabled = answers != null) { answers?.let { answer(org.json.JSONObject(it)) } }
        else if (at == form.lastIndex) UiButton("Next", Modifier.weight(1f), prominent = true) { draft.at = missing }
        else UiButton("Next", Modifier.weight(1f), prominent = true, enabled = done(form[at])) { draft.at = at + 1 }
    }
}

/** One choice of a question: a row with a round mark (one pick) or a square one (many), filled when it is picked. */
@Composable
private fun FormOption(label: String, description: String, on: Boolean, multi: Boolean, onPick: () -> Unit) {
    val p = uiPalette()
    val bg by androidx.compose.animation.animateColorAsState(if (on) p.accent.copy(alpha = UiTokens.TINT) else p.accent.copy(alpha = 0f), UiMotion.fade(), label = "formOption")
    Row(
        Modifier.fillMaxWidth().heightIn(min = UiTokens.rowHeight).glass(Corners.row, tint = bg)
            .toggleable(on, role = if (multi) Role.Checkbox else Role.RadioButton) { onPick() }
            .padding(horizontal = UiTokens.gap, vertical = UiTokens.rowPad),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiTokens.gap),
    ) {
        Icon(
            if (multi) (if (on) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank) else if (on) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
            null, Modifier.size(UiTokens.rowIcon), tint = if (on) p.accentText else p.secondary,
        )
        Column(Modifier.weight(1f)) {
            Text(label, style = UiTokens.body, color = p.label)
            if (description.isNotBlank()) Text(description, style = UiTokens.footnote, color = p.secondary)
        }
    }
}

/** The answers of a form: the picked options of each question, with the own words. Null while a question has no answer. */
internal fun formAnswers(questions: List<String>, picks: Map<String, Set<String>>, own: Map<String, String>): Map<String, String>? =
    questions.associateWith { q ->
        val typed = own[q]?.trim()
        if (typed == "") return null // "Something else" is on with no words yet
        (picks[q].orEmpty() + listOfNotNull(typed)).joinToString(", ").ifEmpty { return null }
    }

/**
 * The dialog of the model pill over the message box: the agent strip, the model list and the effort. Hidden models stay out, a long list gets
 * a search field, effort shows only where the harness has it.
 */
@Composable
internal fun UiModels(
    mttyd: Mttyd, window: String, usage: Usage?, models: Models?, levels: List<String>,
    agents: List<Agent> = emptyList(), onMove: ((String) -> Unit)? = null,
    onDone: () -> Unit,
) {
    val p = uiPalette()
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("mtty", android.content.Context.MODE_PRIVATE) }
    val hidden by remember { HiddenModels(prefs) }.map.collectAsState()
    val launch = remember { LaunchPrefs(prefs) }
    var query by remember { mutableStateOf("") }
    var allModels by remember { mutableStateOf(false) }
    // The list can be older than the chat (see SessionLinkEffects): the open dialog asks for the current one.
    LaunchedEffect(window) { mttyd.send("models", "harness" to window) }
    if (onMove != null) LaunchedEffect(Unit) { mttyd.agentSetup.refreshAgents() }
    val others = agents.filter { it.installed && it.caps?.has("chat") != false && brandOfHarness(it.id) != brandOfHarness(window) }
    Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.margin).padding(bottom = Space.xs).verticalScroll(rememberScrollState())) {
        val choices = models?.list.orEmpty().filter { it.usable && (it.id !in hidden[if (window.startsWith("claude_")) "claude" else window].orEmpty() || selected(it, usage?.modelId)) }
        val shown = choices.filter { query.isBlank() || selected(it, usage?.modelId) || it.name.contains(query, true) || it.id.contains(query, true) }
        val pi = isPiHarness(window)
        val hasEffort = levels.isNotEmpty()
        // No effort set: the agent uses its own default, as the bar says ("default").
        val effort = usage?.effort ?: "default"
        var part by remember { mutableStateOf<String?>(null) }
        fun toggle(k: String) { part = if (part == k) null else k }
        val claude = window == "claude" || window.startsWith("claude_")
        if (onMove != null && others.isNotEmpty()) {
            AgentStrip(
                listOf(AgentChipItem(window, agentLabel(window))) + others.map { AgentChipItem(it.id, it.name) },
                window,
                Modifier.padding(bottom = 6.dp),
            ) { onMove(it) }
            Text("Another agent goes on in a new chat.", Modifier.padding(start = UiTokens.margin, end = UiTokens.margin, bottom = UiTokens.gap), style = UiTokens.caption1, color = p.secondary)
        }
        if (models == null) {
            UiNote("Loading")
        } else if (choices.isNotEmpty()) {
            val currentModel = choices.firstOrNull { selected(it, usage?.modelId) }?.let { modelName(it.name) } ?: usage?.model?.let(::modelName) ?: "Default"
            UiGroup {
                row {
                    UiExpandRow("Model", currentModel, part == "model", { toggle("model") }, Icons.Rounded.AutoAwesome) {
                        if (choices.size > 10) {
                            Box(Modifier.padding(horizontal = UiTokens.margin, vertical = Space.xs)) {
                                UiTheme {
                                    UiField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search models") }, singleLine = true)
                                }
                            }
                        }
                        val short = if (allModels || query.isNotBlank() || shown.size <= MODELS_SHORT + 1) shown else shown.filterIndexed { i, m -> i < MODELS_SHORT || selected(m, usage?.modelId) }
                        if (short.size < shown.size) UiActionRow("Show All ${shown.size} Models", icon = Icons.Rounded.ExpandMore) { allModels = true }
                        short.forEach { m ->
                            val on = selected(m, usage?.modelId)
                            UiRow(modelName(m.name), detail = m.note.ifBlank { null }, copy = false, trailing = { if (on) Icon(Icons.Rounded.Check, "In use", Modifier.size(22.dp), tint = p.accent) }) {
                                if (!on) { launch.usedInChat(window, model = m.id); mttyd.send("model", "model" to m.id); onDone() }
                            }
                        }
                    }
                }
            }
        }
        if (hasEffort) {
            val effortTitle = if (pi) "Thinking" else if (window == "opencode" || window == "codex") "Reasoning" else "Effort"
            // The pick waits for Apply: a change makes the agent read the whole chat again, so no step on the way goes out.
            var pick by remember(effort) { mutableStateOf(effort) }
            val idx = levels.indexOf(pick).let { if (it < 0) 0 else it }
            fun step(delta: Int) {
                val next = (idx + delta).coerceIn(0, levels.lastIndex)
                if (next != idx) pick = levels[next]
            }
            UiGroup(footer = "Next message re-reads the chat (uses more limit).".takeIf { claude && pick != effort }) {
                row {
                    Row(
                        Modifier.fillMaxWidth()
                            .pointerInput(levels, idx) {
                                var dx = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { dx = 0f },
                                    onDragEnd = { if (dx > 36f) step(1) else if (dx < -36f) step(-1) },
                                ) { c, d -> c.consume(); dx += d }
                            }
                            .padding(horizontal = UiTokens.margin, vertical = Space.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(effortTitle, Modifier.weight(1f), style = UiTokens.body, color = p.label)
                        UiIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Lower $effortTitle", { step(-1) }, tint = if (idx > 0) p.label else p.secondary.copy(alpha = 0.35f))
                        effortParts(pick, levels)?.let { (full, parts) -> EffortRing(full, parts, pick) }
                        Text(effortText(pick) ?: pick.replaceFirstChar { it.uppercase() }, style = UiTokens.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1)
                        UiIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Higher $effortTitle", { step(1) }, tint = if (idx < levels.lastIndex) p.label else p.secondary.copy(alpha = 0.35f))
                    }
                }
                if (pick != effort) row { UiActionRow("Apply", icon = Icons.Rounded.Check) { launch.usedInChat(window, effort = pick); mttyd.send("effort", "level" to pick); onDone() } }
            }
        }
    }
}
