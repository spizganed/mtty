package main

import (
	"cmp"
	"encoding/json"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
)

// The transcripts of Antigravity (agy) itself: <brain>/<conversation>/.system_generated/logs/transcript.jsonl. The steps of a
// subagent come from there, and the preview of a chat that only the terminal had.

const (
	agyLogName   = "transcript.jsonl"
	agyLooksKept = 16
)

var (
	reAgyRequest = regexp.MustCompile(`<USER_REQUEST>\n?([\s\S]*?)\n?</USER_REQUEST>`)
	reAgyDates   = regexp.MustCompile(`^(?:(?:Created|Completed) At: [^\n]*\n)+`)
	reAgyExit    = regexp.MustCompile(`^Command exited with code ([0-9]+)\.\s*(?:Command output:\s*)?`)
	reAgyChild   = regexp.MustCompile(`"conversationId":\s*"([0-9A-Za-z_-]{1,100})"`)
	reAgySender  = regexp.MustCompile(`\[Message\][^\n]*?\bsender=([0-9A-Za-z_-]{1,100})`)
	reAgyTask    = regexp.MustCompile(`content=([\s\S]*?)\n?</SYSTEM_MESSAGE>`)
	agyToolNames = map[string]string{"run_command": "Bash", "read_file": "Read", "write_file": "Write", "search_web": "WebSearch", "invoke_subagent": "Task", "ask_question": "AskUserQuestion"}
)

func agyLog(home, id string) string {
	return filepath.Join(home, ".gemini", "antigravity-cli", "brain", id, ".system_generated", "logs", agyLogName)
}

// agyRequest is what the user wrote in a USER_INPUT step: agy adds metadata after it.
func agyRequest(content string) string {
	if m := reAgyRequest.FindStringSubmatch(content); m != nil {
		content = m[1]
	}
	return strings.TrimSpace(content)
}

// agyReader makes chat items of a transcript, from its first line on. A call has no id: the GENERIC steps after it are the
// results, in the order of the calls.
type agyReader struct {
	model string
	open  []string             // the calls with no result yet
	roles map[string]string    // the open calls that start a subagent
	kids  map[string][2]string // a subagent that works: its call and its role
}

func (r *agyReader) feed(line []byte) []Msg {
	var e map[string]any
	if json.Unmarshal(line, &e) != nil {
		return nil
	}
	step, ok := e["step_index"].(float64)
	if !ok {
		return nil
	}
	id := "agy" + itoa(int(step))
	ts, dated := parseISOMs(jstr(e["created_at"]))
	one := func(id string, m Msg) []Msg {
		m["id"] = id
		if dated {
			m["ts"] = ts
		}
		return []Msg{m}
	}
	content := jstr(e["content"])
	switch e["type"] {
	case "USER_INPUT":
		if text := agyRequest(content); text != "" {
			return one(id, Msg{"kind": "user", "text": text})
		}
	case "PLANNER_RESPONSE":
		r.model = cmp.Or(r.model, jstr(e["model"]), jstr(mapOf(e["metadata"])["model"]))
		var out []Msg
		if t := strings.TrimSpace(jstr(e["thinking"])); t != "" {
			out = append(out, one(id+".r", Msg{"kind": "thinking", "text": cutText(t)})...)
		}
		if t := strings.TrimSpace(content); t != "" {
			out = append(out, one(id, Msg{"kind": "text", "text": t})...)
		}
		for k, x := range listOf(e["tool_calls"]) {
			c, call := mapOf(x), id+"."+itoa(k)
			r.open = append(r.open, call)
			t := agyCard(cmp.Or(jstr(c["name"]), "tool"), mapOf(c["args"]), ts)
			if t.name == "Task" {
				if r.roles == nil {
					r.roles = map[string]string{}
				}
				r.roles[call] = jstr(t.input["description"])
			}
			out = append(out, one(call, toolItem(map[string]any{"name": t.name, "input": t.input}))...)
		}
		return out
	case "GENERIC":
		if len(r.open) == 0 {
			return nil
		}
		call := r.open[0]
		r.open = r.open[1:]
		text := reAgyDates.ReplaceAllString(content, "")
		failed := e["status"] == "ERROR"
		if m := reAgyExit.FindStringSubmatch(text); m != nil {
			failed = failed || m[1] != "0"
			text = text[len(m[0]):]
		}
		images := []string{}
		for _, x := range listOf(e["media"]) {
			if u, err := url.Parse(jstr(mapOf(x)["uri"])); err == nil && u.Scheme == "file" {
				images = append(images, u.Path)
			}
		}
		res := Msg{"kind": "result", "tool": call, "error": failed, "text": cutResult(cmp.Or(strings.TrimSpace(text), jstr(e["error"]))), "images": images}
		markDelegateRun(res, text)
		if role, ok := r.roles[call]; ok {
			delete(r.roles, call)
			if m := reAgyChild.FindStringSubmatch(content); m != nil {
				if r.kids == nil {
					r.kids = map[string][2]string{}
				}
				r.kids[m[1]] = [2]string{call, role}
				res["running"] = true
			}
		}
		return one(id, res)
	case "ERROR_MESSAGE":
		text, ok := e["error"].(string)
		if !ok {
			text = jstr(mapOf(e["error"])["message"])
		}
		return one(id, Msg{"kind": "error", "text": cutText(cmp.Or(text, "Antigravity reported an error"))})
	case "SYSTEM_MESSAGE":
		if m := reAgySender.FindStringSubmatch(content); m != nil {
			if kid, ok := r.kids[m[1]]; ok {
				delete(r.kids, m[1])
				return one(id, Msg{"kind": "notice", "text": kid[1] + " reported back", "tool": kid[0]})
			}
		}
		// The task of a subagent comes from its parent. Another one is what agy tells its model.
		if m := reAgyTask.FindStringSubmatch(content); m != nil && strings.TrimSpace(m[1]) != "" {
			return one(id, Msg{"kind": "user", "text": strings.TrimSpace(m[1])})
		}
	}
	return nil
}

