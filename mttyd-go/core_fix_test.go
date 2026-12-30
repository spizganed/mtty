package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// fixAgent starts sh -c script as the program of an agent.
func fixAgent(t *testing.T, h *Hub, name, window, script string, headless bool) *ptySession {
	t.Helper()
	info := h.reserveSession(SessionInfo{Name: name, Path: h.home, Window: window, Headless: headless, Ready: true})
	cmd := exec.Command("sh", "-c", script)
	cmd.Dir = h.home
	var err error
	if headless {
		err = h.pty.StartHeadless(info, cmd, "")
	} else {
		err = h.pty.StartPTY(info, cmd, 80, 24, "")
	}
	if err != nil {
		t.Fatal(err)
	}
	return h.pty.get(name)
}

const askHead = `{"type":"control_request","request_id":"r1","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"ls","pad":"`

func TestFixABigCardStaysOpen(t *testing.T) {
	h := coreHub(t)
	// A request of 400 KB, then 600 KB of other output.
	fixAgent(t, h, "big", "claude", `printf '%s' '`+askHead+`'; head -c 400000 /dev/zero | tr '\0' p; echo '"}}}'
for i in 1 2 3 4 5 6; do printf '{"type":"system","subtype":"x","pad":"'; head -c 100000 /dev/zero | tr '\0' q; echo '"}'; done; echo '{"type":"system","subtype":"init","model":"end"}'; exec sleep 60`, true)
	coreWait(t, "all output", func() bool {
		s := &h.pty.get("big").stream
		s.mu.Lock()
		defer s.mu.Unlock()
		return s.model == "end"
	})
	card := h.permissionPrompt("big")
	if card == nil || card["id"] != "r1" || card["detail"] != "ls" {
		t.Fatalf("card: %v", card)
	}
}

func TestFixABigCardSurvivesARestart(t *testing.T) {
	h, restart := hostHub(t)
	fixAgent(t, h, "big", "claude", `echo '{"type":"assistant"}'; printf '%s' '`+askHead+`'; head -c 400000 /dev/zero | tr '\0' p; echo '"}}}'; exec sleep 60`, true)
	coreWait(t, "the card", func() bool { return h.permissionPrompt("big") != nil })
	h = restart()
	coreWait(t, "the card after a restart", func() bool { return h.permissionPrompt("big") != nil })
	if s := h.sessionByName("big"); !s.Busy {
		t.Error("a chat that waits for an answer is idle after a restart")
	}
}

func TestFixCardsOfSubagentsOutliveTheTurn(t *testing.T) {
	var s streamState
	ask := func(id, tool, agent string) string {
		return `{"type":"control_request","request_id":"` + id + `","request":{"subtype":"can_use_tool","tool_name":"Bash","tool_use_id":"` + tool + `","agent_id":"` + agent + `"}}`
	}
	ids := func() string {
		var l []string
		for _, a := range s.asks {
			l = append(l, a.id)
		}
		return strings.Join(l, " ")
	}
	feedAll(&s, ask("r0", "t0", ""), ask("r1", "t1", "ag1"), ask("r2", "t2", "ag1"), ask("r3", "t3", "ag2"), `{"type":"result"}`)
	same(t, "after the turn", ids(), "r1 r2 r3")
	feedAll(&s, `{"type":"user","parent_tool_use_id":"a","message":{"content":[{"type":"tool_result","tool_use_id":"t1"}]}}`)
	same(t, "after the tool result", ids(), "r2 r3")
	same(t, "a background subagent is no turn", s.busy, false)
	feedAll(&s, `{"type":"assistant","message":{"role":"assistant","content":[]}}`)
	same(t, "the end of a text between two turns", s.busy, false)
	feedAll(&s, `{"type":"system","subtype":"task_updated","task_id":"ag1","patch":{"is_backgrounded":true}}`)
	same(t, "it goes on", ids(), "r2 r3")
	feedAll(&s, `{"type":"system","subtype":"task_updated","task_id":"ag1","patch":{"status":"killed"}}`, `{"type":"control_cancel_request","request_id":"r3"}`)
	same(t, "at the end", ids(), "")
}

