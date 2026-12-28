package main

import (
	"database/sql"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The messages are those of a real `opencode acp`, with short ids.

type ocAgent struct {
	*termAgent
	file string
}

func newOCAgent(t *testing.T) *ocAgent {
	a := newTermAgent(t)
	b := a.b
	b.preset, b.home, b.dir, b.session, b.model = acpPresetFor("opencode"), t.TempDir(), t.TempDir(), "ses_P", "p/big"
	b.perms, b.env = map[string]acpPendingPerm{}, map[string]string{"MTTY_AGY_POLL_MS": "20"}
	o := &ocAgent{a, b.transcriptPath("ses_P")}
	f, err := os.Create(o.file)
	if err != nil {
		t.Fatal(err)
	}
	b.transcript = f
	t.Cleanup(func() { b.mu.Lock(); defer b.mu.Unlock(); _ = f.Close(); b.transcript = nil })
	return o
}

func (o *ocAgent) do(fn func()) { o.b.mu.Lock(); defer o.b.mu.Unlock(); fn() }

func (o *ocAgent) update(u Msg) { o.do(func() { o.b.onUpdateLocked(wire(u)) }) }

func (o *ocAgent) chunk(kind, text, child string) {
	u := Msg{"sessionUpdate": "agent_" + kind + "_chunk", "content": Msg{"type": "text", "text": text}}
	if child != "" {
		u["_meta"] = ocMeta(child)
	}
	o.update(u)
}

func ocMeta(child string) Msg {
	return Msg{"opencode/child-session": Msg{"id": child, "parentID": "ses_P", "depth": 1, "title": "Job " + child}}
}

// call starts the subagent child as the recording does: an empty call, then its input.
func (o *ocAgent) call(tool, child string, more Msg) {
	raw := Msg{"agent": "general", "description": "Job " + child, "prompt": "Do " + child}
	for k, v := range more {
		raw[k] = v
	}
	o.update(Msg{"sessionUpdate": "tool_call", "toolCallId": tool, "name": "subagent", "title": "subagent", "kind": "think", "status": "pending", "locations": []any{}, "rawInput": Msg{}})
	o.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": tool, "status": "in_progress", "kind": "think", "title": "subagent", "locations": []any{}, "rawInput": raw})
}

func (o *ocAgent) result(tool, child, status, text string) {
	o.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": tool, "status": "completed", "locations": []any{},
		"content":   []any{Msg{"type": "content", "content": Msg{"type": "text", "text": text}}},
		"rawOutput": Msg{"metadata": Msg{"sessionID": child, "status": status, "truncated": false}}})
}

func (o *ocAgent) launch(tool, child string) {
	o.call(tool, child, nil)
	o.result(tool, child, "running", "The subagent is working in the background (sessionID: "+child+"). You will receive a <background-result kind=\"subagent\"> message when it goes idle")
}

func (o *ocAgent) shell(child, status string) {
	o.update(Msg{"sessionUpdate": "tool_call", "toolCallId": child + ":1", "name": "shell", "title": "Job " + child + ": shell", "kind": "execute", "status": "pending", "locations": []any{Msg{"path": "/tmp"}}, "rawInput": Msg{"cwd": "/tmp"}, "_meta": ocMeta(child)})
	o.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": child + ":1", "status": status, "kind": "execute", "title": "Job " + child + ": echo hi", "rawInput": Msg{"command": "echo hi", "cwd": "/tmp"}, "content": []any{Msg{"type": "content", "content": Msg{"type": "text", "text": "hi"}}}, "_meta": ocMeta(child)})
}

func (o *ocAgent) busy(on bool) { o.do(func() { o.b.busy = on; o.b.flushLocked() }) }

// ocTexts is chatTexts with no empty place for a call.
func ocTexts(items []Msg) string {
	return strings.Join(strings.FieldsFunc(chatTexts(items), func(r rune) bool { return r == '|' }), "|")
}

func (o *ocAgent) page(tool string) Msg {
	h := &Hub{home: o.b.home}
	h.chat = &ChatManager{h: h, tails: map[string]*sessionTail{}}
	return h.ceClaudeSubagent(SessionInfo{Window: "opencode", JSONLFile: o.file}, tool)
}

// notices gives tool, status and text of each end in the parent.
func (o *ocAgent) notices() (out []string) {
	for _, m := range transcriptItems(o.t, o.file) {
		if m["kind"] == "notice" {
			out = append(out, jstr(m["tool"])+" "+jstr(m["status"])+" "+jstr(m["text"]))
		}
	}
	return out
}

