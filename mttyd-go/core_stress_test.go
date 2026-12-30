package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"math/rand"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

// No test starts the PTY host of this machine by itself: hostHub asks for it.
// The temp folder is one of its own for all tests: a clean in a test must never reach /tmp.
func TestMain(m *testing.M) {
	_ = os.Setenv("MTTY_PTYHOST", "/none")
	if os.Getenv("TEST_BIN") != "" || os.Getenv("PROV_RUN") != "" { // a program of a test: it exits by itself
		os.Exit(m.Run())
	}
	// A chat of mtty sets these for its programs.
	for _, k := range []string{"GIT_CONFIG_COUNT", "MTTY_AGENT", "MTTY_NO_SUBAGENTS", "MTTY_PORT", "MTTY_SESSION"} {
		_ = os.Unsetenv(k)
	}
	tmp, err := os.MkdirTemp("", "mt")
	if err != nil {
		panic(err)
	}
	_ = os.Setenv("TMPDIR", tmp)
	code := m.Run()
	_ = os.RemoveAll(tmp)
	os.Exit(code)
}

// hostHub gives a hub whose sessions run in a PTY host of its own, and a function that restarts it as a new mttyd.
func hostHub(t *testing.T) (*Hub, func() *Hub) {
	t.Helper()
	bin, _ := filepath.Abs("../mttyd/prebuilt/mtty-ptyhost")
	if out, err := exec.Command(bin, "/no/such/folder/s").CombinedOutput(); !bytes.Contains(out, []byte("bind")) {
		t.Skipf("the PTY host does not run here: %v", err)
	}
	// Short: the path of a socket has 107 bytes at most.
	home, err := os.MkdirTemp("/tmp", "mh")
	if err != nil {
		t.Fatal(err)
	}
	for k, v := range map[string]string{"HOME": home, "MTTYD_DIR": t.TempDir(), "MTTY_PORT": "18999", "ANTHROPIC_API_KEY": "test", "MTTY_PTYHOST": bin} {
		t.Setenv(k, v)
	}
	var h *Hub
	start := func() *Hub {
		if h != nil {
			h.Shutdown()
		}
		if h, err = NewHub(); err != nil {
			t.Fatal(err)
		}
		return h
	}
	t.Cleanup(func() {
		if c, err := h.pty.hostNow(); err == nil {
			_, _ = c.request("quit", Msg{"force": true})
		}
		h.pty.Shutdown(time.Second)
		_ = os.RemoveAll(home)
	})
	return start(), start
}

// coreHub gives a hub with a home and a temp folder of its own.
func coreHub(t *testing.T) *Hub {
	t.Helper()
	home := t.TempDir()
	for k, v := range map[string]string{"HOME": home, "TMPDIR": t.TempDir(), "MTTYD_DIR": t.TempDir(), "MTTY_PORT": "18999", "ANTHROPIC_API_KEY": ""} {
		t.Setenv(k, v)
	}
	h, err := NewHub()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { h.pty.Shutdown(2 * time.Second) })
	return h
}

func coreWait(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for end := time.Now().Add(10 * time.Second); time.Now().Before(end); time.Sleep(10 * time.Millisecond) {
		if ok() {
			return
		}
	}
	t.Fatalf("timed out: %s", what)
}

// coreRun starts sh -c script as session name.
func coreRun(t *testing.T, h *Hub, name, script string, headless bool) *SessionInfo {
	t.Helper()
	window := "shell"
	if headless { // a shell speaks no stream-json
		window = "claude"
	}
	info := h.reserveSession(SessionInfo{Name: name, Path: h.home, Window: window, Headless: headless, Ready: true})
	cmd := exec.Command("sh", "-c", script)
	cmd.Dir = h.home
	var err error
	if headless {
		err = h.pty.StartHeadless(info, cmd, "")
	} else {
		err = h.pty.StartPTY(info, cmd, 80, 24, "")
	}
	if err != nil {
		t.Fatal(err)
	}
	return info
}

type coreLink struct {
	*websocket.Conn
	t *testing.T
}

func coreServer(t *testing.T, h *Hub) *httptest.Server {
	srv := httptest.NewServer(h.routes())
	t.Cleanup(srv.Close)
	return srv
}

func coreDial(t *testing.T, h *Hub, srv *httptest.Server) *coreLink {
	t.Helper()
	conn, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(srv.URL, "http")+"/?token="+h.token, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	return &coreLink{conn, t}
}

func (l *coreLink) send(m Msg) {
	l.t.Helper()
	if err := l.WriteJSON(m); err != nil {
		l.t.Fatal(err)
	}
}

// until reads until a text message of type kind, and gives it with the terminal bytes before it.
func (l *coreLink) until(kind string) (Msg, []byte) {
	l.t.Helper()
	var term []byte
	_ = l.SetReadDeadline(time.Now().Add(15 * time.Second))
	for {
		mt, b, err := l.ReadMessage()
		if err != nil {
			l.t.Fatalf("waiting for %s: %v", kind, err)
		}
		if mt == websocket.BinaryMessage {
			term = append(term, b...)
			continue
		}
		var m Msg
		if json.Unmarshal(b, &m) == nil && m.Str("t") == kind {
			return m, term
		}
	}
}

func (l *coreLink) untilTerm(mark string) []byte {
	l.t.Helper()
	var term []byte
	_ = l.SetReadDeadline(time.Now().Add(time.Minute)) // 25 MB take over 15 s on a busy phone
	for !bytes.Contains(term, []byte(mark)) {
		mt, b, err := l.ReadMessage()
		if err != nil {
			l.t.Fatalf("waiting for %q: %v", mark, err)
		}
		if mt == websocket.BinaryMessage {
			term = append(term, b...)
		}
	}
	return term
}

// ---- pure parts

func TestCoreRingBuf(t *testing.T) {
	rnd := rand.New(rand.NewSource(1))
	var r ringBuf
	var all []byte
	for i := 0; i < 400; i++ {
		p := make([]byte, rnd.Intn(9000))
		if i%97 == 96 {
			p = make([]byte, ptyBufCap+rnd.Intn(100))
		}
		for j := range p {
			p[j] = byte('a' + rnd.Intn(26)) // no line end: Bytes cuts nothing
		}
		r.Write(p)
		all = append(all, p...)
		if want := all[max(0, len(all)-ptyBufCap):]; !bytes.Equal(r.Bytes(), want) {
			t.Fatalf("write %d: other bytes (%d, want %d)", i, len(r.Bytes()), len(want))
		}
		if cap(r.b) > ptyBufCap {
			t.Fatalf("the buffer grew to %d", cap(r.b))
		}
	}
}

func TestCoreOSCStateAtEverySplit(t *testing.T) {
	h := coreHub(t)
	text := "x\x1b]7501;state=working\x07y\x1b]0;title\x07\x1b]7501;idle\x1b\\z"
	for cut := 0; cut <= len(text); cut++ {
		var got []string
		ps := &ptySession{first: make(chan struct{})}
		for _, part := range []string{text[:cut], text[cut:]} {
			scan := append(ps.oscCarry, part...)
			states, carry := parseOSC7501(scan)
			ps.oscCarry = bytes.Clone(carry)
			got = append(got, states...)
		}
		if strings.Join(got, ",") != "working,idle" {
			t.Fatalf("cut at %d: %v", cut, got)
		}
	}
	_ = h
}

func TestCoreReplayAsksNothing(t *testing.T) {
	var ps ptySession
	ps.buf.Write([]byte("a\x1b[6nb\x1b[cc\x1b[>0cd\x1b]11;?\x07e\x1b[?2026$pf\x1b[31mred\x1b[0m\x1b]0;t\x07"))
	if got := string(ps.snapshot()); got != "abcdef\x1b[31mred\x1b[0m\x1b]0;t\x07" {
		t.Fatalf("%q", got)
	}
}

func TestCoreSessionNames(t *testing.T) {
	for in, want := range map[string]string{"../../etc/x": "------etc-x", "__hidden": "hidden", "": "proj", "a b": "a-b", "..": "home", strings.Repeat("a", 200): strings.Repeat("a", 72)} {
		if got := sessionBaseName(in, "/root/proj"); got != want {
			t.Errorf("%q: %q, want %q", in, got, want)
		}
	}
}

