package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestDelegateLookGivesACopy(t *testing.T) {
	file := filepath.Join(t.TempDir(), "chat.jsonl")
	_ = os.WriteFile(file, []byte("[mtty-delegate:del-a:\n"), 0o600)
	var d delegateScan
	first := d.look(file)
	_ = os.WriteFile(file, []byte("[mtty-delegate:del-a:\n[mtty-delegate:del-b:\n"), 0o600)
	same(t, "second look", len(d.look(file)), 2)
	same(t, "first look", len(first), 1)
}

func TestSkillFileLinks(t *testing.T) {
	h := chatHub(t)
	root := filepath.Join(h.home, ".claude/skills")
	_ = os.MkdirAll(filepath.Join(h.home, "mine"), 0o755)
	_ = os.MkdirAll(filepath.Join(root, "bad"), 0o755)
	_ = os.WriteFile(filepath.Join(h.home, "mine/SKILL.md"), []byte("x"), 0o600)
	_ = os.WriteFile(filepath.Join(h.home, "secret"), []byte("x"), 0o600)
	if err := os.Symlink(filepath.Join(h.home, "mine"), filepath.Join(root, "linked")); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(filepath.Join(h.home, "secret"), filepath.Join(root, "bad/SKILL.md")); err != nil {
		t.Fatal(err)
	}
	same(t, "linked folder", h.isSkillFile(filepath.Join(root, "linked/SKILL.md")), true)
	same(t, "linked file", h.isSkillFile(filepath.Join(root, "bad/SKILL.md")), false)
}

func TestScreenViewGoesWithItsLink(t *testing.T) {
	h := chatHub(t)
	c := newClient(nil, false, "")
	h.registerClient(c)
	h.embedScreen(c, "s", "p", "0123456789abcdef", "")
	h.unregisterClient(c)
	same(t, "after the link", len(h.screens.runs), 0)
	h.embedScreen(c, "s", "p", "0123456789abcdef", "") // a queued message that runs late
	same(t, "a late message", len(h.screens.runs), 0)
}

func TestUploadLongName(t *testing.T) {
	h := chatHub(t)
	l := chatDial(t, h)
	path := l.ask(Msg{"t": "upload", "name": strings.Repeat("a", 300) + ".png", "data": "aGk="}, "uploaded").Str("path")
	t.Cleanup(func() { _ = os.Remove(path) })
	if !strings.HasSuffix(path, "a.png") || len(filepath.Base(path)) > 130 {
		t.Errorf("upload: %q", path)
	}
}
