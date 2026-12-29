package main

import (
	"bytes"
	"fmt"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"time"
)

const (
	// A foreground Bash step becomes eligible for process-based Skip after running this long.
	skipAfter        = 10 * time.Second
	skipScanInterval = 3 * time.Second
	skipKillGrace    = 3 * time.Second
)

type runningCmd struct {
	cmd        string
	startedAt  time.Time
	background bool
}

type procTarget struct {
	pid   int
	start uint64
}

type procNode struct {
	row  procRow
	args []string
}

func (ps *ptySession) livePid() int {
	if ps == nil || ps.cmd == nil || ps.cmd.Process == nil {
		return 0
	}
	select {
	case <-ps.exited:
		return 0
	default:
		return ps.cmd.Process.Pid
	}
}

func (s *streamState) hasAskLocked(toolID string) bool {
	for _, a := range s.asks {
		if a.tool == toolID {
			return true
		}
	}
	return false
}

func (s *streamState) noteRunningCmd(id, name, cmd string, background bool, at time.Time) {
	if id == "" || name != "Bash" {
		return
	}
	if s.runningCmds == nil {
		s.runningCmds = map[string]runningCmd{}
	}
	if prev, ok := s.runningCmds[id]; ok {
		at = prev.startedAt
		if cmd == "" {
			cmd = prev.cmd
		}
		background = background || prev.background
	}
	if background || isDelegateCmd(cmd) {
		s.runningCmds[id] = runningCmd{cmd: cmd, startedAt: at, background: true}
		delete(s.procSkippable, id)
		s.notes = append(s.notes, stepNote{kind: cmdDropped, id: id})
		return
	}
	s.runningCmds[id] = runningCmd{cmd: cmd, startedAt: at}
	s.notes = append(s.notes, stepNote{kind: cmdBegan, id: id, text: cmd, at: at})
}

// noteEdit notes an edit that begins. s.mu is held, as in noteStepEnd.
func (s *streamState) noteEdit(id, name, file string) {
	if id == "" || !slices.Contains([]string{"Edit", "MultiEdit", "Write", "NotebookEdit"}, name) {
		return
	}
	if s.edits == nil {
		s.edits = map[string]string{}
	}
	s.edits[id] = file
}

// noteStepEnd is before the call leaves runningCmds.
func (s *streamState) noteStepEnd(id string, at time.Time) {
	if _, ok := s.runningCmds[id]; ok {
		s.notes = append(s.notes, stepNote{kind: cmdEnded, id: id, at: at})
	}
	if file, ok := s.edits[id]; ok {
		delete(s.edits, id)
		s.notes = append(s.notes, stepNote{kind: fileEdited, id: id, at: at, text: file})
	}
}

// takeNotes gives the notes since the last call.
func (s *streamState) takeNotes() []stepNote {
	s.mu.Lock()
	defer s.mu.Unlock()
	l := s.notes
	s.notes = nil
	return l
}

// refreshSkippable scans /proc for running Bash steps that have passed skipAfter.
// It does no /proc I/O unless at least one eligible step has run >= skipAfter, and rate-limits scans to skipScanInterval.
func (s *streamState) refreshSkippable(rootPid int, now time.Time) {
	s.mu.Lock()
	if !s.busy || rootPid <= 1 || len(s.runningCmds) == 0 {
		if len(s.procSkippable) > 0 {
			clear(s.procSkippable)
		}
		s.mu.Unlock()
		return
	}
	eligible := false
	for id, rc := range s.runningCmds {
		if !rc.background && strings.TrimSpace(rc.cmd) != "" && !s.skippable[id] && !s.hasAskLocked(id) && now.Sub(rc.startedAt) >= skipAfter {
			eligible = true
			break
		}
	}
	if !eligible {
		if len(s.procSkippable) > 0 {
			clear(s.procSkippable)
		}
		s.mu.Unlock()
		return
	}
	if !s.lastSkipScan.IsZero() && now.Sub(s.lastSkipScan) < skipScanInterval {
		s.mu.Unlock()
		return
	}
	s.lastSkipScan = now
	allCmds := maps.Clone(s.runningCmds)
	s.mu.Unlock()

	matched := findSkippableSteps(rootPid, allCmds)

	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.busy {
		clear(s.procSkippable)
		return
	}
	next := make(map[string]procTarget, len(matched))
	for id, target := range matched {
		rc, ok := s.runningCmds[id]
		if ok && !rc.background && !s.skippable[id] && !s.hasAskLocked(id) && now.Sub(rc.startedAt) >= skipAfter {
			next[id] = target
		}
	}
	s.procSkippable = next
}

