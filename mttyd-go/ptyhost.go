package main

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"

	"golang.org/x/sys/unix"
)

// The client of the PTY host (tools/ptyhost/host.c, the binary mtty-ptyhost; docs/PTYHOST.md). The host owns the terminals,
// so the programs live on when mttyd ends, and the next mttyd takes them over.
//
// Frames on a Unix socket: [type: 1 byte][length: 4 bytes, big endian][payload]. J is a JSON object ({op, rid, ...}); the
// host answers with the same rid. D is terminal bytes: [id length: 1 byte][id][bytes].
//
// One shared connection carries the requests and the input. Each view of a terminal has a connection of its own: the host
// sends the snapshot and the output to the connection that attached. A chat-only program has its input on a FIFO and its
// output in a file (<status file>.in, .stream, .err), as with the Rust mttyd: a terminal would change its JSON lines.

const (
	hostVersion  = 7
	hostTimeout  = 10 * time.Second
	hostFrameMax = 16 << 20
	hostHistory  = 5000 // the history lines that the host keeps
	// How often the list of the host is compared while it has sessions: it tells only its views that a program ended.
	hostLook = time.Second
)

var (
	errNoHost     = errors.New("no PTY host")
	errHostClosed = errors.New("the PTY host closed the connection")
)

type hostStatus struct {
	State string `json:"state"`
}

type hostSession struct {
	ID     string          `json:"id"`
	PID    int             `json:"pid"`
	CWD    string          `json:"cwd"`
	Name   string          `json:"name"`
	Exit   json.RawMessage `json:"exit"`
	Status *hostStatus     `json:"status"`
	// A mark of a command (`commands`): its rows, and if it still runs.
	Start   *int `json:"start"`
	End     *int `json:"end"`
	Running bool `json:"running"`
}

func (s hostSession) ended() bool { return len(s.Exit) > 0 && string(s.Exit) != "null" }

// hostMsg is an answer or an event of the host.
type hostMsg struct {
	Op        string          `json:"op"`
	RID       uint64          `json:"rid"`
	ID        string          `json:"id"`
	Error     string          `json:"error"`
	Version   int             `json:"version"`
	Live      any             `json:"live"` // a count; true or false in an old host
	PID       int             `json:"pid"`
	List      []hostSession   `json:"list"`
	Status    *hostStatus     `json:"status"`
	Lines     []string        `json:"lines"`
	Cursor    json.RawMessage `json:"cursor"`
	Cols      int             `json:"cols"`
	Rows      int             `json:"rows"`
	History   int             `json:"history"`
	Alternate bool            `json:"alternate"`
	Title     string          `json:"title"`
	Body      string          `json:"body"`
}

func hostFrame(kind byte, parts ...[]byte) []byte {
	n := 0
	for _, p := range parts {
		n += len(p)
	}
	b := make([]byte, 5, 5+n)
	b[0] = kind
	binary.BigEndian.PutUint32(b[1:], uint32(n))
	for _, p := range parts {
		b = append(b, p...)
	}
	return b
}

func readHostFrame(r io.Reader) (kind byte, payload []byte, err error) {
	var head [5]byte
	if _, err := io.ReadFull(r, head[:]); err != nil {
		return 0, nil, err
	}
	n := binary.BigEndian.Uint32(head[1:])
	if n > hostFrameMax {
		return 0, nil, errors.New("PTY host: frame too large")
	}
	payload = make([]byte, n)
	_, err = io.ReadFull(r, payload)
	return head[0], payload, err
}

// hostConn is one connection to the host.
type hostConn struct {
	conn net.Conn
	wmu  sync.Mutex // one frame at a time
	done chan struct{}

	mu      sync.Mutex
	rid     uint64
	waiting map[uint64]chan *hostMsg
	dropped map[string]bool // sessions whose input the host dropped, until the next writeWhole
}

// dialHost connects. The callbacks run on the reader of the connection, in the order of the frames; each may be nil.
func dialHost(path string, onData func([]byte), onEvent func(*hostMsg), onClose func()) (*hostConn, error) {
	conn, err := net.DialTimeout("unix", path, hostTimeout)
	if err != nil {
		return nil, err
	}
	c := &hostConn{conn: conn, done: make(chan struct{}), waiting: map[uint64]chan *hostMsg{}, dropped: map[string]bool{}}
	go func() {
		c.read(onData, onEvent)
		_ = conn.Close()
		close(c.done)
		if onClose != nil {
			onClose()
		}
	}()
	return c, nil
}

func (c *hostConn) read(onData func([]byte), onEvent func(*hostMsg)) {
	r := bufio.NewReaderSize(c.conn, 64<<10)
	for {
		kind, p, err := readHostFrame(r)
		if err != nil {
			return
		}
		if kind == 'D' {
			if len(p) > 0 && len(p) > int(p[0]) && onData != nil {
				onData(p[1+int(p[0]):])
			}
			continue
		}
		m := new(hostMsg)
		if json.Unmarshal(p, m) != nil {
			continue
		}
		c.mu.Lock()
		w := c.waiting[m.RID]
		delete(c.waiting, m.RID)
		if w == nil && m.Op == "error" && m.ID != "" {
			c.dropped[m.ID] = true
		}
		c.mu.Unlock()
		if w != nil {
			w <- m
		} else if onEvent != nil {
			onEvent(m)
		}
	}
}

