package main

import (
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
