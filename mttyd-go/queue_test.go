package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func queueLoop(t *testing.T, h *Hub) {
	ctx, stop := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() { defer close(done); h.queue.loop(ctx) }()
	t.Cleanup(func() { stop(); <-done })
}

// turnAgent notes each message in the file got, and ends its turn with the line that end gives.
func turnAgent(t *testing.T, h *Hub, name, window string) (got func() string, end func(string)) {
	t.Helper()
	in, out := filepath.Join(h.home, name+".got"), filepath.Join(h.home, name+".end")
	fixAgent(t, h, name, window, `while read -r line; do printf "%s\n" "$line" >> `+in+`; until [ -e `+out+` ]; do sleep 0.01; done; cat `+out+`; rm `+out+`; done`, true)
	return func() string {
			b, _ := os.ReadFile(in)
			var texts []string
			for _, l := range strings.Split(strings.TrimSpace(string(b)), "\n") {
				var e map[string]any
				_ = json.Unmarshal([]byte(l), &e)
				texts = append(texts, jstr(e["type"])[:min(1, len(jstr(e["type"])))]+":"+joinContentText(mapOf(e["message"])["content"]))
			}
			return strings.Join(texts, " ")
		}, func(line string) {
			tmp := out + ".tmp"
			writeText(t, tmp, line+"\n")
			if err := os.Rename(tmp, out); err != nil {
				t.Fatal(err)
			}
		}
}

const turnOK = `{"type":"result","result":"ok"}`

func queueTexts(l []any) string {
	var out []string
	for _, x := range l {
		out = append(out, jstr(mapOf(x)["text"]))
	}
	return strings.Join(out, " ")
}

func TestQueueWaitsForTheTurn(t *testing.T) {
	for _, window := range []string{"codex", "pi"} {
		h := limitHub(t)
		queueLoop(t, h)
		got, end := turnAgent(t, h, "s", window)
		l := chatDial(t, h)
		is := func(typ string) func(Msg) bool { return func(m Msg) bool { return m["t"] == typ } }
		same(t, "a follow", len(listOf(l.ask(Msg{"t": "follow", "session": "s"}, "queue")["list"])), 0)
		send := func(text, cid string) any {
			l.send(Msg{"t": "send", "session": "s", "text": text, "cid": cid})
			return l.wait("sent "+text, func(m Msg) bool { return m["t"] == "sent" && m["cid"] == cid })["queued"]
		}
		same(t, "idle", send("a", "c1"), false)
		same(t, "busy", send("b", "c2"), true)
		same(t, "the same again", send("b", "c2"), true)
		l.send(Msg{"t": "send", "session": "s", "text": "", "files": []any{"/tmp/x/pic.png"}, "cid": "c3"})
		q := l.wait("queue", func(m Msg) bool { return m["t"] == "queue" && len(listOf(m["list"])) == 2 })
		same(t, "the queue", queueTexts(listOf(q["list"])), "b pic.png")
		pic := mapOf(listOf(q["list"])[1])
		same(t, "an item", []any{pic["cid"], pic["files"], pic["failed"]}, []any{"c3", []any{"/tmp/x/pic.png"}, nil})
		l.send(Msg{"t": "unqueue", "session": "s", "id": pic["id"]})
		same(t, "taken back", l.wait("unqueued", is("unqueued"))["ok"], true)
		same(t, "one left", queueTexts(listOf(l.wait("queue", is("queue"))["list"])), "b")
		coreWait(t, "only the first is in", func() bool { return got() == "u:a" })
		end(turnOK)
		coreWait(t, "the next message", func() bool { return got() == "u:a u:b" })
		l.wait("an empty queue", func(m Msg) bool {
			if m["t"] == "alert" {
				t.Errorf("an alert, and the chat goes on: %v", m)
			}
			return m["t"] == "queue" && len(listOf(m["list"])) == 0
		})
		coreWait(t, "the file", func() bool { return readText(t, h.queue.file()) == "{}" })
		same(t, "a late retry", send("b", "c2"), false)
		end(turnOK)
		same(t, "done", l.wait("the alert", is("alert"))["kind"], "done")
		same(t, "each one once", got(), "u:a u:b")
		h.killSession("s")
	}
}

func TestQueueGoesWithItsSession(t *testing.T) {
	h := limitHub(t)
	_, _ = turnAgent(t, h, "s", "grok")
	for i := range 3 {
		h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": itoa(i)})
	}
	same(t, "they wait", len(h.queue.list("s")), 2)
	h.killSession("s")
	same(t, "dropped", readText(t, h.queue.file()), "{}")

	// A full queue refuses, and Antigravity takes a message into its turn.
	_, _ = turnAgent(t, h, "full", "codex")
	why := ""
	for range queueMax + 2 {
		_, why = h.userMessage("full", Msg{"text": "x"})
	}
	same(t, "full", []any{len(h.queue.list("full")), why}, []any{queueMax, "Too many messages wait for the agent."})
	_, _ = turnAgent(t, h, "agy", "antigravity")
	for range 2 {
		queued, _ := h.userMessage("agy", Msg{"text": "x"})
		same(t, "it steers", queued, false)
	}
}

