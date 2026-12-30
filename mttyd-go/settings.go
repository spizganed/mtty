package main

import (
	"bufio"
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"maps"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	apiNoAnswer  = "The app did not answer. Open mtty and try again."
	skillTextMax = 256 * 1024
)

var (
	visibleMu      sync.RWMutex
	visibleClients = make(map[*Client]bool)
)

func (h *Hub) handleSettingsMsg(c *Client, t string, m Msg) bool {
	if h.handleFilesStorageMsg(c, t, m) {
		return true
	}
	switch t {
	case "procs":
		h.handleProcs(c)
	case "sysops":
		h.handleSysops(c, t)
	case "system":
		_ = c.SendJSON(h.systemState())
	case "sysupdate", "system-update":
		h.spawn("system update", func() { h.systemUpdate(m.Str("what")) })
	case "system-check":
		h.spawn("system check", func() { _ = c.SendJSON(systemPackages(isTruthy(m["refresh"]))) })
	case "shells":
		_ = c.SendJSON(Msg{"t": "shells", "list": installedShells()})
	case "selfcheck", "self-check":
		h.spawn("self check", func() { h.selfCheck(c) })
	case "sound", "sound-enable", "sound-set":
		h.handleSound(c, t, m)
	case "skills", "skill-text", "skill-command-only", "skill-remove":
		h.handleSkills(c, t, m)
	case "hub":
		h.handleHub(c, m)
	case "mcp":
		r := h.mcpRequest(m)
		r["t"] = "mcp"
		_ = c.SendJSON(r)
	case "key", "key-answer", "keys-scan":
		h.handleKeysMsg(c, t, m)
	case "agent-tools":
		_ = c.SendJSON(h.agentToolsState())
	case "agent-tools-set":
		if err := h.setAgentTool(m.Str("id"), m["on"] != false); err != nil {
			h.sendErrorID(c, m["id"], err.Error())
		} else {
			h.Broadcast(h.agentToolsState())
			h.tellPCSettings()
		}
	case "agent_config":
		r := h.agentConfigRequest(m)
		r["t"] = "agent_config"
		_ = c.SendJSON(r)
		if len(plainObj(m["set"])) > 0 {
			h.tellPCSettings()
		}
	case "providers":
		r, err := h.apProviderList()
		if err != nil {
			r = Msg{"list": []Msg{}, "error": err.Error()}
		}
		r["t"], r["op"] = "providers", "providers"
		_ = c.SendJSON(r)
	case "installed":
		h.handleInstalled(c)
	case "agent-key":
		h.handleAgentKey(c, m)
	case "api", "api-res":
		h.handleAPIRelay(c, m)
	case "visible":
		on := m["on"] != false
		visibleMu.Lock()
		visibleClients[c] = on
		visibleMu.Unlock()
	default:
		return false
	}
	return true
}

func runCmdTimeout(timeout time.Duration, name string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	cmd := exec.CommandContext(ctx, name, args...)
	out, err := cmd.CombinedOutput()
	return string(out), err
}

func (h *Hub) handleProcs(c *Client) {
	type procInfo struct {
		PID  int    `json:"pid"`
		Comm string `json:"comm"`
		Cmd  string `json:"cmd,omitempty"`
		RSS  int64  `json:"rss,omitempty"`
	}
	entries, err := os.ReadDir("/proc")
	if err != nil {
		c.SendError(err.Error())
		return
	}
	var list []procInfo
	for _, e := range entries {
		pid, err := strconv.Atoi(e.Name())
		if err != nil || pid <= 0 {
			continue
		}
		commB, err := os.ReadFile(filepath.Join("/proc", e.Name(), "comm"))
		if err != nil {
			continue
		}
		cmdB, _ := os.ReadFile(filepath.Join("/proc", e.Name(), "cmdline"))
		cmd := strings.TrimSpace(strings.ReplaceAll(string(cmdB), "\x00", " "))
		var rss int64
		if statm, err := os.ReadFile(filepath.Join("/proc", e.Name(), "statm")); err == nil {
			fields := strings.Fields(string(statm))
			if len(fields) >= 2 {
				if pages, err := strconv.ParseInt(fields[1], 10, 64); err == nil {
					rss = pages * int64(os.Getpagesize())
				}
			}
		}
		list = append(list, procInfo{
			PID:  pid,
			Comm: strings.TrimSpace(string(commB)),
			Cmd:  cmd,
			RSS:  rss,
		})
	}
	sort.Slice(list, func(i, j int) bool { return list[i].PID < list[j].PID })
	_ = c.SendJSON(Msg{"t": "procs", "list": list})
}

func (h *Hub) handleSysops(c *Client, t string) {
	var fs syscall.Statfs_t
	_ = syscall.Statfs(h.home, &fs)
	var memTotal, memAvail int64
	if b, err := os.ReadFile("/proc/meminfo"); err == nil {
		for _, line := range strings.Split(string(b), "\n") {
			fields := strings.Fields(line)
			if len(fields) < 2 {
				continue
			}
			val, _ := strconv.ParseInt(fields[1], 10, 64)
			switch fields[0] {
			case "MemTotal:":
				memTotal = val * 1024
			case "MemAvailable:":
				memAvail = val * 1024
			}
		}
	}
	_ = c.SendJSON(Msg{
		"t":         t,
		"os":        runtime.GOOS,
		"arch":      runtime.GOARCH,
		"cpus":      runtime.NumCPU(),
		"memTotal":  memTotal,
		"memAvail":  memAvail,
		"diskTotal": uint64(fs.Blocks) * uint64(fs.Bsize),
		"diskAvail": uint64(fs.Bavail) * uint64(fs.Bsize),
	})
}

func installedShells() []string {
	out := []string{}
	for _, s := range []string{"fish", "bash"} {
		if _, err := exec.LookPath(s); err == nil {
			out = append(out, s)
		}
	}
	return out
}

// ---- The system update ----

type sysState struct {
	mu          sync.Mutex
	running     bool
	line, err   string
	step, steps int
	log         []string
}

var sysUpdate sysState

func (h *Hub) systemState() Msg {
	s := &sysUpdate
	s.mu.Lock()
	defer s.mu.Unlock()
	r := Msg{"t": "system", "running": s.running, "line": "", "error": nil, "step": 0, "steps": 0, "log": append([]string{}, s.log...)}
	if s.running {
		r["line"], r["step"], r["steps"] = s.line, s.step, s.steps
	}
	if s.err != "" {
		r["error"] = s.err
	}
	return r
}

const npmShell = `PATH="$HOME/.local/share/mtty/lfm3/node/bin:$PATH" npm`

