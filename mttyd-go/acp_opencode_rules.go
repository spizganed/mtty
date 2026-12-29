package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"slices"
)

// OpenCode allows every tool by its own default. A chat asks it to ask, and the bridge answers by the permission mode of the
// chat (all of them with "Never ask"). OpenCode 2 reads "permissions", a list where the last rule that fits wins. Before 2 it
// is "permission", an object by tool. The rules of the user come after those of mtty, so they win, and a deny stays a deny.

func ocRule(action, resource, effect string) any {
	return map[string]any{"action": action, "resource": resource, "effect": effect}
}

// ocFree: what never asks: it changes nothing, or it is a tool of mtty, which asks by itself where it must.
var ocFree = []string{"read", "glob", "grep", "list", "lsp", "question", "skill", "subagent", "todowrite", "todoread", "websearch", "plan_*", "opencode_list_mcp_resources", "mtty_*"}

func ocAskRules() []any {
	rules := []any{ocRule("*", "*", "ask")}
	for _, a := range ocFree {
		rules = append(rules, ocRule(a, "*", "allow"))
	}
	// The base rules of OpenCode for secrets, which the free read above would undo.
	return append(rules, ocRule("read", "*.env", "ask"), ocRule("read", "*.env.*", "ask"), ocRule("read", "*.env.example", "allow"))
}

// ocOldNames: the tools that OpenCode 2 names anew.
var ocOldNames = map[string]string{"bash": "shell", "task": "subagent", "write": "edit", "patch": "edit", "multiedit": "edit"}

// ocRulesOf gives the rules in the text of a config, in their order, the names of the tools in its old "permission", and if
// it has the new "permissions".
func ocRulesOf(text string) (rules []any, old []string, isNew bool) {
	n, err := parseJSONC(text)
	if err != nil {
		return nil, nil, false
	}
	if p := n.kids["permission"]; p != nil {
		if all, ok := p.val.(string); ok {
			rules, old = append(rules, ocRule("*", "*", all)), append(old, "*")
		}
		for _, tool := range p.order {
			old = append(old, tool)
			name := tool
			if s := ocOldNames[tool]; s != "" {
				name = s
			}
			if effect, ok := p.kids[tool].val.(string); ok {
				rules = append(rules, ocRule(name, "*", effect))
			}
			for _, pattern := range p.kids[tool].order {
				if effect, ok := p.kids[tool].kids[pattern].val.(string); ok {
					rules = append(rules, ocRule(name, pattern, effect))
				}
			}
		}
	}
	if p := n.kids["permissions"]; p != nil {
		isNew = true
		rules = append(rules, listOf(numbers(p.val))...)
	}
	return rules, old, isNew
}

// ocConfigFiles are the config files that OpenCode reads for a folder, the weakest first.
func ocConfigFiles(env map[string]string, cwd, home string) []string {
	conf := filepath.Join(home, ".config")
	if x := env["XDG_CONFIG_HOME"]; x != "" {
		conf = x
	}
	files := []string{filepath.Join(conf, "opencode", "config.json"), filepath.Join(conf, "opencode", "opencode.json"), filepath.Join(conf, "opencode", "opencode.jsonc")}
	if f := env["OPENCODE_CONFIG"]; f != "" {
		files = append(files, f)
	}
	var dirs []string
	for d := filepath.Clean(cwd); ; d = filepath.Dir(d) {
		dirs = append(dirs, d)
		if d == filepath.Dir(d) {
			break
		}
	}
	slices.Reverse(dirs)
	for _, sub := range []string{"", ".opencode"} {
		for _, d := range dirs {
			files = append(files, filepath.Join(d, sub, "opencode.json"), filepath.Join(d, sub, "opencode.jsonc"))
		}
	}
	return files
}

// openCodeAsks is OPENCODE_CONFIG_CONTENT for a chat: what it was, with the rules that make OpenCode ask.
func openCodeAsks(env map[string]string, cwd, home string) string {
	content := env["OPENCODE_CONFIG_CONTENT"]
	texts := []string{}
	for _, f := range ocConfigFiles(env, cwd, home) {
		if b, err := os.ReadFile(f); err == nil {
			texts = append(texts, string(b))
		}
	}
	rules, old, isNew := ocAskRules(), []string{}, false
	for _, text := range append(texts, content) {
		r, o, n := ocRulesOf(text)
		rules, old, isNew = append(rules, r...), append(old, o...), isNew || n
	}
	doc := map[string]any{}
	_ = json.Unmarshal([]byte(content), &doc)
	doc["permissions"] = rules
	perm := mapOf(doc["permission"])
	if !isNew && !slices.Contains(old, "*") { // a config in the new form is for OpenCode 2 only
		if perm == nil {
			perm = map[string]any{}
		}
		for _, tool := range []string{"bash", "edit", "webfetch"} {
			if !slices.Contains(old, tool) {
				perm[tool] = "ask"
			}
		}
		doc["permission"] = perm
	}
	b, _ := json.Marshal(doc)
	return string(b)
}

// ocNoSubagents are the rules that keep a delegate from starting agents of its own.
func ocNoSubagents() []any {
	var rules []any
	for _, a := range []string{"subagent", "delegate", "mtty_delegate"} {
		rules = append(rules, ocRule(a, "*", "deny"))
	}
	return rules
}

// isEditTool: the tools that "Ask for commands only" lets through.
func isEditTool(name string) bool {
	return slices.Contains([]string{"Edit", "Write", "MultiEdit"}, name)
}
