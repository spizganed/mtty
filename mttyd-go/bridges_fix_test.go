package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// TestBridgeFixAgent is no test: it is a slow agent. It logs what it gets, and answers a setter late.
func TestBridgeFixAgent(t *testing.T) {
	mode := os.Getenv("FIX_AGENT")
	switch {
	case mode == "":
		t.Skip("only as a program")
	case strings.HasPrefix(mode, "pi"):
		fixPi()
	default:
		fixACP(mode)
	}
}

func fixLog(format string, args ...any) { fmt.Fprintf(os.Stderr, format+"\n", args...) }

func fixACP(mode string) {
	send := func(m Msg) { m["jsonrpc"] = "2.0"; fakeSend(m) }
	chunk := func(kind, text string) {
		send(Msg{"method": "session/update", "params": Msg{"sessionId": "s1", "update": Msg{"sessionUpdate": kind, "content": Msg{"type": "text", "text": text}}}})
	}
	opened := Msg{"sessionId": "s1", "modes": Msg{"currentModeId": "default", "availableModes": []any{Msg{"id": "default"}, Msg{"id": "plan"}}},
		"models": Msg{"currentModelId": "big", "availableModels": []any{Msg{"modelId": "big"}, Msg{"modelId": "small"}}}}
	var prompt any
	end := func(reason string) {
		id := prompt
		prompt = nil
		send(Msg{"id": id, "result": Msg{"stopReason": reason}})
	}
	fakeLines(func(m map[string]any, id any) {
		p := mapOf(m["params"])
		later := func(body Msg) {
			body["id"] = id
			time.AfterFunc(200*time.Millisecond, func() { fixLog("ANSWERED %s", m["method"]); send(body) })
		}
		switch m["method"] {
		case "initialize":
			time.Sleep(100 * time.Millisecond)
			send(Msg{"id": id, "result": Msg{"protocolVersion": 1, "agentCapabilities": Msg{"loadSession": true}}})
		case "session/new":
			send(Msg{"id": id, "result": opened})
		case "session/load":
			if mode != "late" {
				for _, line := range strings.Split(mode, "|") {
					kind := map[bool]string{true: "user_message_chunk", false: "agent_message_chunk"}[strings.HasPrefix(line, "q")]
					chunk(kind, line)
				}
				send(Msg{"id": id, "result": opened})
				return
			}
			chunk("agent_message_chunk", "OLD ONE")
			time.AfterFunc(400*time.Millisecond, func() { chunk("agent_message_chunk", "OLD TWO") })
			time.AfterFunc(700*time.Millisecond, func() { chunk("agent_message_chunk", "OLD THREE"); send(Msg{"id": id, "result": opened}) })
		case "session/set_mode":
			fixLog("SET %s", p["modeId"])
			if mode == "refuse" {
				later(Msg{"error": Msg{"code": -1, "message": "no plan today"}})
			} else {
				later(Msg{"result": Msg{}})
			}
		case "session/set_model":
			if p["modelId"] == "gone" {
				later(Msg{"error": Msg{"code": -1, "message": "no such model"}})
			} else {
				later(Msg{"result": Msg{}})
			}
		case "session/cancel":
			fixLog("CANCEL")
			end("cancelled")
		case "session/prompt":
			text := jstr(mapOf(listOf(p["prompt"])[0])["text"])
			fixLog("PROMPT %s", text)
			prompt = id
			switch text {
			case "hold":
			case "ask":
				send(Msg{"id": "perm", "method": "session/request_permission", "params": Msg{"toolCall": Msg{"toolCallId": "t", "title": "rm x", "kind": "execute"},
					"options": []any{Msg{"kind": "allow_once", "optionId": "yes"}, Msg{"kind": "reject_once", "optionId": "no"}}}})
			default:
				chunk("agent_message_chunk", "re: "+text)
				end("end_turn")
			}
		case nil:
			fixLog("PICK %s", mapOf(mapOf(m["result"])["outcome"])["optionId"])
			end("end_turn")
		}
	})
}

