package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The answer of OpenCode 2 (packages/schema/src/model.ts): a variant is an object with an id. The settings can hold keys.
const ocAPI = `{"location":{"directory":"/"},"data":[
{"id":"big-pickle","providerID":"opencode","name":"Big Pickle","variants":[],"cost":[{"input":0,"output":0}],"limit":{"context":200000,"output":1},"status":"active","enabled":true},
{"id":"m1","providerID":"mine","name":"Mine","settings":{"apiKey":"SECRET"},"headers":{"x":"SECRET"},"variants":[{"id":"high","settings":{"a":"SECRET"}},{"id":"turbo"},{"id":"low"}],"experimental":{"defaultVariant":"turbo"},"cost":[{"tier":{"type":"context","size":9},"input":9,"output":9},{"input":1,"output":2}],"limit":{"context":1000,"output":1},"enabled":true},
{"id":"names","providerID":"mine","name":"","variants":["max","low"],"cost":[]},
{"id":"map","providerID":"mine","name":"Map","variants":{"zeta":{"id":"other"},"alpha":{},"gone":{"disabled":true}}},
{"id":"untold","providerID":"mine","name":"Untold"},
{"id":"off","providerID":"mine","name":"Off","enabled":false},
{"id":7}]}`

func TestOpenCodeAPIModels(t *testing.T) {
	list := openCodeAPIModels([]byte(ocAPI))
	same(t, "levels", effortsOf(Msg{"list": list}), map[string]any{
		"opencode/big-pickle": []string{}, "mine/m1": []string{"default", "high", "turbo", "low"}, "mine/names": []string{"default", "max", "low"},
		"mine/map": []string{"default", "zeta", "alpha"}, "mine/untold": nil})
	same(t, "a free one", []any{list[0]["group"], list[0]["note"]}, []any{"Free", "free · 200K context"})
	same(t, "a custom one", []any{list[1]["group"], list[1]["note"], list[1]["defaultEffort"], list[2]["name"], list[2]["note"]}, []any{"mine", "$1 in · $2 out · 1K context", "turbo", "names", ""})
	b, _ := encodeJSON(list)
	same(t, "no key", strings.Contains(string(b), "SECRET"), false)
	same(t, "help text", len(openCodeAPIModels([]byte("opencode [command]"))), 0)
}

func TestOpenCodeListIsKept(t *testing.T) {
	h := modelHub(t)
	runs := filepath.Join(h.home, "runs")
	answer := filepath.Join(h.home, "answer")
	writeText(t, answer, ocAPI)
	writeProgram(t, filepath.Join(h.home, ".opencode/bin/opencode"), "echo \"$1\" >> "+runs+"\n[ \"$1\" = models ] && echo mine/m1 || cat "+answer+"\n")
	count := func() int { b, _ := os.ReadFile(runs); return strings.Count(string(b), "api") }
	same(t, "first", len(h.openCodeModels()["list"].([]Msg)), 5)
	h.openCodeModels()
	same(t, "one process", count(), 1)
	file := filepath.Join(h.cacheDir, "list-opencode.json")
	same(t, "no key on disk", strings.Contains(readText(t, file), "SECRET"), false)

	// A new mttyd: the list of the disk at once, a new one behind it, and the app gets what changed.
	l := chatDial(t, h)
	modelsMu.Lock()
	clear(modelCaches)
	modelsMu.Unlock()
	writeText(t, answer, `{"data":[{"id":"m1","providerID":"mine","name":"Mine","variants":[{"id":"max"}]}]}`)
	same(t, "from the disk", toldLevels(findModel(h.openCodeModels()["list"].([]Msg), "mine/m1")["efforts"]), []string{"default", "high", "turbo", "low"})
	m := l.wait("the new list", func(m Msg) bool { return m["t"] == "models" })
	same(t, "the new list", []any{m["harness"], toldLevels(mapOf(listOf(m["list"])[0])["efforts"])}, []any{"opencode", []string{"default", "max"}})
	same(t, "one level", h.effortsOf("opencode", "mine/m1"), []string{"default", "max"})

	// Another config or a new key: the old list counts no more.
	later := time.Now().Add(time.Hour)
	writeText(t, h.apOpenCodeFile(), "{}")
	_ = os.Chtimes(h.apOpenCodeFile(), later, later)
	writeText(t, answer, `{"data":[{"id":"m2","providerID":"mine"}]}`)
	same(t, "a new config", h.openCodeModels()["list"].([]Msg)[0]["id"], "mine/m2")
	_ = os.Remove(h.apOpenCodeFile())
	clearModelCache()
	same(t, "cleared", pathExists(file), false)
	writeText(t, answer, `{"data":[{"id":"m3","providerID":"mine"}]}`)
	same(t, "a new key", h.openCodeModels()["list"].([]Msg)[0]["id"], "mine/m3")
}

