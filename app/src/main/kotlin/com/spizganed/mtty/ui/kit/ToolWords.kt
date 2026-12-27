package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.ui.viewer.DiffText

/*
 * Tool calls and approvals in plain words: what happened, not which tool ran ("Edited 2 files", not "Edit, Bash"). mttyd gives every
 * agent the tool names of Claude Code, so this works for all of them. Pure text: ToolWordsTest.
 */

private const val START = """(?:^|[\n;&|(]\s*|\bsudo\s+|\bxargs\s+)"""
/** A step of agentADB (`pp`). */
private val APP_TEST = Regex("""${START}(?:PP_\w+=\S+\s+)*pp\s+(?:run|open|launch|tap|hold|type|key|texts|ui|shot|find|wait|scroll|fling|swipe|display|audit)\b""")
private val TESTS = Regex("""\b(?:(?:npm|pnpm|yarn|bun|deno)\s+(?:run\s+)?test|pytest|(?:cargo|go|mvn|flutter|dotnet|swift)\s+test|jest|vitest|rspec|phpunit|node\s+--test|gradlew?\b[^\n;&|]*test)""", RegexOption.IGNORE_CASE)
private val BUILDS = Regex("""\b(?:(?:npm|pnpm|yarn|bun)\s+(?:run\s+)?build|cargo\s+build|go\s+build|gradlew?\b[^\n;&|]*(?:assemble|build)|tsc)\b|${START}make\b""")

/** What a command does that the user should know before it runs, the worst first. */
private val RISKS = listOf(
    Regex("""$START(?:/bin/)?(?:rm|rmdir|shred|unlink)\s|\bfind\b[^\n;|]*\s-delete\b""") to "delete files",
    Regex("""\bgit\s+(?:reset\s+--hard|clean\b|checkout\s+--|restore\b|branch\s+-D)""") to "throw away changes",
    Regex("""\bgit\s+push\b""") to "upload your changes",
    Regex("""\b(?:vercel|netlify|wrangler|firebase)\b[^\n;&|]*(?:deploy|publish|--prod)|\b(?:npm|cargo)\s+publish\b""") to "put something online",
    Regex("""\b(?:apt|apt-get|npm|pnpm|yarn|bun|pip3?|pipx|uv|cargo|gem|brew)\s+(?:-\S+\s+)*(?:install|add|i)\b""") to "install something",
    Regex("""$START(?:kill|pkill|killall)\s""") to "stop a program",
    Regex("""$START(?:curl|wget)\s""") to "use the internet",
)

private fun fileName(t: ChatItem.Tool) = (t.input["file_path"] ?: t.input["notebook_path"])?.trimEnd('/')?.substringAfterLast('/')?.ifBlank { null }
private fun host(url: String?) = url?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.")?.ifBlank { null }
private val SEARCHES = setOf("Grep", "Glob", "ToolSearch")
private fun isEdit(t: ChatItem.Tool) = t.name in setOf("Edit", "MultiEdit", "NotebookEdit", "Write")

private val SERVICE = Regex("""${START}(?:mtty-svc\s+(start|stop|restart)|systemctl\s+(?:(start|stop|restart)|(enable|disable)\s+--now))\s+([\w@.-]+)""")

/** A step that starts, stops or restarts a service: the action and the service id. The tunnel is the service "tailscale". */
internal fun serviceStep(t: ChatItem.Tool): Pair<String, String>? {
    if (t.name != "Bash") return null
    val g = SERVICE.findAll(t.input["command"].orEmpty()).lastOrNull()?.groupValues ?: return null
    val action = g[1] + g[2] + when (g[3]) { "enable" -> "start"; "disable" -> "stop"; else -> "" }
    return action to g[4].removeSuffix(".service")
}

private fun servicePhrase(action: String, id: String, running: Boolean, failed: Boolean): String {
    val tunnel = id == "tailscale"
    val name = if (tunnel) "the tunnel" else id
    if (failed) return "Could not $action $name"
    return when (action) {
        "start" -> (if (tunnel) (if (running) "Turning on" else "Turned on") else if (running) "Starting" else "Started") + " $name"
        "stop" -> (if (tunnel) (if (running) "Turning off" else "Turned off") else if (running) "Stopping" else "Stopped") + " $name"
        else -> (if (running) "Restarting" else "Restarted") + " $name"
    }
}

internal fun isTests(t: ChatItem.Tool) = t.name == "Bash" && TESTS.containsMatchIn(t.input["command"].orEmpty())
internal fun isBuild(t: ChatItem.Tool) = t.name == "Bash" && !isTests(t) && BUILDS.containsMatchIn(t.input["command"].orEmpty())

/** The step of a run that [runPhrase] names first: the one that runs now, else the most important kind. */
internal fun leadStep(tools: List<ChatItem.Tool>): ChatItem.Tool = tools.lastOrNull(::toolRunning) ?: listOf<(ChatItem.Tool) -> Boolean>(
    ::isEdit, { it.name == "Task" || it.name == "Agent" }, ::isTests, ::isBuild, { it.name == "Bash" }, { it.name == "Read" },
    { it.name in SEARCHES }, { it.name == "WebSearch" || it.name == "WebFetch" },
).firstNotNullOfOrNull(tools::firstOrNull) ?: tools.first()

