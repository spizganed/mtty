package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// pcSettingsSet sends one change and gives its `settings-res` number n.
func pcSettingsSet(t *testing.T, h *Hub, pc *Client, n int, what, key string, value any, harness ...string) Msg {
	t.Helper()
	m := Msg{"t": "settings-set", "id": float64(n), "what": what, "key": key, "value": value}
	if len(harness) > 0 {
		m["harness"] = harness[0]
	}
	h.Dispatch(pc, m)
	return keyNext(t, pc, "settings-res", n)
}

func TestSettingsOfAPCAreOnlyTheAllowedOnes(t *testing.T) {
	h, app, pc, _ := keyPCHub(t)
	file := filepath.Join(h.home, ".claude", "settings.json")
	if err := os.MkdirAll(filepath.Dir(file), 0o700); err != nil {
		t.Fatal(err)
	}
	const before = `{"theme":"dark","permissions":{"allow":["SECRET-RULE"]},"enabledPlugins":{"SECRET-PLUGIN":true},"apiKeyHelper":"SECRET-HELPER"}`
	if err := os.WriteFile(file, []byte(before), 0o600); err != nil {
		t.Fatal(err)
	}
	h.Dispatch(pc, Msg{"t": "settings"})
	state := keyNext(t, pc, "settings", 1)
	b, _ := json.Marshal(state)
	for _, s := range []string{"SECRET", "permissions", "enabledPlugins", "trustedWorkspaces", "skipDangerous", "plugins"} {
		same(t, s, strings.Contains(string(b), s), false)
	}
	claude := mapOf(mapOf(state["agents"])["claude"])
	same(t, "the theme", mapOf(claude["values"])["theme"], "dark")

	n := 0
	for _, bad := range []struct {
		what, key, harness string
		value              any
	}{
		{"agent", "permissions", "claude", map[string]any{"allow": []any{"Bash"}}},
		{"agent", "skipDangerousModePermissionPrompt", "claude", true},
		{"agent", "enabledPlugins", "claude", map[string]any{"p": true}},
		{"agent", "trustedWorkspaces", "antigravity", []any{"/"}},
		{"agent", "theme", "claude", "pink"},
		{"agent", "theme", "claude", true},
		{"agent", "model", "claude", "made-up"},
		{"agent", "autoMemoryEnabled", "claude", "yes"},
		{"agent", "theme", "codex", "dark"},
		{"chat", "guard", "", "off"},
		{"chat", "stepLimit", "", -1.0},
		{"chat", "stepLimit", "", 1.5},
		{"chat", "askMinutes", "", 100000.0},
		{"chat", "bypass", "", true},
		{"tool", "nope", "", true},
		{"tool", "location", "", "on"},
		{"files", "x", "", true},
	} {
		n++
		r := pcSettingsSet(t, h, pc, n, bad.what, bad.key, bad.value, bad.harness)
		same(t, bad.what+" "+bad.key, r["ok"], false)
	}
	after, _ := os.ReadFile(file)
	same(t, "the file", string(after), before)
	same(t, "no question", len(keyGot(app, "key-ask")), 0)

	// The messages of the app stay closed for a PC.
	for i, typ := range []string{"chat-prefs", "agent-tools-set", "agent_config", "set-subagent-timeout"} {
		h.Dispatch(pc, Msg{"t": typ, "guard": true, "id": "alerts", "on": true, "harness": "claude", "minutes": 1.0})
		same(t, typ, keyNext(t, pc, "error", i+1)["error"], "That works only on the phone.")
	}

	same(t, "a theme", pcSettingsSet(t, h, pc, n+1, "agent", "theme", "light", "claude")["ok"], true)
	coreWait(t, "the new state", func() bool {
		got := keyGot(pc, "settings")
		return mapOf(mapOf(mapOf(got[len(got)-1]["agents"])["claude"])["values"])["theme"] == "light"
	})
}

func TestSettingsThatOpenMoreWaitForThePhone(t *testing.T) {
	h, app, pc, _ := keyPCHub(t)
	h.Dispatch(app, Msg{"t": "chat-prefs", "guard": true})
	guard := func() bool { return h.chatPrefs()["guard"] == true }
	same(t, "on", guard(), true)
	// A change in the app reaches the PC.
	same(t, "told", mapOf(keyNext(t, pc, "settings", 1)["chat"])["guard"], true)

	// The other way round needs no tap.
	same(t, "step limit", pcSettingsSet(t, h, pc, 1, "chat", "stepLimit", 100.0)["ok"], true)
	same(t, "tool off", pcSettingsSet(t, h, pc, 2, "tool", "location", false)["ok"], true)
	same(t, "no question", len(keyGot(app, "key-ask")), 0)

	answer := func(n int, ok bool) Msg {
		ask := keyNext(t, app, "key-ask", n)
		h.Dispatch(app, Msg{"t": "key-answer", "req": ask["req"], "tag": ask["tag"], "wait": true})
		h.Dispatch(app, Msg{"t": "key-answer", "req": ask["req"], "tag": "wrong", "ok": true})
		h.Dispatch(app, Msg{"t": "key-answer", "req": ask["req"], "tag": ask["tag"], "ok": ok})
		return ask
	}
	h.Dispatch(pc, Msg{"t": "settings-set", "id": 3.0, "what": "chat", "key": "guard", "value": false, "pc": "Your phone"})
	ask := answer(1, false)
	same(t, "the question", []any{ask["what"], ask["pc"], ask["set"]}, []any{"pc-setting", "Firefox on Linux", "guard"})
	same(t, "waits", keyNext(t, pc, "settings-res", 3)["wait"], true)
	same(t, "no", keyNext(t, pc, "settings-res", 4)["ok"], false)
	same(t, "still on", guard(), true)

	h.Dispatch(pc, Msg{"t": "settings-set", "id": 4.0, "what": "chat", "key": "guard", "value": false})
	answer(2, true)
	same(t, "yes", keyNext(t, pc, "settings-res", 6)["ok"], true)
	same(t, "off", guard(), false)
	coreWait(t, "the app hears it", func() bool {
		got := keyGot(app, "chat-prefs")
		return got[len(got)-1]["guard"] == false
	})

	h.Dispatch(pc, Msg{"t": "settings-set", "id": 5.0, "what": "tool", "key": "location", "value": true})
	ask = answer(3, true)
	same(t, "the tool", []any{ask["set"], ask["tool"]}, []any{"tool", "location"})
	same(t, "yes", keyNext(t, pc, "settings-res", 8)["ok"], true)
	same(t, "on", toolsOff(h.configDir)["location"], false)

	// A PC that the user removed changes nothing, also when the yes was on its way.
	h.Dispatch(pc, Msg{"t": "settings-set", "id": 6.0, "what": "chat", "key": "checkpoints", "value": false})
	keyNext(t, app, "key-ask", 4)
	h.web.mu.Lock()
	h.web.conf.PCs = h.web.conf.PCs[1:]
	h.web.mu.Unlock()
	answer(4, true)
	time.Sleep(100 * time.Millisecond)
	same(t, "kept", h.chatPrefs()["checkpoints"] != false, true)
}
