package main

import (
	"path/filepath"
	"testing"
)

func TestHandleLookBubbleSwitchesRoundTrip(t *testing.T) {
	dir := t.TempDir()
	h := &Hub{configDir: dir, clients: map[*Client]bool{}}
	app := &Client{closed: true}
	pc := &Client{isPC: true, closed: true}
	h.clients[app] = true
	h.clients[pc] = true

	readLook := func() map[string]any {
		t.Helper()
		file := ceReadJSONMap(filepath.Join(dir, "look.json"))
		m, _ := file["look"].(map[string]any)
		return m
	}

	// App announces its look, including both bubble switches.
	h.handleLook(app, Msg{
		"hello": true,
		"set": map[string]any{
			"chat.ownBubble":  true,
			"chat.replyStyle": "Plain",
		},
	})
	got := readLook()
	if got["chat.ownBubble"] != true || got["chat.replyStyle"] != "Plain" {
		t.Fatalf("after app hello: got %v", got)
	}

	// PC toggles both switches.
	h.handleLook(pc, Msg{
		"set": map[string]any{
			"chat.ownBubble":  false,
			"chat.replyStyle": "Bubble",
		},
	})
	got = readLook()
	if got["chat.ownBubble"] != false || got["chat.replyStyle"] != "Bubble" {
		t.Fatalf("after pc toggle: got %v", got)
	}

	// PC sends wrong types and an unknown key: all ignored.
	h.handleLook(pc, Msg{
		"set": map[string]any{
			"chat.ownBubble":  "no",
			"chat.replyStyle": true,
			"chat.unknown":    1,
		},
	})
	got = readLook()
	if got["chat.ownBubble"] != false || got["chat.replyStyle"] != "Bubble" {
		t.Fatalf("wrong types changed look: %v", got)
	}
	if _, exists := got["chat.unknown"]; exists {
		t.Fatalf("unknown key stored: %v", got)
	}

	// While app is away, PC picks win on the next app hello.
	delete(h.clients, app)
	h.handleLook(pc, Msg{"set": map[string]any{"chat.ownBubble": true}})
	h.clients[app] = true
	h.handleLook(app, Msg{
		"hello": true,
		"set": map[string]any{
			"chat.ownBubble":  false,
			"chat.replyStyle": "Plain",
		},
	})
	got = readLook()
	if got["chat.ownBubble"] != true {
		t.Fatalf("pc away pick did not win on hello: %v", got)
	}
}
