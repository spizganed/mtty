package main

import (
	"bytes"
	"cmp"
	"database/sql"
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
	"sync"
	"sync/atomic"
	"time"
)

const (
	// A turn with no line from the agent for this long counts as silent.
	// OpenCode names a chat a moment after its first turn.
	titleAgain = 6 * time.Second
	titleEvery = time.Second
	// How far the words of a chat item and of its checkpoint can be apart (ms).
	cpMatchEarly = 1500
	cpMatchMs    = 10 * 60 * 1000

	rewoundNote = "<system-reminder>The user set the files of this project back to an earlier state. Files that you read or changed can be different now: read them again before you change them.</system-reminder>"
)

// streamState is what the output of a chat-only program says about its chat: the reply that grows, the model, the mode, the
// context, the sign-in and the last error. Its transcript holds only what is complete.
type streamState struct {
	mu sync.Mutex

	busy, turnSeen      bool
	turn                int // counts the starts of turns and the messages sent: it names the turn that runs now
	asks                []openAsk
	model, mode, effort string
	efforts             []string // the levels of the model in use, as a bridge says. nil: it does not
	modes               []any    // the modes of the agent, as a bridge says. nil: those of its table
	modeAsked, modeWas  string   // a mode change with no answer yet: its request id, and the mode before it
	live, think         []byte
	toolID, toolText    string // the output of a command that runs now
	reply               string // the last reply of the agent
	replyAt             int64
	auth                string // the link of the sign-in page of an ACP agent
	err                 string
	errs                int
	errAt               int64
	retry               string
	retryUntil          time.Time
	errShown            bool                  // the text of the chat has err already
	running             map[string]bool       // the tool calls with no result yet
	skippable           map[string]bool       // running tool calls whose bridge owns their terminal
	runningCmds         map[string]runningCmd // running Bash steps for process-based Skip
	procSkippable       map[string]procTarget // running Bash steps >= skipAfter with a uniquely matched process
	lastSkipScan        time.Time
	edits               map[string]string // running edits -> their file, when the stream says it
	notes               []stepNote        // for stepchanges.go
	lastAt              time.Time

	lastUsage, windows, limits map[string]any
	lastUsageAt                int64          // s
	hitRatio                   float64        // the part of the context from the cache, of an agent that knows no end of it
	sizes                      map[string]any // the context size of each model, from earlier chats: Claude Code tells it only when a turn ends
	cacheTTL                   string
	jobs                       streamJobs
	limitsAt                   int64 // ms
	cost                       any

	// The step limit (chat-prefs.json): the tool calls of the agent itself in this turn, and the turn that got the Stop for them.
	steps      map[string]bool
	stepped    bool // a new one came since the last look
	pauseAsked int
	stopTaken  bool // the program answered a Stop: a turn that starts now is another one
	pausing    int  // it answered the Stop of the step limit, after this many steps, and the turn still ends
	paused     int  // the step limit ended the last turn
	pauseTold  bool

	cmds     map[string]string // the messages in the queue of Claude Code: uuid -> queued, started, completed or cancelled
	commands []any             // the slash commands that the program named

	replays atomic.Bool // the output of an earlier mttyd comes in: it says nothing of now yet
}

// openAsk is a permission request, question or plan that waits for the user.
type openAsk struct {
	id, agent, tool string // agent: the subagent that asks, "": the main turn. tool: the tool call it is about
	req             map[string]any
	at              time.Time
}

// dropAsks forgets the requests that no longer wait. True when there was one.
func (s *streamState) dropAsks(gone func(openAsk) bool) bool {
	n := len(s.asks)
	s.asks = slices.DeleteFunc(s.asks, gone)
	return len(s.asks) != n
}

// stopSteps starts the id of the Stop of the step limit: "stop-steps-<steps>-<time>". The output keeps it, so the next mttyd
// knows why the turn ended.
const stopSteps = "stop-steps-"

func stepsOfStop(id string) int {
	rest, _ := strings.CutPrefix(id, stopSteps)
	steps, _, ok := strings.Cut(rest, "-")
	if n, err := strconv.Atoi(steps); ok && rest != id && err == nil {
		return n
	}
	return 0
}

// toolBegan notes a tool call. own: of the agent itself, not of a helper.
func (s *streamState) toolBegan(id string, own bool) {
	s.running[id] = true
	if own && id != "" && !s.steps[id] {
		s.steps[id], s.stepped = true, true
	}
}

// pauseDue is true once for each turn that reached the step limit. limit is asked only after a new tool call.
func (s *streamState) pauseDue(limit func() int) (steps int, due bool) {
	s.mu.Lock()
	stepped := s.stepped
	s.stepped = false
	s.mu.Unlock()
	if !stepped {
		return 0, false
	}
	n := limit() // a file: not under the lock
	s.mu.Lock()
	defer s.mu.Unlock()
	if n <= 0 || !s.busy || len(s.steps) < n || s.pausing > 0 || s.pauseAsked == s.turn {
		return 0, false
	}
	s.pauseAsked = s.turn
	return n, true
}

// tellPause gives the steps of a turn that the step limit ended, once. s.mu is held.
func (s *streamState) tellPause() int {
	if s.busy || s.paused == 0 || s.pauseTold {
		return 0
	}
	s.pauseTold = true
	return s.paused
}

// lookAtSteps stops a turn that reached the step limit, as the Stop button does.
func (pm *PTYManager) lookAtSteps(ps *ptySession) {
	h := pm.h
	n, due := ps.stream.pauseDue(func() int { n, _ := ceAsUint64(h.chatPrefs()["stepLimit"]); return int(min(n, math.MaxInt32)) })
	if !due {
		return
	}
	h.spawn("step limit", func() {
		if !h.chat.stopTurn(ps, fmt.Sprintf("%s%d-", stopSteps, n)) {
			h.logError("step limit", "the stop did not go in")
			ps.stream.mu.Lock()
			ps.stream.pauseAsked = 0
			ps.stream.mu.Unlock()
		}
	})
}