func TestCoreQueues(t *testing.T) {
	c := &Client{}
	var mu sync.Mutex
	var got []int
	var wg sync.WaitGroup
	for i := 0; i < 500; i++ {
		wg.Add(1)
		c.runModule("chat", false, func() {
			defer wg.Done()
			mu.Lock()
			got = append(got, i)
			mu.Unlock()
		})
	}
	wg.Wait()
	if !slices.IsSorted(got) || len(got) != 500 {
		t.Fatal("a queue lost its order")
	}

	// A slow queue does not hold up another one, and only the newest search runs.
	hold, ran := make(chan struct{}), make(chan int, 10)
	c.runModule("search", true, func() { <-hold })
	for i := 0; i < 5; i++ {
		c.runModule("search", true, func() { ran <- i })
	}
	other := make(chan struct{})
	c.runModule("files", false, func() { close(other) })
	<-other
	close(hold)
	if n := <-ran; n != 4 {
		t.Fatalf("search %d ran", n)
	}
	coreWait(t, "the queues end", func() bool { c.modMu.Lock(); defer c.modMu.Unlock(); return len(c.mods) == 0 })
	if len(ran) != 0 {
		t.Fatal("an old search ran")
	}
}

func TestCoreScheduleRules(t *testing.T) {
	mk := func(extra Msg) *ssSchedule {
		m := map[string]any{"id": "a", "cwd": "/root", "harness": "claude", "prompt": "go"}
		for k, v := range extra {
			m[k] = v
		}
		s, _ := ssCleanSchedule(m)
		return s
	}
	for _, bad := range []Msg{{"repeat": "daily", "at": "7:30"}, {"repeat": "hours", "every": 0.0}, {"repeat": "yearly", "at": "07:30"}, {"repeat": "daily", "at": "07:30", "cwd": "rel"}} {
		if mk(bad) != nil {
			t.Errorf("%v is a good schedule", bad)
		}
	}
	at := func(d, hh, mm int) int64 { return time.Date(2026, 11, d, hh, mm, 0, 0, time.Local).UnixMilli() }
	work := mk(Msg{"repeat": "weekdays", "at": "07:30"})
	if n, _ := ssNextRun(*work, at(21, 8, 0)); n != at(23, 7, 30) { // from Saturday to Monday
		t.Errorf("weekdays: %v", time.UnixMilli(n))
	}
	var list []ssSchedule
	once := mk(Msg{"repeat": "once", "at": "2026-11-22T10:00"})
	ssSaveSchedule(&list, *once, 1000)
	if list[0].Since != 1000 {
		t.Error("a new schedule counts from its save")
	}
	list[0].Last = 5000
	ssSaveSchedule(&list, *once, 6000)
	if list[0].Last != 5000 || list[0].Since != 1000 {
		t.Error("a save with no change moved the schedule")
	}
	once.At = "2026-11-23T10:00"
	ssSaveSchedule(&list, *once, 7000)
	if list[0].Last != 0 || list[0].Since != 7000 || len(list) != 1 {
		t.Error("a once with a new time runs again")
	}
}

func TestCoreSoundRules(t *testing.T) {
	var in []sinkInput
	if err := json.Unmarshal([]byte(`[{"index":3,"properties":{"application.name":"paplay","application.process.id":"42","application.process.binary":"pacat"}},{"index":4,"properties":{"application.name":"Z"}}]`), &in); err != nil {
		t.Fatal(err)
	}
	if in[0].name() != "pacat" || in[1].name() != "Z" || in[0].Props["application.process.id"] != "42" {
		t.Errorf("%+v", in)
	}
	for args, want := range map[string]bool{"claude -p": true, "/usr/local/bin/codex": true, "node /root/.local/bin/pi": true, "/usr/bin/python3.11 /usr/local/bin/hermes": true,
		"paplay claude": false, "python3 beep.py": false, "bash /usr/bin/claude": false, "node": false, "": false} {
		if isAgentProgram(strings.Fields(args)) != want {
			t.Errorf("%q", args)
		}
	}
	var s soundState
	k := soundKey{"mtty", "python3"}
	if s.hears(k, false) || !s.hears(k, true) {
		t.Error("only an agent is heard")
	}
	s.choices = map[soundKey]bool{k: true}
	if !s.hears(k, false) || s.hears(soundKey{"", "python3"}, false) {
		t.Error("a choice is for the program in its chat")
	}
	if v := s.view(); v["state"] != "off" || v["error"] != nil {
		t.Errorf("%v", v)
	}
}

// ---- the PTY

func TestCoreLastOutputOfAProgramArrives(t *testing.T) {
	h := coreHub(t)
	srv := coreServer(t, h)
	for i := 0; i < 8; i++ {
		name := fmt.Sprintf("tail%d", i)
		coreRun(t, h, name, "read x; seq 1 20000; printf 'THE-END'", false)
		l := coreDial(t, h, srv)
		l.send(Msg{"t": "attach", "session": name, "cols": 90, "rows": 20})
		l.until("status")
		if err := l.WriteMessage(websocket.BinaryMessage, []byte("\r")); err != nil {
			t.Fatal(err)
		}
		m, out := l.until("detached")
		if m.Str("session") != name || !bytes.HasSuffix(out, []byte("THE-END")) || !bytes.Contains(out, []byte("\n20000\r\n")) {
			t.Fatalf("run %d: %d bytes, the end is %q", i, len(out), out[max(0, len(out)-30):])
		}
	}
	coreWait(t, "the sessions go", func() bool { return len(h.ssOpenSessionNames()) == 0 })
}

func coreFDs() int { l, _ := os.ReadDir("/proc/self/fd"); return len(l) }

func coreZombies() (n int) {
	l, _ := filepath.Glob("/proc/[0-9]*/stat")
	for _, f := range l {
		b, _ := os.ReadFile(f)
		if i := bytes.LastIndexByte(b, ')'); i > 0 {
			if p := strings.Fields(string(b[i+1:])); len(p) > 1 && p[0] == "Z" && p[1] == strconv.Itoa(os.Getpid()) {
				n++
			}
		}
	}
	return n
}

// A child that keeps the terminal open after its session ended must not hold a goroutine, a descriptor or the session.
func TestCoreNothingLeaks(t *testing.T) {
	h := coreHub(t)
	coreRun(t, h, "warm", "exit 0", false)
	coreWait(t, "warm-up", func() bool { return h.pty.get("warm") == nil })
	fds, routines := coreFDs(), runtime.NumGoroutine()

	var wg sync.WaitGroup
	for i := 0; i < 24; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			name := fmt.Sprintf("leak%d", i)
			switch i % 4 {
			case 0: // a left-over child on the terminal
				coreRun(t, h, name, "trap '' HUP; (trap '' HUP TERM; sleep 4) & exit 0", false)
			case 1:
				coreRun(t, h, name, "(trap '' TERM; sleep 4) & exit 0", true)
			case 2: // refuses to end
				coreRun(t, h, name, "trap '' HUP TERM; while :; do sleep 1; done", false)
				h.killSession(name)
			default:
				coreRun(t, h, name, "cat", true)
				h.killSession(name)
			}
		}()
	}
	wg.Wait()
	coreWait(t, "every session ends", func() bool { return len(h.ssOpenSessionNames()) == 0 })
	coreWait(t, "no descriptor is left", func() bool { return coreFDs() <= fds })
	coreWait(t, "no goroutine is left", func() bool { return runtime.NumGoroutine() <= routines+1 })
	coreWait(t, "no zombie is left", func() bool { return coreZombies() == 0 })
}

func TestCoreInputNeverWaits(t *testing.T) {
	h := coreHub(t)
	coreRun(t, h, "deaf", "stty raw -echo; echo READY; sleep 30", false)
	coreWait(t, "the start", func() bool { s, _ := h.pty.ScreenText("deaf"); return strings.Contains(s, "READY") })
	began, refused := time.Now(), 0
	for i := 0; i < 80; i++ {
		if !h.pty.WriteSession("deaf", make([]byte, 100_000)) {
			refused++
		}
	}
	if refused == 0 || time.Since(began) > 2*time.Second {
		t.Fatalf("%d refused in %v", refused, time.Since(began))
	}

	// A paste far above the buffer of the kernel arrives whole and in order, from two writers message by message.
	coreRun(t, h, "ears", "stty raw -echo; echo READY; head -c 600000 | tr -d '\\n' | fold -w 1000 | sort -u; echo DONE; sleep 5", false)
	coreWait(t, "the start", func() bool { s, _ := h.pty.ScreenText("ears"); return strings.Contains(s, "READY") })
	var wg sync.WaitGroup
	for _, ch := range []string{"A", "B"} {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 3; i++ {
				h.pty.WriteSession("ears", bytes.Repeat([]byte(ch), 100_000))
			}
		}()
	}
	wg.Wait()
	coreWait(t, "the paste", func() bool { s, _ := h.pty.ScreenText("ears"); return strings.Contains(s, "DONE") })
	s, _ := h.pty.ScreenText("ears")
	if n := strings.Count(s, strings.Repeat("A", 1000)) + strings.Count(s, strings.Repeat("B", 1000)); n != 2 || strings.Contains(s, "AB") || strings.Contains(s, "BA") {
		t.Fatalf("the input was mixed: %d lines", n)
	}
}

