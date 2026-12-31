package main

import (
	"bytes"
	"cmp"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strings"
	"time"

	"github.com/spizganed/agentADB/pp"
)

var (
	slashRe    = regexp.MustCompile(`^/([\pL\pN_:-]+)(?:\s+([\s\S]*))?$`)
	resumeIDRe = regexp.MustCompile(`^[A-Za-z0-9_-]{1,100}(\.jsonl)?$`) // pi names a chat by its file
	slugRe     = regexp.MustCompile(`[^a-z0-9]+`)
	nameBadRe  = regexp.MustCompile(`[^0-9A-Za-z_-]`)
	modelRe    = regexp.MustCompile(`^[0-9A-Za-z_./:-]{1,120}(\[1m\])?$`)
	effortRe   = regexp.MustCompile(`^[a-z0-9][a-z0-9_.-]{0,31}$`)
	claudeRe   = regexp.MustCompile(`\bclaude\b`)
)

type claudeAccount struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	Harness  string `json:"harness"`
	Dir      string `json:"dir"`
	SignedIn bool   `json:"signedIn"`
}

var baseHarnesses = []string{"claude", "opencode", "openrouter", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek"}

// customHarnesses is harness.json: the own commands of the user, by harness name.
func (h *Hub) customHarnesses() map[string]string {
	var raw map[string]any
	if b, err := os.ReadFile(filepath.Join(h.configDir, "harness.json")); err != nil || json.Unmarshal(b, &raw) != nil {
		return nil
	}
	out := make(map[string]string, len(raw))
	for k, v := range raw {
		out[k], _ = v.(string)
	}
	return out
}

// harnessNames lists the harnesses in the order of the app's chips: the shell is last.
func (h *Hub) harnessNames() []string {
	names := append(make([]string, 0, len(baseHarnesses)+4), baseHarnesses...)
	var extras []string
	for k := range h.customHarnesses() {
		if k != "shell" && !slices.Contains(names, k) {
			extras = append(extras, k)
		}
	}
	sort.Strings(extras)
	names = append(names, extras...)
	for _, acc := range h.readAccounts() {
		if k := "claude_" + acc.ID; !slices.Contains(names, k) {
			names = append(names, k)
		}
	}
	return append(names, "shell")
}

// SessionsPayload is the `sessions` message.
func (h *Hub) SessionsPayload() Msg {
	h.mu.RLock()
	list := make([]SessionInfo, 0, len(h.sessions))
	for _, s := range h.sessions {
		list = append(list, *s)
	}
	h.mu.RUnlock()
	slices.SortFunc(list, func(a, b SessionInfo) int { return strings.Compare(a.Name, b.Name) })
	rows := make([]Msg, 0, len(list))
	for _, s := range list {
		kind := s.Window
		if h.isClaude(kind) {
			kind = "claude"
		} else if kind == "pimono" {
			kind = "pi"
		}
		row := Msg{
			"name": s.Name, "path": s.Path, "project": h.projectOf(s.Path), "window": s.Window, "title": s.Title,
			"busy": s.Busy, "headless": s.Headless, "ready": s.Ready, "attached": h.pty.attachedTo(s.Name), "hosted": true, "startedAt": s.StartedAt,
			"caps":  apCapsFor(kind),
			"guard": s.StatusFile != "" && pathExists(s.StatusFile+".guard"),
			"chat":  chatIDOf(s.JSONLFile), "limit": nil, "external": nil, "update": nil, "prompt": h.pty.openRequest(s.Name), "mode": nil, "modes": orEmpty(h.agentModes(s.Window)), "shells": 0, "login": nil,
		}
		if ps := h.pty.get(s.Name); s.Headless && ps != nil && ps.gen == s.Gen && s.Window != "shell" {
			ps.stream.row(row, acpPresetFor(kind).Name)
			if kind == "codex" {
				row["update"] = codexUpdate(h.home)
			}
			row["helpers"] = h.helpersOf(ps)
			if l := h.chat.limitCard(ps, time.Now()); l != nil {
				row["limit"], row["failed"] = l, false // the limit has a card of its own
			}
			if m := h.outsideMark(&s); m != nil && m.runs(h) {
				row["ready"], row["external"] = false, outsideInfo(m.PID, m.Since)
			}
		}
		rows = append(rows, row)
	}
	return Msg{"t": "sessions", "list": rows, "harness": h.harnessNames()}
}

// codexUpdate is the notice of a newer Codex, or nil. Codex looks for it itself (~/.codex/version.json) and its terminal asks; a
// chat has no terminal. A version that the user skipped in Codex gives none.
func codexUpdate(home string) any {
	v := ceReadJSONMap(filepath.Join(home, ".codex", "version.json"))
	latest := jstr(v["latest_version"])
	have := jstr(ceReadJSONMap(filepath.Join(home, ".local/lib/node_modules/@openai/codex/package.json"))["version"])
	if latest == "" || have == "" || v["dismissed_version"] == latest || !ssIsNewer(latest, have) {
		return nil
	}
	return Msg{"agent": "codex", "name": "Codex", "version": latest, "have": have}
}

func chatIDOf(jsonl string) any {
	if jsonl == "" {
		return nil
	}
	return strings.TrimSuffix(filepath.Base(jsonl), ".jsonl")
}

// projectOf is the folder after a `projects` folder in dir, when ~/projects has it. nil: none.
func (h *Hub) projectOf(dir string) any {
	parts := strings.Split(dir, "/")
	for i, p := range parts {
		if strings.EqualFold(p, "projects") {
			if i+1 < len(parts) && parts[i+1] != "" {
				if d := findDirCaseInsensitive(filepath.Join(h.home, "projects"), parts[i+1]); d != "" {
					return filepath.Base(d)
				}
			}
			break
		}
	}
	return nil
}

func (h *Hub) handleSessionMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "list":
		_ = c.SendJSON(h.SessionsPayload())
		return true

	case "agents":
		_ = c.SendJSON(Msg{"t": "agents", "list": h.apAgentList()})
		return true

	case "new":
		h.handleNewSession(c, m)
		return true

	case "kill":
		name := m.Str("session")
		if name == "" {
			name = m.Str("name")
		}
		h.killSession(name)
		_ = c.SendJSON(Msg{"t": "killed", "session": name})
		return true

	case "attach":
		name := m.Str("session")
		cols := m.Int("cols")
		rows := m.Int("rows")
		if name == "" {
			h.pty.Detach(c)
			return true
		}
		if !h.pty.Attach(c, name, cols, rows) {
			c.SendError("can't find session: " + name)
		}
		return true

	case "resize":
		h.pty.Resize(c, m.Int("cols"), m.Int("rows"))
		return true

	case "scroll-end", "scrollbar", "scroll-to":
		// Each view scrolls its own history: there is no mode and no position here, only the size.
		if t == "scroll-end" {
			h.pty.ScrollEnd(c)
		}
		name := h.targetSession(c, m)
		hist, rows := h.pty.Scrollbar(name)
		_ = c.SendJSON(Msg{"t": "scrollbar", "session": name, "mode": false, "pos": 0, "hist": hist, "rows": rows})
		return true

	case "chat-prefs":
		if on, _ := m["checkpoints"].(bool); on && h.chatPrefs()["checkpoints"] == false {
			h.checkpointsAgain()
		}
		return false // the chat part answers it

	case "rewind-chat":
		_ = c.SendJSON(h.rewindChat(m))
		return true

	case "turn-hunks", "turn-hunk":
		_ = c.SendJSON(h.turnHunksReply(t, m))
		return true

	case "screen":
		name := h.targetSession(c, m)
		styled, err := h.pty.Screen(name, m.Int("history"))
		if err != nil {
			_ = c.SendJSON(Msg{"t": "screen", "session": name, "error": err.Error()})
			return true
		}
		if styled != nil {
			_ = c.SendJSON(styled)
			return true
		}
		text, ok := h.pty.ScreenText(name)
		if !ok {
			_ = c.SendJSON(Msg{"t": "screen", "session": name, "error": "can't find session: " + name})
			return true
		}
		_ = c.SendJSON(Msg{"t": "screen", "session": name, "text": text})
		return true

	case "send":
		h.handleSend(c, m)
		return true

	case "claude-accounts":
		_ = c.SendJSON(Msg{"t": "claude-accounts", "list": h.loadClaudeAccounts()})
		return true

	case "claude-account-add":
		h.handleClaudeAccountAdd(c, m)
		return true

	case "claude-account-remove":
		h.handleClaudeAccountRemove(c, m)
		return true

	}
	return false
}

