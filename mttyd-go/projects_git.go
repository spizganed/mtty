package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

const (
	pgGitTimeout      = 30 * time.Second
	pgCheckoutTimeout = 15 * time.Minute
	pgFindTimeout     = 60 * time.Second
	pgCloneTimeout    = time.Hour
)

func (h *Hub) handleProjectsGitMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "projects":
		_ = c.SendJSON(Msg{"t": "projects", "list": h.pgProjects(false)})
	case "repos":
		h.pgHandleRepos(c, m)
	case "project-clone":
		h.pgHandleProjectClone(c, m)
	case "project-new":
		h.pgHandleProjectNew(c, m)
	case "project-trash":
		h.pgHandleProjectTrash(c, m)
	case "workspace-find":
		h.pgHandleWorkspaceFind(c)
	case "branches":
		h.pgHandleBranches(c, m)
	case "branch-use":
		h.pgHandleBranchUse(c, m)
	default:
		return false
	}
	return true
}

// broadcastProjects tells every link the projects after a change.
func (h *Hub) broadcastProjects() {
	h.Broadcast(Msg{"t": "projects", "list": h.pgProjects(false)})
}

func pgRun(timeout time.Duration, name string, args ...string) (string, error) {
	ctx := context.Background()
	var cancel context.CancelFunc
	if timeout > 0 {
		ctx, cancel = context.WithTimeout(ctx, timeout)
		defer cancel()
	}
	cmd := exec.CommandContext(ctx, name, args...)
	// No question for a password or a host key: nobody can answer it, and the queue would wait for ever.
	cmd.Env = append(os.Environ(), "GIT_TERMINAL_PROMPT=0", "GH_PROMPT_DISABLED=1", "GIT_SSH_COMMAND=ssh -oBatchMode=yes")
	cmd.WaitDelay = 2 * time.Second
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err := cmd.Run()
	if err != nil {
		if timeout > 0 && ctx.Err() == context.DeadlineExceeded {
			return "", fmt.Errorf("Command failed: %s (timeout)", name)
		}
		errText := strings.TrimSpace(stderr.String())
		if errText == "" {
			errText = fmt.Sprintf("Command failed: %s %s", name, strings.Join(args, " "))
		}
		return "", fmt.Errorf("%s", errText)
	}
	return stdout.String(), nil
}

func pgGit(timeout time.Duration, cwd string, args ...string) (string, error) {
	a := make([]string, 0, len(args)+2)
	a = append(a, "-C", cwd)
	a = append(a, args...)
	out, err := pgRun(timeout, "git", a...)
	if err != nil {
		return "", err
	}
	return strings.TrimSpace(out), nil
}

