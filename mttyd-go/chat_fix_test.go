package main

import (
	"bytes"
	"database/sql"
	"encoding/base64"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestChatFixWordsThatStartWithATag(t *testing.T) {
	items := func(text string) string {
		b, _ := encodeJSON(chatUser("u", text))
		return chatTexts(parseChatLine(b, nil, false))
	}
	for _, text := range []string{"<div> is not centered, fix it", "<pre>x</pre>", "<command> has no help", "<b", "<Button/> breaks", "<channel> is a bad name"} {
		same(t, text, items(text), text)
	}
	for _, text := range []string{"<local-command-stdout>x</local-command-stdout>", "<bash-input>ls</bash-input>", "<system-reminder>x</system-reminder>",
		"<ide_opened_file>x</ide_opened_file>", "<command-message>x</command-message>", "<environment_context>x</environment_context>"} {
		same(t, text, items(text), "")
	}
}

func TestChatFixStopKeepsTheWordsThatWait(t *testing.T) {
	r, dir := acpTestBridge(t, map[string]string{"MTTY_ACP_AGENT": "antigravity", "MTTY_ACP_CANCEL_TIMEOUT_MS": "300"})
	r.user("hang")
	r.one("the turn", func(m map[string]any) bool { return mapOf(m["event"])["type"] == "message_start" })
	r.control("i", "interrupt", nil)
	r.user("important follow-up")
	same(t, "the only result", r.result()["stop_reason"], "cancelled")
	same(t, "exit code", r.end(), 1)
	same(t, "transcript", chatTexts(transcriptItems(t, filepath.Join(dir, "s1.jsonl"))), "hang|important follow-up|"+bridgeDropped)
}

func TestChatFixNewEndsATurnThatHangs(t *testing.T) {
	for _, agent := range []string{"antigravity", "grok"} {
		r, dir := acpTestBridge(t, map[string]string{"MTTY_ACP_AGENT": agent})
		r.user("hang")
		r.one("the turn", func(m map[string]any) bool { return mapOf(m["event"])["type"] == "message_start" })
		if agent == "grok" { // it waits for the end of the turn
			r.user("waits")
		}
		r.control("n", "slash", Msg{"command": "new"})
		r.result()
		r.user("hello")
		said := "/new|A new conversation started.|"
		want := said + "hello|BUSY echo: hello"
		if agent == "grok" {
			r.one("turn", turnEnd)
			want = said + "waits|BUSY echo: waits|hello|echo: hello"
		}
		r.one("turn", turnEnd)
		same(t, agent, chatTexts(transcriptItems(t, filepath.Join(dir, "s2.jsonl"))), want)
	}
}

// updates gives a bridge these updates in a turn, and what its transcript has then.
func updates(t *testing.T, list ...Msg) (*termAgent, func() []Msg) {
	a := newTermAgent(t)
	path := filepath.Join(t.TempDir(), "c.jsonl")
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { f.Close() })
	a.b.transcript, a.b.busy = f, true
	a.update(list...)
	return a, func() []Msg { return transcriptItems(t, path) }
}

func (a *termAgent) update(list ...Msg) {
	a.b.mu.Lock()
	defer a.b.mu.Unlock()
	for _, u := range list {
		a.b.onUpdateLocked(wire(u))
	}
}

func TestChatFixTextBeforeAThoughtStaysBefore(t *testing.T) {
	say := func(kind, text string) Msg {
		return Msg{"sessionUpdate": kind, "content": Msg{"type": "text", "text": text}}
	}
	a, items := updates(t, say("agent_message_chunk", "First. "), say("agent_thought_chunk", "Hm"), say("agent_thought_chunk", "m."), say("agent_message_chunk", "Second."))
	a.b.mu.Lock()
	a.b.flushLocked()
	a.b.mu.Unlock()
	same(t, "order", chatTexts(items()), "First. |Hmm.|Second.")
}

func TestChatFixAReleasedTerminalHasItsOutput(t *testing.T) {
	a, items := updates(t)
	id := a.start(Msg{"command": "echo hi"})
	a.call("terminal/wait_for_exit", Msg{"terminalId": id})
	a.update(Msg{"sessionUpdate": "tool_call", "toolCallId": "c", "title": "echo hi", "kind": "execute", "status": "in_progress", "content": []any{Msg{"type": "terminal", "terminalId": id}}})
	a.call("terminal/release", Msg{"terminalId": id})
	a.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": "c", "status": "completed"})
	l := items()
	same(t, "result", l[len(l)-1]["text"], "hi")
}