func TestQueueFileOfARestart(t *testing.T) {
	h := limitHub(t)
	writeText(t, h.queue.file(), `{"s":[{"id":"q4","text":"in the write","cid":"c1","sending":true,"files":[]},{"id":"q9","text":"next","files":[]},{"id":"q3","text":"no uuid","claude":true},{"id":"q2","text":"chip","claude":true,"uuid":"u1"}],"gone":[{"id":"q1","text":"x"}],"bad":7,"b":[{"id":"q99"}]}`)
	h.queue.load(h)
	l := h.queue.list("s")
	same(t, "read", []any{len(l), l[0]["failed"], l[0]["sending"], l[1]["failed"], l[2]["restored"], h.queue.seq}, []any{3, queueCut, nil, nil, true, 9})
	h.reserveSession(SessionInfo{Name: "s", Path: h.home, Window: "codex", Headless: true, Ready: true})
	h.queue.look(time.Now())
	same(t, "the sessions still open", len(h.queue.list("gone")), 1)
	h.open.mu.Lock()
	h.open.ready = true
	h.open.mu.Unlock()
	h.queue.look(time.Now())
	same(t, "nobody has it", []int{len(h.queue.list("gone")), len(h.queue.list("s"))}, []int{0, 3})
	// Later a session gets time to open again.
	h.dropSession("s", h.sessionByName("s").Gen)
	h.queue.look(time.Now())
	same(t, "its host died", len(h.queue.list("s")), 3)
	h.queue.look(time.Now().Add(2 * queueGrace))
	same(t, "it stays away", readText(t, h.queue.file()), "{}")
}

func TestQueueSurvivesARestart(t *testing.T) {
	h, restart := hostHub(t)
	got, end := turnAgent(t, h, "s", "codex")
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "a", "cid": "c1"})
	coreWait(t, "the first", func() bool { return got() == "u:a" })
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "b", "cid": "c2"})
	end(turnOK) // it ends while no mttyd looks
	h = restart()
	queueLoop(t, h)
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "b", "cid": "c2"}) // the app got no answer
	coreWait(t, "the queued one", func() bool { return got() == "u:a u:b" })
	end(turnOK)
	coreWait(t, "an empty queue", func() bool { return len(h.queue.list("s")) == 0 })
	time.Sleep(100 * time.Millisecond)
	same(t, "once", got(), "u:a u:b")
}

func TestQueueFailedMessageGoesAgain(t *testing.T) {
	h := limitHub(t)
	got, _ := turnAgent(t, h, "s", "codex")
	l := chatDial(t, h)
	l.ask(Msg{"t": "follow", "session": "s"}, "queue")
	h.cids.once("c1", func() string { return "" })
	item := Msg{"id": "q1", "text": "a", "files": []any{}, "cid": "c1", "sending": true}
	h.queue.change("s", func([]Msg) []Msg { return []Msg{item} })
	h.queue.sent("s", item, "no")
	same(t, "told", l.wait("send-failed", func(m Msg) bool { return m["t"] == "send-failed" })["error"], "no")
	x := h.queue.list("s")[0]
	same(t, "kept", []any{x["failed"], queueReady(x), h.queue.goesOn("s")}, []any{"no", false, false})
	// Two taps send it once.
	var wg sync.WaitGroup
	for range 4 {
		wg.Go(func() { h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "a", "cid": "c1"}) })
	}
	wg.Wait()
	coreWait(t, "the message", func() bool { return got() == "u:a" })
	same(t, "no copy", len(h.queue.list("s")), 0)
}

