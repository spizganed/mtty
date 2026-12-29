package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unicode/utf8"
)

const (
	maxTextFileBytes = 1024 * 1024 // 1 MiB
	iconMaxDepth     = 6
	iconMaxEntries   = 4000
	iconMaxBytes     = 4 * 1024 * 1024
	iconCacheTTL     = 60 * time.Second
	openMaxDepth     = 4
	openMaxEntries   = 20000
	fileConflictMsg  = "The file changed after you opened it."
)

var projectIconFiles = []string{
	".mtty/icon.png",
	".idea/icon.png",
	"icon.png", "logo.png", "icon.webp", "logo.webp",
	"assets/icon.png", "assets/logo.png", "art/icon.png", "docs/img/icon.png", "docs/icon.png",
	"public/apple-touch-icon.png", "public/favicon.png", "public/logo.png", "public/icon.png",
	"static/favicon.png", "static/logo.png",
	"src-tauri/icons/128x128.png", "src-tauri/icons/icon.png",
	"app/src/main/res/mipmap-xxxhdpi/ic_launcher.png", "app/src/main/res/mipmap-xxhdpi/ic_launcher.png",
	"app/src/main/ic_launcher-playstore.png", "favicon.png",
}

var iconSkipDirs = map[string]bool{
	"node_modules": true, "build": true, "target": true, "dist": true, "out": true,
	"local": true, "refs": true, "vendor": true, "third_party": true, "third-party": true,
	"__pycache__": true,
}

var iconExts = map[string]bool{
	"png": true, "jpg": true, "jpeg": true, "webp": true,
}

var openSkipDirs = map[string]bool{
	"node_modules": true, ".git": true, "build": true, ".gradle": true,
	"dist": true, "target": true, ".cache": true,
}

var phoneTopDirs = []string{"Download", "Documents", "DCIM", "Pictures", "Movies", "Music", "Android"}

type iconCacheEntry struct {
	at   time.Time
	path string
}

var (
	iconCacheMu sync.Mutex
	iconCache   = make(map[string]iconCacheEntry)
)

func (h *Hub) handleFilesStorageMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "ls", "files":
		h.handleListDir(c, t, m)
	case "cat", "read-file":
		h.handleReadFile(c, t, m)
	case "save":
		h.handleSaveFile(c, m)
	case "open-path", "open":
		h.handleOpenPath(c, t, m)
	case "project-files":
		h.handleProjectFiles(c, m)
	case "skip-step":
		h.handleSkipStep(c, m)
	case "project-icon":
		h.handleProjectIcon(c, m)
	case "workspaces":
		h.handleWorkspaces(c)
	case "workspace-add", "workspace-remove":
		h.handleWorkspaceEdit(c, t, m)
	case "storage":
		h.handleStorage(c, m)
	case "tmp-clean", "tmp-clean-state":
		h.handleTmpClean(c, t, m)
	default:
		return false
	}
	return true
}

func (h *Hub) resolveUserPath(raw, cwd string) string {
	p := strings.TrimSpace(raw)
	if p == "" || p == "." {
		if cwd != "" {
			return filepath.Clean(cwd)
		}
		return h.home
	}
	if p == "~" {
		return h.home
	}
	if strings.HasPrefix(p, "~/") {
		return filepath.Clean(filepath.Join(h.home, p[2:]))
	}
	if filepath.IsAbs(p) {
		return filepath.Clean(p)
	}
	base := h.home
	if cwd != "" {
		base = h.resolveUserPath(cwd, "")
	}
	return filepath.Clean(filepath.Join(base, p))
}

// linkCwd is the folder for a relative path: the one of the message, else the session that the link shows.
func (h *Hub) linkCwd(c *Client, m Msg) string {
	if d := m.Str("cwd"); d != "" {
		return d
	}
	c.writeMu.Lock()
	name := c.session
	c.writeMu.Unlock()
	if s := h.sessionByName(name); s != nil {
		return s.Path
	}
	return ""
}

