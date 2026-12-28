package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"maps"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
)

// Leftovers that a normal Linux rotates, or that no program removes: they go with the /tmp clean.

const (
	dpkgDir      = "/var/lib/dpkg"
	dpkgLogMax   = 1 << 20
	delegateKeep = 30 * 24 * time.Hour
)

// cleanSpots cleans the folders beside /tmp. tmp is /tmp and root is / (tests have their own).
func (h *Hub) cleanSpots(now time.Time, tmp, root string, chats map[string]bool, open []string) (count int, freed int64) {
	spot := func(dir string, age time.Duration, only func(name string) bool) {
		n, b := cleanDir(dir, now.Add(-age), func(name string) bool { return !only(name) })
		count, freed = count+n, freed+b
	}
	ends := func(ext string) func(string) bool { return func(n string) bool { return strings.HasSuffix(n, ext) } }
	day, status := 24*time.Hour, filepath.Join(h.cacheDir, "status")
	isOpen := func(n string) bool {
		return slices.ContainsFunc(open, func(s string) bool { return strings.HasPrefix(n, s+".") })
	}
	dirs := []string{h.claudeDir("claude")}
	for _, a := range h.readAccounts() {
		dirs = append(dirs, h.claudeDir("claude_"+a.ID))
	}
	for _, d := range dirs { // a folder for each session of Claude Code
		spot(filepath.Join(d, "session-env"), day, func(n string) bool { return !chats[n] })
	}
	// <session>.pi.json.pi holds the only copy of the last chats of a pi window (freshPi moves them later).
	spot(status, 7*day, func(n string) bool { return !isOpen(n) && !strings.HasSuffix(n, ".pi") })
	spot(status, time.Hour, func(n string) bool {
		fi, err := os.Lstat(filepath.Join(status, n))
		return err == nil && fi.Mode().IsRegular() && fi.Size() == 0 && !isOpen(n)
	})
	// The output of a chat that ended while no mttyd ran. Nothing reads it, and a file that a program holds stays.
	spot(status, time.Hour, func(n string) bool {
		return !isOpen(n) && (strings.HasSuffix(n, ".stream") || strings.HasSuffix(n, ".stream.prev"))
	})
	spot(h.cacheDir, day, ends(".cpuprofile"))
	// Build leftovers that the clean of /tmp keeps too long, and lock files that no process holds.
	spot(tmp, time.Hour, func(n string) bool {
		log := strings.HasSuffix(n, ".log")
		return strings.HasPrefix(n, "mtty-acp-auth-") || strings.HasSuffix(n, ".apk") || log && (strings.Contains(n, "build") || strings.HasPrefix(n, "kotlin-daemon"))
	})
	spot(tmp, time.Hour, func(n string) bool {
		fi, err := os.Lstat(filepath.Join(tmp, n))
		return err == nil && fi.Mode().IsRegular() && strings.HasSuffix(n, ".lock")
	})
	if len(heldPaths(filepath.Join(root, dpkgDir))) == 0 { // apt does not run
		spot(filepath.Join(root, "/var/cache/apt/archives"), time.Hour, ends(".deb"))
		log := filepath.Join(root, "/var/log/dpkg.log")
		if fi, err := os.Lstat(log); err == nil && fi.Mode().IsRegular() && fi.Size() > dpkgLogMax && os.Truncate(log, 0) == nil {
			count, freed = count+1, freed+fi.Size()
		}
	}
	return count, freed
}