// handleSend passes a message of the user to the program of a session.
func (h *Hub) handleSend(c *Client, m Msg) {
	name := m.Str("session")
	if name == "" {
		c.mu.Lock()
		name = c.attached
		c.mu.Unlock()
	}
	reply := Msg{"session": name}
	text, queued := "", false
	send := func() (why string) {
		h.chat.userSends(name)
		queued, why = h.userMessage(name, m)
		return why
	}
	if cid := m["cid"]; isTruthy(cid) {
		reply["cid"] = cid
		id := jstr(cid)
		h.cids.again(id, func() bool { return h.queue.has(name, id, true) })
		text = h.cids.once(id, send)
		queued = queued || h.queue.has(name, id, false) // a repeated one
	} else {
		text = send()
	}
	if text == "" {
		reply["t"], reply["queued"] = "sent", queued
		_ = c.SendJSON(reply)
		return
	}
	if reply["cid"] == nil {
		h.sendErrorID(c, m["id"], text)
		return
	}
	reply["t"], reply["error"] = "send-failed", text
	_ = c.SendJSON(reply)
}

// sendMessage gives a message to the session name now, also when its agent works. It returns the error for the user, or "".
func (h *Hub) sendMessage(name string, m Msg) string { return h.sendAs(name, m, "") }

// sendAs is sendMessage with a uuid for Claude Code, which names the message in its queue.
func (h *Hub) sendAs(name string, m Msg, uuid string) string {
	if h.sessionByName(name) == nil {
		return "can't find session: " + name
	}
	if why := h.takeOver(name); why != "" {
		return why
	}
	s := h.sessionByName(name)
	if s == nil {
		return "The chat is closed."
	}
	text, noted := m.Str("text"), func() {}
	files, _ := m["files"].([]any)
	if why := goneFile(files); why != "" {
		return why
	}
	if s.Headless && s.Window != "shell" {
		if strings.TrimSpace(text) == "" && len(files) == 0 {
			return ""
		}
		if len(files) == 0 && h.trySlash(s, text) {
			return ""
		}
		defer h.checkpointBefore(s, "", text)()
		h.chat.noteSent(s, text, m["files"]) // before the write: a turn can fail at once
		h.chat.userCids.sent(name, jstr(m["cid"]), text, time.Now().UnixMilli())
		text, noted = h.withRewindNote(name, text)
	}
	if !h.sendTextAs(s, text, m["files"], uuid) {
		h.chat.userCids.cancel(name, jstr(m["cid"]))
		return "The program in this window does not read its input."
	}
	h.watchTitle(name, text)
	noted()
	return ""
}

// sendText gives a text to the program of a session: a message to a chat-only agent, a paste and a Return to an agent in a
// terminal, and the line as typed to a shell.
func (h *Hub) sendText(s *SessionInfo, text string, files any) bool {
	return h.sendTextAs(s, text, files, "")
}

func (h *Hub) sendTextAs(s *SessionInfo, text string, files any, uuid string) bool {
	ps := h.pty.get(s.Name)
	switch {
	case ps == nil || h.outsideMark(s) != nil: // nobody reads there
		return false
	case s.Window == "shell":
		return h.pty.WriteSession(s.Name, sessionInput(s, text, files))
	case !s.Headless:
		return h.pty.paste(ps, withFiles(text, files))
	}
	line, forget := h.agentInput(s, text, files)
	if uuid != "" {
		line = append([]byte(`{"uuid":"`+uuid+`",`), line[1:]...)
	}
	undo := h.pty.markSent(ps) // before the write: a fast agent can end its turn at once
	if !h.pty.WriteSession(s.Name, line) {
		undo()
		forget()
		return false
	}
	return true
}

// trySlash runs a slash command that the agent itself does not take as a message. False: it is none.
func (h *Hub) trySlash(s *SessionInfo, text string) bool {
	name, args, ok := slashOf(text)
	if !ok || !s.Headless || s.Window == "shell" {
		return false
	}
	if h.isClaude(s.Window) {
		return h.localCommand(s, name, text)
	}
	own := acpSlashCmds
	if s.Window == "pi" || s.Window == "pimono" {
		own = piSlashCmds
	}
	if !slices.ContainsFunc(own, func(c [2]string) bool { return c[0] == name }) {
		return false
	}
	return h.writeControlRequest(s.Name, fmt.Sprintf("slash-%d", time.Now().UnixMilli()), Msg{"subtype": "slash", "command": name, "args": args})
}

// slashOf splits "/name args". The name is in lower case.
func slashOf(text string) (name, args string, ok bool) {
	m := slashRe.FindStringSubmatch(strings.TrimSpace(text))
	if m == nil {
		return "", "", false
	}
	return strings.ToLower(m[1]), strings.TrimSpace(m[2]), true
}

func withFiles(text string, files any) string {
	l, _ := files.([]any)
	for _, f := range l {
		if p, ok := f.(string); ok {
			text = strings.TrimSpace(text + " @" + p)
		}
	}
	return text
}

// sessionInput is a message of the user as the program of the session reads it: keys for a terminal, a line of
// stream-json for a chat-only agent.
func sessionInput(s *SessionInfo, text string, files any) []byte {
	text = withFiles(text, files)
	if !s.Headless {
		return []byte(text + "\r")
	}
	if s.Window == "shell" {
		return []byte(text + "\n")
	}
	b, _ := encodeJSON(Msg{"type": "user", "message": Msg{"role": "user", "content": text}})
	return append(b, '\n')
}