func TestCoreHeadlessTakesAnyLine(t *testing.T) {
	h := coreHub(t)
	info := coreRun(t, h, "long", `head -c 6000000 /dev/zero | tr '\0' x; echo
printf '{"type":"system","subtype":"init","session_id":"abc-123","tools":"'; head -c 200000 /dev/zero | tr '\0' y; echo '"}'
echo '{"type":"assistant"}'; read x; echo '{"type":"result"}'; read x`, true)
	path := func() string { return h.sessionByName("long").JSONLFile }
	coreWait(t, "the init event after a line of 6 MB", func() bool { return strings.HasSuffix(path(), "/abc-123.jsonl") })
	coreWait(t, "busy", func() bool { return h.sessionByName("long").Busy })
	if info.Busy || info.JSONLFile != "" {
		t.Error("a published session was changed in place")
	}
	h.pty.WriteSession("long", []byte("\n"))
	coreWait(t, "idle", func() bool { return !h.sessionByName("long").Busy })
}

func TestCoreShutdownEndsThePrograms(t *testing.T) {
	h := coreHub(t)
	pids := filepath.Join(h.home, "pids")
	for i := 0; i < 4; i++ {
		coreRun(t, h, fmt.Sprintf("s%d", i), "trap '' HUP TERM; echo $$ >> "+pids+"; while :; do sleep 0.2; done", i%2 == 0)
	}
	read := func() []string { b, _ := os.ReadFile(pids); return strings.Fields(string(b)) }
	coreWait(t, "the start", func() bool { return len(read()) == 4 })
	began := time.Now()
	h.pty.Shutdown(300 * time.Millisecond)
	if time.Since(began) > 2*time.Second {
		t.Error("the shutdown is slow")
	}
	coreWait(t, "the programs end", func() bool {
		return !slices.ContainsFunc(read(), func(p string) bool { n, _ := strconv.Atoi(p); return syscall.Kill(n, 0) == nil })
	})
}

// ---- the PTY host

func hostPID(t *testing.T, h *Hub, name string) int {
	t.Helper()
	ps := h.pty.get(name)
	if ps == nil || !ps.hosted || ps.cmd.Process.Pid < 2 {
		t.Fatalf("%s does not run in the host", name)
	}
	return ps.cmd.Process.Pid
}

func TestCoreHostTerminalSurvivesARestart(t *testing.T) {
	h, restart := hostHub(t)
	coreRun(t, h, "term", `printf '\033]7501;state=working\007'; seq 1 200; printf '\033[1;31mred\033[0m plain\n'; while read x; do echo "got-$x"; done`, false)
	pid := hostPID(t, h, "term")
	coreWait(t, "busy", func() bool { return h.sessionByName("term").Busy })
	l := coreDial(t, h, coreServer(t, h))
	l.send(Msg{"t": "attach", "session": "term", "cols": 70, "rows": 20})
	l.untilTerm("plain")

	h = restart()
	if s := h.sessionByName("term"); s == nil || !s.Busy || s.Headless || s.Window != "shell" || s.Path != h.home {
		t.Fatalf("after the restart: %+v", s)
	}
	if hostPID(t, h, "term") != pid || syscall.Kill(pid, 0) != nil {
		t.Fatal("another program")
	}
	l = coreDial(t, h, coreServer(t, h))
	l.send(Msg{"t": "attach", "session": "term", "cols": 60, "rows": 15})
	if out := l.untilTerm("plain"); !bytes.Contains(out, []byte("\n7\r\n")) {
		t.Errorf("the snapshot has no history: %q", out)
	}
	if err := l.WriteMessage(websocket.BinaryMessage, []byte("key\r")); err != nil {
		t.Fatal(err)
	}
	l.untilTerm("got-key")
	if !h.pty.WriteSession("term", []byte("msg\r")) {
		t.Error("the message is refused")
	}
	l.untilTerm("got-msg")

	l.send(Msg{"t": "screen", "session": "term", "history": 300})
	m, _ := l.until("screen")
	b, _ := json.Marshal(m)
	if m["cols"] != 60.0 || m["rows"] != 15.0 || m["history"].(float64) < 150 || !bytes.Contains(b, []byte(`{"bold":true,"fg":1,"text":"red"}`)) || !bytes.Contains(b, []byte(`{"text":" plain"}`)) {
		t.Errorf("screen: %s", b)
	}
	for _, typ := range []string{"scrollbar", "scroll-to", "scroll-end"} {
		l.send(Msg{"t": typ})
		if m, _ := l.until("scrollbar"); m["session"] != "term" || m["hist"].(float64) < 150 || m["rows"] != 15.0 || m["mode"] != false {
			t.Errorf("%s: %v", typ, m)
		}
	}
	l.send(Msg{"t": "capture", "session": "term"})
	if m, _ := l.until("capture"); !strings.Contains(m.Str("text"), "\n7\n") {
		t.Errorf("capture: %v", m)
	}

	// The end of the program ends the session, after its last output.
	_ = l.WriteMessage(websocket.BinaryMessage, []byte("last\r\x04"))
	if m, out := l.until("detached"); m["session"] != "term" || !bytes.Contains(out, []byte("got-last")) {
		t.Errorf("%v, %q", m, out)
	}
	coreWait(t, "the session goes", func() bool { return h.sessionByName("term") == nil })
}

func TestCoreHostKillFreesTheName(t *testing.T) {
	h, _ := hostHub(t)
	for i := 0; i < 3; i++ {
		info := coreRun(t, h, "same", "trap '' HUP TERM; echo up; sleep 100", i%2 == 1)
		if info.Name != "same" {
			t.Fatalf("round %d: %s", i, info.Name)
		}
		pid := hostPID(t, h, "same")
		h.killSession("same")
		defer coreWait(t, "the program ends", func() bool { return syscall.Kill(pid, 0) != nil })
	}
}

func TestCoreHostChatSurvivesARestart(t *testing.T) {
	h, restart := hostHub(t)
	ask := func(id string) string {
		return `{"type":"control_request","request_id":"` + id + `","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"ls"}}}`
	}
	script := `echo '{"type":"system","subtype":"init","session_id":"abc-123"}'
while read x; do case "$x" in
*one*) echo '{"type":"assistant"}'; echo '` + ask("r1") + `';;
*r1*) echo '{"type":"user"}';;
*two*) echo '` + ask("r2") + `';;
*r2*) echo '{"type":"result"}';;
*) echo "odd $x"; esac; done`
	coreRun(t, h, "chat", script, true)
	pid := hostPID(t, h, "chat")
	prompt := func() any {
		id := any(nil)
		if card, ok := h.SessionsPayload()["list"].([]Msg)[0]["prompt"].(Msg); ok {
			id = card["id"]
		}
		return id
	}
	coreWait(t, "the chat id", func() bool { return h.sessionByName("chat").JSONLFile != "" })
	h.pty.WriteSession("chat", []byte("one\n"))
	coreWait(t, "the first card", func() bool { return prompt() == "r1" })

	h = restart()
	if s := h.sessionByName("chat"); s == nil || !s.Headless || !strings.HasSuffix(s.JSONLFile, "abc-123.jsonl") || hostPID(t, h, "chat") != pid {
		t.Fatalf("after the restart: %+v", s)
	}
	coreWait(t, "the card after the restart", func() bool { return prompt() == "r1" && h.sessionByName("chat").Busy })
	if err := h.answerRequest("chat", "r1", Msg{"behavior": "allow"}); err != nil || prompt() != nil {
		t.Fatalf("the answer: %v, %v", err, prompt())
	}

	h = restart() // an answered card does not come back
	coreWait(t, "busy", func() bool { return h.sessionByName("chat").Busy })
	if p := prompt(); p != nil {
		t.Errorf("the answered card came again: %v", p)
	}
	h.pty.WriteSession("chat", []byte("two\n"))
	coreWait(t, "the second card", func() bool { return prompt() == "r2" })
	if err := h.answerRequest("chat", "r2", Msg{"behavior": "allow"}); err != nil {
		t.Fatal(err)
	}
	coreWait(t, "idle", func() bool { return !h.sessionByName("chat").Busy && prompt() == nil })
	if s, _ := h.pty.ScreenText("chat"); strings.Contains(s, "odd") {
		t.Errorf("the input was cut: %s", s)
	}
}