func (c *hostConn) closed() bool {
	select {
	case <-c.done:
		return true
	default:
		return false
	}
}

func (c *hostConn) close() { _ = c.conn.Close() }

// send writes one frame. A cut frame leaves the stream unusable, so an error closes the connection.
func (c *hostConn) send(frame []byte) error {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	_ = c.conn.SetWriteDeadline(time.Now().Add(hostTimeout))
	if _, err := c.conn.Write(frame); err != nil {
		c.close()
		return fmt.Errorf("PTY host: %w", err)
	}
	return nil
}

// request sends {op, rid, ...fields} and waits for the answer. An `error` answer is an error.
func (c *hostConn) request(op string, fields Msg) (*hostMsg, error) {
	w := make(chan *hostMsg, 1)
	c.mu.Lock()
	c.rid++
	rid := c.rid
	c.waiting[rid] = w
	c.mu.Unlock()
	defer func() {
		c.mu.Lock()
		delete(c.waiting, rid)
		c.mu.Unlock()
	}()
	m := Msg{"op": op, "rid": rid}
	for k, v := range fields {
		m[k] = v
	}
	b, err := encodeJSON(m)
	if err != nil {
		return nil, err
	}
	if err := c.send(hostFrame('J', b)); err != nil {
		return nil, err
	}
	timer := time.NewTimer(hostTimeout)
	defer timer.Stop()
	select {
	case r := <-w:
		if r.Op == "error" {
			return nil, errors.New(r.Error)
		}
		return r, nil
	case <-c.done:
		return nil, errHostClosed
	case <-timer.C:
		return nil, fmt.Errorf("the PTY host did not answer %s", op)
	}
}

func (c *hostConn) write(id string, b []byte) error {
	return c.send(hostFrame('D', []byte{byte(len(id))}, []byte(id), b))
}

// writeWhole is write, with an error when the program reads nothing and the queue of the host is full. The host takes its
// frames in order: the `error` event of these bytes comes before the answer to the request after them.
func (c *hostConn) writeWhole(id string, b []byte) error {
	c.mu.Lock()
	delete(c.dropped, id)
	c.mu.Unlock()
	if err := c.write(id, b); err != nil {
		return err
	}
	if _, err := c.request("hello", nil); err != nil && c.closed() {
		return err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.dropped[id] {
		return errors.New("the program does not read its input")
	}
	return nil
}

// ---- the host process

func (h *Hub) hostSocket() string { return filepath.Join(h.configDir, "ptyhost.sock") }

// hostBinary is $MTTY_PTYHOST, else the binary beside mttyd or in the mttyd folder. "": there is none.
func (h *Hub) hostBinary() string {
	list := []string{filepath.Join(h.mttydDir, "mtty-ptyhost"), filepath.Join(h.mttydDir, "prebuilt", "mtty-ptyhost")}
	if exe, err := os.Executable(); err == nil {
		list = append([]string{filepath.Join(filepath.Dir(exe), "mtty-ptyhost")}, list...)
	}
	if p := os.Getenv("MTTY_PTYHOST"); p != "" {
		list = []string{p}
	}
	for _, p := range list {
		if st, err := os.Stat(p); err == nil && st.Mode().IsRegular() && st.Mode()&0o111 != 0 {
			return p
		}
	}
	return ""
}

// hostGone is true for the error of a dial when no host listens: its programs ended with it.
func hostGone(err error) bool {
	return errors.Is(err, fs.ErrNotExist) || errors.Is(err, syscall.ECONNREFUSED)
}

// connectHost gives the shared connection, a new one when needed. start: also starts the host when none answers. An older
// host stays while programs run in it. hostMu is held.
func (pm *PTYManager) connectHost(start bool) (*hostConn, error) {
	if pm.closing.Load() {
		return nil, errHostClosed
	}
	if c := pm.host.Load(); c != nil && !c.closed() {
		return c, nil
	}
	path := pm.h.hostSocket()
	open := func() (*hostConn, *hostMsg, error) {
		c, err := dialHost(path, nil, pm.hostEvent, pm.kickHost)
		if err != nil {
			return nil, nil, err
		}
		hello, err := c.request("hello", nil)
		if err == nil && hello.Version > hostVersion {
			err = fmt.Errorf("the PTY host is newer (%d) than this mttyd (%d)", hello.Version, hostVersion)
		}
		if err != nil {
			c.close()
			return nil, nil, err
		}
		return c, hello, nil
	}
	c, hello, err := open()
	if err == nil {
		if hello.Version >= hostVersion || isTruthy(hello.Live) || !start || pm.h.hostBinary() == "" {
			pm.host.Store(c)
			return c, nil
		}
		_, _ = c.request("quit", nil)
		c.close()
		for end := time.Now().Add(2 * time.Second); pathExists(path) && time.Now().Before(end); {
			time.Sleep(20 * time.Millisecond)
		}
	} else if !hostGone(err) || !start {
		return nil, err
	}
	bin := pm.h.hostBinary()
	if bin == "" {
		return nil, errNoHost
	}
	cmd := exec.Command(bin, path)
	cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true} // it outlives mttyd
	if err := cmd.Start(); err != nil {
		return nil, err
	}
	ended := make(chan struct{})
	go func() { _ = cmd.Wait(); close(ended) }()
	for end := time.Now().Add(5 * time.Second); ; time.Sleep(20 * time.Millisecond) {
		over := false
		select {
		case <-ended: // it cannot run here, or another host has the socket
			over = true
		default:
		}
		if c, _, err = open(); err == nil {
			pm.host.Store(c)
			return c, nil
		}
		if over || time.Now().After(end) {
			return nil, fmt.Errorf("the PTY host did not start: %w", err)
		}
	}
}

