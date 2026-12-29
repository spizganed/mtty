package main

import (
	"bufio"
	"database/sql"
	"encoding/json"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func testHistoryHub(t *testing.T) *Hub {
	t.Helper()
	return chatHub(t)
}

func writeJSONFile(t *testing.T, path string, v any) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, b, 0o600); err != nil {
		t.Fatal(err)
	}
}

func writeLines(t *testing.T, path string, lines []string, mod time.Time) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if !mod.IsZero() {
		_ = os.Chtimes(path, mod, mod)
	}
}

func TestDelegateRunSavesChatID(t *testing.T) {
	root := t.TempDir()
	session := "sess1"
	dir := filepath.Join(root, session)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}

	makeRun := func(id, harness, kind, source string) *dlgRun {
		r := &dlgRun{
			o:      dlgOpts{root: root, session: session, id: id, harness: harness, cwd: "/tmp/proj", prompt: "do work"},
			kind:   kind,
			source: source,
			log:    filepath.Join(dir, id+".jsonl"),
			meta: Msg{
				"id": id, "session": session, "harness": harness, "cwd": "/tmp/proj",
				"head": "do work", "startedAt": nowMs(), "done": false, "chat": nil,
			},
		}
		dlgSave(root, session, r.meta)
		return r
	}

	// Claude: system/init session_id
	rc := makeRun("del-claude", "claude", "claude", "")
	rc.onLine(`{"type":"system","subtype":"init","session_id":"11111111-1111-1111-1111-111111111111","model":"claude-sonnet-4-6"}`)
	if got := dlgRead(dlgMetaPath(root, session, "del-claude")).Str("chat"); got != "11111111-1111-1111-1111-111111111111" {
		t.Fatalf("claude chat=%q", got)
	}

	// ACP (codex, opencode, antigravity, hermes): system/init session_id
	for _, tc := range []struct{ id, harness, sid string }{
		{"del-codex", "codex", "22222222-2222-2222-2222-222222222222"},
		{"del-oc", "opencode", "ses_abc123"},
		{"del-agy", "antigravity", "33333333-3333-3333-3333-333333333333"},
		{"del-hermes", "hermes", "hermes-sess-1"},
	} {
		r := makeRun(tc.id, tc.harness, "acp", "")
		r.onLine(`{"type":"system","subtype":"init","session_id":"` + tc.sid + `","model":"m"}`)
		if got := dlgRead(dlgMetaPath(root, session, tc.id)).Str("chat"); got != tc.sid {
			t.Fatalf("%s chat=%q, want %q", tc.harness, got, tc.sid)
		}
	}

	// pi: system/init then session file in source dir
	piSrc := filepath.Join(dir, "del-pi.run", "pi")
	if err := os.MkdirAll(piSrc, 0o700); err != nil {
		t.Fatal(err)
	}
	rp := makeRun("del-pi", "pi", "pi", piSrc)
	rp.onLine(`{"type":"system","subtype":"init","session_id":"raw-id","model":"m"}`)
	if got := dlgRead(dlgMetaPath(root, session, "del-pi")).Str("chat"); got != "raw-id" {
		t.Fatalf("pi init chat=%q", got)
	}
	writeLines(t, filepath.Join(piSrc, "2026-12-28T10-00-00_raw-id.jsonl"), []string{`{"type":"session","timestamp":"2026-12-28T10:00:00Z"}`}, time.Now())
	rp.pull()
	if got := dlgRead(dlgMetaPath(root, session, "del-pi")).Str("chat"); got != "2026-12-28T10-00-00_raw-id.jsonl" {
		t.Fatalf("pi file chat=%q", got)
	}
}

