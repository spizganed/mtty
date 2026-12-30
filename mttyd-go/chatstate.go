package main

import (
	"path/filepath"
	"sync"
	"time"
)

// What a chat knew at the end of its last turn: its model, effort and context. The program of a chat says them only with its
// next turn, so after a restart of the app a chat starts with these. The mode is in chat-modes.json.

const maxChatStates = 200

type chatState struct {
	At       int64          `json:"at"` // ms
	Model    string         `json:"model"`
	Effort   string         `json:"effort,omitempty"`
	Efforts  []string       `json:"efforts,omitempty"`
	Usage    map[string]any `json:"usage,omitempty"`
	UsageAt  int64          `json:"usageAt,omitempty"` // s
	HitRatio float64        `json:"hitRatio,omitempty"`
	CacheTTL string         `json:"cacheTTL,omitempty"`
}

var chatStatesMu sync.Mutex

func (h *Hub) chatStatesFile() string { return filepath.Join(h.cacheDir, "chat-states.json") }

// keepChatState writes down what the chat of a session knows now.
func (h *Hub) keepChatState(ps *ptySession, id string) {
	s := &ps.stream
	s.mu.Lock()
	now := chatState{At: time.Now().UnixMilli(), Model: s.model, Effort: s.effort, Efforts: s.efforts, Usage: s.lastUsage, UsageAt: s.lastUsageAt, HitRatio: s.hitRatio, CacheTTL: s.cacheTTL}
	s.mu.Unlock()
	if id == "" || now.Model == "" {
		return
	}
	chatStatesMu.Lock()
	defer chatStatesMu.Unlock()
	all := map[string]chatState{}
	ceReadJSON(h.chatStatesFile(), &all)
	if all == nil {
		all = map[string]chatState{}
	}
	all[id] = now
	for len(all) > maxChatStates {
		oldest := id
		for k, v := range all {
			if v.At < all[oldest].At {
				oldest = k
			}
		}
		delete(all, oldest)
	}
	if err := ceWriteJSONAtomic(h.chatStatesFile(), all); err != nil {
		h.logError("chat states", err.Error())
	}
}

// restoreChatState gives a session that starts what its chat knew before. The program corrects it with its first words.
func (h *Hub) restoreChatState(info *SessionInfo, ps *ptySession) {
	id, _ := chatIDOf(info.JSONLFile).(string)
	if !info.Headless || info.Window == "shell" || id == "" {
		return
	}
	chatStatesMu.Lock()
	all := map[string]chatState{}
	ceReadJSON(h.chatStatesFile(), &all)
	chatStatesMu.Unlock()
	mode := h.keptChatMode(id)
	s := &ps.stream
	s.mu.Lock()
	defer s.mu.Unlock()
	s.mode = mode
	if was, ok := all[id]; ok {
		s.model, s.effort, s.efforts = was.Model, was.Effort, was.Efforts
		s.lastUsage, s.lastUsageAt, s.hitRatio, s.cacheTTL = was.Usage, was.UsageAt, was.HitRatio, was.CacheTTL
	}
}