// hostNow is the shared connection for a request to a session that runs in the host.
func (pm *PTYManager) hostNow() (*hostConn, error) {
	if c := pm.host.Load(); c != nil && !c.closed() {
		return c, nil
	}
	pm.hostMu.Lock()
	defer pm.hostMu.Unlock()
	return pm.connectHost(false)
}

func (pm *PTYManager) hostRequest(op string, fields Msg) (*hostMsg, error) {
	c, err := pm.hostNow()
	if err != nil {
		return nil, err
	}
	return c.request(op, fields)
}

// hostEvent takes the OSC 7501 state of a program, the busy mark of a terminal, and its desktop notifications.
func (pm *PTYManager) hostEvent(m *hostMsg) {
	if pm.closing.Load() {
		return
	}
	if m.Op == "notify" {
		pm.h.hostNotify(m)
	}
	if m.Op != "status" || m.Status == nil {
		return
	}
	if ps := pm.get(m.ID); ps != nil && ps.hosted && !ps.headless {
		pm.setBusy(ps, m.Status.State == "working")
	}
}

// ---- the sessions of the host

// kickHost makes the look at the list come at once.
func (pm *PTYManager) kickHost() {
	select {
	case pm.hostKick <- struct{}{}:
	default:
	}
}

func newHostedSession(info *SessionInfo, pid int) *ptySession {
	ps := newPTYSession(info, &exec.Cmd{Process: &os.Process{Pid: pid}})
	ps.hosted = true
	return ps
}

// hostDied is true when no host answers any more. It ends by itself only when it is told to.
func (pm *PTYManager) hostDied() bool {
	c, err := net.DialTimeout("unix", pm.h.hostSocket(), time.Second)
	if err == nil {
		_ = c.Close()
	}
	return hostGone(err) && pm.h.hostBinary() != ""
}

// addHosted makes the watcher look for the end of the program. hostMu is held.
func (pm *PTYManager) addHosted(ps *ptySession) {
	pm.hosted[ps] = true
	if pm.hostWatch {
		return
	}
	pm.hostWatch = true
	go func() {
		tick := time.NewTicker(hostLook)
		defer tick.Stop()
		for pm.lookAtHost() {
			select {
			case <-tick.C:
			case <-pm.hostKick:
			}
		}
	}()
}

// lookAtHost ends the sessions whose program is gone. False: no session is left to watch.
func (pm *PTYManager) lookAtHost() bool {
	pm.hostMu.Lock()
	defer pm.hostMu.Unlock()
	if len(pm.hosted) == 0 || pm.closing.Load() {
		pm.hostWatch = false
		return false
	}
	live := map[string]hostSession{}
	c, err := pm.connectHost(false)
	if err == nil {
		r, err := c.request("list", nil)
		if err != nil {
			return true // a host under load: its programs still run
		}
		for _, s := range r.List {
			if s.ended() {
				_, _ = c.request("forget", Msg{"id": s.ID})
			} else {
				live[s.ID] = s
			}
		}
	} else if !hostGone(err) {
		return true
	} else {
		lost := map[string]int{}
		for ps := range pm.hosted {
			lost[ps.name] = ps.gen
		}
		pm.h.hostLost(lost)
	}
	for ps := range pm.hosted {
		s := live[ps.name]
		if s.PID != ps.cmd.Process.Pid {
			delete(pm.hosted, ps)
			ps.gone.Store(true)
			ps.setExited()
			go func() {
				defer pm.h.guard("pty end")
				pm.finish(ps)
			}()
		} else if !ps.headless {
			pm.setBusy(ps, s.Status != nil && s.Status.State == "working")
		}
	}
	return true
}