// systemPackages says which packages of Ubuntu have an update. refresh loads the package lists first.
func systemPackages(refresh bool) Msg {
	r := Msg{"t": "system-packages", "list": []string{}, "error": nil}
	sysUpdate.mu.Lock()
	busy := sysUpdate.running
	sysUpdate.mu.Unlock()
	if busy {
		r["error"] = "An update runs now"
		return r
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	if refresh {
		if out, err := exec.CommandContext(ctx, "apt-get", "-qq", "update").CombinedOutput(); err != nil {
			r["error"] = cmp.Or(ssHead(strings.TrimSpace(string(out)), 300), err.Error())
			return r
		}
	}
	out, err := exec.CommandContext(ctx, "apt-get", "-s", "-qq", "full-upgrade").Output()
	if err != nil {
		r["error"] = err.Error()
		return r
	}
	r["list"] = upgradable(string(out))
	return r
}

// upgradable reads the names of the packages from `apt-get -s full-upgrade` ("Inst name [old] (new ...)").
func upgradable(out string) []string {
	list := []string{}
	for _, l := range strings.Split(out, "\n") {
		if f := strings.Fields(l); len(f) > 1 && f[0] == "Inst" {
			list = append(list, f[1])
		}
	}
	return list
}

// updateScript updates the packages of the system, then each installed agent. A failed step does not stop the next one.
// what: "packages" or "agents" does only that half.
// steps are the lines that mark a step of the package manager in use.
func updateScript(have []string, manager, what string) (script string, steps []string) {
	parts := []string{`export DEBIAN_FRONTEND=noninteractive NO_COLOR=1 PATH="$HOME/.local/bin:$HOME/.opencode/bin:$PATH"`}
	step := func(label, cmd string) {
		steps = append(steps, label)
		parts = append(parts, fmt.Sprintf("echo %q\n{ %s; } || FAILED=\"$FAILED %s\"", label, cmd, label))
	}
	if what == "packages" {
		have = nil
	}
	switch {
	case what == "agents":
	case manager == "pacman":
		step("Updating the packages", "pacman -Syu --noconfirm")
	case manager == "dnf":
		step("Updating the packages", "dnf -y upgrade && dnf clean all")
	default:
		step("Updating the package list", "dpkg --configure -a && apt-get update")
		step("Upgrading the packages", "apt-get -y -o Dpkg::Options::=--force-confold full-upgrade")
		parts = append(parts, "apt-get clean")
	}
	for _, a := range []struct{ id, label, cmd string }{
		{"claude", "Updating Claude Code", "claude update"},
		{"opencode", "Updating OpenCode", apOpenCodeInstall()},
		{"pi", "Updating Oh My Pi", apFromURL("https://omp.sh/install", "omp", "sh", "--binary")},
		{"pimono", "Updating pi", npmShell + " install -g " + ssPiPkg + "@latest"},
		{"cursor", "Updating Cursor", "cursor-agent update"},
		{"codex", "Updating Codex", npmShell + " install -g @openai/codex@latest"},
	} {
		if slices.Contains(have, a.id) {
			step(a.label, a.cmd)
		}
	}
	parts = append(parts, `[ -z "$FAILED" ] || { echo "Failed:$FAILED"; exit 1; }`)
	return strings.Join(parts, "\n"), steps
}

func (h *Hub) systemUpdate(what string) {
	s := &sysUpdate
	s.mu.Lock()
	if s.running {
		s.mu.Unlock()
		return
	}
	s.running, s.line, s.err, s.step, s.steps, s.log = true, "Starting", "", 0, 0, nil
	s.mu.Unlock()
	h.Broadcast(h.systemState())

	manager := "apt"
	for _, p := range []string{"pacman", "dnf"} {
		if _, err := exec.LookPath(p); err == nil {
			manager = p
			break
		}
	}
	script, steps := updateScript(ssInstalledAgents(h.home), manager, what)
	s.mu.Lock()
	s.steps = len(steps)
	s.mu.Unlock()

	r, w := io.Pipe()
	cmd := exec.Command("sh", "-c", script)
	cmd.Stdout, cmd.Stderr = w, w
	// Its own group, not ended with mttyd: a killed package manager leaves a broken system.
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	go func() { _ = w.CloseWithError(cmpErr(cmd.Run(), io.EOF)) }()

	br := bufio.NewReader(r)
	var told time.Time
	last := ""
	for {
		raw, err := br.ReadString('\n')
		// "\r" starts the line again: a progress bar is one line.
		line := strings.TrimSpace(strings.TrimRight(raw, "\r\n"))
		if i := strings.LastIndexByte(line, '\r'); i >= 0 {
			line = strings.TrimSpace(line[i+1:])
		}
		if line != "" {
			last = line
			s.mu.Lock()
			if slices.Contains(steps, line) {
				s.step++
			}
			s.line = ssHead(line, 120)
			s.log = append(s.log, ssHead(line, 500))
			if len(s.log) > 80 {
				s.log = slices.Delete(s.log, 0, len(s.log)-80)
			}
			s.mu.Unlock()
			// Many lines come at once: tell the app at most 4 times a second.
			if time.Since(told) > 250*time.Millisecond {
				told = time.Now()
				h.Broadcast(h.systemState())
			}
		}
		if err != nil {
			s.mu.Lock()
			s.running = false
			if err != io.EOF {
				if s.err = last; last == "" {
					s.err = "The update failed"
				}
			}
			s.mu.Unlock()
			h.Broadcast(h.systemState())
			return
		}
	}
}

func cmpErr(err, none error) error {
	if err == nil {
		return none
	}
	return err
}

// selfCheck is the daemon half of "Check mtty": one answer for each part, as soon as it is known. No path and no login goes out.
func (h *Hub) selfCheck(c *Client) {
	send := func(part string, m Msg) {
		m["t"], m["part"] = "self-check", part
		_ = c.SendJSON(m)
	}
	send("engine", Msg{"ok": true})
	var wg sync.WaitGroup
	wg.Go(func() {
		m := Msg{"ok": false, "version": nil, "old": false}
		h.pty.hostMu.Lock()
		conn, err := h.pty.connectHost(true)
		h.pty.hostMu.Unlock()
		if err == nil {
			if r, err := conn.request("hello", nil); err == nil {
				m["ok"], m["version"], m["old"] = true, r.Version, r.Version < hostVersion
			}
		}
		send("host", m)
	})
	wg.Go(func() {
		send("network", Msg{"ok": online(8*time.Second, onlineHosts...)})
	})
	for _, id := range ssInstalledAgents(h.home) {
		wg.Go(func() {
			var version any
			if v := ssFirstVersion(ssShellCapture("timeout 8 " + ssToolBin(id) + " --version 2>&1 | head -1")); v != "" {
				version = v
			}
			signedIn, ok := h.activeSignedIn(id)
			if !ok {
				signedIn = h.agentSignedIn(id)
			}
			// agy can hold its login somewhere else than in its file: it answers with the limits only when it is signed in.
			if id == "antigravity" && signedIn == false && version != nil {
				signedIn = h.apAgyUsage(true)["ok"] == true
			}
			send("agent", Msg{"id": id, "version": version, "signedIn": signedIn})
		})
	}
	wg.Wait()
	send("done", Msg{})
}

// Two hosts of two companies: GitHub alone is down or slow at times.
var onlineHosts = []string{"https://github.com", "https://cp.cloudflare.com/generate_204"}

// online is true when one of the hosts answers, with any status.
func online(limit time.Duration, hosts ...string) bool {
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	got := make(chan bool, len(hosts))
	for _, u := range hosts {
		go func() {
			req, err := http.NewRequestWithContext(ctx, http.MethodHead, u, nil)
			if err == nil {
				var res *http.Response
				if res, err = planHTTP.Do(req); err == nil {
					_ = res.Body.Close()
				}
			}
			got <- err == nil
		}()
	}
	for range hosts {
		if <-got {
			return true
		}
	}
	return false
}

// ---- Skills ----

// skillDirs are the skill folders of each agent, under HOME.
var skillDirs = map[string][]string{
	"claude":      {".claude/skills"},
	"codex":       {".codex/skills", ".agents/skills"},
	"opencode":    {".config/opencode/skills", ".config/opencode/skill"},
	"pi":          {".config/mtty/omp-agent/skills"},
	"pimono":      {".config/mtty/pi-agent/skills"},
	"hermes":      {".hermes/skills"},
	"antigravity": {".gemini/config/skills", ".agents/skills", ".gemini/antigravity-cli/skills", ".gemini/skills"},
	"cursor":      {".cursor/skills"},
	"grok":        {".grok/skills"},
	"deepseek":    {".dsh/skills"},
}

const skillKey = "disable-model-invocation"

// frontMatter gives the fields of a SKILL.md and the index of the line that ends them. end 0: none.
func frontMatter(lines []string) (fields map[string]string, end int) {
	if len(lines) == 0 || strings.TrimSpace(lines[0]) != "---" {
		return nil, 0
	}
	fields = map[string]string{}
	for i, l := range lines[1:] {
		if strings.TrimSpace(l) == "---" {
			return fields, i + 1
		}
		if k, v, ok := strings.Cut(l, ":"); ok && safeID(k) {
			fields[k] = strings.Trim(strings.TrimSpace(v), `"'`)
		}
	}
	return nil, 0
}

func skillOf(dir string, group any) Msg {
	file := filepath.Join(dir, "SKILL.md")
	b, err := os.ReadFile(file)
	if err != nil {
		return nil
	}
	f, _ := frontMatter(strings.Split(string(b), "\n"))
	name := f["name"]
	if name == "" {
		name = filepath.Base(dir)
	}
	modified, _ := ssMtimeMs(file)
	return Msg{"name": name, "description": f["description"], "path": file, "group": group, "commandOnly": strings.EqualFold(f[skillKey], "true"), "modified": modified}
}

func skillAgent(harness string) string {
	if strings.HasPrefix(harness, "claude") {
		return "claude"
	}
	return harness
}

// skillsIn lists the skills of one folder. A folder with no SKILL.md is a category (Hermes): its folders hold skills.
func skillsIn(root string) (out []Msg) {
	folders := func(d string) (l []string) {
		for _, n := range ssSafeList(d) {
			if p := filepath.Join(d, n); !strings.HasPrefix(n, ".") && isDir(p) {
				l = append(l, p)
			}
		}
		return l
	}
	for _, d := range folders(root) {
		if s := skillOf(d, nil); s != nil {
			out = append(out, s)
			continue
		}
		for _, inner := range folders(d) {
			if s := skillOf(inner, filepath.Base(d)); s != nil {
				out = append(out, s)
			}
		}
	}
	return out
}

// listSkills lists each skill of an agent once.
func (h *Hub) listSkills(harness string) []Msg {
	out := []Msg{}
	seen := map[string]bool{}
	for _, rel := range skillDirs[skillAgent(harness)] {
		for _, s := range skillsIn(filepath.Join(h.home, rel)) {
			if !seen[s.Str("name")] {
				seen[s.Str("name")] = true
				out = append(out, s)
			}
		}
	}
	sort.SliceStable(out, func(i, j int) bool {
		return strings.ToLower(out[i].Str("name")) < strings.ToLower(out[j].Str("name"))
	})
	return out
}

// isSkillFile keeps skill-text and the switch from reading or writing any other file. A skill folder may be a link of the
// user; a SKILL.md that is a link out of its own folder is no skill file.
func (h *Hub) isSkillFile(p string) bool {
	if filepath.Base(p) != "SKILL.md" || !filepath.IsAbs(p) || filepath.Clean(p) != p {
		return false
	}
	for _, root := range h.skillRoots() {
		if strings.HasPrefix(p, root+"/") {
			dir, err1 := filepath.EvalSymlinks(filepath.Dir(p))
			file, err2 := filepath.EvalSymlinks(p)
			return err1 == nil && err2 == nil && strings.HasPrefix(file, dir+"/")
		}
	}
	return false
}

func setCommandOnly(file string, on bool) error {
	b, err := os.ReadFile(file)
	if err != nil {
		return err
	}
	lines := strings.Split(string(b), "\n")
	_, end := frontMatter(lines)
	if end == 0 {
		return errors.New("The SKILL.md has no front matter (the lines between two ---).")
	}
	next := []string{lines[0]}
	for _, l := range lines[1:end] {
		if !strings.HasPrefix(l, skillKey+":") {
			next = append(next, l)
		}
	}
	if on {
		next = append(next, skillKey+": true")
	}
	text := strings.Join(append(next, lines[end:]...), "\n")
	if text == string(b) {
		return nil
	}
	return writeUserFile(file, []byte(text))
}

// ownSkillDir gives the folder of a skill that may go. Only a skill that the list shows can go: that leaves out the built-in
// ones (.system of Codex) and the folders that Claude Code syncs.
func (h *Hub) ownSkillDir(harness, file string) (string, error) {
	dir := filepath.Dir(file)
	listed := func(s Msg) bool { return s.Str("path") == file }
	roots := []string{}
	for _, rel := range skillDirs[skillAgent(harness)] {
		roots = append(roots, filepath.Join(h.home, rel))
	}
	if !h.isSkillFile(file) || !slices.ContainsFunc(roots, func(root string) bool { return slices.ContainsFunc(skillsIn(root), listed) }) {
		return "", errors.New("Not a skill of this agent.")
	}
	parent, err := filepath.EvalSymlinks(filepath.Dir(dir))
	if err != nil {
		return "", err
	}
	for _, root := range roots {
		if real, err := filepath.EvalSymlinks(root); err == nil && strings.HasPrefix(dir, root+"/") &&
			(parent == real || strings.HasPrefix(parent, real+"/")) { // not through a linked category
			return dir, nil
		}
	}
	return "", errors.New("This skill is in a linked folder.")
}

// removeSkill deletes the folder of a skill. A linked skill loses its link only, and a folder that other agents link to moves
// to the store.
func (h *Hub) removeSkill(harness, file string) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	dir, err := h.ownSkillDir(harness, file)
	if err != nil {
		return err
	}
	if len(h.skillLinksTo(dir)) > 0 {
		s, _, err := h.skillAt(file)
		if err != nil {
			return err
		}
		return h.putAway(s)
	}
	if st, err := os.Lstat(dir); err != nil {
		return err
	} else if st.Mode()&os.ModeSymlink != 0 {
		return os.Remove(dir)
	}
	return os.RemoveAll(dir)
}

