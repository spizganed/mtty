package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestDelegateCallIsACard(t *testing.T) {
	card := func(name string, input map[string]any) []any {
		i := toolItem(map[string]any{"name": name, "input": input})
		in := i["input"].(map[string]any)
		return []any{i["subagent"], i["harness"], i["model"], i["effort"], in["role"]}
	}
	bash := func(cmd string) []any { return card("Bash", map[string]any{"command": cmd}) }
	none := []any{nil, nil, nil, nil, nil}
	same(t, "flags", bash(`mtty-delegate antigravity --role "Voice advice" --model gemini-4-neon-medium --bg "Advice only.`+"\n"+`Use --effort low" 2>&1 | tail -5`),
		[]any{true, "antigravity", "gemini-4-neon", "medium", "Voice advice"})
	same(t, "after a cd", bash(`cd /x && mtty-delegate codex --effort=high 'fix it'`), []any{true, "codex", nil, "high", nil})
	same(t, "a time limit", bash(`X=1 timeout -k 5 290s mtty-delegate antigravity --role "Names" x`), []any{true, "antigravity", nil, nil, "Names"})
	same(t, "wait", bash("mtty-delegate wait del-1"), none)
	same(t, "help", bash("mtty-delegate --help"), none)
	same(t, "only the words", bash("rg -n 'mtty-delegate claude' docs"), none)
	same(t, "mcp", card("mcp__phone__delegate", map[string]any{"harness": "pi", "role": "Look", "prompt": "x"}), []any{true, "pi", nil, nil, "Look"})
	same(t, "mcp start", card("mcp__mtty__delegate", map[string]any{"action": "start", "agent": "codex", "role": "Look", "prompt": "x"}), []any{true, "codex", nil, nil, "Look"})
	same(t, "mcp wait", card("mcp__mtty__delegate", map[string]any{"action": "wait", "agent": "codex", "id": "del-1"}), none)
	same(t, "mcp status", card("mcp__phone__delegate_status", map[string]any{"id": "del-1"}), none)
}

func TestDelegateResultAndPage(t *testing.T) {
	out := parseClaudeChatLine(`{"type":"user","uuid":"r","message":{"content":[{"type":"tool_result","tool_use_id":"t1","content":"[mtty-delegate:del-a-1:codex] Started in background (pid 1)"}]}}`)
	same(t, "the run of the call", []any{out[0]["tool"], out[0]["delegateId"]}, []any{"t1", "del-a-1"})

	h := chatHub(t)
	dir := filepath.Join(h.delegatesRoot(), "s")
	chatWrite(t, filepath.Join(dir, "del-a-1.meta.json"), Msg{"id": "del-a-1", "session": "s", "harness": "codex", "role": "Look", "model": "m", "done": true})
	reply := func(tokens int, block string) Msg {
		return Msg{"type": "assistant", "uuid": "a", "timestamp": "2026-12-27T06:00:00Z", "message": map[string]any{"id": "m1", "model": "big", "usage": map[string]any{"input_tokens": tokens},
			"content": []any{map[string]any{"type": block, "id": "t" + block, "name": "Bash", "input": map[string]any{}, "text": ""}}}}
	}
	chatWrite(t, filepath.Join(dir, "del-a-1.jsonl"), chatUser("1", "find it"), reply(10, "text"), reply(40, "tool_use"))
	h.keepContextSize("big", 1000)
	p := h.delegatePage("s", "del-a-1")
	same(t, "page", []any{p["found"], p["title"], p["done"], p["harness"], p["model"], p["delegateId"], chatTexts(p["items"].([]Msg))}, []any{true, "Look", true, "codex", "m", "del-a-1", "find it|"})
	st := p["stats"].(Msg)
	same(t, "numbers", []any{st["turns"], st["toolCalls"], st["model"], st["contextUsed"], st["contextWindow"], st["cacheTtl"]}, []any{1, 1, "big", int64(40), int64(1000), "5m"})
	same(t, "a call of the agent itself", h.delegatePage("s", "toolu_1") == nil, true)
}