func TestChatFixAGrowingInputIsWrittenAFewTimes(t *testing.T) {
	a, items := updates(t)
	text := ""
	for range 400 {
		text += strings.Repeat("x", 52)
		a.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": "c", "title": "Write", "kind": "edit", "status": "pending", "rawInput": Msg{"path": "/a", "content": text}})
	}
	a.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": "c", "status": "in_progress"})
	fi, _ := a.b.transcript.Stat()
	if len(items()) > 90 || fi.Size() > 300_000 {
		t.Errorf("%d cards, %d bytes", len(items()), fi.Size())
	}
	b, _ := os.ReadFile(a.b.transcript.Name())
	lines := bytes.Split(bytes.TrimSpace(b), []byte("\n"))
	same(t, "the whole input at the end", bytes.Contains(lines[len(lines)-1], []byte(text)), true)

	a.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": "c", "rawInput": Msg{"path": "/a", "content": text + "LAST"}})
	a.b.mu.Lock()
	a.b.closeToolsLocked("Stopped")
	a.b.mu.Unlock()
	b, _ = os.ReadFile(a.b.transcript.Name())
	same(t, "also after a Stop", bytes.Contains(b, []byte("LAST")), true)
}

func TestChatFixMultiEditIsCut(t *testing.T) {
	big := strings.Repeat("a", 500_000)
	diff := Msg{"type": "diff", "path": "/a", "oldText": big, "newText": big}
	c := acpEdit(wire(Msg{"content": []any{diff, diff}}), nil, "")
	b, _ := encodeJSON(Msg{"type": "assistant", "uuid": "a", "message": Msg{"content": []any{Msg{"type": "tool_use", "id": "t", "name": c.name, "input": c.input}}}})
	items := parseChatLine(b, nil, false)
	out, _ := encodeJSON(items)
	edits := listOf(mapOf(items[0]["input"])["edits"])
	if len(out) > 20_000 || len(edits) != 2 || !strings.HasPrefix(jstr(mapOf(edits[1])["new_string"]), "aaa") {
		t.Errorf("%d bytes, %d edits", len(out), len(edits))
	}
}

func TestChatFixPicturesStayInTheFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "c.jsonl")
	gif := base64.StdEncoding.EncodeToString([]byte(picGIF))
	pic := func(uuid string) Msg {
		return Msg{"type": "user", "uuid": uuid, "message": Msg{"content": []any{Msg{"type": "image", "source": Msg{"type": "base64", "media_type": "image/gif", "data": gif}}}}}
	}
	st := newSessionTail(SessionInfo{})
	st.setFiles([]string{path})
	check := func(id string) {
		t.Helper()
		img := st.images.byID[id]
		got, ok := img.load(id)
		same(t, id, []any{img.data, img.size[0] > 0, ok, got.mime, got.data}, []any{"", true, true, "image/gif", gif})
	}
	chatWrite(t, path, chatUser("1", "é"), pic("a"))
	readNewChatItems(st)
	check("a.0")
	// A line in two writes.
	b, _ := encodeJSON(pic("b"))
	f, _ := os.OpenFile(path, os.O_APPEND|os.O_WRONLY, 0)
	_, _ = f.Write(b[:20])
	readNewChatItems(st)
	_, _ = f.Write(append(b[20:], '\n'))
	_ = f.Close()
	readNewChatItems(st)
	check("a.0")
	check("b.0")
	// The end of a big file.
	chatWrite(t, path, chatUser("2", strings.Repeat("z", chatTailBytes)), pic("c"), chatUser("3", "end"))
	st = newSessionTail(SessionInfo{})
	st.setFiles([]string{path})
	readNewChatItems(st)
	check("c.0")
}

func TestChatFixCodexSearchesItsFileOnce(t *testing.T) {
	h := chatHub(t)
	id := "11111111-2222-3333-4444-555555555555"
	at := func(day string) string {
		return filepath.Join(h.home, ".codex/sessions/2026/01", day, "rollout-x-"+id+".jsonl")
	}
	chatWrite(t, at("01"), Msg{})
	same(t, "found", h.codexRollout(id), at("01"))
	chatWrite(t, at("02"), Msg{})
	same(t, "kept", h.codexRollout(id), at("01"))
	_ = os.Remove(at("01"))
	same(t, "gone: again", h.codexRollout(id), at("02"))
}

