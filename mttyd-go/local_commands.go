package main

import (
	"cmp"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"time"
)

// `claude -p` answers some slash commands and says "isn't available in this environment" for the rest. mttyd answers those
// here, from files and its own state. The command never reaches Claude Code.

// localNotes are the commands that only the terminal of Claude Code can do. The answer names the way.
var localNotes = map[string]string{
	"rewind":         "Rewind of files needs the terminal. Tap the terminal button at the top, then use /rewind there. The chat stays.",
	"theme":          "The theme of the app is in Settings, Look. Chat only has no terminal colors.",
	"ide":            "No IDE runs on this phone, so there is nothing to connect.",
	"terminal-setup": "The terminal keys of mtty need no setup.",
	"remote-control": "Remote Control is not supported in mtty.",
	"resume":         "Open History in the drawer to resume an earlier chat.",
	"add-dir":        "A working folder is set when the session starts. Start a new session in the folder that you need.",
	"exit":           "Close the session from the drawer.",
	"quit":           "Close the session from the drawer.",
	"logout":         "Sign out in Settings, Claude Code accounts.",
	"tasks":          "Chat only has no background task panel. A task that Claude Code starts shows as a tool card in the chat.",
	"plan":           "Plan mode is on. Claude Code will plan and ask before it changes files.",
}

type localCtx struct {
	h                       *Hub
	cwd, dir                string // dir: the config folder of the account
	window, chat            string // chat: its transcript
	model, effort, permMode string
}

var localHandlers = map[string]func(localCtx) string{
	"help": localHelp, "status": localStatus, "memory": localMemory, "permissions": localPermissions, "hooks": localHooks,
	"skills": localSkills, "plugin": localPlugins, "diff": localDiff, "export": localExport, "doctor": localDoctor,
}

// localCommand answers a slash command of a chat-only Claude Code in the chat. False: Claude Code takes it.
func (h *Hub) localCommand(s *SessionInfo, name, text string) bool {
	note, handler := localNotes[name], localHandlers[name]
	if note == "" && handler == nil && name != "login" {
		return false
	}
	h.spawn("slash command", func() { // git and a sign-in take a moment: Stop must not wait for them
		switch {
		case name == "login":
			win, err := h.apAgentLoginStart(s.Window, "", "")
			if err != nil {
				note = "The sign-in did not start: " + err.Error()
			} else {
				note = "The sign-in runs in the terminal window " + win + "."
				h.BroadcastSessions()
			}
		case name == "plan":
			h.Dispatch(&Client{}, Msg{"t": "mode", "session": s.Name, "mode": "plan"})
		case handler != nil:
			c := localCtx{h: h, cwd: s.Path, dir: h.claudeDir(s.Window), window: s.Window, chat: s.JSONLFile, permMode: "default"}
			if ps := h.pty.get(s.Name); ps != nil {
				ps.stream.mu.Lock()
				c.model, c.effort, c.permMode = ps.stream.model, ps.stream.effort, cmp.Or(ps.stream.mode, "default")
				ps.stream.mu.Unlock()
			}
			note = handler(c)
		}
		// It is not in the transcript: a reload of the chat drops it.
		now := time.Now().UnixMilli()
		m := Msg{"t": "chat", "session": s.Name, "items": []Msg{
			{"id": fmt.Sprintf("local-%d-u", now), "kind": "user", "text": strings.TrimSpace(text), "ts": now},
			{"id": fmt.Sprintf("local-%d", now), "kind": "text", "text": note, "ts": now}}}
		for _, c := range h.clientList(func(c *Client) bool { c.mu.Lock(); defer c.mu.Unlock(); return c.followed[s.Name] }) {
			_ = c.SendJSON(m)
		}
	})
	return true
}

func localClip(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return fmt.Sprintf("%s\n… (%d more characters)", string(r[:n]), len(r)-n)
	}
	return s
}

// settings gives the settings files that Claude Code merges, from the broadest to the narrowest.
func (c localCtx) settings() [][2]string {
	return [][2]string{{"User", filepath.Join(c.dir, "settings.json")}, {"Project", filepath.Join(c.cwd, ".claude/settings.json")}, {"Local", filepath.Join(c.cwd, ".claude/settings.local.json")}}
}

// account is the mail address of the account, or "".
func (c localCtx) account() string {
	files := []string{filepath.Join(c.dir, ".claude.json")}
	if filepath.Base(c.dir) == ".claude" {
		files = append([]string{filepath.Join(filepath.Dir(c.dir), ".claude.json")}, files...)
	}
	for _, f := range files {
		if mail := jstr(mapOf(ceReadJSONMap(f)["oauthAccount"])["emailAddress"]); mail != "" {
			return mail
		}
	}
	return ""
}

