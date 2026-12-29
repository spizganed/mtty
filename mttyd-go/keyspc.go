package main

import (
	"cmp"
	"time"
)

// The keys on the page of a PC. The app answers (keys/PcKeys.kt) and decides what the user must confirm on the phone, behind its
// screen lock. mttyd says which PC asks, and gives an answer only to the link that asked. Nothing here is logged or kept.

const (
	keyPCAsksMax  = 8 // of keyAsksMax: the rest stays free for the agents
	keyPCWordsMax = 300
)

// keyPCWait is longer than the app waits for the user (PcKeys.WAIT_MS), so the app says why there is no answer.
var keyPCWait = 130 * time.Second

// pcKeyAsks is what a PC may ask for, with the fields that go on to the app.
var pcKeyAsks = map[string][]string{
	"list":   {},
	"kinds":  {},
	"open":   {"key"},
	"read":   {"text"},
	"add":    {"name", "service", "note", "ask", "fields"},
	"edit":   {"key", "name", "service", "note", "ask", "fields"},
	"show":   {"key", "field"},
	"remove": {"key"},
	"ask":    {"key", "on"},
	"give":   {"question", "name", "fields", "keep"},
	"refuse": {"question", "name"},
}

// pcKey answers `key` of a PC with `key-res`: {id, ok, error?, ...}. Before it can come {id, wait}: the user must confirm on the phone.
func (h *Hub) pcKey(c *Client, m Msg) {
	what := m.Str("what")
	send := func(r Msg) {
		if c.mayRun == nil || c.mayRun() { // the user can have removed the PC meanwhile
			r["t"], r["id"] = "key-res", m.Int("id")
			_ = c.SendJSON(r)
		}
	}
	fields, ok := pcKeyAsks[what]
	if !ok {
		send(toolFail("That works only on the phone."))
		return
	}
	ask := Msg{"what": "pc-" + what, "pc": h.web.pcName(c.pcID)}
	for _, f := range fields {
		if v, ok := m[f]; ok {
			ask[f] = v
		}
	}
	wait := keyPCWait
	if what == "list" || what == "kinds" {
		wait = keyListWait
	}
	ctx, cancel := linkContext(c)
	defer cancel()
	r := h.askKeyApp(ctx, ask, wait, func() { send(Msg{"wait": true}) })
	if !isTruthy(r["ok"]) {
		send(toolFail(cmp.Or(ssHead(ssJStr(r["error"]), keyPCWordsMax), "The key could not be used.")))
		return
	}
	send(pcKeyAnswer(what, r))
}

// pcKeyAnswer takes only what belongs into the answer: a secret value is in the one to `show` and in no other.
func pcKeyAnswer(what string, r Msg) Msg {
	out := Msg{"ok": true}
	switch what {
	case "list":
		keys, asks := []Msg{}, []Msg{}
		for _, x := range listOf(r["keys"]) {
			k := mapOf(x)
			row := pcKeyPick(k, "key", "name", "service", "ask", "ssh", "now")
			row["fields"] = pcKeyFields(k["fields"], false)
			keys = append(keys, row)
		}
		for _, x := range listOf(r["asks"]) {
			a := mapOf(x)
			row := pcKeyPick(a, "question", "name", "why", "from", "session", "service", "sign", "command", "stays", "form")
			row["fields"] = pcKeyFields(a["fields"], false)
			asks = append(asks, row)
		}
		out["keys"], out["asks"] = keys, asks
	case "kinds":
		out["kinds"] = r["kinds"]
	case "open":
		out["fields"] = pcKeyFields(r["fields"], true)
		out["note"], out["public"], out["fingerprint"] = r.Str("note"), r.Str("public"), r.Str("fingerprint")
	case "read":
		if d := mapOf(r["draft"]); d != nil {
			row := pcKeyPick(d, "name", "service")
			row["fields"] = pcKeyFields(d["fields"], false)
			out["draft"] = row
		}
	case "add", "edit":
		out["key"] = r["key"]
	case "show":
		out["value"] = r.Str("value")
	}
	return out
}

func pcKeyPick(from map[string]any, names ...string) Msg {
	out := Msg{}
	for _, n := range names {
		if v, ok := from[n]; ok {
			out[n] = v
		}
	}
	return out
}

// pcKeyFields: open: also the value of a field that is no secret, such as a user name.
func pcKeyFields(v any, open bool) []Msg {
	out := []Msg{}
	for _, x := range listOf(v) {
		f := mapOf(x)
		row := pcKeyPick(f, "label", "var", "secret", "file", "size", "at", "length")
		if secret, known := f["secret"].(bool); open && known && !secret {
			if v, ok := f["value"]; ok {
				row["value"] = v
			}
		}
		out = append(out, row)
	}
	return out
}

// tellKeyNews: the keys or the questions of agents changed. A page that shows them asks again.
func (h *Hub) tellKeyNews() {
	for _, c := range h.clientList(func(c *Client) bool { return c.isPC }) {
		_ = c.SendJSON(Msg{"t": "key-news"})
	}
}

// pcName is the name that the PC got when it paired.
func (w *WebServer) pcName(id string) string {
	if w != nil {
		w.mu.Lock()
		defer w.mu.Unlock()
		for _, p := range w.conf.PCs {
			if p.ID == id {
				return p.Name
			}
		}
	}
	return "PC"
}