// saveHiddenChat adds a pruned run to the hidden chats file, once per harness and chat.
func saveHiddenChat(root, harness, chat string, endedAt int64) error {
	path := filepath.Join(root, dlgHiddenFile)
	b, err := os.ReadFile(path)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	var lines []string
	if len(b) > 0 {
		lines = strings.Split(strings.TrimSuffix(string(b), "\n"), "\n")
	}
	for i, line := range lines {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" {
			continue
		}
		var v hiddenChatLine
		if json.Unmarshal([]byte(trimmed), &v) != nil {
			continue
		}
		if harnessFamily(strings.TrimSpace(v.Harness)) != harness || strings.TrimSpace(v.Chat) != chat {
			continue
		}
		if v.EndedAt >= endedAt {
			return nil
		}
		rec, err := json.Marshal(hiddenChatLine{Harness: harness, Chat: chat, EndedAt: endedAt})
		if err != nil {
			return err
		}
		lines[i] = string(rec)
		return writeAtomicFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600)
	}
	rec, err := json.Marshal(hiddenChatLine{Harness: harness, Chat: chat, EndedAt: endedAt})
	if err != nil {
		return err
	}
	lines = append(lines, string(rec))
	return writeAtomicFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600)
}

// pruneDelegates deletes the files of the helpers that ended 30 days ago. One that works, or with no known end, stays.
func pruneDelegates(root string, now time.Time) {
	for _, s := range dlgSessions(root) {
		old := map[string]Msg{}
		for _, m := range dlgList(root, s) {
			if end := m.Int("endedAt"); truthyVal(m["done"]) && end > 0 && now.Sub(time.UnixMilli(int64(end))) > delegateKeep {
				old[m.Str("id")] = m
			}
		}
		if len(old) == 0 {
			continue
		}
		keep := map[string]bool{}
		for id, m := range old {
			chat := strings.TrimSpace(m.Str("chat"))
			if chat == "" {
				continue
			}
			if err := saveHiddenChat(root, harnessFamily(m.Str("harness")), chat, int64(m.Int("endedAt"))); err != nil {
				keep[id] = true
			}
		}
		dir := filepath.Join(root, s)
		for _, f := range ssSafeList(dir) {
			if id, _, ok := strings.Cut(f, "."); ok && old[id] != nil && !keep[id] { // an id has no dot
				_ = os.Remove(filepath.Join(dir, f))
			}
		}
		_ = os.Remove(dir) // only an empty one goes
	}
}

// sweepCheckpoints drops the old checkpoints of every project once a day, also of one that is no longer used.
func (h *Hub) sweepCheckpoints(ctx context.Context) {
	wait := 2 * time.Minute
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		wait = 24 * time.Hour
		stores, _ := filepath.Glob(filepath.Join(h.home, ".local/share/mtty/checkpoints", "*", "mtty.json"))
		for _, f := range stores {
			h.sweepCheckpoint(ctx, filepath.Dir(f))
		}
		cpVersion.Add(1)
	}
}

func (h *Hub) sweepCheckpoint(ctx context.Context, store string) {
	cpMu.Lock()
	p := cpProjects[store]
	if p == nil {
		p = &cpProject{store: store}
		p.top = p.meta().Top
		if p.top != "" {
			cpProjects[store] = p
		}
	}
	cpMu.Unlock()
	p.mu.Lock()
	defer p.mu.Unlock()
	now := time.Now().UnixMilli()
	keep, gone := splitOldCheckpoints(p.meta().List, now)
	switch {
	case len(keep) == 0 && !pathExists(p.offFile()): // one that is off stays off
		if err := os.RemoveAll(store); err != nil {
			h.logError("file checkpoints", err.Error())
		}
	case len(gone) > 0 && isDir(p.top): // git needs a folder that exists
		if err := p.save(keep); err != nil {
			h.logError("file checkpoints", err.Error())
			return
		}
		ctx, cancel := context.WithTimeout(ctx, checkpointPatient)
		defer cancel()
		p.prune(ctx, gone, now)
	}
}

// ---- the groups `empty` and `temp` of the page Cleanup
//
// They delete files of the user, so they are strict: what is in doubt stays. The page shows the paths first, and a clean deletes
// only those that it showed and that still qualify.

