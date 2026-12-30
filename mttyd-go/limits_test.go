package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestLimitInfo(t *testing.T) {
	now := time.Date(2026, 11, 23, 14, 0, 0, 0, ssZone())
	at := func(day, hour, minute int) int64 {
		return time.Date(2026, 11, day, hour, minute, 0, 0, ssZone()).Unix()
	}
	for text, want := range map[string]int64{
		"You've hit your limit · resets 6pm":                                             at(23, 18, 0),
		"Usage limit reached. Try again at 1:30 PM.":                                     at(24, 13, 30),
		"You have hit your usage limit. Try again in 2 hours 5 minutes.":                 now.Unix() + 7500,
		"429 Too Many Requests. Retry after 120 seconds":                                 now.Unix() + 120,
		"RESOURCE_EXHAUSTED: quota exceeded until 2026-11-24T03:00:00Z":                  1795489200,
		"⚠ Individual quota reached. Resets in 32m41s.":                                  now.Unix() + 32*60 + 41,
		`{"type":"FreeUsageLimitError","message":"Free usage limit reached."}`:           0,
		"google/gemma is temporarily rate-limited upstream. Please retry shortly":        0,
		"Rate limit exceeded, retry-after: 99999999999999999999, or wait in 0 seconds .": 0,
	} {
		if got, ok := limitInfo(text, now); !ok || got != want {
			t.Errorf("%q: %d %v, want %d", text, got, ok, want)
		}
	}
	for _, text := range []string{"Model not found", ""} {
		if _, ok := limitInfo(text, now); ok {
			t.Errorf("%q is a limit", text)
		}
	}
}

func TestSessionStateKeepsTheRustFile(t *testing.T) {
	file := filepath.Join(t.TempDir(), "session-state.json")
	writeText(t, file, `{"answered":[["s.r1",[18446744073709551615,1764000000,123456789]]],"sentCids":[["c2",true],["c1",false]],"limitWaits":[["s",1764000000.0]],"bad":7}`)
	st := loadSessionState(file)
	if save := st.change(func(*stateMaps) {}); save != nil {
		t.Error("a write with no change")
	}
	first := st.change(func(m *stateMaps) { m.set("lastSent", "s", "one") })
	second := st.change(func(m *stateMaps) {
		m.set("lastSent", "s", "two")
		m.dropSessions(func(s string) bool { return s == "gone" })
	})
	if err := second(); err != nil {
		t.Fatal(err)
	}
	if err := first(); err != nil { // the older write comes last
		t.Fatal(err)
	}
	same(t, "file", readText(t, file), `{"answered":[["s.r1",[18446744073709551615,1764000000,123456789]]],"lastSent":[["s","two"]],"limitWaits":[["s",1764000000.0]],"sentCids":[["c2",true],["c1",false]]}`)
	loadSessionState(file).read(func(m *stateMaps) {
		at, ok := m.num("limitWaits", "s")
		same(t, "wait", []any{at, ok}, []any{1764000000.0, true})
	})
	st.change(func(m *stateMaps) { m.dropSessions(func(string) bool { return true }) })
	same(t, "message ids are no sessions", len(st.maps.m["sentCids"]), 2)
	same(t, "the answers go with their session", len(st.maps.m["answered"]), 0)
}

