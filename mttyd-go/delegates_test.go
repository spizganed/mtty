package main

import (
	"encoding/json"
	"os"
	"os/exec"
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
			// No list of tools: a list hides the tools that the user added, and omp refuses a name that it does not have.
			script := readText(t, c.env["MTTY_PI_SCRIPT"])
			has(t, "omp loads the block", script, "--config '"+work+"/no-subagents.yml' -e '"+work+"/no-subagents.js'")
			same(t, "omp has no list of tools", strings.Contains(script, "--tools"), false)
			has(t, "omp depth", readText(t, filepath.Join(work, "no-subagents.yml")), "maxRecursionDepth: 0")
			ompBlockCheck(t, filepath.Join(work, "no-subagents.js"))
		case "pimono":
			has(t, "pi wrapper keeps basename", filepath.Base(c.env["MTTY_PI_SCRIPT"]), "pimono.sh")
			has(t, "pi exclude-tools", readText(t, c.env["MTTY_PI_SCRIPT"]), "--exclude-tools")
		case "hermes":
			same(t, "hermes keeps its env", c.env["HERMES_TUI_TOOLSETS"], "")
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
		if h == "hermes" && c.env["MTTY_AGY_COMMAND"] != "" {
			t.Fatalf("hermes --subagents should start hermes itself")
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

// ompBlockCheck loads the extension as Oh My Pi does and looks at what it leaves.
func ompBlockCheck(t *testing.T, ext string) {
	t.Helper()
	node, err := exec.LookPath("node")
	if err != nil {
		t.Log("no node: the extension did not run")
		return
	}
	const js = `import { readFileSync } from "node:fs";
const { default: load } = await import("data:text/javascript," + encodeURIComponent(readFileSync(process.argv[1], "utf8")));
let on = ["read", "task", "my_tool", "mcp__mtty_delegate", "task_list"]; const events = {};
load({ getActiveTools: () => on, setActiveTools: async (t) => { on = t; }, on: (e, f) => { events[e] = f; } });
await events.session_start();
const blocked = (toolName) => !!events.tool_call({ toolName })?.block;
console.log(on.join(), blocked("task"), blocked("mcp__mtty_delegate"), blocked("my_tool"));`
	out, err := exec.Command(node, "--input-type=module", "-e", js, ext).CombinedOutput()
	if err != nil {
		t.Fatalf("extension: %v %s", err, out)
	}
	same(t, "omp tools that stay", strings.TrimSpace(string(out)), "read,my_tool,task_list true true false")
}

// The tools of a Hermes chat go to its gateway in session.create: the delegate asks for those of the user without the ones
// that start helpers. A Hermes that cannot do that is an error, not a delegate with helpers.
func TestHermesDelegateAsksForItsTools(t *testing.T) {
	python, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("no python3")
	}
	home := cliHome(t)
	src := filepath.Join(home, "src")
	for name, text := range map[string]string{
		"hermes_cli/__init__.py":     "",
		"hermes_cli/gateway_chat.py": "def env_launch_flags():\n    return {'yolo': True}\n",
		"hermes_cli/config.py":       "def load_config():\n    return {}\n",
		"hermes_cli/plugins.py":      "def discover_plugins():\n    pass\n",
		"tools/__init__.py":          "",
		"tools/toolsets.py": "SETS = {'file': ['read_file'], 'mine': ['my_tool'], 'delegation': ['delegate_task'], 'all_in': ['x', 'delegate_task']}\n" +
			"def _get_platform_tools(config, platform):\n    return set(SETS) if platform == 'acp' else set()\n" +
			"def resolve_toolset(name):\n    return SETS[name]\n",
		"hermes_cli/main.py": "import json, os, sys\nfrom hermes_cli.gateway_chat import env_launch_flags\n" +
			"print(json.dumps([sys.argv[1:], env_launch_flags(), [k for k in ('MTTY_NO_SUBAGENTS', 'MTTY_HELPER_DEPTH') if k in os.environ]]))\n",
	} {
		writeFile(t, filepath.Join(src, name), text, 0o600)
	}
	code := "import sys, runpy; sys.path.insert(0, '" + src + "'); runpy.run_module('hermes_cli.main', run_name='__main__', alter_sys=True)"
	argv, _ := json.Marshal([]string{python, "-I", "-c", code})
	bin := filepath.Join(home, ".local", "bin", "hermes")
	writeFile(t, bin, "#!/bin/sh\n[ \"$1\" = --print-runtime-command ] && cat <<'E'\n"+string(argv)+"\nE\n", 0o700)
	env := map[string]string{"PATH": os.Getenv("PATH"), dlgDepthEnv: "1"}

	c, err := dlgCommand(&dlgOpts{harness: "hermes", prompt: "hi"}, filepath.Join(t.TempDir(), "it's"), env)
	if err != nil {
		t.Fatal(err)
	}
	cmd := exec.Command(c.env["MTTY_AGY_COMMAND"], "acp")
	cmd.Env = mapToEnvSlice(c.env)
	out, err := cmd.CombinedOutput()
	if err != nil {
		t.Fatalf("%v %s", err, out)
	}
	same(t, "what Hermes gets", strings.TrimSpace(string(out)),
		`[["acp"], {"yolo": true, "toolsets": ["file", "mine"], "client_env": {"`+dlgAloneToolEnv+`": "1"}}, []]`)

	writeFile(t, bin, "#!/bin/sh\necho unknown option >&2; exit 2\n", 0o700)
	if _, err := dlgCommand(&dlgOpts{harness: "hermes", prompt: "hi"}, t.TempDir(), env); err == nil {
		t.Fatal("a Hermes without the option must be an error")
	}
	// The mark that comes through the gateway blocks as the usual one does.
	t.Setenv(dlgAloneToolEnv, "1")
	exit, _, errOut := capture(t, "", func() int { return runDelegate([]string{"codex", "--subagents", "hi"}) })
	same(t, "nested refused", exit, 1)
	has(t, "nested refused text", errOut, dlgNoSubagentsText)
}
