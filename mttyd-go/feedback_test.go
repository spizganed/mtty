package main

import (
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// ---- the effort levels of a model

const devJSON = `{
"opencode-go": {"npm": "@ai-sdk/openai-compatible", "models": {
	"deepseek-v4.1-flash": {"name": "DeepSeek V4.1 Flash", "reasoning": true, "reasoning_options": [{"type":"toggle"},{"type":"effort","values":["low","high","max"]}]}}},
"other": {"npm": "@ai-sdk/anthropic", "models": {
	"plain": {"reasoning": false},
	"nones": {"reasoning": true, "reasoning_options": [{"type":"effort","values":["none","low",null,"default"]}]},
	"budget": {"reasoning": true, "reasoning_options": [{"type":"toggle"},{"type":"budget_tokens","min":1024}]},
	"toggle": {"reasoning": true, "reasoning_options": [{"type":"toggle"}]},
	"untold": {"reasoning": true}}}}`

func effortsOf(m Msg) map[string]any {
	out := map[string]any{}
	for _, r := range m["list"].([]Msg) {
		out[r.Str("id")] = r["efforts"]
	}
	return out
}

func modelHub(t *testing.T) *Hub {
	h := chatHub(t)
	clearModelCache()
	t.Cleanup(clearModelCache)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte(devJSON)) }))
	t.Cleanup(srv.Close)
	was := modelsDevURL
	modelsDevURL = srv.URL
	t.Cleanup(func() { modelsDevURL = was })
	return h
}

func writeProgram(t *testing.T, path, script string) {
	t.Helper()
	writeText(t, path, "#!/bin/sh\n"+script)
	if err := os.Chmod(path, 0o755); err != nil {
		t.Fatal(err)
	}
}

func TestOpenCodeEfforts(t *testing.T) {
	h := modelHub(t)
	writeProgram(t, filepath.Join(h.home, ".opencode/bin/opencode"),
		"printf '%s\\n' opencode-go/deepseek-v4.1-flash other/plain other/nones other/budget other/toggle other/untold mine/x\n")
	want := map[string]any{
		"opencode-go/deepseek-v4.1-flash": []string{"default", "low", "high", "max"},
		"other/plain":                     []string{}, "other/nones": []string{"default", "none", "low"},
		"other/budget": []string{"default", "high", "max"}, "other/toggle": []string{}, "other/untold": nil, "mine/x": nil,
	}
	same(t, "levels", effortsOf(h.openCodeModels()), want)
	same(t, "from the kept file", effortsOf(h.openCodeModels()), want)

	// The file of an older mttyd has no levels: it loads again, however new it is.
	writeText(t, filepath.Join(h.cacheDir, "go-models.json"), fmt.Sprintf(`{"at":%d,"list":[{"id":"deepseek-v4.1-flash","provider":"opencode-go"}]}`, nowMs()))
	same(t, "old file", effortsOf(h.openCodeModels()), want)
}

func TestPiEfforts(t *testing.T) {
	h := modelHub(t)
	h.goModels()
	writeText(t, filepath.Join(h.apPiDir(), "models-store.json"), `{"opencode-go":{"models":[
		{"id":"deepseek-v4.1-flash","reasoning":true,"thinkingLevelMap":{"off":null,"minimal":null,"low":"low","medium":null,"high":"high","xhigh":null,"max":"max"}},
		{"id":"rule","reasoning":true,"thinkingLevelMap":{"minimal":null}},{"id":"no","reasoning":false}]}}`)
	list := []Msg{{"id": "opencode-go/deepseek-v4.1-flash"}, {"id": "opencode-go/rule"}, {"id": "opencode-go/no"}, {"id": "other/nones"},
		{"id": "other/budget"}, {"id": "mine/x"}, {"id": "mine/own", "efforts": []string{"off"}}}
	same(t, "levels", effortsOf(Msg{"list": h.withPiEfforts(list)}), map[string]any{
		"opencode-go/deepseek-v4.1-flash": []string{"low", "high", "max"}, "opencode-go/rule": []string{"off", "low", "medium", "high"},
		"opencode-go/no": []string{}, "other/nones": []string{"off", "low"}, "other/budget": nil, "mine/x": nil, "mine/own": []string{"off"}})
	same(t, "the kept list", list[0]["efforts"], nil)

	script := filepath.Join(h.home, "omp.sh")
	writeText(t, script, `echo '{"models":[{"kind":"chat","provider":"p","id":"a","reasoning":true,"thinking":["low","persistent","max"]},{"kind":"chat","provider":"p","id":"b","reasoning":false,"thinking":null}]}'`)
	same(t, "Oh My Pi", effortsOf(Msg{"list": piModels("pi", script)}), map[string]any{"p/a": []string{"off", "low", "max"}, "p/b": []string{}})
}