// picInline is the most bytes of pictures in one message to Claude Code. In base64 they must fit into the input queue
// (ptyInputMax) with the text. Claude Code reads a picture over it from its file.
const picInline = 5 << 19

// agentInput is sessionInput for a chat-only program, with the pictures as image blocks: the bytes for Claude Code, the path of
// the kept copy for the bridges. forget: the message did not go in.
func (h *Hub) agentInput(s *SessionInfo, text string, files any) (line []byte, forget func()) {
	pics, rest, forget := h.keepPictures(s, text, files)
	content, room, claude := []any{}, picInline, h.isClaude(s.Window)
	for _, p := range pics {
		mime, _ := ceImageMime(filepath.Ext(p.copy))
		source := Msg{"type": "path", "path": p.copy, "media_type": mime}
		if claude {
			b, _, err := readPicture(p.copy, 0)
			if err != nil || len(b) > room || mime == "image/bmp" { // the API refuses a BMP, and each later turn with it
				rest = append(rest, p.file)
				continue
			}
			room -= len(b)
			source = Msg{"type": "base64", "media_type": mime, "data": base64.StdEncoding.EncodeToString(b)}
		}
		content = append(content, Msg{"type": "image", "source": source})
	}
	if text = withFiles(text, rest); len(content) == 0 {
		return sessionInput(s, text, nil), forget
	}
	if strings.TrimSpace(text) != "" {
		content = append(content, Msg{"type": "text", "text": text})
	}
	b, _ := encodeJSON(Msg{"type": "user", "message": Msg{"role": "user", "content": content}})
	return append(b, '\n'), forget
}

type newOpts struct {
	mode, shell, model, effort, resume, sessionID, login string
	bypass, headless                                     bool
	guard                                                string // the folders that the agent may change, "": all
}

// stripEnv names the variables that a new window must not get from the shell that started mttyd.
func stripEnv(k string) bool {
	for _, p := range []string{"SSH_", "CLAUDE", "TMUX", "MTTY_AGY_", "MTTY_ACP_", "MTTY_PI_"} {
		if strings.HasPrefix(k, p) {
			return true
		}
	}
	return k == "MTTY_STATUS" || k == "MTTY_SESSION" || k == "MTTY_TRANSCRIPT_DIR" || k == "POD_GUARD" || k == "FR_GUARD" || k == pp.AgentEnv
}

func (h *Hub) sessionEnv(name, statusFile string) []string {
	var env []string
	for _, kv := range os.Environ() {
		if k, _, _ := strings.Cut(kv, "="); !stripEnv(k) && k != "PATH" {
			env = append(env, kv)
		}
	}
	// uv and pnpm copy files: a hard link in sidepod is an absolute symlink. Root here is a sandbox.
	if os.Getuid() == 0 {
		env = append(env, "IS_SANDBOX=1")
	}
	path := strings.Join([]string{filepath.Join(h.home, ".opencode/bin"), filepath.Join(h.home, ".local/bin"), os.Getenv("PATH"), filepath.Join(h.home, ".local/share/mtty/lfm3/node/bin")}, ":")
	env = append(env, keyEnv(h.configDir, env)...)
	return append(env, "PATH="+path, "SHELL=/bin/bash", "UV_LINK_MODE=copy", "pnpm_config_package_import_method=copy",
		"MTTY_STATUS="+statusFile, "MTTY_SESSION="+name, dlgNoSubagentsEnv+"=0", "TERM=xterm-256color", "COLORTERM=truecolor")
}

// sessionBaseName is a safe name for a session: it becomes a part of file names. No leading "_": a hidden window.
func sessionBaseName(name, dir string) string {
	if name == "" {
		name = filepath.Base(dir)
	}
	name = strings.TrimLeft(nameBadRe.ReplaceAllString(name, "-"), "_")
	if len(name) > 72 {
		name = name[:72]
	}
	if strings.Trim(name, "-") == "" {
		return "home"
	}
	return name
}

// reserveSession puts a new session on the list under a free name: a second one in a folder gets a number.
func (h *Hub) reserveSession(info SessionInfo) *SessionInfo {
	s, _ := h.reserveChat(info, "", "")
	return s
}

// reserveChat is reserveSession for the saved chat id ("": a new chat). Two programs on one chat break it: when a session
// has the chat open, the answer is that session, and open is true. The session replaces gives its name and its chat away.
func (h *Hub) reserveChat(info SessionInfo, id, replaces string) (s *SessionInfo, open bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, x := range h.sessions {
		now, _ := chatIDOf(x.JSONLFile).(string)
		if id != "" && x.Name != replaces && cmp.Or(now, x.Resume) == id {
			return x, true
		}
	}
	base := info.Name
	for n := 2; info.Name != replaces && h.sessions[info.Name] != nil; n++ {
		info.Name = fmt.Sprintf("%s-%d", base, n)
	}
	h.sessGen[info.Name]++
	info.Gen = h.sessGen[info.Name]
	info.Title = info.Name
	info.StatusFile = filepath.Join(h.cacheDir, "status", info.Name+"."+info.Window+".json")
	h.sessions[info.Name] = &info
	h.open.news.Store(true)
	return &info, false
}

// freshStatus empties the status files of a window: a new session must not read the events or the chat of an old one.
func freshStatus(file string) error {
	// First what can fail: a start that fails here leaves the files to the session that still has them.
	if err := writeAtomicFile(file, []byte("{}"), 0o600); err != nil {
		return err
	}
	for _, x := range []string{"headless", "stream", "in", "err", "answered", "external", "cmds", "run", "events", "pid", "shelltype", "guard"} {
		_ = os.Remove(file + "." + x)
	}
	return nil
}

func (h *Hub) handleNewSession(c *Client, m Msg) {
	name, err := h.newSession(m)
	if err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	_ = c.SendJSON(Msg{"t": "created", "session": name})
	h.BroadcastSessions()
}

// newSession starts the session that a `new` message asks for and returns its name. The caller tells the links.
func (h *Hub) newSession(m Msg) (string, error) { return h.startSession(m, "") }

