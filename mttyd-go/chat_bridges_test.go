package main

import (
	"bufio"
	"bytes"
	"database/sql"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

// ---- helpers ----

func chatHub(t *testing.T) *Hub {
	t.Helper()
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("TMPDIR", t.TempDir())
	t.Setenv("ANTHROPIC_API_KEY", "test")
	h, err := NewHub()
	if err != nil {
		t.Fatal(err)
	}
	// Package state must not go from one test to the next.
	scanMu.Lock()
	clear(usageFiles)
	usagePrices, usageDirty = nil, false
	scanMu.Unlock()
	apAgyMu.Lock()
	apAgyPoll = apAgyState{}
	apAgyMu.Unlock()
	return h
}

type chatLink struct {
	t    *testing.T
	conn *websocket.Conn
	in   chan Msg
}

// chatDial opens a link to the hub, as the app does.
func chatDial(t *testing.T, h *Hub) *chatLink {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(h.serveWS))
	t.Cleanup(srv.Close)
	conn, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(srv.URL, "http")+"/?token="+h.token, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	l := &chatLink{t, conn, make(chan Msg, 1000)}
	go func() {
		defer close(l.in)
		for {
			var m Msg
			typ, data, err := conn.ReadMessage()
			if err != nil {
				return
			}
			if typ == websocket.TextMessage && json.Unmarshal(data, &m) == nil {
				l.in <- m
			}
		}
	}()
	return l
}

func (l *chatLink) send(m Msg) {
	l.t.Helper()
	if err := l.conn.WriteJSON(m); err != nil {
		l.t.Fatal(err)
	}
}

func (l *chatLink) wait(what string, ok func(Msg) bool) Msg {
	l.t.Helper()
	limit := time.After(8 * time.Second)
	for {
		select {
		case m, open := <-l.in:
			if !open {
				l.t.Fatalf("link closed while waiting for %s", what)
			}
			if ok(m) {
				return m
			}
		case <-limit:
			l.t.Fatalf("no %s", what)
		}
	}
}

func (l *chatLink) ask(m Msg, reply string) Msg {
	l.t.Helper()
	l.send(m)
	return l.wait(reply, func(r Msg) bool { return r["t"] == reply })
}

func chatWrite(t *testing.T, path string, lines ...any) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	for _, l := range lines {
		s, ok := l.(string)
		if !ok {
			b, _ := encodeJSON(l)
			s = string(b)
		}
		if _, err := f.WriteString(s + "\n"); err != nil {
			t.Fatal(err)
		}
	}
}

func chatUser(uuid, text string) Msg {
	return Msg{"type": "user", "uuid": uuid, "cwd": "/root/projects/x", "message": Msg{"role": "user", "content": text}}
}

func chatTexts(items []Msg) string {
	var out []string
	for _, it := range items {
		s, _ := it["text"].(string)
		out = append(out, s)
	}
	return strings.Join(out, "|")
}

func wireTexts(m Msg) string {
	var items []Msg
	for _, x := range listOf(m["items"]) {
		items = append(items, Msg(mapOf(x)))
	}
	return chatTexts(items)
}

// chatSession puts a chat-only session with this transcript into the hub, with no program.
func chatSession(t *testing.T, h *Hub, name, window, jsonl string) *SessionInfo {
	t.Helper()
	info := &SessionInfo{Name: name, Path: h.home, Window: window, Headless: true, Gen: 1, JSONLFile: jsonl, StatusFile: filepath.Join(h.cacheDir, "status", name+"."+window+".json")}
	h.mu.Lock()
	h.sessions[name] = info
	h.mu.Unlock()
	h.chat.OnSessionCreated(info)
	t.Cleanup(func() { h.chat.OnSessionKilled(name) })
	return info
}

func same(t *testing.T, what string, got, want any) {
	t.Helper()
	if !reflect.DeepEqual(got, want) {
		t.Errorf("%s:\n got %#v\nwant %#v", what, got, want)
	}
}

// ---- the parser ----

func TestChatParseLines(t *testing.T) {
	line := func(v Msg) []byte { b, _ := encodeJSON(v); return b }
	img := Msg{"type": "image", "source": Msg{"type": "base64", "media_type": "image/png", "data": "AA"}}
	var images txImages
	for _, c := range []struct {
		name string
		in   Msg
		want []Msg
	}{
		{"user", Msg{"type": "user", "uuid": "u", "timestamp": "2026-01-02T10:00:00Z", "message": Msg{"content": "hello"}},
			[]Msg{{"id": "u", "kind": "user", "text": "hello", "ts": int64(1767348000000)}}},
		{"command", Msg{"type": "user", "uuid": "u", "message": Msg{"content": "<command-name>/effort</command-name><command-args>low</command-args>"}},
			[]Msg{{"id": "u", "kind": "user", "text": "/effort low"}}},
		{"frame", Msg{"type": "user", "uuid": "u", "message": Msg{"content": "<local-command-stdout>x</local-command-stdout>"}}, nil},
		{"stopped", Msg{"type": "user", "uuid": "u", "message": Msg{"content": "[Request interrupted by user]"}}, nil},
		{"sidechain", Msg{"type": "user", "uuid": "u", "isSidechain": true, "message": Msg{"content": "x"}}, nil},
		{"meta", Msg{"type": "user", "uuid": "u", "isMeta": true, "message": Msg{"content": "x"}}, nil},
		{"error", Msg{"type": "assistant", "uuid": "a", "isApiErrorMessage": true, "message": Msg{"content": []any{Msg{"type": "text", "text": "API Error: 1"}}}},
			[]Msg{{"id": "a.0", "kind": "error", "text": "API Error: 1"}}},
		{"tool", Msg{"type": "assistant", "uuid": "a", "message": Msg{"content": []any{Msg{"type": "tool_use", "id": "t1", "name": "Bash", "input": Msg{"command": "ls"}}}}},
			[]Msg{{"id": "t1", "kind": "tool", "name": "Bash", "input": map[string]any{"command": "ls"}}}},
		{"result with a picture", Msg{"type": "user", "uuid": "r", "message": Msg{"content": []any{Msg{"type": "tool_result", "tool_use_id": "t1", "content": []any{Msg{"type": "text", "text": "ok"}, img}}}}},
			[]Msg{{"id": "r.0", "kind": "result", "tool": "t1", "error": false, "text": "ok\n[image]", "images": []string{"tx:r.0.1"}}}},
		{"queued message", Msg{"type": "attachment", "uuid": "q", "attachment": Msg{"type": "queued_command", "prompt": []any{Msg{"type": "text", "text": "and this"}, img}}},
			[]Msg{{"id": "q.img0", "kind": "image", "src": "tx:q.1"}, {"id": "q", "kind": "user", "text": "and this"}}},
		{"task end", Msg{"type": "queue-operation", "operation": "enqueue", "timestamp": "2026-01-02T10:00:00Z", "content": "<task-notification>\n<tool-use-id>t9</tool-use-id>\n<status>killed</status>\n<summary>Agent stopped</summary></task-notification>"},
			[]Msg{{"id": "qo:t9:1767348000000", "kind": "notice", "task": true, "text": "Agent stopped", "status": "killed", "tool": "t9", "ts": int64(1767348000000)}}},
		{"dequeue", Msg{"type": "queue-operation", "operation": "dequeue", "content": "<task-notification></task-notification>"}, nil},
		{"subagent", Msg{"type": "user", "uuid": "r", "message": Msg{"content": []any{Msg{"type": "tool_result", "tool_use_id": "t2", "content": "Async agent launched successfully."}}}},
			[]Msg{{"id": "r.0", "kind": "result", "tool": "t2", "error": false, "text": "Async agent launched successfully.", "images": []string{}, "running": true}}},
		{"pi edit", Msg{"type": "message", "id": "p", "message": Msg{"role": "assistant", "content": []any{Msg{"type": "toolCall", "id": "c", "name": "edit", "arguments": Msg{"path": "a.go", "edits": []any{Msg{"oldText": "x", "newText": "y"}}}}}}},
			[]Msg{{"id": "c", "kind": "tool", "name": "Edit", "input": map[string]any{"file_path": "a.go", "old_string": "x", "new_string": "y"}}}},
		{"pi result", Msg{"type": "message", "id": "p", "message": Msg{"role": "toolResult", "toolCallId": "c", "content": []any{Msg{"type": "text", "text": "done"}}}},
			[]Msg{{"id": "p", "kind": "result", "tool": "c", "error": false, "text": "done", "images": []string{}}}},
	} {
		same(t, c.name, parseChatLine(line(c.in), &images, false), c.want)
	}
	same(t, "kept picture", images.byID["r.0.1"], txImage{mime: "image/png", data: "AA"})
	if got := parseClaudeChatLine(`{"type":"user", broken`); got != nil {
		t.Errorf("a broken line gave %v", got)
	}
}

func TestChatImagesAreBounded(t *testing.T) {
	var images txImages
	for i := range maxTxImages + 10 {
		images.keep(itoa(i), map[string]any{"source": map[string]any{"type": "base64", "data": "abcd"}})
	}
	if len(images.order) != maxTxImages || len(images.byID) != maxTxImages || images.bytes != 4*maxTxImages {
		t.Fatalf("kept %d/%d, %d bytes", len(images.order), len(images.byID), images.bytes)
	}
	if _, ok := images.byID["0"]; ok {
		t.Error("the oldest picture is still there")
	}
}

// ---- the tail ----

func TestChatTailReads(t *testing.T) {
	path := filepath.Join(t.TempDir(), "c.jsonl")
	st := newSessionTail(SessionInfo{})
	st.setFiles([]string{path})
	read := func() (string, bool) {
		items, reset := readNewChatItems(st)
		return chatTexts(items), reset
	}
	expect := func(what, want string, wantReset bool) {
		t.Helper()
		if got, reset := read(); got != want || reset != wantReset {
			t.Errorf("%s: %q reset %v, want %q reset %v", what, got, reset, want, wantReset)
		}
	}
	expect("no file yet", "", false)
	chatWrite(t, path, chatUser("1", "é one"))
	expect("first line", "é one", false)
	expect("nothing new", "", false)

	// A line in two writes, cut inside a character.
	b, _ := encodeJSON(chatUser("2", "é two"))
	at := bytes.Index(b, []byte("é")) + 1
	f, _ := os.OpenFile(path, os.O_APPEND|os.O_WRONLY, 0)
	_, _ = f.Write(b[:at])
	expect("half a line", "", false)
	_, _ = f.Write(append(b[at:], '\n'))
	f.Close()
	expect("the other half", "é two", false)
	same(t, "all items", chatTexts(st.items), "é one|é two")

	if err := os.Truncate(path, 0); err != nil {
		t.Fatal(err)
	}
	chatWrite(t, path, chatUser("3", "cut"))
	expect("a cut file", "cut", true)

	other := path + ".new"
	chatWrite(t, other, chatUser("4", "a new file that is longer than the old one"))
	if err := os.Rename(other, path); err != nil {
		t.Fatal(err)
	}
	expect("another file at the path", "a new file that is longer than the old one", true)
	same(t, "all items after a reset", len(st.items), 1)
}

func TestChatTailOfABigFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "big.jsonl")
	pad := strings.Repeat("x", 20_000)
	var lines []any
	for i := range 500 { // 10 MB, 400 items need more than the first 3 MB
		lines = append(lines, chatUser(itoa(i), itoa(i)+" "+pad))
	}
	chatWrite(t, path, lines...)
	st := newSessionTail(SessionInfo{})
	st.setFiles([]string{path})
	items, reset := readNewChatItems(st)
	if len(items) != chatResetItems || reset {
		t.Fatalf("%d items, reset %v", len(items), reset)
	}
	same(t, "first and last", []any{items[0]["id"], items[len(items)-1]["id"]}, []any{"100", "499"})
	chatWrite(t, path, chatUser("new", "next"))
	items, _ = readNewChatItems(st)
	same(t, "the line after it", chatTexts(items), "next")

	// Three pictures at once are more than the first read, and no reason to start again at the end of the file.
	chatWrite(t, path, chatUser("a", strings.Repeat("p", 2<<20)), chatUser("b", strings.Repeat("p", 2<<20)))
	items, reset = readNewChatItems(st)
	same(t, "a big step", []any{len(items), reset, len(st.items)}, []any{2, false, chatResetItems + 3})
}

// A subagent that works on is in the chat also when its call is older than the items that a link gets.
func TestLostSubagents(t *testing.T) {
	h := chatHub(t)
	ps := &ptySession{name: "s", gen: 1, window: "claude"}
	h.pty.sessions["s"] = ps
	feedAll(&ps.stream, `{"type":"system","subtype":"task_started","task_id":"a","tool_use_id":"old","description":"Old one","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"b","tool_use_id":"here","description":"In the chat","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"c","tool_use_id":"first","description":"Woken","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_notification","task_id":"c"}`,
		`{"type":"system","subtype":"task_started","task_id":"c","tool_use_id":"second","description":"Woken","task_type":"local_agent"}`)
	st := newSessionTail(SessionInfo{Name: "s"})
	st.name = "s"
	st.items = []Msg{{"kind": "tool", "id": "here"}}
	ids := func() (out []string) {
		for _, it := range h.chat.lostSubagents(st) {
			if it["kind"] == "tool" {
				out = append(out, jstr(it["id"])+" "+it["input"].(Msg).Str("description"))
			}
		}
		return out
	}
	same(t, "cards", ids(), []string{"old Old one", "second Woken"})
	feedAll(&ps.stream, `{"type":"system","subtype":"task_notification","task_id":"a"}`)
	same(t, "one ended", ids(), []string{"second Woken"})
}

func TestChatFollow(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.home, "c.jsonl")
	chatWrite(t, file, chatUser("1", "first"))
	a, b := chatDial(t, h), chatDial(t, h)
	chat := func(l *chatLink, text string) Msg {
		t.Helper()
		return l.wait("chat with "+text, func(m Msg) bool { return m["t"] == "chat" && strings.HasSuffix(wireTexts(m), text) })
	}
	// A link that follows before the session starts gets the chat too.
	a.send(Msg{"t": "follow", "session": "s"})
	a.wait("empty reset", func(m Msg) bool { return m["t"] == "chat" && m["reset"] == true && len(listOf(m["items"])) == 0 })
	info := chatSession(t, h, "s", "claude", file)
	same(t, "early link", chat(a, "first")["reset"], true)

	// The read for a late link must not take lines away from the others.
	for i := range 20 {
		text := fmt.Sprintf("line %d", i)
		chatWrite(t, file, chatUser(text, text))
		b.send(Msg{"t": "follow", "session": "s"})
		if m := chat(b, text); m["reset"] == true && !strings.HasPrefix(wireTexts(m), "first|") {
			t.Fatalf("the reset is not the whole chat: %s", wireTexts(m))
		}
		chat(a, text)
	}

	// Another transcript (a /clear): the links start again.
	next := filepath.Join(h.home, "next.jsonl")
	chatWrite(t, next, chatUser("n", "new chat"))
	h.updateSession("s", info.Gen, func(s *SessionInfo) bool { s.JSONLFile = next; return true })
	m := chat(a, "new chat")
	same(t, "switch", []any{m["reset"], wireTexts(m)}, []any{true, "new chat"})

	// A link shows one chat: after a follow of another one the first is quiet.
	a.send(Msg{"t": "follow", "session": "other"})
	a.wait("empty reset", func(m Msg) bool { return m["t"] == "chat" && m["session"] == "other" })
	chatWrite(t, next, chatUser("n2", "only b"))
	chat(b, "only b")
	h.chat.mu.Lock()
	st := h.chat.tails["s"]
	h.chat.mu.Unlock()
	st.mu.Lock()
	same(t, "followers", len(st.followers), 1)
	st.mu.Unlock()

	b.conn.Close()
	for end := time.Now().Add(3 * time.Second); ; time.Sleep(10 * time.Millisecond) {
		st.mu.Lock()
		n := len(st.followers)
		st.mu.Unlock()
		if n == 0 {
			break
		}
		if time.Now().After(end) {
			t.Fatal("a closed link still follows")
		}
	}
	h.chat.OnSessionKilled("s")
	if !st.dead() {
		t.Error("the reader of a closed chat still runs")
	}
}

func TestChatPiReadsItsSessionFile(t *testing.T) {
	h := chatHub(t)
	a := chatDial(t, h)
	info := chatSession(t, h, "p", "pi", "")
	say := func(id, at, role, text string) Msg {
		return Msg{"type": "message", "id": id, "timestamp": at, "message": Msg{"role": role, "content": []any{Msg{"type": "text", "text": text}}}}
	}
	id := "2026-01-02T10-00-00_ab.jsonl"
	chatWrite(t, filepath.Join(info.StatusFile+".pi", id), Msg{"type": "session", "cwd": "/x"},
		say("1", "2026-01-02T10:00:00Z", "user", "one"), say("2", "2026-01-02T10:00:09Z", "assistant", "three"))
	appendNoteJSONL(filepath.Join(h.home, ".local/share/mtty/pi-chat"), id, "/status", "ok")
	a.send(Msg{"t": "follow", "session": "p"})
	m := a.wait("the pi chat", func(m Msg) bool { return m["t"] == "chat" && len(listOf(m["items"])) > 0 })
	same(t, "chat with the notes after it", wireTexts(m), "one|three|/status|ok")
}

func TestChatMergeByTime(t *testing.T) {
	at := func(ts int64, s string) Msg { return Msg{"ts": ts, "text": s} }
	got := mergeByTime([]Msg{at(1, "a"), {"text": "none"}, at(5, "c")}, []Msg{at(3, "b"), at(9, "d")})
	same(t, "order", chatTexts(got), "a|none|b|c|d")
}

func TestChatStopAlerts(t *testing.T) {
	h := chatHub(t)
	a := chatDial(t, h)
	info := &SessionInfo{Name: "w", Window: "claude", Title: "My chat", Gen: 1, StatusFile: filepath.Join(h.cacheDir, "status", "w.claude.json")}
	events := info.StatusFile + ".events"
	// The events of a closed chat with this name are no turns of the new one.
	chatWrite(t, events, `{"hook_event_name":"Stop"}`)
	old := time.Now().Add(-time.Hour)
	_ = os.Chtimes(events, old, old)
	h.mu.Lock()
	h.sessions["w"] = info
	h.mu.Unlock()
	h.chat.OnSessionCreated(info)
	defer h.chat.OnSessionKilled("w")
	time.Sleep(300 * time.Millisecond)
	chatWrite(t, events, `{"hook_event_name":"PreToolUse","x":"Stop"}`, `{"hook_event_name":"Stop"}`)
	m := a.wait("alert", func(m Msg) bool { return m["t"] == "alert" })
	same(t, "alert", []any{m["session"], m["kind"], m["title"]}, []any{"w", "done", "My chat"})
	time.Sleep(300 * time.Millisecond)
	for {
		select {
		case m := <-a.in:
			if m["t"] == "alert" {
				t.Fatal("a second alert for one turn")
			}
			continue
		default:
		}
		break
	}
}

// ---- history ----

func TestChatEachLine(t *testing.T) {
	long := strings.Repeat("x", 200_000)
	huge := strings.Repeat("y", maxScanLineLen+1)
	var got []string
	eachLine(strings.NewReader("a\r\n\n"+long+"\n"+huge+"\nlast"), func(b []byte) bool {
		got = append(got, string(b))
		return true
	})
	if want := []string{"a", long, "last"}; !slices.Equal(got, want) {
		t.Fatalf("%d lines", len(got))
	}
}

func TestChatHistory(t *testing.T) {
	h := chatHub(t)
	projects := filepath.Join(h.home, ".claude", "projects", "-root-projects-x")
	_ = os.MkdirAll(filepath.Join(h.home, "projects", "X"), 0o755)
	at := time.Now()
	file := func(path string, lines ...any) {
		t.Helper()
		chatWrite(t, path, lines...)
		at = at.Add(-time.Minute)
		_ = os.Chtimes(path, at, at)
	}
	file(filepath.Join(projects, "c1.jsonl"), chatUser("1", `say "hi" to the gradle build`), Msg{"type": "ai-title", "aiTitle": "Gradle fix"})
	file(filepath.Join(projects, "c1", "subagents", "agent-1.jsonl"), chatUser("1", "sub"))
	script := chatUser("1", "a script run")
	script["entrypoint"] = "sdk-cli"
	file(filepath.Join(projects, "c2.jsonl"), script)
	file(filepath.Join(projects, "c3.jsonl"), chatUser("1", "login please"),
		Msg{"type": "assistant", "isApiErrorMessage": true, "message": Msg{"model": "<synthetic>", "content": []any{Msg{"type": "text", "text": "Not logged in"}}}})
	file(filepath.Join(h.home, ".local/share/mtty/pi-history/a_b.jsonl"), Msg{"type": "session", "cwd": "/w"}, Msg{"type": "message", "message": Msg{"role": "user", "content": "ask pi"}})
	file(filepath.Join(h.home, ".local/share/mtty/grok-chat/g1.jsonl"), chatUser("1", "ask grok"))

	list := h.buildHistory(historyMax)
	var got []string
	for _, m := range list {
		got = append(got, fmt.Sprint(m["harness"], ":", m["id"], ":", m["title"], ":", m["project"], ":", m["failed"]))
	}
	same(t, "history", got, []string{
		"claude:c1:Gradle fix:X:<nil>", "claude:c3:login please:X:Not logged in", "pi:a_b.jsonl:ask pi:<nil>:<nil>", "grok:g1:ask grok:X:<nil>",
	})

	l := chatDial(t, h)
	for _, q := range []string{`"HI"`, "the GRADLE"} {
		m := l.ask(Msg{"t": "history-search", "q": q}, "history-search")
		hits := listOf(m["list"])
		if m["q"] != q || len(hits) != 1 || mapOf(hits[0])["id"] != "c1" || mapOf(hits[0])["snippet"] != `say "hi" to the gradle build` {
			t.Errorf("search %s: %v", q, m)
		}
	}
	m := l.ask(Msg{"t": "history-peek", "harness": "grok", "id": "g1"}, "history-peek")
	same(t, "peek", m["messages"], []any{map[string]any{"role": "user", "text": "ask grok"}})
}