func readProcCmdline(pid int) []string {
	b, err := os.ReadFile(fmt.Sprintf("/proc/%d/cmdline", pid))
	if err != nil || len(b) == 0 {
		return nil
	}
	b = bytes.TrimRight(b, "\x00")
	if len(b) == 0 {
		return nil
	}
	parts := bytes.Split(b, []byte{0})
	out := make([]string, len(parts))
	for i, p := range parts {
		out[i] = string(p)
	}
	return out
}

func findSkippableSteps(rootPid int, cmds map[string]runningCmd) map[string]procTarget {
	if rootPid <= 1 || len(cmds) == 0 {
		return nil
	}
	return matchSkippableSteps(rootPid, readProcSnapshot(), readProcCmdline, cmds)
}

// matchSkippableSteps matches running Bash steps to descendants of rootPid.
// Any step with zero matches, multiple unrelated matches, or a match shared with another step is omitted.
func matchSkippableSteps(rootPid int, rows []procRow, readCmdline func(int) []string, cmds map[string]runningCmd) map[string]procTarget {
	if rootPid <= 1 || len(cmds) == 0 {
		return nil
	}
	byPid := make(map[int]procRow, len(rows))
	children := make(map[int][]int, len(rows))
	for _, r := range rows {
		byPid[r.pid] = r
		if r.ppid > 0 {
			children[r.ppid] = append(children[r.ppid], r.pid)
		}
	}
	if _, ok := byPid[rootPid]; !ok {
		return nil
	}

	selfPid := os.Getpid()
	nodes := map[int]procNode{}
	parent := map[int]int{}
	protected := map[int]bool{}
	hasProtectedDesc := map[int]bool{}

	markAncestorsProtected := func(pid int) {
		for p := parent[pid]; p != 0 && p != rootPid; p = parent[p] {
			hasProtectedDesc[p] = true
		}
	}

	queue := append([]int(nil), children[rootPid]...)
	for _, c := range children[rootPid] {
		parent[c] = rootPid
	}
	for len(queue) > 0 {
		pid := queue[0]
		queue = queue[1:]
		if pid <= 1 || pid == selfPid || pid == rootPid {
			continue
		}
		if _, seen := nodes[pid]; seen {
			continue
		}
		row, ok := byPid[pid]
		if !ok || row.state == "Z" {
			continue
		}
		args := readCmdline(pid)
		if isProtectedSubtree(row, args) {
			protected[pid] = true
			markAncestorsProtected(pid)
			continue
		}
		nodes[pid] = procNode{row: row, args: args}
		for _, c := range children[pid] {
			if _, seen := parent[c]; !seen {
				parent[c] = pid
				queue = append(queue, c)
			}
		}
	}

	isAncestor := func(anc, pid int) bool {
		for p := parent[pid]; p != 0 && p != rootPid; p = parent[p] {
			if p == anc {
				return true
			}
		}
		return false
	}

	stepTarget := map[string]int{}
	pidClaims := map[int]int{}
	for id, rc := range cmds {
		if rc.background || strings.TrimSpace(rc.cmd) == "" || isDelegateCmd(rc.cmd) {
			continue
		}
		var matches []int
		for pid, node := range nodes {
			if protected[pid] || hasProtectedDesc[pid] || isAgentProc(node.row, node.args) {
				continue
			}
			if procMatchesCmd(node.args, rc.cmd) {
				matches = append(matches, pid)
			}
		}
		if len(matches) == 0 {
			continue
		}
		// Collapse parent-child pairs (e.g. "bash -c sleep 30" and its child "sleep 30") to the outer process.
		var top []int
		for _, pid := range matches {
			hasAnc := false
			for _, other := range matches {
				if other != pid && isAncestor(other, pid) {
					hasAnc = true
					break
				}
			}
			if !hasAnc {
				top = append(top, pid)
			}
		}
		if len(top) == 1 {
			stepTarget[id] = top[0]
			pidClaims[top[0]]++
		}
	}

	out := map[string]procTarget{}
	for id, pid := range stepTarget {
		if pidClaims[pid] == 1 {
			out[id] = procTarget{pid: pid, start: nodes[pid].row.start}
		}
	}
	return out
}

