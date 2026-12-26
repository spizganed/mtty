package main

import (
	"bytes"
	"cmp"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf16"

	"crypto/rand"
	"encoding/hex"
)

const (
	ceMaxImage        = 15 * 1024 * 1024
	ceMaxUpload       = 20 * 1024 * 1024
	cePeekMax         = 300
	cePeekText        = 6000
	cePeekFileMax     = 32 * 1024 * 1024
	ceChatSizeTailMax = 512 * 1024
	ceBytesPerToken   = 6.0
	ceSubagentMaxHist = 400
	ceReportTailLines = 60
)

var (
	ceSubagentTimeoutMins atomic.Uint64
	cePrefsMu             sync.Mutex
	ceHideMu              sync.Mutex
	ceDurableMu           sync.Mutex
	ceQueueMu             sync.Mutex
	ceToolIDRe            = regexp.MustCompile(`^[0-9A-Za-z_-]{1,100}$`)
)

func (h *Hub) handleChatExtraMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "answer":
		h.ceHandleAnswer(c, m)
	case "chat-prefs":
		h.ceHandleChatPrefs(c, m)
	case "image":
		h.ceHandleImage(c, m)
	case "limit-wait":
		h.ceHandleLimitWait(m)
	case "set-subagent-timeout":
		if mins, ok := ceAsUint64(m["minutes"]); ok {
			ceSubagentTimeoutMins.Store(mins)
		} else {
			ceSubagentTimeoutMins.Store(0)
		}
	case "unqueue":
		h.ceHandleUnqueue(c, m)
	case "upload":
		h.ceHandleUpload(c, m)
	case "report":
		h.ceHandleReport(c, m)
	case "chat-size":
		h.ceHandleChatSize(c, m)
	case "history-hide":
		h.ceHandleHistoryHide(c, m)
	case "history-peek":
		h.ceHandleHistoryPeek(c, m)
	case "subagent":
		h.ceHandleSubagent(c, m)
	case "usage-all":
		h.ceHandleUsageAll(c)
	default:
		return false
	}
	return true
}

func ceTargetSession(c *Client, m Msg) string {
	if s := m.Str("session"); s != "" {
		return s
	}
	c.mu.Lock()
	attached := c.attached
	c.mu.Unlock()
	return attached
}

func ceAsUint64(v any) (uint64, bool) {
	switch n := v.(type) {
	case float64:
		if n >= 0 && !math.IsNaN(n) && !math.IsInf(n, 0) && math.Trunc(n) == n {
			return uint64(n), true
		}
	case int:
		if n >= 0 {
			return uint64(n), true
		}
	case int64:
		if n >= 0 {
			return uint64(n), true
		}
	case uint64:
		return n, true
	case json.Number:
		if u, err := n.Int64(); err == nil && u >= 0 {
			return uint64(u), true
		}
	}
	return 0, false
}

func ceAsFloat(v any) (float64, bool) {
	switch n := v.(type) {
	case float64:
		if !math.IsNaN(n) && !math.IsInf(n, 0) {
			return n, true
		}
	case int:
		return float64(n), true
	case int64:
		return float64(n), true
	case string:
		if f, err := strconv.ParseFloat(strings.TrimSpace(n), 64); err == nil && !math.IsNaN(f) && !math.IsInf(f, 0) {
			return f, true
		}
	}
	return 0, false
}

func ceReadJSONMap(path string) map[string]any {
	b, err := os.ReadFile(path)
	if err != nil {
		return map[string]any{}
	}
	var out map[string]any
	if err := json.Unmarshal(b, &out); err != nil || out == nil {
		return map[string]any{}
	}
	return out
}

func ceWriteJSONAtomic(path string, v any) error {
	b, err := json.Marshal(v)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	return writeAtomicFile(path, b, 0o600)
}

func ceStrVal(m Msg, k string) string {
	switch v := m[k].(type) {
	case string:
		return v
	case nil:
		return ""
	default:
		b, err := json.Marshal(v)
		if err != nil {
			return fmt.Sprint(v)
		}
		return string(b)
	}
}

// ---- answer ----

const ceAgentGone = "The agent is not running. Close the chat and resume it from History."

// pendingRequest finds the open permission request of a chat-only run in its output: the one with this id, or with no id the
// oldest one. nil: the request is gone, or it left the kept output.
func (cm *ChatManager) pendingRequest(session, id string) (string, map[string]any) {
	out, _ := cm.h.pty.ScreenText(session)
	type request struct {
		id  string
		req map[string]any
	}
	var open []request
	drop := func(id string) {
		open = slices.DeleteFunc(open, func(r request) bool { return r.id == id })
	}
	for _, line := range strings.Split(out, "\n") {
		if !strings.Contains(line, `"control_`) && !strings.Contains(line, `"result"`) {
			continue
		}
		var v struct {
			Type      string         `json:"type"`
			RequestID string         `json:"request_id"`
			Request   map[string]any `json:"request"`
		}
		if json.Unmarshal([]byte(line), &v) != nil {
			continue
		}
		switch v.Type {
		case "control_request":
			if v.Request["subtype"] == "can_use_tool" {
				drop(v.RequestID)
				open = append(open, request{v.RequestID, v.Request})
			}
		case "control_cancel_request":
			drop(v.RequestID)
		case "result": // the turn ended: nothing waits any more
			open = nil
		}
	}
	cm.mu.Lock()
	defer cm.mu.Unlock()
	for _, r := range open {
		if !cm.answered[session][r.id] && (id == "" || r.id == id) {
			return r.id, r.req
		}
	}
	return id, nil
}

// permissionPrompt is the card of the open permission request of a chat, as the session list carries it in "prompt". nil: no
// request waits. The options are in the order that ceAnswerOf reads.
func (h *Hub) permissionPrompt(session string) Msg {
	id, req := h.chat.pendingRequest(session, "")
	if req == nil {
		return nil
	}
	tool, _ := req["tool_name"].(string)
	input, _ := req["input"].(map[string]any)
	card := Msg{"id": id, "tool": tool, "kind": "permission", "selected": 0}
	if reason, _ := req["decision_reason"].(string); reason != "" {
		card["reason"] = reason
	}
	if qs, ok := input["questions"].([]any); ok && tool == "AskUserQuestion" {
		form := make([]Msg, 0, len(qs))
		for _, raw := range qs {
			q, _ := raw.(map[string]any)
			options := []Msg{}
			list, _ := q["options"].([]any)
			for _, raw := range list {
				o, _ := raw.(map[string]any)
				options = append(options, Msg{"label": jstr(o["label"]), "description": jstr(o["description"])})
			}
			form = append(form, Msg{"question": jstr(q["question"]), "header": jstr(q["header"]), "multi": isTruthy(q["multiSelect"]), "options": options})
		}
		card["kind"], card["question"], card["detail"], card["options"], card["form"] = "form", "", "", []string{}, form
		return card
	}
	question, no := "Allow "+tool+"?", "No"
	detail := ""
	for _, k := range []string{"command", "file_path", "url", "pattern"} {
		if v := input[k]; v != nil {
			detail = jstr(v)
			break
		}
	}
	if plan, _ := input["plan"].(string); tool == "ExitPlanMode" && plan != "" {
		question, no, detail = "Start with this plan?", "No, keep planning", plan
	} else {
		if detail == "" {
			detail = jstr(input)
		}
		if about := jstr(input["description"]); about != "" && strings.TrimSpace(about) != strings.TrimSpace(detail) {
			detail = about + "\n" + detail
		}
	}
	options := []string{"Yes"}
	suggestions, _ := req["permission_suggestions"].([]any)
	for _, raw := range suggestions {
		u, _ := raw.(map[string]any)
		options = append(options, "Yes, "+ceSuggestionLabel(u))
	}
	card["question"], card["detail"], card["options"] = question, ceDetailText(detail), append(options, no)
	return card
}