// writeUserFile writes a file of the user: through a link to the file it names, with the mode of the old file.
func writeUserFile(path string, data []byte) error {
	perm := os.FileMode(0o600)
	if real, err := filepath.EvalSymlinks(path); err == nil {
		path = real
		if st, err := os.Stat(path); err == nil {
			perm = st.Mode().Perm()
		}
	}
	return writeAtomicFile(path, data, perm)
}

func (h *Hub) handleSkills(c *Client, t string, m Msg) {
	file := m.Str("path")
	if t == "skill-text" {
		var text any
		if h.isSkillFile(file) {
			if b, err := os.ReadFile(file); err == nil {
				text = strings.ToValidUTF8(string(b[:min(len(b), skillTextMax)]), "\uFFFD")
			}
		}
		_ = c.SendJSON(Msg{"t": t, "path": file, "text": text})
		return
	}
	harness := m.Str("harness")
	base := skillAgent(harness)
	r := Msg{"t": "skills", "harness": harness, "commandOnly": base == "claude", "shared": base == "codex" || base == "opencode"}
	if t == "skill-command-only" {
		if !h.isSkillFile(file) {
			r["error"] = "Not a skill file."
		} else if err := setCommandOnly(file, isTruthy(m["on"])); err != nil {
			r["error"] = err.Error()
		}
	}
	if t == "skill-remove" {
		if err := h.removeSkill(harness, file); err != nil {
			r["error"] = err.Error()
		}
	}
	r["list"] = h.listSkills(harness)
	_ = c.SendJSON(r)
}

// ---- The MCP servers of the user ----

const mcpDisabled = "mttyDisabledMcpServers"

func plainObj(v any) map[string]any {
	o, _ := v.(map[string]any)
	if o == nil {
		o = map[string]any{}
	}
	return o
}

func sortedKeys(o map[string]any) []string {
	l := make([]string, 0, len(o))
	for k := range o {
		l = append(l, k)
	}
	sort.Strings(l)
	return l
}

