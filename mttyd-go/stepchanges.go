package main

import (
	"bytes"
	"cmp"
	"compress/zlib"
	"context"
	"crypto/rand"
	"crypto/sha1"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unicode"
	"unicode/utf8"
)

// What a command changed: a look at the files of the project when it ended, against the look before it. All chats of a project share
// one state, and one goroutine looks. It only reads the git of the user. The texts are in the store of the checkpoints, also when
// those are off.
//
// A wrong author is worse than no diff. A command alone gets all that changed since it began. While something else works in the
// project (a chat, a helper, a second command), it gets only the files that its text names. All else is the new base.

const (
	// A look at so many files takes 0.07 s of CPU on the phone. A larger project gets none: it is after each command.
	lookMaxFiles = 3000
	lookPatience = 3 * time.Second
	// The most that one look copies.
	lookRoom = 16 << 20
	// A command that changed more files (a checkout, a formatter) shows none: a part of the counts would be wrong.
	maxStepFiles = 100
	maxSteps     = 400
	// The line of a command can come a moment after it began.
	stepSlack = time.Second
	// git gc deletes what no list names after 2 days (prune): the base is younger.
	baseAge = 24 * time.Hour
)

// stepNote is one event of a chat for the looks.
type stepNote struct {
	kind byte // of these
	ps   *ptySession
	at   time.Time
	id   string
	text string // the command, or the file of an edit when it is known
}

const (
	turnBegan  = 'b'
	turnEnded  = 'e'
	cmdBegan   = 'c'
	cmdEnded   = 'd'
	cmdDropped = 'x' // it goes on in the background, or it is a helper: its files are not its own
	fileEdited = 'f'
)

type stepCmd struct {
	ps     *ptySession
	id     string
	at     time.Time
	text   string
	shared bool // another chat or a helper worked in the project meanwhile
}

// lookFile is a file as a look saw it. blob "": its text is not known (too large). inGit: the blob is in the git of the user.
type lookFile struct {
	size, mtime, ctime int64
	ino                uint64
	blob               string
	inGit              bool
}

func (f lookFile) same(o lookFile) bool {
	return f.size == o.size && f.mtime == o.mtime && f.ctime == o.ctime && f.ino == o.ino
}

type projectLooks struct {
	mu    sync.Mutex
	queue []stepNote
	on    bool
	last  atomic.Int64 // the time of the last look, in ms: the sweep leaves a store in use alone
	// Only for the goroutine that looks. files nil: no base, so no look before the next turn.
	files map[string]lookFile
	built time.Time
	cmds  map[string]*stepCmd // the commands that run now
}

// noteSteps passes events of a chat on. It never waits for a look.
func (h *Hub) noteSteps(ps *ptySession, notes ...stepNote) {
	if len(notes) == 0 {
		return
	}
	p, err := h.checkpointProject(ps.path)
	if err != nil {
		return // no git
	}
	for i := range notes {
		notes[i].ps = ps
	}
	l := &p.looks
	l.mu.Lock()
	defer l.mu.Unlock()
	l.queue = append(l.queue, notes...)
	if !l.on {
		l.on = true
		h.spawn("step changes", func() { h.runLooks(p) })
	}
}

func (h *Hub) runLooks(p *cpProject) {
	l := &p.looks
	for {
		l.mu.Lock()
		notes := l.queue
		l.queue = nil
		if l.on = len(notes) > 0; !l.on {
			l.mu.Unlock()
			return
		}
		l.mu.Unlock()
		if err := h.lookAfter(p, notes); err != nil {
			l.files = nil
			h.logError("step changes", err.Error())
		}
	}
}

