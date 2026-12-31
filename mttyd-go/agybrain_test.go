package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func agyKinds(items []Msg) string {
	var out []string
	for _, it := range items {
		out = append(out, jstr(it["kind"]))
	}
	return strings.Join(out, " ")
}

func TestAgyTranscriptFixture(t *testing.T) {
	b, err := os.ReadFile("../mttyd/fixtures/agy/plan-transcript.jsonl")
	if err != nil {
		t.Fatal(err)
	}
	var r agyReader
	var items []Msg
	for _, l := range bytes.Split(b, []byte("\n")) {
		items = append(items, r.feed(l)...)
	}
	same(t, "kinds", agyKinds(items), "user tool result text user tool tool tool result result result text")
	same(t, "model", r.model, "gemini-3.8-flash-low")
	same(t, "words", items[0]["text"], "/plan Create a file hello.txt in this folder that says hi. Make a short plan first.")
	bash := items[6]
	same(t, "a command", []any{bash["name"], mapOf(bash["input"])["description"]}, []any{"Bash", "Verify hello.txt content"})
	same(t, "its result", []any{items[9]["tool"], items[9]["text"], items[9]["error"]}, []any{bash["id"], "hi", false})
	same(t, "a file", mapOf(items[5]["input"])["content"], "hi\n")
}

func TestAgyReaderSubagentsAndErrors(t *testing.T) {
	var r agyReader
	var items []Msg
	for _, l := range []Msg{
		{"step_index": 0, "type": "SYSTEM_MESSAGE", "content": "<SYSTEM_MESSAGE>\n[Message] sender=p content=Count.\n</SYSTEM_MESSAGE>"},
		{"step_index": 1, "type": "PLANNER_RESPONSE", "tool_calls": []any{Msg{"name": "invoke_subagent", "args": Msg{"Role": `"Counter"`, "Prompt": `"Go"`}}, Msg{"name": "manage_task", "args": Msg{"Action": `"kill"`, "TaskId": `"t"`}}}},
		{"step_index": 2, "type": "GENERIC", "content": "Created the following subagent:\n{ \"conversationId\":  \"a\" }"},
		{"step_index": 3, "type": "GENERIC", "content": "Command exited with code 2.\n\nCommand output:\nbad", "media": []any{Msg{"uri": "file:///a%20b.png"}, Msg{"uri": "http://x/y.png"}}},
		{"step_index": 4, "type": "GENERIC", "content": "a result with no call"},
		{"step_index": 5, "type": "SYSTEM_MESSAGE", "content": "[Message] sender=a content=done"},
		{"step_index": 6, "type": "ERROR_MESSAGE", "error": Msg{"message": "429"}},
		{"type": "USER_INPUT", "content": "no step"},
	} {
		b, _ := encodeJSON(l)
		items = append(items, r.feed(b)...)
	}
	same(t, "kinds", agyKinds(items), "user tool tool result result notice error")
	same(t, "the card", []any{items[1]["name"], items[1]["subagent"], items[2]["name"]}, []any{"Task", true, "KillShell"})
	same(t, "it works on", []any{items[3]["running"], items[3]["tool"]}, []any{true, "agy1.0"})
	same(t, "failed", []any{items[4]["error"], items[4]["text"], items[4]["images"]}, []any{true, "bad", []string{"/a b.png"}})
	same(t, "its end", []any{items[5]["tool"], items[5]["text"]}, []any{"agy1.0", "Counter reported back"})
	same(t, "no JSON", len(r.feed([]byte("{no"))), 0)
}

func TestAgyReaderBackgroundCommand(t *testing.T) {
	var r agyReader
	var items []Msg
	system := func(step int, from, text string) Msg {
		return Msg{"step_index": step, "type": "SYSTEM_MESSAGE", "content": "<SYSTEM_MESSAGE>\n[Message] timestamp=x sender=" + from + " priority=HIGH content=" + text + "\n</SYSTEM_MESSAGE>"}
	}
	for _, l := range []Msg{
		{"step_index": 1, "type": "PLANNER_RESPONSE", "tool_calls": []any{Msg{"name": "run_command", "args": Msg{"CommandLine": `"make"`}}}},
		{"step_index": 2, "type": "GENERIC", "content": "Created At: x\nTool is running as a background task with task id: c/task-1\nTask logs are available at: file:///x"},
		system(3, "c/task-1", "Background command is still running after 60s: make"),
		system(4, "c/task-1", "Task id \"c/task-1\" finished with result:\nDuration: 12s\nCommand exited with code 2.\n\nCommand output:\nboom\nbang"),
		system(5, "c/task-9", "Task id \"c/task-9\" finished with result:\nout"),
		system(6, "c/task-2", "Check the log."),
		system(7, "system", "[Notice] All your subagents and background tasks have been stopped due to user force cancellation."),
		system(8, "p", "One more thing."),
	} {
		b, _ := encodeJSON(l)
		items = append(items, r.feed(b)...)
	}
	same(t, "kinds", agyKinds(items), "tool result result user")
	same(t, "its output", []any{items[2]["tool"], items[2]["text"], items[2]["error"]}, []any{items[0]["id"], "boom\nbang", true})
	same(t, "the parent", items[3]["text"], "One more thing.")
}

