package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func agyPut(t *testing.T, brain, chat, name string, v Msg) {
	t.Helper()
	if err := ceWriteJSONAtomic(filepath.Join(brain, chat, ".system_generated", name), v); err != nil {
		t.Fatal(err)
	}
}

func agyFrom(chat, tool string) Msg {
	return Msg{"sender": chat, "timestamp": "2026-12-01T16:18:00Z", "sourceMetadata": Msg{"tool": Msg{"toolCall": Msg{"id": tool}}}}
}

func agyMessage(sender, at, text string) Msg {
	return Msg{"sender": sender, "timestamp": at, "content": text}
}

const agyForced = "[Notice] All your subagents and background tasks have been stopped due to user force cancellation."

func TestACPAgyFiles(t *testing.T) {
	brain := t.TempDir()
	for _, s := range [][2]string{{"a", "Counter"}, {"b", "Timer"}, {"c", "Stopped"}} {
		agyPut(t, brain, "p", "subagents/"+s[0]+".json", Msg{"conversationId": s[0], "subagentDescriptor": Msg{"role": s[1]}})
	}
	agyPut(t, brain, "a", "messages/m.json", agyFrom("p", "call_a"))
	agyPut(t, brain, "a", "messages/read.json", Msg{"m": true})
	agyPut(t, brain, "b", "messages/m.json", agyFrom("p", "call_b"))
	agyPut(t, brain, "c", "messages/m.json", agyFrom("p", "call_c"))
	agyPut(t, brain, "p", "messages/1.json", agyMessage("system", "2026-12-01T16:19:00Z", "Subagent a has gone idle. This was the subagent's most recent response: 1520\nfiles"))
	agyPut(t, brain, "p", "messages/2.json", agyMessage("p/task-1", "2026-12-01T16:19:01Z", "Task id \"p/task-1\" finished with result:\nCommand exited with code 0.\n\nCommand output:\nok\nLog: file:///x"))
	agyPut(t, brain, "p", "messages/3.json", agyMessage("p/task-2", "2026-12-01T16:19:02Z", "Task id \"p/task-2\" finished with result:\nCommand exited with code 2.\n\nboom"))
	agyPut(t, brain, "p", "messages/4.json", agyMessage("p/task-3", "2026-12-01T16:19:03Z", "Task id \"p/task-3\" was canceled with result:\nTool execution was canceled"))
	agyPut(t, brain, "p", "messages/0.json", agyMessage("b", "2026-12-01T16:19:04Z", "Summary ready"))
	files := agyFiles{brain: brain}
	notes := files.notes("p")
	var ends []string
	for _, n := range notes {
		ends = append(ends, n.sub+n.task+" "+n.status)
	}
	same(t, "in their order", ends, []string{"a ", "p/task-1 completed", "p/task-2 failed", "p/task-3 stopped", "b "})
	same(t, "subagents", files.subs("p", notes), []agySub{{"a", "Counter", "call_a", "1520 files", true, false}, {"b", "Timer", "call_b", "Summary ready", true, false}, {"c", "Stopped", "call_c", "", false, false}})
	agyPut(t, brain, "p", "messages/5.json", agyMessage("system", "2026-12-01T16:20:00Z", agyForced))
	same(t, "a Stop", files.subs("p", files.notes("p"))[2].done, true)
	same(t, "a bad id", len(files.notes("../p"))+len(files.subs("../p", nil)), 0)
}