func TestChatFixSubagentLooksReadOn(t *testing.T) {
	h := chatHub(t)
	step := func(uuid, text string) Msg {
		return Msg{"type": "assistant", "uuid": uuid, "message": Msg{"id": uuid, "model": "m", "usage": Msg{"input_tokens": 1}, "content": []any{Msg{"type": "text", "text": text}}}}
	}
	seen := func(r Msg) []any { return []any{r["found"], r["done"], r["title"], chatTexts(r["items"].([]Msg))} }

	chat := filepath.Join(h.home, "chat.jsonl")
	chatWrite(t, chat, chatUser("1", "go"))
	kid := filepath.Join(h.home, "chat", "subagents", "agent-a.jsonl")
	chatWrite(t, filepath.Join(filepath.Dir(kid), "agent-a.meta.json"), Msg{"toolUseId": "t1", "description": "Look"})
	chatWrite(t, kid, step("a", "one"))
	sess := SessionInfo{Window: "claude", JSONLFile: chat}
	for i, want := range []string{"one", "one|two", "one|two"} {
		if i == 1 {
			chatWrite(t, kid, step("b", "two"))
		}
		r := h.ceClaudeSubagent(sess, "t1")
		same(t, "claude", seen(r), []any{true, false, "Look", want})
		same(t, "turns", r["stats"].(Msg)["turns"], strings.Count(want, "|")+1)
	}
	_ = os.Remove(kid) // another file at its place
	chatWrite(t, kid, step("c", "new"))
	same(t, "claude again", seen(h.ceClaudeSubagent(sess, "t1")), []any{true, false, "Look", "new"})

	const id, child = "11111111-2222-3333-4444-555555555555", "21111111-2222-3333-4444-555555555555"
	roll := func(id string) string {
		return filepath.Join(h.home, ".codex/sessions/2026/01/01/rollout-x-"+id+".jsonl")
	}
	say := func(text string) Msg {
		return Msg{"type": "response_item", "payload": Msg{"type": "message", "role": "assistant", "content": []any{Msg{"type": "output_text", "text": text}}}}
	}
	event := func(typ string) Msg { return Msg{"type": "event_msg", "payload": Msg{"type": typ}} }
	chatWrite(t, roll(id), Msg{"type": "response_item", "payload": Msg{"type": "function_call", "call_id": "t1", "name": "spawn_agent"}})
	sess = SessionInfo{Window: "codex", JSONLFile: "/x/" + id + ".jsonl"}
	same(t, "codex starts", h.ceCodexSubagent(sess, "t1")["done"], false)
	chatWrite(t, roll(id), Msg{"type": "response_item", "payload": Msg{"type": "function_call_output", "call_id": "t1", "output": `{"agent_id":"` + child + `","nickname":"Bob"}`}})
	chatWrite(t, roll(child), event("task_started"), say("one"))
	same(t, "codex", seen(h.ceCodexSubagent(sess, "t1")), []any{true, false, "Bob", "one"})
	chatWrite(t, roll(child), say("two"), event("task_complete"))
	same(t, "codex ended", seen(h.ceCodexSubagent(sess, "t1")), []any{true, true, "Bob", "one|two"})

	info := SessionInfo{Window: "pi", StatusFile: filepath.Join(h.home, "p")}
	main := filepath.Join(info.StatusFile+".pi", "2026_x.jsonl")
	pi := func(id string, m Msg) Msg { return Msg{"type": "message", "id": id, "message": m} }
	state := func(status string) Msg {
		return pi("r", Msg{"role": "toolResult", "toolCallId": "t1", "content": []any{}, "details": Msg{"progress": []any{Msg{"id": "k1", "status": status}}}})
	}
	chatWrite(t, main, pi("c", Msg{"role": "assistant", "content": []any{Msg{"type": "toolCall", "id": "t1", "name": "task", "arguments": Msg{"i": "Count"}}}}), state("running"))
	work := filepath.Join(strings.TrimSuffix(main, ".jsonl"), "k1.jsonl")
	chatWrite(t, work, pi("1", Msg{"role": "assistant", "content": "one"}))
	same(t, "pi", seen(h.cePiSubagent(info, "t1")), []any{true, false, "Count", "one"})
	chatWrite(t, work, pi("2", Msg{"role": "assistant", "content": "two"}))
	chatWrite(t, main, state("completed"))
	same(t, "pi ended", seen(h.cePiSubagent(info, "t1")), []any{true, true, "Count", "one|two"})
}

