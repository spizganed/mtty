package main

import (
	"bytes"
	"cmp"
	"encoding/json"
	"fmt"
	"math"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

// Antigravity (agy) in the ACP bridge: its own tools, and what it leaves running after a turn. A subagent works on after its
// call, a slow command goes on as a background task, and a timer waits. agy says nothing over ACP when one of them ends: it
// writes a message to the files of the chat (<brain>/<chat>/.system_generated), so the bridge looks there while one is open.
// It starts no turn for that: a turn of its own would spend quota.

const (
	agyPoll = 3 * time.Second
	agyLag  = 10 * time.Second // agy writes the end of a turn a moment after the bridge does
)

var (
	reAgyID    = regexp.MustCompile(`^[0-9A-Za-z_-]{1,100}$`)
	reBgTask   = regexp.MustCompile(`(?m)^Tool is running as a background task with task id: (\S+)`)
	reBgLog    = regexp.MustCompile(`Task logs are available at: file://(\S+)`)
	reAgyIdle  = regexp.MustCompile(`^Subagent ([A-Za-z0-9_-]+) has gone idle\.(?: This was the subagent's most recent response: ((?s:.*)))?`)
	reAgyEnd   = regexp.MustCompile(`^Task id "([^"]+)" (finished|was canceled) with result:\n?(?:Command exited with code ([0-9]+)\.)?`)
	reAgyForce = regexp.MustCompile(`(?i)All your subagents and background tasks have been stopped`)
)

// ---- the tools of agy ----

// agyTool gives the tools of agy that have a card of their own in the app.
func agyTool(call, raw map[string]any) (acpTool, bool) {
	switch {
	case isAgyTool(call, "schedule"):
		return acpTool{"CronCreate", agySchedule(raw, call["at"])}, true
	case isAgyTool(call, "manage_task"):
		id := jstr(raw["TaskId"])
		if agyKills(raw) {
			return acpTool{"KillShell", map[string]any{"shell_id": id}}, true
		}
		return acpTool{"BashOutput", map[string]any{"bash_id": cmp.Or(id, "all")}}, true
	case isAgyTool(call, "send_message"):
		return acpTool{"SendMessage", map[string]any{"to": raw["Recipient"], "message": raw["Message"]}}, true
	case isAgyTool(call, "define_subagent"):
		return acpTool{"Set up a subagent", map[string]any{"description": raw["Name"], "prompt": raw["Description"]}}, true
	case isAgyTool(call, "manage_subagents"):
		return acpTool{"Check subagents", map[string]any{"description": raw["Action"]}}, true
	}
	return acpTool{}, false
}

func agyKills(raw map[string]any) bool { return strings.EqualFold(jstr(raw["Action"]), "kill") }

// agySchedule is the CronCreate input of a schedule call. at: the time of the call (ms); a timer counts from it.
func agySchedule(raw map[string]any, at any) map[string]any {
	in := map[string]any{"prompt": jstr(raw["Prompt"]), "recurring": false}
	if cron := jstr(raw["CronExpression"]); cron != "" {
		in["recurring"], in["cron"] = true, cron
		return in
	}
	s, _ := ceAsFloat(raw["DurationSeconds"])
	s = max(s, 0)
	if in["after"] = jstr(s) + " s"; s >= 60 {
		mins := int(math.Round(s / 60))
		if in["after"] = fmt.Sprintf("%d min", mins); mins >= 60 {
			in["after"] = fmt.Sprintf("%d h %02d min", mins/60, mins%60)
		}
	}
	if t, _ := at.(float64); t > 0 {
		in["next"] = jstr(math.Trunc(t + s*1000))
	}
	return in
}

// agySteps is the checklist of agy (update_steps) as the entries of an ACP plan, or nil.
func agySteps(call map[string]any) []any {
	steps, ok := acpRaw(call)["steps"].([]any)
	if !ok || !isAgyTool(call, "update_steps") {
		return nil
	}
	out := []any{}
	for _, x := range steps {
		s := mapOf(x)
		status := jstr(s["status"])
		switch status {
		case "done", "complete", "failed", "skipped": // the card has no failed step: it is over, and the chat says why
			status = "completed"
		case "running", "active":
			status = "in_progress"
		}
		out = append(out, map[string]any{"content": jstr(s["title"]), "status": status})
	}
	return out
}

// acpOutput is the text of a call as the agent sent it.
func acpOutput(call map[string]any) string {
	if s, ok := mapOf(call["rawOutput"])["output"].(string); ok {
		return s
	}
	var text strings.Builder
	for _, x := range listOf(call["content"]) {
		if c := mapOf(x); c["type"] == "content" && mapOf(c["content"])["type"] == "text" {
			text.WriteString(jstr(mapOf(c["content"])["text"]))
		}
	}
	return text.String()
}

// agyTaskID is the background task that the output of a call names, or "".
func agyTaskID(call map[string]any) string {
	if m := reBgTask.FindStringSubmatch(acpOutput(call)); m != nil {
		return m[1]
	}
	return ""
}

// agyBackground is the task of a command that agy sent to the background, or "".
func agyBackground(call map[string]any) string {
	if isAgyTool(call, "schedule") { // its result has the same words
		return ""
	}
	return agyTaskID(call)
}

// agyJobID is the id of a scheduled job for the app: "c1/task-263" is "task263".
func agyJobID(call map[string]any) string {
	id := cmp.Or(agyTaskID(call), jstr(call["toolCallId"]))
	digits := strings.Map(func(r rune) rune {
		if r >= '0' && r <= '9' {
			return r
		}
		return -1
	}, id[strings.LastIndexByte(id, '/')+1:])
	return "task" + cmp.Or(digits, "0")
}

// agyResult is the result of a call in the words of Claude Code when it left something running, or "".
func agyResult(call map[string]any) string {
	if isAgyTool(call, "schedule") {
		in := agySchedule(acpRaw(call), call["at"])
		if in["recurring"] == true {
			return fmt.Sprintf("Scheduled recurring job %s (%s)", agyJobID(call), in["cron"])
		}
		return fmt.Sprintf("Scheduled one-shot job %s (After %s)", agyJobID(call), in["after"])
	}
	id := agyBackground(call)
	if id == "" {
		return ""
	}
	text := "Command running in background with ID: " + id + "."
	if m := reBgLog.FindStringSubmatch(acpOutput(call)); m != nil {
		log := m[1]
		if p, err := url.PathUnescape(log); err == nil {
			log = p
		}
		text += " Output is being written to: " + log
	}
	return text
}

// ---- what runs after a turn ----

// agyTask is a background command, or a scheduled job (cron: its id for the app).
type agyTask struct {
	id, tool, command, cron string
	at, until               int64 // ms; until: a timer rang by then, 0: no end is known
}

// agyLeftLocked notes what a call that ended well leaves running, and tells mttyd with the frames of Claude Code.
func (b *acpBridge) agyLeftLocked(id string, call map[string]any, first bool) {
	raw := acpRaw(call)
	at, _ := call["at"].(float64)
	task := agyTask{id: agyTaskID(call), tool: id, at: int64(at)}
	add := func() bool {
		if task.id == "" || slices.ContainsFunc(b.tasks, func(t agyTask) bool { return t.id == task.id }) {
			return false
		}
		b.tasks = append(b.tasks, task)
		return true
	}
	switch {
	case isAgyTool(call, "schedule"):
		in := agySchedule(raw, call["at"])
		next, _ := ceAsFloat(in["next"])
		task.cron = agyJobID(call)
		o := map[string]any{"type": "system", "subtype": "cron_scheduled", "id": task.cron, "tool_use_id": id, "once": in["recurring"] != true, "next": int64(next)}
		if task.id != "" {
			o["task_id"] = task.id
		}
		if in["recurring"] != true {
			task.until = int64(next) + time.Minute.Milliseconds()
		}
		b.emit(o)
		add()
	case isAgyTool(call, "manage_task") && agyKills(raw) && jstr(raw["TaskId"]) != "":
		tid := jstr(raw["TaskId"])
		if !b.endTaskLocked(tid, "stopped", "") {
			b.emit(map[string]any{"type": "system", "subtype": "cron_cancelled", "id": tid})
		}
	case isAgyTool(call, "invoke_subagent"):
		if first {
			b.subs[id] = true
		}
	default:
		if task.command = jstr(acpToolOf(call).input["command"]); add() {
			b.emit(map[string]any{"type": "system", "subtype": "task_started", "task_id": task.id, "tool_use_id": id, "task_type": "local_bash", "is_backgrounded": true})
		}
	}
	b.watchAgyLocked()
}

// endTaskLocked ends the mark of a task. status: completed, failed or stopped. False: it is not open.
func (b *acpBridge) endTaskLocked(id, status, code string) bool {
	i := slices.IndexFunc(b.tasks, func(t agyTask) bool { return t.id == id })
	if i < 0 {
		return false
	}
	t := b.tasks[i]
	b.tasks = slices.Delete(b.tasks, i, i+1)
	if t.cron != "" {
		b.emit(map[string]any{"type": "system", "subtype": "cron_cancelled", "id": t.cron})
		return true
	}
	b.emit(map[string]any{"type": "system", "subtype": "task_notification", "task_id": id, "tool_use_id": t.tool, "status": status})
	how := map[string]string{"stopped": "was stopped", "failed": "failed (exit code " + code + ")"}[status]
	b.agyNoticeLocked(t.tool, status, `Background command "`+oneLine(t.command, 200)+`" `+cmp.Or(how, "completed"))
	return true
}

// agyNoticeLocked is the line of the transcript that ends the card of a call.
func (b *acpBridge) agyNoticeLocked(tool, status, text string) {
	if status != "" {
		status = "<status>" + status + "</status>"
	}
	b.lineLocked("user", "<task-notification><tool-use-id>"+tool+"</tool-use-id>"+status+"<summary>"+
		strings.ReplaceAll(strings.Join(strings.Fields(text), " "), "<", "‹")+"</summary></task-notification>")
}

// dropAgyLocked: /new. The tasks belong to the old chat, and nobody reads its files any more.
func (b *acpBridge) dropAgyLocked() {
	for len(b.tasks) > 0 {
		b.endTaskLocked(b.tasks[0].id, "stopped", "")
	}
	clear(b.subs)
	b.stopKidsLocked()
	clear(b.kids)
}

func (b *acpBridge) watchAgyLocked() {
	if !b.watching && len(b.tasks)+len(b.subs) > 0 {
		b.watching = true
		go b.watchAgy()
	}
}

// watchAgy looks at the files of agy until nothing is open.
func (b *acpBridge) watchAgy() {
	tick := time.NewTicker(envDuration(b.env, "MTTY_AGY_POLL_MS", agyPoll))
	defer tick.Stop()
	files := agyFiles{brain: b.agyBrain()}
	for {
		select {
		case <-b.done:
			return
		case <-tick.C:
		}
		now := time.Now().UnixMilli()
		b.mu.Lock()
		b.tasks = slices.DeleteFunc(b.tasks, func(t agyTask) bool { return t.until > 0 && t.until < now })
		if b.watching = len(b.tasks)+len(b.subs) > 0; !b.watching {
			b.mu.Unlock()
			return
		}
		chat, withSubs := b.session, len(b.subs) > 0
		b.mu.Unlock()

		notes := files.notes(chat)
		var subs []agySub
		if withSubs {
			subs = files.subs(chat, notes)
		}
		b.mu.Lock()
		if b.session == chat && !b.ended {
			b.agyEndsLocked(notes, subs)
		}
		b.mu.Unlock()
	}
}

func (b *acpBridge) agyEndsLocked(notes []agyNote, subs []agySub) {
	for _, s := range subs {
		if !s.done || !b.subs[s.tool] {
			continue
		}
		delete(b.subs, s.tool)
		text := s.role + " ended"
		status := ""
		if s.reply != "" {
			text += ": " + s.reply
		} else if s.killed {
			status, text = "stopped", s.role+" was stopped"
		}
		b.agyNoticeLocked(s.tool, status, text)
	}
	for _, n := range notes {
		if n.task != "" {
			b.endTaskLocked(n.task, n.status, n.code)
		}
		if !n.force { // a Stop cancels every task that ran then
			continue
		}
		for _, t := range slices.Clone(b.tasks) {
			if n.at == 0 || t.at == 0 || n.at+1000 >= t.at {
				b.endTaskLocked(t.id, "stopped", "")
			}
		}
	}
}

// reopenAgy: the subagents of a resumed chat that have no notice yet are open again.
func (b *acpBridge) reopenAgy() {
	if b.preset.Key != "antigravity" || b.notesOnly {
		return
	}
	b.mu.Lock()
	chat := b.session
	b.mu.Unlock()
	files := agyFiles{brain: b.agyBrain()}
	subs := files.subs(chat, nil)
	if len(subs) == 0 {
		return
	}
	text, _ := os.ReadFile(b.transcriptPath(chat))
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, s := range subs {
		if s.tool != "" && bytes.Contains(text, []byte(`"tool_use_id":"`+s.tool+`"`)) && !bytes.Contains(text, []byte("<tool-use-id>"+s.tool+"</tool-use-id>")) {
			b.subs[s.tool] = true
		}
	}
	b.watchAgyLocked()
}

// agyWentOn: the terminal of agy worked on the chat after our transcript of it, at the time of its last change.
func (b *acpBridge) agyWentOn(chat string, at time.Time) bool {
	if b.preset.Key != "antigravity" || !reAgyID.MatchString(chat) {
		return false
	}
	fi, err := os.Stat(agyLog(b.home, chat))
	return err == nil && fi.ModTime().Sub(at) > agyLag
}

// ---- the files of agy ----

func (b *acpBridge) agyBrain() string {
	return filepath.Join(b.home, ".gemini", "antigravity-cli", "brain")
}

// agyNote is what a message to a chat tells.
type agyNote struct {
	at                 int64
	sub, reply         string // a subagent that ended, and its last words
	task, status, code string // a background task that ended
	force              bool   // a Stop ended all of them
	from, tool         string // the call that sent it
}

type agySub struct {
	id, role, tool, reply string
	done                  bool
	killed                bool // its parent stopped it (manage_subagents): no message tells that
}

// agyFiles reads the files of agy. A message never changes once it is written: each is read once.
type agyFiles struct {
	brain string
	seen  map[string]agyNote
}

func (f *agyFiles) dir(chat, name string) string {
	return filepath.Join(f.brain, chat, ".system_generated", name)
}

// notes gives the messages to a chat in their order.
func (f *agyFiles) notes(chat string) (out []agyNote) {
	if !reAgyID.MatchString(chat) {
		return nil
	}
	dir := f.dir(chat, "messages")
	list, _ := os.ReadDir(dir)
	for _, e := range list {
		path := filepath.Join(dir, e.Name())
		if !strings.HasSuffix(path, ".json") || e.Name() == "read.json" {
			continue
		}
		n, ok := f.seen[path]
		if !ok {
			var m map[string]any
			if !ceReadJSON(path, &m) { // maybe half written: again at the next look
				continue
			}
			n = agyNoteOf(chat, m)
			if f.seen == nil {
				f.seen = map[string]agyNote{}
			}
			f.seen[path] = n
		}
		out = append(out, n)
	}
	slices.SortStableFunc(out, func(a, b agyNote) int { return cmp.Compare(a.at, b.at) })
	return out
}

func agyNoteOf(chat string, m map[string]any) (n agyNote) {
	n.at, _ = parseISOMs(jstr(m["timestamp"]))
	n.from = jstr(m["sender"])
	n.tool = jstr(mapOf(mapOf(mapOf(m["sourceMetadata"])["tool"])["toolCall"])["id"])
	text := strings.TrimSpace(jstr(m["content"]))
	if n.force = n.from == "system" && reAgyForce.MatchString(text); n.force {
		return n
	}
	if e := reAgyEnd.FindStringSubmatch(text); e != nil {
		n.task, n.status, n.code = e[1], "completed", e[3]
		if e[2] == "was canceled" {
			n.status = "stopped"
		} else if code, _ := strconv.Atoi(e[3]); code != 0 {
			n.status = "failed"
		}
		return n
	}
	if n.from == "system" {
		if e := reAgyIdle.FindStringSubmatch(text); e != nil {
			n.sub, n.reply = e[1], oneLine(e[2], 2000)
		}
	} else if n.from != "" && n.from != chat && !strings.Contains(n.from, "/") {
		n.sub, n.reply = n.from, oneLine(text, 2000) // agy 1.5.21: a subagent sends its reply itself
	}
	return n
}

// subs gives the subagents of a chat. notes: the messages to the chat.
func (f *agyFiles) subs(chat string, notes []agyNote) (out []agySub) {
	if !reAgyID.MatchString(chat) {
		return nil
	}
	dir := f.dir(chat, "subagents")
	list, _ := os.ReadDir(dir)
	for _, e := range list {
		id, ok := strings.CutSuffix(e.Name(), ".json")
		if !ok || id == "read" {
			continue
		}
		var m struct {
			ConversationID     string `json:"conversationId"`
			State              string `json:"state"`
			SubagentDescriptor struct {
				Role string `json:"role"`
			} `json:"subagentDescriptor"`
		}
		b, _ := os.ReadFile(filepath.Join(dir, e.Name()))
		_ = json.Unmarshal(b, &m)
		s := agySub{id: cmp.Or(m.ConversationID, id), role: cmp.Or(m.SubagentDescriptor.Role, "Subagent"), killed: m.State == "SUBAGENT_STATE_KILLED"}
		s.done = s.killed
		started := int64(0)
		own := f.notes(s.id)
		if i := slices.IndexFunc(own, func(n agyNote) bool { return n.from == chat && n.tool != "" }); i >= 0 {
			s.tool, started = own[i].tool, own[i].at
		}
		for _, n := range notes {
			if n.sub == s.id {
				s.done, s.reply = true, n.reply
			}
			s.done = s.done || (n.force && started > 0 && n.at >= started)
		}
		out = append(out, s)
	}
	return out
}
