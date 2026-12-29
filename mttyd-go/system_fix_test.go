package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func readText(t *testing.T, path string) string {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func writeText(t *testing.T, path, text string) {
	t.Helper()
	if err := writeAtomicFile(path, []byte(text), 0o600); err != nil {
		t.Fatal(err)
	}
}

// ---- the start

func TestSystemCommandDirGuard(t *testing.T) {
	odd := filepath.Join(t.TempDir(), "bin")
	if err := os.Symlink(systemBin, odd); err != nil {
		t.Fatal(err)
	}
	for _, c := range []struct {
		exe, want, dir string
		installed      bool
	}{
		{installedMttyd, "", systemBin, true},
		{installedMttyd, "/t/bin", "/t/bin", true},
		{"/tmp/mttyd-check", "", "", false},
		{"/tmp/mttyd-check", "/t/bin", "/t/bin", false},
		{"/tmp/mttyd-check", systemBin + "/", "", false},
		{"/tmp/mttyd-check", odd, "", false},
	} {
		dir, installed := commandDir(c.exe, c.want)
		same(t, c.exe+" "+c.want, []any{dir, installed}, []any{c.dir, c.installed})
	}
}

func TestSystemCommandsAndScripts(t *testing.T) {
	h := chatHub(t)
	h.mttydDir = t.TempDir()
	writeText(t, filepath.Join(h.mttydDir, "mtty-as-user.sh"), "#!/bin/sh\n# as user\n")
	dir := t.TempDir()
	t.Setenv("MTTY_LINK_DIR", dir)
	link := func(name string) string { to, _ := os.Readlink(filepath.Join(dir, name)); return to }
	// What is there before: a link to a live program, a program, a script of the user.
	_ = os.Symlink("/bin/sh", filepath.Join(dir, "mtty-api"))
	writeText(t, filepath.Join(dir, "systemctl"), "real")
	omp := filepath.Join(h.configDir, "omp.sh")
	writeText(t, omp, "mine")

	h.setupSystem(t.Context())
	exe, _ := os.Executable()
	same(t, "a test replaces nothing", []any{link("mtty-api"), readText(t, filepath.Join(dir, "systemctl")), readText(t, omp)}, []any{"/bin/sh", "real", "mine"})
	same(t, "new links", []any{link("mtty-run"), link("mtty-browser"), link("journalctl")}, []any{exe, exe, exe})
	for _, f := range []string{"mtty-module", "mtty-shell", "mtty-fast", "mtty-as-user"} {
		if st, err := os.Stat(filepath.Join(dir, f)); err != nil || st.Mode().Perm() != 0o755 {
			t.Errorf("%s: %v %v", f, st, err)
		}
	}
	if s := readText(t, filepath.Join(h.configDir, "pimono.sh")); !strings.Contains(s, `C="`+h.configDir+`"`) {
		t.Errorf("pimono.sh: %s", s)
	}
	for _, f := range []string{"pi-install.sh", "opencode.sh", "codex.sh", "agy.sh"} {
		if s := readText(t, filepath.Join(h.configDir, f)); strings.Contains(s, "@INSTALL@") || strings.Contains(s, "{{") {
			t.Errorf("%s has a template mark", f)
		}
	}

	// The mttyd of the app takes them over.
	h.installCommands(installedMttyd, dir, true)
	h.writeAgentScripts(true)
	same(t, "installed", []any{link("mtty-api"), link("systemctl"), strings.Contains(readText(t, omp), "omp-agent")}, []any{installedMttyd, installedMttyd, true})
	for _, name := range uutilsWithGnu(gnuTools) {
		same(t, name, link(name), gnuTools+name)
	}
	bin := t.TempDir()
	for name, to := range map[string]string{"gnucat": "", "cat": "../lib/cargo/bin/coreutils/cat", "gnurm": "", "rm": "gnurm", "gnuplot": ""} {
		if to == "" {
			writeText(t, filepath.Join(bin, name), "")
		} else if err := os.Symlink(to, filepath.Join(bin, name)); err != nil {
			t.Fatal(err)
		}
	}
	same(t, "only the ones of uutils", uutilsWithGnu(bin+"/gnu"), []string{"cat"})
	if left, _ := filepath.Glob(filepath.Join(dir, "*.new")); len(left) > 0 {
		t.Errorf("left over: %v", left)
	}
}

// ---- schedules

func TestSystemSchedulesFile(t *testing.T) {
	h := chatHub(t)
	file, now := h.schedulesPath(), time.Now().UnixMilli()
	for _, text := range []string{"null", `{"list":null}`, `[]`, ""} {
		writeText(t, file, text)
		h.ssClaimDue(now)
		same(t, "not touched", readText(t, file), text)
	}
	s, ok := ssCleanSchedule(map[string]any{"id": "a", "repeat": "hours", "every": 5.0, "prompt": "p", "cwd": "/", "harness": "claude"})
	if !ok {
		t.Fatal("bad schedule")
	}
	writeText(t, file, "null")
	if err := h.ssEditSchedules(func(l *[]ssSchedule) { ssSaveSchedule(l, *s, now) }); err != nil {
		t.Fatal(err)
	}
	same(t, "saved over null", len(h.ssReadSchedules()), 1)

	// Entries that this version does not know stay, and a tick with nothing due writes nothing.
	b, _ := json.Marshal(Msg{"other": 1, "list": []any{nil, 7, "x", Msg{"id": "new", "repeat": "moon"}, *s}})
	writeText(t, file, string(b))
	h.ssClaimDue(now) // notes the first look at s
	text := readText(t, file)
	for _, want := range []string{`"moon"`, `"other"`, `"x"`, "null", "7"} {
		if !strings.Contains(text, want) {
			t.Errorf("%s is lost: %s", want, text)
		}
	}
	old := time.Now().Add(-time.Hour).Truncate(time.Second)
	_ = os.Chtimes(file, old, old)
	h.ssClaimDue(now + 30_000)
	st, _ := os.Stat(file)
	same(t, "no write", []any{st.ModTime().Equal(old), readText(t, file)}, []any{true, text})
	same(t, "due later", len(h.ssClaimDue(now+6*3_600_000)), 1)
}

func TestSystemScheduleFollowsTheZone(t *testing.T) {
	t.Setenv("TZ", "") // puts it back at the end
	_ = os.Unsetenv("TZ")
	link := filepath.Join(t.TempDir(), "localtime")
	was := ssZoneFile
	ssZoneFile = link
	t.Cleanup(func() { ssZoneFile = was })
	from := time.Date(2026, 1, 5, 0, 0, 0, 0, time.UTC)
	s := ssSchedule{On: true, Repeat: "daily", At: "09:00", Since: from.UnixMilli()}
	for zone, hour := range map[string]int{"Asia/Tokyo": 24, "Europe/Warsaw": 8} { // 09:00 in Tokyo is 00:00 UTC: the next day
		if !pathExists("/usr/share/zoneinfo/" + zone) {
			t.Skip("no zone files")
		}
		if err := replaceLink("/usr/share/zoneinfo/"+zone, link); err != nil {
			t.Fatal(err)
		}
		next, _ := ssNextRun(s, from.UnixMilli())
		same(t, zone, time.UnixMilli(next).UTC(), from.Add(time.Duration(hour)*time.Hour))
		once, _ := ssParseDate("2026-01-06T09:00")
		same(t, zone+" once", time.UnixMilli(once).UTC().Hour(), hour%24)
	}
}

// ---- plan limits

func TestSystemPlanLimits(t *testing.T) {
	h := chatHub(t)
	var calls, status atomic.Int32
	status.Store(200)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		if r.Header.Get("Authorization") != "Bearer fake" || r.Header.Get("anthropic-beta") == "" {
			t.Errorf("headers: %v", r.Header)
		}
		if r.URL.Path == "/elsewhere" {
			t.Error("the token followed a redirect")
		}
		w.Header().Set("Location", "/elsewhere")
		w.WriteHeader(int(status.Load()))
		_, _ = w.Write([]byte(`{"five_hour":{"utilization":76,"resets_at":"2026-11-17T14:29:59.899272+00:00"},"seven_day":null,"seven_day_sonnet":{"utilization":12},
			"limits":[{"kind":"weekly_scoped","percent":10,"scope":{"model":{"display_name":"Fable"}}},{"kind":"weekly_all","percent":1}]}`))
	}))
	defer srv.Close()
	was := planUsageURL
	planUsageURL = srv.URL
	t.Cleanup(func() { planUsageURL = was })

	h.refreshPlans(true)
	same(t, "no account, no call", calls.Load(), int32(0))

	login := filepath.Join(h.home, ".claude/.credentials.json")
	writeText(t, login, `{"claudeAiOauth":{"accessToken":"fake"}}`)
	h.refreshPlans(true)
	file := filepath.Join(h.cacheDir, "limits.json")
	five := map[string]any{"used_percentage": 76.0, "resets_at": 1794925799.0}
	kept := mapOf(ceReadJSONMap(file)["claude"])
	same(t, "limits.json", []any{kept["fiveHour"], kept["sevenDay"], kept["at"] != nil, len(kept)}, []any{five, nil, true, 3})
	if strings.Contains(readText(t, file), "fake") {
		t.Error("the token is in limits.json")
	}
	row := Msg{"harness": "claude", "stale": true}
	h.planRow(row)
	b, _ := json.Marshal(row["windows"])
	same(t, "row", []any{row["stale"], string(b)}, []any{false, `[{"label":"Sonnet (7 days)","resets_at":null,"used_percentage":12},{"label":"Fable (7 days)","resets_at":null,"used_percentage":10}]`})

	seen := func(at int64) Msg {
		return h.withPlan("claude", Msg{"fiveHour": nil, "sevenDay": "own"}, at).(Msg)
	}
	same(t, "a chat gets the newer poll", []any{seen(1)["fiveHour"] != nil, seen(1)["sevenDay"]}, []any{true, "own"})
	same(t, "a chat that heard more keeps its own", seen(time.Now().Add(time.Hour).UnixMilli())["fiveHour"], nil)

	old := time.Now().Add(-time.Hour).Truncate(time.Second)
	_ = os.Chtimes(file, old, old)
	h.askPlans(false)
	same(t, "not due", calls.Load(), int32(1))
	h.refreshPlans(true)
	st, _ := os.Stat(file)
	same(t, "the same numbers: no write", []any{calls.Load(), st.ModTime().Equal(old)}, []any{int32(2), true})
	status.Store(302)
	h.refreshPlans(true)
	same(t, "one call", calls.Load(), int32(3))
	same(t, "the login file stays", readText(t, login), `{"claudeAiOauth":{"accessToken":"fake"}}`)
}

