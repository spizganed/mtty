package main

import (
	"maps"
	"path/filepath"
	"slices"
	"sync"
)

const pinKeyMax = 128

var pinsMu sync.Mutex

// handlePins keeps the pinned chats of the app (Pins.kt) for the page in a browser.
// The app sends its full list; a PC sends `toggle`. chat-pins.json: `pins`, and `picks`, what a PC toggled while the app was away.
func (h *Hub) handlePins(c *Client, m Msg) {
	pinsMu.Lock()
	defer pinsMu.Unlock()
	path := filepath.Join(h.configDir, "chat-pins.json")
	file := ceReadJSONMap(path)
	pins := pinsSet(file["pins"])
	picks := pinsPicks(file["picks"])
	oldPins, oldPicks := pinsSorted(pins), maps.Clone(picks)
	toggle := m.Str("toggle")
	rawList, hasList := m["list"]
	if c.isPC {
		if toggle != "" && len(toggle) <= pinKeyMax {
			on := !pins[toggle]
			if on {
				pins[toggle] = true
			} else {
				delete(pins, toggle)
			}
			if len(h.clientList(func(o *Client) bool { return o.lookApp.Load() })) == 0 {
				picks[toggle] = on
			}
		}
	} else if hasList {
		pins = pinsSet(rawList)
		if hello, _ := m.Bool("hello"); hello {
			for k, on := range picks {
				if on {
					pins[k] = true
				} else {
					delete(pins, k)
				}
			}
			picks = map[string]bool{}
		}
	}
	next := pinsSorted(pins)
	changed := !slices.Equal(next, oldPins)
	if changed || !maps.Equal(picks, oldPicks) {
		if err := ceWriteJSONAtomic(path, Msg{"pins": next, "picks": picks}); err != nil {
			c.SendError(err.Error())
			return
		}
	}
	out := Msg{"t": "chat-pins", "list": next}
	if hello, _ := m.Bool("hello"); (!hasList && toggle == "") || hello || c.isPC {
		_ = c.SendJSON(out)
	}
	if changed {
		for _, other := range h.clientList(func(o *Client) bool { return o != c }) {
			_ = other.SendJSON(out)
		}
	}
}

func pinsSet(raw any) map[string]bool {
	out := map[string]bool{}
	switch v := raw.(type) {
	case []any:
		for _, x := range v {
			if s, ok := x.(string); ok && s != "" && len(s) <= pinKeyMax {
				out[s] = true
			}
		}
	case []string:
		for _, s := range v {
			if s != "" && len(s) <= pinKeyMax {
				out[s] = true
			}
		}
	}
	return out
}

func pinsPicks(raw any) map[string]bool {
	out := map[string]bool{}
	if m, ok := raw.(map[string]any); ok {
		for k, v := range m {
			if b, ok := v.(bool); ok && k != "" && len(k) <= pinKeyMax {
				out[k] = b
			}
		}
	}
	return out
}

func pinsSorted(s map[string]bool) []string {
	out := make([]string, 0, len(s))
	for k := range s {
		out = append(out, k)
	}
	slices.Sort(out)
	return out
}