func TestDefaultEffort(t *testing.T) {
	h := chatHub(t)
	rows := func() Msg { return Msg{"list": []Msg{{"id": "a/m", "defaultEffort": "low"}, {"id": "a/n"}}} }
	got := func(harness string) []any {
		m := h.withDefaultEffort(harness, rows())
		l := m["list"].([]Msg)
		return []any{m["defaultEffort"], l[0]["defaultEffort"], l[1]["defaultEffort"]}
	}
	same(t, "no settings", got("claude"), []any{nil, "low", nil})
	set := filepath.Join(h.home, ".claude/settings.json")
	writeText(t, set, `{"effortLevel":"medium","modelSettings":{"x":{"autoCompactWindow":1}}}`)
	same(t, "claude", got("claude"), []any{"medium", "low", nil})
	writeText(t, set, `{"effortLevel":"high","maxEffortLevel":"medium"}`)
	same(t, "claude with a cap", got("claude"), []any{nil, nil, nil})

	conf := filepath.Join(h.home, ".codex/config.toml")
	writeText(t, conf, "model = \"x\"\nmodel_reasoning_effort = \"high\" # mine\n[profiles.p]\nmodel_reasoning_effort = \"low\"\n")
	same(t, "codex", got("codex"), []any{"high", "low", nil})
	writeText(t, conf, "[profiles.p]\nmodel_reasoning_effort = \"high\"\n")
	same(t, "codex: a table only", got("codex"), []any{nil, "low", nil})
	writeText(t, conf, "profile = \"p\"\nmodel_reasoning_effort = \"high\"\n")
	same(t, "codex with a profile", got("codex"), []any{nil, nil, nil})

	pi := filepath.Join(h.apPiDir(), "settings.json")
	writeText(t, pi, `{"defaultThinkingLevel":"high"}`)
	same(t, "pi", got("pimono"), []any{"high", "low", nil})
	writeText(t, pi, `{"defaultThinkingLevel":"high","modelThinkingLevels":{"a/n":"off"}}`)
	same(t, "pi for each model", got("pimono"), []any{nil, "high", "off"})
	same(t, "Oh My Pi", got("pi"), []any{nil, "low", nil})

	writeText(t, h.apOpenCodeFile(), `{"model":"a/n#max"}`)
	same(t, "opencode", got("opencode"), []any{nil, "low", "max"})
}

// ---- sign-in

func TestSignedOutText(t *testing.T) {
	for text, want := range map[string]bool{
		"Not logged in. Run `x login`.":                                true,
		"unexpected status 401 Unauthorized: proxy says no":            true,
		`API Error: 401 {"type":"error"}`:                              true,
		`{"code":401,"message":"no"}`:                                  true,
		"Invalid API key":                                              true,
		"Authentication required":                                      true,
		"Failed to authenticate. Please run /login":                    true,
		"warning: slow network\nYou are not authenticated":             true,
		"Please log in":                                                true,
		"x509: certificate signed by unknown authority: unauthorized":  false,
		"transport: authentication handshake failed: tls: bad record":  false,
		"407 Proxy Authentication Required":                            false,
		"Could not authenticate: connect ETIMEDOUT proxy.lan:443":       false,
		"failed to authenticate: request timed out":                    false,
		"Authentication failed: getaddrinfo ENOTFOUND auth.openai.com": false,
		"fetch failed":                          false,
		"took 401 ms":                           false,
		"Authenticated as user. Server crashed": false,
	} {
		same(t, text, signedOut(text), want)
	}
}