func (h *Hub) handleListDir(c *Client, t string, m Msg) {
	dir := h.resolveUserPath(m.Str("path"), h.linkCwd(c, m))
	entries, err := os.ReadDir(dir)
	if err != nil {
		c.SendError(err.Error())
		return
	}
	type dirEntry struct {
		Name  string `json:"name"`
		IsDir bool   `json:"isDir"`
		Size  int64  `json:"size"`
		Mtime int64  `json:"mtime"`
	}
	list := make([]dirEntry, 0, len(entries))
	for _, e := range entries {
		var size, mtime int64
		isDir := e.IsDir()
		if info, err := e.Info(); err == nil {
			size = info.Size()
			mtime = info.ModTime().UnixMilli()
			if info.Mode()&os.ModeSymlink != 0 {
				if tgt, err := os.Stat(filepath.Join(dir, e.Name())); err == nil {
					isDir = tgt.IsDir()
					size = tgt.Size()
					mtime = tgt.ModTime().UnixMilli()
				}
			}
		}
		list = append(list, dirEntry{
			Name:  e.Name(),
			IsDir: isDir,
			Size:  size,
			Mtime: mtime,
		})
	}
	sort.Slice(list, func(i, j int) bool {
		if list[i].IsDir != list[j].IsDir {
			return list[i].IsDir
		}
		return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name)
	})
	_ = c.SendJSON(Msg{"t": t, "path": dir, "entries": list})
}

func readTextFile(path string) (Msg, error) {
	st, err := os.Stat(path)
	if err != nil {
		return nil, err
	}
	if !st.Mode().IsRegular() {
		return nil, fmt.Errorf("%s is not a file", path)
	}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()

	buf, err := io.ReadAll(io.LimitReader(f, maxTextFileBytes+1))
	if err != nil {
		return nil, err
	}
	cut := int64(len(buf)) > maxTextFileBytes
	if cut {
		buf = buf[:maxTextFileBytes]
	}
	size := int64(len(buf))
	if cut {
		if st.Size() > maxTextFileBytes+1 {
			size = st.Size()
		} else {
			size = maxTextFileBytes + 1
		}
	}
	mtime := st.ModTime().UnixMilli()
	if bytes.IndexByte(buf, 0) >= 0 {
		return Msg{
			"path":   path,
			"size":   size,
			"mtime":  mtime,
			"binary": true,
			"text":   "",
		}, nil
	}
	validUTF8 := utf8.Valid(buf)
	text := string(buf)
	if !validUTF8 {
		text = string(bytes.ToValidUTF8(buf, []byte("\uFFFD")))
	}
	return Msg{
		"path":      path,
		"size":      size,
		"mtime":     mtime,
		"binary":    false,
		"truncated": cut,
		"utf8":      validUTF8,
		"text":      text,
	}, nil
}

func (h *Hub) handleReadFile(c *Client, t string, m Msg) {
	file := h.resolveUserPath(m.Str("path"), h.linkCwd(c, m))
	res, err := readTextFile(file)
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	if t == "cat" {
		res["t"] = "file"
	} else {
		res["t"] = t
	}
	_ = c.SendJSON(res)
}

func (h *Hub) handleSaveFile(c *Client, m Msg) {
	rawPath := m.Str("path")
	full := h.resolveUserPath(rawPath, m.Str("cwd"))
	resolved, err := filepath.EvalSymlinks(full)
	if err != nil {
		_ = c.SendJSON(Msg{"t": "save-error", "path": rawPath, "error": err.Error(), "conflict": false})
		return
	}
	st, err := os.Stat(resolved)
	if err != nil {
		_ = c.SendJSON(Msg{"t": "save-error", "path": rawPath, "error": err.Error(), "conflict": false})
		return
	}
	if !st.Mode().IsRegular() {
		_ = c.SendJSON(Msg{"t": "save-error", "path": rawPath, "error": resolved + " is not a file", "conflict": false})
		return
	}
	force, _ := m.Bool("force")
	if !force {
		if want := int64(m.Int("mtime")); want != 0 && st.ModTime().UnixMilli() != want {
			_ = c.SendJSON(Msg{"t": "save-error", "path": rawPath, "error": fileConflictMsg, "conflict": true})
			return
		}
	}
	text, ok := m["text"].(string)
	if !ok || len(text) > maxTextFileBytes {
		_ = c.SendJSON(Msg{"t": "save-error", "path": rawPath, "error": "The text is too long to save here.", "conflict": false})
		return
	}
	if err := writeAtomicFile(resolved, []byte(text), st.Mode().Perm()); err != nil {
		_ = c.SendJSON(Msg{"t": "save-error", "path": rawPath, "error": err.Error(), "conflict": false})
		return
	}
	var newMtime int64
	if nst, err := os.Stat(resolved); err == nil {
		newMtime = nst.ModTime().UnixMilli()
	}
	_ = c.SendJSON(Msg{"t": "saved", "path": resolved, "mtime": newMtime})
}

