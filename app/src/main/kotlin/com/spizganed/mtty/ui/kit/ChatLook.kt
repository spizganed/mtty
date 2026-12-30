package com.spizganed.mtty.ui.kit

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** How the chat shows the tool steps of a turn: a run as one card that unfolds, or every step as its own card. */
enum class ToolSteps(val label: String) { Compact("Grouped"), Full("Every step") }

/** The size of the chat text. Compact fits more text on one screen. */
enum class ChatText(val label: String, val scale: Float) { Small("Small", 0.8f), Compact("Compact", 0.87f), Normal("Normal", 1f), Large("Large", 1.15f) }

/** The words of the tool steps: what happened ("Edited 2 files") or the tools ("2 steps · Edit ×2"). */
enum class StepWords(val label: String) { Plain("Plain words"), Tools("Tool names") }

/** A reply of the agent: text on the ground, or in a bubble. */
enum class ReplyStyle(val label: String) { Plain("Plain"), Bubble("Bubble") }

/** How much the app shows. A pick sets the look options of [ChatLook.pickDetail]; each one can still be changed alone. */
enum class DetailLevel(val label: String) { Simple("Simple"), Detailed("Detailed") }

/** The colors of the effort ring: each part its own, all parts in the color of the level, or the accent, brighter with each level. */
enum class EffortColors(val label: String) { Parts("Each part"), Level("By level"), One("One color") }

/** How a pill shows the effort level: a text ("Medium"), a ring with a part for each level, or nothing. */
enum class EffortStyle(val label: String, val key: String) { Tag("Text", "tag"), Ring("Ring", "bars"), Hidden("Off", "hidden") }

/** The pref of Settings, Look: true folds the thinking text of the agent into one row (a tap opens it). Off by default. */
const val COLLAPSE_THINKING = "collapse_thinking"

/** The setting Review Changes: Keep and Undo at each change of a turn. Off by default. */
const val REVIEW_CHANGES = "chat.reviewChanges"

/** The shell of a new terminal. */
const val DEFAULT_SHELL = "fish"

/** How the user wants the chats to look: the part of Settings, Look that only mtty has. The rest is [AppTheme] in the kit. */
object ChatLook {
    val defaultEffort = EffortStyle.Ring
    var chatText by mutableStateOf(ChatText.Compact)
        private set
    var toolSteps by mutableStateOf(ToolSteps.Compact)
        private set
    var effortStyle by mutableStateOf(defaultEffort)
        private set
    var effortColors by mutableStateOf(EffortColors.Parts)
        private set
    var replyStyle by mutableStateOf(ReplyStyle.Plain)
        private set
    var ownBubble by mutableStateOf(true)
        private set
    var stepWords by mutableStateOf(StepWords.Plain)
        private set
    var detail by mutableStateOf(DetailLevel.Simple)
        private set
    /** The list of changed files under a turn. */
    var diffSummary by mutableStateOf(true)
        private set
    private var prefs: SharedPreferences? = null

    fun load(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        // The terminal fonts that 3.10 and older downloaded, and the pick.
        java.io.File(context.filesDir, "fonts").deleteRecursively()
        if (p.contains("term.font")) p.edit().remove("term.font").apply()
        read(p)
        AppTheme.load(context, PREFS)
    }

    private inline fun <reified T : Enum<T>> SharedPreferences.pick(key: String, none: T, name: (T) -> String = { it.name }): T =
        getString(key, null).let { v -> enumValues<T>().firstOrNull { name(it) == v } ?: none }

    private fun read(p: SharedPreferences) {
        chatText = p.pick(CHAT_TEXT, ChatText.Compact)
        toolSteps = p.pick(TOOL_STEPS, ToolSteps.Compact)
        effortStyle = p.pick(EFFORT_STYLE, defaultEffort) { it.key }
        effortColors = p.pick(EFFORT_COLORS, EffortColors.Parts)
        replyStyle = p.pick(REPLY_STYLE, ReplyStyle.Plain)
        ownBubble = p.getBoolean(OWN_BUBBLE, true)
        stepWords = p.pick(STEP_WORDS, StepWords.Plain)
        detail = p.pick(DETAIL, DetailLevel.Simple)
        diffSummary = p.getBoolean(DIFF_SUMMARY, true)
    }

    private fun own(): Map<String, Any> = mapOf(
        DETAIL to detail.name, CHAT_TEXT to chatText.name, REPLY_STYLE to replyStyle.name, OWN_BUBBLE to ownBubble, TOOL_STEPS to toolSteps.name, STEP_WORDS to stepWords.name,
        COLLAPSE_THINKING to (prefs?.getBoolean(COLLAPSE_THINKING, false) ?: false), EFFORT_STYLE to effortStyle.key, EFFORT_COLORS to effortColors.name,
        DIFF_SUMMARY to diffSummary, REVIEW_CHANGES to (prefs?.getBoolean(REVIEW_CHANGES, false) ?: false),
    )

    /** All of Settings, Look by the names of the prefs: the page of mtty Remote has the same. */
    fun look(): Map<String, Any> = AppTheme.look() + own()

    /** Takes over what a PC picked. */
    fun takeLook(o: org.json.JSONObject) { val p = prefs ?: return; p.take(own(), o); read(p); AppTheme.takeLook(o) }

    private fun keep(key: String, value: String) { prefs?.edit()?.putString(key, value)?.apply() }
    fun pickChatText(t: ChatText) { chatText = t; keep(CHAT_TEXT, t.name) }
    fun pickReplyStyle(s: ReplyStyle) { replyStyle = s; keep(REPLY_STYLE, s.name) }
    fun pickOwnBubble(on: Boolean) { ownBubble = on; prefs?.edit()?.putBoolean(OWN_BUBBLE, on)?.apply() }
    fun pickStepWords(w: StepWords) { stepWords = w; keep(STEP_WORDS, w.name) }
    fun pickToolSteps(t: ToolSteps) { toolSteps = t; keep(TOOL_STEPS, t.name) }
    fun pickEffortStyle(e: EffortStyle) { effortStyle = e; keep(EFFORT_STYLE, e.key) }
    fun pickEffortColors(e: EffortColors) { effortColors = e; keep(EFFORT_COLORS, e.name) }
    fun pickDiffSummary(on: Boolean) { diffSummary = on; prefs?.edit()?.putBoolean(DIFF_SUMMARY, on)?.apply() }

    /** Sets the starting values of the level: the tool steps and their words, and the thinking. */
    fun pickDetail(d: DetailLevel) {
        detail = d
        prefs?.edit()?.putString(DETAIL, d.name)?.putBoolean(COLLAPSE_THINKING, d == DetailLevel.Simple)?.apply()
        pickToolSteps(if (d == DetailLevel.Simple) ToolSteps.Compact else ToolSteps.Full)
        pickStepWords(if (d == DetailLevel.Simple) StepWords.Plain else StepWords.Tools)
    }

    const val PREFS = "mtty"
    private const val REPLY_STYLE = "chat.replyStyle"
    private const val OWN_BUBBLE = "chat.ownBubble"
    private const val STEP_WORDS = "chat.stepWords"
    private const val DETAIL = "detail"
    private const val DIFF_SUMMARY = "chat.diffSummary"
    private const val CHAT_TEXT = "chat.text"
    private const val TOOL_STEPS = "chat.toolSteps"
    private const val EFFORT_STYLE = "effort_style"
    private const val EFFORT_COLORS = "effort_colors"
}
