package main

import (
	"context"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"testing"
)

func TestProjectFilesGitIgnoreAndCap(t *testing.T) {
	dir := t.TempDir()
	runGit := func(args ...string) {
		t.Helper()
		cmd := exec.Command("git", append([]string{"-C", dir}, args...)...)
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("git %v: %v: %s", args, err, out)
		}
	}
	runGit("init", "-q")
	write := func(rel, body string) {
		t.Helper()
		p := filepath.Join(dir, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	write(".gitignore", "ignored.log\nbuild/\n")
	write("ignored.log", "secret")
	write("build/out.log", "artifact")
	write(".credentials.json", "{}")
	write("sub/auth.json", "{}")
	write("src/login.kt", "fun login() {}")
	write("src/UiDialog.kt", "fun dialog() {}")
	write("logs/readme.txt", "hi")
	for i := 0; i < 20; i++ {
		write(fmt.Sprintf("many/file-%02d.txt", i), "x")
	}

	// Clear cache before reading.
	projectFilesCacheMu.Lock()
	clear(projectFilesCache)
	projectFilesCacheMu.Unlock()

	files := listProjectFiles(context.Background(), dir)
	if slices.Contains(files, "ignored.log") || slices.Contains(files, "build/out.log") {
		t.Fatalf("expected .gitignore entries excluded, got %v", files)
	}
	if slices.Contains(files, ".credentials.json") || slices.Contains(files, "sub/auth.json") {
		t.Fatalf("expected agent login files excluded, got %v", files)
	}

	got := matchProjectFiles(files, "log", 15)
	if len(got) < 3 {
		t.Fatalf("expected at least 3 matches for 'log', got %v", got)
	}
	if got[0] != "src/login.kt" || got[1] != "src/UiDialog.kt" || got[2] != "logs/readme.txt" {
		t.Fatalf("unexpected ranking for 'log': %v", got)
	}

	capped := matchProjectFiles(files, "", 5)
	if len(capped) != 5 {
		t.Fatalf("expected cap of 5, got %d (%v)", len(capped), capped)
	}
}

func TestProjectFilesNonGitFallback(t *testing.T) {
	dir := t.TempDir()
	write := func(rel string) {
		t.Helper()
		p := filepath.Join(dir, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte("x"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	write(".claude/.credentials.json")
	write(".config/mtty/auth.json")
	write("node_modules/pkg/index.js")
	write("notes/todo.md")
	write("main.go")

	projectFilesCacheMu.Lock()
	clear(projectFilesCache)
	projectFilesCacheMu.Unlock()

	files := listProjectFiles(context.Background(), dir)
	for _, f := range files {
		if f == ".claude/.credentials.json" || f == ".config/mtty/auth.json" || f == "node_modules/pkg/index.js" {
			t.Fatalf("unexpected sensitive/ignored file in fallback walk: %s", f)
		}
	}
	if !slices.Contains(files, "main.go") || !slices.Contains(files, "notes/todo.md") {
		t.Fatalf("expected normal files in fallback walk, got %v", files)
	}
}

func TestTurnChangesMarksDeleted(t *testing.T) {
	dir := t.TempDir()
	keep := filepath.Join(dir, "keep.txt")
	gone := filepath.Join(dir, "gone.txt")
	if err := os.WriteFile(keep, []byte("a\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(gone, []byte("bye\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	coreGit(t, dir, "init", "-q")
	p := &cpProject{top: dir, store: filepath.Join(t.TempDir(), "cp")}
	ctx := context.Background()
	tree1, _, err := p.snapshot(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := p.own(ctx, nil, "update-ref", "refs/cp/cp1", tree1); err != nil {
		t.Fatal(err)
	}

	if err := os.WriteFile(keep, []byte("a\nb\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(gone); err != nil {
		t.Fatal(err)
	}
	tree2, left, err := p.snapshot(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	changes, err := p.changed(ctx, "cp1", tree2, left)
	if err != nil {
		t.Fatal(err)
	}
	byPath := map[string]cpChange{}
	for _, c := range changes {
		byPath[c.Path] = c
	}
	if !byPath["gone.txt"].Deleted {
		t.Fatalf("expected gone.txt to be marked Deleted, got %+v", byPath)
	}
	if byPath["keep.txt"].Deleted {
		t.Fatalf("expected keep.txt not to be marked Deleted, got %+v", byPath)
	}
}
