package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

func accountHub(t *testing.T) *Hub {
	dir := t.TempDir()
	return &Hub{home: dir, configDir: filepath.Join(dir, ".config/mtty"), cacheDir: filepath.Join(dir, ".cache")}
}

func put(t *testing.T, path, text string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(text), 0o600); err != nil {
		t.Fatal(err)
	}
}

// An account shares chats and settings, never a sign-in, and its removal leaves the shared ones.
func TestAgentAccountFolder(t *testing.T) {
	h := accountHub(t)
	main := filepath.Join(h.home, ".codex")
	put(t, filepath.Join(main, "auth.json"), `{"main":"login"}`)
	put(t, filepath.Join(main, "sessions/2026/old.jsonl"), "old chat")
	if err := h.addAgentAccount("codex", "Work Plan"); err != nil {
		t.Fatal(err)
	}
	if h.addAgentAccount("codex", "work plan") == nil {
		t.Fatal("a second account with that name")
	}
	dir := h.accountFolder("codex", "work-plan")
	if _, err := os.Lstat(filepath.Join(dir, "auth.json")); err == nil {
		t.Fatal("the account has the sign-in of the main one")
	}
	if h.accountSignedIn("codex", "work-plan") || !h.accountSignedIn("codex", "main") {
		t.Fatal("sign-in state")
	}
	// What the program writes through the links lands in the main folder, also a file that was not there yet.
	put(t, filepath.Join(dir, "sessions/2026/new.jsonl"), "new chat")
	put(t, filepath.Join(dir, "config.toml"), "model = 1")
	put(t, filepath.Join(dir, "auth.json"), `{"work":"login"}`)
	h.sessions = map[string]*SessionInfo{"a": {Window: "codex"}}
	if h.removeAgentAccount("codex", "", "work-plan") == nil {
		t.Fatal("removed under an open chat")
	}
	h.sessions = nil
	if err := h.removeAgentAccount("codex", "", "work-plan"); err != nil {
		t.Fatal(err)
	}
	if pathExists(dir) {
		t.Fatal("the sign-in of the account stayed")
	}
	for _, f := range []string{"auth.json", "sessions/2026/old.jsonl", "sessions/2026/new.jsonl", "config.toml"} {
		if !pathExists(filepath.Join(main, f)) {
			t.Fatal("lost " + f)
		}
	}
	for _, id := range []string{"main", "..", "../..", ""} {
		if h.removeAgentAccount("codex", "", id) == nil {
			t.Fatal("removed " + id)
		}
	}
}

func TestAgentAccountShell(t *testing.T) {
	h := accountHub(t)
	if got := h.accountShell("codex", "codex"); got != "codex" {
		t.Fatal(got)
	}
	if err := h.addAgentAccount("codex", "b"); err != nil {
		t.Fatal(err)
	}
	if err := h.useAgentAccount("codex", "", "b"); err != nil {
		t.Fatal(err)
	}
	out, err := exec.Command("sh", "-c", h.accountShell("codex", `echo "$CODEX_HOME|$CODEX_SQLITE_HOME"`)+`; echo "after=$CODEX_HOME$CODEX_SQLITE_HOME"`).Output()
	want := h.accountFolder("codex", "b") + "|" + filepath.Join(h.home, ".codex") + "\nafter=\n"
	if err != nil || string(out) != want {
		t.Fatalf("%q %v", out, err)
	}
	if h.accountShell("claude", "claude") != "claude" || h.useAgentAccount("codex", "", "nobody") == nil {
		t.Fatal("an account that is not there")
	}
	// A file that was edited by hand cannot point a command or Remove outside the accounts.
	put(t, h.agentAccountsPath(), `{"codex":{"active":"../..","list":[{"id":"../..","name":"x"}]}}`)
	if set := h.agentAccountSet("codex"); set.Active != "" || len(set.List) != 0 {
		t.Fatalf("%+v", set)
	}
	// One that does not parse stays as it is.
	put(t, h.agentAccountsPath(), "{broken")
	if h.addAgentAccount("codex", "c") == nil {
		t.Fatal("wrote over a broken file")
	}
	if b, _ := os.ReadFile(h.agentAccountsPath()); string(b) != "{broken" {
		t.Fatal(string(b))
	}
}

func TestOpenCodeAccounts(t *testing.T) {
	list, err := parseOpenCodeAccounts(`[{"id":"opencode-go","name":"OpenCode Go","connections":[
		{"type":"credential","id":"cred_1","label":"Work"},{"type":"credential","id":"cred_2","label":"Home"},{"type":"env","name":"OPENCODE_API_KEY"}]}]`)
	if err != nil || len(list) != 3 {
		t.Fatal(list, err)
	}
	if list[0]["active"] != true || list[1]["active"] != false || list[2]["active"] != false || list[2]["id"] != "" || list[1]["name"] != "Home" {
		t.Fatal(list)
	}
	for _, bad := range [][2]string{{"--help", "cred_1"}, {"opencode-go", "-x"}, {"opencode-go", ""}, {"a;b", "cred_1"}} {
		if openCodeArgs(bad[0], bad[1]) == nil {
			t.Fatal("took " + strings.Join(bad[:], " "))
		}
	}
}

func TestAccountUsage(t *testing.T) {
	h := accountHub(t)
	row := func(at int64, used int) []Msg {
		return []Msg{{"harness": "codex", "agent": "codex", "name": "Codex", "fiveHour": used, "at": at}}
	}
	if got := h.accountUsage(row(1, 1)); len(got) != 1 || got[0]["name"] != "Codex" {
		t.Fatal("one account: the row stays", got)
	}
	if err := h.addAgentAccount("codex", "B"); err != nil {
		t.Fatal(err)
	}
	h.accountUsage(row(5, 80)) // the numbers of the main one
	if err := h.useAgentAccount("codex", "", "b"); err != nil {
		t.Fatal(err)
	}
	got := h.accountUsage(row(5, 80)) // still the last numbers of the main one: not those of B
	if len(got) != 2 || got[0]["harness"] != "codex" || got[0]["name"] != "Codex · B" || got[0]["fiveHour"] != nil {
		t.Fatal(got)
	}
	if got[1]["harness"] != "codex_main" || got[1]["name"] != "Codex · Main" || got[1]["fiveHour"] != float64(80) {
		t.Fatal(got)
	}
}
