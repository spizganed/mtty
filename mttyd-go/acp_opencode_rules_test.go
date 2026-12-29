package main

import (
	"encoding/json"
	"path/filepath"
	"testing"
)

// ocEffect is the answer of OpenCode 2 for a call: the last rule that fits wins.
func ocEffect(rules []any, action, resource string) string {
	out := "ask"
	for _, x := range rules {
		r := mapOf(x)
		a, _ := filepath.Match(jstr(r["action"]), action)
		b, _ := filepath.Match(jstr(r["resource"]), resource)
		if a && b {
			out = jstr(r["effect"])
		}
	}
	return out
}

func TestOpenCodeAsksWithTheRulesOfTheUserOnTop(t *testing.T) {
	doc := func(env map[string]string, cwd, home string) map[string]any {
		var d map[string]any
		if err := json.Unmarshal([]byte(openCodeAsks(env, cwd, home)), &d); err != nil {
			t.Fatal(err)
		}
		return d
	}
	home := t.TempDir()
	d := doc(map[string]string{}, home, home)
	rules := listOf(d["permissions"])
	for _, c := range [][3]string{{"shell", "rm -rf x", "ask"}, {"edit", "a.txt", "ask"}, {"webfetch", "x", "ask"}, {"gmail_send", "x", "ask"}, {"read", "a.txt", "allow"}, {"read", ".env", "ask"}, {"subagent", "x", "allow"}, {"mtty_notify", "x", "allow"}} {
		same(t, c[0]+" "+c[1], ocEffect(rules, c[0], c[1]), c[2])
	}
	same(t, "before version 2", d["permission"], map[string]any{"bash": "ask", "edit": "ask", "webfetch": "ask"})

	// The old form, with comments: an allow and a deny of the user win, in their order.
	writeFile(t, filepath.Join(home, ".config/opencode/opencode.jsonc"), `{ // mine
		"permission": {"bash": {"*": "ask", "git status*": "allow", "git push*": "deny"}} }`, 0o600)
	d = doc(map[string]string{}, home, home)
	rules = listOf(d["permissions"])
	same(t, "allow", ocEffect(rules, "shell", "git status"), "allow")
	same(t, "deny", ocEffect(rules, "shell", "git push x"), "deny")
	same(t, "other", ocEffect(rules, "shell", "rm x"), "ask")
	same(t, "his bash stays", d["permission"], map[string]any{"edit": "ask", "webfetch": "ask"})

	// The new form of a project, and the block on the subagents of a delegate, which nothing undoes.
	cwd := filepath.Join(home, "p")
	writeFile(t, filepath.Join(cwd, "opencode.json"), `{"permissions":[{"action":"shell","resource":"sudo *","effect":"deny"},{"action":"subagent","resource":"*","effect":"allow"}]}`, 0o600)
	d = doc(map[string]string{"OPENCODE_CONFIG_CONTENT": mergeOpenCodeNoSubagents(`{"model":"x"}`)}, cwd, home)
	rules = listOf(d["permissions"])
	same(t, "project deny", ocEffect(rules, "shell", "sudo x"), "deny")
	same(t, "no subagents", ocEffect(rules, "subagent", "general"), "deny")
	same(t, "the rest stays", d["model"], "x")
}

func TestFullAccessIsNotCalledAsking(t *testing.T) {
	same(t, "Codex", (&acpBridge{modes: &acpSelect{current: "agent-full-access"}}).shownModeLocked(), "bypassPermissions")
	same(t, "DeepSeek", (&acpBridge{preset: acpPresetFor("deepseek")}).shownModeLocked(), "bypassPermissions")
	same(t, "OpenCode", (&acpBridge{modes: &acpSelect{current: "build"}}).shownModeLocked(), "default")
	same(t, "edits", (&acpBridge{edits: true, modes: &acpSelect{current: "build"}}).shownModeLocked(), "acceptEdits")
}