func splitPathLine(p string) (string, *int) {
	allDigits := func(s string) bool {
		if s == "" {
			return false
		}
		for i := 0; i < len(s); i++ {
			if s[i] < '0' || s[i] > '9' {
				return false
			}
		}
		return true
	}
	if i := strings.LastIndexByte(p, ':'); i >= 0 && allDigits(p[i+1:]) {
		r1, l2 := p[:i], p[i+1:]
		if j := strings.LastIndexByte(r1, ':'); j >= 0 && allDigits(r1[j+1:]) {
			var n int
			fmt.Sscanf(r1[j+1:], "%d", &n)
			return r1[:j], &n
		}
		var n int
		fmt.Sscanf(l2, "%d", &n)
		return r1, &n
	}
	return p, nil
}

func pathExists(p string) bool {
	_, err := os.Stat(p)
	return err == nil
}

func isDir(p string) bool {
	st, err := os.Stat(p)
	return err == nil && st.IsDir()
}

func resolveNamedPath(raw, base, home, sdcard string) string {
	if p := resolveExactPath(raw, base, home, sdcard); p != "" {
		return p
	}
	bare := strings.TrimRight(raw, ".,;:!?)\"'")
	if bare == "" {
		return ""
	}
	if bare != raw {
		if p := resolveExactPath(bare, base, home, sdcard); p != "" {
			return p
		}
	}
	if !strings.ContainsRune(bare, '/') {
		projRoot := filepath.Join(home, "projects")
		if p := findDirCaseInsensitive(projRoot, bare); p != "" {
			return p
		}
		if groups, err := os.ReadDir(projRoot); err == nil {
			for _, g := range groups {
				gp := filepath.Join(projRoot, g.Name())
				if isDir(gp) {
					if p := findDirCaseInsensitive(gp, bare); p != "" {
						return p
					}
				}
			}
		}
	}
	return ""
}

func findDirCaseInsensitive(dir, name string) string {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return ""
	}
	for _, e := range entries {
		if strings.EqualFold(e.Name(), name) {
			p := filepath.Join(dir, e.Name())
			if isDir(p) {
				return p
			}
		}
	}
	return ""
}

func resolveExactPath(raw, base, home, sdcard string) string {
	var first string
	switch {
	case raw == "~":
		first = home
	case strings.HasPrefix(raw, "~/"):
		first = filepath.Clean(filepath.Join(home, raw[2:]))
	case filepath.IsAbs(raw):
		first = filepath.Clean(raw)
	default:
		first = filepath.Clean(filepath.Join(base, raw))
	}
	if pathExists(first) {
		return first
	}
	for _, top := range phoneTopDirs {
		if strings.HasPrefix(raw, top+"/") {
			cand := filepath.Clean(filepath.Join(sdcard, raw))
			if pathExists(cand) {
				return cand
			}
		}
	}
	if strings.TrimSpace(raw) == "" || strings.HasPrefix(raw, "/") || strings.HasPrefix(raw, "~") {
		return ""
	}
	for dir := filepath.Dir(base); ; dir = filepath.Dir(dir) {
		cand := filepath.Clean(filepath.Join(dir, raw))
		if pathExists(cand) {
			return cand
		}
		if dir == filepath.Dir(dir) {
			break
		}
	}
	tail := "/" + strings.TrimPrefix(strings.TrimPrefix(raw, "./"), "/")
	trimmed := strings.TrimRight(raw, "/")
	last := trimmed
	if i := strings.LastIndexByte(trimmed, '/'); i >= 0 {
		last = trimmed[i+1:]
	}
	seen := make(map[string]bool)
	for _, root := range []string{base, home, sdcard} {
		n := 0
		level := []string{root}
		for depth := 0; depth <= openMaxDepth && len(level) > 0; depth++ {
			var next []string
			for _, d := range level {
				entries, err := os.ReadDir(d)
				if err != nil {
					continue
				}
				for _, e := range entries {
					n++
					if n > openMaxEntries {
						goto nextRoot
					}
					p := filepath.Join(d, e.Name())
					if seen[p] {
						continue
					}
					seen[p] = true
					if e.Name() == last && (strings.HasSuffix(p, tail) || !strings.ContainsRune(raw, '/')) {
						return p
					}
					if !openSkipDirs[e.Name()] && !strings.HasPrefix(e.Name(), ".") && isDir(p) {
						next = append(next, p)
					}
				}
			}
			sort.Strings(next)
			level = next
		}
	nextRoot:
	}
	return ""
}