func TestStepsAndPause(t *testing.T) {
	const start, end = `{"type":"stream_event","event":{"type":"message_start"}}`, `{"type":"result","stop_reason":"cancelled"}`
	claude := func(id, parent string) string {
		return `{"type":"assistant","parent_tool_use_id":` + parent + `,"message":{"content":[{"type":"tool_use","id":"` + id + `","name":"Bash","input":{}}]}}`
	}
	took := func(id string) string {
		return `{"type":"control_response","response":{"subtype":"success","request_id":"` + id + `"}}`
	}
	for _, call := range []func(string) string{func(id string) string { return claude(id, "null") }, func(id string) string { return `{"type":"system","subtype":"tool_started","tool_use_id":"` + id + `"}` }} {
		var s streamState
		feedAll(&s, start, call("a"), call("b"), call("b"), claude("h", `"a"`))
		same(t, "own calls", len(s.steps), 2)
		n, due := s.pauseDue(func() int { return 3 })
		same(t, "under the limit", []any{n, due}, []any{0, false})
		feedAll(&s, call("c"))
		n, due = s.pauseDue(func() int { return 3 })
		same(t, "at the limit", []any{n, due}, []any{3, true})
		feedAll(&s, call("d"))
		_, due = s.pauseDue(func() int { return 3 })
		same(t, "once", due, false)
		feedAll(&s, end, start, call("e"))
		_, due = s.pauseDue(func() int { return 1 })
		same(t, "the next turn counts from 0", []any{len(s.steps), due}, []any{1, true})
	}
	paused := func(s *streamState) any {
		m := Msg{}
		s.row(m, "x")
		return m["paused"]
	}
	const user = `{"type":"user","message":{"content":"x"}}`
	var s streamState
	feedAll(&s, start, `{"type":"assistant","message":{"content":[]}}`, took("stop-steps-50-123"))
	same(t, "the turn still ends", paused(&s), nil)
	feedAll(&s, end)
	same(t, "paused", paused(&s), 50)
	same(t, "told once", []int{s.tellPause(), s.tellPause()}, []int{50, 0})
	feedAll(&s, start, end)
	same(t, "the next turn", paused(&s), nil)
	// Between a tool result and the next reply: Claude Code writes a last user line, then the result.
	feedAll(&s, start, user, took("stop-steps-50-124"))
	same(t, "no reply had begun", []any{paused(&s), s.tellPause()}, []any{50, 50})
	feedAll(&s, user, end)
	same(t, "still paused", []any{paused(&s), s.tellPause()}, []any{50, 0})
	// The Stop button is no pause, and a Stop after the end of the turn is none.
	feedAll(&s, start, took("stop-5"), end, took("stop-steps-50-125"), start, end)
	same(t, "no pause", paused(&s), nil)
}

// limitHub is a chatHub that ends its programs and its writes before the home goes.
func limitHub(t *testing.T) *Hub {
	h := chatHub(t)
	t.Cleanup(func() {
		h.pty.Shutdown(2 * time.Second)
		st := h.chat.state
		coreWait(t, "the last write of the state", func() bool {
			st.mu.Lock()
			defer st.mu.Unlock()
			st.saveMu.Lock()
			defer st.saveMu.Unlock()
			return st.saved == st.rev
		})
	})
	return h
}

// limitRow is the row of a session as the app gets it.
func limitRow(h *Hub, name string) Msg {
	for _, r := range h.SessionsPayload()["list"].([]Msg) {
		if r["name"] == name {
			return r
		}
	}
	return nil
}

func TestStepLimitPausesEachAgent(t *testing.T) {
	h := limitHub(t)
	quietTitles(h)
	chatWrite(t, filepath.Join(h.configDir, "chat-prefs.json"), Msg{"stepLimit": 2})
	l := chatDial(t, h)
	for i, window := range []string{"claude", "codex", "pi", "grok"} {
		name := "s" + itoa(i)
		call := `{"type":"system","subtype":"tool_started","tool_use_id":"%s"}`
		if window == "claude" {
			call = `{"type":"assistant","message":{"content":[{"type":"tool_use","id":"%s"}]}}`
		}
		script := `read -r msg; echo '{"type":"stream_event","event":{"type":"message_start"}}'; echo '` + fmt.Sprintf(call, "a") + `'; echo '` + fmt.Sprintf(call, "b") + `'
read -r stop; id=${stop#*request_id\":\"}; id=${id%%\"*}; echo '{"type":"control_response","response":{"subtype":"success","request_id":"'$id'"}}'
echo '{"type":"result","stop_reason":"cancelled"}'; read -r msg; echo "$msg" > ` + h.home + `/next; exec sleep 60`
		fixAgent(t, h, name, window, script, true)
		same(t, "send", h.sendMessage(name, Msg{"text": "go"}), "")
		a := l.wait("the alert", func(m Msg) bool { return m["t"] == "alert" && m["session"] == name })
		same(t, "alert", []any{a["kind"], a["title"]}, []any{"waiting", "Paused after 2 steps"})
		row := limitRow(h, name)
		same(t, window, []any{row["paused"], row["busy"], row["failed"]}, []any{2, false, false})
		same(t, "go on", h.sendMessage(name, Msg{"text": "Continue"}), "")
		same(t, "a new turn", limitRow(h, name)["paused"], nil)
	}
}

