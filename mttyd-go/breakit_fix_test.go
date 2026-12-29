package main

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

// Bugs of the round of 2026-12-29.

// fakeBin puts a shell script into a folder that is the first of PATH.
func fakeBin(t *testing.T, name, script string) (dir string) {
	t.Helper()
	dir = t.TempDir()
	writeFile(t, filepath.Join(dir, name), "#!/bin/sh\n"+script+"\n", 0o755)
	t.Setenv("PATH", dir+":"+os.Getenv("PATH"))
	return dir
}

func TestOnceScheduleOfThePast(t *testing.T) {
	at := time.Date(2026, 6, 1, 10, 5, 0, 0, ssZone())
	ms := func(d time.Duration) int64 { return at.Add(d).UnixMilli() }
	s := ssSchedule{ID: "a", Repeat: "once", At: "2026-06-01T10:05", On: true}
	var list []ssSchedule
	ssSaveSchedule(&list, s, ms(-5*time.Minute))
	same(t, "due after its time", []bool{ssIsDue(list[0], ms(-time.Second)), ssIsDue(list[0], ms(48*time.Hour))}, []bool{false, true})
	s.On = false
	ssSaveSchedule(&list, s, ms(-4*time.Minute))
	s.On = true
	ssSaveSchedule(&list, s, ms(10*time.Minute))
	same(t, "on again after its time", ssIsDue(list[0], ms(48*time.Hour)), false)
}

func TestStatusWatcherOnlyForClaude(t *testing.T) {
	h := chatHub(t)
	for _, w := range []string{"shell", "codex", "claude"} {
		h.chat.StartStatusWatcher(&SessionInfo{Name: w, Window: w, Gen: 1, StatusFile: filepath.Join(h.cacheDir, "status", w+".json")})
		defer h.chat.OnSessionKilled(w)
	}
	coreWait(t, "the file", func() bool { return pathExists(filepath.Join(h.cacheDir, "status", "claude.json.events")) })
	h.chat.mu.Lock()
	defer h.chat.mu.Unlock()
	same(t, "watchers", []bool{h.chat.watchers["shell"] != nil, h.chat.watchers["codex"] != nil, h.chat.watchers["claude"] != nil}, []bool{false, false, true})
}