func strList(v any) []string {
	out := []string{}
	if l, ok := v.([]any); ok {
		for _, x := range l {
			out = append(out, ssJStr(x))
		}
	}
	return out
}

// claudeFiles are the files with the servers of the user: Claude Code has one for each account.
func (h *Hub) claudeFiles() []string {
	out := []string{filepath.Join(h.home, ".claude.json")}
	for _, a := range h.readAccounts() {
		dir := h.accountDir(a)
		if !isDir(dir) {
			continue
		}
		file := filepath.Join(dir, ".claude.json")
		same := func(f string) bool {
			x, err1 := os.Stat(f)
			y, err2 := os.Stat(file)
			return f == file || err1 == nil && err2 == nil && os.SameFile(x, y)
		}
		if !slices.ContainsFunc(out, same) {
			out = append(out, file)
		}
	}
	return out
}

// mcpFill gives doc the servers of from that it does not have, on or off. With names, only those.
func mcpFill(doc, from map[string]any, names ...string) {
	on, off := plainObj(doc["mcpServers"]), plainObj(doc[mcpDisabled])
	for key, to := range map[string]map[string]any{"mcpServers": on, mcpDisabled: off} {
		for n, s := range plainObj(from[key]) {
			_, isOn := on[n]
			_, isOff := off[n]
			if !isOn && !isOff && (len(names) == 0 || slices.Contains(names, n)) {
				to[n] = s
			}
		}
	}
	doc["mcpServers"], doc[mcpDisabled] = on, off
}

// mcpRow is one server for the page. Of env and headers only the names go out: the values are secrets. from: "" is a server
// that the page can change, else where it comes from ("mtty", "claude.ai", the folder of a project).
func mcpRow(name string, v any, on bool, from string) Msg {
	s := Msg(plainObj(v))
	transport := "stdio"
	if s.Str("url") != "" {
		if transport = "http"; s.Str("type") == "sse" {
			transport = "sse"
		}
	}
	return Msg{
		"name": name, "transport": transport, "enabled": on, "builtin": from == "mtty", "from": from, "command": s.Str("command"), "args": strList(s["args"]),
		"url": s.Str("url"), "env": sortedKeys(plainObj(s["env"])), "headers": sortedKeys(plainObj(s["headers"])),
	}
}

// mcpView lists what a new chat gets: the servers of mtty and of the user, and for Claude Code the connectors of claude.ai and
// the servers of the projects.
func (h *Hub) mcpView(harness string, files []*mcpFile) []Msg {
	out := []Msg{}
	add := func(servers any, on bool, from string) {
		all := plainObj(jsonShape(servers))
		for _, name := range sortedKeys(all) {
			if !slices.ContainsFunc(out, func(m Msg) bool { return m["name"] == name && m["from"] == from }) {
				out = append(out, mcpRow(name, all[name], on, from))
			}
		}
	}
	add(h.mcpServers(), true, "mtty")
	all := map[string]any{}
	docs := []map[string]any{}
	for _, f := range files {
		mcpFill(all, f.doc)
		docs = append(docs, plainObj(f.root))
	}
	add(all["mcpServers"], true, "")
	add(all[mcpDisabled], false, "")
	if harness != "claude" {
		return out
	}
	for _, d := range docs {
		connectors := map[string]any{}
		for _, n := range strList(d["claudeAiMcpEverConnected"]) {
			connectors[strings.TrimPrefix(n, "claude.ai ")] = nil
		}
		add(connectors, true, "claude.ai")
	}
	for _, d := range docs {
		projects := plainObj(d["projects"])
		for _, dir := range sortedKeys(projects) {
			add(plainObj(projects[dir])["mcpServers"], true, dir)
			add(ceReadJSONMap(filepath.Join(dir, ".mcp.json"))["mcpServers"], true, dir)
		}
	}
	return out
}

// mcpEntry is the server of a save request. A secret that the request leaves null stays, and so does a key of old that
// the page does not know.
func mcpEntry(m Msg, old map[string]any) (map[string]any, error) {
	keep := func(k string) map[string]any {
		was, out := plainObj(old[k]), map[string]any{}
		for n, v := range plainObj(m[k]) {
			if v != nil {
				out[n] = ssJStr(v)
			} else if w, ok := was[n]; ok {
				out[n] = w
			}
		}
		return out
	}
	o := map[string]any{}
	for k, v := range old {
		o[k] = v
	}
	set := func(k string, v map[string]any) {
		if delete(o, k); len(v) > 0 {
			o[k] = v
		}
	}
	transport := m.Str("transport")
	if transport != "http" && transport != "sse" {
		command := strings.TrimSpace(m.Str("command"))
		if command == "" {
			return nil, errors.New("The command is empty.")
		}
		env := keep("env")
		for _, k := range []string{"type", "url", "headers"} {
			delete(o, k)
		}
		args := []any{}
		for _, a := range strList(m["args"]) {
			args = append(args, a)
		}
		o["command"], o["args"] = command, args
		set("env", env)
		return o, nil
	}
	url := strings.TrimSpace(m.Str("url"))
	if !strings.HasPrefix(url, "http://") && !strings.HasPrefix(url, "https://") {
		return nil, errors.New("The URL must start with http:// or https://.")
	}
	headers := keep("headers")
	for _, k := range []string{"command", "args", "env"} {
		delete(o, k)
	}
	o["type"], o["url"] = transport, url
	set("headers", headers)
	return o, nil
}

// mcpName checks the name of a server to save.
func (h *Hub) mcpName(name string) error {
	if !safeSessionName(name) || len(name) > 64 {
		return errors.New(`The name needs 1 to 64 letters, digits, ".", "_" or "-".`)
	}
	if _, builtin := h.mcpServers()[name]; builtin {
		return fmt.Errorf("%q is a built-in server of mtty.", name)
	}
	return nil
}

func (h *Hub) mcpApply(a *mcpHost, doc map[string]any, m Msg) error {
	name := m.Str("name")
	if m.Str("action") == "save" {
		if err := h.mcpName(name); err != nil {
			return err
		}
	}
	on, off := plainObj(doc["mcpServers"]), plainObj(doc[mcpDisabled])
	at := func(n string) map[string]any {
		if _, ok := on[n]; ok {
			return on
		}
		if _, ok := off[n]; ok {
			return off
		}
		return nil
	}
	here := at(name)
	switch m.Str("action") {
	case "remove":
		delete(on, name)
		delete(off, name)
	case "toggle":
		if here == nil {
			return fmt.Errorf("No server %q.", name)
		}
		v := here[name]
		delete(here, name)
		if isTruthy(m["enabled"]) {
			on[name] = v
		} else {
			off[name] = v
		}
	case "save":
		from, was := here, name
		if o := m.Str("oldName"); o != "" && o != name {
			if here != nil {
				return fmt.Errorf("A server %q exists.", name)
			}
			from, was = at(o), o
		}
		_, disabled := off[was]
		if v, ok := m["enabled"]; ok && v != nil {
			disabled = !isTruthy(v)
		}
		entry, err := mcpEntry(m, plainObj(from[was]))
		if err != nil {
			return err
		}
		if why := a.refuses(name, entry); why != "" {
			return errors.New(why + ".")
		}
		for _, n := range []string{was, name} {
			delete(on, n)
			delete(off, n)
		}
		if disabled {
			off[name] = entry
		} else {
			on[name] = entry
		}
	default:
		return errors.New("Unknown action.")
	}
	doc["mcpServers"] = on
	if delete(doc, mcpDisabled); len(off) > 0 {
		doc[mcpDisabled] = off
	}
	return nil
}