func TestCoreHostStopEndsAWedgedChat(t *testing.T) {
	h, _ := hostHub(t)
	coreRun(t, h, "wedged", `trap '' TERM INT; echo '{"type":"assistant"}'; while :; do sleep 0.1; done`, true)
	pid := hostPID(t, h, "wedged")
	coreWait(t, "busy", func() bool { return h.sessionByName("wedged").Busy })
	h.chat.confirmStop(h.pty.get("wedged"), h.pty.get("wedged").stream.busyTurn(), 50*time.Millisecond)
	coreWait(t, "the end", func() bool { return h.sessionByName("wedged") == nil && syscall.Kill(-pid, 0) != nil })
}

func TestCoreHostEndsWithItsSessions(t *testing.T) {
	h, _ := hostHub(t)
	l := coreDial(t, h, coreServer(t, h))
	coreRun(t, h, "a", "echo up; sleep 100", false)
	coreRun(t, h, "b", "sleep 100", true)
	l.send(Msg{"t": "attach", "session": "a"})
	l.untilTerm("up")
	hello, err := h.pty.hostRequest("hello", nil)
	if err != nil {
		t.Fatal(err)
	}
	_ = syscall.Kill(hello.PID, syscall.SIGKILL) // as Android does
	l.until("detached")
	coreWait(t, "the sessions go", func() bool { return len(h.ssOpenSessionNames()) == 0 })
	coreRun(t, h, "a", "sleep 100", false) // a new host
	hostPID(t, h, "a")
}

func TestCoreHostFlood(t *testing.T) {
	h, _ := hostHub(t)
	srv := coreServer(t, h)
	coreRun(t, h, "flood", "read x; seq -f 'line %09.0f' 1 300000; echo ALL-DONE; sleep 30", false)
	slow, fast := coreDial(t, h, srv), coreDial(t, h, srv)
	for _, l := range []*coreLink{slow, fast} {
		l.send(Msg{"t": "attach", "session": "flood"})
		l.until("status")
	}
	_ = fast.WriteMessage(websocket.BinaryMessage, []byte("\r"))
	fast.untilTerm("ALL-DONE")
	if out := slow.untilTerm("ALL-DONE"); !bytes.Contains(out, []byte("line 000300000")) {
		t.Errorf("no last line in %d bytes", len(out))
	}
	if !h.pty.WriteSession("flood", []byte("x")) || h.pty.WriteSession("flood", make([]byte, ptyInputMax+1)) {
		t.Error("the input limit")
	}
}

func TestCoreStyledScreen(t *testing.T) {
	rows := parseStyled([]string{"\x1b[1;31mred\x1b[0m a\x1b[3Cb\x1b(B", "\x1b]8;;https://x.y\x07link\x1b]8;;\x1b\\ \x1b[38;2;255;0;0mrgb\x1b[4:3mcurly", "é\x1b[0;38:5:200;101mz\x1b["})
	b, _ := json.Marshal(rows)
	want := `[[{"text":"red","bold":true,"fg":1},{"text":" a   b"}],` +
		`[{"text":"link","link":"https://x.y"},{"text":" "},{"text":"rgb","fg":"#ff0000"},{"text":"curly","underline":"curly","fg":"#ff0000"}],` +
		`[{"text":"é","underline":"curly","fg":"#ff0000"},{"text":"z","fg":200,"bg":9}]]`
	if string(b) != want {
		t.Errorf("%s", b)
	}
}

// ---- links

func TestCoreSlowLinkHoldsUpNobody(t *testing.T) {
	h := coreHub(t)
	srv := coreServer(t, h)
	coreRun(t, h, "flood", "read x; seq -f 'line %09.0f' 1 500000; echo ALL-DONE; sleep 30", false)
	slow, fast := coreDial(t, h, srv), coreDial(t, h, srv)
	// Android gives a socket up to 24 MB on mobile data: then the kernel holds it all, and no link is slow.
	if err := slow.NetConn().(*net.TCPConn).SetReadBuffer(64 << 10); err != nil {
		t.Fatal(err)
	}
	for _, l := range []*coreLink{slow, fast} {
		l.send(Msg{"t": "attach", "session": "flood"})
		l.until("status")
	}
	began := time.Now()
	_ = fast.WriteMessage(websocket.BinaryMessage, []byte("\r"))
	fast.untilTerm("ALL-DONE") // slow reads nothing: 8 MB wait for it, four times what its queue holds
	t.Logf("the fast link took %v", time.Since(began))
	h.mu.RLock()
	for c := range h.clients {
		c.writeMu.Lock()
		if c.termBytes > termQueueMax {
			t.Errorf("%d bytes wait for a link", c.termBytes)
		}
		c.writeMu.Unlock()
	}
	h.mu.RUnlock()

	// Later it gets a new terminal that ends as the one of the fast link.
	out := slow.untilTerm("ALL-DONE")
	if bytes.Count(out, []byte("line ")) > 400000 {
		t.Error("the slow link lost nothing: this test shows nothing")
	}
	i := bytes.LastIndex(out, []byte("\x1bc"))
	if i < 0 || !bytes.Contains(out[i:], []byte("line 000500000")) {
		t.Fatalf("no fresh snapshot in %d bytes", len(out))
	}
}

func TestCoreAttachHasNoGapAndNoDouble(t *testing.T) {
	h := coreHub(t)
	srv := coreServer(t, h)
	coreRun(t, h, "count", "i=0; while [ $i -lt 3000 ]; do i=$((i+1)); echo \"n$i.\"; done; echo ALL-DONE; sleep 30", false)
	var wg sync.WaitGroup
	for k := 0; k < 6; k++ {
		l := coreDial(t, h, srv)
		wg.Add(1)
		go func() {
			defer wg.Done()
			time.Sleep(time.Duration(k) * 5 * time.Millisecond)
			_ = l.WriteJSON(Msg{"t": "attach", "session": "count"})
			var out []byte
			_ = l.SetReadDeadline(time.Now().Add(15 * time.Second))
			for !bytes.Contains(out, []byte("ALL-DONE")) {
				mt, b, err := l.ReadMessage()
				if err != nil {
					t.Errorf("link %d: %v", k, err)
					return
				}
				if mt == websocket.BinaryMessage {
					out = append(out, b...)
				}
			}
			want := 1
			for _, line := range strings.Fields(string(out)) {
				if line == "ALL-DONE" {
					break
				}
				if line != fmt.Sprintf("n%d.", want) {
					t.Errorf("link %d: %q after n%d", k, line, want-1)
					return
				}
				want++
			}
		}()
	}
	wg.Wait()
}

func TestCoreLinksAreGuarded(t *testing.T) {
	h := coreHub(t)
	srv := coreServer(t, h)
	dial := func(token string, hdr http.Header) int {
		conn, r, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(srv.URL, "http")+"/?token="+token, hdr)
		if err == nil {
			_ = conn.Close()
		}
		return r.StatusCode
	}
	if a, b, c, d := dial(h.token, nil), dial("", nil), dial(h.token[1:]+"x", nil), dial(h.token, http.Header{"Origin": {"http://evil.example"}}); a != 101 || b != 401 || c != 401 || d != 403 {
		t.Errorf("%d %d %d %d", a, b, c, d)
	}
	if len(h.token) != 48 {
		t.Errorf("token of %d", len(h.token))
	}
	// A token that a full disk cut is made again.
	f := filepath.Join(t.TempDir(), "token")
	_ = os.WriteFile(f, []byte("short"), 0o600)
	if tok, err := loadToken(f); err != nil || len(tok) != 48 {
		t.Errorf("%q %v", tok, err)
	}

	l := coreDial(t, h, srv)
	l.send(Msg{"t": "nope", "id": 7})
	if m, _ := l.until("error"); m["id"] != 7.0 {
		t.Errorf("the error has no id: %v", m)
	}
	_ = l.WriteMessage(websocket.TextMessage, []byte("null"))
	l.until("error")
}

