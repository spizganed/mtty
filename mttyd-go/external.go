package main

import (
	"encoding/json"
	"fmt"
	"maps"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Chats that run outside mtty: a `claude -p` job, a `claude` or `codex` in another terminal. Two programs on one chat break
// it, so mttyd follows such a chat read only, and takes it over with the first message after the other program ended. It never
// ends that program. The port of history/external.rs.
//
// Two exact sources: Claude Code keeps <config>/sessions/<pid>.json with the start time of its process, and an agent that
// resumes a chat has the id on its command line.

const (
	outsideKeep  = 2 * time.Second
	outsideWait  = 3 * time.Second // a scan that hangs in /proc holds up nobody longer
	outsideLook  = 2 * time.Second
	outsideFresh = 30 * time.Second // a Codex rollout that changed in this time belongs to a running Codex
	// The programs of a closed session need a moment to end. Their chat is not outside.
	closedKeep = time.Minute
	// The program of a session that follows an outside chat: it does nothing.
	outsideProgram = "exec sleep 2147483647"
)

var (
	outsideAgents = []string{"claude", "codex", "opencode", "hermes", "omp", "pi", "cursor-agent", "agy", "dsh", "gemini"}
	interpreterRe = regexp.MustCompile(`^(node|nodejs|bun|python[0-9.]*|deno)$`)
	pidFileRe     = regexp.MustCompile(`^[0-9]+\.json$`)
	chatArgRe     = regexp.MustCompile(`^[0-9A-Za-z_-]{8,100}$`)
	chatFlagRe    = regexp.MustCompile(`^(?:--resume|--session-id|--session)=([0-9A-Za-z_-]{8,100})$`)
	chatUUIDRe    = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)
)

// outsideChat is the program that runs a chat outside mtty. pid 0: only the file of the chat shows it.
type outsideChat struct {
	pid   int
	start string // its start time in clock ticks: a pid can go to another program
	since int64  // ms
}

// procFields gives the fields of /proc/<pid>/stat after the name: the state, the parent, the group, the session, ... nil: gone.
func procFields(proc string, pid int) []string {
	b, err := os.ReadFile(filepath.Join(proc, strconv.Itoa(pid), "stat"))
	i := strings.LastIndexByte(string(b), ')') // the name can hold spaces and brackets
	if err != nil || i < 0 {
		return nil
	}
	if f := strings.Fields(string(b[i+1:])); len(f) > 19 {
		return f
	}
	return nil
}

func isAgentCommand(args []string) bool {
	if len(args) == 0 {
		return false
	}
	name := filepath.Base(args[0])
	if interpreterRe.MatchString(name) { // it runs the script that names the agent
		i := slices.IndexFunc(args[1:], func(a string) bool { return !strings.HasPrefix(a, "-") })
		if i < 0 {
			return false
		}
		name = filepath.Base(args[i+1])
	}
	return slices.Contains(outsideAgents, name)
}

// chatsInArgs gives the chat ids that a command line names.
func chatsInArgs(args []string) (ids []string) {
	for i, a := range args {
		if m := chatFlagRe.FindStringSubmatch(a); m != nil {
			ids = append(ids, m[1])
		} else if slices.Contains([]string{"--resume", "-r", "--session-id", "--session", "-s", "resume"}, a) && i+1 < len(args) && chatArgRe.MatchString(args[i+1]) {
			ids = append(ids, args[i+1])
		}
	}
	// `codex resume [flags] <id>`
	if i := slices.Index(args, "resume"); i > 0 && len(args) > i+2 {
		if last := args[len(args)-1]; chatUUIDRe.MatchString(last) && !slices.Contains(ids, last) {
			ids = append(ids, last)
		}
	}
	return ids
}

// procOwners says which processes belong to mtty. roots: the first process of each agent window, and mttyd. shells: the ones of
// the shell windows, where the user starts what he wants. closed: the roots of sessions that just ended.
type procOwners struct{ roots, shells, closed map[int]bool }