func pgWordStart(r rune) bool {
	return (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_'
}

func pgValidNameChars(s string) bool {
	for _, r := range s {
		if !pgWordStart(r) && r != '.' && r != '-' {
			return false
		}
	}
	return true
}

func pgProjectPath(home, name string) (string, error) {
	first, size := utf8.DecodeRuneInString(name)
	ok := size > 0 && first != utf8.RuneError && pgWordStart(first) && utf8.RuneCountInString(name) <= 64 && pgValidNameChars(name)
	if !ok {
		return "", fmt.Errorf(`A project name uses letters, digits, ".", "_" and "-" only`)
	}
	return filepath.Join(home, "projects", name), nil
}

func pgIsRepo(s string) bool {
	owner, name, ok := strings.Cut(s, "/")
	if !ok {
		return false
	}
	first, size := utf8.DecodeRuneInString(owner)
	if size == 0 || first == utf8.RuneError || !pgWordStart(first) || !pgValidNameChars(owner) {
		return false
	}
	return name != "" && pgValidNameChars(name)
}

func pgSlug(s string) string {
	var b strings.Builder
	inRun := false
	for _, r := range s {
		if pgWordStart(r) || r == '.' || r == '-' {
			b.WriteRune(r)
			inRun = false
		} else if !inRun {
			b.WriteByte('-')
			inRun = true
		}
	}
	return b.String()
}

func pgDirMtimeMs(p string) (float64, bool) {
	info, err := os.Stat(p)
	if err != nil {
		return 0, false
	}
	mt := info.ModTime()
	return float64(mt.UnixNano()) / 1e6, true
}

func pgRealPath(p string) string {
	if r, err := filepath.EvalSymlinks(p); err == nil {
		return r
	}
	return filepath.Clean(p)
}

func pgGitState(path string) any {
	if !pathExists(filepath.Join(path, ".git")) {
		return nil
	}
	out, err := pgRun(pgGitTimeout, "git", "-C", path, "--no-optional-locks", "status", "--porcelain=v1", "-b")
	if err != nil {
		return nil
	}
	rawLines := strings.Split(out, "\n")
	lines := make([]string, 0, len(rawLines))
	for _, l := range rawLines {
		if l != "" {
			lines = append(lines, l)
		}
	}
	if len(lines) == 0 {
		return nil
	}
	first := strings.TrimPrefix(lines[0], "## ")
	branch, _, _ := strings.Cut(first, "...")
	branch = strings.TrimPrefix(branch, "No commits yet on ")
	return Msg{
		"branch":  branch,
		"changed": len(lines) - 1,
	}
}

func pgRepoGroup(dir string) (isGroup bool, main string, repos []string) {
	if pathExists(filepath.Join(dir, ".git")) {
		return false, "", nil
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return false, "", nil
	}
	dirBase := filepath.Base(dir)
	for _, e := range entries {
		if !e.IsDir() || strings.HasPrefix(e.Name(), ".") {
			continue
		}
		p := filepath.Join(dir, e.Name())
		if pathExists(filepath.Join(p, ".git")) {
			repos = append(repos, p)
			if e.Name() == dirBase {
				main = p
			}
		}
	}
	if len(repos) == 0 {
		return false, "", nil
	}
	return true, main, repos
}

// pgProjects lists the projects. pathsOnly: just their folders, with no git and no icon.
func (h *Hub) pgProjects(pathsOnly bool) []Msg {
	pdir := filepath.Join(h.home, "projects")
	_ = os.MkdirAll(pdir, 0o755)

	type candidate struct {
		dir      string
		saved    bool
		modified float64
	}
	var cands []candidate
	seen := make(map[string]bool)

	if entries, err := os.ReadDir(pdir); err == nil {
		for _, e := range entries {
			if !e.IsDir() || strings.HasPrefix(e.Name(), ".") {
				continue
			}
			p := filepath.Join(pdir, e.Name())
			seen[p] = true
			if mt, ok := pgDirMtimeMs(p); ok {
				cands = append(cands, candidate{dir: p, saved: false, modified: mt})
			}
		}
	}
	for _, p := range h.loadWorkspaces() {
		if seen[p] || !isDir(p) {
			continue
		}
		if mt, ok := pgDirMtimeMs(p); ok {
			cands = append(cands, candidate{dir: p, saved: true, modified: mt})
		}
	}

	results := make([]Msg, len(cands))
	sem := make(chan struct{}, 4)
	var wg sync.WaitGroup
	for i, cand := range cands {
		wg.Add(1)
		go func(idx int, item candidate) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()

			var isGroup bool
			var mainRepo string
			var groupRepos []string
			if !item.saved {
				isGroup, mainRepo, groupRepos = pgRepoGroup(item.dir)
			}
			path := item.dir
			if isGroup && mainRepo != "" {
				path = mainRepo
			}
			if pathsOnly {
				results[idx] = Msg{"path": path}
				return
			}

			var repos []Msg
			if isGroup {
				repos = make([]Msg, 0, len(groupRepos))
				for _, r := range groupRepos {
					if r == path {
						continue
					}
					repos = append(repos, Msg{
						"name": filepath.Base(r),
						"path": r,
						"git":  pgGitState(r),
					})
				}
			}

			icon := findProjectIcon(path)
			if icon == "" && isGroup {
				icon = findProjectIcon(item.dir)
			}

			o := Msg{
				"name":     filepath.Base(item.dir),
				"path":     path,
				"git":      pgGitState(path),
				"modified": item.modified,
				"saved":    item.saved,
			}
			if icon != "" {
				o["icon"] = icon
			}
			if isGroup {
				o["dir"] = item.dir
				o["repos"] = repos
			}
			results[idx] = o
		}(i, cand)
	}
	wg.Wait()

	sort.Slice(results, func(i, j int) bool {
		mi, _ := results[i]["modified"].(float64)
		mj, _ := results[j]["modified"].(float64)
		return mi > mj
	})
	return results
}

