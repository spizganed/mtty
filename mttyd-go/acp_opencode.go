package main

import (
	"cmp"
	"database/sql"
	"encoding/json"
	"fmt"
	"maps"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"time"
)

// The subagents of OpenCode in the ACP bridge. Their updates come in the session of the parent with a mark in _meta. They go
// to a transcript of their own, in the form of Claude Code (<chat>/subagents/agent-<id>.jsonl and .meta.json), and never into
// the parent. OpenCode says nothing over ACP when a background subagent ends, and after the turn of the parent it sends no
// more of its steps: the bridge reads those in the database of OpenCode while one works. With no answer there, a turn that
// the parent starts by itself is the sign: a background result woke it.

const acpChildMeta = "opencode/child-session"

type acpKid struct {
	id, dir       string // dir: the subagents folder of the chat; "": no transcripts
	since         int64  // ms: the rows of the database from here on belong to this bridge
	calls         []acpKidCall
	tools         map[string]map[string]any
	kind          string // of the text that still comes: text or thinking
	text          strings.Builder
	said          map[string]bool
	stored        map[string]bool // the texts of the database
	last          string          // the last text
	reply         string          // the id of the reply that its lines belong to
	model, effort string
}

// acpKidCall is a call of the parent that gave the subagent work: the first one, or a follow-up.
type acpKidCall struct {
	tool, name, about, role string // name: agent-<id>, the files of the page
	background, open        bool
}

func (c acpKidCall) meta() map[string]any {
	return map[string]any{"toolUseId": c.tool, "description": c.about, "agentType": c.role, "background": c.background, "finished": !c.open}
}

func (k *acpKid) open() bool {
	return slices.ContainsFunc(k.calls, func(c acpKidCall) bool { return c.open })
}

func (k *acpKid) inBackground() bool {
	return slices.ContainsFunc(k.calls, func(c acpKidCall) bool { return c.open && c.background })
}

// isOpenCodeSub: a call that starts a subagent. OpenCode before 2 names it "task", and its title is the description later.
func isOpenCodeSub(call map[string]any) bool {
	if call["mttyAgent"] != "opencode" {
		return false
	}
	for _, k := range []string{"name", "title"} {
		if s := strings.ToLower(jstr(call[k])); s == "subagent" || s == "task" {
			return true
		}
	}
	return jstr(acpRaw(call)["subagent_type"]) != ""
}

// openCodeChild is the subagent that a map names: {"sessionID": "ses_..."}.
func openCodeChild(m map[string]any) string {
	if id := cmp.Or(jstr(m["sessionID"]), jstr(m["sessionId"])); ceToolIDRe.MatchString(id) {
		return id
	}
	return ""
}

// kidOfLocked gives the subagent that a message is about, or nil. ms: the places of its mark.
func (b *acpBridge) kidOfLocked(ms ...map[string]any) *acpKid {
	if b.preset.Key != "opencode" {
		return nil
	}
	for _, m := range ms {
		c := mapOf(mapOf(m["_meta"])[acpChildMeta])
		if id := jstr(c["id"]); ceToolIDRe.MatchString(id) {
			k := b.kidLocked(id)
			if p := jstr(c["parentID"]); len(k.calls) == 0 && (p == "" || p == b.session) {
				b.matchKidLocked(k, jstr(c["title"]))
			}
			return k
		}
		if id, _, ok := strings.Cut(jstr(m["toolCallId"]), ":"); ok && b.kids[id] != nil {
			return b.kids[id]
		}
		if k := b.kids[jstr(m["sessionId"])]; k != nil {
			return k
		}
	}
	return nil
}

func (b *acpBridge) kidLocked(id string) *acpKid {
	k := b.kids[id]
	if k == nil {
		k = &acpKid{id: id, tools: map[string]map[string]any{}, said: map[string]bool{}, stored: map[string]bool{}, reply: bridgeUUID()}
		if path := b.transcriptPath(b.session); path != "" && !b.notesOnly {
			k.dir = filepath.Join(strings.TrimSuffix(path, ".jsonl"), "subagents")
		}
		if b.kids == nil {
			b.kids = map[string]*acpKid{}
		}
		b.kids[id] = k
	}
	return k
}

// matchKidLocked finds the call of a subagent that works before its call has a result: only the result names it. Two calls that
// fit wait for their results.
func (b *acpBridge) matchKidLocked(k *acpKid, title string) {
	var all, same []string
	for id, call := range b.tools {
		if !isOpenCodeSub(call) || acpDone(call) || b.kidOfCallLocked(id) != nil {
			continue
		}
		all = append(all, id)
		if title != "" && jstr(acpRaw(call)["description"]) == title {
			same = append(same, id)
		}
	}
	if len(same) == 0 {
		same = all
	}
	if len(same) == 1 {
		b.bindKidLocked(k, same[0], b.tools[same[0]])
	}
}

