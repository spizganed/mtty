package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

const (
	ptyBufCap = 256 * 1024
	// Input that a program did not read yet. Far above a paste: only a program that does not read fills it.
	ptyInputMax = 4 << 20
	// How long the output of an ended program may still come (a child of it can hold the terminal open).
	ptyDrainWait = 500 * time.Millisecond
	ptyKillWait  = 2 * time.Second
	pasteRest    = 60 * time.Millisecond // between a paste and its Return
)

var (
	ansiOSCRe = regexp.MustCompile(`\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)`)
	ansiCSIRe = regexp.MustCompile(`\x1b\[[0-?]*[ -/]*[@-~]`)
	ansiEscRe = regexp.MustCompile(`\x1b[@-Z\\-_]`)
	// Questions to the terminal: device attributes, status and cursor position, version, mode, and the colors. In a
	// replay the app would answer them again, and the program would read the answer as keys.
	ansiQueryRe = regexp.MustCompile(`\x1b\[[>=?]?[0-9;]*[cn]|\x1b\[>[0-9]*q|\x1b\[\??[0-9;]*\$p|\x1b\](?:4;[0-9]+|1[0-9]);\?(?:\x07|\x1b\\)`)

	osc7501 = []byte("\x1b]7501;")

	toolCallMark = []byte(`"type":"tool_use"`)
)

// ringBuf keeps the last ptyBufCap bytes. It grows with its content and never moves old bytes.
type ringBuf struct {
	b   []byte
	pos int // the oldest byte when full
}

func (r *ringBuf) full() bool { return len(r.b) == ptyBufCap }

func (r *ringBuf) Write(p []byte) {
	if len(p) >= ptyBufCap {
		r.grow(ptyBufCap)
		r.b = r.b[:ptyBufCap]
		copy(r.b, p[len(p)-ptyBufCap:])
		r.pos = 0
		return
	}
	if room := ptyBufCap - len(r.b); room > 0 {
		n := min(room, len(p))
		r.grow(len(r.b) + n)
		r.b = append(r.b, p[:n]...)
		p = p[n:]
	}
	for len(p) > 0 {
		n := copy(r.b[r.pos:], p)
		p = p[n:]
		r.pos = (r.pos + n) % ptyBufCap
	}
}

func (r *ringBuf) grow(n int) {
	if n <= cap(r.b) {
		return
	}
	b := make([]byte, len(r.b), min(max(n, 2*cap(r.b), 4096), ptyBufCap))
	copy(b, r.b)
	r.b = b
}

// Bytes is a copy, oldest byte first. When bytes were lost it starts after a line end, not inside an escape sequence.
func (r *ringBuf) Bytes() []byte {
	out := make([]byte, 0, len(r.b))
	out = append(out, r.b[r.pos:]...)
	out = append(out, r.b[:r.pos]...)
	if r.full() {
		if i := bytes.IndexByte(out, '\n'); i >= 0 && i < len(out)/2 {
			out = out[i+1:]
		}
	}
	return out
}

type ptySession struct {
	name     string
	path     string
	gen      int
	window   string
	headless bool
	hosted   bool      // the program runs in the PTY host
	cmd      *exec.Cmd // hosted: only the Process with its pid
	started  time.Time
	busy     atomic.Bool  // the busy mark that the links know
	calls    atomic.Int64 // the output with a tool call so far
	stream   streamState  // chat only: what its output says
	titling  atomic.Bool  // watchTitle looks for the title of the chat
	// The bytes of the output that an mttyd before this one had, and when they were written. Set before the read.
	oldBytes int64
	oldAt    time.Time
	holes    streamHoles // hosted and chat only
	gone     atomic.Bool // hosted: the program ended, and not only this mttyd. Set before exited closes

	mu       sync.Mutex
	ptmx     *os.File // nil for headless, and after the end
	stdin    io.WriteCloser
	buf      ringBuf
	oscCarry []byte
	attached map[*Client]bool
	closed   bool
	// Hosted: the views and their sizes, and the status file of a chat-only program.
	views      map[*Client]*hostView
	size       map[*Client][2]int
	statusFile string

	pasteMu sync.Mutex // a paste and its Return are two writes

	inMu   sync.Mutex
	in     [][]byte
	inSize int
	inWake chan struct{}

	readers   sync.WaitGroup
	firstOnce sync.Once
	first     chan struct{} // closed at the first output
	exitOnce  sync.Once
	exited    chan struct{} // closed when the program is gone, or stays in the host when mttyd ends
}

