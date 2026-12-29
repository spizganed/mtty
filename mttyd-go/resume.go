package main

import (
	"bufio"
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"time"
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
			if s := jstr(e["effort"]); typ == "assistant" && !sawEffort && s != "" && !isTruthy(e["isSidechain"]) {
				sawEffort, effort = true, s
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
		effort = h.keptEffort(harness, model, effort)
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

// The way back to before a message of a chat (`rewind-chat`). The old chat stays whole in the history.

// chatPoint is the place of a message in its chat file.
type chatPoint struct {
	file string
	end  int64  // where its line starts
	some bool   // the chat has a message before it
	text string // its words with no spaces
	same int    // how many messages from here on have these words, itself too
	// pi: the entry before it in the file, and the one that it answers.
	last, parent string
}

// chatPointOf finds the message with the id item (parseChatLine: the id of its line, and a number for a part of it).
func chatPointOf(file, item string) (chatPoint, error) {
	p := chatPoint{file: file}
	f, err := os.Open(file)
	if err != nil {
		return p, err
	}
	defer f.Close()
	in := bufio.NewReader(f)
	for at := int64(0); ; {
		line, err := in.ReadBytes('\n')
		var e map[string]any
		if bytes.Contains(line, []byte(`"user"`)) || bytes.Contains(line, []byte(`"assistant"`)) || bytes.Contains(line, []byte(`"parentId"`)) || bytes.Contains(line, []byte(`"attachment"`)) {
			_ = json.Unmarshal(line, &e)
		}
		typ, id := jstr(e["type"]), jstr(e["uuid"])
		if id == "" && typ != "session" { // that one is the head of a pi file
			id = jstr(e["id"])
		}
		talks := (typ == "user" || typ == "assistant" || typ == "message") && !isTruthy(e["isMeta"])
		switch {
		case p.same > 0:
			if talks && userWords(e) == p.text {
				p.same++
			}
		case id != "" && (item == id || strings.HasPrefix(item, id+".")):
			p.end, p.same, p.text, p.parent = at, 1, userWords(e), jstr(e["parentId"])
		default:
			p.some = p.some || talks
			p.last = cmp.Or(id, p.last)
		}
		at += int64(len(line))
		if err == io.EOF {
			break
		} else if err != nil {
			return p, err
		}
	}
	if p.same == 0 {
		return p, errors.New("This message is not in the chat any more.")
	}
	return p, nil
}

// userWords is the text of a message of the user with no spaces. "": the line is none.
func userWords(e map[string]any) string {
	msg := mapOf(e["message"])
	if jstr(msg["role"]) != "user" {
		return ""
	}
	text := jstr(msg["content"])
	for _, b := range listOf(msg["content"]) {
		text += jstr(mapOf(b)["text"])
	}
	return strings.Join(strings.Fields(text), "")
}

// copyHead writes the chat before p to the file to. edit changes each line.
func (p chatPoint) copyHead(to string, edit func([]byte) []byte) error {
	f, err := os.Open(p.file)
	if err != nil {
		return err
	}
	defer f.Close()
	if err := os.MkdirAll(filepath.Dir(to), 0o700); err != nil {
		return err
	}
	out, err := os.CreateTemp(filepath.Dir(to), ".tmp-*") // a chat can be too long for the memory of a phone
	if err != nil {
		return err
	}
	defer os.Remove(out.Name())
	defer out.Close()
	in, w := bufio.NewReader(io.LimitReader(f, p.end)), bufio.NewWriter(out)
	for {
		line, err := in.ReadBytes('\n')
		_, _ = w.Write(edit(line)) // Flush gives its error
		if err == io.EOF {
			break
		} else if err != nil {
			return err
		}
	}
	if err := w.Flush(); err != nil {
		return err
	}
	if err := out.Close(); err != nil {
		return err
	}
	return os.Rename(out.Name(), to)
}

// chatBefore makes a saved chat of what s has before the message p, and gives its id and its file. id "": the agent has no way for it.
func (h *Hub) chatBefore(s *SessionInfo, p chatPoint) (id, file string, err error) {
	old := strings.TrimSuffix(filepath.Base(p.file), ".jsonl")
	rename := func(line []byte) []byte {
		return bytes.Replace(line, []byte(`"sessionId":"`+old+`"`), []byte(`"sessionId":"`+id+`"`), 1)
	}
	switch {
	case h.isClaude(s.Window):
		// Claude Code only adds to a chat file, so this is the chat as it was then. Its own --resume-session-at makes the file with the
		// first message: until then the app would show an empty chat.
		id = newUUID()
		file = h.transcriptPath(s.Window, s.Path, id)
	case s.Window == "pi" || s.Window == "pimono":
		if p.parent != p.last { // the chat has branches: the file before the message is not its past
			return "", "", nil
		}
		uid, at := newUUID(), time.Now().UTC()
		id = strings.Replace(at.Format("2006-01-02T15-04-05.000Z"), ".", "-", 1) + "_" + uid + ".jsonl"
		file = filepath.Join(h.home, ".local/share/mtty", s.Window+"-history", id)
		rename = func(line []byte) []byte {
			var head map[string]any
			if !bytes.Contains(line, []byte(`"session"`)) || json.Unmarshal(line, &head) != nil || head["type"] != "session" {
				return line
			}
			head["id"] = uid
			b, _ := encodeJSON(head)
			return append(b, '\n')
		}
	case s.Window == "opencode":
		if id, err = h.openCodeFork(s, old, p); err != nil {
			h.logError("OpenCode fork", err.Error())
			return "", "", nil
		}
		file = h.transcriptPath(s.Window, s.Path, id)
	default:
		return "", "", nil
	}
	return id, file, p.copyHead(file, rename)
}

// openCodeFork lets OpenCode copy its chat up to before the message p. It needs OpenCode 2.
func (h *Hub) openCodeFork(s *SessionInfo, chat string, p chatPoint) (string, error) {
	db, err := h.openCodeDB()
	if err != nil {
		return "", err
	}
	rows, err := db.Query("SELECT id, data FROM session_message WHERE session_id = ? AND type = 'user' ORDER BY seq DESC", chat)
	if err != nil {
		return "", err
	}
	defer rows.Close()
	before, left := "", p.same
	for left > 0 && rows.Next() {
		var id, data string
		var msg struct{ Text string }
		if err := rows.Scan(&id, &data); err != nil {
			return "", err
		}
		if json.Unmarshal([]byte(data), &msg) == nil && strings.Join(strings.Fields(msg.Text), "") == p.text {
			before = id
			left--
		}
	}
	if left > 0 {
		return "", errors.New("the message is not in its database")
	}
	body, _ := encodeJSON(Msg{"before": before})
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	cmd := exec.CommandContext(ctx, "sh", "-c", `exec opencode "$@"`, "opencode", "api", "session.fork", "--param", "sessionID="+chat, "-d", string(body), "--standalone")
	cmd.Dir, cmd.Env = s.Path, h.sessionEnv(s.Name, s.StatusFile)
	out, err := cmd.Output()
	var r struct{ Data struct{ ID string } }
	if err == nil {
		err = json.Unmarshal(out, &r)
	}
	if err == nil && (!resumeIDRe.MatchString(r.Data.ID) || r.Data.ID == chat) {
		err = errors.New("it gave no new chat")
	}
	return r.Data.ID, err
}

// chatAtRest gives a session whose chat can go back now.
func (h *Hub) chatAtRest(name string) (*SessionInfo, error) {
	s := h.sessionByName(name)
	switch {
	case s == nil:
		return nil, errors.New("The chat is closed.")
	case !s.Headless || s.Window == "shell":
		return nil, errors.New("A terminal chat cannot go back here.")
	case h.outsideMark(s) != nil:
		return nil, errors.New("Another program has this chat open.")
	}
	ps := h.pty.get(name)
	if s.Busy || (ps != nil && h.helpersOf(ps) > 0) {
		return nil, errors.New("Wait until the agent has finished.")
	}
	if len(h.queue.list(name)) > 0 {
		return nil, errors.New("Messages still wait in this chat. Send or remove them first.")
	}
	return s, nil
}

// rewindChat starts the chat of a session again from before the message `item`, with the same settings, in the place of the old one. An
// agent with no way for that gets `text`, the messages before it as words. With `id` the files go back to that checkpoint first.
func (h *Hub) rewindChat(m Msg) Msg {
	name := m.Str("session")
	r := Msg{"t": "rewound-chat", "session": name, "count": 0}
	fail := func(err error) Msg { r["error"] = err.Error(); return r }
	s, err := h.chatAtRest(name)
	if err != nil {
		return fail(err)
	}
	files := h.chat.transcripts(*s)
	if len(files) == 0 {
		return fail(errors.New("This message is not in the chat any more."))
	}
	p, err := chatPointOf(files[0], m.Str("item"))
	if err != nil {
		return fail(err)
	}
	if id := m.Str("id"); id != "" {
		undo, n, err := h.checkpointRewind(name, id, m.Str("now"))
		if err != nil {
			return fail(err)
		}
		r["undo"], r["count"] = undo, n
		h.noteRewind(name, id, undo) // until the chat went back too
	}
	id, file := "", ""
	if p.some {
		if id, file, err = h.chatBefore(s, p); err != nil {
			return fail(err)
		}
	}
	if id != "" { // before the start: that sends the chat
		h.tieSentPics(*s)
		h.shareSentPics(convOf(files[0]), convOf(id))
	}
	start := Msg{"name": name, "cwd": s.Path, "harness": s.Window, "headless": true, "guard": pathExists(s.StatusFile + ".guard"), "resume": id}
	if p.some && id == "" {
		start["text"] = m.Str("text")
	}
	mode, model, effort := "", "", ""
	if ps := h.pty.get(name); ps != nil {
		ps.stream.mu.Lock()
		mode, model, effort = ps.stream.appMode(), ps.stream.model, ps.stream.effort
		ps.stream.mu.Unlock()
	}
	// A program that was only opened again has not named them yet.
	old, _ := chatIDOf(s.JSONLFile).(string)
	if mode = cmp.Or(mode, h.keptChatMode(old)); !modelRe.MatchString(model) {
		model, effort = h.resumeSettings(s.Window, s.Path, old, true)
	}
	start["mode"], start["bypass"], start["model"], start["effort"] = mode, mode == "bypassPermissions", model, h.keptEffort(s.Window, model, effort)
	// A message can have come meanwhile.
	if _, err = h.chatAtRest(name); err == nil {
		_, err = h.startSession(start, name)
	}
	if err != nil {
		if file != "" {
			_ = os.Remove(file)
		}
		return fail(err)
	}
	h.keepChatMode(id, mode)
	h.chat.forgetOther(name, id) // the limit and the pause of the old chat
	if r["undo"] != nil {
		h.rewoundMu.Lock()
		delete(h.rewound, name)
		h.rewoundMu.Unlock()
	}
	h.BroadcastSessions()
	return r
}
