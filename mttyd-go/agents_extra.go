package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"time"
)

var (
	reModelName = regexp.MustCompile(`^[0-9A-Za-z_./:-]{1,100}(\[1m\])?$`)
	validEffort = map[string]bool{
		"off": true, "minimal": true, "low": true, "medium": true,
		"high": true, "xhigh": true, "max": true,
	}
	validPermMode = map[string]bool{
		"default": true, "manual": true, "acceptEdits": true, "plan": true,
		"auto": true, "bypassPermissions": true, "bypass": true,
	}
)

var defaultInstallCmds = map[string]string{
	"claude":      "npm install -g @anthropic-ai/claude-code",
	"codex":       "npm install -g @openai/codex",
	"opencode":    "curl -fsSL https://opencode.ai/install | bash",
	"pi":          "npm install -g --prefix \"$HOME/.local\" oh-my-pi",
	"pimono":      "npm install -g --prefix \"$HOME/.local\" @mariozechner/pi-coding-agent",
	"hermes":      "pip install --user hermes-agent",
	"cursor":      "curl -fsSL https://cursor.com/install | bash",
	"grok":        "npm install -g --prefix \"$HOME/.local\" @xai-org/grok-cli",
	"deepseek":    "npm install -g --prefix \"$HOME/.local\" @deepseek/dsh",
	"antigravity": "curl -fsSL https://antigravity.google/install | bash",
}