func newPTYSession(info *SessionInfo, cmd *exec.Cmd) *ptySession {
	return &ptySession{
		name: info.Name, path: info.Path, window: info.Window, gen: info.Gen, headless: info.Headless, cmd: cmd, started: time.Now(),
		attached: make(map[*Client]bool),
		views:    make(map[*Client]*hostView),
		size:     make(map[*Client][2]int),
		inWake:   make(chan struct{}, 1),
		first:    make(chan struct{}),
		exited:   make(chan struct{}),
	}
}

func (ps *ptySession) setExited() { ps.exitOnce.Do(func() { close(ps.exited) }) }

// enqueueInput adds input for the program. It never waits: false when the program reads nothing and the queue is full.
func (ps *ptySession) enqueueInput(data []byte) bool {
	select {
	case <-ps.exited:
		return false
	default:
	}
	ps.inMu.Lock()
	if ps.inSize+len(data) > ptyInputMax {
		ps.inMu.Unlock()
		return false
	}
	ps.in = append(ps.in, data)
	ps.inSize += len(data)
	ps.inMu.Unlock()
	select {
	case ps.inWake <- struct{}{}:
	default:
	}
	return true
}

// writeInput is the only writer of the program's input, so messages of two links do not mix.
func (ps *ptySession) writeInput(w io.Writer) {
	for {
		ps.inMu.Lock()
		batch := ps.in
		ps.in = nil
		ps.inMu.Unlock()
		for _, b := range batch {
			if _, err := w.Write(b); err != nil {
				return
			}
			ps.inMu.Lock()
			ps.inSize -= len(b)
			ps.inMu.Unlock()
		}
		if len(batch) > 0 {
			continue
		}
		select {
		case <-ps.inWake:
		case <-ps.exited:
			return
		}
	}
}

// closeFiles ends the reader and the writer. Under no lock.
func (ps *ptySession) closeFiles() {
	ps.mu.Lock()
	ptmx, stdin := ps.ptmx, ps.stdin
	ps.ptmx, ps.stdin = nil, nil
	ps.mu.Unlock()
	if ptmx != nil {
		_ = ptmx.Close()
	}
	if stdin != nil && stdin != io.WriteCloser(ptmx) {
		_ = stdin.Close()
	}
}

// signal reaches the whole group: the program leads its own session.
func (ps *ptySession) signal(sig syscall.Signal) {
	select {
	case <-ps.exited: // reaped: the pid can be of another process now
	default:
		if pid := ps.cmd.Process.Pid; pid > 1 {
			_ = syscall.Kill(-pid, sig)
		}
	}
}

type PTYManager struct {
	h        *Hub
	mu       sync.RWMutex
	sessions map[string]*ptySession

	// The PTY host. hostMu is held over each start and each look at the list, so a look never misses a new session.
	hostMu    sync.Mutex
	host      atomic.Pointer[hostConn]
	hosted    map[*ptySession]bool // the sessions whose end the watcher waits for
	hostWatch bool
	hostKick  chan struct{}
	closing   atomic.Bool
}

func NewPTYManager(h *Hub) *PTYManager {
	return &PTYManager{
		h:        h,
		sessions: make(map[string]*ptySession),
		hosted:   make(map[*ptySession]bool),
		hostKick: make(chan struct{}, 1),
	}
}

func (pm *PTYManager) get(name string) *ptySession {
	pm.mu.RLock()
	ps := pm.sessions[name]
	pm.mu.RUnlock()
	return ps
}

// ioctl runs fn with the descriptor. File.Fd would make the file blocking: then Close does not end a Read, and the
// reader, its thread and the terminal leak while a child of the program holds the other end.
func ioctl(f *os.File, fn func(fd int) error) error {
	rc, err := f.SyscallConn()
	if err != nil {
		return err
	}
	var ferr error
	if err := rc.Control(func(fd uintptr) { ferr = fn(int(fd)) }); err != nil {
		return err
	}
	return ferr
}

func openPTY() (master *os.File, slave *os.File, err error) {
	fd, err := unix.Open("/dev/ptmx", unix.O_RDWR|unix.O_NOCTTY|unix.O_CLOEXEC|unix.O_NONBLOCK, 0)
	if err != nil {
		return nil, nil, &os.PathError{Op: "open", Path: "/dev/ptmx", Err: err}
	}
	master = os.NewFile(uintptr(fd), "/dev/ptmx")
	var n int
	err = ioctl(master, func(fd int) error {
		var err error
		if n, err = unix.IoctlGetInt(fd, unix.TIOCGPTN); err != nil {
			return err
		}
		return unix.IoctlSetPointerInt(fd, unix.TIOCSPTLCK, 0)
	})
	if err != nil {
		_ = master.Close()
		return nil, nil, err
	}
	// Opened by hand: os.OpenFile sets O_NONBLOCK, and the program would share it.
	path := fmt.Sprintf("/dev/pts/%d", n)
	sfd, err := unix.Open(path, unix.O_RDWR|unix.O_NOCTTY|unix.O_CLOEXEC, 0)
	if err != nil {
		_ = master.Close()
		return nil, nil, &os.PathError{Op: "open", Path: path, Err: err}
	}
	return master, os.NewFile(uintptr(sfd), path), nil
}