func TestACPOpenCodeTool(t *testing.T) {
	want := acpTool{"Task", map[string]any{"description": "Run it", "prompt": "Do"}}
	raw := map[string]any{"agent": "general", "description": "Run it", "prompt": "Do"}
	for _, name := range []string{"subagent", "task"} {
		same(t, name, acpToolOf(map[string]any{"mttyAgent": "opencode", "name": name, "title": name, "kind": "think", "rawInput": raw}), want)
	}
	same(t, "an older one", acpToolOf(map[string]any{"mttyAgent": "opencode", "title": "Run it", "rawInput": map[string]any{"subagent_type": "x", "description": "Run it", "prompt": "Do"}}), want)
	same(t, "another agent", acpToolOf(map[string]any{"name": "subagent", "title": "subagent", "kind": "think", "rawInput": raw}).name, "subagent")
}

func TestACPOpenCodeBackgroundSubagent(t *testing.T) {
	o := newOCAgent(t)
	o.busy(true)
	o.launch("t1", "ses_A")
	items := transcriptItems(t, o.file)
	last := items[len(items)-1]
	same(t, "it works on", []any{last["running"], last["text"]}, []any{true, "Async agent launched: Job ses_A"})
	// The words of both come mixed.
	o.chunk("thought", "child thinks", "ses_A")
	o.chunk("message", "Sta", "")
	o.shell("ses_A", "completed")
	o.chunk("message", "rted.", "")
	o.chunk("message", "It says ", "ses_A")
	o.chunk("message", "hi", "ses_A")
	o.update(Msg{"sessionUpdate": "session_info_update", "title": "Child title", "_meta": ocMeta("ses_A")})
	o.update(Msg{"sessionUpdate": "usage_update", "used": 5, "size": 10, "_meta": ocMeta("ses_A")})
	o.busy(false)
	same(t, "the parent", ocTexts(transcriptItems(t, o.file)), "Async agent launched: Job ses_A|Started.")
	same(t, "no context of the child", o.b.ctxUsed, 0.0)
	if s := o.out.String(); strings.Contains(s, "child thinks") || strings.Contains(s, "It says") || strings.Contains(s, "ses_A:1") {
		t.Errorf("the child is live in the parent: %s", s)
	}
	if data, _ := os.ReadFile(o.file); strings.Contains(string(data), "Child title") {
		t.Error("the child named the chat")
	}
	p := o.page("t1")
	same(t, "the page", []any{p["found"], p["done"], p["title"], p["model"], ocTexts(p["items"].([]Msg))}, []any{true, false, "Job ses_A", "p/big", "Do ses_A|child thinks|hi"})
	facts := []Msg{{"id": "t1", "kind": "tool", "subagent": true}}
	(&helperFacts{}).apply(strings.TrimSuffix(o.file, ".jsonl")+"/subagents", facts)
	same(t, "the model on the card", facts[0]["model"], "p/big")
	same(t, "no end yet", len(o.notices()), 0)

	o.chunk("message", "Finished.", "") // a turn of its own
	o.do(o.b.flushLocked)
	same(t, "the end", o.notices(), []string{`t1 completed Agent "Job ses_A" finished`})
	same(t, "the order", strings.HasSuffix(ocTexts(transcriptItems(t, o.file)), "|Finished."), true)
	p = o.page("t1")
	same(t, "the page at the end", []any{p["done"], ocTexts(p["items"].([]Msg))}, []any{true, "Do ses_A|child thinks|hi|It says hi"})

	// A follow-up is a card of its own with the whole transcript.
	o.busy(true)
	o.call("t2", "ses_A", Msg{"sessionID": "ses_A", "prompt": "Again"})
	o.result("t2", "ses_A", "running", "The subagent is working in the background")
	p = o.page("t2")
	same(t, "a follow-up", []any{p["done"], strings.HasSuffix(ocTexts(p["items"].([]Msg)), "It says hi|Again")}, []any{false, true})
}

// As in the recording: after the turn of the parent no more of the child comes, and its command never ends.
func TestACPOpenCodeCutOffStream(t *testing.T) {
	o := newOCAgent(t)
	o.busy(true)
	o.launch("t1", "ses_A")
	o.shell("ses_A", "in_progress")
	o.busy(false)
	o.chunk("thought", "It is done.", "")
	same(t, "the end", o.notices(), []string{`t1 completed Agent "Job ses_A" finished`})
}

func TestACPOpenCodeTwoChildren(t *testing.T) {
	o := newOCAgent(t)
	o.busy(true)
	o.launch("t1", "ses_A")
	o.launch("t2", "ses_B")
	o.shell("ses_B", "in_progress")
	o.chunk("message", "A is ready", "ses_A")
	o.busy(false)
	o.chunk("message", "A reported.", "")
	same(t, "only the one that ended", o.notices(), []string{`t1 completed Agent "Job ses_A" finished`})
	same(t, "the other page", o.page("t2")["done"], false)
	o.do(o.b.stopLocked)
	same(t, "stop", o.notices()[1:], []string{`t2 stopped Agent "Job ses_B" was stopped`})
	same(t, "the page of the stopped one", o.page("t2")["done"], true)
}