func TestToolSignedIn(t *testing.T) {
	h := chatHub(t)
	for _, k := range []string{"XDG_CONFIG_HOME", "CURSOR_API_KEY", "XAI_API_KEY"} {
		t.Setenv(k, "")
	}
	conf := filepath.Join(h.home, ".config/mtty")
	is := func(what, id string, want any) { t.Helper(); same(t, what, ssToolSignedIn(h.home, id), want) }
	const login = `{"a":{"key":"0123"}}`
	for id, file := range map[string]string{"opencode": ".local/share/opencode/auth.json", "codex": ".codex/auth.json", "pimono": ".config/mtty/pi-agent/auth.json",
		"pi": ".config/mtty/omp-agent/auth.json", "cursor": ".config/cursor/auth.json", "grok": ".grok/auth.json"} {
		is(id+" with no file", id, false)
		writeText(t, filepath.Join(h.home, file), "{}\n")
		is(id+" with an empty file", id, false)
		writeText(t, filepath.Join(h.home, file), login)
		is(id, id, true)
		_ = os.Remove(filepath.Join(h.home, file))
	}
	is("hermes", "hermes", nil)
	writeText(t, filepath.Join(conf, "pi-agent/models.json"), emptyPiModels)
	is("no provider", "pimono", false)
	writeText(t, filepath.Join(conf, "pi-agent/models.json"), `{"providers":{"x":{}}}`)
	is("a provider of the user", "pimono", nil)
	writeText(t, filepath.Join(conf, "omp-agent/agent.db"), "x")
	is("the database of Oh My Pi", "pi", nil)

	t.Setenv("ANTHROPIC_API_KEY", "")
	of := func(id string) any {
		for _, r := range h.apAgentList() {
			if r["id"] == id {
				return r["signedIn"]
			}
		}
		return "no row"
	}
	same(t, "rows", []any{of("claude"), of("hermes")}, []any{false, nil})
	chatWrite(t, h.claudeAccountsPath(), Msg{"accounts": []any{Msg{"id": "two", "name": "Two"}}})
	writeText(t, filepath.Join(h.home, ".claude-two/.credentials.json"), "x")
	same(t, "another account", of("claude"), true)
}

func TestLoginWaits(t *testing.T) {
	box := strings.Repeat("─", 40)
	for screen, want := range map[string]bool{
		"": false, "loading": false, box + "\n\n" + box: true,
		"fd not found. Downloading...\n" + box:                        false,
		"fd not found. Downloading...\nfd installed to /x\n" + box:    true,
		"Project trust\n" + box:                                       false,
		"Pick a theme\nenter to select\n" + box:                       false,
		"No models available. Use /login to log in.\n" + box + box:    true,
		"rg not found. Downloading...\nFailed to download rg\n" + box: true,
	} {
		same(t, screen, loginReady(screen), want)
	}
	const tick, rest = time.Millisecond, 20 * time.Millisecond
	n := 0
	look := func(at func(int) (string, bool)) func() (string, bool) {
		n = 0
		return func() (string, bool) { n++; return at(n) }
	}
	same(t, "ready", waitLoginReady(look(func(n int) (string, bool) { return map[bool]string{true: box}[n > 5], true }), tick, rest, 5*time.Second), true)
	same(t, "never still", waitLoginReady(look(func(n int) (string, bool) { return box + fmt.Sprint(n), true }), tick, rest, 100*time.Millisecond), false)
	same(t, "never ready", waitLoginReady(look(func(int) (string, bool) { return "x", true }), tick, rest, 100*time.Millisecond), false)
	same(t, "ended", []any{waitLoginReady(look(func(n int) (string, bool) { return box, n < 3 }), tick, time.Second, time.Minute), n}, []any{false, 3})
}

