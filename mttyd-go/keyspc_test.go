package main

import (
	"encoding/json"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

const madeUpKey = "kkkkkkkk5678"

// keyLink is a link with no socket: what mttyd sends to it stays in its queue.
func keyLink(t *testing.T, h *Hub, c *Client) *Client {
	t.Helper()
	h.mu.Lock()
	h.clients[c] = true
	h.mu.Unlock()
	t.Cleanup(func() { h.unregisterClient(c) })
	return c
}

func keyPC(t *testing.T, h *Hub, id string) *Client {
	c := newClient(nil, true, id)
	c.mayRun = func() bool { return h.web.stillPaired(id) }
	return keyLink(t, h, c)
}

// keyGot takes the messages of the type t0 that came to c.
func keyGot(c *Client, t0 string) []Msg {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	out := []Msg{}
	for _, f := range c.queue {
		var m Msg
		if json.Unmarshal(f.data, &m) == nil && m["t"] == t0 {
			out = append(out, m)
		}
	}
	return out
}

func keyNext(t *testing.T, c *Client, t0 string, n int) Msg {
	t.Helper()
	coreWait(t, t0, func() bool { return len(keyGot(c, t0)) >= n })
	return keyGot(c, t0)[n-1]
}

func keyPCHub(t *testing.T) (h *Hub, app, pc, other *Client) {
	h = chatHub(t)
	h.web = NewWebServer(h)
	h.web.conf = webConf{On: true, PCs: []webPC{{ID: "p1", Name: "Firefox on Linux"}, {ID: "p2", Name: "Other"}}}
	app = keyLink(t, h, newClient(nil, false, ""))
	app.isApp = true
	return h, app, keyPC(t, h, "p1"), keyPC(t, h, "p2")
}

func TestKeyValueGoesToOneLinkAfterThePhone(t *testing.T) {
	h, app, pc, other := keyPCHub(t)
	tool := keyLink(t, h, newClient(nil, false, "")) // mtty-key, or another program with the token
	twin := keyPC(t, h, "p1")                        // the same PC in another tab

	// The name comes from the pairing, and nothing but the known fields goes on.
	h.Dispatch(pc, Msg{"t": "key", "id": 7.0, "what": "show", "key": 5.0, "field": 0.0, "pc": "Your phone", "confirmed": true, "req": 1.0})
	ask := keyNext(t, app, "key-ask", 1)
	same(t, "the question", []any{ask["what"], ask["pc"], ask["key"], ask["field"], ask["confirmed"]}, []any{"pc-show", "Firefox on Linux", 5.0, 0.0, nil})
	tag := ask.Str("tag")
	same(t, "the tag", len(tag), 32)

	yes := func(more Msg) Msg {
		m := Msg{"t": "key-answer", "req": ask["req"], "tag": tag, "ok": true, "value": madeUpKey}
		for k, v := range more {
			m[k] = v
		}
		return m
	}
	// No other link answers, and no answer without the tag counts: a PC, a program, or the app with an old number.
	h.Dispatch(pc, yes(nil))
	h.Dispatch(other, yes(nil))
	h.Dispatch(tool, yes(nil))
	h.Dispatch(app, yes(Msg{"tag": nil}))
	h.Dispatch(app, yes(Msg{"tag": strings.Repeat("0", 32)}))
	time.Sleep(50 * time.Millisecond)
	same(t, "nothing yet", len(keyGot(pc, "key-res")), 0)

	h.Dispatch(app, Msg{"t": "key-answer", "req": ask["req"], "tag": tag, "wait": true})
	same(t, "the page says to confirm", keyNext(t, pc, "key-res", 1), Msg{"t": "key-res", "id": 7.0, "wait": true})
	h.Dispatch(app, yes(Msg{"extra": "x"}))
	same(t, "the value", keyNext(t, pc, "key-res", 2), Msg{"t": "key-res", "id": 7.0, "ok": true, "value": madeUpKey})
	h.Dispatch(app, yes(nil)) // one approval, one value
	time.Sleep(50 * time.Millisecond)
	same(t, "once", len(keyGot(pc, "key-res")), 2)
	for name, c := range map[string]*Client{"another PC": other, "another tab": twin, "a program": tool} {
		c.writeMu.Lock()
		for _, f := range c.queue {
			if strings.Contains(string(f.data), madeUpKey) {
				t.Errorf("%s got the value", name)
			}
		}
		c.writeMu.Unlock()
		same(t, name+" got no question", len(keyGot(c, "key-ask")), 0)
	}
}

// What the app answers by mistake does not get through, and a refusal brings no value.
func TestKeyAnswersForAPCHoldNoValue(t *testing.T) {
	field := map[string]any{"label": "Token", "var": "T", "secret": true, "value": madeUpKey}
	clear := map[string]any{"label": "User", "var": "U", "secret": false, "value": "bob"}
	fields := []any{field, clear, map[string]any{"label": "Old", "value": madeUpKey}}
	r := Msg{"ok": true, "value": madeUpKey, "note": "n", "key": 5.0, "path": madeUpKey,
		"keys":  []any{map[string]any{"name": "GitHub", "value": madeUpKey, "fields": fields}},
		"asks":  []any{map[string]any{"question": 1.0, "value": madeUpKey, "fields": fields}},
		"draft": map[string]any{"name": "GitHub", "value": madeUpKey, "fields": fields}, "fields": fields}
	for what := range pcKeyAsks {
		b, _ := json.Marshal(pcKeyAnswer(what, r))
		same(t, what, strings.Contains(string(b), madeUpKey), what == "show")
		same(t, what+": a user name", strings.Contains(string(b), "bob"), what == "open")
	}
	h, app, pc, _ := keyPCHub(t)
	h.Dispatch(pc, Msg{"t": "key", "id": 1.0, "what": "show", "key": 5.0, "field": 0.0})
	ask := keyNext(t, app, "key-ask", 1)
	h.Dispatch(app, Msg{"t": "key-answer", "req": ask["req"], "tag": ask["tag"], "ok": false, "error": "The phone said no.", "value": madeUpKey})
	same(t, "no", keyNext(t, pc, "key-res", 1), Msg{"t": "key-res", "id": 1.0, "ok": false, "error": "The phone said no."})
}

func TestKeyOfAPCIsNoCommand(t *testing.T) {
	h, app, pc, _ := keyPCHub(t)
	// The commands of mtty-key, the answers of the app, and a yes for a key that asks each time.
	for i, what := range []string{"run", "git", "ssh-list", "ssh-sign", "providers", "allow", "pc-show", ""} {
		h.Dispatch(pc, Msg{"t": "key", "id": 1.0, "what": what, "names": []any{"T"}, "host": "github.com"})
		same(t, what, keyNext(t, pc, "key-res", i+1)["error"], "That works only on the phone.")
	}
	for _, m := range []Msg{{"t": "key-answer", "news": true}, {"t": "key-answer", "providers": map[string]any{"MTTY_KEY_A": madeUpKey}}, {"t": "keys-scan"}} {
		h.Dispatch(pc, m)
	}
	same(t, "refused", len(keyGot(pc, "error")), 3)
	same(t, "no news", len(keyGot(pc, "key-news")), 0)
	same(t, "the app hears nothing", len(keyGot(app, "key-ask")), 0)

	// A program with the token is no PC: it cannot ask as one, and makes no news.
	tool := keyLink(t, h, newClient(nil, false, ""))
	for i, what := range []string{"show", "pc-show", "add", "remove"} {
		h.Dispatch(tool, Msg{"t": "key", "what": what, "key": 5.0, "field": 0.0})
		same(t, what+" of a program", keyNext(t, tool, "key-res", i+1)["ok"], false)
	}
	h.Dispatch(tool, Msg{"t": "key-answer", "news": true})
	same(t, "still nothing", []int{len(keyGot(app, "key-ask")), len(keyGot(pc, "key-news"))}, []int{0, 0})
	h.Dispatch(app, Msg{"t": "key-answer", "news": true})
	same(t, "news", keyNext(t, pc, "key-news", 1), Msg{"t": "key-news"})
}

func TestKeyQuestionEndsWithThePC(t *testing.T) {
	h, app, pc, other := keyPCHub(t)
	// No answer: the time ends the question, and its card on the phone goes.
	keyPCWait = 50 * time.Millisecond
	t.Cleanup(func() { keyPCWait = 130 * time.Second })
	h.Dispatch(pc, Msg{"t": "key", "id": 1.0, "what": "show", "key": 5.0, "field": 0.0})
	same(t, "too late", keyNext(t, pc, "key-res", 1)["ok"], false)
	gone := keyNext(t, app, "key-ask", 2)
	same(t, "its card goes", []any{gone["what"], gone["gone"]}, []any{"pc-gone", keyGot(app, "key-ask")[0]["req"]})
	keyPCWait = 130 * time.Second

	// A PC that the user removed gets nothing, also when the yes was on its way.
	h.Dispatch(pc, Msg{"t": "key", "id": 2.0, "what": "show", "key": 5.0, "field": 0.0})
	ask := keyNext(t, app, "key-ask", 3)
	h.web.mu.Lock()
	h.web.conf.PCs = h.web.conf.PCs[1:]
	h.web.mu.Unlock()
	h.Dispatch(app, Msg{"t": "key-answer", "req": ask["req"], "tag": ask["tag"], "ok": true, "value": madeUpKey})
	time.Sleep(50 * time.Millisecond)
	same(t, "removed", len(keyGot(pc, "key-res")), 1)

	// The page closed.
	h.Dispatch(other, Msg{"t": "key", "id": 3.0, "what": "remove", "key": 5.0})
	ask = keyNext(t, app, "key-ask", 4)
	other.Close()
	gone = keyNext(t, app, "key-ask", 5)
	same(t, "closed", []any{gone["what"], gone["gone"]}, []any{"pc-gone", ask["req"]})
}

// Many questions of a PC leave room for those of the agents.
func TestKeyQuestionsOfPCsAreFew(t *testing.T) {
	h, app, pc, _ := keyPCHub(t)
	for range keyPCAsksMax {
		h.Dispatch(pc, Msg{"t": "key", "id": 1.0, "what": "show", "key": 5.0, "field": 0.0})
	}
	keyNext(t, app, "key-ask", keyPCAsksMax)
	h.Dispatch(pc, Msg{"t": "key", "id": 2.0, "what": "show", "key": 5.0, "field": 0.0})
	same(t, "one more", keyNext(t, pc, "key-res", 1)["error"], "Too many requests for keys wait.")
	var wg sync.WaitGroup
	wg.Go(func() { h.keyCall(t.Context(), Msg{"what": "ask", "name": "T"}) })
	ask := keyNext(t, app, "key-ask", keyPCAsksMax+1)
	same(t, "an agent", []any{ask["what"], ask["tag"]}, []any{"ask", nil})
	h.Dispatch(app, Msg{"t": "key-answer", "req": ask["req"], "ok": true})
	wg.Wait()
}

// The link itself: no key goes over plain http of a network, and none to a page of another site or to a browser that is not paired.
func TestKeyLinkNeedsHTTPSAndThePairing(t *testing.T) {
	h, _, _, _ := keyPCHub(t)
	get := func(from, origin string) int {
		r := httptest.NewRequest("GET", "http://mtty.local:7777/ws", nil)
		r.RemoteAddr = from
		r.Header.Set("Origin", origin)
		rec := httptest.NewRecorder()
		h.web.serve(rec, r)
		return rec.Code
	}
	same(t, "plain http of a network", get("192.168.1.9:5000", "http://mtty.local:7777"), 308)
	same(t, "not paired", get("127.0.0.1:5000", "http://mtty.local:7777"), 401)
	same(t, "another site", get("127.0.0.1:5000", "http://evil.example"), 401)
}