func TestACPOpenCodeForegroundSubagent(t *testing.T) {
	o := newOCAgent(t)
	o.busy(true)
	o.call("t1", "ses_A", nil)
	o.call("t2", "ses_B", nil)
	o.shell("ses_B", "completed")
	same(t, "steps before the result", ocTexts(o.page("t2")["items"].([]Msg)), "Do ses_B|hi")
	o.result("t2", "ses_B", "completed", "The answer")
	p := o.page("t2")
	same(t, "the page", []any{p["done"], ocTexts(p["items"].([]Msg))}, []any{true, "Do ses_B|hi|The answer"})
	same(t, "the parent", ocTexts(transcriptItems(t, o.file)), "The answer")
	same(t, "no notice", len(o.notices()), 0)
}

func TestACPOpenCodeChildAsks(t *testing.T) {
	o := newOCAgent(t)
	o.busy(true)
	o.launch("t1", "ses_A")
	o.shell("ses_A", "in_progress")
	o.ask("session/request_permission", Msg{"sessionId": "ses_P", "toolCall": Msg{"toolCallId": "ses_A:1"}, "options": []any{Msg{"optionId": "y", "kind": "allow_once"}, Msg{"optionId": "n", "kind": "reject_once"}}})
	var s streamState
	for _, l := range strings.Split(o.out.String(), "\n") {
		s.feed([]byte(l), time.Now())
	}
	same(t, "the card", []any{len(s.asks), s.asks[0].agent, s.jobs.agents["ses_A"], mapOf(s.asks[0].req["input"])["command"]}, []any{1, "ses_A", "Job ses_A", "echo hi"})
	o.do(func() {
		o.b.inFlight = 1
		o.b.endPromptLocked(o.b.turnGen, bridgeRPCResult{result: map[string]any{"stopReason": "end_turn"}})
	})
	same(t, "it waits after the turn", len(o.b.perms), 1)
	o.do(func() {
		o.b.answerLocked(wire(Msg{"response": Msg{"request_id": "perm-1", "response": Msg{"behavior": "allow"}}}))
	})
	same(t, "the answer", mapOf(o.answer()["outcome"])["optionId"], "y")
}

func TestACPOpenCodeDatabase(t *testing.T) {
	o := newOCAgent(t)
	dir := filepath.Join(o.b.home, ".local/share/opencode")
	_ = os.MkdirAll(dir, 0o755)
	db, err := sql.Open("sqlite", filepath.Join(dir, "opencode.db")+"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)")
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
	run("CREATE TABLE session_message (id, session_id, type, seq, time_created, data)")
	add := func(seq int, typ, data string) {
		run("INSERT INTO session_message VALUES (?, 'ses_A', ?, ?, ?, ?)", seq, typ, seq, time.Now().UnixMilli(), data)
	}
	add(1, "user", `{"text":"Do ses_A"}`)
	add(2, "assistant", `{"model":{"id":"small","providerID":"p"},"content":[{"type":"text","text":"I run it."},{"type":"tool","id":"1","name":"shell","state":{"status":"running","input":{"command":"echo hi"}}}]}`)
	o.busy(true)
	o.launch("t1", "ses_A")
	o.launch("t2", "ses_B")
	o.chunk("message", "I run", "ses_A") // the end of the turn cuts it
	o.busy(false)
	o.chunk("message", "Hm.", "")
	time.Sleep(100 * time.Millisecond)
	same(t, "both work", len(o.notices()), 0)
	p := o.page("t1")
	same(t, "steps while it works", []any{p["model"], ocTexts(p["items"].([]Msg))}, []any{"p/small", "Do ses_A|I run it."})
	run(`UPDATE session_message SET data = ? WHERE seq = 2`, `{"model":{"id":"small","providerID":"p"},"tokens":{"output":9},"content":[{"type":"text","text":"I run it."},{"type":"tool","id":"1","name":"shell","state":{"status":"completed","input":{"command":"echo hi"},"content":[{"type":"text","text":"hi"}]}}]}`)
	add(3, "assistant", `{"model":{"id":"small","providerID":"p"},"tokens":{"output":3},"content":[{"type":"text","text":"It says hi."}]}`)
	coreWait(t, "the end", func() bool { return len(o.notices()) == 1 })
	same(t, "the notice", o.notices(), []string{`t1 completed Agent "Job ses_A" finished`})
	same(t, "all of it once", ocTexts(o.page("t1")["items"].([]Msg)), "Do ses_A|I run it.|hi|It says hi.")
	// OpenCode 2.6 keeps the content in a table of its own, and notes when a chat rests.
	run("CREATE TABLE session_part (message_id, session_id, ordinal, data)")
	run("CREATE TABLE session_v2 (id, time_busy, time_idle)")
	run("INSERT INTO session_message VALUES ('m9', 'ses_B', 'assistant', 9, ?, '{}')", time.Now().UnixMilli())
	run(`INSERT INTO session_part VALUES ('m9', 'ses_B', 0, '{"type":"text","text":"B is done."}')`)
	run("INSERT INTO session_v2 VALUES ('ses_B', ?, ?)", time.Now().UnixMilli(), time.Now().UnixMilli()+1)
	coreWait(t, "the end of B", func() bool { return len(o.notices()) == 2 })
	same(t, "the answer of B", strings.HasSuffix(ocTexts(o.page("t2")["items"].([]Msg)), "B is done."), true)
}

