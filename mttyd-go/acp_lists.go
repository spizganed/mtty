package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sync/atomic"
	"time"
)

// The chats of Cursor, Grok and DeepSeek Harness from outside mtty. They keep no store that mttyd reads, so mttyd asks each
// agent (ACP session/list) and keeps the answers in acp-sessions.json.

const (
	acpListEvery = 10 * time.Minute
	// DeepSeek Harness answers initialize only after it asked the network for its models: 2 to 9 s on an idle phone, and more
	// than 30 s on a busy one. Nobody waits for the list.
	acpListWait  = 90 * time.Second
	acpListPages = 5
	acpListMax   = 1000
)

type acpListed struct {
	At       int64            `json:"at"` // ms
	Sessions []map[string]any `json:"sessions"`
}

var acpListsBusy atomic.Bool

func (h *Hub) acpLists() map[string]acpListed {
	lists := map[string]acpListed{}
	ceReadJSON(filepath.Join(h.configDir, "acp-sessions.json"), &lists)
	return lists
}

// refreshACPLists asks the agents whose list is old. It returns at once: the next look at History has the new lists.
func (h *Hub) refreshACPLists() {
	if !acpListsBusy.CompareAndSwap(false, true) {
		return
	}
	h.spawn("agent chats", func() {
		defer acpListsBusy.Store(false)
		for _, p := range acpPresets {
			old := h.acpLists()[p.Key]
			if !p.List || time.Since(time.UnixMilli(old.At)) < acpListEvery || !pathExists(filepath.Join(h.home, ".local", "bin", p.Program)) {
				continue
			}
			env := envMap()
			env["HOME"], env["PATH"] = h.home, env["PATH"]+":"+filepath.Join(h.home, ".local/share/mtty/lfm3/node/bin")
			name, args, err := acpCommand(p, env, h.home)
			var found []map[string]any
			if err == nil {
				cmd := exec.Command(name, args...)
				cmd.Dir, cmd.Env = h.home, mapToEnvSlice(env)
				found, err = acpSessionList(cmd, acpListWait)
			}
			if err != nil { // the old chats stay, and it counts as a try
				h.logError("session list of "+p.Key, err.Error())
				found = old.Sessions
			}
			now := time.Now()
			dateUndated(found, old.Sessions, now)
			lists := h.acpLists()
			lists[p.Key] = acpListed{now.UnixMilli(), found}
			if err := ceWriteJSONAtomic(filepath.Join(h.configDir, "acp-sessions.json"), lists); err != nil {
				h.logError("session list of "+p.Key, err.Error())
			}
		}
	})
}

// dateUndated gives a chat with no date the one of its first listing: the time of now would put it on top each time.
func dateUndated(list, old []map[string]any, now time.Time) {
	first := map[any]any{}
	for _, s := range old {
		first[jstr(s["sessionId"])] = s["updatedAt"]
	}
	for _, s := range list {
		if jstr(s["updatedAt"]) != "" {
			continue
		}
		if s["updatedAt"] = first[jstr(s["sessionId"])]; s["updatedAt"] == nil {
			s["updatedAt"] = now.UTC().Format(time.RFC3339)
		}
	}
}

// acpSessionList starts an agent, asks for its chats and ends it with everything that it started.
func acpSessionList(cmd *exec.Cmd, limit time.Duration) ([]map[string]any, error) {
	lines, quit := make(chan string), make(chan struct{})
	defer close(quit)
	p, err := startBridgeProc(cmd, io.Discard, func(line string) {
		select {
		case lines <- line:
		case <-quit:
		}
	}, func() {})
	if err != nil {
		return nil, err
	}
	defer p.kill()
	var all []map[string]any
	id, method := 0, ""
	ask := func(m string, params map[string]any) {
		id, method = id+1, m
		p.send(map[string]any{"jsonrpc": "2.0", "id": id, "method": m, "params": params})
	}
	late := time.NewTimer(limit)
	defer late.Stop()
	ask("initialize", map[string]any{"protocolVersion": 1, "clientCapabilities": map[string]any{}})
	for {
		var m map[string]any
		select {
		case line := <-lines:
			if json.Unmarshal([]byte(line), &m) != nil {
				continue
			}
		case <-p.exited:
			return nil, fmt.Errorf("the agent ended at %s: %s", method, p.errTail())
		case <-late.C:
			return nil, fmt.Errorf("no answer to %s in %v: %s", method, limit, p.errTail())
		}
		if m["method"] != nil {
			if m["id"] != nil { // an agent that asks something waits for the answer
				p.send(map[string]any{"jsonrpc": "2.0", "id": m["id"], "error": map[string]any{"code": -32601, "message": "unsupported"}})
			}
			continue
		}
		if m["id"] != float64(id) {
			continue
		}
		if e := mapOf(m["error"]); e != nil {
			return nil, errors.New(method + ": " + acpErrorText(e))
		}
		res := mapOf(m["result"])
		if id == 1 {
			ask("session/list", map[string]any{})
			continue
		}
		for _, x := range listOf(res["sessions"]) {
			if s := mapOf(x); s != nil && len(all) < acpListMax {
				all = append(all, map[string]any{"sessionId": s["sessionId"], "cwd": s["cwd"], "title": s["title"], "updatedAt": s["updatedAt"]})
			}
		}
		next := jstr(res["nextCursor"])
		if next == "" || id > acpListPages {
			return all, nil
		}
		ask("session/list", map[string]any{"cursor": next})
	}
}

// acpListedChats are the chats for History. One that has a transcript of the bridge comes from there.
func (h *Hub) acpListedChats() (out []historyEntry) {
	for harness, l := range h.acpLists() {
		if !acpPresetFor(harness).List {
			continue
		}
		for _, s := range l.Sessions {
			id := jstr(s["sessionId"])
			if !resumeIDRe.MatchString(id) {
				continue
			}
			if _, err := os.Stat(filepath.Join(h.chatDir(harness), id+".jsonl")); err == nil {
				continue
			}
			at, ok := parseISOMs(jstr(s["updatedAt"]))
			if !ok {
				at = l.At
			}
			title := oneLine(jstr(s["title"]), 120)
			if title == "" {
				title = "Chat from outside mtty"
			}
			out = append(out, historyEntry{id: id, harness: harness, cwd: jstr(s["cwd"]), title: title, started: float64(at), modified: float64(at)})
		}
	}
	return out
}
