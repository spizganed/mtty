package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.daemon.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tool calls and approvals in plain words. */
class ToolWordsTest {
    private var n = 0
    private fun tool(name: String, vararg input: Pair<String, String>, result: String? = "ok", error: Boolean = false) = ChatItem.Tool("t${n++}", name, mapOf(*input), result, error)
    private fun bash(command: String, result: String? = "ok") = tool("Bash", "command" to command, result = result)

    private fun words(t: ChatItem.Tool, plain: Boolean = true) = stepHead(t, plain).let { "${it.tag}|${it.subject}|${it.more}" }

    @Test fun mttyToolsSayWhatTheyDo() {
        for (n in listOf("mcp__mtty__notify", "mcp__phone__notify", "mtty_notify", "mtty.notify", "notify")) assertEquals("Notified|Done|", words(tool(n, "title" to "Done")))
        assertEquals("Read|the clipboard|", words(tool("mcp__mtty__clipboard")))
        assertEquals("Copied|abc|", words(tool("mtty_clipboard", "text" to "abc")))
        assertEquals("Read|the battery|", words(tool("mcp__mtty__device", "what" to "battery")))
        assertEquals("Handed over|Say hi|", words(tool("mcp__mtty__delegate", "action" to "start", "agent" to "codex", "prompt" to "Say hi")))
        assertEquals("Waited|d1|", words(tool("mcp__mtty__delegate", "action" to "wait", "id" to "d1")))
        assertTrue(waits(tool("mcp__mtty__delegate", "action" to "wait")))
        assertEquals("Tested|open a|", words(tool("mcp__mtty__app", "steps" to """["open a","tap b"]""")))
        assertEquals("Restarted|web|", words(tool("mcp__mtty__service", "action" to "restart", "id" to "web")))
        assertEquals("Checked|web logs|", words(tool("mcp__mtty__service", "action" to "logs", "id" to "web")))
        assertEquals("Used|claude ai Gmail|open", words(tool("mcp__claude_ai_Gmail__open")))
    }

    @Test fun oneCallSaysWhatItDoes() {
        assertEquals("Reading|Theme.kt|/a", words(tool("Read", "file_path" to "/a/Theme.kt", result = null)))
        assertEquals("Read|Theme.kt|ui/kit", words(tool("Read", "file_path" to "/a/b/ui/kit/Theme.kt")))
        assertEquals("Edited|a.kt, b.kt|", words(tool("Edit", "file_path" to "x/a.kt, y/b.kt")))
        assertEquals("Ran|sh gradlew test|", words(bash("cd app && sh gradlew test")))
        assertEquals("Waited|sleep 30|", words(bash("sleep 30")))
        assertEquals("Searched|foo\\(|kit", words(tool("Grep", "pattern" to "foo\\(", "path" to "/a/kit/")))
        assertEquals("Read|example.com|a", words(tool("WebFetch", "url" to "https://www.example.com/a")))
        assertEquals("Used|claude ai Gmail|send · b", words(tool("mcp__claude_ai_Gmail__send", "a" to "b")))
        assertEquals("Used|some_tool|", words(tool("some_tool")))
        assertEquals("Bash|ls|", words(bash("ls"), plain = false))
        // A script says what it is for, a command stays itself.
        assertEquals("Ran|Count words|", words(tool("Bash", "command" to "python3 - <<E\nprint(1)\nE", "description" to "Count words")))
        assertEquals("Ran|wc a|", words(tool("Bash", "command" to "# count\nwc a", "description" to "Count words")))
    }

    /** A service step says what changed and stays out of a run, so the chat shows it. */
    @Test fun aServiceStepIsARowOfItsOwn() {
        val on = bash("cd /x && mtty-svc start tailscale")
        assertEquals("Turned on|the tunnel|", words(on))
        assertEquals("Stopping|report|", words(bash("mtty-svc stop report", null)))
        assertEquals("Started|postgresql|", words(bash("systemctl enable --now postgresql.service")))
        assertEquals("Failed|restart report|", words(bash("mtty-svc restart report").copy(error = true)))
        assertEquals("Ran", stepHead(bash("mtty-svc status report")).tag)
        assertEquals("Ran", stepHead(bash("rg 'mtty-svc start x' docs")).tag)
        assertEquals(emptyMap<String, List<ChatItem>>(), toolRuns(listOf(on, bash("ls").copy(id = "z")), compact = true))
    }