func TestHistoryHidesDelegatesAllHarnesses(t *testing.T) {
	h := testHistoryHub(t)
	cwd := filepath.Join(h.home, "projects", "demo")
	if err := os.MkdirAll(cwd, 0o700); err != nil {
		t.Fatal(err)
	}

	base := time.Date(2026, 12, 28, 10, 0, 0, 0, time.UTC)
	baseISO := base.Format(time.RFC3339)
	baseMs := base.UnixMilli()
	endedMs := base.Add(30 * time.Second).UnixMilli()
	sameMin := base.Add(15 * time.Second)
	sameMinISO := sameMin.Format(time.RFC3339)

	// 1. Claude Code (user chat + delegate chat in same folder and minute)
	claudeDir := filepath.Join(h.home, ".claude", "projects", "-demo")
	writeLines(t, filepath.Join(claudeDir, "claude-dlg.jsonl"), []string{
		`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(baseISO) + `,"message":{"role":"user","content":"delegate claude needle"}}`,
		`{"type":"assistant","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(baseISO) + `,"message":{"role":"assistant","model":"claude-sonnet-4-6","usage":{"input_tokens":100,"output_tokens":50},"content":[{"type":"text","text":"done"}]}}`,
	}, base)
	writeLines(t, filepath.Join(claudeDir, "claude-user.jsonl"), []string{
		`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(sameMinISO) + `,"message":{"role":"user","content":"user claude needle"}}`,
	}, sameMin)

	// 2. Codex
	codexDir := filepath.Join(h.home, ".codex", "sessions", "2026", "12", "28")
	codexDlgID := "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
	codexUsrID := "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
	writeLines(t, filepath.Join(codexDir, "rollout-2026-12-28T10-00-00-"+codexDlgID+".jsonl"), []string{
		`{"type":"session_meta","timestamp":` + mustJSON(baseISO) + `,"payload":{"cwd":` + mustJSON(cwd) + `}}`,
		`{"type":"response_item","timestamp":` + mustJSON(baseISO) + `,"payload":{"type":"message","role":"user","content":[{"type":"input_text","text":"delegate codex needle"}]}}`,
	}, base)
	writeLines(t, filepath.Join(codexDir, "rollout-2026-12-28T10-00-15-"+codexUsrID+".jsonl"), []string{
		`{"type":"session_meta","timestamp":` + mustJSON(sameMinISO) + `,"payload":{"cwd":` + mustJSON(cwd) + `}}`,
		`{"type":"response_item","timestamp":` + mustJSON(sameMinISO) + `,"payload":{"type":"message","role":"user","content":[{"type":"input_text","text":"user codex needle"}]}}`,
	}, sameMin)

	// 3. pi and pimono
	piDir := filepath.Join(h.home, ".local", "share", "mtty", "pi-history")
	writeLines(t, filepath.Join(piDir, "pi-dlg.jsonl"), []string{
		`{"type":"session","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(baseISO) + `}`,
		`{"type":"message","timestamp":` + mustJSON(baseISO) + `,"message":{"role":"user","content":"delegate pi needle"}}`,
	}, base)
	writeLines(t, filepath.Join(piDir, "pi-user.jsonl"), []string{
		`{"type":"session","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(sameMinISO) + `}`,
		`{"type":"message","timestamp":` + mustJSON(sameMinISO) + `,"message":{"role":"user","content":"user pi needle"}}`,
	}, sameMin)

	pimonoDir := filepath.Join(h.home, ".local", "share", "mtty", "pimono-history")
	writeLines(t, filepath.Join(pimonoDir, "pimono-dlg.jsonl"), []string{
		`{"type":"session","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(baseISO) + `}`,
		`{"type":"message","timestamp":` + mustJSON(baseISO) + `,"message":{"role":"user","content":"delegate pimono needle"}}`,
	}, base)
	writeLines(t, filepath.Join(pimonoDir, "pimono-user.jsonl"), []string{
		`{"type":"session","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(sameMinISO) + `}`,
		`{"type":"message","timestamp":` + mustJSON(sameMinISO) + `,"message":{"role":"user","content":"user pimono needle"}}`,
	}, sameMin)

	// 4. OpenCode SQLite
	ocPath := filepath.Join(h.home, ".local", "share", "opencode", "opencode.db")
	if err := os.MkdirAll(filepath.Dir(ocPath), 0o700); err != nil {
		t.Fatal(err)
	}
	ocDB, err := sql.Open("sqlite", ocPath)
	if err != nil {
		t.Fatal(err)
	}
	_, err = ocDB.Exec(`CREATE TABLE session (id TEXT, directory TEXT, title TEXT, parent_id TEXT, time_archived INT, time_created REAL, time_updated REAL);
		CREATE TABLE session_message (session_id TEXT, type TEXT, data TEXT);
		INSERT INTO session VALUES ('ses_dlg1', ?, 'delegate opencode needle', NULL, NULL, ?, ?);
		INSERT INTO session VALUES ('ses_usr1', ?, 'user opencode needle', NULL, NULL, ?, ?);
		INSERT INTO session_message VALUES ('ses_dlg1', 'user', '{"text":"delegate opencode needle"}');
		INSERT INTO session_message VALUES ('ses_usr1', 'user', '{"text":"user opencode needle"}');`,
		cwd, float64(baseMs), float64(baseMs), cwd, float64(sameMin.UnixMilli()), float64(sameMin.UnixMilli()))
	_ = ocDB.Close()
	if err != nil {
		t.Fatal(err)
	}

	// 5. Hermes SQLite
	hermesPath := filepath.Join(h.home, ".hermes", "state.db")
	if err := os.MkdirAll(filepath.Dir(hermesPath), 0o700); err != nil {
		t.Fatal(err)
	}
	hDB, err := sql.Open("sqlite", hermesPath)
	if err != nil {
		t.Fatal(err)
	}
	_, err = hDB.Exec(`CREATE TABLE sessions (id TEXT, cwd TEXT, title TEXT, created_source TEXT, message_count INT, started_at REAL, last_activity_at REAL);
		CREATE TABLE messages (id INTEGER PRIMARY KEY, session_id TEXT, role TEXT, content TEXT);
		INSERT INTO sessions VALUES ('hermes-dlg', ?, 'delegate hermes needle', 'acp', 2, ?, ?);
		INSERT INTO sessions VALUES ('hermes-usr', ?, 'user hermes needle', 'acp', 2, ?, ?);
		INSERT INTO messages VALUES (1, 'hermes-dlg', 'user', 'delegate hermes needle');
		INSERT INTO messages VALUES (2, 'hermes-usr', 'user', 'user hermes needle');`,
		cwd, float64(base.Unix()), float64(base.Unix()), cwd, float64(sameMin.Unix()), float64(sameMin.Unix()))
	_ = hDB.Close()
	if err != nil {
		t.Fatal(err)
	}

	// 6. Antigravity SQLite
	agyPath := filepath.Join(h.home, ".gemini", "antigravity-cli", "conversation_summaries.db")
	if err := os.MkdirAll(filepath.Dir(agyPath), 0o700); err != nil {
		t.Fatal(err)
	}
	agyDB, err := sql.Open("sqlite", agyPath)
	if err != nil {
		t.Fatal(err)
	}
	uri := `["` + (&url.URL{Scheme: "file", Path: cwd}).String() + `"]`
	_, err = agyDB.Exec(`CREATE TABLE conversation_summaries (conversation_id TEXT, workspace_uris TEXT, title TEXT, preview TEXT, last_modified_time TEXT, nesting_depth INT, step_count INT);
		INSERT INTO conversation_summaries VALUES ('agy-dlg', ?, 'Delegate Agy', 'Delegate Agy', ?, 0, 2);
		INSERT INTO conversation_summaries VALUES ('agy-usr', ?, 'User Agy', 'User Agy', ?, 0, 2);`,
		uri, baseISO, uri, sameMinISO)
	_ = agyDB.Close()
	if err != nil {
		t.Fatal(err)
	}

	// Delegate meta files for all 7 harnesses + one broken meta file
	dlgDir := filepath.Join(h.delegatesRoot(), "main")
	for _, d := range []struct{ id, harness, chat string }{
		{"del-1", "claude", "claude-dlg"},
		{"del-2", "codex", codexDlgID},
		{"del-3", "pi", "pi-dlg.jsonl"},
		{"del-4", "pimono", "pimono-dlg.jsonl"},
		{"del-5", "opencode", "ses_dlg1"},
		{"del-6", "hermes", "hermes-dlg"},
		{"del-7", "antigravity", "agy-dlg"},
	} {
		writeJSONFile(t, filepath.Join(dlgDir, d.id+".meta.json"), Msg{
			"id": d.id, "harness": d.harness, "chat": d.chat, "cwd": cwd,
			"head": "delegate " + d.harness, "startedAt": baseMs, "endedAt": endedMs, "done": true,
		})
	}
	if err := os.WriteFile(filepath.Join(dlgDir, "del-broken.meta.json"), []byte("{not valid json"), 0o600); err != nil {
		t.Fatal(err)
	}

	// buildHistory: every user chat present, every delegate chat absent
	list := h.buildHistory(200)
	gotIDs := map[string]bool{}
	for _, m := range list {
		gotIDs[m.Str("id")] = true
	}
	for _, want := range []string{"claude-user", codexUsrID, "pi-user.jsonl", "pimono-user.jsonl", "ses_usr1", "hermes-usr", "agy-usr"} {
		if !gotIDs[want] {
			t.Errorf("buildHistory missing user chat %q (got %v)", want, gotIDs)
		}
	}
	for _, hidden := range []string{"claude-dlg", codexDlgID, "pi-dlg.jsonl", "pimono-dlg.jsonl", "ses_dlg1", "hermes-dlg", "agy-dlg"} {
		if gotIDs[hidden] {
			t.Errorf("buildHistory leaked delegate chat %q", hidden)
		}
	}

	// searchHistory: finds user chats, hides delegate chats
	hits, _ := h.searchHistory("needle", nil)
	hitIDs := map[string]bool{}
	for _, m := range hits {
		hitIDs[m.Str("id")] = true
	}
	for _, want := range []string{"claude-user", codexUsrID, "pi-user.jsonl", "pimono-user.jsonl", "ses_usr1", "hermes-usr"} {
		if !hitIDs[want] {
			t.Errorf("searchHistory missing user chat %q (got %v)", want, hitIDs)
		}
	}
	for _, hidden := range []string{"claude-dlg", codexDlgID, "pi-dlg.jsonl", "pimono-dlg.jsonl", "ses_dlg1", "hermes-dlg"} {
		if hitIDs[hidden] {
			t.Errorf("searchHistory leaked delegate chat %q", hidden)
		}
	}

	// Usage pages still count delegate chats (chatFiles is untouched)
	var sawClaudeDlg bool
	for _, f := range h.chatFiles() {
		if f.id == "claude-dlg" {
			sawClaudeDlg = true
		}
	}
	if !sawClaudeDlg {
		t.Errorf("chatFiles dropped claude-dlg; usage pages must still see it")
	}
}

func TestHistoryOldDelegateMatchAndExemptions(t *testing.T) {
	h := testHistoryHub(t)
	cwd := filepath.Join(h.home, "projects", "demo")
	if err := os.MkdirAll(cwd, 0o700); err != nil {
		t.Fatal(err)
	}

	base := time.Date(2026, 12, 28, 10, 0, 0, 0, time.UTC)
	baseMs := base.UnixMilli()
	endedMs := base.Add(30 * time.Second).UnixMilli()
	prompt := "Do the task in local/plans/c/HIDE-delegates.md."

	// Old Claude delegate (no `chat` in meta), started within 2 min, same folder, same head
	claudeDir := filepath.Join(h.home, ".claude", "projects", "-demo")
	writeLines(t, filepath.Join(claudeDir, "old-claude-dlg.jsonl"), []string{
		`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(base.Add(20*time.Second).Format(time.RFC3339)) + `,"message":{"role":"user","content":` + mustJSON(prompt+" Extra details.") + `}}`,
	}, base.Add(25*time.Second))

	// User chat with the EXACT SAME first words, started 5 minutes later -> MUST STAY!
	writeLines(t, filepath.Join(claudeDir, "later-user.jsonl"), []string{
		`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(base.Add(5*time.Minute).Format(time.RFC3339)) + `,"message":{"role":"user","content":` + mustJSON(prompt) + `}}`,
	}, base.Add(5*time.Minute))

	// Old Antigravity delegate (no `chat` in meta): DB has AI title, transcript has USER_INPUT
	agyPath := filepath.Join(h.home, ".gemini", "antigravity-cli", "conversation_summaries.db")
	if err := os.MkdirAll(filepath.Dir(agyPath), 0o700); err != nil {
		t.Fatal(err)
	}
	agyDB, err := sql.Open("sqlite", agyPath)
	if err != nil {
		t.Fatal(err)
	}
	uri := `["` + (&url.URL{Scheme: "file", Path: cwd}).String() + `"]`
	_, err = agyDB.Exec(`CREATE TABLE conversation_summaries (conversation_id TEXT, workspace_uris TEXT, title TEXT, preview TEXT, last_modified_time TEXT, nesting_depth INT, step_count INT);
		INSERT INTO conversation_summaries VALUES ('old-agy-dlg', ?, 'Execute HIDE-delegates.md plan', 'Execute HIDE-delegates.md plan', ?, 0, 3);`,
		uri, base.Add(25*time.Second).Format(time.RFC3339))
	_ = agyDB.Close()
	if err != nil {
		t.Fatal(err)
	}
	writeLines(t, agyLog(h.home, "old-agy-dlg"), []string{
		`{"step_index":0,"type":"USER_INPUT","created_at":` + mustJSON(base.Add(5*time.Second).Format(time.RFC3339)) + `,"content":` + mustJSON("<USER_REQUEST>\n"+prompt+"\n</USER_REQUEST>") + `}`,
	}, base.Add(25*time.Second))

	// Continued after run: modified >60s after endedAt -> MUST BE SHOWN!
	writeLines(t, filepath.Join(claudeDir, "continued-dlg.jsonl"), []string{
		`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(base.Format(time.RFC3339)) + `,"message":{"role":"user","content":"continued delegate"}}`,
	}, base.Add(5*time.Minute))

	// Open in an mtty session -> MUST BE SHOWN!
	writeLines(t, filepath.Join(claudeDir, "open-dlg.jsonl"), []string{
		`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(base.Format(time.RFC3339)) + `,"message":{"role":"user","content":"open delegate"}}`,
	}, base)
	h.sessions["s-open"] = &SessionInfo{Name: "s-open", Resume: "open-dlg"}

	// Resumed via mtty after the run -> MUST BE SHOWN!
	writeLines(t, filepath.Join(claudeDir, "resumed-dlg.jsonl"), []string{
		`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(base.Format(time.RFC3339)) + `,"message":{"role":"user","content":"resumed delegate"}}`,
	}, base)
	h.noteResumedChat("resumed-dlg")

	dlgDir := filepath.Join(h.delegatesRoot(), "main")
	oldClaudeMetaPath := filepath.Join(dlgDir, "del-old-claude.meta.json")
	writeJSONFile(t, oldClaudeMetaPath, Msg{
		"id": "del-old-claude", "harness": "claude", "cwd": cwd,
		"head": prompt, "startedAt": baseMs, "endedAt": endedMs, "done": true,
	})
	oldRawBefore, _ := os.ReadFile(oldClaudeMetaPath)

	writeJSONFile(t, filepath.Join(dlgDir, "del-old-agy.meta.json"), Msg{
		"id": "del-old-agy", "harness": "antigravity", "cwd": cwd,
		"head": prompt, "startedAt": baseMs, "endedAt": endedMs, "done": true,
	})
	writeJSONFile(t, filepath.Join(dlgDir, "del-continued.meta.json"), Msg{
		"id": "del-continued", "harness": "claude", "chat": "continued-dlg", "cwd": cwd,
		"head": "continued delegate", "startedAt": baseMs, "endedAt": endedMs, "done": true,
	})
	writeJSONFile(t, filepath.Join(dlgDir, "del-open.meta.json"), Msg{
		"id": "del-open", "harness": "claude", "chat": "open-dlg", "cwd": cwd,
		"head": "open delegate", "startedAt": baseMs, "endedAt": endedMs, "done": true,
	})
	writeJSONFile(t, filepath.Join(dlgDir, "del-resumed.meta.json"), Msg{
		"id": "del-resumed", "harness": "claude", "chat": "resumed-dlg", "cwd": cwd,
		"head": "resumed delegate", "startedAt": baseMs, "endedAt": endedMs, "done": true,
	})

	list := h.buildHistory(200)
	gotIDs := map[string]bool{}
	for _, m := range list {
		gotIDs[m.Str("id")] = true
	}

	if gotIDs["old-claude-dlg"] {
		t.Errorf("old claude delegate should be hidden")
	}
	if gotIDs["old-agy-dlg"] {
		t.Errorf("old antigravity delegate should be hidden")
	}
	if !gotIDs["later-user"] {
		t.Errorf("user chat with same first words started later must stay")
	}
	if !gotIDs["continued-dlg"] {
		t.Errorf("delegate chat modified after run ended must be shown")
	}
	if !gotIDs["open-dlg"] {
		t.Errorf("delegate chat open in an mtty session must be shown")
	}
	if !gotIDs["resumed-dlg"] {
		t.Errorf("delegate chat resumed via mtty must be shown")
	}

	// Old meta file must NOT be modified on disk
	oldRawAfter, _ := os.ReadFile(oldClaudeMetaPath)
	if string(oldRawBefore) != string(oldRawAfter) {
		t.Errorf("old meta file was modified on disk")
	}
}