// startSession is newSession, or with replaces: another program for that session. The old one ends when the new one is
// there, and stays when the start fails.
func (h *Hub) startSession(m Msg, replaces string) (string, error) {
	o := newOpts{
		mode: m.Str("mode"), shell: m.Str("shell"), model: m.Str("model"), effort: m.Str("effort"), resume: m.Str("resume"), login: m.Str("login"),
		bypass: isTruthy(m["bypass"]), headless: isTruthy(m["headless"]),
	}
	harness := strings.TrimSpace(m.Str("harness"))
	if harness == "" {
		harness = "claude"
	}
	if !slices.Contains(h.harnessNames(), harness) || !nameOK(harness) {
		return "", fmt.Errorf("unknown agent: %s", harness)
	}
	if o.resume != "" && !resumeIDRe.MatchString(o.resume) {
		return "", errors.New("bad session id")
	}
	cwd := h.home
	if d := strings.TrimSpace(m.Str("cwd")); d != "" {
		cwd = h.resolveUserPath(d, "")
	}
	if !isDir(cwd) {
		return "", fmt.Errorf("No such folder: %s", cwd)
	}
	if o.login != "" {
		o.headless = false
	}
	if harness == "deepseek" {
		o.headless = true // it has no terminal interface
	}
	if h.isClaude(harness) {
		// `claude -p` cannot sign in: the terminal shows the sign-in of Claude Code.
		if o.headless && os.Getenv("ANTHROPIC_API_KEY") == "" && !dirSignedIn(h.claudeDir(harness)) {
			o.headless = false
		}
		h.claudeOnboard(harness, cwd)
	} else if harness != "shell" {
		h.writeAgentNotes() // a module or a tool that came since
	}
	var outside *outsideFile
	if o.resume != "" && o.login == "" {
		if x := h.outsideOf(harness, cwd, o.resume); x != nil { // a second program on the chat would break it: only follow it
			outside = &outsideFile{x.pid, x.since, x.start, o.resume, harness, cwd, map[string]any{"headless": o.headless}}
			for _, k := range []string{"mode", "bypass", "shell", "model", "effort", "guard"} {
				if v, ok := m[k]; ok {
					outside.Wanted[k] = v
				}
			}
			o.headless = true
		}
	}
	if o.headless {
		if o.sessionID = o.resume; o.sessionID == "" {
			o.sessionID = newUUID()
		}
	}
	// A message that says nothing of the guard follows the setting. Not for a shell of the user or a sign-in.
	guard, said := m["guard"]
	if !said {
		guard = h.chatPrefs()["guard"]
	}
	if isTruthy(guard) && harness != "shell" && o.login == "" {
		var err error
		if o.guard, err = guardFolders(h.home, cwd); err != nil {
			return "", err
		}
	}
	if o.headless && o.resume != "" && o.mode == "" { // the app names none: the mode of the chat stays
		o.mode = h.keptChatMode(o.resume)
		o.bypass = o.bypass || o.mode == "bypassPermissions"
	}
	o.mode = h.nativeMode(harness, o.mode)
	if o.model == "" && o.effort == "" && o.login == "" && outside == nil {
		if o.resume != "" {
			o.model, o.effort = h.resumeSettings(harness, cwd, o.resume, o.headless)
		} else if harness == "hermes" {
			o.model = h.hermesModel()
		}
	}
	command, err := outsideProgram, error(nil)
	if outside == nil {
		command, err = h.harnessCommand(harness, o)
	}
	if err != nil {
		return "", err
	}

	text := ssHead(m.Str("text"), 200_000)
	files, _ := m["files"].([]any)
	if why := goneFile(files); why != "" {
		return "", errors.New(why)
	}
	want := SessionInfo{Name: cmp.Or(replaces, sessionBaseName(strings.TrimSpace(m.Str("name")), cwd)), Path: cwd, Window: harness, Headless: o.headless, Ready: true, Resume: o.resume}
	// Only a session that comes back names itself: a second new chat in a folder must not get the time of the first.
	if want.StartedAt = time.Now().UnixMilli(); replaces != "" || m.Str("name") != "" {
		want.StartedAt = h.startOf(want.Name, cwd, harness)
	}
	if o.headless && o.resume != "" { // the chat is there before its program says so: Claude Code tells its id with the first turn
		want.JSONLFile = h.transcriptPath(harness, cwd, o.resume)
	}
	old := h.sessionByName(replaces)
	info, open := h.reserveChat(want, o.resume, replaces)
	if o.resume != "" {
		h.noteResumedChat(o.resume)
	}
	if open {
		if strings.TrimSpace(text) != "" || len(files) > 0 {
			if _, why := h.userMessage(info.Name, m); why != "" {
				return "", errors.New(why)
			}
		}
		return info.Name, nil
	}
	if replaces == "" {
		h.chat.forgetOther(info.Name, o.resume)
	}
	was := h.outsideMark(old)
	fail := func(err error) (string, error) {
		if old != nil {
			if was != nil { // it still only follows the chat
				_ = ceWriteJSONAtomic(old.StatusFile+".external", was)
			}
			h.updateSession(info.Name, info.Gen, func(s *SessionInfo) bool { *s = *old; return true })
			h.chat.OnSessionCreated(old)
			if h.pty.get(old.Name) == nil { // it ended meanwhile
				h.killSession(old.Name)
			}
			return "", err
		}
		h.dropSession(info.Name, info.Gen)
		h.chat.OnSessionKilled(info.Name)
		return "", err
	}
	if harness == "pi" || harness == "pimono" {
		if err := h.freshPi(harness, info.StatusFile, o.resume); err != nil {
			return fail(err)
		}
	}
	if err := freshStatus(info.StatusFile); err != nil {
		return fail(err)
	}
	if outside != nil {
		if strings.TrimSpace(text) != "" || len(files) > 0 {
			return fail(errors.New(outside.refusal()))
		}
		if err := ceWriteJSONAtomic(info.StatusFile+".external", outside); err != nil {
			return fail(err)
		}
	}
	if o.guard != "" { // a helper of this chat gets the same guard (startBackgroundDelegate)
		if err := writeAtomicFile(info.StatusFile+".guard", []byte(o.guard), 0o600); err != nil {
			return fail(err)
		}
	}
	cmd := exec.Command("/bin/sh", "-c", command)
	cmd.Dir = cwd
	cmd.Env = h.sessionEnv(info.Name, info.StatusFile)
	if info.Window != "shell" {
		cmd.Env = append(cmd.Env, pp.AgentEnv+"="+info.Window) // the adb of an agent is guarded, the one of the user is not
	}

	// Before the start: a program that ends at once finds its watchers there and ends them.
	h.chat.OnSessionCreated(info)
	h.chat.StartStatusWatcher(info)

	slash := "" // a slash command that is no message
	if _, _, ok := slashOf(text); ok && o.headless && len(files) == 0 {
		text, slash = "", text
	}
	forget := func() {}
	switch {
	case strings.TrimSpace(text) == "" && len(files) == 0:
		text = ""
	case o.headless:
		var line []byte
		line, forget = h.agentInput(info, text, files)
		text = string(line)
	default:
		text = withFiles(text, files)
	}
	if o.headless {
		if text != "" && harness != "shell" {
			chat := o.resume
			if h.isClaude(harness) {
				chat = o.sessionID
			}
			defer h.checkpointBefore(info, chat, m.Str("text"))()
			h.chat.noteSent(info, m.Str("text"), m["files"])
		}
		err = h.pty.StartHeadless(info, cmd, text)
	} else {
		err = h.pty.StartPTY(info, cmd, m.Int("cols"), m.Int("rows"), text)
	}
	if err != nil {
		forget()
		return fail(err)
	}
	if o.headless && text != "" {
		h.watchTitle(info.Name, m.Str("text"))
	}
	if slash != "" {
		if why := h.sendMessage(info.Name, Msg{"text": slash}); why != "" {
			h.logError("first message", why)
		}
	}
	if ps := h.pty.get(info.Name); o.resume != "" && ps != nil {
		h.spawn("chat title", func() { h.nameChat(ps, true) })
	}
	return info.Name, nil
}

