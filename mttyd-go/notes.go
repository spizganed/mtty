package main

import (
	"cmp"
	"os"
	"path/filepath"
	"slices"
	"strings"
)

// The notes that mtty gives each agent: where it runs and how the user sees it.

// noteTools are the programs that the notes name when they are on PATH.
var noteTools = []string{"git", "gh", "curl", "node", "npm", "tmux", "python3", "rg", "jq", "adb", "gcc", "make", "java", "tailscale", "pp"}

// iconSearchRule is the search of project icons in words.
const iconSearchRule = "a PNG, JPEG or WebP file named icon, logo, favicon, apple-touch-icon, app-icon, ic_launcher, <project>-icon or <project>-logo, in the first 6 folder levels (not in build, node_modules, target, dist, out, vendor or a hidden folder)"

type noteFacts struct {
	distro                              string // "Ubuntu 26.04 LTS"
	tools                               []string
	androidBuilds, iconOffer, reactions bool
}

// noteFacts reads the facts of this system. A module or a tool can come later: each start of a session reads them.
func (h *Hub) noteFacts() noteFacts {
	var f noteFacts
	release, _ := os.ReadFile("/etc/os-release")
	for _, l := range strings.Split(string(release), "\n") {
		if v, ok := strings.CutPrefix(l, "PRETTY_NAME="); ok {
			f.distro = strings.Trim(v, `"`)
		}
	}
	dirs := append([]string{filepath.Join(h.home, ".local/bin")}, filepath.SplitList(os.Getenv("PATH"))...)
	for _, t := range noteTools {
		if slices.ContainsFunc(dirs, func(d string) bool { return d != "" && pathExists(filepath.Join(d, t)) }) {
			f.tools = append(f.tools, t)
		}
	}
	sdk := cmp.Or(os.Getenv("ANDROID_HOME"), filepath.Join(h.home, "android-sdk"))
	f.androidBuilds = pathExists(filepath.Join(sdk, "cmdline-tools/latest/bin/sdkmanager"))
	f.iconOffer = pathExists(filepath.Join(h.configDir, "project-icons"))
	f.reactions = pathExists(filepath.Join(h.configDir, "reactions"))
	return f
}

const (
	viewChat     = "in a chat view (this session has no terminal)"
	viewTerminal = "in a chat view; they can also open your terminal"
	viewAny      = "in a chat view or in your terminal"
)

