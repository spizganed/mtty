package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// File checkpoints: each project has a private bare repo that holds its files as trees. The store is the one of the Rust
// mttyd (~/.local/share/mtty/checkpoints/<hash of the folder>), so either reads what the other wrote.

const (
	maxCheckpointKeep  = 30
	checkpointKeepMs   = 14 * 24 * 60 * 60 * 1000
	maxCheckpointNames = 200
	// A larger file stays out of the checkpoints: a phone has little room.
	checkpointMaxFile = 20 << 20
	checkpointPatient = 2 * time.Minute
	// How long a message waits for its checkpoint.
	checkpointSendWait = 300 * time.Millisecond
	// A project that needs longer gets no more checkpoints by itself.
	checkpointTooSlow = 5 * time.Second
	// The line of a tool call can come a moment after the call began.
	checkpointSettle = 250 * time.Millisecond
)

type checkpointRecord struct {
	ID   string `json:"id"`
	At   int64  `json:"at"`
	Chat string `json:"chat"`
	Text string `json:"text"`
	// The files after the turn that this checkpoint came before (turnchanges.go), and what is different in them.
	After bool       `json:"after,omitempty"`
	Files []cpChange `json:"files,omitempty"`
}

type checkpointMeta struct {
	Top  string             `json:"top"`
	List []checkpointRecord `json:"list"`
}

// cpProject is the checkpoint store of one project. One job at a time: two of them would write the same files.
type cpProject struct {
	mu         sync.Mutex
	gate       sync.RWMutex // a message on its way to an agent holds it to read: no rewind starts meanwhile
	top, store string
	looks      projectLooks // stepchanges.go
}

var (
	cpMu       sync.Mutex
	cpProjects = make(map[string]*cpProject)
)

func (h *Hub) sessionCwd(session, override string) string {
	if override != "" {
		return override
	}
	h.mu.RLock()
	if s := h.sessions[session]; s != nil && s.Path != "" {
		p := s.Path
		h.mu.RUnlock()
		return p
	}
	h.mu.RUnlock()
	return h.home
}

func findGitTop(home, cwd string) (string, error) {
	abs, err := filepath.Abs(cwd)
	if err != nil {
		return "", err
	}
	if real, err := filepath.EvalSymlinks(abs); err == nil {
		abs = real
	}
	homeAbs, _ := filepath.Abs(home)
	if real, err := filepath.EvalSymlinks(homeAbs); err == nil {
		homeAbs = real
	}
	dir := abs
	for {
		if _, err := os.Stat(filepath.Join(dir, ".git")); err == nil {
			// Refuse a git repo that contains the entire home directory.
			if homeAbs != "" && (dir == homeAbs || strings.HasPrefix(homeAbs, dir+string(os.PathSeparator))) {
				return "", errors.New("refusing checkpoint on home directory repo")
			}
			return dir, nil
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			return "", errors.New("not inside a git repository")
		}
		dir = parent
	}
}

func (h *Hub) checkpointProject(cwd string) (*cpProject, error) {
	top, err := findGitTop(h.home, cwd)
	if err != nil {
		return nil, err
	}
	sum := sha256.Sum256([]byte(top))
	store := filepath.Join(h.home, ".local/share/mtty/checkpoints", hex.EncodeToString(sum[:8]))
	cpMu.Lock()
	defer cpMu.Unlock()
	p := cpProjects[store]
	if p == nil {
		p = &cpProject{top: top, store: store}
		cpProjects[store] = p
	}
	return p, nil
}

