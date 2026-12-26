package main

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
)

// The slash commands for the hints of the chat box. Claude Code names its own (built-ins, skills, plugins) in the init line of
// `claude -p`: the running chat has it, else a probe asks. claude-commands.json keeps the answer, in the format of the Rust
// mttyd: {"<config folder>\n<folder>": {at, names}}.

const (
	slashFresh = 12 * time.Hour
	slashRetry = 10 * time.Minute // after a probe with no answer
	slashDepth = 3                // folders of command files: a link can loop
)

var slashWait = 90 * time.Second

var claudeSlash = [][2]string{
	{"clear", "Start a new conversation"}, {"compact", "Summarise the conversation to free context"}, {"context", "Show the context use"}, {"model", "Change the model"},
	{"effort", "Change the effort level"}, {"usage", "Show the plan usage limits"}, {"cost", "Show the cost of this session"}, {"resume", "Open an earlier conversation"},
	{"rewind", "Go back to an earlier point"}, {"init", "Write a CLAUDE.md for this project"}, {"review", "Review a pull request"}, {"memory", "Edit the memory files"},
	{"config", "Open the settings"}, {"status", "Show the version, model and account"}, {"agents", "Manage subagents"}, {"mcp", "Manage MCP servers"},
	{"permissions", "Manage tool permissions"}, {"hooks", "Manage hooks"}, {"export", "Export the conversation"}, {"add-dir", "Add a working folder"},
	{"doctor", "Check the installation"}, {"login", "Sign in"}, {"logout", "Sign out"}, {"help", "Show help"}, {"exit", "Quit Claude Code"}, {"quit", "Quit Claude Code"},
	{"fast", "Turn fast mode on or off"}, {"plan", "Enter plan mode"}, {"theme", "Change the theme"}, {"diff", "Show the changes of this session"},
	{"copy", "Copy the last reply"}, {"branch", "Branch the conversation"}, {"btw", "Ask a side question"}, {"rename", "Rename the conversation"},
	{"recap", "Recap the conversation"}, {"tasks", "Show the background tasks"}, {"skills", "List the skills"}, {"plugin", "Manage plugins"},
	{"output-style", "Change the output style"}, {"color", "Set the prompt bar color"}, {"ide", "Connect to an IDE"}, {"terminal-setup", "Set up the terminal keys"},
	{"feedback", "Send feedback"}, {"upgrade", "Upgrade the plan"}, {"security-review", "Review the changes for security problems"},
	{"ultrareview", "Review the branch in the cloud"}, {"remote-control", "Control this session from another device"},
}

type slashProbe struct {
	mu   sync.Mutex
	busy bool
	next time.Time // no probe before: the last one failed
}

// commandName is the name of a command as an agent reports it: a word, or {name, description}.
func commandName(c any) string {
	if s, ok := c.(string); ok {
		return s
	}
	return jstr(mapOf(c)["name"])
}

// slashCommands lists the commands of a harness, or of the session name when harness is "".
func (h *Hub) slashCommands(harness, name string) []Msg {
	cwd, live := "", []any(nil)
	if s := h.sessionByName(name); s != nil && (harness == "" || harness == s.Window) {
		harness, cwd = s.Window, s.Path
		if ps := h.pty.get(name); ps != nil {
			ps.stream.mu.Lock()
			live = ps.stream.commands
			ps.stream.mu.Unlock()
		}
	}
	switch {
	case h.isClaude(harness):
		return h.claudeCommands(h.claudeDir(harness), cwd, live)
	case harness == "pi" || harness == "pimono":
		return bridgeCommands(piSlashCmds, live)
	case acpPresetFor(harness).Key == harness:
		return bridgeCommands(acpSlashCmds, live)
	}
	return []Msg{}
}

// bridgeCommands puts the commands of the bridge before the ones of its agent.
func bridgeCommands(own [][2]string, live []any) []Msg {
	out, seen := []Msg{}, map[string]bool{"": true}
	add := func(name, about string) {
		if !seen[name] {
			seen[name] = true
			out = append(out, Msg{"name": name, "description": about})
		}
	}
	for _, c := range own {
		add(c[0], c[1])
	}
	for _, c := range live {
		add(commandName(c), oneLine(jstr(mapOf(c)["description"]), 160))
	}
	return out
}