// startHosted runs the program in the host. False: there is no host, and the caller runs it itself.
func (pm *PTYManager) startHosted(info *SessionInfo, cmd *exec.Cmd, cols, rows int) (*ptySession, bool, error) {
	if info.Headless && info.StatusFile == "" {
		return nil, false, nil
	}
	pm.hostMu.Lock()
	_, err := pm.connectHost(true)
	pm.hostMu.Unlock()
	if err != nil {
		if !errors.Is(err, errNoHost) {
			pm.h.logError("PTY host", err.Error()+". This session ends with mttyd.")
		}
		return nil, false, nil
	}
	if cmd.Err != nil {
		return nil, true, cmd.Err
	}
	env := cmd.Env
	if env == nil {
		env = os.Environ()
	}
	vars := make(map[string]string, len(env))
	for _, kv := range env {
		if k, v, ok := strings.Cut(kv, "="); ok && k != "" {
			vars[k] = v
		}
	}
	file, args := cmd.Path, append([]string{}, cmd.Args[1:]...)
	if info.Headless {
		if err := hostFiles(info.StatusFile); err != nil {
			return nil, true, err
		}
		if id, _ := chatIDOf(info.JSONLFile).(string); id != "" { // a resumed chat, for the next mttyd
			if err := writeMarker(info.StatusFile, id); err != nil {
				return nil, true, err
			}
		}
		f := shellQuote(info.StatusFile)
		// The shell stays: it holds the terminal, and a terminal that nobody holds is a hangup.
		script := `"$0" "$@" <>` + f + ".in >" + f + ".stream 2>" + f + ".err; exit $?"
		file, args = "/bin/sh", append([]string{"-c", script, cmd.Path}, args...)
	}
	req := Msg{"id": info.Name, "name": info.Window, "file": file, "args": args, "cwd": cmd.Dir, "env": vars, "cols": cols, "rows": rows,
		"replace": pm.get(info.Name) != nil} // another account for a chat: the old program ends when the new one is there

	spawn := func() (*ptySession, error) {
		pm.hostMu.Lock() // no look at the list between the start and the note of it here
		defer pm.hostMu.Unlock()
		c, err := pm.connectHost(true)
		if err != nil {
			return nil, err
		}
		r, err := c.request("spawn", req)
		if err != nil {
			return nil, err
		}
		ps := newHostedSession(info, r.PID)
		pm.register(info, ps)
		pm.addHosted(ps)
		return ps, nil
	}
	// A closed session of this name can still be on its way out.
	ps, err := spawn()
	for end := time.Now().Add(2 * ptyKillWait); err != nil && err.Error() == "session exists" && time.Now().Before(end); {
		time.Sleep(20 * time.Millisecond)
		ps, err = spawn()
	}
	if err == nil && info.Headless {
		if err = pm.openHostFiles(ps, info.StatusFile, false); err != nil {
			pm.Kill(info.Name)
		}
	}
	return ps, true, err
}

// adoptHosted takes over the programs that run in the host since an mttyd before this one.
func (pm *PTYManager) adoptHosted() {
	h := pm.h
	pm.hostMu.Lock()
	defer pm.hostMu.Unlock()
	c, err := pm.connectHost(false)
	if hostGone(err) {
		return
	}
	var r *hostMsg
	if err == nil {
		r, err = c.request("list", nil)
	}
	if err != nil {
		h.logError("PTY host", err.Error())
		return
	}
	known := h.harnessNames()
	for _, s := range r.List {
		if s.ended() {
			_, _ = c.request("forget", Msg{"id": s.ID})
			continue
		}
		if !nameOK(s.ID) {
			continue
		}
		window := "shell"
		for _, k := range known {
			if k == s.Name {
				window = k
			}
		}
		if s.CWD == "" {
			s.CWD = h.home
		}
		h.sessGen[s.ID]++
		info := &SessionInfo{Name: s.ID, Title: s.ID, Path: s.CWD, Window: window, Ready: true, Gen: h.sessGen[s.ID], StartedAt: h.startOf(s.ID, s.CWD, window),
			StatusFile: filepath.Join(h.cacheDir, "status", s.ID+"."+window+".json")}
		var marker struct {
			SessionID string `json:"sessionId"`
		}
		if b, err := os.ReadFile(info.StatusFile + ".headless"); err == nil {
			info.Headless = true
			if json.Unmarshal(b, &marker) == nil && resumeIDRe.MatchString(marker.SessionID) {
				info.JSONLFile = h.transcriptPath(window, s.CWD, marker.SessionID)
			}
		} else {
			info.Busy = s.Status != nil && s.Status.State == "working"
		}
		ps := newHostedSession(info, s.PID)
		ps.busy.Store(info.Busy)
		pm.register(info, ps)
		h.chat.OnSessionCreated(info)
		if info.Headless {
			h.chat.setAnswered(s.ID, readAnswered(info.StatusFile))
			if err := pm.openHostFiles(ps, info.StatusFile, true); err != nil {
				h.logError("take over "+s.ID, err.Error())
			}
		}
		pm.addHosted(ps)
		h.spawn("chat title", func() { h.nameChat(ps, true) })
	}
}

// ---- the files of a chat-only program

// writeMarker notes that a window is chat only, and the id of its chat when the program told it.
func writeMarker(statusFile, id string) error {
	m := Msg{"at": time.Now().UnixMilli()}
	if id != "" {
		m["sessionId"] = id
	}
	b, err := encodeJSON(m)
	if err != nil {
		return err
	}
	return writeAtomicFile(statusFile+".headless", b, 0o600)
}

// hostFiles makes the pipe and the empty output files of a chat-only program.
func hostFiles(statusFile string) error {
	for _, x := range []string{".in", ".stream", ".err", ".answered"} {
		_ = os.Remove(statusFile + x)
	}
	if err := writeMarker(statusFile, ""); err != nil {
		return err
	}
	if err := unix.Mkfifo(statusFile+".in", 0o600); err != nil {
		return &os.PathError{Op: "mkfifo", Path: statusFile + ".in", Err: err}
	}
	for _, x := range []string{".stream", ".err"} {
		if err := os.WriteFile(statusFile+x, nil, 0o600); err != nil {
			return err
		}
	}
	return nil
}

