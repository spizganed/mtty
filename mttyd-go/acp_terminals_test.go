package main

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"syscall"
	"testing"
	"time"
)

// nodeBridge runs the bridge with mttyd/fixtures/fake-acp.mjs.
func nodeBridge(t *testing.T, env map[string]string) (*bridgeRun, string) {
	t.Helper()
	fake, err := filepath.Abs("../mttyd/fixtures/fake-acp.mjs")
	if err != nil {
		t.Fatal(err)
	}
	full := map[string]string{"MTTY_AGY_COMMAND": fake, "MTTY_AGY_ARGS": ""}
	for k, v := range env {
		full[k] = v
	}
	return acpTestBridge(t, full)
}

func TestACPTerminalInAChat(t *testing.T) {
	for name, env := range map[string]map[string]string{"named by the call": nil, "as Grok does it": {"FAKE_ACP_GROK": "1"}} {
		t.Run(name, func(t *testing.T) {
			r, dir := nodeBridge(t, env)
			r.user("run it in a terminal")
			var live []string
			done, ended := false, false
			for _, m := range r.until("turn", turnEnd) {
				switch {
				case m["type"] == "tool_progress" && m["done"] == true:
					done = true
				case m["type"] == "tool_progress":
					same(t, "the card", m["tool_use_id"], "tt")
					live = append(live, jstr(m["output"]))
					if ended {
						t.Error("live output after the end of the call")
					}
				case m["subtype"] == "tool_ended":
					ended = true
				}
			}
			if len(live) == 0 || live[0] != "one\n" || !done {
				t.Errorf("live output: %q, done: %v", live, done)
			}
			inOrder(t, r, `EXIT {"exitCode":0,"signal":null}`, `OUTPUT {"exitStatus":{"exitCode":0,"signal":null},"output":"one\ntwo\n","truncated":false}`)
			if got := chatTexts(transcriptItems(t, filepath.Join(dir, "s1.jsonl"))); !strings.HasSuffix(got, "|one\ntwo|Ran.") {
				t.Errorf("transcript: %q", got)
			}
		})
	}
}

// termAgent is a bridge with no agent: the test asks in its place.
type termAgent struct {
	t       *testing.T
	b       *acpBridge
	out     *lockedBuffer
	answers chan map[string]any
	n       int
}

func newTermAgent(t *testing.T) *termAgent {
	out := &lockedBuffer{}
	a := &termAgent{t: t, out: out, answers: make(chan map[string]any, 100), b: &acpBridge{
		out: out, errw: io.Discard, cwd: t.TempDir(), termEnv: map[string]string{"PATH": os.Getenv("PATH")}, termGroups: map[int]bool{}, liveTools: map[string]bool{},
		tools: map[string]map[string]any{}, quiet: map[string]bool{}, subs: map[string]bool{}, done: make(chan struct{}), proc: &bridgeProc{in: newFifo[[]byte]()},
	}}
	go a.b.proc.in.each(func(line []byte) bool {
		var m map[string]any
		_ = json.Unmarshal(line, &m)
		a.answers <- m
		return true
	})
	t.Cleanup(func() { a.b.endTerms(); a.b.proc.in.close(); close(a.b.done) })
	return a
}

// wire is a message as it comes over the pipe.
func wire(m Msg) (out map[string]any) {
	b, _ := json.Marshal(m)
	_ = json.Unmarshal(b, &out)
	return out
}

func (a *termAgent) ask(method string, p Msg) {
	a.n++
	a.b.mu.Lock()
	defer a.b.mu.Unlock()
	a.b.onRequestLocked(float64(a.n), method, wire(p))
}

func (a *termAgent) answer() map[string]any {
	a.t.Helper()
	select {
	case m := <-a.answers:
		if m["error"] != nil {
			return mapOf(m["error"])
		}
		return mapOf(m["result"])
	case <-time.After(8 * time.Second):
		a.t.Fatal("no answer")
		return nil
	}
}

func (a *termAgent) call(method string, p Msg) map[string]any {
	a.t.Helper()
	a.ask(method, p)
	return a.answer()
}

func (a *termAgent) start(p Msg) string {
	a.t.Helper()
	id := jstr(a.call("terminal/create", p)["terminalId"])
	if id == "" {
		a.t.Fatal("no terminal")
	}
	return id
}

// run gives the output and the end of a command.
func (a *termAgent) run(p Msg) (string, map[string]any, any) {
	a.t.Helper()
	id := Msg{"terminalId": a.start(p)}
	exit := a.call("terminal/wait_for_exit", id)
	o := a.call("terminal/output", id)
	same(a.t, "exitStatus", o["exitStatus"], any(exit))
	return jstr(o["output"]), exit, o["truncated"]
}

func gone(t *testing.T, what string, pid int) {
	t.Helper()
	for end := time.Now().Add(4 * time.Second); syscall.Kill(pid, 0) == nil; time.Sleep(10 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("%s lives on", what)
		}
	}
}