func (h *Hub) mcpRequest(m Msg) Msg {
	harness := m.Str("harness")
	r := Msg{"harness": harness, "supported": true, "servers": []Msg{}}
	agent := mcpHostOf(harness)
	if agent == nil {
		r["supported"], r["error"] = false, "This agent has no MCP page."
		return r
	}
	files, err := h.mcpLoad(agent)
	if a := m.Str("action"); err == nil && a != "" && a != "list" {
		err = h.mcpEdit(agent, []string{m.Str("name"), m.Str("oldName")}, true, func(doc map[string]any) error { return h.mcpApply(agent, doc, m) })
		files, _ = h.mcpLoad(agent)
	}
	r["servers"] = h.mcpView(harness, files)
	if err != nil {
		r["error"] = err.Error()
	}
	return r
}

// ---- The settings of an agent CLI ----

type cfgField struct {
	key, file, kind string
	options         []string
}

// cfgFiles and cfgFields name all that is read or written: every other key and every login file stays untouched.
var (
	cfgFiles = map[string]map[string]string{
		"claude":      {"settings": ".claude/settings.json"},
		"antigravity": {"settings": ".gemini/antigravity-cli/settings.json", "config": ".gemini/config/config.json"},
	}
	cfgFields = map[string][]cfgField{
		"claude": {
			{key: "autoMemoryEnabled", file: "settings", kind: "bool"},
			{key: "skipDangerousModePermissionPrompt", file: "settings", kind: "bool"},
			{key: "permissions", file: "settings", kind: "permissions"},
			{key: "enabledPlugins", file: "settings", kind: "flags"},
			{key: "theme", file: "settings", kind: "string", options: []string{"auto", "dark", "light", "dark-daltonized", "light-daltonized", "dark-ansi", "light-ansi"}},
			{key: "effortLevel", file: "settings", kind: "string", options: []string{"low", "medium", "high", "xhigh"}},
			{key: "model", file: "settings", kind: "string"},
		},
		"antigravity": {
			{key: "model", file: "settings", kind: "string"},
			{key: "queuedMessages", file: "settings", kind: "string", options: []string{"queue", "send-immediately"}},
			{key: "showTips", file: "settings", kind: "bool"},
			{key: "trustedWorkspaces", file: "settings", kind: "list"},
			{key: "plugins", file: "config", kind: "plugins"},
		},
	}
)

// shown is the value of a field for the page. nil: not set, or of another shape.
func (f cfgField) shown(raw any) any {
	o, isObj := raw.(map[string]any)
	out := map[string]any{}
	switch f.kind {
	case "bool":
		if b, ok := raw.(bool); ok {
			return b
		}
	case "string":
		if s, ok := raw.(string); ok {
			return s
		}
	case "list":
		if _, ok := raw.([]any); ok {
			return strList(raw)
		}
	case "permissions":
		return Msg{"allow": strList(o["allow"]), "deny": strList(o["deny"])}
	case "flags", "plugins":
		if !isObj {
			return nil
		}
		for k, v := range o {
			if f.kind == "flags" {
				out[k] = v != false && v != nil // a list of versions is on too
			} else {
				out[k] = plainObj(v)["enabled"] != false
			}
		}
		return out
	}
	return nil
}

// stored is the value to save for a request value.
func (f cfgField) stored(v, old any) (any, error) {
	bad := fmt.Errorf("Bad value for %s.", f.key)
	o, isObj := v.(map[string]any)
	switch f.kind {
	case "bool":
		if _, ok := v.(bool); !ok {
			return nil, bad
		}
		return v, nil
	case "string":
		if _, ok := v.(string); !ok {
			return nil, bad
		}
		return v, nil
	case "list":
		if _, ok := v.([]any); !ok {
			return nil, bad
		}
		return strList(v), nil
	}
	if !isObj {
		return nil, bad
	}
	// The keys that the request does not name stay as they are.
	was := plainObj(old)
	out := maps.Clone(was)
	switch f.kind {
	case "permissions":
		for _, k := range []string{"allow", "deny"} {
			if x, ok := o[k]; ok {
				out[k] = strList(x)
			}
		}
	case "flags":
		for k, x := range o {
			out[k] = isTruthy(x)
		}
	case "plugins":
		for k, x := range o {
			e := plainObj(was[k])
			e["enabled"] = isTruthy(x)
			out[k] = e
		}
	}
	return out, nil
}

func (h *Hub) agentConfigRequest(m Msg) Msg {
	harness := m.Str("harness")
	r := Msg{"harness": harness, "supported": true, "fields": []Msg{}}
	files, fields := cfgFiles[harness], cfgFields[harness]
	if files == nil {
		r["supported"], r["error"] = false, "This agent has no settings page."
		return r
	}
	set := plainObj(m["set"])
	for k := range set {
		if !slices.ContainsFunc(fields, func(f cfgField) bool { return f.key == k }) {
			r["error"] = "Unknown setting " + k + "."
			set = nil
			break
		}
	}
	// First all changes, in all files or in none. Then the values, as the files are.
	var paths, changed []string
	for _, name := range sortedKeys(map[string]any{"settings": files["settings"], "config": files["config"]}) {
		if slices.ContainsFunc(fields, func(f cfgField) bool { _, asked := set[f.key]; return asked && f.file == name }) {
			paths, changed = append(paths, filepath.Join(h.home, files[name])), append(changed, name)
		}
	}
	err := h.editJSONs(paths, func(i int, doc map[string]any) error {
		next := map[string]any{}
		for _, f := range fields {
			v, asked := set[f.key]
			if f.file != changed[i] || !asked {
				continue
			}
			if v != nil {
				var err error
				if v, err = f.stored(v, doc[f.key]); err != nil {
					return err
				}
			}
			next[f.key] = v
		}
		for k, v := range next {
			if delete(doc, k); v != nil {
				doc[k] = v
			}
		}
		return nil
	})
	if err != nil {
		r["error"] = err.Error()
	}
	values := map[string]any{}
	for _, name := range sortedKeys(map[string]any{"settings": files["settings"], "config": files["config"]}) {
		if files[name] == "" {
			continue
		}
		err := h.editJSON(filepath.Join(h.home, files[name]), func(doc map[string]any) error {
			for _, f := range fields {
				if f.file == name {
					values[f.key] = f.shown(jsonShape(doc[f.key]))
				}
			}
			if harness == "claude" {
				hooks := []Msg{}
				for _, event := range sortedKeys(plainObj(doc["hooks"])) {
					n := 0
					groups, _ := plainObj(doc["hooks"])[event].([]any)
					for _, g := range groups {
						l, _ := plainObj(g)["hooks"].([]any)
						n += len(l)
					}
					hooks = append(hooks, Msg{"event": event, "count": n})
				}
				r["hooks"] = hooks
			}
			return nil
		})
		if err != nil {
			r["error"] = err.Error()
		}
	}
	list := make([]Msg, 0, len(fields))
	for _, f := range fields {
		o := Msg{"key": f.key, "type": f.kind, "value": values[f.key]}
		options := f.options
		if f.key == "model" {
			options = h.cfgModels(harness)
		}
		if len(options) > 0 {
			o["options"] = options
		}
		list = append(list, o)
	}
	r["fields"] = list
	return r
}

// cfgModels are the models as the settings file of the CLI names them. Claude Code: an alias or an id. Antigravity: the
// label with the effort ("Gemini Neon (Medium)").
func (h *Hub) cfgModels(harness string) []string {
	out := []string{}
	if harness == "claude" {
		for _, m := range claudeModels(h.claudeDir(harness)) {
			out = append(out, m.Str("id"))
		}
		aliases := slices.DeleteFunc([]string{"opus", "sonnet", "haiku", "fable"}, func(a string) bool {
			return !slices.ContainsFunc(out, func(id string) bool { return strings.HasPrefix(id, "claude-"+a+"-") })
		})
		return append(aliases, out...)
	}
	for _, m := range readModelFile(filepath.Join(h.cacheDir, acpPresetFor(harness).Slug+"-models.json")) {
		efforts := strList(m["efforts"])
		if len(efforts) == 0 {
			out = append(out, m.Str("name"))
		}
		for _, e := range efforts {
			label := cmp.Or(map[string]string{"low": "Low", "medium": "Medium", "high": "High", "xhigh": "XHigh"}[e], e)
			out = append(out, m.Str("name")+" ("+label+")")
		}
	}
	return out
}