func cpGit(ctx context.Context, top, store string, stdin []byte, args ...string) ([]byte, error) {
	cmdArgs := append([]string{"-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false"}, args...)
	cmd := exec.CommandContext(ctx, "git", cmdArgs...)
	cmd.Dir = top

	// Strip inherited GIT_* vars so user repo config never leaks into the private store.
	env := make([]string, 0, len(os.Environ())+6)
	for _, kv := range os.Environ() {
		if !strings.HasPrefix(kv, "GIT_") {
			env = append(env, kv)
		}
	}
	env = append(env,
		"LC_ALL=C",
		"GIT_OPTIONAL_LOCKS=0",
		"GIT_TERMINAL_PROMPT=0",
		"GIT_NO_LAZY_FETCH=1",
	)
	if store != "" {
		env = append(env,
			"GIT_CONFIG_GLOBAL=/dev/null",
			"GIT_CONFIG_NOSYSTEM=1",
		)
		if len(args) > 0 && args[0] != "init" {
			env = append(env,
				"GIT_DIR="+store,
				"GIT_WORK_TREE="+top,
				"GIT_INDEX_FILE="+filepath.Join(store, "index"),
			)
		}
	}
	cmd.Env = env
	if stdin != nil {
		cmd.Stdin = bytes.NewReader(stdin)
	}
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		msg := strings.TrimSpace(stderr.String())
		if msg == "" {
			msg = err.Error()
		}
		return nil, fmt.Errorf("git %s: %s", args[0], msg)
	}
	return stdout.Bytes(), nil
}

func (p *cpProject) own(ctx context.Context, stdin []byte, args ...string) ([]byte, error) {
	return cpGit(ctx, p.top, p.store, stdin, args...)
}

// init makes the private repo. The attributes file comes last, so a start that was cut runs again. The bytes of a file go
// in and out as they are, whatever the project asks for.
func (p *cpProject) init(ctx context.Context) error {
	_ = os.Remove(filepath.Join(p.store, "index.lock")) // of a git that was killed: this process is the only user
	attributes := filepath.Join(p.store, "info", "attributes")
	if pathExists(attributes) {
		return nil
	}
	if err := os.MkdirAll(p.store, 0o700); err != nil {
		return err
	}
	if _, err := p.own(ctx, nil, "init", "-q", "--bare", "--template=", p.store); err != nil {
		return err
	}
	return writeAtomicFile(attributes, []byte("* -text !eol !filter !ident !working-tree-encoding\n"), 0o600)
}

func (p *cpProject) meta() checkpointMeta {
	var meta checkpointMeta
	if data, err := os.ReadFile(filepath.Join(p.store, "mtty.json")); err == nil {
		_ = json.Unmarshal(data, &meta)
	}
	return meta
}

func (p *cpProject) save(list []checkpointRecord) error {
	data, err := json.Marshal(checkpointMeta{Top: p.top, List: append([]checkpointRecord{}, list...)})
	if err != nil {
		return err
	}
	return writeAtomicFile(filepath.Join(p.store, "mtty.json"), data, 0o600)
}

func (p *cpProject) has(id string) bool {
	return safeID(id) && slices.ContainsFunc(p.meta().List, func(r checkpointRecord) bool { return r.ID == id })
}

func (p *cpProject) leftFile(id string) string { return filepath.Join(p.store, "mtty-left", id) }

func (p *cpProject) forgetIndex() { _ = os.Remove(filepath.Join(p.store, "index")) }

func split0(b []byte) []string {
	return strings.FieldsFunc(string(b), func(r rune) bool { return r == 0 })
}

func join0(paths []string) []byte {
	var b bytes.Buffer
	for _, p := range paths {
		b.WriteString(p)
		b.WriteByte(0)
	}
	return b.Bytes()
}

// sortPaths looks at each path on the disk. add: for the index (also a path that is gone: git removes it). drop: out of
// the index. left: there, but in no checkpoint (too large, or a repo of its own, as "<folder>/").
func (p *cpProject) sortPaths(paths []string, had map[string]bool) (add, drop, left []string, err error) {
	// A folder that is a link: git refuses a path behind it.
	folders := map[string]bool{".": true}
	var real func(dir string) bool
	real = func(dir string) bool {
		r, ok := folders[dir]
		if !ok {
			fi, err := os.Lstat(filepath.Join(p.top, dir))
			r = real(filepath.Dir(dir)) && (err != nil || fi.Mode()&os.ModeSymlink == 0)
			folders[dir] = r
		}
		return r
	}
	for _, rel := range paths {
		if strings.HasSuffix(rel, "/") {
			left = append(left, rel)
			continue
		}
		keep := false
		if real(filepath.Dir(rel)) {
			abs := filepath.Join(p.top, rel)
			fi, err := os.Lstat(abs)
			switch {
			case err != nil:
				if !isGone(err) {
					return nil, nil, nil, err
				}
				keep = true
			case fi.IsDir():
				if pathExists(filepath.Join(abs, ".git")) {
					left = append(left, rel+"/")
				}
			case fi.Mode().IsRegular() && fi.Size() > checkpointMaxFile:
				left = append(left, rel)
			default:
				keep = fi.Mode().IsRegular() || fi.Mode()&os.ModeSymlink != 0
			}
		}
		if keep {
			add = append(add, rel)
		} else if had[rel] {
			drop = append(drop, rel)
		}
	}
	return add, drop, left, nil
}