func ceSuggestionLabel(u map[string]any) string {
	var names []string
	switch u["type"] {
	case "addRules":
		rules, _ := u["rules"].([]any)
		for _, raw := range rules {
			r, _ := raw.(map[string]any)
			name := jstr(r["toolName"])
			if c := jstr(r["ruleContent"]); c != "" {
				name += "(" + c + ")"
			}
			names = append(names, name)
		}
		return "always allow " + strings.Join(names, ", ")
	case "addDirectories":
		dirs, _ := u["directories"].([]any)
		for _, d := range dirs {
			names = append(names, jstr(d))
		}
		return "always allow access to " + strings.Join(names, ", ")
	case "setMode":
		return "switch to " + jstr(u["mode"]) + " mode"
	}
	return jstr(u["type"])
}

// ceDetailText is what the user approves: all of it. A very long text keeps its start and its end, and says what is hidden.
func ceDetailText(s string) string {
	const limit = 20_000
	r := []rune(s)
	hidden := len(r) - limit
	if hidden <= 0 {
		return s
	}
	return fmt.Sprintf("[Too long: %d characters in the middle are hidden]\n%s\n[… %d characters hidden …]\n%s", hidden, string(r[:limit/2]), hidden, string(r[len(r)-limit/2:]))
}

// answerRequest sends the answer of a permission request. An answered request does not take a second one.
func (h *Hub) answerRequest(session, id string, out Msg) error {
	cm := h.chat
	cm.mu.Lock()
	if cm.answered[session][id] {
		cm.mu.Unlock()
		return nil
	}
	if cm.answered[session] == nil {
		cm.answered[session] = map[string]bool{}
	}
	cm.answered[session][id] = true
	cm.mu.Unlock()
	if h.writeControlResponse(session, id, out) {
		return nil
	}
	// The agent still waits: the request stays open.
	cm.mu.Lock()
	delete(cm.answered[session], id)
	cm.mu.Unlock()
	return errors.New(ceAgentGone)
}

// ceAnswerOf maps the answer of the app to the answer of the agent. The options of a card are Yes, one for each suggestion
// ("always allow ..."), then No.
func ceAnswerOf(req map[string]any, m Msg) (Msg, error) {
	input, _ := req["input"].(map[string]any)
	answers, form := m["answers"].(map[string]any)
	if form {
		merged := map[string]any{}
		for k, v := range input {
			merged[k] = v
		}
		merged["answers"] = answers
		return Msg{"behavior": "allow", "updatedInput": merged}, nil
	}
	index, ok := ceAsUint64(m["index"])
	if !ok || req["tool_name"] == "AskUserQuestion" {
		return Msg{"behavior": "deny", "message": "The user closed the questions without an answer"}, nil
	}
	suggestions, _ := req["permission_suggestions"].([]any)
	last := uint64(len(suggestions)) + 1
	switch {
	case index > last && req != nil:
		return nil, errors.New("no such option")
	case index >= last:
		return Msg{"behavior": "deny", "message": "The user refused this action"}, nil
	}
	out := Msg{"behavior": "allow"}
	if req != nil {
		if input == nil {
			input = map[string]any{}
		}
		out["updatedInput"] = input
	}
	if index > 0 {
		out["updatedPermissions"] = []any{suggestions[index-1]}
	}
	return out, nil
}

func (h *Hub) ceHandleAnswer(c *Client, m Msg) {
	target := ceTargetSession(c, m)
	id := strings.TrimSpace(m.Str("id"))
	sess := h.sessionByName(target)
	if sess == nil || !sess.Headless {
		if id == "" {
			c.SendError("no question in this chat")
		}
		return
	}
	id, req := h.chat.pendingRequest(target, id)
	if id == "" {
		c.SendError("no question in this chat")
		return
	}
	out, err := ceAnswerOf(req, m)
	if err == nil {
		err = h.answerRequest(target, id, out)
	}
	if err != nil {
		c.SendError(err.Error())
	}
}

// ---- chat-prefs ----

func (h *Hub) ceHandleChatPrefs(c *Client, m Msg) {
	cePrefsMu.Lock()
	defer cePrefsMu.Unlock()

	path := filepath.Join(h.configDir, "chat-prefs.json")
	cur := ceReadJSONMap(path)

	checkpoints := cur["checkpoints"] != false // on, unless the user turned them off
	stepLimit, _ := ceAsUint64(cur["stepLimit"])
	guard, _ := cur["guard"].(bool)

	changed := false
	if v, ok := m["checkpoints"].(bool); ok {
		checkpoints = v
		changed = true
	}
	if v, ok := ceAsUint64(m["stepLimit"]); ok {
		stepLimit = v
		changed = true
	}
	if v, ok := m["guard"].(bool); ok {
		guard = v
		changed = true
	}

	out := Msg{
		"checkpoints": checkpoints,
		"stepLimit":   stepLimit,
		"guard":       guard,
	}
	if changed {
		if err := ceWriteJSONAtomic(path, out); err != nil {
			c.SendError(err.Error())
			return
		}
	}
	out["t"] = "chat-prefs"
	_ = c.SendJSON(out)
}

// ---- image & upload ----

func ceImageMime(ext string) (string, bool) {
	switch strings.ToLower(strings.TrimPrefix(ext, ".")) {
	case "png":
		return "image/png", true
	case "jpg", "jpeg":
		return "image/jpeg", true
	case "gif":
		return "image/gif", true
	case "webp":
		return "image/webp", true
	case "bmp":
		return "image/bmp", true
	default:
		return "", false
	}
}

func (h *Hub) ceHandleImage(c *Client, m Msg) {
	src := ceStrVal(m, "src")
	reply := func(extra Msg) {
		resp := Msg{
			"t":       "image",
			"src":     src,
			"session": m["session"],
		}
		for k, v := range extra {
			resp[k] = v
		}
		_ = c.SendJSON(resp)
	}

	if id, ok := strings.CutPrefix(src, "tx:"); ok {
		if img, ok := h.chat.Image(ceTargetSession(c, m), id); ok {
			reply(Msg{"mime": img.mime, "data": img.data})
		} else {
			reply(Msg{"error": "image no longer in memory"})
		}
		return
	}

	mime, ok := ceImageMime(filepath.Ext(src))
	if !ok {
		reply(Msg{"error": "not an image file"})
		return
	}

	sessName := ceTargetSession(c, m)
	var cwd string
	if sessName != "" {
		h.mu.RLock()
		if s := h.sessions[sessName]; s != nil {
			cwd = s.Path
		}
		h.mu.RUnlock()
	}

	var file string
	switch {
	case strings.HasPrefix(src, "/"):
		file = src
	case strings.HasPrefix(src, "~/"):
		file = filepath.Join(h.home, src[2:])
	case cwd != "":
		file = filepath.Join(cwd, src)
	default:
		file = filepath.Join(h.home, src)
	}

	info, err := os.Stat(file)
	if err != nil {
		reply(Msg{"error": err.Error()})
		return
	}
	if !info.Mode().IsRegular() {
		reply(Msg{"error": "not an image file"})
		return
	}
	if info.Size() > ceMaxImage {
		reply(Msg{"error": "image larger than 15 MB"})
		return
	}

	mtime := uint64(info.ModTime().UnixMilli())
	if want, hasMtime := ceAsUint64(m["mtime"]); hasMtime && want == mtime {
		reply(Msg{"unchanged": true})
		return
	}

	data, err := os.ReadFile(file)
	if err != nil {
		reply(Msg{"error": err.Error()})
		return
	}
	reply(Msg{
		"mime":  mime,
		"data":  base64.StdEncoding.EncodeToString(data),
		"mtime": mtime,
	})
}

