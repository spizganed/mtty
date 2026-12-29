package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// hunkTurn makes a project with the files of before, a checkpoint, and a turn that leaves the files of after. nil: no such file.
func hunkTurn(t *testing.T, before, after map[string]*string) (h *Hub, dir, id string) {
	t.Helper()
	h = coreHub(t)
	dir = filepath.Join(h.home, "projects", "p")
	put := func(files map[string]*string) {
		for name, text := range files {
			f := filepath.Join(dir, name)
			_ = os.MkdirAll(filepath.Dir(f), 0o755)
			if text == nil {
				_ = os.Remove(f)
			} else if err := os.WriteFile(f, []byte(*text), 0o644); err != nil {
				t.Fatal(err)
			}
		}
	}
	put(before)
	coreGit(t, dir, "init", "-q")
	s := &SessionInfo{Name: "s", Path: dir, Window: "codex", Headless: true}
	h.sessions["s"] = s
	cp, err := h.checkpointSnapshot("s", "", checkpointKey(*s), "words")
	if err != nil {
		t.Fatal(err)
	}
	put(after)
	h.noteTurnChanges(s)
	return h, dir, cp.ID
}

func hunkStates(m Msg) string {
	l, _ := m["hunks"].([]Msg)
	var s []string
	for _, h := range l {
		s = append(s, h.Str("state"))
	}
	return strings.Join(s, " ")
}

func TestHunkUndoAndRedo(t *testing.T) {
	str := func(s string) *string { return &s }
	mid := strings.Repeat("same\n", 6) + "x\ny\nz\n"
	for _, c := range []struct{ name, before, after, first string }{ // first: the file with only its first change undone
		{"two changes", "a\n" + mid + "b\n", "A\nA2\n" + mid + "B\n", "a\n" + mid + "B\n"},
		{"lines removed", "a\nb\n" + mid + "c\n", "b\n" + mid + "C\n", "a\nb\n" + mid + "C\n"},
		{"lines added", "1\n2\n3\n4\n5\n6\n", "1\n2\nnew\n3\n4\n5\n6\nend\n", "1\n2\n3\n4\n5\n6\nend\n"},
		{"windows line ends", "a\r\n" + mid + "b\r\n", "A\r\n" + mid + "B\r\n", "a\r\n" + mid + "B\r\n"},
		{"no last newline before", "one\n" + mid + "end", "one\n" + mid + "end\nmore\n", "one\n" + mid + "end"},
		{"no last newline after", "one\n" + mid + "end\n", "one\n" + mid + "end", "one\n" + mid + "end\n"},
		{"all of it goes", "a\n", "", "a\n"},
		{"an empty file gets text", "", "a\nb", ""},
	} {
		t.Run(c.name, func(t *testing.T) {
			h, dir, id := hunkTurn(t, map[string]*string{"d/f": &c.before}, map[string]*string{"d/f": &c.after})
			f := filepath.Join(dir, "d/f")
			if err := os.Chmod(f, 0o750); err != nil {
				t.Fatal(err)
			}
			read := func() string { b, _ := os.ReadFile(f); return string(b) }
			r, err := h.turnHunks("s", id, "d/f")
			if err != nil || strings.Contains(hunkStates(r), "o") || hunkStates(r) == "" {
				t.Fatalf("%v %v", r, err)
			}
			n := len(strings.Fields(hunkStates(r)))
			if _, err := h.setHunks("s", id, "d/f", []int{0}, true); err != nil || read() != c.first {
				t.Fatalf("first undone: %q %v", read(), err)
			}
			for i := n - 1; i >= 0; i-- { // the first one again: nothing happens
				if _, err := h.setHunks("s", id, "d/f", []int{i}, true); err != nil {
					t.Fatal(i, err)
				}
			}
			same(t, "all undone", read(), c.before)
			for i := range n {
				if r, err = h.setHunks("s", id, "d/f", []int{i}, false); err != nil {
					t.Fatal(i, err)
				}
			}
			same(t, "all back", read(), c.after)
			same(t, "states", strings.Trim(hunkStates(r), "in "), "")
			if fi, _ := os.Stat(f); fi.Mode().Perm() != 0o750 {
				t.Error("the mode of the file:", fi.Mode())
			}
			if text, _ := h.withRewindNote("s", "x"); text == "x" {
				t.Error("the agent is not told")
			}
		})
	}
	t.Run("new, deleted and exec file", func(t *testing.T) {
		h, dir, id := hunkTurn(t, map[string]*string{"new/f": nil, "old/f": str("keep\nme"), "empty": nil},
			map[string]*string{"new/f": str("made\n"), "old/f": nil, "empty": str("")})
		for _, x := range []struct{ path, after string }{{"new/f", "made\n"}, {"empty", ""}} {
			f := filepath.Join(dir, x.path)
			if _, err := h.setHunks("s", id, x.path, []int{0}, true); err != nil || pathExists(f) {
				t.Error(x.path, "a new file stays:", err)
			}
			if _, err := h.setHunks("s", id, x.path, []int{0}, false); err != nil {
				t.Error(err)
			}
			if b, err := os.ReadFile(f); err != nil || string(b) != x.after {
				t.Error(x.path, string(b), err)
			}
		}
		_ = os.Remove(filepath.Join(dir, "old")) // its folder can be gone too
		if _, err := h.setHunks("s", id, "old/f", []int{0}, true); err != nil {
			t.Fatal(err)
		}
		if b, _ := os.ReadFile(filepath.Join(dir, "old/f")); string(b) != "keep\nme" {
			t.Errorf("%q", b)
		}
		if _, err := h.setHunks("s", id, "old/f", []int{0}, false); err != nil || pathExists(filepath.Join(dir, "old/f")) {
			t.Error("the delete does not come back:", err)
		}
	})
}

