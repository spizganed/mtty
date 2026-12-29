package main

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestParityShellsAndJobs(t *testing.T) {
	var s streamState
	marks := func() []any {
		m := Msg{}
		s.row(m, "x")
		return []any{m["shells"], m["shellTools"], m["cronTools"]}
	}
	feedAll(&s, `{"type":"system","subtype":"task_started","task_id":"b1","tool_use_id":"t1","task_type":"local_bash","is_backgrounded":true}`,
		`{"type":"system","subtype":"task_started","task_id":"f1","tool_use_id":"t2","task_type":"local_bash","is_backgrounded":false}`)
	same(t, "one in the background", marks(), []any{1, []string{"t1"}, []string{}})
	feedAll(&s, `{"type":"system","subtype":"task_updated","task_id":"f1","patch":{"is_backgrounded":true}}`, `{"type":"result"}`)
	same(t, "a shell outlives the turn", marks(), []any{2, []string{"t1", "t2"}, []string{}})
	feedAll(&s, `{"type":"system","subtype":"task_notification","task_id":"b1"}`, `{"type":"system","subtype":"task_updated","task_id":"f1","patch":{"status":"completed"}}`)
	same(t, "both ended", marks(), []any{0, []string{}, []string{}})

	feedAll(&s, `{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"c1"}]},"tool_use_result":{"id":"j1","humanSchedule":"Every hour","recurring":true}}`,
		`{"type":"system","subtype":"cron_scheduled","id":"task7","tool_use_id":"c2","once":true,"next":1}`,
		`{"type":"system","subtype":"cron_scheduled","id":"task8","tool_use_id":"c3","once":true,"next":9e15}`)
	same(t, "a job that fired is gone", marks()[2], []string{"c1", "c3"})
	feedAll(&s, `{"type":"assistant","message":{"content":[{"type":"tool_use","id":"d","name":"CronDelete","input":{"id":"j1"}}]}}`,
		`{"type":"system","subtype":"cron_cancelled","task_id":"chat/task-8"}`)
	same(t, "deleted", marks()[2], []string{})
}

func TestParityMarksSurviveARestart(t *testing.T) {
	h, restart := hostHub(t)
	fixAgent(t, h, "w", "claude", `echo '{"type":"system","subtype":"task_started","task_id":"b1","tool_use_id":"t1","task_type":"local_bash","is_backgrounded":true}'
echo '{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"c1"}]},"tool_use_result":{"id":"j1","humanSchedule":"Every hour","recurring":true}}'
for i in 1 2 3 4; do printf '{"type":"system","subtype":"x","pad":"'; head -c 100000 /dev/zero | tr '\0' q; echo '"}'; done; echo '{"type":"system","subtype":"init","model":"end"}'; exec sleep 60`, true)
	marks := func() bool {
		rows, _ := h.SessionsPayload()["list"].([]Msg)
		return len(rows) == 1 && rows[0]["shells"] == 1 && len(rows[0]["cronTools"].([]string)) == 1
	}
	coreWait(t, "the marks", marks)
	h = restart()
	coreWait(t, "the marks after a restart", marks)
}

func TestParityAlertsWaitForThePhone(t *testing.T) {
	h := chatHub(t)
	for _, x := range [][2]string{{"a", "old"}, {"b", "b"}, {"a", "new"}} {
		h.Broadcast(Msg{"t": "alert", "session": x[0], "text": x[1]})
	}
	h.missed.list = append([]missedAlert{{time.Now().Add(-time.Hour), Msg{"t": "alert", "session": "c", "text": "late"}}}, h.missed.list...)
	l := chatDial(t, h)
	got := []any{}
	for range 2 {
		got = append(got, l.wait("alert", func(m Msg) bool { return m["t"] == "alert" })["text"])
	}
	same(t, "the newest of each session, none that is old", got, []any{"b", "new"})
	h.Broadcast(Msg{"t": "alert", "session": "a", "text": "live"})
	same(t, "live", l.wait("alert", func(m Msg) bool { return m["t"] == "alert" })["text"], "live")
	same(t, "nothing waits", len(h.missed.list), 0)
}

func TestParityNotificationOfATerminalAgent(t *testing.T) {
	h, _ := hostHub(t)
	l := chatDial(t, h)
	fixAgent(t, h, "cx", "codex", `sleep 0.5; printf '\033]777;notify;Codex;All tests pass\007'; exec sleep 60`, false)
	m := l.wait("the alert", func(m Msg) bool { return m["t"] == "alert" })
	same(t, "alert", []any{m["session"], m["kind"], m["title"], m["text"]}, []any{"cx", "done", "Codex", "All tests pass"})
}

