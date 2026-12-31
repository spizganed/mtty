package main

import (
	"bytes"
	"cmp"
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// The daemon side of the helpers (`mtty-delegate`): the messages of the app and the MCP tools. The engine and the store
// are in cli_extra.go: a run is a process of its own, so it outlives mttyd.

// delegateRecord is what other parts read of a meta file.
type delegateRecord struct {
	ID      string `json:"id"`
	Harness string `json:"harness"`
	Role    string `json:"role"`
	Done    bool   `json:"done"`
}

const (
	delegateStopGrace = 2 * time.Second
	// How long an MCP call waits for a helper of a chat. After it the answer comes as a message in the chat.
	delegateCallWait = 540
	noteTextMax      = 4096
)

// delegateIDs is a set of helpers: the ones that a call waits for, and the ones whose note goes out now.
type delegateIDs struct {
	mu  sync.Mutex
	ids map[string]int
}

func (d *delegateIDs) add(id string) (first bool, drop func()) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.ids == nil {
		d.ids = map[string]int{}
	}
	d.ids[id]++
	return d.ids[id] == 1, func() {
		d.mu.Lock()
		defer d.mu.Unlock()
		if d.ids[id]--; d.ids[id] <= 0 {
			delete(d.ids, id)
		}
	}
}

func (d *delegateIDs) has(id string) bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.ids[id] > 0
}

var delegateWaited, delegateNoting delegateIDs