func TestChatContainsFold(t *testing.T) {
	for _, c := range []struct {
		s, q string
		want bool
	}{{"Ünïcode FastRoot here", "fastroot", true}, {"fast root", "fastroot", false}, {"ab", "abc", false}, {"xXxab", "xab", true}, {"FFFfa", "fa", true}} {
		if containsFold([]byte(c.s), []byte(c.q)) != c.want {
			t.Errorf("%q in %q is not %v", c.q, c.s, c.want)
		}
	}
}

func TestChatDatabases(t *testing.T) {
	h := chatHub(t)
	exec := func(path string, q ...string) {
		t.Helper()
		_ = os.MkdirAll(filepath.Dir(path), 0o755)
		db, err := sql.Open("sqlite", path)
		if err != nil {
			t.Fatal(err)
		}
		defer db.Close()
		for _, s := range q {
			if _, err := db.Exec(s); err != nil {
				t.Fatalf("%s: %v", s, err)
			}
		}
	}
	now := time.Now().UnixMilli()
	oc := filepath.Join(h.home, ".local/share/opencode/opencode.db")
	exec(oc,
		"CREATE TABLE session_v2 (id TEXT, directory TEXT, title TEXT, parent_id TEXT, time_archived INTEGER, time_updated INTEGER, time_created INTEGER)",
		"CREATE TABLE session_message (id TEXT, session_id TEXT, type TEXT, data TEXT, seq INTEGER, time_created INTEGER)",
		"CREATE TABLE session_part (message_id TEXT, session_id TEXT, data TEXT, ordinal INTEGER)",
		fmt.Sprintf("INSERT INTO session_v2 VALUES ('ses_1', '/w', 'OC chat', NULL, NULL, %d, %d)", now, now),
		fmt.Sprintf(`INSERT INTO session_message VALUES ('m1', 'ses_1', 'user', '{"text":"look at 100%% of it"}', 1, %d)`, now),
		fmt.Sprintf(`INSERT INTO session_message VALUES ('m2', 'ses_1', 'assistant', '{"modelID":"q","cost":0.5,"tokens":{"input":3,"output":4,"cache":{"read":5,"write":6}}}', 2, %d)`, now),
		`INSERT INTO session_part VALUES ('m2', 'ses_1', '{"type":"text","text":"done"}', 1)`,
	)
	exec(filepath.Join(h.home, ".hermes/state.db"),
		"CREATE TABLE sessions (id TEXT, cwd TEXT, title TEXT, created_source TEXT, message_count INTEGER, started_at REAL, last_activity_at REAL, ended_at REAL, parent_session_id TEXT, source TEXT)",
		"CREATE TABLE messages (id INTEGER PRIMARY KEY, session_id TEXT, role TEXT, content TEXT, active INTEGER, timestamp REAL, tool_calls TEXT)",
		"INSERT INTO sessions VALUES ('h1', '/w', NULL, 'acp', 2, 10, 20, NULL, NULL, 'cli')",
		"INSERT INTO sessions VALUES ('kid', '/w', NULL, 'x', 1, 15, 15, 16, 'h1', 'subagent')",
		"INSERT INTO messages VALUES (1, 'h1', 'user', 'hermes question', 1, 11, NULL)",
		`INSERT INTO messages VALUES (2, 'h1', 'assistant', '', 1, 14, '[{"id":"call_1","function":{"arguments":"{\"description\":\"Count\"}"}}]')`,
		"INSERT INTO messages VALUES (3, 'kid', 'assistant', 'counted', 1, 15, NULL)",
	)
	var got []string
	for _, m := range h.buildHistory(historyMax) {
		got = append(got, fmt.Sprint(m["harness"], ":", m["title"], ":", m["modified"]))
	}
	same(t, "history", got, []string{fmt.Sprint("opencode:OC chat:", now), "hermes:hermes question:20000"})
	hits, _ := h.searchHistory("100%", nil)
	if len(hits) != 1 || hits[0]["id"] != "ses_1" {
		t.Errorf("search: %v", hits)
	}
	if hits, _ := h.searchHistory("0_o", nil); len(hits) != 0 {
		t.Errorf("_ is a wildcard: %v", hits)
	}
	same(t, "peek", h.cePeekOpenCode("ses_1"), []cePeekMsg{{"user", "look at 100% of it"}, {"assistant", "done"}})
	sub := h.ceHermesSubagent("call_1")
	same(t, "subagent", []any{sub["found"], sub["done"], sub["title"], len(sub["items"].([]any))}, []any{true, true, "Count", 1})
	days := h.buildUsageHistory(1)["days"].([]Msg)
	same(t, "usage", *days[0]["agents"].(usageMap)["opencode"], usageTotals{Input: 3, Output: 4, CacheRead: 5, CacheWrite: 6, Cost: 0.5, Turns: 1, Unpriced: 13})

	// The connection stays open, and a database that was made again is read anew.
	a, _ := h.openCodeDB()
	if b, _ := h.openCodeDB(); a != b {
		t.Error("each read opens the database again")
	}
	_ = os.Rename(oc, oc+".old")
	exec(oc, "CREATE TABLE session (id TEXT, directory TEXT, title TEXT, parent_id TEXT, time_archived INTEGER, time_updated INTEGER, time_created INTEGER)",
		"INSERT INTO session VALUES ('ses_2', '/w', 'Second', NULL, NULL, 5, 5)")
	if l := h.scanOpenCodeHistory(); len(l) != 1 || l[0].title != "Second" {
		t.Errorf("the new database: %v", l)
	}
}

func TestChatUsageDedupe(t *testing.T) {
	h := chatHub(t)
	now := time.Now()
	stamp := now.UTC().Format(time.RFC3339)
	reply := func(id string, out int) Msg {
		return Msg{"type": "assistant", "cwd": "/w", "timestamp": stamp, "message": Msg{"id": id, "model": "opus", "usage": Msg{"input_tokens": 1, "output_tokens": out, "cache_read_input_tokens": 10}}}
	}
	file := filepath.Join(h.home, ".claude/projects/-w/c.jsonl")
	chatWrite(t, file, reply("m1", 5), reply("m1", 5), reply("m2", 7))
	chatWrite(t, filepath.Join(h.home, ".claude/projects/-w/c/subagents/agent-1.jsonl"), reply("s1", 100))
	tokens := func(total int) Msg {
		return Msg{"type": "event_msg", "timestamp": stamp, "payload": Msg{"type": "token_count", "info": Msg{"total_token_usage": Msg{"total_tokens": total}, "last_token_usage": Msg{"input_tokens": 100, "cached_input_tokens": 60, "output_tokens": 10}}}}
	}
	chatWrite(t, filepath.Join(h.home, ".codex/sessions/2026/01/02/rollout-x-11111111-2222-3333-4444-555555555555.jsonl"),
		Msg{"type": "turn_context", "payload": Msg{"model": "gpt", "cwd": "/c"}}, tokens(110), tokens(110), tokens(220))
	chatWrite(t, filepath.Join(h.home, ".local/share/mtty/pi-history/p.jsonl"), Msg{"type": "session", "cwd": "/p"},
		Msg{"type": "message", "timestamp": stamp, "message": Msg{"role": "assistant", "model": "m", "usage": Msg{"input": 3, "output": 4, "cost": Msg{"total": 0.25}}}})

	usage := func() (Msg, usageMap) {
		r := h.buildUsageHistory(2)
		days := r["days"].([]Msg)
		same(t, "days", []any{len(days), days[1]["day"]}, []any{2, now.Format("2006-01-02")})
		return r, days[1]["agents"].(usageMap)
	}
	r, agents := usage()
	same(t, "claude", *agents["claude"], usageTotals{Input: 3, Output: 112, CacheRead: 30, Turns: 3, Unpriced: 115})
	same(t, "codex", *agents["codex"], usageTotals{Input: 80, Output: 20, CacheRead: 120, Turns: 2, Unpriced: 100})
	same(t, "pi", *agents["pi"], usageTotals{Input: 3, Output: 4, Cost: 0.25, Turns: 1, Unpriced: 7})
	same(t, "projects", *r["projects"].(usageMap)["/c"], *agents["codex"])
	same(t, "hours", r["hours"].(usageMap)[itoa(now.Hour())] != nil, true)

	// A second scan counts nothing twice. It reads on: a block of the last reply, half a line, then its other half.
	chatWrite(t, file, reply("m2", 7), reply("m3", 1))
	b, _ := encodeJSON(reply("m4", 1000))
	f, _ := os.OpenFile(file, os.O_APPEND|os.O_WRONLY, 0)
	defer f.Close()
	_, _ = f.Write(b[:40])
	_, agents = usage()
	same(t, "claude after more lines", agents["claude"].Output, int64(113))
	_, _ = f.Write(append(b[40:], '\n'))
	_, agents = usage()
	same(t, "claude after the whole line", agents["claude"].Output, int64(1113))
}

// ---- chat extras ----