// openHostFiles connects a chat-only session to its program. old: the program ran before this mttyd; only the end of its
// output is read, as much as a session keeps.
func (pm *PTYManager) openHostFiles(ps *ptySession, statusFile string, old bool) error {
	// Both ways: the open never waits for the program, and a write after its end is no SIGPIPE.
	fd, err := unix.Open(statusFile+".in", unix.O_RDWR|unix.O_NONBLOCK|unix.O_CLOEXEC, 0)
	if err != nil {
		return &os.PathError{Op: "open", Path: statusFile + ".in", Err: err}
	}
	in := os.NewFile(uintptr(fd), statusFile+".in")
	var files []*os.File
	for _, x := range []string{".stream", ".err"} {
		f, err := os.OpenFile(statusFile+x, os.O_RDWR, 0)
		if err == nil && old {
			err = seekToEnd(f, x == ".stream")
		}
		if err == nil && x == ".stream" {
			ps.holes.f = f
			if old {
				pm.readOldHead(ps, f)
			}
		}
		if err != nil {
			_ = in.Close()
			for _, f := range files {
				_ = f.Close()
			}
			return err
		}
		files = append(files, f)
	}
	ps.mu.Lock()
	ps.stdin, ps.statusFile = in, statusFile
	ps.mu.Unlock()
	ps.readers.Add(2)
	for i, f := range files {
		go func() {
			defer ps.readers.Done()
			defer f.Close()
			defer pm.h.guard("headless reader")
			pm.readHeadless(ps, newFileTail(f, ps.exited), i == 0)
			if i == 0 && ps.gone.Load() { // nobody reads it again; the hourly clean removes the empty file
				_ = f.Truncate(0)
			}
		}()
	}
	go ps.writeInput(in)
	return nil
}

// readOldHead notes how much of the output is old. The part that a session keeps can lack the init event, which names the
// model and the mode, an open permission request, the queue of Claude Code and the start of the turn: they come from the
// output before it.
func (pm *PTYManager) readOldHead(ps *ptySession, f *os.File) {
	from, err := f.Seek(0, io.SeekCurrent)
	fi, serr := f.Stat()
	if err != nil || serr != nil {
		return
	}
	ps.oldBytes, ps.oldAt = fi.Size()-from, fi.ModTime()
	ps.stream.replays.Store(ps.oldBytes > 0)
	works := false
	lines := bufio.NewScanner(io.NewSectionReader(f, 0, from))
	lines.Buffer(make([]byte, 64*1024), int(from)+1)
	lines.Split(func(data []byte, _ bool) (int, []byte, error) {
		if rest := bytes.TrimLeft(data, "\x00"); len(rest) < len(data) { // freed by streamHoles
			ps.holes.at += int64(len(data) - len(rest))
			return len(data) - len(rest), nil, nil
		}
		end := bytes.IndexByte(data, '\n') + 1
		if end == 0 {
			end = len(data)
		}
		if i := bytes.IndexByte(data[:end], 0); i > 0 {
			end = i // the rest of a line whose end was freed
		} else if end == 0 || data[end-1] != '\n' {
			return 0, nil, nil
		}
		return end, data[:end], nil
	})
	for lines.Scan() {
		line := lines.Bytes()
		needed, ended := ps.stream.neededLater(line), lineType(line) == "result"
		ps.holes.note(len(line), needed, ended)
		works = !ended && (works || startsWork(line))
		if needed { // most lines are pieces of a reply: they are not parsed
			pm.noteStream(ps, line, true)
		}
	}
	if err := lines.Err(); err != nil {
		pm.h.logError("old output of "+ps.name, err.Error())
	}
	ps.holes.at = from
	if works {
		pm.noteStream(ps, []byte(`{"type":"assistant"}`), true)
	}
	pm.publishBusy(ps)
}

// startsWork is true for a line that only a running turn writes.
func startsWork(line []byte) bool {
	typ := lineType(line)
	return typ == "stream_event" || (typ == "assistant" && !bytes.Contains(line, []byte(`"parent_tool_use_id":"`)))
}

// System lines of Claude Code that feed takes nothing from.
var (
	thinkingTokens = []byte(`{"type":"system","subtype":"thinking_tokens"`)
	taskProgress   = []byte(`{"type":"system","subtype":"task_progress"`)
)

// neededLater is true for a line that the next mttyd reads also when it is not in the end of the output. Ask before feed.
func (s *streamState) neededLater(line []byte) bool {
	switch typ := lineType(line); {
	case typ == "stream_event", bytes.HasPrefix(line, thinkingTokens), bytes.HasPrefix(line, taskProgress): // half of the system lines
		return false
	case typ == "result", typ == "system", typ == "command_lifecycle", strings.HasPrefix(typ, "control_"):
		return true
	case typ == "user":
		s.mu.Lock()
		asks := len(s.asks) > 0
		s.mu.Unlock()
		return asks || namesJob(line)
	}
	return namesJob(line)
}

// namesJob is true for a line that starts or ends a scheduled job.
func namesJob(line []byte) bool {
	return bytes.Contains(line, []byte(`"humanSchedule"`)) || bytes.Contains(line, []byte(`"CronDelete"`)) || bytes.Contains(line, []byte(`"KillShell"`))
}

const holeBlock = 4096

// streamHoles gives the disk space of old output back while the program goes on writing: it makes holes in the file where the
// lines are that no mttyd reads again. Size and offsets stay. The other lines, the last turn and the last ptyBufCap bytes stay
// whole, so a stop between any two holes changes nothing, and a start needs no state of its own. Only the reader uses it.
type streamHoles struct {
	f       *os.File   // nil: none to make
	at      int64      // the end of the output so far
	runs    [][2]int64 // the lines that can go, as ranges
	turnEnd int64      // the end of the last result
}