func setWinsize(f *os.File, cols, rows int) error {
	if f == nil || cols <= 0 || rows <= 0 {
		return nil
	}
	ws := &unix.Winsize{Row: uint16(min(rows, 0xffff)), Col: uint16(min(cols, 0xffff))}
	return ioctl(f, func(fd int) error { return unix.IoctlSetWinsize(fd, unix.TIOCSWINSZ, ws) })
}

// register makes the session known before its program starts to talk. The program of an older session with this name ends.
func (pm *PTYManager) register(info *SessionInfo, ps *ptySession) {
	ps.stream.sizes = ceReadJSONMap(pm.h.contextSizesFile())
	pm.h.restoreChatState(info, ps)
	pm.mu.Lock()
	old := pm.sessions[info.Name]
	pm.sessions[info.Name] = ps
	pm.mu.Unlock()
	if old != nil {
		pm.end(old)
	}
	pm.h.mu.Lock()
	if cur := pm.h.sessions[info.Name]; cur == nil || cur.Gen != info.Gen {
		pm.h.sessions[info.Name] = info
	}
	pm.h.mu.Unlock()
}

func (pm *PTYManager) StartPTY(info *SessionInfo, cmd *exec.Cmd, cols, rows int, initialText string) error {
	if cols <= 0 {
		cols = 80
	}
	if rows <= 0 {
		rows = 24
	}
	if ps, ok, err := pm.startHosted(info, cmd, cols, rows); ok {
		if err == nil && initialText != "" {
			go pm.typeFirst(ps, initialText)
		}
		return err
	}
	master, slave, err := openPTY()
	if err != nil {
		return err
	}
	_ = setWinsize(master, cols, rows)

	cmd.Stdin = slave
	cmd.Stdout = slave
	cmd.Stderr = slave
	cmd.SysProcAttr = &syscall.SysProcAttr{
		Setsid:  true,
		Setctty: true,
		Ctty:    0,
	}
	err = cmd.Start()
	_ = slave.Close()
	if err != nil {
		_ = master.Close()
		return err
	}

	ps := newPTYSession(info, cmd)
	ps.ptmx = master
	ps.stdin = master
	pm.register(info, ps)

	ps.readers.Add(1)
	go func() {
		defer ps.readers.Done()
		defer pm.h.guard("pty reader")
		pm.readPTY(ps, master)
	}()
	go ps.writeInput(master)
	go pm.waitProcess(ps)

	if initialText != "" {
		go pm.typeFirst(ps, initialText)
	}
	return nil
}

// typeFirst types the first message. The first output shows that the program runs; a short rest lets it set up its input.
func (pm *PTYManager) typeFirst(ps *ptySession, text string) {
	var look <-chan time.Time
	if ps.hosted { // no view, no output: look at the screen
		tick := time.NewTicker(100 * time.Millisecond)
		defer tick.Stop()
		look = tick.C
	}
	limit := time.After(10 * time.Second)
	for waits := true; waits; {
		select {
		case <-look:
			s, err := pm.hostScreenText(ps.name, 0)
			waits = err != nil || strings.TrimSpace(s) == ""
		case <-ps.first:
			waits = false
		case <-limit:
			waits = false
		case <-ps.exited:
			return
		}
	}
	time.Sleep(350 * time.Millisecond)
	if ps.window == "shell" {
		pm.write(ps, []byte(text+"\r"), true)
	} else {
		pm.paste(ps, text)
	}
}

// paste types a message into an agent in a terminal as one bracketed paste: its line breaks do not send it. The Return must
// come in a later read: OpenCode took one in the same read as a part of the paste.
func (pm *PTYManager) paste(ps *ptySession, text string) bool {
	ps.pasteMu.Lock()
	defer ps.pasteMu.Unlock()
	if text = strings.ReplaceAll(text, "\x1b[201~", ""); text != "" { // the text cannot end the paste itself
		if !pm.write(ps, []byte("\x1b[200~"+text+"\x1b[201~"), true) {
			return false
		}
		time.Sleep(pasteRest)
	}
	return pm.write(ps, []byte("\r"), true)
}

// firstInput gives a chat-only program its first message.
func (pm *PTYManager) firstInput(ps *ptySession, input string) {
	if input == "" {
		return
	}
	if ps.window != "shell" {
		pm.markSent(ps)
	}
	ps.enqueueInput([]byte(input))
}