func (h *Hub) lookAfter(p *cpProject, notes []stepNote) error {
	l := &p.looks
	if l.cmds == nil {
		l.cmds = map[string]*stepCmd{}
	}
	var ended []*stepCmd
	begins, takeAll := false, false
	for _, n := range notes {
		key := n.ps.name + "\x00" + n.id
		switch n.kind {
		case turnBegan, turnEnded:
			begins = begins || (n.kind == turnBegan && n.ps.headless)
			for k, c := range l.cmds {
				if c.ps == n.ps {
					delete(l.cmds, k)
				} else {
					c.shared = true
				}
			}
			for _, c := range ended {
				c.shared = c.shared || c.ps != n.ps
			}
		case cmdBegan:
			c := l.cmds[key]
			if c == nil {
				c = &stepCmd{ps: n.ps, id: n.id, at: n.at, shared: h.othersWork(p.top, n.ps)}
				l.cmds[key] = c
			}
			c.text = cmp.Or(n.text, c.text)
		case cmdEnded:
			if c := l.cmds[key]; c != nil {
				ended = append(ended, c)
			}
			delete(l.cmds, key)
		case cmdDropped:
			delete(l.cmds, key)
		case fileEdited:
			rel, err := filepath.Rel(p.top, n.text)
			if n.text == "" || !filepath.IsAbs(n.text) || err != nil {
				takeAll = true
			} else if _, ok := l.files[rel]; ok {
				room := int64(maxTurnText)
				f, there, err := p.keepFile(rel, &room)
				if err != nil {
					return err
				}
				if delete(l.files, rel); there {
					l.files[rel] = f
				}
			} else if l.files != nil && !strings.HasPrefix(rel, "..") {
				takeAll = true // a new file, or one that git ignores
			}
		}
	}
	if begins {
		if time.Since(l.built) > baseAge {
			l.files = nil
		}
	} else if l.files == nil || (len(ended) == 0 && !takeAll) {
		return nil
	}
	return h.look(p, ended, takeAll)
}

// othersWork is true while a chat, a helper or a command in the background works in the project, besides the turn of ps.
func (h *Hub) othersWork(top string, ps *ptySession) bool {
	if h.worksIn(top, ps.name) {
		return true
	}
	ps.stream.mu.Lock()
	defer ps.stream.mu.Unlock()
	return len(ps.stream.jobs.shells) > 0
}

type lookChange struct {
	path          string
	before, after lookFile
	was, there    bool
}