func TestQueueOfClaudeCode(t *testing.T) {
	h := limitHub(t)
	quietTitles(h)
	queueLoop(t, h)
	in := filepath.Join(h.home, "in")
	ps := fixAgent(t, h, "s", "claude", `while read -r line; do printf "%s\n" "$line" >> `+in+`; done`, true)
	l := chatDial(t, h)
	l.ask(Msg{"t": "follow", "session": "s"}, "queue")
	for i, want := range []bool{false, true, true} {
		cid := itoa(i)
		l.send(Msg{"t": "send", "session": "s", "text": "m" + cid, "cid": cid})
		same(t, "queued "+cid, l.wait("sent", func(m Msg) bool { return m["t"] == "sent" && m["cid"] == cid })["queued"], want)
	}
	lines := func() (out []map[string]any) {
		b, _ := os.ReadFile(in)
		for _, x := range strings.Split(strings.TrimSpace(string(b)), "\n") {
			var e map[string]any
			_ = json.Unmarshal([]byte(x), &e)
			out = append(out, e)
		}
		return out
	}
	coreWait(t, "all at once", func() bool { return len(lines()) == 3 })
	chips := h.queue.list("s")
	same(t, "the chips", []any{len(chips), chips[0]["claude"], chips[0]["uuid"] == lines()[1]["uuid"], chips[1]["uuid"] == lines()[2]["uuid"]}, []any{2, true, true, true})
	life := func(i int, state string) {
		ps.stream.feed([]byte(fmt.Sprintf(`{"type":"command_lifecycle","command_uuid":"%s","state":"%s"}`, chips[i]["uuid"], state)), time.Now())
		h.BroadcastSessions()
	}
	life(0, "queued")
	life(1, "queued")
	l.send(Msg{"t": "unqueue", "session": "s", "id": chips[1]["id"]})
	same(t, "taken back", l.wait("unqueued", func(m Msg) bool { return m["t"] == "unqueued" })["ok"], true)
	coreWait(t, "the cancel", func() bool { return len(lines()) == 4 })
	req := mapOf(lines()[3]["request"])
	same(t, "the request", []any{req["subtype"], req["message_uuid"]}, []any{"cancel_async_message", chips[1]["uuid"]})
	life(0, "started")
	coreWait(t, "no chip", func() bool { return len(h.queue.list("s")) == 0 })
	l.send(Msg{"t": "unqueue", "session": "s", "id": chips[0]["id"]})
	same(t, "too late", l.wait("unqueued", func(m Msg) bool { return m["t"] == "unqueued" })["ok"], false)
}

func TestQueueAndTheUsageLimit(t *testing.T) {
	h := limitHub(t)
	queueLoop(t, h)
	got, end := turnAgent(t, h, "s", "codex")
	send := func(text string) { h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": text}) }
	send("a")
	send("b")
	end(strings.TrimSpace(limitFail))
	coreWait(t, "the wait", func() bool { l, _ := limitRow(h, "s")["limit"].(Msg); return l != nil && l["wait"] == true })
	h.queue.look(time.Now())
	time.Sleep(100 * time.Millisecond)
	same(t, "it waits too", []any{got(), len(h.queue.list("s"))}, []any{"u:a", 1})
	h.chat.resendLimited(h.pty.get("s"), time.Now().Add(20*time.Minute), false)
	coreWait(t, "first the one of the limit", func() bool { return got() == "u:a u:a" })
	end(turnOK)
	coreWait(t, "then the queued one", func() bool { return got() == "u:a u:a u:b" })
	send("c")
	end(strings.TrimSpace(limitFail))
	coreWait(t, "the next wait", func() bool { l, _ := limitRow(h, "s")["limit"].(Msg); return l != nil })
	send("d") // the user tries again: in the order of the queue
	coreWait(t, "one goes", func() bool { return got() == "u:a u:a u:b u:c" })
	end(turnOK)
	coreWait(t, "the last", func() bool { return got() == "u:a u:a u:b u:c u:d" })
}

func TestQueueGoesOnAfterThePause(t *testing.T) {
	h := limitHub(t)
	queueLoop(t, h)
	chatWrite(t, filepath.Join(h.configDir, "chat-prefs.json"), Msg{"stepLimit": 1})
	next := filepath.Join(h.home, "next")
	fixAgent(t, h, "s", "codex", `read -r msg; until [ -e `+next+`.go ]; do sleep 0.01; done; echo '{"type":"stream_event","event":{"type":"message_start"}}'; echo '{"type":"system","subtype":"tool_started","tool_use_id":"a"}'
read -r stop; id=${stop#*request_id\":\"}; id=${id%%\"*}; echo '{"type":"control_response","response":{"subtype":"success","request_id":"'$id'"}}'
echo '{"type":"result","stop_reason":"cancelled"}'; read -r msg; echo "$msg" > `+next+`; echo '{"type":"result","result":"ok"}'; exec sleep 60`, true)
	l := chatDial(t, h)
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "a"})
	h.Dispatch(&Client{}, Msg{"t": "send", "session": "s", "text": "b"})
	writeText(t, next+".go", "")
	a := l.wait("the alert", func(m Msg) bool { return m["t"] == "alert" })
	same(t, "no word of the pause", a["kind"], "done")
	if b := readText(t, next); !strings.Contains(b, `"content":"b"`) && !strings.Contains(b, `"text":"b"`) {
		t.Errorf("next: %s", b)
	}
}
