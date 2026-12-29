package main

import (
	"cmp"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

// The permission modes. mtty has none of its own: each agent has its modes, with its ids and its names, and an agent without
// any gets no shield. This table is what a new chat offers. An open chat of an ACP agent shows the list that the agent sends.

type agentMode struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	// Kind is only for the icon: read, ask, edits, plan, auto, full, or "".
	Kind string `json:"kind"`
	// Start: the agent takes it only at its start, so a change starts the program of the chat again. flags are for its command.
	Start bool           `json:"-"`
	flags []string       // the command of a terminal and, before its last word, the one of the chat
	meta  map[string]any // of session/new
}

var claudeModes = []agentMode{ // claude --permission-mode
	{ID: "manual", Name: "Manual", Kind: "ask"},
	{ID: "acceptEdits", Name: "Accept edits", Kind: "edits"},
	{ID: "plan", Name: "Plan", Kind: "plan"},
	{ID: "auto", Name: "Auto", Kind: "auto"},
	{ID: "dontAsk", Name: "Don't ask", Kind: "read"},
	{ID: "bypassPermissions", Name: "Bypass permissions", Kind: "full"},
}

var agentModeTable = map[string][]agentMode{
	"codex": { // codex-acp, and the collaboration mode Plan
		{ID: "agent-full-access", Name: "Full access", Kind: "full"}, // first: its sandbox does not run in the Linux system of mtty
		{ID: "agent", Name: "Auto review", Kind: "auto"},
		{ID: "workspace-write", Name: "Workspace access", Kind: "edits"},
		{ID: "read-only", Name: "Read-only", Kind: "read"},
		{ID: "plan", Name: "Plan", Kind: "plan"},
	},
	"opencode": { // its primary agents; what they ask is in opencode.json
		{ID: "build", Name: "Build"},
		{ID: "plan", Name: "Plan", Kind: "plan"},
	},
	"antigravity": {
		{ID: "default", Name: "Default", Kind: "ask"},
		{ID: "accept-edits", Name: "Accept edits", Kind: "edits", flags: []string{"--mode", "accept-edits"}},
		{ID: "auto", Name: "Auto", Kind: "auto", flags: []string{"--mode", "auto"}},
		{ID: "plan", Name: "Plan", Kind: "plan", flags: []string{"--mode", "plan"}},
		{ID: "dangerously-skip-permissions", Name: "Skip permissions", Kind: "full", Start: true, flags: []string{"--dangerously-skip-permissions"}},
	},
	"cursor": {
		{ID: "agent", Name: "Agent"},
		{ID: "plan", Name: "Plan", Kind: "plan", flags: []string{"--mode", "plan"}},
		{ID: "ask", Name: "Ask", Kind: "read", flags: []string{"--mode", "ask"}},
		{ID: "force", Name: "Run Everything", Kind: "full", Start: true, flags: []string{"--force"}},
	},
	"grok": {
		{ID: "ask", Name: "Ask", Kind: "ask", Start: true},
		{ID: "auto", Name: "Auto", Kind: "auto", Start: true, meta: map[string]any{"autoMode": true}},
		{ID: "always-approve", Name: "Always approve", Kind: "full", Start: true, flags: []string{"--always-approve"}},
	},
	"hermes": {
		{ID: "default", Name: "Default", Kind: "ask"},
		{ID: "accept_edits", Name: "Accept Edits", Kind: "edits"},
		{ID: "dont_ask", Name: "Don't Ask", Kind: "auto"},
		{ID: "yolo", Name: "YOLO", Kind: "full", Start: true, flags: []string{"--yolo"}},
	},
	"pi": { // Oh My Pi: tools.approvalMode
		{ID: "yolo", Name: "YOLO", Kind: "full", Start: true, flags: []string{"--approval-mode", "yolo"}},
		{ID: "write", Name: "Write", Kind: "edits", Start: true, flags: []string{"--approval-mode", "write"}},
		{ID: "always-ask-cached", Name: "Always ask, cached", Kind: "ask", Start: true, flags: []string{"--approval-mode", "always-ask-cached"}},
		{ID: "always-ask", Name: "Always ask", Kind: "ask", Start: true, flags: []string{"--approval-mode", "always-ask"}},
	},
	// pi and DeepSeek Harness have none.
}

