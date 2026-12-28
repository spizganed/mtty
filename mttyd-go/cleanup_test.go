package main

import (
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

// cleanHub is a hub with a home, /tmp and /var/tmp of its own, all real paths.
func cleanHub(t *testing.T) (h *Hub, tmp string) {
	h = chatHub(t)
	was := varTempDir
	varTempDir = t.TempDir()
	t.Cleanup(func() { varTempDir = was })
	h.home, _ = filepath.EvalSymlinks(h.home)
	return h, os.TempDir()
}

func putAt(t *testing.T, path, text string) string {
	t.Helper()
	if strings.HasSuffix(path, "/") {
		if err := os.MkdirAll(path, 0o755); err != nil {
			t.Fatal(err)
		}
		return filepath.Clean(path)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	writeText(t, path, text)
	return path
}

func TestCleanupEmpty(t *testing.T) {
	h, _ := cleanHub(t)
	home := h.home
	later := time.Now().Add(emptyAge + time.Hour) // the change time of a file cannot be set back
	outside := t.TempDir()
	putAt(t, outside+"/target/", "")
	want := []string{
		putAt(t, home+"/notes/old/", ""),
		putAt(t, home+"/notes/nested/", ""),
		putAt(t, home+"/notes/run.log", ""),
		putAt(t, home+"/broken.zip", ""),
		putAt(t, home+"/.cache/gone-app/", ""),
	}
	putAt(t, home+"/notes/nested/a/b/", "")
	for _, p := range []string{
		"/Downloads/",                             // a folder of the home folder itself
		"/projects/x/empty/", "/projects/x/a.log", // projects
		"/repo/.git/refs/tags/", "/repo/src/empty/", "/repo/a.log",
		"/tree/.git", "/tree/a.log", // a worktree: .git is a file
		"/bare.git/HEAD", "/bare.git/objects/info/", "/bare.git/refs/tags/",
		"/app/package.json", "/app/dist/empty/", "/app/a.log",
		"/rootfs/etc/", "/rootfs/mnt/", // another system
		"/android-sdk/x/empty/", "/tool/bin/", "/tool/share/empty/",
		"/work/space/empty/", "/ran/here/empty/", "/planned/empty/",
		"/.config/agent/empty/", "/.claude/empty.log", "/.codex/a.txt",
		"/notes/.gitkeep", "/notes/.nojekyll", "/keep/.nomedia", "/keep/sub/.gitkeep",
		"/notes/__init__.py", "/notes/app.lock", "/notes/install.done", "/notes/done.txt", "/notes/robots.txt", "/notes/MARKER", "/notes/py.typed", "/notes/conf.yaml", "/notes/lock.txt",
		"/.cache/app/INSTALLATION_COMPLETE", "/.cache/app/sub/", "/.cache/app/a.log", "/.cache/mtty-x/",
	} {
		putAt(t, home+p, "")
	}
	putAt(t, home+"/notes/full.log", "x")
	if err := os.Symlink(outside, home+"/notes/link"); err != nil {
		t.Fatal(err)
	}
	if err := os.Link(putAt(t, home+"/notes/hard.log", ""), home+"/notes/hard2.log"); err != nil {
		t.Fatal(err)
	}
	putAt(t, home+"/notes/held/", "")
	hold := exec.Command("sleep", "60")
	hold.Dir = home + "/notes/held"
	if err := hold.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = hold.Process.Kill(); _ = hold.Wait() }()
	writeText(t, h.workspacesFile(), `["`+home+`/work/space"]`)
	h.sessions["s"] = &SessionInfo{Name: "s", Path: home + "/ran/here"}
	putAt(t, h.schedulesPath(), `{"list":[{"id":"a","repeat":"daily","at":"07:30","prompt":"p","cwd":"`+home+`/planned","harness":"claude"}]}`)

	same(t, "new ones stay", len(h.emptyPaths(time.Now())), 0)
	got := h.emptyPaths(later)
	slices.Sort(got)
	slices.Sort(want)
	same(t, "empty", got, want)

	// What changed after the list stays.
	same(t, "a folder", removeEmpty(home+"/notes/nested"), nil)
	putAt(t, home+"/notes/old/new.txt", "x")
	if removeEmpty(home+"/notes/old") == nil || !pathExists(home+"/notes/old/new.txt") {
		t.Error("a folder that is full now")
	}
	writeText(t, home+"/broken.zip", "x")
	if removeEmpty(home+"/broken.zip") == nil {
		t.Error("a file that is full now")
	}
	if err := os.Rename(home+"/notes", home+"/moved"); err != nil {
		t.Fatal(err)
	}
	_ = os.Symlink(home+"/moved", home+"/notes")
	if sameParent(home+"/notes/run.log") == nil {
		t.Error("a parent that is a link now")
	}

	// The home folder as a repo: nothing of it goes.
	putAt(t, home+"/.git/HEAD", "x")
	same(t, "a repo of dotfiles", h.emptyPaths(later), []string(nil))
}

func TestCleanupTemp(t *testing.T) {
	h, tmp := cleanHub(t)
	later := time.Now().Add(tempAge + time.Hour)
	outside := putAt(t, t.TempDir()+"/keep.txt", "x")
	want := []string{putAt(t, tmp+"/a.txt", "x"), putAt(t, tmp+"/dir/", ""), putAt(t, tmp+"/empty/", "")}
	putAt(t, tmp+"/dir/deep/b.bin", "x")
	_ = os.Symlink(outside, tmp+"/dir/link")
	for _, p := range []string{"/repo/.git/HEAD", "/repo/x", "/deep/er/repo/.git/HEAD", "/app/package.json", "/tmux-0/x", "/.X0-lock", "/a.lock", "/claude-0/p/s/x", "/mtty-attach/x", "/withlock/x.pid", "/chat-id/x"} {
		putAt(t, tmp+p, "x")
	}
	_ = os.Symlink(outside, tmp+"/link")
	short, err := os.MkdirTemp("/tmp", "ck") // the path of a socket is short
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(short)
	ln, err := net.Listen("unix", short+"/s")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	putAt(t, tmp+"/sock/", "")
	if err := os.Rename(short+"/s", tmp+"/sock/s"); err != nil {
		t.Fatal(err)
	}
	f, err := os.Open(putAt(t, tmp+"/open/in/use.txt", "x"))
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	putAt(t, varTempDir+"/young", "x")
	h.sessions["s"] = &SessionInfo{Name: "s", JSONLFile: "/x/chat-id.jsonl"}

	same(t, "new ones stay", len(h.tempPaths(time.Now())), 0)
	got := h.tempPaths(later)
	slices.Sort(got)
	same(t, "temp", got, want)
	h.eachTemp(later, func(p string) {
		if err := os.RemoveAll(p); err != nil {
			t.Error(err)
		}
	})
	same(t, "gone, not the target of the link", []any{pathExists(tmp + "/dir"), pathExists(outside), pathExists(tmp + "/repo/x")}, []any{false, true, true})
	same(t, "/var/tmp after 30 days", slices.Contains(h.tempPaths(time.Now().Add(varTempAge+time.Hour)), varTempDir+"/young"), true)

	t.Setenv("TMPDIR", putAt(t, h.home+"/projects/x/tmp/", ""))
	putAt(t, h.home+"/projects/x/tmp/a.txt", "x")
	same(t, "a temp folder in a project", h.tempPaths(later), []string(nil))
}

// The caches that programs run from stay: npx servers, and what a program has open.
func TestCleanupKeepsCachesInUse(t *testing.T) {
	h, _ := cleanHub(t)
	home := h.home
	putAt(t, home+"/.npm/_cacache/a", "12345")
	putAt(t, home+"/.npm/_logs/b", "123")
	server := putAt(t, home+"/.npm/_npx/x/node_modules/server/index.js", "x")
	npm := h.ssSafePaths("npm", nil)
	same(t, "npm", npm, []string{home + "/.npm/_cacache", home + "/.npm/_logs"})
	l := chatDial(t, h)
	l.send(Msg{"t": "storage-clean", "id": "npm"})
	l.wait("cleaned", func(m Msg) bool { return m["t"] == "storage-cleaned" })
	same(t, "npx stays", []bool{pathExists(server), pathExists(npm[0]), pathExists(npm[1])}, []bool{true, false, false})

	gradle := home + "/.gradle/caches"
	jar := putAt(t, gradle+"/jars-9/a.jar", "x")
	same(t, "gradle", h.ssSafePaths("gradle-caches", nil), []string{gradle})
	f, err := os.Open(jar)
	if err != nil {
		t.Fatal(err)
	}
	same(t, "a daemon runs", len(h.ssSafePaths("gradle-caches", nil)), 0)
	l.send(Msg{"t": "storage-delete", "path": gradle})
	l.wait("refused", func(m Msg) bool { return m["t"] == "error" && strings.Contains(m.Str("error"), "uses") })
	same(t, "the jar stays", pathExists(jar), true)
	_ = f.Close()

	// uvx: only the command line names the cache.
	uv := home + "/.cache/uv"
	putAt(t, uv+"/archive-v0/x", "x")
	run := exec.Command("sh", "-c", "read _; :", uv+"/archive-v0/x")
	in, err := run.StdinPipe()
	if err != nil {
		t.Fatal(err)
	}
	defer in.Close()
	if err := run.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = run.Process.Kill(); _ = run.Wait() }()
	same(t, "uv", []bool{usedBy(uv, h.usedInHome()), usedBy(gradle, h.usedInHome())}, []bool{true, false})
}

