package main

import (
	"cmp"
	"maps"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"

	"golang.org/x/sys/unix"
)

// Client terminals (ACP terminal/*): the agent asks the bridge to run a command. Grok runs every command this way; the others
// run their own. The bridge keeps the newest output and sends it live to the tool card that shows the terminal.

const (
	termOutput    = 1_000_000 // bytes, when the agent names no limit
	termOutputMax = 16 << 20
	termsMax      = 64
	termLiveText  = 4000
	termLiveEvery = 250 * time.Millisecond
	termKillWait  = 2 * time.Second        // from TERM to KILL
	termDrain     = 200 * time.Millisecond // for the last output: a background child can hold the pipe for ever
	termStartWait = 2 * time.Second
)

// tailText keeps the newest limit bytes of an output.
type tailText struct {
	mu    sync.Mutex
	limit int
	data  []byte
	cut   bool
}

func (t *tailText) Write(p []byte) (int, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.data = append(t.data, p...)
	// Not for each chunk: that would copy the whole output again and again.
	if len(t.data) > t.limit+max(t.limit/4, 64<<10) {
		t.data = append(t.data[:0], t.data[len(t.data)-t.limit:]...)
		t.cut = true
	}
	return len(p), nil
}

// text is the newest n bytes, from the start of a character on.
func (t *tailText) text(n int) (text string, cut bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	b := t.data
	n = min(n, t.limit)
	if len(b) > n {
		for b = b[len(b)-n:]; len(b) > 0 && !utf8.RuneStart(b[0]); b = b[1:] {
		}
	}
	return strings.ToValidUTF8(string(b), "\uFFFD"), t.cut || len(t.data) > t.limit
}

// drop frees the output: the agent released the terminal.
func (t *tailText) drop() {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.limit, t.data = 0, nil
}

// acpTerm is one command. bridge.mu guards the second part.
type acpTerm struct {
	id     string
	pid    int // also its process group; 0: it did not start
	out    tailText
	fresh  chan struct{} // new output for the card
	reaped chan struct{} // closed when the command ended

	tool  string // the call that shows it
	exit  map[string]any
	waits []any // the requests that wait for its end
}

// kill ends the command and the programs that it started. It returns at once.
func (t *acpTerm) kill() {
	select {
	case <-t.reaped:
		return
	default:
	}
	_ = syscall.Kill(-t.pid, syscall.SIGTERM)
	go func() {
		select {
		case <-t.reaped:
		case <-time.After(termKillWait):
			_ = syscall.Kill(-t.pid, syscall.SIGKILL)
		}
	}()
}

// lookPath finds a program on the PATH of env: exec looks only on the one of this process.
func lookPath(env map[string]string, name string) string {
	if !strings.Contains(name, "/") {
		for _, dir := range filepath.SplitList(env["PATH"]) {
			if f := filepath.Join(dir, name); apIsExecutable(f) {
				return f
			}
		}
	}
	return name
}

func (b *acpBridge) termCommand(p map[string]any) *exec.Cmd {
	env := maps.Clone(b.termEnv)
	if env == nil {
		env = map[string]string{}
	}
	for _, x := range listOf(p["env"]) {
		if name := jstr(mapOf(x)["name"]); name != "" {
			env[name] = jstr(mapOf(x)["value"])
		}
	}
	name, args := "/bin/sh", []string{"-c", jstr(p["command"])}
	if l := listOf(p["args"]); len(l) > 0 {
		name, args = lookPath(env, args[1]), nil
		for _, a := range l {
			args = append(args, jstr(a))
		}
	}
	cmd := exec.Command(name, args...) // stdin is empty: ACP has no way to write to it
	cmd.Dir = cmp.Or(jstr(p["cwd"]), b.cwd)
	cmd.Env = mapToEnvSlice(env)
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	return cmd
}

// createTerm runs without mu: a start of a program can take long. stops: the Stops so far when the agent asked.
func (b *acpBridge) createTerm(id any, p map[string]any, stops int) {
	defer b.termStarts.Done()
	limit := termOutput
	if n, _ := ceAsFloat(p["outputByteLimit"]); n >= 1 {
		limit = int(min(n, termOutputMax))
	}
	t := &acpTerm{out: tailText{limit: limit}, fresh: make(chan struct{}, 1), reaped: make(chan struct{})}
	cmd := b.termCommand(p)
	r, w, err := os.Pipe() // one for both outputs: their order stays
	if err == nil {
		cmd.Stdout, cmd.Stderr = w, w
		err = cmd.Start()
		_ = w.Close()
	}
	if err == nil {
		t.pid = cmd.Process.Pid
	} else {
		if r != nil {
			_ = r.Close()
		}
		_, _ = t.out.Write([]byte(err.Error() + "\n"))
		t.exit = map[string]any{"exitCode": 127, "signal": nil}
		close(t.reaped)
	}

	b.mu.Lock()
	defer b.mu.Unlock()
	if err == nil {
		b.termGroups[t.pid] = false
		go b.runTerm(t, cmd, r)
	}
	if b.stops != stops || b.ended { // the Stop came while it started
		if err == nil {
			t.kill()
		}
		b.replyLocked(id, map[string]any{"error": map[string]any{"code": -32000, "message": "The user stopped the turn"}})
		return
	}
	b.termSeq++
	t.id = "term-" + itoa(b.termSeq)
	t.tool = b.termToolLocked(p)
	b.terms = append(b.terms, t)
	b.replyLocked(id, map[string]any{"result": map[string]any{"terminalId": t.id}})
	b.showTermLocked(t)
}