func TestChatAnswerOf(t *testing.T) {
	rule := map[string]any{"type": "addRules"}
	req := map[string]any{"tool_name": "Bash", "input": map[string]any{"command": "ls"}, "permission_suggestions": []any{rule}}
	in := req["input"]
	for _, c := range []struct {
		name string
		req  map[string]any
		m    Msg
		want Msg
	}{
		{"yes", req, Msg{"index": 0.0}, Msg{"behavior": "allow", "updatedInput": in}},
		{"always", req, Msg{"index": 1.0}, Msg{"behavior": "allow", "updatedInput": in, "updatedPermissions": []any{rule}}},
		{"no", req, Msg{"index": 2.0}, Msg{"behavior": "deny", "message": "The user refused this action"}},
		{"gone request, no", nil, Msg{"index": 1.0}, Msg{"behavior": "deny", "message": "The user refused this action"}},
		{"closed", req, Msg{"index": -1.0}, Msg{"behavior": "deny", "message": "The user closed the questions without an answer"}},
		{"form", map[string]any{"tool_name": "AskUserQuestion", "input": map[string]any{"questions": "q"}}, Msg{"index": -1.0, "answers": map[string]any{"a": "b"}},
			Msg{"behavior": "allow", "updatedInput": map[string]any{"questions": "q", "answers": map[string]any{"a": "b"}}}},
	} {
		got, err := ceAnswerOf(c.req, c.m)
		if err != nil {
			t.Errorf("%s: %v", c.name, err)
		}
		same(t, c.name, got, c.want)
	}
	if _, err := ceAnswerOf(req, Msg{"index": 3.0}); err == nil {
		t.Error("an option that is not there was taken")
	}
}