func TestFixASendMakesTheChatBusy(t *testing.T) {
	h := coreHub(t)
	// It never answers.
	ps := fixAgent(t, h, "s", "claude", "exec sleep 60", true)
	h.handleSend(&Client{}, Msg{"session": "s", "text": "hi"})
	if !h.sessionByName("s").Busy {
		t.Fatal("not busy before the first token")
	}
	// The answer to a Stop before any token ends the turn.
	ps.stream.feed([]byte(`{"type":"control_response","response":{"request_id":"stop-1","subtype":"success"}}`), time.Now())
	h.pty.publishBusy(ps)
	same(t, "after the Stop", h.sessionByName("s").Busy, false)
	if h.sendText(h.sessionByName("s"), strings.Repeat("x", ptyInputMax+1), nil) || h.sessionByName("s").Busy {
		t.Error("a message that did not go in left the chat busy")
	}
}

func TestFixStopSparesTheNextTurn(t *testing.T) {
	h := coreHub(t)
	ps := fixAgent(t, h, "s", "claude", "trap '' TERM INT; while :; do sleep 0.1; done", true)
	h.pty.markSent(ps)
	turn := ps.stream.busyTurn()
	// The turn ends and the next one starts between two looks.
	feedAll(&ps.stream, `{"type":"result"}`, `{"type":"assistant"}`)
	h.chat.confirmStop(ps, turn, 50*time.Millisecond)
	select {
	case <-ps.exited:
		t.Fatal("Stop killed the next turn")
	case <-time.After(700 * time.Millisecond):
	}
	h.chat.confirmStop(ps, ps.stream.busyTurn(), 50*time.Millisecond)
	select {
	case <-ps.exited:
	case <-time.After(5 * time.Second):
		t.Fatal("Stop has no fallback")
	}
}

func TestFixACidGoesOutOnce(t *testing.T) {
	h := coreHub(t)
	quietTitles(h)
	fixAgent(t, h, "s", "claude", `cat > "$HOME/in"`, true)
	send := func(h *Hub, cid any, text string) {
		h.handleSend(&Client{}, Msg{"session": "s", "text": text, "cid": cid})
	}
	var wg sync.WaitGroup
	for range 5 {
		wg.Add(1)
		go func() { defer wg.Done(); send(h, "c1", "one") }()
	}
	wg.Wait()
	send(h, "c1", "one")
	send(h, "c2", "two")
	var again sentCids // the next mttyd
	again.load(h.configDir)
	same(t, "after a restart", again.once("c1", func() string { t.Error("sent again"); return "" }), "")
	in := func() string { b, _ := os.ReadFile(filepath.Join(h.home, "in")); return string(b) }
	coreWait(t, "the second message", func() bool { return strings.Contains(in(), `"two"`) })
	same(t, "copies", strings.Count(in(), `"one"`), 1)
	// One that failed can go again.
	same(t, "failed", h.cids.once("c3", func() string { return "no" }), "no")
	same(t, "again", h.cids.once("c3", func() string { return "" }), "")
}

func TestFixATerminalAgentGetsAPaste(t *testing.T) {
	h := coreHub(t)
	fixAgent(t, h, "s", "claude", `stty raw -echo; echo ready; exec cat > "$HOME/in"`, false)
	coreWait(t, "the program", func() bool { s, _ := h.pty.ScreenText("s"); return strings.Contains(s, "ready") })
	start := time.Now()
	h.handleSend(&Client{}, Msg{"session": "s", "text": "one\ntwo\x1b[201~\nthree"})
	if time.Since(start) < pasteRest {
		t.Error("the Return came in one read with the paste")
	}
	coreWait(t, "the message", func() bool {
		b, _ := os.ReadFile(filepath.Join(h.home, "in"))
		return string(b) == "\x1b[200~one\ntwo\nthree\x1b[201~\r"
	})
}

