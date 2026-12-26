package main

import (
	"context"
	"fmt"
	"maps"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// The messages that wait for an agent that works. One of mttyd goes in when the turn ends. One of Claude Code (`claude`) is
// with the agent already: it only shows until Claude Code takes it. queue.json keeps them over a restart, in the format of the
// Rust mttyd: {session: [{id, text, files, cid?, claude?, uuid?, sending?, failed?}]}.

const (
	queueTick  = 3 * time.Second // a look while a message waits. A change of a session (BroadcastSessions) looks at once
	queueIdle  = time.Minute     // only failed messages are there: they wait for the user
	queueGrace = time.Minute     // a session that ended can open again (reopen, the host died)
	queueMax   = 100             // of one session
	queueCut   = "mttyd stopped while this message went in. Look at the chat before you send it again."
	queueLost  = "The agent started again before it took this message. Look at the chat before you send it again."
)

type msgQueue struct {
	h    *Hub
	wake chan struct{}

	// mu guards the fields below. No file, program or link is touched under it. A Msg of a list never changes: a change puts
	// a copy in its place.
	mu    sync.Mutex
	lists map[string][]Msg
	force map[string]bool // the user wrote after a usage limit: the next message may go in
	seq   int
	rev   int

	tellMu sync.Mutex // from the look at a list to its send: an older list never comes after a newer one
	saveMu sync.Mutex // the writers of the file take turns
	saved  int

	// Only look uses these.
	gone    map[string]time.Time // the sessions that are not there, and since when
	settled bool                 // the sessions of the last run are open again
}

func queueWaits(x Msg) bool { return !isTruthy(x["failed"]) }

// queueReady: mttyd must still send it.
func queueReady(x Msg) bool {
	return !isTruthy(x["claude"]) && !isTruthy(x["sending"]) && !isTruthy(x["failed"])
}

func (q *msgQueue) file() string { return filepath.Join(q.h.configDir, "queue.json") }

func (q *msgQueue) load(h *Hub) {
	q.h, q.wake = h, make(chan struct{}, 1)
	q.lists, q.force, q.gone = map[string][]Msg{}, map[string]bool{}, map[string]time.Time{}
	for name, v := range ceReadJSONMap(q.file()) {
		for _, raw := range listOf(v) {
			x := Msg(mapOf(raw))
			id, idOK := x["id"].(string)
			_, textOK := x["text"].(string)
			if !idOK || !textOK || (isTruthy(x["claude"]) && x.Str("uuid") == "") {
				continue
			}
			if n, err := strconv.Atoi(strings.TrimPrefix(id, "q")); err == nil {
				q.seq = max(q.seq, n)
			}
			if isTruthy(x["sending"]) { // nobody knows if it arrived: only the user may send it again
				delete(x, "sending")
				x["failed"] = queueCut
			}
			if isTruthy(x["claude"]) {
				x["restored"] = true
			}
			q.lists[name] = append(q.lists[name], x)
		}
	}
}

// edit changes the list of a session and saves the file. fn gets a copy of the list.
func (q *msgQueue) edit(name string, fn func([]Msg) []Msg) {
	q.mu.Lock()
	if l := fn(slices.Clone(q.lists[name])); len(l) > 0 {
		q.lists[name] = l
	} else {
		delete(q.lists, name)
		delete(q.force, name)
	}
	data, err := encodeJSON(q.lists)
	q.rev++
	rev := q.rev
	q.mu.Unlock()

	q.saveMu.Lock()
	defer q.saveMu.Unlock()
	if rev <= q.saved { // a newer state is in the file
		return
	}
	if err == nil {
		err = writeAtomicFile(q.file(), data, 0o600)
	}
	if err != nil {
		q.h.logError("queue", err.Error())
		return
	}
	q.saved = rev
}

func (q *msgQueue) change(name string, fn func([]Msg) []Msg) {
	q.edit(name, fn)
	q.tell(name, nil)
}

func (q *msgQueue) list(name string) []Msg {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.lists[name][:len(q.lists[name]):len(q.lists[name])]
}

// tell sends the queue of a session to one link, or (nil) to the links that show the session.
func (q *msgQueue) tell(name string, one *Client) {
	q.tellMu.Lock()
	defer q.tellMu.Unlock()
	list := []Msg{}
	for _, x := range q.list(name) {
		if isTruthy(x["sending"]) {
			continue
		}
		if x.Str("text") == "" { // the names of its files
			var names []string
			for _, f := range listOf(x["files"]) {
				names = append(names, filepath.Base(jstr(f)))
			}
			x = maps.Clone(x)
			x["text"] = strings.Join(names, " ")
		}
		list = append(list, x)
	}
	q.send(name, one, Msg{"t": "queue", "session": name, "list": list})
}

func (q *msgQueue) send(name string, one *Client, m Msg) {
	to := []*Client{one}
	if one == nil {
		to = q.h.clientList(func(c *Client) bool { return c.shows(name) })
	}
	for _, c := range to {
		_ = c.SendJSON(m)
	}
}

func (c *Client) shows(name string) bool {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	return c.session == name
}

// kick makes the loop look now. It never waits.
func (q *msgQueue) kick() {
	q.mu.Lock()
	n := len(q.lists)
	q.mu.Unlock()
	if n == 0 {
		return
	}
	select {
	case q.wake <- struct{}{}:
	default:
	}
}

// drop: the session is closed, or its name belongs to another chat now.
func (q *msgQueue) drop(name string) {
	if len(q.list(name)) > 0 {
		q.change(name, func([]Msg) []Msg { return nil })
	}
}

// move gives the messages of a chat to the chat that goes on with it.
func (q *msgQueue) move(from, to string) {
	if l := q.list(from); len(l) > 0 && from != to {
		// First the new place: a stop in between keeps them. One that goes in now stays: its send ends it.
		stays := func(x Msg) bool { return isTruthy(x["sending"]) || isTruthy(x["claude"]) }
		l = slices.DeleteFunc(slices.Clone(l), stays)
		q.change(to, func(have []Msg) []Msg { return append(l, have...) })
		q.change(from, func(l []Msg) []Msg { return slices.DeleteFunc(l, func(x Msg) bool { return !stays(x) }) })
	}
}

// has is true when the message cid is in the queue: it waits, or (failed) it could not go in.
func (q *msgQueue) has(name, cid string, failed bool) bool {
	return cid != "" && slices.ContainsFunc(q.list(name), func(x Msg) bool { return jstr(x["cid"]) == cid && queueWaits(x) != failed })
}

// goesOn is true when a message of the queue starts the next turn: the end of this one is no news.
func (q *msgQueue) goesOn(name string) bool {
	ps := q.h.pty.get(name)
	return ps != nil && slices.ContainsFunc(q.list(name), queueWaits) && !q.h.chat.limited(ps)
}

// again lets a message go that is in the list of the arrived ones, when failed says that it did not go in after all.
func (s *sentCids) again(cid string, failed func() bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.now[cid] == nil && failed() {
		s.done = slices.DeleteFunc(s.done, func(x string) bool { return x == cid })
	}
}

// userMessage gives a message of the user to a session: now, or after the turn that runs (queued). why: the error for the
// user, or "".
func (h *Hub) userMessage(name string, m Msg) (queued bool, why string) {
	if why := h.takeOver(name); why != "" {
		return false, why
	}
	s, ps := h.sessionByName(name), h.pty.get(name)
	files, _ := m["files"].([]any)
	if s == nil || ps == nil || !s.Headless || s.Window == "shell" || (strings.TrimSpace(m.Str("text")) == "" && len(files) == 0) {
		return false, h.sendMessage(name, m)
	}
	cid, claude := jstr(m["cid"]), h.isClaude(s.Window)
	item := Msg{"text": m.Str("text"), "files": append([]any{}, files...)}
	if cid != "" {
		item["cid"] = cid
	}
	if p := acpPresetFor(s.Window); !claude && (p.Key != s.Window || !p.Steer) {
		if queued, why = h.queue.hold(ps, item); queued || why != "" {
			return queued, why
		}
	}
	// Claude Code has a queue of its own: a message during a turn goes in at once, and Claude Code reads it at its next step.
	// The uuid takes it back (cancel_async_message), and the stream says when it starts.
	busy, uuid := false, ""
	if claude && (len(files) > 0 || !h.trySlash(s, m.Str("text"))) {
		busy, uuid = ps.stream.busyTurn() > 0, newUUID()
	}
	if !claude || uuid != "" {
		if why = h.sendAs(name, m, uuid); why != "" {
			return false, why
		}
	}
	if failed := h.queue.has(name, cid, true); failed || busy {
		h.queue.change(name, func(l []Msg) []Msg {
			l = withoutFailed(l, cid)
			if busy {
				item["claude"], item["uuid"] = true, uuid
				l = h.queue.appendTo(l, item)
			}
			return l
		})
		h.queue.kick()
	}
	return busy, ""
}

// withoutFailed drops the failed copy of a message that went out again.
func withoutFailed(l []Msg, cid string) []Msg {
	return slices.DeleteFunc(l, func(x Msg) bool { return cid != "" && jstr(x["cid"]) == cid && !queueWaits(x) })
}

// appendTo gives the message its id. q.mu is held.
func (q *msgQueue) appendTo(l []Msg, x Msg) []Msg {
	q.seq++
	x["id"] = fmt.Sprintf("q%d", q.seq)
	return append(l, x)
}

// hold puts a message into the queue when the agent works, or when others wait already. False: it can go in now.
func (q *msgQueue) hold(ps *ptySession, item Msg) (queued bool, why string) {
	name, cid := ps.name, jstr(item["cid"])
	if q.has(name, cid, false) { // mttyd stopped before it noted the cid
		return true, ""
	}
	l := q.list(name)
	waits := slices.ContainsFunc(l, queueWaits)
	if !waits && !ps.stream.replays.Load() && ps.stream.busyTurn() == 0 {
		return false, ""
	}
	if len(l) >= queueMax {
		return false, "Too many messages wait for the agent."
	}
	limited := q.h.chat.limited(ps)
	q.change(name, func(l []Msg) []Msg {
		if limited {
			q.force[name] = true
		}
		return q.appendTo(withoutFailed(l, cid), item)
	})
	q.kick() // the turn can be over since
	return true, ""
}

// unqueue takes a message back. A message that goes in now, or that left the queue, is with the agent.
func (q *msgQueue) unqueue(c *Client, m Msg) {
	name, id, ok := ceTargetSession(c, m), jstr(m["id"]), false
	mine := func(x Msg) bool { return x["id"] == id && !isTruthy(x["sending"]) }
	if l := q.list(name); slices.ContainsFunc(l, mine) {
		x := l[slices.IndexFunc(l, mine)]
		claude := isTruthy(x["claude"])
		if !claude || q.h.writeControlRequest(name, fmt.Sprintf("cancel-%d", time.Now().UnixMilli()), Msg{"subtype": "cancel_async_message", "message_uuid": x["uuid"]}) {
			q.edit(name, func(l []Msg) []Msg {
				n := len(l)
				l = slices.DeleteFunc(l, mine)
				ok = len(l) < n
				return l
			})
		}
		if ok && claude {
			q.h.chat.userCids.cancel(name, jstr(x["cid"]))
		}
	}
	_ = c.SendJSON(Msg{"t": "unqueued", "session": name, "id": m["id"], "ok": ok})
	if ok {
		q.tell(name, nil)
		if !c.shows(name) {
			q.tell(name, c)
		}
	}
}

func (q *msgQueue) loop(ctx context.Context) {
	for {
		var tick <-chan time.Time
		q.mu.Lock()
		if len(q.lists) > 0 {
			tick = time.After(queueIdle)
		}
		for _, l := range q.lists {
			if slices.ContainsFunc(l, queueWaits) {
				tick = time.After(queueTick)
				break
			}
		}
		q.mu.Unlock()
		select {
		case <-ctx.Done():
			return
		case <-q.wake:
		case <-tick:
		}
		func() {
			defer q.h.guard("queue")
			q.look(time.Now())
		}()
	}
}

// look sends the messages whose turn it is, and forgets those that have nowhere to go.
func (q *msgQueue) look(now time.Time) {
	h := q.h
	h.open.mu.Lock()
	opened := h.open.ready
	h.open.mu.Unlock()
	q.mu.Lock()
	lists := maps.Clone(q.lists)
	q.mu.Unlock()
	maps.DeleteFunc(q.gone, func(name string, _ time.Time) bool { return lists[name] == nil })
	for name, l := range lists {
		s := h.sessionByName(name)
		if s == nil {
			if _, ok := q.gone[name]; !ok {
				q.gone[name] = now
			}
			if opened && (!q.settled || now.Sub(q.gone[name]) > queueGrace) {
				q.drop(name)
			}
			continue
		}
		delete(q.gone, name)
		ps := h.pty.get(name)
		if ps == nil || ps.gen != s.Gen || ps.stream.replays.Load() {
			continue
		}
		if over, lost := ps.stream.tookQueued(); slices.ContainsFunc(l, func(x Msg) bool { return over(x) || lost(x) }) {
			q.change(name, func(l []Msg) []Msg {
				for i, x := range l {
					if lost(x) {
						l[i] = maps.Clone(x)
						l[i]["failed"] = queueLost
						delete(l[i], "claude")
					}
				}
				return slices.DeleteFunc(l, over)
			})
		}
		if slices.ContainsFunc(l, queueReady) && q.mayGo(s, ps, l) {
			q.sendNext(name)
		}
	}
	q.settled = q.settled || opened
}

// tookQueued tells which messages Claude Code took out of its queue (over), and which went with the queue of a program that
// ended (lost).
func (s *streamState) tookQueued() (over, lost func(Msg) bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	cmds, busy := maps.Clone(s.cmds), s.busy
	over = func(x Msg) bool {
		if !isTruthy(x["claude"]) {
			return false
		}
		state, known := cmds[x.Str("uuid")]
		if !known {
			return !busy && !isTruthy(x["restored"])
		}
		return state == "started" || state == "completed" || state == "cancelled"
	}
	lost = func(x Msg) bool {
		_, known := cmds[x.Str("uuid")]
		return isTruthy(x["claude"]) && isTruthy(x["restored"]) && !known
	}
	return over, lost
}

// mayGo is true when the agent is idle and nothing else waits for the user.
func (q *msgQueue) mayGo(s *SessionInfo, ps *ptySession, l []Msg) bool {
	h, name := q.h, s.Name
	ps.stream.mu.Lock()
	works := ps.stream.busy || ps.stream.auth != ""
	ps.stream.mu.Unlock()
	if works || ps.busy.Load() || !s.Ready || h.outsideMark(s) != nil || slices.ContainsFunc(l, func(x Msg) bool { return isTruthy(x["sending"]) }) {
		return false
	}
	if s.Window != "antigravity" && h.permissionPrompt(name) != nil { // that one closes its open cards when a message comes
		return false
	}
	if _, runs := h.chat.resending.Load(name); runs { // the message of the limit goes first
		return false
	}
	q.mu.Lock()
	force := q.force[name]
	q.mu.Unlock()
	return force || !h.chat.limited(ps)
}

// sendNext sends the first message that waits. Its mark is in the file before the write, so a stop of mttyd in the write
// neither loses it nor sends it twice.
func (q *msgQueue) sendNext(name string) {
	var item Msg
	q.change(name, func(l []Msg) []Msg {
		if i := slices.IndexFunc(l, queueReady); i >= 0 {
			item, l[i] = l[i], maps.Clone(l[i])
			l[i]["sending"] = true
			delete(q.force, name)
		}
		return l
	})
	if item == nil { // the user took it back
		return
	}
	// Its own task, one for each session: a checkpoint takes long, and the other chats must not wait.
	q.h.spawn("queued message", func() {
		why := "The message did not go in."
		defer func() { q.sent(name, item, why) }() // also after a panic
		why = q.h.sendMessage(name, Msg{"text": item["text"], "files": item["files"], "cid": item["cid"]})
	})
}

// sent takes a message out of the queue, or keeps it as failed: the same cid can go again, and a take-back finds it.
func (q *msgQueue) sent(name string, item Msg, why string) {
	kept := false
	q.change(name, func(l []Msg) []Msg {
		i := slices.IndexFunc(l, func(x Msg) bool { return x["id"] == item["id"] })
		switch {
		case i < 0:
		case why == "":
			l = slices.Delete(l, i, i+1)
		default:
			kept, l[i] = true, maps.Clone(item)
			l[i]["failed"] = why
		}
		return l
	})
	if why != "" {
		q.h.logError("queued message", why)
	}
	if kept && item["cid"] != nil {
		q.send(name, nil, Msg{"t": "send-failed", "session": name, "cid": item["cid"], "error": why})
	}
	q.kick() // a slash command starts no turn
}