// killProcTree sends SIGTERM to target and its descendants, then SIGKILL after grace to any that still have the same start time.
func killProcTree(target procTarget, grace time.Duration) bool {
	if target.pid <= 1 || target.pid == os.Getpid() {
		return false
	}
	rows := readProcSnapshot()
	byPid := make(map[int]procRow, len(rows))
	children := make(map[int][]int, len(rows))
	for _, r := range rows {
		byPid[r.pid] = r
		if r.ppid > 0 {
			children[r.ppid] = append(children[r.ppid], r.pid)
		}
	}
	rootRow, ok := byPid[target.pid]
	if !ok || rootRow.start != target.start || rootRow.state == "Z" {
		return false
	}

	selfPid := os.Getpid()
	targets := []procTarget{{pid: target.pid, start: target.start}}
	seen := map[int]bool{target.pid: true}
	queue := append([]int(nil), children[target.pid]...)
	for len(queue) > 0 {
		pid := queue[0]
		queue = queue[1:]
		if pid <= 1 || pid == selfPid || seen[pid] {
			continue
		}
		seen[pid] = true
		row, ok := byPid[pid]
		if !ok || row.state == "Z" {
			continue
		}
		targets = append(targets, procTarget{pid: pid, start: row.start})
		queue = append(queue, children[pid]...)
	}

	sent := false
	for _, t := range targets {
		if r, ok := readProcStat(t.pid); ok && r.start == t.start && r.state != "Z" {
			if syscall.Kill(t.pid, syscall.SIGTERM) == nil {
				sent = true
			}
		}
	}
	if !sent {
		return false
	}
	time.AfterFunc(grace, func() {
		killRemaining(target, targets)
	})
	return true
}

func killRemaining(root procTarget, targets []procTarget) {
	selfPid := os.Getpid()
	// If root is still alive with the same start time, include any descendants spawned after SIGTERM.
	if r, ok := readProcStat(root.pid); ok && r.start == root.start && r.state != "Z" {
		rows := readProcSnapshot()
		byPid := make(map[int]procRow, len(rows))
		children := make(map[int][]int, len(rows))
		for _, row := range rows {
			byPid[row.pid] = row
			if row.ppid > 0 {
				children[row.ppid] = append(children[row.ppid], row.pid)
			}
		}
		seen := map[int]bool{root.pid: true}
		for _, t := range targets {
			seen[t.pid] = true
		}
		queue := append([]int(nil), children[root.pid]...)
		for len(queue) > 0 {
			pid := queue[0]
			queue = queue[1:]
			if pid <= 1 || pid == selfPid || seen[pid] {
				continue
			}
			seen[pid] = true
			if row, ok := byPid[pid]; ok && row.state != "Z" {
				targets = append(targets, procTarget{pid: pid, start: row.start})
				queue = append(queue, children[pid]...)
			}
		}
	}
	killed := map[int]bool{}
	for _, t := range targets {
		if t.pid <= 1 || t.pid == selfPid || killed[t.pid] {
			continue
		}
		if r, ok := readProcStat(t.pid); ok && r.start == t.start && r.state != "Z" {
			_ = syscall.Kill(t.pid, syscall.SIGKILL)
			killed[t.pid] = true
		}
	}
}