// agentModes are the modes of an agent, the one that it starts with first (Claude Code: its settings say it).
func (h *Hub) agentModes(harness string) []agentMode {
	if h.isClaude(harness) || harness == "openrouter" {
		return claudeModes
	}
	return agentModeTable[harness]
}

func modeByID(list []agentMode, id string) *agentMode {
	if i := slices.IndexFunc(list, func(m agentMode) bool { return m.ID == id }); i >= 0 {
		return &list[i]
	}
	return nil
}

// startModeOf is the mode [id] of an ACP agent when the agent takes it only at its start, else nil.
func startModeOf(key, id string) *agentMode {
	if m := modeByID(agentModeTable[key], id); m != nil && m.Start {
		return m
	}
	return nil
}

func orEmpty(l []agentMode) []agentMode {
	if l == nil {
		return []agentMode{}
	}
	return l
}

var modeIDRe = regexp.MustCompile(`^[0-9A-Za-z_.:/-]{1,100}$`)

// nativeMode is the mode of an agent for an id that a chat kept. mtty before 4.0.1 had five modes for all agents: those of
// Claude Code. Another agent gets its own of that name, or its own full access for bypassPermissions, else it starts as it does by itself.
func (h *Hub) nativeMode(harness, id string) string {
	list := h.agentModes(harness)
	switch {
	case len(list) == 0:
		return ""
	case id == "bypass":
		id = "bypassPermissions"
	}
	if id == "" || modeByID(list, id) != nil {
		return id
	}
	for _, m := range list {
		if normName(m.ID) == normName(id) || id == "bypassPermissions" && m.Kind == "full" || (id == "manual" || id == "default") && m.Kind == "ask" {
			return m.ID
		}
	}
	if id == "default" || modeByID(claudeModes, id) != nil || !modeIDRe.MatchString(id) {
		return ""
	}
	return id // a mode that only the running agent names, such as a permission profile of Codex
}

// restartInMode starts the program of a chat again in another mode, for a mode that the agent takes only at its start.
func (h *Hub) restartInMode(name, mode string) error {
	s, ok := h.chat.sessionCopy(name)
	if !ok {
		return errors.New("can't find session: " + name)
	}
	if m := h.outsideMark(&s); m != nil {
		if m.runs(h) {
			return errors.New(m.refusal())
		}
		return errors.New("Send a message first: it takes the chat over from the program that ended")
	}
	if s.Busy {
		return errors.New("Wait until the agent has finished its answer")
	}
	m := Msg{"name": name, "cwd": s.Path, "harness": s.Window, "headless": true, "guard": pathExists(s.StatusFile + ".guard"), "mode": mode}
	if ps := h.pty.get(name); ps != nil {
		ps.stream.mu.Lock()
		model, effort := ps.stream.model, ps.stream.effort
		ps.stream.mu.Unlock()
		if modelRe.MatchString(model) {
			m["model"] = model
		}
		if effortRe.MatchString(effort) {
			m["effort"] = effort
		}
	}
	if s.JSONLFile != "" && pathExists(s.JSONLFile) {
		m["resume"] = chatIDOf(s.JSONLFile)
	}
	_, err := h.startSession(m, name)
	return err
}

// ompMode is the approval mode of Oh My Pi: the one of its flag, else YOLO, its default, when its config names no other.
func ompMode(omp bool, env map[string]string) string {
	if !omp || env["MTTY_PI_APPROVAL"] != "" {
		return env["MTTY_PI_APPROVAL"]
	}
	dir := cmp.Or(env["MTTY_PI_AGENT_DIR"], filepath.Join(env["HOME"], ".config", "mtty", "omp-agent"))
	if b, _ := os.ReadFile(filepath.Join(dir, "config.yml")); strings.Contains(string(b), "approvalMode") {
		return ""
	}
	return "yolo"
}
