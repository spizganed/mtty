package main

import (
	"bytes"
	"context"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

// What a turn changed: the files at its end against the checkpoint before it. So it counts each change, also those of a script, a
// formatter or a build. The names of the edit tools are not asked.

const (
	maxTurnFiles = 200
	// A larger file has its counts, but no text to show.
	maxTurnText = 400 << 10
	// Changes with fewer lines between them are one.
	hunkGap = 3
)

var (
	errOldChanges = errors.New("These changes are too old to show.")
	errTooLarge   = errors.New("This file is too large to show here.")
	hunkRe        = regexp.MustCompile(`^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@`)
)

// cpChange is one file of a turn. Binary: it has no lines to count. Deleted: the file was removed in the turn.
type cpChange struct {
	Path    string `json:"path"`
	Added   int    `json:"added"`
	Removed int    `json:"removed"`
	Binary  bool   `json:"binary,omitempty"`
	Deleted bool   `json:"deleted,omitempty"`
}

func afterRef(id string) string { return "refs/cp/" + id + "-after" }

// noteTurnChanges keeps the files as the turn that just ended left them. Nothing when another agent works in the project, or when its
// own helpers go on: their changes would count for this turn.
func (h *Hub) noteTurnChanges(s *SessionInfo) {
	p, err := h.checkpointProject(s.Path)
	if err != nil || pathExists(p.offFile()) {
		return
	}
	id, _ := chatIDOf(s.JSONLFile).(string)
	key := checkpointKey(*s)
	p.mu.Lock()
	defer p.mu.Unlock()
	list := p.meta().List
	n := len(list) - 1
	// The newest checkpoint of the project is the one before this turn, or somebody else came in between.
	if n < 0 || list[n].Text == "" || list[n].After || (list[n].Chat != id && list[n].Chat != key) {
		return
	}
	if now := h.sessionByName(s.Name); now == nil || now.Gen != s.Gen || now.Busy || h.worksIn(p.top, s.Name) {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), checkpointPatient)
	defer cancel()
	tree, left, err := p.snapshot(ctx, nil)
	if err != nil {
		p.forgetIndex()
		h.logError("turn changes", err.Error())
		return
	}
	// A turn that began meanwhile can have its files in the tree already.
	if now := h.sessionByName(s.Name); now == nil || now.Busy {
		return
	}
	rec := list[n].ID
	files, err := p.changed(ctx, rec, tree, left)
	if err == nil {
		_, err = p.own(ctx, nil, "update-ref", afterRef(rec), tree)
	}
	if err == nil {
		list[n].After, list[n].Files = true, files
		err = p.save(list)
	}
	if err != nil {
		h.logError("turn changes", err.Error())
		return
	}
	cpVersion.Add(1)
}

// changed lists the files that differ between checkpoint id and tree. left: files that are there, but in no checkpoint.
func (p *cpProject) changed(ctx context.Context, id, tree string, left []string) ([]cpChange, error) {
	out, err := p.own(ctx, nil, "diff-tree", "-r", "-z", "--no-renames", "--raw", "--numstat", "refs/cp/"+id, tree)
	if err != nil {
		return nil, err
	}
	deleted := map[string]bool{}
	var files []cpChange
	lines := split0(out)
	for len(lines) > 1 && strings.HasPrefix(lines[0], ":") { // the raw part comes first: ":<modes> <ids> <status>", then the path
		if strings.HasSuffix(lines[0], " D") {
			deleted[lines[1]] = true
		}
		lines = lines[2:]
	}
	for _, line := range lines {
		f := strings.SplitN(line, "\t", 3)
		if len(f) != 3 || slices.Contains(left, f[2]) || !utf8.ValidString(f[2]) {
			continue
		}
		add, addErr := strconv.Atoi(f[0])
		del, _ := strconv.Atoi(f[1])
		files = append(files, cpChange{Path: f[2], Added: add, Removed: del, Binary: addErr != nil, Deleted: deleted[f[2]]})
		if len(files) == maxTurnFiles {
			break
		}
	}
	return files, nil
}

// changesOf gives the changed files of each user item that has a checkpoint and a finished turn: marks of checkpointsOf.
func (h *Hub) changesOf(sess SessionInfo, marks map[string]string) map[string][]cpChange {
	out := map[string][]cpChange{}
	p, err := h.checkpointProject(sess.Path)
	if err != nil || len(marks) == 0 {
		return out
	}
	done := map[string][]cpChange{}
	for _, r := range p.meta().List {
		if r.After {
			done[r.ID] = append([]cpChange{}, r.Files...)
		}
	}
	for item, id := range marks {
		if files, ok := done[id]; ok {
			out[item] = files
		}
	}
	return out
}