func TestNoOpenCodeTellsNoLevels(t *testing.T) {
	t.Setenv("HOME", t.TempDir()) // no OpenCode, also where this system has one
	t.Setenv("PATH", "/usr/bin:/bin")
	h := modelHub(t)
	m := h.openCodeModels()
	same(t, "levels", effortsOf(m), map[string]any{"opencode-go/deepseek-v4.1-flash": nil})
	same(t, "harness", m["efforts"], []string{})
}

func TestPiModels(t *testing.T) {
	script := filepath.Join(t.TempDir(), "pi.sh")
	writeText(t, script, `read -r ask
case "$ask" in *get_available_models*) ;; *) exit 1 ;; esac
echo '{"type":"extension_ui_request","id":"x"}'
echo '{"id":"models","type":"response","command":"get_available_models","success":true,"data":{"models":[{"provider":"go","id":"map","name":"Map","reasoning":true,"thinkingLevelMap":{"off":null,"minimal":null,"medium":null,"max":"max"},"contextWindow":200000,"headers":{"k":"SECRET"}},{"provider":"mine","id":"rule","reasoning":true},{"provider":"mine","id":"new","reasoning":true,"thinkingLevelMap":{"turbo":"t","xhigh":"x"}},{"provider":"mine","id":"no","name":"No","reasoning":false}]}}'
sleep 60
`)
	list := piRPCModels(exec.Command("sh", script), 10*time.Second)
	same(t, "levels", effortsOf(Msg{"list": list}), map[string]any{
		"go/map": []string{"low", "high", "max"}, "mine/rule": []string{"off", "minimal", "low", "medium", "high"},
		"mine/new": []string{"off", "minimal", "low", "medium", "high", "xhigh", "turbo"}, "mine/no": []string{}})
	same(t, "a row", []any{list[0]["name"], list[0]["note"], list[1]["name"]}, []any{"Map", "200K context", "rule"})

	writeText(t, script, `echo '{"models":[{"kind":"chat","provider":"p","id":"a","reasoning":true,"thinking":["low","turbo","max"]},{"kind":"chat","provider":"p","id":"b","reasoning":false,"thinking":null},{"kind":"chat","provider":"p","id":"old"}]}'`)
	same(t, "Oh My Pi", effortsOf(Msg{"list": piModels("pi", script)}), map[string]any{"p/a": []string{"low", "turbo", "max"}, "p/b": []string{}, "p/old": nil})
}