    private fun facts(t: ChatItem.Tool) = stepNews(t).facts.joinToString(" ") { it.text }
    private fun peek(t: ChatItem.Tool) = stepNews(t).peek.map { "${it.k}${it.t}" }

    @Test fun aClosedStepShowsWhatHelps() {
        val edit = tool("Edit", "file_path" to "/a", "old_string" to "a\n  b\nc", "new_string" to "a\n  B\n  d\nc")
        assertEquals("+2 −1", facts(edit))
        assertEquals(listOf("-b", "+B"), peek(edit))
        assertEquals(listOf("+x", "+  y"), peek(tool("Write", "content" to "x\n\n  y\nz")))
        assertEquals(listOf(" b", " c"), peek(bash("make", "a\nb\n\nc\n")))
        for (empty in listOf(null, "", "(Bash completed with no output)", "Command running in background with ID: x. Output is being written to: /tmp/x.output")) assertEquals(empty, emptyList<String>(), peek(bash("make", empty)))
        assertEquals("4 s", facts(bash("make").copy(ts = 1_000, end = 5_200)))
        assertEquals("", facts(edit.copy(name = "Read", ts = 1_000, end = 5_200)))
    }

    @Test fun aFailedStepShowsWhy() {
        val failed = bash("make", "Exit code 2\nok, 0 failed\nx.kt:3: error: no such name\nstopping").copy(error = true)
        assertEquals("Failed", stepHead(failed).tag)
        assertEquals("exit 2", facts(failed))
        assertEquals(listOf("!x.kt:3: error: no such name"), peek(failed))
        assertEquals(listOf("!String to replace not found."), peek(tool("Edit", "old_string" to "a", "new_string" to "b", result = "<tool_use_error>String to replace not found.\nString: a</tool_use_error>", error = true)))
        assertEquals(listOf("!$STOPPED_RESULT"), peek(bash("make", "an error\n$STOPPED_RESULT").copy(error = true)))
    }

    @Test fun aSearchCountsOnlyWhatItsAnswerSays() {
        fun found(name: String, r: String) = facts(tool(name, "pattern" to "x", result = r))
        assertEquals("7 files", found("Grep", "Found 7 files\na\nb"))
        assertEquals("12 hits", found("Grep", "Found 12 total occurrences across 3 files."))
        assertEquals("2 hits", found("Grep", "a.kt:3:x\na.kt-4-y\nb.kt:9:x"))
        assertEquals("no hits", found("Grep", "No matches found"))
        assertEquals("1 file", found("Glob", "/a/b.kt"))
        for (r in listOf("", "some words", "a.kt:3:x\n…\nb.kt:9:x")) assertEquals(r, "", found("Grep", r))
    }

    @Test fun stepsStandCloseAndTheRestDoesNot() {
        val rows = listOf(ChatItem.User("u", "go"), bash("a").copy(id = "a"), bash("b").copy(id = "b"), ChatItem.Thinking("t", "hm"), bash("c").copy(id = "c"))
        assertEquals(setOf(rows[2].key), closeRows(rows, foldThinking = false))
        assertEquals(rows.drop(2).map { it.key }.toSet(), closeRows(rows, foldThinking = true))
    }