// isDelegateCmd reports whether a shell command invokes mtty-delegate (which has its own Stop button).
func isDelegateCmd(cmd string) bool {
	if !strings.Contains(cmd, "mtty-delegate") {
		return false
	}
	for _, tok := range strings.FieldsFunc(cmd, func(r rune) bool {
		return r == ' ' || r == '\t' || r == '\n' || r == ';' || r == '&' || r == '|' || r == '(' || r == ')' || r == '\'' || r == '"' || r == '`'
	}) {
		if filepath.Base(tok) == "mtty-delegate" {
			return true
		}
	}
	return false
}

// isProtectedSubtree reports processes that must never be skipped or have their subtree touched:
// delegates (mtty-delegate) and MCP servers.
func isProtectedSubtree(row procRow, args []string) bool {
	if row.comm == "mtty-delegate" {
		return true
	}
	if len(args) == 0 {
		return false
	}
	base0 := filepath.Base(args[0])
	if base0 == "mtty-delegate" {
		return true
	}
	if (base0 == "mtty-api" || base0 == "mttyd") && len(args) > 1 && (args[1] == "mcp" || args[1] == "delegate") {
		return true
	}
	if base0 == "mcp" || strings.HasSuffix(base0, "-mcp") || strings.HasSuffix(base0, "_mcp") {
		return true
	}
	for _, a := range args {
		if filepath.Base(a) == "mtty-delegate" {
			return true
		}
		low := strings.ToLower(a)
		if strings.Contains(low, "mcp-server") || strings.Contains(low, "mcp_server") || strings.Contains(low, "@modelcontextprotocol") {
			return true
		}
	}
	return false
}

var agentProcNames = map[string]bool{
	"mttyd":                       true,
	"claude":                      true,
	"opencode":                    true,
	"codex":                       true,
	"codex-acp":                   true,
	"agy":                         true,
	"antigravity":                 true,
	"antigravity-cli":             true,
	"language_server_linux_arm64": true,
	"pi":                          true,
	"omp":                         true,
	"hermes":                      true,
	"cursor":                      true,
	"cursor-agent":                true,
	"grok":                        true,
	"deepseek":                    true,
	"dsh":                         true,
}

var runtimeBinNames = map[string]bool{
	"node": true, "bun": true, "deno": true, "python": true, "python3": true, "uv": true, "npx": true,
}

// isAgentProc reports the agent or bridge process itself: we walk through it to find command children, never kill it.
func isAgentProc(row procRow, args []string) bool {
	if agentProcNames[row.comm] {
		return true
	}
	if len(args) == 0 {
		return false
	}
	base0 := filepath.Base(args[0])
	if agentProcNames[base0] {
		return true
	}
	if runtimeBinNames[base0] {
		for _, a := range args[1:] {
			if strings.HasPrefix(a, "-") {
				continue
			}
			if agentProcNames[filepath.Base(a)] {
				return true
			}
			break
		}
	}
	return false
}

func isShellBin(arg0 string) bool {
	switch filepath.Base(arg0) {
	case "sh", "bash", "zsh", "dash", "ash", "fish", "ksh", "mksh":
		return true
	}
	return false
}

func isShortShellFlags(s string) bool {
	if s == "" {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
			return false
		}
	}
	return true
}

// shellCommandArg extracts the command string passed to "bash -c", "bash -lc", "bash -c -l", "sh -c", etc.
func shellCommandArg(args []string) (string, bool) {
	if len(args) < 3 || !isShellBin(args[0]) {
		return "", false
	}
	hasC := false
	i := 1
	for i < len(args)-1 {
		a := args[i]
		if a == "--" {
			i++
			break
		}
		if (a == "-o" || a == "+o") && i+2 < len(args) {
			i += 2
			continue
		}
		if len(a) > 1 && (a[0] == '-' || a[0] == '+') && isShortShellFlags(a[1:]) {
			if a[0] == '-' && strings.ContainsRune(a[1:], 'c') {
				hasC = true
			}
			i++
			continue
		}
		break
	}
	if !hasC || i >= len(args) {
		return "", false
	}
	return args[i], true
}