// A rewind and a switch of the account copy a chat: each reply counts once, also after a restart, with another price, when a
// copy replaces its source, and when the source is gone.
func TestUsageCountsCopiesOnce(t *testing.T) {
	h := chatHub(t)
	line := func(id string, in int) Msg {
		return Msg{"type": "assistant", "timestamp": time.Now().UTC().Format(time.RFC3339), "message": Msg{"id": id, "model": "neon", "usage": Msg{"input_tokens": in, "output_tokens": 1}}}
	}
	chatWrite(t, h.claudeAccountsPath(), Msg{"accounts": []any{Msg{"id": "two", "name": "Two", "dir": "$HOME/.claude-two"}}})
	a, b := filepath.Join(h.home, ".claude/projects/-a/one.jsonl"), filepath.Join(h.home, ".claude-two/projects/-a/one.jsonl")
	total := func() int64 {
		t.Helper()
		if m := h.buildUsageHistory(2)["models"].(usageMap)["neon"]; m != nil {
			return m.Input
		}
		return 0
	}
	restart := func() { scanMu.Lock(); defer scanMu.Unlock(); clear(usageFiles); usagePrices = nil }
	chatWrite(t, a, line("m1", 1), line("m1", 1), line("m2", 10))
	same(t, "the chat", total(), int64(11))
	st, _ := os.Stat(a)
	same(t, "rewind", chatPoint{file: a, end: st.Size()}.copyHead(filepath.Join(filepath.Dir(a), "two.jsonl"), func(l []byte) []byte { return l }), nil)
	same(t, "after a rewind", total(), int64(11))
	same(t, "switch", copyTranscript(a, b), nil)
	chatWrite(t, b, line("m3", 100))
	same(t, "after a switch", total(), int64(111))
	same(t, "switch back", copyTranscript(b, a), nil)
	chatWrite(t, a, line("m4", 1000))
	same(t, "after the switch back", total(), int64(1111))
	restart()
	same(t, "after a restart", total(), int64(1111))
	restart()
	text := readText(t, h.usageStore())
	writeText(t, h.usageStore(), strings.Replace(text, `"neon":{"In":0`, `"neon":{"In":1`, 1))
	same(t, "with another price", total(), int64(1111))
	same(t, "delete", os.Remove(a), nil)
	same(t, "with the source gone", total(), int64(1111))

	pi := filepath.Join(h.home, ".local/share/mtty/pimono-history/x.jsonl")
	entry := Msg{"type": "message", "id": "e1", "timestamp": time.Now().UTC().Format(time.RFC3339), "message": Msg{"role": "assistant", "model": "neon", "usage": Msg{"input": 10_000}}}
	chatWrite(t, pi, Msg{"type": "session", "id": "x", "cwd": "/w"}, entry)
	chatWrite(t, filepath.Join(filepath.Dir(pi), "y.jsonl"), Msg{"type": "session", "id": "y", "cwd": "/w"}, entry)
	same(t, "pi", total(), int64(11_111))

	// The counts of an older mttyd have no IDs.
	restart()
	old := usageCache{V: usageCacheV, Files: map[string]*usageFile{pi: {Kind: kindPi, Agent: "pimono", Offset: 1, Days: usageDays{"2020-01-01": nil}},
		"/gone/z.jsonl": {Kind: kindClaude, Agent: "claude", Days: usageDays{}}}}
	same(t, "old file", ceWriteJSONAtomic(h.usageStore(), old), nil)
	same(t, "counted again", total(), int64(10_111))
}

func TestCleanTakesOldAttachments(t *testing.T) {
	h := chatHub(t)
	old, fresh := filepath.Join(attachDir(), "a-old.png"), filepath.Join(attachDir(), "b-new.png")
	putAt(t, old, "x")
	putAt(t, fresh, "x")
	past := time.Now().Add(-48 * time.Hour)
	_ = os.Chtimes(old, past, past)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	go h.runTmpCleaner(ctx) // Auto Clean is off
	h.idle <- struct{}{}
	coreWait(t, "the sweep", func() bool { return !pathExists(old) })
	same(t, "a new one", pathExists(fresh), true)
}

func TestSweepKeepsAStoreThatDoesNotRead(t *testing.T) {
	h := chatHub(t)
	d := filepath.Join(h.home, ".local/share/mtty/checkpoints/x")
	putAt(t, d+"/mtty.json", `{"top":"/tmp/proj","list":[{"id":"1","at":`)
	putAt(t, d+"/objects/keep", "x")
	h.sweepCheckpoint(context.Background(), d)
	same(t, "the store", pathExists(d+"/objects/keep"), true)
}

func TestUnitEnvironmentQuotes(t *testing.T) {
	t.Setenv("HOME", t.TempDir())
	for line, want := range map[string]string{
		`OPTS="-a -b" NAME='x y'`:         `export OPTS='-a -b' NAME='x y'; `,
		`"OPTS=-a -b" 'NAME=x' E=`:        `export OPTS='-a -b' NAME='x' E=''; `,
		`"A=\"b c\"" B=\'d E=\x F='g\sh'`: `export A='"b c"' B=''\''d' E='\x' F='g h'; `,
		`A=pre"mid dle"end B=it"s C=1`:    `export A='premid dleend' B='it"s' C='1'; `,
	} {
		e := entryOfUnit(parseUnit("[Service]\nEnvironment="+line+"\nExecStart=/usr/bin/env\n"), "x.service", "")
		if got := fmt.Sprintf("%+v", *e); !strings.Contains(got, shellQuote(want+"exec /usr/bin/env")) && !strings.Contains(got, want) {
			t.Errorf("%s: %s", line, got)
		}
	}
}

