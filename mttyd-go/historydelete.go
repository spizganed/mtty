package main

import (
	"errors"
	"maps"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

var deletedMu sync.Mutex

func (h *Hub) deletedChatsFile() string { return filepath.Join(h.configDir, "deleted-chats.json") }

// deletedChats are the chats that the user deleted, "<agent>:<id>" to the time. The database or the list of an agent can still
// have one: it stays out of History.
func (h *Hub) deletedChats() map[string]any { return ceReadJSONMap(h.deletedChatsFile()) }

func deletedKey(harness, id string) string { return harnessFamily(harness) + ":" + id }

// deleteChat takes a closed chat out of History, with its files. OpenCode deletes its own. Hermes, Antigravity, Cursor, Grok and
// DeepSeek can keep a copy in a store of theirs, which mtty does not write to.
func (h *Hub) deleteChat(harness, id string) error {
	if !resumeIDRe.MatchString(id) || harness == "" {
		return errors.New("bad chat")
	}
	if _, outside := h.outsideNow()[id]; outside || h.openChatIDs()[id] {
		return errors.New("This chat is open. Close it first.")
	}
	if harness == "opencode" {
		if !reOCSessionID.MatchString(id) {
			return errors.New("bad chat")
		}
		if _, err := openCode("session", "delete", id); err != nil {
			h.logError("delete a chat", err.Error())
			return errors.New("OpenCode did not delete the chat. Try again.")
		}
	}
	// Each account of Claude Code can have a copy.
	for _, f := range h.allChatFiles() {
		if f.id != id || harnessFamily(f.harness) != harnessFamily(harness) {
			continue
		}
		if err := os.Remove(f.path); err != nil && !os.IsNotExist(err) {
			return err
		}
		// The folder beside it holds the chats of its subagents.
		if dir, ok := strings.CutSuffix(f.path, ".jsonl"); ok && isDir(dir) {
			if err := os.RemoveAll(dir); err != nil {
				return err
			}
		}
	}
	deletedMu.Lock()
	defer deletedMu.Unlock()
	next := maps.Clone(h.deletedChats())
	if next == nil {
		next = map[string]any{}
	}
	next[deletedKey(harness, id)] = time.Now().UnixMilli()
	return ceWriteJSONAtomic(h.deletedChatsFile(), next)
}