const (
	emptyAge   = 7 * 24 * time.Hour
	tempAge    = 3 * 24 * time.Hour
	varTempAge = 30 * 24 * time.Hour // /var/tmp is for files that outlive a restart
	listedMax  = 1000
	emptyDepth = 12
)

var varTempDir = "/var/tmp" // tests have their own

func listedClean(id string) bool { return id == "empty" || id == "temp" }

// setListed keeps what this link saw. It goes with the link (ssDropScans).
func setListed(c *Client, id string, paths []string) {
	ssScanMu.Lock()
	defer ssScanMu.Unlock()
	if sc := ssScans[c]; sc != nil {
		if sc.listed == nil {
			sc.listed = map[string][]string{}
		}
		sc.listed[id] = paths
	}
}

func takeListed(c *Client, id string) []string {
	ssScanMu.Lock()
	defer ssScanMu.Unlock()
	sc := ssScans[c]
	if sc == nil {
		return nil
	}
	paths := sc.listed[id]
	delete(sc.listed, id)
	return paths
}

// cleanListed deletes the paths that the link saw, when they qualify now too.
func (h *Hub) cleanListed(c *Client, m Msg, id string) {
	listed := takeListed(c, id)
	if len(listed) == 0 {
		h.sendErrorID(c, m["id"], "The list is old. Open Cleanup again.")
		return
	}
	saw := map[string]bool{}
	for _, p := range listed {
		saw[p] = true
	}
	var freed uint64
	var failed error
	clean := func(p string, remove func(string) error) {
		if !saw[p] {
			return
		}
		size := h.ssPathsBytes([]string{p})
		err := sameParent(p)
		if err == nil {
			err = remove(p)
		}
		if err == nil {
			freed += size
		} else if failed == nil {
			failed = fmt.Errorf("mtty could not delete %s: %w", p, err)
		}
	}
	if id == "temp" {
		h.eachTemp(time.Now(), func(p string) { clean(p, os.RemoveAll) })
	} else {
		for _, p := range h.emptyPaths(time.Now()) {
			clean(p, removeEmpty)
		}
	}
	h.ssForgetDU(func(k string) bool { return saw[k] })
	if failed != nil {
		h.sendErrorID(c, m["id"], failed.Error())
		return
	}
	_ = c.SendJSON(Msg{"t": "storage-cleaned", "id": m["id"], "freed": freed})
}

var (
	// projectMarks: a folder with one of these is a project, a repo or an environment.
	projectMarks = []string{
		".gitignore", ".gitattributes", ".gitmodules", ".github", ".mtty", ".idea", ".vscode", ".claude", "agents.md", "claude.md", "gemini.md", "package.json", "deno.json", "cargo.toml", "go.mod",
		"build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "pom.xml", "pyproject.toml", "setup.py", "setup.cfg", "requirements.txt", "pipfile",
		"makefile", "cmakelists.txt", "meson.build", "composer.json", "gemfile", "mix.exs", "pubspec.yaml", "package.swift", "dockerfile", "compose.yaml", "docker-compose.yml",
		"flake.nix", "pyvenv.cfg", "tsconfig.json",
	}
	// toolMarks: an installed tool, an SDK or the files of another system. Their empty folders have a use.
	toolMarks = []string{"bin", "sbin", "lib", "lib64", "libexec", "include", "usr", "etc", "proc", "dev", "sys", "node_modules", "site-packages", "source.properties", "package.xml", "readme", "readme.md", "license"}
	// toolHomes: folders of tools right in the home folder.
	toolHomes = []string{"projects", "go", "ndk", "sdk", "android-sdk", "android", "toolchains", "tools", "snap", "miniconda3", "anaconda3"}

	// An empty file goes only when its name says that it should hold something. Code, settings and names with no ending stay.
	emptyFileRe = regexp.MustCompile(`(?i)\.(txt|log|out|err|tmp|bak|old|orig|csv|tsv|jsonl|html?|md|pdf|docx?|xlsx?|pptx?|od[tsp]|zip|tar|t?gz|tgz|xz|bz2|zst|7z|rar|apk|aab|deb|iso|png|jpe?g|gif|webp|bmp|heic|mp3|wav|ogg|opus|flac|m4a|mp4|mkv|webm|mov|avi|part|crdownload|download)$`)
	markFileRe  = regexp.MustCompile(`(?i)(^|[^a-z])(un)?(locks?|locked|done|ok|ready|success|completed?|install(ed|er)?|initiali[sz]ed|mark(er)?|flags?|stamp|keep|(dis|en)abled?|no|skip|stop|paused?|placeholder|empty|robots|requirements|constraints)([^a-z]|$)`)
)