func TestCodexAndClaudeLevels(t *testing.T) {
	h := chatHub(t)
	same(t, "no catalog", []any{h.effortsOf("claude", "claude-opus-5-6"), h.effortsOf("claude", "glm-5") == nil}, []any{[]string{"low", "medium", "high", "xhigh", "max"}, true})
	writeText(t, filepath.Join(h.home, ".codex/models_cache.json"), `{"models":[{"slug":"gpt","visibility":"list","supported_reasoning_levels":[{"effort":"turbo"},{"effort":"low"},{"effort":"$(x)"}]},{"slug":"none","visibility":"list"}]}`)
	same(t, "codex", effortsOf(h.modelsForHarness("codex")), map[string]any{"gpt": []string{"turbo", "low"}, "none": []string{}})
	writeText(t, filepath.Join(h.claudeDir("claude"), "cache/model-catalog/a-cc.json"),
		`{"catalog":{"config":{"models":[{"id":"claude-opus-5-5","name":"Opus","runtime":{"effort_levels":["low","turbo"]}},{"id":"claude-haiku-5-5","name":"Haiku"}]}}}`)
	same(t, "claude", effortsOf(h.modelsForHarness("claude")), map[string]any{"claude-opus-5-5": []string{"low", "turbo"}, "claude-haiku-5-5": []string{}})
	same(t, "wide and dated ids", []any{h.effortsOf("claude", "claude-opus-5-5[1m]"), h.effortsOf("claude", "claude-haiku-5-5-20260901"), h.effortsOf("claude", "glm-5") == nil},
		[]any{[]string{"low", "turbo"}, []string{}, true})
	same(t, "kept for a new program", []string{h.keptEffort("claude", "claude-opus-5-5", "turbo"), h.keptEffort("claude", "claude-opus-5-5", "max"), h.keptEffort("claude", "glm-5", "max"), h.keptEffort("claude", "glm-5", "$(x)")},
		[]string{"turbo", "", "max", ""})
}

// The model file of an ACP agent. An older bridge gave each model the levels of the one in use.
func TestLearnedEfforts(t *testing.T) {
	h := chatHub(t)
	levels := func(harness, text string) map[string]any {
		writeText(t, filepath.Join(h.cacheDir, acpPresetFor(harness).Slug+"-models.json"), text)
		return effortsOf(h.modelsForHarness(harness))
	}
	same(t, "old, all the same", levels("grok", `[{"id":"a","efforts":["low"]},{"id":"b","efforts":["low"]}]`), map[string]any{"a": nil, "b": nil})
	same(t, "old, each its own", levels("antigravity", `[{"id":"a","efforts":["low"]},{"id":"b","efforts":[]}]`), map[string]any{"a": []string{"low"}, "b": []string{}})
	same(t, "told", levels("cursor", `[{"id":"a","efforts":["turbo"],"told":true},{"id":"b"}]`), map[string]any{"a": []string{"turbo"}, "b": nil})
}

func TestACPLearnsTheLevelsOfEachModel(t *testing.T) {
	file := filepath.Join(t.TempDir(), "models.json")
	options := func(model string, levels ...string) []any {
		sel := func(id, category, now string, values ...string) any {
			o := []any{}
			for _, v := range values {
				o = append(o, map[string]any{"value": v, "name": v})
			}
			return map[string]any{"id": id, "category": category, "type": "select", "currentValue": now, "options": o}
		}
		out := []any{sel("model", "model", model, "a", "b", "c")}
		if len(levels) > 0 {
			out = append(out, sel("effort", "thought_level", levels[0], levels...))
		}
		return out
	}
	b := &acpBridge{modelsFile: file, preset: acpPresetFor("grok")}
	b.takeOptionsLocked(options("a", "low", "turbo"))
	same(t, "in use", b.levelsLocked(), []string{"low", "turbo"})
	b.takeOptionsLocked(options("b"))
	same(t, "a model with none", b.levelsLocked(), []string{})
	same(t, "each model", learnedEfforts(readModelFile(file)), map[string][]string{"a": {"low", "turbo"}, "b": {}})
}

func TestStreamLevels(t *testing.T) {
	var s streamState
	levels := func() any { return s.usage().(Msg)["efforts"] }
	feedAll(&s, `{"type":"system","subtype":"init","model":"a"}`)
	same(t, "not told", levels(), nil)
	feedAll(&s, `{"type":"system","subtype":"status","model":"a","efforts":["low","turbo"]}`, `{"type":"system","subtype":"status","effort":"low"}`)
	same(t, "told", levels(), []string{"low", "turbo"})
	feedAll(&s, `{"type":"system","subtype":"status","model":"b"}`)
	same(t, "another model", levels(), nil)
	feedAll(&s, `{"type":"system","subtype":"status","model":"b","efforts":[]}`)
	same(t, "none", levels(), []string{})
}
