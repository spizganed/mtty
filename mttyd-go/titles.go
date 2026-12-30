package main

import (
	"bytes"
	"context"
	"encoding/json"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

// The made titles: a chat of an agent that writes no title of its own, whose first message is long, gets a short one from Haiku
// through a signed-in Claude Code (no tools, no saved session). session-titles.json keeps them: chat id to title.

const (
	titleWords = 6 // a first message this short is a title already
	titleBatch = 5
	titleTries = 60 // looks for the title of the agent after a message, one each second
)

var (
	titleWait  = time.Minute
	titleKinds = []string{"codex", "pi", "pimono", "omp", "cursor", "grok", "deepseek"}

	titleEdgeRe  = regexp.MustCompile("^[\"'`*#\\s]+|[\"'`*.\\s]+$")
	titleLabelRe = regexp.MustCompile(`(?i)^title:\s*`)
)

type titleMaker struct {
	mu    sync.Mutex
	busy  bool            // one call at a time
	tried map[string]bool // a chat that failed waits for the next start of mttyd
}

// noTitles: the file no-model-titles in the config folder turns every question for a title off.
func (h *Hub) noTitles() bool { return pathExists(filepath.Join(h.configDir, "no-model-titles")) }

func needsTitle(first string) bool { return len(strings.Fields(first)) > titleWords }

func titlePrompt(first string) string {
	if r := []rune(first); len(r) > 2000 {
		first = string(r[:2000])
	}
	return "Write a title of 2 to 6 words for a chat with a coding agent that starts with the message below. Answer with the title only: no quotes, no period, no markdown.\n\n<message>\n" + first + "\n</message>"
}

// parseTitle reads the JSON answer of Claude Code. "": no usable title.
func parseTitle(out []byte) string {
	var r map[string]any
	if json.Unmarshal(out, &r) != nil || isTruthy(r["is_error"]) {
		return ""
	}
	text, _ := r["result"].(string)
	line, _, _ := strings.Cut(strings.TrimSpace(text), "\n")
	t := titleLabelRe.ReplaceAllString(titleEdgeRe.ReplaceAllString(line, ""), "")
	if utf8.RuneCountInString(t) > 80 || len(strings.Fields(t)) > 10 {
		return ""
	}
	return t
}

// titleAccount is the config folder of a Claude Code account that is signed in and not at its limit, or "".
func (h *Hub) titleAccount() string {
	for _, a := range h.loadClaudeAccounts() {
		if !a.SignedIn {
			continue
		}
		kept := h.accountLimits(a.Harness)
		at, _ := ceAsFloat(kept["at"])
		if _, full := limitReset(h.newestLimits(a.Harness, kept, int64(at)), time.Now()); !full {
			return a.Dir
		}
	}
	return ""
}

// makeTitles asks for a title for the chats of list ({id, harness, title}, the title being the first message) that have none,
// in the background. The file no-model-titles in the config folder turns it off.
func (h *Hub) makeTitles(list []Msg) {
	list = slices.DeleteFunc(slices.Clone(list), func(e Msg) bool {
		return !slices.Contains(titleKinds, e.Str("harness")) || e.Str("id") == "" || !needsTitle(e.Str("title"))
	})
	if len(list) == 0 || h.noTitles() {
		return
	}
	saved := h.savedTitles()
	t := &h.titles
	t.mu.Lock()
	defer t.mu.Unlock()
	list = slices.DeleteFunc(list, func(e Msg) bool { return isTruthy(saved[e.Str("id")]) || t.tried[e.Str("id")] })
	if t.busy || len(list) == 0 {
		return
	}
	t.busy = true
	h.spawn("chat titles", func() {
		defer func() { // also after a panic: else no title is made again
			t.mu.Lock()
			defer t.mu.Unlock()
			t.busy = false
		}()
		for _, e := range list[:min(len(list), titleBatch)] {
			dir := h.titleAccount()
			if dir == "" {
				return
			}
			id := e.Str("id")
			t.mu.Lock()
			if t.tried == nil {
				t.tried = map[string]bool{}
			}
			t.tried[id] = true
			t.mu.Unlock()
			if title := h.askTitle(dir, e.Str("title")); title != "" {
				h.saveTitle(id, title)
			}
		}
	})
}

func (h *Hub) askTitle(dir, first string) string {
	ctx, cancel := context.WithTimeout(context.Background(), titleWait)
	defer cancel()
	cmd := claudeRun(ctx, dir, h.home, "-p", titlePrompt(first), "--model", "haiku", "--output-format", "json", "--no-session-persistence",
		"--tools", "", "--disable-slash-commands", "--strict-mcp-config")
	var out bytes.Buffer
	cmd.Stdout = &out
	if apRunDone(cmd) != nil {
		return ""
	}
	return parseTitle(out.Bytes())
}

// saveTitle keeps a title and shows it on the open chat. Only the one running task of makeTitles calls it.
func (h *Hub) saveTitle(id, title string) {
	all := h.savedTitles()
	if all == nil {
		all = map[string]any{}
	}
	all[id] = title
	if err := ceWriteJSONAtomic(filepath.Join(h.cacheDir, "session-titles.json"), all); err != nil {
		h.logError("chat titles", err.Error())
		return
	}
	h.mu.RLock()
	name := ""
	for _, s := range h.sessions {
		if chatIDOf(s.JSONLFile) == id {
			name = s.Name
		}
	}
	h.mu.RUnlock()
	if ps := h.pty.get(name); ps != nil {
		h.nameChat(ps, true)
	}
}