func isGone(err error) bool {
	return errors.Is(err, os.ErrNotExist) || strings.Contains(err.Error(), "not a directory")
}

// snapshot writes the tree of the files as they are now. left: the paths that are there but not in it. more: paths to look
// at too, also when the project ignores them now.
func (p *cpProject) snapshot(ctx context.Context, more []byte) (tree string, left []string, err error) {
	if err := p.init(ctx); err != nil {
		return "", nil, err
	}
	files, err := cpGit(ctx, p.top, "", nil, "ls-files", "-z", "-c", "-o", "--exclude-standard")
	if err != nil {
		return "", nil, err
	}
	ignored, err := cpGit(ctx, p.top, "", nil, "ls-files", "-z", "-o", "-i", "--exclude-standard", "--directory")
	if err != nil {
		return "", nil, err
	}
	hadList, err := p.own(ctx, nil, "ls-files", "-z")
	if err != nil {
		return "", nil, err
	}
	had := map[string]bool{}
	for _, f := range split0(hadList) {
		had[f] = true
	}
	// A file that a checkpoint has stays in the next ones, also when the project ignores it later.
	paths := slices.Concat(split0(files), split0(hadList), split0(more))
	slices.Sort(paths)
	add, drop, left, err := p.sortPaths(slices.Compact(paths), had)
	if err != nil {
		return "", nil, err
	}
	if len(drop) > 0 {
		if _, err := p.own(ctx, join0(drop), "update-index", "--force-remove", "-z", "--stdin"); err != nil {
			return "", nil, err
		}
	}
	if _, err := p.own(ctx, join0(add), "update-index", "--add", "--remove", "--replace", "-z", "--stdin"); err != nil {
		return "", nil, err
	}
	tree, err = p.tree(ctx)
	return tree, append(left, split0(ignored)...), err
}

func (p *cpProject) tree(ctx context.Context) (string, error) {
	out, err := p.own(ctx, nil, "write-tree")
	return strings.TrimSpace(string(out)), err
}

// keep saves a tree as a checkpoint of the moment at (ms) and drops the old ones, but none of hold.
func (p *cpProject) keep(ctx context.Context, tree string, left []string, at int64, chat, text string, hold ...string) (*checkpointRecord, error) {
	var rb [4]byte
	_, _ = rand.Read(rb[:])
	now := time.Now().UnixMilli()
	rec := checkpointRecord{ID: fmt.Sprintf("%d-%x", now, rb), At: at, Chat: chat, Text: text}
	if err := writeAtomicFile(p.leftFile(rec.ID), join0(left), 0o600); err != nil {
		return nil, err
	}
	if _, err := p.own(ctx, nil, "update-ref", "refs/cp/"+rec.ID, tree); err != nil {
		return nil, err
	}
	list, gone := splitOldCheckpoints(append(p.meta().List, rec), now, hold...)
	if err := p.save(list); err != nil {
		return nil, err
	}
	cpVersion.Add(1)
	p.prune(ctx, gone, now)
	return &rec, nil
}

// splitOldCheckpoints keeps the newest ones, none older than two weeks, and those of hold.
func splitOldCheckpoints(list []checkpointRecord, now int64, hold ...string) (keep, gone []checkpointRecord) {
	for i, r := range list {
		if (i < len(list)-maxCheckpointKeep || r.At+checkpointKeepMs < now) && !slices.Contains(hold, r.ID) {
			gone = append(gone, r)
		} else {
			keep = append(keep, r)
		}
	}
	return keep, gone
}