// turnDiff gives the text of one file before and after a turn, or a command (id "step:<tool call>"). A file that was not there is empty.
func (h *Hub) turnDiff(session, id, path string) (Msg, error) {
	p, err := h.checkpointProject(h.sessionCwd(session, ""))
	if err != nil {
		return nil, errOldChanges
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	var before, after cpBlob
	if tool, ok := strings.CutPrefix(id, "step:"); ok {
		s := h.sessionByName(session)
		if s == nil {
			return nil, errOldChanges
		}
		before, after, err = p.stepDiff(ctx, *s, tool, path)
	} else if !p.turnHas(id, path) {
		return nil, errOldChanges
	} else if before, err = p.blob(ctx, "refs/cp/"+id, path); err == nil {
		after, err = p.blob(ctx, afterRef(id), path)
	}
	if err != nil {
		return nil, err
	}
	return Msg{"t": "turn-diff", "session": session, "id": id, "path": path, "before": showText(before.data), "after": showText(after.data)}, nil
}

// turnHas is true when the turn after checkpoint id changed the file path.
func (p *cpProject) turnHas(id, path string) bool {
	return slices.ContainsFunc(p.meta().List, func(r checkpointRecord) bool {
		return r.ID == id && r.After && slices.ContainsFunc(r.Files, func(c cpChange) bool { return c.Path == path })
	})
}

// cpBlob is a file of a checkpoint. oid "": it was not there.
type cpBlob struct {
	mode, oid string
	data      []byte
}

func (p *cpProject) blob(ctx context.Context, ref, path string) (cpBlob, error) {
	// The list of the tree says if the file is there: an error of git is then an error.
	row, err := p.own(ctx, nil, "ls-tree", "-z", "-l", ref, "--", path)
	if err != nil || len(row) == 0 {
		return cpBlob{}, err
	}
	head, _, _ := strings.Cut(string(row), "\t")
	f := strings.Fields(head)
	if len(f) != 4 {
		return cpBlob{}, errOldChanges
	}
	if size, _ := strconv.Atoi(f[3]); size > maxTurnText {
		return cpBlob{}, errTooLarge
	}
	b, err := p.own(ctx, nil, "cat-file", "blob", f[2])
	if err == nil && bytes.IndexByte(b, 0) >= 0 {
		err = errors.New("This file is not text.")
	}
	return cpBlob{f[0], f[2], b}, err
}

func showText(b []byte) string { return strings.ToValidUTF8(string(b), "\uFFFD") }

// lineSpan is one difference of two texts: lines from at (0 is the first) in the old and in the new one.
type lineSpan struct{ oldAt, oldN, newAt, newN int }

func (p *cpProject) spans(ctx context.Context, from, to string, gap int) ([]lineSpan, error) {
	out, err := p.own(ctx, nil, "diff", "--text", "--no-ext-diff", "--no-textconv", "--no-color", "--no-indent-heuristic", "-U0", "--inter-hunk-context="+strconv.Itoa(gap), from, to)
	if err != nil {
		return nil, err
	}
	var l []lineSpan
	for line := range bytes.Lines(out) {
		m := hunkRe.FindSubmatch(line)
		if m == nil {
			continue
		}
		at := func(i int) (at, n int) {
			at, _ = strconv.Atoi(string(m[i]))
			if n = 1; len(m[i+1]) > 0 {
				n, _ = strconv.Atoi(string(m[i+1]))
			}
			if n > 0 { // with no lines git names the line before
				at--
			}
			return at, n
		}
		var s lineSpan
		s.oldAt, s.oldN = at(1)
		s.newAt, s.newN = at(3)
		l = append(l, s)
	}
	return l, nil
}

// Where a change of a turn stands in the file on the disk.
const (
	hunkIn      = "in"      // as the turn left it
	hunkOut     = "out"     // as it was before the turn: undone
	hunkChanged = "changed" // neither: somebody changed these lines since
)

// turnHunk is one change of a file. from and to are its lines on the disk.
type turnHunk struct {
	lineSpan
	from, to int
	state    string
}

// fileReview is a file that a turn changed, with its text on the disk now. whole: the turn made or deleted the file, and that is its
// one change.
type fileReview struct {
	abs                   string
	before, after         cpBlob
	disk                  []byte
	info                  os.FileInfo // nil: the file is not there
	oldL, newL, diskLines [][]byte
	whole                 bool
	hunks                 []turnHunk
}

func splitLines(b []byte) [][]byte { return slices.Collect(bytes.Lines(b)) }

func sameLines(a, b [][]byte) bool { return slices.EqualFunc(a, b, bytes.Equal) }

// readPlain reads a file of the project. info nil: it is not there. A link, or a path behind one, leads out of the project.
func (p *cpProject) readPlain(path string) (data []byte, info os.FileInfo, err error) {
	abs := p.top
	for _, part := range strings.Split(path, "/") {
		if info != nil && !info.IsDir() {
			return nil, nil, errors.New("This file changed since then.")
		}
		abs = filepath.Join(abs, part)
		if info, err = os.Lstat(abs); errors.Is(err, fs.ErrNotExist) {
			return nil, nil, nil
		} else if err != nil {
			return nil, nil, err
		}
		if info.Mode()&os.ModeSymlink != 0 {
			return nil, nil, errors.New("This file is a link.")
		}
	}
	if !info.Mode().IsRegular() || info.Size() > checkpointMaxFile {
		return nil, nil, errors.New("This file changed since then.")
	}
	data, err = os.ReadFile(abs)
	return data, info, err
}

// review compares the file of a turn with the disk.
func (p *cpProject) review(ctx context.Context, id, path string) (*fileReview, error) {
	if !p.turnHas(id, path) {
		return nil, errOldChanges
	}
	r := &fileReview{abs: filepath.Join(p.top, path)}
	var err error
	if r.before, err = p.blob(ctx, "refs/cp/"+id, path); err != nil {
		return nil, err
	}
	if r.after, err = p.blob(ctx, afterRef(id), path); err != nil {
		return nil, err
	}
	if r.before.mode == "120000" || r.after.mode == "120000" {
		return nil, errors.New("This file is a link.")
	}
	if r.disk, r.info, err = p.readPlain(path); err != nil {
		return nil, err
	}
	r.oldL, r.newL, r.diskLines = splitLines(r.before.data), splitLines(r.after.data), splitLines(r.disk)
	if r.whole = r.before.oid == "" || r.after.oid == ""; r.whole {
		is := func(b cpBlob) bool { return (b.oid != "") == (r.info != nil) && bytes.Equal(b.data, r.disk) }
		h := turnHunk{lineSpan{0, len(r.oldL), 0, len(r.newL)}, 0, len(r.diskLines), hunkChanged}
		if is(r.after) {
			h.state = hunkIn
		} else if is(r.before) {
			h.state = hunkOut
		}
		r.hunks = []turnHunk{h}
		return r, nil
	}
	spans, err := p.spans(ctx, r.before.oid, r.after.oid, hunkGap)
	if err != nil {
		return nil, err
	}
	var since []lineSpan // from the end of the turn to the disk
	if r.info != nil && !bytes.Equal(r.disk, r.after.data) {
		oid, err := p.own(ctx, r.disk, "hash-object", "-w", "--stdin")
		if err != nil {
			return nil, err
		}
		if since, err = p.spans(ctx, r.after.oid, strings.TrimSpace(string(oid)), 0); err != nil {
			return nil, err
		}
	}
	for _, s := range spans {
		h := turnHunk{lineSpan: s, state: hunkChanged}
		var ok bool
		if h.from, h.to, ok = placeOf(s, len(r.newL), since, len(r.diskLines)); ok && r.info != nil {
			switch now := r.diskLines[h.from:h.to]; {
			case sameLines(now, r.newL[s.newAt:s.newAt+s.newN]):
				h.state = hunkIn
			case sameLines(now, r.oldL[s.oldAt:s.oldAt+s.oldN]):
				h.state = hunkOut
			}
		}
		r.hunks = append(r.hunks, h)
	}
	return r, nil
}

// placeOf gives the lines on the disk between the two neighbors of a change: the line above it and the line below it. ok is false
// when a neighbor changed too: then nobody knows the place. since: what changed between the text of the turn (lines long) and the disk.
func placeOf(s lineSpan, lines int, since []lineSpan, disk int) (from, to int, ok bool) {
	now := func(line int) (int, bool) {
		moved := 0
		for _, c := range since {
			if line < c.oldAt {
				break
			}
			if line < c.oldAt+c.oldN {
				return 0, false
			}
			moved = c.newAt + c.newN - c.oldAt - c.oldN
		}
		return line + moved, true
	}
	ok, to = true, disk
	if s.newAt > 0 {
		if from, ok = now(s.newAt - 1); !ok {
			return 0, 0, false
		}
		from++
	}
	if end := s.newAt + s.newN; end < lines {
		to, ok = now(end)
	}
	return from, to, ok && from <= to
}

// message is the `turn-hunks` reply: each change with up to 3 lines around it.
func (r *fileReview) message(session, id, path string) Msg {
	hunks := []Msg{}
	for _, h := range r.hunks {
		above, below := r.oldL[max(0, h.oldAt-3):h.oldAt], r.oldL[h.oldAt+h.oldN:min(len(r.oldL), h.oldAt+h.oldN+3)]
		text := func(l [][]byte) string { return showText(bytes.Join(slices.Concat(above, l, below), nil)) }
		hunks = append(hunks, Msg{"before": text(r.oldL[h.oldAt : h.oldAt+h.oldN]), "after": text(r.newL[h.newAt : h.newAt+h.newN]), "state": h.state})
	}
	return Msg{"t": "turn-hunks", "session": session, "id": id, "path": path, "hunks": hunks}
}

// turnHunksReply answers `turn-hunks` (the changes of a file) and `turn-hunk` (undo the ones of `ns`, or bring them back).
func (h *Hub) turnHunksReply(t string, m Msg) Msg {
	session, id, path := m.Str("session"), m.Str("id"), m.Str("path")
	var r Msg
	var err error
	if t == "turn-hunk" {
		ns := []int{}
		for _, n := range listOf(m["ns"]) {
			f, _ := n.(float64)
			ns = append(ns, int(f))
		}
		r, err = h.setHunks(session, id, path, ns, isTruthy(m["undo"]))
	} else {
		r, err = h.turnHunks(session, id, path)
	}
	if err != nil {
		return Msg{"t": "turn-hunks", "session": session, "id": id, "path": path, "error": err.Error()}
	}
	return r
}

func (h *Hub) turnHunks(session, id, path string) (Msg, error) {
	p, err := h.checkpointProject(h.sessionCwd(session, ""))
	if err != nil {
		return nil, errOldChanges
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	r, err := p.review(ctx, id, path)
	if err != nil {
		return nil, err
	}
	return r.message(session, id, path), nil
}

// setHunks takes the changes ns of a file out of the file on the disk (undo), or puts them in again, in one write. All other lines
// stay. A change whose lines are not exactly those of the turn, or those before it, stays too; with nothing else to do that is an error.
func (h *Hub) setHunks(session, id, path string, ns []int, undo bool) (Msg, error) {
	p, done, err := h.openCheckpoint(session, id)
	if err != nil {
		return nil, err
	}
	defer done()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	r, err := p.review(ctx, id, path)
	if err != nil {
		return nil, err
	}
	if len(ns) == 0 || slices.Min(ns) < 0 || slices.Max(ns) >= len(r.hunks) {
		return nil, errOldChanges
	}
	from, to := hunkIn, r.after
	if undo {
		to = r.before
	} else {
		from = hunkOut
	}
	var parts [][]byte // the new lines of the file
	at, moved, changed := 0, false, false
	for n, x := range r.hunks {
		if !slices.Contains(ns, n) {
			continue
		}
		changed = changed || x.state == hunkChanged
		if x.state != from {
			continue
		}
		part := r.newL[x.newAt : x.newAt+x.newN]
		if undo {
			part = r.oldL[x.oldAt : x.oldAt+x.oldN]
		}
		parts = slices.Concat(parts, r.diskLines[at:x.from], part)
		at, moved = x.to, true
	}
	if !moved {
		if changed {
			return nil, errors.New("These lines changed since then.")
		}
		return r.message(session, id, path), nil
	}
	// Git took a moment: an editor can have saved the file meanwhile.
	if now, info, err := p.readPlain(path); err != nil {
		return nil, err
	} else if (info == nil) != (r.info == nil) || !bytes.Equal(now, r.disk) {
		return nil, errors.New("The file changed in the meantime. Try again.")
	}
	switch {
	case r.whole && to.oid == "":
		err = os.Remove(r.abs)
	case r.whole:
		perm := os.FileMode(0o644)
		if to.mode == "100755" {
			perm = 0o755
		}
		if err = os.MkdirAll(filepath.Dir(r.abs), 0o755); err == nil {
			err = writeAtomicFile(r.abs, to.data, perm)
		}
	default:
		err = writeAtomicFile(r.abs, bytes.Join(slices.Concat(parts, r.diskLines[at:]), nil), r.info.Mode().Perm())
	}
	if err != nil {
		return nil, err
	}
	h.noteRewind(session, "none", "change") // the agent does not know: the next message tells it
	if r, err = p.review(ctx, id, path); err != nil {
		return nil, err
	}
	return r.message(session, id, path), nil
}