func (h *Hub) handleOpenPath(c *Client, t string, m Msg) {
	raw, line := splitPathLine(m.Str("path"))
	base := h.resolveUserPath(m.Str("cwd"), "")
	full := resolveNamedPath(raw, base, h.home, "/sdcard")
	if full == "" {
		b := strings.TrimRight(raw, "/")
		if i := strings.LastIndexByte(b, '/'); i >= 0 {
			b = b[i+1:]
		}
		c.SendError(fmt.Sprintf("Cannot find %s. It is not in this chat folder, your home folder or the phone storage.", b))
		return
	}
	replyType := "opened"
	if t == "open-path" {
		replyType = "open-path"
	}
	_ = c.SendJSON(Msg{"t": replyType, "path": full, "dir": isDir(full), "line": line})
}

const (
	projectFilesDefaultLimit = 15
	projectFilesMaxLimit     = 30
	projectFilesWalkDepth    = 6
	projectFilesWalkMax      = 15000
	projectFilesCacheTTL     = 5 * time.Second
	projectFilesCacheMax     = 4
)

type projectFilesCacheEntry struct {
	at    time.Time
	files []string
}

var (
	projectFilesCacheMu sync.Mutex
	projectFilesCache   = make(map[string]projectFilesCacheEntry)
)

// isAgentLoginFile returns true for agent credential files that mtty must never list, read or export.
func isAgentLoginFile(rel string) bool {
	base := strings.ToLower(filepath.Base(rel))
	switch base {
	case ".credentials.json", "credentials.json", "auth.json", "oauth_creds.json":
		return true
	}
	return false
}

func listProjectFiles(ctx context.Context, dir string) []string {
	if !isDir(dir) {
		return nil
	}
	projectFilesCacheMu.Lock()
	if e, ok := projectFilesCache[dir]; ok && time.Since(e.at) < projectFilesCacheTTL {
		projectFilesCacheMu.Unlock()
		return e.files
	}
	projectFilesCacheMu.Unlock()

	files := listGitProjectFiles(ctx, dir)
	if files == nil {
		files = walkProjectFiles(dir)
	}

	projectFilesCacheMu.Lock()
	if len(projectFilesCache) >= projectFilesCacheMax {
		clear(projectFilesCache)
	}
	projectFilesCache[dir] = projectFilesCacheEntry{at: time.Now(), files: files}
	projectFilesCacheMu.Unlock()
	return files
}

func listGitProjectFiles(ctx context.Context, dir string) []string {
	cmd := exec.CommandContext(ctx, "git", "-C", dir, "ls-files", "-z", "--cached", "--others", "--exclude-standard")
	out, err := cmd.Output()
	if err != nil {
		return nil
	}
	parts := bytes.Split(out, []byte{0})
	files := make([]string, 0, len(parts))
	for _, b := range parts {
		if len(b) == 0 || !utf8.Valid(b) {
			continue
		}
		rel := string(b)
		if isAgentLoginFile(rel) {
			continue
		}
		files = append(files, rel)
	}
	return files
}

func walkProjectFiles(dir string) []string {
	type node struct {
		dir, rel string
		depth    int
	}
	queue := []node{{dir: dir, rel: "", depth: 0}}
	var files []string
	seen := 0
	for len(queue) > 0 && seen < projectFilesWalkMax {
		cur := queue[0]
		queue = queue[1:]
		entries, err := os.ReadDir(cur.dir)
		if err != nil {
			continue
		}
		for _, e := range entries {
			seen++
			if seen > projectFilesWalkMax {
				break
			}
			name := e.Name()
			if strings.HasPrefix(name, ".") {
				continue
			}
			rel := name
			if cur.rel != "" {
				rel = cur.rel + "/" + name
			}
			if e.IsDir() {
				if cur.depth+1 < projectFilesWalkDepth && !openSkipDirs[name] && !iconSkipDirs[name] {
					queue = append(queue, node{dir: filepath.Join(cur.dir, name), rel: rel, depth: cur.depth + 1})
				}
				continue
			}
			if isAgentLoginFile(rel) {
				continue
			}
			files = append(files, rel)
		}
	}
	return files
}