// prune drops the refs of old checkpoints, and once a day the objects that nobody needs. Those of the last days stay: the looks
// (stepchanges.go) have texts that no ref names yet. An error costs only room.
func (p *cpProject) prune(ctx context.Context, gone []checkpointRecord, now int64) {
	if len(gone) > 0 {
		var cmds bytes.Buffer
		for _, r := range gone {
			fmt.Fprintf(&cmds, "delete refs/cp/%s\n", r.ID)
			if r.After {
				fmt.Fprintf(&cmds, "delete %s\n", afterRef(r.ID))
			}
			_ = os.Remove(p.leftFile(r.ID))
		}
		_, _ = p.own(ctx, cmds.Bytes(), "update-ref", "--stdin")
	}
	mark := filepath.Join(p.store, "mtty-gc")
	b, err := os.ReadFile(mark)
	last, _ := strconv.ParseInt(strings.TrimSpace(string(b)), 10, 64)
	if last+24*3600*1000 >= now {
		return
	}
	_ = writeAtomicFile(mark, []byte(strconv.FormatInt(now, 10)), 0o600)
	if err == nil {
		_, _ = p.own(ctx, nil, "gc", "--quiet", "--prune=2.days.ago")
	}
}

func (h *Hub) checkpointSnapshot(session, cwd, chat, text string) (*checkpointRecord, error) {
	p, err := h.checkpointProject(h.sessionCwd(session, cwd))
	if err != nil {
		return nil, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), checkpointPatient)
	defer cancel()
	tree, left, err := p.snapshot(ctx, nil)
	if err != nil {
		p.forgetIndex()
		return nil, err
	}
	return p.keep(ctx, tree, left, time.Now().UnixMilli(), chat, text)
}

func (h *Hub) checkpointList(session string) ([]checkpointRecord, error) {
	p, err := h.checkpointProject(h.sessionCwd(session, ""))
	if err != nil {
		return nil, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]checkpointRecord{}, p.meta().List...), nil
}

// cpPlan is what a rewind changes. kept: files that were there at the checkpoint, but left out of it: they stay.
type cpPlan struct {
	back, change, gone, kept []string
}

func (p *cpProject) plan(ctx context.Context, now, id string) (cpPlan, error) {
	var plan cpPlan
	out, err := p.own(ctx, nil, "diff-tree", "-r", "-z", "--no-renames", "--name-status", now, "refs/cp/"+id)
	if err != nil {
		return plan, err
	}
	b, err := os.ReadFile(p.leftFile(id))
	if err != nil {
		return plan, err
	}
	left := map[string]bool{}
	for _, l := range split0(b) {
		left[l] = true
	}
	// Left out itself, or in a folder that was.
	wasLeft := func(path string) bool {
		for i, c := range path {
			if c == '/' && left[path[:i+1]] {
				return true
			}
		}
		return left[path]
	}
	parts := split0(out)
	for i := 0; i+1 < len(parts); i += 2 {
		path := parts[i+1]
		switch {
		case parts[i] == "A":
			plan.back = append(plan.back, path)
		case parts[i] == "D" && wasLeft(path):
			plan.kept = append(plan.kept, path)
		case parts[i] == "D":
			plan.gone = append(plan.gone, path)
		default:
			plan.change = append(plan.change, path)
		}
	}
	return plan, nil
}

// look gives the files now, with the paths of checkpoint id, and the plan to go there.
func (p *cpProject) look(ctx context.Context, id string) (now string, left []string, plan cpPlan, err error) {
	paths, err := p.own(ctx, nil, "ls-tree", "-r", "-z", "--name-only", "refs/cp/"+id)
	if err != nil {
		return "", nil, plan, err
	}
	if now, left, err = p.snapshot(ctx, paths); err != nil {
		p.forgetIndex()
		return "", nil, plan, err
	}
	plan, err = p.plan(ctx, now, id)
	return now, left, plan, err
}

// worksIn is true while an agent works in the project, in a turn or with helpers after it: a rewind under it would mix its
// files. own: a session whose turn does not count.
func (h *Hub) worksIn(top, own string) bool {
	var idle []string
	h.mu.RLock()
	for _, s := range h.sessions {
		if p := pgRealPath(s.Path); p != top && !strings.HasPrefix(p, top+"/") && !strings.HasPrefix(top, p+"/") {
			continue
		}
		if s.Busy && s.Name != own {
			h.mu.RUnlock()
			return true
		}
		idle = append(idle, s.Name)
	}
	h.mu.RUnlock()
	return slices.ContainsFunc(idle, func(name string) bool {
		ps := h.pty.get(name)
		return ps != nil && h.helpersOf(ps) > 0
	})
}