// StartHeadless runs a program on pipes. initialInput goes to it as it is: the pipe holds it until the program reads.
func (pm *PTYManager) StartHeadless(info *SessionInfo, cmd *exec.Cmd, initialInput string) error {
	if ps, ok, err := pm.startHosted(info, cmd, 80, 24); ok {
		if err == nil {
			pm.firstInput(ps, initialInput)
		}
		return err
	}
	// Own pipes: Wait closes the ones of StdoutPipe at the exit, also with output still in them.
	var files []*os.File
	closeAll := func() {
		for _, f := range files {
			_ = f.Close()
		}
	}
	pipe := func() (r, w *os.File, err error) {
		if r, w, err = os.Pipe(); err == nil {
			files = append(files, r, w)
		}
		return r, w, err
	}
	inR, inW, err1 := pipe()
	outR, outW, err2 := pipe()
	errR, errW, err3 := pipe()
	if err := errors.Join(err1, err2, err3); err != nil {
		closeAll()
		return err
	}
	cmd.Stdin, cmd.Stdout, cmd.Stderr = inR, outW, errW
	cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
	if err := cmd.Start(); err != nil {
		closeAll()
		return err
	}
	_ = inR.Close()
	_ = outW.Close()
	_ = errW.Close()

	ps := newPTYSession(info, cmd)
	ps.stdin = inW
	pm.register(info, ps)

	ps.readers.Add(2)
	read := func(r *os.File, stdout bool) {
		defer ps.readers.Done()
		defer r.Close()
		defer pm.h.guard("headless reader")
		stop := make(chan struct{})
		defer close(stop)
		go func() { // the pipe has no other owner: this ends a read that a left-over child would hold for ever
			select {
			case <-ps.exited:
				select {
				case <-stop:
				case <-time.After(ptyDrainWait):
					_ = r.SetReadDeadline(time.Now())
				}
			case <-stop:
			}
		}()
		pm.readHeadless(ps, r, stdout)
	}
	go read(outR, true)
	go read(errR, false)
	go ps.writeInput(inW)
	go pm.waitProcess(ps)

	pm.firstInput(ps, initialInput)
	return nil
}

func (pm *PTYManager) readPTY(ps *ptySession, ptmx *os.File) {
	tmp := make([]byte, 32*1024)
	for {
		n, err := ptmx.Read(tmp)
		if n > 0 {
			pm.handleOutput(ps, tmp[:n], true)
		}
		if err != nil {
			return
		}
	}
}

// readHeadless reads lines of any length: a reader that stops at a long line would block the program for ever.
func (pm *PTYManager) readHeadless(ps *ptySession, r io.Reader, stdout bool) {
	br := bufio.NewReaderSize(r, 64*1024)
	var long []byte // the start of a line that is longer than the buffer
	fresh, inited := true, false
	var seen int64
	old := stdout && ps.oldBytes > 0
	for {
		var free int64
		part, err := br.ReadSlice('\n')
		cut := err == bufio.ErrBufferFull
		if len(part) > 0 {
			if stdout && bytes.Contains(part, toolCallMark) {
				ps.calls.Add(1)
			}
			if stdout {
				if cut || !fresh {
					long = append(long, part...)
				}
				if !cut {
					line := part
					if !fresh {
						line = long
					}
					if ps.holes.f != nil {
						free = ps.holes.note(len(line), ps.stream.neededLater(line), lineType(line) == "result")
					}
					inited = inited || pm.noteInit(ps, line)
					row, end := pm.noteStream(ps, line, old)
					pm.publishBusy(ps)
					if row && !old {
						pm.h.keepMode(ps)
						pm.h.BroadcastSessions()
					}
					if end != nil && !old {
						pm.streamEnded(ps, end)
					}
					if row && !old && lineType(line) == "control_request" {
						pm.streamAsks(ps)
					}
					long = nil
				}
			}
			pm.handleOutput(ps, part, stdout)
			if free > 0 && !old { // never for old output: its file time says when it was written
				if err := ps.holes.free(free); err != nil {
					pm.h.logError("old output of "+ps.name, err.Error())
				}
			}
			fresh = !cut
			if seen += int64(len(part)); old && seen >= ps.oldBytes {
				old = false
				ps.stream.replays.Store(false)
				if ps.stream.busyTurn() > 0 {
					pm.h.noteSteps(ps, stepNote{kind: turnBegan, at: time.Now()})
				}
				pm.h.BroadcastSessions()
			}
		}
		if err != nil && !cut {
			return
		}
	}
}