func TestChatAnswerReachesTheAgent(t *testing.T) {
	h := chatHub(t)
	got := filepath.Join(h.home, "stdin")
	bin := filepath.Join(h.home, ".local", "bin", "claude")
	_ = os.MkdirAll(filepath.Dir(bin), 0o755)
	request := func(id, cmd string) string {
		return `{"type":"control_request","request_id":"` + id + `","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"` + cmd + `"},"permission_suggestions":[{"type":"addRules","rules":[{"toolName":"Bash","ruleContent":"ls:*"}]}]}}`
	}
	writeText(t, filepath.Join(h.claudeDir("claude"), "cache/model-catalog/a-cc.json"), `{"catalog":{"config":{"models":[{"id":"claude-opus-5-5","name":"Opus","runtime":{"effort_levels":["low"]}}]}}}`)
	script := "#!/bin/sh\nprintf '%s\\n' '" + `{"type":"system","subtype":"init","model":"claude-opus-5-5"}` + "' '" + request("r0", "old") + `' '{"type":"result"}' '` + request("r1", "ls") + "'\nexec cat > " + got + "\n"
	if err := os.WriteFile(bin, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	l := chatDial(t, h)
	name := l.ask(Msg{"t": "new", "name": "q", "cwd": h.home, "harness": "claude", "headless": true}, "created").Str("session")
	defer h.killSession(name)
	var card Msg
	for end := time.Now().Add(5 * time.Second); card == nil || card["id"] != "r1"; time.Sleep(10 * time.Millisecond) {
		if card = h.permissionPrompt(name); (card == nil || card["id"] != "r1") && time.Now().After(end) {
			t.Fatalf("no r1 permission card (got %v)", card)
		}
	}
	same(t, "card", []any{card["id"], card["question"], card["detail"], card["options"]},
		[]any{"r1", "Allow Bash?", "ls", []string{"Yes", "Yes, always allow Bash(ls:*)", "No"}})
	l.send(Msg{"t": "answer", "session": name, "index": 1, "id": "r1"})
	l.send(Msg{"t": "answer", "session": name, "index": 0, "id": "r1"}) // a second tap changes nothing
	l.ask(Msg{"t": "effort", "session": name, "level": "nope"}, "error")
	l.ask(Msg{"t": "effort", "session": name, "level": "low; ls"}, "error")
	l.send(Msg{"t": "effort", "session": name, "level": "low"})
	var lines []string
	for end := time.Now().Add(5 * time.Second); len(lines) < 2; time.Sleep(10 * time.Millisecond) {
		b, _ := os.ReadFile(got)
		lines = strings.Split(strings.TrimSpace(string(b)), "\n")
		if time.Now().After(end) {
			t.Fatalf("the agent read %q", lines)
		}
	}
	var answer, effort map[string]any
	_ = json.Unmarshal([]byte(lines[0]), &answer)
	_ = json.Unmarshal([]byte(lines[1]), &effort)
	resp := mapOf(answer["response"])
	out := mapOf(resp["response"])
	same(t, "answer", []any{answer["type"], resp["request_id"], out["behavior"], len(listOf(out["updatedPermissions"])), out["updatedInput"]},
		[]any{"control_response", "r1", "allow", 1, map[string]any{"command": "ls"}})
	same(t, "effort", mapOf(effort["message"])["content"], "/effort low")
	if h.permissionPrompt(name) != nil {
		t.Error("the answered card is still open")
	}
}

func TestChatSwitchAccount(t *testing.T) {
	h := chatHub(t)
	bin := filepath.Join(h.home, ".local", "bin", "claude")
	_ = os.MkdirAll(filepath.Dir(bin), 0o755)
	if err := os.WriteFile(bin, []byte("#!/bin/sh\nexec cat\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	chatWrite(t, h.claudeAccountsPath(), Msg{"accounts": []any{Msg{"id": "two", "name": "Two", "dir": "$HOME/.claude-two"}}})
	chat := claudeTranscriptPath(h.home, h.home, "chat1")
	chatWrite(t, chat, chatUser("1", "hello"))
	name, err := h.newSession(Msg{"name": "s", "cwd": h.home, "harness": "claude", "headless": true, "resume": "chat1"})
	if err != nil {
		t.Fatal(err)
	}
	defer h.killSession(name)
	gen := h.sessionByName(name).Gen
	h.updateSession(name, gen, func(s *SessionInfo) bool { s.JSONLFile, s.Busy = chat, true; return true })
	if err := h.switchAccount(name, "claude_two"); err == nil {
		t.Error("a busy chat switched")
	}
	h.updateSession(name, gen, func(s *SessionInfo) bool { s.Busy = false; return true })
	if err := h.switchAccount(name, "claude_nobody"); err == nil {
		t.Error("switched to an account that is not there")
	}
	if err := h.switchAccount(name, "claude_two"); err != nil {
		t.Fatal(err)
	}
	s := h.sessionByName(name)
	if s == nil || s.Window != "claude_two" || s.Gen == gen {
		t.Fatalf("the session did not start again: %+v", s)
	}
	same(t, "the chat came along", chatTexts(transcriptItems(t, claudeTranscriptIn(h.claudeDir("claude_two"), h.home, "chat1"))), "hello")
}

func TestChatExtraHandlers(t *testing.T) {
	h := chatHub(t)
	l := chatDial(t, h)

	m := l.ask(Msg{"t": "chat-prefs"}, "chat-prefs")
	same(t, "default prefs", []any{m["checkpoints"], m["stepLimit"], m["guard"]}, []any{true, 0.0, false})
	l.ask(Msg{"t": "chat-prefs", "checkpoints": false, "stepLimit": 7}, "chat-prefs")
	m = l.ask(Msg{"t": "chat-prefs"}, "chat-prefs")
	same(t, "kept prefs", []any{m["checkpoints"], m["stepLimit"], m["guard"]}, []any{false, 7.0, false})

	chatWrite(t, filepath.Join(h.configDir, "queue.json"), Msg{"s": []any{Msg{"id": "1", "text": "a"}, Msg{"id": "2", "text": "b", "sending": true}}})
	h.queue.load(h) // the second one was in the write when mttyd stopped
	h.queue.change("s", func(l []Msg) []Msg { l[1]["sending"] = true; return l })
	l.send(Msg{"t": "unqueue", "session": "s", "id": "1"})
	same(t, "taken", l.wait("unqueued", func(m Msg) bool { return m["t"] == "unqueued" })["ok"], true)
	q := l.wait("queue", func(m Msg) bool { return m["t"] == "queue" })
	same(t, "queue", len(listOf(q["list"])), 0)
	same(t, "in the write", l.ask(Msg{"t": "unqueue", "session": "s", "id": "2"}, "unqueued")["ok"], false)

	up := l.ask(Msg{"t": "upload", "name": "../a b.png", "data": "aGk=", "to": "x"}, "uploaded")
	path := up.Str("path")
	if !strings.HasPrefix(path, ceAttachDir()+"/") || !strings.HasSuffix(path, "-a_b.png") || up["to"] != "x" {
		t.Errorf("upload: %v", up)
	}
	img := l.ask(Msg{"t": "image", "src": path}, "image")
	same(t, "image", []any{img["mime"], img["data"]}, []any{"image/png", "aGk="})
	same(t, "unchanged", l.ask(Msg{"t": "image", "src": path, "mtime": img["mtime"]}, "image")["unchanged"], true)
	if m := l.ask(Msg{"t": "image", "src": "/etc/passwd"}, "image"); m["data"] != nil || m["error"] == nil {
		t.Errorf("no image: %v", m)
	}

	// A picture of the transcript.
	file := filepath.Join(h.home, "c.jsonl")
	chatWrite(t, file, Msg{"type": "user", "uuid": "u", "message": Msg{"content": []any{Msg{"type": "image", "source": Msg{"type": "base64", "media_type": "image/gif", "data": "R0k="}}}}})
	chatSession(t, h, "s", "claude", file)
	l.send(Msg{"t": "follow", "session": "s"})
	l.wait("chat", func(m Msg) bool { return m["t"] == "chat" && len(listOf(m["items"])) == 1 })
	img = l.ask(Msg{"t": "image", "session": "s", "src": "tx:u.0"}, "image")
	same(t, "transcript image", []any{img["mime"], img["data"]}, []any{"image/gif", "R0k="})

	// The limits of Codex by window size, and a refresh that does not empty the page.
	id := "11111111-2222-3333-4444-555555555555"
	soon := time.Now().Add(time.Hour).Unix()
	chatWrite(t, filepath.Join(h.home, ".codex/sessions/2026/01/02/rollout-x-"+id+".jsonl"), Msg{"type": "event_msg", "payload": Msg{"type": "token_count",
		"info":        Msg{"model_context_window": 1000, "last_token_usage": Msg{"total_tokens": 90}},
		"rate_limits": Msg{"primary": Msg{"used_percent": 12.5, "window_minutes": 300, "resets_at": soon}, "secondary": Msg{"used_percent": 5, "window_minutes": 43200, "resets_at": 300}}}})
	for _, ask := range []string{"usage-all", "usage-refresh"} {
		rows := listOf(l.ask(Msg{"t": ask}, "usage-all")["list"])
		codex := mapOf(rows[len(rows)-1])
		same(t, ask, []any{codex["harness"], codex["fiveHour"], codex["sevenDay"], codex["windows"]}, []any{"codex",
			map[string]any{"used_percentage": 12.5, "resets_at": float64(soon)}, nil, []any{map[string]any{"label": "30 days", "used_percentage": 0.0, "resets_at": nil}}})
	}
	same(t, "a Codex chat shows them too", h.withPlan("codex", Msg{"fiveHour": nil}, 0).(Msg)["fiveHour"] != nil, true)
	same(t, "an agent with no limits", h.withPlan("pi", Msg{"fiveHour": nil}, 0).(Msg)["fiveHour"], nil)
	size := l.ask(Msg{"t": "chat-size", "harness": "codex", "id": id}, "chat-size")
	same(t, "chat size", []any{size["tokens"], size["exact"], size["window"]}, []any{90.0, true, 1000.0})
}

func TestChatClaudeSubagent(t *testing.T) {
	h := chatHub(t)
	chat := filepath.Join(h.home, "chat.jsonl")
	chatWrite(t, chat, chatUser("1", "go"))
	dir := filepath.Join(h.home, "chat", "subagents")
	chatWrite(t, filepath.Join(dir, "agent-a.meta.json"), Msg{"toolUseId": "t1", "description": "Look around", "agentType": "Explore"})
	step := chatUser("s", "find it")
	step["isSidechain"] = true
	chatWrite(t, filepath.Join(dir, "agent-a.jsonl"), step)
	sess := SessionInfo{Window: "claude", JSONLFile: chat}
	r := h.ceClaudeSubagent(sess, "t1")
	same(t, "running", []any{r["found"], r["done"], r["title"], chatTexts(r["items"].([]Msg))}, []any{true, false, "Look around", "find it"})
	chatWrite(t, chat, Msg{"type": "queue-operation", "content": "<task-notification><tool-use-id>t1</tool-use-id><status>completed</status></task-notification>"})
	same(t, "ended", h.ceClaudeSubagent(sess, "t1")["done"], true)
	same(t, "unknown", h.ceClaudeSubagent(sess, "t2")["found"], false)
}

// The card of a subagent takes the model and the effort of its transcript, not the alias of the call.
func TestChatHelperFacts(t *testing.T) {
	dir := t.TempDir()
	chatWrite(t, filepath.Join(dir, "agent-a.meta.json"), Msg{"toolUseId": "t1", "model": "opus"})
	card := Msg{"kind": "tool", "id": "t1", "subagent": true, "model": "opus"}
	items := []Msg{card}
	var f helperFacts
	same(t, "no reply yet", len(f.apply(dir, items)), 0)
	chatWrite(t, filepath.Join(dir, "agent-a.jsonl"), Msg{"type": "assistant", "effort": "medium", "message": Msg{"model": "claude-opus-5-6", "usage": Msg{}}})
	changed := f.apply(dir, items)
	same(t, "facts", []any{len(changed), items[0]["model"], items[0]["effort"], card["model"]}, []any{1, "claude-opus-5-6", "medium", "opus"})
	same(t, "once", len(f.apply(dir, items)), 0)
	woke := []Msg{{"kind": "tool", "id": "t2"}, {"kind": "result", "tool": "t2", "subagent": true, "text": `{"resumedAgentId":"b"}`}}
	chatWrite(t, filepath.Join(dir, "agent-b.jsonl"), Msg{"type": "assistant", "effort": "low", "message": Msg{"model": "claude-haiku-5-5", "usage": Msg{}}})
	f.apply(dir, woke)
	same(t, "resumed", []any{woke[0]["model"], woke[0]["effort"]}, []any{"claude-haiku-5-5", "low"})
}

func TestChatCodexSubagent(t *testing.T) {
	h := chatHub(t)
	const parent, child = "0199aaaa-0000-0000-0000-000000000001", "0199aaaa-0000-0000-0000-000000000002"
	dir := filepath.Join(h.home, ".codex", "sessions", "2026", "12", "26")
	item := func(p Msg) Msg {
		return Msg{"type": "response_item", "timestamp": "2026-12-26T10:00:00Z", "payload": p}
	}
	event := func(typ string) Msg { return Msg{"type": "event_msg", "payload": Msg{"type": typ}} }
	file := filepath.Join(dir, "rollout-2026-12-26T10-00-00-"+parent+".jsonl")
	chatWrite(t, file, item(Msg{"type": "function_call", "name": "multi_agent.spawn_agent", "call_id": "c1", "arguments": `{"message":"look"}`}))
	chatSession(t, h, "s", "codex", filepath.Join(h.home, "x", parent+".jsonl"))
	l := chatDial(t, h)
	ask := func(tool string) Msg { return l.ask(Msg{"t": "subagent", "session": "s", "tool": tool}, "subagent") }
	r := ask("c1")
	same(t, "it starts", []any{r["found"], r["done"]}, []any{false, false})

	chatWrite(t, file, item(Msg{"type": "function_call_output", "call_id": "c1", "output": `{"agent_id":"` + child + `","nickname":"Ada"}`}),
		item(Msg{"type": "function_call_output", "call_id": "bad", "output": `{"agent_id":"../x"}`}))
	steps := filepath.Join(dir, "rollout-2026-12-26T10-00-01-"+child+".jsonl")
	chatWrite(t, steps, event("task_started"),
		item(Msg{"type": "message", "id": "m0", "role": "user", "content": []any{Msg{"text": "<environment_context>x"}}}),
		item(Msg{"type": "message", "id": "m1", "role": "user", "content": []any{Msg{"text": "look"}}}),
		item(Msg{"type": "reasoning", "id": "r1", "summary": []any{Msg{"text": "hm"}}}),
		item(Msg{"type": "function_call", "name": "shell", "call_id": "a", "arguments": `{"command":["bash","-lc","ls -a"]}`}),
		item(Msg{"type": "function_call_output", "call_id": "a", "output": `{"output":"file","metadata":{}}`}),
		item(Msg{"type": "custom_tool_call", "name": "apply_patch", "call_id": "b", "input": "*** Begin Patch\n*** Update File: a.go\n-old\n+new\n*** End Patch"}),
		item(Msg{"type": "function_call_output", "call_id": "b", "output": `{"content":"a file with JSON"}`}),
		item(Msg{"type": "message", "id": "m2", "role": "assistant", "content": []any{Msg{"text": "done"}}}))
	r = ask("c1")
	same(t, "it works", []any{r["found"], r["done"], r["title"], r["harness"]}, []any{true, false, "Ada", "codex"})
	same(t, "texts", wireTexts(r), `look|hm||file||{"content":"a file with JSON"}|done`)
	items := listOf(r["items"])
	same(t, "command", mapOf(mapOf(items[2])["input"])["command"], "ls -a")
	same(t, "patch", mapOf(items[4])["input"], map[string]any{"file_path": "a.go", "old_string": "old", "new_string": "new"})
	chatWrite(t, steps, event("task_complete"))
	same(t, "it ended", ask("c1")["done"], true)
	same(t, "a path as the id", ask("bad")["found"], false)
}

func TestChatPiSubagent(t *testing.T) {
	h := chatHub(t)
	info := chatSession(t, h, "s", "pi", "")
	chat := filepath.Join(info.StatusFile+".pi", "chat.jsonl")
	line := func(m Msg) Msg { return Msg{"type": "message", "id": "e", "message": m} }
	result := func(status string) Msg {
		return line(Msg{"role": "toolResult", "toolCallId": "t1", "details": Msg{"progress": []any{Msg{"id": "One", "status": status}, Msg{"id": "../x"}}}})
	}
	chatWrite(t, chat, line(Msg{"role": "assistant", "content": []any{Msg{"type": "toolCall", "id": "t1", "name": "task", "arguments": Msg{"i": "Look around"}}}}), result("running"))
	chatWrite(t, filepath.Join(filepath.Dir(chat), "chat", "One.jsonl"), line(Msg{"role": "user", "content": "find it"}), line(Msg{"role": "assistant", "content": "found"}))
	l := chatDial(t, h)
	ask := func(tool string) Msg { return l.ask(Msg{"t": "subagent", "session": "s", "tool": tool}, "subagent") }
	r := ask("t1")
	same(t, "running", []any{r["found"], r["done"], r["title"], r["harness"], wireTexts(r)}, []any{true, false, "Look around", "pi", "find it|found"})
	chatWrite(t, chat, result("completed"))
	same(t, "ended", ask("t1")["done"], true)
	same(t, "unknown", ask("t2")["found"], false)
}

// ---- Stop ----

func chatProgram(t *testing.T, h *Hub, name, script string) *ptySession {
	t.Helper()
	info := h.reserveSession(SessionInfo{Name: name, Path: h.home, Window: "claude", Headless: true, Ready: true})
	if err := h.pty.StartHeadless(info, exec.Command("sh", "-c", script), ""); err != nil {
		t.Fatal(err)
	}
	ps := h.pty.get(name)
	t.Cleanup(func() { killGroup(ps.cmd.Process.Pid, 0) })
	for end := time.Now().Add(5 * time.Second); !ps.busy.Load(); time.Sleep(5 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("the program does not work")
		}
	}
	return ps
}

func TestChatStopEndsAWedgedProgram(t *testing.T) {
	h := chatHub(t)
	l := chatDial(t, h)
	// It ignores the interrupt and SIGTERM: only SIGKILL ends it.
	ps := chatProgram(t, h, "wedged", `trap '' TERM INT; echo '{"type":"assistant"}'; while :; do sleep 0.1; done`)
	start := time.Now()
	h.chat.confirmStop(ps, ps.stream.busyTurn(), 300*time.Millisecond)
	if took := time.Since(start); took < 300*time.Millisecond+stopTermWait {
		t.Errorf("SIGKILL came after %v: no time for the interrupt or for SIGTERM", took)
	}
	select {
	case <-ps.exited:
	case <-time.After(3 * time.Second):
		t.Fatal("the program lives on")
	}
	same(t, "signal", ps.cmd.ProcessState.Sys().(syscall.WaitStatus).Signal(), syscall.SIGKILL)
	same(t, "the app hears it", l.wait("error", func(m Msg) bool { return m["t"] == "error" })["session"], "wedged")
}

func TestChatStopLetsAGoodProgramLive(t *testing.T) {
	h := chatHub(t)
	// The interrupt ends the turn, and the program goes on.
	ps := chatProgram(t, h, "good", `echo '{"type":"assistant"}'; read -r line; echo '{"type":"result"}'; echo "$line" >&2; exec sleep 30`)
	if !h.chat.StopTurn("good") {
		t.Fatal("no interrupt went out")
	}
	h.chat.confirmStop(ps, ps.stream.busyTurn(), 5*time.Second) // returns at the end of the turn
	select {
	case <-ps.exited:
		t.Error("the program is gone")
	default:
	}
	same(t, "busy", ps.busy.Load(), false)
	for end := time.Now().Add(3 * time.Second); ; time.Sleep(10 * time.Millisecond) {
		if out, _ := h.pty.ScreenText("good"); strings.Contains(out, `"interrupt"`) {
			break
		}
		if time.Now().After(end) {
			t.Fatal("the program got no interrupt")
		}
	}
	same(t, "no such chat", h.chat.StopTurn("none"), false)
}

func TestCLIVersionText(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "bin")
	same(t, "no file", versionText("", dir), "unknown")
	chatWrite(t, filepath.Join(root, "VERSION"), "1.2.3")
	_ = os.MkdirAll(dir, 0o755)
	same(t, "the folder above", versionText("", dir), "1.2.3")
	chatWrite(t, filepath.Join(dir, "VERSION"), "1.2.4")
	same(t, "beside the program", versionText("", dir), "1.2.4")
	same(t, "set by the build", versionText("9.9.9\n", dir), "9.9.9")
	repo, err := os.ReadFile("../VERSION")
	if err != nil {
		t.Fatal(err)
	}
	wd, _ := os.Getwd()
	same(t, "a build in the repo", versionText("", wd), strings.TrimSpace(string(repo)))
}

func TestChatInstallLogKeepsCharacters(t *testing.T) {
	l := apOutputLog{max: 3}
	text := []byte("10%\r✓ done\nnext é")
	for _, b := range text { // every chunk is one byte
		l.push([]byte{b})
	}
	same(t, "lines", l.lines(), []string{"✓ done", "next é"})
}

func TestChatProgramWithAChildThatStays(t *testing.T) {
	start := time.Now()
	out, _, ok := apRunOut(10*time.Second, "sh", "-c", "echo hi; sleep 30 &")
	if !ok || out != "hi\n" || time.Since(start) > 6*time.Second {
		t.Errorf("%q %v after %v", out, ok, time.Since(start))
	}
}

// ---- bridges ----

func TestChatLineFraming(t *testing.T) {
	text := "{\"a\":1}\r\n\n{\"b\":\"é\u2028x\"}\nrest"
	want := []string{`{"a":1}`, "{\"b\":\"é\u2028x\"}"}
	for size := 1; size <= len(text); size++ {
		var lf lfSplitter
		var got []string
		for i := 0; i < len(text); i += size {
			got = append(got, lf.feed([]byte(text[i:min(i+size, len(text))]))...)
		}
		if !slices.Equal(got, want) || string(lf.buf) != "rest" {
			t.Fatalf("chunks of %d: %q, rest %q", size, got, lf.buf)
		}
	}
	same(t, "type first", string(streamLine(map[string]any{"a": "<b>", "type": "result"})), "{\"type\":\"result\",\"a\":\"<b>\"}\n")
	same(t, "numbers", []string{jstr(1e6), jstr(1.5), jstr(nil), jstr(map[string]any{"a": 1.0})}, []string{"1000000", "1.5", "", `{"a":1}`})
}

func TestChatACPTools(t *testing.T) {
	for _, c := range []struct {
		name string
		call map[string]any
		want acpTool
	}{
		{"command", map[string]any{"kind": "execute", "title": "ls", "rawInput": map[string]any{"command": "ls -l"}}, acpTool{"Bash", map[string]any{"command": "ls -l"}}},
		{"diff", map[string]any{"kind": "edit", "content": []any{map[string]any{"type": "diff", "path": "a", "oldText": "x", "newText": "y"}}}, acpTool{"Edit", map[string]any{"file_path": "a", "old_string": "x", "new_string": "y"}}},
		{"new file", map[string]any{"kind": "edit", "content": []any{map[string]any{"type": "diff", "path": "a", "newText": "y"}}}, acpTool{"Write", map[string]any{"file_path": "a", "content": "y"}}},
		{"deepseek", map[string]any{"kind": "other", "title": "read", "rawInput": map[string]any{"path": "a"}}, acpTool{"Read", map[string]any{"path": "a", "file_path": "a"}}},
		{"hermes subagent", map[string]any{"kind": "execute", "title": "delegate_task: 1 tasks: x"}, acpTool{"Task", map[string]any{"description": "1 tasks: x"}}},
	} {
		same(t, c.name, acpToolOf(c.call), c.want)
	}
	opt := func(kinds ...string) (out []map[string]any) {
		for _, k := range kinds {
			out = append(out, map[string]any{"kind": k, "optionId": k})
		}
		return out
	}
	all := opt("reject_always", "reject_once", "allow_always", "allow_once")
	same(t, "picks", []any{permissionPick(all, true, false), permissionPick(all, true, true), permissionPick(all, false, false), permissionPick(opt("reject_once"), true, false), permissionPick(opt("allow_once"), false, false), permissionPick(opt("allow_session"), true, false)},
		[]any{"allow_once", "allow_always", "reject_once", nil, nil, "allow_session"})
	if d := jstr(permissionInput(map[string]any{"kind": "execute", "title": "ls"}, opt("allow_always"))["description"]); !strings.Contains(d, "from now on") {
		t.Errorf("a standing Yes is not named: %q", d)
	}
	same(t, "secrets", redactTokens("Bearer abcdefghijk api_key=supersecret1"), "Bearer [REDACTED] api_key=[REDACTED]")
	m := configSelect([]any{map[string]any{"id": "m", "category": "model", "type": "select", "currentValue": `["a","b"]`, "options": []any{map[string]any{"name": "G", "options": []any{map[string]any{"value": `["a","b"]`, "name": "B"}}}}}}, "model")
	same(t, "model option", []any{m.current, m.ids, m.names}, []any{"a/b", []string{"a/b"}, []string{"G · B"}})
}

// bridgeRun is a bridge that runs in the test, with a fake agent as its program.
type bridgeRun struct {
	t     *testing.T
	in    *io.PipeWriter
	lines chan map[string]any
	code  chan int
	errs  *lockedBuffer
}

type lockedBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (l *lockedBuffer) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(p)
}