// guardFolders gives the folders that a guarded agent may change, for POD_GUARD of sidepod: the git top folder of cwd (else
// cwd), and the .git folder outside it that a worktree writes to. The home as a whole is no project: a chat there may change
// none of its folders. sidepod compares real paths. It stops accidents; it is no security boundary.
func guardFolders(home, cwd string) (string, error) {
	home, cwd = pgRealPath(home), pgRealPath(cwd)
	inside := func(p, dir string) bool { return p == dir || strings.HasPrefix(p, strings.TrimSuffix(dir, "/")+"/") }
	top := cwd
	for d := cwd; ; d = filepath.Dir(d) {
		if pathExists(filepath.Join(d, ".git")) {
			if !inside(home, d) {
				top = d
			}
			break
		}
		if d == filepath.Dir(d) {
			break
		}
	}
	if inside(home, top) {
		return "/tmp", nil // free anyway: the list must not be empty
	}
	dirs := []string{top}
	// A worktree: .git is a file that names its folder in the main .git, and "commondir" there leads to the main one.
	if b, err := os.ReadFile(filepath.Join(top, ".git")); err == nil {
		if git, ok := strings.CutPrefix(string(b), "gitdir:"); ok {
			from := func(dir, p string) string {
				if p = strings.TrimSpace(p); filepath.IsAbs(p) {
					return p
				}
				return filepath.Join(dir, p)
			}
			common := from(top, git)
			if b, err := os.ReadFile(filepath.Join(common, "commondir")); err == nil {
				common = from(common, string(b))
			}
			if common = pgRealPath(common); !inside(home, common) && !inside(common, top) {
				dirs = append(dirs, common)
			}
		}
	}
	for _, d := range dirs {
		if strings.Contains(d, ":") {
			return "", fmt.Errorf("A folder with a colon in its name cannot be guarded: %s", d)
		}
	}
	return strings.Join(dirs, ":"), nil
}

// guarded is the command of an agent with its guard. Only the agent gets it: the shell of the user after it has none.
func guarded(cmd, guard string) string {
	if guard == "" {
		return cmd
	}
	return "export POD_GUARD=" + shellQuote(guard) + "; " + cmd + "; unset POD_GUARD"
}

// chatPrefs is chat-prefs.json: checkpoints (on, unless false), stepLimit and guard.
func (h *Hub) chatPrefs() map[string]any {
	return ceReadJSONMap(filepath.Join(h.configDir, "chat-prefs.json"))
}

func nameOK(s string) bool { return safeSessionName(s) && !strings.HasPrefix(s, ".") }

func newUUID() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = b[6]&0x0f | 0x40
	b[8] = b[8]&0x3f | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[:4], b[4:6], b[6:8], b[8:10], b[10:])
}

// isClaude is true for Claude Code under any harness name: the main one, an account, OpenRouter, an own command.
func (h *Hub) isClaude(harness string) bool {
	if own := h.customHarnesses()[harness]; own != "" {
		return claudeRe.MatchString(own)
	}
	return harness == "claude" || harness == "openrouter" || strings.HasPrefix(harness, "claude_")
}

// claudeDir is the config folder of a Claude Code harness.
func (h *Hub) claudeDir(harness string) string {
	if harness == "openrouter" {
		return filepath.Join(h.home, ".claude-or")
	}
	if id, ok := strings.CutPrefix(harness, "claude_"); ok {
		for _, a := range h.readAccounts() {
			if a.ID == id {
				return h.accountDir(a)
			}
		}
		return filepath.Join(h.home, ".claude-"+id)
	}
	return filepath.Join(h.home, ".claude")
}

// transcriptPath is the chat file that a chat-only program of this harness writes.
func (h *Hub) transcriptPath(harness, cwd, id string) string {
	if h.isClaude(harness) {
		return claudeTranscriptIn(h.claudeDir(harness), cwd, id)
	}
	return filepath.Join(h.chatDir(harness), id+".jsonl")
}

func (h *Hub) chatDir(harness string) string {
	if harness == "pi" || harness == "pimono" {
		return filepath.Join(h.home, ".local/share/mtty/pi-chat")
	}
	return filepath.Join(h.home, ".local/share/mtty", cmp.Or(bridgeChatDirs[harness], harness+"-chat"))
}

// claudeOnboard answers the first-start questions of Claude Code (theme, trust in the folder): a message sent into those
// screens is lost. A file that does not parse stays as it is.
func (h *Hub) claudeOnboard(harness, cwd string) {
	dir := h.claudeDir(harness)
	file := filepath.Join(dir, ".claude.json")
	if harness == "claude" {
		file = filepath.Join(h.home, ".claude.json")
	}
	theme := func(o map[string]any) {
		if s, _ := o["theme"].(string); s == "" {
			o["theme"] = "dark"
		}
	}
	err := h.editJSON(file, func(o map[string]any) error {
		if dirSignedIn(dir) {
			o["hasCompletedOnboarding"] = true
		}
		theme(o)
		projects, _ := o["projects"].(map[string]any)
		if projects == nil {
			projects = map[string]any{}
		}
		project, _ := projects[cwd].(map[string]any)
		if project == nil {
			project = map[string]any{}
		}
		project["hasTrustDialogAccepted"] = true
		projects[cwd] = project
		o["projects"] = projects
		return nil
	})
	if err == nil {
		err = h.editJSON(filepath.Join(dir, "settings.json"), func(o map[string]any) error { theme(o); return nil })
	}
	if err != nil {
		h.logError("claude onboarding", err.Error())
	}
}

// harnessCommand is the shell command of a window. Every value from a message is checked or quoted here.
func (h *Hub) harnessCommand(harness string, o newOpts) (string, error) {
	switch {
	case o.mode != "" && (!modeIDRe.MatchString(o.mode) || h.isClaude(harness) && modeByID(claudeModes, o.mode) == nil):
		return "", fmt.Errorf("unknown permission mode: %s", o.mode)
	case o.model != "" && !modelRe.MatchString(o.model):
		return "", errors.New("bad model name")
	case o.effort != "" && !effortRe.MatchString(o.effort):
		return "", fmt.Errorf("unknown effort: %s", o.effort)
	}
	userShell := h.userShell(o.shell)
	if o.login != "" {
		return o.login + "; echo; " + userShell, nil
	}
	own := h.customHarnesses()[harness]
	if harness == "shell" {
		if own != "" {
			return own, nil
		}
		return userShell, nil
	}
	exe, err := os.Executable()
	if err != nil {
		exe = "mttyd"
	}
	var cmd string
	switch {
	case h.isClaude(harness):
		cmd, err = h.claudeCommand(harness, own, exe, o)
	case own != "":
		if o.resume != "" {
			return "", errors.New("This agent cannot reopen a chat yet")
		}
		if o.headless {
			return "", errors.New("This agent has no chat-only mode")
		}
		cmd = own
	case o.headless:
		cmd = h.bridgeCommand(harness, exe, o)
	default:
		cmd, err = h.terminalCommand(harness, o)
	}
	if err != nil {
		return "", err
	}
	cmd = guarded(h.accountShell(harness, cmd), o.guard)
	if o.headless {
		return cmd, nil
	}
	// When the agent ends, the window becomes the shell of the user.
	return cmd + "; unset " + pp.AgentEnv + "; " + userShell, nil
}