func (s *streamState) begin() {
	if !s.busy {
		s.busy = true
		s.turn++
	}
}

// busyTurn is the number of the turn that runs now, or 0.
func (s *streamState) busyTurn() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.busy {
		return 0
	}
	return s.turn
}

// streamEnd is a turn that ended: failed, or stopped by the user.
type streamEnd struct{ failed, stopped bool }

type streamEventLine struct {
	Type  string `json:"type"`
	Event struct {
		Type  string `json:"type"`
		Delta struct {
			Type     string `json:"type"`
			Text     string `json:"text"`
			Thinking string `json:"thinking"`
		} `json:"delta"`
	} `json:"event"`
}

// feed takes one line of the output, written at the time at. row: the session list shows something else now.
func (s *streamState) feed(line []byte, at time.Time) (row bool, end *streamEnd) {
	if bytes.HasPrefix(line, []byte(`{"type":"stream_event"`)) {
		var se streamEventLine
		if json.Unmarshal(line, &se) == nil && se.Type == "stream_event" {
			s.mu.Lock()
			defer s.mu.Unlock()
			s.lastAt = at
			if s.running == nil {
				s.running, s.skippable, s.steps = map[string]bool{}, map[string]bool{}, map[string]bool{}
			}
			s.retry = ""
			switch se.Event.Type {
			case "message_start":
				s.begin()
				s.turnSeen = true
				s.reply, s.live, s.think = "", nil, nil
				if s.stopTaken {
					s.stopTaken, s.pausing = false, 0
				}
				s.paused, s.pauseTold = 0, false
			case "content_block_start":
				s.live, s.think = nil, nil
			case "content_block_delta":
				switch se.Event.Delta.Type {
				case "text_delta":
					s.live = append(s.live, se.Event.Delta.Text...)
				case "thinking_delta":
					s.think = append(s.think, se.Event.Delta.Thinking...)
				}
			}
			return false, nil
		}
	}
	var e map[string]any
	if json.Unmarshal(line, &e) != nil {
		return false, nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.lastAt = at
	if s.running == nil {
		s.running, s.skippable, s.steps = map[string]bool{}, map[string]bool{}, map[string]bool{}
	}
	jobs := s.jobs.feed(e, at)
	defer func() { row = row || jobs }()
	msg := mapOf(e["message"])
	switch typ := jstr(e["type"]); typ {
	case "system":
		return s.feedSystem(e, at), nil

	case "command_lifecycle":
		if id := jstr(e["command_uuid"]); id != "" {
			if s.cmds == nil || len(s.cmds) > 200 {
				s.cmds = map[string]string{}
			}
			s.cmds[id] = jstr(e["state"])
			return true, nil
		}

	case "tool_progress":
		s.toolID, s.toolText = jstr(e["tool_use_id"]), jstr(e["output"])
		if isTruthy(e["done"]) {
			s.toolID, s.toolText = "", ""
		}

	case "stream_event":
		s.retry = ""
		ev := mapOf(e["event"])
		delta := mapOf(ev["delta"])
		switch jstr(ev["type"]) {
		case "message_start":
			s.begin()
			s.turnSeen = true
			s.reply, s.live, s.think = "", nil, nil
			if s.stopTaken {
				s.stopTaken, s.pausing = false, 0
			}
			s.paused, s.pauseTold = 0, false
		case "content_block_start":
			s.live, s.think = nil, nil
		case "content_block_delta":
			switch delta["type"] {
			case "text_delta":
				s.live = append(s.live, jstr(delta["text"])...)
			case "thinking_delta":
				s.think = append(s.think, jstr(delta["thinking"])...)
			}
		}

	case "assistant", "user":
		own := !isTruthy(e["parent_tool_use_id"]) // else a line of a subagent
		if typ == "user" && own && !isTruthy(e["isReplay"]) {
			s.begin()
			s.turnSeen, s.reply = false, ""
		}
		if typ == "assistant" {
			s.retry = ""
			if own { // a background subagent works on after the turn
				if l, ok := msg["content"].([]any); !ok || len(l) > 0 { // a bridge ends a text between two turns with an empty one
					s.begin()
					s.turnSeen = true
				}
				text := strings.TrimSpace(joinContentText(msg["content"]))
				// A bridge that streams its text sends an assistant line with no text.
				s.reply = cmp.Or(text, strings.TrimSpace(string(s.live)), s.reply)
				if u := mapOf(msg["usage"]); len(u) > 0 {
					s.noteUsage(u, at)
				}
			}
		}
		for _, x := range listOf(msg["content"]) {
			switch b := mapOf(x); b["type"] {
			case "tool_use":
				id := jstr(b["id"])
				s.toolBegan(id, own)
				if own {
					in := mapOf(b["input"])
					s.noteEdit(id, jstr(b["name"]), jstr(in["file_path"]))
					s.noteRunningCmd(id, jstr(b["name"]), jstr(in["command"]), isTruthy(in["run_in_background"]), at)
				}
			case "tool_result":
				id := jstr(b["tool_use_id"])
				delete(s.running, id)
				delete(s.skippable, id)
				s.noteStepEnd(id, at)
				delete(s.runningCmds, id)
				delete(s.procSkippable, id)
				row = s.dropAsks(func(a openAsk) bool { return id != "" && a.tool == id }) || row
			}
		}
		s.live, s.think = nil, nil
		return row, nil

	case "control_request":
		if r := mapOf(e["request"]); r["subtype"] == "can_use_tool" {
			id := jstr(e["request_id"])
			s.dropAsks(func(a openAsk) bool { return a.id == id })
			s.asks = append(s.asks, openAsk{id, strings.TrimSpace(jstr(r["agent_id"])), jstr(r["tool_use_id"]), r, at})
			return true, nil
		}

	case "control_cancel_request":
		id := jstr(e["request_id"])
		return s.dropAsks(func(a openAsk) bool { return a.id == id }), nil

	case "result":
		// The turn asks nothing more, but a background subagent still waits for its answer.
		s.dropAsks(func(a openAsk) bool { return a.agent == "" })
		end = &streamEnd{failed: isTruthy(e["is_error"]), stopped: !s.busy || e["stop_reason"] == "cancelled"}
		s.reply = cmp.Or(s.reply, strings.TrimSpace(string(s.live)))
		if s.busy || s.pausing > 0 {
			s.paused, s.pausing = s.pausing, 0
		}
		s.err, s.errShown = "", false
		if !end.failed && limitReply(s.reply, at) {
			s.err, s.errShown, s.errAt, end.failed = s.reply, true, at.UnixMilli(), true
		} else if end.failed {
			s.err = cmp.Or(jstr(e["result"]), "The turn failed")
			s.errs++
			s.errAt = at.UnixMilli()
		} else {
			s.reply = cmp.Or(s.reply, strings.TrimSpace(jstr(e["result"])))
		}
		s.replyAt = at.UnixMilli()
		s.busy, s.turnSeen = false, false
		s.live, s.think, s.toolID, s.toolText, s.retry = nil, nil, "", "", ""
		clear(s.running)
		clear(s.skippable)
		clear(s.runningCmds)
		clear(s.edits)
		clear(s.procSkippable)
		clear(s.steps)
		if v := e["total_cost_usd"]; v != nil {
			s.cost = v
		}
		if v := mapOf(e["modelUsage"]); len(v) > 0 {
			s.windows = v
		}
		return true, end

	case "rate_limit_event":
		s.limits, s.limitsAt = streamLimits(mapOf(mapOf(e["rate_limit_info"])["unifiedWindows"])), at.UnixMilli()

	case "control_response":
		r := mapOf(e["response"])
		id, bad := jstr(r["request_id"]), r["subtype"] == "error"
		if id != "" && id == s.modeAsked {
			s.modeAsked = ""
			if bad {
				s.mode = s.modeWas
				return true, nil
			}
		}
		if m := jstr(mapOf(r["response"])["model"]); strings.HasPrefix(id, "model-") && !bad && m != "" {
			s.model = m
		}
		// The answer to a Stop before any reply: no result line comes.
		if strings.HasPrefix(id, "stop-") {
			s.stopTaken = true
			if n := stepsOfStop(id); n > 0 && s.busy {
				s.pausing, s.paused = n, n
			}
			if !s.turnSeen && s.busy {
				s.busy = false
				clear(s.steps)
				if s.paused > 0 {
					return true, &streamEnd{stopped: true}
				}
			}
		}
	}
	return false, nil
}

func (s *streamState) feedSystem(e map[string]any, at time.Time) (row bool) {
	mode, auth := s.mode, s.auth
	switch jstr(e["subtype"]) {
	case "task_updated", "task_notification": // a subagent that ended asks nothing more
		st, task := jstr(mapOf(e["patch"])["status"]), jstr(e["task_id"])
		if e["subtype"] == "task_notification" || (st != "" && st != "running" && st != "pending") {
			return s.dropAsks(func(a openAsk) bool { return a.agent != "" && a.agent == task })
		}
	case "auth": // no link: the sign-in ended
		s.auth = jstr(e["url"])
	case "init":
		s.auth = ""
		s.model, s.mode = jstr(e["model"]), ""
		s.takeMode(e)
		s.effort, s.efforts = cmp.Or(jstr(e["effort"]), s.effort), toldLevels(e["efforts"])
		s.commands = listOf(e["slash_commands"])
	case "commands": // a bridge names the commands of its agent later
		more := listOf(e["slash_commands"])
		s.commands = append(slices.DeleteFunc(slices.Clone(s.commands), func(c any) bool {
			return slices.ContainsFunc(more, func(x any) bool { return commandName(x) == commandName(c) })
		}), more...)
	case "status": // what holds after a request
		if v, ok := e["efforts"]; ok {
			s.efforts = toldLevels(v)
		} else if m := jstr(e["model"]); m != "" && m != s.model {
			s.efforts = nil // those of the model before
		}
		s.takeMode(e)
		s.model = cmp.Or(jstr(e["model"]), s.model)
		if v, ok := e["effort"]; ok {
			s.effort = jstr(v)
		}
	case "context":
		if m := jstr(e["model"]); m != "" && e["used"] != nil && e["size"] != nil {
			s.noteUsage(map[string]any{"input_tokens": e["used"]}, at)
			s.windows = map[string]any{m: map[string]any{"contextWindow": e["size"]}}
			s.hitRatio, _ = ceAsFloat(e["cached"])
		}
	case "task_started":
		if id := jstr(e["tool_use_id"]); id != "" && isTruthy(e["is_backgrounded"]) {
			delete(s.runningCmds, id)
			delete(s.procSkippable, id)
			s.notes = append(s.notes, stepNote{kind: cmdDropped, id: id})
		}
	case "tool_started":
		id := jstr(e["tool_use_id"])
		s.toolBegan(id, true)
		s.noteEdit(id, jstr(e["name"]), "")
		s.noteRunningCmd(id, jstr(e["name"]), jstr(e["command"]), isTruthy(e["run_in_background"]), at)
	case "tool_skippable":
		if id := jstr(e["tool_use_id"]); id != "" {
			s.skippable[id] = true
		}
	case "tool_ended":
		id := jstr(e["tool_use_id"])
		delete(s.running, id)
		delete(s.skippable, id)
		s.noteStepEnd(id, at)
		delete(s.runningCmds, id)
		delete(s.procSkippable, id)
	case "api_retry":
		s.retry = "Retry " + cmp.Or(jstr(e["attempt"]), "1")
		if m := jstr(e["max_retries"]); m != "" && m != "0" {
			s.retry += "/" + m
		}
		if why := retryCause(e); why != "" {
			s.retry += ": " + why
		}
		ms, _ := ceAsFloat(e["retry_delay_ms"])
		s.retryUntil = at.Add(time.Duration(ms) * time.Millisecond)
	}
	return mode != s.mode || auth != s.auth
}

func (s *streamState) noteUsage(u map[string]any, at time.Time) {
	c := mapOf(u["cache_creation"])
	if n, _ := ceAsFloat(c["ephemeral_1h_input_tokens"]); n > 0 {
		s.cacheTTL = "1h"
	} else if n, _ := ceAsFloat(c["ephemeral_5m_input_tokens"]); n > 0 {
		s.cacheTTL = "5m"
	}
	s.lastUsage, s.lastUsageAt = u, at.Unix()
}

// askMode shows another mode at once. A refused request takes it back.
func (s *streamState) askMode(id, mode string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.modeAsked == "" {
		s.modeWas = s.mode
	}
	s.modeAsked, s.mode = id, mode
}

// takeMode reads the mode, and the list of a bridge, from an init or status line. Claude Code says "default" for manual.
func (s *streamState) takeMode(e map[string]any) {
	mode := jstr(e["permissionMode"])
	if l := listOf(e["modes"]); l != nil {
		s.modes = l
	} else if mode == "default" {
		mode = "manual"
	}
	s.mode = cmp.Or(mode, s.mode)
}

// keepMode remembers the mode of the chat of a session.
func (h *Hub) keepMode(ps *ptySession) {
	if s := h.sessionByName(ps.name); s != nil && s.Gen == ps.gen {
		ps.stream.mu.Lock()
		mode := ps.stream.mode
		ps.stream.mu.Unlock()
		id, _ := chatIDOf(s.JSONLFile).(string)
		h.keepChatMode(id, mode)
	}
}

// row puts the state into the session row of the app.
func (s *streamState) row(m Msg, agent string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.mode != "" {
		m["mode"] = s.mode
	}
	if s.modes != nil {
		m["modes"] = s.modes
	}
	m["paused"] = nil
	if !s.busy && s.paused > 0 {
		m["paused"] = s.paused
	}
	s.jobs.row(m)
	m["failed"] = !s.busy && s.err != "" && s.paused == 0
	if s.replyAt > 0 && s.reply != "" {
		m["reply"], m["replyAt"] = ssHead(s.reply, 400), s.replyAt
	}
	if s.auth != "" {
		login := Msg{"url": s.auth, "code": false, "title": "Sign In to " + agent}
		if u, err := url.Parse(s.auth); err == nil && u.Query().Get("user_code") != "" {
			login["shown"] = u.Query().Get("user_code")
		}
		m["login"] = login
	}
}

// usage is the usage message of the chat, or nil before the program named its model.
func (s *streamState) usage() any {
	if s.model == "" {
		return nil
	}
	var context, cache any
	n := func(k string) float64 { v, _ := ceAsFloat(s.lastUsage[k]); return v }
	used := n("input_tokens") + n("cache_read_input_tokens") + n("cache_creation_input_tokens")
	size := s.contextWindow()
	if size == 0 {
		size, _ = ceAsFloat(s.sizes[s.model])
	}
	if size > 0 && s.lastUsage != nil {
		context = Msg{"used_percentage": math.Min(used/size*100, 100), "total_input_tokens": used, "context_window_size": size}
	}
	if cold, until := s.cached(); cold > 0 {
		cache = Msg{"ttl": cmp.Or(s.cacheTTL, "5m"), "expiresAt": until, "hitRatio": nil, "coldTokens": cold}
	} else if s.hitRatio > 0 {
		cache = Msg{"ttl": "", "expiresAt": 0, "hitRatio": s.hitRatio, "coldTokens": nil}
	}
	u := Msg{"fiveHour": s.limits["fiveHour"], "sevenDay": s.limits["sevenDay"], "windows": []Msg{}, "context": context, "cache": cache,
		"model": prettyModel(s.model), "modelId": s.model, "effort": nil}
	if w, ok := s.limits["extra"].([]Msg); ok {
		u["windows"] = w
	}
	if s.effort != "" {
		u["effort"] = s.effort
	}
	if s.efforts != nil {
		u["efforts"] = s.efforts
	}
	return u
}

func (s *streamState) contextWindow() float64 {
	size := func(v any) float64 { f, _ := ceAsFloat(mapOf(v)["contextWindow"]); return f }
	if v, ok := s.windows[s.model]; ok {
		return size(v)
	}
	// "opus[1m]" and "opus", or the only model there is.
	base, _, _ := strings.Cut(s.model, "[")
	var hits []any
	for k, v := range s.windows {
		b, _, _ := strings.Cut(k, "[")
		if len(s.windows) == 1 || strings.HasPrefix(k, base) || strings.HasPrefix(base, b) {
			hits = append(hits, v)
		}
	}
	if len(hits) == 1 {
		return size(hits[0])
	}
	return 0
}

// working is the line under a turn that runs. detail: only what went wrong, the app shows it in red. A long silence is no error.
func (s *streamState) working(now time.Time) any {
	if !s.busy {
		return nil
	}
	out := Msg{"detail": nil}
	if len(s.skippable) > 0 || len(s.procSkippable) > 0 {
		ids := make([]string, 0, len(s.skippable)+len(s.procSkippable))
		for id := range s.skippable {
			ids = append(ids, id)
		}
		for id := range s.procSkippable {
			if !s.skippable[id] {
				ids = append(ids, id)
			}
		}
		slices.Sort(ids)
		out["skippable"] = ids
	}
	if s.retry != "" {
		if wait := math.Ceil(s.retryUntil.Sub(now).Seconds()); wait > 0 {
			out["detail"] = fmt.Sprintf("%s · next try in %.0f s", s.retry, wait)
		} else {
			out["detail"] = s.retry
		}
		return out
	}
	return out
}

func streamLimits(w map[string]any) map[string]any {
	conv := func(v any) Msg {
		m := mapOf(v)
		if len(m) == 0 {
			return nil
		}
		f, _ := ceAsFloat(m["utilization"])
		return Msg{"used_percentage": math.Round(f * 100), "resets_at": m["resetsAt"]}
	}
	out := map[string]any{}
	var extra []Msg
	for k, v := range w {
		m := conv(v)
		switch {
		case m == nil:
		case k == "five_hour":
			out["fiveHour"] = m
		case k == "seven_day":
			out["sevenDay"] = m
		case isTruthy(mapOf(v)["label"]):
			m["label"] = mapOf(v)["label"]
			extra = append(extra, m)
		}
	}
	slices.SortFunc(extra, func(a, b Msg) int { return strings.Compare(a.Str("label"), b.Str("label")) })
	out["extra"] = extra
	return out
}

func retryCause(e map[string]any) string {
	status, _ := ceAsFloat(e["error_status"])
	kind, _ := e["error"].(string)
	none, said := e["error_status"]
	switch {
	case status == 429 || kind == "rate_limit":
		return "Rate limited"
	case status == 529:
		return "The service is overloaded"
	case status >= 500:
		return fmt.Sprintf("Server error %.0f", status)
	case status == 401 || status == 403 || kind == "authentication_failed":
		return "Sign-in refused"
	case said && none == nil && (kind == "" || kind == "unknown" || kind == "server_error"):
		return "No connection to the service"
	}
	return cutDots(oneLine(plainError(jstr(e["error"])), 1000), 80)
}

// plainError gives the readable part of a turn error: the prefix, and the most specific message of the JSON after it.
func plainError(t string) string {
	at := strings.IndexByte(t, '{')
	var j map[string]any
	if at < 0 || json.Unmarshal([]byte(t[at:]), &j) != nil {
		return t
	}
	inner := mapOf(j["error"])
	for _, v := range []any{mapOf(j["metadata"])["raw"], mapOf(inner["metadata"])["raw"], inner["message"], j["message"], j["error"]} {
		if s, _ := v.(string); strings.TrimSpace(s) != "" {
			if head := strings.TrimRight(t[:at], " \t\n:"); head != "" {
				return head + ": " + strings.TrimSpace(s)
			}
			return strings.TrimSpace(s)
		}
	}
	return t
}

var (
	modelPrefixRe = regexp.MustCompile(`^claude-subscription[0-9A-Za-z_-]*:`)
	modelMakerRe  = regexp.MustCompile(`^(?:Claude|Gemini) (\S)`)
	modelRouteRe  = regexp.MustCompile(`^[0-9A-Za-z_.-]+/`)
	modelWideRe   = regexp.MustCompile(`\[.*\]$`)
	modelTierRe   = regexp.MustCompile(`^gemini-([0-9]+(?:\.[0-9]+)?)-([a-z]+)-tiered(?:-[a-z]+)?$`)
	modelClaudeRe = regexp.MustCompile(`^claude-|^(opus|sonnet|haiku|fable)\b`)
	modelVerRe    = regexp.MustCompile(`-([0-9]+)-([0-9]+)(?:-[0-9]{8})?(?:-(low|medium|high|xhigh))?$`)
)

func upperFirst(s string) string {
	if s == "" {
		return s
	}
	return strings.ToUpper(s[:1]) + s[1:]
}

// prettyModel shows "claude-opus-4-1-20250805" as "Opus 4.1". An id of another maker keeps its spelling, with no route.
func prettyModel(id string) string {
	id = modelPrefixRe.ReplaceAllString(id, "claude-")
	id = modelWideRe.ReplaceAllString(modelRouteRe.ReplaceAllString(id, ""), "")
	id = modelMakerRe.ReplaceAllString(id, "$1")
	if m := modelTierRe.FindStringSubmatch(id); m != nil {
		return upperFirst(m[2]) + " " + m[1]
	}
	if rest, ok := strings.CutPrefix(id, "gemini-"); ok && rest != "" {
		words := strings.Split(rest, "-")
		for i := range words {
			words[i] = upperFirst(words[i])
		}
		return strings.Join(words, " ")
	}
	if !modelClaudeRe.MatchString(id) {
		return id
	}
	id = strings.TrimPrefix(id, "claude-")
	if m := modelVerRe.FindStringSubmatchIndex(id); m != nil {
		tail := ""
		if m[6] >= 0 {
			tail = " " + upperFirst(id[m[6]:m[7]])
		}
		id = id[:m[0]] + " " + id[m[2]:m[3]] + "." + id[m[4]:m[5]] + tail
	}
	return upperFirst(id)
}

// ---- the chat of the links

// streamMsg is one message about the stream. A link gets it when sig changed, or again after a reset when it is a chat item.
type streamMsg struct {
	key, sig string
	m        Msg
	live     int // the bytes of a text that grows
}

const (
	liveSmall = 4 << 10
	liveSlow  = 250 * time.Millisecond
)

// livePace is the time between two sends of a live text. Each one has the whole text, so a long one goes out less often.
func livePace(size int) time.Duration {
	return min(chatTailInterval*time.Duration(size)/liveSmall, liveSlow)
}

func sigOf(v any) string {
	if v == nil {
		return "null"
	}
	b, _ := json.Marshal(v)
	return string(b)
}

func workingSig(w any) string {
	m, ok := w.(Msg)
	if !ok {
		return "null"
	}
	sig := "{}"
	if d, ok := m["detail"].(string); ok {
		sig = "d:" + d
	}
	if sk, ok := m["skippable"].([]string); ok && len(sk) > 0 {
		sig += "|s:" + strings.Join(sk, ",")
	}
	return sig
}

// streamMsgs is all that a link must know of the stream of a chat now. items: the chat as the transcript has it. later: a live
// text of this size does not go out now, so it comes with no message.
func (cm *ChatManager) streamMsgs(ps *ptySession, sess SessionInfo, items []Msg, later func(key string, size int) bool) []streamMsg {
	claude := cm.h.isClaude(sess.Window)
	chat := func(item Msg) Msg { return Msg{"t": "chat", "session": ps.name, "items": []Msg{item}} }
	// The transcript can have the text before the stream ends it.
	stored := func(kind, live string) bool {
		live = strings.TrimSpace(live)
		for i := len(items) - 1; i >= 0 && items[i]["kind"] != "user"; i-- {
			if s, _ := items[i]["text"].(string); items[i]["kind"] == kind && strings.Contains(s, live) {
				return true
			}
		}
		return false
	}
	now := time.Now()
	s := &ps.stream
	s.refreshSkippable(ps.livePid(), now)
	s.mu.Lock()
	defer s.mu.Unlock()
	u, w := cm.h.withPlan(sess.Window, s.usage(), s.limitsAt), s.working(now)
	out := []streamMsg{
		{key: "usage", sig: sigOf(u), m: Msg{"t": "usage", "session": ps.name, "usage": u}},
		{key: "working", sig: workingSig(w), m: Msg{"t": "working", "session": ps.name, "working": w}},
	}
	add := func(key, sig string, item Msg) { out = append(out, streamMsg{key: key, sig: sig, m: chat(item)}) }
	grows := func(key, id, kind string, live []byte) {
		x := streamMsg{key: key, sig: itoa(len(live)), live: len(live)}
		if x.live == 0 {
			return
		}
		if !later(key, x.live) {
			text := string(live)
			if stored(kind, text) {
				return
			}
			x.m = chat(Msg{"id": id, "kind": kind, "text": text})
		}
		out = append(out, x)
	}
	// Claude Code and Codex write a failed turn into their transcript.
	if s.err != "" && !s.errShown && (len(items) == 0 || (!claude && sess.Window != "codex")) {
		add("error", itoa(s.errs), Msg{"id": "turn-error-" + itoa(s.errs), "kind": "error", "text": plainError(s.err), "ts": s.errAt})
	}
	grows("think", "live-think", "thinking", s.think)
	grows("live", "live", "text", s.live)
	if s.toolID != "" {
		add("tool", s.toolID+itoa(len(s.toolText)), Msg{"id": s.toolID + ".live", "kind": "result", "tool": s.toolID, "text": s.toolText, "running": true, "images": []string{}})
	}
	return out
}

// sendStream sends what changed in the stream since the last call. st.sendMu is held.
func (cm *ChatManager) sendStream(st *sessionTail, sess SessionInfo, joiner *Client, others []*Client, items []Msg, reset bool, send func(*Client, Msg)) bool {
	ps := cm.h.pty.get(st.name)
	if ps == nil || ps.gen != st.gen || !ps.headless || ps.window == "shell" {
		return false
	}
	was, now := st.sent, time.Now()
	later := func(key string, size int) bool {
		return !reset && was[key] != "" && now.Sub(st.liveAt) < livePace(size)
	}
	list := cm.streamMsgs(ps, sess, items, func(key string, size int) bool { return joiner == nil && later(key, size) })
	if m, ok := cm.checkpointMarks(st, sess, items); ok {
		list = append(list, m)
	}
	st.sent = make(map[string]string, len(list))
	news := false
	for _, x := range list {
		st.sent[x.key] = x.sig
		if joiner != nil {
			send(joiner, x.m)
		}
		if was[x.key] == x.sig && !(reset && x.m["t"] == "chat") {
			continue
		}
		news = true
		if x.live > 0 {
			if x.m == nil || later(x.key, x.live) {
				st.sent[x.key] = was[x.key]
				continue
			}
			st.liveAt = now
		}
		for _, c := range others {
			send(c, x.m)
		}
	}
	return news || ps.busy.Load()
}

// ---- the end of a turn

// streamEnded tells the links of a turn that ended. Claude Code tells it with its Stop hook (runStatusWatcher).
func (pm *PTYManager) streamEnded(ps *ptySession, end *streamEnd) {
	h := pm.h
	h.spawn("chat title", func() {
		h.nameChat(ps, false)
		select {
		case <-ps.exited:
		case <-time.After(titleAgain):
			h.nameChat(ps, true)
		}
	})
	s := h.sessionByName(ps.name)
	if s == nil || s.Gen != ps.gen {
		return
	}
	h.chat.noteTurnEnd(s, end.failed)
	h.tieSentPics(*s)
	goesOn := h.queue.goesOn(ps.name)
	if !goesOn {
		h.spawn("turn changes", func() { h.noteTurnChanges(s) })
	}
	ps.stream.mu.Lock()
	reply, paused, limits, limitsAt := ps.stream.reply, ps.stream.tellPause(), ps.stream.limits, ps.stream.limitsAt
	model, size := ps.stream.model, ps.stream.contextWindow()
	ps.stream.mu.Unlock()
	h.keepContextSize(model, size)
	if id, _ := chatIDOf(s.JSONLFile).(string); id != "" {
		h.keepChatState(ps, id)
	}
	if limits != nil && h.isClaude(ps.window) {
		h.spawn("plan limits", func() { h.keepLimits(ps.window, limits, limitsAt) })
	}
	h.spawn("plan limits", func() { h.planAfterTurn(ps.window) })
	h.BroadcastSessions() // the limit and its wait changed
	if goesOn {
		return
	}
	if paused > 0 {
		h.Broadcast(Msg{"t": "alert", "session": ps.name, "kind": "waiting", "title": fmt.Sprintf("Paused after %d steps", paused), "text": ps.window + " waits in " + filepath.Base(ps.path)})
		return
	}
	if end.stopped || h.isClaude(ps.window) {
		return
	}
	kind, word := "done", "finished"
	if end.failed {
		kind, word = "failed", "failed"
	}
	h.Broadcast(Msg{"t": "alert", "session": ps.name, "kind": kind, "title": s.Title, "helpers": h.helpersOf(ps), "reply": ssHead(reply, 400), "text": ps.window + " " + word + " in " + filepath.Base(ps.path)})
}

var contextSizesMu sync.Mutex

func (h *Hub) contextSizesFile() string { return filepath.Join(h.cacheDir, "context-sizes.json") }

// keepContextSize remembers the context size of a model, so the first turn of the next chat shows its context.
func (h *Hub) keepContextSize(model string, size float64) {
	if model == "" || size <= 0 {
		return
	}
	contextSizesMu.Lock()
	defer contextSizesMu.Unlock()
	kept := ceReadJSONMap(h.contextSizesFile())
	if was, _ := ceAsFloat(kept[model]); was == size {
		return
	}
	if kept == nil {
		kept = map[string]any{}
	}
	kept[model] = size
	if err := ceWriteJSONAtomic(h.contextSizesFile(), kept); err != nil {
		h.logError("context sizes", err.Error())
	}
}

// usageOf is the usage of a chat-only session, or nil.
func (h *Hub) usageOf(session string) any {
	ps := h.pty.get(session)
	if ps == nil || !ps.headless {
		return nil
	}
	ps.stream.mu.Lock()
	defer ps.stream.mu.Unlock()
	return h.withPlan(ps.window, ps.stream.usage(), ps.stream.limitsAt)
}

// runningDelegates counts the helpers of a session that still work.
func (h *Hub) runningDelegates(session string) (n int) {
	for _, d := range h.delegateRows(session) {
		if d["done"] != true {
			n++
		}
	}
	return n
}

// helpersOf counts all helpers of a chat that still work: the subagents of the agent (running or waiting) and the delegates.
func (h *Hub) helpersOf(ps *ptySession) int {
	ps.stream.mu.Lock()
	n := ps.stream.jobs.helperCount()
	ps.stream.mu.Unlock()
	return n + h.runningDelegates(ps.name)
}

// streamAsks tells the links that a permission request waits.
func (pm *PTYManager) streamAsks(ps *ptySession) {
	card := pm.h.permissionPrompt(ps.name)
	if card == nil {
		return
	}
	m := Msg{"t": "alert", "session": ps.name, "kind": "waiting", "title": cmp.Or(card.Str("question"), "Needs your answer"), "text": ps.window + " waits in " + filepath.Base(ps.path)}
	for _, k := range []string{"id", "tool", "reason", "detail", "options"} {
		if v := card[k]; v != nil {
			m[k] = v
		}
	}
	pm.h.Broadcast(m)
}

// nameChat gives a session the title that its agent gave the chat. false: there is none yet. first: then the first message of the
// user is the title, as in History.
func (h *Hub) nameChat(ps *ptySession, first bool) bool {
	s := h.sessionByName(ps.name)
	if s == nil || s.Gen != ps.gen {
		return false
	}
	id, _ := chatIDOf(s.JSONLFile).(string)
	if id == "" {
		return false
	}
	title, _ := h.savedTitles()[id].(string)
	if title == "" {
		title = h.ownTitle(*s, id)
	}
	own := title != ""
	if !own {
		text := h.firstMessage(*s)
		if text != "" {
			h.makeTitles([]Msg{{"id": id, "harness": s.Window, "title": plainText(text)}})
		}
		// An agent that writes no title: a short first message is one.
		if own = slices.Contains(titleKinds, s.Window) && text != "" && !needsTitle(plainText(text)); own || first {
			line, _, _ := strings.Cut(strings.TrimSpace(text), "\n")
			title = cutDots(plainText(line), 80)
		}
	}
	if title = oneLine(title, 120); title == "" || title == s.Title {
		return own
	}
	if h.updateSession(ps.name, ps.gen, func(s *SessionInfo) bool { s.Title = title; return true }) {
		h.BroadcastSessions()
	}
	return own
}

func (h *Hub) ownTitle(s SessionInfo, id string) string {
	var t sql.NullString
	switch s.Window {
	case "opencode":
		if db, err := h.openCodeDB(); err == nil {
			_ = db.QueryRow("SELECT title FROM "+openCodeSessions(db)+" WHERE id = ?", id).Scan(&t)
		}
		if strings.HasPrefix(strings.ToLower(t.String), "new session") { // its placeholder says nothing
			t.String = ""
		}
	case "hermes":
		if db, err := h.hermesDB(); err == nil {
			_ = db.QueryRow("SELECT title FROM sessions WHERE id = ?", id).Scan(&t)
		}
	}
	if t.String != "" {
		return t.String
	}
	for _, path := range h.chat.transcripts(s) {
		if t := claudeTitle(path); t != "" {
			return t
		}
	}
	return ""
}

// firstMessage is the first message of the user in a chat, or "".
func (h *Hub) firstMessage(s SessionInfo) string {
	for _, path := range h.chat.transcripts(s) {
		for _, it := range readChatStart(path) {
			raw, _ := it["text"].(string)
			if text := hideVoice(raw); it["kind"] == "user" && !strings.HasPrefix(text, "/") {
				return text
			}
		}
	}
	return ""
}

// watchTitle shows the title of a chat as soon as its agent sets it, while the turn still runs. text: the message that went in.
// Claude Code names a chat by itself only in a terminal: here it is asked to. It writes the title into the chat.
func (h *Hub) watchTitle(name, text string) {
	ps := h.pty.get(name)
	if ps == nil || !ps.headless || ps.window == "shell" || !ps.titling.CompareAndSwap(false, true) {
		return
	}
	h.spawn("chat title", func() {
		defer ps.titling.Store(false)
		for try := range titleTries {
			if h.nameChat(ps, false) {
				return
			}
			if s := h.sessionByName(name); try == 0 && s != nil && h.isClaude(ps.window) && !h.noTitles() {
				if about := strings.TrimSpace(cmp.Or(h.firstMessage(*s), text)); about != "" && !strings.HasPrefix(about, "/") {
					h.writeControlRequest(name, fmt.Sprintf("title-%d", time.Now().UnixMilli()), Msg{"subtype": "generate_session_title", "description": ssHead(about, 2000), "persist": true})
				}
			}
			select {
			case <-ps.exited:
				return
			case <-time.After(titleEvery):
			}
		}
	})
}

// readChatStart gives the items at the start of a transcript, up to the first message of the user. A line counts whole: a
// picture in the first message makes a long one.
func readChatStart(path string) (out []Msg) {
	f, err := os.Open(path)
	if err != nil {
		return nil
	}
	defer f.Close()
	left := 256 * 1024
	eachLine(f, func(line []byte) bool {
		items := parseChatLine(line, nil, false)
		out = append(out, items...)
		left -= len(line)
		return left > 0 && !slices.ContainsFunc(items, func(it Msg) bool { return it["kind"] == "user" })
	})
	return out
}

// ---- the checkpoints of a chat

// cpVersion counts the changes of all checkpoint lists.
var cpVersion atomic.Int64

// checkpointKey names the chat of a session that has no conversation id yet.
func checkpointKey(s SessionInfo) string { return fmt.Sprintf("%s.%s.%d", s.Name, s.Window, s.Gen) }

// checkpointMarks is the `checkpoints` message: the checkpoint of each user item. false: nothing to send now.
func (cm *ChatManager) checkpointMarks(st *sessionTail, sess SessionInfo, items []Msg) (streamMsg, bool) {
	users := 0
	for _, it := range items {
		if it["kind"] == "user" {
			users++
		}
	}
	// The lists are files: they are read only after a change.
	if seen := fmt.Sprintf("%d %d %s", cpVersion.Load(), users, sess.JSONLFile); st.marksSeen != seen {
		st.marksSeen, st.marks = seen, cm.h.checkpointsOf(sess, items)
		st.changes, st.steps = cm.h.changesOf(sess, st.marks), cm.h.stepsOf(sess)
		st.marksSig = sigOf([]any{st.marks, st.changes, st.steps})
	}
	return streamMsg{key: "checkpoints", sig: st.marksSig, m: Msg{"t": "checkpoints", "session": st.name, "items": st.marks, "changes": st.changes, "steps": st.steps}}, true
}

func (h *Hub) checkpointsOf(sess SessionInfo, items []Msg) map[string]string {
	marks := map[string]string{}
	p, err := h.checkpointProject(sess.Path)
	if err != nil {
		return marks // no project of the user
	}
	id, _ := chatIDOf(sess.JSONLFile).(string)
	key := checkpointKey(sess)
	open := p.meta().List
	open = slices.DeleteFunc(open, func(r checkpointRecord) bool { return r.Text == "" || r.Chat == "" || (r.Chat != id && r.Chat != key) })
	isNew := func(r checkpointRecord) bool { return r.Chat == key }
	adopt := id != "" && (slices.ContainsFunc(open, isNew) || slices.ContainsFunc(p.steps(), isNew))
	for _, it := range items {
		text, _ := it["text"].(string)
		ts, ok := it["ts"].(int64)
		if it["kind"] != "user" || !ok {
			continue
		}
		words := plainText(text)
		// The newest one before the item: the same words can come twice.
		for i := len(open) - 1; i >= 0; i-- {
			if r := open[i]; r.Text == words && r.At <= ts+cpMatchEarly && ts <= r.At+cpMatchMs {
				marks[jstr(it["id"])] = r.ID
				open = slices.Delete(open, i, i+1)
				break
			}
		}
	}
	if adopt { // a resume of the chat runs in another session
		h.spawn("file checkpoint", func() {
			p.mu.Lock()
			defer p.mu.Unlock()
			list, steps := p.meta().List, p.steps()
			for _, l := range [][]checkpointRecord{list, steps} {
				for i := range l {
					if l[i].Chat == key {
						l[i].Chat = id
					}
				}
			}
			if err := cmp.Or(p.save(list), p.saveSteps(steps)); err != nil {
				h.logError("file checkpoint", err.Error())
			}
		})
	}
	return marks
}

// noteRewind keeps that the agent does not know the files after a rewind. It is told with the next message. Back at the files
// that it knows there is nothing to tell.
func (h *Hub) noteRewind(session, id, undo string) {
	h.rewoundMu.Lock()
	defer h.rewoundMu.Unlock()
	if h.rewound == nil {
		h.rewound = map[string]string{}
	}
	if h.rewound[session] == id {
		delete(h.rewound, session)
	} else if h.rewound[session] == "" {
		h.rewound[session] = undo
	}
}

// withRewindNote adds the note to a message of the user. sent: the message arrived.
func (h *Hub) withRewindNote(session, text string) (full string, sent func()) {
	h.rewoundMu.Lock()
	defer h.rewoundMu.Unlock()
	// A slash command takes all text after it as its arguments.
	if h.rewound[session] == "" || strings.HasPrefix(strings.TrimSpace(text), "/") {
		return text, func() {}
	}
	return text + "\n\n" + rewoundNote, func() {
		h.rewoundMu.Lock()
		defer h.rewoundMu.Unlock()
		delete(h.rewound, session)
	}
}