func hasMark(names, marks []string) bool {
	return slices.ContainsFunc(names, func(n string) bool { return slices.Contains(marks, strings.ToLower(n)) })
}

// isRepo knows a bare repo too, and a .git that is a file.
func isRepo(names []string) bool {
	return hasMark(names, []string{".git", ".hg", ".svn", ".jj", ".bzr"}) || slices.Contains(names, "HEAD") && slices.Contains(names, "objects")
}

func isProjectDir(names []string) bool { return isRepo(names) || hasMark(names, projectMarks) }

// inRepo: p or a folder above it is a repo. The home folder can hold a package.json and still be no project.
func inRepo(p string) bool {
	for !isRepo(ssSafeList(p)) {
		up := filepath.Dir(p)
		if up == p {
			return false
		}
		p = up
	}
	return true
}

// usedPaths lists the paths under root that a process has open, runs, maps, works in or names in its command. The kernel can
// show a path of the host with root in it. ok false: /proc says nothing here.
func usedPaths(root string) (out []string, ok bool) {
	if _, err := os.Readlink("/proc/self/cwd"); err != nil {
		return nil, false
	}
	add := func(text string) {
		if i := strings.Index(text, root+"/"); i >= 0 {
			out = append(out, text[i:])
		}
	}
	link := func(p string) {
		if t, err := os.Readlink(p); err == nil {
			add(t)
		}
	}
	for _, pid := range ssSafeList("/proc") {
		if pid[0] < '0' || pid[0] > '9' {
			continue
		}
		dir := "/proc/" + pid
		link(dir + "/cwd")
		link(dir + "/exe")
		for _, fd := range ssSafeList(dir + "/fd") {
			link(dir + "/fd/" + fd)
		}
		maps, _ := os.ReadFile(dir + "/maps")
		for line := range strings.Lines(string(maps)) {
			add(strings.TrimSpace(line))
		}
		args, _ := os.ReadFile(dir + "/cmdline")
		for arg := range strings.SplitSeq(string(args), "\x00") {
			add(arg)
		}
	}
	return out, true
}

// cleaner has what a look at one place needs.
type cleaner struct {
	cut    time.Time
	dev    uint64
	used   []string
	mounts map[string]bool
	keep   map[string]bool // folders of the user where agents work
	h      *Hub
}