func ceAttachDir() string {
	return filepath.Join(os.TempDir(), "mtty-attach")
}

func ceAttachPath(name string) string {
	base := name
	if i := strings.LastIndex(base, "/"); i >= 0 {
		base = base[i+1:]
	}
	var b strings.Builder
	for _, r := range base {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_' || r == '.' || r == '-' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	clean := b.String()
	var rnd [3]byte
	_, _ = rand.Read(rnd[:])
	return filepath.Join(ceAttachDir(), hex.EncodeToString(rnd[:])+"-"+clean)
}

func (h *Hub) ceSweepAttachments() {
	dir := ceAttachDir()
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	queued := make(map[string]bool)
	qMap := ceReadJSONMap(filepath.Join(h.configDir, "queue.json"))
	for _, rawList := range qMap {
		list, _ := rawList.([]any)
		for _, rawItem := range list {
			item, _ := rawItem.(map[string]any)
			files, _ := item["files"].([]any)
			for _, f := range files {
				if s, ok := f.(string); ok && s != "" {
					queued[s] = true
				}
			}
		}
	}
	cutoff := time.Now().Add(-24 * time.Hour)
	for _, e := range entries {
		p := filepath.Join(dir, e.Name())
		if queued[p] {
			continue
		}
		if info, err := e.Info(); err == nil && info.ModTime().Before(cutoff) {
			_ = os.Remove(p)
		}
	}
}

func (h *Hub) ceHandleUpload(c *Client, m Msg) {
	name := ceStrVal(m, "name")
	raw := strings.TrimSpace(ceStrVal(m, "data"))
	maxB64Len := ((ceMaxUpload + 2) / 3) * 4
	if len(raw) > maxB64Len {
		c.SendError("file too large")
		return
	}
	decoded, err := base64.StdEncoding.DecodeString(raw)
	if err != nil {
		c.SendError("bad base64")
		return
	}
	if len(decoded) > ceMaxUpload {
		c.SendError("file too large")
		return
	}
	if err := os.MkdirAll(ceAttachDir(), 0o700); err != nil {
		c.SendError(err.Error())
		return
	}
	h.ceSweepAttachments()
	dest := ceAttachPath(name)
	if err := os.WriteFile(dest, decoded, 0o600); err != nil {
		c.SendError(err.Error())
		return
	}
	_ = c.SendJSON(Msg{
		"t":    "uploaded",
		"path": dest,
		"to":   m["to"],
	})
}

// ---- limit-wait ----

func ceDurableBucket(d map[string]any, bucket string) map[string]any {
	b, ok := d[bucket].(map[string]any)
	if !ok || b == nil {
		b = map[string]any{}
		d[bucket] = b
	}
	return b
}

func (h *Hub) ceHandleLimitWait(m Msg) {
	target := m.Str("session")
	if target == "" {
		return
	}
	ceDurableMu.Lock()
	defer ceDurableMu.Unlock()

	path := filepath.Join(h.configDir, "durable.json")
	d := ceReadJSONMap(path)

	if mode := m.Str("mode"); mode == "auto" || mode == "same" || mode == "new" {
		ceDurableBucket(d, "limitModes")[target] = mode
	}
	if on, hasOn := m["on"].(bool); hasOn {
		if on {
			resetsAt, ok := ceAsFloat(m["resetsAt"])
			if ok && resetsAt > 0 {
				ceDurableBucket(d, "limitWaits")[target] = resetsAt
				delete(ceDurableBucket(d, "limitWaitUnknown"), target)
			} else {
				at := float64(time.Now().Unix() + 15*60)
				ceDurableBucket(d, "limitWaits")[target] = at
				ceDurableBucket(d, "limitWaitUnknown")[target] = true
			}
			delete(ceDurableBucket(d, "limitDeclined"), target)
			delete(ceDurableBucket(d, "limitRetries"), target)
		} else {
			delete(ceDurableBucket(d, "limitWaits"), target)
			delete(ceDurableBucket(d, "limitWaitUnknown"), target)
			ceDurableBucket(d, "limitDeclined")[target] = true
		}
	}
	if isTruthy(m["dismiss"]) {
		key := "err:"
		if r, ok := ceAsFloat(m["resetsAt"]); ok && r > 0 {
			key = fmt.Sprintf("at:%d", int64(math.Round(r)))
		}
		ceDurableBucket(d, "limitDismissed")[target] = key
		delete(ceDurableBucket(d, "limitWaits"), target)
		delete(ceDurableBucket(d, "limitWaitUnknown"), target)
	}
	if isTruthy(m["retryNow"]) {
		delete(ceDurableBucket(d, "limitWaits"), target)
		delete(ceDurableBucket(d, "limitWaitUnknown"), target)
		delete(ceDurableBucket(d, "limitDeclined"), target)
		delete(ceDurableBucket(d, "limitRetries"), target)
		delete(ceDurableBucket(d, "limitDismissed"), target)
	}
	_ = ceWriteJSONAtomic(path, d)
}

// ---- unqueue ----

func (h *Hub) ceHandleUnqueue(c *Client, m Msg) {
	target := ceTargetSession(c, m)
	id := m["id"]

	ceQueueMu.Lock()
	qPath := filepath.Join(h.configDir, "queue.json")
	qMap := ceReadJSONMap(qPath)
	rawList, _ := qMap[target].([]any)
	var remaining []any
	taken := false
	for _, rawItem := range rawList {
		item, _ := rawItem.(map[string]any)
		if !taken && item != nil && ceJSONEqual(item["id"], id) && !isTruthy(item["sending"]) {
			taken = true
			continue
		}
		remaining = append(remaining, rawItem)
	}
	if taken {
		if len(remaining) == 0 {
			delete(qMap, target)
		} else {
			qMap[target] = remaining
		}
		// The message still goes out when the file keeps it: do not say that it came back.
		if err := ceWriteJSONAtomic(qPath, qMap); err != nil {
			taken = false
		}
	}
	ceQueueMu.Unlock()

	_ = c.SendJSON(Msg{
		"t":       "unqueued",
		"session": target,
		"id":      id,
		"ok":      taken,
	})
	if taken {
		items := remaining
		if items == nil {
			items = []any{}
		}
		h.Broadcast(Msg{
			"t":       "queue",
			"session": target,
			"list":    items,
		})
	}
}

func ceJSONEqual(a, b any) bool {
	ja, err1 := json.Marshal(a)
	jb, err2 := json.Marshal(b)
	if err1 != nil || err2 != nil {
		return false
	}
	return string(ja) == string(jb)
}

// ---- report ----

func (h *Hub) ceHandleReport(c *Client, m Msg) {
	target := ceTargetSession(c, m)
	h.mu.RLock()
	sess := h.sessions[target]
	h.mu.RUnlock()
	if sess == nil {
		c.SendError("can't find session: " + target)
		return
	}

	screen, _ := h.pty.ScreenText(target)
	status := ceReadJSONMap(sess.StatusFile)
	version := "?"
	if v, ok := status["version"].(string); ok && v != "" {
		version = v
	}
	model := "?"
	if mod, ok := status["model"].(map[string]any); ok {
		if id, ok := mod["id"].(string); ok && id != "" {
			model = id
		}
	}

	streamTail := ceReadTailLines(sess.StatusFile+".stream", ceReportTailLines)
	errTail := ceReadTailLines(sess.StatusFile+".err", ceReportTailLines)

	out := strings.Join([]string{
		fmt.Sprintf("mtty report %s", time.Now().UTC().Format(time.RFC3339)),
		fmt.Sprintf("session %s, window %s", target, sess.Window),
		fmt.Sprintf("version %s, model %s", version, model),
		"",
		"--- screen ---",
		screen,
		"--- stream (last 60) ---",
		streamTail,
		"--- errors ---",
		errTail,
	}, "\n")

	dir := filepath.Join(h.home, ".local", "share", "mtty", "reports")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		c.SendError(err.Error())
		return
	}
	path := filepath.Join(dir, fmt.Sprintf("%d.txt", time.Now().UnixMilli()))
	if err := os.WriteFile(path, []byte(out), 0o600); err != nil {
		c.SendError(err.Error())
		return
	}
	_ = c.SendJSON(Msg{"t": "reported", "path": path})
}

