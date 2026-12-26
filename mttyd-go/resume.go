package main

import (
	"bytes"
	"cmp"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
)

// The model and the effort of a saved chat. A resume without them starts on the default model of the account.

const resumeBackMax = 32 << 20

// eachLineBack calls fn for the lines of a file from the last one on, until it returns true.
func eachLineBack(path string, fn func(line []byte) bool) {
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	end, err := f.Seek(0, io.SeekEnd)
	if err != nil {
		return
	}
	var rest []byte // the end of a line that starts in the block before
	for stop := max(0, end-resumeBackMax); end > stop; {
		from := max(stop, end-1<<20)
		buf := make([]byte, int(end-from), int(end-from)+len(rest))
		if _, err := f.ReadAt(buf, from); err != nil {
			return
		}
		buf, end = append(buf, rest...), from
		for {
			i := bytes.LastIndexByte(buf, '\n')
			if i < 0 {
				break
			}
			if len(buf) > i+1 && fn(buf[i+1:]) {
				return
			}
			buf = buf[:i]
		}
		rest = buf
	}
	if end == 0 && len(rest) > 0 {
		fn(rest)
	}
}

// lastSettings reads the model and the effort of the last turn from a chat file.
func lastSettings(kind, path string) (model, effort string) {
	sawEffort := false
	eachLineBack(path, func(line []byte) bool {
		has := func(words ...string) bool {
			return slices.ContainsFunc(words, func(w string) bool { return bytes.Contains(line, []byte(`"`+w+`"`)) })
		}
		if !has("assistant", "api-request", "turn_context", "model_change", "thinking_level_change", "mtty-meta") {
			return false
		}
		var e map[string]any
		if json.Unmarshal(line, &e) != nil {
			return false
		}
		msg := mapOf(e["message"])
		withProvider := func(provider, id any) string {
			if p := jstr(provider); p != "" && jstr(id) != "" {
				return p + "/" + jstr(id)
			}
			return jstr(id)
		}
		switch typ := e["type"]; kind {
		case kindClaude:
			if m := jstr(msg["model"]); typ == "assistant" && model == "" && m != "<synthetic>" { // that one is an error message
				model = m
			}
			if typ == "api-request" && !sawEffort {
				sawEffort, effort = true, jstr(mapOf(mapOf(e["params"])["output_config"])["effort"])
			}
			return model != "" && sawEffort
		case kindCodex:
			p := mapOf(e["payload"])
			if typ != "turn_context" || p == nil {
				return false
			}
			model = jstr(p["model"])
			effort = cmp.Or(jstr(p["effort"]), jstr(mapOf(mapOf(p["collaboration_mode"])["settings"])["reasoning_effort"]))
			return true
		case kindPi:
			switch {
			case typ == "model_change" && model == "":
				model = withProvider(e["provider"], e["modelId"])
			case typ == "message" && msg["role"] == "assistant" && model == "":
				model = withProvider(msg["provider"], msg["model"])
			case typ == "thinking_level_change" && effort == "":
				effort = jstr(e["thinkingLevel"])
			}
			return model != "" && effort != ""
		default: // the transcript of the ACP bridge
			if typ != "mtty-meta" {
				return false
			}
			model, effort = jstr(e["model"]), jstr(e["effort"])
			return true
		}
	})
	return model, effort
}

// resumeSettings gives the model and the effort that a saved chat used last. One that its agent refuses now is "": the chat
// still starts.
func (h *Hub) resumeSettings(harness, cwd, id string, headless bool) (model, effort string) {
	switch {
	case h.isClaude(harness):
		model, effort = lastSettings(kindClaude, h.transcriptPath(harness, cwd, id))
		if !slices.Contains(claudeEfforts, effort) {
			effort = ""
		}
	case harness == "codex":
		model, effort = lastSettings(kindCodex, h.codexRollout(id))
		// The terminal of Codex runs its own models only.
		if !headless && !slices.ContainsFunc(codexModels(h.home), func(m Msg) bool { return m["id"] == model }) {
			model = ""
		}
	case harness == "pi" || harness == "pimono":
		if f, ok := h.piFiles()[id]; ok && f.harness == harness {
			model, effort = lastSettings(kindPi, f.path)
		}
	case harness == "opencode":
		model, effort = h.openCodeLast(id)
	case harness == "antigravity":
		model, effort = lastSettings("bridge", h.transcriptPath(harness, cwd, id))
	}
	if !modelRe.MatchString(model) {
		model = ""
	}
	if !effortRe.MatchString(effort) {
		effort = ""
	}
	return model, effort
}