func TestParityShellCommands(t *testing.T) {
	h, _ := hostHub(t)
	coreRun(t, h, "sh", `printf '\033]133;C\007one\ntwo\n\033]133;D;0\007'; printf '\033]133;C\007busy\n'; exec sleep 60`, false)
	log := `{"start":1,"cmd":"ls","time":10}
{"end":1,"exit":3,"time":12.5}
{"start":2,"cmd":"tail -f x","time":13}
`
	if err := os.WriteFile(filepath.Join(h.cacheDir, "status", "sh.shell.json.cmds"), []byte(log), 0o600); err != nil {
		t.Fatal(err)
	}
	var list []Msg
	coreWait(t, "the output", func() bool {
		list, _ = h.shellCommands("sh", 20, 2)
		return len(list) == 2 && list[1]["output"] == "busy"
	})
	same(t, "first", list[0], Msg{"cmd": "ls", "time": 10.0, "running": false, "exit": 3.0, "seconds": 2.5, "output": "one\ntwo"})
	same(t, "second", []any{list[1]["cmd"], list[1]["running"]}, []any{"tail -f x", true})
	if _, err := h.shellCommands("none", 1, 1); err == nil {
		t.Error("no error for a session that is not there")
	}
}

func TestParityReopenAfterTheHostDied(t *testing.T) {
	h, _ := hostHub(t)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	go h.runOpen(ctx)
	for _, n := range []string{"one", "two", "bye"} {
		if _, err := h.newSession(Msg{"harness": "shell", "name": n, "cwd": h.home}); err != nil {
			t.Fatal(err)
		}
	}
	names := func() string {
		var l []string
		for _, e := range h.readOpen().Sessions {
			l = append(l, jstr(e["name"]))
		}
		return strings.Join(l, " ")
	}
	coreWait(t, "the file", func() bool { return names() == "bye one two" })
	h.killSession("bye")
	same(t, "a closed one goes at once", names(), "one two")
	pid := h.pty.get("one").cmd.Process.Pid
	c, err := h.pty.hostNow()
	if err != nil {
		t.Fatal(err)
	}
	_, _ = c.request("quit", Msg{"force": true}) // as Android does: the host and its programs are gone
	coreWait(t, "both again", func() bool {
		a, b := h.pty.get("one"), h.pty.get("two")
		return a != nil && b != nil && a.cmd.Process.Pid != pid && h.pty.get("bye") == nil
	})
	coreWait(t, "the file after it", func() bool { return names() == "one two" && !h.readOpen().Restoring })
}

func TestParityReopenAtTheStart(t *testing.T) {
	h := chatHub(t)
	open := func(n, harness string) map[string]any {
		return map[string]any{"name": n, "cwd": h.home, "harness": harness, "headless": false}
	}
	h.saveOpen(context.Background())
	if pathExists(h.openSessionsFile()) {
		t.Fatal("an empty list before the start cleared the file")
	}
	h.writeOpen([]map[string]any{open("a", "shell"), open("gone", "no-such-agent"), open("../x", "shell")}, false)
	h.reopen(context.Background(), false)
	if h.sessionByName("a") == nil || h.sessionByName("gone") != nil {
		t.Fatal("not the right sessions")
	}
	h.saveOpen(context.Background())
	same(t, "the file", len(h.readOpen().Sessions), 1)
	// A session runs: a restart of mttyd alone opens nothing.
	h.writeOpen([]map[string]any{open("a", "shell"), open("b", "shell")}, false)
	h.reopen(context.Background(), false)
	if h.sessionByName("b") != nil {
		t.Error("opened a session beside one that runs")
	}
	// A reopen that was cut off goes on.
	h.writeOpen(h.readOpen().Sessions, true)
	h.reopen(context.Background(), false)
	if h.sessionByName("b") == nil {
		t.Error("the rest did not open")
	}
	h.pty.Shutdown(2 * time.Second)
}