// userShell runs the shell of the user: fish, or bash when fish is not there, with the hooks of mtty.
func (h *Hub) userShell(want string) string {
	dir := filepath.Join(h.mttydDir, "shell")
	bash, fish := "exec bash", "exec fish"
	if f := filepath.Join(dir, "bashrc"); pathExists(f) {
		bash += " --rcfile " + shellQuote(f)
	}
	if f := filepath.Join(dir, "integration.fish"); pathExists(f) {
		fish += " -C " + shellQuote("source "+shellQuote(f))
	}
	if want == "bash" {
		return bash
	}
	return "if command -v fish >/dev/null 2>&1; then " + fish + "; elif command -v bash >/dev/null 2>&1; then " + bash + "; else exec sh; fi"
}

func (h *Hub) claudeCommand(harness, own, exe string, o newOpts) (string, error) {
	base := own
	if base == "" {
		base = "claude"
		if harness != "claude" {
			base = "CLAUDE_CONFIG_DIR=" + shellQuote(h.claudeDir(harness)) + " claude"
		}
	}
	settings, err := h.claudeSettings(exe, o.headless)
	if err != nil {
		return "", err
	}
	cmd := base + " --settings " + shellQuote(settings)
	if notes := h.claudeNotes(o.headless); notes != "" {
		cmd += " --append-system-prompt-file " + shellQuote(notes)
	}
	if mcp := h.claudeMCP(); mcp != "" {
		cmd += " --mcp-config " + shellQuote(mcp)
	}
	if o.mode != "" {
		cmd += " --permission-mode " + o.mode
	}
	if o.bypass {
		cmd += " --allow-dangerously-skip-permissions"
	}
	if o.model != "" {
		cmd += " --model " + shellQuote(o.model)
	}
	if o.effort != "" {
		cmd += " --effort " + o.effort
	}
	if o.resume != "" {
		cmd += " --resume " + o.resume
	}
	if !o.headless {
		return cmd, nil
	}
	if o.resume == "" {
		cmd += " --session-id " + o.sessionID
	} else {
		// Else a resume plays a failed turn again before the message of the user.
		cmd = "CLAUDE_CODE_RESUME_REASON=user_resume " + cmd
	}
	return "CLAUDE_CODE_ENTRYPOINT=mtty " + cmd +
		" -p --input-format stream-json --output-format stream-json --verbose --include-partial-messages --permission-prompt-tool stdio", nil
}

// claudeSettings writes the settings of a Claude Code window: the Stop hook brings the done alert, the status line gives
// mttyd the chat and the plan limits.
func (h *Hub) claudeSettings(exe string, headless bool) (string, error) {
	hook := func(command string) []Msg { return []Msg{{"type": "command", "command": command}} }
	s := Msg{
		// No update of itself (200 MB) and no telemetry in the background of a phone.
		"env": Msg{"DISABLE_AUTOUPDATER": "1", "DISABLE_TELEMETRY": "1", "DISABLE_ERROR_REPORTING": "1", "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1"},
		"hooks": Msg{
			"SessionStart": []Msg{{"hooks": hook(`[ -n "$CLAUDE_ENV_FILE" ] && echo 'unset MTTY_STATUS MTTY_TRANSCRIPT_DIR' >> "$CLAUDE_ENV_FILE"; true`)}},
			"PreToolUse":   []Msg{{"matcher": "Bash", "hooks": []Msg{{"type": "command", "command": shellQuote(exe) + " helper-guard", "timeout": 5}}}},
			"Stop":         []Msg{{"hooks": hook(`echo '{"hook_event_name":"Stop"}' >> "$MTTY_STATUS.events"`)}},
		},
	}
	s["permissions"] = Msg{"allow": []string{"mcp__mtty__plan"}} // it only draws a card: no question
	name := "claude-settings-headless.json"
	if !headless {
		name = "claude-settings.json"
		line := `cat > "$MTTY_STATUS"`
		var mine struct {
			StatusLine struct{ Command string }
		}
		if b, err := os.ReadFile(filepath.Join(h.home, ".claude", "settings.json")); err == nil && json.Unmarshal(b, &mine) == nil && mine.StatusLine.Command != "" {
			line = `tee "$MTTY_STATUS" | ` + mine.StatusLine.Command
		}
		s["statusLine"] = Msg{"type": "command", "command": line}
	}
	b, err := encodeJSON(s)
	if err != nil {
		return "", err
	}
	file := filepath.Join(h.configDir, name)
	return file, writeAtomicFile(file, b, 0o600)
}

func (h *Hub) mcpServers() Msg {
	servers := Msg{"mtty": Msg{"command": "mtty-api", "args": []string{"mcp"}}}
	if !toolsOff(h.configDir)["browser"] && pathExists(filepath.Join(h.home, ".local/share/mtty/browser/node_modules/@playwright/mcp/cli.js")) {
		servers["browser"] = Msg{"command": "mtty-browser", "args": []string{"mcp"}}
	}
	return servers
}

// writeMCP writes an MCP file for agents. "": it could not be written, and the agent starts without the tools.
func (h *Hub) writeMCP(name string, servers Msg) string {
	b, err := encodeJSON(Msg{"mcpServers": servers})
	file := filepath.Join(h.configDir, name)
	if err == nil {
		err = writeAtomicFile(file, b, 0o600)
	}
	if err != nil {
		h.logError(name, err.Error())
		return ""
	}
	return file
}

// claudeMCP gives Claude Code the server mtty over HTTP: no process for each chat. The file holds the token.
func (h *Hub) claudeMCP() string {
	servers := h.mcpServers()
	mtty := h.httpMCP()
	mtty["timeout"] = 620_000 // ms. Its default of 60 s for an HTTP server ends a question, a key card or a delegate, and then the chat never learns the id of the delegate
	servers["mtty"] = mtty
	return h.writeMCP("tools-mcp-claude.json", servers)
}