func TestSystemPlanSteps(t *testing.T) {
	now, s := time.Now(), planState{}
	wait := func(status int, data Msg) time.Duration { s.step(status, data, now); return s.next.Sub(now) }
	d := Msg{"fiveHour": nil}
	same(t, "waits", []any{wait(200, d), wait(0, nil), wait(401, nil), s.stale, wait(0, nil), s.stale}, []any{planPoll, planPoll, planSlow, true, planPoll, true})
	same(t, "429", []any{wait(429, nil), wait(429, nil), wait(429, nil), wait(429, nil), wait(429, nil), wait(429, nil)},
		[]any{time.Minute, 2 * time.Minute, 4 * time.Minute, planMax, planMax, planMax})
	same(t, "after a 429", []any{wait(200, d), s.stale, s.fails}, []any{planSlow, false, 0})
}

// ---- models

func TestSystemModelLoadHoldsNoLock(t *testing.T) {
	h := chatHub(t)
	clearModelCache()
	t.Cleanup(clearModelCache)
	var loads atomic.Int32
	started, finish := make(chan struct{}, 9), make(chan struct{})
	slow := func() []Msg { loads.Add(1); started <- struct{}{}; <-finish; return []Msg{{"id": "old"}} }
	got := make(chan []Msg, 2)
	for range 2 {
		go func() { got <- h.cachedModels("a", nil, nil, slow) }()
	}
	<-started
	within := func(what string, fn func()) {
		t.Helper()
		done := make(chan struct{})
		go func() { fn(); close(done) }()
		select {
		case <-done:
		case <-time.After(5 * time.Second):
			t.Fatal(what + " waits for the load")
		}
	}
	within("another agent", func() { h.cachedModels("b", nil, nil, func() []Msg { return []Msg{{"id": "b"}} }) })
	time.Sleep(20 * time.Millisecond) // the second ask joins the load
	same(t, "one load", loads.Load(), int32(1))
	within("a saved key", clearModelCache)
	fresh := func() []Msg { return []Msg{{"id": "new"}} }
	within("a load after the key", func() { h.cachedModels("a", nil, nil, fresh) })
	close(finish)
	<-got
	<-got
	same(t, "the old load leaves no old list", h.cachedModels("a", nil, nil, slow)[0]["id"], "new")
}