func ceReadTailLines(path string, maxLines int) string {
	data, _, ok := ceReadTailBytes(path, 256*1024)
	if !ok {
		return "(none)"
	}
	lines := strings.Split(strings.TrimRight(string(data), "\n"), "\n")
	if len(lines) > maxLines {
		lines = lines[len(lines)-maxLines:]
	}
	return strings.Join(lines, "\n")
}

func ceReadTailBytes(path string, maxBytes int64) ([]byte, int64, bool) {
	f, err := os.Open(path)
	if err != nil {
		return nil, 0, false
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil {
		return nil, 0, false
	}
	size := info.Size()
	n := size
	if n > maxBytes {
		n = maxBytes
	}
	if _, err := f.Seek(size-n, io.SeekStart); err != nil {
		return nil, size, false
	}
	buf, err := io.ReadAll(io.LimitReader(f, n))
	if err != nil {
		return nil, size, false
	}
	return buf, size, true
}

// ---- chat-size ----

func ceSameHarness(a, b string) bool {
	return a == b || (isClaudeHarness(a) && isClaudeHarness(b))
}

func (h *Hub) ceFindChatFile(harness, id string) (chatFile, bool) {
	if id != "" {
		for _, f := range h.chatFiles() {
			if f.id == id && ceSameHarness(f.harness, harness) {
				return f, true
			}
		}
	}
	return chatFile{}, false
}

func (h *Hub) ceHandleChatSize(c *Client, m Msg) {
	harness := ceStrVal(m, "harness")
	id := ceStrVal(m, "id")
	resp := Msg{
		"t":       "chat-size",
		"id":      m["id"],
		"harness": m["harness"],
		"tokens":  nil,
	}

	entry, ok := h.ceFindChatFile(harness, id)
	if !ok {
		_ = c.SendJSON(resp)
		return
	}
	buf, size, readOK := ceReadTailBytes(entry.path, ceChatSizeTailMax)
	if !readOK {
		_ = c.SendJSON(resp)
		return
	}
	if tokens, win, found := ceLastContext(string(buf)); found {
		resp["tokens"] = tokens
		resp["exact"] = true
		if win != nil {
			resp["window"] = *win
		} else {
			resp["window"] = nil
		}
	} else {
		resp["tokens"] = int64(math.Round(float64(size) / ceBytesPerToken))
		resp["exact"] = false
	}
	_ = c.SendJSON(resp)
}

func ceLastContext(tail string) (int64, *int64, bool) {
	lines := strings.Split(tail, "\n")
	for i := len(lines) - 1; i >= 0; i-- {
		l := lines[i]
		if !strings.Contains(l, "usage") {
			continue
		}
		var e map[string]any
		if err := json.Unmarshal([]byte(l), &e); err != nil {
			continue
		}
		if msgObj, ok := e["message"].(map[string]any); ok {
			if u, ok := msgObj["usage"].(map[string]any); ok {
				if in, ok := ceAsFloat(u["input_tokens"]); ok {
					cr, _ := ceAsFloat(u["cache_read_input_tokens"])
					cw, _ := ceAsFloat(u["cache_creation_input_tokens"])
					out, _ := ceAsFloat(u["output_tokens"])
					total := in + cr + cw + out
					if total > 0 {
						return int64(total), nil, true
					}
				}
			}
		}
		if e["type"] == "event_msg" {
			if p, ok := e["payload"].(map[string]any); ok && p["type"] == "token_count" {
				if info, ok := p["info"].(map[string]any); ok {
					if ltu, ok := info["last_token_usage"].(map[string]any); ok {
						if t, ok := ceAsFloat(ltu["total_tokens"]); ok && t > 0 {
							var win *int64
							if w, ok := ceAsFloat(info["model_context_window"]); ok && w != 0 {
								wi := int64(w)
								win = &wi
							}
							return int64(t), win, true
						}
					}
				}
			}
		}
	}
	return 0, nil, false
}

// ---- history-hide ----

func (h *Hub) ceHiddenIDs() map[string]bool {
	path := filepath.Join(h.configDir, "hidden-chats.json")
	m := ceReadJSONMap(path)
	out := make(map[string]bool)
	if ids, ok := m["ids"].([]any); ok {
		for _, v := range ids {
			if s, ok := v.(string); ok && s != "" {
				out[s] = true
			}
		}
	}
	return out
}

func (h *Hub) ceHandleHistoryHide(c *Client, m Msg) {
	if id, ok := m["id"].(string); ok && id != "" {
		ceHideMu.Lock()
		ids := h.ceHiddenIDs()
		ids[id] = true
		sorted := make([]string, 0, len(ids))
		for k := range ids {
			sorted = append(sorted, k)
		}
		sort.Strings(sorted)
		_ = ceWriteJSONAtomic(filepath.Join(h.configDir, "hidden-chats.json"), Msg{"ids": sorted})
		ceHideMu.Unlock()
	}

	_ = c.SendJSON(Msg{"t": "history", "list": h.buildHistory(historyMax)})
}

// ---- history-peek ----

type cePeekMsg struct {
	role string
	text string
}

func (h *Hub) ceHandleHistoryPeek(c *Client, m Msg) {
	harness := ceStrVal(m, "harness")
	id := ceStrVal(m, "id")
	var list []cePeekMsg

	switch harness {
	case "opencode":
		list = h.cePeekOpenCode(id)
	case "hermes":
		list = h.cePeekHermes(id)
	default:
		if f, ok := h.ceFindChatFile(harness, id); ok {
			list = cePeekFile(f)
		}
	}

	if len(list) > cePeekMax {
		list = list[len(list)-cePeekMax:]
	}
	messages := make([]Msg, 0, len(list))
	for _, item := range list {
		text := item.text
		if ceUTF16Len(text) > cePeekText {
			r := []rune(text)
			if len(r) > cePeekText {
				r = r[:cePeekText]
			}
			text = string(r) + " […]"
		}
		messages = append(messages, Msg{"role": item.role, "text": text})
	}
	_ = c.SendJSON(Msg{
		"t":        "history-peek",
		"harness":  harness,
		"id":       id,
		"messages": messages,
	})
}

// cePeekFile reads the last messages of a chat file. It keeps no more than it shows: a transcript can be very big.
func cePeekFile(f chatFile) []cePeekMsg {
	fh, err := os.Open(f.path)
	if err != nil {
		return nil
	}
	defer fh.Close()
	if f.size > cePeekFileMax {
		if _, err := fh.Seek(f.size-cePeekFileMax, io.SeekStart); err != nil {
			return nil
		}
	}
	var list []cePeekMsg
	eachLine(fh, func(line []byte) bool {
		if role, text, ok := ceLineMessage(string(line)); ok {
			if len(list) >= 2*cePeekMax {
				list = append(list[:0], list[len(list)-cePeekMax:]...)
			}
			list = append(list, cePeekMsg{role: role, text: text})
		}
		return true
	})
	return list
}

// ceTail is the last n bytes of s, from a whole character on.
func ceTail(s string, n int) string {
	return strings.ToValidUTF8(s[max(len(s)-n, 0):], "")
}

func ceUTF16Len(s string) int {
	return len(utf16.Encode([]rune(s)))
}

func (h *Hub) cePeekOpenCode(id string) []cePeekMsg {
	db, err := h.openCodeDB()
	if err != nil {
		return nil
	}

	rows, err := db.Query("SELECT id, type, data FROM session_message WHERE session_id = ? AND type IN ('user', 'assistant') ORDER BY seq", id)
	if err != nil {
		return nil
	}
	defer rows.Close()

	type rowMsg struct {
		id  string
		typ string
		val map[string]any
	}
	var msgs []rowMsg
	for rows.Next() {
		var mid, typ, data string
		if err := rows.Scan(&mid, &typ, &data); err != nil {
			continue
		}
		var v map[string]any
		if err := json.Unmarshal([]byte(data), &v); err != nil {
			continue
		}
		msgs = append(msgs, rowMsg{id: mid, typ: typ, val: v})
	}
	rows.Close()

	parts := make(map[string][]any)
	if prows, err := db.Query("SELECT message_id, data FROM session_part WHERE session_id = ? ORDER BY message_id, ordinal", id); err == nil {
		for prows.Next() {
			var mid, data string
			if err := prows.Scan(&mid, &data); err != nil {
				continue
			}
			var v any
			if err := json.Unmarshal([]byte(data), &v); err == nil {
				parts[mid] = append(parts[mid], v)
			}
		}
		prows.Close()
	}

	var out []cePeekMsg
	for _, rm := range msgs {
		text, _ := rm.val["text"].(string)
		if text == "" {
			content, _ := rm.val["content"].([]any)
			if len(content) == 0 {
				content = parts[rm.id]
			}
			text = joinContentText(content)
		}
		text = strings.TrimSpace(text)
		if text != "" {
			out = append(out, cePeekMsg{role: rm.typ, text: text})
		}
	}
	return out
}

func (h *Hub) cePeekHermes(id string) []cePeekMsg {
	db, err := h.hermesDB()
	if err != nil {
		return nil
	}

	rows, err := db.Query("SELECT role, content FROM messages WHERE session_id = ? AND active = 1 AND role IN ('user', 'assistant') ORDER BY id", id)
	if err != nil {
		return nil
	}
	defer rows.Close()

	var out []cePeekMsg
	for rows.Next() {
		var role string
		var content sql.NullString
		if err := rows.Scan(&role, &content); err != nil {
			continue
		}
		t := strings.TrimSpace(content.String)
		if t != "" {
			out = append(out, cePeekMsg{role: role, text: t})
		}
	}
	return out
}

func ceLineMessage(line string) (string, string, bool) {
	line = strings.TrimSpace(line)
	if line == "" {
		return "", "", false
	}
	var e map[string]any
	if err := json.Unmarshal([]byte(line), &e); err != nil || e == nil {
		return "", "", false
	}
	ty, _ := e["type"].(string)
	of := func(role, text string) (string, string, bool) {
		text = cleanSearchText(text)
		if text == "" {
			return "", "", false
		}
		if role == "user" {
			return "user", text, true
		}
		return "assistant", text, true
	}

	if (ty == "user" || ty == "assistant") && e["message"] != nil && e["message"] != false && !isTruthy(e["isSidechain"]) && !isTruthy(e["isMeta"]) {
		if msgObj, ok := e["message"].(map[string]any); ok {
			return of(ty, joinContentText(msgObj["content"]))
		}
		return "", "", false
	}
	if ty == "response_item" {
		if p, ok := e["payload"].(map[string]any); ok && p["type"] == "message" {
			role, _ := p["role"].(string)
			if role == "developer" {
				return "", "", false
			}
			return of(role, joinContentText(p["content"]))
		}
	}
	if ty == "message" {
		if msgObj, ok := e["message"].(map[string]any); ok {
			if role, _ := msgObj["role"].(string); role == "user" || role == "assistant" {
				return of(role, joinContentText(msgObj["content"]))
			}
		}
	}
	if ty == "USER_INPUT" || ty == "PLANNER_RESPONSE" {
		var text string
		switch c := e["content"].(type) {
		case string:
			text = c
		case nil:
		default:
			b, _ := json.Marshal(c)
			text = string(b)
		}
		if ty == "USER_INPUT" {
			return of("user", text)
		}
		return of("assistant", text)
	}
	return "", "", false
}

// ---- subagent ----

func ceNoneSteps() Msg {
	return Msg{
		"found": false,
		"title": "Subagent",
		"done":  true,
		"items": []any{},
	}
}

func (h *Hub) ceHandleSubagent(c *Client, m Msg) {
	session := m.Str("session")
	if session == "" {
		c.mu.Lock()
		session = c.attached
		c.mu.Unlock()
	}
	tool := ceStrVal(m, "tool")

	h.mu.RLock()
	sess := h.sessions[session]
	h.mu.RUnlock()

	res := ceNoneSteps()
	if sess != nil && ceToolIDRe.MatchString(tool) {
		switch {
		case sess.Window == "opencode":
			res = h.ceOpenCodeSubagent(tool)
		case sess.Window == "hermes":
			res = h.ceHermesSubagent(tool)
		case sess.Window == "codex":
			info, _ := h.chat.sessionCopy(session)
			res = h.ceCodexSubagent(info, tool)
		case sess.Window == "pi" || sess.Window == "pimono":
			info, _ := h.chat.sessionCopy(session)
			res = h.cePiSubagent(info, tool)
		case isClaudeHarness(sess.Window):
			info, _ := h.chat.sessionCopy(session)
			res = h.ceClaudeSubagent(info, tool)
		}
	}
	res["t"] = "subagent"
	res["tool"] = m["tool"]
	res["session"] = session
	_ = c.SendJSON(res)
}

var ceResumedRe = regexp.MustCompile(`\\?"resumedAgentId\\?":\s*\\?"([0-9A-Za-z_-]{1,100})`)

// ceClaudeSubagent reads the steps of a Claude Code subagent: <chat>/subagents/agent-<id>.jsonl, and agent-<id>.meta.json
// names the tool call that started it. A SendMessage that resumed one names the agent in its result.
func (h *Hub) ceClaudeSubagent(sess SessionInfo, tool string) Msg {
	base, ok := strings.CutSuffix(sess.JSONLFile, ".jsonl")
	if !ok {
		return ceNoneSteps()
	}
	dir := filepath.Join(base, "subagents")
	name := ""
	list, _ := os.ReadDir(dir)
	for _, e := range list {
		if n, ok := strings.CutSuffix(e.Name(), ".meta.json"); ok && ceReadJSONMap(filepath.Join(dir, e.Name()))["toolUseId"] == tool {
			name = n
			break
		}
	}
	ended := false
	if f, err := os.Open(sess.JSONLFile); err == nil {
		mark := []byte("<tool-use-id>" + tool + "</tool-use-id>")
		eachLine(f, func(line []byte) bool {
			if !bytes.Contains(line, []byte(tool)) {
				return true
			}
			if bytes.Contains(line, mark) && bytes.Contains(line, []byte("<status>")) {
				ended = true
			}
			if m := ceResumedRe.FindSubmatch(line); m != nil && name == "" {
				name = "agent-" + string(m[1])
			}
			return true
		})
		f.Close()
	}
	f, err := os.Open(filepath.Join(dir, name+".jsonl"))
	if name == "" || err != nil {
		return ceNoneSteps()
	}
	defer f.Close()
	meta := ceReadJSONMap(filepath.Join(dir, name+".meta.json"))
	items := []Msg{}
	eachLine(f, func(line []byte) bool {
		items = append(items, parseChatLine(line, nil, true)...)
		return true
	})
	title := "Subagent"
	for _, k := range []string{"agentType", "description"} {
		if s, _ := meta[k].(string); s != "" {
			title = s
		}
	}
	return Msg{
		"found":   true,
		"title":   title,
		"done":    ended || isTruthy(meta["finished"]) || isTruthy(meta["stoppedByUser"]) || isTruthy(meta["worktreeCleanlyRemoved"]),
		"items":   items[max(len(items)-ceSubagentMaxHist, 0):],
		"harness": sess.Window,
	}
}

// codexRollout is the rollout file of a Codex thread, or "".
func (h *Hub) codexRollout(id string) string {
	if !ceToolIDRe.MatchString(id) {
		return ""
	}
	l, _ := filepath.Glob(filepath.Join(h.home, ".codex", "sessions", "*", "*", "*", "rollout-*"+id+".jsonl"))
	if len(l) == 0 {
		return ""
	}
	return l[len(l)-1]
}

// eachFileLine calls fn for each line of a file. False: it cannot be read.
func eachFileLine(path string, fn func([]byte)) bool {
	f, err := os.Open(path)
	if err != nil {
		return false
	}
	defer f.Close()
	eachLine(f, func(line []byte) bool {
		fn(line)
		return true
	})
	return true
}

// ceCodexSubagent reads the steps of a Codex subagent: the output of its spawn_agent call in the rollout of the chat names
// the thread of the child, which has a rollout of its own.
func (h *Hub) ceCodexSubagent(sess SessionInfo, tool string) Msg {
	id, _ := chatIDOf(sess.JSONLFile).(string)
	parent := h.codexRollout(id)
	if parent == "" {
		return ceNoneSteps()
	}
	child, title := "", "Subagent"
	eachFileLine(parent, func(line []byte) {
		if child != "" || !bytes.Contains(line, []byte(tool)) || !bytes.Contains(line, []byte("function_call_output")) {
			return
		}
		var e map[string]any
		if json.Unmarshal(line, &e) != nil {
			return
		}
		p := mapOf(e["payload"])
		if p["type"] != "function_call_output" || p["call_id"] != tool {
			return
		}
		out := mapOf(p["output"])
		if text, ok := out["content"].(string); ok || out == nil {
			if !ok {
				text = codexText(p["output"], "")
			}
			out = nil
			_ = json.Unmarshal([]byte(text), &out)
		}
		child = h.codexRollout(jstr(out["agent_id"]))
		title = cmp.Or(jstr(out["nickname"]), title)
	})
	if child == "" { // the child starts: its rollout comes soon
		res := ceNoneSteps()
		res["done"] = false
		return res
	}
	items, done := []Msg{}, false
	eachFileLine(child, func(line []byte) {
		var e map[string]any
		if json.Unmarshal(line, &e) != nil {
			return
		}
		if e["type"] == "event_msg" { // the last turn tells if the child works
			switch mapOf(e["payload"])["type"] {
			case "task_started":
				done = false
			case "task_complete", "turn_aborted":
				done = true
			}
		}
		items = append(items, codexItems(e)...)
	})
	return Msg{"found": true, "title": title, "done": done, "items": items[max(len(items)-ceSubagentMaxHist, 0):], "harness": "codex"}
}

// cePiSubagent reads the steps of the agents of one task call of Oh My Pi. The result of the call names them, and each one
// writes <chat file without .jsonl>/<agent>.jsonl.
func (h *Hub) cePiSubagent(sess SessionInfo, tool string) Msg {
	files := h.chat.transcripts(sess)
	if len(files) == 0 {
		return ceNoneSteps()
	}
	title := "Subagent"
	var details map[string]any
	eachFileLine(files[0], func(line []byte) {
		if !bytes.Contains(line, []byte(tool)) {
			return
		}
		var e map[string]any
		if json.Unmarshal(line, &e) != nil {
			return
		}
		m := mapOf(e["message"])
		if m["role"] == "toolResult" && m["toolCallId"] == tool {
			details = mapOf(m["details"])
		}
		for _, x := range listOf(m["content"]) {
			if c := mapOf(x); c["type"] == "toolCall" && c["id"] == tool {
				title = cmp.Or(jstr(mapOf(c["arguments"])["i"]), title)
			}
		}
	})
	list := listOf(details["progress"])
	done := true
	for _, x := range list {
		if s := mapOf(x)["status"]; s == "pending" || s == "running" {
			done = false
		}
	}
	if len(list) == 0 {
		list = listOf(details["results"])
	}
	dir := strings.TrimSuffix(files[0], ".jsonl")
	found, items := false, []Msg{}
	for _, x := range list {
		id := jstr(mapOf(x)["id"])
		if !ceToolIDRe.MatchString(id) {
			continue
		}
		if !found && pathExists(filepath.Join(dir, id+".md")) { // the report of the first agent
			done = true
		}
		found = true
		eachFileLine(filepath.Join(dir, id+".jsonl"), func(line []byte) { items = append(items, parseChatLine(line, nil, false)...) })
	}
	if !found {
		return ceNoneSteps()
	}
	return Msg{"found": true, "title": title, "done": done, "items": items[max(len(items)-ceSubagentMaxHist, 0):], "harness": sess.Window}
}

var (
	codexTools      = map[string]string{"exec_command": "Bash", "shell": "Bash", "local_shell": "Bash", "container_exec": "Bash", "shell_command": "Bash", "view_image": "Read", "apply_patch": "Edit", "web_search": "WebSearch"}
	reCodexPicture  = regexp.MustCompile(`^<image\b[^>]*\bpath="([^"]+)"[^>]*>$`)
	reCodexShell    = regexp.MustCompile(`^(?:bash|sh) -lc `)
	reCodexPatch    = regexp.MustCompile(`(?m)^\*\*\* (?:Update|Add|Delete) File: (.+)$`)
	reCodexScript   = regexp.MustCompile(`\bcmd:\s*("(?:[^"\\]|\\.)*")`)
	reCodexFrame    = regexp.MustCompile(`^Script completed\nWall time [^\n]*\nOutput:\n`)
	reCodexFailed   = regexp.MustCompile(`^(?:error|Exited \(status [1-9])`)
	reCodexToolBase = regexp.MustCompile(`^.*(?:[.:/]|__)`)
)

// codexText joins the texts of a list of content blocks. A string stays, another value is JSON.
func codexText(v any, sep string) string {
	l, ok := v.([]any)
	if !ok {
		return jstr(v)
	}
	parts := make([]string, len(l))
	for i, x := range l {
		parts[i], _ = mapOf(x)["text"].(string)
	}
	return strings.Join(parts, sep)
}

// codexItems gives the chat items of one line of a Codex rollout.
func codexItems(e map[string]any) []Msg {
	p := mapOf(e["payload"])
	ts, dated := parseISOMs(jstr(e["timestamp"]))
	one := func(id, kind string, m Msg) []Msg {
		m["id"], m["kind"] = id, kind
		if dated {
			m["ts"] = ts
		}
		return []Msg{m}
	}
	if e["type"] == "event_msg" && p["type"] == "error" {
		return one("err."+strconv.FormatInt(ts, 10), "error", Msg{"text": cutText(cmp.Or(jstr(p["message"]), "Codex reported an error"))})
	}
	if e["type"] != "response_item" {
		return nil
	}
	call := jstr(p["call_id"])
	id := cmp.Or(jstr(p["id"]), call, "response_item."+strconv.FormatInt(ts, 10))
	call = cmp.Or(call, id)
	tool := func(name string, input map[string]any) []Msg {
		m := Msg(toolItem(map[string]any{"name": name, "input": input}))
		return one(call, "tool", m)
	}
	name := jstr(p["name"])
	base := reCodexToolBase.ReplaceAllString(name, "")
	args := mapOf(p["arguments"])
	if s, ok := p["arguments"].(string); ok && json.Unmarshal([]byte(s), &args) != nil {
		args = map[string]any{"arguments": s}
	}
	switch p["type"] {
	case "message":
		var out []Msg
		var parts []string
		for _, x := range listOf(p["content"]) {
			t, _ := mapOf(x)["text"].(string)
			if p["role"] == "user" {
				if m := reCodexPicture.FindStringSubmatch(t); m != nil {
					out = append(out, one(id+".img"+itoa(len(out)), "image", Msg{"src": m[1]})...)
					continue
				}
				if t == "</image>" {
					continue
				}
			}
			parts = append(parts, t)
		}
		text := strings.TrimSpace(strings.Join(parts, "\n"))
		switch {
		case p["role"] == "user" && reCodexHidden.MatchString(text):
			return nil
		case text == "":
		case p["role"] == "user":
			out = append(out, one(id, "user", Msg{"text": text})...)
		case p["role"] == "assistant":
			out = append(out, one(id, "text", Msg{"text": text})...)
		}
		return out
	case "reasoning":
		if text := strings.TrimSpace(codexText(p["summary"], "\n")); text != "" {
			return one(id, "thinking", Msg{"text": cutText(text)})
		}
	case "local_shell_call", "function_call":
		if p["type"] == "local_shell_call" || codexTools[base] == "Bash" {
			if args == nil {
				args = mapOf(p["action"])
			}
			cmd := args["cmd"]
			if cmd == nil {
				cmd = args["command"]
			}
			text := jstr(cmd)
			if l := listOf(cmd); l != nil {
				words := make([]string, len(l))
				for i, w := range l {
					words[i] = jstr(w)
				}
				text = reCodexShell.ReplaceAllString(strings.Join(words, " "), "")
			}
			return tool("Bash", map[string]any{"command": text})
		}
		switch base {
		case "spawn_agent":
			prompt := jstr(args["message"])
			if prompt == "" {
				prompt = codexText(args["items"], "\n")
			}
			return tool("Task", map[string]any{"description": cmp.Or(jstr(args["agent_type"]), "Subagent"), "prompt": prompt})
		case "update_plan":
			todos := []any{}
			for _, x := range listOf(args["plan"]) {
				if s := mapOf(x); jstr(s["step"]) != "" {
					todos = append(todos, map[string]any{"content": cutText(jstr(s["step"])), "status": cmp.Or(jstr(s["status"]), "pending")})
				}
			}
			return tool("TodoWrite", map[string]any{"todos": todos})
		}
		if codexTools[base] == "Read" && args["file_path"] == nil && args["path"] != nil {
			args["file_path"] = args["path"]
			delete(args, "path")
		}
		return tool(cmp.Or(codexTools[base], name, "tool"), args)
	case "custom_tool_call":
		input := jstr(p["input"])
		if name == "apply_patch" || strings.HasPrefix(input, "*** Begin Patch") {
			var files, old, add []string
			for _, m := range reCodexPatch.FindAllStringSubmatch(input, -1) {
				files = append(files, m[1])
			}
			for _, l := range strings.Split(input, "\n") {
				if strings.HasPrefix(l, "+") && !strings.HasPrefix(l, "+++") {
					add = append(add, l[1:])
				} else if strings.HasPrefix(l, "-") && !strings.HasPrefix(l, "---") {
					old = append(old, l[1:])
				}
			}
			return tool("Edit", map[string]any{"file_path": strings.Join(files, ", "), "old_string": strings.Join(old, "\n"), "new_string": strings.Join(add, "\n")})
		}
		// The exec tool takes a small script that calls tools.exec_command({ cmd: "..." }): show the command.
		if m := reCodexScript.FindStringSubmatch(input); m != nil {
			_ = json.Unmarshal([]byte(m[1]), &input)
		}
		return tool("Bash", map[string]any{"command": input})
	case "function_call_output", "custom_tool_call_output":
		text := codexText(p["output"], "")
		out, keys := mapOf(p["output"]), []string{"content", "output"}
		if out == nil { // a text, or the JSON of { output, metadata }
			text, keys = reCodexFrame.ReplaceAllString(text, ""), keys[1:]
			_ = json.Unmarshal([]byte(text), &out)
		}
		for _, k := range keys {
			if v := out[k]; v != nil {
				text = jstr(v)
				break
			}
		}
		return one(call+".out", "result", Msg{"tool": p["call_id"], "error": reCodexFailed.MatchString(text), "text": cutText(text), "images": []string{}})
	}
	return nil
}

func (h *Hub) ceOpenCodeSubagent(tool string) Msg {
	db, err := h.openCodeDB()
	if err != nil {
		return ceNoneSteps()
	}

	pat := likeText(`"id":"` + tool + `"`)
	var data string
	if err := db.QueryRow(`SELECT data FROM session_message WHERE type = 'assistant' AND data LIKE ? ESCAPE '\' ORDER BY time_created DESC LIMIT 1`, pat).Scan(&data); err != nil {
		return ceNoneSteps()
	}
	var d map[string]any
	if err := json.Unmarshal([]byte(data), &d); err != nil {
		return ceNoneSteps()
	}
	content, _ := d["content"].([]any)
	var call map[string]any
	for _, raw := range content {
		item, _ := raw.(map[string]any)
		if item != nil && item["id"] == tool {
			call = item
			break
		}
	}
	if call == nil {
		return ceNoneSteps()
	}
	state, _ := call["state"].(map[string]any)
	meta, _ := state["metadata"].(map[string]any)
	child, _ := meta["sessionID"].(string)
	if child == "" {
		child, _ = meta["sessionId"].(string)
	}
	if child == "" {
		return ceNoneSteps()
	}
	title := "Subagent"
	if input, ok := state["input"].(map[string]any); ok {
		if desc, ok := input["description"].(string); ok && desc != "" {
			title = desc
		}
	}
	done := state["status"] != "running" && meta["status"] != "running"

	var items []any
	if rows, err := db.Query("SELECT id, type, data FROM session_message WHERE session_id = ? ORDER BY seq", child); err == nil {
		for rows.Next() {
			var mid, typ, mdata string
			if err := rows.Scan(&mid, &typ, &mdata); err != nil {
				continue
			}
			var mv map[string]any
			if err := json.Unmarshal([]byte(mdata), &mv); err != nil {
				continue
			}
			text, _ := mv["text"].(string)
			if text == "" {
				text = joinContentText(mv["content"])
			}
			text = strings.TrimSpace(text)
			if text != "" {
				kind := "text"
				if typ == "user" {
					kind = "user"
				}
				items = append(items, Msg{"id": mid, "kind": kind, "text": cutText(text)})
			}
		}
		rows.Close()
	}
	if len(items) > ceSubagentMaxHist {
		items = items[len(items)-ceSubagentMaxHist:]
	}
	if items == nil {
		items = []any{}
	}
	return Msg{
		"found":   true,
		"title":   title,
		"done":    done,
		"items":   items,
		"harness": "opencode",
		"model":   nil,
		"effort":  nil,
	}
}

func (h *Hub) ceHermesSubagent(tool string) Msg {
	db, err := h.hermesDB()
	if err != nil {
		return ceNoneSteps()
	}

	var ts float64
	var session string // of Hermes: the name of the mtty session says nothing to it
	var calls sql.NullString
	if err := db.QueryRow(`SELECT session_id, timestamp, tool_calls FROM messages WHERE tool_calls LIKE ? ESCAPE '\' ORDER BY id DESC LIMIT 1`, likeText(tool)).Scan(&session, &ts, &calls); err != nil {
		return ceNoneSteps()
	}
	var list []map[string]any
	if calls.String != "" {
		_ = json.Unmarshal([]byte(calls.String), &list)
	}
	var foundCall map[string]any
	for _, call := range list {
		if call["id"] == tool || call["call_id"] == tool {
			foundCall = call
			break
		}
	}
	if foundCall == nil {
		return ceNoneSteps()
	}
	count := 1
	title := "Subagent"
	if fn, ok := foundCall["function"].(map[string]any); ok {
		if argStr, ok := fn["arguments"].(string); ok {
			var args map[string]any
			if json.Unmarshal([]byte(argStr), &args) == nil {
				if tasks, ok := args["tasks"].([]any); ok && len(tasks) > 0 {
					count = len(tasks)
				}
				if desc, ok := args["description"].(string); ok && desc != "" {
					title = desc
				}
			}
		}
	}
	rows, err := db.Query("SELECT id, ended_at FROM sessions WHERE parent_session_id = ? AND source = 'subagent' AND started_at >= ? ORDER BY started_at LIMIT ?", session, ts-2.0, count)
	if err != nil {
		return ceNoneSteps()
	}
	defer rows.Close()

	type kid struct {
		id    string
		ended sql.NullFloat64
	}
	var kids []kid
	for rows.Next() {
		var k kid
		if err := rows.Scan(&k.id, &k.ended); err == nil {
			kids = append(kids, k)
		}
	}
	rows.Close()
	if len(kids) == 0 {
		return ceNoneSteps()
	}
	done := len(kids) == count
	var items []any
	for _, k := range kids {
		if !k.ended.Valid || k.ended.Float64 == 0 {
			done = false
		}
		if mrows, err := db.Query("SELECT id, role, content FROM messages WHERE session_id = ? AND active = 1 ORDER BY id", k.id); err == nil {
			for mrows.Next() {
				var mid int64
				var role string
				var content sql.NullString
				if err := mrows.Scan(&mid, &role, &content); err != nil {
					continue
				}
				t := strings.TrimSpace(content.String)
				if t == "" {
					continue
				}
				kind := "text"
				if role == "user" {
					kind = "user"
				}
				items = append(items, Msg{"id": fmt.Sprintf("%s.%d", k.id, mid), "kind": kind, "text": cutText(t)})
			}
			mrows.Close()
		}
	}
	if len(items) > ceSubagentMaxHist {
		items = items[len(items)-ceSubagentMaxHist:]
	}
	if items == nil {
		items = []any{}
	}
	return Msg{
		"found":   true,
		"title":   title,
		"done":    done,
		"items":   items,
		"harness": "hermes",
		"model":   nil,
		"effort":  nil,
	}
}

// ---- usage-all ----

func (h *Hub) ceHandleUsageAll(c *Client) {
	kept := ceReadJSONMap(filepath.Join(h.cacheDir, "limits.json"))
	accounts := h.loadClaudeAccounts()
	list := make([]Msg, 0, len(accounts)+1)

	for _, a := range accounts {
		k, _ := kept[a.Harness].(map[string]any)
		var five, seven any
		var at int64
		if k != nil {
			if m, ok := k["fiveHour"].(map[string]any); ok {
				five = m
			}
			if m, ok := k["sevenDay"].(map[string]any); ok {
				seven = m
			}
			if f, ok := ceAsFloat(k["at"]); ok {
				at = int64(f)
			}
		}
		list = append(list, Msg{
			"harness":  a.Harness,
			"agent":    "claude",
			"name":     a.Name,
			"signedIn": a.SignedIn,
			"stale":    true,
			"fiveHour": five,
			"sevenDay": seven,
			"windows":  []any{},
			"at":       at,
		})
	}

	if row := h.apAgyPlan(); row != nil {
		list = append(list, row)
	}
	// A new chat has no limits before its first reply: the chats before it have them.
	tries := 5
	for _, f := range h.chatFiles() {
		if f.kind != kindCodex {
			continue
		}
		if u, ok := ceCodexUsage(f.path); ok {
			u["harness"], u["agent"], u["name"], u["signedIn"], u["stale"], u["at"] = "codex", "codex", "Codex", true, true, int64(f.modMs)
			list = append(list, u)
			break
		}
		if tries--; tries == 0 {
			break
		}
	}

	_ = c.SendJSON(Msg{"t": "usage-all", "list": list})
}

// ceCodexUsage gives the plan limits of a Codex rollout. Codex names each limit by its window in minutes: 300 is 5 hours,
// 10080 is 7 days; a plan can have another.
func ceCodexUsage(path string) (Msg, bool) {
	buf, _, ok := ceReadTailBytes(path, 512*1024)
	if !ok {
		return nil, false
	}
	lines := bytes.Split(buf, []byte{'\n'})
	for i := len(lines) - 1; i >= 0; i-- {
		if !bytes.Contains(lines[i], []byte("rate_limits")) {
			continue
		}
		var e struct {
			Payload struct {
				RateLimits map[string]any `json:"rate_limits"`
			} `json:"payload"`
		}
		if json.Unmarshal(lines[i], &e) != nil {
			continue
		}
		var five, seven any
		windows := []any{}
		for _, k := range []string{"primary", "secondary"} {
			w, _ := e.Payload.RateLimits[k].(map[string]any)
			if w["used_percent"] == nil {
				continue
			}
			limit := Msg{"used_percentage": w["used_percent"], "resets_at": w["resets_at"]}
			mins, _ := ceAsFloat(w["window_minutes"])
			switch {
			case mins > 0 && mins <= 360:
				five = limit
			case mins == 10080:
				seven = limit
			default:
				limit["label"] = fmt.Sprintf("%.0f hours", mins/60)
				if math.Mod(mins, 1440) == 0 {
					limit["label"] = fmt.Sprintf("%.0f days", mins/1440)
				}
				windows = append(windows, limit)
			}
		}
		if five != nil || seven != nil || len(windows) > 0 {
			return Msg{
				"fiveHour": five,
				"sevenDay": seven,
				"windows":  windows,
			}, true
		}
	}
	return nil, false
}