func TestFixSlashCommands(t *testing.T) {
	h := coreHub(t)
	l := coreDial(t, h, coreServer(t, h))
	in := func(name string) string { b, _ := os.ReadFile(filepath.Join(h.home, name)); return string(b) }
	for _, w := range []string{"claude", "codex", "pi"} {
		fixAgent(t, h, w, w, `cat > "$HOME/`+w+`"`, true)
		h.chat.OnSessionCreated(h.sessionByName(w))
	}
	h.handleSend(&Client{}, Msg{"session": "codex", "text": "/Model  gpt x"})
	coreWait(t, "the control request", func() bool { return strings.Contains(in("codex"), "\n") })
	for _, part := range []string{`"subtype":"slash"`, `"command":"model"`, `"args":"gpt x"`, `"type":"control_request"`} {
		if !strings.Contains(in("codex"), part) {
			t.Errorf("%s is not in %s", part, in("codex"))
		}
	}
	same(t, "a command is no turn", h.sessionByName("codex").Busy, false)
	h.handleSend(&Client{}, Msg{"session": "codex", "text": "/review it"})
	coreWait(t, "a command of the agent", func() bool { return strings.Contains(in("codex"), `"content":"/review it"`) })
	h.handleSend(&Client{}, Msg{"session": "pi", "text": "/compact"})
	coreWait(t, "pi", func() bool { return strings.Contains(in("pi"), `"command":"compact"`) })

	l.send(Msg{"t": "follow", "session": "claude"})
	l.send(Msg{"t": "send", "session": "claude", "text": "/exit"})
	for {
		m, _ := l.until("chat")
		if items := listOf(m["items"]); len(items) == 2 {
			same(t, "answer", mapOf(items[1])["text"], localNotes["exit"])
			break
		}
	}
	h.handleSend(&Client{}, Msg{"session": "claude", "text": "/context"})
	coreWait(t, "a command of Claude Code", func() bool { return strings.Contains(in("claude"), `/context`) })
	if strings.Contains(in("claude"), "/exit") {
		t.Error("a local command reached Claude Code")
	}
	for name, f := range localHandlers {
		if name != "status" && name != "doctor" { // these run claude
			if f(localCtx{h: h, cwd: h.home, dir: filepath.Join(h.home, ".claude"), window: "claude", permMode: "default"}) == "" {
				t.Errorf("/%s says nothing", name)
			}
		}
	}
}

func TestFixResumeOfAnOpenChat(t *testing.T) {
	h := chatHub(t)
	bin := filepath.Join(h.home, ".local", "bin", "claude")
	_ = os.MkdirAll(filepath.Dir(bin), 0o755)
	if err := os.WriteFile(bin, []byte("#!/bin/sh\nexec cat\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	args := Msg{"name": "a", "cwd": h.home, "harness": "claude", "headless": true, "resume": "chat1"}
	name, err := h.newSession(args)
	if err != nil {
		t.Fatal(err)
	}
	defer h.killSession(name)
	ps := h.pty.get(name)
	args["name"] = "b"
	again, err := h.newSession(args)
	if err != nil || again != name || h.pty.get(name) != ps || h.sessionByName("b") != nil {
		t.Errorf("a second program on the chat: %q, %v", again, err)
	}
	// A start that fails leaves the old program there.
	args["cwd"] = "/none"
	if _, err := h.startSession(args, name); err == nil || h.pty.get(name) != ps || h.sessionByName(name) == nil {
		t.Errorf("the old session is gone: %v", err)
	}
}

func TestFixAntigravityChatsReachHistory(t *testing.T) {
	h := chatHub(t)
	same(t, "folder", h.chatDir("antigravity"), filepath.Join(h.home, ".local/share/mtty/agy-chat"))
	for harness, dir := range bridgeChatDirs {
		same(t, harness, filepath.Base(h.chatDir(harness)), dir)
	}
}
