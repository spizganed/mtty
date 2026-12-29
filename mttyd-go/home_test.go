package main

import (
	"os"
	"path/filepath"
	"testing"
)

// A daemon with a relative HOME wrote its token into the project that it started in (2026-12-26, a public repo).
func TestRelativeHomeWritesNothing(t *testing.T) {
	for _, home := range []string{".", "", "rel/x", "./"} {
		dir := t.TempDir()
		t.Chdir(dir)
		t.Setenv("HOME", home)
		if h, conf, err := hubDirs(); err == nil {
			t.Errorf("HOME=%q: hubDirs = %q, %q", home, h, conf)
		}
		if _, err := NewHub(); err == nil {
			t.Errorf("HOME=%q: NewHub made a hub", home)
		}
		for _, f := range []string{servicesFile(), filepath.Join(delegatesDir(), "s", "x"), filepath.Join(keyFilesDir(), "x")} {
			if os.MkdirAll(filepath.Dir(f), 0o700) == nil {
				t.Errorf("HOME=%q: a command can write %s", home, f)
			}
		}
		if left, _ := os.ReadDir(dir); len(left) > 0 {
			t.Errorf("HOME=%q wrote %v", home, left)
		}
	}
}