func (l *lockedBuffer) String() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.String()
}

// testBinary: the bridges start this program again as their agent.
func testBinary(t *testing.T) string {
	t.Helper()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	return exe
}

func startBridge(t *testing.T, env map[string]string, main func(map[string]string, io.Reader, io.Writer, io.Writer, <-chan os.Signal) int) *bridgeRun {
	t.Helper()
	inR, inW := io.Pipe()
	outR, outW := io.Pipe()
	r := &bridgeRun{t, inW, make(chan map[string]any, 1000), make(chan int, 1), &lockedBuffer{}}
	full := map[string]string{"PATH": os.Getenv("PATH"), "HOME": t.TempDir(), "TEST_BIN": testBinary(t)}
	for k, v := range env {
		full[k] = v
	}
	go func() {
		pumpLines(outR, func(l string) {
			var m map[string]any
			if err := json.Unmarshal([]byte(l), &m); err != nil {
				t.Errorf("bad line of the bridge: %q", l)
			}
			r.lines <- m
		})
	}()
	go func() {
		code := main(full, inR, outW, r.errs, nil)
		inR.Close() // a write after the end fails at once
		r.code <- code
	}()
	t.Cleanup(func() {
		inW.Close()
		select {
		case <-r.code:
		case <-time.After(5 * time.Second):
			t.Error("the bridge did not end")
		}
		outW.Close()
	})
	return r
}

func (r *bridgeRun) send(m Msg) {
	b, _ := encodeJSON(m)
	_, _ = r.in.Write(append(b, '\n'))
}

func (r *bridgeRun) user(text string) {
	r.send(Msg{"type": "user", "message": Msg{"role": "user", "content": text}})
}

func (r *bridgeRun) control(id, subtype string, more Msg) {
	req := Msg{"subtype": subtype}
	for k, v := range more {
		req[k] = v
	}
	r.send(Msg{"type": "control_request", "request_id": id, "request": req})
}

// until gives the records up to the first one that fits.
func (r *bridgeRun) until(what string, ok func(map[string]any) bool) []map[string]any {
	r.t.Helper()
	var seen []map[string]any
	limit := time.After(8 * time.Second)
	for {
		select {
		case m := <-r.lines:
			if seen = append(seen, m); ok(m) {
				return seen
			}
		case <-limit:
			b, _ := json.Marshal(seen)
			r.t.Fatalf("no %s in %s\nstderr: %s", what, b, r.errs)
		}
	}
}

func (r *bridgeRun) one(what string, ok func(map[string]any) bool) map[string]any {
	r.t.Helper()
	l := r.until(what, ok)
	return l[len(l)-1]
}

func (r *bridgeRun) result() map[string]any {
	r.t.Helper()
	return r.one("result", ofType("result"))
}

func (r *bridgeRun) end() int {
	r.t.Helper()
	select {
	case c := <-r.code:
		r.code <- c
		return c
	case <-time.After(8 * time.Second):
		r.t.Fatal("the bridge did not end")
		return 0
	}
}

func ofType(typ string) func(map[string]any) bool {
	return func(m map[string]any) bool { return m["type"] == typ }
}

func ofSubtype(sub string) func(map[string]any) bool {
	return func(m map[string]any) bool { return m["subtype"] == sub }
}

func acpTestBridge(t *testing.T, env map[string]string) (*bridgeRun, string) {
	t.Helper()
	dir := t.TempDir()
	full := map[string]string{
		"MTTY_ACP_AGENT": "grok", "MTTY_AGY_COMMAND": testBinary(t), "MTTY_AGY_ARGS": "-test.run=^TestChatFakeAgent$", "CHAT_FAKE_AGENT": "acp",
		"MTTY_TRANSCRIPT_DIR": dir, "MTTY_AGY_MODELS": filepath.Join(dir, "models.json"),
	}
	for k, v := range env {
		full[k] = v
	}
	return startBridge(t, full, func(env map[string]string, in io.Reader, out, errw io.Writer, sig <-chan os.Signal) int {
		return acpBridgeMain(env, "/", in, out, errw, sig)
	}), dir
}

func transcriptItems(t *testing.T, path string) []Msg {
	t.Helper()
	f, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	var out []Msg
	eachLine(f, func(b []byte) bool {
		out = append(out, parseChatLine(b, nil, false)...)
		return true
	})
	return out
}