func TestACPTerminalCommands(t *testing.T) {
	a := newTermAgent(t)
	dir := t.TempDir()
	out, exit, cut := a.run(Msg{"command": "pwd; echo $X; echo err >&2; exit 3", "cwd": dir, "env": []any{Msg{"name": "X", "value": "a b"}}})
	same(t, "shell line", []any{out, exit["exitCode"], exit["signal"], cut}, []any{dir + "\na b\nerr\n", 3.0, nil, false})
	out, _, _ = a.run(Msg{"command": "printf", "args": []any{"%s|", "a b", "$X"}})
	same(t, "words", out, "a b|$X|")
	out, _, _ = a.run(Msg{"command": "cat"}) // its input is at the end
	same(t, "no input", out, "")
	out, exit, _ = a.run(Msg{"command": "no-such-program", "args": []any{"x"}})
	if exit["exitCode"] != 127.0 || !strings.Contains(out, "no-such-program") {
		t.Errorf("missing program: %q %v", out, exit)
	}
	out, _, cut = a.run(Msg{"command": "printf 'aaaaé'", "outputByteLimit": 3})
	same(t, "newest bytes", []any{out, cut}, []any{"aé", true})
	out, _, cut = a.run(Msg{"command": "printf 'aaaé'", "outputByteLimit": 1})
	same(t, "no half character", []any{out, cut}, []any{"", true})

	same(t, "unknown terminal", a.call("terminal/output", Msg{"terminalId": "x"})["code"], -32602.0)
	id := a.start(Msg{"command": "sleep 100"})
	same(t, "released", a.call("terminal/release", Msg{"terminalId": id}), map[string]any{})
	same(t, "it is gone", a.call("terminal/output", Msg{"terminalId": id})["code"], -32602.0)
}

func TestACPTerminalBigOutputStaysSmall(t *testing.T) {
	x := tailText{limit: 1000}
	for i := range 100_000 {
		_, _ = fmt.Fprintf(&x, "line %d\n", i)
	}
	text, cut := x.text(1 << 30)
	if !cut || len(text) != 1000 || !strings.HasSuffix(text, "line 99999\n") || cap(x.data) > 200_000 {
		t.Errorf("cut %v, %d bytes, %d in memory", cut, len(text), cap(x.data))
	}
}

func TestACPTerminalStop(t *testing.T) {
	a := newTermAgent(t)
	id := Msg{"terminalId": a.start(Msg{"command": "trap '' TERM; echo $$; while :; do sleep 0.1; done"})}
	pid := 0
	coreWait(t, "its pid", func() bool { _, _ = fmt.Sscan(jstr(a.call("terminal/output", id)["output"]), &pid); return pid > 1 })
	a.ask("terminal/wait_for_exit", id)
	a.b.mu.Lock()
	a.b.stopTermsLocked()
	a.b.mu.Unlock()
	same(t, "a command that ignores TERM", a.answer(), map[string]any{"exitCode": nil, "signal": "SIGKILL"})
	gone(t, "the command", pid)

	// A command that starts while the Stop comes.
	mark := filepath.Join(t.TempDir(), "mark")
	a.b.mu.Lock()
	a.n++
	a.b.onRequestLocked(float64(a.n), "terminal/create", Msg{"command": "sleep 1; touch " + mark})
	a.b.stopTermsLocked()
	a.b.mu.Unlock()
	same(t, "refused", a.answer()["code"], -32000.0)
	time.Sleep(1200 * time.Millisecond)
	if pathExists(mark) {
		t.Error("the command ran on after the Stop")
	}
}

func TestACPTerminalBackgroundChildEndsWithTheBridge(t *testing.T) {
	a := newTermAgent(t)
	id := Msg{"terminalId": a.start(Msg{"command": "sleep 300 & echo $!"})}
	at := time.Now()
	same(t, "the end of the shell", a.call("terminal/wait_for_exit", id)["exitCode"], 0.0)
	if time.Since(at) > 2*time.Second {
		t.Error("the child held the end")
	}
	pid := 0
	_, _ = fmt.Sscan(jstr(a.call("terminal/output", id)["output"]), &pid)
	a.call("terminal/release", id)
	if pid <= 1 || syscall.Kill(pid, 0) != nil {
		t.Fatalf("the child %d did not live on", pid)
	}
	a.b.endTerms()
	gone(t, "the child", pid)
	same(t, "none after the end", a.call("terminal/create", Msg{"command": "true"})["code"], -32000.0)
}

func TestACPTerminalLeaksNothing(t *testing.T) {
	a := newTermAgent(t)
	fds := func() int { l, _ := os.ReadDir("/proc/self/fd"); return len(l) }
	a.run(Msg{"command": "true"})
	routines, files := runtime.NumGoroutine(), fds()
	for range 30 {
		id := Msg{"terminalId": a.start(Msg{"command": "echo x"})}
		a.call("terminal/wait_for_exit", id)
		a.call("terminal/release", id)
	}
	coreWait(t, "the goroutines and files", func() bool { return runtime.NumGoroutine() <= routines && fds() <= files })
	a.b.mu.Lock()
	defer a.b.mu.Unlock()
	same(t, "groups", len(a.b.termGroups), 0)
}

func TestACPTerminalFindsItsCall(t *testing.T) {
	a := newTermAgent(t)
	tool := func(id, command string) {
		a.b.mu.Lock()
		defer a.b.mu.Unlock()
		a.b.onToolLocked(wire(Msg{"toolCallId": id, "kind": "execute", "title": "Run Command", "status": "in_progress", "_meta": Msg{"x.ai/tool": Msg{"input": Msg{"command": command}}}}))
	}
	tool("one", "make all")
	tool("two", "ls")
	for command, want := range map[string]string{"cd /x && make all": "one", "ls -l": "two", "other": "two"} {
		a.b.mu.Lock()
		same(t, command, a.b.termToolLocked(Msg{"command": command}), want)
		a.b.mu.Unlock()
	}
}
