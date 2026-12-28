package main

import (
	"bytes"
	"context"
	"errors"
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
	out, err := p.own(ctx, nil, "diff-tree", "-r", "-z", "--no-renames", "--numstat", "refs/cp/"+id, tree)
	if err != nil {
		return nil, err
	}
	deleted := map[string]bool{}
	if delOut, err := p.own(ctx, nil, "diff-tree", "-r", "-z", "--no-renames", "--diff-filter=D", "--name-only", "refs/cp/"+id, tree); err == nil {
		for _, pth := range split0(delOut) {
			deleted[pth] = true
		}
	}
	var files []cpChange
	for _, line := range split0(out) {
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

// turnDiff gives the text of one file before and after a turn. A file that was not there is empty.
func (h *Hub) turnDiff(session, id, path string) (Msg, error) {
	gone := errors.New("These changes are too old to show.")
	p, err := h.checkpointProject(h.sessionCwd(session, ""))
	if err != nil {
		return nil, gone
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	i := slices.IndexFunc(p.meta().List, func(r checkpointRecord) bool {
		return r.ID == id && r.After && slices.ContainsFunc(r.Files, func(c cpChange) bool { return c.Path == path })
	})
	if i < 0 {
		return nil, gone
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	text := func(ref string) (string, error) {
		// The list of the tree says if the file is there: an error of git is then an error.
		row, err := p.own(ctx, nil, "ls-tree", "-z", "-l", ref, "--", path)
		if err != nil || len(row) == 0 {
			return "", err
		}
		head, _, _ := strings.Cut(string(row), "\t")
		f := strings.Fields(head)
		if len(f) != 4 {
			return "", gone
		}
		if size, _ := strconv.Atoi(f[3]); size > maxTurnText {
			return "", errors.New("This file is too large to show here.")
		}
		b, err := p.own(ctx, nil, "cat-file", "blob", f[2])
		if err == nil && bytes.IndexByte(b, 0) >= 0 {
			return "", errors.New("This file is not text.")
		}
		return strings.ToValidUTF8(string(b), "\uFFFD"), err
	}
	before, err := text("refs/cp/" + id)
	if err != nil {
		return nil, err
	}
	after, err := text(afterRef(id))
	if err != nil {
		return nil, err
	}
	return Msg{"t": "turn-diff", "session": session, "id": id, "path": path, "before": before, "after": after}, nil
}