// jsonShape gives a value the types that a decoded one has.
func jsonShape(v any) any {
	b, err := json.Marshal(v)
	if err != nil {
		return nil
	}
	var out any
	_ = json.Unmarshal(b, &out)
	return out
}

type installedAgent struct {
	ID   string `json:"id"`
	Path string `json:"path"`
}

func (h *Hub) installedAgents() []installedAgent {
	candidates := []struct {
		id  string
		cmd string
	}{
		{"claude", "claude"},
		{"codex", "codex"},
		{"opencode", "opencode"},
		{"agy", "agy"},
		{"pi", "pi"},
		{"omp", "omp"},
		{"hermes", "hermes"},
		{"cursor", "cursor-agent"},
		{"grok", "grok"},
		{"dsh", "dsh"},
	}
	pathEnv := os.Getenv("PATH")
	extra := strings.Join([]string{
		filepath.Join(h.home, ".local", "bin"),
		filepath.Join(h.home, ".opencode", "bin"),
		pathEnv,
	}, ":")
	var out []installedAgent
	for _, cand := range candidates {
		for _, dir := range strings.Split(extra, ":") {
			if dir == "" {
				continue
			}
			full := filepath.Join(dir, cand.cmd)
			if st, err := os.Stat(full); err == nil && st.Mode().IsRegular() && st.Mode().Perm()&0o111 != 0 {
				out = append(out, installedAgent{ID: cand.id, Path: full})
				break
			}
		}
	}
	return out
}

func (h *Hub) handleInstalled(c *Client) {
	list := h.installedAgents()
	if list == nil {
		list = []installedAgent{}
	}
	_ = c.SendJSON(Msg{"t": "installed", "list": list})
}

// handleAgentKey saves the API key of an agent with no sign-in into the env file that the agent reads.
func (h *Hub) handleAgentKey(c *Client, m Msg) {
	r := Msg{"t": "agent-key", "id": m["id"], "ok": true}
	if err := h.saveAgentKey(m.Str("id"), m.Str("key")); err != nil {
		r["ok"], r["error"] = false, err.Error()
	}
	_ = c.SendJSON(r)
	_ = c.SendJSON(Msg{"t": "agents", "list": h.apAgentList()})
}

func (h *Hub) saveAgentKey(id, key string) error {
	defer clearModelCache()
	name, file, ok := apAgentKeyInfo(id)
	if !ok {
		return errors.New("This agent takes no key here")
	}
	if len(key) < 8 || len(key) > 300 || strings.ContainsFunc(key, func(r rune) bool { return r < 0x21 || r > 0x7e }) {
		return errors.New("That does not look like a key")
	}
	h.confMu.Lock()
	defer h.confMu.Unlock()
	path := filepath.Join(h.home, file)
	if real, err := filepath.EvalSymlinks(path); err == nil {
		path = real
	}
	old, err := os.ReadFile(path)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	var lines []string
	for _, l := range strings.Split(string(old), "\n") {
		if l != "" && !strings.HasPrefix(l, name+"=") {
			lines = append(lines, l)
		}
	}
	return writeAtomicFile(path, []byte(strings.Join(append(lines, name+"="+key), "\n")+"\n"), 0o600)
}

// ---- Calls of the phone (`api`) ----

// apiWaiter is who waits for the answer of the app: a link of a CLI, or a task of mttyd.
type apiWaiter struct {
	client *Client
	answer chan Msg // has room for one
	timer  *time.Timer
}

func (w *apiWaiter) send(m Msg) {
	if w.client != nil {
		_ = w.client.SendJSON(m)
		return
	}
	w.answer <- m
}

var (
	apiMu      sync.Mutex
	apiSeq     uint64
	apiWaiters = make(map[uint64]*apiWaiter)
)

// apiTimeout: location waits 8 s for a fix, a dialog 5 min for the user.
func apiTimeout(cmd string) time.Duration {
	if cmd == "dialog" {
		return 310 * time.Second
	}
	return 18 * time.Second
}

// addAPIWaiter gives the number of the call. The app reads it as an int.
func addAPIWaiter(w *apiWaiter, timeout time.Duration) uint64 {
	apiMu.Lock()
	defer apiMu.Unlock()
	apiSeq++
	req := apiSeq
	apiWaiters[req] = w
	w.timer = time.AfterFunc(timeout, func() {
		if w := takeAPIWaiter(req); w != nil {
			w.send(Msg{"t": "api-res", "req": req, "ok": false, "error": apiNoAnswer})
		}
	})
	return req
}

func takeAPIWaiter(req uint64) *apiWaiter {
	apiMu.Lock()
	defer apiMu.Unlock()
	w := apiWaiters[req]
	if w != nil {
		delete(apiWaiters, req)
		w.timer.Stop()
	}
	return w
}

func dropAPIWaiters(c *Client) {
	apiMu.Lock()
	defer apiMu.Unlock()
	for req, w := range apiWaiters {
		if w.client == c {
			w.timer.Stop()
			delete(apiWaiters, req)
		}
	}
}

func (h *Hub) handleAPIRelay(c *Client, m Msg) {
	if req, ok := ssHasReq(m); ok {
		if w := takeAPIWaiter(req); w != nil {
			w.send(ssRetype(m, "api-res"))
		}
		return
	}
	cmd := m.Str("cmd")
	session := m.Str("session")
	if !safeSessionName(session) {
		session = ""
	}
	h.spawn("api", func() {
		if strings.HasPrefix(cmd, "delegate") { // runs in mttyd, not in the app
			args := Msg{}
			r := Msg{"ok": false, "error": "Bad " + cmd + " JSON"}
			if text := m.Str("text"); text == "" || json.Unmarshal([]byte(text), &args) == nil {
				ctx, cancel := context.WithCancel(context.Background())
				defer cancel()
				go func() { // the CLI went away: nobody waits
					for ctx.Err() == nil && !c.isClosed() {
						time.Sleep(time.Second)
					}
					cancel()
				}()
				r = h.delegateCall(ctx, cmd, session, args)
			}
			_ = c.SendJSON(ssRetype(r, "api-res"))
			return
		}
		others := h.ssWaitOtherClient(c)
		if len(others) == 0 {
			_ = c.SendJSON(Msg{"t": "api-res", "ok": false, "error": apiNoAnswer})
			return
		}
		req := addAPIWaiter(&apiWaiter{client: c}, apiTimeout(cmd))
		out := Msg{"t": "api", "req": req, "cmd": m["cmd"], "text": m["text"], "from": ssHead(m.Str("from"), 40), "session": session}
		for _, oc := range others {
			_ = oc.SendJSON(out)
		}
	})
}

// ---- Sound ----
//
// PulseAudio is a child of mttyd. Each new stream goes to the null sink `held`, so it is silent. The stream of an agent
// program, or of one that the user unmuted, moves to the pipe sink `phone`: the app plays its FIFO. docs/SERVICES.md, "Sound".

