package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.ui.viewer.DiffLine
import com.spizganed.mtty.ui.viewer.DiffText

/*
 * Tool calls and approvals in plain words: what happened, not which tool ran ("Edited", not "MultiEdit"). mttyd gives every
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

private fun filePath(t: ChatItem.Tool) = t.input["file_path"] ?: t.input["notebook_path"]
/** The names of the files of a step. A patch of Codex names more than one, with a comma between them. */
private fun fileNames(t: ChatItem.Tool) = filePath(t).orEmpty().split(", ").map { it.trimEnd('/').substringAfterLast('/') }.filter { it.isNotBlank() }
private fun host(url: String?) = url?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.")?.ifBlank { null }
private val SEARCHES = setOf("Grep", "Glob", "ToolSearch")
private fun isEdit(t: ChatItem.Tool) = t.name in setOf("Edit", "MultiEdit", "NotebookEdit", "Write")

private val SERVICE = Regex("""${START}(?:mtty-svc\s+(start|stop|restart)|systemctl\s+(?:(start|stop|restart)|(enable|disable)\s+--now))\s+([\w@.-]+)""")

/**
 * A tool of the MCP server "mtty" (before: "phone"): Claude Code says mcp__mtty__notify, other agents mtty_notify, mtty.notify
 * or only the name. The old names stay: old chats have them.
 */
private val MTTY_TOOL = Regex("""^(?:mcp__(?:mtty|phone)__|(?:mtty|phone)[_.])?(help|notify|ask_user|clipboard(?:_get|_set)?|device|battery|network|location|open|share|speak|toast|vibrate|delegate(?:_status|_result|_wait)?|app|service)$""")
internal fun mttyTool(name: String) = MTTY_TOOL.find(name)?.groupValues?.get(1)

/** The action of a hand-over: "start", "status", "result" or "wait". Null: not the tool `delegate` or one of its old names. */
internal fun delegateAction(t: ChatItem.Tool): String? {
    val tool = mttyTool(t.name)?.takeIf { it.startsWith("delegate") } ?: return null
    return tool.substringAfter('_', t.input["action"] ?: "start")
}

private fun firstLine(s: String?) = s?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }

/** The first of the lines that `app` runs. An agent sends them as one text or as a list. */
private fun firstStep(steps: String?) = firstLine(
    steps?.takeIf { it.startsWith("[") }?.let { runCatching { org.json.JSONArray(it).optString(0) }.getOrNull() } ?: steps,
)

/** The words of a step of an mtty tool: while it runs, after it, and what it worked on. */
private fun mttyWords(t: ChatItem.Tool, tool: String): Triple<String, String, String> {
    fun arg(k: String) = firstLine(t.input[k])
    fun read(what: String) = Triple("Reading", "Read", what)
    fun share() = Triple("Sharing", "Shared", arg("path")?.trimEnd('/')?.substringAfterLast('/') ?: arg("text") ?: "a text")
    delegateAction(t)?.let { action ->
        return when (action) {
            "status" -> Triple("Checking", "Checked", arg("id") ?: "the subagents")
            "result" -> read(arg("id") ?: "the answer")
            "wait" -> Triple("Waiting", "Waited", arg("id") ?: "a subagent")
            else -> Triple("Handing over", "Handed over", arg("role") ?: arg("prompt") ?: arg("agent") ?: "a task")
        }
    }
    return when (tool) {
        "help" -> read(arg("topic")?.let { "help on $it" } ?: "the help of mtty")
        "notify" -> Triple("Notifying", "Notified", arg("title") ?: arg("text") ?: "you")
        "ask_user" -> Triple("Asking", "Asked", arg("question") ?: "a question")
        "clipboard", "clipboard_get", "clipboard_set" ->
            if (tool != "clipboard_get" && t.input["text"] != null) Triple("Copying", "Copied", arg("text") ?: "to the clipboard") else read("the clipboard")
        "device", "battery", "network", "location" -> read("the " + (if (tool == "device") arg("what") ?: "phone" else tool))
        "open" -> if (arg("url") != null) Triple("Opening", "Opened", host(arg("url")) ?: "a link") else share()
        "share" -> share()
        "speak" -> Triple("Speaking", "Said", arg("text") ?: "a text")
        "toast" -> Triple("Showing", "Showed", arg("text") ?: "a message")
        "vibrate" -> Triple("Vibrating", "Vibrated", "the phone")
        "app" -> Triple("Testing", "Tested", firstStep(t.input["steps"]) ?: "an app")
        // service: a start, stop or restart is a [serviceStep].
        else -> Triple("Checking", "Checked", listOfNotNull(arg("id") ?: "the servers", arg("action")?.takeIf { it == "logs" }).joinToString(" "))
    }
}