func (h *Hub) targetSession(c *Client, m Msg) string {
	if s := strings.TrimSpace(m.Str("session")); s != "" {
		return s
	}
	if s := strings.TrimSpace(m.Str("name")); s != "" {
		return s
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.attached
}

func (h *Hub) sessionByName(name string) *SessionInfo {
	if name == "" {
		return nil
	}
	h.mu.RLock()
	defer h.mu.RUnlock()
	return h.sessions[name]
}

func (h *Hub) writeControlRequest(name, reqID string, req Msg) bool {
	payload, err := json.Marshal(Msg{
		"type":       "control_request",
		"request_id": reqID,
		"request":    req,
	})
	if err != nil {
		return false
	}
	return h.pty.WriteSession(name, append(payload, '\n'))
}

func (h *Hub) writeControlResponse(name, reqID string, resp Msg) bool {
	payload, err := json.Marshal(Msg{
		"type": "control_response",
		"response": Msg{
			"subtype":    "success",
			"request_id": reqID,
			"response":   resp,
		},
	})
	if err != nil {
		return false
	}
	return h.pty.WriteSession(name, append(payload, '\n'))
}

func (h *Hub) pinsPath() string {
	return filepath.Join(h.configDir, "pins.json")
}

func (h *Hub) loadPins() []string {
	data, err := os.ReadFile(h.pinsPath())
	if err != nil {
		return []string{}
	}
	var list []string
	if err := json.Unmarshal(data, &list); err != nil || list == nil {
		return []string{}
	}
	return list
}

func (h *Hub) savePins(list []string) {
	if list == nil {
		list = []string{}
	}
	_ = ceWriteJSONAtomic(h.pinsPath(), list)
}

const maxChatModes = 300

func (h *Hub) chatModesPath() string {
	return filepath.Join(h.configDir, "chat-modes.json")
}

// chatModes is the permission mode of each chat, newest last: pairs of the conversation id and the mode, as the Rust mttyd
// writes them. An error is a file that must not be overwritten.
func (h *Hub) chatModes() (modes [][2]string, err error) {
	b, err := os.ReadFile(h.chatModesPath())
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err == nil {
		err = json.Unmarshal(b, &modes)
	}
	return modes, err
}

func (h *Hub) keptChatMode(chat string) string {
	cePrefsMu.Lock()
	defer cePrefsMu.Unlock()
	modes, _ := h.chatModes()
	for _, m := range modes {
		if m[0] == chat {
			return m[1]
		}
	}
	return ""
}

// keepChatMode remembers the mode of a chat: a resume starts with it.
func (h *Hub) keepChatMode(chat, mode string) {
	if chat == "" || mode == "" {
		return
	}
	cePrefsMu.Lock()
	defer cePrefsMu.Unlock()
	modes, err := h.chatModes()
	if err == nil {
		if slices.Contains(modes, [2]string{chat, mode}) {
			return
		}
		modes = append(slices.DeleteFunc(modes, func(m [2]string) bool { return m[0] == chat }), [2]string{chat, mode})
		err = ceWriteJSONAtomic(h.chatModesPath(), modes[max(0, len(modes)-maxChatModes):])
	}
	if err != nil {
		h.logError("chat modes", err.Error())
	}
}

func (h *Hub) agentNotesPath() string {
	return filepath.Join(h.configDir, "agent-notes.md")
}

func (h *Hub) commandsForHarness(harness string) []Msg {
	kind := harness
	if strings.HasPrefix(kind, "claude_") {
		kind = "claude"
	}
	switch kind {
	case "claude":
		return []Msg{
			{"name": "help", "description": "Show available commands"},
			{"name": "clear", "description": "Start a new conversation"},
			{"name": "compact", "description": "Summarize conversation to free context"},
			{"name": "model", "description": "Show or change the model"},
			{"name": "effort", "description": "Set thinking effort level"},
			{"name": "status", "description": "Show session status"},
		}
	case "pi", "pimono":
		out := make([]Msg, 0, len(piSlashCmds))
		for _, c := range piSlashCmds {
			out = append(out, Msg{"name": c[0], "description": c[1]})
		}
		return out
	case "antigravity", "hermes", "cursor", "grok", "deepseek", "opencode", "codex":
		out := make([]Msg, 0, len(acpSlashCmds))
		for _, c := range acpSlashCmds {
			out = append(out, Msg{"name": c[0], "description": c[1]})
		}
		return out
	default:
		return []Msg{}
	}
}

// switchAccount runs the same chat on another Claude Code account: its transcript goes to that account, and the session
// starts again there.
func (h *Hub) switchAccount(name, to string) error {
	switch {
	case to == "main":
		to = "claude"
	case !h.isClaude(to):
		to = "claude_" + slugify(to)
	}
	s, ok := h.chat.sessionCopy(name)
	if !ok {
		return errors.New("can't find session: " + name)
	}
	known := to == "claude" || to == "openrouter"
	for _, a := range h.loadClaudeAccounts() {
		known = known || a.Harness == to
	}
	if !h.isClaude(s.Window) || !known {
		return errors.New("Only Claude Code accounts can switch")
	}
	if s.Window == to {
		return nil
	}
	if !s.Headless {
		return errors.New("Only a chat-only window can switch its account")
	}
	if s.Busy {
		return errors.New("Wait until the agent has finished its answer")
	}
	m := Msg{"name": name, "cwd": s.Path, "harness": to, "headless": true}
	if id := strings.TrimSuffix(filepath.Base(s.JSONLFile), ".jsonl"); s.JSONLFile != "" && pathExists(s.JSONLFile) {
		dest := claudeTranscriptIn(h.claudeDir(to), s.Path, id)
		if err := copyTranscript(s.JSONLFile, dest); err != nil {
			return err
		}
		m["resume"] = id
	}
	h.killSession(name)
	_, err := h.newSession(m)
	return err
}

// copyTranscript copies a chat. Linked accounts share the file: then there is nothing to do.
func copyTranscript(from, to string) error {
	a, err := os.Stat(from)
	if err != nil {
		return err
	}
	if b, err := os.Stat(to); err == nil && os.SameFile(a, b) {
		return nil
	}
	data, err := os.ReadFile(from)
	if err != nil {
		return err
	}
	return writeAtomicFile(to, data, 0o600)
}

func (h *Hub) handleBridgesAgentsMsg(c *Client, t string, m Msg) bool {
	target := h.targetSession(c, m)
	switch t {
	case "models", "model-list":
		harness := strings.TrimSpace(m.Str("harness"))
		if harness == "" {
			if s := h.sessionByName(target); s != nil {
				harness = s.Window
			}
		}
		resp := h.modelsForHarness(harness)
		resp["t"] = t
		_ = c.SendJSON(resp)
		return true

	case "model":
		model := strings.TrimSpace(m.Str("model"))
		if !reModelName.MatchString(model) {
			c.SendError("bad model name")
			return true
		}
		s := h.sessionByName(target)
		if s == nil {
			c.SendError("can't find session: " + target)
			return true
		}
		if !s.Headless {
			c.SendError("Change the model in the terminal of the agent")
			return true
		}
		reqID := fmt.Sprintf("model-%d", time.Now().UnixMilli())
		if !h.writeControlRequest(target, reqID, Msg{"subtype": "set_model", "model": model}) {
			c.SendError(ceAgentGone)
		}
		return true

	case "effort":
		level := strings.TrimSpace(m.Str("level"))
		if level == "" {
			level = strings.TrimSpace(m.Str("effort"))
		}
		if !validEffort[level] {
			c.SendError("unknown effort: " + level)
			return true
		}
		s := h.sessionByName(target)
		if s == nil {
			c.SendError("can't find session: " + target)
			return true
		}
		if !s.Headless {
			c.SendError("Change the effort in the terminal of the agent")
			return true
		}
		// Claude Code takes the level as a message; the bridges take a control request.
		sent := false
		if h.isClaude(s.Window) {
			sent = h.pty.WriteSession(target, sessionInput(s, "/effort "+level, nil))
		} else {
			sent = h.writeControlRequest(target, fmt.Sprintf("effort-%d", time.Now().UnixMilli()), Msg{"subtype": "set_effort", "effort": level})
		}
		if !sent {
			c.SendError(ceAgentGone)
		}
		return true

	case "mode":
		mode := strings.TrimSpace(m.Str("mode"))
		if !validPermMode[mode] {
			c.SendError("unknown mode: " + mode)
			return true
		}
		s := h.sessionByName(target)
		if s == nil {
			c.SendError("can't find session: " + target)
			return true
		}
		if s.Headless {
			sdk := mode
			if mode == "manual" {
				sdk = "default"
			}
			reqID := fmt.Sprintf("mode-%d", time.Now().UnixMilli())
			if ps := h.pty.get(target); ps != nil {
				ps.stream.askMode(reqID, sdk)
				defer h.BroadcastSessions()
			}
			if !h.writeControlRequest(target, reqID, Msg{"subtype": "set_permission_mode", "mode": sdk}) {
				c.SendError(ceAgentGone)
				return true
			}
		}
		id, _ := chatIDOf(s.JSONLFile).(string)
		h.keepChatMode(id, mode)
		_ = c.SendJSON(Msg{"t": "mode", "session": target, "mode": mode})
		return true

	case "account":
		to := strings.TrimSpace(m.Str("to"))
		if to == "" {
			c.SendError("missing account")
			return true
		}
		if err := h.switchAccount(target, to); err != nil {
			c.SendError(err.Error())
			return true
		}
		_ = c.SendJSON(Msg{"t": "interface", "session": target, "to": to})
		h.BroadcastSessions()
		return true

	case "commands":
		harness := strings.TrimSpace(m.Str("harness"))
		if harness == "" {
			if s := h.sessionByName(target); s != nil {
				harness = s.Window
			}
		}
		_ = c.SendJSON(Msg{"t": "commands", "list": h.commandsForHarness(harness)})
		return true

	case "shell-commands":
		_ = c.SendJSON(Msg{"t": "shell-commands", "session": target, "list": []Msg{}})
		return true

	case "install":
		id := strings.TrimSpace(m.Str("id"))
		cmdStr, ok := defaultInstallCmds[id]
		if !ok {
			c.SendError("unknown agent: " + id)
			return true
		}
		h.Broadcast(Msg{"t": "agent-install", "id": id, "status": "running"})
		go func() {
			cmd := exec.Command("sh", "-c", "set -e\nexport PATH=\"$HOME/.local/bin:$PATH\"\n"+cmdStr)
			var out bytes.Buffer
			cmd.Stdout, cmd.Stderr = &out, &out
			err := apRunDone(cmd)
			status := "done"
			errStr := ""
			if err != nil {
				status = "error"
				errStr = strings.TrimSpace(ceTail(out.String(), 2000))
				if errStr == "" {
					errStr = err.Error()
				}
			}
			h.Broadcast(Msg{
				"t":      "agent-install",
				"id":     id,
				"status": status,
				"error":  errStr,
			})
		}()
		return true

	case "pins":
		_ = c.SendJSON(Msg{"t": "pins", "list": h.loadPins()})
		return true

	case "pin-toggle":
		if target == "" {
			c.SendError("missing session")
			return true
		}
		cePrefsMu.Lock()
		defer cePrefsMu.Unlock()
		pins := h.loadPins()
		found := false
		out := make([]string, 0, len(pins)+1)
		for _, p := range pins {
			if p == target {
				found = true
				continue
			}
			out = append(out, p)
		}
		if !found {
			out = append(out, target)
		}
		h.savePins(out)
		h.Broadcast(Msg{"t": "pins", "list": out})
		return true

	case "rename", "title":
		title := strings.TrimSpace(m.Str("title"))
		if title == "" {
			title = strings.TrimSpace(m.Str("name"))
		}
		if target == "" || title == "" {
			c.SendError("missing session or title")
			return true
		}
		s := h.sessionByName(target)
		if s != nil {
			h.updateSession(target, s.Gen, func(s *SessionInfo) bool {
				s.Title = title
				return true
			})
		}
		if s == nil {
			c.SendError("can't find session: " + target)
			return true
		}
		h.Broadcast(Msg{"t": "renamed", "session": target, "title": title})
		h.BroadcastSessions()
		return true

	case "permission", "approve":
		reqID := strings.TrimSpace(m.Str("id"))
		if reqID == "" {
			reqID = strings.TrimSpace(m.Str("request_id"))
		}
		behavior := strings.TrimSpace(m.Str("behavior"))
		if behavior == "" {
			if allow, ok := m.Bool("allow"); ok {
				if allow {
					behavior = "allow"
				} else {
					behavior = "deny"
				}
			} else if t == "approve" {
				behavior = "allow"
			} else {
				behavior = "deny"
			}
		}
		reqID, req := h.chat.pendingRequest(target, reqID)
		if reqID == "" {
			c.SendError("no question in this chat")
			return true
		}
		resp := Msg{"behavior": behavior}
		if msg := m.Str("message"); msg != "" {
			resp["message"] = msg
		} else if behavior != "allow" {
			resp["message"] = "The user refused this action" // Claude Code needs a reason
		}
		if ui, ok := m["updatedInput"]; ok {
			resp["updatedInput"] = ui
		} else if input, ok := req["input"]; ok && behavior == "allow" {
			resp["updatedInput"] = input
		}
		if err := h.answerRequest(target, reqID, resp); err != nil {
			c.SendError(err.Error())
		}
		return true

	case "stop", "cancel":
		s := h.sessionByName(target)
		if s == nil {
			c.SendError("can't find session: " + target)
			return true
		}
		if s.Headless {
			if !h.chat.StopTurn(target) {
				c.SendError(ceAgentGone)
			}
		} else {
			h.pty.WriteSession(target, []byte("\x1b"))
		}
		return true

	case "summarize":
		s := h.sessionByName(target)
		if s == nil {
			c.SendError("can't find session: " + target)
			return true
		}
		if s.Headless {
			h.pty.WriteSession(target, sessionInput(s, "/compact", nil))
		} else {
			h.pty.WriteSession(target, []byte("/compact\r"))
		}
		_ = c.SendJSON(Msg{"t": "summarizing", "session": target})
		return true

	case "usage", "usage-refresh":
		if t == "usage-refresh" {
			h.ceHandleUsageAll(c)
			return true
		}
		_ = c.SendJSON(Msg{
			"t":       "usage",
			"session": target,
			"usage":   h.usageOf(target),
		})
		return true

	case "scroll-end", "scrollbar", "scroll-to":
		_ = c.SendJSON(Msg{
			"t":       "scrollbar",
			"session": target,
			"mode":    false,
			"pos":     0,
			"hist":    0,
			"rows":    0,
		})
		return true

	case "capture":
		text, ok := h.pty.ScreenText(target)
		if !ok {
			c.SendError("no such session: " + target)
			return true
		}
		_ = c.SendJSON(Msg{"t": "capture", "text": strings.TrimRight(text, "\n")})
		return true

	case "agent-notes":
		if text, ok := m["text"].(string); ok {
			if err := writeAtomicFile(h.agentNotesPath(), []byte(text), 0o600); err != nil {
				c.SendError(err.Error())
				return true
			}
			_ = c.SendJSON(Msg{"t": "agent-notes", "text": text, "ok": true})
			return true
		}
		data, _ := os.ReadFile(h.agentNotesPath())
		_ = c.SendJSON(Msg{"t": "agent-notes", "text": string(data), "ok": true})
		return true
	}
	return false
}