func TestAgySubagentStepsAndPeek(t *testing.T) {
	h := chatHub(t)
	brain := filepath.Join(h.home, ".gemini/antigravity-cli/brain")
	put := func(id, name string, lines ...any) {
		chatWrite(t, filepath.Join(brain, id, ".system_generated", name), lines...)
	}
	put("p", "subagents/a.json", Msg{"conversationId": "a", "subagentDescriptor": Msg{"role": "File Counter"}})
	put("p", "subagents/x.json", Msg{"conversationId": "../../x"})
	put("a", "messages/m1.json", Msg{"sender": "p", "sourceMetadata": Msg{"tool": Msg{"toolCall": Msg{"id": "call_1"}}}})
	put("a", "logs/transcript.jsonl",
		Msg{"step_index": 0, "type": "SYSTEM_MESSAGE", "content": "<SYSTEM_MESSAGE>\n[Message] sender=p content=Count the files.\n</SYSTEM_MESSAGE>"},
		Msg{"step_index": 1, "type": "PLANNER_RESPONSE", "model": "neon", "thinking": "Plan.", "tool_calls": []any{Msg{"name": "run_command", "args": Msg{"CommandLine": `"ls | wc -l"`}}}})
	chatSession(t, h, "s", "antigravity", filepath.Join(h.home, "p.jsonl"))
	l := chatDial(t, h)
	ask := func(tool string) (Msg, string) {
		m := l.ask(Msg{"t": "subagent", "session": "s", "tool": tool}, "subagent")
		var items []Msg
		for _, x := range listOf(m["items"]) {
			items = append(items, Msg(mapOf(x)))
		}
		return m, agyKinds(items)
	}
	m, kinds := ask("call_1")
	same(t, "it works", []any{m["found"], m["title"], m["model"], m["done"], kinds}, []any{true, "File Counter", "neon", false, "user thinking tool"})
	// The file grows: the result finds the call of the read before.
	put("a", "logs/transcript.jsonl", Msg{"step_index": 2, "type": "GENERIC", "content": "Command exited with code 0.\n\nCommand output:\n7"}, Msg{"step_index": 3, "type": "PLANNER_RESPONSE", "content": "7 files"})
	put("p", "messages/m3.json", Msg{"sender": "system", "content": "Subagent a has gone idle. This was the subagent's most recent response: 7 files"})
	m, kinds = ask("call_1")
	same(t, "it ended", []any{m["done"], kinds}, []any{true, "user thinking tool result text"})
	same(t, "the result", mapOf(listOf(m["items"])[3])["tool"], "agy1.0")
	m, _ = ask("call_x")
	same(t, "another call", m["found"], false)

	put("c1", "logs/transcript.jsonl",
		Msg{"step_index": 0, "type": "USER_INPUT", "content": "<USER_REQUEST>\nhello\n</USER_REQUEST>\n<ADDITIONAL_METADATA>\nThe time is now.\n</ADDITIONAL_METADATA>"},
		Msg{"step_index": 1, "type": "GENERIC", "content": "a result"},
		Msg{"step_index": 2, "type": "PLANNER_RESPONSE", "content": "hi"})
	peek := func(id string) []any {
		return listOf(l.ask(Msg{"t": "history-peek", "harness": "antigravity", "id": id}, "history-peek")["messages"])
	}
	same(t, "peek", peek("c1"), []any{map[string]any{"role": "user", "text": "hello"}, map[string]any{"role": "assistant", "text": "hi"}})
	same(t, "a bad id", len(peek("../c1")), 0)
}