// cleanerFor gives the real path of root. Nil: nothing is safe to delete there.
func (h *Hub) cleanerFor(root string, cut time.Time) (*cleaner, string) {
	root, err := filepath.EvalSymlinks(root)
	if err != nil || !isDir(root) || root == "/" || inRepo(root) {
		return nil, ""
	}
	for _, sys := range []string{"/etc", "/usr", "/var/lib", "/proc", "/sys", "/dev"} {
		if root == sys || strings.HasPrefix(root, sys+"/") {
			return nil, ""
		}
	}
	k := &cleaner{cut: cut, mounts: map[string]bool{}, keep: map[string]bool{}, h: h}
	fi, err := os.Lstat(root)
	if err != nil {
		return nil, ""
	}
	k.dev = devOf(fi)
	var ok bool
	if k.used, ok = usedPaths(root); !ok {
		return nil, ""
	}
	table, _ := os.ReadFile("/proc/self/mounts")
	for line := range strings.Lines(string(table)) {
		if f := strings.Fields(line); len(f) > 1 {
			k.mounts[strings.ReplaceAll(f[1], `\040`, " ")] = true
		}
	}
	real := func(p string) string { // the paths of the walk have no symlinks
		if r, err := filepath.EvalSymlinks(p); err == nil {
			return r
		}
		return p
	}
	// A root in a folder of the user is in a project. The home folder is no project because a chat ran in it.
	for _, p := range append(h.loadWorkspaces(), "~/projects") {
		if p = real(h.resolveUserPath(p, "")); root == p || strings.HasPrefix(root, p+"/") {
			return nil, ""
		}
		k.keep[p] = true
	}
	h.mu.RLock()
	for _, s := range h.sessions {
		k.keep[real(s.Path)] = true
	}
	h.mu.RUnlock()
	for _, s := range h.ssReadSchedules() {
		k.keep[real(s.Cwd)] = true
	}
	return k, root
}

func devOf(fi os.FileInfo) uint64 {
	if st, ok := fi.Sys().(*syscall.Stat_t); ok {
		return uint64(st.Dev)
	}
	return 0
}

// stays: p is a mount, new, in use, or a folder where an agent worked.
func (k *cleaner) stays(p string, fi os.FileInfo) bool {
	return devOf(fi) != k.dev || k.mounts[p] || k.keep[p] || touched(fi).After(k.cut) ||
		slices.ContainsFunc(k.used, func(x string) bool { return strings.HasPrefix(x, p) }) ||
		fi.IsDir() && isDir(filepath.Dir(claudeTranscriptIn(k.h.claudeDir("claude"), p, "x")))
}

// onlyFolders: dir holds nothing but folders, and nothing of it has to stay.
func (k *cleaner) onlyFolders(dir string, fi os.FileInfo) bool {
	entries, err := os.ReadDir(dir)
	if err != nil || k.stays(dir, fi) {
		return false
	}
	for _, e := range entries {
		sub, err := e.Info()
		if err != nil || !sub.IsDir() || strings.HasPrefix(e.Name(), ".") || !k.onlyFolders(filepath.Join(dir, e.Name()), sub) {
			return false
		}
	}
	return true
}

func emptyFile(name string, fi os.FileInfo) bool {
	st, ok := fi.Sys().(*syscall.Stat_t)
	return ok && fi.Mode().IsRegular() && fi.Size() == 0 && st.Nlink == 1 && !strings.HasPrefix(name, ".") && emptyFileRe.MatchString(name) && !markFileRe.MatchString(name)
}

// emptyPaths lists the empty files and the topmost empty folders in the home folder, and the empty folders of ~/.cache. A hidden
// name stays, and so does a folder right in the home folder, a project, a tool, and all in them.
func (h *Hub) emptyPaths(now time.Time) []string {
	k, home := h.cleanerFor(h.home, now.Add(-emptyAge))
	if k == nil {
		return nil
	}
	var out []string
	var look func(dir string, depth int)
	look = func(dir string, depth int) {
		names := ssSafeList(dir)
		if depth > emptyDepth || depth > 0 && (isProjectDir(names) || hasMark(names, toolMarks)) {
			return
		}
		for _, name := range names {
			p := filepath.Join(dir, name)
			fi, err := os.Lstat(p)
			if err != nil || strings.HasPrefix(name, ".") {
				continue
			}
			switch {
			case fi.IsDir() && depth > 0 && k.onlyFolders(p, fi):
				out = append(out, p)
			case fi.IsDir():
				// Something new in a folder says nothing of the rest: only the folder itself has to be no mount and no project.
				if devOf(fi) == k.dev && !k.mounts[p] && !k.keep[p] && !(depth == 0 && slices.Contains(toolHomes, strings.ToLower(name))) &&
					!isDir(filepath.Dir(claudeTranscriptIn(h.claudeDir("claude"), p, "x"))) {
					look(p, depth+1)
				}
			case emptyFile(name, fi) && !k.stays(p, fi):
				out = append(out, p)
			}
		}
	}
	look(home, 0)
	cache := filepath.Join(home, ".cache")
	if fi, err := os.Lstat(cache); err == nil && fi.IsDir() && devOf(fi) == k.dev && !k.mounts[cache] {
		for _, name := range ssSafeList(cache) {
			p := filepath.Join(cache, name)
			if fi, err := os.Lstat(p); err == nil && fi.IsDir() && !strings.HasPrefix(name, ".") && !strings.HasPrefix(name, "mtty") && k.onlyFolders(p, fi) {
				out = append(out, p)
			}
		}
	}
	return out
}