func TestPictureStoreHasASizeLimit(t *testing.T) {
	dir := t.TempDir()
	var list []picEntry
	for i := range 4 {
		p := putAt(t, filepath.Join(dir, itoa(i)), strings.Repeat("x", 10))
		list = append(list, picEntry{ID: itoa(i), Images: []string{p, p}})
	}
	ids := func(l []picEntry) (out string) {
		for _, e := range l {
			out += e.ID
		}
		return out
	}
	same(t, "entries", []string{ids(newestPics(list, 9, 40, map[string]int64{})), ids(newestPics(list, 9, 25, map[string]int64{})), ids(newestPics(list, 3, 40, map[string]int64{}))}, []string{"0123", "23", "123"})
}

func TestSearchFoldsEachAlphabet(t *testing.T) {
	for _, tc := range []struct {
		q, line string
		want    bool
	}{
		{"сборка", `{"text":"Новая СБОРКА готова"}`, true}, {"Сборка", `сборк сборка`, true}, {"сборка", `сборк`, false}, {"сборка", `ссссборк`, false},
		{"größe", `die GRÖßE`, true}, {"straße", `STRAẞE`, true}, {"éa", `xÉA`, true}, {"ab é", `AB É`, true}, {"日本", `x日本`, true}, {"日本", `日 本`, false},
		{"error", `An ERROR`, true}, {"error", `erro`, false},
		{"İs", `İSTANBUL`, true}, {"ǆa", `ǅA`, true}, {"kelvin", "\u212aelvin", true}, {"3K", "3\u212a", true}, {"12k", `x12`, false}, {"/usr/BIN", `cd /USR/bin`, true},
	} {
		same(t, tc.q+" in "+tc.line, lineMatcher(tc.q)([]byte(tc.line)), tc.want)
	}
}

func TestNewSearchEndsTheOldOne(t *testing.T) {
	h := chatHub(t)
	for i := range 40 {
		chatWrite(t, filepath.Join(h.home, ".claude/projects/-a", fmt.Sprintf("c%d.jsonl", i)), chatUser("1", "needle"))
	}
	n := 0
	hits, more := h.searchHistory("needle", func() bool { n++; return n > 2 })
	same(t, "two rounds", []any{len(hits), more}, []any{2 * searchAtOnce, true})

	c, hold, seen := &Client{}, make(chan struct{}), make(chan bool)
	c.runModule("search", true, func() { hold <- struct{}{}; <-hold; seen <- c.waits("search") })
	<-hold // it runs
	c.runModule("search", true, func() { seen <- c.waits("search") })
	close(hold)
	same(t, "waits", []bool{<-seen, <-seen}, []bool{true, false})
}

func TestFindFoldersRunsNoGit(t *testing.T) {
	h := chatHub(t)
	log := filepath.Join(h.home, "git.log")
	for _, p := range []string{"one", "group/group", "group/other"} {
		putAt(t, h.home+"/projects/"+p+"/.git/", "")
	}
	fakeBin(t, "git", "echo x >> "+shellQuote(log))
	paths := []string{}
	for _, p := range h.pgProjects(true) {
		paths = append(paths, p.Str("path"))
	}
	slices.Sort(paths)
	same(t, "paths", paths, []string{h.home + "/projects/group/group", h.home + "/projects/one"})
	same(t, "git ran", pathExists(log), false)
}

// ---- agents

func TestBackgroundDelegateSaysWhyItDidNotStart(t *testing.T) {
	home := cliHome(t)
	for want, args := range map[string][]string{"Invalid model": {"claude", "--model", "bad!model"}, "Invalid effort": {"claude", "--effort", "b@d"}, "omp.sh": {"pi"}} {
		cmd := exec.Command(os.Args[0], append(append([]string{"delegate"}, args...), "--bg", "--cwd", home, "--", "hello")...)
		cmd.Env = append(os.Environ(), "MTTY_CLI_TEST=1")
		var out, errOut bytes.Buffer
		cmd.Stdout, cmd.Stderr = &out, &errOut
		err := cmd.Run()
		if err == nil || out.Len() > 0 || !strings.Contains(errOut.String(), want) {
			t.Errorf("%v: %v, %q, %q", args, err, out.String(), errOut.String())
		}
	}
}