const (
	soundServer = "unix:/tmp/mtty-pulse"
	soundScript = "/etc/pulse/mtty.pa"
	soundClient = "/etc/pulse/client.conf.d/mtty.conf"
	// The socket needs no login: only programs of this Linux system reach it. An idle sink stops, so silence costs no battery.
	soundPA = `load-module module-native-protocol-unix socket=/tmp/mtty-pulse auth-anonymous=1
load-module module-null-sink sink_name=held format=s16le rate=48000 channels=2
load-module module-pipe-sink file=/tmp/mtty-sound sink_name=phone format=s16le rate=48000 channels=2
load-module module-suspend-on-idle timeout=1
set-default-sink held
`
	soundClientConf = "default-server = unix:/tmp/mtty-pulse\nautospawn = no\n"
)

var soundAgents = []string{"claude", "agy", "codex", "opencode", "pi", "omp", "hermes", "cursor-agent", "grok", "dsh"}

// soundStream is one sink input of PulseAudio. On: it plays on the phone.
type soundStream struct {
	ID      uint64  `json:"id"`
	Name    string  `json:"name"`
	Session *string `json:"session"`
	Agent   bool    `json:"agent"`
	On      bool    `json:"on"`
}

// soundKey is a program in a chat: what one choice of the user is for.
type soundKey struct{ session, name string }

func (s soundStream) key() soundKey {
	k := soundKey{name: s.Name}
	if s.Session != nil {
		k.session = *s.Session
	}
	return k
}

type soundState struct {
	// order is held over each change of the list and its message, so the app gets the changes in order.
	order sync.Mutex

	mu      sync.Mutex // guards the fields below
	state   string     // "" is "off"
	err     string
	list    []soundStream
	choices map[soundKey]bool // they hold until mttyd ends
	want    bool
	change  chan struct{} // room for one: want changed
	done    chan struct{} // closed when the supervisor ended
	closing bool
}

func (s *soundState) viewLocked() Msg {
	m := Msg{"t": "sound", "state": s.state, "error": nil, "list": append([]soundStream{}, s.list...)}
	if s.state == "" {
		m["state"] = "off"
	}
	if s.err != "" {
		m["error"] = s.err
	}
	return m
}

func (s *soundState) view() Msg {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.viewLocked()
}

func (s *soundState) wanted() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.want && !s.closing
}

// hears is true when a stream goes to the phone: the choice of the user, else only an agent is heard.
func (s *soundState) hears(k soundKey, agent bool) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if on, ok := s.choices[k]; ok {
		return on
	}
	return agent
}

func (h *Hub) handleSound(c *Client, t string, m Msg) {
	s := &h.sound
	on, _ := m.Bool("on")
	switch t {
	case "sound":
		_ = c.SendJSON(s.view())
	case "sound-enable":
		s.mu.Lock()
		if s.closing {
			s.mu.Unlock()
			return
		}
		if s.change == nil {
			s.change, s.done = make(chan struct{}, 1), make(chan struct{})
			go h.superviseSound()
		}
		s.want = on
		// A settled state gets its answer here. Else the next change of the supervisor is the answer.
		settled := on && (s.state == "on" || s.state == "installing") || !on && (s.state == "" || s.state == "off")
		v := s.viewLocked()
		s.mu.Unlock()
		select {
		case s.change <- struct{}{}:
		default:
		}
		if settled {
			_ = c.SendJSON(v)
		}
	case "sound-set":
		s.order.Lock()
		defer s.order.Unlock()
		id := uint64(max(m.Int("id"), 0))
		var same []uint64
		s.mu.Lock()
		if i := slices.IndexFunc(s.list, func(x soundStream) bool { return x.ID == id }); i >= 0 {
			k := s.list[i].key()
			if s.choices == nil {
				s.choices = map[soundKey]bool{}
			}
			s.choices[k] = on
			for _, x := range s.list {
				if x.key() == k {
					same = append(same, x.ID)
				}
			}
		}
		s.mu.Unlock()
		if len(same) == 0 {
			_ = c.SendJSON(s.view())
			return
		}
		for _, id := range same {
			// A failed move means that the stream ended: its event takes it off the list.
			if moveStream(id, on) == nil {
				s.mu.Lock()
				for i := range s.list {
					if s.list[i].ID == id {
						s.list[i].On = on
					}
				}
				s.mu.Unlock()
			}
		}
		h.Broadcast(s.view())
	}
}

// tellSound sets the state and tells the phone. The list is only there while the state is "on".
func (h *Hub) tellSound(state, err string) {
	s := &h.sound
	s.order.Lock()
	defer s.order.Unlock()
	s.mu.Lock()
	s.state, s.err = state, err
	if state != "on" {
		s.list = nil
	}
	v := s.viewLocked()
	s.mu.Unlock()
	h.Broadcast(v)
}

// superviseSound follows the switch of the app: it installs, runs PulseAudio and starts it again when it dies.
func (h *Hub) superviseSound() {
	// The death signal of a child comes when the thread that started it ends, not the process: keep this thread.
	runtime.LockOSThread()
	s := &h.sound
	defer close(s.done)
	defer h.guard("sound")
	wait := time.Second
	for {
		s.mu.Lock()
		closing := s.closing
		s.mu.Unlock()
		if closing {
			return
		}
		if !s.wanted() {
			h.tellSound("off", "")
			<-s.change
			continue
		}
		if err := h.prepareSound(); err != nil {
			h.logError("sound", err.Error())
			h.tellSound("failed", err.Error())
			<-s.change // only a new message tries again
			continue
		}
		if !s.wanted() {
			continue
		}
		began := time.Now()
		why := h.servePulse()
		if why == "" {
			continue
		}
		if time.Since(began) > 30*time.Second {
			wait = time.Second
		}
		h.logError("sound", why)
		h.tellSound("failed", why)
		select {
		case <-time.After(wait):
		case <-s.change:
		}
		wait = min(wait*2, 30*time.Second)
	}
}

// stopSound ends PulseAudio with mttyd.
func (h *Hub) stopSound() {
	s := &h.sound
	s.mu.Lock()
	s.closing = true
	change, done := s.change, s.done
	s.mu.Unlock()
	if change == nil {
		return
	}
	select {
	case change <- struct{}{}:
	default:
	}
	select {
	case <-done:
	case <-time.After(2500 * time.Millisecond):
	}
}

func hasProgram(name string) bool {
	_, err := exec.LookPath(name)
	return err == nil || pathExists("/usr/bin/"+name)
}

func (h *Hub) prepareSound() error {
	missing := func() bool { return !hasProgram("pulseaudio") || !hasProgram("pactl") }
	// The old service "sound" would start a second PulseAudio: the script takes it out.
	services, _ := os.ReadFile(filepath.Join(h.configDir, "services.toml"))
	if missing() || findServiceSection(string(services), "sound") >= 0 {
		if missing() {
			h.tellSound("installing", "")
		}
		cmd := exec.Command("sh", filepath.Join(h.mttydDir, "modules/sound.sh"))
		cmd.Env = append(os.Environ(), "HOME="+h.home)
		cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true} // a killed package manager leaves a broken system
		out, err := cmd.CombinedOutput()
		if missing() {
			text := lastLine(string(out))
			if text == "" && err != nil {
				text = err.Error()
			}
			return fmt.Errorf("The install failed: %s", text)
		}
	}
	for _, f := range [][2]string{{soundScript, soundPA}, {soundClient, soundClientConf}} {
		if b, err := os.ReadFile(f[0]); err == nil && string(b) == f[1] {
			continue
		}
		if err := writeAtomicFile(f[0], []byte(f[1]), 0o644); err != nil {
			return err
		}
	}
	return nil
}

func lastLine(text string) string {
	lines := strings.Split(strings.TrimSpace(text), "\n")
	return strings.TrimSpace(lines[len(lines)-1])
}

func nulList(file string) []string {
	b, _ := os.ReadFile(file)
	return strings.FieldsFunc(string(b), func(r rune) bool { return r == 0 })
}