// note takes the next line. free: how far the output can be freed when this line ended a turn, for the call of free.
func (h *streamHoles) note(size int, needed, ended bool) (free int64) {
	from := h.at
	h.at += int64(size)
	if ended {
		free = min(h.turnEnd, h.at-ptyBufCap)
		h.turnEnd = h.at
	}
	if needed || h.f == nil {
		return free
	}
	n := len(h.runs)
	if n > 0 && h.runs[n-1][1] == from {
		h.runs[n-1][1] = h.at
		return free
	}
	if n > 0 {
		if lo, hi := wholeBlocks(h.runs[n-1]); lo >= hi { // too small for a hole
			h.runs = h.runs[:n-1]
		}
	}
	h.runs = append(h.runs, [2]int64{from, h.at})
	return free
}

func wholeBlocks(r [2]int64) (lo, hi int64) {
	return (r[0] + holeBlock - 1) / holeBlock * holeBlock, r[1] / holeBlock * holeBlock
}

// free makes the holes before the offset end.
func (h *streamHoles) free(end int64) error {
	for h.f != nil && len(h.runs) > 0 && h.runs[0][0] < end {
		r := &h.runs[0]
		lo, hi := wholeBlocks([2]int64{r[0], min(r[1], end)})
		if lo < hi {
			err := unix.Fallocate(int(h.f.Fd()), unix.FALLOC_FL_PUNCH_HOLE|unix.FALLOC_FL_KEEP_SIZE, lo, hi-lo)
			if errors.Is(err, unix.EINTR) {
				return nil // at the end of the next turn
			}
			if err != nil { // this file system has no holes: the file only grows
				h.f, h.runs = nil, nil
				return err
			}
		}
		if r[1] > end {
			r[0] = max(r[0], hi)
			return nil
		}
		h.runs = h.runs[1:]
	}
	return nil
}

// seekToEnd goes to the first whole line of the last ptyBufCap bytes, or to the end.
func seekToEnd(f *os.File, tail bool) error {
	size, err := f.Seek(0, io.SeekEnd)
	if err != nil || !tail {
		return err
	}
	if size <= ptyBufCap {
		_, err = f.Seek(0, io.SeekStart)
		return err
	}
	b := make([]byte, ptyBufCap)
	n, err := f.ReadAt(b, size-ptyBufCap)
	if err != nil && err != io.EOF {
		return err
	}
	_, err = f.Seek(size-ptyBufCap+int64(bytes.IndexByte(b[:n], '\n')+1), io.SeekStart)
	return err
}

// fileTail reads a file that grows. It ends after the program did, with all output read.
type fileTail struct {
	f, notify *os.File // notify: inotify; nil when the system has none
	exited    <-chan struct{}
}

func newFileTail(f *os.File, exited <-chan struct{}) *fileTail {
	t := &fileTail{f: f, exited: exited}
	fd, err := unix.InotifyInit1(unix.IN_CLOEXEC | unix.IN_NONBLOCK)
	if err != nil {
		return t
	}
	if _, err := unix.InotifyAddWatch(fd, f.Name(), unix.IN_MODIFY); err != nil {
		_ = unix.Close(fd)
		return t
	}
	t.notify = os.NewFile(uintptr(fd), "inotify")
	go func() { <-exited; _ = t.notify.Close() }() // ends the wait
	return t
}

func (t *fileTail) Read(p []byte) (int, error) {
	for ended := false; ; {
		if n, err := t.f.Read(p); n > 0 || (err != nil && err != io.EOF) {
			return n, err
		}
		if ended {
			return 0, io.EOF
		}
		if at, err := t.f.Seek(0, io.SeekCurrent); err == nil { // it was cut: what comes now starts at 0
			if fi, err := t.f.Stat(); err == nil && fi.Size() < at {
				_, _ = t.f.Seek(0, io.SeekStart)
				continue
			}
		}
		wait := 200 * time.Millisecond
		if t.notify != nil {
			var b [4096]byte
			_ = t.notify.SetReadDeadline(time.Now().Add(5 * time.Second)) // an event can be missed
			if _, err := t.notify.Read(b[:]); err == nil || errors.Is(err, os.ErrDeadlineExceeded) {
				wait = 0
			}
		}
		select {
		case <-t.exited:
			ended = true
		case <-time.After(wait):
		}
	}
}

// keepAnswered notes an answer to a permission request: after a restart the card must not come again.
func (ps *ptySession) keepAnswered(line []byte) {
	var v struct {
		Response struct {
			ID string `json:"request_id"`
		} `json:"response"`
	}
	ps.mu.Lock()
	file := ps.statusFile
	ps.mu.Unlock()
	if file == "" || json.Unmarshal(line, &v) != nil || v.Response.ID == "" {
		return
	}
	f, err := os.OpenFile(file+".answered", os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return
	}
	defer f.Close()
	_, _ = f.WriteString(strconv.Quote(v.Response.ID) + "\n")
}

func readAnswered(statusFile string) map[string]bool {
	b, _ := os.ReadFile(statusFile + ".answered")
	ids := map[string]bool{}
	for _, l := range strings.Split(string(b), "\n") {
		if id, err := strconv.Unquote(l); err == nil {
			ids[id] = true
		}
	}
	return ids
}

func (cm *ChatManager) setAnswered(session string, ids map[string]bool) {
	cm.mu.Lock()
	defer cm.mu.Unlock()
	cm.answered[session] = ids
}

// ---- views of a terminal