func matchProjectFiles(files []string, query string, limit int) []string {
	if limit <= 0 {
		limit = projectFilesDefaultLimit
	}
	if limit > projectFilesMaxLimit {
		limit = projectFilesMaxLimit
	}
	q := strings.ToLower(strings.TrimSpace(query))
	type hit struct {
		path string
		tier int
		base int
	}
	var hits []hit
	for _, p := range files {
		if q == "" {
			hits = append(hits, hit{path: p, tier: strings.Count(p, "/"), base: len(filepath.Base(p))})
			continue
		}
		lowerPath := strings.ToLower(p)
		if !strings.Contains(lowerPath, q) {
			continue
		}
		base := strings.ToLower(filepath.Base(p))
		tier := 2
		if strings.HasPrefix(base, q) {
			tier = 0
		} else if strings.Contains(base, q) {
			tier = 1
		}
		hits = append(hits, hit{path: p, tier: tier, base: len(base)})
	}
	sort.Slice(hits, func(i, j int) bool {
		if hits[i].tier != hits[j].tier {
			return hits[i].tier < hits[j].tier
		}
		if hits[i].base != hits[j].base {
			return hits[i].base < hits[j].base
		}
		if len(hits[i].path) != len(hits[j].path) {
			return len(hits[i].path) < len(hits[j].path)
		}
		return hits[i].path < hits[j].path
	})
	if len(hits) > limit {
		hits = hits[:limit]
	}
	out := make([]string, len(hits))
	for i, h := range hits {
		out[i] = h.path
	}
	return out
}

func (h *Hub) handleProjectFiles(c *Client, m Msg) {
	rawCwd := m.Str("cwd")
	query := m.Str("query")
	limit := m.Int("limit")
	dir := h.resolveUserPath(rawCwd, h.linkCwd(c, m))
	h.spawn("project-files", func() {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		files := matchProjectFiles(listProjectFiles(ctx, dir), query, limit)
		_ = c.SendJSON(Msg{"t": "project-files", "cwd": rawCwd, "query": query, "files": files})
	})
}

func iconNameKind(stem, project string) (int, bool) {
	s := strings.ToLower(stem)
	s = strings.TrimRight(s, "0123456789")
	s = strings.TrimRight(s, "-_")
	switch s {
	case "icon", "app-icon", "app_icon", "appicon":
		return 0, true
	case "ic_launcher":
		return 1, true
	case "apple-touch-icon":
		return 2, true
	case "logo":
		return 3, true
	case "favicon":
		return 4, true
	case "ic_launcher_round":
		return 5, true
	}
	if project != "" {
		if s == project+"-icon" {
			return 0, true
		}
		if s == project+"-logo" {
			return 3, true
		}
	}
	return 0, false
}

func iconDensityRank(dirName string) int {
	switch dirName {
	case "mipmap-xxxhdpi", "drawable-xxxhdpi":
		return 0
	case "mipmap-xxhdpi", "drawable-xxhdpi":
		return 1
	case "mipmap-xhdpi", "drawable-xhdpi":
		return 2
	case "mipmap-hdpi", "drawable-hdpi":
		return 3
	case "mipmap-mdpi", "drawable-mdpi":
		return 4
	default:
		return 9
	}
}

func findProjectIcon(dir string) string {
	for _, rel := range projectIconFiles {
		cand := filepath.Join(dir, rel)
		if pathExists(cand) {
			return cand
		}
	}
	iconCacheMu.Lock()
	if e, ok := iconCache[dir]; ok && time.Since(e.at) < iconCacheTTL && (e.path == "" || pathExists(e.path)) {
		iconCacheMu.Unlock()
		return e.path
	}
	iconCacheMu.Unlock()

	found := searchProjectIcon(dir)
	iconCacheMu.Lock()
	iconCache[dir] = iconCacheEntry{at: time.Now(), path: found}
	iconCacheMu.Unlock()
	return found
}