/** One tool call: "Reading Theme.kt" while it runs, "Read Theme.kt" after. */
internal fun toolPhrase(t: ChatItem.Tool, running: Boolean = toolRunning(t)): String {
    fun say(now: String, done: String, failed: String) = if (running) now else if (t.error) failed else done
    val command = t.input["command"].orEmpty()
    serviceStep(t)?.let { (action, id) -> return servicePhrase(action, id, running, t.error) }
    return when (t.name) {
        "Read" -> say("Reading", "Read", "Could not read") + " " + (fileName(t) ?: "a file")
        "Edit", "MultiEdit", "NotebookEdit" -> say("Editing", "Edited", "Could not edit") + " " + (fileName(t) ?: "a file")
        "Write" -> say("Writing", "Wrote", "Could not write") + " " + (fileName(t) ?: "a file")
        "Grep", "Glob", "ToolSearch" -> say("Searching the files", "Searched the files", "Could not search the files")
        "WebSearch" -> say("Searching the web", "Searched the web", "Could not search the web")
        "WebFetch" -> say("Reading", "Read", "Could not read") + " " + (host(t.input["url"]) ?: "a web page")
        "Task", "Agent" -> say("A helper works", "A helper worked", "A helper failed")
        "Skill" -> say("Using", "Used", "Could not use") + " " + (t.input["skill"] ?: "a skill")
        "Bash" -> when {
            TESTS.containsMatchIn(command) -> say("Running the tests", "Ran the tests", "Tests failed")
            BUILDS.containsMatchIn(command) -> say("Building", "Ran the build", "Build failed")
            APP_TEST.containsMatchIn(command) -> say("Testing an app", "Tested an app", "The app test stopped")
            isMonitorTool(t) -> say("Waiting", "Waited", "Wait failed")
            else -> say("Running a command", "Ran a command", "A command failed")
        }
        // mcp__server__tool: the server is the name the user knows.
        else -> if (t.name.startsWith("mcp__")) say("Using", "Used", "Could not use") + " " + t.name.removePrefix("mcp__").substringBefore("__").replace('_', ' ') else say(t.name, t.name, "${t.name} failed")
    }
}

private val BROKEN_SHELL = Regex("""Unable to execute|\bENOENT\b""")

/** The last two commands of the chat did not start at all: the agent needs a restart. */
internal fun shellBroken(items: List<ChatItem>): Boolean {
    val last = items.asReversed().asSequence().filterIsInstance<ChatItem.Tool>().filter { it.name == "Bash" && it.result != null }.take(2).toList()
    return last.size == 2 && last.all { it.error && BROKEN_SHELL.containsMatchIn(it.result.orEmpty()) }
}

/** A run of tool calls: what it did in one or two parts, the most important first. While a step runs, that step leads. */
internal fun runPhrase(tools: List<ChatItem.Tool>): Pair<String, String> {
    // A failed step did not do its work: the counts leave it out, and the title says that it failed.
    // The step that runs now leads the title, so the counts leave it out too ("Running a command · ran a command").
    val (bad, good) = tools.filterNot(::toolRunning).partition { it.error }
    val (shell, rest) = good.partition { it.name == "Bash" }
    val tests = shell.filter(::isTests)
    val builds = shell.filter(::isBuild)
    val commands = shell.size - tests.size - builds.size
    fun files(list: List<ChatItem.Tool>) = list.map { it.input["file_path"] ?: it.input["notebook_path"] ?: it.id }.distinct().size
    fun count(n: Int, one: String, many: String) = if (n == 1) one else "$n $many"
    val edits = rest.filter(::isEdit)
    val reads = rest.filter { it.name == "Read" }
    val searches = rest.count { it.name in SEARCHES }
    val web = rest.count { it.name == "WebSearch" || it.name == "WebFetch" }
    val helpers = rest.count { it.name == "Task" || it.name == "Agent" }
    val known = shell.size + edits.size + reads.size + searches + web + helpers
    val parts = buildList {
        if (edits.isNotEmpty()) add(if (files(edits) == 1) "edited ${fileName(edits[0]) ?: "a file"}" else "edited ${files(edits)} files")
        if (helpers > 0) add(count(helpers, "asked a helper", "helpers worked"))
        if (tests.isNotEmpty()) add("ran the tests")
        if (builds.isNotEmpty()) add("ran the build")
        if (commands > 0) add("ran ${count(commands, "a command", "commands")}")
        if (reads.isNotEmpty()) add(if (files(reads) == 1) "read ${fileName(reads[0]) ?: "a file"}" else "read ${files(reads)} files")
        if (searches > 0) add("searched the files")
        if (web > 0) add("looked on the web")
        if (good.size > known) add(count(good.size - known, "used a tool", "other steps"))
        if (bad.isNotEmpty()) add(minOf(1, size), if (bad.size == 1) toolPhrase(bad[0], false).replaceFirstChar(Char::lowercase) else "${bad.size} steps failed")
    }
    val now = tools.lastOrNull(::toolRunning)?.let { toolPhrase(it, true) }
    val said = if (now != null) listOf(now) + parts else parts
    return said.first().replaceFirstChar(Char::uppercase) to said.drop(1).take(2).joinToString(" · ")
}