func TestCorePCMayDoLittle(t *testing.T) {
	h := coreHub(t)
	take := func(c *Client) (out []Msg) {
		c.writeMu.Lock()
		defer c.writeMu.Unlock()
		for _, f := range c.queue {
			var m Msg
			_ = json.Unmarshal(f.data, &m)
			out = append(out, m)
		}
		c.queue = nil
		return out
	}
	pc, phone := &Client{isPC: true, pcID: "x", followed: map[string]bool{}}, &Client{followed: map[string]bool{}}
	for _, typ := range []string{"cat", "save", "open", "storage-delete", "agent-key", "web", "web-code", "api", "run", "mcp", "claude-account-add", "schedule-save", "project-trash", "system-update", "service-start", "ls", "read-file", "open-path", ""} {
		h.Dispatch(pc, Msg{"t": typ, "id": "q", "path": "/etc/passwd"})
		if got := take(pc); len(got) != 1 || !strings.Contains(got[0].Str("error"), "only on the phone") || got[0]["id"] != "q" {
			t.Errorf("%q: %v", typ, got)
		}
	}
	h.mu.Lock()
	h.clients[pc], h.clients[phone] = true, true
	h.mu.Unlock()
	h.Broadcast(Msg{"t": "alert"})
	h.Broadcast(Msg{"t": "wake"})
	if a, b := take(pc), take(phone); len(a) != 1 || a[0]["t"] != "wake" || len(b) != 2 {
		t.Errorf("pc %v, phone %v", a, b)
	}
}

func TestCoreAPanicEndsOnlyItsMessage(t *testing.T) {
	h := coreHub(t)
	h.web = &WebServer{} // its messages panic now
	l := coreDial(t, h, coreServer(t, h))
	l.send(Msg{"t": "web-code"})
	if m, _ := l.until("error"); !strings.Contains(m.Str("error"), "web-code") {
		t.Errorf("%v", m)
	}
	l.send(Msg{"t": "list"})
	l.until("sessions")
	if b, _ := os.ReadFile(filepath.Join(h.configDir, "errors.log")); !bytes.Contains(b, []byte("panic in web-code")) {
		t.Errorf("errors.log: %s", b)
	}
}

// Many links do everything at once. Run it with -race where cgo works.
func TestCoreStress(t *testing.T) {
	h := coreHub(t)
	if err := os.WriteFile(filepath.Join(h.configDir, "harness.json"), []byte(`{"fake":"i=0; while [ $i -lt 50 ]; do i=$((i+1)); printf '\\033]7501;state=working\\007%s\\033]7501;state=idle\\007\\n' $i; done; exec cat"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	srv := coreServer(t, h)
	var made, answers atomic.Int64
	var wg sync.WaitGroup
	for k := 0; k < 8; k++ {
		conn := coreDial(t, h, srv)
		names, killed := make(chan string, 64), make(chan bool, 64)
		wg.Add(2)
		go func() { // the reader
			defer wg.Done()
			for {
				mt, b, err := conn.ReadMessage()
				if err != nil {
					close(names)
					return
				}
				var m Msg
				if mt == websocket.TextMessage && json.Unmarshal(b, &m) == nil {
					answers.Add(1)
					if m.Str("t") == "created" {
						made.Add(1)
						names <- m.Str("session")
					}
					if m.Str("t") == "killed" {
						killed <- true
					}
				}
			}
		}()
		go func() {
			defer wg.Done()
			defer conn.Close()
			rnd := rand.New(rand.NewSource(int64(k)))
			for i := 0; i < 6; i++ {
				_ = conn.WriteJSON(Msg{"t": "new", "name": "same", "cwd": h.home, "harness": "fake"})
				name, ok := "", false
				select {
				case name, ok = <-names:
				case <-time.After(20 * time.Second):
				}
				if !ok {
					t.Errorf("link %d: no session", k)
					return
				}
				for j := 0; j < 12; j++ {
					m := []Msg{
						{"t": "attach", "session": name, "cols": 80 + j, "rows": 24}, {"t": "resize", "cols": 50 + j, "rows": 20}, {"t": "follow", "session": name},
						{"t": "send", "session": name, "text": "hi"}, {"t": "screen", "session": name}, {"t": "list"}, {"t": "schedules"}, {"t": "visible", "on": j%2 == 0},
						{"t": "workspace-add", "path": h.home}, {"t": "skills", "harness": "claude"}, {"t": "sound"}, {"t": "tmp-clean-state"},
					}[rnd.Intn(12)]
					_ = conn.WriteJSON(m)
					_ = conn.WriteMessage(websocket.BinaryMessage, []byte("k"))
				}
				_ = conn.WriteJSON(Msg{"t": "kill", "session": name})
				select { // a close with unread data can drop what was sent
				case <-killed:
				case <-time.After(20 * time.Second):
					t.Errorf("link %d: no answer to kill", k)
				}
			}
		}()
	}
	wg.Wait()
	if made.Load() != 48 {
		t.Errorf("%d of 48 sessions", made.Load())
	}
	coreWait(t, "every session ends", func() bool { return len(h.ssOpenSessionNames()) == 0 })
	coreWait(t, "every link ends", func() bool { return len(h.clientList(func(*Client) bool { return true })) == 0 })
	coreWait(t, "no closed link is remembered", func() bool {
		visibleMu.RLock()
		defer visibleMu.RUnlock()
		return len(visibleClients) == 0
	})
	t.Logf("%d messages", answers.Load())
}

func TestCoreOneDaemon(t *testing.T) {
	path := filepath.Join(t.TempDir(), "conf", "mttyd.sock")
	_ = os.MkdirAll(filepath.Dir(path), 0o700)
	_ = os.WriteFile(path, nil, 0o600) // the file of a killed one
	ln, err := listenSocket(path)
	if err != nil || ln == nil {
		t.Fatal(ln, err)
	}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			_ = c.Close()
		}
	}()
	if st, _ := os.Stat(path); st.Mode().Perm() != 0o600 {
		t.Errorf("mode %v", st.Mode())
	}
	if second, err := listenSocket(path); second != nil || err != nil {
		t.Errorf("a second copy started: %v", err)
	}
	_ = ln.Close()
	if pathExists(path) {
		t.Error("the socket stays")
	}
}

// ---- sessions and commands

func TestCoreCommands(t *testing.T) {
	h := coreHub(t)
	err := h.editAccounts(func(l []accountEntry) ([]accountEntry, error) {
		return append(l, accountEntry{ID: "work", Name: "Work", Dir: "$HOME/.claude-work"}), nil
	})
	if err != nil {
		t.Fatal(err)
	}
	has := func(harness string, o newOpts, want ...string) {
		t.Helper()
		cmd, err := h.harnessCommand(harness, o)
		if err != nil {
			t.Fatal(harness, err)
		}
		for _, w := range want {
			if !strings.Contains(cmd, w) {
				t.Errorf("%s: no %q in %s", harness, w, cmd)
			}
		}
		if out, err := exec.Command("sh", "-n", "-c", cmd).CombinedOutput(); err != nil {
			t.Errorf("%s: the shell refuses it: %s\n%s", harness, out, cmd)
		}
	}
	has("claude", newOpts{mode: "plan", model: "opus", effort: "high", bypass: true, resume: "abc"}, "--permission-mode plan", "--model 'opus'", "--effort high", "--allow-dangerously-skip-permissions", "--resume abc")
	has("claude", newOpts{headless: true, sessionID: "sid"}, "-p --input-format stream-json --output-format stream-json", "--session-id sid", "--permission-prompt-tool stdio")
	has("claude_work", newOpts{}, "CLAUDE_CONFIG_DIR='"+h.home+"/.claude-work' claude")
	has("pi", newOpts{}, "omp --allow-home")
	has("cursor", newOpts{}, "cursor-agent")
	has("codex", newOpts{resume: "u-1", model: "gpt"}, "codex resume", "-m 'gpt' u-1")
	has("codex", newOpts{headless: true, mode: "agent-full-access"}, "MTTY_ACP_AGENT='codex'", "MTTY_AGY_MODE='agent-full-access'", "acp-bridge")
	has("pimono", newOpts{headless: true}, "pimono.sh", "pi-bridge")
	for _, o := range []newOpts{{model: "x; rm -rf /"}, {mode: "yolo"}, {effort: "$(id)"}} {
		if _, err := h.harnessCommand("claude", o); err == nil {
			t.Errorf("%+v is accepted", o)
		}
	}
	for _, m := range []Msg{{"harness": "../../bin/sh"}, {"harness": "claude", "resume": "x; rm"}, {"harness": "shell", "cwd": "/no/such"}} {
		if _, err := h.newSession(m); err == nil {
			t.Errorf("%v starts", m)
		}
	}
	if len(h.ssOpenSessionNames()) != 0 {
		t.Error("a refused session is on the list")
	}
	b, _ := os.ReadFile(filepath.Join(h.configDir, "tools-mcp-claude.json"))
	st, _ := os.Stat(filepath.Join(h.configDir, "tools-mcp-claude.json"))
	if !bytes.Contains(b, []byte(h.mcpToken)) || st.Mode().Perm() != 0o600 {
		t.Error("the MCP file")
	}
	for _, kv := range h.sessionEnv("s", "/f") {
		if k, _, _ := strings.Cut(kv, "="); strings.HasPrefix(k, "CLAUDE") || strings.HasPrefix(k, "SSH_") && kv != "SSH_AUTH_SOCK="+sshAgentSocket(h.configDir) {
			t.Errorf("%s reaches the session", k)
		}
	}
}

func TestCoreGuard(t *testing.T) {
	h := coreHub(t)
	mk := func(p string) string {
		p = filepath.Join(h.home, p)
		if err := os.MkdirAll(p, 0o755); err != nil {
			t.Fatal(err)
		}
		return pgRealPath(p)
	}
	home := pgRealPath(h.home)
	repo, plain := mk("projects/repo"), mk("projects/plain")
	sub := mk("projects/repo/sub")
	coreGit(t, repo, "init", "-q")
	coreGit(t, repo, "commit", "-q", "--allow-empty", "-m", "x")
	tree := filepath.Join(home, "projects/tree")
	coreGit(t, repo, "worktree", "add", "-q", tree)
	for dir, want := range map[string]string{sub: repo, plain: plain, home: "/tmp", tree: tree + ":" + repo + "/.git"} {
		if got, err := guardFolders(h.home, dir); err != nil || got != want {
			t.Errorf("%s: %q %v, want %q", dir, got, err, want)
		}
	}

	_ = os.WriteFile(filepath.Join(h.configDir, "harness.json"), []byte(`{"probe":"echo \"in=$POD_GUARD\""}`), 0o600)
	t.Setenv("POD_GUARD", "/outer")
	start := func(m Msg) *SessionInfo {
		t.Helper()
		m["harness"], m["cwd"] = "probe", sub
		name, err := h.newSession(m)
		if err != nil {
			t.Fatal(err)
		}
		return h.sessionByName(name)
	}
	check := func(s *SessionInfo, want string) {
		t.Helper()
		coreWait(t, "in="+want, func() bool { out, _ := h.pty.ScreenText(s.Name); return strings.Contains(out, "in="+want+"\n") })
		b, _ := os.ReadFile(s.StatusFile + ".guard")
		if string(b) != want {
			t.Errorf("the status file has %q", b)
		}
		for _, r := range h.SessionsPayload()["list"].([]Msg) {
			if r["name"] == s.Name && r["guard"] != (want != "") {
				t.Errorf("the list: %v", r["guard"])
			}
		}
	}
	guarded := start(Msg{"guard": true, "shell": "bash"}) // fish can drop what is typed while it starts
	check(guarded, repo)
	h.pty.WriteSession(guarded.Name, []byte("echo \"after=[$POD_GUARD]\"\r"))
	coreWait(t, "the shell after it has no guard", func() bool { out, _ := h.pty.ScreenText(guarded.Name); return strings.Contains(out, "after=[]") })
	check(start(Msg{}), "")
	_ = os.WriteFile(filepath.Join(h.configDir, "chat-prefs.json"), []byte(`{"guard":true}`), 0o600)
	check(start(Msg{}), repo)
	check(start(Msg{"guard": false}), "")

	for _, harness := range []string{"claude", "codex", "pi"} {
		for _, headless := range []bool{false, true} {
			if cmd, err := h.harnessCommand(harness, newOpts{guard: "/it's", headless: headless}); err != nil || !strings.HasPrefix(cmd, `export POD_GUARD='/it'\''s'; `) {
				t.Errorf("%s: %v %s", harness, err, cmd)
			}
		}
	}
	odd := mk("projects/a:b")
	if _, err := h.newSession(Msg{"harness": "probe", "cwd": odd, "guard": true}); err == nil || h.sessionByName("a-b") != nil {
		t.Error("a folder that cannot be guarded starts")
	}
}