// A dead run has no end in its meta; a new run whose agent named no chat must not take one by its words.
func TestHistoryDelegateDeadAndUnnamedRuns(t *testing.T) {
	h := testHistoryHub(t)
	cwd := filepath.Join(h.home, "projects", "demo")
	at := time.Now().Add(-time.Hour)
	claudeDir := filepath.Join(h.home, ".claude", "projects", "-demo")
	line := func(text string) []string {
		return []string{`{"type":"user","cwd":` + mustJSON(cwd) + `,"timestamp":` + mustJSON(at.Format(time.RFC3339)) + `,"message":{"role":"user","content":` + mustJSON(text) + `}}`}
	}
	writeLines(t, filepath.Join(claudeDir, "dead-went-on.jsonl"), line("dead one"), at.Add(30*time.Minute))
	writeLines(t, filepath.Join(claudeDir, "dead-left.jsonl"), line("dead two"), at)
	writeLines(t, filepath.Join(claudeDir, "mine.jsonl"), line("same words"), at)
	dlgDir := filepath.Join(h.delegatesRoot(), "main")
	for id, chat := range map[string]string{"del-a": "dead-went-on", "del-b": "dead-left"} {
		path := filepath.Join(dlgDir, id+".meta.json")
		writeJSONFile(t, path, Msg{"id": id, "harness": "claude", "chat": chat, "cwd": cwd, "startedAt": at.UnixMilli(),
			"done": false, "pid": 999999999, "pidStart": "1", "runner": 999999999, "runnerStart": "1"})
		wrote := at.Add(time.Second)
		if err := os.Chtimes(path, wrote, wrote); err != nil {
			t.Fatal(err)
		}
	}
	writeJSONFile(t, filepath.Join(dlgDir, "del-c.meta.json"), Msg{"id": "del-c", "harness": "claude", "chat": nil, "cwd": cwd,
		"head": "same words", "startedAt": at.UnixMilli(), "endedAt": at.UnixMilli(), "done": true})

	got := map[string]bool{}
	for _, m := range h.buildHistory(200) {
		got[m.Str("id")] = true
	}
	if !got["dead-went-on"] || got["dead-left"] || !got["mine"] {
		t.Errorf("list = %v", got)
	}
}