// noteStream reads a line of the output into the state of the chat. old: an mttyd before this one had it.
func (pm *PTYManager) noteStream(ps *ptySession, line []byte, old bool) (row bool, end *streamEnd) {
	if ps.window == "shell" {
		return false, nil
	}
	at := time.Now()
	if old {
		at = ps.oldAt
	}
	ps.stream.replays.Store(old)
	row, end = ps.stream.feed(line, at)
	notes := ps.stream.takeNotes()
	if !old {
		pm.h.noteSteps(ps, notes...)
		pm.lookAtSteps(ps)
	}
	return row, end
}

// lineType is the type of a line of stream-json. It is the first key of all lines but the result of Claude Code.
func lineType(line []byte) string {
	rest, ok := bytes.CutPrefix(line, []byte(`{"type":"`))
	if !ok {
		var e struct {
			Type string `json:"type"`
		}
		_ = json.Unmarshal(line, &e)
		return e.Type
	}
	kind, _, _ := bytes.Cut(rest[:min(len(rest), 32)], []byte(`"`))
	return string(kind)
}

// publishBusy tells the links the busy mark of the stream of a chat.
func (pm *PTYManager) publishBusy(ps *ptySession) {
	if ps.window != "shell" {
		pm.setBusy(ps, ps.stream.busyTurn() > 0)
		pm.h.chat.wake(ps.name)
	}
}

// markSent notes that a message of the user goes in: the chat works from now on, not from the first token. The result takes
// it back when the message did not go in.
func (pm *PTYManager) markSent(ps *ptySession) (undo func()) {
	s := &ps.stream
	s.mu.Lock()
	was := s.busy
	err, at := s.err, s.lastAt
	s.busy, s.err, s.lastAt = true, "", time.Now()
	s.paused, s.pausing, s.pauseTold = 0, 0, false
	s.turn++
	turn := s.turn
	s.mu.Unlock()
	pm.publishBusy(ps)
	return func() {
		s.mu.Lock()
		if s.turn == turn {
			s.busy, s.err, s.lastAt = was, err, at
		}
		s.mu.Unlock()
		pm.publishBusy(ps)
	}
}

// setBusy is true when the mark changed: the links have the sessions then.
func (pm *PTYManager) setBusy(ps *ptySession, busy bool) bool {
	if ps.busy.Swap(busy) == busy {
		return false
	}
	kind := byte(turnEnded)
	if busy {
		kind = turnBegan
	}
	if !ps.stream.replays.Load() {
		pm.h.noteSteps(ps, stepNote{kind: kind, at: time.Now()})
	}
	pm.h.updateSession(ps.name, ps.gen, func(s *SessionInfo) bool {
		s.Busy = ps.busy.Load() // two changes can come here in the other order
		return true
	})
	pm.h.BroadcastSessions()
	return true
}

// openRequest is the card of the permission request that waits in a session, or nil.
func (pm *PTYManager) openRequest(name string) any {
	if card := pm.h.permissionPrompt(name); card != nil {
		return card
	}
	return nil
}

// noteInit takes the transcript file from the init event of Claude Code. True when line was that event.
func (pm *PTYManager) noteInit(ps *ptySession, line []byte) bool {
	if !bytes.Contains(line, []byte(`"init"`)) {
		return false
	}
	var ev struct {
		Type      string `json:"type"`
		Subtype   string `json:"subtype"`
		SessionID string `json:"session_id"`
	}
	if json.Unmarshal(line, &ev) != nil || ev.Type != "system" || ev.Subtype != "init" || !resumeIDRe.MatchString(ev.SessionID) {
		return false
	}
	pm.h.updateSession(ps.name, ps.gen, func(s *SessionInfo) bool {
		s.JSONLFile = pm.h.transcriptPath(s.Window, ps.path, ev.SessionID)
		return true
	})
	ps.mu.Lock()
	file := ps.statusFile
	ps.mu.Unlock()
	if file != "" { // for the next mttyd
		if err := writeMarker(file, ev.SessionID); err != nil {
			pm.h.logError("chat id", err.Error())
		}
	}
	return true
}

func claudeTranscriptPath(home, cwd, sessionID string) string {
	return claudeTranscriptIn(filepath.Join(home, ".claude"), cwd, sessionID)
}

func claudeTranscriptIn(configDir, cwd, sessionID string) string {
	var b strings.Builder
	b.Grow(len(cwd))
	for i := 0; i < len(cwd); i++ {
		ch := cwd[i]
		if (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') {
			b.WriteByte(ch)
		} else {
			b.WriteByte('-')
		}
	}
	return filepath.Join(configDir, "projects", b.String(), sessionID+".jsonl")
}