// limitAgent answers each message with a line of the file reply, and notes the message in the file got.
func limitAgent(t *testing.T, h *Hub, name, window string) (got func() []string, answer func(string)) {
	t.Helper()
	in, out := filepath.Join(h.home, name+".got"), filepath.Join(h.home, name+".reply")
	fixAgent(t, h, name, window, `while read -r line; do printf "%s\n" "$line" >> `+in+`; cat `+out+`; done`, true)
	return func() []string {
			b, _ := os.ReadFile(in)
			return strings.Split(strings.TrimSpace(string(b)), "\n")
		}, func(line string) {
			writeText(t, out, line)
		}
}

const limitFail = `{"type":"result","is_error":true,"result":"Usage limit reached. Try again in 10 minutes."}` + "\n"

func TestLimitWaitsAndSendsOnce(t *testing.T) {
	h := limitHub(t)
	got, answer := limitAgent(t, h, "s", "codex")
	answer(limitFail)
	send := func(m Msg) {
		t.Helper()
		m["t"], m["session"] = "send", "s"
		h.Dispatch(&Client{}, m)
	}
	state := func(name string) (v any) {
		h.chat.state.read(func(st *stateMaps) { v = st.get(name, "s") })
		return v
	}
	card := func() Msg { l, _ := limitRow(h, "s")["limit"].(Msg); return l }
	waits := func() bool { l := card(); return l != nil && l["wait"] == true }
	now := time.Now()

	send(Msg{"text": "do it", "files": []any{"/tmp/a.txt"}, "cid": "c1"})
	coreWait(t, "the wait", waits)
	l := card()
	same(t, "the card", []any{l["retry"], l["accounts"], l["mode"], l["willHandOff"], l["coldTokens"], limitRow(h, "s")["failed"]}, []any{false, []Msg{}, "auto", false, nil, false})
	if at := l["at"].(int64); at != l["resetsAt"] || at < now.Unix()+590 || at > now.Unix()+610 {
		t.Errorf("at: %v", l)
	}
	send(Msg{"text": "do it", "files": []any{"/tmp/a.txt"}, "cid": "c1"}) // the app got no answer and sends again
	same(t, "a repeated message ends no wait", waits(), true)

	h.chat.lookAtLimits(now.Add(10 * time.Minute)) // not a minute after the reset
	time.Sleep(50 * time.Millisecond)
	same(t, "too early", len(got()), 1)
	answer("")
	ps := h.pty.get("s")
	var wg sync.WaitGroup
	for range 8 {
		wg.Go(func() { h.chat.resendLimited(ps, now.Add(12*time.Minute), false) })
	}
	wg.Wait()
	coreWait(t, "the resend", func() bool { return len(got()) == 2 })
	h.chat.resendLimited(ps, now.Add(time.Hour), false)
	time.Sleep(50 * time.Millisecond)
	lines := got()
	same(t, "once, and the same", []any{len(lines), lines[0] == lines[1], strings.Contains(lines[1], "do it @/tmp/a.txt")}, []any{2, true, true})
	same(t, "no card while it works", card() == nil, true)
	coreWait(t, "the file", func() bool {
		b, _ := os.ReadFile(h.chat.state.file)
		return strings.Contains(string(b), `"limitSent":[["s",true]]`)
	})

	// The next failure waits again. The user says no, dismisses it, and sends it by hand.
	ps.stream.feed([]byte(limitFail), now)
	h.pty.streamEnded(ps, &streamEnd{failed: true})
	coreWait(t, "the next wait", waits)
	h.chat.handleLimitWait(Msg{"session": "s", "on": false})
	same(t, "declined", card()["wait"], false)
	h.chat.handleLimitWait(Msg{"session": "s", "on": true, "resetsAt": float64(now.Unix() + 5)})
	same(t, "on again", []any{card()["wait"], card()["at"]}, []any{true, now.Unix() + 5})
	answer(`{"type":"result","result":"ok"}` + "\n")
	h.chat.handleLimitWait(Msg{"session": "s", "retryNow": true})
	coreWait(t, "the retry", func() bool { return len(got()) == 3 && state("limitSent") == nil && state("limitWaits") == nil })
	h.chat.handleLimitWait(Msg{"session": "s", "retryNow": true}) // a second tap: there is no limit any more
	time.Sleep(50 * time.Millisecond)
	same(t, "no send without a limit", len(got()), 3)

	ps.stream.feed([]byte(limitFail), now)
	h.pty.streamEnded(ps, &streamEnd{failed: true})
	h.chat.handleLimitWait(Msg{"session": "s", "dismiss": true})
	same(t, "dismissed", []any{card() == nil, state("limitDismissed"), state("limitWaits")}, []any{true, "err:Usage limit reached. Try again in 10 minutes.", nil})
	h.killSession("s")
	same(t, "a closed chat leaves nothing", []any{state("lastSent"), state("limitDismissed")}, []any{nil, nil})
}