func fixPi() {
	model := "m"
	fakeLines(func(m map[string]any, id any) {
		reply := func(data any) {
			fakeSend(Msg{"type": "response", "id": id, "command": m["type"], "success": true, "data": data})
		}
		switch m["type"] {
		case "get_state":
			time.Sleep(100 * time.Millisecond)
			reply(Msg{"sessionFile": "/x/chat.jsonl", "model": Msg{"provider": "p", "id": "m"}})
		case "get_commands":
			reply(Msg{})
		case "get_available_thinking_levels":
			reply(Msg{"levels": map[string][]string{"m": {"off", "turbo"}, "small": {"off"}}[model]})
		case "set_model", "set_thinking_level":
			if m["type"] == "set_model" {
				model = jstr(m["modelId"])
			}
			time.AfterFunc(200*time.Millisecond, func() { fixLog("ANSWERED %s", m["type"]); reply(Msg{"provider": "p", "id": jstr(m["modelId"])}) })
		case "abort":
			fixLog("CANCEL")
		case "prompt":
			fixLog("PROMPT %s", m["message"])
			reply(Msg{"disposition": "started"})
			fakeSend(Msg{"type": "agent_start"})
			if m["message"] == "form" {
				fakeSend(Msg{"type": "extension_ui_request", "id": "u1", "method": "select", "title": "Pick", "options": []any{"A", "B"}})
				return
			}
			fakeSend(Msg{"type": "agent_settled"})
		case "extension_ui_response":
			fixLog("PICK %s", m["value"])
			fakeSend(Msg{"type": "agent_settled"})
		}
	})
}