// handleOutput keeps the output, sends it to the links that show the session and follows the OSC 7501 state. chunk is
// the buffer of the reader: it is copied once for all links, and not at all when no link looks.
func (pm *PTYManager) handleOutput(ps *ptySession, chunk []byte, states bool) {
	ps.firstOnce.Do(func() { close(ps.first) })
	var found []string
	ps.mu.Lock()
	if states && (len(ps.oscCarry) > 0 || bytes.IndexByte(chunk, 0x1b) >= 0) {
		scan := chunk
		if len(ps.oscCarry) > 0 {
			scan = append(ps.oscCarry, chunk...)
		}
		var carry []byte
		found, carry = parseOSC7501(scan)
		if len(carry) > 0 && len(carry) < 256 {
			ps.oscCarry = bytes.Clone(carry)
		} else {
			ps.oscCarry = nil
		}
	}
	ps.buf.Write(chunk)
	if len(ps.attached) > 0 {
		shared := bytes.Clone(chunk)
		for c := range ps.attached {
			_ = c.SendBinary(shared) // only a queue: it does not wait
		}
	}
	ps.mu.Unlock()

	if len(found) == 0 {
		return
	}
	pm.setBusy(ps, found[len(found)-1] == "working")
}

func parseOSC7501(data []byte) (states []string, carry []byte) {
	i := 0
	for {
		idx := bytes.Index(data[i:], osc7501)
		if idx < 0 {
			// Check for a partial prefix at the end.
			for k := min(len(osc7501)-1, len(data)-i); k >= 1; k-- {
				if bytes.HasPrefix(osc7501, data[len(data)-k:]) {
					return states, data[len(data)-k:]
				}
			}
			return states, nil
		}
		start := i + idx + len(osc7501)
		bel := bytes.IndexByte(data[start:], 0x07)
		st := bytes.Index(data[start:], []byte("\x1b\\"))
		end := -1
		next := -1
		if bel >= 0 && (st < 0 || bel < st) {
			end = start + bel
			next = end + 1
		} else if st >= 0 {
			end = start + st
			next = end + 2
		}
		if end < 0 {
			carry = data[i+idx:]
			return states, carry
		}
		body := string(data[start:end])
		body = strings.TrimSpace(body)
		body = strings.TrimPrefix(body, "state=")
		if body == "working" || body == "idle" {
			states = append(states, body)
		}
		i = next
	}
}

// waitProcess reaps the program and ends its session.
func (pm *PTYManager) waitProcess(ps *ptySession) {
	defer pm.h.guard("pty wait")
	_ = ps.cmd.Wait()
	ps.setExited()
	pm.finish(ps)
}

// finish lets the last output of a program that ended through, and takes its session off the list.
func (pm *PTYManager) finish(ps *ptySession) {
	drained := make(chan struct{})
	go func() {
		ps.readers.Wait()
		for end := time.Now().Add(ptyDrainWait); ps.viewCount() > 0 && time.Now().Before(end); { // a view leaves at its last byte
			time.Sleep(2 * time.Millisecond)
		}
		close(drained)
	}()
	select {
	case <-drained:
	case <-time.After(ptyDrainWait):
	}
	ps.closeFiles()

	ps.mu.Lock()
	ps.closed = true
	links := make([]*Client, 0, len(ps.attached))
	for c := range ps.attached {
		links = append(links, c)
	}
	clear(ps.attached)
	clear(ps.size)
	ps.mu.Unlock()
	ps.closeViews()
	for _, c := range links {
		c.mu.Lock()
		if c.attached == ps.name {
			c.attached = ""
		}
		c.mu.Unlock()
		_ = c.SendJSON(Msg{"t": "detached", "session": ps.name})
	}

	pm.mu.Lock()
	if pm.sessions[ps.name] == ps {
		delete(pm.sessions, ps.name)
	}
	pm.mu.Unlock()
	gone := func() {
		if pm.h.dropSession(ps.name, ps.gen) {
			pm.h.chat.OnSessionKilled(ps.name)
			pm.h.BroadcastSessions()
		}
	}
	gone()
	// A program that ended at once: its starter may put it on the list after this.
	if time.Since(ps.started) < 2*time.Second {
		time.AfterFunc(2*time.Second, gone)
	}
}

// snapshot is the output so far for a terminal that starts empty.
func (ps *ptySession) snapshot() []byte {
	return ansiQueryRe.ReplaceAll(ps.buf.Bytes(), nil)
}