// ---- delegates

func TestSystemDelegatePromptIsNoFlag(t *testing.T) {
	for _, prompt := range []string{"--help", "--bg", " -h", "--model=x y", "--role", "plain --words stay"} {
		o := parseDlgArgs(delegateArgv(Msg{"harness": "codex", "model": "m", "prompt": prompt}, "/w")[1:])
		same(t, prompt, []any{o.help, o.bg, o.harness, o.model, o.role, o.cwd}, []any{false, true, "codex", "m", "", "/w"})
		// The copy that --bg starts parses the prompt again (dlgBackground).
		again := parseDlgArgs([]string{o.harness, "--cwd", o.cwd, "--model", o.model, "--", o.prompt})
		same(t, prompt+" again", []any{again.help, again.bg, again.model, again.role, again.prompt}, []any{false, false, "m", "", o.prompt})
		same(t, "the prompt", again.prompt, strings.TrimSpace(prompt))
	}
}

// ---- the account switch

func TestSystemSwitchKeepsTheChatAlive(t *testing.T) { testSwitch(t, chatHub(t)) }

func TestSystemSwitchInThePTYHost(t *testing.T) {
	h, _ := hostHub(t)
	testSwitch(t, h)
	if ps := h.pty.get("s"); ps == nil || !ps.hosted {
		t.Error("the chat is not in the host")
	}
}