func unquoteShellSingle(s string) (string, bool) {
	if len(s) < 2 || s[0] != '\'' {
		return "", false
	}
	var out strings.Builder
	for i := 1; i < len(s); i++ {
		if s[i] != '\'' {
			out.WriteByte(s[i])
			continue
		}
		if strings.HasPrefix(s[i:], `'\''`) {
			out.WriteByte('\'')
			i += 3
			continue
		}
		if strings.HasPrefix(s[i:], `'"'"'`) {
			out.WriteByte('\'')
			i += 4
			continue
		}
		return out.String(), true
	}
	return "", false
}

// extractEvalCmd extracts the command from Claude Code's "source <snapshot> && eval '<cmd>' < /dev/null && pwd -P >| ..." wrapper.
func extractEvalCmd(script string) (string, bool) {
	for off := 0; off < len(script); {
		idx := strings.Index(script[off:], "eval '")
		if idx < 0 {
			return "", false
		}
		pos := off + idx
		if pos > 0 {
			prev := script[pos-1]
			if prev != ' ' && prev != '\t' && prev != '\n' && prev != ';' && prev != '&' && prev != '|' && prev != '(' {
				off = pos + 6
				continue
			}
		}
		if unquoted, ok := unquoteShellSingle(script[pos+5:]); ok {
			return strings.TrimSpace(unquoted), true
		}
		off = pos + 6
	}
	return "", false
}

// stripShellWrapper strips a leading "source <snapshot> && " and trailing cwd/devnull redirections when eval is not used.
func stripShellWrapper(script string) string {
	s := strings.TrimSpace(script)
	for _, pfx := range []string{"source ", ". "} {
		if strings.HasPrefix(s, pfx) {
			if _, rest, ok := strings.Cut(s, "&&"); ok {
				s = strings.TrimSpace(rest)
			}
		}
	}
	for _, sfx := range []string{" && pwd -P >|", " && pwd >|", " && pwd -P >", " && pwd >"} {
		if i := strings.LastIndex(s, sfx); i > 0 {
			s = strings.TrimSpace(s[:i])
		}
	}
	for _, sfx := range []string{` \< /dev/null`, " < /dev/null"} {
		s = strings.TrimSpace(strings.TrimSuffix(s, sfx))
	}
	return s
}

// shellScript gives the script of a command that calls a shell itself, as Codex reports each one: /bin/bash -lc '...'.
func shellScript(cmd string) (string, bool) {
	var args []string
	word, in, quote := strings.Builder{}, false, byte(0)
	for i := 0; i < len(cmd); i++ {
		c := cmd[i]
		switch {
		case quote == '\'' && c != quote, quote == '"' && c != quote && c != '\\':
			word.WriteByte(c)
		case quote != 0 && c == quote:
			quote = 0
		case c == '\\' && i+1 < len(cmd):
			if i++; quote == '"' && !strings.ContainsRune("$`\"\\\n", rune(cmd[i])) {
				word.WriteByte('\\')
			}
			word.WriteByte(cmd[i])
			in = true
		case c == '\'' || c == '"':
			quote, in = c, true
		case c == ' ' || c == '\t' || c == '\n':
			if in {
				args = append(args, word.String())
				word.Reset()
				in = false
			}
		case strings.IndexByte(";&|<>()", c) >= 0:
			return "", false // more than one call of a shell
		default:
			word.WriteByte(c)
			in = true
		}
	}
	if quote != 0 {
		return "", false
	}
	if in {
		args = append(args, word.String())
	}
	if len(args) != 3 {
		return "", false
	}
	return shellCommandArg(args)
}

func procMatchesCmd(args []string, stepCmd string) bool {
	stepCmd = strings.TrimSpace(stepCmd)
	if script, ok := shellScript(stepCmd); ok && procMatchesCmd(args, script) {
		return true
	}
	if stepCmd == "" || len(args) == 0 {
		return false
	}
	if strings.TrimSpace(strings.Join(args, " ")) == stepCmd {
		return true
	}
	if script, ok := shellCommandArg(args); ok {
		script = strings.TrimSpace(script)
		if script == stepCmd {
			return true
		}
		if ev, ok := extractEvalCmd(script); ok && ev == stepCmd {
			return true
		}
		if stripped := stripShellWrapper(script); stripped != "" && stripped == stepCmd {
			return true
		}
	}
	return false
}