func searchProjectIcon(dir string) string {
	project := strings.ToLower(filepath.Base(dir))
	type node struct {
		dir   string
		depth int
	}
	type rank struct {
		kind, density, depth int
		size                 int64
	}
	better := func(a, b rank) bool {
		if a.kind != b.kind {
			return a.kind < b.kind
		}
		if a.density != b.density {
			return a.density < b.density
		}
		if a.depth != b.depth {
			return a.depth < b.depth
		}
		return a.size > b.size
	}
	queue := []node{{dir: dir, depth: 0}}
	seen := 0
	hasBest := false
	var bestRank rank
	var bestPath string

	for len(queue) > 0 && seen <= iconMaxEntries {
		cur := queue[0]
		queue = queue[1:]
		entries, err := os.ReadDir(cur.dir)
		if err != nil {
			continue
		}
		folder := filepath.Base(cur.dir)
		for _, e := range entries {
			seen++
			if seen > iconMaxEntries {
				break
			}
			name := e.Name()
			p := filepath.Join(cur.dir, name)
			if e.IsDir() {
				hidden := strings.HasPrefix(name, ".") && name != ".mtty" && name != ".idea"
				if cur.depth+1 < iconMaxDepth && !hidden && !iconSkipDirs[name] {
					queue = append(queue, node{dir: p, depth: cur.depth + 1})
				}
				continue
			}
			dot := strings.LastIndexByte(name, '.')
			if dot <= 0 {
				continue
			}
			ext := strings.ToLower(name[dot+1:])
			if !iconExts[ext] {
				continue
			}
			kind, ok := iconNameKind(name[:dot], project)
			if !ok {
				continue
			}
			st, err := os.Stat(p)
			if err != nil || !st.Mode().IsRegular() || st.Size() == 0 || st.Size() > iconMaxBytes {
				continue
			}
			r := rank{kind: kind, density: iconDensityRank(folder), depth: cur.depth, size: st.Size()}
			if !hasBest || better(r, bestRank) {
				hasBest = true
				bestRank = r
				bestPath = p
			}
		}
	}
	return bestPath
}

func (h *Hub) handleProjectIcon(c *Client, m Msg) {
	dir := h.resolveUserPath(m.Str("path"), m.Str("cwd"))
	icon := findProjectIcon(dir)
	var iconVal any
	if icon != "" {
		iconVal = icon
	}
	_ = c.SendJSON(Msg{"t": "project-icon", "path": dir, "icon": iconVal})
}

func (h *Hub) workspacesFile() string {
	return filepath.Join(h.configDir, "workspaces.json")
}

// loadWorkspaces reads the saved folders: a list, or {"list": [...]} of an early Go build.
func (h *Hub) loadWorkspaces() []string {
	b, err := os.ReadFile(h.workspacesFile())
	if err != nil {
		return nil
	}
	list, _ := parseWorkspaces(b)
	return list
}

func parseWorkspaces(b []byte) ([]string, error) {
	var list []string
	err := json.Unmarshal(b, &list)
	if err != nil {
		var obj struct {
			List []string `json:"list"`
		}
		if json.Unmarshal(b, &obj) == nil {
			return obj.List, nil
		}
	}
	return list, err
}

// editWorkspaces changes the list. A file that does not parse stays as it is: the user can mend it.
func (h *Hub) editWorkspaces(fn func([]string) []string) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	var list []string
	b, err := os.ReadFile(h.workspacesFile())
	if err == nil {
		if list, err = parseWorkspaces(b); err != nil {
			return fmt.Errorf("%s: %w", h.workspacesFile(), err)
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return err
	}
	if b, err = json.MarshalIndent(append([]string{}, fn(list)...), "", " "); err != nil {
		return err
	}
	return writeUserFile(h.workspacesFile(), b)
}

func (h *Hub) handleWorkspaces(c *Client) {
	type wsItem struct {
		Name string `json:"name"`
		Path string `json:"path"`
		Icon string `json:"icon,omitempty"`
	}
	seen := make(map[string]bool)
	var list []wsItem
	add := func(p string) {
		p = filepath.Clean(p)
		if seen[p] || !isDir(p) {
			return
		}
		seen[p] = true
		list = append(list, wsItem{
			Name: filepath.Base(p),
			Path: p,
			Icon: findProjectIcon(p),
		})
	}
	projDir := filepath.Join(h.home, "projects")
	if entries, err := os.ReadDir(projDir); err == nil {
		for _, e := range entries {
			if !strings.HasPrefix(e.Name(), ".") && e.IsDir() {
				add(filepath.Join(projDir, e.Name()))
			}
		}
	}
	for _, p := range h.loadWorkspaces() {
		add(h.resolveUserPath(p, ""))
	}
	if list == nil {
		list = []wsItem{}
	}
	_ = c.SendJSON(Msg{"t": "workspaces", "list": list})
}

