package main

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"slices"
	"sync"
	"sync/atomic"
	"time"
)

// The open sessions, kept in a file. Android ends the PTY host when it ends the whole app, and the agents stop with it. The
// next start opens each session again in its folder, with its chat.

const (
	openLook = 2 * time.Second
	openFull = 30 * time.Second // with no news: a look reads a few files for each session
)

type openState struct {
	news  atomic.Bool // the sessions changed since the last look
	mu    sync.Mutex
	ready bool           // the saved sessions are open again: before that, an empty list must not clear the file
	last  string         // what the file holds
	epoch int            // counts the closed sessions: a list from before one is stale
	saved int            // how many sessions the file holds
	fewer bool           // the last look found fewer sessions than the file holds
	died  bool           // the PTY host ended with its sessions
	lost  map[string]int // those that still have to leave the list: name -> generation
}

type openFile struct {
	At        int64            `json:"at"`
	Sessions  []map[string]any `json:"sessions"`
	Restoring bool             `json:"restoring"`
}

func (h *Hub) openSessionsFile() string { return filepath.Join(h.configDir, "open-sessions.json") }

func (h *Hub) readOpen() (f openFile) {
	b, err := os.ReadFile(h.openSessionsFile())
	if err != nil || json.Unmarshal(b, &f) != nil {
		return openFile{}
	}
	f.Sessions = slices.DeleteFunc(f.Sessions, func(e map[string]any) bool {
		return !nameOK(jstr(e["name"])) || jstr(e["cwd"]) == "" || jstr(e["harness"]) == ""
	})
	return f
}

// writeOpen saves the list. restoring: a start of these sessions runs; an mttyd that ends in it leaves the mark for the next.
func (h *Hub) writeOpen(list []map[string]any, restoring bool) {
	b, err := encodeJSON(openFile{time.Now().UnixMilli(), list, restoring})
	if err == nil {
		err = writeAtomicFile(h.openSessionsFile(), b, 0o600)
	}
	if err != nil {
		h.logError("open sessions", err.Error())
	}
}

// openEntry is one session of the list as the file holds it.
func (h *Hub) openEntry(row Msg) map[string]any {
	name := row.Str("name")
	e := map[string]any{"name": name, "cwd": row["path"], "harness": row["window"], "headless": row["headless"], "started": row["startedAt"]}
	id := jstr(row["chat"])
	if s := h.sessionByName(name); s != nil {
		if id == "" { // a terminal has the chat that it resumed
			id = s.Resume
		}
		if b, err := os.ReadFile(s.StatusFile + ".shelltype"); err == nil && len(b) > 0 {
			e["shell"] = string(b)
		}
	}
	if resumeIDRe.MatchString(id) {
		e["resume"] = id
	}
	if mode := row.Str("mode"); mode != "" {
		e["mode"] = mode
	}
	if row["guard"] == true {
		e["guard"] = true
	}
	return e
}

// startOf is when the user opened the session: a session that comes back after a restart keeps its time from the file, a new one starts now.
func (h *Hub) startOf(name, cwd, harness string) int64 {
	for _, e := range h.readOpen().Sessions {
		if at, _ := e["started"].(float64); at > 0 && e["name"] == name && e["cwd"] == cwd && e["harness"] == harness {
			return int64(at)
		}
	}
	return time.Now().UnixMilli()
}

func (h *Hub) saveOpen(ctx context.Context) {
	h.open.mu.Lock()
	epoch := h.open.epoch
	h.open.mu.Unlock()
	list := []map[string]any{}
	rows, _ := h.SessionsPayload()["list"].([]Msg)
	for _, r := range rows {
		if r["external"] == nil { // the chat of another process is not ours to start
			list = append(list, h.openEntry(r))
		}
	}
	b, err := encodeJSON(list)
	if err != nil {
		return
	}
	h.open.mu.Lock()
	defer h.open.mu.Unlock()
	// died is set before the sessions of a dead host leave the list, and ctx ends before a shutdown ends them.
	if !h.open.ready || h.open.epoch != epoch || h.open.died || ctx.Err() != nil || h.open.last == string(b) {
		return
	}
	// Android can end the programs a moment before the host. Fewer sessions count only when the host still runs a look later.
	if len(list) < h.open.saved {
		if !h.open.fewer {
			h.open.fewer = true
			return
		}
		if h.pty.hostDied() {
			h.open.died = true
			return
		}
	}
	h.open.fewer, h.open.saved = false, len(list)
	h.open.last = string(b)
	h.writeOpen(list, false)
}