func (h *Hub) openCodeLast(id string) (model, effort string) {
	db, err := h.openCodeDB()
	if err != nil {
		return "", ""
	}
	var data string
	var row struct {
		Role, ModelID, ProviderID string
		Model                     struct{ ID, ProviderID, Variant string }
	}
	if db.QueryRow("SELECT data FROM session_message WHERE session_id = ? AND type = 'assistant' ORDER BY seq DESC LIMIT 1", id).Scan(&data) == nil &&
		json.Unmarshal([]byte(data), &row) == nil && row.Model.ID != "" {
		if row.Model.Variant == "default" {
			row.Model.Variant = ""
		}
		return strings.TrimPrefix(row.Model.ProviderID+"/"+row.Model.ID, "/"), row.Model.Variant
	}
	// An older OpenCode.
	if db.QueryRow("SELECT data FROM message WHERE session_id = ? AND json_extract(data, '$.role') = 'assistant' ORDER BY time_created DESC LIMIT 1", id).Scan(&data) == nil &&
		json.Unmarshal([]byte(data), &row) == nil && row.ModelID != "" {
		return strings.TrimPrefix(row.ProviderID+"/"+row.ModelID, "/"), ""
	}
	return "", ""
}

// hermesModel is the model for a new Hermes chat with no pick: the one of the last chat, unless the config of Hermes changed
// after it. The default that Hermes ships costs too much for a small credit.
func (h *Hub) hermesModel() (model string) {
	set, err := os.Stat(filepath.Join(h.home, ".hermes", "config.yaml"))
	if err != nil {
		return ""
	}
	db, err := h.hermesDB()
	if err != nil {
		return ""
	}
	_ = db.QueryRow(`SELECT billing_provider || ':' || model FROM sessions WHERE started_at > ? AND source != 'subagent' AND model != ''
		AND billing_provider != '' ORDER BY started_at DESC LIMIT 1`, float64(set.ModTime().UnixNano())/1e9).Scan(&model)
	if !modelRe.MatchString(model) {
		return ""
	}
	return model
}

// freshPi empties the session folder of a new pi window. The chats in it go to the history first, and the chat resume comes
// back from there: pi goes on with the newest session of its folder.
func (h *Hub) freshPi(harness, statusFile, resume string) error {
	from := h.piFiles()[resume] // before the move: the folder of this window can hold it
	dir := statusFile + ".pi"
	keep := filepath.Join(h.home, ".local/share/mtty", map[string]string{"pi": "pi-history", "pimono": "pimono-history"}[harness])
	var err error
	eachJSONL(dir, 2, func(p string, fi os.FileInfo) {
		to := filepath.Join(keep, filepath.Base(p))
		if old, serr := os.Stat(to); err != nil || piSubagentFile(p) || (serr == nil && old.ModTime().After(fi.ModTime())) {
			return // the kept one is newer: the chat went on in another window
		}
		if err = os.MkdirAll(keep, 0o700); err == nil {
			err = os.Rename(p, to)
		}
		if p == from.path {
			from.path = to
		}
	})
	if err != nil { // the folder has the only copy of a chat
		return err
	}
	if err := os.RemoveAll(dir); err != nil {
		return err
	}
	if resume == "" {
		return nil
	}
	if from.path == "" || from.harness != harness {
		return fmt.Errorf("The file of this chat is gone: %s", resume)
	}
	data, err := os.ReadFile(from.path)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	return writeAtomicFile(filepath.Join(dir, resume), data, 0o600)
}
