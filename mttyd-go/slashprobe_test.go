package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func slashNames(l []Msg) string {
	var out []string
	for _, c := range l {
		out = append(out, c.Str("name"))
	}
	return strings.Join(out, " ")
}

func TestSlashProbe(t *testing.T) {
	h := chatHub(t)
	dir, calls := filepath.Join(h.home, ".claude"), filepath.Join(h.home, "calls")
	idle := func() bool { h.slash.mu.Lock(); defer h.slash.mu.Unlock(); return !h.slash.busy }
	ask := func() string {
		l := h.slashCommands("claude", "")
		coreWait(t, "the probe", idle)
		return slashNames(l)
	}
	same(t, "no login: the built-ins", strings.HasPrefix(ask(), "clear compact context"), true)
	fakeHaiku(t, h, `echo "$CLAUDE_CONFIG_DIR" >> "$HOME/calls"; [ -e "$HOME/silent" ] && exit 1
echo '{"type":"system","subtype":"hook_started"}'; echo '{"type":"system","subtype":"init","slash_commands":["compact","git:push","mine"]}'; sleep 60; echo late >> "$HOME/calls"`)
	writeText(t, filepath.Join(h.home, "silent"), "")
	ask()
	ask()
	same(t, "a failed probe rests", readText(t, calls), dir+"\n")
	_ = os.Remove(filepath.Join(h.home, "silent"))
	h.slash.next = time.Time{}
	start := time.Now()
	ask()
	if d := time.Since(start); d > 10*time.Second {
		t.Errorf("the probe did not end at the init line: %v", d)
	}
	if err := os.MkdirAll(filepath.Join(dir, "commands", "git"), 0o755); err != nil {
		t.Fatal(err)
	}
	writeText(t, filepath.Join(dir, "commands", "git", "push.md"), "---\ndescription: Push\n---\n")
	same(t, "own ones first", ask(), "git:push compact mine")
	l := h.slashCommands("claude", "")
	same(t, "descriptions", []any{l[0]["description"], l[1]["description"], l[2]["description"]}, []any{"Push", "Summarise the conversation to free context", ""})
	same(t, "kept 12 h", readText(t, calls), dir+"\n"+dir+"\n")
	if b := readText(t, filepath.Join(h.configDir, "claude-commands.json")); !strings.Contains(b, `"names":["compact","git:push","mine"]`) || !strings.Contains(b, `"`+dir+`\n"`) {
		t.Errorf("the file: %s", b)
	}
}

func TestSlashCommandsOfARunningChat(t *testing.T) {
	h := limitHub(t)
	ps := fixAgent(t, h, "c", "claude", "exec sleep 60", true)
	feedAll(&ps.stream, `{"type":"system","subtype":"init","slash_commands":["compact","live"]}`)
	same(t, "Claude Code", slashNames(h.slashCommands("", "c")), "compact live")
	ps = fixAgent(t, h, "x", "codex", "exec sleep 60", true)
	feedAll(&ps.stream, `{"type":"system","subtype":"init","slash_commands":[{"name":"model","description":"m"}]}`,
		`{"type":"system","subtype":"commands","slash_commands":[{"name":"review","description":"Look  at it"},{"name":"model","description":"other"}]}`)
	l := h.slashCommands("", "x")
	same(t, "a bridge", slashNames(l), "model new status add-dir help review")
	same(t, "its description", []any{l[0]["description"], l[5]["description"]}, []any{"Show or change the model", "Look at it"})
	same(t, "a shell", len(h.slashCommands("shell", "")), 0)
}