func TestChatACPTurn(t *testing.T) {
	r, dir := acpTestBridge(t, nil)
	r.user("hello") // before the start: it waits for the session
	init := r.one("init", ofSubtype("init"))
	same(t, "init", []any{init["session_id"], init["model"], init["permissionMode"]}, []any{"s1", "big", "plan"})
	turn := r.until("result", ofType("result"))
	var live string
	for _, m := range turn {
		if m["type"] == "stream_event" {
			live += jstr(mapOf(mapOf(m["event"])["delta"])["text"])
		}
	}
	same(t, "live text", live, "echo: hello")

	// Messages during a turn wait for its end, in their order.
	r.user("slow")
	r.user("two")
	r.user("three")
	for range 3 {
		r.result()
	}

	// A permission: the "always" of the app takes the standing option.
	r.user("ask")
	ask := r.one("permission request", ofType("control_request"))
	req := mapOf(ask["request"])
	same(t, "request", []any{req["tool_name"], mapOf(req["input"])["command"], len(listOf(req["permission_suggestions"]))}, []any{"Bash", "rm x", 1})
	r.send(Msg{"type": "control_response", "response": Msg{"request_id": ask["request_id"], "response": Msg{"behavior": "allow", "updatedPermissions": []any{Msg{}}}}})
	r.result()

	// A live switch to bypass answers the next request with no card.
	r.control("c1", "set_permission_mode", Msg{"mode": "bypassPermissions"})
	same(t, "mode", r.one("status", ofSubtype("status"))["permissionMode"], "bypassPermissions")
	r.user("ask")
	for _, m := range r.until("result", ofType("result")) {
		if m["type"] == "control_request" {
			t.Error("bypass asks")
		}
	}

	// A request that the bridge does not know gets an error, so the agent goes on.
	r.user("unknown request")
	r.result()

	r.user("/model small")
	same(t, "model", r.one("status", ofSubtype("status"))["model"], "small")
	r.result()

	items := transcriptItems(t, filepath.Join(dir, "s1.jsonl"))
	var got []string
	for _, it := range items {
		s := jstr(it["kind"]) + ":" + jstr(it["text"])
		if it["kind"] == "tool" {
			s = "tool:" + jstr(it["name"])
		}
		got = append(got, s)
	}
	same(t, "transcript", got, []string{
		"user:hello", "text:echo: hello", "user:slow", "text:echo: slow", "user:two", "text:echo: two", "user:three", "text:echo: three",
		"user:ask", "tool:Bash", "result:allow_always", "user:ask", "tool:Bash", "result:allow_once",
		"user:unknown request", "text:-32601", "user:/model small", "text:Model: small",
	})
	same(t, "model file", readModelFile(filepath.Join(dir, "models.json"))[1].Str("id"), "small")
}

func TestChatACPNewAndStop(t *testing.T) {
	r, dir := acpTestBridge(t, map[string]string{"MTTY_ACP_CANCEL_TIMEOUT_MS": "300"})
	r.one("init", ofSubtype("init"))
	r.user("/new")
	r.user("in the new chat") // at once after it: it belongs to the new chat
	same(t, "new session", r.one("init", ofSubtype("init"))["session_id"], "s2")
	r.one("turn", func(m map[string]any) bool { return mapOf(m["event"])["type"] == "message_start" })
	r.one("turn end", func(m map[string]any) bool { return m["stop_reason"] == "end_turn" })
	if got := chatTexts(transcriptItems(t, filepath.Join(dir, "s2.jsonl"))); !strings.Contains(got, "in the new chat|echo: in the new chat") {
		t.Errorf("the new chat: %s", got)
	}

	r.user("wait for cancel")
	r.one("text", func(m map[string]any) bool { return mapOf(mapOf(m["event"])["delta"])["text"] != nil })
	r.control("i", "interrupt", nil)
	same(t, "stopped", r.result()["stop_reason"], "cancelled")
	r.user("still here")
	same(t, "after a stop", r.result()["stop_reason"], "end_turn")

	// An agent that does not stop is ended.
	r.user("hang")
	r.one("turn", func(m map[string]any) bool { return mapOf(m["event"])["type"] == "message_start" })
	r.control("i", "interrupt", nil)
	res := r.result()
	same(t, "wedged", []any{res["is_error"], res["stop_reason"]}, []any{true, "cancelled"})
	same(t, "exit code", r.end(), 1)
}

func TestChatACPResume(t *testing.T) {
	r, dir := acpTestBridge(t, map[string]string{"MTTY_AGY_RESUME": "old"})
	seen := r.until("init", ofSubtype("init"))
	for _, m := range seen {
		if m["type"] == "stream_event" {
			t.Errorf("the replay went out as live text: %v", m)
		}
	}
	same(t, "session", seen[len(seen)-1]["session_id"], "old")
	r.user("more")
	r.result()
	same(t, "transcript", chatTexts(transcriptItems(t, filepath.Join(dir, "old.jsonl"))), "old question|old answer|more|echo: more")
}

func TestChatACPFailures(t *testing.T) {
	for _, c := range []struct{ name, mode, want string }{
		{"sign in", "acp-login", "Grok is not signed in. Tap Sign In."},
		{"crash", "acp-crash", "Grok did not start: the agent closed its output\n\nmissing library"},
		{"silence", "acp-silent", "Grok did not start: initialize timed out after 200ms"},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			r, _ := acpTestBridge(t, map[string]string{"CHAT_FAKE_AGENT": c.mode, "MTTY_ACP_RPC_TIMEOUT_MS": map[bool]string{true: "200", false: "5000"}[c.mode == "acp-silent"]})
			res := r.result()
			if res["is_error"] != true || !strings.HasPrefix(jstr(res["result"]), c.want) {
				t.Errorf("%v", res["result"])
			}
			same(t, "exit code", r.end(), 1)
		})
	}
	t.Run("dies in a turn", func(t *testing.T) {
		t.Parallel()
		r, _ := acpTestBridge(t, nil)
		r.one("init", ofSubtype("init"))
		r.user("die")
		same(t, "error", r.result()["is_error"], true)
		same(t, "exit code", r.end(), 3)
	})
}

func TestChatACPEndsItsAgent(t *testing.T) {
	r, dir := acpTestBridge(t, nil)
	r.one("init", ofSubtype("init"))
	r.user("pid")
	r.result()
	items := transcriptItems(t, filepath.Join(dir, "s1.jsonl"))
	var pid int
	_, _ = fmt.Sscan(jstr(items[len(items)-1]["text"]), &pid)
	if pid <= 1 {
		t.Fatalf("no pid in %v", items)
	}
	r.in.Close()
	r.end()
	for end := time.Now().Add(3 * time.Second); syscall.Kill(pid, 0) == nil; time.Sleep(10 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("the agent lives on")
		}
	}
}

func TestChatACPKillsAWedgedAgent(t *testing.T) {
	r, _ := acpTestBridge(t, map[string]string{"MTTY_ACP_CANCEL_TIMEOUT_MS": "200"})
	r.one("init", ofSubtype("init"))
	r.user("wedge")
	var pid int
	r.one("pid", func(m map[string]any) bool {
		_, _ = fmt.Sscan(jstr(mapOf(mapOf(m["event"])["delta"])["text"]), &pid)
		return pid > 1
	})
	r.control("i", "interrupt", nil)
	same(t, "stopped", r.result()["stop_reason"], "cancelled")
	same(t, "exit code", r.end(), 1)
	for end := time.Now().Add(3 * time.Second); syscall.Kill(pid, 0) == nil; time.Sleep(10 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("the agent lives on")
		}
	}
}

func TestChatACPSignIn(t *testing.T) {
	r, _ := acpTestBridge(t, map[string]string{"CHAT_FAKE_AGENT": "acp-auth"})
	seen := r.until("init", ofSubtype("init"))
	var links []any
	for _, m := range seen {
		if m["subtype"] == "auth" {
			links = append(links, m["url"], m["method"])
		}
	}
	same(t, "links", links, []any{"https://sign.in/file", "Web", nil, "Web"})
	r.user("hello")
	same(t, "a turn", r.result()["is_error"], false)
}

func TestChatACPAuthURL(t *testing.T) {
	for text, want := range map[string]string{
		"Open \x1b[4mhttps://a.b/c?d=e\x1b[0m, then come back": "https://a.b/c?d=e",
		"(see https://a.b/c).":                                 "https://a.b/c",
		"https:// nothing":                                     "",
		"no link":                                              "",
	} {
		same(t, text, authURLIn(text), want)
	}
}

func TestChatACPQuestionAndPlan(t *testing.T) {
	r, dir := acpTestBridge(t, map[string]string{"MTTY_ACP_AGENT": "antigravity"})
	r.one("init", ofSubtype("init"))
	answer := func(id any, response Msg) {
		r.send(Msg{"type": "control_response", "response": Msg{"request_id": id, "response": response}})
	}
	card := func(text string) (any, map[string]any) {
		t.Helper()
		r.user(text)
		r.result() // the card comes after the result, which clears the open cards
		m := r.one("card", ofType("control_request"))
		return m["request_id"], mapOf(m["request"])
	}
	id, req := card("question")
	same(t, "form", []any{req["tool_name"], mapOf(req["input"])["questions"]}, []any{"AskUserQuestion", []any{map[string]any{
		"question": "Which color?", "header": "", "multiSelect": false,
		"options": []any{map[string]any{"label": "Red", "description": ""}, map[string]any{"label": "Blue", "description": ""}}}}})
	answer(id, Msg{"behavior": "allow", "updatedInput": Msg{"answers": Msg{"Which color?": "Blue"}}})
	r.result()

	// A typed message closes the form.
	id, _ = card("question")
	r.user("never mind")
	same(t, "closed", r.one("cancel", ofType("control_cancel_request"))["request_id"], id)
	r.result()

	id, req = card("plan")
	same(t, "plan", []any{req["tool_name"], mapOf(req["input"])["plan"]}, []any{"ExitPlanMode", "# Plan"})
	answer(id, Msg{"behavior": "allow"})
	same(t, "it leaves plan mode", r.one("status", ofSubtype("status"))["permissionMode"], "default")
	r.result()

	got := chatTexts(transcriptItems(t, filepath.Join(dir, "s1.jsonl")))
	for _, want := range []string{
		"question||Which color? Blue|Which color? Blue|echo: Which color? Blue",
		"question||Answered in the chat|never mind|echo: never mind",
		"I approve the plan. Go ahead.|echo: I approve the plan. Go ahead.",
	} {
		if !strings.Contains(got, want) {
			t.Errorf("no %q in\n%s", want, got)
		}
	}
}

