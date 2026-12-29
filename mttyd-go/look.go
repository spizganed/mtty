package main

import (
	"maps"
	"path/filepath"
	"reflect"
	"sync"
)

const lookTextMax = 64

var lookMu sync.Mutex

// handleLook keeps the look of the app (Settings, Look) for the page in a browser. The app names all its choices, a PC sets
// single ones. look.json: `look`, and `picks`, what a PC set while the app was away.
func (h *Hub) handleLook(c *Client, m Msg) {
	lookMu.Lock()
	defer lookMu.Unlock()
	path := filepath.Join(h.configDir, "look.json")
	file := ceReadJSONMap(path)
	look, _ := file["look"].(map[string]any)
	picks, _ := file["picks"].(map[string]any)
	if look == nil {
		look = map[string]any{}
	}
	if picks == nil {
		picks = map[string]any{}
	}
	oldLook, oldPicks := maps.Clone(look), maps.Clone(picks)
	set, _ := m["set"].(map[string]any)
	if c.isPC {
		away := len(h.clientList(func(c *Client) bool { return c.lookApp.Load() })) == 0
		for k, v := range set {
			// The app said which choices there are, and of what kind.
			if text, ok := v.(string); look[k] == nil || reflect.TypeOf(v) != reflect.TypeOf(look[k]) || ok && len(text) > lookTextMax {
				continue
			}
			look[k] = v
			if away {
				picks[k] = v
			}
		}
	} else {
		maps.Copy(look, set)
		if hello, _ := m.Bool("hello"); hello {
			c.lookApp.Store(true) // the main link of the app: a bubble has one too, and says no hello
			maps.Copy(look, picks)
			picks = map[string]any{}
		}
	}
	changed := !maps.EqualFunc(look, oldLook, reflect.DeepEqual)
	if changed || !maps.EqualFunc(picks, oldPicks, reflect.DeepEqual) {
		if err := ceWriteJSONAtomic(path, Msg{"look": look, "picks": picks}); err != nil {
			c.SendError(err.Error())
			return
		}
	}
	out := Msg{"t": "look", "look": look}
	// Not back to who set it: a slider is further on by then.
	if hello, _ := m.Bool("hello"); set == nil || hello {
		_ = c.SendJSON(out)
	}
	if changed {
		for _, other := range h.clientList(func(o *Client) bool { return o != c }) {
			_ = other.SendJSON(out)
		}
	}
}