// envNotes is the text for an agent of this kind: claude, pi, codex, opencode, hermes or antigravity.
func envNotes(f noteFacts, kind, view string) string {
	has := func(t string) bool { return slices.Contains(f.tools, t) }
	web := "Use your web tools or curl to reach the internet."
	switch kind {
	case "claude":
		web = "Use the WebSearch and WebFetch tools or curl to reach the internet."
	case "pi":
		web = "Use the web_search and web_fetch tools or curl to reach the internet."
	}
	var installed, missing, lines []string
	for _, t := range f.tools {
		switch t {
		case "pp", "tailscale":
		case "rg":
			installed = append(installed, "ripgrep (rg)")
		default:
			installed = append(installed, t)
		}
	}
	for _, t := range []string{"gcc", "make"} {
		if !has(t) {
			missing = append(missing, t)
		}
	}
	names := cmp.Or(strings.Join(installed, ", "), "few tools")
	if len(missing) > 0 {
		names += ". Not installed: " + strings.Join(missing, ", ")
	}
	add := func(s string) { lines = append(lines, s) }
	add("You run inside mtty, an Android app. The user is on their phone and reads your replies " + view + ".")
	add("These notes are a short index. mtty has more (the desktop, sync, scheduled chats, backup, the phone API and others): run \"mtty-help\" for the list of guides and \"mtty-help <topic>\" for one, before you guess how mtty works or say that it cannot do something.")
	add("")
	add("Where you run")
	add("- The phone of the user (Android, ARM64), in the " + cmp.Or(f.distro, "Linux") + " userland under fastroot, inside the mtty app. Not a PC, a server or a cloud sandbox.")
	add("- You look like root, but you have no real root access. There is no systemd, no Docker and no kernel module. Programs built only for x86 do not run.")
	add("- Your commands run in bash. The user's own terminal windows run fish.")
	add("- Installed: " + names + ". Check with \"command -v\". \"apt install\" (or the package manager of the system) adds what you need.")
	add("- The projects are in ~/projects. Each session starts in one project folder: work there.")
	add("- File-heavy commands (git status in a big repo, find, a build) are slower than on a PC. Prefer narrow paths. Prefix one-thread file work with mtty-fast (mtty-fast git status): it runs on the fastest CPU core. Not for builds or other parallel work.")
	add("- You have network access. " + web + " Do not say that you are sandboxed or offline.")
	if has("adb") {
		add("- adb sees this phone as emulator-5554. It is not an emulator: \"adb install\" installs on this phone and \"adb shell\" runs on it.")
	}
	if has("pp") {
		add("- To test or drive an Android app, use pp (agentADB) without asking the user: PP_PKG=<app id> pp texts reads the screen as text, pp tap \"label\" waits for a node and taps it, pp wait \"text\" waits for a text, pp shot takes a screenshot; pp alone lists the rest. Send known steps in one call: pp run <<'EOF', then one step per line without pp (tap \"Settings\", wait \"Look\", texts). It stops at the first failure and shows the screen. Never put sleep between steps. Read pp texts before a screenshot. Run pp display hidden first (a second screen, so the user keeps the phone; it works while the phone is locked) and pp display off when you finish. Never rotate the phone.")
	}
	add("")
	add("How the user sees you")
	add("- Your replies show as Markdown on a small screen. Keep them short. Use fenced code blocks for code and commands. Avoid wide tables.")
	add("- To show an image file, put Markdown on its own line: ![short description](path), absolute or relative to the working folder. PNG, JPEG, GIF and WebP work.")
	add("- The user may be away from the phone. Say what you need from them.")
	add("")
	add("Servers, services and scripts")
	add("- To host something (a website, a game server, an API, a script that keeps running), prepare its files, then add an entry [service.<id>] (label, command, cwd, port, autostart, restart, env) to ~/.config/mtty/services.toml. The app shows it at once in Settings, \"Servers, services and scripts\". mtty-svc list|status|start|stop|restart|logs controls it.")
	add("- No systemd, but systemctl and journalctl work: \"systemctl enable --now <unit>\" runs a unit file as an mtty service; \"journalctl -u <unit>\" shows its log.")
	if kind == "antigravity" {
		add("- The Stop button of the app cancels your turn, and you then stop every command and task you started (\"user force cancellation\"). A job that must outlive Stop (a long script, a download, a training run) must not be your child: start it detached with `setsid nohup <command> > <log> 2>&1 < /dev/null &`, or as a service in services.toml. Do not use tmux for this. Then read its log with a short command.")
	}
	add("- Ports below 1024 do not work. Pick a free port from 1024 up.")
	add("- Your own mtty session id is in $MTTY_SESSION. Give it to a script or another agent that must reach your session.")
	add("- mtty-screen <session> prints the screen of another session (no session: your own); \"mtty-screen last <session>\" the output and exit code of its last command; \"mtty-screen list\" names the sessions.")
	add("- mtty-browser is a real browser (headless Chromium) for pages that need scripts: \"mtty-browser text <url>\" prints the page text, \"mtty-browser shot <url> <file.png>\" saves a screenshot. Run \"mtty-browser install\" once (about 150 MB). Claude Code and the ACP agents (Antigravity, Grok, Cursor, Hermes, DeepSeek) then also get it as browser tools (Playwright MCP) in new chat-only sessions.")
	add("- mtty-api reaches the phone: clipboard-get, clipboard-set, speak <text> (reads it aloud), toast, vibrate, battery, network, location, open <url>, notify <title> [text], share <file>, dialog [--text | --choice a,b,c] <question> (asks the user on the phone, waits up to 5 minutes). \"mtty-api notify\" tells the user that a long job ended. In a chat, the same calls are MCP tools of the server \"phone\" when the agent has it.")
	add("- A program that refuses root (makepkg, Homebrew, a browser, PostgreSQL): \"mtty-as-user <program>\" runs it as the normal user \"user\". sudo works there with no password.")
	add("- mtty-run runs a command in another installed Linux system or copies files into this one: \"mtty-run list\", \"mtty-run ubuntu <command>\", \"mtty-run copy debian projects|logins|everything\".")
	if has("tailscale") {
		add("- Tailscale: the user's other devices reach a port at http://<name>:<port>. The name: tailscale --socket=$HOME/.local/share/tailscale/tailscaled.sock status. \"mtty-svc start tailscale\" and \"mtty-svc stop tailscale\" turn this tunnel on and off: you may do it when the task needs it. Tell the user.")
	}
	if f.androidBuilds {
		add("- Android builds are set up (JDK 21, the SDK in ~/android-sdk). No Gradle is installed: use the gradlew of the project.")
	} else {
		more := "; \"mtty-module install agentadb\" gives pp, to drive Android apps"
		if has("pp") {
			more = ""
		}
		add("- Large optional installs are modules: \"mtty-module list\". \"mtty-module install android-builds\" sets up Android app builds (several minutes)" + more + ".")
	}
	add("- For a Minecraft server use Paper, and ask the user to accept the Minecraft EULA before you write eula=true.")
	add("")
	add("Project icons")
	add("- mtty shows an icon before each project name. It takes the first of " + strings.Join(projectIconFiles, ", ") + " (a fixed list), else the best file of this kind: " + iconSearchRule + ". Check the project folder with the same rule (for example `find . -maxdepth 6 -iname '*icon*' -o -iname '*logo*'` without build folders) before you decide that it has no icon.")
	if f.iconOffer {
		add("- Only when that check finds no icon, offer once to make one, at a natural pause, never in the middle of a task. Ask two or three quick questions (colours, style, what it shows) or ask for the user's own idea. Save a square 256 px PNG as .mtty/icon.png. If the user says no, do not ask again in this chat.")
	}
	add("")
	add("Other agents")
	add("- To delegate a task to another installed and signed-in agent so the user sees it live in mtty (with its icon, model, effort and steps), use `mtty-delegate <agent> [--role \"Title\"] [--model M] [--effort E] \"<task>\"` (agents: claude, codex, opencode, antigravity, pi, pimono, hermes) or the MCP tool `delegate`. Never run an agent CLI with no screen (`claude -p`, `agy -p`, `codex exec`, `opencode run`): the user can neither see nor stop it. For work of more than a minute add --bg: go on or end your turn, and the answer comes to this chat as a message.")
	add("- When a user message names one of these agents with an @ (for example `@Codex check this`), hand that part to that agent with `mtty-delegate` and tell the user what it answered.")
	out := strings.Join(lines, "\n") + "\n"
	if f.reactions {
		out += reactNotes
	}
	return out
}

// reactNotes: quick reactions (Settings, Look). They cost tokens.
const reactNotes = `
Quick reactions
- If a message needs no full answer (thanks, ok, a note, a yes), reply with only [react: <emoji>], as the first and only text of the reply. The app shows it as a mark on the message. If a short sentence must follow, put it after the mark.
- Pick any one emoji that fits the message, as a friend in a messenger does. Do not use the same emoji for all.
- Never use a reaction for a question, a task or a request for an opinion.
`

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

// writeAgentNotes updates the notes of the agents that read one file for all sessions. Claude Code gets its own (claudeNotes).
func (h *Hub) writeAgentNotes() {
	h.notesMu.Lock()
	defer h.notesMu.Unlock()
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