func TestACPOpenCodeEndOfTheBridge(t *testing.T) {
	o := newOCAgent(t)
	o.busy(true)
	o.launch("t1", "ses_A")
	o.do(func() { o.b.kids = nil; o.b.lostKidsLocked(); o.b.lostKidsLocked() }) // Android killed the last bridge
	same(t, "a lost one", o.notices(), []string{`t1 stopped Agent "Job ses_A" was stopped`})
	o.launch("t2", "ses_B")
	o.do(o.b.dropAgyLocked) // /new
	same(t, "a new chat", o.notices()[1:], []string{`t2 stopped Agent "Job ses_B" was stopped`})
	same(t, "none left", len(o.b.kids), 0)
}

func TestACPOpenCodeQueryKidBadLaterRow(t *testing.T) {
	o := newOCAgent(t)
	dir := filepath.Join(o.b.home, ".local/share/opencode")
	_ = os.MkdirAll(dir, 0o755)
	db, err := sql.Open("sqlite", filepath.Join(dir, "opencode.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if _, err := db.Exec("CREATE TABLE session_message (id, session_id, type, seq, time_created, data)"); err != nil {
		t.Fatal(err)
	}
	now := time.Now().UnixMilli()
	if _, err := db.Exec("INSERT INTO session_message VALUES ('1', 'ses_A', 'assistant', 1, ?, ?)", now, `{"tokens":{"output":1},"content":[{"type":"text","text":"First."}]}`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec("INSERT INTO session_message VALUES ('2', 'ses_A', 'assistant', 2, ?, '{bad')", now); err != nil {
		t.Fatal(err)
	}
	snap := o.b.queryKid("ses_A", 0)
	same(t, "state and earlier event", []any{snap.state, len(snap.events)}, []any{kidUnknown, 1})
	same(t, "event text", snap.events[0].text, "First.")
}

// A chat that opens again shows its context at once, with the part from the cache. ACP names neither.
func TestACPOpenCodeContextFromItsDatabase(t *testing.T) {
	o := newOCAgent(t)
	path := filepath.Join(o.b.home, ".local/share/opencode/opencode.db")
	same(t, "folder", os.MkdirAll(filepath.Dir(path), 0o755), nil)
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if _, err := db.Exec(`CREATE TABLE session_message (id, session_id, type, seq, time_created, data);
		INSERT INTO session_message VALUES (1, 'ses_P', 'assistant', 1, 1, '{"tokens":{"input":5,"output":1,"cache":{"read":0,"write":0}}}'),
		(2, 'ses_P', 'assistant', 2, 2, '{"tokens":{"input":200,"output":4,"cache":{"read":9800,"write":0}}}'), (3, 'ses_P', 'assistant', 3, 3, '{}')`); err != nil {
		t.Fatal(err)
	}
	o.b.windows = map[string]float64{"p/big": 200000}
	o.b.openCodeContext("ses_other")
	same(t, "of another chat", strings.Contains(o.out.String(), `"context"`), false)
	o.b.openCodeContext("ses_P")
	var s streamState
	s.model = "p/big"
	for _, l := range strings.Split(o.out.String(), "\n") {
		var e map[string]any
		if json.Unmarshal([]byte(l), &e) == nil && e["subtype"] == "context" {
			s.noteUsage(map[string]any{"input_tokens": e["used"]}, time.Now())
			s.windows = map[string]any{"p/big": map[string]any{"contextWindow": e["size"]}}
			s.hitRatio, _ = ceAsFloat(e["cached"])
		}
	}
	u := s.usage().(Msg)
	same(t, "context", u["context"], any(Msg{"used_percentage": 5.0, "total_input_tokens": 10000.0, "context_window_size": 200000.0}))
	same(t, "cache", u["cache"], any(Msg{"ttl": "", "expiresAt": 0, "hitRatio": 0.98, "coldTokens": nil}))
}