func TestCorePromptIsInTheSessionList(t *testing.T) {
	h := coreHub(t)
	l := coreDial(t, h, coreServer(t, h))
	coreWait(t, "the link", func() bool { return len(h.phoneClients(nil)) == 1 })
	// The input is longer than the buffer of the reader.
	coreRun(t, h, "ask", `read x; printf '{"type":"control_request","request_id":"r1","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"ls","pad":"'
head -c 100000 /dev/zero | tr '\0' p; echo '"}}}'; read y; echo "$y" > "$HOME/answer"; read z; echo '{"type":"result"}'; read x`, true)
	next := func(want any) {
		t.Helper()
		for {
			m, _ := l.until("sessions") // nobody asks: the list comes by itself
			row := m["list"].([]any)[0].(map[string]any)
			card, _ := row["prompt"].(map[string]any)
			if card["id"] == want {
				if want != nil && (card["kind"] != "permission" || card["tool"] != "Bash" || len(card["options"].([]any)) != 2) {
					t.Errorf("card: %v", card)
				}
				return
			}
		}
	}
	h.pty.WriteSession("ask", []byte("\n"))
	next("r1")
	if err := h.answerRequest("ask", "r1", Msg{"behavior": "allow"}); err != nil {
		t.Fatal(err)
	}
	next(nil)
	coreWait(t, "the answer", func() bool {
		b, _ := os.ReadFile(filepath.Join(h.home, "answer"))
		return bytes.Contains(b, []byte("r1"))
	})
}

func TestCoreSendIsStreamJSONForAnAgent(t *testing.T) {
	line := sessionInput(&SessionInfo{Headless: true, Window: "claude"}, "a \"b\"\nc", []any{"/tmp/x.png"})
	var m Msg
	if json.Unmarshal(line, &m) != nil || bytes.Count(line, []byte("\n")) != 1 || m["message"].(map[string]any)["content"] != "a \"b\"\nc @/tmp/x.png" {
		t.Errorf("%s", line)
	}
	if s := string(sessionInput(&SessionInfo{Window: "claude"}, "x", nil)); s != "x\r" {
		t.Errorf("%q", s)
	}
}

func TestCoreAccountsFile(t *testing.T) {
	h := coreHub(t)
	add := func(name string) { h.handleClaudeAccountAdd(&Client{}, Msg{"name": name}) }
	bad := `{"accounts": [{"id": "work"},]}`
	_ = os.WriteFile(h.claudeAccountsPath(), []byte(bad), 0o600)
	add("Home")
	if b, _ := os.ReadFile(h.claudeAccountsPath()); string(b) != bad {
		t.Errorf("a file that does not parse was overwritten: %s", b)
	}
	_ = os.WriteFile(h.claudeAccountsPath(), []byte(`{"accounts": [{"id":"evil","name":"E","dir":"/"}], "note": 1}`), 0o600)
	var wg sync.WaitGroup
	for i := 0; i < 10; i++ {
		wg.Add(1)
		go func() { defer wg.Done(); add(fmt.Sprintf("n%d", i)) }()
	}
	wg.Wait()
	var file Msg
	b, _ := os.ReadFile(h.claudeAccountsPath())
	_ = json.Unmarshal(b, &file)
	if len(file["accounts"].([]any)) != 11 || file["note"] != 1.0 {
		t.Errorf("%s", b)
	}
	keep := filepath.Join(h.home, "keep")
	_ = os.WriteFile(keep, nil, 0o600)
	h.handleClaudeAccountRemove(&Client{}, Msg{"id": "evil"}) // its folder is "/"
	h.handleClaudeAccountRemove(&Client{}, Msg{"id": "n1"})
	if !pathExists(keep) || pathExists(filepath.Join(h.home, ".claude-n1")) || !pathExists(filepath.Join(h.home, ".claude-n2")) || len(h.readAccounts()) != 9 {
		t.Error("the wrong folder went")
	}
}

// ---- HTTP