// ---- skills

func TestSkillRemove(t *testing.T) {
	h := chatHub(t)
	root := filepath.Join(h.home, ".hermes/skills")
	skill := func(dir string) string {
		f := filepath.Join(dir, "SKILL.md")
		writeText(t, f, "---\nname: "+filepath.Base(dir)+"\n---\n")
		return f
	}
	link := func(to, from string) {
		if err := os.Symlink(to, from); err != nil {
			t.Fatal(err)
		}
	}
	top, inner, keep := skill(filepath.Join(root, "top")), skill(filepath.Join(root, "cat/inner")), skill(filepath.Join(root, "cat/keep"))
	system := skill(filepath.Join(root, ".system/builtin"))
	deep := skill(filepath.Join(root, "cat/deep/er"))
	mine, away := skill(filepath.Join(h.home, "mine/linked")), skill(filepath.Join(h.home, "away/cat2/far"))
	link(filepath.Dir(mine), filepath.Join(root, "linked"))
	link(filepath.Join(h.home, "away/cat2"), filepath.Join(root, "cat2"))
	other := skill(filepath.Join(h.home, ".claude/skills/other"))

	for _, bad := range []string{"", root, root + "/SKILL.md", root + "/cat/SKILL.md", root + "/cat", root + "/top/../../../mine/linked/SKILL.md", mine, system, deep, other,
		root + "/cat2/far/SKILL.md", root + "/missing/SKILL.md"} {
		if h.removeSkill("hermes", bad) == nil {
			t.Errorf("%q was removed", bad)
		}
	}
	for _, f := range []string{top, inner, keep, system, deep, mine, away, other} {
		same(t, f, pathExists(f), true)
	}
	writeText(t, root+"/SKILL.md", "---\nname: root\n---\n")
	if h.removeSkill("hermes", root+"/SKILL.md") == nil || !pathExists(top) {
		t.Error("the skills folder was removed")
	}

	l := chatDial(t, h)
	r := l.ask(Msg{"t": "skill-remove", "harness": "hermes", "path": inner}, "skills")
	same(t, "the answer", []any{r["error"], len(listOf(r["list"])), pathExists(filepath.Dir(inner)), pathExists(keep)}, []any{nil, 4, false, true})
	r = l.ask(Msg{"t": "skill-remove", "harness": "hermes", "path": "/etc/SKILL.md"}, "skills")
	same(t, "an error", r["error"] != nil, true)
	same(t, "top", []any{h.removeSkill("hermes", top), pathExists(filepath.Dir(top))}, []any{nil, false})
	same(t, "a link", []any{h.removeSkill("hermes", root+"/linked/SKILL.md"), linkOrFile(root + "/linked"), pathExists(mine)}, []any{nil, false, true})
}

// ---- usage after a reset

func TestUsageAfterReset(t *testing.T) {
	now := time.Now().Truncate(time.Second)
	limit := func(d time.Duration) Msg {
		return Msg{"fiveHour": Msg{"used_percentage": 90, "resets_at": now.Add(d).Unix()}}
	}
	s := planState{}
	s.step(200, limit(10*time.Second), now)
	same(t, "asks at the reset", s.next.Sub(now), 10*time.Second+resetGrace)
	s.step(200, limit(-time.Second), now)
	same(t, "still the old limit", s.next.Sub(now), planPoll)
	s.step(429, nil, now)
	same(t, "429", s.next.Sub(now), planSlow)
	s.step(200, limit(10*time.Second), now)
	same(t, "after a 429", s.next.Sub(now), planSlow)

	h := chatHub(t)
	row := func(d time.Duration) []Msg { r := limit(d); r["signedIn"] = true; return []Msg{r} }
	due := func(l []Msg) time.Duration { h.noteReset(l, now); return h.plans.due.Sub(now) }
	same(t, "due", []any{due(row(time.Hour)), due(row(-1)), due(row(-1)), due(row(time.Hour)), due(row(-1))},
		[]any{time.Hour + resetGrace, resetRetry, 2 * resetRetry, time.Hour + resetGrace, resetRetry})
	h.noteReset([]Msg{limit(-1)}, now)
	same(t, "signed out", h.plans.due.IsZero(), true)

	// Only a link that asked gets the new rows.
	l, other := chatDial(t, h), chatDial(t, h)
	l.ask(Msg{"t": "usage-all"}, "usage-all")
	h.plans.mu.Lock()
	h.plans.due = now
	h.plans.mu.Unlock()
	h.tellReset(now)
	l.wait("the new rows", func(m Msg) bool { return m["t"] == "usage-all" })
	time.Sleep(50 * time.Millisecond)
	for len(other.in) > 0 {
		if m := <-other.in; m["t"] == "usage-all" {
			t.Error("a link that never asked got it")
		}
	}
}