/** A step that starts, stops or restarts a service: the action and the service id. The tunnel is the service "tailscale". */
internal fun serviceStep(t: ChatItem.Tool): Pair<String, String>? {
    if (mttyTool(t.name) == "service") {
        val action = t.input["action"]?.takeIf { it == "start" || it == "stop" || it == "restart" } ?: return null
        return t.input["id"]?.let { action to it }
    }
    if (t.name != "Bash") return null
    val g = SERVICE.findAll(t.input["command"].orEmpty()).lastOrNull()?.groupValues ?: return null
    val action = g[1] + g[2] + when (g[3]) { "enable" -> "start"; "disable" -> "stop"; else -> "" }
    return action to g[4].removeSuffix(".service")
}

internal fun isTests(t: ChatItem.Tool) = t.name == "Bash" && TESTS.containsMatchIn(t.input["command"].orEmpty())
internal fun isBuild(t: ChatItem.Tool) = t.name == "Bash" && !isTests(t) && BUILDS.containsMatchIn(t.input["command"].orEmpty())

/** The head of a step: its kind ("Edited"), what it worked on ("Theme.kt"), and [more] about that in quiet ink ("ui/kit"). [code]: [subject] is a command or a pattern. */
internal data class StepHead(val tag: String, val subject: String, val more: String = "", val code: Boolean = false)

/** The head of one tool call, "Reading Theme.kt" while it runs, "Read Theme.kt" after. Not [plain]: the kind is the name of the tool. */
internal fun stepHead(t: ChatItem.Tool, plain: Boolean = true): StepHead {
    val running = toolRunning(t)
    serviceStep(t)?.let { (action, id) ->
        val tunnel = id == "tailscale"
        val name = if (tunnel) "the tunnel" else id
        val (now, done) = when (action) {
            "start" -> if (tunnel) "Turning on" to "Turned on" else "Starting" to "Started"
            "stop" -> if (tunnel) "Turning off" to "Turned off" else "Stopping" to "Stopped"
            else -> "Restarting" to "Restarted"
        }
        return if (running) StepHead(now, name) else if (t.error) StepHead("Failed", "$action $name") else StepHead(done, name)
    }
    fun head(now: String, done: String, subject: String, more: String = "", code: Boolean = false) =
        StepHead(if (!plain) t.name.substringAfterLast("__") else if (running) now else if (t.error) "Failed" else done, subject, more, code)
    // The name first: it stays when the line is too long. Then the last two folders.
    fun file(now: String, done: String): StepHead {
        val names = fileNames(t)
        val folder = if (names.size == 1) filePath(t).orEmpty().trimEnd('/').substringBeforeLast('/', "").split('/').takeLast(2).joinToString("/") else ""
        return head(now, done, names.joinToString().ifEmpty { "a file" }, folder)
    }
    mttyTool(t.name)?.let { val (now, done, subject) = mttyWords(t, it); return head(now, done, subject) }
    val said = summary(t, null)
    return when (t.name) {
        "Read" -> file("Reading", "Read")
        "Edit", "MultiEdit", "NotebookEdit" -> file("Editing", "Edited")
        "Write" -> file("Writing", "Wrote")
        "Grep", "Glob" -> head("Searching", "Searched", said, t.input["path"].orEmpty().trimEnd('/').substringAfterLast('/'), code = true)
        "ToolSearch", "WebSearch" -> head("Searching", "Searched", said)
        "WebFetch" -> head("Reading", "Read", host(t.input["url"]) ?: "a web page", t.input["url"].orEmpty().substringAfter("://").substringAfter('/', ""))
        "Skill" -> head("Using", "Used", said)
        "Monitor" -> head("Watching", "Watched", said)
        "ScheduleWakeup", "CronCreate" -> head("Scheduling", "Scheduled", said)
        "Bash" -> {
            val command = shellParts(t.input["command"].orEmpty()).second
            val lines = command.lineSequence().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }.take(2).toList()
            // The first line of a script says little: its description says what it is for.
            val about = t.input["description"]?.lineSequence()?.first()?.ifBlank { null }?.takeIf { lines.size != 1 }
            val (now, done) = when {
                APP_TEST.containsMatchIn(command) -> "Testing" to "Tested"
                waits(t) -> "Waiting" to "Waited"
                else -> "Running" to "Ran"
            }
            head(now, done, about ?: lines.firstOrNull()?.trim() ?: "a command", code = about == null && lines.isNotEmpty())
        }
        else -> when {
            !plain -> head("", "", said)
            waits(t) -> head("Waiting", "Waited", said)
            // mcp__server__tool: the server is the name the user knows.
            t.name.startsWith("mcp__") -> head(
                "Using", "Used", t.name.removePrefix("mcp__").substringBefore("__").replace('_', ' '),
                listOf(t.name.substringAfterLast("__").replace('_', ' '), said).filter { it.isNotEmpty() }.joinToString(" · "),
            )
            else -> head("Using", "Used", t.name, said)
        }
    }
}