// hostView is one link that shows a terminal of the host. The fields are under the mu of the session.
type hostView struct {
	conn  *hostConn
	first []byte // goes out with the first bytes
}

// openView shows the terminal on a link: the snapshot of the host, then the output. again: the link has an old state on
// its terminal, and the size of the session stays.
func (pm *PTYManager) openView(ps *ptySession, c *Client, again bool) error {
	v := &hostView{}
	if again {
		v.first = []byte("\x1bc")
	}
	send := func(b []byte) {
		ps.mu.Lock()
		defer ps.mu.Unlock()
		if ps.views[c] != v {
			return
		}
		// One frame: a snapshot can be larger than the queue of a link, which takes one such frame when it is empty.
		if v.first != nil {
			b, v.first = append(v.first, b...), nil
		}
		if len(b) > 0 {
			_ = c.SendBinary(b)
		}
	}
	drop := func() bool {
		ps.mu.Lock()
		defer ps.mu.Unlock()
		if ps.views[c] != v {
			return false
		}
		delete(ps.views, c)
		return ps.attached[c]
	}
	conn, err := dialHost(pm.h.hostSocket(), send, func(m *hostMsg) {
		if m.Op == "exit" { // all output came before it
			drop()
			pm.kickHost()
		}
	}, func() {
		if drop() { // the host cut a view that was too slow, or it is gone
			pm.kickHost()
			c.loseTerm()
		}
	})
	if err != nil {
		return err
	}
	if !again {
		pm.sizeView(ps, c) // before the snapshot, so a full-screen program draws for this size
	}
	ps.mu.Lock()
	if ps.closed || !ps.attached[c] {
		ps.mu.Unlock()
		conn.close()
		return errors.New("the view closed")
	}
	v.conn = conn
	old := ps.views[c]
	ps.views[c] = v
	ps.mu.Unlock()
	if old != nil {
		old.conn.close()
	}
	if _, err := conn.request("attach", Msg{"id": ps.name}); err != nil {
		drop()
		conn.close()
		return err
	}
	send(nil) // an empty terminal has no snapshot
	return nil
}

// sizeView gives the session the size of the view of this link.
func (pm *PTYManager) sizeView(ps *ptySession, c *Client) {
	ps.mu.Lock()
	size, ok := ps.size[c]
	ps.mu.Unlock()
	if ok {
		_, _ = pm.hostRequest("resize", Msg{"id": ps.name, "cols": size[0], "rows": size[1]})
	}
}

// resyncView gives a link that lost output a new snapshot. It runs on the writer of the link, whose queue is empty.
func (pm *PTYManager) resyncView(ps *ptySession, c *Client) {
	ps.mu.Lock()
	v := ps.views[c]
	delete(ps.views, c)
	shown := ps.attached[c]
	ps.mu.Unlock()
	if v != nil {
		v.conn.close()
	}
	c.resetTerm()
	if !shown {
		return
	}
	if err := pm.openView(ps, c, true); err != nil {
		pm.kickHost()
		time.AfterFunc(time.Second, func() {
			ps.mu.Lock()
			retry := ps.attached[c] && ps.views[c] == nil && !ps.closed
			ps.mu.Unlock()
			if retry {
				c.loseTerm()
			}
		})
	}
}

// ---- the screen as data

const hostScreenMax = 10000

func (pm *PTYManager) hostScreenText(name string, history int) (string, error) {
	r, err := pm.hostRequest("screen", Msg{"id": name, "from": -history, "joined": true})
	if err != nil {
		return "", err
	}
	return strings.TrimRight(strings.Join(r.Lines, "\n"), " \n"), nil
}

// Screen is the `screen` message of a terminal in the host: size, cursor, title and the styled lines, with up to history
// lines above the screen. nil: the session is not in the host, or has no screen.
func (pm *PTYManager) Screen(name string, history int) (Msg, error) {
	ps := pm.get(name)
	if ps == nil || !ps.hosted || ps.headless {
		return nil, nil
	}
	history = min(max(history, 0), hostScreenMax)
	r, err := pm.hostRequest("screen", Msg{"id": name, "from": -history, "styled": true})
	if err != nil {
		return nil, err
	}
	lines := []Msg{}
	for _, runs := range parseStyled(r.Lines) {
		var text strings.Builder
		for _, x := range runs {
			text.WriteString(x.Text)
		}
		lines = append(lines, Msg{"text": strings.TrimRight(text.String(), " "), "runs": runs})
	}
	return Msg{"t": "screen", "session": name, "cols": r.Cols, "rows": r.Rows, "history": min(history, r.History), "cursor": r.Cursor,
		"alternate": r.Alternate, "copyMode": false, "command": "", "title": r.Title, "lines": lines}, nil
}

// styledRun is text in one style. A color is a palette number or "#rrggbb".
type styledRun struct {
	Text string `json:"text"`
	runStyle
}

type runStyle struct {
	Bold           bool   `json:"bold,omitempty"`
	Dim            bool   `json:"dim,omitempty"`
	Italic         bool   `json:"italic,omitempty"`
	Blink          bool   `json:"blink,omitempty"`
	Inverse        bool   `json:"inverse,omitempty"`
	Hidden         bool   `json:"hidden,omitempty"`
	Strike         bool   `json:"strike,omitempty"`
	Overline       bool   `json:"overline,omitempty"`
	Underline      string `json:"underline,omitempty"`
	Fg             any    `json:"fg,omitempty"`
	Bg             any    `json:"bg,omitempty"`
	UnderlineColor any    `json:"underlineColor,omitempty"`
	Link           string `json:"link,omitempty"`
}

