package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// fakeHaiku puts a script as `claude` before everything else on the PATH, and signs the main account in.
func fakeHaiku(t *testing.T, h *Hub, script string) {
	t.Helper()
	bin := t.TempDir()
	if err := os.WriteFile(filepath.Join(bin, "claude"), []byte("#!/bin/sh\n"+script), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PATH", bin+":"+os.Getenv("PATH"))
	chatWrite(t, filepath.Join(h.home, ".claude", ".credentials.json"), "{}")
}

func TestParseTitle(t *testing.T) {
	for in, want := range map[string]string{
		`{"result":"\"Fix Gradle Build on ARM.\""}`:        "Fix Gradle Build on ARM",
		`{"result":"\nTitle: Phone Storage Access\nmore"}`: "Phone Storage Access",
		`{"is_error":true,"result":"x"}`:                   "",
		`{"result":"` + strings.Repeat("word ", 20) + `"}`: "",
		`{"result":"` + strings.Repeat("ü", 81) + `"}`:     "",
		`{"result":7}`: "",
		`not json`:     "",
	} {
		same(t, in, parseTitle([]byte(in)), want)
	}
	same(t, "words", []bool{needsTitle("Fix the build"), needsTitle("please look at why the build fails")}, []bool{false, true})
	if p := titlePrompt(strings.Repeat("ü", 3000)); strings.Count(p, "ü") != 2000 {
		t.Error("the prompt is not cut")
	}
}

const longFirst = "please look at why the gradle build fails"

func TestTitlesOfHaiku(t *testing.T) {
	h := chatHub(t)
	calls := filepath.Join(h.home, "calls")
	list := []Msg{{"id": "a", "harness": "codex", "title": longFirst}, {"id": "b", "harness": "pi", "title": longFirst + " BAD"},
		{"id": "c", "harness": "claude", "title": longFirst}, {"id": "d", "harness": "grok", "title": "short"}, {"id": "e", "harness": "grok", "title": longFirst}}
	idle := func() bool { h.titles.mu.Lock(); defer h.titles.mu.Unlock(); return !h.titles.busy }
	n := func() int { b, _ := os.ReadFile(calls); return strings.Count(string(b), "haiku") }
	h.makeTitles(list) // nobody is signed in
	coreWait(t, "the end", idle)
	fakeHaiku(t, h, `if [ -e "$HOME/lock" ]; then echo "two haiku haiku haiku" >> "$HOME/calls"; fi; : > "$HOME/lock"; sleep 0.05
echo "$CLAUDE_CONFIG_DIR $4" >> "$HOME/calls"; rm "$HOME/lock"
case "$2" in *BAD*) exit 1;; esac; echo '{"result":"Fix The Build."}'`)
	limits := filepath.Join(h.cacheDir, "limits.json")
	writeText(t, limits, `{"claude":{"at":1,"fiveHour":{"used_percentage":100,"resets_at":99999999999}}}`)
	h.makeTitles(list)
	coreWait(t, "the end", idle)
	same(t, "none at the limit", n(), 0)
	_ = os.Remove(limits)
	writeText(t, filepath.Join(h.configDir, "no-model-titles"), "")
	h.makeTitles(list)
	coreWait(t, "the end", idle)
	same(t, "turned off", n(), 0)
	_ = os.Remove(filepath.Join(h.configDir, "no-model-titles"))

	writeText(t, filepath.Join(h.cacheDir, "session-titles.json"), `{"z":"Kept"}`)
	s := chatSession(t, h, "s", "codex", filepath.Join(h.home, "a.jsonl"))
	for range 5 {
		h.makeTitles(list)
	}
	coreWait(t, "the end", idle)
	same(t, "one call for each, one at a time", n(), 3)
	same(t, "the titles", h.savedTitles(), map[string]any{"z": "Kept", "a": "Fix The Build", "e": "Fix The Build"})
	h.makeTitles(list)
	coreWait(t, "the end", idle)
	same(t, "a failed one waits for the next start", n(), 3)
	_ = s
}

func TestTitleOfALiveChat(t *testing.T) {
	h := limitHub(t)
	fakeHaiku(t, h, `echo '{"result":"Fix The Build"}'`)
	ps := fixAgent(t, h, "s", "codex", "exec sleep 60", true)
	file := filepath.Join(h.home, "chat1.jsonl")
	chatWrite(t, file, chatUser("u1", longFirst))
	h.updateSession("s", ps.gen, func(s *SessionInfo) bool { s.JSONLFile = file; return true })
	same(t, "no title yet", h.nameChat(ps, false), false)
	same(t, "nothing in its place", h.sessionByName("s").Title, "s")
	coreWait(t, "the made title", func() bool { return h.sessionByName("s").Title == "Fix The Build" })
}

func TestTitleCallHasATimeLimit(t *testing.T) {
	h := chatHub(t)
	fakeHaiku(t, h, "sleep 60 & sleep 60")
	defer func(d time.Duration) { titleWait = d }(titleWait)
	titleWait = 200 * time.Millisecond
	start := time.Now()
	same(t, "no answer", h.askTitle(filepath.Join(h.home, ".claude"), longFirst), "")
	if d := time.Since(start); d > 5*time.Second {
		t.Errorf("it took %v", d)
	}
}