func TestParityNotes(t *testing.T) {
	h := chatHub(t)
	f := noteFacts{distro: "Ubuntu 26.04 LTS", missing: []string{"gcc", "make"}}
	n := envNotes(f, "claude", viewChat)
	for _, want := range []string{"Ubuntu 26.04 LTS under fastroot", "Not installed: gcc, make.", "no terminal", "`help`", "@Agent"} {
		if !strings.Contains(n, want) {
			t.Errorf("the notes have no %q", want)
		}
	}
	mine := withNotes("My rules\n", "v1")
	same(t, "the text of the user stays", withNotes(mine, "v2"), "My rules\n\n"+notesStart+"\nv2\n"+notesEnd+"\n")
	same(t, "old notes go", withNotes("You run inside mtty, old", "v2"), notesStart+"\nv2\n"+notesEnd+"\n")
	h.writeAgentNotes()
	if readText(t, filepath.Join(h.home, ".codex/AGENTS.md")) == "" || pathExists(filepath.Join(h.home, ".hermes/SOUL.md")) {
		t.Error("the files of the agents")
	}
	cmd, err := h.harnessCommand("claude", newOpts{headless: true, sessionID: "s"})
	if err != nil || !strings.Contains(cmd, "--append-system-prompt-file") {
		t.Errorf("claude has no notes: %s %v", cmd, err)
	}
}