func (b *acpBridge) kidOfCallLocked(tool string) *acpKid {
	for _, k := range b.kids {
		if slices.ContainsFunc(k.calls, func(c acpKidCall) bool { return c.tool == tool }) {
			return k
		}
	}
	return nil
}

// bindKidLocked gives a call its page. A follow-up shows the whole transcript too, as in Claude Code.
func (b *acpBridge) bindKidLocked(k *acpKid, tool string, call map[string]any) {
	raw := acpRaw(call)
	if openCodeChild(raw) != "" {
		if len(k.calls) > 0 {
			b.readKidLocked(k)
		}
		at, _ := call["at"].(float64)
		k.since = int64(at)
	}
	c := acpKidCall{tool: tool, name: "agent-" + k.id, about: jstr(acpToolOf(call).input["description"]), role: cmp.Or(jstr(raw["agent"]), jstr(raw["subagent_type"])), open: true}
	if k.dir != "" {
		for n := 2; pathExists(filepath.Join(k.dir, c.name+".meta.json")); n++ {
			c.name = fmt.Sprintf("agent-%s-%d", k.id, n)
		}
		if c.name != "agent-"+k.id {
			_ = os.Symlink("agent-"+k.id+".jsonl", filepath.Join(k.dir, c.name+".jsonl"))
		}
	}
	k.calls = append(k.calls, c)
	b.saveKidLocked(k, c)
	if s := strings.TrimSpace(jstr(raw["prompt"])); s != "" {
		b.kidLineLocked(k, "user", s)
	}
	b.emit(map[string]any{"type": "system", "subtype": "task_started", "task_id": k.id, "tool_use_id": tool, "task_type": "local_agent", "description": c.about})
}

func (b *acpBridge) saveKidLocked(k *acpKid, c acpKidCall) {
	if k.dir == "" {
		return
	}
	err := os.MkdirAll(k.dir, 0o700)
	if err == nil {
		err = ceWriteJSONAtomic(filepath.Join(k.dir, c.name+".meta.json"), c.meta())
	}
	if err != nil {
		_, _ = fmt.Fprintf(b.errw, "subagent %s: %v\n", k.id, err)
	}
}

// kidCallLocked looks at a call of the parent that starts a subagent. ended: its result came now. It gives the text of the
// result, in the words of Claude Code when the subagent works on.
func (b *acpBridge) kidCallLocked(id string, call map[string]any, ended bool, text string) string {
	meta := mapOf(mapOf(call["rawOutput"])["metadata"])
	k := b.kidOfCallLocked(id)
	if sid := cmp.Or(openCodeChild(meta), openCodeChild(acpRaw(call))); k == nil && sid != "" {
		k = b.kidLocked(sid)
		b.bindKidLocked(k, id, call)
	}
	if k == nil || !ended {
		return text
	}
	if call["status"] == "failed" {
		b.endKidLocked(k, "failed", id)
		return text
	}
	if meta["status"] != "running" {
		if k.flush(b); k.last == "" || !strings.Contains(text, k.last) {
			b.kidSayLocked(k, "text", text)
		}
		b.endKidLocked(k, "completed", "")
		return text
	}
	i := slices.IndexFunc(k.calls, func(c acpKidCall) bool { return c.tool == id })
	if k.calls[i].open {
		k.calls[i].background = true
		b.saveKidLocked(k, k.calls[i])
		if !b.kidWatch {
			b.kidWatch = true
			go b.watchKids()
		}
	}
	return "Async agent launched: " + k.calls[i].about
}

// ---- the transcript of a subagent ----