// forgetOpen takes a session that the user closed out of the file at once.
func (h *Hub) forgetOpen(name string) {
	h.open.mu.Lock()
	defer h.open.mu.Unlock()
	h.open.epoch++
	f := h.readOpen()
	n := len(f.Sessions)
	f.Sessions = slices.DeleteFunc(f.Sessions, func(e map[string]any) bool { return e["name"] == name })
	if len(f.Sessions) != n {
		h.open.last, h.open.saved = "", len(f.Sessions)
		h.writeOpen(f.Sessions, f.Restoring)
	}
}

// hostLost notes the sessions that ended because the PTY host did. It comes before they leave the list.
func (h *Hub) hostLost(lost map[string]int) {
	h.open.mu.Lock()
	defer h.open.mu.Unlock()
	h.open.died, h.open.lost = true, lost
}

// reopen starts the saved sessions that do not run: after the end of the whole app no session runs. all: also beside others
// that do (only the host ended, or the last reopen was cut off).
func (h *Hub) reopen(ctx context.Context, all bool) {
	h.open.mu.Lock()
	f := h.readOpen()
	h.mu.RLock()
	running := make(map[string]bool, len(h.sessions))
	for n := range h.sessions {
		running[n] = true
	}
	h.mu.RUnlock()
	todo := slices.DeleteFunc(slices.Clone(f.Sessions), func(e map[string]any) bool { return running[jstr(e["name"])] })
	if len(running) > 0 && !all && !f.Restoring {
		todo = nil
	}
	if len(todo) > 0 {
		h.writeOpen(f.Sessions, true)
	}
	h.open.mu.Unlock()

	for _, e := range todo {
		if ctx.Err() != nil {
			return // the mark stays: the next mttyd goes on
		}
		name := jstr(e["name"])
		// The user can close one, or start one with its name, while the others start.
		if h.sessionByName(name) != nil || !slices.ContainsFunc(h.readOpen().Sessions, func(x map[string]any) bool { return x["name"] == name }) {
			continue
		}
		m := Msg{"guard": false, "bypass": e["mode"] == "bypassPermissions"}
		for _, k := range []string{"name", "cwd", "harness", "headless", "resume", "mode", "model", "effort", "shell", "guard"} {
			if e[k] != nil {
				m[k] = e[k]
			}
		}
		if _, err := h.newSession(m); err != nil {
			h.logError("reopen "+name, err.Error())
		}
		h.BroadcastSessions()
	}
	h.open.mu.Lock()
	defer h.open.mu.Unlock()
	h.open.ready, h.open.last, h.open.saved, h.open.fewer = true, "", 0, false
}

// runOpen opens the sessions of the last run again, then keeps the file.
func (h *Hub) runOpen(ctx context.Context) {
	h.reopen(ctx, false)
	tick := time.NewTicker(openLook)
	defer tick.Stop()
	var last time.Time
	for {
		h.open.mu.Lock()
		again := h.open.fewer || h.open.last == ""
		h.open.mu.Unlock()
		if h.open.news.Swap(false) || again || time.Since(last) > openFull {
			h.saveOpen(ctx)
			last = time.Now()
		}
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		h.open.mu.Lock()
		died, lost := h.open.died, h.open.lost
		h.open.mu.Unlock()
		if !died {
			continue
		}
		// The dead ones leave the list first, else they count as running.
		h.mu.RLock()
		still := false
		for n, gen := range lost {
			s := h.sessions[n]
			still = still || (s != nil && s.Gen == gen)
		}
		h.mu.RUnlock()
		if still {
			continue
		}
		h.open.mu.Lock()
		h.open.died, h.open.lost = false, nil // before the start: the host can end again meanwhile
		h.open.mu.Unlock()
		h.reopen(ctx, true)
	}
}