// outsideChats finds the chats that run outside mtty, by chat id. configs: the config folders of Claude Code.
func outsideChats(proc string, configs []string, own procOwners) map[string]outsideChat {
	type process struct {
		args []string
		stat []string
	}
	all := map[int]process{}
	list, _ := os.ReadDir(proc)
	for _, e := range list {
		pid, err := strconv.Atoi(e.Name())
		if err != nil {
			continue
		}
		stat := procFields(proc, pid) // before the command line: the start time is of the process that has it, or of none
		raw, err := os.ReadFile(filepath.Join(proc, e.Name(), "cmdline"))
		if stat == nil || err != nil {
			continue
		}
		args := slices.DeleteFunc(strings.Split(string(raw), "\x00"), func(a string) bool { return a == "" })
		all[pid] = process{args, stat}
	}
	// A job that an agent of mtty starts is not mtty's own: an agent is between it and the window.
	owned := func(pid int) bool {
		if sid, _ := strconv.Atoi(all[pid].stat[3]); own.closed[sid] {
			return true
		}
		for range 12 {
			if own.shells[pid] {
				return false
			}
			if own.roots[pid] {
				return true
			}
			p, ok := all[pid]
			if !ok {
				return false
			}
			up, _ := strconv.Atoi(p.stat[1])
			if up <= 1 || (!own.roots[up] && isAgentCommand(all[up].args)) {
				return false
			}
			pid = up
		}
		return false
	}
	found := map[string]outsideChat{}
	for _, dir := range configs {
		files, _ := os.ReadDir(filepath.Join(dir, "sessions"))
		for _, f := range files {
			if !pidFileRe.MatchString(f.Name()) {
				continue
			}
			var e struct {
				PID       any    `json:"pid"`
				SessionID string `json:"sessionId"`
				ProcStart any    `json:"procStart"`
				StartedAt int64  `json:"startedAt"`
			}
			if !ceReadJSON(filepath.Join(dir, "sessions", f.Name()), &e) || e.SessionID == "" {
				continue
			}
			n, _ := ceAsFloat(e.PID)
			pid := int(n)
			start := jstr(e.ProcStart)
			// The file stays after the process: only the same start time proves it.
			if p, ok := all[pid]; !ok || start == "" || p.stat[19] != start || p.stat[0] == "Z" || owned(pid) {
				continue
			}
			if old, ok := found[e.SessionID]; !ok || e.StartedAt > old.since {
				found[e.SessionID] = outsideChat{pid, start, e.StartedAt}
			}
		}
	}
	for pid, p := range all {
		// Only the process of an agent: an editor or a `grep` can have such words too.
		if p.stat[0] == "Z" || !isAgentCommand(p.args) {
			continue
		}
		ids := chatsInArgs(p.args)
		if len(ids) == 0 || owned(pid) {
			continue
		}
		var since int64
		if fi, err := os.Stat(filepath.Join(proc, strconv.Itoa(pid))); err == nil {
			since = fi.ModTime().UnixMilli()
		}
		up, _ := strconv.Atoi(p.stat[1])
		var above []string // the ids of the agent that started it
		if isAgentCommand(all[up].args) {
			above = chatsInArgs(all[up].args)
		}
		for _, id := range ids {
			// A child has the command line of its parent until its exec, and a wrapper gives its own to the agent. The outer one
			// lives as long as the chat.
			if _, ok := found[id]; !ok && !slices.Contains(above, id) {
				found[id] = outsideChat{pid, p.stat[19], since}
			}
		}
	}
	return found
}

// outsideScan keeps the last scan. One scan runs at a time.
type outsideScan struct {
	mu     sync.Mutex
	at     time.Time
	found  map[string]outsideChat
	busy   chan struct{} // closed at the end of the scan that runs
	chats  map[string]time.Time
	groups map[int]time.Time
}

// closed notes a chat or the first process of a session that mtty ended.
func (o *outsideScan) closed(chat string, root int) {
	o.mu.Lock()
	defer o.mu.Unlock()
	now := time.Now()
	old := func(at time.Time) bool { return now.Sub(at) > closedKeep }
	maps.DeleteFunc(o.chats, func(_ string, at time.Time) bool { return old(at) })
	maps.DeleteFunc(o.groups, func(_ int, at time.Time) bool { return old(at) })
	if o.chats == nil {
		o.chats, o.groups = map[string]time.Time{}, map[int]time.Time{}
	}
	if chat != "" {
		o.chats[chat] = now
	}
	if root > 1 {
		o.groups[root] = now
	}
	o.at = time.Time{} // the scan before knew it as a window
}

func (o *outsideScan) justClosed(chat string) bool {
	o.mu.Lock()
	defer o.mu.Unlock()
	return time.Since(o.chats[chat]) < closedKeep
}

