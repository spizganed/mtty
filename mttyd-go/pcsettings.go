package main

import (
	"cmp"
	"errors"
	"math"
	"slices"
	"sync"
	"time"
)

// Settings on the page of a PC: `settings` and `settings-set`. A PC never gets the messages of the app: only the keys below are
// read or written, each through the function that the app's own message uses. What lets an agent do more waits for a tap on the
// phone (app: PcSettings.kt), over the relay of the keys.

// pcAgentKeys are the settings of the agents that a PC sees and sets. No other key ever goes to it.
var pcAgentKeys = map[string][]string{
	"claude":      {"model", "effortLevel", "autoMemoryEnabled", "theme"},
	"antigravity": {"model", "queuedMessages", "showTips"},
}

const (
	pcStepLimitMax  = 10_000
	pcAskMinutesMax = 24 * 60
)

var pcSettingsMu sync.Mutex // one state after the other: the last one that goes out is the newest

func (h *Hub) pcSettingsState() Msg {
	prefs := h.chatPrefs()
	steps, _ := ceAsUint64(prefs["stepLimit"])
	agents := Msg{}
	for harness, keys := range pcAgentKeys {
		r := h.agentConfigRequest(Msg{"harness": harness})
		values, options := Msg{}, Msg{}
		fields, _ := r["fields"].([]Msg)
		for _, f := range fields {
			if key := f.Str("key"); slices.Contains(keys, key) {
				values[key] = f["value"]
				if o, ok := f["options"]; ok {
					options[key] = o
				}
			}
		}
		agents[harness] = Msg{"supported": r["supported"] == true && r["error"] == nil, "values": values, "options": options}
	}
	return Msg{"t": "settings", "tools": h.agentToolsState()["groups"], "agents": agents, "chat": Msg{
		"checkpoints": prefs["checkpoints"] != false, "stepLimit": steps, "guard": prefs["guard"] == true,
		"askMinutes": int(h.helperAskLimit() / time.Minute),
	}}
}

// tellPCSettings: a setting changed, here or in the app. Every PC gets the state again.
func (h *Hub) tellPCSettings() {
	isPC := func(c *Client) bool { return c.isPC }
	if len(h.clientList(isPC)) == 0 {
		return
	}
	h.spawn("settings for the PCs", func() {
		pcSettingsMu.Lock()
		defer pcSettingsMu.Unlock()
		state := h.pcSettingsState()
		for _, c := range h.clientList(isPC) {
			if c.mayRun == nil || c.mayRun() {
				_ = c.SendJSON(state)
			}
		}
	})
}

// pcChange is one `settings-set` that passed the checks. ask: what the phone shows before apply, nil: apply at once.
type pcChange struct {
	ask   Msg
	apply func() error // nil: it is so already
}

func (h *Hub) pcSetChat(key string, value any) (pcChange, error) {
	bad := errors.New("Bad value for " + key + ".")
	apply := func() error {
		out, err := h.ceSetChatPrefs(Msg{key: value})
		if err == nil {
			out["t"] = "chat-prefs"
			for _, c := range h.phoneClients(nil) {
				_ = c.SendJSON(out)
			}
		}
		return err
	}
	switch key {
	case "guard", "checkpoints":
		on, ok := value.(bool)
		if !ok {
			return pcChange{}, bad
		}
		if on {
			return pcChange{apply: apply}, nil
		}
		prefs := h.chatPrefs()
		if was := key == "guard" && prefs["guard"] == true || key == "checkpoints" && prefs["checkpoints"] != false; !was {
			// Nothing to write: a write here could undo, with no question, what the user turns on just now.
			return pcChange{}, nil
		}
		return pcChange{ask: Msg{"set": key}, apply: apply}, nil
	case "stepLimit", "askMinutes":
		most := pcStepLimitMax
		if key == "askMinutes" {
			most = pcAskMinutesMax
		}
		f, ok := value.(float64)
		if !ok || f != math.Trunc(f) || f < 0 || f > float64(most) {
			return pcChange{}, bad
		}
		if key == "stepLimit" {
			return pcChange{apply: apply}, nil
		}
		return pcChange{apply: func() error {
			// The app keeps this one too and sends its own at each connect: it must hear the new one now.
			apps := h.clientList(func(c *Client) bool { return c.isApp })
			if len(apps) == 0 {
				return errors.New("Open mtty on the phone first.")
			}
			if err := h.setHelperAskLimit(uint64(f)); err != nil {
				return err
			}
			for _, c := range apps {
				_ = c.SendJSON(Msg{"t": "subagent-timeout", "minutes": int(f)})
			}
			return nil
		}}, nil
	}
	return pcChange{}, errors.New("Unknown setting " + key + ".")
}

