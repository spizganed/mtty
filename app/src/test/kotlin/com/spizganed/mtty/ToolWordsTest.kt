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

    @Test fun oneCallSaysWhatItDoes() {
        assertEquals("Reading Theme.kt", toolPhrase(tool("Read", "file_path" to "/a/Theme.kt", result = null)))
        assertEquals("Read Theme.kt", toolPhrase(tool("Read", "file_path" to "/a/Theme.kt")))
        assertEquals("Ran the tests", toolPhrase(bash("cd app && sh gradlew testDebugUnitTest")))
        assertEquals("Ran the build", toolPhrase(bash("cargo build --release")))
        assertEquals("Ran a command", toolPhrase(bash("ls -la")))
        assertEquals("Waited", toolPhrase(bash("sleep 30")))
        assertEquals("Read example.com", toolPhrase(tool("WebFetch", "url" to "https://www.example.com/a")))
        assertEquals("Used claude ai Gmail", toolPhrase(tool("mcp__claude_ai_Gmail__send", "a" to "b")))
        assertEquals("some_tool", toolPhrase(tool("some_tool")))
    }

    /** A service step says what changed and stays out of a run, so the chat shows it. */
    @Test fun aServiceStepIsARowOfItsOwn() {
        val on = bash("cd /x && mtty-svc start tailscale")
        assertEquals("Turned on the tunnel", toolPhrase(on))
        assertEquals("Stopping report", toolPhrase(bash("mtty-svc stop report", null)))
        assertEquals("Started postgresql", toolPhrase(bash("systemctl enable --now postgresql.service")))
        assertEquals("Could not restart report", toolPhrase(bash("mtty-svc restart report").copy(error = true)))
        assertEquals("Ran a command", toolPhrase(bash("mtty-svc status report")))
        assertEquals("Ran a command", toolPhrase(bash("rg 'mtty-svc start x' docs")))
        assertEquals(emptyMap<String, List<ChatItem>>(), toolRuns(listOf(on, bash("ls").copy(id = "z")), compact = true))
    }

    /** The hourglass is for a step that only waits, the hammer for work. */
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

    @Test fun aRunLeadsWithWhatMatters() {
        val edits = listOf(tool("Read", "file_path" to "/a"), tool("Edit", "file_path" to "/a"), tool("Edit", "file_path" to "/a"), tool("Write", "file_path" to "/b"), bash("npm test"))
        assertEquals("Edited 2 files" to "ran the tests · read a", runPhrase(edits))
        assertEquals("Ran 2 commands" to "", runPhrase(listOf(bash("ls"), bash("pwd"))))
        assertEquals("Running a command" to "read a", runPhrase(listOf(tool("Read", "file_path" to "/a"), bash("ls", null))))
        assertEquals("Bash ×2, Read", runNames(listOf(bash("a"), bash("b"), tool("Read"))))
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

    @Test fun aFailedStepDoesNotReadAsDone() {
        val edit = tool("Edit", "file_path" to "/a/x.kt")
        val failed = tool("Edit", "file_path" to "/a/y.kt", error = true)
        assertEquals("Could not edit y.kt", toolPhrase(failed))
        assertEquals("Edited x.kt" to "could not edit y.kt", runPhrase(listOf(edit, failed)))
        assertEquals("2 steps failed" to "", runPhrase(listOf(failed, failed.copy(id = "z"))))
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
}