// agentScript is the start script of an agent in the config folder, else its program.
func (h *Hub) agentScript(harness string) string {
	name := map[string]string{"pi": "omp", "antigravity": "agy"}[harness]
	if name == "" {
		name = harness
	}
	if f := filepath.Join(h.configDir, name+".sh"); pathExists(f) {
		return "sh " + shellQuote(f)
	}
	return ssToolBin(harness)
}

// terminalCommand is the command of an agent that is not Claude Code in a terminal.
func (h *Hub) terminalCommand(harness string, o newOpts) (string, error) {
	cmd := h.agentScript(harness)
	add := func(flag, v string) {
		if v != "" {
			cmd += " " + flag + " " + shellQuote(v)
		}
	}
	if m := modeByID(h.agentModes(harness), o.mode); m != nil && len(m.flags) > 0 {
		cmd += " " + strings.Join(m.flags, " ")
	}
	switch harness {
	case "codex":
		if o.mode == "agent-full-access" {
			cmd = "MTTY_CODEX_APPROVAL=never " + cmd
		}
		if o.resume != "" {
			cmd += " resume"
		}
		if o.effort != "" {
			cmd += ` -c 'model_reasoning_effort="` + o.effort + `"'`
		}
		add("-m", o.model)
		if o.resume != "" {
			cmd += " " + o.resume
		}
	case "opencode":
		add("--model", o.model)
		add("--session", o.resume)
	case "pi", "pimono":
		if harness == "pi" {
			cmd += " --allow-home"
		}
		add("--model", o.model)
		add("--thinking", o.effort)
		cmd += ` --session-dir "$MTTY_STATUS.pi"`
		if o.resume != "" {
			cmd += " -c"
		}
	case "antigravity":
		add("--conversation", o.resume)
		add("--model", o.model)
		add("--effort", o.effort)
		if o.resume != "" {
			cmd = "MTTY_AGY_TRUST=1 " + cmd
		}
	case "hermes":
		if o.resume != "" { // it keeps the model of the chat, and refuses -m
			return cmd + " chat -r " + o.resume, nil
		}
		// The ACP list names a model "<provider>:<model>".
		if provider, model, ok := strings.Cut(o.model, ":"); ok && provider != "" {
			cmd += " chat"
			add("-m", model)
			add("--provider", provider)
		} else {
			add("-m", o.model)
		}
	default:
		if o.resume != "" {
			return "", errors.New("This agent reopens a chat only in chat-only mode")
		}
	}
	return cmd, nil
}

// bridgeCommand runs an agent in chat only: the bridge speaks stream-json as `claude -p` does.
func (h *Hub) bridgeCommand(harness, exe string, o newOpts) string {
	env := func(k, v string) string {
		if v == "" {
			return ""
		}
		return k + "=" + shellQuote(v) + " "
	}
	cmd := env("MTTY_TRANSCRIPT_DIR", h.chatDir(harness))
	if harness == "pi" || harness == "pimono" {
		if o.resume != "" {
			cmd += "MTTY_PI_CONTINUE=1 "
		}
		script := map[string]string{"pi": "omp.sh", "pimono": "pimono.sh"}[harness]
		return cmd + env("MTTY_PI_SCRIPT", filepath.Join(h.configDir, script)) + `MTTY_PI_SESSIONS="$MTTY_STATUS.pi" ` +
			env("MTTY_PI_MODEL", o.model) + env("MTTY_PI_THINKING", o.effort) + env("MTTY_PI_APPROVAL", o.mode) + shellQuote(exe) + " pi-bridge"
	}
	return cmd + env("MTTY_ACP_AGENT", harness) + env("MTTY_AGY_MODELS", filepath.Join(h.cacheDir, acpPresetFor(harness).Slug+"-models.json")) +
		env("MTTY_AGY_MODEL", o.model) + env("MTTY_AGY_MODE", o.mode) + env("MTTY_AGY_EFFORT", o.effort) + env("MTTY_AGY_RESUME", o.resume) +
		env("MTTY_AGY_MCP", h.writeMCP("tools-mcp.json", h.mcpServers())) + shellQuote(exe) + " acp-bridge"
}

// killSession ends a session and tells the links. The list has no such row from here on, before the program is gone.
func (h *Hub) killSession(name string) {
	if name == "" {
		return
	}
	h.forgetOpen(name)
	if ps := h.pty.get(name); ps != nil {
		h.chat.outside.closed("", ps.cmd.Process.Pid)
	}
	h.pty.Kill(name)
	h.queue.drop(name)
	_ = h.chat.keep(func(st *stateMaps) { st.dropSessions(func(s string) bool { return s == name }) })
	h.chat.userCids.forget(name)
	h.mu.Lock()
	delete(h.sessions, name)
	h.open.news.Store(true)
	h.mu.Unlock()
	h.chat.OnSessionKilled(name)
	h.BroadcastSessions()
}

func (h *Hub) claudeAccountsPath() string {
	return filepath.Join(h.configDir, "claude-accounts.json")
}

func slugify(name string) string {
	s := strings.ToLower(strings.TrimSpace(name))
	s = slugRe.ReplaceAllString(s, "-")
	return strings.Trim(s, "-")
}

// dirSignedIn looks for the login file or a key in the settings. It reads no login.
func dirSignedIn(dir string) bool {
	var set struct {
		Env map[string]any `json:"env"`
	}
	if data, err := os.ReadFile(filepath.Join(dir, "settings.json")); err == nil && json.Unmarshal(data, &set) == nil {
		if isTruthy(set.Env["ANTHROPIC_AUTH_TOKEN"]) || isTruthy(set.Env["ANTHROPIC_API_KEY"]) {
			return true
		}
	}
	return pathExists(filepath.Join(dir, ".credentials.json"))
}

type accountEntry struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	Dir  string `json:"dir"`
}

// readAccounts reads the extra accounts: {"accounts": [...]}, or the bare list of an early Go build.
func (h *Hub) readAccounts() []accountEntry {
	data, err := os.ReadFile(h.claudeAccountsPath())
	if err != nil {
		return nil
	}
	list, _ := parseAccounts(data)
	return list
}

func parseAccounts(data []byte) ([]accountEntry, error) {
	var file struct {
		Accounts []accountEntry `json:"accounts"`
	}
	var err error
	if bytes.HasPrefix(bytes.TrimSpace(data), []byte("[")) {
		err = json.Unmarshal(data, &file.Accounts)
	} else {
		err = json.Unmarshal(data, &file)
	}
	return slices.DeleteFunc(file.Accounts, func(a accountEntry) bool { return a.ID == "main" || !safeID(a.ID) }), err
}

// accountDir is the config folder of an account. The file holds "$HOME/.claude-<id>".
func (h *Hub) accountDir(a accountEntry) string {
	switch d := a.Dir; {
	case d == "":
		return filepath.Join(h.home, ".claude-"+a.ID)
	case strings.HasPrefix(d, "$HOME"):
		return filepath.Join(h.home, strings.TrimPrefix(d, "$HOME"))
	case strings.HasPrefix(d, "~"):
		return filepath.Join(h.home, d[1:])
	default:
		return filepath.Clean(d)
	}
}