// look compares the files with the look before it, and gives each change to the command that made it. takeAll: an edit ended too, and
// nobody knows of which file, so no command gets anything.
func (h *Hub) look(p *cpProject, ended []*stepCmd, takeAll bool) error {
	l := &p.looks
	l.last.Store(time.Now().UnixMilli())
	ctx, cancel := context.WithTimeout(context.Background(), lookPatience)
	defer cancel()
	first := l.files == nil
	args := []string{"ls-files", "-z", "-t", "-s", "-c", "-o", "--exclude-standard"}
	if first {
		args = append(args, "-m") // the others are as their blob in git
	}
	out, err := cpGit(ctx, p.top, "", nil, args...)
	if err != nil {
		if ctx.Err() != nil { // too slow: not before the next turn
			l.files, err = nil, nil
		}
		return err
	}
	clean := map[string]string{} // path -> its blob in git, "" for a new or changed file
	for _, row := range split0(out) {
		head, name, tracked := strings.Cut(row, "\t")
		if !tracked {
			name, head = strings.TrimPrefix(row, "? "), ""
		}
		if strings.HasSuffix(name, "/") || strings.Contains(name, "\n") || !utf8.ValidString(name) {
			continue
		}
		blob := ""
		if f := strings.Fields(head); len(f) == 4 && f[0] == "H" && f[3] == "0" {
			blob = f[2]
		}
		if old, ok := clean[name]; !ok || old != "" { // the row of a changed file comes beside its first one
			clean[name] = blob
		}
	}
	if len(clean) > lookMaxFiles {
		l.files = nil
		return nil
	}
	if err := p.openStore(ctx); err != nil {
		return err
	}
	room := int64(lookRoom)
	if first {
		l.files, l.built = make(map[string]lookFile, len(clean)), time.Now()
	}
	var changes []lookChange
	here := make(map[string]bool, len(clean))
	for name, blob := range clean {
		fi, err := os.Lstat(filepath.Join(p.top, name))
		if err != nil || !fi.Mode().IsRegular() {
			continue
		}
		here[name] = true
		now := lookFileOf(fi)
		if first && blob != "" {
			now.blob, now.inGit = blob, true
			l.files[name] = now
			continue
		}
		old, was := l.files[name]
		if was && old.same(now) {
			continue
		}
		now, there, err := p.keepFile(name, &room)
		if err != nil {
			return err
		}
		switch {
		case !there:
		case first || (was && now.blob == old.blob && (now.blob != "" || (now.size == old.size && now.mtime == old.mtime))):
			l.files[name] = now
		default:
			changes = append(changes, lookChange{name, old, now, was, true})
		}
	}
	if first {
		return nil
	}
	for name, old := range l.files {
		if here[name] {
			continue
		}
		if _, err := os.Lstat(filepath.Join(p.top, name)); err != nil && isGone(err) {
			changes = append(changes, lookChange{name, old, lookFile{}, true, false})
		} else if _, ok := clean[name]; !ok {
			delete(l.files, name) // git ignores it now
		}
	}
	if len(changes) == 0 {
		return nil
	}
	slices.SortFunc(changes, func(a, b lookChange) int { return strings.Compare(a.path, b.path) })

	// Who else works now, or began while the files were read.
	var others []*stepCmd
	for k, c := range l.cmds {
		select {
		case <-c.ps.exited:
			delete(l.cmds, k)
		default:
			others = append(others, c)
		}
	}
	l.mu.Lock()
	for _, n := range l.queue {
		switch n.kind {
		case cmdBegan:
			others = append(others, &stepCmd{ps: n.ps, id: n.id, text: n.text})
		case turnBegan, turnEnded:
			for _, c := range ended {
				c.shared = c.shared || c.ps != n.ps
			}
		case fileEdited:
			takeAll = true
		}
	}
	l.mu.Unlock()
	alone := len(ended) == 1 && len(others) == 0 && !ended[0].shared && !h.othersWork(p.top, ended[0].ps)
	owned := map[*stepCmd][]lookChange{}
	for _, c := range changes {
		var by *stepCmd
		runs := false
		if alone {
			by = ended[0]
		} else {
			n := 0
			for i, x := range slices.Concat(ended, others) {
				if namesFile(x.text, p.top, c.path) {
					by, runs = x, i >= len(ended)
					n++
				}
			}
			if n != 1 {
				by, runs = nil, false
			}
		}
		if runs && !takeAll {
			continue // it can go on with the file: its own end counts it
		}
		if by != nil && !runs && !takeAll && p.changedSince(c, by.at.Add(-stepSlack)) {
			owned[by] = append(owned[by], c)
		}
		if c.there {
			l.files[c.path] = c.after
		} else {
			delete(l.files, c.path)
		}
	}
	for cmd, list := range owned {
		if len(list) <= maxStepFiles {
			if err := h.keepStep(p, cmd, list); err != nil {
				return err
			}
		}
	}
	return nil
}

// changedSince is false for a change from before the time at: the user made it, or a program in the background.
func (p *cpProject) changedSince(c lookChange, at time.Time) bool {
	if c.there && (c.was || c.after.ctime >= at.UnixNano()) {
		return c.after.ctime >= at.UnixNano()
	}
	// A deletion shows in the folder. A file can also come with a folder that moved here: its own times are old then.
	for dir := path.Dir(c.path); ; dir = path.Dir(dir) {
		fi, err := os.Lstat(filepath.Join(p.top, dir))
		if err == nil && lookFileOf(fi).ctime >= at.UnixNano() {
			return true
		}
		if dir == "." || (err == nil && !c.there) {
			return false
		}
	}
}

// namesFile is true when a command names a file of the project: by its name, or by the end of its path.
func namesFile(cmd, top, rel string) bool {
	for w := range strings.FieldsFuncSeq(cmd, func(r rune) bool {
		return !unicode.IsLetter(r) && !unicode.IsDigit(r) && !strings.ContainsRune("_-./+@%~", r)
	}) {
		w = path.Clean(strings.TrimRight(w, "."))
		if w == path.Join(top, rel) || w == path.Base(rel) {
			return true
		}
		for strings.HasPrefix(w, "../") {
			w = w[3:]
		}
		if strings.Contains(w, "/") && strings.HasSuffix("/"+rel, "/"+w) {
			return true
		}
	}
	return false
}