func piTestBridge(t *testing.T, env map[string]string) (*bridgeRun, string) {
	t.Helper()
	dir := t.TempDir()
	script := filepath.Join(dir, "pi.sh")
	if err := os.WriteFile(script, []byte("exec \"$TEST_BIN\" '-test.run=^TestChatFakeAgent$'\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	full := map[string]string{"MTTY_PI_SCRIPT": script, "MTTY_PI_SESSIONS": dir, "MTTY_TRANSCRIPT_DIR": dir, "CHAT_FAKE_AGENT": "pi"}
	for k, v := range env {
		full[k] = v
	}
	return startBridge(t, full, piBridgeMain), dir
}

func TestChatPiBridge(t *testing.T) {
	r, dir := piTestBridge(t, map[string]string{"MTTY_PI_STOP_MS": "300"})
	r.user("first")
	r.user("second")
	init := r.one("init", ofSubtype("init"))
	same(t, "init", []any{init["session_id"], init["model"]}, []any{"chat.jsonl", "p/m"})
	same(t, "first turn", r.result()["is_error"], false)
	r.user("form")
	ask := r.one("form", ofType("control_request"))
	r.send(Msg{"type": "control_response", "response": Msg{"request_id": ask["request_id"], "response": Msg{"behavior": "allow", "updatedInput": Msg{"answers": Msg{"Pick": "B"}}}}})
	r.one("the answer", func(m map[string]any) bool { return mapOf(mapOf(m["event"])["delta"])["text"] == "picked B" })
	r.result()
	r.user("/status")
	r.result()
	if got := chatTexts(transcriptItems(t, filepath.Join(dir, "chat.jsonl.jsonl"))); !strings.HasPrefix(got, "/status|**Status**") {
		t.Errorf("notes: %q", got)
	}
	r.user("hang")
	r.one("turn", func(m map[string]any) bool { return mapOf(m["event"])["type"] == "message_start" })
	r.control("i", "interrupt", nil)
	same(t, "wedged", r.result()["stop_reason"], "cancelled")
	same(t, "exit code", r.end(), 1)
}

func TestChatPiFailures(t *testing.T) {
	for mode, want := range map[string]string{"pi-crash": "pi stopped: missing library", "pi-silent": "pi did not start: no answer"} {
		t.Run(mode, func(t *testing.T) {
			t.Parallel()
			r, _ := piTestBridge(t, map[string]string{"CHAT_FAKE_AGENT": mode, "MTTY_PI_START_MS": map[bool]string{true: "200", false: "5000"}[mode == "pi-silent"]})
			same(t, "error", r.result()["result"], want)
			same(t, "exit code", r.end(), 1)
		})
	}
}

// TestChatFakeAgent is no test: it is the program that the bridges of the tests start.
func TestChatFakeAgent(t *testing.T) {
	mode := os.Getenv("CHAT_FAKE_AGENT")
	switch mode {
	case "":
		t.Skip("only as a program")
	case "acp", "acp-login", "acp-auth":
		fakeACP(mode)
	case "pi":
		fakePi()
	case "acp-crash", "pi-crash":
		fmt.Fprintln(os.Stderr, "missing library")
		os.Exit(3)
	}
	_, _ = io.Copy(io.Discard, os.Stdin) // silent
	os.Exit(0)
}

func fakeLines(fn func(m map[string]any, id any)) {
	sc := bufio.NewScanner(os.Stdin)
	sc.Buffer(nil, 1<<24)
	for sc.Scan() {
		var m map[string]any
		if json.Unmarshal(sc.Bytes(), &m) == nil {
			fn(m, m["id"])
		}
	}
	os.Exit(0)
}

func fakeSend(m Msg) {
	b, _ := json.Marshal(m)
	_, _ = os.Stdout.Write(append(b, '\n'))
}

func fakeACP(mode string) {
	sessions := 0
	var prompt any // the open prompt
	session := ""
	signedIn := false
	reply := func(id any, result Msg) { fakeSend(Msg{"jsonrpc": "2.0", "id": id, "result": result}) }
	update := func(u Msg) {
		fakeSend(Msg{"jsonrpc": "2.0", "method": "session/update", "params": Msg{"sessionId": session, "update": u}})
	}
	say := func(text string) {
		update(Msg{"sessionUpdate": "agent_message_chunk", "content": Msg{"type": "text", "text": text}})
	}
	done := func() { reply(prompt, Msg{"stopReason": "end_turn"}) }
	opened := func() Msg {
		return Msg{"sessionId": session, "modes": Msg{"currentModeId": "plan", "availableModes": []any{Msg{"id": "default"}, Msg{"id": "plan"}}}, "models": Msg{"currentModelId": "big", "availableModels": []any{Msg{"modelId": "big", "name": "Big"}, Msg{"modelId": "small"}}}}
	}
	fakeLines(func(m map[string]any, id any) {
		p := mapOf(m["params"])
		switch m["method"] {
		case "initialize":
			reply(id, Msg{"protocolVersion": 1, "agentCapabilities": Msg{"loadSession": true}, "authMethods": []any{Msg{"id": "key", "type": "env_var"}, Msg{"id": "web", "name": "Web"}}})
		case "authenticate":
			if mode != "acp-auth" || p["methodId"] != "web" {
				fakeSend(Msg{"jsonrpc": "2.0", "id": id, "error": Msg{"code": -32000, "message": "no"}})
				return
			}
			_ = exec.Command("xdg-open", "https://sign.in/file").Run()
			time.Sleep(3 * acpSignInPoll) // the user signs in
			signedIn = true
			reply(id, Msg{})
		case "session/new":
			if mode == "acp-login" || (mode == "acp-auth" && !signedIn) {
				fakeSend(Msg{"jsonrpc": "2.0", "id": id, "error": Msg{"code": -32000, "message": "nope"}})
				return
			}
			sessions++
			session = fmt.Sprint("s", sessions)
			reply(id, opened())
		case "session/load":
			session = jstr(p["sessionId"])
			update(Msg{"sessionUpdate": "user_message_chunk", "content": Msg{"text": "old question"}})
			say("old ")
			say("answer")
			reply(id, opened())
		case "session/set_model", "session/set_mode":
			reply(id, Msg{})
		case "session/cancel":
			if prompt != nil && session != "hang" {
				reply(prompt, Msg{"stopReason": "cancelled"})
			}
		case "session/prompt":
			text := jstr(mapOf(listOf(p["prompt"])[0])["text"])
			if prompt != nil {
				say("BUSY ")
			}
			prompt = id
			switch text {
			case "wait for cancel":
				say("working")
				return
			case "wedge": // no answer to a cancel, and none to SIGTERM
				signal.Ignore(syscall.SIGTERM)
				say(fmt.Sprint(os.Getpid()))
				session = "hang"
				return
			case "hang":
				session = "hang"
				return
			case "question":
				update(Msg{"sessionUpdate": "tool_call", "toolCallId": "q" + jstr(id), "title": "Run ask_question", "status": "pending", "rawInput": Msg{"questions": []any{
					Msg{"question": "Which color?", "options": []any{"Red", Msg{"label": "Blue"}}}}}})
			case "plan":
				update(Msg{"sessionUpdate": "tool_call", "toolCallId": "p1", "title": "plan.md", "kind": "edit", "status": "completed", "rawInput": Msg{
					"Path": "/x/plan.md", "Content": "# Plan", "ArtifactMetadata": Msg{"RequestFeedback": true}}})
			case "die":
				os.Exit(3)
			case "ask":
				tool := Msg{"toolCallId": "t" + jstr(id), "title": "rm x", "kind": "execute"}
				update(Msg{"sessionUpdate": "tool_call", "toolCallId": tool["toolCallId"], "title": "rm x", "kind": "execute", "status": "pending"})
				fakeSend(Msg{"jsonrpc": "2.0", "id": "perm", "method": "session/request_permission", "params": Msg{"toolCall": Msg{"toolCallId": tool["toolCallId"]}, "options": []any{
					Msg{"kind": "allow_once", "optionId": "allow_once"}, Msg{"kind": "allow_always", "optionId": "allow_always"}, Msg{"kind": "reject_once", "optionId": "reject_once"}}}})
				return
			case "unknown request":
				fakeSend(Msg{"jsonrpc": "2.0", "id": "x", "method": "fs/read_text_file", "params": Msg{}})
				return
			case "pid":
				say(fmt.Sprint(os.Getpid()))
			case "slow":
				time.Sleep(200 * time.Millisecond)
				fallthrough
			default:
				say("echo: ")
				say(text)
			}
			done()
			prompt = nil
		case nil: // an answer of the bridge
			if id == "x" {
				say(jstr(mapOf(m["error"])["code"]))
			} else {
				pick := jstr(mapOf(mapOf(m["result"])["outcome"])["optionId"])
				update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": "t" + jstr(prompt), "status": "completed", "content": []any{Msg{"type": "content", "content": Msg{"type": "text", "text": pick}}}})
			}
			done()
			prompt = nil
		}
	})
}

func fakePi() {
	reply := func(id, command, data any) {
		fakeSend(Msg{"type": "response", "id": id, "command": command, "success": true, "data": data})
	}
	say := func(text string) {
		fakeSend(Msg{"type": "message_update", "assistantMessageEvent": Msg{"type": "text_delta", "delta": text}})
	}
	fakeLines(func(m map[string]any, id any) {
		switch m["type"] {
		case "get_state":
			reply(id, "get_state", Msg{"sessionFile": "/x/chat.jsonl", "model": Msg{"provider": "p", "id": "m"}})
		case "prompt":
			reply(id, "prompt", Msg{"disposition": "started"})
			for _, x := range listOf(m["images"]) {
				say(jstr(mapOf(x)["mimeType"]) + " " + jstr(mapOf(x)["data"]))
			}
			if m["streamingBehavior"] == "steer" { // it belongs to the turn of the message before
				fakeSend(Msg{"type": "agent_settled"})
				return
			}
			fakeSend(Msg{"type": "agent_start"})
			switch m["message"] {
			case "form":
				fakeSend(Msg{"type": "extension_ui_request", "id": "u1", "method": "select", "title": "Pick", "options": []any{"A", "B"}})
			case "first", "hang":
			default:
				fakeSend(Msg{"type": "agent_settled"})
			}
		case "extension_ui_response":
			say("picked " + jstr(m["value"]))
			fakeSend(Msg{"type": "agent_settled"})
		case "get_commands":
			reply(id, "get_commands", Msg{"commands": []any{}})
		}
	})
}