func TestCoreUploadAndMCP(t *testing.T) {
	h := coreHub(t)
	srv := coreServer(t, h)
	post := func(path, body string, hdr map[string]string) (int, Msg) {
		r, _ := http.NewRequest("POST", srv.URL+path, strings.NewReader(body))
		for k, v := range hdr {
			r.Header.Set(k, v)
		}
		res, err := http.DefaultClient.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		var m Msg
		_ = json.NewDecoder(res.Body).Decode(&m)
		return res.StatusCode, m
	}
	tok := map[string]string{"x-mtty-token": h.token}
	code, m := post("/upload?name=..%2F..%2Fé.png", "data", tok)
	if b, _ := os.ReadFile(m.Str("path")); code != 200 || string(b) != "data" || filepath.Dir(m.Str("path")) != attachDir() {
		t.Errorf("%d %v", code, m)
	}
	if code, _ := post("/upload", "x", nil); code != 401 {
		t.Errorf("no token: %d", code)
	}
	if code, _ := post("/mcp", "{}", map[string]string{"x-mtty-token": h.token, "Origin": "http://x"}); code != 403 {
		t.Errorf("a browser: %d", code)
	}

	// The app answers a call with the number that it got.
	app := coreDial(t, h, srv)
	coreWait(t, "the link", func() bool { return len(h.phoneClients(nil)) == 1 })
	go func() {
		m, _ := app.until("api")
		if n, ok := m["req"].(float64); !ok || n < 1 || m["cmd"] != "clipboard-set" || m["text"] != "hi" || m["from"] != "Codex" || m["session"] != "s1" {
			t.Errorf("the app got %v", m)
		}
		app.send(Msg{"t": "api", "req": m["req"], "ok": true, "text": "copied"})
	}()
	tok["x-mtty-session"] = "s1"
	post("/mcp", `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"codex"}}}`, tok)
	_, m = post("/mcp", `{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"clipboard_set","arguments":{"text":"hi"}}}`, tok)
	if b, _ := json.Marshal(m["result"]); !bytes.Contains(b, []byte(`"copied"`)) || !bytes.Contains(b, []byte(`"isError":false`)) {
		t.Errorf("%s", b)
	}
	tok[dlgAloneHeader] = "1"
	if _, m = post("/mcp", `{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"delegate","arguments":{"agent":"claude","prompt":"x"}}}`, tok); !strings.Contains(sigOf(m), dlgNoSubagentsText) {
		t.Error("a delegate that works alone started another one:", m)
	}
	if _, m = post("/mcp", `{"jsonrpc":"2.0","id":5,"method":"tools/list"}`, tok); strings.Contains(sigOf(m), `"delegate"`) || !strings.Contains(sigOf(m), `"clipboard"`) {
		t.Error("the tools of a delegate that works alone:", m)
	}
	delete(tok, dlgAloneHeader)
	_, m = post("/mcp", `{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"rm"}}`, tok)
	if m["error"] == nil {
		t.Errorf("%v", m)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	h.phoneAPI(ctx, "dialog", "", "", "")
	apiMu.Lock()
	defer apiMu.Unlock()
	if len(apiWaiters) != 0 {
		t.Errorf("%d calls still wait", len(apiWaiters))
	}
}

// ---- files

func coreGit(t *testing.T, dir string, args ...string) {
	t.Helper()
	cmd := exec.Command("git", append([]string{"-C", dir, "-c", "user.name=t", "-c", "user.email=t@t"}, args...)...)
	cmd.Env = append(os.Environ(), "GIT_CONFIG_GLOBAL=/dev/null", "GIT_CONFIG_NOSYSTEM=1")
	if out, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("git %v: %s", args, out)
	}
}