/** One fact at the end of a step or in the line of a run. [kind]: + and - are changed lines, ! is a failure. */
internal data class StepFact(val text: String, val kind: Char = ' ')

/** What a closed step shows besides its head: the [facts] at its end, and at most two lines under it ([DiffLine.k] is ! for an error). Only what the agent sent. */
internal data class StepNews(val facts: List<StepFact>, val peek: List<DiffLine>)

/** Ours: the most characters of one line under a step. */
private const val PEEK_MAX = 300
private const val PEEK_LINES = 2
/** The mark that mttyd puts where it cut a long output. */
private const val CUT = "\n…\n"
private val EXIT = Regex("""^(?:Exit code:?|Process exited with code|Exited \(status) (\d+)""", RegexOption.MULTILINE)
private val ERROR_LINE = Regex("""error|fail|fatal|exception|cannot|can't|not found|denied|no such""", RegexOption.IGNORE_CASE)
private val NO_ERROR = Regex("""\b0 (?:errors?|fail)""", RegexOption.IGNORE_CASE)
private val NO_OUTPUT = Regex("""^\(.*no output.*\)$|^Output is streaming to: .*|^The command did not finish within its timeout.*""", RegexOption.IGNORE_CASE)

/** [files]: what a command changed. */
internal fun stepNews(t: ChatItem.Tool, files: List<TurnFile> = emptyList()): StepNews {
    val change = if (isEdit(t) && !t.error) FileChange("", listOf(t)) else null
    val facts = buildList {
        // Some agents (OpenCode) report no failure, only the code: then it is red, as the check at the end says nothing of it.
        if (t.name == "Bash" || t.error) EXIT.findAll(t.result.orEmpty()).lastOrNull()?.groupValues?.get(1)?.takeIf { it != "0" }?.let { add(StepFact("exit $it", if (t.error) ' ' else '-')) }
        addAll(lineFacts(change?.let { listOf(it) } ?: stepChanges(t.id, files)))
        hits(t)?.let { add(StepFact(it)) }
        // The time of an edit is mostly the wait for an approval.
        if (t.name != "Read" && !isEdit(t) && !toolRunning(t)) workTime(listOf(t))?.let { add(StepFact(it)) }
    }
    val peek = when {
        t.error -> listOfNotNull(errorLine(t)?.let { DiffLine('!', it, 0, 0) })
        change != null -> {
            val lines = change.lines.filter { it.k != ' ' && it.t.isNotBlank() }
            // What went and what came. A change of one kind shows its first two lines.
            val pair = listOfNotNull(lines.firstOrNull { it.k == '-' }, lines.firstOrNull { it.k == '+' })
            val shown = if (pair.size == PEEK_LINES) pair else lines.take(PEEK_LINES)
            val indent = shown.minOfOrNull { l -> l.t.indexOfFirst { !it.isWhitespace() } } ?: 0
            shown.map { it.copy(t = it.t.drop(indent).take(PEEK_MAX)) }
        }
        // The end of an output says how it went. The note of a background command is no output.
        t.name == "Bash" && t.result != null && shellOutputFile(t.result) == null && !t.result.startsWith("Command moved to the background") ->
            t.result.takeLast(PEEK_MAX * 8).lines().filter { it.isNotBlank() && !NO_OUTPUT.matches(it.trim()) && !EXIT.containsMatchIn(it.trim()) }.takeLast(PEEK_LINES).map { DiffLine(' ', it.trimEnd().take(PEEK_MAX), 0, 0) }
        else -> emptyList()
    }
    return StepNews(facts, peek)
}