// ---- voice

func TestHideVoice(t *testing.T) {
	for text, want := range map[string]string{
		"[Voice mode: speak short.]\nFix [this] now": "Fix [this] now",
		"[voice mode-on]\nhi":                        "hi", "[voice mode-off]\nhi\n[voice mode-on]\n": "hi\n[voice mode-on]\n",
		"[Voice mode: what": "[Voice mode: what", "[Voice mode: a\nb]\nc": "[Voice mode: a\nb]\nc", "say [voice mode-on]\n": "say [voice mode-on]\n",
	} {
		same(t, text, hideVoice(text), want)
	}
	h := chatHub(t)
	id := "11111111-2222-3333-4444-555555555555"
	user := func(text string) Msg {
		return Msg{"type": "response_item", "payload": Msg{"type": "message", "role": "user", "content": []any{Msg{"type": "input_text", "text": text}}}}
	}
	chatWrite(t, filepath.Join(h.home, ".codex/sessions/2026/01/02/rollout-2026-01-02T00-00-00-"+id+".jsonl"),
		Msg{"type": "session_meta", "payload": Msg{"id": id, "cwd": "/x"}}, user("[Voice mode: speak short.]\nhello there"), user("[voice mode-off]\ntyped words"))
	list := h.buildHistory(10)
	if len(list) != 1 {
		t.Fatalf("history: %v", list)
	}
	same(t, "title", list[0]["title"], "hello there")
	hits, _ := h.searchHistory("voice mode")
	same(t, "search for the mark", len(hits), 0)
	hits, _ = h.searchHistory("typed")
	same(t, "search", []any{len(hits), hits[0]["snippet"]}, []any{1, "typed words"})
	f, _ := h.ceFindChatFile("codex", id)
	same(t, "peek", cePeekFile(f), []cePeekMsg{{"user", "hello there"}, {"user", "typed words"}})
}

// ---- the port of the page for PCs

func TestWebPort(t *testing.T) {
	h := chatHub(t)
	taken, err := net.Listen("tcp4", "0.0.0.0:0")
	if err != nil {
		t.Fatal(err)
	}
	defer taken.Close()
	free, _ := net.Listen("tcp4", "0.0.0.0:0")
	next := free.Addr().(*net.TCPAddr).Port
	_ = free.Close()
	h.port = next - 1
	webPorts[h.port] = taken.Addr().(*net.TCPAddr).Port
	defer delete(webPorts, h.port)
	w := NewWebServer(h)
	w.conf.On = true
	same(t, "wanted", w.view()["port"], webPorts[h.port])
	same(t, "tells the phone", w.startListener(), true)
	defer w.stopListener()
	same(t, "the real one", w.view()["port"], next)
	w.stopListener()
	_ = taken.Close()
	w.startListener()
	same(t, "free again", w.view()["port"], webPorts[h.port])
	same(t, "cookie", w.cookieName(), fmt.Sprintf("mtty_pc_%d", next))
	h.port = 8767
	same(t, "release", w.ports(), []int{7777, 8768})
	h.port = 18767
	same(t, "dev", w.ports(), []int{17777, 18768})
}
