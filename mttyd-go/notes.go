package main

import (
	"cmp"
	"os"
	"path/filepath"
	"slices"
	"strings"
)

// The notes that mtty gives each agent: where it runs and how the user sees it.

// usualTools are the programs that an agent expects: the notes name the ones that are missing.
var usualTools = []string{"git", "curl", "node", "python3", "rg", "jq", "gcc", "make"}

type noteFacts struct {
	distro               string // "Ubuntu 26.04 LTS"
	missing              []string
	iconOffer, reactions bool
	off                  map[string]bool // the groups of tools that the user turned off (mcptools.go)
}

// noteFacts reads the facts of this system. A tool can come later: each start of a session reads them.
func (h *Hub) noteFacts() noteFacts {
	f := noteFacts{off: toolsOff(h.configDir)}
	release, _ := os.ReadFile("/etc/os-release")
	for _, l := range strings.Split(string(release), "\n") {
		if v, ok := strings.CutPrefix(l, "PRETTY_NAME="); ok {
			f.distro = strings.Trim(v, `"`)
		}
	}
	dirs := append([]string{filepath.Join(h.home, ".local/bin")}, filepath.SplitList(os.Getenv("PATH"))...)
	for _, t := range usualTools {
		if !slices.ContainsFunc(dirs, func(d string) bool { return d != "" && pathExists(filepath.Join(d, t)) }) {
			f.missing = append(f.missing, t)
		}
	}
	f.iconOffer = pathExists(filepath.Join(h.configDir, "project-icons"))
	f.reactions = pathExists(filepath.Join(h.configDir, "reactions"))
	return f
}

const (
	viewChat     = "in a chat view (this session has no terminal)"
	viewTerminal = "in a chat view, and can open your terminal"
	viewAny      = "in a chat view or in your terminal"
)

// can names what mtty does, for the groups of tools that are on.
var can = [][2]string{
	{"alerts", "notify and ask the user"}, {"clipboard", "use the clipboard"}, {"share", "open links, share files, speak"}, {"device", "read battery and network"},
	{"location", "read the location"}, {"apps", "install APKs with `adb install -r` and drive Android apps"}, {"servers", "keep servers running"}, {"browser", "read web pages that need scripts"}, {"keys", "let you use keys that you cannot read"},
}

// envNotes is the text for an agent of this kind: claude, pi, codex, opencode, hermes or antigravity. It costs tokens in each
// chat: what an agent needs only sometimes is in a guide (mttyd/help).
func envNotes(f noteFacts, kind, view string) string {
	var lines []string
	add := func(s string) { lines = append(lines, s) }
	add("You run inside mtty, an Android app, on the user's ARM64 phone. The user reads you " + view + ".")
	add("- System: " + cmp.Or(f.distro, "Linux") + " under sidepod (chroot-like). You are root only in here: the phone is not rooted. No systemd, Docker, kernel modules or x86 programs. Ports from 1024 up.")
	system := "- Network and `apt install` work: you are not sandboxed or offline. Projects are in ~/projects."
	if len(f.missing) > 0 {
		system += " Not installed: " + strings.Join(f.missing, ", ") + "."
	}
	add(system)
	add("- Replies show as Markdown on a small screen: short, code in fenced blocks, no wide tables. To show an image, put ![description](path) on its own line.")
	var does []string
	for _, c := range can {
		if !f.off[c[0]] {
			does = append(does, c[1])
		}
	}
	does = append(does, "run a Linux desktop and scheduled chats")
	add("- mtty can " + strings.Join(does, ", ") + ", and more. Call the tool `help` (or run `mtty-help <topic>`) before you guess or say it is not possible.")
	hand := "- Never run another agent CLI without a screen (`claude -p`, `codex exec`, `agy -p`, `opencode run`): the user cannot see or stop it."
	if !f.off["agents"] {
		hand += " Use the tool `delegate` (or `mtty-delegate`). @Codex or another @Agent in a message means: delegate that part to it and tell the user its answer."
	}
	add(hand)
	if kind == "antigravity" {
		add("- The Stop button cancels your turn, and you then stop every command that you started. A job that must outlive Stop must not be your child: run `setsid nohup <command> > <log> 2>&1 < /dev/null &` (not tmux) or make it a service, then read its log.")
	}
	if f.iconOffer {
		add("- Project icons: if a project has none (check as `help icons` says), offer once, at a natural pause, to make one.")
	}
	if f.reactions {
		add("- Reactions: if a message needs no full answer (thanks, ok, a yes), reply only [react: <emoji>], any emoji that fits, not always the same; a short sentence may follow it. Never for a question, a task or an opinion.")
	}
	return strings.Join(lines, "\n") + "\n"
}

const (
	notesStart = "<!-- mtty: start. mtty writes this block; your text outside it stays. -->"
	notesEnd   = "<!-- mtty: end -->"
)