func TestChatFixOldTurnsAreNoNews(t *testing.T) {
	h := chatHub(t)
	a := chatDial(t, h)
	info := &SessionInfo{Name: "w", Window: "claude", Gen: 1, StatusFile: filepath.Join(h.cacheDir, "status", "w.claude.json")}
	stop := `{"hook_event_name":"Stop"}`
	chatWrite(t, info.StatusFile+".events", stop, stop, stop)
	h.mu.Lock()
	h.sessions["w"] = info
	h.mu.Unlock()
	h.chat.OnSessionCreated(info)
	defer h.chat.OnSessionKilled("w")
	alerts := func() (n int) {
		for end := time.After(400 * time.Millisecond); ; {
			select {
			case m := <-a.in:
				if m["t"] == "alert" {
					n++
				}
			case <-end:
				return n
			}
		}
	}
	same(t, "after a restart", alerts(), 1)
	chatWrite(t, info.StatusFile+".events", stop)
	same(t, "the next turn", alerts(), 1)
}

// An idle chat sleeps. Output of its program brings its reader back at once, and so does a link.
func TestChatFixAnIdleChatWakes(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.home, "c.jsonl")
	chatWrite(t, file, chatUser("1", "one"))
	chatSession(t, h, "s", "claude", file)
	time.Sleep(chatTailInterval*chatIdleAfter + 500*time.Millisecond)
	a := chatDial(t, h)
	a.send(Msg{"t": "follow", "session": "s"})
	a.wait("the chat", func(m Msg) bool { return m["t"] == "chat" && wireTexts(m) == "one" })
	start := time.Now()
	chatWrite(t, file, chatUser("2", "two"))
	a.wait("the next line", func(m Msg) bool { return m["t"] == "chat" && wireTexts(m) == "two" })
	if d := time.Since(start); d > 700*time.Millisecond {
		t.Errorf("a followed chat needs %v", d)
	}
	time.Sleep(chatTailInterval*chatIdleAfter + 500*time.Millisecond)
	for _, text := range []string{"three", "four"} {
		start = time.Now()
		chatWrite(t, file, chatUser(text, text))
		h.chat.wake("s")
		a.wait("the line after a rest", func(m Msg) bool { return m["t"] == "chat" && wireTexts(m) == text })
		if d := time.Since(start); d > 700*time.Millisecond {
			t.Errorf("after a wake: %v", d)
		}
	}
}

func TestChatFixLongLiveTextGoesOutLessOften(t *testing.T) {
	same(t, "a short one", livePace(100) < chatTailInterval, true)
	same(t, "a long one", livePace(1<<20), liveSlow)
	h := chatHub(t)
	info := chatSession(t, h, "s", "claude", filepath.Join(h.home, "c.jsonl"))
	h.chat.OnSessionKilled("s") // no reader beside this test
	ps := &ptySession{name: "s", gen: 1, headless: true, window: "claude"}
	h.pty.mu.Lock()
	h.pty.sessions["s"] = ps
	h.pty.mu.Unlock()
	defer func() { h.pty.mu.Lock(); delete(h.pty.sessions, "s"); h.pty.mu.Unlock() }()
	st, c := newSessionTail(*info), &Client{}
	last, sent := "", 0
	look := func(joiner *Client, others ...*Client) {
		h.chat.sendStream(st, *info, joiner, others, nil, false, func(_ *Client, m Msg) {
			if items, _ := m["items"].([]Msg); m["t"] == "chat" && len(items) == 1 && items[0]["id"] == "live" {
				last, sent = jstr(items[0]["text"]), sent+1
			}
		})
	}
	text := strings.Repeat("x", 30_000)
	ps.stream.live = []byte(text)
	look(nil, c)
	for range 10 {
		ps.stream.live = append(ps.stream.live, 'y')
		look(nil, c)
	}
	same(t, "sends", sent, 1)
	look(&Client{}, c)
	same(t, "a joiner gets all", last, text+"yyyyyyyyyy")
	last = ""
	time.Sleep(liveSlow)
	look(nil, c)
	same(t, "the rest comes", last, text+"yyyyyyyyyy")
}