func (h *Hub) handleWorkspaceEdit(c *Client, t string, m Msg) {
	p := h.resolveUserPath(m.Str("path"), "")
	if t == "workspace-add" && !isDir(p) {
		h.sendErrorID(c, m["id"], m.Str("path")+" is not a folder")
		return
	}
	err := h.editWorkspaces(func(list []string) []string {
		list = slices.DeleteFunc(list, func(x string) bool { return filepath.Clean(x) == p })
		if t == "workspace-add" {
			list = append(list, p)
		}
		return list
	})
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	h.broadcastProjects()
}

func (h *Hub) handleStorage(c *Client, m Msg) {
	target := h.resolveUserPath(m.Str("path"), "")
	if target == "" {
		target = h.home
	}
	var fs syscall.Statfs_t
	if err := syscall.Statfs(target, &fs); err != nil {
		c.SendError(err.Error())
		return
	}
	total := uint64(fs.Blocks) * uint64(fs.Bsize)
	free := uint64(fs.Bfree) * uint64(fs.Bsize)
	avail := uint64(fs.Bavail) * uint64(fs.Bsize)
	used := total - free
	_ = c.SendJSON(Msg{
		"t":     "storage",
		"path":  target,
		"total": total,
		"used":  used,
		"free":  free,
		"avail": avail,
	})
}

// ---- The clean of /tmp ----
//
// A normal Linux empties /tmp at boot. This system does not, so mttyd does it: every hour, when the last session closes,
// and when the user asks. It never removes what a process holds, a socket, a pipe, a lock, or the folders of tmux and X.

const (
	tmpAgeIdle   = 6 * time.Hour
	tmpAgeClosed = time.Hour
	// A folder with more entries is not walked to its end: it counts as in use.
	tmpWalkMax = 20000
)

var tmpCleanRunning atomic.Bool

func (h *Hub) tmpCleanFile() string { return filepath.Join(h.configDir, "tmp-clean.json") }

func (h *Hub) tmpCleanReply() Msg {
	r := Msg{"off": true, "last": nil} // the user turns it on in Cleanup
	if b, err := os.ReadFile(h.tmpCleanFile()); err == nil {
		var saved Msg
		_ = json.Unmarshal(b, &saved)
		for k, v := range saved {
			r[k] = v
		}
	}
	r["t"], r["running"] = "tmp-clean", tmpCleanRunning.Load()
	return r
}

func (h *Hub) saveTmpClean(k string, v any) {
	if err := h.editJSON(h.tmpCleanFile(), func(o map[string]any) error { o[k] = v; return nil }); err != nil {
		h.logError("tmp clean", err.Error())
	}
}

func (h *Hub) handleTmpClean(c *Client, t string, m Msg) {
	if t == "tmp-clean" {
		if off, ok := m.Bool("off"); ok {
			h.saveTmpClean("off", off)
		}
		if isTruthy(m["now"]) {
			h.spawn("tmp clean", func() {
				for !h.cleanLeftovers(tmpAgeClosed, "manual") { // one runs: this one waits for its turn
					time.Sleep(200 * time.Millisecond)
				}
				_ = c.SendJSON(h.tmpCleanReply())
			})
		}
	}
	_ = c.SendJSON(h.tmpCleanReply())
}

// runTmpCleaner cleans a minute after the start, then every hour, and when the last session closes.
func (h *Hub) runTmpCleaner(ctx context.Context) {
	next := time.After(time.Minute)
	for {
		age, why := tmpAgeIdle, "hourly"
		select {
		case <-ctx.Done():
			return
		case <-next:
			next = time.After(time.Hour)
		case <-h.idle:
			age, why = tmpAgeClosed, "closed"
		}
		h.sweepAttachments() // our own files: also with Auto Clean off
		if h.tmpCleanReply()["off"] != true {
			h.cleanLeftovers(age, why)
		}
	}
}

func (h *Hub) openChatIDs() map[string]bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	out := map[string]bool{}
	for _, s := range h.sessions {
		if id, _ := chatIDOf(s.JSONLFile).(string); id != "" {
			out[id] = true
		}
		if s.Resume != "" {
			out[s.Resume] = true
		}
	}
	return out
}

