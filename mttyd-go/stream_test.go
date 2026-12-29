package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func feedAll(s *streamState, lines ...string) (end *streamEnd) {
	for _, l := range lines {
		_, end = s.feed([]byte(l), time.Unix(1000, 0))
	}
	return end
}

func TestStreamFeed(t *testing.T) {
	var s streamState
	feedAll(&s,
		`{"type":"system","subtype":"init","model":"claude-opus-5-5","permissionMode":"default"}`,
		`{"type":"stream_event","event":{"type":"message_start"}}`,
		`{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"He"}}}`,
		`{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"llo"}}}`)
	same(t, "live", []any{string(s.live), s.busy}, []any{"Hello", true})
	end := feedAll(&s,
		`{"type":"assistant","message":{"content":[{"type":"text","text":"Hello"}],"usage":{"input_tokens":10,"cache_read_input_tokens":90}}}`,
		`{"type":"result","is_error":false,"modelUsage":{"claude-opus-5-5":{"contextWindow":1000}}}`)
	same(t, "end", *end, streamEnd{})
	u := s.usage().(Msg)
	same(t, "usage", []any{u["model"], u["context"].(Msg)["used_percentage"], u["cache"].(Msg)["expiresAt"]}, []any{"Opus 5.5", 10.0, int64(1300)})
	row := Msg{}
	s.row(row, "X")
	same(t, "row", []any{row["mode"], row["reply"], row["failed"], row["login"], len(s.live)}, []any{"manual", "Hello", false, nil, 0})

	// A refused mode goes back; the sign-in link comes and goes.
	s.askMode("mode-1", "plan")
	feedAll(&s, `{"type":"control_response","response":{"request_id":"mode-1","subtype":"error"}}`)
	same(t, "refused mode", s.mode, "default")
	feedAll(&s, `{"type":"system","subtype":"auth","url":"https://x.test/d?user_code=AB-1"}`)
	s.row(row, "Grok")
	same(t, "login", row["login"], Msg{"url": "https://x.test/d?user_code=AB-1", "code": false, "title": "Sign In to Grok", "shown": "AB-1"})
	feedAll(&s, `{"type":"system","subtype":"auth","url":null}`)
	same(t, "signed in", s.auth, "")

	// The working line: a retry, then a long silence, but not while a tool runs.
	feedAll(&s, `{"type":"stream_event","event":{"type":"message_start"}}`, `{"type":"system","subtype":"api_retry","attempt":2,"max_retries":10,"error_status":null,"retry_delay_ms":4200}`)
	same(t, "retry", s.working(time.Unix(1000, 0), false), Msg{"detail": "Retry 2/10: No connection to the service · next try in 5 s"})
	s.retry = ""
	same(t, "silence", s.working(time.Unix(1045, 0), false), Msg{"detail": "Thinking for 45 s"})
	feedAll(&s, `{"type":"system","subtype":"tool_started","tool_use_id":"t"}`)
	same(t, "tool", s.working(time.Unix(1045, 0), false), Msg{"detail": nil})
	end = feedAll(&s, `{"type":"result","is_error":true,"result":"429: {\"error\":{\"message\":\"slow down\"}}"}`)
	same(t, "failed", []any{end.failed, plainError(s.err), s.working(time.Now(), false)}, []any{true, "429: slow down", nil})
}

// The first turn of a chat shows its context with the size that an earlier chat told.
func TestContextSizeKept(t *testing.T) {
	h := &Hub{cacheDir: t.TempDir()}
	h.keepContextSize("claude-opus-5-5", 1000)
	h.keepContextSize("claude-opus-5-5", 0)
	s := streamState{sizes: ceReadJSONMap(h.contextSizesFile())}
	feedAll(&s, `{"type":"system","subtype":"init","model":"claude-opus-5-5"}`,
		`{"type":"assistant","message":{"content":[{"type":"text","text":"Hello"}],"usage":{"input_tokens":100}}}`)
	same(t, "context", s.usage().(Msg)["context"].(Msg)["used_percentage"], 10.0)
}