func TestChatFixResumeKeepsTheEffortOfTheReply(t *testing.T) {
	path := filepath.Join(t.TempDir(), "c.jsonl")
	chatWrite(t, path, Msg{"type": "assistant", "effort": "medium", "message": Msg{"model": "opus"}},
		Msg{"type": "assistant", "effort": "low", "isSidechain": true, "message": Msg{"model": "opus"}})
	model, effort := lastSettings(kindClaude, path)
	same(t, "settings", []string{model, effort}, []string{"opus", "medium"})
}

func TestChatFixTitleAfterABigPicture(t *testing.T) {
	path := filepath.Join(t.TempDir(), "c.jsonl")
	chatWrite(t, path, Msg{"type": "user", "uuid": "u", "message": Msg{"content": []any{
		Msg{"type": "image", "source": Msg{"type": "base64", "data": strings.Repeat("A", 400_000)}}, Msg{"type": "text", "text": "what is this"}}}}, chatUser("2", "later"))
	same(t, "start", chatTexts(readChatStart(path)), "what is this")
}

func TestChatFixFoldedDescription(t *testing.T) {
	path := filepath.Join(t.TempDir(), "SKILL.md")
	for in, want := range map[string]string{
		"description: >-\n  Does this\n  and that.\nname: x": "Does this and that.",
		"description: |\n  One.\n\n  Two.":                   "One. Two.",
		"description: \"One line\"\nname: x":                 "One line",
		"description: a > b\nname: x":                        "a > b",
		"name: x":                                            "",
	} {
		_ = os.WriteFile(path, []byte("---\n"+in+"\n---\nbody"), 0o644)
		same(t, in, frontmatter(path, "description"), want)
	}
}

func TestChatFixExport(t *testing.T) {
	dir := t.TempDir()
	chat := filepath.Join(dir, "c.jsonl")
	c := localCtx{cwd: dir, chat: chat}
	same(t, "no chat", localExport(c), "Nothing to export yet: send a message first.")
	chatWrite(t, chat, chatUser("1", "hi"), Msg{"type": "assistant", "uuid": "a", "message": Msg{"content": []any{Msg{"type": "text", "text": "hello"}}}})
	file := strings.Trim(strings.TrimPrefix(localExport(c), "Exported to "), "`")
	b, _ := os.ReadFile(file)
	same(t, "file", string(b), "# Claude Code chat\n\n## You\n\nhi\n\n## Claude\n\nhello\n")
}

// The second look finds the call by its id, and still sees its new state.
func TestChatFixDatabaseLooks(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.home, ".local/share/opencode/opencode.db")
	_ = os.MkdirAll(filepath.Dir(file), 0o755)
	db, err := sql.Open("sqlite", file)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	run := func(q string, args ...any) {
		t.Helper()
		if _, err := db.Exec(q, args...); err != nil {
			t.Fatal(err)
		}
	}
	call := func(status string) string {
		b, _ := encodeJSON(Msg{"content": []any{Msg{"id": "t1", "state": Msg{"status": status, "metadata": Msg{"sessionID": "kid"}, "input": Msg{"description": "Look"}}}}})
		return string(b)
	}
	run("CREATE TABLE session_message (id TEXT PRIMARY KEY, session_id TEXT, type TEXT, data TEXT, seq INTEGER, time_created INTEGER)")
	run("INSERT INTO session_message VALUES ('m1','ses','assistant',?,1,1),('k1','kid','assistant','{\"text\":\"one\"}',1,1)", call("running"))
	same(t, "running", []any{h.ceOpenCodeSubagent("t1")["done"], h.ceOpenCodeSubagent("t1")["title"]}, []any{false, "Look"})
	run("UPDATE session_message SET data = ? WHERE id = 'm1'", call("completed"))
	same(t, "ended", h.ceOpenCodeSubagent("t1")["done"], true)
	run("UPDATE session_message SET id = 'm2' WHERE id = 'm1'")
	same(t, "a new id", h.ceOpenCodeSubagent("t1")["found"], true)
}