func TestNobodyAskedForTheAccounts(t *testing.T) {
	h := chatHub(t)
	reads := func(others bool) bool {
		h.plans.mu.Lock()
		h.plans.others = map[string]Msg{"mark": {}}
		h.plans.mu.Unlock()
		h.tellAccounts(others)
		h.plans.mu.Lock()
		defer h.plans.mu.Unlock()
		return h.plans.others["mark"] == nil
	}
	same(t, "a Claude number, a turn of Codex", []bool{reads(false), reads(true)}, []bool{false, true})
	h.plans.others = nil
	h.tellAccounts(false)
	same(t, "the first one fills them", h.plans.others != nil, true)
}

// toolsRun runs ensureTools with a fake apt-get. It gives the calls.
func toolsRun(h *Hub) string {
	log := filepath.Join(h.home, "apt.log")
	_ = os.Remove(log)
	h.ensureTools(context.Background())
	b, _ := os.ReadFile(log)
	return string(b)
}

func TestToolsInstallTakesTheRealAdb(t *testing.T) {
	h := chatHub(t)
	dir := t.TempDir()
	t.Setenv("PATH", dir)
	for _, name := range []string{"sh", "mkdir", "touch"} {
		same(t, name, os.Symlink("/usr/bin/"+name, filepath.Join(dir, name)), nil)
	}
	writeFile(t, filepath.Join(dir, "apt-get"), "#!/bin/sh\necho \"$*\" >> \"$HOME/apt.log\"\n", 0o755)
	same(t, "our link", os.Symlink(testBinary(t), filepath.Join(dir, "adb")), nil)
	if got := toolsRun(h); !strings.Contains(got, " adb ") {
		t.Errorf("no adb: %s", got)
	}
	real := t.TempDir()
	writeFile(t, filepath.Join(real, "adb"), "#!/bin/sh\n", 0o755)
	t.Setenv("PATH", dir+":"+real)
	same(t, "a stamp", os.Remove(filepath.Join(h.cacheDir, "tools.stamp")), nil)
	if got := toolsRun(h); got == "" || strings.Contains(got, " adb ") {
		t.Errorf("adb again: %s", got)
	}
}

func TestToolsInstallWithABadPackage(t *testing.T) {
	stamp := func(fake string) bool {
		h := chatHub(t)
		dir := t.TempDir()
		t.Setenv("PATH", dir)
		for _, name := range []string{"sh", "mkdir", "touch"} {
			_ = os.Symlink("/usr/bin/"+name, filepath.Join(dir, name))
		}
		writeFile(t, filepath.Join(dir, "apt-get"), "#!/bin/sh\n"+fake, 0o755)
		h.ensureTools(context.Background())
		return pathExists(filepath.Join(h.cacheDir, "tools.stamp"))
	}
	same(t, "apt does not know a package", stamp(`case "$*" in *traceroute*) exit 100;; esac`), true)
	same(t, "no network", stamp(`exit 100`), false)
	same(t, "another apt runs", stamp(`case "$*" in "-y "*" install "*) exit 100;; esac`), false)
	same(t, "all good", stamp(``), true)
}