func (h *Hub) loadClaudeAccounts() []claudeAccount {
	mainDir := filepath.Join(h.home, ".claude")
	out := []claudeAccount{{ID: "main", Name: "Main", Harness: "claude", Dir: mainDir, SignedIn: dirSignedIn(mainDir)}}
	for _, a := range h.readAccounts() {
		dir := h.accountDir(a)
		out = append(out, claudeAccount{ID: a.ID, Name: a.Name, Harness: "claude_" + a.ID, Dir: dir, SignedIn: dirSignedIn(dir)})
	}
	return out
}

// editAccounts changes the accounts file. One that does not parse is an error and stays.
func (h *Hub) editAccounts(fn func([]accountEntry) ([]accountEntry, error)) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	doc := map[string]any{}
	var list []accountEntry
	data, err := os.ReadFile(h.claudeAccountsPath())
	if err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	if len(bytes.TrimSpace(data)) > 0 {
		if list, err = parseAccounts(data); err != nil {
			return fmt.Errorf("%s: %w", h.claudeAccountsPath(), err)
		}
		_ = json.Unmarshal(data, &doc) // the other keys of the file stay
	}
	if list, err = fn(list); err != nil {
		return err
	}
	if doc == nil {
		doc = map[string]any{}
	}
	doc["accounts"] = append([]accountEntry{}, list...)
	b, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return err
	}
	return writeAtomicFile(h.claudeAccountsPath(), append(b, '\n'), 0o600)
}

func (h *Hub) handleClaudeAccountAdd(c *Client, m Msg) {
	name := ssHead(strings.TrimSpace(m.Str("name")), 30)
	id := slugify(name)
	if len(id) > 20 {
		id = strings.Trim(id[:20], "-")
	}
	if id == "" {
		c.SendError("Give the account a name with letters or digits")
		return
	}
	err := h.editAccounts(func(list []accountEntry) ([]accountEntry, error) {
		// go and or are the folders of the OpenCode Go and OpenRouter variants.
		taken := id == "main" || id == "go" || id == "or"
		for _, a := range list {
			taken = taken || a.ID == id || strings.EqualFold(a.Name, name)
		}
		if taken {
			return nil, errors.New("An account has that name already")
		}
		return append(list, accountEntry{ID: id, Name: name, Dir: "$HOME/.claude-" + id}), nil
	})
	if err == nil {
		err = h.shareClaudeConfig(filepath.Join(h.home, ".claude-"+id))
	}
	if err != nil {
		c.SendError(err.Error())
		return
	}
	h.Broadcast(Msg{"t": "claude-accounts", "list": h.loadClaudeAccounts()})
	h.BroadcastSessions()
}

// shareClaudeConfig makes the folder of an account and links the instructions of the main one into it.
func (h *Hub) shareClaudeConfig(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	for _, n := range []string{"CLAUDE.md", "skills", "commands", "agents"} {
		from, to := filepath.Join(h.home, ".claude", n), filepath.Join(dir, n)
		if _, err := os.Lstat(to); err == nil || !pathExists(from) {
			continue // the user's own, or nothing to link
		}
		if err := os.Symlink(from, to); err != nil {
			return err
		}
	}
	return nil
}

func (h *Hub) handleClaudeAccountRemove(c *Client, m Msg) {
	id := strings.TrimSpace(m.Str("id"))
	var gone *accountEntry
	err := h.editAccounts(func(list []accountEntry) ([]accountEntry, error) {
		i := slices.IndexFunc(list, func(a accountEntry) bool { return a.ID == id })
		if i < 0 {
			return nil, errors.New("No such account")
		}
		h.mu.RLock()
		defer h.mu.RUnlock()
		for _, s := range h.sessions {
			if s.Window == "claude_"+id {
				return nil, errors.New("Close the chats of this account first")
			}
		}
		gone = &accountEntry{ID: list[i].ID, Dir: list[i].Dir}
		return slices.Delete(list, i, i+1), nil
	})
	if err != nil {
		c.SendError(err.Error())
		return
	}
	// Only a folder made for an account goes: the file is the user's, and its path can be any folder.
	if dir := h.accountDir(*gone); filepath.Dir(dir) == filepath.Clean(h.home) && strings.HasPrefix(filepath.Base(dir), ".claude-") {
		if err := os.RemoveAll(dir); err != nil {
			h.logError("claude account "+id, err.Error())
		}
	}
	h.Broadcast(Msg{"t": "claude-accounts", "list": h.loadClaudeAccounts()})
	h.BroadcastSessions()
}

func (h *Hub) schedulesPath() string {
	return filepath.Join(h.configDir, "schedules.json")
}

// editJSON changes a JSON object that the user edits too: a file that does not parse is an error and stays, a link stays
// a link, and an unchanged object is not written.
func (h *Hub) editJSON(path string, fn func(map[string]any) error) error {
	return h.editJSONs([]string{path}, func(_ int, doc map[string]any) error { return fn(doc) })
}

// editJSONs is editJSON for several files: it writes none until every one has read and changed well.
func (h *Hub) editJSONs(paths []string, fn func(int, map[string]any) error) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	var writes []func() error
	for i, path := range paths {
		write, err := changeJSON(path, func(doc map[string]any) error { return fn(i, doc) })
		if err != nil {
			return err
		}
		if write != nil {
			writes = append(writes, write)
		}
	}
	for _, write := range writes {
		if err := write(); err != nil {
			return err
		}
	}
	return nil
}

// changeJSON reads and changes one file of editJSONs. write stores the result, nil: there is nothing to store.
func changeJSON(path string, fn func(map[string]any) error) (write func() error, err error) {
	perm := os.FileMode(0o600)
	obj := map[string]any{}
	data, err := os.ReadFile(path)
	switch {
	case err == nil:
		if real, err := filepath.EvalSymlinks(path); err == nil {
			path = real
		}
		if st, err := os.Stat(path); err == nil {
			perm = st.Mode().Perm()
		}
		if len(bytes.TrimSpace(data)) > 0 {
			d := json.NewDecoder(bytes.NewReader(data))
			d.UseNumber() // a large number keeps its digits
			if err := d.Decode(&obj); err != nil || obj == nil {
				return nil, fmt.Errorf("%s: not a JSON object", path)
			}
		}
	case errors.Is(err, fs.ErrNotExist):
		if _, err := os.Lstat(path); err == nil {
			return nil, fmt.Errorf("%s: a link to a missing file", path)
		}
	default:
		return nil, err
	}
	before, _ := json.Marshal(obj)
	if err := fn(obj); err != nil {
		return nil, err
	}
	if after, err := json.Marshal(obj); err != nil || bytes.Equal(before, after) {
		return nil, err
	}
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	e.SetIndent("", "  ")
	if err := e.Encode(obj); err != nil {
		return nil, err
	}
	return func() error { return writeAtomicFile(path, b.Bytes(), perm) }, nil
}
