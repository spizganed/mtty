package main

import (
	"testing"
	"time"
)

func TestStartOfASessionThatComesBack(t *testing.T) {
	h := &Hub{configDir: t.TempDir(), home: "/root"}
	h.writeOpen([]map[string]any{h.openEntry(Msg{"name": "a", "path": "/p", "window": "claude", "startedAt": int64(1234)}), {"name": "old", "cwd": "/p", "harness": "claude"}}, false)
	if got := h.startOf("a", "/p", "claude"); got != 1234 {
		t.Errorf("a session that comes back: %d", got)
	}
	now := time.Now().UnixMilli()
	for _, x := range [][3]string{{"a", "/other", "claude"}, {"a", "/p", "codex"}, {"new", "/p", "claude"}, {"old", "/p", "claude"}} {
		if got := h.startOf(x[0], x[1], x[2]); got < now {
			t.Errorf("%v starts now, not at %d", x, got)
		}
	}
}

func TestASecondNewChatStartsNow(t *testing.T) {
	h := chatHub(t)
	h.writeOpen([]map[string]any{{"name": sessionBaseName("", h.home), "cwd": h.home, "harness": "shell", "started": int64(1234)}}, false)
	name, err := h.newSession(Msg{"cwd": h.home, "harness": "shell"})
	if err != nil {
		t.Fatal(err)
	}
	defer h.killSession(name)
	if got := h.sessionByName(name).StartedAt; got == 1234 {
		t.Error("a new chat has the time of an old one")
	}
}