/** The line of a failed step that says why: of a command the first that names an error, else its last. */
private fun errorLine(t: ChatItem.Tool): String? {
    val lines = t.result.orEmpty().replace("<tool_use_error>", "").replace("</tool_use_error>", "").lines().map { it.trim() }.filter { it.isNotEmpty() && !EXIT.containsMatchIn(it) }
    val line = if (t.name != "Bash") lines.firstOrNull()
    else lines.lastOrNull()?.takeIf { it == STOPPED_RESULT } ?: lines.firstOrNull { ERROR_LINE.containsMatchIn(it) && !NO_ERROR.containsMatchIn(it) } ?: lines.lastOrNull()
    return line?.take(PEEK_MAX)
}

private fun lineFacts(changes: List<FileChange>): List<StepFact> {
    val added = changes.sumOf { it.added }
    val removed = changes.sumOf { it.removed }
    return buildList {
        if (added > 0) add(StepFact("+$added" + if (changes.any { it.cut }) " or more" else "", '+'))
        if (removed > 0) add(StepFact("−$removed", '-'))
    }
}

private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

private val NOT_FOUND = Regex("""^No \w+ found""")
private val FOUND = Regex("""^Found (\d+) ([^\n]*)""")
private val HIT_LINE = Regex("""^(?:[^:\n]+:)?\d+:""")

/** What a search found, when its answer says it. A list with context lines, or a cut one, says no number. */
private fun hits(t: ChatItem.Tool): String? {
    if ((t.name != "Grep" && t.name != "Glob") || t.error) return null
    val text = t.result?.trim().orEmpty()
    if (NOT_FOUND.containsMatchIn(text)) return "no hits"
    FOUND.find(text)?.let { m ->
        val n = m.groupValues[1].toIntOrNull() ?: return null
        return if (m.groupValues[2].startsWith("file")) count(n, "file", "files") else count(n, "hit", "hits")
    }
    if (CUT in text) return null
    val lines = text.lines()
    return if (t.name == "Glob") lines.count { it.isNotBlank() && it.first() !in "([`" }.takeIf { it > 0 }?.let { count(it, "file", "files") }
    else lines.count(HIT_LINE::containsMatchIn).takeIf { it > 0 }?.let { count(it, "hit", "hits") }
}

private val PASSED = Regex("""\b(\d+) (?:tests? )?pass(?:ed|ing)\b""")

/** The number of tests that passed, as the runner says it: its line "Tests", the sum of the parts of Cargo, else its last count. */
private fun passed(t: ChatItem.Tool): Int? {
    val text = t.result?.takeIf { CUT !in it } ?: return null
    val found = text.lines().mapNotNull { l -> PASSED.find(l)?.let { l.trim() to it.groupValues[1].toInt() } }
    val parts = found.filter { it.first.startsWith("test result:") }
    return if (parts.isNotEmpty()) parts.sumOf { it.second } else (found.lastOrNull { it.first.startsWith("Tests") } ?: found.lastOrNull())?.second
}

/** How long [tools] worked, or null under a second and with no times. Steps that ran side by side count once. */
private fun workTime(tools: List<ChatItem.Tool>): String? {
    var at = 0L
    var sum = 0L
    tools.filter { it.ts != null && it.end != null }.sortedBy { it.ts }.forEach { t ->
        sum += (t.end!! - maxOf(t.ts!!, at)).coerceAtLeast(0)
        at = maxOf(at, t.end)
    }
    return if (sum >= 1000) taskElapsed(sum) else null
}