// agyCard is a call of a transcript as a card of the app. at: the time of the call (ms).
func agyCard(name string, args map[string]any, at int64) acpTool {
	a := make(map[string]any, len(args))
	for k, v := range args { // a value is JSON in a string
		if s, ok := v.(string); ok && s != "" && strings.ContainsRune(`"[{`, rune(s[0])) {
			var in any
			if json.Unmarshal([]byte(s), &in) == nil {
				v = in
			}
		}
		a[k] = v
	}
	if t, ok := agyTool(map[string]any{"name": name, "at": float64(at)}, a); ok {
		return t
	}
	path := cmp.Or(jstr(a["AbsolutePath"]), jstr(a["Path"]), jstr(a["path"]))
	in := a
	switch name {
	case "run_command":
		in = map[string]any{"command": cmp.Or(jstr(a["CommandLine"]), jstr(a["command"]))}
		if s := jstr(a["toolSummary"]); s != "" {
			in["description"] = s
		}
	case "read_file":
		in = map[string]any{"file_path": path}
	case "write_file":
		in = map[string]any{"file_path": path, "content": jstr(a["Content"])}
	case "search_web":
		in = map[string]any{"query": cmp.Or(jstr(a["query"]), jstr(a["Query"]))}
	case "invoke_subagent":
		in = map[string]any{"description": cmp.Or(jstr(a["Role"]), "Subagent"), "prompt": jstr(a["Prompt"])}
	case "ask_question":
		questions := []any{}
		for _, x := range listOf(a["questions"]) {
			q, options := mapOf(x), []any{}
			for _, o := range listOf(q["options"]) {
				label, ok := o.(string)
				if !ok {
					label = jstr(mapOf(o)["label"])
				}
				options = append(options, map[string]any{"label": label, "description": ""})
			}
			questions = append(questions, map[string]any{"question": jstr(q["question"]), "header": "", "multiSelect": isTruthy(q["is_multi_select"]), "options": options})
		}
		in = map[string]any{"questions": questions}
	}
	return acpTool{cmp.Or(agyToolNames[name], name), in}
}

// agyLooks keeps what was read of the subagents of a chat: the app asks for their steps again and again while they work.
type agyLooks struct {
	mu   sync.Mutex
	kept map[string]*agyLook // by chat
}

type agyLook struct {
	files agyFiles
	tails map[string]*sessionTail // by subagent
}

// take gives the look of a chat to one reader: no lock is held while it reads. A second reader starts from nothing.
func (l *agyLooks) take(chat, brain string) *agyLook {
	l.mu.Lock()
	defer l.mu.Unlock()
	k := l.kept[chat]
	if k == nil {
		k = &agyLook{files: agyFiles{brain: brain}, tails: map[string]*sessionTail{}}
	}
	delete(l.kept, chat)
	return k
}

func (l *agyLooks) put(chat string, k *agyLook) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.kept == nil || len(l.kept) >= agyLooksKept {
		l.kept = map[string]*agyLook{}
	}
	l.kept[chat] = k
}

// ceAgySubagent reads the steps of the subagent that a call of an Antigravity chat started.
func (h *Hub) ceAgySubagent(sess SessionInfo, tool string) Msg {
	chat, _ := chatIDOf(sess.JSONLFile).(string)
	if !reAgyID.MatchString(chat) {
		return ceNoneSteps()
	}
	look := h.chat.agy.take(chat, filepath.Join(h.home, ".gemini", "antigravity-cli", "brain"))
	defer h.chat.agy.put(chat, look)
	for _, sub := range look.files.subs(chat, look.files.notes(chat)) {
		if sub.tool != tool || !reAgyID.MatchString(sub.id) {
			continue
		}
		st := look.tails[sub.id]
		if st == nil {
			st = &sessionTail{}
			st.setFiles([]string{agyLog(h.home, sub.id)})
			look.tails[sub.id] = st
		}
		readNewChatItems(st)
		var model, effort any
		if m, e := delegateModel("antigravity", st.files[0].agy.model, ""); m != "" {
			model = m
			if e != "" {
				effort = e
			}
		}
		items := append([]Msg{}, st.items[max(len(st.items)-ceSubagentMaxHist, 0):]...)
		return Msg{"found": true, "title": sub.role, "harness": "antigravity", "model": model, "effort": effort, "done": sub.done, "items": items}
	}
	return ceNoneSteps()
}

// agyChatFile is the transcript of a chat that only the terminal of agy had.
func (h *Hub) agyChatFile(id string) (chatFile, bool) {
	if !reAgyID.MatchString(id) {
		return chatFile{}, false
	}
	path := agyLog(h.home, id)
	fi, err := os.Stat(path)
	if err != nil || !fi.Mode().IsRegular() {
		return chatFile{}, false
	}
	return newChatFile(path, "antigravity", id, kindAgy, fi), true
}