// cleanLeftovers cleans /tmp and the status files of sessions that closed a week ago. False: another clean runs.
func (h *Hub) cleanLeftovers(age time.Duration, why string) bool {
	if !tmpCleanRunning.CompareAndSwap(false, true) {
		return false
	}
	now := time.Now()
	chats := h.openChatIDs()
	count, freed := cleanDir(os.TempDir(), now.Add(-age), func(name string) bool { return tmpKeeps(name) || chats[name] })
	n, b := h.cleanSpots(now, os.TempDir(), "/", chats, h.ssOpenSessionNames())
	tmpCleanRunning.Store(false)
	h.saveTmpClean("last", Msg{"count": count + n, "bytes": freed + b, "at": now.UnixMilli(), "why": why})
	return true
}

// tmpKeeps names what a running system needs in /tmp at any age. mtty-attach holds the pictures of chats and has a sweep of its own.
func tmpKeeps(n string) bool {
	switch n {
	case "mtty-attach", "opencode-chat", "codex-chat", "mtty-pulse", "mtty-sound", ".X11-unix", ".ICE-unix", ".font-unix", ".XIM-unix", ".Test-unix":
		return true
	}
	for _, p := range []string{"tmux-", "systemd-", "ssh-"} {
		if strings.HasPrefix(n, p) {
			return true
		}
	}
	for _, p := range []string{".lock", ".pid", ".sock", "-lock"} {
		if strings.HasSuffix(n, p) {
			return true
		}
	}
	return false
}

// touched is when a file came or changed: tar and `cp -p` give a new file its old mtime, its ctime is the time it came.
func touched(fi os.FileInfo) time.Time {
	t := fi.ModTime()
	if st, ok := fi.Sys().(*syscall.Stat_t); ok {
		if c := time.Unix(st.Ctim.Unix()); c.After(t) {
			return c
		}
	}
	return t
}

// heldPaths lists the paths under root that a process has open or works in.
func heldPaths(root string) []string {
	var out []string
	add := func(link string) {
		if t, err := os.Readlink(link); err == nil && strings.HasPrefix(t, root+"/") {
			out = append(out, strings.TrimSuffix(t, " (deleted)"))
		}
	}
	for _, pid := range ssSafeList("/proc") {
		if pid[0] < '0' || pid[0] > '9' {
			continue
		}
		add("/proc/" + pid + "/cwd")
		for _, fd := range ssSafeList("/proc/" + pid + "/fd") {
			add("/proc/" + pid + "/fd/" + fd)
		}
	}
	return out
}

// cleanDir removes the entries of root with nothing in them touched after cutoff. In claude-0 each session has a folder
// two levels down: those go one by one.
func cleanDir(root string, cutoff time.Time, keeps func(name string) bool) (count int, freed int64) {
	held := heldPaths(root)
	var clean func(dir string, depth int)
	clean = func(dir string, depth int) {
		for _, name := range ssSafeList(dir) {
			p := filepath.Join(dir, name)
			fi, err := os.Lstat(p)
			if err != nil || keeps(name) {
				continue
			}
			if fi.IsDir() && (depth == 0 && name == "claude-0" || depth == 1) {
				clean(p, depth+1)
				continue
			}
			if !fi.IsDir() && !fi.Mode().IsRegular() && fi.Mode()&os.ModeSymlink == 0 {
				continue // a socket, a pipe, a device
			}
			if slices.ContainsFunc(held, func(x string) bool { return x == p || strings.HasPrefix(x, p+"/") }) {
				continue
			}
			size, old := measureOld(p, cutoff)
			if old && os.RemoveAll(p) == nil {
				count++
				freed += size
			}
		}
	}
	clean(root, 0)
	return count, freed
}

// measureOld gives the size of p, and whether nothing in it was touched after cutoff.
func measureOld(p string, cutoff time.Time) (size int64, old bool) {
	seen := 0
	stop := errors.New("in use")
	err := filepath.WalkDir(p, func(_ string, d os.DirEntry, err error) error {
		if err != nil {
			return stop // unknown: it stays
		}
		fi, err := d.Info()
		if seen++; err != nil || seen > tmpWalkMax || touched(fi).After(cutoff) {
			return stop
		}
		size += fi.Size()
		return nil
	})
	return size, err == nil
}