func mustJSON(s string) string {
	b, _ := json.Marshal(s)
	return string(b)
}

// A limit that the agent says as its reply fails the run; an answer about limits does not.
func TestDelegateLimitReplyFails(t *testing.T) {
	limit := "⚠ Individual quota reached. Please upgrade your subscription to increase your limits. Resets in 3h4m0s."
	for _, tc := range []struct{ reply, err string }{
		{"\n" + limit + "\n", limit},
		{"The API answers \"quota exceeded\" after the usage limit is reached.", ""},
		{"⚠ Careful: the rate limit code has no test. " + strings.Repeat("More. ", 60), ""},
	} {
		r := &dlgRun{kind: "acp", o: dlgOpts{root: t.TempDir(), session: "s", id: "del-l"}, meta: Msg{"id": "del-l"}}
		r.onLine(`{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":` + mustJSON(tc.reply) + `}}}`)
		r.onLine(`{"type":"result","is_error":false,"result":""}`)
		if !r.ended || r.endErr != tc.err {
			t.Errorf("%q: ended=%v err=%q, want %q", tc.reply, r.ended, r.endErr, tc.err)
		}
	}
}

// A turn that ends while a command still runs in the background does not end the run (2026-12-29: agy lost a test run, "ok").
func TestDelegateWaitsForBackground(t *testing.T) {
	left, said, quit := dlgLeftWait, dlgSaidWait, dlgQuitWait
	t.Cleanup(func() { dlgLeftWait, dlgSaidWait, dlgQuitWait = left, said, quit })
	const start = `{"type":"system","subtype":"task_started","task_id":"b1","tool_use_id":"t1","task_type":"local_bash","is_backgrounded":true}`
	const end = `{"type":"system","subtype":"task_notification","task_id":"b1","tool_use_id":"t1","status":"completed"}`
	const result = `{"type":"result","is_error":false,"result":""}`
	run := func(kind string) (*dlgRun, *bufio.Reader) {
		out, in, err := os.Pipe()
		if err != nil {
			t.Fatal(err)
		}
		r := &dlgRun{kind: kind, o: dlgOpts{root: t.TempDir(), session: "s", id: "del-b"}, meta: Msg{"id": "del-b"}, stdin: in, finished: make(chan struct{})}
		t.Cleanup(func() { close(r.finished); _ = in.Close(); _ = out.Close() })
		return r, bufio.NewReader(out)
	}
	state := func(r *dlgRun) (bool, string) {
		r.mu.Lock()
		defer r.mu.Unlock()
		return r.ended, r.endErr
	}
	r, in := run("acp")
	r.onLine(start)
	r.onLine(result)
	time.Sleep(500 * time.Millisecond)
	if ended, _ := state(r); ended {
		t.Fatal("ended while the command ran")
	}
	r.onLine(end)
	if line, _ := in.ReadString('\n'); !strings.Contains(line, "has ended") {
		t.Errorf("message = %q", line)
	}
	r.onLine(result)
	if ended, err := state(r); !ended || err != "" {
		t.Errorf("after the next turn: ended=%v err=%q", ended, err)
	}

	// Claude Code goes on by itself: init comes at once, its first answer when the API has it.
	dlgSaidWait = 300 * time.Millisecond
	const changed = `{"type":"system","subtype":"background_tasks_changed","tasks":[]}`
	open := func(r *dlgRun) bool { return r.write("x") }
	r, _ = run("claude")
	for _, l := range []string{start, result, end, changed, `{"type":"system","subtype":"init"}`} {
		r.onLine(l)
	}
	time.Sleep(time.Second)
	if !open(r) {
		t.Error("its input closed while the API was slow")
	}
	r.onLine(result)
	if open(r) {
		t.Error("its input is open after the last turn")
	}

	// It starts no turn: a line that is no turn does not hold the run.
	r, _ = run("claude")
	r.onLine(start)
	r.onLine(result)
	r.onLine(end)
	time.Sleep(300 * time.Millisecond)
	r.onLine(changed)
	if !waitUntil(3000, func() bool { return !open(r) }) {
		t.Error("a line between the turns holds the run for ever")
	}

	// A bridge gets the message in a turn of the user: the result of that turn is not the end.
	r, in = run("acp")
	r.onLine(start)
	r.onLine(result)
	r.onLine(`{"type":"stream_event","event":{"type":"message_start"}}`)
	r.onLine(end)
	if line, _ := in.ReadString('\n'); !strings.Contains(line, "has ended") {
		t.Errorf("message = %q", line)
	}
	r.onLine(result)
	r.onLine(`{"type":"stream_event","event":{"type":"message_start"}}`)
	time.Sleep(time.Second)
	if ended, _ := state(r); ended {
		t.Error("ended before the answer to the message")
	}

	dlgLeftWait = 300 * time.Millisecond
	r, _ = run("acp")
	r.onLine(start)
	r.onLine(result)
	if !waitUntil(3000, func() bool { ended, err := state(r); return ended && strings.Contains(err, "did not end") }) {
		t.Error("a command that never ends holds the run for ever")
	}
}