func safeID(s string) bool {
	if len(s) == 0 || len(s) > 100 {
		return false
	}
	for i := 0; i < len(s); i++ {
		b := s[i]
		if !((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9') || b == '_' || b == '-') {
			return false
		}
	}
	return true
}

func (h *Hub) delegatesRoot() string {
	return filepath.Join(h.home, ".local", "share", "mtty", "delegates")
}

func readDelegateMeta(path string) (*delegateRecord, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var rec delegateRecord
	if err := json.Unmarshal(data, &rec); err != nil {
		return nil, err
	}
	if rec.ID == "" {
		return nil, errors.New("empty delegate id")
	}
	return &rec, nil
}

// markNoted says that the chat has the result: the run stops asking for its note.
func markNoted(root, session, id string) {
	defer dlgLock(root, session, id)()
	if m := dlgRead(dlgMetaPath(root, session, id)); m != nil {
		m["noted"] = true
		dlgSave(root, session, m)
	}
}

func (h *Hub) delegateRows(session string) []Msg {
	// Each write of a run is a rename in its folder. The rows of ended runs stay as they are until then.
	at := time.Time{}
	if st, err := os.Stat(filepath.Join(h.delegatesRoot(), session)); err == nil && safeID(session) {
		at = st.ModTime()
	}
	if v, ok := h.dlgRows.Load(session); ok && !at.IsZero() && v.(dlgSeen).at.Equal(at) {
		return slices.Clone(v.(dlgSeen).rows)
	}
	rows, ended := []Msg{}, true
	for _, d := range dlgList(h.delegatesRoot(), session) {
		row := Msg{"done": truthyVal(d["done"]), "stopped": truthyVal(d["stopped"]), "error": nil}
		for _, k := range []string{"id", "session", "harness", "role", "model", "effort", "waiting", "startedAt", "endedAt"} {
			row[k] = d[k]
		}
		if truthyVal(d["error"]) {
			row["error"] = d["error"]
		}
		rows, ended = append(rows, row), ended && row["done"] == true
	}
	if ended && time.Since(at) > 2*time.Second { // a write in the same moment could have the same time
		h.dlgRows.Store(session, dlgSeen{at, slices.Clone(rows)})
	}
	return rows
}

type dlgSeen struct {
	at   time.Time // of the folder
	rows []Msg
}

// stopDelegate ends a helper. False: this session has none with that id.
func (h *Hub) stopDelegate(session, id string) bool {
	root := h.delegatesRoot()
	if !safeID(session) || !safeID(id) || !pathExists(dlgMetaPath(root, session, id)) {
		return false
	}
	h.spawn("stop of a helper", func() {
		dlgStop(root, session, id, delegateStopGrace)
		h.Broadcast(Msg{"t": "delegates", "session": session, "list": h.chatDelegates(session)})
	})
	return true
}

// sendToDelegate leaves a message of the user for a running helper. The process that runs it takes the file.
func (h *Hub) sendToDelegate(session, id, text string) error {
	if text = strings.TrimSpace(text); text == "" || !safeID(id) {
		return errors.New("Nothing to send")
	}
	root := h.delegatesRoot()
	home, m := dlgFind(root, session, id)
	if m == nil {
		return errors.New("This subagent is gone")
	}
	if truthyVal(m["done"]) {
		return errors.New("This subagent has ended")
	}
	line, err := json.Marshal(text)
	if err != nil {
		return err
	}
	defer dlgLock(root, home, id)()
	f, err := os.OpenFile(filepath.Join(root, home, id+".say"), os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		return err
	}
	_, err = f.Write(append(line, '\n'))
	return errors.Join(err, f.Close())
}

func delegateResultFile(root, session string, m Msg) any {
	file := m.Str("resultFile")
	if file == "" {
		file = filepath.Join(root, session, m.Str("id")+".result.txt")
	}
	if pathExists(file) {
		return file
	}
	return nil
}

var (
	// A time limit or a variable can stand before it.
	reDelegateCall  = regexp.MustCompile(`(?:^|[;&|(\n])\s*(?:\w+=\S*\s+|(?:timeout|nohup|nice|env)\s+(?:(?:-\S+|[\d.]+[smhd]?)\s+)*)*mtty-delegate\s+([a-z]+)\b([^\n]*)`)
	reDelegateFlags = regexp.MustCompile(`--(role|model|effort)(?:=|\s+)(?:"([^"]+)"|'([^']+)'|([^\s;|&"']+))`)
)

// markDelegate marks a tool call that hands work to another agent (Bash `mtty-delegate <harness>`, the MCP tool `delegate`):
// the app shows it as a card and not as a tool row.
func markDelegate(item Msg, input map[string]any) {
	name, _ := item["name"].(string)
	of := map[string]string{}
	if name == "Bash" {
		m := reDelegateCall.FindStringSubmatch(jstr(input["command"]))
		if m == nil {
			return
		}
		of["harness"] = m[1]
		for _, f := range reDelegateFlags.FindAllStringSubmatch(m[2], -1) {
			of[f[1]] = cmp.Or(of[f[1]], f[2], f[3], f[4])
		}
	} else if name == "delegate" || strings.HasSuffix(name, "__delegate") || strings.HasSuffix(name, "_delegate") {
		if a := jstr(input["action"]); a != "" && a != "start" {
			return // status, result and wait are plain steps
		}
		for _, k := range []string{"harness", "role", "model", "effort"} {
			of[k] = jstr(input[k])
		}
		of["harness"] = strings.ToLower(cmp.Or(jstr(input["agent"]), of["harness"])) // older calls say harness
	}
	if !slices.Contains(dlgHarnesses, of["harness"]) {
		return
	}
	item["subagent"] = true
	of["model"], of["effort"] = delegateModel(of["harness"], of["model"], of["effort"])
	for _, k := range []string{"harness", "model", "effort"} {
		if of[k] != "" {
			item[k] = of[k]
		}
	}
	if in, _ := item["input"].(map[string]any); in != nil && of["role"] != "" {
		in["role"] = of["role"] // the title of the card
	}
}

// delegateModel takes the effort out of a model id of Antigravity, which has it at its end ("gemini-4-neon-medium").
func delegateModel(harness, model, effort string) (string, string) {
	if m := reEffortTail.FindStringSubmatch(model); m != nil && harness == "antigravity" {
		return m[1], cmp.Or(effort, m[2])
	}
	return model, effort
}

// markDelegateRun gives the result of a hand-over the id of its run.
func markDelegateRun(item Msg, text string) {
	if m := delegateMarkRe.FindStringSubmatch(text); m != nil {
		item["delegateId"] = m[1]
	}
}

// delegatePage is the work of a helper as the app shows it, or nil when this is no id of one.
func (h *Hub) delegatePage(session, id string) Msg {
	home, m := dlgFind(h.delegatesRoot(), session, id)
	if m == nil {
		return nil
	}
	var stats helperStats
	items := []Msg{}
	eachFileLine(filepath.Join(h.delegatesRoot(), home, id+".jsonl"), func(line []byte) {
		stats.feed(line)
		items = append(items, parseChatLine(line, nil, false)...)
	})
	return Msg{
		"found": true, "title": cmp.Or(m.Str("role"), m.Str("harness"), "Subagent"), "done": truthyVal(m["done"]), "delegateId": id,
		"items": items[max(len(items)-ceSubagentMaxHist, 0):], "harness": m["harness"], "model": m["model"], "effort": m["effort"],
		"stats": stats.msg(ceReadJSONMap(h.contextSizesFile())),
	}
}

func (h *Hub) delegateSteps(session, id string) (Msg, error) {
	root := h.delegatesRoot()
	home, m := dlgFind(root, session, id)
	if m == nil {
		return nil, errors.New("delegate not found")
	}
	items := []Msg{}
	eachFileLine(filepath.Join(root, home, id+".jsonl"), func(line []byte) {
		items = append(items, parseChatLine(line, nil, false)...)
	})
	return Msg{"t": "subagent-steps", "session": session, "id": id, "done": truthyVal(m["done"]), "state": dlgState(m), "items": items}, nil
}

// delegateCall runs a delegate tool: {ok, text?, data?, error?}. It ends when ctx does; the helper goes on.
func (h *Hub) delegateCall(ctx context.Context, cmd, session string, args Msg) Msg {
	root := h.delegatesRoot()
	fail := func(text string) Msg { return Msg{"ok": false, "error": text} }
	id := args.Str("id")
	switch cmd {
	case "delegate":
		return h.runDelegateCall(ctx, session, args)
	case "delegate_status":
		if id != "" {
			_, m := dlgFind(root, session, id)
			if m == nil {
				return fail("Delegate not found: " + id)
			}
			return Msg{"ok": true, "text": dlgStatusLine(m), "data": Msg{"id": id, "state": dlgState(m), "meta": m}}
		}
		list := dlgList(root, session)
		lines := []string{"No delegates."}
		if len(list) > 0 {
			lines = lines[:0]
		}
		for _, m := range list {
			lines = append(lines, dlgStatusLine(m))
		}
		return Msg{"ok": true, "text": strings.Join(lines, "\n"), "data": Msg{"list": append([]Msg{}, list...)}}
	case "delegate_result":
		if id == "" {
			return fail("Missing delegate id")
		}
		home, m := dlgFind(root, session, id)
		if m == nil {
			return fail("Delegate not found: " + id)
		}
		body := dlgResult(root, home, m)
		if body == "" {
			body = "(no output yet)"
		}
		return Msg{"ok": true, "text": body, "data": Msg{"id": id, "resultFile": delegateResultFile(root, home, m)}}
	case "delegate_wait":
		if id == "" {
			return fail("Missing delegate id")
		}
		secs := args.Int("timeout")
		if _, set := args["timeout"].(float64); !set && secs <= 0 {
			secs = 600
		}
		return h.waitDelegate(ctx, session, id, secs)
	}
	return fail("Unknown delegate command")
}

func (h *Hub) waitDelegate(ctx context.Context, session, id string, secs int) Msg {
	root := h.delegatesRoot()
	_, drop := delegateWaited.add(id)
	defer drop()
	tick := time.NewTicker(250 * time.Millisecond)
	defer tick.Stop()
	end := time.Now().Add(time.Duration(secs) * time.Second)
	for {
		home, m := dlgFind(root, session, id)
		if m == nil {
			return Msg{"ok": false, "error": "Delegate not found: " + id}
		}
		state := dlgState(m)
		if truthyVal(m["done"]) {
			body := dlgResult(root, home, m)
			markNoted(root, home, id)
			data := Msg{"id": id, "state": state, "resultFile": delegateResultFile(root, home, m)}
			if state == "ok" {
				if body == "" {
					body = "Done"
				}
				return Msg{"ok": true, "text": body, "data": data}
			}
			why := m.Str("error")
			if why == "" {
				why = state
			}
			return Msg{"ok": false, "error": why, "text": body, "data": data}
		}
		if !time.Now().Before(end) {
			return Msg{"ok": false, "timedOut": true, "error": fmt.Sprintf("Timed out after %ds waiting for %s", secs, id), "data": Msg{"id": id, "state": state}}
		}
		select {
		case <-ctx.Done():
			return Msg{"ok": false, "error": "The call was cancelled"}
		case <-tick.C:
		}
	}
}

// delegateArgv is the command line of a background helper.
func delegateArgv(args Msg, cwd string) []string {
	argv := []string{"delegate", args.Str("harness"), "--bg", "--cwd", cwd}
	for _, k := range []string{"role", "model", "effort", "account"} {
		if v := args.Str(k); v != "" {
			argv = append(argv, "--"+k, v)
		}
	}
	if truthyVal(args["subagents"]) {
		argv = append(argv, "--subagents")
	}
	return append(argv, "--", args.Str("prompt"))
}

// chatEnv is what a command of an agent gets when mttyd starts it: the keys, and the name and the guard of its chat.
func (h *Hub) chatEnv(session string) []string {
	env := keyEnv(h.configDir, os.Environ())
	if session == "" {
		return env
	}
	env = append(env, "MTTY_SESSION="+session)
	if s := h.sessionByName(session); s != nil && s.StatusFile != "" {
		if g, err := os.ReadFile(s.StatusFile + ".guard"); err == nil && len(g) > 0 {
			env = append(env, "POD_GUARD="+string(g))
		}
	}
	return env
}

// startBackgroundDelegate starts `mttyd delegate <agent> --bg`. It gives the id and the marker that names the run.
func (h *Hub) startBackgroundDelegate(ctx context.Context, session string, args Msg) (id, marker string, err error) {
	exe, err := os.Executable()
	if err != nil {
		return "", "", err
	}
	cwd := h.sessionCwd(session, args.Str("cwd"))
	argv := delegateArgv(args, cwd)
	ctx, cancel := context.WithTimeout(ctx, time.Minute)
	defer cancel()
	cmd := exec.CommandContext(ctx, exe, argv...)
	cmd.Dir = cwd
	cmd.WaitDelay = 2 * time.Second // the run in the background may hold the pipes
	cmd.Env = append(os.Environ(), h.chatEnv(session)...)
	var out, errOut bytes.Buffer
	cmd.Stdout, cmd.Stderr = &out, &errOut
	err = cmd.Run()
	if errors.Is(err, exec.ErrWaitDelay) {
		err = nil
	}
	first, _, _ := strings.Cut(out.String(), "\n")
	marker, _, _ = strings.Cut(first, "]")
	rest, ok := strings.CutPrefix(marker, "[mtty-delegate:")
	if err != nil || !ok {
		for _, text := range []string{errOut.String(), out.String(), "The subagent did not start"} {
			if text = strings.TrimSpace(text); text != "" {
				return "", "", errors.New(text)
			}
		}
	}
	id, _, _ = strings.Cut(rest, ":")
	return id, marker + "]", nil
}

// runDelegateCall starts a helper and waits for its answer. With no chat nobody can get a note later: it waits to the end.
func (h *Hub) runDelegateCall(ctx context.Context, session string, args Msg) Msg {
	id, marker, err := h.startBackgroundDelegate(ctx, session, args)
	if err != nil {
		return Msg{"ok": false, "error": err.Error()}
	}
	wait, home := delegateCallWait, session
	if session == "" {
		wait, home = 24*3600, "standalone"
	}
	r := h.waitDelegate(ctx, home, id, wait)
	if r["timedOut"] == true {
		return Msg{"ok": true, "text": marker + "\nIt still works. Go on with other work or end your turn: its answer comes as a message in this chat. Do not start it again."}
	}
	if text, ok := r["text"].(string); ok {
		r["text"] = marker + "\n" + text
	}
	return r
}

// delegateNote is the message that brings the end of a background helper into its chat.
func delegateNote(m Msg, text string, file any) string {
	ended := int64(m.Int("endedAt"))
	if ended == 0 {
		ended = time.Now().UnixMilli()
	}
	note := fmt.Sprintf("[Automated event from mtty-delegate — not user input]\n[mtty-delegate %s %s '%s'] finished: %s after %s",
		m.Str("id"), m.Str("harness"), m.Str("role"), dlgState(m), dlgDuration(ended-int64(m.Int("startedAt"))))
	text = strings.TrimSpace(text)
	if text == "" {
		if e := m.Str("error"); e != "" {
			note += "\n\nError: " + e
		}
		return note
	}
	if len(text) <= noteTextMax {
		return note + "\n\n" + text
	}
	note += "\n\n" + strings.ToValidUTF8(text[:noteTextMax], "")
	if file != nil {
		return note + fmt.Sprintf("\n\n(truncated; full output saved to %v)", file)
	}
	return note + "\n\n(truncated)"
}

// handleDelegatesCheckpointsMsg handles the checkpoint, rewind, delegate and subagent messages.
func (h *Hub) handleDelegatesCheckpointsMsg(c *Client, t string, m Msg) bool {
	session := ceTargetSession(c, m)
	id := m.Str("id")
	switch t {
	case "checkpoint", "checkpoint-snapshot":
		rec, err := h.checkpointSnapshot(session, m.Str("cwd"), m.Str("chat"), m.Str("text"))
		if err != nil {
			h.sendErrorID(c, m["id"], err.Error())
			return true
		}
		_ = c.SendJSON(Msg{"t": "checkpoint", "session": session, "checkpoint": rec})

	case "checkpoint-list", "checkpoints":
		list, err := h.checkpointList(session)
		if err != nil {
			h.sendErrorID(c, m["id"], err.Error())
			return true
		}
		_ = c.SendJSON(Msg{"t": "checkpoints", "session": session, "list": list})

	case "rewind-look", "rewind":
		var r Msg
		var err error
		if t == "rewind-look" {
			r, err = h.checkpointLook(session, id)
		} else {
			var undo string
			var count int
			if undo, count, err = h.checkpointRewind(session, id, m.Str("now")); err == nil {
				h.noteRewind(session, id, undo)
				r = Msg{"t": "rewound", "session": session, "undo": undo, "count": count}
			}
		}
		if err != nil { // the app waits for this answer: the error names what it belongs to
			r = Msg{"t": t, "session": session, "id": m["id"], "error": err.Error()}
		}
		_ = c.SendJSON(r)

	case "turn-diff":
		r, err := h.turnDiff(session, id, m.Str("path"))
		if err != nil {
			r = Msg{"t": t, "session": session, "id": id, "path": m["path"], "error": err.Error()}
		}
		_ = c.SendJSON(r)

	case "delegate-list":
		_ = c.SendJSON(Msg{"t": "delegates", "session": session, "list": h.chatDelegates(session)})

	case "delegate-start":
		h.spawn("delegate start", func() {
			did, _, err := h.startBackgroundDelegate(context.Background(), session, m)
			if err != nil {
				h.sendErrorID(c, m["id"], err.Error())
				return
			}
			_ = c.SendJSON(Msg{"t": "delegate-started", "session": session, "id": did})
			_ = c.SendJSON(Msg{"t": "delegates", "session": session, "list": h.chatDelegates(session)})
		})

	case "delegate-stop", "subagent-stop":
		if !h.stopDelegate(session, id) && safeID(id) {
			// No run of ours: a subagent of the agent itself. The id is its tool call.
			if s := h.sessionByName(session); s != nil && s.Headless {
				h.writeControlRequest(session, "stop-task-"+id, Msg{"subtype": "stop_task", "task_id": id})
			}
		}
		_ = c.SendJSON(Msg{"t": "delegates", "session": session, "list": h.chatDelegates(session)})

	case "delegate-send", "subagent-send", "subagent-say":
		if err := h.sendToDelegate(session, id, m.Str("text")); err != nil {
			h.sendErrorID(c, m["id"], err.Error())
		} else if t == "delegate-send" { // mtty-delegate send waits for this
			_ = c.SendJSON(Msg{"t": "delegate-sent", "session": session, "id": id})
		}

	case "subagent-steps":
		r, err := h.delegateSteps(session, id)
		if err != nil {
			h.sendErrorID(c, m["id"], err.Error())
			return true
		}
		_ = c.SendJSON(r)

	default:
		return false
	}
	return true
}

func newDelegateID() string {
	var b [3]byte
	_, _ = rand.Read(b[:])
	return fmt.Sprintf("del-%s-%x", strconv.FormatInt(time.Now().UnixMilli(), 36), b)
}
