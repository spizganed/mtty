package main

import (
	"context"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"syscall"
	"testing"
	"time"
)

func TestProjectFilesGitIgnoreAndCap(t *testing.T) {
	dir := t.TempDir()
	runGit := func(args ...string) {
		t.Helper()
		cmd := exec.Command("git", append([]string{"-C", dir}, args...)...)
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("git %v: %v: %s", args, err, out)
		}
	}
	runGit("init", "-q")
	write := func(rel, body string) {
		t.Helper()
		p := filepath.Join(dir, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	write(".gitignore", "ignored.log\nbuild/\n")
	write("ignored.log", "secret")
	write("build/out.log", "artifact")
	write(".credentials.json", "{}")
	write("sub/auth.json", "{}")
	write("src/login.kt", "fun login() {}")
	write("src/UiDialog.kt", "fun dialog() {}")
	write("logs/readme.txt", "hi")
	for i := 0; i < 20; i++ {
		write(fmt.Sprintf("many/file-%02d.txt", i), "x")
	}

	// Clear cache before reading.
	projectFilesCacheMu.Lock()
	clear(projectFilesCache)
	projectFilesCacheMu.Unlock()

	files := listProjectFiles(context.Background(), dir)
	if slices.Contains(files, "ignored.log") || slices.Contains(files, "build/out.log") {
		t.Fatalf("expected .gitignore entries excluded, got %v", files)
	}
	if slices.Contains(files, ".credentials.json") || slices.Contains(files, "sub/auth.json") {
		t.Fatalf("expected agent login files excluded, got %v", files)
	}

	got := matchProjectFiles(files, "log", 15)
	if len(got) < 3 {
		t.Fatalf("expected at least 3 matches for 'log', got %v", got)
	}
	if got[0] != "src/login.kt" || got[1] != "src/UiDialog.kt" || got[2] != "logs/readme.txt" {
		t.Fatalf("unexpected ranking for 'log': %v", got)
	}

	capped := matchProjectFiles(files, "", 5)
	if len(capped) != 5 {
		t.Fatalf("expected cap of 5, got %d (%v)", len(capped), capped)
	}
}

func TestProjectFilesNonGitFallback(t *testing.T) {
	dir := t.TempDir()
	write := func(rel string) {
		t.Helper()
		p := filepath.Join(dir, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte("x"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	write(".claude/.credentials.json")
	write(".config/mtty/auth.json")
	write("node_modules/pkg/index.js")
	write("notes/todo.md")
	write("main.go")

	projectFilesCacheMu.Lock()
	clear(projectFilesCache)
	projectFilesCacheMu.Unlock()

	files := listProjectFiles(context.Background(), dir)
	for _, f := range files {
		if f == ".claude/.credentials.json" || f == ".config/mtty/auth.json" || f == "node_modules/pkg/index.js" {
			t.Fatalf("unexpected sensitive/ignored file in fallback walk: %s", f)
		}
	}
	if !slices.Contains(files, "main.go") || !slices.Contains(files, "notes/todo.md") {
		t.Fatalf("expected normal files in fallback walk, got %v", files)
	}
}

func TestStreamSkippableLifecycle(t *testing.T) {
	var s streamState
	now := time.Now()
	s.feed([]byte(`{"type":"stream_event","event":{"type":"message_start"}}`), now)
	s.feed([]byte(`{"type":"system","subtype":"tool_started","tool_use_id":"t1"}`), now)

	w0 := s.working(now, false).(Msg)
	if _, has := w0["skippable"]; has {
		t.Fatalf("non-skippable tool should not appear in working: %v", w0)
	}
	sig0 := workingSig(w0)

	s.feed([]byte(`{"type":"system","subtype":"tool_skippable","tool_use_id":"t1"}`), now)
	w1 := s.working(now, false).(Msg)
	sk, _ := w1["skippable"].([]string)
	if !slices.Equal(sk, []string{"t1"}) {
		t.Fatalf("expected skippable [t1], got %v", w1)
	}
	if workingSig(w1) == sig0 {
		t.Fatalf("expected workingSig to change when skippable changes")
	}

	s.feed([]byte(`{"type":"system","subtype":"tool_ended","tool_use_id":"t1"}`), now)
	w2 := s.working(now, false).(Msg)
	if _, has := w2["skippable"]; has {
		t.Fatalf("expected skippable cleared after tool_ended: %v", w2)
	}

	// tool_progress must NOT mark a step skippable (Claude Code emits it for its own reasons).
	s.feed([]byte(`{"type":"tool_progress","tool_use_id":"t2","output":"hi"}`), now)
	w3 := s.working(now, false).(Msg)
	if _, has := w3["skippable"]; has {
		t.Fatalf("expected tool_progress not to mark t2 skippable, got %v", w3)
	}
	s.procSkippable = map[string]procTarget{"t2": {pid: 99999, start: 1}}
	w4 := s.working(now, false).(Msg)
	if sk4, _ := w4["skippable"].([]string); !slices.Equal(sk4, []string{"t2"}) {
		t.Fatalf("expected procSkippable t2 in working, got %v", w4)
	}
	s.feed([]byte(`{"type":"result","subtype":"success","is_error":false}`), now)
	if s.working(now, false) != nil {
		t.Fatalf("expected nil working after result")
	}
	if len(s.skippable) != 0 || len(s.procSkippable) != 0 || len(s.runningCmds) != 0 {
		t.Fatalf("expected skip state cleared on result, got %v %v %v", s.skippable, s.procSkippable, s.runningCmds)
	}
}

func TestSkipStepWrappersAndSafety(t *testing.T) {
	// Wrapper matching across Claude Code, OpenCode, Antigravity, Codex, pi.
	cases := []struct {
		name string
		args []string
		cmd  string
		want bool
	}{
		{
			name: "claude eval with snapshot and quotes",
			args: []string{"/bin/bash", "-c", "-l", `source /tmp/claude-shell-snapshot-1.sh && eval 'sleep 30 && echo '\''hi'\''' \< /dev/null && pwd -P >| /tmp/claude-1-cwd`},
			cmd:  "sleep 30 && echo 'hi'",
			want: true,
		},
		{
			name: "opencode or pi bash -c",
			args: []string{"/bin/bash", "-c", "sleep 30"},
			cmd:  "sleep 30",
			want: true,
		},
		{
			name: "codex joined argv",
			args: []string{"/bin/bash", "-lc", "sleep 30"},
			cmd:  "/bin/bash -lc sleep 30",
			want: true,
		},
		{
			name: "codex inner command",
			args: []string{"/bin/bash", "-lc", "sleep 30"},
			cmd:  "sleep 30",
			want: true,
		},
		{
			name: "codex as it is",
			args: []string{"/bin/bash", "-c", "sleep 240; echo finished-$?"},
			cmd:  "/bin/bash -lc 'sleep 240; echo finished-$?'",
			want: true,
		},
		{
			name: "codex with quotes in the command",
			args: []string{"/bin/bash", "-c", `echo "it's $HOME"; sleep 9`},
			cmd:  `/bin/bash -lc "echo \"it's \$HOME\"; sleep 9"`,
			want: true,
		},
		{
			name: "codex, another command",
			args: []string{"/bin/bash", "-c", "sleep 9"},
			cmd:  "/bin/bash -lc 'sleep 240; sleep 9'",
			want: false,
		},
		{
			name: "snapshot without eval",
			args: []string{"bash", "-c", "source /tmp/snap.sh && sleep 30 && pwd -P >| /tmp/cwd"},
			cmd:  "sleep 30",
			want: true,
		},
		{
			name: "different command does not match",
			args: []string{"/bin/bash", "-c", "sleep 60"},
			cmd:  "sleep 30",
			want: false,
		},
	}
	for _, tc := range cases {
		if got := procMatchesCmd(tc.args, tc.cmd); got != tc.want {
			t.Errorf("%s: procMatchesCmd=%v want %v", tc.name, got, tc.want)
		}
	}

	// Synthetic process tree under rootPid=100 (mttyd acp-bridge -> agent -> children).
	rows := []procRow{
		{pid: 100, ppid: 1, comm: "mttyd", state: "S", start: 10},
		{pid: 101, ppid: 100, comm: "opencode", state: "S", start: 20},
		// Unique command with parent-child collapse: bash -c "sleep 41" -> sleep 41.
		{pid: 110, ppid: 101, comm: "bash", state: "S", start: 30},
		{pid: 111, ppid: 110, comm: "sleep", state: "S", start: 31},
		// Two identical commands -> ambiguous, must not match.
		{pid: 120, ppid: 101, comm: "bash", state: "S", start: 40},
		{pid: 121, ppid: 101, comm: "bash", state: "S", start: 41},
		// Delegate subtree -> must never match delegate or its children.
		{pid: 130, ppid: 101, comm: "mtty-delegate", state: "S", start: 50},
		{pid: 131, ppid: 130, comm: "bash", state: "S", start: 51},
		// MCP server subtree -> must never match.
		{pid: 140, ppid: 101, comm: "mtty-api", state: "S", start: 60},
		{pid: 141, ppid: 140, comm: "bash", state: "S", start: 61},
		// Unrelated process outside rootPid tree.
		{pid: 200, ppid: 1, comm: "bash", state: "S", start: 70},
	}
	cmdlines := map[int][]string{
		100: {"mttyd", "acp-bridge"},
		101: {"opencode", "acp"},
		110: {"/bin/bash", "-c", "sleep 41"},
		111: {"sleep", "41"},
		120: {"/bin/bash", "-c", "sleep 42"},
		121: {"/bin/bash", "-c", "sleep 42"},
		130: {"mtty-delegate", "claude", "work"},
		131: {"/bin/bash", "-c", "sleep 43"},
		140: {"mtty-api", "mcp"},
		141: {"/bin/bash", "-c", "sleep 44"},
		200: {"/bin/bash", "-c", "sleep 45"},
	}
	readCmd := func(pid int) []string { return cmdlines[pid] }

	matched := matchSkippableSteps(100, rows, readCmd, map[string]runningCmd{
		"ok":       {cmd: "sleep 41"},
		"ambig":    {cmd: "sleep 42"},
		"delChild": {cmd: "sleep 43"},
		"mcpChild": {cmd: "sleep 44"},
		"outside":  {cmd: "sleep 45"},
		"bg":       {cmd: "sleep 41", background: true},
		"delCmd":   {cmd: "mtty-delegate claude 'hi'"},
	})
	if len(matched) != 1 || matched["ok"].pid != 110 || matched["ok"].start != 30 {
		t.Fatalf("unexpected matches: %+v", matched)
	}

	// Two running steps with the same command must both be rejected even if only one process exists.
	dup := matchSkippableSteps(100, rows, readCmd, map[string]runningCmd{
		"a": {cmd: "sleep 41"},
		"b": {cmd: "sleep 41"},
	})
	if len(dup) != 0 {
		t.Fatalf("expected duplicate steps rejected, got %+v", dup)
	}
}

func TestSkipStepRealSleepProcesses(t *testing.T) {
	// Start a parent shell simulating the agent, with two sibling command trees and one stubborn process.
	parent := exec.Command("bash", "-c", `
		bash -c "sleep 61; true" &
		bash -c "sleep 62; true" &
		bash -c "trap '' TERM; while true; do sleep 63; done" &
		wait
	`)
	parent.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	if err := parent.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if parent.Process != nil {
			_ = syscall.Kill(-parent.Process.Pid, syscall.SIGKILL)
		}
		_ = parent.Wait()
	})
	parentPid := parent.Process.Pid

	cmds := map[string]runningCmd{
		"s1":      {cmd: "sleep 61; true"},
		"s2":      {cmd: "sleep 62; true"},
		"s3":      {cmd: "trap '' TERM; while true; do sleep 63; done"},
		"nomatch": {cmd: "sleep 999"},
	}

	var matched map[string]procTarget
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		matched = findSkippableSteps(parentPid, cmds)
		if len(matched) == 3 {
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if len(matched) != 3 {
		t.Fatalf("expected 3 matched steps, got %+v", matched)
	}
	if _, ok := matched["nomatch"]; ok {
		t.Fatalf("unexpected match for nonexistent command")
	}

	// Verify 10 s threshold in streamState.refreshSkippable.
	var st streamState
	t0 := time.Now()
	st.feed([]byte(`{"type":"assistant","message":{"content":[{"type":"tool_use","id":"s1","name":"Bash","input":{"command":"sleep 61; true"}}]}}`), t0)
	st.refreshSkippable(parentPid, t0.Add(5*time.Second))
	if w := st.working(t0.Add(5*time.Second), false).(Msg); w["skippable"] != nil {
		t.Fatalf("expected not skippable before 10 s, got %v", w)
	}
	st.refreshSkippable(parentPid, t0.Add(11*time.Second))
	if w := st.working(t0.Add(11*time.Second), false).(Msg); !slices.Equal(w["skippable"].([]string), []string{"s1"}) {
		t.Fatalf("expected s1 skippable after 10 s, got %v", w)
	}

	// PID reuse protection: wrong start time must not kill s2.
	s2 := matched["s2"]
	if killProcTree(procTarget{pid: s2.pid, start: s2.start + 1}, 100*time.Millisecond) {
		t.Fatalf("killProcTree should refuse mismatched start time")
	}
	killRemaining(procTarget{pid: s2.pid, start: s2.start + 1}, []procTarget{{pid: s2.pid, start: s2.start + 1}})

	// Kill s1: s1 exits, sibling s2 and parent stay alive.
	s1 := matched["s1"]
	if !killProcTree(s1, 200*time.Millisecond) {
		t.Fatalf("expected killProcTree(s1) to succeed")
	}
	waitGone := func(target procTarget) bool {
		end := time.Now().Add(2 * time.Second)
		for time.Now().Before(end) {
			r, ok := readProcStat(target.pid)
			if !ok || r.start != target.start || r.state == "Z" {
				return true
			}
			time.Sleep(30 * time.Millisecond)
		}
		return false
	}
	if !waitGone(s1) {
		t.Fatalf("expected s1 (pid %d) to exit after skip", s1.pid)
	}
	if r, ok := readProcStat(s2.pid); !ok || r.start != s2.start || r.state == "Z" {
		t.Fatalf("expected sibling s2 (pid %d) to stay alive", s2.pid)
	}
	if r, ok := readProcStat(parentPid); !ok || r.state == "Z" {
		t.Fatalf("expected parent (pid %d) to stay alive", parentPid)
	}

	// Kill s3 (ignores SIGTERM): SIGKILL after grace must end it.
	s3 := matched["s3"]
	if !killProcTree(s3, 200*time.Millisecond) {
		t.Fatalf("expected killProcTree(s3) to succeed")
	}
	if !waitGone(s3) {
		t.Fatalf("expected stubborn s3 (pid %d) to be SIGKILLed after grace", s3.pid)
	}
	// Clean up sibling s2.
	killProcTree(s2, 100*time.Millisecond)
}

func TestBridgeSkipToolKillsOnlyTarget(t *testing.T) {
	b := &acpBridge{}
	startSleep := func(toolID string) *acpTerm {
		t.Helper()
		cmd := exec.Command("sleep", "30")
		cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
		if err := cmd.Start(); err != nil {
			t.Fatal(err)
		}
		term := &acpTerm{
			id:     "term-" + toolID,
			pid:    cmd.Process.Pid,
			tool:   toolID,
			reaped: make(chan struct{}),
		}
		go func() {
			_ = cmd.Wait()
			close(term.reaped)
		}()
		t.Cleanup(func() { term.kill() })
		return term
	}
	t1 := startSleep("call-1")
	t2 := startSleep("call-2")
	b.terms = []*acpTerm{t1, t2}

	if !b.hasLiveTermLocked("call-1") || b.hasLiveTermLocked("call-none") {
		t.Fatalf("hasLiveTermLocked mismatch")
	}
	b.skipToolLocked("call-1")

	select {
	case <-t1.reaped:
	case <-time.After(3 * time.Second):
		t.Fatalf("expected skipped terminal call-1 to exit")
	}
	select {
	case <-t2.reaped:
		t.Fatalf("expected other terminal call-2 to stay running")
	case <-time.After(150 * time.Millisecond):
	}
}

func TestTurnChangesMarksDeleted(t *testing.T) {
	dir := t.TempDir()
	keep := filepath.Join(dir, "keep.txt")
	gone := filepath.Join(dir, "gone.txt")
	if err := os.WriteFile(keep, []byte("a\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(gone, []byte("bye\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	coreGit(t, dir, "init", "-q")
	p := &cpProject{top: dir, store: filepath.Join(t.TempDir(), "cp")}
	ctx := context.Background()
	tree1, _, err := p.snapshot(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := p.own(ctx, nil, "update-ref", "refs/cp/cp1", tree1); err != nil {
		t.Fatal(err)
	}

	if err := os.WriteFile(keep, []byte("a\nb\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(gone); err != nil {
		t.Fatal(err)
	}
	tree2, left, err := p.snapshot(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	changes, err := p.changed(ctx, "cp1", tree2, left)
	if err != nil {
		t.Fatal(err)
	}
	byPath := map[string]cpChange{}
	for _, c := range changes {
		byPath[c.Path] = c
	}
	if !byPath["gone.txt"].Deleted {
		t.Fatalf("expected gone.txt to be marked Deleted, got %+v", byPath)
	}
	if byPath["keep.txt"].Deleted {
		t.Fatalf("expected keep.txt not to be marked Deleted, got %+v", byPath)
	}
}