func TestLimitWithNoResetGivesUp(t *testing.T) {
	h := limitHub(t)
	got, answer := limitAgent(t, h, "s", "grok")
	answer(`{"type":"result","is_error":true,"result":"429 too many requests"}` + "\n")
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "x"})
	card := func() Msg { l, _ := limitRow(h, "s")["limit"].(Msg); return l }
	for i := range limitRetryMax {
		coreWait(t, "the wait", func() bool {
			l := card()
			return l != nil && l["wait"] == true && l["retry"] == true && l["resetsAt"] == nil
		})
		h.chat.resendLimited(h.pty.get("s"), time.Now().Add(20*time.Minute), false)
		coreWait(t, "the retry", func() bool { return len(got()) == i+2 })
	}
	coreWait(t, "the end", func() bool { l := card(); return l != nil && l["wait"] == false })
}

func TestLimitSurvivesARestart(t *testing.T) {
	h, restart := hostHub(t)
	got, answer := limitAgent(t, h, "s", "codex")
	answer(limitFail)
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "do it"})
	waits := func() bool { l, _ := limitRow(h, "s")["limit"].(Msg); return l != nil && l["wait"] == true }
	coreWait(t, "the wait", waits)
	coreWait(t, "the file", func() bool { b, _ := os.ReadFile(h.chat.state.file); return strings.Contains(string(b), "limitWaits") })
	h = restart()
	coreWait(t, "the wait after a restart", waits)
	answer("") // the agent takes the message and says nothing yet
	later := time.Now().Add(time.Hour)
	h.chat.lookAtLimits(later)
	coreWait(t, "the resend", func() bool { return len(got()) == 2 })
	coreWait(t, "its note", func() bool { _, runs := h.chat.resending.Load("s"); return !runs })
	h = restart() // the last line of the output is the old limit
	coreWait(t, "the old output", func() bool { return h.pty.get("s") != nil && !h.pty.get("s").stream.replays.Load() })
	for range 3 {
		same(t, "no new wait", waits(), false)
		h.chat.lookAtLimits(later)
		time.Sleep(50 * time.Millisecond)
	}
	same(t, "never twice", len(got()), 2)
}

func TestLimitFailedSendKeepsTheCard(t *testing.T) {
	h := limitHub(t)
	_, answer := limitAgent(t, h, "s", "codex")
	answer(limitFail)
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "do it"})
	card := func() Msg { l, _ := limitRow(h, "s")["limit"].(Msg); return l }
	coreWait(t, "the wait", func() bool { l := card(); return l != nil && l["wait"] == true })
	ps := h.pty.get("s")
	ps.inMu.Lock()
	ps.inSize = ptyInputMax
	ps.inMu.Unlock()
	h.chat.resendLimited(ps, time.Now().Add(time.Hour), false)
	if l := card(); l == nil || l["wait"] != false {
		t.Errorf("card: %v", l)
	}
}