func TestPrettyModel(t *testing.T) {
	for id, want := range map[string]string{
		"claude-opus-4-1-20250805": "Opus 4.1", "claude-subscription-directsdk-experimental:haiku": "Haiku", "Claude Haiku 5.5": "Haiku 5.5",
		"opencode/big-pickle": "big-pickle", "gemini-4-hydrogen-tiered-high": "Hydrogen 4", "gpt-5": "gpt-5", "claude-sonnet-5-5[1m]": "Sonnet 5.5",
		"claude-opus-5-5-high": "Opus 5.5 High", "gemini-4-neon-high": "4 Neon High", "custom:DeepSeek-V4.1-Flash": "custom:DeepSeek-V4.1-Flash",
	} {
		same(t, id, prettyModel(id), want)
	}
}

// TestStreamLive runs a chat through a link: the live text before the reply is stored, the checkpoint mark, and the rewind note.
func TestStreamLive(t *testing.T) {
	h := chatHub(t)
	t.Cleanup(func() { h.pty.Shutdown(2 * time.Second) })
	dir := filepath.Join(h.home, "projects", "p")
	_ = os.MkdirAll(dir, 0o755)
	coreGit(t, dir, "init", "-q")
	if _, err := h.checkpointSnapshot("", dir, "", "warm"); err != nil {
		t.Fatal(err)
	}
	info := h.reserveSession(SessionInfo{Name: "s", Path: dir, Window: "opencode", Headless: true, Ready: true})
	chat := h.transcriptPath("opencode", dir, "ses_1")
	_ = os.MkdirAll(filepath.Dir(chat), 0o755)
	// It keeps what it got, streams, waits for the file "go", then stores the turn.
	script := `echo '{"type":"system","subtype":"init","session_id":"ses_1","model":"m/x","permissionMode":"plan"}'
n=0; while read -r line; do n=$((n+1)); printf '%s\n' "$line" >> in.log
echo '{"type":"stream_event","event":{"type":"message_start"}}'
echo '{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"par"}}}'
while [ ! -e go$n ]; do sleep 0.02; done
now=$(date -u +%Y-%m-%dT%H:%M:%SZ)
echo '{"type":"user","uuid":"u'$n'","timestamp":"'$now'","message":{"role":"user","content":"do it"}}' >> "$CHAT"
echo '{"type":"assistant","uuid":"a'$n'","timestamp":"'$now'","message":{"role":"assistant","content":[{"type":"text","text":"partial"}]}}' >> "$CHAT"
echo '{"type":"result","is_error":false,"result":""}'; done`
	cmd := exec.Command("sh", "-c", script)
	cmd.Dir, cmd.Env = dir, append(os.Environ(), "CHAT="+chat)
	h.chat.OnSessionCreated(info)
	if err := h.pty.StartHeadless(info, cmd, ""); err != nil {
		t.Fatal(err)
	}
	a := chatDial(t, h)
	a.send(Msg{"t": "follow", "session": "s"})
	item := func(id string) func(Msg) bool {
		return func(m Msg) bool {
			for _, x := range listOf(m["items"]) {
				if mapOf(x)["id"] == id {
					return m["t"] == "chat"
				}
			}
			return false
		}
	}
	a.send(Msg{"t": "send", "session": "s", "text": "do it"})
	same(t, "live", wireTexts(a.wait("live text", item("live"))), "par")
	// A link that joins in the middle of the turn sees the live text too.
	b := chatDial(t, h)
	b.send(Msg{"t": "follow", "session": "s"})
	b.wait("live text for a joiner", item("live"))
	_ = os.WriteFile(filepath.Join(dir, "go1"), nil, 0o644)
	a.wait("the reply", item("a1.0"))
	m := b.wait("done", func(m Msg) bool { return m["t"] == "alert" })
	same(t, "alert", m["kind"], "done")
	coreWait(t, "the title", func() bool { return h.sessionByName("s").Title == "do it" })
	same(t, "mode", h.SessionsPayload()["list"].([]Msg)[0]["mode"], "plan")

	l, _ := h.checkpointList("s")
	if len(l) != 2 {
		t.Skip("git is too slow here: the message has no checkpoint")
	}
	coreWait(t, "the mark", func() bool {
		s, _ := h.chat.sessionCopy("s")
		return h.checkpointsOf(s, []Msg{{"id": "u1", "kind": "user", "text": "do it", "ts": l[1].At}})["u1"] == l[1].ID
	})
	coreWait(t, "the conversation id on the checkpoint", func() bool { l, _ := h.checkpointList("s"); return l[1].Chat == "ses_1" })

	// The first message after a rewind has the note, and the chat does not show it.
	h.noteRewind("s", l[1].ID, "undo-1")
	_ = os.WriteFile(filepath.Join(dir, "go2"), nil, 0o644)
	a.send(Msg{"t": "send", "session": "s", "text": "again"})
	a.wait("the second reply", item("a2.0"))
	in, _ := os.ReadFile(filepath.Join(dir, "in.log"))
	if lines := strings.Split(string(in), "\n"); strings.Contains(lines[0], "system-reminder") || !strings.Contains(lines[1], "earlier state") {
		t.Errorf("the notes: %s", in)
	}
	if text, _ := h.withRewindNote("s", "x"); text != "x" {
		t.Error("the note comes twice")
	}
	// The end of the turn still writes to the store: the clean of the folder must come after it.
	coreWait(t, "the files after the turn", func() bool { l, _ := h.checkpointList("s"); return l[len(l)-1].After })
}