func TestACPAgyTools(t *testing.T) {
	call := func(name string, raw Msg) map[string]any {
		return map[string]any{"title": "Run " + name, "kind": "other", "at": 1000.0, "toolCallId": "s7", "rawInput": map[string]any(raw)}
	}
	for _, c := range []struct {
		call map[string]any
		want acpTool
	}{
		{call("schedule", Msg{"DurationSeconds": 180.0, "Prompt": "ping"}), acpTool{"CronCreate", Msg{"prompt": "ping", "recurring": false, "after": "3 min", "next": "181000"}}},
		{call("schedule", Msg{"DurationSeconds": 7190.0}), acpTool{"CronCreate", Msg{"prompt": "", "recurring": false, "after": "2 h 00 min", "next": "7191000"}}},
		{call("schedule", Msg{"CronExpression": "* * * * *"}), acpTool{"CronCreate", Msg{"prompt": "", "recurring": true, "cron": "* * * * *"}}},
		{call("manage_task", Msg{"Action": "status"}), acpTool{"BashOutput", Msg{"bash_id": "all"}}},
		{call("manage_task", Msg{"Action": "Kill", "TaskId": "c/task-1"}), acpTool{"KillShell", Msg{"shell_id": "c/task-1"}}},
		{call("send_message", Msg{"Recipient": "a", "Message": "hi"}), acpTool{"SendMessage", Msg{"to": "a", "message": "hi"}}},
	} {
		same(t, jstr(c.call["title"]), acpToolOf(c.call), acpTool{c.want.name, map[string]any(c.want.input)})
	}
	timer := call("schedule", Msg{"DurationSeconds": 30.0})
	same(t, "timer", acpResultText(timer), "Scheduled one-shot job task7 (After 30 s)")
	timer["rawOutput"] = map[string]any{"output": "Tool is running as a background task with task id: c1/task-26"}
	same(t, "timer with a task", acpResultText(timer), "Scheduled one-shot job task26 (After 30 s)")
	slow := map[string]any{"kind": "execute", "rawInput": map[string]any{"CommandLine": "make", "NotificationTimeoutSeconds": 60.0},
		"rawOutput": map[string]any{"output": "Tool is running as a background task with task id: c1/task-3\nTask logs are available at: file:///x/a%20b.log"}}
	same(t, "background input", acpToolOf(slow).input, map[string]any{"command": "make", "run_in_background": true, "timeout": int64(60000)})
	same(t, "background result", acpResultText(slow), "Command running in background with ID: c1/task-3. Output is being written to: /x/a b.log")
	same(t, "text about it is no task", agyTaskID(map[string]any{"rawOutput": map[string]any{"output": "// running as a background task with task id: x"}}), "")
	same(t, "steps", planTodos(agySteps(call("update_steps", Msg{"steps": []any{map[string]any{"title": "A", "status": "done"}, map[string]any{"title": "B", "status": "running"}, map[string]any{"title": "C"}}}))),
		[]any{map[string]any{"content": "A", "status": "completed"}, map[string]any{"content": "B", "status": "in_progress"}, map[string]any{"content": "C", "status": "pending"}})
}

func agyBridge(t *testing.T, env map[string]string) (r *bridgeRun, dir, brain string) {
	home := t.TempDir()
	full := map[string]string{"HOME": home, "MTTY_ACP_AGENT": "antigravity", "MTTY_AGY_POLL_MS": "50"}
	for k, v := range env {
		full[k] = v
	}
	r, dir = nodeBridge(t, full)
	return r, dir, filepath.Join(home, ".gemini/antigravity-cli/brain")
}