func TestCoreRewind(t *testing.T) {
	h := coreHub(t)
	dir := filepath.Join(h.home, "projects", "p")
	write := func(name, text string) {
		p := filepath.Join(dir, name)
		_ = os.MkdirAll(filepath.Dir(p), 0o755)
		if err := os.WriteFile(p, []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	read := func(name string) string { b, _ := os.ReadFile(filepath.Join(dir, name)); return string(b) }
	write("a.txt", "one")
	write("sub/b.txt", "b")
	write(".gitignore", "secret\n")
	write("secret", "s1")
	coreGit(t, dir, "init", "-q")
	write("nested/x", "n")
	coreGit(t, filepath.Join(dir, "nested"), "init", "-q")
	write("big", "")
	if err := os.Truncate(filepath.Join(dir, "big"), checkpointMaxFile+1); err != nil {
		t.Fatal(err)
	}
	h.sessions["s"] = &SessionInfo{Name: "s", Path: filepath.Join(dir, "sub")}

	cp, err := h.checkpointSnapshot("s", "", "chat", "words")
	if err != nil {
		t.Fatal(err)
	}
	write("a.txt", "two")
	write("new.txt", "new")
	_ = os.Remove(filepath.Join(dir, "sub/b.txt"))
	write("big", "small now") // was left out: it must stay
	look, err := h.checkpointLook("s", cp.ID)
	if err != nil {
		t.Fatal(err)
	}
	if b, _ := json.Marshal([]any{look["back"], look["change"], look["gone"]}); string(b) != `[{"count":1,"names":["sub/b.txt"]},{"count":1,"names":["a.txt"]},{"count":1,"names":["new.txt"]}]` {
		t.Errorf("look: %s", b)
	}
	write("a.txt", "three")
	if _, _, err := h.checkpointRewind("s", cp.ID, look.Str("now")); err == nil {
		t.Error("files that changed after the look were lost")
	}
	h.sessions["s"].Busy = true
	if _, _, err := h.checkpointRewind("s", cp.ID, ""); err == nil {
		t.Error("a rewind under a working agent")
	}
	h.sessions["s"].Busy = false
	undo, n, err := h.checkpointRewind("s", cp.ID, "")
	if err != nil || n != 3 {
		t.Fatal(n, err)
	}
	if read("a.txt") != "one" || read("sub/b.txt") != "b" || pathExists(filepath.Join(dir, "new.txt")) || read("big") != "small now" || read("secret") != "s1" || read("nested/x") != "n" {
		t.Error("the files after the rewind")
	}
	if _, _, err := h.checkpointRewind("s", undo, ""); err != nil {
		t.Fatal(err)
	}
	if read("a.txt") != "three" || read("new.txt") != "new" || pathExists(filepath.Join(dir, "sub/b.txt")) {
		t.Error("the files after the undo")
	}
	for _, id := range []string{"../x", "nope", ""} {
		if _, err := h.checkpointLook("s", id); err == nil {
			t.Errorf("%q opens", id)
		}
	}
}

func TestCoreCheckpointBeforeASend(t *testing.T) {
	h := coreHub(t)
	dir := filepath.Join(h.home, "projects", "p")
	file := filepath.Join(dir, "a.txt")
	_ = os.MkdirAll(dir, 0o755)
	_ = os.WriteFile(file, []byte("one"), 0o644)
	coreGit(t, dir, "init", "-q")
	info := h.reserveSession(SessionInfo{Name: "s", Path: dir, Window: "codex", Headless: true, Ready: true})
	// The agent changes the file as soon as a message is there, and names its tool call as an agent does.
	cmd := exec.Command("sh", "-c", `while read x; do echo '{"type":"assistant","message":{"content":[{"type":"tool_use"}]}}'; echo changed >> a.txt; echo '{"type":"result"}'; done`)
	cmd.Dir = dir
	if err := h.pty.StartHeadless(info, cmd, ""); err != nil {
		t.Fatal(err)
	}
	list := func() []checkpointRecord {
		l, err := h.checkpointList("s")
		if err != nil {
			t.Fatal(err)
		}
		return l
	}
	lines := func() int { b, _ := os.ReadFile(file); return bytes.Count(b, []byte("changed")) }
	send := func(text string) {
		t.Helper()
		n := lines()
		h.handleSend(&Client{}, Msg{"session": "s", "text": text})
		coreWait(t, "the turn", func() bool { return lines() > n && !h.sessionByName("s").Busy })
	}
	// The store is there already: the first one can take longer than a message waits.
	if _, err := h.checkpointSnapshot("s", "", "", "warm"); err != nil {
		t.Fatal(err)
	}
	send("fix  it @src/x.go [Image #1] now")
	l := list()
	if len(l) == 1 {
		t.Skip("git is too slow here: a checkpoint after the first tool call does not count")
	}
	if len(l) != 2 || l[1].Text != "fix it now" || l[1].Chat == "" {
		t.Fatalf("%+v", l)
	}
	// The script of the agent named no file: the turn still knows what it changed.
	coreWait(t, "the changes of the turn", func() bool { return list()[1].After })
	files := list()[1].Files
	if len(files) != 1 || files[0] != (cpChange{Path: "a.txt", Added: 1, Removed: 1}) {
		t.Errorf("changes: %+v", files)
	}
	diff, err := h.turnDiff("s", l[1].ID, "a.txt")
	if err != nil || diff["before"] != "one" || diff["after"] != "onechanged\n" {
		t.Errorf("diff: %v %v", diff, err)
	}
	if _, err := h.turnDiff("s", l[1].ID, "../a.txt"); err == nil {
		t.Error("a path that is not in the turn")
	}
	_ = os.WriteFile(filepath.Join(h.configDir, "chat-prefs.json"), []byte(`{"checkpoints":false}`), 0o600)
	send("off")
	if len(list()) != 2 {
		t.Error("a checkpoint with the setting off")
	}

	// A project that is off gets a new try when the user turns the setting on again.
	p, _ := h.checkpointProject(dir)
	h.checkpointsOff(p, "s")
	h.Dispatch(&Client{}, Msg{"t": "chat-prefs", "checkpoints": true})
	if pathExists(p.offFile()) || len(list()) != 2 {
		t.Error("the project stays off")
	}

	// No rewind while a message is on its way, and no message during a rewind.
	sent := h.checkpointBefore(h.sessionByName("s"), "", "")
	if _, _, err := h.checkpointRewind("s", l[1].ID, ""); err == nil {
		t.Error("a rewind under a message")
	}
	sent()
	if _, _, err := h.checkpointRewind("s", l[1].ID, ""); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(file); string(b) != "one" {
		t.Errorf("the files before the message: %q", b)
	}
}

func TestCoreTmpClean(t *testing.T) {
	root := t.TempDir()
	past := time.Now().Add(time.Hour) // all is older than this
	mk := func(name string) string {
		p := filepath.Join(root, name)
		_ = os.MkdirAll(filepath.Dir(p), 0o755)
		_ = os.WriteFile(p, []byte("12345"), 0o644)
		return p
	}
	for _, n := range []string{"old", "dir/deep/f", "held/f", "x.lock", "tmux-0/s", "claude-0/proj/open/f", "claude-0/proj/gone/f", "claude-0/loose"} {
		mk(n)
	}
	f, err := os.Open(filepath.Join(root, "held/f"))
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	_ = syscall.Mkfifo(filepath.Join(root, "pipe"), 0o600)
	if n, _ := cleanDir(root, time.Now().Add(-time.Hour), tmpKeeps); n != 0 {
		t.Errorf("%d new entries went", n)
	}
	n, bytes := cleanDir(root, past, func(name string) bool { return tmpKeeps(name) || name == "open" })
	left := map[string]bool{}
	for _, name := range []string{"old", "dir", "held/f", "x.lock", "tmux-0/s", "claude-0/proj/open/f", "claude-0/proj/gone", "claude-0/loose", "pipe"} {
		left[name] = pathExists(filepath.Join(root, name))
	}
	want := map[string]bool{"old": false, "dir": false, "held/f": true, "x.lock": true, "tmux-0/s": true, "claude-0/proj/open/f": true, "claude-0/proj/gone": false, "claude-0/loose": false, "pipe": true}
	for k, v := range want {
		if left[k] != v {
			t.Errorf("%s: there is %v", k, left[k])
		}
	}
	if n != 4 || bytes < 20 {
		t.Errorf("%d entries, %d bytes", n, bytes)
	}
}

func TestCoreSettingsFiles(t *testing.T) {
	h := coreHub(t)
	file := filepath.Join(h.home, ".claude.json")
	_ = os.WriteFile(file, []byte(`{"big":12345678901234567890,"mcpServers":{"a":{"command":"x","env":{"KEY":"secret"},"timeout":5}}}`), 0o600)
	_ = os.Chmod(file, 0o640)
	r := h.mcpRequest(Msg{"harness": "claude", "action": "save", "name": "b", "oldName": "a", "command": "y", "env": map[string]any{"KEY": nil, "NEW": "v"}})
	if b, _ := json.Marshal(r); r["error"] != nil || bytes.Contains(b, []byte("secret")) || !bytes.Contains(b, []byte(`"env":["KEY","NEW"]`)) {
		t.Errorf("%s", b)
	}
	b, _ := os.ReadFile(file)
	st, _ := os.Stat(file)
	for _, want := range []string{"12345678901234567890", `"KEY": "secret"`, `"timeout": 5`, `"command": "y"`} {
		if !bytes.Contains(b, []byte(want)) {
			t.Errorf("no %s in %s", want, b)
		}
	}
	if st.Mode().Perm() != 0o640 {
		t.Errorf("mode %v", st.Mode())
	}
	h.mcpRequest(Msg{"harness": "claude", "action": "toggle", "name": "b", "enabled": false})
	if b, _ := os.ReadFile(file); !bytes.Contains(b, []byte(mcpDisabled)) {
		t.Errorf("not disabled: %s", b)
	}
	_ = os.WriteFile(file, []byte("{broken"), 0o600)
	if r := h.mcpRequest(Msg{"harness": "claude", "action": "remove", "name": "b"}); r["error"] == nil {
		t.Error("a broken file was changed")
	}
	if b, _ := os.ReadFile(file); string(b) != "{broken" {
		t.Error("a broken file was overwritten")
	}

	r = h.agentConfigRequest(Msg{"harness": "claude", "set": map[string]any{"theme": "dark", "enabledPlugins": map[string]any{"p": true}}})
	if b, _ := json.Marshal(r["fields"]); r["error"] != nil || !bytes.Contains(b, []byte(`"type":"string","value":"dark"}`)) {
		t.Errorf("%v %s", r["error"], b)
	}
	if r = h.agentConfigRequest(Msg{"harness": "claude", "set": map[string]any{"apiKeyHelper": "sh"}}); r["error"] == nil {
		t.Error("an unknown key was written")
	}

	skill := filepath.Join(h.home, ".claude/skills/s/SKILL.md")
	_ = os.MkdirAll(filepath.Dir(skill), 0o755)
	_ = os.WriteFile(skill, []byte("---\nname: S\ndescription: \"d: x\"\n---\nbody\n"), 0o644)
	if err := setCommandOnly(skill, true); err != nil {
		t.Fatal(err)
	}
	if l := h.listSkills("claude_work"); len(l) != 1 || l[0]["name"] != "S" || l[0]["description"] != "d: x" || l[0]["commandOnly"] != true {
		t.Errorf("%v", l)
	}
	for _, p := range []string{"/etc/passwd", h.home + "/.claude/skills/../../.ssh/SKILL.md", h.home + "/SKILL.md", ".claude/skills/s/SKILL.md"} {
		if h.isSkillFile(p) {
			t.Errorf("%s is a skill file", p)
		}
	}
}

// A file that many writers change is whole at each moment.
func TestCoreAtomicWrites(t *testing.T) {
	file := filepath.Join(t.TempDir(), "f.json")
	_ = os.WriteFile(file, []byte(`{}`), 0o600)
	var wg sync.WaitGroup
	var stop atomic.Bool
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 50; j++ {
				if err := writeAtomicFile(file, fmt.Appendf(nil, `{"n":"%s"}`, strings.Repeat("x", 5000*i)), 0o600); err != nil {
					t.Error(err)
				}
			}
		}()
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		for !stop.Load() {
			var m Msg
			if b, err := os.ReadFile(file); err != nil || json.Unmarshal(b, &m) != nil {
				t.Errorf("half a file: %v, %d bytes", err, len(b))
				return
			}
		}
	}()
	wg.Wait()
	stop.Store(true)
	<-done
	if l, _ := os.ReadDir(filepath.Dir(file)); len(l) != 1 {
		t.Errorf("%d files are left", len(l))
	}
}

func BenchmarkCoreOutput(b *testing.B) {
	h := &Hub{}
	pm := NewPTYManager(h)
	ps := newPTYSession(&SessionInfo{Name: "b"}, nil)
	chunk := bytes.Repeat([]byte("a line of a program \x1b[1m\r\n"), 40)
	b.SetBytes(int64(len(chunk)))
	b.ReportAllocs()
	for b.Loop() {
		pm.handleOutput(ps, chunk, true)
	}
}

func TestCoreCheckpointRewindToTheOldestOfAFullStore(t *testing.T) {
	h := coreHub(t)
	dir := filepath.Join(h.home, "projects", "p")
	file := filepath.Join(dir, "a.txt")
	_ = os.MkdirAll(dir, 0o755)
	coreGit(t, dir, "init", "-q")
	h.sessions["s"] = &SessionInfo{Name: "s", Path: dir}
	var oldest string
	for i := range maxCheckpointKeep {
		_ = os.WriteFile(file, []byte(strconv.Itoa(i)), 0o644)
		cp, err := h.checkpointSnapshot("s", "", "", "words")
		if err != nil {
			t.Fatal(err)
		}
		if i == 0 {
			oldest = cp.ID
		}
	}
	undo, n, err := h.checkpointRewind("s", oldest, "")
	if err != nil || n != 1 {
		t.Fatal(n, err)
	}
	if b, _ := os.ReadFile(file); string(b) != "0" {
		t.Errorf("after the rewind: %q", b)
	}
	if _, _, err := h.checkpointRewind("s", undo, ""); err != nil {
		t.Fatal(err)
	}
}