func (h *Hub) pcSetTool(id string, value any) (pcChange, error) {
	if id != delegateSubagentsGroup && !slices.Contains(toolGroups, id) {
		return pcChange{}, errors.New("Unknown setting " + id + ".")
	}
	on, ok := value.(bool)
	if !ok {
		return pcChange{}, errors.New("Bad value for " + id + ".")
	}
	apply := func() error {
		err := h.setAgentTool(id, on)
		if err == nil {
			h.Broadcast(h.agentToolsState())
			h.tellPCSettings()
		}
		return err
	}
	if !on {
		return pcChange{apply: apply}, nil
	}
	isOn := !toolsOff(h.configDir)[id]
	if id == delegateSubagentsGroup {
		isOn = delegateSubagentsOn(h.configDir)
	}
	if isOn {
		return pcChange{}, nil
	}
	return pcChange{ask: Msg{"set": "tool", "tool": id}, apply: apply}, nil
}

func (h *Hub) pcSetAgent(harness, key string, value any) (pcChange, error) {
	if !slices.Contains(pcAgentKeys[harness], key) {
		return pcChange{}, errors.New("Unknown setting " + key + ".")
	}
	fields := cfgFields[harness]
	f := fields[slices.IndexFunc(fields, func(f cfgField) bool { return f.key == key })]
	ok := value == nil // the default of the agent
	switch v := value.(type) {
	case bool:
		ok = f.kind == "bool"
	case string:
		options := f.options
		if key == "model" {
			options = h.cfgModels(harness)
		}
		ok = f.kind == "string" && slices.Contains(options, v)
	}
	if !ok {
		return pcChange{}, errors.New("Bad value for " + key + ".")
	}
	return pcChange{apply: func() error {
		if e := h.agentConfigRequest(Msg{"harness": harness, "set": map[string]any{key: value}})["error"]; e != nil {
			return errors.New(ssJStr(e))
		}
		h.tellPCSettings()
		return nil
	}}, nil
}

// pcSet answers `settings-set` of a PC with `settings-res`: {id, ok, error?}. Before it can come {id, wait}.
func (h *Hub) pcSet(c *Client, m Msg) {
	send := func(r Msg) {
		if c.mayRun == nil || c.mayRun() {
			r["t"], r["id"] = "settings-res", m.Int("id")
			_ = c.SendJSON(r)
		}
	}
	var change pcChange
	var err error
	switch m.Str("what") {
	case "chat":
		change, err = h.pcSetChat(m.Str("key"), m["value"])
	case "tool":
		change, err = h.pcSetTool(m.Str("key"), m["value"])
	case "agent":
		change, err = h.pcSetAgent(m.Str("harness"), m.Str("key"), m["value"])
	default:
		err = errors.New("Unknown setting.")
	}
	done := func(err error) {
		if err != nil {
			send(toolFail(err.Error()))
		} else {
			send(Msg{"ok": true})
		}
	}
	apply := func() {
		if change.apply == nil {
			done(nil)
		} else {
			done(change.apply())
		}
	}
	switch {
	case err != nil:
		done(err)
	case change.ask == nil:
		apply() // in the order of the link
	default:
		h.spawn("setting of a PC", func() {
			ask := change.ask
			ask["what"], ask["pc"] = "pc-setting", h.web.pcName(c.pcID)
			ctx, cancel := linkContext(c)
			defer cancel()
			r := h.askKeyApp(ctx, ask, keyPCWait, func() { send(Msg{"wait": true}) })
			switch {
			case !isTruthy(r["ok"]):
				done(errors.New(cmp.Or(ssHead(ssJStr(r["error"]), keyPCWordsMax), "The phone said no.")))
			case c.mayRun == nil || c.mayRun(): // the user can have removed the PC meanwhile
				apply()
			}
		})
	}
}
