package main

import (
	"strings"
	"testing"
)

func TestEveryAgentHasItsOwnModes(t *testing.T) {
	h := chatHub(t)
	for _, c := range [][3]string{
		// Its own ids stay.
		{"claude", "bypassPermissions", "bypassPermissions"}, {"claude_2", "dontAsk", "dontAsk"}, {"opencode", "build", "build"}, {"codex", "read-only", "read-only"},
		{"codex", "permission-profile:mine", "permission-profile:mine"},
		// What a chat kept from the five modes of before.
		{"claude", "default", "manual"}, {"antigravity", "bypassPermissions", "dangerously-skip-permissions"}, {"antigravity", "acceptEdits", "accept-edits"},
		{"cursor", "bypass", "force"}, {"grok", "manual", "ask"}, {"hermes", "bypassPermissions", "yolo"}, {"codex", "bypassPermissions", "agent-full-access"},
		{"opencode", "bypassPermissions", ""}, {"opencode", "manual", ""}, {"cursor", "manual", ""}, {"codex", "acceptEdits", ""},
		// Without modes.
		{"deepseek", "bypassPermissions", ""}, {"pimono", "plan", ""}, {"codex", "x; rm", ""},
	} {
		same(t, c[0]+" "+c[1], h.nativeMode(c[0], c[1]), c[2])
	}
}

func TestAModeOfTheStartGoesIntoTheCommand(t *testing.T) {
	for _, c := range [][3]string{
		{"antigravity", "dangerously-skip-permissions", "--dangerously-skip-permissions acp"}, {"cursor", "force", "--trust --force acp"},
		{"grok", "always-approve", "agent --always-approve stdio"}, {"hermes", "yolo", "--yolo acp"}, {"grok", "ask", "agent stdio"}, {"cursor", "plan", "--trust acp"},
	} {
		_, args, err := acpCommand(acpPresetFor(c[0]), map[string]string{"MTTY_AGY_MODE": c[1], "PATH": "/bin"}, t.TempDir())
		if err != nil {
			t.Fatal(err)
		}
		if got := strings.Join(args, " "); !strings.HasSuffix(got, c[2]) {
			t.Errorf("%s %s: %s", c[0], c[1], got)
		}
	}
	h := chatHub(t)
	cmd, _ := h.terminalCommand("antigravity", newOpts{mode: "accept-edits"})
	has(t, "terminal", cmd, "--mode accept-edits")
	cmd, _ = h.terminalCommand("pi", newOpts{mode: "write"})
	has(t, "omp", cmd, "--approval-mode write")
}

func TestTheShieldSaysWhatTheAgentSays(t *testing.T) {
	b := &acpBridge{preset: acpPresetFor("codex"), modes: &acpSelect{ids: []string{"agent-full-access", "profile"}, names: []string{"Full access", "Mine"}, current: "profile"}}
	same(t, "mode", b.shownModeLocked(), "profile")
	same(t, "list", b.modeListLocked(), []any{agentMode{ID: "agent-full-access", Name: "Full access", Kind: "full"}, agentMode{ID: "profile", Name: "Mine"}})
	same(t, "none", (&acpBridge{preset: acpPresetFor("deepseek")}).shownModeLocked(), "")
	same(t, "Grok names none", (&acpBridge{preset: acpPresetFor("grok")}).shownModeLocked(), "ask")
}