func TestCodexUpdate(t *testing.T) {
	home := t.TempDir()
	version := func(m Msg) { chatWrite(t, filepath.Join(home, ".codex/version.json"), m) }
	chatWrite(t, filepath.Join(home, ".local/lib/node_modules/@openai/codex/package.json"), Msg{"version": "0.9.0"})
	same(t, "never looked", codexUpdate(home), nil)
	version(Msg{"latest_version": "0.10.0"})
	same(t, "newer", codexUpdate(home), Msg{"agent": "codex", "name": "Codex", "version": "0.10.0", "have": "0.9.0"})
}

func TestDlgResultOver16MB(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "s")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	big := strings.Repeat("x", 16<<20+1024)
	line := `{"type":"assistant","message":{"content":[{"type":"text","text":"` + big + `"}]}}` + "\n"
	if err := os.WriteFile(filepath.Join(dir, "del-big.jsonl"), []byte(line), 0o600); err != nil {
		t.Fatal(err)
	}
	got := dlgResult(root, "s", Msg{"id": "del-big"})
	same(t, "full text over 16 MB", len(got), len(big))
}

func TestDelegateSubagentsAllHarnesses(t *testing.T) {
	home := cliHome(t)
	conf := filepath.Join(home, ".config", "mtty")
	writeFile(t, filepath.Join(conf, "omp.sh"), "#!/bin/sh\necho omp \"$@\"\n", 0o700)
	writeFile(t, filepath.Join(conf, "pimono.sh"), "#!/bin/sh\necho pi \"$@\"\n", 0o700)
	// Existing user hook in ~/.gemini/config/hooks.json must be preserved.
	hooksPath := filepath.Join(home, ".gemini", "config", "hooks.json")
	writeFile(t, hooksPath, `{"user-hook":{"Stop":[{"type":"command","command":"true"}]}}`, 0o600)

	// 1. Default off: every harness blocks native subagents and sets MTTY_NO_SUBAGENTS=1.
	for _, h := range dlgHarnesses {
		work := filepath.Join(t.TempDir(), h)
		baseEnv := map[string]string{"PATH": os.Getenv("PATH"), "OPENCODE_CONFIG_CONTENT": `{"model":"x","permission":{"read":"allow"}}`}
		c, err := dlgCommand(&dlgOpts{harness: h, prompt: "hi"}, work, baseEnv)
		if err != nil {
			t.Fatalf("%s: %v", h, err)
		}
		same(t, h+" env", c.env[dlgNoSubagentsEnv], "1")
		switch h {
		case "claude":
			has(t, "claude disallowedTools", strings.Join(c.args, " "), "--disallowedTools "+claudeNoSubTools)
		case "codex":
			has(t, "codex acp wrap", c.env["MTTY_AGY_COMMAND"], "codex-acp-wrap.sh")
			has(t, "codex disable flags", readText(t, filepath.Join(work, "codex-wrap.sh")), "--disable multi_agent --disable multi_agent_v2")
		case "opencode":
			var cfg map[string]any
			if err := json.Unmarshal([]byte(c.env["OPENCODE_CONFIG_CONTENT"]), &cfg); err != nil {
				t.Fatalf("opencode json: %v", err)
			}
			same(t, "opencode keeps user key", cfg["model"], "x")
			perm := mapOf(cfg["permission"])
			same(t, "opencode keeps user perm", perm["read"], "allow")
			same(t, "opencode denies task", perm["task"], "deny")
			same(t, "opencode denies subagent", perm["subagent"], "deny")
			same(t, "opencode denies delegate", perm["delegate"], "deny")
		case "antigravity":
			var hooks map[string]any
			if err := json.Unmarshal([]byte(readText(t, hooksPath)), &hooks); err != nil {
				t.Fatalf("hooks.json: %v", err)
			}
			if hooks["user-hook"] == nil || hooks[agyDelegateHookKey] == nil {
				t.Fatalf("hooks.json missing user or mtty hook: %v", hooks)
			}
		case "pi":
			has(t, "omp wrapper keeps basename", filepath.Base(c.env["MTTY_PI_SCRIPT"]), "omp.sh")
			has(t, "omp tools list", readText(t, c.env["MTTY_PI_SCRIPT"]), "--tools="+ompNoSubTools)
		case "pimono":
			has(t, "pi wrapper keeps basename", filepath.Base(c.env["MTTY_PI_SCRIPT"]), "pimono.sh")
			has(t, "pi exclude-tools", readText(t, c.env["MTTY_PI_SCRIPT"]), "--exclude-tools")
		case "hermes":
			same(t, "hermes toolsets", c.env["HERMES_TUI_TOOLSETS"], hermesNoSubTools)
		}
	}

	// 2. --subagents allows subagents for this run.
	for _, h := range dlgHarnesses {
		work := filepath.Join(t.TempDir(), h+"-allow")
		c, err := dlgCommand(&dlgOpts{harness: h, prompt: "hi", subagents: true}, work, map[string]string{"PATH": os.Getenv("PATH")})
		if err != nil {
			t.Fatalf("%s allow: %v", h, err)
		}
		same(t, h+" allow env", c.env[dlgNoSubagentsEnv], "0")
		if h == "claude" && strings.Contains(strings.Join(c.args, " "), "--disallowedTools") {
			t.Fatalf("claude --subagents should not pass --disallowedTools: %v", c.args)
		}
		if h == "hermes" && c.env["HERMES_TUI_TOOLSETS"] != "" {
			t.Fatalf("hermes --subagents should not pin toolsets")
		}
	}

	// 3. Escalation prevention: when parent env already has MTTY_NO_SUBAGENTS=1, --subagents cannot bypass it.
	c, err := dlgCommand(&dlgOpts{harness: "claude", prompt: "hi", subagents: true}, t.TempDir(), map[string]string{"PATH": os.Getenv("PATH"), dlgNoSubagentsEnv: "1"})
	if err != nil {
		t.Fatal(err)
	}
	same(t, "no escalation env", c.env[dlgNoSubagentsEnv], "1")
	has(t, "no escalation claude", strings.Join(c.args, " "), "--disallowedTools")

	// 4. Nested mtty-delegate is refused when MTTY_NO_SUBAGENTS=1 (even with --subagents).
	t.Setenv(dlgNoSubagentsEnv, "1")
	code, _, errOut := capture(t, "", func() int { return runDelegate([]string{"codex", "--subagents", "hi"}) })
	same(t, "nested refused code", code, 1)
	has(t, "nested refused msg", errOut, dlgNoSubagentsText)

	// 5. parseDlgArgs and delegateArgv propagate --subagents.
	parsed := parseDlgArgs([]string{"codex", "--subagents", "--role", "Test", "do", "it"})
	same(t, "parsed subagents", parsed.subagents, true)
	has(t, "delegateArgv subagents", strings.Join(delegateArgv(Msg{"harness": "codex", "prompt": "hi", "subagents": true}, "/tmp"), " "), "--subagents")
	if strings.Contains(strings.Join(delegateArgv(Msg{"harness": "codex", "prompt": "hi"}, "/tmp"), " "), "--subagents") {
		t.Fatal("delegateArgv should omit --subagents by default")
	}

	// 6. Data loss protection: corrupt hooks.json is never overwritten.
	writeFile(t, hooksPath, "{corrupt", 0o600)
	if err := ensureAgyDelegateHook(home); err == nil {
		t.Fatal("expected error on corrupt hooks.json")
	}
	same(t, "corrupt hooks.json untouched", readText(t, hooksPath), "{corrupt")
}
