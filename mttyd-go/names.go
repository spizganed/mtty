package main

import (
	"maps"
	"path/filepath"
	"strings"
	"sync"
	"unicode"
)

const chatNameMax = 200 // runes

var chatNamesMu sync.Mutex

// handleChatNames keeps the names that the user gave to chats (ChatNames in the app) for the page in a browser. The app sends all
// of them, a PC names one chat; an empty name gives the title of the agent back. chat-names.json: `names`, and `picks`, what a PC
// named while the app was away.
func (h *Hub) handleChatNames(c *Client, m Msg) {
	chatNamesMu.Lock()
	defer chatNamesMu.Unlock()
	path := filepath.Join(h.configDir, "chat-names.json")
	file := ceReadJSONMap(path)
	names, picks := chatNames(file["names"]), chatNames(file["picks"])
	oldNames, oldPicks := maps.Clone(names), maps.Clone(picks)
	hello, _ := m.Bool("hello")
	switch {
	case c.isPC:
		if one := chatNames(map[string]any{m.Str("chat"): m["name"]}); len(one) == 1 {
			setChatNames(names, one)
			if len(h.clientList(func(o *Client) bool { return o.lookApp.Load() })) == 0 {
				maps.Copy(picks, one)
			}
		}
	case m["set"] != nil:
		names = chatNames(m["set"])
		if hello {
			setChatNames(names, picks)
			picks = map[string]string{}
		}
	}
	changed := !maps.Equal(names, oldNames)
	if changed || !maps.Equal(picks, oldPicks) {
		if err := ceWriteJSONAtomic(path, Msg{"names": names, "picks": picks}); err != nil {
			c.SendError(err.Error())
			return
		}
	}
	out := Msg{"t": "chat-names", "names": names}
	if c.isPC || hello || m["set"] == nil {
		_ = c.SendJSON(out)
	}
	if changed {
		for _, other := range h.clientList(func(o *Client) bool { return o != c }) {
			_ = other.SendJSON(out)
		}
	}
}

func setChatNames(names, set map[string]string) {
	for chat, name := range set {
		if name == "" {
			delete(names, chat)
		} else {
			names[chat] = name
		}
	}
}

// chatNames reads a map of chat ids to names: one line each, no control characters, nothing without an id.
func chatNames(v any) map[string]string {
	out := map[string]string{}
	for chat, raw := range mapOf(v) {
		name, ok := raw.(string)
		if !ok || chat == "" || len(chat) > pinKeyMax {
			continue
		}
		name = strings.TrimSpace(strings.Map(func(r rune) rune {
			if unicode.IsControl(r) {
				return ' '
			}
			return r
		}, name))
		if r := []rune(name); len(r) > chatNameMax {
			name = string(r[:chatNameMax])
		}
		out[chat] = name
	}
	return out
}