func fixBridge(t *testing.T, agent string, env map[string]string) (*bridgeRun, string) {
	t.Helper()
	full := map[string]string{"FIX_AGENT": agent, "MTTY_AGY_ARGS": "-test.run=^TestBridgeFixAgent$"}
	for k, v := range env {
		full[k] = v
	}
	if agent != "pi" {
		return acpTestBridge(t, full)
	}
	script := filepath.Join(t.TempDir(), "pi.sh")
	if err := os.WriteFile(script, []byte("exec \"$TEST_BIN\" '-test.run=^TestBridgeFixAgent$'\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	full["MTTY_PI_SCRIPT"] = script
	return piTestBridge(t, full)
}

// inOrder waits until the log of the agent has these lines in this order.
func inOrder(t *testing.T, r *bridgeRun, want ...string) {
	t.Helper()
	for end := time.Now().Add(8 * time.Second); ; time.Sleep(5 * time.Millisecond) {
		log := r.errs.String()
		rest, missing := log, ""
		for _, w := range want {
			_, after, ok := strings.Cut(rest, w+"\n")
			if !ok {
				missing = w
				break
			}
			rest = after
		}
		if missing == "" {
			return
		}
		if time.Now().After(end) {
			t.Fatalf("no %q in its place in:\n%s", missing, log)
		}
	}
}

func fixAllow(r *bridgeRun, id any, more Msg) {
	resp := Msg{"behavior": "allow"}
	for k, v := range more {
		resp[k] = v
	}
	r.send(Msg{"type": "control_response", "response": Msg{"request_id": id, "response": resp}})
}

func turnEnd(m map[string]any) bool { return m["type"] == "result" && m["stop_reason"] != nil }

func TestBridgeFixSettersComeBeforeThePrompt(t *testing.T) {
	r, _ := fixBridge(t, "acp", map[string]string{"MTTY_AGY_MODE": "bypass"})
	// All of it during the start.
	r.control("1", "set_permission_mode", Msg{"mode": "plan"})
	r.control("2", "set_model", Msg{"model": "small"})
	r.user("one")
	r.one("turn", turnEnd)
	inOrder(t, r, "SET plan", "ANSWERED session/set_mode", "ANSWERED session/set_model", "PROMPT one")
	// And with a chat that runs.
	r.control("3", "set_permission_mode", Msg{"mode": "default"})
	r.user("two")
	r.one("turn", turnEnd)
	inOrder(t, r, "PROMPT one", "SET default", "ANSWERED session/set_mode", "PROMPT two")

	r, _ = fixBridge(t, "pi", nil)
	r.control("1", "set_effort", Msg{"effort": "low"})
	r.control("2", "set_model", Msg{"model": "p/small"})
	r.user("one")
	r.result()
	inOrder(t, r, "ANSWERED set_thinking_level", "ANSWERED set_model", "PROMPT one")
}

func TestPiTellsTheLevelsOfTheModelInUse(t *testing.T) {
	r, _ := fixBridge(t, "pi", nil)
	levels := func(m map[string]any) bool { return m["efforts"] != nil }
	same(t, "the first model", r.one("levels", levels)["efforts"], []any{"off", "turbo"})
	r.control("1", "set_model", Msg{"model": "p/small"})
	m := r.one("levels", levels)
	same(t, "a model that does not think", []any{m["model"], m["efforts"]}, []any{"p/small", []any{}})
}

func TestBridgeFixARefusedModeShows(t *testing.T) {
	r, dir := fixBridge(t, "refuse", nil)
	r.one("init", ofSubtype("init"))
	r.control("1", "set_permission_mode", Msg{"mode": "plan"})
	r.user("one")
	same(t, "mode", r.one("status", ofSubtype("status"))["permissionMode"], "default")
	r.one("turn", turnEnd)
	if got := chatTexts(transcriptItems(t, filepath.Join(dir, "s1.jsonl"))); !strings.HasPrefix(got, "The agent did not change to the mode plan: no plan today.") {
		t.Errorf("transcript: %s", got)
	}
}

func TestBridgeFixARefusedModelShows(t *testing.T) {
	r, dir := fixBridge(t, "acp", map[string]string{"MTTY_AGY_MODEL": "gone"})
	same(t, "model", r.one("init", ofSubtype("init"))["model"], "big")
	r.user("one")
	r.one("turn", turnEnd)
	if got := chatTexts(transcriptItems(t, filepath.Join(dir, "s1.jsonl"))); !strings.HasPrefix(got, "The agent did not take the model gone. This chat runs on big.") {
		t.Errorf("transcript: %s", got)
	}
}

func TestBridgeFixStopAndAnswersDoNotWait(t *testing.T) {
	r, dir := fixBridge(t, "acp", nil)
	r.one("init", ofSubtype("init"))
	r.user("ask")
	ask := r.one("card", ofType("control_request"))
	r.control("1", "set_model", Msg{"model": "small"})
	fixAllow(r, ask["request_id"], nil)
	r.one("turn", turnEnd)
	inOrder(t, r, "PROMPT ask", "PICK yes", "ANSWERED session/set_model")

	r.user("hold")
	inOrder(t, r, "PROMPT hold")
	r.control("2", "set_model", Msg{"model": "big"})
	r.control("3", "interrupt", nil)
	same(t, "stopped", r.one("turn", turnEnd)["stop_reason"], "cancelled")
	inOrder(t, r, "PROMPT hold", "CANCEL", "ANSWERED session/set_model")

	// A Stop takes back a message that still waits for a setter.
	r.control("4", "set_model", Msg{"model": "small"})
	r.user("never")
	r.control("5", "interrupt", nil)
	r.result()
	r.user("after")
	r.one("turn", turnEnd)
	if strings.Contains(r.errs.String(), "PROMPT never") {
		t.Error("the message went out after the Stop")
	}
	if got := chatTexts(transcriptItems(t, filepath.Join(dir, "s1.jsonl"))); !strings.HasSuffix(got, "never|"+bridgeDropped+"|after|re: after") {
		t.Errorf("transcript: %s", got)
	}

	r, _ = fixBridge(t, "pi", nil)
	r.one("init", ofSubtype("init"))
	r.user("form")
	ask = r.one("card", ofType("control_request"))
	r.control("1", "set_model", Msg{"model": "p/small"})
	fixAllow(r, ask["request_id"], Msg{"updatedInput": Msg{"answers": Msg{"Pick": "B"}}})
	r.result()
	inOrder(t, r, "PROMPT form", "PICK B", "ANSWERED set_model")
	r.control("2", "set_model", Msg{"model": "p/small"})
	r.user("never")
	r.control("3", "interrupt", nil)
	r.result()
	if strings.Contains(r.errs.String(), "PROMPT never") {
		t.Error("the message went out after the Stop")
	}
}

func TestBridgeFixSlashRequest(t *testing.T) {
	r, dir := fixBridge(t, "acp", nil)
	r.one("init", ofSubtype("init"))
	r.control("slash-1", "slash", Msg{"command": "model", "args": "small"})
	r.user("one")
	r.one("turn", turnEnd)
	inOrder(t, r, "ANSWERED session/set_model", "PROMPT one")
	same(t, "transcript", chatTexts(transcriptItems(t, filepath.Join(dir, "s1.jsonl"))), "/model small|Model: small|one|re: one")
	// Beside a turn it ends no turn.
	r.user("hold")
	inOrder(t, r, "PROMPT hold")
	r.control("slash-2", "slash", Msg{"command": "help"})
	r.control("i", "interrupt", nil)
	same(t, "the only result", r.result()["stop_reason"], "cancelled")

	r, dir = fixBridge(t, "pi", nil)
	r.control("slash-1", "slash", Msg{"command": "model", "args": "p/small"})
	r.user("one")
	r.result()
	r.result()
	inOrder(t, r, "ANSWERED set_model", "PROMPT one")
	same(t, "notes", chatTexts(transcriptItems(t, filepath.Join(dir, "chat.jsonl.jsonl"))), "/model p/small|Model: p/small")
}

func TestBridgeFixASlowLoadIsNoNewReply(t *testing.T) {
	for _, had := range []bool{false, true} {
		dir := t.TempDir()
		path := filepath.Join(dir, "s1.jsonl")
		if had {
			chatWrite(t, path, chatUser("1", "kept"))
		}
		r, _ := fixBridge(t, "late", map[string]string{"MTTY_AGY_RESUME": "s1", "MTTY_AGY_MODE": "plan", "MTTY_ACP_LOAD_IDLE_MS": "100", "MTTY_TRANSCRIPT_DIR": dir})
		seen := r.until("init", ofSubtype("init"))
		r.user("go") // the load still runs
		seen = append(seen, r.until("turn", turnEnd)...)
		live := ""
		for _, m := range seen {
			live += jstr(mapOf(mapOf(m["event"])["delta"])["text"])
		}
		same(t, "live text", live, "re: go")
		inOrder(t, r, "SET plan", "ANSWERED session/set_mode", "PROMPT go")
		want := "OLD ONE|OLD TWOOLD THREE|go|re: go"
		if had {
			want = "kept|go|re: go"
		}
		same(t, "transcript", chatTexts(transcriptItems(t, path)), want)
	}
}

func TestBridgeFixTerminalTurns(t *testing.T) {
	for _, c := range []struct{ agent, replay, want string }{
		{"codex", "q one|a one|q two|a two|q one|a three", "q one|a one|/status|ok|q two|a two|q one|a three"},
		{"codex", "q one|a one", "q one|a one|/status|ok"},
		{"grok", "q one|a one|q two|a two", "q one|a one|/status|ok"}, // the transcript of the bridge is its store
	} {
		dir := t.TempDir()
		path := filepath.Join(dir, "s1.jsonl")
		say := func(text string) Msg {
			return Msg{"type": "assistant", "uuid": text, "message": Msg{"content": []any{Msg{"type": "text", "text": text}}}}
		}
		chatWrite(t, path, chatUser("1", "q one"), say("a one"), chatUser("2", "/status"), say("ok"))
		for i := range 2 {
			r, _ := fixBridge(t, c.replay, map[string]string{"MTTY_ACP_AGENT": c.agent, "MTTY_AGY_RESUME": "s1", "MTTY_TRANSCRIPT_DIR": dir})
			r.one("init", ofSubtype("init"))
			r.user("q more")
			r.one("turn", turnEnd)
			r.in.Close()
			r.end()
			// The second resume adds only its own turn.
			same(t, c.agent+" "+c.replay, chatTexts(transcriptItems(t, path)), c.want+strings.Repeat("|q more|re: q more", i+1))
			c.replay += "|q more|re: q more"
		}
	}
	for _, c := range []struct {
		have, said string
		want       int
	}{
		{"a", "a a", 1}, {"a b", "a b c b", 2}, {"a x", "a b", 1}, {"x", "a b", 0}, {"", "a", 0}, {"a b", "c a b", 3}, {"a b", "a b", 2},
	} {
		said := strings.Fields(c.said)
		at := make([]int, len(said)+1)
		for i := range at {
			at[i] = i
		}
		same(t, c.have+" in "+c.said, missingFrom(strings.Fields(c.have), said, at), c.want)
	}
}

func TestBridgeFixIdleFlushEndsNoTurn(t *testing.T) {
	var out lockedBuffer
	b := &acpBridge{out: &out, errw: &out}
	text := func(s string) map[string]any {
		return map[string]any{"sessionUpdate": "agent_message_chunk", "content": map[string]any{"text": s}}
	}
	step := func(u map[string]any) {
		b.mu.Lock()
		defer b.mu.Unlock()
		b.onUpdateLocked(u)
	}
	step(text("between the turns"))
	step(map[string]any{"sessionUpdate": "usage_update"}) // ends the message at once
	b.mu.Lock()
	same(t, "waiting text", b.text.Len(), 0)
	b.mu.Unlock()
	step(text("again"))
	time.Sleep(acpIdleFlush + 300*time.Millisecond)
	ends := 0
	for _, l := range strings.Split(strings.TrimSpace(out.String()), "\n") {
		var m map[string]any
		_ = json.Unmarshal([]byte(l), &m)
		switch m["type"] {
		case "result":
			t.Error("the flush ended a turn")
		case "assistant":
			ends++
		}
	}
	same(t, "flushes", ends, 2)
}

func TestBridgeFixModeOfAnAgentWithNone(t *testing.T) {
	var out lockedBuffer
	b := &acpBridge{out: &out, errw: &out}
	for _, mode := range []string{"plan", "manual", "bypass"} {
		same(t, mode, b.setMode(mode), "")
	}
}
