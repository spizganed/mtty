package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestDelegateAccount(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	conf := filepath.Join(home, ".config/mtty")
	writeFile(t, filepath.Join(conf, "claude-accounts.json"), `{"accounts":[{"id":"second","name":"Second"},{"id":"out","name":"Out"}]}`, 0o600)
	writeFile(t, filepath.Join(home, ".claude/.credentials.json"), "{}", 0o600)
	writeFile(t, filepath.Join(home, ".claude-second/.credentials.json"), "{}", 0o600)
	writeFile(t, filepath.Join(conf, "agent-accounts.json"), `{"codex":{"active":"work","list":[{"id":"work","name":"Work"}]}}`, 0o600)
	writeFile(t, filepath.Join(home, ".codex/auth.json"), `{"key":"long enough"}`, 0o600)
	work := filepath.Join(conf, "accounts/codex/work")
	writeFile(t, filepath.Join(work, "auth.json"), `{"key":"long enough"}`, 0o600)
	run := func(agent, name string, env map[string]string) string {
		if err := delegateAccount(agent, name, env); err != nil {
			return err.Error()
		}
		return env["CLAUDE_CONFIG_DIR"] + env["CODEX_HOME"]
	}
	same(t, "by name", run("claude", "SECOND", map[string]string{}), filepath.Join(home, ".claude-second"))
	same(t, "the main one", run("claude", "main", map[string]string{"CLAUDE_CONFIG_DIR": "/x"}), "")
	same(t, "none named", run("claude", "", map[string]string{"CLAUDE_CONFIG_DIR": "/x"}), "/x")
	has(t, "signed out", run("claude", "Out", map[string]string{}), "not signed in")
	has(t, "unknown", run("claude", "no", map[string]string{}), "Accounts: Main, Second, Out")
	has(t, "no accounts", run("opencode", "x", map[string]string{}), "no accounts to pick")
	same(t, "the one in use", run("codex", "", map[string]string{}), work)
	same(t, "main beside it", run("codex", "main", map[string]string{"CODEX_HOME": work}), "")
	b, _ := os.ReadFile(filepath.Join(conf, "agent-accounts.json"))
	has(t, "the choice of the user stays", string(b), `"active":"work"`)
	o := parseDlgArgs([]string{"claude", "--account", "Second", "do"})
	same(t, "flag", []string{o.account, o.prompt}, []string{"Second", "do"})
}

func TestAccountLines(t *testing.T) {
	now := time.Unix(1_000_000, 0)
	got := accountLines([]Msg{
		{"agent": "claude", "name": "Second", "signedIn": true, "at": now.UnixMilli(), "fiveHour": Msg{"used_percentage": 42.0, "resets_at": int64(1_003_600)}, "sevenDay": map[string]any{"used_percentage": 99.0, "resets_at": 999_999.0}},
		{"agent": "codex", "name": "Codex · Work", "signedIn": true, "at": now.UnixMilli() - 600_000, "windows": []any{map[string]any{"label": "30 days", "used_percentage": 5.0}}},
		{"agent": "antigravity", "name": "Antigravity", "signedIn": false},
	}, now)
	same(t, "lines", strings.Split(got, "\n")[:3], []string{
		`claude, account "Second": 5 hours 42% used, resets in 1h; 7 days has reset since`,
		`codex, account "Work": 30 days 5% used; seen 10m ago`,
		`antigravity, account "Main": not signed in`,
	})
}