func TestOldPricesServeDuringTheDownload(t *testing.T) {
	was := loadPrices
	hold, done := make(chan struct{}), make(chan struct{})
	pricesMu.Lock()
	list, at, try := prices, pricesAt, pricesTry
	prices, pricesAt, pricesTry = map[string]apiPrice{"neon": {In: 1}}, time.Now().Add(-2*pricesKept), time.Time{}
	pricesMu.Unlock()
	loadPrices = func() map[string]apiPrice { <-hold; return map[string]apiPrice{"neon": {In: 2}} }
	h := &Hub{cacheDir: t.TempDir()}
	go func() { h.freshPrices(); h.freshPrices(); close(done) }()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Error("the caller waits for the download")
	}
	p, _ := priceOf("neon")
	same(t, "the old price", p.In, 1.0)
	close(hold)
	<-done
	coreWait(t, "the new price", func() bool {
		p, _ := priceOf("neon")
		return p.In == 2 && pathExists(filepath.Join(h.cacheDir, "prices.json"))
	})
	pricesMu.Lock()
	prices, pricesAt, pricesTry, loadPrices = list, at, try, was
	pricesMu.Unlock()
}

func TestSkillsHaveOneRead(t *testing.T) {
	h := hubHome(t)
	for _, d := range []string{".cursor", ".hermes", ".grok"} {
		writeText(t, filepath.Join(h.home, d, "skills/log/SKILL.md"), "---\nname: log\ndescription: d\n---\nx\n")
	}
	all := h.allSkills()
	same(t, "alike", sameSkill(all[0], all[1]) && sameSkill(all[0], all[2]), true)
	same(t, "gone", os.RemoveAll(all[0].dir), nil)
	same(t, "from the first read", sameSkill(all[0], all[1]), true)
	same(t, "a queue of its own", queueOf("hub") != queueOf("send"), true)
}

func TestKeyScanReadsAProjectOnce(t *testing.T) {
	h := chatHub(t)
	putAt(t, h.home+"/projects/demo/a.p12", "x")
	putAt(t, h.home+"/other/b.p12", "x")
	k := &keyFinds{home: h.home, real: h.home, rows: []Msg{}, seen: map[string]bool{}}
	k.walk(h.home, false)
	same(t, "the walk of the home folder", []bool{k.seen[h.home+"/projects/demo/a.p12"], k.seen[h.home+"/other/b.p12"]}, []bool{false, true})
	k.walk(h.home+"/projects", true)
	same(t, "the walk of the projects", k.seen[h.home+"/projects/demo/a.p12"], true)
}

func TestLimitCardTakesThePoll(t *testing.T) {
	h := chatHub(t)
	chatWrite(t, h.claudeAccountsPath(), Msg{"accounts": []any{Msg{"id": "two", "name": "Two", "dir": "$HOME/.claude-two"}}})
	chatWrite(t, filepath.Join(h.cacheDir, "limits.json"), Msg{"claude_two": Msg{"fiveHour": Msg{"used_percentage": 10}, "at": 1}})
	used := func() any {
		l := h.limitOf("claude", limitView{limits: map[string]any{"fiveHour": map[string]any{"used_percentage": 100.0}}}, time.Now())
		return l["accounts"].([]Msg)[0]["used"]
	}
	same(t, "from the file", used(), 10.0)
	h.plans.accounts = map[string]*planState{"claude_two": {data: Msg{"fiveHour": map[string]any{"used_percentage": 70.0}}, at: 5}}
	same(t, "from the poll", used(), 70.0)
	h.plans.accounts["claude_two"].stale = true
	same(t, "a stale poll", used(), 10.0)
}

func TestAgentInstallTakesTheNodeOfTheSystem(t *testing.T) {
	for v, own := range map[string]bool{"24.1.0": false, "22.0.0": false, "20.9.0": true} {
		dir := fakeBin(t, "node", `[ "$1" = -e ] && exec `+shellQuote(realNode(t))+` -e "Object.defineProperty(process, 'versions', { value: { node: '`+v+`' } }); $2"`)
		writeFile(t, filepath.Join(dir, "npm"), "#!/bin/sh\n", 0o755)
		writeFile(t, filepath.Join(dir, "curl"), "#!/bin/sh\nexit 1\n", 0o755)
		cmd := exec.Command("sh", "-c", apNodeSetup())
		cmd.Env = append(os.Environ(), "HOME="+t.TempDir())
		out, _ := cmd.CombinedOutput()
		same(t, v+": "+string(out), strings.Contains(string(out), "Downloading Node.js"), own)
	}
}

