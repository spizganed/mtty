package main

import (
	"encoding/json"
	"path/filepath"
	"strings"
	"testing"
)

func TestMCPOfAllAccounts(t *testing.T) {
	h := coreHub(t)
	main, second := filepath.Join(h.home, ".claude.json"), filepath.Join(h.home, ".claude-two/.claude.json")
	project := filepath.Join(h.home, "p")
	writeText(t, filepath.Join(h.configDir, "claude-accounts.json"), `{"accounts":[{"id":"two","name":"Two","dir":"$HOME/.claude-two"},{"id":"gone","name":"Gone","dir":"$HOME/.claude-gone"}]}`)
	writeText(t, main, `{"claudeAiMcpEverConnected":["claude.ai Gmail"],"mcpServers":{"a":{"command":"x","env":{"KEY":"secret1"}}},"projects":{"`+project+`":{"mcpServers":{"local":{"command":"l","env":{"T":"secret2"}}}}}}`)
	writeText(t, second, `{"big":12345678901234567890,"claudeAiMcpEverConnected":["claude.ai Gmail","claude.ai Drive"],"mcpServers":{"b":{"url":"https://b","headers":{"Auth":"secret3"}}}}`)
	writeText(t, filepath.Join(project, ".mcp.json"), `{"mcpServers":{"shared":{"command":"s"}}}`)
	list := func(r Msg) string {
		if b, _ := json.Marshal(r); r["error"] != nil || strings.Contains(string(b), "secret") {
			t.Errorf("%s", b)
		}
		var l []string
		for _, s := range r["servers"].([]Msg) {
			name := s.Str("from") + "/" + s.Str("name")
			if s["enabled"] != true {
				name += " off"
			}
			l = append(l, strings.Replace(name, project, "P", 1))
		}
		return strings.Join(l, " ")
	}
	ask := func(action, name string, more Msg) Msg {
		m := Msg{"harness": "claude", "action": action, "name": name}
		for k, v := range more {
			m[k] = v
		}
		return h.mcpRequest(m)
	}
	const rest = " claude.ai/Gmail claude.ai/Drive P/local P/shared"
	same(t, "list", list(ask("list", "", nil)), "mtty/mtty /a /b"+rest)
	same(t, "a list writes nothing", strings.Contains(readText(t, second), "secret1"), false)

	same(t, "add", list(ask("save", "c", Msg{"command": "y"})), "mtty/mtty /a /b /c"+rest)
	same(t, "off", list(ask("toggle", "a", Msg{"enabled": false})), "mtty/mtty /b /c /a off"+rest)
	same(t, "rename", list(ask("save", "d", Msg{"oldName": "a", "command": "z", "env": map[string]any{"KEY": nil}})), "mtty/mtty /b /c /d off"+rest)
	for _, f := range []string{main, second} {
		doc := ceReadJSONMap(f)
		same(t, "c in "+f, mapOf(mapOf(doc["mcpServers"])["c"])["command"], "y")
		same(t, "d in "+f, mapOf(mapOf(mapOf(doc[mcpDisabled])["d"])["env"])["KEY"], "secret1")
	}
	same(t, "the other keys stay", strings.Contains(readText(t, second), "12345678901234567890"), true)
	same(t, "remove", list(ask("remove", "b", nil)), "mtty/mtty /c /d off"+rest)
	same(t, "a built-in name", ask("save", "mtty", Msg{"command": "y"})["error"] != nil, true)

	// A broken file of one account: no file changes.
	writeText(t, second, "{broken")
	before := readText(t, main)
	r := ask("remove", "c", nil)
	same(t, "broken", []any{r["error"] != nil, readText(t, main) == before, readText(t, second)}, []any{true, true, "{broken"})
	same(t, "no folder for an account that is gone", pathExists(filepath.Join(h.home, ".claude-gone")), false)

}

func TestCLISettings(t *testing.T) {
	h := coreHub(t)
	writeText(t, filepath.Join(h.home, ".claude/settings.json"), `{"enabledPlugins":{"a":true,"b":["1.x"]}}`)
	writeText(t, filepath.Join(h.cacheDir, "agy-models.json"), `[{"id":"n","name":"Gemini Neon","efforts":["low","xhigh"]},{"id":"o","name":"Orchestrator (Neon)","efforts":[]}]`)
	field := func(harness, key string, set map[string]any) Msg {
		for _, f := range h.agentConfigRequest(Msg{"harness": harness, "set": set})["fields"].([]Msg) {
			if f["key"] == key {
				return f
			}
		}
		return nil
	}
	f := field("claude", "enabledPlugins", map[string]any{"enabledPlugins": map[string]any{"a": false}})
	same(t, "one plugin off", f["value"], map[string]any{"a": false, "b": true})
	same(t, "the versions stay", strings.Contains(readText(t, filepath.Join(h.home, ".claude/settings.json")), "1.x"), true)
	same(t, "Claude models", field("claude", "model", nil)["options"].([]string)[:2], []string{"opus", "sonnet"})
	same(t, "Antigravity models", field("antigravity", "model", nil)["options"], []string{"Gemini Neon (Low)", "Gemini Neon (XHigh)", "Orchestrator (Neon)"})

	// The second file does not parse: the first one does not change.
	config := filepath.Join(h.home, ".gemini/config/config.json")
	writeText(t, config, `{}`)
	writeText(t, filepath.Join(h.home, ".gemini/antigravity-cli/settings.json"), "{broken")
	r := h.agentConfigRequest(Msg{"harness": "antigravity", "set": map[string]any{"showTips": true, "plugins": map[string]any{"p": true}}})
	same(t, "both files or none", []any{r["error"] != nil, readText(t, config)}, []any{true, "{}"})
}

func TestUpdateScriptHalves(t *testing.T) {
	have := []string{"claude"}
	for what, want := range map[string][]string{
		"":         {"Updating the package list", "Upgrading the packages", "Updating Claude Code"},
		"packages": {"Updating the package list", "Upgrading the packages"},
		"agents":   {"Updating Claude Code"},
	} {
		_, steps := updateScript(have, "apt", what)
		same(t, "steps "+what, steps, want)
	}
	same(t, "upgradable", upgradable("Inst base-files [14] (15 Ubuntu:26.04 [arm64])\nConf base-files (15)\nRemv x\nInst git (2)\n"), []string{"base-files", "git"})
}