    /** A step that only waits says Waiting, not Running. */
    @Test fun aStepThatOnlyWaits() {
        for (c in listOf(
            "sleep 30", "sleep \$N", "cd /x && sleep 240; tail log", "wait", "wait \$PID; echo done", "tail --pid=12 -f /dev/null", "tail -f --pid 12 log",
            "until curl -s localhost; do sleep 5; done", "until [ -f a ]; do\n  echo .\n  sleep 1\ndone; cat a", "while kill -0 \$PID; do sleep 5; done",
            "timeout 600 tail --pid=12 -f /dev/null", "timeout 60 bash -c 'until nc -z localhost 80; do sleep 1; done'", "mtty-delegate wait abc --timeout 60",
            "python3 -c 'import time; time.sleep(20)'",
        )) assertTrue(c, waits(bash(c)))
        for (c in listOf("ls", "sleep 2; ls", "timeout 60 node a.js", "timeout 2m make test", "npm start & sleep 2; curl localhost", "tail -5 log", "echo wait", "wait-for-it.sh", "mtty-delegate codex 'wait'", "while read l; do echo \$l; done"))
            assertTrue(c, !waits(bash(c)))
        for (n in listOf("Monitor", "TaskOutput", "BashOutput", "wait", "wait_agent", "mcp__phone__delegate_wait", "mcp__browser__browser_wait_for")) assertTrue(n, waits(tool(n)))
        for (n in listOf("Read", "Task", "await_x", "mcp__wait__run", "mcp__phone__delegate_status")) assertTrue(n, !waits(tool(n)))
    }

    private fun run(vararg t: ChatItem.Tool) = runFacts(t.toList(), lines = true).joinToString(" · ") { it.text }

    @Test fun aRunSaysWhatHappened() {
        val read = { f: String -> tool("Read", "file_path" to f) }
        val edit = tool("Edit", "file_path" to "/a/x.kt", "old_string" to "one", "new_string" to "two\nthree")
        val tests = bash("npm test", "Test Files  3 passed (3)\n     Tests  42 passed (42)\nSnapshots  2 passed")
        assertEquals("3 read · x.kt · +2 · −1 · 42 tests passed", run(read("/a"), read("/b"), read("/c"), read("/a"), edit, tests))
        assertEquals("read a, b", run(read("/a"), read("/b")))
        assertEquals("1 failed · read a · 1 command", run(read("/a"), bash("ls"), edit.copy(error = true)))
        assertEquals("ran the tests · 2 searches", run(bash("go test ./... | tail -1", "ok"), tool("Grep"), tool("Glob")))
        assertEquals("5 tests passed", run(bash("cargo test", "test result: ok. 5 passed; 0 failed\ntest result: ok. 0 passed; 0 failed")))
        // The step that runs now is the line over it.
        assertEquals("read a", run(read("/a"), bash("ls", null)))
        assertEquals("Bash ×2, Read", runNames(listOf(bash("a"), bash("b"), tool("Read"))))
        // Steps side by side count once.
        assertEquals("3 steps · 6 s", runTitle(listOf(bash("a").copy(ts = 1_000, end = 5_000), bash("b").copy(ts = 2_000, end = 4_000), bash("c").copy(ts = 9_000, end = 11_000))))
    }

    @Test fun anApprovalNamesTheRisk() {
        assertEquals("Codex wants to delete files", askPhrase("Codex", "Bash", "Clean up\nrm -rf build"))
        assertEquals("Codex wants to delete files and upload your changes", askPhrase("Codex", "Bash", "cd a && rm x; git push origin main"))
        assertEquals("Codex wants to install something", askPhrase("Codex", "Bash", "sudo apt-get -y install jq"))
        assertEquals("Codex wants to run a command", askPhrase("Codex", "Bash", "npm run format"))
        assertEquals("Codex wants to run a command", askPhrase("Codex", "Bash", "ls charm model"))
        assertEquals("Codex wants to change b.txt", askPhrase("Codex", "Edit", "/a/b.txt"))
        assertEquals("Codex wants to change a file", askPhrase("Codex", "Edit", ""))
        assertEquals("Allow once", askLabel("Yes"))
        assertEquals("Always allow Bash(ls)", askLabel("Yes, always allow Bash(ls)"))
    }

