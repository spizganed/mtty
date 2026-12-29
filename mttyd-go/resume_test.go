package main

import (
	"database/sql"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

func TestResumeSettings(t *testing.T) {
	h := chatHub(t)
	id := "11111111-2222-3333-4444-555555555555"
	long := strings.Repeat("x", 3<<20) // a line over several blocks
	claude := h.transcriptPath("claude", "/w", "c")
	chatWrite(t, claude, Msg{"type": "assistant", "message": Msg{"model": "claude-opus-5-5"}}, Msg{"type": "api-request", "params": Msg{"output_config": Msg{"effort": "medium"}}},
		Msg{"type": "assistant", "message": Msg{"model": "<synthetic>"}}, Msg{"type": "user", "pad": long}, `{"type":"assist`)
	chatWrite(t, filepath.Join(h.home, ".codex/sessions/2026/01/02/rollout-x-"+id+".jsonl"), Msg{"type": "turn_context", "payload": Msg{"model": "old"}},
		Msg{"type": "turn_context", "payload": Msg{"model": "gpt-6-luna", "collaboration_mode": Msg{"settings": Msg{"reasoning_effort": "high"}}}})
	chatWrite(t, filepath.Join(h.home, ".local/share/mtty/pi-history/p.jsonl"), Msg{"type": "model_change", "provider": "opencode-go", "modelId": "beam-free"}, Msg{"type": "thinking_level_change", "thinkingLevel": "high"})
	chatWrite(t, h.transcriptPath("antigravity", "/w", "a"), Msg{"type": "mtty-meta", "model": "old"}, Msg{"type": "mtty-meta", "model": "neon", "effort": "low"}, Msg{"type": "user"})
	chatWrite(t, h.transcriptPath("claude", "/w", "bad"), Msg{"type": "assistant", "message": Msg{"model": "x; rm"}}, Msg{"type": "api-request", "params": Msg{"output_config": Msg{"effort": "odd; rm"}}})
	db, err := sql.Open("sqlite", filepath.Join(h.home, ".local/share/opencode/opencode.db"))
	if err == nil {
		_ = os.MkdirAll(filepath.Join(h.home, ".local/share/opencode"), 0o755)
		_, err = db.Exec(`CREATE TABLE session_message (session_id, type, seq, data); INSERT INTO session_message VALUES ('ses_a','assistant',1,'{"model":{"id":"m","providerID":"p","variant":"high"}}');
			CREATE TABLE message (session_id, time_created, data); INSERT INTO message VALUES ('ses_b',1,'{"role":"assistant","modelID":"big","providerID":"opencode"}')`)
	}
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	for _, c := range [][]string{
		{"claude", "c", "claude-opus-5-5", "medium"}, {"claude", "bad", "", ""}, {"claude", "none", "", ""}, {"codex", id, "gpt-6-luna", "high"},
		{"pi", "p.jsonl", "opencode-go/beam-free", "high"}, {"pimono", "p.jsonl", "", ""}, {"antigravity", "a", "neon", "low"},
		{"opencode", "ses_a", "p/m", "high"}, {"opencode", "ses_b", "opencode/big", ""}, {"opencode", "ses_none", "", ""}, {"grok", "g", "", ""},
	} {
		model, effort := h.resumeSettings(c[0], "/w", c[1], true)
		same(t, c[0]+" "+c[1], []string{model, effort}, c[2:])
	}
	model, effort := h.resumeSettings("codex", "/w", id, false)
	same(t, "a model that Codex has no more", []string{model, effort}, []string{"", "high"})
}

func TestResumeStartsWithTheSettingsOfTheChat(t *testing.T) {
	h := chatHub(t)
	t.Cleanup(func() { h.pty.Shutdown(2 * time.Second) })
	bin, args := filepath.Join(h.home, ".local/bin/claude"), filepath.Join(h.home, "args")
	writeText(t, bin, "#!/bin/sh\necho \"$@\" >> '"+args+"'\nexec cat >/dev/null\n")
	_ = os.Chmod(bin, 0o755)
	chatWrite(t, h.transcriptPath("claude", h.home, "c1"), Msg{"type": "assistant", "message": Msg{"model": "claude-opus-5-5"}}, Msg{"type": "api-request", "params": Msg{"output_config": Msg{"effort": "high"}}})
	chatWrite(t, h.chatModesPath(), `[["c1","default"]]`) // an earlier version kept this word
	for i, c := range []struct {
		m    Msg
		want string
	}{{Msg{}, "--permission-mode manual --model claude-opus-5-5 --effort high --resume c1"}, {Msg{"model": "claude-haiku-5-5", "mode": "default"}, "--permission-mode manual --model claude-haiku-5-5 --resume c1"}} {
		c.m["cwd"], c.m["headless"], c.m["resume"] = h.home, true, "c1"
		name, err := h.newSession(c.m)
		if err != nil {
			t.Fatal(err)
		}
		coreWait(t, "claude", func() bool { b, _ := os.ReadFile(args); return strings.Count(string(b), "\n") == i+1 })
		if lines := strings.Split(readText(t, args), "\n"); !strings.Contains(lines[i], c.want) {
			t.Errorf("no %q in %s", c.want, lines[i])
		}
		h.killSession(name)
	}
	h.keepChatMode("c2", "default")
	same(t, "the mode of an earlier version", h.nativeMode("claude", h.keptChatMode("c2")), "manual")
}

func TestResumeOfAPiChat(t *testing.T) {
	h := chatHub(t)
	status := filepath.Join(h.cacheDir, "status", "s.pi.json")
	keep := filepath.Join(h.home, ".local/share/mtty/pi-history")
	writeText(t, filepath.Join(status+".pi", "live.jsonl"), "live")
	writeText(t, filepath.Join(status+".pi", "live", "sub.jsonl"), "a subagent")
	writeText(t, filepath.Join(keep, "old.jsonl"), "old")
	if err := h.freshPi("pi", status, "old.jsonl"); err != nil {
		t.Fatal(err)
	}
	list, _ := os.ReadDir(status + ".pi")
	same(t, "only the chat", []any{len(list), readText(t, filepath.Join(status+".pi", "old.jsonl")), readText(t, filepath.Join(keep, "live.jsonl"))}, []any{1, "old", "live"})
	// The chat went on in this window: that copy wins, also for its own resume.
	at := time.Now().Add(time.Minute)
	writeText(t, filepath.Join(status+".pi", "old.jsonl"), "old and new")
	_ = os.Chtimes(filepath.Join(status+".pi", "old.jsonl"), at, at)
	if err := h.freshPi("pi", status, "old.jsonl"); err != nil {
		t.Fatal(err)
	}
	same(t, "the newest copy", []string{readText(t, filepath.Join(status+".pi", "old.jsonl")), readText(t, filepath.Join(keep, "old.jsonl"))}, []string{"old and new", "old and new"})
	if err := h.freshPi("pi", status, "gone.jsonl"); err == nil {
		t.Error("no error for a chat that is gone")
	}
	same(t, "the id of a pi chat", []bool{resumeIDRe.MatchString("2026-12-26T10-00_a.jsonl"), resumeIDRe.MatchString("../a.jsonl"), resumeIDRe.MatchString("a.b")}, []bool{true, false, false})
}

func TestResumeHermes(t *testing.T) {
	h := chatHub(t)
	dir := filepath.Join(h.home, ".hermes")
	writeText(t, filepath.Join(dir, "config.yaml"), "x")
	db, err := sql.Open("sqlite", filepath.Join(dir, "state.db"))
	if err == nil {
		_, err = db.Exec(`CREATE TABLE sessions (billing_provider, model, started_at, source); INSERT INTO sessions VALUES ('nous','m1',4e9,'acp'), ('nous','sub',5e9,'subagent')`)
	}
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	same(t, "the last model", h.hermesModel(), "nous:m1")
	cmd, err := h.terminalCommand("hermes", newOpts{model: "nous:m1"})
	if err != nil || !strings.HasSuffix(cmd, " chat -m 'm1' --provider 'nous'") {
		t.Errorf("%s %v", cmd, err)
	}
	cmd, err = h.terminalCommand("hermes", newOpts{model: "nous:m1", resume: "r1"})
	if err != nil || !strings.HasSuffix(cmd, " chat -r r1") {
		t.Errorf("%s %v", cmd, err)
	}
	at := time.Unix(45e8, 0)
	_ = os.Chtimes(filepath.Join(dir, "config.yaml"), at, at)
	same(t, "a newer config", h.hermesModel(), "")
}

func TestUsagePageHasEachAccount(t *testing.T) {
	h := chatHub(t)
	chatWrite(t, h.claudeAccountsPath(), Msg{"accounts": []any{Msg{"id": "two", "name": "Two", "dir": "$HOME/.claude-two"}}})
	bin := filepath.Join(h.home, ".local/bin/agy")
	writeText(t, bin, "#!/bin/sh\nexit 1\n")
	_ = os.Chmod(bin, 0o755)
	rows := func() []any { return listOf(chatDial(t, h).ask(Msg{"t": "usage-all"}, "usage-all")["list"]) }
	names := func(l []any) (out []any) {
		for _, r := range l {
			out = append(out, mapOf(r)["name"], mapOf(r)["signedIn"], mapOf(r)["stale"])
		}
		return out
	}
	same(t, "signed out", names(rows()), []any{"Main", false, true, "Two", false, true})
	writeText(t, filepath.Join(h.home, ".gemini/antigravity-cli/antigravity-oauth-token"), "x")
	same(t, "agy with no answer", names(rows())[6:], []any{"Antigravity", true, true})
	chatWrite(t, h.apAgyCacheFile(), Msg{"data": Msg{"fiveHour": Msg{"used_percentage": 3}, "windows": []any{}}, "raw": Msg{}, "at": 7})
	_ = os.Remove(filepath.Join(h.home, ".gemini/antigravity-cli/antigravity-oauth-token"))
	l := rows()
	same(t, "agy signed out", append(names(l)[6:], mapOf(l[2])["at"]), []any{"Antigravity", false, true, 7.0})

	// The limits that a chat reports stay for the page.
	ps := &ptySession{name: "s", gen: 1, window: "claude"}
	chatSession(t, h, "s", "claude", "")
	feedAll(&ps.stream, `{"type":"rate_limit_event","rate_limit_info":{"unifiedWindows":{"five_hour":{"utilization":0.5,"resetsAt":9}}}}`)
	h.pty.streamEnded(ps, &streamEnd{})
	coreWait(t, "limits.json", func() bool { return mapOf(h.accountLimits("claude")["fiveHour"])["used_percentage"] == 50.0 })
	// A terminal with newer numbers wins.
	chatWrite(t, filepath.Join(h.cacheDir, "status", "t.claude.json"), Msg{"prompt_cache": Msg{"ttl": "5m", "expires_at": 9e9}, "rate_limits": Msg{"five_hour": Msg{"used_percentage": 80}}})
	same(t, "status line", mapOf(h.accountLimits("claude")["fiveHour"])["used_percentage"], 80.0)
}

func TestUsageHistoryNamesTheAntigravityFolder(t *testing.T) {
	h := chatHub(t)
	dir := filepath.Join(h.home, ".gemini/antigravity-cli")
	chatWrite(t, filepath.Join(dir, "brain/c1/.system_generated/logs/transcript.jsonl"), Msg{"type": "PLANNER_RESPONSE", "created_at": time.Now().UTC().Format(time.RFC3339), "input_tokens": 3, "output_tokens": 4, "model": "neon"})
	db, err := sql.Open("sqlite", filepath.Join(dir, "conversation_summaries.db"))
	if err == nil {
		_, err = db.Exec(`CREATE TABLE conversation_summaries (conversation_id TEXT, workspace_uris TEXT, title TEXT, preview TEXT, last_modified_time TEXT, nesting_depth INT, step_count INT);
			INSERT INTO conversation_summaries VALUES ('c1','["file:///root/my%20app/"]',NULL,'fix  it','2026-11-20 03:51:01.227928738+00:00',0,3), ('sub','["file:///x"]','a helper','','',1,3),
			('bridge','["file:///x"]','t','','',0,3), ('empty','["file:///x"]','t','','',0,0)`)
	}
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	r := h.buildUsageHistory(2)
	if p := r["projects"].(usageMap)["/root/my app"]; p == nil || p.Input != 3 || p.Turns != 1 {
		t.Errorf("projects: %v", r["projects"])
	}
	chatWrite(t, h.transcriptPath("antigravity", "", "bridge"), chatUser("1", "from the bridge"))
	var got []any
	for _, m := range h.buildHistory(historyMax) {
		got = append(got, m["id"], m["title"], m["cwd"])
	}
	same(t, "history", got, []any{"bridge", "from the bridge", "/root/projects/x", "c1", "fix it", "/root/my app"})
	at, _ := parseISOMs("2026-11-20T03:51:01.227Z")
	same(t, "its time", h.agyChats()[0].modified, float64(at))
}

// A new mttyd takes the counts from the disk and reads only what is new. A count with another price is old.
func TestUsageHistoryKeepsItsCountsOnDisk(t *testing.T) {
	h := chatHub(t)
	log := filepath.Join(h.home, ".gemini/antigravity-cli/brain/c1/.system_generated/logs/transcript.jsonl")
	chatWrite(t, log, Msg{"type": "PLANNER_RESPONSE", "created_at": time.Now().UTC().Format(time.RFC3339), "input_tokens": 3, "output_tokens": 4, "model": "neon"})
	total := func() int64 { return h.buildUsageHistory(2)["models"].(usageMap)["neon"].Input }
	restart := func() { scanMu.Lock(); defer scanMu.Unlock(); clear(usageFiles); usagePrices = nil }
	same(t, "first", total(), int64(3))
	// Same size and file, other numbers: only a count from the disk still says 3.
	b, _ := os.ReadFile(log)
	same(t, "rewrite", os.WriteFile(log, []byte(strings.Replace(string(b), `"input_tokens":3`, `"input_tokens":9`, 1)), 0o600), nil) // in place: the same file
	restart()
	same(t, "from the disk", total(), int64(3))
	restart()
	cache := h.usageStore()
	b, _ = os.ReadFile(cache)
	writeText(t, cache, strings.Replace(string(b), `"neon":{"In":0`, `"neon":{"In":1`, 1))
	same(t, "another price", total(), int64(9))
}

// An agent deletes its old chats: what they used stays in the statistics, also with another price. A chat that moved counts once.
func TestUsageHistoryOutlivesTheChats(t *testing.T) {
	h := chatHub(t)
	line := func(in int) Msg {
		return Msg{"type": "assistant", "timestamp": time.Now().UTC().Format(time.RFC3339), "message": Msg{"id": itoa(in), "model": "neon", "usage": Msg{"input_tokens": in, "output_tokens": 1}}}
	}
	dir := filepath.Join(h.home, ".claude/projects/-a")
	chatWrite(t, filepath.Join(dir, "old.jsonl"), line(3))
	chatWrite(t, filepath.Join(dir, "moves.jsonl"), line(10))
	total := func() int64 { return h.buildUsageHistory(2)["models"].(usageMap)["neon"].Input }
	restart := func() { scanMu.Lock(); defer scanMu.Unlock(); clear(usageFiles); usagePrices = nil }
	same(t, "both", total(), int64(13))
	same(t, "delete", os.Remove(filepath.Join(dir, "old.jsonl")), nil)
	same(t, "folder", os.MkdirAll(filepath.Join(h.home, ".claude/projects/-b"), 0o755), nil)
	same(t, "move", os.Rename(filepath.Join(dir, "moves.jsonl"), filepath.Join(h.home, ".claude/projects/-b/moves.jsonl")), nil)
	same(t, "one gone, one moved", total(), int64(13))
	restart()
	same(t, "after a restart", total(), int64(13))
	restart()
	b, _ := os.ReadFile(h.usageStore())
	writeText(t, h.usageStore(), strings.Replace(string(b), `"neon":{"In":0`, `"neon":{"In":1`, 1))
	same(t, "with another price", total(), int64(13))
}

// rewindHub has a fake program for claude, pi and opencode, and a chat of claude in the session "s".
func rewindHub(t *testing.T) (h *Hub, dir string) {
	t.Helper()
	h = chatHub(t)
	t.Cleanup(func() { h.pty.Shutdown(2 * time.Second) })
	dir = filepath.Join(h.home, "projects", "p")
	bin := filepath.Join(h.home, ".local", "bin")
	_ = os.MkdirAll(dir, 0o755)
	_ = os.MkdirAll(bin, 0o755)
	if err := os.WriteFile(filepath.Join(bin, "claude"), []byte("#!/bin/sh\necho \"$@\" >> \"$HOME/runs\"\nexec cat >> \"$HOME/said\"\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	return h, dir
}

func TestRewindTheChat(t *testing.T) {
	h, dir := rewindHub(t)
	coreGit(t, dir, "init", "-q")
	old := h.transcriptPath("claude", dir, "old")
	line := func(typ, uuid, text string) string {
		return `{"type":"` + typ + `","uuid":"` + uuid + `","message":{"role":"` + typ + `","content":"` + text + `"},"sessionId":"old"}`
	}
	head := []any{line("user", "u1", "one"), line("assistant", "a1", `about \"sessionId\":\"old\"`)}
	chatWrite(t, old, append(slices.Clone(head), line("user", "u2", "two"), line("assistant", "a2", "second"))...)
	whole, _ := os.ReadFile(old)
	h.keepChatMode("old", "plan")
	name, err := h.newSession(Msg{"name": "s", "cwd": dir, "harness": "claude", "headless": true, "resume": "old"})
	if err != nil {
		t.Fatal(err)
	}
	chat := func() string { id, _ := chatIDOf(h.sessionByName(name).JSONLFile).(string); return id }

	// What refuses leaves the chat as it is.
	file := filepath.Join(dir, "f")
	_ = os.WriteFile(file, []byte("before"), 0o644)
	cp, err := h.checkpointSnapshot(name, "", "old", "two")
	if err != nil {
		t.Fatal(err)
	}
	_ = os.WriteFile(file, []byte("after"), 0o644)
	gen := h.sessionByName(name).Gen
	for _, m := range []Msg{{"item": "u9"}, {"item": "u2", "id": "nope"}, {"item": "u2", "id": cp.ID, "now": "other"}} {
		m["session"] = name
		if r := h.rewindChat(m); r["error"] == nil || h.sessionByName(name).Gen != gen {
			t.Errorf("%v: %v", m, r)
		}
	}
	h.updateSession(name, gen, func(s *SessionInfo) bool { s.Busy = true; return true })
	if r := h.rewindChat(Msg{"session": name, "item": "u2"}); r["error"] == nil {
		t.Error("the agent works")
	}
	h.updateSession(name, gen, func(s *SessionInfo) bool { s.Busy = false; return true })
	if b, _ := os.ReadFile(file); string(b) != "after" {
		t.Errorf("the files went back alone: %q", b)
	}

	// Both.
	h.keepPictures(h.sessionByName(name), "first", []any{picWrite(t, filepath.Join(ceAttachDir(), "r-x.gif"), picGIF)})
	r := h.rewindChat(Msg{"session": name, "item": "u2", "id": cp.ID, "text": "handoff"})
	if r["error"] != nil || r["count"] != 1 || jstr(r["undo"]) == "" {
		t.Fatalf("%v", r)
	}
	if b, _ := os.ReadFile(file); string(b) != "before" {
		t.Errorf("file: %q", b)
	}
	id := chat()
	if id == "old" || id == "" {
		t.Fatal("no new chat")
	}
	pic := h.chat.sentPics.all()[0]
	same(t, "the picture is in both chats", []any{pic.Conv, pic.Also}, []any{"old", []string{id}})
	b, _ := os.ReadFile(h.transcriptPath("claude", dir, id))
	want := strings.ReplaceAll(head[0].(string)+"\n"+head[1].(string)+"\n", `"sessionId":"old"}`, `"sessionId":"`+id+`"}`)
	same(t, "new chat", string(b), want)
	b, _ = os.ReadFile(old)
	same(t, "old chat", string(b), string(whole))
	runs := func() string { b, _ := os.ReadFile(filepath.Join(h.home, "runs")); return string(b) }
	coreWait(t, "the program", func() bool { return strings.Contains(runs(), "--resume "+id) })
	if text, _ := h.withRewindNote(name, "x"); text != "x" {
		t.Error("a note for a chat that never saw the later files")
	}

	// The first message: a new chat with nothing in it.
	if r := h.rewindChat(Msg{"session": name, "item": "u1", "text": "handoff"}); r["error"] != nil {
		t.Fatal(r)
	}
	coreWait(t, "an empty chat", func() bool { return strings.Count(runs(), "--session-id") == 1 })
	l := strings.Split(strings.TrimSpace(runs()), "\n")
	has(t, "the mode stays", l[len(l)-1], "--permission-mode plan")
	if b, _ := os.ReadFile(filepath.Join(h.home, "said")); len(b) > 0 {
		t.Errorf("a message to the agent: %s", b)
	}
}

func TestRewindPointOfOtherAgents(t *testing.T) {
	h, dir := rewindHub(t)
	// pi: a copy of its file with its own id; a chat with a branch there has none.
	file := filepath.Join(h.home, "x.jsonl")
	chatWrite(t, file, `{"type":"session","version":3,"id":"head","cwd":"/p"}`, `{"type":"model_change","id":"m","parentId":null}`,
		`{"type":"message","id":"e1","parentId":"m","message":{"role":"user","content":[{"type":"text","text":"one"}]}}`,
		`{"type":"message","id":"e2","parentId":"e1","message":{"role":"assistant","content":[]}}`,
		`{"type":"message","id":"e3","parentId":"e2","message":{"role":"user","content":"two"}}`,
		`{"type":"message","id":"e4","parentId":"e1","message":{"role":"user","content":"branch"}}`)
	pi := &SessionInfo{Name: "p", Path: dir, Window: "pimono", Headless: true}
	p, err := chatPointOf(file, "e3.0")
	if err != nil || !p.some {
		t.Fatal(p, err)
	}
	id, to, err := h.chatBefore(pi, p)
	b, _ := os.ReadFile(to)
	if err != nil || !resumeIDRe.MatchString(id) || h.piFiles()[id].path != to || strings.Count(string(b), "\n") != 4 || strings.Contains(string(b), `"id":"head"`) {
		t.Errorf("pi: %q %v\n%s", id, err, b)
	}
	if p, _ = chatPointOf(file, "e4.0"); p.last == p.parent {
		t.Error("a branch")
	}
	if id, _, err := h.chatBefore(pi, p); id != "" || err != nil {
		t.Error("a branch as a chat:", id, err)
	}
	if p, _ = chatPointOf(file, "e1.0"); p.some {
		t.Error("something before the first message")
	}

	// OpenCode forks itself, before the right one of two messages with the same words.
	oc := h.transcriptPath("opencode", dir, "ses_1")
	chatWrite(t, oc, chatUser("a", "go on"), chatUser("b", "go  on"), chatUser("c", "other"))
	db := filepath.Join(h.home, ".local/share/opencode/opencode.db")
	_ = os.MkdirAll(filepath.Dir(db), 0o755)
	sq, err := sql.Open("sqlite", db)
	if err != nil {
		t.Fatal(err)
	}
	defer sq.Close()
	if _, err := sq.Exec(`CREATE TABLE session_message (id TEXT, session_id TEXT, type TEXT, seq INT, data TEXT);
		INSERT INTO session_message VALUES ('msg_1','ses_1','user',1,'{"text":"go on"}'),('msg_2','ses_1','user',2,'{"text":"go on"}'),('msg_3','ses_1','user',3,'{"text":"other"}')`); err != nil {
		t.Fatal(err)
	}
	script := "#!/bin/sh\necho \"$@\" >> \"$HOME/fork\"\necho '{\"data\":{\"id\":\"ses_2\"}}'\n"
	bin := filepath.Join(h.home, ".local/bin/opencode")
	if err := os.WriteFile(bin, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	s := &SessionInfo{Name: "o", Path: dir, Window: "opencode", Headless: true}
	for item, msg := range map[string]string{"a": "msg_1", "b": "msg_2"} {
		p, err := chatPointOf(oc, item)
		if err != nil {
			t.Fatal(err)
		}
		if id, _, err := h.chatBefore(s, p); id != "ses_2" || err != nil {
			t.Error(item, id, err)
		}
		b, _ := os.ReadFile(filepath.Join(h.home, "fork"))
		has(t, item, string(b), `sessionID=ses_1 -d {"before":"`+msg+`"} --standalone`)
	}
	// An OpenCode that cannot, and an agent with no way: the chat goes on by words.
	_ = os.WriteFile(bin, []byte("#!/bin/sh\nexit 1\n"), 0o755)
	p, _ = chatPointOf(oc, "b")
	for _, w := range []string{"opencode", "codex", "hermes", "antigravity"} {
		s.Window = w
		if id, _, err := h.chatBefore(s, p); id != "" || err != nil {
			t.Error(w, id, err)
		}
	}
}
