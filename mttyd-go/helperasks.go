package main

import (
	"context"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// "Say no for helpers that wait too long": a background subagent that asks and gets no answer goes on after a while. The
// file holds the minutes, as the Rust mttyd wrote it.

const helperAskLook = 5 * time.Second

func (h *Hub) helperAskFile() string { return filepath.Join(h.configDir, "subagent-perm-timeout") }

// helperAskLimit is how long a request of a helper waits, or 0: for ever.
func (h *Hub) helperAskLimit() time.Duration {
	b, _ := os.ReadFile(h.helperAskFile())
	mins, _ := strconv.ParseUint(strings.TrimSpace(string(b)), 10, 16)
	return time.Duration(mins) * time.Minute
}

func (h *Hub) expireHelperAsks(now time.Time) {
	h.pty.mu.RLock()
	all := make([]*ptySession, 0, len(h.pty.sessions))
	for _, ps := range h.pty.sessions {
		all = append(all, ps)
	}
	h.pty.mu.RUnlock()
	has := false
	for _, ps := range all {
		ps.stream.mu.Lock()
		for _, a := range ps.stream.asks {
			if a.agent != "" {
				has = true
				break
			}
		}
		ps.stream.mu.Unlock()
		if has {
			break
		}
	}
	if !has {
		return
	}
	limit := h.helperAskLimit()
	if limit == 0 {
		return
	}
	said := false
	for _, ps := range all {
		var late []string
		ps.stream.mu.Lock()
		for _, a := range ps.stream.asks {
			if a.agent != "" && now.Sub(a.at) >= limit {
				late = append(late, a.id)
			}
		}
		ps.stream.mu.Unlock()
		for _, id := range late {
			if _, open := h.chat.pendingAsk(ps.name, id); !open {
				continue
			}
			if err := h.answerRequest(ps.name, id, Msg{"behavior": "deny", "message": "the user did not answer"}); err != nil {
				h.logError("helper timeout", err.Error())
				continue
			}
			said = true
		}
	}
	if said {
		h.BroadcastSessions()
	}
}

func (h *Hub) watchHelperAsks(ctx context.Context) {
	tick := time.NewTicker(helperAskLook)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case now := <-tick.C:
			h.expireHelperAsks(now)
		}
	}
}