private val BROKEN_SHELL = Regex("""Unable to execute|\bENOENT\b""")

/** The last two commands of the chat did not start at all: the agent needs a restart. */
internal fun shellBroken(items: List<ChatItem>): Boolean {
    val last = items.asReversed().asSequence().filterIsInstance<ChatItem.Tool>().filter { it.name == "Bash" && it.result != null }.take(2).toList()
    return last.size == 2 && last.all { it.error && BROKEN_SHELL.containsMatchIn(it.result.orEmpty()) }
}

/** The first line of a folded run: "8 steps · 6 s". */
internal fun runTitle(tools: List<ChatItem.Tool>) = listOfNotNull(count(tools.size, "step", "steps"), workTime(tools)).joinToString(" · ")

/** What the finished steps of a run did: "3 read · Timer.kt +12 −3 · 42 tests passed". [lines]: with the changed lines, which takes a diff of each edit. [steps]: what the commands changed. */
internal fun runFacts(tools: List<ChatItem.Tool>, lines: Boolean, steps: Map<String, List<TurnFile>> = emptyMap()): List<StepFact> = buildList {
    // A failed step did not do its work: the counts leave it out.
    val (bad, good) = tools.filterNot(::toolRunning).partition { it.error }
    val (shell, rest) = good.partition { it.name == "Bash" }
    fun say(n: Int, one: String, many: String) { if (n > 0) add(StepFact(count(n, one, many))) }
    if (bad.isNotEmpty()) add(StepFact("${bad.size} failed", '!'))
    val reads = rest.filter { it.name == "Read" }
    val read = reads.flatMap(::fileNames).distinct()
    if (read.size == 1 || (read.isNotEmpty() && reads.size == good.size)) add(StepFact("read ${read.joinToString()}")) else say(read.size, "read", "read")
    val edits = rest.filter(::isEdit)
    // A failed command can have changed files before it failed.
    val files = fileChanges(edits.groupBy { filePath(it) ?: it.id }, tools.filterNot(::toolRunning).flatMap { t -> stepChanges(t.id, steps[t.id].orEmpty()) })
    if (files.isNotEmpty()) {
        add(StepFact(files.singleOrNull()?.let { f -> f.calls.firstOrNull()?.let { fileNames(it).joinToString() } ?: f.name }?.ifEmpty { null } ?: count(files.size, "file", "files")))
        if (lines) addAll(lineFacts(files))
    }
    val tests = shell.filter(::isTests)
    val builds = shell.count(::isBuild)
    if (tests.isNotEmpty()) add(StepFact(passed(tests.last())?.let { count(it, "test passed", "tests passed") } ?: "ran the tests"))
    if (builds > 0) add(StepFact("ran the build"))
    say(shell.size - tests.size - builds, "command", "commands")
    val searches = rest.count { it.name in SEARCHES }
    val web = rest.count { it.name == "WebSearch" || it.name == "WebFetch" }
    say(searches, "search", "searches")
    if (web > 0) add(StepFact("looked on the web"))
    say(rest.size - reads.size - edits.size - searches - web, "other step", "other steps")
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

/** What voice mode says of a [prompt]. [ask]: the words for an approval in the language of the voice; null: English, with what the agent wants. */
internal fun spokenPrompt(prompt: Prompt, who: String, ask: String?): String {
    fun choices(names: List<String>) = names.joinToString(", ", " ", ".")
    val tool = prompt.tool.orEmpty()
    return when {
        prompt.kind == "form" -> prompt.form.joinToString(" ") { q -> q.question + choices(q.options.map { it.label }) }
        prompt.kind != "permission" -> prompt.question + choices(prompt.options)
        ask != null -> ask
        tool.isNotEmpty() && prompt.question.endsWith("Allow $tool?") -> askPhrase(prompt.agent ?: who, tool, prompt.detail) + "."
        else -> prompt.question
    }
}

/** The button words of an approval: mttyd says "Yes" and "No", and "Yes, always allow ..." for a rule. */
internal fun askLabel(option: String) = when {
    option == "Yes" -> "Allow once"
    option.startsWith("Yes, ") -> option.removePrefix("Yes, ").replaceFirstChar(Char::uppercase)
    else -> option
}

/**
 * One file that a turn changed. With [turn], mttyd compared the files before and after it: [turn] has the counts, [checkpoint] names it,
 * and the text comes when a row asks. Else it is from the edit [calls] of the agent, and from the commands that changed it: [steps] has
 * what each did, by "step:" and its id.
 */
internal data class FileChange(
    val path: String, val calls: List<ChatItem.Tool>, val turn: TurnFile? = null, val checkpoint: String? = null, val steps: List<Pair<String, TurnFile>> = emptyList(),
) {
    val name get() = path.trimEnd('/').substringAfterLast('/')
    val edits by lazy { calls.mapNotNull(::editTexts) }
    val lines by lazy { edits.flatMap { (a, b) -> DiffText.lineDiff(if (a.isEmpty()) emptyList() else DiffText.lines(a), DiffText.lines(b)) } }
    /** mttyd cut a long text (its last line is "…"): the counts are a lower limit. */
    val cut by lazy { edits.any { (a, b) -> a.endsWith("\n…") || b.endsWith("\n…") } }
    val added by lazy { turn?.added ?: (lines.count { it.k == '+' } + steps.sumOf { it.second.added }) }
    val removed by lazy { turn?.removed ?: (lines.count { it.k == '-' } + steps.sumOf { it.second.removed }) }
}

/** What the command of the step [id] changed. */
internal fun stepChanges(id: String, files: List<TurnFile>) = files.map { FileChange(it.path, emptyList(), steps = listOf("step:$id" to it)) }

/** One [FileChange] for each file of [edits] (by path) and [made] by commands. The path of an edit is a whole one, the one of a command is in the project. */
private fun fileChanges(edits: Map<String, List<ChatItem.Tool>>, made: List<FileChange>): List<FileChange> {
    val byFile = made.groupBy { m -> edits.keys.firstOrNull { inProject(it, m.path) } ?: m.path }
    return (edits.keys + byFile.keys).map { path -> FileChange(path, edits[path].orEmpty(), steps = byFile[path].orEmpty().flatMap { it.steps }) }
}

private fun inProject(whole: String, path: String) = whole == path || whole.endsWith("/$path")

/**
 * The files each finished turn changed, under the last reply of the turn (its key). A turn that still runs ([busy]) has none yet.
 * [compared]: what mttyd found by the files themselves, for the message that started the turn; [marks]: its checkpoint.
 * [steps]: what each command changed. A failed edit changed nothing.
 */
internal fun turnChanges(
    items: List<ChatItem>, busy: Boolean, compared: Map<String, List<TurnFile>> = emptyMap(), marks: Map<String, String> = emptyMap(), steps: Map<String, List<TurnFile>> = emptyMap(),
): Map<String, List<FileChange>> {
    val out = mutableMapOf<String, List<FileChange>>()
    // The message that started the turn. One that steers it has no checkpoint: the turn goes on.
    var asked: String? = null
    var reply: String? = null
    var edits = mutableListOf<ChatItem.Tool>()
    var made = mutableListOf<FileChange>()
    fun close() {
        val at = reply
        val files = compared[asked].orEmpty().map { FileChange(it.path, emptyList(), it, marks[asked]) }
        // An edit outside of the project, or of a file that git ignores, is only in the calls.
        val others = fileChanges(edits.groupBy { it.input["file_path"].orEmpty() }, made).filter { o -> files.none { inProject(o.path, it.path) } }
        if (at != null && (files.isNotEmpty() || others.isNotEmpty())) out[at] = files + others
        reply = null
        edits = mutableListOf()
        made = mutableListOf()
    }
    for (item in items) when (item) {
        is ChatItem.User -> if (!item.id.startsWith(PENDING) && (asked !in compared || item.id in marks)) { close(); asked = item.id }
        is ChatItem.Reply -> if (item.text.isNotBlank()) reply = item.key
        is ChatItem.Tool -> if (isEdit(item) && item.result != null && !item.error && item.input["file_path"] != null) edits += item else made += stepChanges(item.id, steps[item.id].orEmpty())
        else -> {}
    }
    if (!busy) close()
    return out
}