// sameParent: no folder above p is a symlink.
func sameParent(p string) error {
	dir := filepath.Dir(p)
	if real, err := filepath.EvalSymlinks(dir); err != nil || real != dir {
		return fmt.Errorf("%s is not the folder it was", dir)
	}
	return nil
}

// removeEmpty deletes an empty file, or a folder with only folders in it. rmdir refuses a folder that holds something by now.
func removeEmpty(p string) error {
	fi, err := os.Lstat(p)
	if err != nil {
		return err
	}
	if !fi.IsDir() {
		if !emptyFile(filepath.Base(p), fi) {
			return errors.New("it is not empty now")
		}
		return os.Remove(p)
	}
	for _, name := range ssSafeList(p) {
		sub := filepath.Join(p, name)
		if fi, err := os.Lstat(sub); err != nil || !fi.IsDir() {
			return errors.New("it is not empty now")
		}
		if err := removeEmpty(sub); err != nil {
			return err
		}
	}
	return syscall.Rmdir(p)
}

type tempPlace struct {
	dir string
	age time.Duration
}

func (h *Hub) tempPlaces() []tempPlace {
	return []tempPlace{{os.TempDir(), tempAge}, {varTempDir, varTempAge}, {filepath.Join(h.home, ".gradle/.tmp"), tempAge}}
}

func (h *Hub) tempPaths(now time.Time) (out []string) {
	h.eachTemp(now, func(p string) { out = append(out, p) })
	return out
}

// eachTemp gives the entries of the temp folders that are old as a whole, each one right after the look at it.
func (h *Hub) eachTemp(now time.Time, found func(p string)) {
	chats := h.openChatIDs()
	home, err := filepath.EvalSymlinks(h.home)
	if err != nil {
		return
	}
	for _, place := range h.tempPlaces() {
		k, root := h.cleanerFor(place.dir, now.Add(-place.age))
		if k == nil {
			continue
		}
		for _, name := range ssSafeList(root) {
			p := filepath.Join(root, name)
			if p == home || strings.HasPrefix(home, p+"/") || chats[name] || strings.HasPrefix(name, ".") || strings.HasPrefix(name, "mtty") || name == "claude-0" {
				continue // claude-0 has a group of its own
			}
			if k.oldTemp(p) {
				found(p)
			}
		}
	}
}

// oldTemp: nothing in p is new, in use, a lock, a socket, a mount or a project.
func (k *cleaner) oldTemp(p string) bool {
	seen, stop := 0, errors.New("stays")
	return filepath.WalkDir(p, func(sub string, d os.DirEntry, err error) error {
		if err != nil {
			return stop
		}
		fi, err := d.Info()
		if seen++; err != nil || seen > tmpWalkMax || k.stays(sub, fi) || tmpKeeps(d.Name()) {
			return stop
		}
		switch {
		case fi.IsDir():
			if isProjectDir(ssSafeList(sub)) {
				return stop
			}
		case fi.Mode()&os.ModeSymlink != 0:
			if sub == p {
				return stop
			}
		case !fi.Mode().IsRegular():
			return stop
		}
		return nil
	}) == nil
}