func (pm *PTYManager) Attach(c *Client, name string, cols, rows int) bool {
	ps := pm.get(name)
	if ps == nil {
		return false
	}
	pm.Detach(c)
	if ps.hosted {
		return pm.attachHosted(ps, c, cols, rows)
	}

	ps.mu.Lock()
	defer ps.mu.Unlock()
	if ps.closed {
		return false
	}
	c.mu.Lock()
	c.attached = name
	c.mu.Unlock()
	if cols > 0 && rows > 0 {
		ps.size[c] = [2]int{cols, rows}
	}
	// Before the snapshot, so a full-screen program draws for this size.
	_ = setWinsize(ps.ptmx, cols, rows)
	// Under the lock: output that comes now goes out after the snapshot.
	if replay := ps.snapshot(); len(replay) > 0 {
		_ = c.SendBinary(replay)
	}
	ps.attached[c] = true
	return true
}

func (pm *PTYManager) attachHosted(ps *ptySession, c *Client, cols, rows int) bool {
	ps.mu.Lock()
	if ps.closed {
		ps.mu.Unlock()
		return false
	}
	ps.attached[c] = true
	if cols > 0 && rows > 0 {
		ps.size[c] = [2]int{cols, rows}
	}
	ps.mu.Unlock()
	c.mu.Lock()
	c.attached = ps.name
	c.mu.Unlock()
	if err := pm.openView(ps, c, false); err != nil {
		pm.Detach(c)
		return false
	}
	return true
}

func (ps *ptySession) viewCount() int {
	ps.mu.Lock()
	defer ps.mu.Unlock()
	return len(ps.views)
}

func (ps *ptySession) closeViews() {
	ps.mu.Lock()
	views := ps.views
	ps.views = make(map[*Client]*hostView)
	ps.mu.Unlock()
	for _, v := range views {
		v.conn.close()
	}
}

// Resync gives a link that lost output a fresh terminal: a reset and the output so far.
func (pm *PTYManager) Resync(c *Client) {
	c.mu.Lock()
	name := c.attached
	c.mu.Unlock()
	ps := pm.get(name)
	if ps == nil {
		c.resetTerm()
		return
	}
	if ps.hosted {
		pm.resyncView(ps, c)
		return
	}
	ps.mu.Lock()
	defer ps.mu.Unlock()
	c.resetTerm()
	if ps.attached[c] {
		_ = c.SendBinary(append([]byte("\x1bc"), ps.snapshot()...))
	}
}

func (pm *PTYManager) Detach(c *Client) {
	c.mu.Lock()
	name := c.attached
	c.attached = ""
	c.mu.Unlock()
	if name == "" {
		return
	}
	if ps := pm.get(name); ps != nil {
		ps.mu.Lock()
		v := ps.views[c]
		delete(ps.attached, c)
		delete(ps.views, c)
		delete(ps.size, c)
		ps.mu.Unlock()
		if v != nil {
			v.conn.close()
		}
	}
	c.resetTerm()
}

func (pm *PTYManager) Resize(c *Client, cols, rows int) {
	c.mu.Lock()
	name := c.attached
	c.mu.Unlock()
	if name == "" || cols <= 0 || rows <= 0 {
		return
	}
	if ps := pm.get(name); ps != nil {
		ps.mu.Lock()
		if ps.attached[c] {
			ps.size[c] = [2]int{cols, rows}
		}
		_ = setWinsize(ps.ptmx, cols, rows)
		ps.mu.Unlock()
		if ps.hosted {
			pm.sizeView(ps, c)
		}
	}
}

// ScrollEnd gives a session the size of the view of this link again: another view can have changed it.
func (pm *PTYManager) ScrollEnd(c *Client) {
	c.mu.Lock()
	name := c.attached
	c.mu.Unlock()
	ps := pm.get(name)
	if ps == nil {
		return
	}
	if ps.hosted {
		pm.sizeView(ps, c)
		return
	}
	ps.mu.Lock()
	defer ps.mu.Unlock()
	if size, ok := ps.size[c]; ok {
		_ = setWinsize(ps.ptmx, size[0], size[1])
	}
}

// Scrollbar gives the history lines and the rows of a session, 0 when they are not known. Each view scrolls its own
// history, so there is no position.
func (pm *PTYManager) Scrollbar(name string) (hist, rows int) {
	if ps := pm.get(name); ps != nil && ps.hosted && !ps.headless {
		if r, err := pm.hostRequest("screen", Msg{"id": name, "from": 0, "to": 0}); err == nil {
			return r.History, r.Rows
		}
	}
	return 0, 0
}

func (pm *PTYManager) WriteInput(c *Client, data []byte) {
	c.mu.Lock()
	name := c.attached
	c.mu.Unlock()
	if name == "" || len(data) == 0 {
		return
	}
	if ps := pm.get(name); ps != nil && !pm.write(ps, data, false) {
		c.SendError("The program in this window does not read its input.")
	}
}