// Only what the page showed goes, and only while it still qualifies.
func TestCleanupNeedsTheList(t *testing.T) {
	h, tmp := cleanHub(t)
	l := chatDial(t, h)
	l.send(Msg{"t": "storage-clean", "id": "temp"})
	l.wait("no list yet", func(m Msg) bool { return m["t"] == "error" && strings.Contains(m.Str("error"), "list is old") })
	p := putAt(t, tmp+"/new.txt", "x")
	var c *Client
	for _, x := range h.clientList(func(*Client) bool { return true }) {
		c = x
	}
	ssScanCounter(c, 1)
	setListed(c, "temp", []string{p, h.home, "/etc"})
	l.send(Msg{"t": "storage-clean", "id": "temp"})
	m := l.wait("cleaned", func(m Msg) bool { return m["t"] == "storage-cleaned" })
	same(t, "nothing went", []any{m["freed"], pathExists(p), pathExists(h.home)}, []any{0.0, true, true})
	l.send(Msg{"t": "storage-safe"})
	l.wait("the groups", func(m Msg) bool { return m["t"] == "storage-safe" && m["done"] == true })
}

// ---- the model, the effort and the source of a schedule

func TestScheduleChoice(t *testing.T) {
	h := chatHub(t)
	raw := func(extra Msg) map[string]any {
		m := map[string]any{"id": "a", "name": "n", "cwd": "/", "harness": "codex", "prompt": "go", "repeat": "daily", "at": "07:30"}
		for k, v := range extra {
			m[k] = v
		}
		return m
	}
	l := chatDial(t, h)
	for _, bad := range []Msg{{"model": "x; rm -rf /"}, {"effort": "HIGH"}, {"effort": "a b"}, {"source": "nobody"}, {"source": "../x"}} {
		l.send(Msg{"t": "schedule-save", "schedule": raw(bad)})
		l.wait("refused", func(m Msg) bool { return m["t"] == "error" && strings.Contains(m.Str("error"), "cannot run") })
	}
	l.send(Msg{"t": "schedule-save", "schedule": raw(Msg{"model": "gpt-9", "effort": "high", "source": "codex"})})
	m := l.wait("saved", func(m Msg) bool { return m["t"] == "schedules" })
	row := mapOf(m["list"].([]any)[0])
	same(t, "row", []any{row["model"], row["effort"], row["source"]}, []any{"gpt-9", "high", "codex"})
	kept := h.ssReadSchedules()[0]

	args := func(s ssSchedule) []any {
		a := h.ssStartArgs(s)
		return []any{a["harness"], a["model"], a["effort"]}
	}
	same(t, "no list: the model stays", args(kept), []any{"codex", "gpt-9", "high"})
	list := func(slug string) {
		putAt(t, h.home+"/.codex/models_cache.json", `{"models":[{"slug":"`+slug+`","visibility":"list","supported_reasoning_levels":[{"effort":"low"},{"effort":"high"}]}]}`)
	}
	list("gpt-9")
	same(t, "listed", args(kept), []any{"codex", "gpt-9", "high"})
	other := "medium"
	kept.Effort = &other
	same(t, "a level that the model does not have", args(kept), []any{"codex", "gpt-9", nil})
	list("gpt-10")
	same(t, "gone", args(kept), []any{"codex", nil, nil})
	l.wait("the phone says so", func(m Msg) bool {
		return m["t"] == "api" && m["cmd"] == "notify" && strings.Contains(m.Str("text"), "gpt-9 is gone")
	})

	old, _ := ssCleanSchedule(raw(nil))
	same(t, "an old entry", args(*old), []any{"codex", nil, nil})
	choice := func(harness, source, model string) []any {
		s := *old
		s.Harness, s.Source, s.Model = harness, &source, &model
		return args(s)
	}
	same(t, "a source of its own", choice("claude", "openrouter", "x/y:free"), []any{"openrouter", "x/y:free", nil})
	same(t, "the account stays", choice("claude_b", "claude", "opus"), []any{"claude_b", "opus", nil})
}
