package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestDeleteAChat(t *testing.T) {
	h := chatHub(t)
	dir := filepath.Join(h.home, ".claude", "projects", "-p")
	write := func(path string) {
		_ = os.MkdirAll(filepath.Dir(path), 0o755)
		if err := os.WriteFile(path, []byte(`{"type":"user","cwd":"/p","timestamp":"2026-12-30T01:00:00Z","message":{"role":"user","content":"find me"}}`+"\n"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	for _, id := range []string{"gone", "kept", "open"} {
		write(filepath.Join(dir, id+".jsonl"))
		write(filepath.Join(dir, id, "subagents", "a.jsonl"))
	}
	h.mu.Lock()
	h.sessions["s"] = &SessionInfo{Name: "s", Resume: "open"}
	h.mu.Unlock()
	if err := h.deleteChat("claude", "gone"); err != nil {
		t.Fatal(err)
	}
	for _, bad := range [][2]string{{"claude", "open"}, {"claude", "../kept"}, {"claude", ""}, {"opencode", "x"}} {
		if h.deleteChat(bad[0], bad[1]) == nil {
			t.Errorf("%v was deleted", bad)
		}
	}
	for id, there := range map[string]bool{"gone": false, "kept": true, "open": true} {
		if pathExists(filepath.Join(dir, id+".jsonl")) != there || pathExists(filepath.Join(dir, id)) != there {
			t.Errorf("files of %s: want %v", id, there)
		}
	}
	// A copy that the agent keeps, or writes again, stays out of the list and the search.
	write(filepath.Join(dir, "gone.jsonl"))
	ids := func(list []Msg) (out []any) {
		for _, m := range list {
			out = append(out, m["id"])
		}
		return out
	}
	found, _ := h.searchHistory("find me", nil)
	for what, list := range map[string][]Msg{"history": h.buildHistory(10), "search": found} {
		if got := ids(list); len(got) != 2 || got[0] == "gone" || got[1] == "gone" {
			t.Errorf("%s: %v", what, got)
		}
	}
}