// checkpointBefore saves the files as they are before a message of the user goes to a chat-only agent. Call the answer when
// the message is there. It waits checkpointSendWait at most, or for a rewind that runs: a checkpoint that takes longer goes on
// beside the agent, and counts only if the agent called no tool until it was complete. chat: the conversation id, when the
// session does not know it yet.
func (h *Hub) checkpointBefore(s *SessionInfo, chat, text string) (sent func()) {
	p, err := h.checkpointProject(s.Path)
	if err != nil {
		return func() {} // no project of the user
	}
	p.gate.RLock()
	words := plainText(text)
	if words == "" || h.chatPrefs()["checkpoints"] == false || pathExists(p.offFile()) {
		return p.gate.RUnlock
	}
	late, done := make(chan struct{}), make(chan struct{})
	h.spawn("file checkpoint", func() {
		defer close(done)
		h.autoCheckpoint(p, s, chat, words, late)
	})
	select {
	case <-done:
	case <-time.After(checkpointSendWait):
		close(late)
	}
	return p.gate.RUnlock
}

func (h *Hub) autoCheckpoint(p *cpProject, s *SessionInfo, chat, words string, late <-chan struct{}) {
	at := time.Now().UnixMilli()
	calls := func() int64 {
		if ps := h.pty.get(s.Name); ps != nil && ps.gen == s.Gen {
			return ps.calls.Load()
		}
		return 0
	}
	before := calls()
	if s.Busy || h.worksIn(p.top, s.Name) {
		return
	}
	if id, _ := chatIDOf(s.JSONLFile).(string); id != "" {
		chat = id
	} else if chat == "" {
		chat = checkpointKey(*s)
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), checkpointTooSlow)
	tree, left, err := p.snapshot(ctx, nil)
	slow := ctx.Err() != nil
	cancel()
	if err != nil {
		p.forgetIndex()
		if slow {
			h.checkpointsOff(p, s.Name)
		} else {
			h.logError("file checkpoint", err.Error())
		}
		return
	}
	select {
	case <-late:
		time.Sleep(checkpointSettle)
		if calls() != before || h.worksIn(p.top, s.Name) {
			return
		}
	default:
	}
	ctx, cancel = context.WithTimeout(context.Background(), checkpointPatient)
	defer cancel()
	if _, err := p.keep(ctx, tree, left, at, chat, words); err != nil {
		h.logError("file checkpoint", err.Error())
	}
}

func (p *cpProject) offFile() string { return filepath.Join(p.store, "mtty-off") }

// checkpointsOff ends the checkpoints of a project that takes too long, and says so in the chat. A store with none in it
// frees its room.
func (h *Hub) checkpointsOff(p *cpProject, session string) {
	if len(p.meta().List)+len(p.steps()) == 0 {
		_ = os.RemoveAll(p.store)
	}
	if err := writeAtomicFile(p.offFile(), nil, 0o600); err != nil {
		h.logError("file checkpoint", err.Error())
		return
	}
	now := time.Now().UnixMilli()
	text := fmt.Sprintf("File checkpoints are off for %s: they take too long here. To try again, turn File checkpoints off and on in Settings, Safety.", filepath.Base(p.top))
	m := Msg{"t": "chat", "session": session, "items": []Msg{{"id": fmt.Sprintf("local-%d-cp", now), "kind": "notice", "text": text, "ts": now}}}
	for _, c := range h.clientList(func(c *Client) bool { c.mu.Lock(); defer c.mu.Unlock(); return c.followed[session] }) {
		_ = c.SendJSON(m)
	}
}

// checkpointsAgain gives every project a new try: the user turned checkpoints on again.
func (h *Hub) checkpointsAgain() {
	l, _ := filepath.Glob(filepath.Join(h.home, ".local/share/mtty/checkpoints", "*", "mtty-off"))
	for _, f := range l {
		_ = os.Remove(f)
	}
}