// limitClaude is a claude that notes its messages and fails for the account of ~/.claude with the limit of now.
func limitClaude(t *testing.T, h *Hub) (got func(dir string) string) {
	t.Helper()
	bin := filepath.Join(h.home, ".local/bin/claude")
	writeText(t, bin, `#!/bin/sh
echo '{"type":"system","subtype":"init","model":"claude-opus-5-5","permissionMode":"plan"}'
while read -r line; do printf "%s\n" "$line" >> "`+h.home+`/got$(basename "${CLAUDE_CONFIG_DIR:-main}")"
[ -f "`+h.home+`/ok" ] || echo '{"type":"result","is_error":true,"result":"You'"'"'ve hit your limit · resets 6pm"}'; done
`)
	_ = os.Chmod(bin, 0o755)
	return func(dir string) string { b, _ := os.ReadFile(filepath.Join(h.home, "got"+dir)); return string(b) }
}

func TestLimitGoesToAnotherAccount(t *testing.T) {
	h := limitHub(t)
	quietTitles(h)
	chatWrite(t, h.claudeAccountsPath(), Msg{"accounts": []any{Msg{"id": "two", "name": "Two", "dir": "$HOME/.claude-two"}}})
	chatWrite(t, filepath.Join(h.cacheDir, "limits.json"), Msg{"claude_two": Msg{"fiveHour": Msg{"used_percentage": 40, "resets_at": 5}, "sevenDay": Msg{"used_percentage": 100, "resets_at": 4e9}, "at": 5}})
	got := limitClaude(t, h)
	name, err := h.newSession(Msg{"name": "s", "cwd": h.home, "harness": "claude", "headless": true, "text": "do it"})
	if err != nil {
		t.Fatal(err)
	}
	card := func() Msg { l, _ := limitRow(h, name)["limit"].(Msg); return l }
	coreWait(t, "the wait", func() bool { l := card(); return l != nil && l["wait"] == true })
	same(t, "accounts", card()["accounts"], []Msg{{"harness": "claude_two", "name": "Two", "signedIn": false, "used": 100.0, "resetsAt": int64(4e9)}})
	writeText(t, filepath.Join(h.home, "ok"), "")
	h.Dispatch(&Client{}, Msg{"t": "account", "session": name, "to": "claude_two", "retry": true})
	coreWait(t, "the message on the other account", func() bool { return strings.Count(got(".claude-two"), "do it") == 1 })
	same(t, "window", h.sessionByName(name).Window, "claude_two")
	same(t, "no card", card() == nil, true)
}

func TestLimitHandsOffToANewChat(t *testing.T) {
	h := limitHub(t)
	got := limitClaude(t, h)
	name, err := h.newSession(Msg{"name": "s", "cwd": h.home, "harness": "claude", "headless": true, "text": "do it"})
	if err != nil {
		t.Fatal(err)
	}
	card := func() Msg { l, _ := limitRow(h, name)["limit"].(Msg); return l }
	coreWait(t, "the wait", func() bool { l := card(); return l != nil && l["wait"] == true })
	h.chat.handleLimitWait(Msg{"session": name, "mode": "new"})
	same(t, "it will hand off", card()["willHandOff"], true)
	h.chat.handleLimitWait(Msg{"session": name, "retryNow": true})
	coreWait(t, "the new chat", func() bool { return strings.Contains(got("main"), "Please continue with this request:\\ndo it") })
	same(t, "the old card is gone", card() == nil, true)
	h.chat.handleLimitWait(Msg{"session": name, "retryNow": true})
	h.mu.RLock()
	defer h.mu.RUnlock()
	same(t, "two chats", len(h.sessions), 2)
}