// ourPulse lists the PulseAudio processes that run our script.
func ourPulse() []int {
	var out []int
	for _, n := range ssSafeList("/proc") {
		pid, err := strconv.Atoi(n)
		if err != nil {
			continue
		}
		args := nulList("/proc/" + n + "/cmdline")
		if len(args) > 0 && strings.HasPrefix(filepath.Base(args[0]), "pulseaudio") && slices.Contains(args, soundScript) {
			out = append(out, pid)
		}
	}
	return out
}

// endStalePulse ends a PulseAudio of an earlier mttyd: it holds the socket.
func endStalePulse() {
	for _, sig := range []syscall.Signal{syscall.SIGTERM, syscall.SIGKILL} {
		pids := ourPulse()
		for _, pid := range pids {
			_ = syscall.Kill(pid, sig)
		}
		for i := 0; len(pids) > 0 && i < 20; i++ {
			time.Sleep(100 * time.Millisecond)
			pids = ourPulse()
		}
		if len(pids) == 0 {
			return
		}
	}
}

// soundChild is a program that ends with mttyd, however mttyd ends.
func soundChild(name string, args ...string) *exec.Cmd {
	cmd := exec.Command(name, args...)
	cmd.Env = append(os.Environ(), "PULSE_SERVER="+soundServer, "LC_ALL=C.UTF-8")
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGTERM}
	return cmd
}

// pulseEvents follows the events of the server. The channel closes when the subscription ends.
func pulseEvents(stop <-chan struct{}) <-chan string {
	lines := make(chan string, 16)
	cmd := soundChild("pactl", "subscribe")
	out, err := cmd.StdoutPipe()
	if err != nil || cmd.Start() != nil {
		close(lines)
		return lines
	}
	ended := make(chan struct{})
	go func() {
		select {
		case <-stop:
			_ = cmd.Process.Kill()
		case <-ended:
		}
	}()
	go func() {
		defer close(lines)
		sc := bufio.NewScanner(out)
		for sc.Scan() {
			select {
			case lines <- sc.Text():
			case <-stop:
			}
		}
		_ = cmd.Wait()
		close(ended)
	}()
	return lines
}

// servePulse runs PulseAudio and follows its streams. "": the switch went off. Else why it ended.
func (h *Hub) servePulse() string {
	endStalePulse()
	// It gets no PULSE_SERVER: it is the server.
	pa := exec.Command("pulseaudio", "--daemonize=no", "--exit-idle-time=-1", "-n", "-F", soundScript, "--use-pid-file=no")
	pa.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGTERM}
	stderr, err := pa.StderrPipe()
	if err != nil {
		return err.Error()
	}
	if err := pa.Start(); err != nil {
		return "PulseAudio did not start: " + err.Error()
	}
	ended := make(chan string, 1)
	go func() { // stderr must drain; its last error line says why it ended
		said := ""
		sc := bufio.NewScanner(stderr)
		for sc.Scan() {
			if strings.HasPrefix(sc.Text(), "E:") {
				said = sc.Text()
			}
		}
		_, _ = io.Copy(io.Discard, stderr)
		_ = pa.Wait()
		ended <- strings.TrimSpace(fmt.Sprintf("PulseAudio ended (%s) %s", pa.ProcessState, said))
	}()
	stop := make(chan struct{})
	defer close(stop)
	end := func() string {
		_ = pa.Process.Signal(syscall.SIGTERM)
		select {
		case why := <-ended:
			return why
		case <-time.After(2 * time.Second):
			_ = pa.Process.Kill()
			return <-ended
		}
	}

	began := time.Now()
	up, heard := false, false
	events := pulseEvents(stop)
	tick := time.NewTicker(200 * time.Millisecond)
	defer tick.Stop()
	for {
		// Until the server answers and the subscription is there. Each pactl call makes an event for the subscription.
		look := tick.C
		if up && heard {
			look = nil
		}
		select {
		case <-h.sound.change:
			if !h.sound.wanted() {
				end()
				return ""
			}
		case why := <-ended:
			return why
		case line, ok := <-events:
			if !ok {
				events, heard = nil, false
				continue
			}
			// The first line shows that the subscription is there: a stream from before it has no event.
			if !heard || isStreamEvent(line) {
				heard = true
				up = h.syncStreams() || up
			}
		case <-look:
			if events == nil {
				events = pulseEvents(stop)
			}
			up = h.syncStreams() || up
			if !up && time.Since(began) > 10*time.Second {
				return "PulseAudio does not answer. " + end()
			}
		}
	}
}

func isStreamEvent(line string) bool {
	return strings.Contains(line, " on sink-input #") && (strings.Contains(line, "'new'") || strings.Contains(line, "'remove'"))
}

func pactl(args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, "pactl", args...)
	cmd.Env = append(os.Environ(), "PULSE_SERVER="+soundServer, "LC_ALL=C.UTF-8")
	cmd.WaitDelay = time.Second
	return cmd.Output()
}

func moveStream(id uint64, on bool) error {
	sink := "held"
	if on {
		sink = "phone"
	}
	_, err := pactl("move-sink-input", strconv.FormatUint(id, 10), sink)
	return err
}

type sinkInput struct {
	Index uint64            `json:"index"`
	Props map[string]string `json:"properties"`
}

func (i sinkInput) name() string {
	for _, k := range []string{"application.process.binary", "application.name", "media.name"} {
		if v := i.Props[k]; v != "" {
			return v
		}
	}
	return "program"
}

// isAgentProgram is true for an agent program itself, not for a program that an agent started.
func isAgentProgram(argv []string) bool {
	if len(argv) == 0 {
		return false
	}
	program := filepath.Base(argv[0])
	switch strings.TrimRight(program, "0123456789.") {
	case "node", "bun", "python":
		if len(argv) < 2 {
			return false
		}
		program = filepath.Base(argv[1])
	}
	return slices.Contains(soundAgents, program)
}

// syncStreams reads the streams, places each new one and tells a change. False: the server did not answer.
func (h *Hub) syncStreams() bool {
	s := &h.sound
	s.order.Lock()
	defer s.order.Unlock()
	out, err := pactl("-f", "json", "list", "sink-inputs")
	var inputs []sinkInput
	if err != nil || json.Unmarshal(bytes.TrimSpace(out), &inputs) != nil {
		return false
	}
	s.mu.Lock()
	old := slices.Clone(s.list)
	s.mu.Unlock()
	list := make([]soundStream, 0, len(inputs))
	for _, in := range inputs {
		if i := slices.IndexFunc(old, func(x soundStream) bool { return x.ID == in.Index }); i >= 0 {
			list = append(list, old[i])
			continue
		}
		st := soundStream{ID: in.Index, Name: in.name()}
		if pid, err := strconv.Atoi(in.Props["application.process.id"]); err == nil {
			dir := "/proc/" + strconv.Itoa(pid)
			for _, e := range nulList(dir + "/environ") {
				if v, ok := strings.CutPrefix(e, "MTTY_SESSION="); ok && v != "" {
					st.Session = &v
					break
				}
			}
			st.Agent = isAgentProgram(nulList(dir + "/cmdline"))
		}
		// Also a muted one moves: a program can ask for the sink "phone" by name.
		on := s.hears(st.key(), st.Agent)
		st.On = moveStream(st.ID, on) == nil && on
		list = append(list, st)
	}
	s.mu.Lock()
	changed := s.state != "on" || !slices.EqualFunc(list, old, func(a, b soundStream) bool { return a.ID == b.ID })
	s.state, s.err, s.list = "on", "", list
	v := s.viewLocked()
	s.mu.Unlock()
	if changed {
		h.Broadcast(v)
	}
	return true
}
