package main

import (
	"path/filepath"
	"testing"
)

func TestChatNamesAreShared(t *testing.T) {
	h := chatHub(t)
	get := func() any { return ceReadJSONMap(filepath.Join(h.configDir, "chat-names.json"))["names"] }
	app, pc := &Client{}, &Client{isPC: true}
	hello := Msg{"t": "chat-names", "hello": true, "set": map[string]any{"c1": "Timer"}}
	h.Dispatch(app, hello)
	h.Dispatch(pc, Msg{"t": "chat-names", "chat": "c2", "name": " Drive\nbackup "})
	h.Dispatch(pc, Msg{"t": "chat-names", "chat": "", "name": "x"})
	h.Dispatch(pc, Msg{"t": "chat-names", "chat": "c3", "name": 3.0})
	h.Dispatch(pc, Msg{"t": "chat-names", "set": map[string]any{}}) // only the app gives the whole list
	same(t, "a PC names one", get(), map[string]any{"c1": "Timer", "c2": "Drive backup"})
	h.Dispatch(pc, Msg{"t": "chat-names", "chat": "c1", "name": ""})
	h.Dispatch(app, hello)
	same(t, "the app was away", get(), map[string]any{"c2": "Drive backup"})
	h.Dispatch(app, Msg{"t": "chat-names", "hello": true, "set": map[string]any{"c1": "Again"}})
	same(t, "a pick counts once", get(), map[string]any{"c1": "Again"})
}