// claudeCommands lists the skills and command files of the user, then the names that Claude Code gave (live: in this chat),
// else the built-ins. It never waits for the probe: the next call has its answer.
func (h *Hub) claudeCommands(dir, cwd string, live []any) []Msg {
	own := map[string]string{}
	var names []string
	add := func(name, file string) {
		if _, ok := own[name]; !ok {
			names = append(names, name)
		}
		own[name] = frontmatter(file, "description")
	}
	dirs := []string{dir, filepath.Join(h.home, ".claude")}
	if cwd != "" {
		dirs = append(dirs, filepath.Join(cwd, ".claude"))
	}
	for _, d := range dirs {
		skills, _ := os.ReadDir(filepath.Join(d, "skills"))
		for _, e := range skills {
			if f := filepath.Join(d, "skills", e.Name(), "SKILL.md"); pathExists(f) {
				add(e.Name(), f)
			}
		}
		commandFiles(filepath.Join(d, "commands"), "", slashDepth, add)
	}
	if len(live) == 0 {
		live = h.probedCommands(dir, cwd)
	}
	about := map[string]string{}
	for _, c := range claudeSlash {
		about[c[0]] = c[1]
		if len(live) == 0 {
			names = append(names, c[0])
		}
	}
	for _, c := range live {
		names = append(names, commandName(c))
	}
	out, seen := []Msg{}, map[string]bool{"": true}
	for _, n := range names {
		if !seen[n] {
			seen[n] = true
			out = append(out, Msg{"name": n, "description": cmp.Or(own[n], about[n])})
		}
	}
	return out
}

// commandFiles adds the command files of a folder. One in a subfolder is "folder:name".
func commandFiles(dir, prefix string, depth int, add func(name, file string)) {
	list, _ := os.ReadDir(dir)
	for _, e := range list {
		path := filepath.Join(dir, e.Name())
		if name, ok := strings.CutSuffix(e.Name(), ".md"); ok {
			add(prefix+name, path)
		} else if depth > 0 && isDir(path) {
			commandFiles(path, prefix+e.Name()+":", depth-1, add)
		}
	}
}

// probedCommands is the kept answer for a config folder and a folder. An old one, or none, starts a probe.
func (h *Hub) probedCommands(dir, cwd string) []any {
	key := dir + "\n" + cwd
	kept := mapOf(ceReadJSONMap(filepath.Join(h.configDir, "claude-commands.json"))[key])
	at, _ := ceAsFloat(kept["at"])
	if age := time.Since(time.UnixMilli(int64(at))); age < 0 || age >= slashFresh {
		h.probeCommands(key, dir, cwd)
	}
	return listOf(kept["names"])
}

// probeCommands asks Claude Code in the background, one probe at a time. An account with no login has no chat to give hints to.
func (h *Hub) probeCommands(key, dir, cwd string) {
	p := &h.slash
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.busy || time.Now().Before(p.next) || !dirSignedIn(dir) {
		return
	}
	p.busy = true
	h.spawn("slash commands", func() {
		var names []any
		defer func() { // also after a panic: else no probe runs again
			p.mu.Lock()
			defer p.mu.Unlock()
			p.busy = false
			if len(names) == 0 {
				p.next = time.Now().Add(slashRetry)
			}
		}()
		if !isDir(cwd) {
			cwd = h.home
		}
		names = askCommands(dir, cwd)
		if len(names) == 0 {
			return
		}
		file := filepath.Join(h.configDir, "claude-commands.json")
		all := ceReadJSONMap(file)
		if all == nil {
			all = map[string]any{}
		}
		all[key] = Msg{"at": time.Now().UnixMilli(), "names": names}
		if err := ceWriteJSONAtomic(file, all); err != nil {
			h.logError("slash commands", err.Error())
		}
	})
}

// askCommands starts Claude Code and ends it at its init line, before a turn.
func askCommands(dir, cwd string) (names []any) {
	ctx, cancel := context.WithTimeout(context.Background(), slashWait)
	defer cancel()
	cmd := claudeRun(ctx, dir, cwd, "-p", "x", "--output-format", "stream-json", "--verbose", "--no-session-persistence")
	var rest []byte
	cmd.Stdout = apChunks(func(p []byte) {
		if names != nil {
			return
		}
		rest = eachCompleteLine(append(rest, p...), func(line []byte) {
			var e map[string]any
			if names == nil && bytes.Contains(line, []byte(`"init"`)) && json.Unmarshal(line, &e) == nil && e["subtype"] == "init" {
				names = append([]any{}, listOf(e["slash_commands"])...)
				cancel()
			}
		})
	})
	_ = apRunDone(cmd) // the kill is the normal end
	return slices.DeleteFunc(names, func(c any) bool { return commandName(c) == "" })
}

// claudeRun is a call of Claude Code with the login of a config folder. The end of ctx ends its children too.
func claudeRun(ctx context.Context, dir, cwd string, args ...string) *exec.Cmd {
	cmd := exec.CommandContext(ctx, "claude", args...)
	cmd.Dir = cwd
	cmd.Env = append(os.Environ(), "CLAUDE_CONFIG_DIR="+dir, "IS_SANDBOX=1")
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.Cancel = func() error { return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL) }
	return cmd
}
