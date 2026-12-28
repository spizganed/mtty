package main

import (
	"encoding/json"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

const fakeKey = "s3cret-value"

// Files as each agent writes them, with a server "docs" (a program) that is the same in all, things that mtty does not know,
// and comments where the format has them.
var hubSamples = map[string]struct{ file, text string }{
	"claude": {".claude.json", `{"numStartups": 12345678901234567890, "mcpServers": {"docs": {"type": "stdio", "command": "npx", "args": ["-y", "docs-mcp"], "env": {"DOCS_KEY": "s3cret-value"}, "timeout": 5}}, "projects": {}}`},
	"codex": {".codex/config.toml", `# my settings
model = "gpt-5.5"   # the big one
notify = ["sh", "-c", """echo "[mcp_servers.fake]" """]

[mcp_servers.docs]  # keep
command = "npx"
args = [
  "-y", # yes
  "docs-mcp",
]
startup_timeout_sec = 20
[mcp_servers.docs.env]
# the key
DOCS_KEY = 's3cret-value'

[[skills.config]]
path = "/a"
enabled = false

[projects."/root/x.y"]
trust_level = "trusted"
`},
	"opencode": {".config/opencode/opencode.jsonc", `{
  // my models
  "model": "opencode/big",
  "mcp": {
    "servers": {
      /* the docs */
      "docs": {
        "type": "local",
        "command": ["npx", "-y", "docs-mcp"], // a program
        "environment": { "DOCS_KEY": "s3cret-value" },
        "codemode": false,
      },
    },
  },
  "theme": "x",
}
`},
	"antigravity": {"", `{"mcpServers":{"docs":{"command":"npx","args":["-y","docs-mcp"],"env":{"DOCS_KEY":"s3cret-value"}}}}`},
	"pi":          {"omp", `{"mcpServers":{"mtty":{"type":"http","url":"http://127.0.0.1:1/mcp","headers":{"X-Mtty-Token":"tok"}},"docs":{"command":"npx","args":["-y","docs-mcp"],"env":{"DOCS_KEY":"s3cret-value"}}},"disabledServers":["other"]}`},
	"pimono":      {"pi", `{"$schema":"https://pi.dev/schemas/mcp.schema.json","mcpServers":{"docs":{"command":"npx","args":["-y","docs-mcp"],"env":{"DOCS_KEY":"s3cret-value"},"exposure":"direct"}}}`},
	"hermes": {".hermes/config.yaml", `# Hermes
model:
  default: "a/b"
prompt: |
  mcp_servers:
    not: this
mcp_servers:
  # the docs
  docs:
    command: npx
    args:
    - -y
    - docs-mcp
    env:
      DOCS_KEY: s3cret-value # the key
    sampling: {enabled: false, max_rpm: 10}

# after
skills:
  creation_nudge_interval: 15
list:
- one
`},
	"cursor": {".cursor/mcp.json", `{
  "mcpServers": {
    "docs": {
      "command": "npx",
      "args": ["-y", "docs-mcp"],
      "env": {"DOCS_KEY": "s3cret-value"}
    }
  }
}
`},
	"grok": {".grok/config.toml", `[cli]
installer = "npm"

[mcp_servers.docs]
command = "npx"
args = ["-y", "docs-mcp"]
env = { DOCS_KEY = "s3cret-value" }
tool_timeouts = { slow_op = 120 }
`},
	"deepseek": {".dsh/cordis.patch.yml", `# my layer
- id: agent
  config:
    preset: !!js process.env.PRESET
- insert:
    - id: docs-row
      name: '@deepseek-ai/dsh-mcp-client'
      config: # docs
        serverName: docs
        transport: stdio
        command: npx
        args: ['-y', 'docs-mcp']
        env:
          DOCS_KEY: s3cret-value
        toolCallTimeoutMs: 90000
`},
}

// keptText must stand in the file after each change.
var keptText = map[string][]string{
	"claude":   {"12345678901234567890"},
	"codex":    {"# my settings\n", "# the big one", `[mcp_servers.fake]`, "[mcp_servers.docs]  # keep", "startup_timeout_sec = 20", "# the key", "[[skills.config]]", `[projects."/root/x.y"]`},
	"opencode": {"// my models", "/* the docs */", "// a program", `"codemode": false`, `"theme": "x",`},
	"pi":       {`"X-Mtty-Token":"tok"`, `"disabledServers":["other"]`},
	"pimono":   {"$schema", `"exposure":"direct"`},
	"hermes":   {"  mcp_servers:\n    not: this\n", "  # the docs\n", "# the key", "sampling: {enabled: false, max_rpm: 10}", "# after\nskills:\n  creation_nudge_interval: 15\nlist:\n- one\n"},
	"grok":     {"installer = \"npm\"", "tool_timeouts = { slow_op = 120 }"},
	"deepseek": {"# my layer", "preset: !!js process.env.PRESET", "config: # docs", "toolCallTimeoutMs: 90000"},
}

// hubHome is a home with every agent installed.
func hubHome(t *testing.T) *Hub {
	h := coreHub(t)
	t.Setenv("PATH", t.TempDir())
	for _, exe := range []string{".local/bin/claude", ".local/bin/omp", ".local/bin/pi", ".opencode/bin/opencode", ".local/bin/hermes", ".local/bin/cursor-agent",
		".local/bin/grok", ".local/bin/agy"} {
		writeText(t, filepath.Join(h.home, exe), "#!/bin/sh\n")
	}
	for _, dir := range []string{"@openai/codex", "@deepseek-ai/dsh"} {
		if err := os.MkdirAll(filepath.Join(ssNpmRoot(h.home), dir), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	same(t, "installed", len(h.hubAgents()), len(mcpHosts))
	return h
}

func (h *Hub) sampleFile(id string) string {
	switch id {
	case "antigravity":
		return filepath.Join(h.configDir, "agy-mcp.json")
	case "pi":
		return filepath.Join(h.apOmpDir(), "mcp.json")
	case "pimono":
		return filepath.Join(h.apPiDir(), "mcp.json")
	}
	return filepath.Join(h.home, hubSamples[id].file)
}

func readFile(t *testing.T, path string) string {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func hubRows(h *Hub, name string) (out []Msg) {
	for _, s := range h.hubState(nil)["servers"].([]Msg) {
		if s["name"] == name {
			out = append(out, s)
		}
	}
	return out
}

func stateOf(row Msg, id string) any { return row["agents"].(Msg)[id].(Msg)["state"] }

func (h *Hub) tick(t *testing.T, row Msg, id string, on, replace bool) error {
	t.Helper()
	r, err := h.hubServer(row)
	if err != nil {
		t.Fatal(err)
	}
	return h.hubSet(mcpHostOf(id), r, on, replace)
}

func TestHubImportAndTicks(t *testing.T) {
	h := hubHome(t)
	for id, s := range hubSamples {
		writeText(t, h.sampleFile(id), s.text)
	}
	rows := hubRows(h, "docs")
	if len(rows) != 1 {
		t.Fatalf("%d rows: %v", len(rows), rows)
	}
	for _, a := range mcpHosts {
		same(t, a.id, stateOf(rows[0], a.id), "on")
	}
	same(t, "one row", len(h.hubState(nil)["servers"].([]Msg)), 1)
	if b, _ := json.Marshal(h.hubState(nil)); strings.Contains(string(b), fakeKey) || !strings.Contains(string(b), "DOCS_KEY") {
		t.Errorf("a secret or no name: %s", b)
	}
	for _, a := range mcpHosts {
		t.Run(a.id, func(t *testing.T) {
			file := h.sampleFile(a.id)
			before := readFile(t, file)
			if err := h.tick(t, hubRows(h, "docs")[0], a.id, false, false); err != nil {
				t.Fatal(err)
			}
			off := readFile(t, file)
			same(t, "off", stateOf(hubRows(h, "docs")[0], a.id), "off")
			for _, s := range append([]string{fakeKey}, keptText[a.id]...) {
				if !strings.Contains(off, s) {
					t.Errorf("lost %q:\n%s", s, off)
				}
			}
			if err := h.tick(t, hubRows(h, "docs")[0], a.id, true, false); err != nil {
				t.Fatal(err)
			}
			on := readFile(t, file)
			same(t, "on", stateOf(hubRows(h, "docs")[0], a.id), "on")
			for _, s := range append([]string{fakeKey}, keptText[a.id]...) {
				if !strings.Contains(on, s) {
					t.Errorf("lost %q:\n%s", s, on)
				}
			}
			if len(on) > len(before)+400 {
				t.Errorf("it grew:\n%s", on)
			}
		})
	}
	// A change goes to every agent, the untouched key stays, and what mtty does not know too.
	failed := map[string]string{}
	_, err := h.hubSave(Msg{"name": "manual", "oldName": "docs", "of": hubRows(h, "docs")[0]["of"], "transport": "stdio", "command": "uvx", "args": []any{"docs: mcp", "-v"},
		"env": map[string]any{"DOCS_KEY": nil, "NEW": `a "b" #c`}}, failed)
	same(t, "save", []any{err, failed}, []any{nil, map[string]string{}})
	rows = hubRows(h, "manual")
	if len(rows) != 1 || len(hubRows(h, "docs")) != 0 {
		t.Fatalf("%v", rows)
	}
	for _, a := range mcpHosts {
		same(t, a.id, stateOf(rows[0], a.id), "on")
		if text := readFile(t, h.sampleFile(a.id)); !strings.Contains(text, fakeKey) || strings.Contains(text, "docs-mcp") {
			t.Errorf("%s:\n%s", a.id, text)
		}
	}
	// Gone everywhere, and the rest of each file stands.
	r, _ := h.hubServer(rows[0])
	for _, a := range mcpHosts {
		if err := h.mcpEdit(a, []string{r.name}, false, func(doc map[string]any) error { mcpPlace(doc, r.name, nil, false); return nil }); err != nil {
			t.Errorf("%s: %v", a.id, err)
		}
	}
	same(t, "gone", len(h.hubState(nil)["servers"].([]Msg)), 0)
	if s := readFile(t, h.sampleFile("deepseek")); !strings.Contains(s, "preset: !!js process.env.PRESET") {
		t.Error(s)
	}
}

func TestHubNewServer(t *testing.T) {
	h := hubHome(t)
	writeText(t, h.sampleFile("deepseek"), "# mine\n[]\n")
	writeText(t, h.sampleFile("hermes"), "mcp_servers: {} # none\nmodel: x\n")
	ids := []any{}
	for _, a := range mcpHosts {
		ids = append(ids, a.id)
	}
	failed := map[string]string{}
	_, err := h.hubSave(Msg{"name": "web", "transport": "http", "url": "https://e.com/mcp", "headers": map[string]any{"Authorization": "Bearer ${WEB_TOKEN}"}, "agents": ids}, failed)
	same(t, "refused", []any{err, failed}, []any{nil, map[string]string{"antigravity": "Programs only."}})
	row := hubRows(h, "web")
	if len(row) != 1 {
		t.Fatalf("%v", row)
	}
	for _, a := range mcpHosts {
		want := "on"
		if a.noURL {
			want = "no"
		}
		same(t, a.id, stateOf(row[0], a.id), want)
	}
	for id, want := range map[string]string{
		"codex": `bearer_token_env_var = "WEB_TOKEN"`, "opencode": `"Bearer {env:WEB_TOKEN}"`, "cursor": `"Bearer ${env:WEB_TOKEN}"`,
		"hermes": `Authorization: "Bearer ${WEB_TOKEN}"`, "deepseek": `"Bearer ${credential:WEB_TOKEN}"`,
	} {
		file := h.sampleFile(id)
		if id == "opencode" {
			file = strings.TrimSuffix(file, "c")
		}
		if s := readFile(t, file); !strings.Contains(s, want) {
			t.Errorf("%s:\n%s", id, s)
		}
		if st, _ := os.Stat(file); id == "codex" && st.Mode().Perm() != 0o600 {
			t.Error(st.Mode())
		}
	}
	if _, err := h.hubSave(Msg{"name": "s", "transport": "sse", "url": "https://e.com/sse", "agents": []any{"claude", "codex", "hermes"}}, failed); err != nil || failed["codex"] != "No SSE." {
		t.Error(err, failed)
	}
	if _, err := h.hubSave(Msg{"name": "mtty", "command": "x", "agents": ids}, failed); err == nil {
		t.Error("the name of a built-in server")
	}
}

func TestHubConflict(t *testing.T) {
	h := hubHome(t)
	writeText(t, h.sampleFile("claude"), hubSamples["claude"].text)
	writeText(t, h.sampleFile("codex"), "[mcp_servers.docs]\nurl = \"https://e.com/mcp\"\n")
	rows := hubRows(h, "docs")
	same(t, "two rows", len(rows), 2)
	mine := rows[slices.IndexFunc(rows, func(r Msg) bool { return r["command"] == "npx" })]
	same(t, "states", []any{stateOf(mine, "claude"), stateOf(mine, "codex"), stateOf(mine, "grok")}, []any{"on", "other", "off"})
	before := readFile(t, h.sampleFile("codex"))
	if h.tick(t, mine, "codex", true, false) == nil || readFile(t, h.sampleFile("codex")) != before {
		t.Error("overwritten without a question")
	}
	if err := h.tick(t, mine, "codex", false, false); err != nil || readFile(t, h.sampleFile("codex")) != before {
		t.Error("the other settings changed", err)
	}
	if err := h.tick(t, mine, "codex", true, true); err != nil {
		t.Fatal(err)
	}
	rows = hubRows(h, "docs")
	same(t, "replaced", []any{len(rows), stateOf(rows[0], "codex")}, []any{1, "on"})

	// Two accounts of Claude Code with other settings are two rows too.
	writeText(t, h.claudeAccountsPath(), `{"accounts":[{"id":"work","name":"Work","dir":""}]}`)
	writeText(t, filepath.Join(h.home, ".claude-work/.claude.json"), `{"mcpServers":{"docs":{"command":"other"}}}`)
	rows = hubRows(h, "docs")
	if len(rows) != 2 {
		t.Fatalf("%v", rows)
	}
	same(t, "of", rows[0]["of"] != rows[1]["of"], true)
}

func TestHubBrokenFile(t *testing.T) {
	broken := map[string]string{
		"claude": "{broken", "codex": "[mcp_servers.docs\ncommand = s3cret-value\n", "opencode": "{\"mcp\": {\"a\" 1}}", "pi": "[]", "pimono": "{\"a\": 1,}", "antigravity": "nope",
		"hermes": "a: 1\nmcp_servers:\n  docs:\n    command: npx\n   env: s3cret-value\n", "cursor": "{\"a\":}", "grok": "a = 1\na = 2\n", "deepseek": "- insert:\n    - id: [a\n",
	}
	for id, text := range broken {
		t.Run(id, func(t *testing.T) {
			h := hubHome(t)
			writeText(t, h.sampleFile(id), text)
			other := "claude"
			if id == other {
				other = "grok"
			}
			failed := map[string]string{}
			if _, err := h.hubSave(Msg{"name": "docs", "command": "npx", "agents": []any{id, other}}, failed); err != nil {
				t.Fatal(err)
			}
			if failed[id] == "" || strings.Contains(failed[id], fakeKey) || len(failed) != 1 {
				t.Errorf("%v", failed)
			}
			same(t, "the file", readFile(t, h.sampleFile(id)), text)
			row := hubRows(h, "docs")[0]
			same(t, "states", []any{stateOf(row, id), stateOf(row, other)}, []any{"error", "on"})
		})
	}
}

func TestHubConfigForms(t *testing.T) {
	add := map[string]any{"command": "x"}
	for _, c := range []struct {
		name string
		f    confFormat
		text string
		path []string
		v    any
		want string
	}{
		{"json, one line", jsonConf, `{"a":1}`, []string{"m", "s"}, add, "{\"a\":1,\n  \"m\": {\n    \"s\": {\n      \"command\": \"x\"\n    }\n  }\n}"},
		{"json, last goes", jsonConf, "{\n  \"a\": 1,\n  \"b\": 2\n}\n", []string{"b"}, nil, "{\n  \"a\": 1\n}\n"},
		{"json, comment after the last", jsoncConf, "{\n  \"a\": 1 // one\n}\n", []string{"b"}, "x", "{\n  \"a\": 1, // one\n  \"b\": \"x\"\n}\n"},
		{"toml, inline", tomlConf, "mcp_servers = { a = { command = \"y\" } } # c\n", []string{"mcp_servers", "a", "command"}, "x", "mcp_servers = { a = { command = \"x\" } } # c\n"},
		{"toml, long names", tomlConf, "[mcp_servers]\na.command = \"y\"\n[z]\n", []string{"mcp_servers", "a", "enabled"}, false, "[mcp_servers]\na.command = \"y\"\na.enabled = false\n[z]\n"},
		{"toml, no line end", tomlConf, "a = 1", []string{"mcp_servers", "b.c"}, add, "a = 1\n\n[mcp_servers.\"b.c\"]\ncommand = \"x\"\n"},
		{"yaml, the last key goes", yamlConf, "a:\n  b: 1\nc: 2\n", []string{"a", "b"}, nil, "a: {}\nc: 2\n"},
		{"yaml, empty with a comment", yamlConf, "a: # c\nb: 2\n", []string{"a", "k"}, "yes", "a: # c\n  k: \"yes\"\nb: 2\n"},
		{"hermes, no section", hermesConf, "a: 1", []string{hermesKey, "s"}, add, "a: 1\nmcp_servers:\n  s:\n    command: x\n"},
	} {
		got, err := c.f.set(c.text, c.path, c.v)
		if err != nil {
			t.Errorf("%s: %v", c.name, err)
		}
		same(t, c.name, got, c.want)
		if _, err := c.f.read(got); err != nil {
			t.Errorf("%s: %v", c.name, err)
		}
	}
	// The old form of OpenCode is read, and a new server joins it in that form.
	h := hubHome(t)
	writeText(t, h.sampleFile("opencode"), `{"mcp":{"old":{"type":"local","command":["a"],"enabled":false}}}`)
	same(t, "old form", stateOf(hubRows(h, "old")[0], "opencode"), "off")
	if _, err := h.hubSave(Msg{"name": "new", "command": "b", "agents": []any{"opencode"}}, map[string]string{}); err != nil {
		t.Fatal(err)
	}
	same(t, "in its form", strings.Contains(readFile(t, h.sampleFile("opencode")), "servers"), false)
	same(t, "both", len(hubRows(h, "new"))+len(hubRows(h, "old")), 2)
}

func TestAgentPageOfCodex(t *testing.T) {
	h := hubHome(t)
	writeText(t, h.sampleFile("codex"), hubSamples["codex"].text)
	r := h.mcpRequest(Msg{"harness": "codex", "action": "toggle", "name": "docs", "enabled": false})
	if s := readFile(t, h.sampleFile("codex")); r["error"] != nil || !strings.Contains(s, "enabled = false\n[mcp_servers.docs.env]") {
		t.Errorf("%v\n%s", r["error"], s)
	}
	r = h.mcpRequest(Msg{"harness": "antigravity", "action": "save", "name": "w", "transport": "http", "url": "https://e.com"})
	same(t, "no web address", r["error"], "Programs only.")
}

// ---- skills

func hubSkillState(t *testing.T, h *Hub, name string) []Msg {
	t.Helper()
	out := []Msg{}
	for _, s := range h.hubState(nil)["skills"].([]Msg) {
		if s["name"] == name {
			out = append(out, s)
		}
	}
	return out
}

func TestHubSkills(t *testing.T) {
	h := hubHome(t)
	body := "---\nname: log\ndescription: d\n---\nread it\n"
	mine := filepath.Join(h.home, ".claude/skills/log")
	writeText(t, mine+"/SKILL.md", body)
	writeText(t, mine+"/scripts/a.sh", "echo\n")
	set := func(id string, on, replace bool) error {
		return h.hubSkillSet(id, hubSkillState(t, h, "log")[0].Str("path"), on, replace)
	}
	row := hubSkillState(t, h, "log")[0]
	same(t, "import", []any{stateOf(row, "claude"), stateOf(row, "opencode"), stateOf(row, "codex")}, []any{"on", "shared", "off"})
	for _, id := range []string{"codex", "cursor", "hermes"} {
		if err := set(id, true, false); err != nil {
			t.Fatal(id, err)
		}
	}
	link, copied := filepath.Join(h.home, ".codex/skills/log"), filepath.Join(h.home, ".cursor/skills/log")
	same(t, "a link and a copy", []any{realPath(link) == realPath(mine), realPath(copied) == realPath(mine), pathExists(copied + "/scripts/a.sh")}, []any{true, false, true})
	same(t, "one row", len(hubSkillState(t, h, "log")), 1)

	// The folder of Claude Code goes: the links must still have it.
	if err := set("claude", false, false); err != nil {
		t.Fatal(err)
	}
	same(t, "the link follows", []any{pathExists(mine), readFile(t, link+"/SKILL.md")}, []any{false, body})
	for _, id := range []string{"codex", "cursor", "hermes"} {
		if err := set(id, false, false); err != nil {
			t.Fatal(id, err)
		}
	}
	rows := hubSkillState(t, h, "log")
	same(t, "off everywhere", []any{len(rows), stateOf(rows[0], "codex"), readFile(t, rows[0].Str("path"))}, []any{1, "off", body})
	if err := set("claude", true, false); err != nil || readFile(t, mine+"/scripts/a.sh") != "echo\n" {
		t.Error("it does not come back", err)
	}

	// Another skill of this name is not overwritten, and stays when the user replaces it.
	theirs := filepath.Join(h.home, ".codex/skills/log/SKILL.md")
	writeText(t, theirs, body+"mine\n")
	rows = hubSkillState(t, h, "log")
	same(t, "two rows", len(rows), 2)
	first := rows[slices.IndexFunc(rows, func(r Msg) bool { return stateOf(r, "claude") == "on" })]
	same(t, "other", stateOf(first, "codex"), "other")
	if h.hubSkillSet("codex", first.Str("path"), true, false) == nil || readFile(t, theirs) != body+"mine\n" {
		t.Error("overwritten without a question")
	}
	if err := h.hubSkillSet("codex", first.Str("path"), true, true); err != nil {
		t.Fatal(err)
	}
	same(t, "replaced, not lost", []any{readFile(t, theirs), len(hubSkillState(t, h, "log"))}, []any{body, 2})

	// Remove on the page of an agent keeps the skill for the agents that link to it.
	if err := os.RemoveAll(h.skillStore()); err != nil {
		t.Fatal(err)
	}
	_ = os.Remove(link)
	_ = os.RemoveAll(mine)
	writeText(t, mine+"/SKILL.md", body)
	if err := set("codex", true, false); err != nil {
		t.Fatal(err)
	}
	if err := h.removeSkill("claude", mine+"/SKILL.md"); err != nil || readFile(t, link+"/SKILL.md") != body {
		t.Error(err)
	}
	if err := h.hubSkillRemove(link + "/SKILL.md"); err != nil {
		t.Fatal(err)
	}
	same(t, "gone", len(hubSkillState(t, h, "log")), 0)
	same(t, "only skills", h.hubSkillRemove("/etc/SKILL.md") != nil, true)
}

func TestHubSkillAdd(t *testing.T) {
	h := hubHome(t)
	failed := map[string]string{}
	if err := h.hubSkillAdd(Msg{"name": "My Skill", "description": "say: \"hi\"", "text": "do it", "agents": []any{"claude", "grok"}}, failed); err != nil || len(failed) > 0 {
		t.Fatal(err, failed)
	}
	row := hubSkillState(t, h, "my-skill")[0]
	same(t, "states", []any{stateOf(row, "claude"), stateOf(row, "grok"), stateOf(row, "codex")}, []any{"on", "on", "off"})
	if h.hubSkillAdd(maps.Clone(Msg{"name": "my skill", "description": "x"}), failed) == nil {
		t.Error("twice")
	}
	from := filepath.Join(h.home, "Download/other")
	writeText(t, from+"/SKILL.md", "---\nname: other\ndescription: d\n---\nx\n")
	if err := h.hubSkillAdd(Msg{"path": from, "agents": []any{"codex"}}, failed); err != nil {
		t.Fatal(err)
	}
	same(t, "a folder", []any{pathExists(from), stateOf(hubSkillState(t, h, "other")[0], "codex")}, []any{true, "on"})
}

// The messages of the app: the answer names the row after a change, and holds no secret.
func TestHubMessages(t *testing.T) {
	h := hubHome(t)
	writeText(t, h.sampleFile("codex"), hubSamples["codex"].text)
	writeText(t, filepath.Join(h.home, ".codex/skills/log/SKILL.md"), "---\nname: log\ndescription: d\n---\nx\n")
	l := chatDial(t, h)
	row := hubRows(h, "docs")[0]
	r := l.ask(Msg{"t": "hub", "action": "server-set", "name": "docs", "of": row["of"], "agent": "claude", "on": true}, "hub")
	same(t, "the row moved", []any{r["ok"], strings.HasPrefix(r.Str("at"), "claude ")}, []any{true, true})
	if b, _ := json.Marshal(r); strings.Contains(string(b), fakeKey) {
		t.Error("a secret in the answer")
	}
	r = l.ask(Msg{"t": "hub", "action": "server-remove", "name": "docs", "of": r["at"]}, "hub")
	same(t, "removed", []any{r["ok"], len(r["servers"].([]any))}, []any{true, 0})
	path := hubSkillState(t, h, "log")[0]["path"]
	r = l.ask(Msg{"t": "hub", "action": "skill-set", "path": path, "agent": "codex", "on": false}, "hub")
	same(t, "in the store", []any{r["ok"], strings.HasPrefix(r.Str("at"), h.skillStore())}, []any{true, true})
	r = l.ask(Msg{"t": "hub", "action": "skill-remove", "path": r["at"]}, "hub")
	same(t, "no skill", []any{r["ok"], len(r["skills"].([]any))}, []any{true, 0})
	same(t, "unknown", l.ask(Msg{"t": "hub", "action": "x"}, "hub")["error"], "Unknown action.")
}
