package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestACPSessionList(t *testing.T) {
	list := func(script string, limit time.Duration) ([]map[string]any, error) {
		return acpSessionList(exec.Command("sh", "-c", script), limit)
	}
	got, err := list(`read a; echo log line; echo '{"id":1,"result":{}}'; read b; echo '{"id":"q","method":"ask/me"}'; read x
		case "$x" in *-32601*) ;; *) exit 1;; esac
		echo '{"id":2,"result":{"sessions":[{"sessionId":"a","title":"T"}],"nextCursor":"c"}}'; read c
		case "$c" in *'"cursor":"c"'*) echo '{"id":3,"result":{"sessions":[{"sessionId":"b"}]}}';; esac; sleep 100`, 10*time.Second)
	if err != nil || len(got) != 2 || got[0]["title"] != "T" || got[1]["sessionId"] != "b" {
		t.Errorf("pages: %v %v", got, err)
	}
	for script, want := range map[string]string{
		`read a; echo '{"id":1,"error":{"message":"no"}}'`: "initialize: no",
		`echo broken >&2`: "the agent ended at initialize: broken",
		`read a; echo '{"id":1,"result":{}}'; echo slow >&2; sleep 100 & echo $! > "$OUT"; wait`: "no answer to session/list in 500ms: slow",
	} {
		pid := filepath.Join(t.TempDir(), "pid")
		t.Setenv("OUT", pid)
		if _, err := list(script, 500*time.Millisecond); err == nil || err.Error() != want {
			t.Errorf("got %v, want %s", err, want)
		}
		if b, err := os.ReadFile(pid); err == nil { // its children end too
			n := 0
			for _, c := range strings.TrimSpace(string(b)) {
				n = n*10 + int(c-'0')
			}
			gone(t, "a child of the agent", n)
		}
	}
}

func TestACPListedChats(t *testing.T) {
	h := chatHub(t)
	bin := filepath.Join(h.home, ".local/bin")
	_ = os.MkdirAll(bin, 0o755)
	script := "#!/bin/sh\nread a; echo '{\"id\":1,\"result\":{}}'; read b\n" +
		`echo '{"id":2,"result":{"sessions":[{"sessionId":"new","cwd":"/p","title":" Fix  it ","updatedAt":"2026-11-24T03:00:00Z"},{"sessionId":"undated","cwd":"/q"},{"sessionId":"known"},{"sessionId":"bad;rm"}]}}'` + "\n"
	if err := os.WriteFile(filepath.Join(bin, "grok"), []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	chatWrite(t, h.transcriptPath("grok", "", "known"), chatUser("1", "x"))
	h.refreshACPLists()
	coreWait(t, "the list", func() bool { return len(h.acpLists()["grok"].Sessions) == 4 && !acpListsBusy.Load() })
	got := map[string]Msg{}
	for _, m := range h.buildHistory(historyMax) {
		if m["harness"] == "grok" {
			got[m.Str("id")] = m
		}
	}
	at, _ := parseISOMs("2026-11-24T03:00:00Z")
	same(t, "the chat", []any{got["new"]["title"], got["new"]["cwd"], got["new"]["modified"]}, []any{"Fix it", "/p", at})
	same(t, "no title", got["undated"]["title"], "Chat from outside mtty")
	if got["known"] != nil && got["known"]["title"] == "Chat from outside mtty" || got["bad;rm"] != nil {
		t.Errorf("rows: %v", got)
	}
	// Not again before its time.
	first := h.acpLists()["grok"].At
	h.refreshACPLists()
	coreWait(t, "the end", func() bool { return !acpListsBusy.Load() })
	same(t, "asked once", h.acpLists()["grok"].At, first)

	list := []map[string]any{{"sessionId": "a"}, {"sessionId": "b"}}
	dateUndated(list, []map[string]any{{"sessionId": "a", "updatedAt": "first"}}, time.Unix(0, 0))
	same(t, "dates", []any{list[0]["updatedAt"], list[1]["updatedAt"]}, []any{"first", "1970-01-01T00:00:00Z"})
}