// ---- the helpers of the chat on screen

var delegateMarkRe = regexp.MustCompile(`\[mtty-delegate:(del-[0-9A-Za-z_-]+):`)

const delegateMarkMax = 256 // a mark can lie over the end of a read

// delegateScan finds the helpers that a chat started, in its transcript. It reads only what is new.
type delegateScan struct {
	mu   sync.Mutex
	file string
	at   int64
	ids  map[string]bool
}

func (d *delegateScan) look(file string) map[string]bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	if file != d.file || d.ids == nil {
		d.file, d.at, d.ids = file, 0, map[string]bool{}
	}
	st, err := os.Stat(file)
	if err != nil || st.Size() == d.at {
		return maps.Clone(d.ids) // the next look writes d.ids
	}
	f, err := os.Open(file)
	if err != nil {
		return maps.Clone(d.ids)
	}
	defer f.Close()
	if st.Size() < d.at { // written again
		d.at, d.ids = 0, map[string]bool{}
	}
	from := max(0, d.at-delegateMarkMax)
	buf := make([]byte, 256<<10)
	for {
		n, err := f.ReadAt(buf, from)
		for _, m := range delegateMarkRe.FindAllSubmatch(buf[:n], -1) {
			d.ids[string(m[1])] = true
		}
		if err != nil {
			if err == io.EOF {
				d.at = from + int64(n)
			}
			return maps.Clone(d.ids)
		}
		from += int64(n - delegateMarkMax)
	}
}

// chatDelegates are the helpers that the chat of this session started: a new chat in the session shows none of the old ones.
func (h *Hub) chatDelegates(session string) []Msg {
	s := h.sessionByName(session)
	if s == nil || s.JSONLFile == "" {
		return []Msg{}
	}
	v, _ := h.dlgScans.LoadOrStore(session, &delegateScan{})
	ids := v.(*delegateScan).look(s.JSONLFile)
	if len(ids) == 0 {
		return []Msg{}
	}
	return slices.DeleteFunc(h.delegateRows(session), func(m Msg) bool { return !ids[m.Str("id")] })
}

// watchDelegates tells each link the helpers of the chats that it shows and the app on their hidden screen, when they change.
func (h *Hub) watchDelegates(ctx context.Context) {
	type view struct {
		c       *Client
		session string
	}
	told, tests := map[view]string{}, map[view]string{}
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		rows, live, liveTests := map[string][]Msg{}, map[view]string{}, map[view]string{}
		for _, c := range h.clientList(func(*Client) bool { return true }) {
			c.mu.Lock()
			var shown []string
			for s, on := range c.followed {
				if on {
					shown = append(shown, s)
				}
			}
			c.mu.Unlock()
			for _, s := range shown {
				list, ok := rows[s]
				if !ok {
					list = h.chatDelegates(s)
					rows[s] = list
				}
				b, err := json.Marshal(list)
				if err != nil {
					continue
				}
				v := view{c, s}
				live[v] = string(b)
				// The name of the view is in it: a new screen of the same app counts as another one.
				scr := h.screenOf(s)
				if liveTests[v] = scr.view + " " + scr.app; liveTests[v] != cmp.Or(tests[v], " ") {
					_ = c.SendJSON(Msg{"t": "app-screen", "session": s, "on": scr.view != "", "app": scr.app, "w": scr.w, "h": scr.h, "id": scr.view})
				}
				if told[v] != live[v] {
					_ = c.SendJSON(Msg{"t": "delegates", "session": s, "list": list})
				}
			}
		}
		told, tests = live, liveTests
		h.dlgScans.Range(func(k, _ any) bool {
			if h.sessionByName(k.(string)) == nil {
				h.dlgScans.Delete(k)
				h.dlgRows.Delete(k)
			}
			return true
		})
	}
}