// WriteSession queues input for a session. It takes over data. False: no such session, or its program reads nothing.
func (pm *PTYManager) WriteSession(name string, data []byte) bool {
	ps := pm.get(name)
	if ps == nil || !pm.write(ps, data, true) {
		return false
	}
	if ps.headless && bytes.Contains(data, []byte(`"type":"control_response"`)) { // the card goes
		ps.keepAnswered(data)
		pm.h.spawn("sessions", pm.h.BroadcastSessions)
	}
	return true
}

// write gives a program input. whole: a message, which must arrive whole or fail; keys that a stuck program does not read
// may be lost.
func (pm *PTYManager) write(ps *ptySession, data []byte, whole bool) bool {
	if !ps.hosted || ps.headless {
		return ps.enqueueInput(data)
	}
	if len(data) > ptyInputMax {
		return false
	}
	ps.inMu.Lock() // the messages of two links do not mix
	defer ps.inMu.Unlock()
	c, err := pm.hostNow()
	if err != nil {
		return false
	}
	if whole {
		return c.writeWhole(ps.name, data) == nil
	}
	return c.write(ps.name, data) == nil
}

func (pm *PTYManager) ScreenText(name string) (string, bool) {
	ps := pm.get(name)
	if ps == nil {
		return "", false
	}
	if ps.hosted && !ps.headless {
		text, err := pm.hostScreenText(name, hostHistory)
		return text, err == nil
	}
	ps.mu.Lock()
	raw := ps.buf.Bytes()
	ps.mu.Unlock()

	raw = ansiOSCRe.ReplaceAll(raw, nil)
	raw = ansiCSIRe.ReplaceAll(raw, nil)
	raw = ansiEscRe.ReplaceAll(raw, nil)
	raw = bytes.ReplaceAll(raw, []byte("\r\n"), []byte("\n"))
	raw = bytes.ReplaceAll(raw, []byte("\r"), []byte("\n"))
	return strings.ToValidUTF8(string(raw), "\uFFFD"), true
}

// end stops the program: a hangup as a closed terminal gives, then a kill when it stays.
func (pm *PTYManager) end(ps *ptySession) {
	ps.signal(syscall.SIGHUP)
	ps.signal(syscall.SIGTERM)
	ps.closeFiles()
	go func() {
		select {
		case <-ps.exited:
		case <-time.After(ptyKillWait):
			ps.signal(syscall.SIGKILL)
		}
	}()
	if ps.hosted {
		time.AfterFunc(50*time.Millisecond, pm.kickHost)
	}
}

func (pm *PTYManager) Kill(name string) bool {
	pm.mu.Lock()
	ps := pm.sessions[name]
	delete(pm.sessions, name)
	pm.mu.Unlock()
	if ps == nil {
		return false
	}
	pm.end(ps)
	return true
}

// release lets go of a program that lives on in the host: the next mttyd takes it over.
func (pm *PTYManager) release(ps *ptySession, limit time.Time) {
	for waits := ps.headless; waits; { // a message that is half in the pipe would break the next one
		ps.inMu.Lock()
		waits = ps.inSize > 0 && time.Now().Before(limit)
		ps.inMu.Unlock()
		select {
		case <-ps.exited:
			waits = false
		case <-time.After(2 * time.Millisecond):
		}
	}
	ps.mu.Lock()
	ps.closed = true
	clear(ps.attached)
	ps.mu.Unlock()
	ps.setExited()
	ps.closeFiles()
	ps.closeViews()
}

// Shutdown ends every program of its own and waits at most `wait` for them. The programs in the PTY host live on.
func (pm *PTYManager) Shutdown(wait time.Duration) {
	pm.mu.Lock()
	var all, hosted []*ptySession
	for _, ps := range pm.sessions {
		if ps.hosted {
			hosted = append(hosted, ps)
		} else {
			all = append(all, ps)
		}
	}
	clear(pm.sessions)
	pm.mu.Unlock()
	pm.closing.Store(true)
	limit := time.Now().Add(wait / 2)
	for _, ps := range hosted {
		pm.release(ps, limit)
	}
	pm.kickHost()
	if c := pm.host.Load(); c != nil {
		c.close()
	}
	for _, ps := range all {
		ps.signal(syscall.SIGHUP)
		ps.signal(syscall.SIGTERM)
	}
	end := time.After(wait)
	for _, ps := range all {
		select {
		case <-ps.exited:
			continue
		case <-end:
		}
		for _, ps := range all {
			ps.signal(syscall.SIGKILL)
		}
		return
	}
}

func (pm *PTYManager) attachedTo(name string) bool {
	ps := pm.get(name)
	if ps == nil {
		return false
	}
	ps.mu.Lock()
	defer ps.mu.Unlock()
	return len(ps.attached) > 0
}