// runTerm follows a command to its end.
func (b *acpBridge) runTerm(t *acpTerm, cmd *exec.Cmd, r *os.File) {
	drained := make(chan struct{})
	go func() { // it reads on for a background child of the command, which a closed pipe would end
		defer close(drained)
		defer r.Close()
		buf := make([]byte, 32<<10)
		for {
			n, err := r.Read(buf)
			if n > 0 {
				_, _ = t.out.Write(buf[:n])
				select {
				case t.fresh <- struct{}{}:
				default:
				}
			}
			if err != nil {
				return
			}
		}
	}()
	ended := make(chan struct{})
	go func() {
		for {
			select {
			case <-ended:
				return
			case <-t.fresh:
			}
			select {
			case <-ended:
				return
			case <-time.After(termLiveEvery):
			}
			b.mu.Lock()
			if t.exit == nil { // its end shows the rest
				b.showTermLocked(t)
			}
			b.mu.Unlock()
		}
	}()
	_ = cmd.Wait()
	close(t.reaped)
	select {
	case <-drained:
	case <-time.After(termDrain):
	}
	close(ended)

	exit := map[string]any{"exitCode": 127, "signal": nil}
	if ws, ok := cmd.ProcessState.Sys().(syscall.WaitStatus); ok && ws.Signaled() {
		exit = map[string]any{"exitCode": nil, "signal": cmp.Or(unix.SignalName(ws.Signal()), "SIG"+itoa(int(ws.Signal())))}
	} else {
		exit["exitCode"] = cmd.ProcessState.ExitCode()
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if syscall.Kill(-t.pid, 0) == nil { // it left a program in the background
		b.termGroups[t.pid] = true
	} else {
		delete(b.termGroups, t.pid)
	}
	maps.DeleteFunc(b.termGroups, func(pid int, left bool) bool { return left && syscall.Kill(-pid, 0) != nil })
	t.exit = exit
	b.showTermLocked(t)
	for _, id := range t.waits {
		b.replyLocked(id, map[string]any{"result": exit})
	}
	t.waits = nil
}

// showTermLocked sends the newest output to the card of the call.
func (b *acpBridge) showTermLocked(t *acpTerm) {
	if t.tool == "" {
		return
	}
	if text, _ := t.out.text(termLiveText); text != "" {
		b.liveTools[t.tool] = true
		b.emit(map[string]any{"type": "tool_progress", "tool_use_id": t.tool, "output": text})
	}
}

// termToolLocked: Grok names no terminal in its call. The newest open command call whose command is in this one shows it,
// else the newest.
func (b *acpBridge) termToolLocked(p map[string]any) string {
	line := jstr(p["command"])
	for _, a := range listOf(p["args"]) {
		line += " " + jstr(a)
	}
	found, at, same := "", 0.0, false
	for id, call := range b.tools {
		t := acpToolOf(call)
		if acpDone(call) || (call["kind"] != "execute" && t.name != "Bash") {
			continue
		}
		// The command of Grok is only in _meta: the input has the title "Run Command" in its place.
		x := cmp.Or(jstr(mapOf(mapOf(mapOf(call["_meta"])["x.ai/tool"])["input"])["command"]), jstr(t.input["command"]))
		own := x != "" && strings.Contains(line, x)
		if n, _ := call["at"].(float64); found == "" || (own && !same) || (own == same && n > at) {
			found, at, same = id, n, own
		}
	}
	return found
}

func (b *acpBridge) termLocked(id string) *acpTerm {
	if i := slices.IndexFunc(b.terms, func(t *acpTerm) bool { return t.id == id }); i >= 0 {
		return b.terms[i]
	}
	return nil
}

// showsTermsLocked: a call names the terminals that it shows.
func (b *acpBridge) showsTermsLocked(id string, call map[string]any) {
	for _, x := range listOf(call["content"]) {
		if c := mapOf(x); c["type"] == "terminal" {
			if t := b.termLocked(jstr(c["terminalId"])); t != nil && t.tool != id {
				t.tool = id
				b.showTermLocked(t)
			}
		}
	}
}

const acpReleased = "mttyReleased" // in a call: the output of the terminals that the agent released before its end

// termTextLocked is the output of the terminals that a call shows: its result when the agent sends no text of its own.
func (b *acpBridge) termTextLocked(call map[string]any) string {
	var out strings.Builder
	for _, x := range listOf(call["content"]) {
		if c := mapOf(x); c["type"] == "terminal" {
			id := jstr(c["terminalId"])
			if t := b.termLocked(id); t != nil {
				text, _ := t.out.text(termOutputMax)
				out.WriteString(text)
			} else {
				out.WriteString(jstr(mapOf(call[acpReleased])[id]))
			}
		}
	}
	return strings.TrimSpace(out.String())
}

// endToolLocked: the call ended, and its card gets no live output any more.
func (b *acpBridge) endToolLocked(id string) {
	b.emit(map[string]any{"type": "system", "subtype": "tool_ended", "tool_use_id": id})
	for _, t := range b.terms {
		if t.tool == id {
			t.tool = ""
		}
	}
	if b.liveTools[id] {
		delete(b.liveTools, id)
		b.emit(map[string]any{"type": "tool_progress", "tool_use_id": id, "done": true})
	}
}

func (b *acpBridge) onTerminalLocked(id any, method string, p map[string]any) {
	fail := func(code int, text string) {
		b.replyLocked(id, map[string]any{"error": map[string]any{"code": code, "message": text}})
	}
	if method == "terminal/create" {
		if b.cancelTimer != nil || b.ended { // it crossed a Stop on its way
			fail(-32000, "The user stopped the turn")
			return
		}
		if len(b.terms) >= termsMax { // the agent releases none: the oldest one that ended goes
			i := slices.IndexFunc(b.terms, func(t *acpTerm) bool { return t.exit != nil })
			if i < 0 {
				fail(-32000, "too many terminals run")
				return
			}
			b.terms = slices.Delete(b.terms, i, i+1)
		}
		b.termStarts.Add(1)
		go b.createTerm(id, p, b.stops)
		return
	}
	tid := jstr(p["terminalId"])
	t := b.termLocked(tid)
	if t == nil {
		fail(-32602, "unknown terminal: "+tid)
		return
	}
	result := map[string]any{}
	switch method {
	case "terminal/output":
		result["output"], result["truncated"] = t.out.text(termOutputMax)
		if t.exit != nil {
			result["exitStatus"] = t.exit
		}
	case "terminal/wait_for_exit":
		if t.exit == nil {
			t.waits = append(t.waits, id)
			return
		}
		result = t.exit
	case "terminal/kill":
		t.kill()
	case "terminal/release":
		t.kill()
		call := b.tools[t.tool]
		if !acpDone(call) && slices.ContainsFunc(listOf(call["content"]), func(x any) bool { return mapOf(x)["terminalId"] == t.id }) { // its card gets the output when the call ends
			text, _ := t.out.text(termOutputMax)
			kept := maps.Clone(mapOf(call[acpReleased]))
			if kept == nil {
				kept = map[string]any{}
			}
			kept[t.id], call[acpReleased] = text, kept
		}
		t.tool = ""
		t.out.drop()
		b.terms = slices.DeleteFunc(b.terms, func(x *acpTerm) bool { return x == t })
	default:
		fail(-32601, "unsupported: "+method)
		return
	}
	b.replyLocked(id, map[string]any{"result": result})
}

// stopTermsLocked: a Stop ends the commands of the turn too, also one that starts now.
func (b *acpBridge) stopTermsLocked() {
	b.stops++
	for _, t := range b.terms {
		t.kill()
	}
}

// endTerms ends every command with the bridge, also what one left in the background.
func (b *acpBridge) endTerms() {
	b.mu.Lock()
	b.ended = true // no new one from here on
	b.mu.Unlock()
	started := make(chan struct{})
	go func() { b.termStarts.Wait(); close(started) }()
	select {
	case <-started:
	case <-time.After(termStartWait):
	}
	b.mu.Lock()
	groups := maps.Clone(b.termGroups)
	b.mu.Unlock()
	signal := func(s syscall.Signal) {
		maps.DeleteFunc(groups, func(pid int, left bool) bool {
			// left: the command itself is gone. A process with its number is another one.
			return (left && syscall.Kill(pid, 0) == nil) || syscall.Kill(-pid, s) != nil
		})
	}
	signal(syscall.SIGTERM)
	for end := time.Now().Add(bridgeTermWait); len(groups) > 0 && time.Now().Before(end); time.Sleep(10 * time.Millisecond) {
		signal(0)
	}
	signal(syscall.SIGKILL)
}