/** The names of the tools of a run with their counts: "Edit ×2, Bash ×3". */
internal fun runNames(tools: List<ChatItem.Tool>) =
    tools.groupingBy { it.name }.eachCount().entries.take(3).joinToString(", ") { (n, c) -> if (c == 1) n else "$n ×$c" }

/** What an approval asks for: "Claude wants to delete files". [who] is the agent, [detail] the command, the file or the address. */
internal fun askPhrase(who: String, tool: String, detail: String): String {
    val file = detail.lineSequence().last().trim().trimEnd('/').substringAfterLast('/').ifBlank { "a file" }
    val what = when (tool) {
        "Bash" -> RISKS.filter { it.first.containsMatchIn(detail) }.map { it.second }.take(2).joinToString(" and ").ifEmpty { "run a command" }
        "Edit", "MultiEdit", "NotebookEdit" -> "change $file"
        "Write" -> "write $file"
        "Read" -> "read $file"
        "WebFetch" -> "open ${host(detail.lineSequence().last()) ?: "a web page"}"
        "WebSearch" -> "search the web"
        else -> "use " + if (tool.startsWith("mcp__")) tool.removePrefix("mcp__").substringBefore("__").replace('_', ' ') else tool
    }
    return "$who wants to $what"
}

/** The button words of an approval: mttyd says "Yes" and "No", and "Yes, always allow ..." for a rule. */
internal fun askLabel(option: String) = when {
    option == "Yes" -> "Allow once"
    option.startsWith("Yes, ") -> option.removePrefix("Yes, ").replaceFirstChar(Char::uppercase)
    else -> option
}

/**
 * One file that a turn changed. With [turn], mttyd compared the files before and after it: [turn] has the counts, [checkpoint] names it,
 * and the text comes when a row asks. Else it is from the edit [calls] of the agent.
 */
internal data class FileChange(val path: String, val calls: List<ChatItem.Tool>, val turn: TurnFile? = null, val checkpoint: String? = null) {
    val name get() = path.trimEnd('/').substringAfterLast('/')
    val edits by lazy { calls.mapNotNull(::editTexts) }
    private val lines by lazy { edits.flatMap { (a, b) -> DiffText.lineDiff(if (a.isEmpty()) emptyList() else DiffText.lines(a), DiffText.lines(b)) } }
    /** mttyd cut a long text (its last line is "…"): the counts are a lower limit. */
    val cut by lazy { edits.any { (a, b) -> a.endsWith("\n…") || b.endsWith("\n…") } }
    val added by lazy { turn?.added ?: lines.count { it.k == '+' } }
    val removed by lazy { turn?.removed ?: lines.count { it.k == '-' } }
}

/**
 * The files each finished turn changed, under the last reply of the turn (its key). A turn that still runs ([busy]) has none yet.
 * [compared]: what mttyd found by the files themselves, for the message that started the turn; [marks]: its checkpoint.
 * A failed edit changed nothing.
 */
internal fun turnChanges(items: List<ChatItem>, busy: Boolean, compared: Map<String, List<TurnFile>> = emptyMap(), marks: Map<String, String> = emptyMap()): Map<String, List<FileChange>> {
    val out = mutableMapOf<String, List<FileChange>>()
    // The message that started the turn. One that steers it has no checkpoint: the turn goes on.
    var asked: String? = null
    var reply: String? = null
    var edits = mutableListOf<ChatItem.Tool>()
    fun close() {
        val at = reply
        val files = compared[asked].orEmpty().map { FileChange(it.path, emptyList(), it, marks[asked]) }
        // An edit outside of the project, or of a file that git ignores, is only in the calls.
        val others = edits.groupBy { it.input["file_path"].orEmpty() }.filterKeys { path -> files.none { path == it.path || path.endsWith("/" + it.path) } }
        if (at != null && (files.isNotEmpty() || others.isNotEmpty())) out[at] = files + others.map { (path, calls) -> FileChange(path, calls) }
        reply = null
        edits = mutableListOf()
    }
    for (item in items) when (item) {
        is ChatItem.User -> if (!item.id.startsWith(PENDING) && (asked !in compared || item.id in marks)) { close(); asked = item.id }
        is ChatItem.Reply -> if (item.text.isNotBlank()) reply = item.key
        is ChatItem.Tool -> if (isEdit(item) && item.result != null && !item.error && item.input["file_path"] != null) edits += item
        else -> {}
    }
    if (!busy) close()
    return out
}