// withNotes puts the notes into a file that the user can edit too: they go in a marked block, the rest stays.
func withNotes(old, notes string) string {
	// A file of an old mtty holds only the notes, with no marks.
	if !strings.Contains(old, notesStart) && strings.HasPrefix(strings.TrimSpace(old), "You run inside mtty") {
		old = ""
	}
	block := notesStart + "\n" + strings.TrimSpace(notes) + "\n" + notesEnd
	if a, b := strings.Index(old, notesStart), strings.Index(old, notesEnd); a >= 0 && b > a {
		return old[:a] + block + old[b+len(notesEnd):]
	}
	if strings.TrimSpace(old) == "" {
		return block + "\n"
	}
	return strings.TrimRight(old, " \t\r\n") + "\n\n" + block + "\n"
}

// writeAgentNotes updates the notes of the agents that read one file for all sessions, and the MCP server of pi and Oh My Pi. Claude Code gets its own (claudeNotes).
func (h *Hub) writeAgentNotes() {
	h.notesMu.Lock()
	defer h.notesMu.Unlock()
	h.firstAgentTools()
	h.writePiMCP()
	if isDir(filepath.Join(h.home, ".gemini")) {
		if err := ensureAgyDelegateHook(h.home); err != nil {
			h.logError("agy hooks.json", err.Error())
		}
	}
	f := h.noteFacts()
	for _, x := range [][2]string{
		{filepath.Join(h.apPiDir(), "AGENTS.md"), "pi"}, {filepath.Join(h.apOmpDir(), "AGENTS.md"), "pi"},
		{filepath.Join(h.home, ".config/opencode/AGENTS.md"), "opencode"}, {filepath.Join(h.home, ".codex/AGENTS.md"), "codex"},
		{filepath.Join(h.home, ".gemini/AGENTS.md"), "antigravity"}, {filepath.Join(h.home, ".hermes/SOUL.md"), "hermes"},
	} {
		file, kind := x[0], x[1]
		old, err := os.ReadFile(file)
		if err != nil && (linkOrFile(file) || kind == "hermes") {
			// It is there but does not read: it stays as it is. Hermes makes its own file, with its persona.
			if linkOrFile(file) {
				h.logError("agent notes "+file, err.Error())
			}
			continue
		}
		if next := withNotes(string(old), envNotes(f, kind, viewAny)); next != string(old) {
			if err := writeUserFile(file, []byte(next)); err != nil {
				h.logError("agent notes "+file, err.Error())
			}
		}
	}
}

// claudeNotes writes the notes of Claude Code and gives their file. "": it could not be written.
func (h *Hub) claudeNotes(headless bool) string {
	name, view := "claude-prompt.md", viewTerminal
	if headless {
		name, view = "claude-prompt-headless.md", viewChat
	}
	file := filepath.Join(h.configDir, name)
	if err := writeAtomicFile(file, []byte(envNotes(h.noteFacts(), "claude", view)), 0o600); err != nil {
		h.logError(name, err.Error())
		return ""
	}
	return file
}

// ---- the keys of pi and Oh My Pi

var ompKeys = [][2]string{{"deepseek", "DEEPSEEK_API_KEY"}, {"openrouter", "OPENROUTER_API_KEY"}, {"anthropic", "ANTHROPIC_API_KEY"}, {"openai", "OPENAI_API_KEY"}, {"google", "GEMINI_API_KEY"}}

const emptyPiModels = `{
  "$schema": "https://pi.dev/schemas/models.schema.json",
  "providers": {}
}
`

// setupPiFolders copies the keys of pi to Oh My Pi, which also reads them as variables from omp.env, and gives both a list of
// models without a provider. The user adds providers to it: only a missing file is written.
func (h *Hub) setupPiFolders() {
	write := func(file string, data []byte) {
		if old, err := os.ReadFile(file); err == nil && string(old) == string(data) {
			return
		}
		if err := writeAtomicFile(file, data, 0o600); err != nil {
			h.logError("pi folders", err.Error())
		}
	}
	file := filepath.Join(h.apPiDir(), "auth.json")
	auth, err := os.ReadFile(file)
	if err == nil {
		write(filepath.Join(h.apOmpDir(), "auth.json"), auth)
	}
	if err == nil || !linkOrFile(file) { // else the keys do not read now: the old variables stay
		keys, env := ceReadJSONMap(file), ""
		for _, k := range ompKeys {
			if v := jstr(mapOf(keys[k[0]])["key"]); v != "" {
				env += k[1] + "='" + strings.ReplaceAll(v, "'", `'\''`) + "'\n"
			}
		}
		write(filepath.Join(h.configDir, "omp.env"), []byte(env))
	}
	for _, d := range []string{h.apPiDir(), h.apOmpDir()} {
		if f := filepath.Join(d, "models.json"); !linkOrFile(f) {
			write(f, []byte(emptyPiModels))
		}
	}
}

func linkOrFile(path string) bool { _, err := os.Lstat(path); return err == nil }