func (h *Hub) pgHandleRepos(c *Client, m Msg) {
	out, err := pgRun(pgFindTimeout, "gh", "repo", "list", "--limit", "200", "--json", "nameWithOwner,isPrivate,description,updatedAt")
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	var list any
	if err := json.Unmarshal([]byte(out), &list); err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	_ = c.SendJSON(Msg{"t": "repos", "list": list})
}

func (h *Hub) pgHandleProjectClone(c *Client, m Msg) {
	repo := m.Str("repo")
	if !pgIsRepo(repo) {
		h.sendErrorID(c, m["id"], "A repo is owner/name")
		return
	}
	_, repoName, _ := strings.Cut(repo, "/")
	path, err := pgProjectPath(h.home, repoName)
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	name := filepath.Base(path)
	if pathExists(path) {
		h.sendErrorID(c, m["id"], name+" exists already")
		return
	}
	if _, err := pgRun(pgCloneTimeout, "gh", "repo", "clone", repo, path); err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	_ = c.SendJSON(Msg{"t": "cloned", "name": name})
	h.broadcastProjects()
}

func (h *Hub) pgHandleProjectNew(c *Client, m Msg) {
	name := m.Str("name")
	path, err := pgProjectPath(h.home, name)
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	if pathExists(path) {
		h.sendErrorID(c, m["id"], name+" exists already")
		return
	}
	if err := os.Mkdir(path, 0o755); err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	if _, err := pgRun(pgGitTimeout, "git", "init", "-q", "-b", "main", path); err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	h.broadcastProjects()
}

func (h *Hub) pgHandleProjectTrash(c *Client, m Msg) {
	name := m.Str("name")
	path, err := pgProjectPath(h.home, name)
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	if !pathExists(path) {
		h.sendErrorID(c, m["id"], "no project "+name)
		return
	}
	dir := pgRealPath(path)
	prefix := dir + string(filepath.Separator)

	h.mu.RLock()
	var folders []string
	for _, s := range h.sessions {
		folders = append(folders, s.Path)
	}
	h.mu.RUnlock()
	if slices.ContainsFunc(folders, func(f string) bool { return strings.HasPrefix(pgRealPath(f)+"/", prefix) }) {
		h.sendErrorID(c, m["id"], "This project has an open chat. Close the chat first.")
		return
	}

	trash := filepath.Join(h.home, ".local", "share", "mtty", "trash")
	if err := os.MkdirAll(trash, 0o755); err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	ts := time.Now().UTC().Format("2006-01-02T15-04-05.000Z")
	to := filepath.Join(trash, name+"-"+strings.ReplaceAll(ts, ".", "-"))
	if err := os.Rename(path, to); err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	_ = c.SendJSON(Msg{"t": "trashed", "name": m["name"], "to": to})
	h.broadcastProjects()
}