func testSwitch(t *testing.T, h *Hub) {
	args, refuse := filepath.Join(h.home, "args"), filepath.Join(h.home, "refuse")
	bin := filepath.Join(h.home, ".local/bin/claude")
	writeText(t, bin, "#!/bin/sh\necho \"$CLAUDE_CONFIG_DIR|$POD_GUARD| $*\" >> "+args+`
if [ -n "$CLAUDE_CONFIG_DIR" ] && [ -f `+refuse+` ]; then echo "Failed to resume session: no" >&2; exit 1; fi
echo '{"type":"system","subtype":"init","session_id":"chat1","model":"claude-opus-5-5","permissionMode":"plan"}'
exec cat
`)
	_ = os.Chmod(bin, 0o755)
	chatWrite(t, h.claudeAccountsPath(), Msg{"accounts": []any{Msg{"id": "two", "name": "Two", "dir": "$HOME/.claude-two"}}})
	chatWrite(t, claudeTranscriptPath(h.home, h.home, "chat1"), chatUser("1", "hello"))
	name, err := h.newSession(Msg{"name": "s", "cwd": h.home, "harness": "claude", "headless": true, "resume": "chat1", "guard": true, "effort": "high"})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { h.killSession(name) })
	until := func(what string, ok func() bool) {
		t.Helper()
		for end := time.Now().Add(6 * time.Second); !ok(); time.Sleep(10 * time.Millisecond) {
			if time.Now().After(end) {
				t.Fatalf("%s: %+v\n%s", what, h.sessionByName(name), readText(t, args))
			}
		}
	}
	model := func() string {
		ps := h.pty.get(name)
		if ps == nil {
			return ""
		}
		ps.stream.mu.Lock()
		defer ps.stream.mu.Unlock()
		return ps.stream.model
	}
	until("init", func() bool { return model() != "" })
	first := h.pty.get(name)
	first.stream.mu.Lock()
	first.stream.effort = "high"
	first.stream.mu.Unlock()

	// A start that fails leaves the old program alone.
	status := filepath.Join(h.cacheDir, "status")
	if err := os.Rename(status, status+".x"); err != nil {
		t.Fatal(err)
	}
	writeText(t, status, "no folder")
	if err := h.switchAccount(name, "claude_two"); err == nil {
		t.Error("no error")
	}
	_ = os.Remove(status)
	_ = os.Rename(status+".x", status)
	select {
	case <-first.exited:
		t.Fatal("the old program is gone")
	default:
	}
	if s := h.sessionByName(name); s == nil || s.Window != "claude" || h.pty.get(name) != first {
		t.Fatalf("the old session is gone: %+v", s)
	}

	// Claude Code refuses the chat on the new account: the chat goes on where it was.
	writeText(t, refuse, "")
	l := chatDial(t, h)
	if err := h.switchAccount(name, "claude_two"); err != nil {
		t.Fatal(err)
	}
	if e := l.wait("error", func(m Msg) bool { return m["t"] == "error" }); !strings.Contains(e.Str("error"), "Failed to resume session: no") {
		t.Errorf("error: %v", e)
	}
	until("back on the old account", func() bool { s := h.sessionByName(name); return s != nil && s.Window == "claude" && model() != "" })

	_ = os.Remove(refuse)
	h.pty.get(name).stream.mu.Lock()
	h.pty.get(name).stream.effort = "high"
	h.pty.get(name).stream.mu.Unlock()
	if err := h.switchAccount(name, "claude_two"); err != nil {
		t.Fatal(err)
	}
	until("the new account", func() bool { return h.sessionByName(name).Window == "claude_two" && model() != "" })
	lines := strings.Split(strings.TrimSpace(readText(t, args)), "\n")
	last := lines[len(lines)-1]
	for _, want := range []string{"claude-two|/tmp|", "--model claude-opus-5-5", "--effort high", "--permission-mode plan", "--resume chat1"} {
		if !strings.Contains(last, want) {
			t.Errorf("no %q in %s", want, last)
		}
	}
}