// parseStyled turns lines with SGR codes and OSC 8 links into runs. The style carries over from one line to the next.
func parseStyled(lines []string) [][]styledRun {
	rows := make([][]styledRun, 0, len(lines))
	var st runStyle
	for _, line := range lines {
		runs := []styledRun{}
		add := func(s string) {
			if n := len(runs); s != "" && n > 0 && runs[n-1].runStyle == st {
				runs[n-1].Text += s
			} else if s != "" {
				runs = append(runs, styledRun{s, st})
			}
		}
		for line != "" {
			i := strings.IndexByte(line, 0x1b)
			if i < 0 {
				add(line)
				break
			}
			add(line[:i])
			line = line[i+1:]
			switch {
			case strings.HasPrefix(line, "["):
				line = line[1:]
				end := strings.IndexFunc(line, func(r rune) bool { return r >= 0x40 && r <= 0x7e })
				if end < 0 {
					line = ""
					break
				}
				switch body := line[:end]; line[end] {
				case 'm':
					st.sgr(body)
				case 'C': // the host writes a gap of empty cells as a cursor move
					n, err := strconv.Atoi(body)
					if err != nil {
						n = 1
					}
					add(strings.Repeat(" ", min(max(n, 1), 1000)))
				}
				line = line[end+1:]
			case strings.HasPrefix(line, "]"):
				body, rest := line[1:], ""
				if end := strings.IndexAny(body, "\x07\x1b"); end >= 0 {
					rest = strings.TrimPrefix(body[end+1:], "\\")
					body = body[:end]
				}
				if link, ok := strings.CutPrefix(body, "8;"); ok {
					_, st.Link, _ = strings.Cut(link, ";")
				}
				line = rest
			default: // any intermediates, then the final character
				line = strings.TrimLeftFunc(line, func(r rune) bool { return r >= 0x20 && r <= 0x2f })
				_, n := utf8.DecodeRuneInString(line)
				line = line[n:]
			}
		}
		rows = append(rows, runs)
	}
	return rows
}

// sgr applies the parameters of a CSI m. A ':' joins the parts of one parameter ("38:2::255:0:0", "4:3").
func (s *runStyle) sgr(body string) {
	num := func(x string) int {
		if n, err := strconv.Atoi(x); err == nil {
			return n
		}
		return -1
	}
	rgb := func(r, g, b int) any {
		c := func(n int) int { return min(max(n, 0), 255) }
		return fmt.Sprintf("#%02x%02x%02x", c(r), c(g), c(b))
	}
	list := strings.Split(body, ";")
	for i := 0; i < len(list); i++ {
		var sub []int
		for _, x := range strings.Split(list[i], ":") {
			sub = append(sub, num(x))
		}
		// An extended color. Its parts are in this parameter, or in the next ones.
		color := func(to *any) {
			at := func(k int) int {
				if i+k < len(list) {
					return num(list[i+k])
				}
				return -1
			}
			switch n := len(sub); {
			case n >= 3 && sub[1] == 5:
				*to = sub[2]
			case n >= 6 && sub[1] == 2:
				*to = rgb(sub[3], sub[4], sub[5])
			case n == 5 && sub[1] == 2:
				*to = rgb(sub[2], sub[3], sub[4])
			case n == 1 && at(1) == 5:
				*to = at(2)
				i += 2
			case n == 1 && at(1) == 2:
				*to = rgb(at(2), at(3), at(4))
				i += 4
			}
		}
		switch code := max(sub[0], 0); {
		case code == 0:
			*s = runStyle{}
		case code == 1:
			s.Bold = true
		case code == 2:
			s.Dim = true
		case code == 3:
			s.Italic = true
		case code == 4:
			s.Underline = "single"
			if names := []string{"", "single", "double", "curly", "dotted", "dashed"}; len(sub) > 1 && sub[1] >= 0 && sub[1] < len(names) {
				s.Underline = names[sub[1]]
			}
		case code == 5 || code == 6:
			s.Blink = true
		case code == 7:
			s.Inverse = true
		case code == 8:
			s.Hidden = true
		case code == 9:
			s.Strike = true
		case code == 21:
			s.Underline = "double"
		case code == 22:
			s.Bold, s.Dim = false, false
		case code == 23:
			s.Italic = false
		case code == 24:
			s.Underline = ""
		case code == 25:
			s.Blink = false
		case code == 27:
			s.Inverse = false
		case code == 28:
			s.Hidden = false
		case code == 29:
			s.Strike = false
		case code >= 30 && code <= 37:
			s.Fg = code - 30
		case code == 38:
			color(&s.Fg)
		case code == 39:
			s.Fg = nil
		case code >= 40 && code <= 47:
			s.Bg = code - 40
		case code == 48:
			color(&s.Bg)
		case code == 49:
			s.Bg = nil
		case code == 53:
			s.Overline = true
		case code == 55:
			s.Overline = false
		case code == 58:
			color(&s.UnderlineColor)
		case code == 59:
			s.UnderlineColor = nil
		case code >= 90 && code <= 97:
			s.Fg = code - 90 + 8
		case code >= 100 && code <= 107:
			s.Bg = code - 100 + 8
		}
	}
}