// outsideNow is the chats that run outside mtty now. The map is read only.
func (h *Hub) outsideNow() map[string]outsideChat {
	o := &h.chat.outside
	o.mu.Lock()
	if time.Since(o.at) < outsideKeep {
		defer o.mu.Unlock()
		return o.found
	}
	busy := o.busy
	if busy == nil {
		busy = make(chan struct{})
		o.busy = busy
		h.spawn("outside chats", func() {
			var found map[string]outsideChat
			defer func() { // also after a panic
				o.mu.Lock()
				defer o.mu.Unlock()
				o.found, o.at, o.busy = found, time.Now(), nil
				close(busy)
			}()
			found = outsideChats("/proc", h.claudeConfigs(), h.procOwners())
		})
	}
	o.mu.Unlock()
	select {
	case <-busy:
	case <-time.After(outsideWait):
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.found
}

func (h *Hub) claudeConfigs() (dirs []string) {
	for _, d := range h.claudeDirs() {
		dirs = append(dirs, d[1])
	}
	return dirs
}

func (h *Hub) procOwners() procOwners {
	own := procOwners{map[int]bool{os.Getpid(): true}, map[int]bool{}, map[int]bool{}}
	h.pty.mu.RLock()
	for _, ps := range h.pty.sessions {
		if pid := ps.cmd.Process.Pid; ps.window == "shell" {
			own.shells[pid] = true
		} else {
			own.roots[pid] = true
		}
	}
	h.pty.mu.RUnlock()
	o := &h.chat.outside
	o.mu.Lock()
	defer o.mu.Unlock()
	for pid := range o.groups {
		own.closed[pid] = true
	}
	return own
}

// outsideOf is the program outside mtty that has the chat id open, or nil.
func (h *Hub) outsideOf(harness, cwd, id string) *outsideChat {
	for range 2 {
		x, ok := h.outsideNow()[id]
		if !ok {
			break
		}
		if runsSince(x.pid, x.start) {
			return &x
		}
		o := &h.chat.outside // it ended after the scan: look again
		o.mu.Lock()
		o.at = time.Time{}
		o.mu.Unlock()
	}
	if harness != "codex" || h.codexHere(cwd) || h.chat.outside.justClosed(id) {
		return nil
	}
	// A Codex with no id on its command line: only its file shows that it works.
	if fi, err := os.Stat(h.codexRollout(id)); err == nil && time.Since(fi.ModTime()) < outsideFresh {
		return &outsideChat{since: fi.ModTime().UnixMilli()}
	}
	return nil
}

// codexHere: mtty has a Codex in this folder, and a rollout there can be its own.
func (h *Hub) codexHere(cwd string) bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	for _, s := range h.sessions {
		if s.Window == "codex" && s.Path == cwd {
			return true
		}
	}
	return false
}

// outsideInfo is the `external` value of the app.
func outsideInfo(pid int, since int64) Msg {
	m := Msg{"pid": nil, "since": since}
	if pid > 0 {
		m["pid"] = pid
	}
	return m
}

// outsideFile is <status file>.external, the mark of a session that follows an outside chat: the program, the chat, and the
// `new` that takes it over. The Rust mttyd has the same file.
type outsideFile struct {
	PID       int            `json:"pid"`
	Since     int64          `json:"since"`
	ProcStart string         `json:"procStart"`
	ID        string         `json:"id"`
	Harness   string         `json:"harness"`
	CWD       string         `json:"cwd"`
	Wanted    map[string]any `json:"wanted"`
}

func (h *Hub) outsideMark(s *SessionInfo) *outsideFile {
	if s == nil || s.StatusFile == "" {
		return nil
	}
	b, err := os.ReadFile(s.StatusFile + ".external")
	var m outsideFile
	if err != nil || json.Unmarshal(b, &m) != nil || m.ID == "" {
		return nil
	}
	return &m
}

// runs: the other program still has the chat.
func (m *outsideFile) runs(h *Hub) bool {
	if m.PID > 0 {
		return runsSince(m.PID, m.ProcStart)
	}
	fi, err := os.Stat(h.codexRollout(m.ID))
	return err == nil && time.Since(fi.ModTime()) < outsideFresh
}

func (m *outsideFile) refusal() string {
	who := ""
	if m.PID > 0 {
		who = fmt.Sprintf(" (process %d)", m.PID)
	}
	return "This chat runs outside mtty" + who + ". It stays read only until that process ends."
}

// watchOutside tells the links when the other program of a followed chat ended.
func (cm *ChatManager) watchOutside(st *sessionTail, m *outsideFile) {
	tick := time.NewTicker(outsideLook)
	defer tick.Stop()
	for m.runs(cm.h) {
		select {
		case <-st.stopCh:
			return
		case <-tick.C:
		}
	}
	cm.h.BroadcastSessions()
}

// takeOver makes a session that follows an outside chat run it, once the other program ended. It returns why a message cannot go
// in, or "".
func (h *Hub) takeOver(name string) (refused string) {
	if h.outsideMark(h.sessionByName(name)) == nil {
		return ""
	}
	// Two messages at once start one program.
	done := make(chan struct{})
	if other, runs := h.chat.taking.LoadOrStore(name, done); runs {
		select {
		case <-other.(chan struct{}):
		case <-time.After(30 * time.Second):
			return "The chat starts. Try again."
		}
	} else {
		defer func() { h.chat.taking.Delete(name); close(done) }()
		m := h.outsideMark(h.sessionByName(name))
		if m != nil && !m.runs(h) {
			args := Msg(maps.Clone(m.Wanted))
			if args == nil {
				args = Msg{}
			}
			args["harness"], args["cwd"], args["resume"] = m.Harness, m.CWD, m.ID
			if _, err := h.startSession(args, name); err != nil {
				return err.Error()
			}
			h.BroadcastSessions()
		}
	}
	s := h.sessionByName(name)
	if s == nil {
		return "The chat is closed."
	}
	if m := h.outsideMark(s); m != nil { // still there, or another program has it now
		return m.refusal()
	}
	if !s.Headless {
		return "The chat goes on in its terminal now: type the message there."
	}
	return ""
}