func TestACPAgySubagentInAChat(t *testing.T) {
	r, dir, brain := agyBridge(t, nil)
	r.user("start a subagent")
	r.one("turn", turnEnd)
	file := filepath.Join(dir, "s1.jsonl")
	items := transcriptItems(t, file)
	same(t, "it works on", items[len(items)-1]["running"], true)
	agyPut(t, brain, "s1", "subagents/a.json", Msg{"conversationId": "a", "subagentDescriptor": Msg{"role": "Counter"}})
	agyPut(t, brain, "a", "messages/m.json", agyFrom("s1", "call_9"))
	time.Sleep(200 * time.Millisecond)
	if strings.Contains(chatTexts(transcriptItems(t, file)), "ended") {
		t.Fatal("it ended early")
	}
	agyPut(t, brain, "s1", "messages/m.json", agyMessage("system", "2026-12-01T16:19:00Z", "Subagent a has gone idle. This was the subagent's most recent response: 3 <b>"))
	coreWait(t, "the notice", func() bool { return strings.Contains(chatTexts(transcriptItems(t, file)), "Counter ended: 3 ‹b>") })
	r.in.Close()
	r.end()

	// It ends while no bridge runs: the next one tells it.
	agyPut(t, brain, "s1", "subagents/b.json", Msg{"conversationId": "b", "subagentDescriptor": Msg{"role": "Late"}})
	agyPut(t, brain, "b", "messages/m.json", agyFrom("s1", "call_10"))
	agyPut(t, brain, "s1", "messages/n.json", agyMessage("b", "2026-12-01T16:20:00Z", "done"))
	// Its agent killed this one: only its state tells that.
	agyPut(t, brain, "s1", "subagents/k.json", Msg{"conversationId": "k", "subagentDescriptor": Msg{"role": "Killed"}, "state": "SUBAGENT_STATE_KILLED"})
	agyPut(t, brain, "k", "messages/m.json", agyFrom("s1", "call_11"))
	f, _ := os.OpenFile(file, os.O_APPEND|os.O_WRONLY, 0)
	_, _ = f.WriteString(`{"type":"user","uuid":"v","message":{"content":[{"type":"tool_result","tool_use_id":"call_11","content":"Async agent launched: Killed"}]}}` + "\n")
	_, _ = f.WriteString(`{"type":"user","uuid":"u","message":{"content":[{"type":"tool_result","tool_use_id":"call_10","content":"Async agent launched: Late"}]}}` + "\n")
	f.Close()
	agyBridgeAgain := map[string]string{"HOME": filepath.Dir(filepath.Dir(filepath.Dir(brain))), "MTTY_TRANSCRIPT_DIR": dir, "MTTY_AGY_RESUME": "s1"}
	r, _, _ = agyBridge(t, agyBridgeAgain)
	r.one("init", ofSubtype("init"))
	coreWait(t, "the late notice", func() bool { return strings.Contains(chatTexts(transcriptItems(t, file)), "Late ended: done") })
	coreWait(t, "the kill", func() bool { return strings.Contains(chatTexts(transcriptItems(t, file)), "Killed was stopped") })
	same(t, "one notice for each", strings.Count(chatTexts(transcriptItems(t, file)), "ended"), 2)
}

func TestACPAgyJobsInAChat(t *testing.T) {
	r, _, _ := agyBridge(t, nil)
	r.user("schedule recurring")
	m := r.one("the job", ofSubtype("cron_scheduled"))
	same(t, "job", []any{m["id"], m["task_id"], m["tool_use_id"], m["once"]}, []any{"task264", "c1/task-264", "s_rec", false})
	r.user("kill task")
	same(t, "killed", r.one("the end", ofSubtype("cron_cancelled"))["id"], "task264")
}

func TestACPAgyBackgroundCommands(t *testing.T) {
	a := newTermAgent(t)
	a.b.home, a.b.session, a.b.env = t.TempDir(), "c1", map[string]string{"MTTY_AGY_POLL_MS": "20"}
	brain := a.b.agyBrain()
	start := func(n string) {
		a.b.mu.Lock()
		defer a.b.mu.Unlock()
		a.b.onToolLocked(Msg{"toolCallId": "t" + n, "kind": "execute", "status": "completed", "rawInput": map[string]any{"CommandLine": "make " + n},
			"rawOutput": map[string]any{"output": "Tool is running as a background task with task id: c1/task-" + n}})
	}
	for _, n := range []string{"1", "2", "3"} {
		start(n)
	}
	frames := func() string { return a.out.String() }
	same(t, "started", strings.Count(frames(), `"subtype":"task_started"`), 3)
	agyPut(t, brain, "c1", "messages/1.json", agyMessage("c1/task-1", "2026-12-01T16:19:00Z", "Task id \"c1/task-1\" finished with result:\nCommand exited with code 2."))
	coreWait(t, "the failed one", func() bool { return strings.Contains(frames(), `"status":"failed"`) })
	same(t, "the others run", strings.Count(frames(), `"subtype":"task_notification"`), 1)
	agyPut(t, brain, "c1", "messages/2.json", agyMessage("system", time.Now().UTC().Format(time.RFC3339Nano), agyForced))
	coreWait(t, "the stopped ones", func() bool { return strings.Count(frames(), `"status":"stopped"`) == 2 })
	idle := func() bool { a.b.mu.Lock(); defer a.b.mu.Unlock(); return !a.b.watching }
	coreWait(t, "the end of the watch", idle)

	start("4")
	a.b.mu.Lock()
	a.b.dropAgyLocked() // /new
	a.b.mu.Unlock()
	same(t, "a new chat has none", strings.Count(frames(), `"status":"stopped"`), 3)
	coreWait(t, "the end of the watch", idle)
}