var (
	imageMarkRe = regexp.MustCompile(`\[Image #[0-9]+\]`)
	mentionRe   = regexp.MustCompile(`^@\S+$`)
)

// plainText is the words of a message with no image marks and no @file mentions, as the Rust mttyd stores them.
func plainText(text string) string {
	words := strings.Fields(imageMarkRe.ReplaceAllString(text, " "))
	return strings.Join(slices.DeleteFunc(words, mentionRe.MatchString), " ")
}

// openCheckpoint finds checkpoint id for a look or a rewind. The caller calls done when it is over.
func (h *Hub) openCheckpoint(session, id string) (p *cpProject, done func(), err error) {
	gone, busy := errors.New("This checkpoint is gone."), errors.New("Wait until the agents in this folder have finished.")
	if p, err = h.checkpointProject(h.sessionCwd(session, "")); err != nil {
		return nil, nil, gone
	}
	if !p.gate.TryLock() {
		return nil, nil, busy
	}
	p.mu.Lock()
	done = func() { p.mu.Unlock(); p.gate.Unlock() }
	if !p.has(id) {
		done()
		return nil, nil, gone
	}
	if h.worksIn(p.top, "") {
		done()
		return nil, nil, busy
	}
	return p, done, nil
}

func (h *Hub) checkpointLook(session, id string) (Msg, error) {
	p, done, err := h.openCheckpoint(session, id)
	if err != nil {
		return nil, err
	}
	defer done()
	ctx, cancel := context.WithTimeout(context.Background(), checkpointPatient)
	defer cancel()
	now, _, plan, err := p.look(ctx, id)
	if err != nil {
		return nil, err
	}
	part := func(l []string) Msg {
		names := []string{}
		for _, n := range l[:min(len(l), maxCheckpointNames)] {
			names = append(names, strings.ToValidUTF8(n, "\uFFFD"))
		}
		return Msg{"count": len(l), "names": names}
	}
	return Msg{
		"t": "rewind-look", "session": session, "id": id, "now": now,
		"back": part(plan.back), "change": part(plan.change), "gone": part(plan.gone),
	}, nil
}

// checkpointRewind sets the files back to checkpoint id. seen: the tree of the preview; other files by now refuse. It
// gives the checkpoint of the files before it, and how many files changed.
func (h *Hub) checkpointRewind(session, id, seen string) (string, int, error) {
	p, done, err := h.openCheckpoint(session, id)
	if err != nil {
		return "", 0, err
	}
	defer done()
	ctx, cancel := context.WithTimeout(context.Background(), checkpointPatient)
	defer cancel()
	now, left, plan, err := p.look(ctx, id)
	if err != nil {
		return "", 0, err
	}
	if seen != "" && seen != now {
		return "", 0, errors.New("The files changed in the meantime. Try again.")
	}
	// The room for this one must not cost the checkpoint that the rewind goes to.
	undo, err := p.keep(ctx, now, left, time.Now().UnixMilli(), "", "", id)
	if err != nil {
		return "", 0, err
	}
	if len(plan.kept) > 0 {
		if _, err := p.own(ctx, join0(plan.kept), "update-index", "--force-remove", "-z", "--stdin"); err != nil {
			return "", 0, err
		}
		if now, err = p.tree(ctx); err != nil {
			return "", 0, err
		}
	}
	// Git checks first, and stops before any change when a file that no checkpoint holds is in the way.
	if _, err := p.own(ctx, nil, "read-tree", "-m", "-u", now, "refs/cp/"+id); err != nil {
		p.forgetIndex()
		return "", 0, err
	}
	return undo.ID, len(plan.back) + len(plan.change) + len(plan.gone), nil
}

func writeAtomicFile(path string, data []byte, perm os.FileMode) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".tmp-*")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpName)
		return err
	}
	if err := tmp.Chmod(perm); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpName)
		return err
	}
	if err := tmp.Close(); err != nil {
		_ = os.Remove(tmpName)
		return err
	}
	if err := os.Rename(tmpName, path); err != nil {
		_ = os.Remove(tmpName)
		return err
	}
	return nil
}
