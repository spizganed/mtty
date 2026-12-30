package main

import (
	"path/filepath"
	"testing"
	"time"
)

func TestChatStateAfterARestart(t *testing.T) {
	h := chatHub(t)
	ps := fixAgent(t, h, "s", "claude", "exec sleep 60", true)
	feedAll(&ps.stream, `{"type":"system","subtype":"init","model":"claude-opus-5-6","permissionMode":"acceptEdits"}`,
		`{"type":"assistant","message":{"role":"assistant","model":"claude-opus-5-6","content":[],"usage":{"input_tokens":5000,"cache_read_input_tokens":0}}}`)
	h.keepContextSize("claude-opus-5-6", 200000)
	h.keepChatState(ps, "c1")
	h.keepChatMode("c1", "acceptEdits")

	info := &SessionInfo{Name: "s2", Window: "claude", Headless: true, JSONLFile: filepath.Join(h.home, "c1.jsonl")}
	next := &ptySession{name: "s2", window: "claude", headless: true}
	next.stream.sizes = ceReadJSONMap(h.contextSizesFile())
	h.restoreChatState(info, next)
	u := next.stream.usage().(Msg)
	same(t, "context", u["context"], Msg{"used_percentage": 2.5, "total_input_tokens": 5000.0, "context_window_size": 200000.0})
	same(t, "model and mode", []any{u["modelId"], next.stream.mode}, []any{"claude-opus-5-6", "acceptEdits"})

	fresh := &ptySession{name: "s3", window: "claude", headless: true}
	h.restoreChatState(&SessionInfo{Name: "s3", Window: "claude", Headless: true, JSONLFile: filepath.Join(h.home, "c2.jsonl")}, fresh)
	same(t, "another chat knows nothing", fresh.stream.usage(), nil)
}

func TestLimitsOfAChatWithNoTurn(t *testing.T) {
	h := chatHub(t)
	soon, past := float64(time.Now().Add(time.Hour).Unix()), float64(time.Now().Add(-time.Hour).Unix())
	_ = ceWriteJSONAtomic(filepath.Join(h.cacheDir, "limits.json"), Msg{"claude": Msg{"at": 1, "fiveHour": Msg{"used_percentage": 2, "resets_at": soon}, "sevenDay": Msg{"used_percentage": 9, "resets_at": past}}})
	h.plans.accounts = map[string]*planState{"claude": {stale: true}} // the login is old: no answer
	u, _ := h.withPlan("claude", nil, 0).(Msg)
	same(t, "the kept limit, not the one that ended", []any{mapOf(u["fiveHour"])["used_percentage"], u["sevenDay"], u["model"]}, []any{2.0, nil, nil})
	same(t, "its own numbers win", h.withPlan("claude", Msg{"fiveHour": "own"}, 5), Msg{"fiveHour": "own"})
	same(t, "an agent with no limits", h.withPlan("pi", nil, 0), nil)
}

func TestClaudeIsAskedForItsTitle(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.home, "chat1.jsonl")
	// The fake Claude writes the title into the chat when it gets the request.
	ps := fixAgent(t, h, "s", "claude", `while read -r l; do case "$l" in *generate_session_title*) echo '{"type":"ai-title","aiTitle":"Fix The Build"}' >> '`+file+`';; esac; done`, true)
	chatWrite(t, file, chatUser("u1", longFirst))
	h.updateSession("s", ps.gen, func(s *SessionInfo) bool { s.JSONLFile = file; return true })
	h.watchTitle("s", longFirst)
	coreWait(t, "the title of Claude", func() bool { return h.sessionByName("s").Title == "Fix The Build" })
}

// quietTitles is for a fake agent that takes each line of its input as a message.
func quietTitles(h *Hub) { _ = writeAtomicFile(filepath.Join(h.configDir, "no-model-titles"), nil, 0o600) }