func lookFileOf(fi os.FileInfo) lookFile {
	f := lookFile{size: fi.Size(), mtime: fi.ModTime().UnixNano()}
	if st, ok := fi.Sys().(*syscall.Stat_t); ok {
		f.ctime, f.ino = st.Ctim.Nano(), st.Ino
	}
	return f
}

// openStore makes the store, with the list that the daily sweep looks for.
func (p *cpProject) openStore(ctx context.Context) error {
	if pathExists(filepath.Join(p.store, "mtty.json")) && pathExists(filepath.Join(p.store, "info", "attributes")) {
		return nil
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if err := p.init(ctx); err != nil || pathExists(filepath.Join(p.store, "mtty.json")) {
		return err
	}
	return p.save(nil)
}

// keepFile copies a file into the store. there: it is a file. One that is too large, or for which room is not enough, has no blob.
func (p *cpProject) keepFile(rel string, room *int64) (f lookFile, there bool, err error) {
	r, err := os.OpenFile(filepath.Join(p.top, rel), os.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0)
	if err != nil {
		fi, statErr := os.Lstat(filepath.Join(p.top, rel))
		if statErr != nil || !fi.Mode().IsRegular() {
			return f, false, nil
		}
		return lookFileOf(fi), true, nil // no right to read it
	}
	defer r.Close()
	fi, err := r.Stat()
	if err != nil || !fi.Mode().IsRegular() {
		return f, false, err
	}
	if f = lookFileOf(fi); f.size > maxTurnText || f.size > *room {
		return f, true, nil
	}
	data, err := io.ReadAll(io.LimitReader(r, maxTurnText+1))
	if err != nil || len(data) > maxTurnText {
		return f, true, nil
	}
	*room -= int64(len(data))
	f.blob, err = p.writeBlob(data)
	return f, true, err
}

// writeBlob is `git hash-object -w` with no process for each file.
func (p *cpProject) writeBlob(data []byte) (string, error) {
	head := fmt.Appendf(nil, "blob %d\x00", len(data))
	sum := sha1.New()
	sum.Write(head)
	sum.Write(data)
	id := hex.EncodeToString(sum.Sum(nil))
	file := filepath.Join(p.store, "objects", id[:2], id[2:])
	if now := time.Now(); os.Chtimes(file, now, now) == nil { // there already: gc sees it as new
		return id, nil
	}
	var b bytes.Buffer
	z := zlib.NewWriter(&b)
	_, _ = z.Write(head)
	_, _ = z.Write(data)
	if err := z.Close(); err != nil {
		return "", err
	}
	return id, writeAtomicFile(file, b.Bytes(), 0o444)
}

// takeFromGit copies the texts before the changes out of the git of the user. A blob that is not the file as it was on the disk (git
// changed its line ends, or a filter did) is no text to compare with.
func (p *cpProject) takeFromGit(ctx context.Context, list []lookChange) error {
	var ask bytes.Buffer
	for _, c := range list {
		if c.before.inGit && c.before.size <= maxTurnText {
			ask.WriteString(c.before.blob + "\n")
		}
	}
	var out []byte
	if ask.Len() > 0 {
		var err error
		if out, err = cpGit(ctx, p.top, "", ask.Bytes(), "cat-file", "--batch"); err != nil {
			return err
		}
	}
	for i := range list {
		f := &list[i].before
		if !f.inGit {
			continue
		}
		asked := f.size <= maxTurnText
		f.blob, f.inGit = "", false
		if !asked {
			continue
		}
		head, rest, _ := bytes.Cut(out, []byte("\n"))
		w := strings.Fields(string(head))
		if len(w) != 3 { // "<id> missing"
			out = rest
			continue
		}
		n, err := strconv.Atoi(w[2])
		if err != nil || n >= len(rest) {
			return errors.New("git cat-file: a short answer")
		}
		if int64(n) == f.size {
			if f.blob, err = p.writeBlob(rest[:n]); err != nil {
				return err
			}
		}
		out = rest[n+1:]
	}
	return nil
}

// keepStep keeps what a command changed. The texts are two trees, with the number of the file as the name.
func (h *Hub) keepStep(p *cpProject, cmd *stepCmd, list []lookChange) error {
	s := h.sessionByName(cmd.ps.name)
	if s == nil || s.Gen != cmd.ps.gen {
		return nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := p.takeFromGit(ctx, list); err != nil {
		return err
	}
	list = slices.DeleteFunc(list, func(c lookChange) bool {
		return c.was && c.there && c.before.blob != "" && c.before.blob == c.after.blob
	})
	if len(list) == 0 {
		return nil
	}
	files := make([]cpChange, len(list))
	var old, now bytes.Buffer
	for i, c := range list {
		files[i] = cpChange{Path: c.path, Binary: true, Deleted: !c.there}
		if (c.was && c.before.blob == "") || (c.there && c.after.blob == "") {
			continue
		}
		if c.was {
			fmt.Fprintf(&old, "100644 blob %s\t%d\n", c.before.blob, i)
		}
		if c.there {
			fmt.Fprintf(&now, "100644 blob %s\t%d\n", c.after.blob, i)
		}
	}
	old.WriteByte('\n')
	now.WriteByte('\n')
	out, err := p.own(ctx, append(old.Bytes(), now.Bytes()...), "mktree", "--batch")
	if err != nil {
		return err
	}
	trees := strings.Fields(string(out))
	if len(trees) != 2 {
		return errors.New("git mktree: no two trees")
	}
	if out, err = p.own(ctx, nil, "diff-tree", "-z", "--no-renames", "--numstat", trees[0], trees[1]); err != nil {
		return err
	}
	for _, row := range split0(out) {
		f := strings.SplitN(row, "\t", 3)
		if len(f) != 3 {
			continue
		}
		i, _ := strconv.Atoi(f[2])
		add, err := strconv.Atoi(f[0])
		del, _ := strconv.Atoi(f[1])
		files[i].Added, files[i].Removed, files[i].Binary = add, del, err != nil
	}
	var rb [4]byte
	_, _ = rand.Read(rb[:])
	rec := checkpointRecord{ID: fmt.Sprintf("%d-%x", time.Now().UnixMilli(), rb), At: time.Now().UnixMilli(), Text: cmd.id, After: true, Files: files}
	rec.Chat, _ = chatIDOf(s.JSONLFile).(string)
	rec.Chat = cmp.Or(rec.Chat, checkpointKey(*s))
	refs := fmt.Sprintf("create refs/cp/%s %s\ncreate %s %s\n", rec.ID, trees[0], afterRef(rec.ID), trees[1])
	if _, err = p.own(ctx, []byte(refs), "update-ref", "--stdin"); err != nil {
		return err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	keep, gone := splitOldSteps(append(p.steps(), rec), time.Now().UnixMilli())
	if err := p.saveSteps(keep); err != nil {
		return err
	}
	cpVersion.Add(1)
	h.spawn("step changes", func() { // the daily gc takes a while
		p.mu.Lock()
		defer p.mu.Unlock()
		ctx, cancel := context.WithTimeout(context.Background(), checkpointPatient)
		defer cancel()
		p.prune(ctx, gone, time.Now().UnixMilli())
	})
	return nil
}

// steps is the list of the commands that changed files. Text is the tool call. p.mu is held, or the reader takes what is there.
func (p *cpProject) steps() []checkpointRecord {
	var meta checkpointMeta
	ceReadJSON(filepath.Join(p.store, "mtty-steps.json"), &meta)
	return meta.List
}

func (p *cpProject) saveSteps(list []checkpointRecord) error {
	return ceWriteJSONAtomic(filepath.Join(p.store, "mtty-steps.json"), checkpointMeta{Top: p.top, List: list})
}

func splitOldSteps(list []checkpointRecord, now int64) (keep, gone []checkpointRecord) {
	n := max(0, len(list)-maxSteps)
	for n < len(list) && list[n].At+checkpointKeepMs < now {
		n++
	}
	return list[n:], list[:n]
}

// stepsOf gives the changed files of each command of a chat, by its tool call.
func (h *Hub) stepsOf(sess SessionInfo) map[string][]cpChange {
	out := map[string][]cpChange{}
	p, err := h.checkpointProject(sess.Path)
	if err != nil {
		return out
	}
	id, _ := chatIDOf(sess.JSONLFile).(string)
	for _, r := range p.steps() {
		if r.Chat == checkpointKey(sess) || (id != "" && r.Chat == id) {
			out[r.Text] = r.Files
		}
	}
	return out
}

// stepDiff gives the text of a file before and after the command tool. p.mu is held.
func (p *cpProject) stepDiff(ctx context.Context, sess SessionInfo, tool, name string) (before, after cpBlob, err error) {
	id, _ := chatIDOf(sess.JSONLFile).(string)
	for _, r := range slices.Backward(p.steps()) {
		if r.Text != tool || (r.Chat != checkpointKey(sess) && (id == "" || r.Chat != id)) {
			continue
		}
		i := slices.IndexFunc(r.Files, func(c cpChange) bool { return c.Path == name })
		if i < 0 {
			break
		}
		if before, err = p.blob(ctx, "refs/cp/"+r.ID, strconv.Itoa(i)); err == nil {
			after, err = p.blob(ctx, afterRef(r.ID), strconv.Itoa(i))
		}
		if err == nil && before.oid == "" && after.oid == "" {
			err = errTooLarge
		}
		return before, after, err
	}
	return before, after, errOldChanges
}

type runningCmd struct {
	cmd        string
	startedAt  time.Time
	background bool
}

func (s *streamState) noteRunningCmd(id, name, cmd string, background bool, at time.Time) {
	if id == "" || name != "Bash" {
		return
	}
	if s.runningCmds == nil {
		s.runningCmds = map[string]runningCmd{}
	}
	if prev, ok := s.runningCmds[id]; ok {
		at = prev.startedAt
		if cmd == "" {
			cmd = prev.cmd
		}
		background = background || prev.background
	}
	if background || isDelegateCmd(cmd) {
		s.runningCmds[id] = runningCmd{cmd: cmd, startedAt: at, background: true}
		s.notes = append(s.notes, stepNote{kind: cmdDropped, id: id})
		return
	}
	s.runningCmds[id] = runningCmd{cmd: cmd, startedAt: at}
	s.notes = append(s.notes, stepNote{kind: cmdBegan, id: id, text: cmd, at: at})
}

// noteEdit notes an edit that begins. s.mu is held, as in noteStepEnd.
func (s *streamState) noteEdit(id, name, file string) {
	if id == "" || !slices.Contains([]string{"Edit", "MultiEdit", "Write", "NotebookEdit"}, name) {
		return
	}
	if s.edits == nil {
		s.edits = map[string]string{}
	}
	s.edits[id] = file
}

// noteStepEnd is before the call leaves runningCmds.
func (s *streamState) noteStepEnd(id string, at time.Time) {
	if _, ok := s.runningCmds[id]; ok {
		s.notes = append(s.notes, stepNote{kind: cmdEnded, id: id, at: at})
	}
	if file, ok := s.edits[id]; ok {
		delete(s.edits, id)
		s.notes = append(s.notes, stepNote{kind: fileEdited, id: id, at: at, text: file})
	}
}

// takeNotes gives the notes since the last call.
func (s *streamState) takeNotes() []stepNote {
	s.mu.Lock()
	defer s.mu.Unlock()
	l := s.notes
	s.notes = nil
	return l
}

// isDelegateCmd reports whether a shell command invokes mtty-delegate (which has its own Stop button).
func isDelegateCmd(cmd string) bool {
	if !strings.Contains(cmd, "mtty-delegate") {
		return false
	}
	for _, tok := range strings.FieldsFunc(cmd, func(r rune) bool {
		return r == ' ' || r == '\t' || r == '\n' || r == ';' || r == '&' || r == '|' || r == '(' || r == ')' || r == '\'' || r == '"' || r == '`'
	}) {
		if filepath.Base(tok) == "mtty-delegate" {
			return true
		}
	}
	return false
}