func TestACPAgyTerminalTurnsComeAlong(t *testing.T) {
	for _, later := range []bool{true, false} {
		home, dir := t.TempDir(), t.TempDir()
		path, log := filepath.Join(dir, "s1.jsonl"), filepath.Join(home, ".gemini/antigravity-cli/brain/s1/.system_generated/logs/transcript.jsonl")
		chatWrite(t, path, chatUser("1", "q one"), Msg{"type": "assistant", "uuid": "2", "message": Msg{"content": []any{Msg{"type": "text", "text": "a one"}}}})
		chatWrite(t, log, Msg{})
		at := time.Now()
		if later {
			at = at.Add(time.Minute)
		}
		_ = os.Chtimes(log, at, at)
		r, _ := fixBridge(t, "q one|a one|q two|a two", map[string]string{"HOME": home, "MTTY_ACP_AGENT": "antigravity", "MTTY_AGY_RESUME": "s1", "MTTY_TRANSCRIPT_DIR": dir})
		r.one("init", ofSubtype("init"))
		r.user("more")
		r.one("turn", turnEnd)
		same(t, "transcript", chatTexts(transcriptItems(t, path)), map[bool]string{true: "q one|a one|q two|a two|more|re: more", false: "q one|a one|more|re: more"}[later])
	}
}

func TestACPModelLevels(t *testing.T) {
	r := map[string]any{"models": map[string]any{"availableModels": []any{map[string]any{"modelId": "neon-low"}, map[string]any{"modelId": "neon-high"}, map[string]any{"modelId": "orch"}}}}
	file := filepath.Join(t.TempDir(), "models.json")
	b := &acpBridge{modelsFile: file, models: &acpSelect{config: "model", ids: []string{"neon", "orch"}, names: []string{"Neon", "Orchestrator"}}, effortOpt: &acpSelect{ids: []string{"low", "medium"}}}
	b.efforts = modelEfforts(r, b.models, nil)
	b.saveModelsLocked()
	rows := readModelFile(file)
	same(t, "levels", []any{rows[0]["efforts"], rows[1]["efforts"]}, []any{[]any{"low", "high"}, []any{}})
	same(t, "no flat list", modelEfforts(map[string]any{}, b.models, nil) == nil, true)
	flat := []any{map[string]any{"modelId": "neon-turbo"}, map[string]any{"modelId": "neon-high"}, map[string]any{"modelId": "neon-low"}}
	same(t, "a new name, and the order of the session", modelEfforts(map[string]any{"models": map[string]any{"availableModels": flat}}, b.models, []string{"low", "high"})["neon"], []string{"low", "high", "turbo"})
}

func TestACPPhoneOverHTTP(t *testing.T) {
	home := t.TempDir()
	servers := []any{map[string]any{"name": "mtty", "command": "x"}, map[string]any{"name": "own", "command": "y"}}
	env := map[string]string{"MTTY_SESSION": "chat", "MTTY_PORT": "18767"}
	same(t, "no token", httpPhone(servers, env, home), servers)
	_ = os.MkdirAll(filepath.Join(home, ".config/mtty"), 0o700)
	_ = os.WriteFile(filepath.Join(home, ".config/mtty/token-mcp"), []byte("secret\n"), 0o600)
	got := httpPhone(servers, env, home)
	same(t, "phone", []any{mapOf(got[0])["type"], mapOf(got[0])["url"]}, []any{"http", "http://127.0.0.1:18767/mcp"})
	same(t, "the rest", got[1], servers[1])
	same(t, "the list of before", mapOf(servers[0])["command"], "x")
}