func realNode(t *testing.T) string {
	t.Helper()
	p, err := exec.LookPath("node")
	if err != nil {
		t.Skip("no node here")
	}
	return realPath(p)
}

func TestUpdateHasATimeLimit(t *testing.T) {
	script, _ := updateScript([]string{"opencode", "pi"}, "apt", "agents")
	same(t, "curl with a limit", strings.Count(script, "--speed-limit"), strings.Count(script, "curl "))
	same(t, "both", strings.Count(script, "curl "), 2)
}

func TestOpenCodeAccountIsNoPath(t *testing.T) {
	h := chatHub(t)
	log := filepath.Join(h.home, "log")
	writeFile(t, filepath.Join(h.home, ".opencode/bin/opencode"), "#!/bin/sh\necho \"$*\" >> "+shellQuote(log)+"\n", 0o755)
	for _, id := range []string{"../foo", "../../session/x", "..", "a/b"} {
		if h.renameAgentAccount("opencode", id, "x") == nil {
			t.Error(id, "passed")
		}
	}
	same(t, "nothing ran", pathExists(log), false)
	same(t, "an id", h.renameAgentAccount("opencode", "cred_1", "x"), nil)
}

// Two reads of the usage at the time of a switch: both accounts keep their numbers.
func TestAccountUsageKeepsBothAccounts(t *testing.T) {
	h := accountHub(t)
	same(t, "account", h.addAgentAccount("codex", "work"), nil)
	use := func(id string) {
		_ = h.editAgentAccounts("codex", func(s *agentAccountSet) error { s.Active = id; return nil })
	}
	row := func() []Msg {
		return []Msg{{"agent": "codex", "harness": "codex", "name": "Codex", "at": time.Now().UnixMilli()}}
	}
	file := filepath.Join(h.cacheDir, "account-usage.json")
	lost := 0
	for range 100 {
		_ = os.Remove(file)
		var wg sync.WaitGroup
		use("main")
		wg.Go(func() { h.accountUsage(row()) })
		use("work")
		wg.Go(func() { h.accountUsage(row()) })
		wg.Wait()
		before := len(mapOf(ceReadJSONMap(file)["codex"]))
		use("main")
		h.accountUsage(row())
		if before == 1 && len(mapOf(ceReadJSONMap(file)["codex"])) == 1 {
			lost++ // the one of work
		}
	}
	same(t, "lost", lost, 0)
}

func TestLimitTimeHasItsZone(t *testing.T) {
	now := time.Date(2026, 12, 29, 10, 0, 0, 0, time.UTC)
	for zone, want := range map[string]int{"UTC": 15, "America/New_York": 20, "Europe/Berlin": 14} {
		at, _ := limitInfo("You've hit your limit · resets 3pm ("+zone+")", now)
		same(t, zone, time.Unix(at, 0).UTC().Hour(), want)
	}
	plain, _ := limitInfo("You've hit your limit · resets 3pm", now)
	odd, _ := limitInfo("You've hit your limit · resets 3pm (your time)", now)
	same(t, "no zone", odd, plain)
}

func TestMaskWaitsAtTheEndOfARun(t *testing.T) {
	mask := &keyMask{}
	mask.secret("s3cret-value", "K")
	var out bytes.Buffer
	m := newMaskWriter(&out, mask)
	_, _ = io.WriteString(m, "plain s3c")
	m.flush(false) // the last characters of a question show
	_, _ = io.WriteString(m, "ret-value and s3")
	_, _ = io.WriteString(m, " more")
	m.flush(true)
	same(t, "out", out.String(), "plain s3c[key K] and s3 more")
}
