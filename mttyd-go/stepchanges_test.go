package main

import (
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

// stepChat is a chat whose stream the test writes. Its commands are real ones.
type stepChat struct {
	t   *testing.T
	h   *Hub
	ps  *ptySession
	dir string
}

func newStepChat(t *testing.T, h *Hub, name, dir string) *stepChat {
	s := &SessionInfo{Name: name, Path: dir, Window: "codex", Headless: true}
	h.sessions[name] = s
	return &stepChat{t, h, newPTYSession(s, nil), dir}
}

func (c *stepChat) line(m Msg) {
	b, _ := json.Marshal(m)
	c.h.pty.noteStream(c.ps, append(b, '\n'), false)
	c.h.pty.publishBusy(c.ps)
}

func (c *stepChat) settle() {
	p, err := c.h.checkpointProject(c.dir)
	if err != nil {
		return
	}
	coreWait(c.t, "the looks", func() bool { p.looks.mu.Lock(); defer p.looks.mu.Unlock(); return !p.looks.on })
}

func (c *stepChat) turn() {
	c.line(Msg{"type": "result"})
	c.line(Msg{"type": "stream_event", "event": Msg{"type": "message_start"}})
	c.settle()
}

func (c *stepChat) start(id, cmd string) {
	c.line(Msg{"type": "system", "subtype": "tool_started", "tool_use_id": id, "name": "Bash", "command": cmd})
}

func (c *stepChat) end(id string) {
	c.line(Msg{"type": "system", "subtype": "tool_ended", "tool_use_id": id})
	c.settle()
}

func (c *stepChat) sh(cmd string) {
	c.t.Helper()
	x := exec.Command("sh", "-c", cmd)
	x.Dir = c.dir
	if out, err := x.CombinedOutput(); err != nil {
		c.t.Fatalf("%s: %s", cmd, out)
	}
}

// run gives what the command changed, as "a.txt +1 -2, b deleted +0 -3".
func (c *stepChat) run(id, cmd string) string {
	c.t.Helper()
	c.start(id, cmd)
	c.sh(cmd)
	c.end(id)
	return c.changed(id)
}

func (c *stepChat) changed(id string) string {
	var l []string
	for _, f := range c.h.stepsOf(*c.h.sessionByName(c.ps.name))[id] {
		s := f.Path
		if f.Deleted {
			s += " deleted"
		}
		if f.Binary {
			s += " binary"
		} else {
			s += fmt.Sprintf(" +%d -%d", f.Added, f.Removed)
		}
		l = append(l, s)
	}
	return strings.Join(l, ", ")
}

func (c *stepChat) diff(id, path string) string {
	m, err := c.h.turnDiff(c.ps.name, "step:"+id, path)
	if err != nil {
		return err.Error()
	}
	return m.Str("before") + "|" + m.Str("after")
}

// stepRepo is a project with a commit.
func stepRepo(t *testing.T, h *Hub) string {
	dir := filepath.Join(h.home, "projects", "p")
	for name, text := range map[string]string{"a.txt": "one\ntwo\n", "sub/b.txt": "b\n", "c.txt": "c\n", ".gitignore": "out/\n"} {
		_ = os.MkdirAll(filepath.Dir(filepath.Join(dir, name)), 0o755)
		if err := os.WriteFile(filepath.Join(dir, name), []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	coreGit(t, dir, "init", "-q")
	coreGit(t, dir, "add", ".")
	coreGit(t, dir, "commit", "-qm", "x")
	return dir
}

func TestStepChanges(t *testing.T) {
	h := coreHub(t)
	dir := stepRepo(t, h)
	c := newStepChat(t, h, "s", dir)
	c.sh("echo mine >> a.txt; echo new > untracked.txt") // dirty before the turn
	objects := func() string {
		out, _ := exec.Command("git", "-C", dir, "count-objects", "-v").Output()
		return string(out)
	}
	had := objects()
	c.turn()
	for _, x := range []struct{ name, cmd, want string }{
		{"only reads", "cat a.txt; ls -R; git status", ""},
		{"touch", "touch a.txt", ""},
		{"a dirty file", "sed -i s/two/2/ a.txt", "a.txt +1 -1"},
		{"a file as in git", "sed -i s/b/B/ sub/b.txt", "sub/b.txt +1 -1"},
		{"python", `python3 -c "open('p.txt','w').write('x\ny\n'); open('untracked.txt','a').write('more\n')"`, "p.txt +2 -0, untracked.txt +1 -0"},
		{"a file that git ignores", "mkdir out; echo x > out/x", ""},
		{"delete", "rm c.txt", "c.txt deleted +0 -1"},
		{"rename", "mv p.txt q.txt", "p.txt deleted +0 -2, q.txt +2 -0"},
		{"a folder moves", "mv sub sub2", "sub/b.txt deleted +0 -1, sub2/b.txt +1 -0"},
		{"empty", "touch empty", "empty +0 -0"},
		{"binary", `printf 'a\000b' > bin`, "bin binary"},
		{"big", "head -c 500000 /dev/zero | tr '\\0' a > big", "big binary"},
		{"big again", "echo x >> big", "big binary"},
		{"a link", "ln -s /etc/passwd link", ""},
		{"many", "mkdir m; for i in $(seq 101); do echo $i > m/$i; done", ""},
	} {
		t.Run(x.name, func(t *testing.T) { same(t, x.cmd, c.run(x.name, x.cmd), x.want) })
	}
	same(t, "dirty before", c.diff("a dirty file", "a.txt"), "one\ntwo\nmine\n|one\n2\nmine\n")
	same(t, "from git", c.diff("a file as in git", "sub/b.txt"), "b\n|B\n")
	same(t, "deleted", c.diff("delete", "c.txt"), "c\n|")
	same(t, "binary", c.diff("binary", "bin"), "This file is not text.")
	same(t, "big", c.diff("big", "big"), errTooLarge.Error())
	same(t, "no such file", c.diff("delete", "a.txt"), errOldChanges.Error())
	same(t, "objects of the user", objects(), had)

	// The user changes files between two turns and between two commands.
	c.sh("echo user >> a.txt")
	c.turn()
	same(t, "after the user", c.run("u1", "echo agent >> untracked.txt"), "untracked.txt +1 -0")
	c.sh("echo user >> a.txt")
	time.Sleep(stepSlack + 100*time.Millisecond)
	same(t, "the user in the turn", c.run("u2", "echo agent >> untracked.txt"), "untracked.txt +1 -0")
	// An edit tool: its file does not count for the next command.
	for i, file := range []any{filepath.Join(dir, "a.txt"), nil} {
		id := fmt.Sprint("edit", i)
		c.line(Msg{"type": "assistant", "message": Msg{"content": []any{Msg{"type": "tool_use", "id": id, "name": "Edit", "input": Msg{"file_path": file}}}}})
		c.sh("echo edit >> a.txt")
		c.end(id)
		same(t, "after an edit", c.run(id+"c", "echo agent >> untracked.txt"), "untracked.txt +1 -0")
	}

	// Checkpoints on or off: these do not ask. After a restart of mttyd the diffs are there, and the next turn goes on.
	cpMu.Lock()
	clear(cpProjects)
	cpMu.Unlock()
	h2, err := NewHub()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { h2.pty.Shutdown(time.Second) })
	c2 := newStepChat(t, h2, "s", dir)
	same(t, "kept", c2.changed("delete"), "c.txt deleted +0 -1")
	same(t, "kept text", c2.diff("a file as in git", "sub/b.txt"), "b\n|B\n")
	same(t, "no base", c2.run("r1", "echo x >> a.txt"), "")
	c2.turn()
	same(t, "after the restart", c2.run("r2", "echo x >> a.txt"), "a.txt +1 -0")

	// The daily gc keeps what the list names.
	p, _ := h2.checkpointProject(dir)
	coreWait(t, "prune", func() bool { return pathExists(filepath.Join(p.store, "mtty-gc")) })
	_ = os.WriteFile(filepath.Join(p.store, "mtty-gc"), []byte("1"), 0o600)
	h2.sweepCheckpoint(t.Context(), p.store)
	p.mu.Lock()
	p.prune(t.Context(), nil, time.Now().UnixMilli())
	p.mu.Unlock()
	same(t, "after gc", c2.diff("a dirty file", "a.txt"), "one\ntwo\nmine\n|one\n2\nmine\n")
}

func TestStepChangesLeaveTheIndex(t *testing.T) {
	h := coreHub(t)
	dir := stepRepo(t, h)
	c := newStepChat(t, h, "s", dir)
	read := func() string { b, _ := os.ReadFile(filepath.Join(dir, ".git/index")); return string(b) }
	c.sh("echo x >> a.txt; git update-index -q --refresh || true")
	was := read()
	c.turn()
	p, _ := h.checkpointProject(dir)
	h.sweepCheckpoint(t.Context(), p.store) // nothing is in the list yet, but the base is in use
	c.run("1", "sed -i s/one/1/ a.txt; rm c.txt; echo x > new")
	if read() != was || pathExists(filepath.Join(dir, ".git/index.lock")) {
		t.Error("the index changed")
	}
	same(t, "found", c.changed("1"), "a.txt +1 -1, c.txt deleted +0 -1, new +1 -0")
	same(t, "the base stays", c.diff("1", "a.txt"), "one\ntwo\nx\n|1\ntwo\nx\n")
}

func TestStepChangesOfTwoChats(t *testing.T) {
	h := coreHub(t)
	dir := stepRepo(t, h)
	a, b := newStepChat(t, h, "a", dir), newStepChat(t, h, "b", dir)
	a.turn()
	b.turn()
	// Both work: only what a command names is its own.
	same(t, "not named", a.run("1", "for f in *.txt; do echo x >> $f; done"), "")
	same(t, "named", a.run("2", "echo x >> a.txt; for f in c*; do echo x >> $f; done"), "a.txt +1 -0")
	same(t, "the other", b.run("2", "echo x >> sub/b.txt"), "sub/b.txt +1 -0")
	same(t, "not in the other chat", a.changed("2"), "a.txt +1 -0")

	// The other command goes on: what it names waits for its end, whole.
	b.start("3", "slow c.txt")
	b.sh("echo 1 >> c.txt")
	same(t, "first", a.run("3", "echo x >> a.txt"), "a.txt +1 -0")
	b.sh("echo 2 >> c.txt")
	b.end("3")
	same(t, "second", b.changed("3"), "c.txt +2 -0")
	b.start("4", "slow a.txt")
	same(t, "both name it", a.run("4", "echo x >> a.txt"), "")
	b.end("4")
	same(t, "both name it", b.changed("4"), "")

	// The other turn ends while the command runs.
	a.start("5", "x")
	b.line(Msg{"type": "result"})
	a.sh("echo x >> c.txt")
	a.end("5")
	same(t, "not alone all the time", a.changed("5"), "")
	same(t, "alone", a.run("6", "for f in c*; do echo x >> $f; done"), "c.txt +1 -0")

	// Two commands of one chat, and one in the background.
	a.start("7", "one")
	a.start("8", "two c.txt")
	a.sh("echo x >> a.txt; echo x >> c.txt")
	a.end("7")
	a.end("8")
	same(t, "side by side", a.changed("7")+"; "+a.changed("8"), "; c.txt +1 -0")
	a.line(Msg{"type": "system", "subtype": "tool_started", "tool_use_id": "9", "name": "Bash", "command": "serve a.txt", "run_in_background": true})
	a.sh("echo x >> a.txt")
	a.end("9")
	same(t, "background", a.changed("9"), "")
}

func TestStepChangesWithNoGit(t *testing.T) {
	h := coreHub(t)
	dir := filepath.Join(h.home, "plain")
	_ = os.MkdirAll(dir, 0o755)
	c := newStepChat(t, h, "s", dir)
	c.turn()
	same(t, "no git", c.run("1", "echo x > a.txt"), "")
	if pathExists(filepath.Join(h.home, ".local/share/mtty/checkpoints")) {
		t.Error("a store with no project")
	}
}

func TestNamesFile(t *testing.T) {
	for _, x := range []struct {
		cmd, rel string
		want     bool
	}{
		{"sed -i s/a/b/ main.go", "cmd/main.go", true},
		{"sed -i s/a/b/ ./cmd/main.go", "cmd/main.go", true},
		{"cd x && sed -i s/a/b/ ../cmd/main.go", "cmd/main.go", true},
		{"python3 -c \"open('/p/cmd/main.go','w')\"", "cmd/main.go", true},
		{"rm other/main.go", "cmd/main.go", false},
		{"rm /q/cmd/main.go", "cmd/main.go", false},
		{"rm xmain.go main.go.bak", "cmd/main.go", false},
		{"cat a", "a", true},
		{"cat b.", "a", false},
		{"x --out=größe.txt", "größe.txt", true},
	} {
		same(t, x.cmd, namesFile(x.cmd, "/p", x.rel), x.want)
	}
}

// BenchmarkLook takes the time of a look that finds nothing: LOOK_IN=<a project> go test -bench Look. It only reads there.
func BenchmarkLook(b *testing.B) {
	dir := os.Getenv("LOOK_IN")
	if dir == "" {
		b.Skip("no LOOK_IN")
	}
	p := &cpProject{top: dir, store: b.TempDir()}
	h := &Hub{}
	cpu := func() time.Duration {
		var own, kids syscall.Rusage
		_ = syscall.Getrusage(syscall.RUSAGE_SELF, &own)
		_ = syscall.Getrusage(syscall.RUSAGE_CHILDREN, &kids)
		return time.Duration(own.Utime.Nano() + own.Stime.Nano() + kids.Utime.Nano() + kids.Stime.Nano())
	}
	at, was := time.Now(), cpu()
	if err := h.look(p, nil, false); err != nil {
		b.Fatal(err)
	}
	b.Log(len(p.looks.files), "files, the first look:", time.Since(at), "CPU", cpu()-was)
	was = cpu()
	defer func() { b.ReportMetric(float64((cpu()-was).Milliseconds())/float64(b.N), "cpu-ms/op") }()
	for b.Loop() {
		if err := h.look(p, nil, false); err != nil {
			b.Fatal(err)
		}
	}
}

// A real program in a chat, and a link that follows it.
func TestStepChangesReachTheLink(t *testing.T) {
	h := coreHub(t)
	quietTitles(h)
	dir := stepRepo(t, h)
	info := h.reserveSession(SessionInfo{Name: "s", Path: dir, Window: "claude", Headless: true, Ready: true})
	cmd := exec.Command("sh", "-c", `read x
echo '{"type":"stream_event","event":{"type":"message_start"}}'; sleep 1
echo '{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"./fix"}}]}}'
echo x >> a.txt
echo '{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t1"}]}}'
read x`)
	cmd.Dir = dir
	if err := h.pty.StartHeadless(info, cmd, ""); err != nil {
		t.Fatal(err)
	}
	l := coreDial(t, h, coreServer(t, h))
	l.send(Msg{"t": "follow", "session": "s"})
	h.handleSend(&Client{}, Msg{"session": "s", "text": "go"})
	for {
		m, _ := l.until("checkpoints")
		if files := listOf(mapOf(m["steps"])["t1"]); len(files) > 0 {
			same(t, "file", mapOf(files[0]), map[string]any{"path": "a.txt", "added": 1.0, "removed": 0.0})
			break
		}
	}
	l.send(Msg{"t": "turn-diff", "session": "s", "id": "step:t1", "path": "a.txt"})
	m, _ := l.until("turn-diff")
	same(t, "diff", []string{m.Str("before"), m.Str("after")}, []string{"one\ntwo\n", "one\ntwo\nx\n"})
}