func (b *acpBridge) kidLineLocked(k *acpKid, typ string, content any) {
	if k.dir == "" {
		return
	}
	msg := map[string]any{"role": typ, "content": content}
	line := map[string]any{"timestamp": bridgeNow(), "isSidechain": true, "uuid": bridgeUUID(), "type": typ, "cwd": b.cwd, "message": msg}
	if typ == "assistant" {
		if k.model == "" {
			k.model, k.effort = (&Hub{home: b.home}).openCodeLast(k.id)
		}
		model, effort := k.model, k.effort
		if model == "" { // a subagent with no model of its own runs on the one of the chat
			if model = b.model; b.effortOpt != nil {
				effort = b.effortOpt.current
			}
		}
		msg["id"], msg["model"], msg["usage"], line["effort"] = k.reply, model, map[string]any{}, effort
	}
	data, err := encodeJSON(line)
	if err == nil {
		err = os.MkdirAll(k.dir, 0o700)
	}
	if err == nil {
		var f *os.File
		if f, err = os.OpenFile(filepath.Join(k.dir, "agent-"+k.id+".jsonl"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600); err == nil {
			_, err = f.Write(append(data, '\n'))
			_ = f.Close()
		}
	}
	if err != nil {
		_, _ = fmt.Fprintf(b.errw, "subagent %s: %v\n", k.id, err)
	}
}

// kidSayLocked writes a text once: it can come over ACP and from the database.
func (b *acpBridge) kidSayLocked(k *acpKid, kind, text string) {
	text = strings.TrimSpace(text)
	if text == "" || k.said[kind+text] {
		return
	}
	k.said[kind+text] = true
	key := "text"
	if kind == "thinking" {
		key = "thinking"
	} else {
		k.last = text
	}
	b.kidLineLocked(k, "assistant", []any{map[string]any{"type": kind, key: text}})
}

// flush writes the text that came so far. The end of a turn can cut it: then the database had the whole.
func (k *acpKid) flush(b *acpBridge) {
	text, kind := strings.TrimSpace(k.text.String()), k.kind
	k.text.Reset()
	k.kind = ""
	for s := range k.stored {
		if strings.HasPrefix(s, kind+text) {
			return
		}
	}
	b.kidSayLocked(k, kind, text)
}

func (b *acpBridge) kidUpdateLocked(k *acpKid, u map[string]any) {
	switch kind := jstr(u["sessionUpdate"]); kind {
	case "agent_message_chunk", "agent_thought_chunk":
		what := map[string]string{"agent_message_chunk": "text", "agent_thought_chunk": "thinking"}[kind]
		if what != k.kind {
			k.flush(b)
			k.kind = what
		}
		k.text.WriteString(jstr(mapOf(u["content"])["text"]))
	case "tool_call", "tool_call_update":
		if title := jstr(mapOf(mapOf(u["_meta"])[acpChildMeta])["title"]); title != "" {
			u = maps.Clone(u)
			if s, ok := u["title"].(string); ok {
				u["title"] = strings.TrimPrefix(s, title+": ")
			}
		}
		k.flush(b)
		b.kidToolLocked(k, u)
	}
}

func (b *acpBridge) kidToolLocked(k *acpKid, u map[string]any) {
	id := jstr(u["toolCallId"])
	prev := k.tools[id]
	if id == "" || acpDone(prev) {
		return
	}
	call := acpMerge(prev, u)
	call["mttyAgent"] = "opencode"
	k.tools[id] = call
	if call["status"] == "pending" { // its input comes later
		return
	}
	if t := acpToolOf(call); prev == nil || prev["status"] == "pending" || !reflect.DeepEqual(t, acpToolOf(prev)) {
		b.kidLineLocked(k, "assistant", []any{map[string]any{"type": "tool_use", "id": id, "name": t.name, "input": t.input}})
	}
	if acpDone(call) {
		b.kidResultLocked(k, id, acpResultText(call), call["status"] == "failed")
	}
}

func (b *acpBridge) kidResultLocked(k *acpKid, id, text string, failed bool) {
	b.kidLineLocked(k, "user", []any{map[string]any{"type": "tool_result", "tool_use_id": id, "content": text, "is_error": failed}})
	k.reply = bridgeUUID()
}

// ---- the database of OpenCode ----

const (
	kidUnknown = iota // no answer from the database
	kidWorks
	kidDone
)

type kidEvent struct {
	kind, text string
	call       map[string]any
}

type kidSnap struct {
	state  int
	events []kidEvent
}

// openCodeContext tells what the last reply of the chat read, from the database of OpenCode: ACP names no context when a chat opens again,
// and never the part that came from the cache. OpenCode does not know how long its provider keeps a cache, so there is no clock.
func (b *acpBridge) openCodeContext(id string) {
	if b.preset.Key != "opencode" {
		return
	}
	db, err := (&Hub{home: b.home}).openCodeDB()
	if err != nil {
		return
	}
	var in, read, write sql.NullFloat64
	if db.QueryRow(`SELECT json_extract(data, '$.tokens.input'), json_extract(data, '$.tokens.cache.read'), json_extract(data, '$.tokens.cache.write')
		FROM session_message WHERE session_id = ? AND type = 'assistant' AND json_extract(data, '$.tokens.output') > 0 ORDER BY seq DESC LIMIT 1`, id).Scan(&in, &read, &write) != nil {
		return
	}
	used := in.Float64 + read.Float64 + write.Float64
	if used <= 0 {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.session != id {
		return
	}
	b.ctxCached = read.Float64 / used
	b.contextLocked(cmp.Or(b.ctxUsed, used))
}

// queryKid reads what ACP did not send from OpenCode's database without holding b.mu.
func (b *acpBridge) queryKid(id string, since int64) kidSnap {
	db, err := (&Hub{home: b.home}).openCodeDB()
	if err != nil {
		return kidSnap{state: kidUnknown}
	}
	// OpenCode notes when a chat rests. Read first: all that it wrote before is in the messages then.
	var busy, idle sql.NullInt64
	_ = db.QueryRow("SELECT time_busy, time_idle FROM session_v2 WHERE id = ?", id).Scan(&busy, &idle)
	rests := idle.Int64 >= max(busy.Int64, since) && idle.Int64 > 0
	parts := openCodeParts(db, id)
	rows, err := db.Query("SELECT id, type, data FROM session_message WHERE session_id = ? AND type IN ('user', 'assistant') AND time_created >= ? ORDER BY seq", id, since)
	if err != nil {
		return kidSnap{state: kidUnknown}
	}
	defer rows.Close()
	snap := kidSnap{state: kidWorks}
	for rows.Next() {
		var mid, typ, data string
		var m map[string]any
		if rows.Scan(&mid, &typ, &data) != nil || json.Unmarshal([]byte(data), &m) != nil {
			snap.state = kidUnknown
			return snap
		}
		if snap.state = kidWorks; typ != "assistant" {
			continue
		}
		out, _ := ceAsFloat(mapOf(m["tokens"])["output"])
		over := rests || out > 0 || m["error"] != nil // OpenCode counts the tokens at the end of a reply
		list, tools := listOf(m["content"]), false
		if len(list) == 0 {
			list = parts[mid]
		}
		for i, x := range list {
			item := mapOf(x)
			switch item["type"] {
			case "text", "reasoning":
				if kind := map[bool]string{true: "text", false: "thinking"}[item["type"] == "text"]; over || i < len(list)-1 {
					snap.events = append(snap.events, kidEvent{kind: kind, text: strings.TrimSpace(jstr(item["text"]))})
				}
			case "tool":
				tools = true
				snap.events = append(snap.events, kidEvent{call: openCodeCall(id, item)})
			}
		}
		if over && (!tools || m["error"] != nil) {
			snap.state = kidDone
		}
	}
	if rests {
		snap.state = kidDone
	}
	if rows.Err() != nil {
		snap.state = kidUnknown
		return snap
	}
	return snap
}

func (b *acpBridge) applyKidLocked(k *acpKid, snap kidSnap) int {
	for _, ev := range snap.events {
		if ev.call != nil {
			b.kidToolLocked(k, ev.call)
		} else {
			k.stored[ev.kind+ev.text] = true
			b.kidSayLocked(k, ev.kind, ev.text)
		}
	}
	return snap.state
}

// readKidLocked adds what ACP did not send, and tells if the subagent still works.
func (b *acpBridge) readKidLocked(k *acpKid) int {
	return b.applyKidLocked(k, b.queryKid(k.id, k.since))
}

// openCodeCall gives a tool of the database as an ACP call.
func openCodeCall(kid string, item map[string]any) map[string]any {
	st, name := mapOf(item["state"]), jstr(item["name"])
	call := map[string]any{"toolCallId": kid + ":" + jstr(item["id"]), "status": "in_progress", "rawInput": st["input"]}
	if name != "" {
		call["name"], call["title"] = name, name
	}
	if name == "shell" || name == "bash" {
		call["kind"] = "execute"
	}
	text := cmp.Or(jstr(st["output"]), joinContentText(st["content"]))
	switch st["status"] {
	case "completed":
		call["status"] = "completed"
	case "error":
		call["status"] = "failed"
		text = cmp.Or(jstr(mapOf(st["error"])["message"]), text)
	case "pending", "streaming":
		call["status"] = "pending"
	}
	if text != "" {
		call["content"] = []any{map[string]any{"type": "content", "content": map[string]any{"type": "text", "text": text}}}
	}
	return call
}

// ---- the end of a subagent ----

func (b *acpBridge) backgroundKidsLocked() (out []*acpKid) {
	for _, id := range slices.Sorted(maps.Keys(b.kids)) {
		if b.kids[id].inBackground() {
			out = append(out, b.kids[id])
		}
	}
	return out
}

// watchKids follows the background subagents in the database until none works.
func (b *acpBridge) watchKids() {
	type kidRef struct {
		k     *acpKid
		id    string
		since int64
	}
	tick := time.NewTicker(envDuration(b.env, "MTTY_AGY_POLL_MS", agyPoll))
	defer tick.Stop()
	for {
		select {
		case <-b.done:
			return
		case <-tick.C:
		}
		b.mu.Lock()
		bg := b.backgroundKidsLocked()
		refs := make([]kidRef, len(bg))
		for i, k := range bg {
			refs[i] = kidRef{k: k, id: k.id, since: k.since}
		}
		b.mu.Unlock()

		snaps := make([]kidSnap, len(refs))
		for i, r := range refs {
			snaps[i] = b.queryKid(r.id, r.since)
		}

		b.mu.Lock()
		for i, r := range refs {
			if r.k.inBackground() && r.k.since == r.since {
				if b.applyKidLocked(r.k, snaps[i]) == kidDone {
					b.endKidLocked(r.k, "completed", "")
				}
			}
		}
		b.kidWatch = len(b.backgroundKidsLocked()) > 0
		on := b.kidWatch
		b.mu.Unlock()
		if !on {
			return
		}
	}
}

// ownTurnLocked: the parent works with no message of the user, so a background result woke it.
func (b *acpBridge) ownTurnLocked() {
	b.ownTurn = true
	kids := b.backgroundKidsLocked()
	for _, k := range kids {
		state := b.readKidLocked(k)
		working := slices.ContainsFunc(slices.Collect(maps.Values(k.tools)), func(c map[string]any) bool { return !acpDone(c) })
		said := k.kind == "text" && strings.TrimSpace(k.text.String()) != "" && !working
		if state == kidDone || (state == kidUnknown && (said || len(kids) == 1)) {
			b.endKidLocked(k, "completed", "")
		}
	}
}

// endKidLocked ends the calls of a subagent (tool: only that one). status: completed, failed or stopped.
func (b *acpBridge) endKidLocked(k *acpKid, status, tool string) {
	if !k.open() {
		return
	}
	if tool == "" || !slices.ContainsFunc(k.calls, func(c acpKidCall) bool { return c.open && c.tool != tool }) {
		k.flush(b)
		for _, id := range slices.Sorted(maps.Keys(k.tools)) {
			if call := k.tools[id]; !acpDone(call) {
				if call["status"] != "pending" {
					b.kidResultLocked(k, id, map[bool]string{true: "Stopped"}[status == "stopped"], status != "completed")
				}
				k.tools[id] = acpMerge(call, map[string]any{"status": "failed"})
			}
		}
		b.cancelPermsLocked(func(p acpPendingPerm) bool { return p.kid == k.id })
	}
	for i, c := range k.calls {
		if !c.open || (tool != "" && c.tool != tool) {
			continue
		}
		k.calls[i].open = false
		b.saveKidLocked(k, k.calls[i])
		b.emit(map[string]any{"type": "system", "subtype": "task_notification", "task_id": k.id, "tool_use_id": c.tool, "status": status})
		if c.background {
			b.kidNoticeLocked(c.tool, c.about, status)
		}
	}
}

func (b *acpBridge) kidNoticeLocked(tool, about, status string) {
	b.agyNoticeLocked(tool, status, `Agent "`+oneLine(about, 200)+`" `+map[bool]string{true: "finished", false: "was stopped"}[status == "completed"])
}

// stopKidsLocked: a Stop, /new or the end of the bridge.
func (b *acpBridge) stopKidsLocked() {
	for _, id := range slices.Sorted(maps.Keys(b.kids)) {
		b.endKidLocked(b.kids[id], "stopped", "")
	}
}

// lostKidsLocked: a bridge that Android killed ended no subagent. A chat that opens again does it.
func (b *acpBridge) lostKidsLocked() {
	path := b.transcriptPath(b.session)
	if path == "" || b.notesOnly || b.preset.Key != "opencode" {
		return
	}
	dir := filepath.Join(strings.TrimSuffix(path, ".jsonl"), "subagents")
	list, _ := os.ReadDir(dir)
	for _, e := range list {
		if !strings.HasSuffix(e.Name(), ".meta.json") {
			continue
		}
		file := filepath.Join(dir, e.Name())
		m := ceReadJSONMap(file)
		tool := jstr(m["toolUseId"])
		if tool == "" || m["finished"] == true || b.kidOfCallLocked(tool) != nil {
			continue
		}
		m["finished"] = true
		if ceWriteJSONAtomic(file, m) == nil && m["background"] == true {
			b.kidNoticeLocked(tool, jstr(m["description"]), "stopped")
		}
	}
}