func TestHunkRefusesWhatChangedSince(t *testing.T) {
	mid := "1\n2\n3\n4\n5\n6\n7\n8\n"
	before, after := "a\n"+mid+"b\n", "A\n"+mid+"B\n"
	h, dir, id := hunkTurn(t, map[string]*string{"f": &before, "g": nil}, map[string]*string{"f": &after, "g": &after})
	f, g := filepath.Join(dir, "f"), filepath.Join(dir, "g")
	set := func(file, text string) {
		if err := os.WriteFile(file, []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	refuses := func(what, file string, n int, undo bool) {
		t.Helper()
		was, _ := os.ReadFile(file)
		if _, err := h.setHunks("s", id, filepath.Base(file), []int{n}, undo); err == nil {
			t.Error("no error:", what)
		}
		if now, _ := os.ReadFile(file); string(now) != string(was) {
			t.Errorf("%s: %q", what, now)
		}
	}
	// Another place of the file changed: the lines moved, and the change of the user stays.
	set(f, "A\n1\n2\n3\nmine\nmine too\n4\n5\n6\n7\n8\nB\n")
	if _, err := h.setHunks("s", id, "f", []int{1}, true); err != nil {
		t.Fatal(err)
	}
	b, _ := os.ReadFile(f)
	same(t, "moved lines", string(b), "A\n1\n2\n3\nmine\nmine too\n4\n5\n6\n7\n8\nb\n")

	set(f, "A \n"+mid+"B\n")
	refuses("a space more", f, 0, true)
	set(f, "A\r\n"+mid+"B\n")
	refuses("another line end", f, 0, true)
	set(f, "A\n"+mid+"B")
	refuses("the last newline is gone", f, 1, true)
	set(f, "A\nX\n2\n3\n4\n5\n6\n7\n8\nB\n")
	refuses("the line below changed", f, 0, true)
	set(f, after)
	refuses("no such change", f, 2, true)
	refuses("no such change", f, -1, true)
	set(g, after+"mine\n")
	refuses("a new file with work of the user", g, 0, true)
	_ = os.Remove(f)
	if _, err := h.setHunks("s", id, "f", []int{0}, true); err == nil || pathExists(f) {
		t.Error("a file that is gone")
	}
	// A link leads out of the project.
	out := filepath.Join(h.home, "out")
	set(out, after)
	if err := os.Symlink(out, f); err != nil {
		t.Fatal(err)
	}
	refuses("a link", f, 0, true)
	if _, err := h.setHunks("s", id, "../out", []int{0}, true); err == nil {
		t.Error("a path out of the project")
	}
	_ = os.Remove(f)
	set(f, after)
	h.sessions["s"].Busy = true
	refuses("the agent works", f, 0, true)
}

func TestHunksOfAFileAtOnce(t *testing.T) {
	mid := "1\n2\n3\n4\n5\n6\n"
	before, after := "a\n"+mid+"b\n"+mid+"c\nd\n"+mid+"e", "A\nA2\n"+mid+"B\n"+mid+"d\n"+mid+"E\n"
	h, dir, id := hunkTurn(t, map[string]*string{"f": &before}, map[string]*string{"f": &after})
	f := filepath.Join(dir, "f")
	read := func() string { b, _ := os.ReadFile(f); return string(b) }
	ask := func(undo bool, ns ...any) Msg {
		return h.turnHunksReply("turn-hunk", Msg{"session": "s", "id": id, "path": "f", "ns": ns, "undo": undo})
	}
	all := []any{0.0, 1.0, 2.0, 3.0}
	same(t, "states", hunkStates(ask(true, all...)), "out out out out")
	same(t, "all undone", read(), before)
	ask(false, all...)
	same(t, "all back", read(), after)

	// One that the user changed since stays, the others go back.
	mine := strings.Replace(after, "B\n", "mine\nmore\n", 1)
	if err := os.WriteFile(f, []byte(mine), 0o644); err != nil {
		t.Fatal(err)
	}
	same(t, "states with a changed one", hunkStates(ask(true, all...)), "out changed out out")
	same(t, "the others", read(), strings.Replace(before, "b\n", "mine\nmore\n", 1))
	if r := ask(true, 1.0); r["error"] == nil {
		t.Error("only a changed one, and no error")
	}
	ask(false, all...)
	same(t, "the others back", read(), mine)

	// A list that is wrong writes nothing.
	for _, ns := range [][]any{{}, {0.0, 9.0}, {-1.0, 0.0}} {
		if r := ask(true, ns...); r["error"] == nil || read() != mine {
			t.Errorf("%v: %v", ns, r)
		}
	}
}