func claudeVersion() string {
	out, _, _ := apRunOut(8*time.Second, "claude", "--version")
	v, _, _ := strings.Cut(strings.TrimSpace(out), " ")
	return v
}

func localHelp(c localCtx) string {
	out := "**Commands**\n"
	for _, x := range c.h.claudeCommands(c.dir, c.cwd, nil) {
		out += fmt.Sprintf("\n- `/%s`: %s", x.Str("name"), x.Str("description"))
	}
	return out
}

func localStatus(c localCtx) string {
	var have []string
	for _, f := range c.settings() {
		if pathExists(f[1]) {
			have = append(have, f[0])
		}
	}
	model := cmp.Or(c.model, "unknown")
	if c.effort != "" {
		model += ", effort " + c.effort
	}
	chat, _ := chatIDOf(c.chat).(string)
	return strings.Join([]string{"**Status**\n", "- Version: " + cmp.Or(claudeVersion(), "unknown"), "- Model: " + model, "- Permission mode: " + c.permMode,
		"- Session: `" + cmp.Or(chat, "none yet") + "`", "- Folder: `" + c.cwd + "`", "- Account: " + cmp.Or(c.account(), c.dir), "- Settings: " + cmp.Or(strings.Join(have, ", "), "none")}, "\n")
}

func localMemory(c localCtx) string {
	out, size := "**Memory**\n", func(f string) string {
		fi, err := os.Stat(f)
		if err != nil {
			return "0 B"
		}
		if fi.Size() < 1024 {
			return fmt.Sprintf("%d B", fi.Size())
		}
		return fmt.Sprintf("%.1f KB", float64(fi.Size())/1024)
	}
	none := true
	for _, f := range [][2]string{{"User", filepath.Join(c.dir, "CLAUDE.md")}, {"Project", filepath.Join(c.cwd, "CLAUDE.md")}, {"Project (in .claude)", filepath.Join(c.cwd, ".claude/CLAUDE.md")}, {"Local", filepath.Join(c.cwd, "CLAUDE.local.md")}} {
		if pathExists(f[1]) {
			none = false
			out += fmt.Sprintf("\n- %s: `%s` (%s)", f[0], f[1], size(f[1]))
		}
	}
	if none {
		out += "\n- No CLAUDE.md file. `/init` writes one."
	}
	dir := filepath.Join(filepath.Dir(claudeTranscriptIn(c.dir, c.cwd, "x")), "memory")
	if notes, _ := filepath.Glob(filepath.Join(dir, "*.md")); len(notes) > 0 {
		out += "\n\nMemory notes of this project (`" + dir + "`):"
		for _, f := range notes {
			out += fmt.Sprintf("\n- %s (%s)", filepath.Base(f), size(f))
		}
	}
	return out + "\n\nAsk Claude to change a memory file, or open it in the file viewer."
}

func localPermissions(c localCtx) string {
	out, none := "**Permissions**\n\nMode now: **"+c.permMode+"**. The mode pill changes it.", true
	for _, f := range c.settings() {
		p := mapOf(ceReadJSONMap(f[1])["permissions"])
		for _, kind := range []string{"allow", "ask", "deny"} {
			rules := listOf(p[kind])
			if len(rules) == 0 {
				continue
			}
			none = false
			out += "\n\n" + f[0] + ", " + kind + ":"
			for _, r := range rules {
				out += "\n- `" + jstr(r) + "`"
			}
		}
	}
	if none {
		out += "\n\nNo allow, ask or deny rules in the settings files."
	}
	return out
}

func localHooks(c localCtx) string {
	var lines []string
	for _, f := range c.settings() {
		for event, groups := range mapOf(ceReadJSONMap(f[1])["hooks"]) {
			for _, g := range listOf(groups) {
				for _, x := range listOf(mapOf(g)["hooks"]) {
					match := ""
					if m := jstr(mapOf(g)["matcher"]); m != "" {
						match = " (" + m + ")"
					}
					cmd := cmp.Or(jstr(mapOf(x)["command"]), jstr(mapOf(x)["type"]))
					lines = append(lines, fmt.Sprintf("- %s%s, %s: `%s`", event, match, f[0], localClip(cmd, 120)))
				}
			}
		}
	}
	slices.Sort(lines)
	return "**Hooks**\n\n" + cmp.Or(strings.Join(lines, "\n"), "No hooks in the settings files.")
}