func TestLimitHandOffRule(t *testing.T) {
	big := streamState{lastUsage: map[string]any{"input_tokens": 5000.0, "cache_read_input_tokens": 115000.0}, lastUsageAt: 1000}
	small := streamState{lastUsage: map[string]any{"input_tokens": 1000.0, "cache_read_input_tokens": 50000.0}, lastUsageAt: 1000}
	for _, c := range []struct {
		s    *streamState
		mode string
		at   float64
		yes  bool
		cold any
	}{{&big, "auto", 1200, false, nil}, {&big, "new", 1200, true, nil}, {&big, "auto", 1300, true, int64(120000)}, {&big, "same", 1500, false, int64(120000)}, {&small, "auto", 1500, false, int64(51000)}} {
		yes, cold := c.s.limitView().handOff(c.mode, c.at)
		same(t, fmt.Sprint(c.mode, c.at), []any{yes, cold}, []any{c.yes, c.cold})
	}
}

func TestLimitAsAReply(t *testing.T) {
	var s streamState
	warn := `⚠ Individual quota reached. Resets in 32m41s.`
	end := feedAll(&s, `{"type":"stream_event","event":{"type":"message_start"}}`, `{"type":"assistant","message":{"content":[{"type":"text","text":"`+warn+`"}]}}`, `{"type":"result","result":""}`)
	same(t, "a limit", []any{end.failed, s.err, s.errShown}, []any{true, warn, true})
	feedAll(&s, `{"type":"stream_event","event":{"type":"message_start"}}`, `{"type":"result","result":"ok"}`)
	same(t, "the next turn", s.err, "")
}

func TestLimitStateOfAnotherChat(t *testing.T) {
	h := chatHub(t)
	wait := func(chat any) any {
		_ = h.chat.keep(func(st *stateMaps) {
			st.set("limitWaits", "s", 5)
			st.del("s", "limitChat")
			if chat != nil {
				st.set("limitChat", "s", chat)
			}
		})
		return nil
	}
	left := func() (ok bool) {
		h.chat.state.read(func(st *stateMaps) { ok = st.has("limitWaits", "s") })
		return ok
	}
	for _, c := range []struct {
		chat   any
		resume string
		keep   bool
	}{{"a", "a", true}, {"a", "b", false}, {"a", "", false}, {nil, "a", true}, {nil, "", false}} {
		wait(c.chat)
		h.chat.forgetOther("s", c.resume)
		same(t, fmt.Sprint(c), left(), c.keep)
	}
}

func TestUserLineTakesItsCid(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.home, "c.jsonl")
	line := func(id, text string, at time.Time) Msg {
		m := chatUser(id, text)
		m["timestamp"] = at.UTC().Format(time.RFC3339Nano)
		return m
	}
	now := time.Now()
	chatWrite(t, file, line("old", "go on", now.Add(-time.Hour)))
	chatSession(t, h, "s", "claude", file)
	c := &h.chat.userCids
	for i, text := range []string{"Go   on", "look at this", "taken back", "taken back"} {
		c.sent("s", "c"+itoa(i+1), text, now.UnixMilli())
	}
	c.cancel("s", "c3")
	chatWrite(t, file, line("u1", "go on", now), line("u2", "look at this @/tmp/a.png", now), line("u3", "taken back", now), line("u4", "go on", now))
	for range 2 { // a second link reads the same
		var got []any
		for _, it := range listOf(chatDial(t, h).ask(Msg{"t": "follow", "session": "s"}, "chat")["items"]) {
			got = append(got, mapOf(it)["cid"])
		}
		same(t, "cids", got, []any{nil, "c1", "c2", "c4", nil})
	}
	// Two messages sent close together become one line of the transcript.
	c.sent("s", "c5", "before 4.0", now.UnixMilli())
	c.sent("s", "c6", "and https", now.UnixMilli())
	c.sent("s", "c7", "later", now.UnixMilli())
	joined := []Msg{{"kind": "user", "id": "u5", "text": "before 4.0\nand https", "ts": now.UnixMilli()}}
	for range 2 {
		c.mark("s", joined)
		same(t, "a joined line", []any{joined[0]["cid"], joined[0]["cids"], len(c.waiting["s"])}, []any{"c5", []string{"c5", "c6"}, 1})
	}
	c.forget("s")
	same(t, "a closed chat leaves nothing", []int{len(c.order), len(c.lines), len(c.waiting["s"])}, []int{0, 0, 0})
}