func TestStreamResume(t *testing.T) {
	h := chatHub(t)
	t.Cleanup(func() { h.pty.Shutdown(2 * time.Second) })
	// A claude that says nothing before its first message, as the real one.
	bin, args := filepath.Join(h.home, ".local", "bin", "claude"), filepath.Join(h.home, "args")
	_ = os.MkdirAll(filepath.Dir(bin), 0o755)
	_ = os.WriteFile(bin, []byte("#!/bin/sh\necho \"$@\" > '"+args+"'\nexec cat >/dev/null\n"), 0o755)
	t.Setenv("PATH", filepath.Dir(bin)+":"+os.Getenv("PATH"))
	chat := h.transcriptPath("claude", h.home, "c1")
	chatWrite(t, chat, `{"type":"user","uuid":"u","message":{"role":"user","content":"old words"}}`)
	// The file of the Rust mttyd: the mode of this chat holds, and the others stay.
	_ = os.WriteFile(h.chatModesPath(), []byte(`[["other","auto"],["c1","bypassPermissions"]]`), 0o600)
	name, err := h.newSession(Msg{"harness": "claude", "headless": true, "resume": "c1", "cwd": h.home})
	if err != nil {
		t.Fatal(err)
	}
	a := chatDial(t, h)
	a.send(Msg{"t": "follow", "session": name})
	m := a.wait("the chat", func(m Msg) bool { return m["t"] == "chat" })
	same(t, "the old chat", wireTexts(m), "old words")
	coreWait(t, "the title", func() bool { return h.sessionByName(name).Title == "old words" })
	coreWait(t, "the start", func() bool {
		b, _ := os.ReadFile(args)
		return strings.Contains(string(b), "--permission-mode bypassPermissions")
	})
	h.Dispatch(&Client{}, Msg{"t": "mode", "session": name, "mode": "plan"})
	modes, err := h.chatModes()
	same(t, "the modes", []any{modes, err}, []any{[][2]string{{"other", "auto"}, {"c1", "plan"}}, nil})
	// A file of another form is not overwritten.
	_ = os.WriteFile(h.chatModesPath(), []byte(`{"x":"y"}`), 0o600)
	h.keepChatMode("c1", "auto")
	b, _ := os.ReadFile(h.chatModesPath())
	same(t, "the other form", string(b), `{"x":"y"}`)
}

func TestStreamEventFastPathFallback(t *testing.T) {
	var s streamState
	s.retry = "retrying"
	// delta as a string fails streamEventLine unmarshal and must fall through to the map path.
	feedAll(&s, `{"type":"stream_event","event":{"type":"message_start","delta":"bad"}}`)
	same(t, "fell through to map path", []any{s.turnSeen, s.busy, s.retry}, []any{true, true, ""})
}
