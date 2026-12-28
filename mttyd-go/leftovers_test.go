package main

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestLeftoverSpots(t *testing.T) {
	h := chatHub(t)
	tmp, root := t.TempDir(), t.TempDir()
	put := func(path, text string) string {
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
		return path
	}
	env, status := filepath.Join(h.home, ".claude/session-env"), filepath.Join(h.cacheDir, "status")
	gone := []string{put(env+"/old/x", "1"), put(status+"/shut.shell.json", "x"), put(status+"/shut.claude.json.in2", ""), put(tmp+"/app.apk", "x"), put(tmp+"/a-build-1.log", "x"),
		put(tmp+"/free.lock", ""), put(root+"/var/cache/apt/archives/a.deb", "x"), put(h.cacheDir+"/a.cpuprofile", "x")}
	stay := []string{put(status+"/shut.pi.json.pi/a/chat.jsonl", "x"), put(env+"/live/x", "1"), put(status+"/open.shell.json", "x"), put(status+"/open.shell.json.err", ""), put(tmp+"/notes.txt", "x"), put(tmp+"/held.lock", ""), put(root+"/var/cache/apt/archives/lock", "")}
	log := put(root+"/var/log/dpkg.log", strings.Repeat("x", dpkgLogMax+1))
	f, err := os.Open(tmp + "/held.lock")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	count, _ := h.cleanSpots(time.Now().Add(30*24*time.Hour), tmp, root, map[string]bool{"live": true}, []string{"open"})
	for _, p := range gone {
		if pathExists(p) {
			t.Errorf("%s stayed", p)
		}
	}
	for _, p := range stay {
		if !pathExists(p) {
			t.Errorf("%s went", p)
		}
	}
	if st, _ := os.Stat(log); st.Size() != 0 {
		t.Error("the log of dpkg")
	}
	same(t, "count", count, len(gone)+1)
	// The output of a chat that ended goes after an hour, but not one that a program holds.
	put(status+"/shut.claude.json.stream", "x")
	put(status+"/open.claude.json.stream", "x")
	put(status+"/shut.claude.json.keep", "x")
	held, err := os.Open(put(status+"/held.claude.json.stream", "x"))
	if err != nil {
		t.Fatal(err)
	}
	defer held.Close()
	n, _ := h.cleanSpots(time.Now(), tmp, root, nil, []string{"open"})
	same(t, "new files stay", n, 0)
	n, _ = h.cleanSpots(time.Now().Add(2*time.Hour), tmp, root, nil, []string{"open"})
	same(t, "one stream goes", n, 1)
	same(t, "the stream of a closed chat", pathExists(status+"/shut.claude.json.stream"), false)
}

func TestLeftoverDelegates(t *testing.T) {
	root, now := t.TempDir(), time.Now()
	put := func(s, id string, done bool, end time.Duration) {
		dir := filepath.Join(root, s)
		_ = os.MkdirAll(dir, 0o755)
		for _, x := range []string{".meta.json", ".jsonl"} {
			_ = os.WriteFile(filepath.Join(dir, id+x), []byte(fmt.Sprintf(`{"id":%q,"done":%v,"endedAt":%d,"startedAt":1}`, id, done, now.Add(-end).UnixMilli())), 0o600)
		}
	}
	put("a", "del-1", true, 40*24*time.Hour)
	put("a", "del-10", true, time.Hour)
	put("b", "del-2", true, 40*24*time.Hour)
	pruneDelegates(root, now)
	same(t, "left", []bool{pathExists(root + "/a/del-1.jsonl"), pathExists(root + "/a/del-10.jsonl"), pathExists(root + "/b")}, []bool{false, true, false})
}

func TestLeftoverCheckpoints(t *testing.T) {
	h := chatHub(t)
	store := func(name string, at time.Time) string {
		d := filepath.Join(h.home, ".local/share/mtty/checkpoints", name)
		if err := writeAtomicFile(filepath.Join(d, "mtty.json"), []byte(fmt.Sprintf(`{"top":"/gone/%s","list":[{"id":"x","at":%d}]}`, name, at.UnixMilli())), 0o600); err != nil {
			t.Fatal(err)
		}
		h.sweepCheckpoint(context.Background(), d)
		return d
	}
	same(t, "stores", []bool{pathExists(store("old", time.Now().Add(-60*24*time.Hour))), pathExists(store("new", time.Now()))}, []bool{false, true})
}

func TestHelpersOfTheChatOnScreen(t *testing.T) {
	h := chatHub(t)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	go h.watchDelegates(ctx)
	info := h.reserveSession(SessionInfo{Name: "w", Path: h.home, Window: "codex", Headless: true, Ready: true, JSONLFile: filepath.Join(h.home, "chat.jsonl")})
	meta := func(id string, done bool) {
		if err := writeAtomicFile(dlgMetaPath(h.delegatesRoot(), "w", id), []byte(fmt.Sprintf(`{"id":%q,"session":"w","harness":"pi","done":%v,"startedAt":1}`, id, done)), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	meta("del-old", true)
	meta("del-mine", false)
	text := strings.Repeat("x", 300<<10) + "\n" + `{"text":"[mtty-delegate:del-mine:pi] Started"}` + "\n"
	if err := os.WriteFile(info.JSONLFile, []byte(text), 0o600); err != nil {
		t.Fatal(err)
	}
	l := chatDial(t, h)
	l.send(Msg{"t": "follow", "session": "w"})
	rows := func(done bool) func(Msg) bool {
		return func(m Msg) bool {
			list, _ := m["list"].([]any)
			return m["t"] == "delegates" && len(list) == 1 && mapOf(list[0])["id"] == "del-mine" && mapOf(list[0])["done"] == done
		}
	}
	l.wait("the helper of this chat", rows(false))
	meta("del-mine", true)
	l.wait("its end", rows(true))
}

func TestSelfCheckAsksTheHost(t *testing.T) {
	h, _ := hostHub(t)
	l := chatDial(t, h)
	l.send(Msg{"t": "self-check"})
	m := l.wait("host", func(m Msg) bool { return m["t"] == "self-check" && m["part"] == "host" })
	same(t, "host", []any{m["ok"], m["version"], m["old"]}, []any{true, float64(hostVersion), false})
}