    @Test fun aFinishedTurnListsItsFiles() {
        val edit = tool("Edit", "file_path" to "/a/x.kt", "old_string" to "one\ntwo", "new_string" to "one\n2\n3")
        val failed = tool("Edit", "file_path" to "/a/y.kt", "old_string" to "a", "new_string" to "b", error = true)
        val items = listOf(ChatItem.User("u", "go"), edit, failed, ChatItem.Reply("r", "done"))
        assertTrue(turnChanges(items, busy = true).isEmpty())
        val c = turnChanges(items, busy = false).getValue("r").single()
        assertEquals(listOf("x.kt", 2, 1), listOf(c.name, c.added, c.removed))
        assertEquals(setOf("r"), turnChanges(items + ChatItem.User("u2", "more"), busy = true).keys)
    }

    @Test fun aScriptCountsAsAChangeToo() {
        val edit = tool("Edit", "file_path" to "/p/a/x.kt", "old_string" to "one", "new_string" to "two")
        val ignored = tool("Edit", "file_path" to "/p/local/n.md", "old_string" to "a", "new_string" to "b")
        val items = listOf(ChatItem.User("u", "go"), edit, ChatItem.Reply("r1", "first"), ChatItem.User("s", "also this"), ignored, ChatItem.Reply("r2", "done"))
        val compared = mapOf("u" to listOf(TurnFile("a/x.kt", 5, 1, false), TurnFile("b.go", 2, 0, false)))
        // The message that steers has no checkpoint, so it is all one turn.
        val c = turnChanges(items, false, compared, mapOf("u" to "cp1"))
        assertEquals(setOf("r2"), c.keys)
        assertEquals(listOf("a/x.kt" to 5, "b.go" to 2, "/p/local/n.md" to 1), c.getValue("r2").map { it.path to it.added })
        assertEquals("cp1", c.getValue("r2").first().checkpoint)
    }

    @Test fun aCommandShowsTheFilesThatItChanged() {
        val fix = bash("./fix").copy(id = "b1", ts = 1_000, end = 5_000)
        val x = TurnFile("a/x.kt", 5, 1, false)
        val y = TurnFile("y.go", 0, 3, false)
        assertEquals("+5 −4 4 s", stepNews(fix, listOf(x, y)).facts.joinToString(" ") { it.text })
        assertEquals("4 s", facts(fix))
        assertEquals("", stepNews(bash("./fix"), listOf(TurnFile("p.bin", 0, 0, true))).facts.joinToString { it.text })
        // The edit of a file and the command that changed it too are one file, in a run and under the reply.
        val edit = tool("Edit", "file_path" to "/p/a/x.kt", "old_string" to "one", "new_string" to "two")
        fun run(steps: Map<String, List<TurnFile>>, vararg t: ChatItem.Tool) = runFacts(t.toList(), lines = true, steps).joinToString(" · ") { it.text }
        assertEquals("x.kt · +6 · −2 · 1 command", run(mapOf("b1" to listOf(x)), edit, fix))
        assertEquals("2 files · +6 · −5 · 1 command", run(mapOf("b1" to listOf(x, y)), edit, fix))
        assertEquals("y.go · −3 · 1 command", run(mapOf("b1" to listOf(y)), fix))
        val items = listOf(ChatItem.User("u", "go"), edit, fix, ChatItem.Reply("r", "done"))
        val c = turnChanges(items, false, steps = mapOf("b1" to listOf(x, y))).getValue("r")
        assertEquals(listOf(Triple("/p/a/x.kt", 6, 2), Triple("y.go", 0, 3)), c.map { Triple(it.path, it.added, it.removed) })
        assertEquals(listOf("step:b1" to x), c[0].steps)
        // mttyd compared the whole turn: that says it all.
        val whole = listOf(TurnFile("a/x.kt", 4, 0, false), TurnFile("y.go", 0, 3, false))
        assertEquals(listOf(4, 0), turnChanges(items, false, mapOf("u" to whole), mapOf("u" to "cp"), mapOf("b1" to listOf(x, y))).getValue("r").map { it.added })
    }
}