func (h *Hub) pgHandleWorkspaceFind(c *Client) {
	known := make(map[string]bool)
	for _, p := range h.pgProjects(true) {
		if s, ok := p["path"].(string); ok && s != "" {
			known[s] = true
		}
	}
	skip := map[string]bool{
		filepath.Join(h.home, "projects"):                             true,
		filepath.Join(h.home, ".local", "share", "mtty", "worktrees"): true,
	}

	ctx, cancel := context.WithTimeout(context.Background(), pgFindTimeout)
	defer cancel()
	cmd := exec.CommandContext(ctx, "find",
		h.home, "-maxdepth", "4", "-name", ".git", "-type", "d",
		"-not", "-path", "*/node_modules/*",
		"-not", "-path", "*/.cache/*",
		"-not", "-path", "*/.local/*",
		"-not", "-path", "*/.npm/*",
	)
	var stdout bytes.Buffer
	cmd.Stdout = &stdout
	// find exits 1 when it cannot read a folder, but stdout still holds valid hits.
	_ = cmd.Run()

	list := make([]string, 0)
	for _, line := range strings.Split(stdout.String(), "\n") {
		if line == "" {
			continue
		}
		dir := filepath.Dir(line)
		if known[dir] || skip[filepath.Dir(dir)] {
			continue
		}
		list = append(list, dir)
	}
	sort.Strings(list)
	_ = c.SendJSON(Msg{"t": "workspace-found", "list": list})
}

func (h *Hub) pgHandleBranches(c *Client, m Msg) {
	path := m.Str("path")
	current, err := pgGit(pgGitTimeout, path, "symbolic-ref", "--short", "HEAD")
	if err != nil {
		current, err = pgGit(pgGitTimeout, path, "rev-parse", "--abbrev-ref", "HEAD")
		if err != nil {
			h.sendErrorID(c, m["id"], err.Error())
			return
		}
	}
	out, err := pgGit(pgGitTimeout, path, "for-each-ref", "--format=%(refname:short)", "--sort=-committerdate", "refs/heads")
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	list := make([]string, 0)
	for _, l := range strings.Split(out, "\n") {
		if l != "" {
			list = append(list, l)
		}
	}
	statusOut, err := pgGit(pgGitTimeout, path, "--no-optional-locks", "status", "--porcelain")
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	_ = c.SendJSON(Msg{
		"t":       "branches",
		"path":    m["path"],
		"current": current,
		"list":    list,
		"dirty":   statusOut != "",
	})
}

func (h *Hub) pgHandleBranchUse(c *Client, m Msg) {
	path := m.Str("path")
	branch := m.Str("branch")
	mode := m.Str("mode")
	wtRoot := filepath.Join(h.home, ".local", "share", "mtty", "worktrees")

	if _, err := pgGit(pgGitTimeout, path, "rev-parse", "--verify", "--quiet", "refs/heads/"+branch); err != nil {
		h.sendErrorID(c, m["id"], "no branch "+branch)
		return
	}

	var resultPath string
	switch mode {
	case "checkout":
		if _, err := pgGit(pgCheckoutTimeout, path, "checkout", branch); err != nil {
			h.sendErrorID(c, m["id"], err.Error())
			return
		}
		resultPath = path
	case "worktree":
		if err := os.MkdirAll(wtRoot, 0o755); err != nil {
			h.sendErrorID(c, m["id"], err.Error())
			return
		}
		baseName := filepath.Base(strings.TrimRight(path, "/")) + "-" + pgSlug(branch)
		found := false
		for n := 1; n < 100; n++ {
			dir := filepath.Join(wtRoot, baseName)
			name := pgSlug(branch) + "-wt"
			if n > 1 {
				dir = fmt.Sprintf("%s-%d", filepath.Join(wtRoot, baseName), n)
				name = fmt.Sprintf("%s-wt%d", pgSlug(branch), n)
			}
			if pathExists(dir) {
				continue
			}
			if _, err := pgGit(pgGitTimeout, path, "rev-parse", "--verify", "--quiet", "refs/heads/"+name); err == nil {
				continue
			}
			if _, err := pgGit(pgCheckoutTimeout, path, "worktree", "add", "-b", name, dir, branch); err != nil {
				h.sendErrorID(c, m["id"], err.Error())
				return
			}
			resultPath = dir
			found = true
			break
		}
		if !found {
			h.sendErrorID(c, m["id"], "too many worktrees")
			return
		}
	default:
		h.sendErrorID(c, m["id"], "mode is checkout or worktree")
		return
	}

	h.broadcastProjects()
	_ = c.SendJSON(Msg{"t": "branch-ready", "path": resultPath, "branch": m["branch"]})
}
