package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestDropDeadLinks(t *testing.T) {
	dir := t.TempDir()
	p := func(n string) string { return filepath.Join(dir, n) }
	if err := os.WriteFile(p("file"), []byte("x"), 0o755); err != nil {
		t.Fatal(err)
	}
	for link, to := range map[string]string{"dead": p("gone/claude"), "alive": p("file")} {
		if err := os.Symlink(to, p(link)); err != nil {
			t.Fatal(err)
		}
	}
	apDropDeadLinks([]string{p("dead"), p("alive"), p("file"), p("never")})
	if _, err := os.Lstat(p("dead")); !os.IsNotExist(err) {
		t.Error("the dead link is still there")
	}
	for _, n := range []string{"alive", "file"} {
		if _, err := os.Lstat(p(n)); err != nil {
			t.Error(n, err)
		}
	}
}
