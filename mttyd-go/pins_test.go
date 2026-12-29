package main

import (
	"encoding/json"
	"slices"
	"strings"
	"testing"
)

func pinsDrain(c *Client) []Msg {
	c.writeMu.Lock()
	q := c.queue
	c.queue = nil
	c.textBytes = 0
	c.writeMu.Unlock()
	out := make([]Msg, 0, len(q))
	for _, f := range q {
		var m Msg
		if err := json.Unmarshal(f.data, &m); err == nil {
			out = append(out, m)
		}
	}
	return out
}

func pinsList(t *testing.T, m Msg) []string {
	t.Helper()
	raw, ok := m["list"].([]any)
	if !ok {
		t.Fatalf("expected list in %v", m)
	}
	out := make([]string, len(raw))
	for i, v := range raw {
		out[i], _ = v.(string)
	}
	return out
}

func newPinsTestClient(isApp, isPC bool) *Client {
	return &Client{
		isApp:   isApp,
		isPC:    isPC,
		started: true, // keep frames in queue without starting a socket writer
	}
}

func TestHandlePinsSyncAndOfflinePicks(t *testing.T) {
	dir := t.TempDir()
	h := &Hub{
		configDir: dir,
		clients:   map[*Client]bool{},
	}

	app := newPinsTestClient(true, false)
	pc := newPinsTestClient(false, true)
	h.clients[app] = true
	h.clients[pc] = true

	// App connects and sends its initial pins with hello: true.
	h.Dispatch(app, Msg{"t": "chat-pins", "list": []any{"chat-b", "chat-a"}, "hello": true})
	appMsgs := pinsDrain(app)
	pcMsgs := pinsDrain(pc)
	if len(appMsgs) != 1 || !slices.Equal(pinsList(t, appMsgs[0]), []string{"chat-a", "chat-b"}) {
		t.Fatalf("app hello reply = %v", appMsgs)
	}
	if len(pcMsgs) != 1 || !slices.Equal(pinsList(t, pcMsgs[0]), []string{"chat-a", "chat-b"}) {
		t.Fatalf("pc broadcast = %v", pcMsgs)
	}

	// PC queries pins directly.
	h.Dispatch(pc, Msg{"t": "chat-pins"})
	pcMsgs = pinsDrain(pc)
	if len(pcMsgs) != 1 || !slices.Equal(pinsList(t, pcMsgs[0]), []string{"chat-a", "chat-b"}) {
		t.Fatalf("pc query = %v", pcMsgs)
	}
	if got := pinsDrain(app); len(got) != 0 {
		t.Fatalf("unexpected broadcast on query: %v", got)
	}

	// PC toggles while app is connected: updates list, broadcasts to app, does not record offline picks.
	h.Dispatch(pc, Msg{"t": "chat-pins", "toggle": "chat-c"})
	pcMsgs = pinsDrain(pc)
	appMsgs = pinsDrain(app)
	if len(pcMsgs) != 1 || !slices.Equal(pinsList(t, pcMsgs[0]), []string{"chat-a", "chat-b", "chat-c"}) {
		t.Fatalf("pc toggle reply = %v", pcMsgs)
	}
	if len(appMsgs) != 1 || !slices.Equal(pinsList(t, appMsgs[0]), []string{"chat-a", "chat-b", "chat-c"}) {
		t.Fatalf("app toggle broadcast = %v", appMsgs)
	}

	// App disconnects; PC toggles one on and one off while app is away.
	delete(h.clients, app)
	h.Dispatch(pc, Msg{"t": "chat-pins", "toggle": "chat-d"})
	h.Dispatch(pc, Msg{"t": "chat-pins", "toggle": "chat-a"})
	_ = pinsDrain(pc)

	// App reconnects with its stale pre-disconnect list; offline picks replay onto it.
	h.clients[app] = true
	h.Dispatch(app, Msg{"t": "chat-pins", "list": []any{"chat-a", "chat-b", "chat-c"}, "hello": true})
	appMsgs = pinsDrain(app)
	if len(appMsgs) != 1 || !slices.Equal(pinsList(t, appMsgs[0]), []string{"chat-b", "chat-c", "chat-d"}) {
		t.Fatalf("app replay = %v", appMsgs)
	}
	_ = pinsDrain(pc)

	// Subsequent app hello with a fresh list has no stale picks replayed.
	h.Dispatch(app, Msg{"t": "chat-pins", "list": []any{"chat-z"}, "hello": true})
	appMsgs = pinsDrain(app)
	if len(appMsgs) != 1 || !slices.Equal(pinsList(t, appMsgs[0]), []string{"chat-z"}) {
		t.Fatalf("second hello = %v", appMsgs)
	}
	_ = pinsDrain(pc)

	// Overlong toggle key is ignored.
	h.Dispatch(pc, Msg{"t": "chat-pins", "toggle": strings.Repeat("x", pinKeyMax+1)})
	pcMsgs = pinsDrain(pc)
	if len(pcMsgs) != 1 || !slices.Equal(pinsList(t, pcMsgs[0]), []string{"chat-z"}) {
		t.Fatalf("overlong key reply = %v", pcMsgs)
	}
}