// Claude Code that does not end after the end of its input is stopped: with its answer after a turn, with the error at the limit.
func TestDelegateStopsClaudeThatStays(t *testing.T) {
	left, quit := dlgLeftWait, dlgQuitWait
	t.Cleanup(func() { dlgLeftWait, dlgQuitWait = left, quit })
	dlgLeftWait, dlgQuitWait = 300*time.Millisecond, 300*time.Millisecond
	home := cliHome(t)
	for _, tc := range []struct{ name, lines, err string }{
		{"done", `echo '{"type":"result","result":"answer"}'`, ""},
		{"limit", `echo '{"type":"system","subtype":"task_started","task_id":"b1","task_type":"local_bash","is_backgrounded":true}'
echo '{"type":"result","result":"answer"}'`, "did not end"},
	} {
		fakeClaude(t, home, "read -r x\n"+tc.lines+"\nexec sleep 60")
		r, err := startDelegate(dlgOpts{session: "s1", id: "del-" + tc.name, harness: "claude", prompt: "x", cwd: home, root: delegatesDir(), grace: time.Second})
		if err != nil {
			t.Fatal(err)
		}
		select {
		case out := <-r.done:
			if out.reply != "answer" || (out.err == "") != (tc.err == "") || !strings.Contains(out.err, tc.err) {
				t.Errorf("%s: %+v", tc.name, out)
			}
		case <-time.After(10 * time.Second):
			r.stop()
			t.Errorf("%s: it still runs", tc.name)
		}
	}
}