func TestParityPiKeys(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.apPiDir(), "auth.json")
	if err := writeAtomicFile(file, []byte(`{"google":{"key":"a'b"},"openai":{"key":""}}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := writeAtomicFile(filepath.Join(h.apPiDir(), "models.json"), []byte("mine"), 0o600); err != nil {
		t.Fatal(err)
	}
	h.setupPiFolders()
	same(t, "omp.env", readText(t, filepath.Join(h.configDir, "omp.env")), "GEMINI_API_KEY='a'\\''b'\n")
	same(t, "the copy", readText(t, filepath.Join(h.apOmpDir(), "auth.json")), readText(t, file))
	same(t, "models of the user", readText(t, filepath.Join(h.apPiDir(), "models.json")), "mine")
	same(t, "models of omp", readText(t, filepath.Join(h.apOmpDir(), "models.json")), emptyPiModels)
}

func TestParityProcs(t *testing.T) {
	r, ok := parseProcStat("42 (my (odd) prog) S 7 42 42 0 -1 0 0 0 0 0 150 50 0 0 20 5 3 0 12345 0 2560 0")
	same(t, "stat", []any{ok, r.comm, r.state, r.ticks, r.start, r.rss}, []any{true, "my (odd) prog", "S", uint64(200), uint64(12345), uint64(2560 * 4096)})
	same(t, "a language server is no daemon", buildDaemon("java", "java -cp /x/kotlin-daemon-embeddable.jar org.LspMain"), "")
	same(t, "the daemon of the build tools", buildDaemon("java", "java\x00-cp\x00/x/kotlin-build-tools-compat-2.4.0.jar\x00--daemon-runFilesPath\x00/root/.local/share/kotlin/daemon"), "Kotlin daemon")
	same(t, "a prompt is no daemon", buildDaemon("claude", "why does the GradleDaemon die"), "")
	row := func(pid int, rss uint64, idle time.Duration) procRow {
		return procRow{pid: pid, rss: rss, idle: idle, build: buildDaemon("java", "x.GradleDaemon 8")}
	}
	pids := func(l []procStop) (out []int) {
		for _, s := range l {
			out = append(out, s.row.pid)
		}
		return
	}
	rows := []procRow{row(1, 9, 0), row(2, 5, time.Minute), row(3, 7, time.Minute), {pid: 4, rss: 99, idle: time.Hour}}
	same(t, "memory is fine", len(planStops(rows, false)), 0)
	same(t, "the biggest that rests", pids(planStops(rows, true)), []int{3})
	same(t, "idle", pids(planStops([]procRow{row(5, 1, time.Hour), rows[2]}, true)), []int{5})
	same(t, "low", []any{lowMemory("MemTotal: 100 kB\nMemAvailable: 5 kB\nSwapTotal: 100 kB\nSwapFree: 10 kB"), lowMemory("MemTotal: 100 kB\nMemAvailable: 5 kB\nSwapTotal: 100 kB\nSwapFree: 50 kB"), lowMemory("")}, []any{true, false, false})

	dir := t.TempDir()
	for name, text := range map[string]string{"uptime": "1000.00 5.00\n", "loadavg": "0 0 0 1/1 1\n", "stat": "cpu  100 0 50 900 0 0 0 0 0 0\nbtime 77\n"} {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	p := newFakeProc(dir)
	p.write([]procRow{{pid: 9, state: "R", ticks: 30, start: 1}}, p.from.Add(10*time.Second))
	p.write(nil, p.from.Add(15*time.Second))
	if up := readText(t, filepath.Join(dir, "uptime")); !strings.HasPrefix(up, "1015.00 ") {
		t.Errorf("uptime %q", up)
	}
	if st := readText(t, filepath.Join(dir, "stat")); !strings.HasPrefix(st, "cpu  150 0 0 ") || !strings.Contains(st, "btime 77\n") {
		t.Errorf("stat %q", st)
	}
	if newFakeProc(t.TempDir()) != nil {
		t.Error("no files, no fake")
	}
}

func TestParityFastNode(t *testing.T) {
	index := []byte(`[{"version":"v24.1.0"},{"version":"v22.9.0"},{"version":"v22.8.0"}]`)
	same(t, "newest", []string{newestNode(index, "22"), newestNode(index, "20")}, []string{"v22.9.0", ""})
	same(t, "sum", nodeSum("abc  a.tar.xz\ndef  b.tar.xz\n", "b.tar.xz"), "def")
}

func TestParityProjectsWatcher(t *testing.T) {
	h := chatHub(t)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	l := chatDial(t, h)
	go h.watchProjects(ctx)
	coreWait(t, "the folder", func() bool { return isDir(filepath.Join(h.home, "projects")) })
	time.Sleep(50 * time.Millisecond)
	if err := os.Mkdir(filepath.Join(h.home, "projects/new"), 0o755); err != nil {
		t.Fatal(err)
	}
	l.wait("projects", func(m Msg) bool { return m["t"] == "projects" })
}

func TestParityAPCRunsServicesButAnswersNone(t *testing.T) {
	h := chatHub(t)
	phone := chatDial(t, h)
	pc := newClient(nil, true, "x")
	h.Dispatch(pc, Msg{"t": "svc", "cmd": "list"})
	ask := phone.wait("svc", func(m Msg) bool { return m["t"] == "svc" })
	// A PC that names the request asks a new one: it cannot stand in for the phone.
	h.Dispatch(pc, Msg{"t": "svc", "req": ask["req"], "ok": true, "services": []any{}})
	again := phone.wait("svc", func(m Msg) bool { return m["t"] == "svc" })
	if again["req"] == ask["req"] {
		t.Error("the message of the PC was an answer")
	}
	ssSvcMu.Lock()
	defer ssSvcMu.Unlock()
	if len(ssSvcWaiters) != 2 {
		t.Errorf("%d requests wait", len(ssSvcWaiters))
	}
}

func TestParityOutputOfALocalCommand(t *testing.T) {
	line := `{"type":"system","subtype":"local_command","uuid":"u","content":"<local-command-stdout>## Context\n\u001b[1m3%\u001b[0m</local-command-stdout>"}`
	same(t, "shown as a reply", parseChatLine([]byte(line), nil, false), []Msg{{"id": "u", "kind": "text", "text": "## Context\n3%"}})
	same(t, "an empty one", len(parseChatLine([]byte(`{"type":"system","subtype":"local_command","uuid":"u","content":"<local-command-stdout></local-command-stdout>"}`), nil, false)), 0)
}

func TestParityAHelperThatWaitsTooLong(t *testing.T) {
	h := coreHub(t)
	got := filepath.Join(h.home, "got")
	fixAgent(t, h, "s", "claude", `echo '{"type":"system","subtype":"task_started","task_id":"ag1","task_type":"local_agent","description":"Look at the css"}'
echo '{"type":"control_request","request_id":"main","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"ls"}}}'
echo '{"type":"control_request","request_id":"help","request":{"subtype":"can_use_tool","tool_name":"Bash","agent_id":"ag1","input":{"command":"rm x"}}}'
read -r l; echo "$l" > `+got+`; exec sleep 60`, true)
	coreWait(t, "both cards", func() bool { _, ok := h.chat.pendingAsk("s", "help"); return ok })
	late := time.Now().Add(3 * time.Minute)
	h.expireHelperAsks(late)
	if pathExists(got) {
		t.Fatal("no limit is set")
	}
	h.handleChatExtraMsg(&Client{followed: map[string]bool{}}, "set-subagent-timeout", Msg{"minutes": 2.0})
	h.expireHelperAsks(time.Now())
	h.expireHelperAsks(late)
	coreWait(t, "the no", func() bool {
		b, _ := os.ReadFile(got)
		return strings.Contains(string(b), `"help"`) && strings.Contains(string(b), `"deny"`)
	})
	same(t, "the main turn still asks", h.permissionPrompt("s")["id"], "main")
	if err := h.answerRequest("s", "main", Msg{"behavior": "allow"}); err != nil {
		t.Fatal(err)
	}
	h.chat.mu.Lock()
	delete(h.chat.answered["s"], "help")
	h.chat.mu.Unlock()
	card := h.permissionPrompt("s")
	same(t, "the card of a helper", []any{card["agent"], card["question"], card["expiresAt"] != nil}, []any{"Look at the css", "Subagent (Look at the css): Allow Bash?", true})
}

func TestParityAQueuedMessageOfAnEndedClaude(t *testing.T) {
	var s streamState
	s.cmds = map[string]string{"done": "completed"}
	over, lost := s.tookQueued()
	item := func(uuid string, restored bool) Msg { return Msg{"claude": true, "uuid": uuid, "restored": restored} }
	same(t, "taken", []bool{over(item("done", true)), lost(item("done", true))}, []bool{true, false})
	same(t, "lost with its program", []bool{over(item("new", true)), lost(item("new", true))}, []bool{false, true})
	same(t, "a stop dropped it", []bool{over(item("new", false)), lost(item("new", false))}, []bool{true, false})
}

func TestParityHelpersOfTheAgentCount(t *testing.T) {
	var s streamState
	feedAll(&s, `{"type":"system","subtype":"task_started","task_id":"a1","tool_use_id":"t1","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"a2","tool_use_id":"t2","task_type":"local_agent"}`,
		`{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t1"}]},"tool_use_result":{"status":"async_launched"}}`,
		`{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t2"}]},"tool_use_result":{"status":"completed"}}`)
	count := func() int { return len(s.jobs.agents) }
	same(t, "the background one works, the other answered", count(), 1)
	feedAll(&s, `{"type":"system","subtype":"task_notification","task_id":"a1"}`)
	same(t, "ended", count(), 0)
}

func TestParityARewindWaitsForHelpers(t *testing.T) {
	h := coreHub(t)
	fixAgent(t, h, "w", "claude", `echo '{"type":"system","subtype":"task_started","task_id":"a1","tool_use_id":"t1","task_type":"local_agent"}'; exec sleep 60`, true)
	s := h.sessionByName("w")
	coreWait(t, "the helper", func() bool { return h.helpersOf(h.pty.get("w")) == 1 })
	same(t, "a helper works", h.worksIn(pgRealPath(s.Path), "w"), true)
	same(t, "another folder", h.worksIn("/no/such", ""), false)
}

func TestParityAFollowedChatHasItsSlashCommands(t *testing.T) {
	h := coreHub(t)
	fixAgent(t, h, "w", "claude", `exec sleep 60`, true)
	l := chatDial(t, h)
	l.ask(Msg{"t": "follow", "session": "w"}, "queue")
	if n := len(listOf(l.ask(Msg{"t": "commands"}, "commands")["list"])); n < 5 {
		t.Errorf("a chat with no terminal has %d commands", n)
	}
}

func TestParityTheChatHearsOfItsHiddenScreen(t *testing.T) {
	t.Setenv("TMPDIR", t.TempDir())
	h := coreHub(t)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	go h.watchDelegates(ctx)
	fixAgent(t, h, "w", "claude", `exec sleep 60`, true)
	l := chatDial(t, h)
	l.ask(Msg{"t": "follow", "session": "w"}, "queue")
	dir := filepath.Join(os.TempDir(), "pp-w")
	screen := func(on bool) {
		t.Helper()
		l.wait("the screen", func(m Msg) bool {
			return m["t"] == "app-screen" && m["on"] == on && (!on || m["app"] == "com.example.one")
		})
	}
	_ = os.MkdirAll(dir, 0o700)
	writeText(t, filepath.Join(dir, "app"), "com.example.one\n")
	writeText(t, filepath.Join(dir, "size"), "1080x2400/420\n")
	writeText(t, filepath.Join(dir, "view"), "ppview-1\n")
	screen(true)
	_ = os.Remove(filepath.Join(dir, "view"))
	screen(false)
	// The agent gave its screen a name of its own.
	other := filepath.Join(os.TempDir(), "pp-look")
	_ = os.Rename(dir, other)
	_ = os.MkdirAll(dir, 0o700)
	writeText(t, filepath.Join(other, "view"), "ppview-2\n")
	writeText(t, filepath.Join(dir, "chat.screen"), "look\n")
	screen(true)
}