func localSkills(c localCtx) string {
	var lines []string
	for _, d := range []string{c.dir, filepath.Join(c.cwd, ".claude")} {
		files, _ := filepath.Glob(filepath.Join(d, "skills", "*", "SKILL.md"))
		for _, f := range files {
			line := "- `" + filepath.Base(filepath.Dir(f)) + "`"
			if about := frontmatter(f, "description"); about != "" {
				line += ": " + localClip(about, 140)
			}
			lines = append(lines, line)
		}
	}
	return "**Skills**\n\n" + cmp.Or(strings.Join(lines, "\n"), "No skills found.")
}

var reBlockText = regexp.MustCompile(`^[>|][-+0-9]*$`) // YAML: the text is in the lines below

// frontmatter is a key at the start of a markdown file, or "".
func frontmatter(path, key string) string {
	b, _ := os.ReadFile(path)
	rest, ok := strings.CutPrefix(string(b), "---\n")
	head, _, end := strings.Cut(rest, "\n---")
	if !ok || !end {
		return ""
	}
	lines := strings.Split(head, "\n")
	for i, l := range lines {
		v, ok := strings.CutPrefix(l, key+":")
		if !ok {
			continue
		}
		v = strings.TrimSpace(v)
		block := reBlockText.MatchString(v)
		if block {
			v = ""
		}
		for _, more := range lines[i+1:] { // the value goes on in indented lines
			if more != "" && !strings.HasPrefix(more, " ") && !strings.HasPrefix(more, "\t") {
				break
			}
			v += " " + strings.TrimSpace(more)
		}
		v = oneLine(v, len(v))
		if n := len(v); !block && n > 1 && v[0] == v[n-1] && (v[0] == '"' || v[0] == '\'') { // the quotes of YAML, not those of the text
			v = v[1 : n-1]
		}
		return v
	}
	return ""
}

func localPlugins(c localCtx) string {
	var lines []string
	for name := range mapOf(ceReadJSONMap(filepath.Join(c.dir, "plugins/installed_plugins.json"))["plugins"]) {
		lines = append(lines, "- "+name)
	}
	slices.Sort(lines)
	return "**Plugins**\n\n" + cmp.Or(strings.Join(lines, "\n"), "No plugins installed.") + "\n\nInstall or remove plugins in the terminal: `claude plugin`."
}

func localDiff(c localCtx) string {
	status, err := pgGit(8*time.Second, c.cwd, "status", "-sb")
	if err != nil {
		if strings.Contains(strings.ToLower(err.Error()), "not a git repository") {
			return "This folder is not a git repository."
		}
		return "git failed: " + err.Error()
	}
	stat, err := pgGit(8*time.Second, c.cwd, "diff", "--stat", "HEAD")
	if err != nil {
		stat = err.Error()
	}
	return "**Changes**\n\n```\n" + localClip(status, 4000) + "\n\n" + localClip(cmp.Or(stat, "No change since the last commit."), 4000) + "\n```"
}

func localExport(c localCtx) string {
	var out strings.Builder
	out.WriteString("# Claude Code chat\n")
	if !eachFileLine(c.chat, func(line []byte) {
		for _, it := range parseChatLine(line, nil, false) {
			switch text := jstr(it["text"]); it["kind"] {
			case "user":
				out.WriteString("\n## You\n\n" + text + "\n")
			case "text":
				out.WriteString("\n## Claude\n\n" + text + "\n")
			}
		}
	}) {
		return "Nothing to export yet: send a message first."
	}
	file := filepath.Join(c.cwd, "claude-export-"+time.Now().UTC().Format("2006-01-02T15-04-05")+".md")
	if err := os.WriteFile(file, []byte(out.String()), 0o600); err != nil {
		return "Export failed: " + err.Error()
	}
	return "Exported to `" + file + "`"
}

func localDoctor(c localCtx) string {
	out := "**Doctor**\n"
	check := func(name string, good bool, detail string) {
		word := "OK"
		if !good {
			word = "Problem"
		}
		out += "\n- " + word + ": " + name + ", " + detail
	}
	v := claudeVersion()
	check("Claude Code", v != "", cmp.Or(v, "no version found"))
	check("Config folder", pathExists(c.dir), c.dir)
	for _, f := range c.settings() {
		if b, err := os.ReadFile(f[1]); err == nil {
			detail := f[1]
			if !jsonObject(b) {
				detail = "the JSON does not parse"
			}
			check(f[0]+" settings", jsonObject(b), detail)
		}
	}
	check("Sign-in", dirSignedIn(c.dir) || c.account() != "", "account file")
	git, _, ok := apRunOut(8*time.Second, "git", "--version")
	check("Git", ok, cmp.Or(strings.TrimSpace(git), "not found"))
	return out
}

func jsonObject(b []byte) bool {
	var o map[string]any
	return json.Unmarshal(b, &o) == nil && o != nil
}
