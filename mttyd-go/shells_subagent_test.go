package main

import (
	"testing"
	"time"
)

func TestSubagentBackgroundJobRealStream(t *testing.T) {
	var s streamState
	row := func() Msg {
		m := Msg{}
		s.row(m, "claude")
		return m
	}

	// Subagent a7 starts, then spawns background bash b1, then finishes its turn while b1 runs.
	feedAll(&s,
		`{"type":"system","subtype":"task_started","task_id":"a7","tool_use_id":"toolu_AGENT","description":"Run chain","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"b1","owned_by_subagent":true,"tool_use_id":"toolu_X","description":"bash final.sh","is_backgrounded":true,"parent_task_id":"a7","task_type":"local_bash","written_at":"2026-12-29T01:26:55.289Z"}`,
		`{"type":"system","subtype":"task_notification","task_id":"a7","tool_use_id":"toolu_AGENT","status":"completed","summary":"The full chain is running ..."}`,
	)

	// Even before background_tasks_changed arrives, a7 has live shell b1 so it stays waiting (no done-alert gap).
	same(t, "waiting before background_tasks_changed", s.jobs.helperCount(), 1)
	m := row()
	same(t, "shells count", m["shells"], 1)
	same(t, "shellTools", m["shellTools"], []string{"toolu_X"})
	same(t, "waitingHelpers", m["waitingHelpers"], []string{"toolu_AGENT"})
	same(t, "runningHelpers absent", m["runningHelpers"], nil)

	// Authoritative background_tasks_changed from Claude Code.
	feedAll(&s,
		`{"type":"system","subtype":"background_tasks_changed","tasks":[{"task_id":"b1","task_type":"local_bash","description":"bash final.sh ..."}],"waiting_task_ids":["a7"]}`,
	)
	same(t, "still 1 helper", s.jobs.helperCount(), 1)
	m = row()
	same(t, "waitingHelpers after change", m["waitingHelpers"], []string{"toolu_AGENT"})
	subs, ok := m["subagentShells"].([]Msg)
	if !ok || len(subs) != 1 {
		t.Fatalf("expected 1 subagentShell, got %#v", m["subagentShells"])
	}
	wantTS, _ := parseISOMs("2026-12-29T01:26:55.289Z")
	same(t, "subagentShell fields", subs[0], Msg{
		"task":       "b1",
		"tool":       "toolu_X",
		"desc":       "bash final.sh",
		"parent":     "Run chain",
		"parentTool": "toolu_AGENT",
		"startedAt":  wantTS,
	})
}

func TestSubagentJobEndsFirst(t *testing.T) {
	var s streamState
	feedAll(&s,
		`{"type":"system","subtype":"task_started","task_id":"a7","tool_use_id":"toolu_AGENT","description":"Run chain","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"b1","owned_by_subagent":true,"tool_use_id":"toolu_X","description":"bash final.sh","is_backgrounded":true,"parent_task_id":"a7","task_type":"local_bash"}`,
		`{"type":"system","subtype":"task_notification","task_id":"a7","tool_use_id":"toolu_AGENT","status":"completed"}`,
		`{"type":"system","subtype":"background_tasks_changed","tasks":[{"task_id":"b1","task_type":"local_bash","description":"bash final.sh"}],"waiting_task_ids":["a7"]}`,
	)

	// b1 finishes first: shell leaves, a7 stays waiting until woken or removed from waiting_task_ids.
	feedAll(&s, `{"type":"system","subtype":"task_notification","task_id":"b1","tool_use_id":"toolu_X","status":"completed"}`)
	m := Msg{}
	s.row(m, "claude")
	same(t, "shell gone", m["shells"], 0)
	same(t, "subagentShells gone", m["subagentShells"], nil)
	same(t, "helper still waiting", m["waitingHelpers"], []string{"toolu_AGENT"})
	same(t, "helperCount still 1", s.jobs.helperCount(), 1)

	// background_tasks_changed clears waiting_task_ids: helper is done.
	feedAll(&s, `{"type":"system","subtype":"background_tasks_changed","tasks":[],"waiting_task_ids":[]}`)
	m = Msg{}
	s.row(m, "claude")
	same(t, "waiting cleared", m["waitingHelpers"], nil)
	same(t, "helperCount 0", s.jobs.helperCount(), 0)
}

func TestSubagentWokenAfterWaiting(t *testing.T) {
	for _, wake := range []struct {
		name string
		line string
	}{
		{"task_started", `{"type":"system","subtype":"task_started","task_id":"a7","tool_use_id":"toolu_AGENT","task_type":"local_agent"}`},
		{"task_updated", `{"type":"system","subtype":"task_updated","task_id":"a7","patch":{"status":"running"}}`},
	} {
		t.Run(wake.name, func(t *testing.T) {
			var s streamState
			feedAll(&s,
				`{"type":"system","subtype":"task_started","task_id":"a7","tool_use_id":"toolu_AGENT","description":"Run chain","task_type":"local_agent"}`,
				`{"type":"system","subtype":"task_started","task_id":"b1","owned_by_subagent":true,"tool_use_id":"toolu_X","description":"bash final.sh","is_backgrounded":true,"parent_task_id":"a7","task_type":"local_bash"}`,
				`{"type":"system","subtype":"task_notification","task_id":"a7","tool_use_id":"toolu_AGENT","status":"completed"}`,
				`{"type":"system","subtype":"background_tasks_changed","tasks":[{"task_id":"b1","task_type":"local_bash","description":"bash final.sh"}],"waiting_task_ids":["a7"]}`,
				`{"type":"system","subtype":"task_notification","task_id":"b1","tool_use_id":"toolu_X","status":"completed"}`,
				wake.line,
			)
			m := Msg{}
			s.row(m, "claude")
			same(t, "no longer waiting", m["waitingHelpers"], nil)
			same(t, "running again", m["runningHelpers"], []string{"toolu_AGENT"})
			same(t, "helperCount 1", s.jobs.helperCount(), 1)

			// Now a7 really finishes (no shells left for a7).
			feedAll(&s, `{"type":"system","subtype":"task_notification","task_id":"a7","tool_use_id":"toolu_AGENT","status":"completed"}`)
			m = Msg{}
			s.row(m, "claude")
			same(t, "done running", m["runningHelpers"], nil)
			same(t, "done waiting", m["waitingHelpers"], nil)
			same(t, "helperCount 0", s.jobs.helperCount(), 0)
		})
	}
}

func TestSubagentTwoHelpersOneJobEach(t *testing.T) {
	var s streamState
	feedAll(&s,
		`{"type":"system","subtype":"task_started","task_id":"a7","tool_use_id":"toolu_A7","description":"Helper 1","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"a8","tool_use_id":"toolu_A8","description":"Helper 2","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"b1","owned_by_subagent":true,"tool_use_id":"toolu_B1","description":"job 1","is_backgrounded":true,"parent_task_id":"a7","task_type":"local_bash"}`,
		`{"type":"system","subtype":"task_started","task_id":"b2","owned_by_subagent":true,"tool_use_id":"toolu_B2","description":"job 2","is_backgrounded":true,"parent_task_id":"a8","task_type":"local_bash"}`,
		`{"type":"system","subtype":"task_notification","task_id":"a7","tool_use_id":"toolu_A7","status":"completed"}`,
		`{"type":"system","subtype":"task_notification","task_id":"a8","tool_use_id":"toolu_A8","status":"completed"}`,
		`{"type":"system","subtype":"background_tasks_changed","tasks":[{"task_id":"b1","task_type":"local_bash","description":"job 1"},{"task_id":"b2","task_type":"local_bash","description":"job 2"}],"waiting_task_ids":["a7","a8"]}`,
	)
	m := Msg{}
	s.row(m, "claude")
	same(t, "both helpers count", s.jobs.helperCount(), 2)
	same(t, "both waiting", m["waitingHelpers"], []string{"toolu_A7", "toolu_A8"})
	same(t, "both shells", m["shells"], 2)
	subs := m["subagentShells"].([]Msg)
	same(t, "two subagentShells", len(subs), 2)
	same(t, "parents", []any{subs[0]["parent"], subs[1]["parent"]}, []any{"Helper 1", "Helper 2"})

	// First job and helper finish; second stays waiting.
	feedAll(&s,
		`{"type":"system","subtype":"task_notification","task_id":"b1","status":"completed"}`,
		`{"type":"system","subtype":"background_tasks_changed","tasks":[{"task_id":"b2","task_type":"local_bash","description":"job 2"}],"waiting_task_ids":["a8"]}`,
		`{"type":"system","subtype":"task_notification","task_id":"a7","status":"completed"}`,
	)
	m = Msg{}
	s.row(m, "claude")
	same(t, "one helper left", s.jobs.helperCount(), 1)
	same(t, "only a8 waiting", m["waitingHelpers"], []string{"toolu_A8"})
	same(t, "one shell left", m["shells"], 1)
	same(t, "remaining shell", m["shellTools"], []string{"toolu_B2"})
}

func TestSubagentJobWhoseHelperIsGone(t *testing.T) {
	var s streamState
	feedAll(&s,
		`{"type":"system","subtype":"task_started","task_id":"a7","tool_use_id":"toolu_A7","description":"Vanished","task_type":"local_agent"}`,
		`{"type":"system","subtype":"task_started","task_id":"b1","owned_by_subagent":true,"tool_use_id":"toolu_B1","description":"orphan.sh","is_backgrounded":true,"parent_task_id":"a7","task_type":"local_bash"}`,
		`{"type":"system","subtype":"task_notification","task_id":"a7","tool_use_id":"toolu_A7","status":"failed"}`,
		`{"type":"system","subtype":"background_tasks_changed","tasks":[{"task_id":"b1","task_type":"local_bash","description":"orphan.sh"}],"waiting_task_ids":[]}`,
	)
	m := Msg{}
	s.row(m, "claude")
	same(t, "failed helper not counted", s.jobs.helperCount(), 0)
	same(t, "not waiting", m["waitingHelpers"], nil)
	same(t, "orphan job still tracked", m["shells"], 1)
	subs := m["subagentShells"].([]Msg)
	same(t, "orphan parent name kept", subs[0]["parent"], "Vanished")

	// Also a job whose parent task was never seen in the stream.
	var s2 streamState
	feedAll(&s2,
		`{"type":"system","subtype":"task_started","task_id":"b9","owned_by_subagent":true,"tool_use_id":"toolu_B9","description":"solo.sh","is_backgrounded":true,"parent_task_id":"unknown","task_type":"local_bash"}`,
	)
	m2 := Msg{}
	s2.row(m2, "claude")
	same(t, "solo shell tracked", m2["shells"], 1)
	subs2 := m2["subagentShells"].([]Msg)
	same(t, "solo desc", subs2[0]["desc"], "solo.sh")
	same(t, "solo parent absent", subs2[0]["parent"], nil)
}

func TestSubagentWaitingLostSubagentsAndRestart(t *testing.T) {
	// background_tasks_changed is kept for replay across mttyd restarts (neededLater).
	var s streamState
	line := []byte(`{"type":"system","subtype":"background_tasks_changed","tasks":[{"task_id":"b1","task_type":"local_bash","description":"x"}],"waiting_task_ids":["a7"]}`)
	same(t, "neededLater keeps background_tasks_changed", s.neededLater(line), true)

	// Reopened chat starts with a fresh streamState: nothing hangs as waiting.
	var fresh streamState
	m := Msg{}
	fresh.row(m, "claude")
	same(t, "fresh has no waiting", m["waitingHelpers"], nil)
	same(t, "fresh has no subagentShells", m["subagentShells"], nil)
	same(t, "fresh helperCount 0", fresh.jobs.helperCount(), 0)

	// lostSubagents includes a waiting helper when the chat opened at its end.
	h := coreHub(t)
	fixAgent(t, h, "w", "claude", `exec sleep 60`, true)
	ps := h.pty.get("w")
	ps.stream.feed([]byte(`{"type":"system","subtype":"task_started","task_id":"a7","tool_use_id":"toolu_AGENT","description":"Run chain","task_type":"local_agent"}`), time.Now())
	ps.stream.feed([]byte(`{"type":"system","subtype":"task_started","task_id":"b1","owned_by_subagent":true,"tool_use_id":"toolu_X","description":"bash final.sh","is_backgrounded":true,"parent_task_id":"a7","task_type":"local_bash"}`), time.Now())
	ps.stream.feed([]byte(`{"type":"system","subtype":"task_notification","task_id":"a7","tool_use_id":"toolu_AGENT","status":"completed"}`), time.Now())
	same(t, "helpersOf counts waiting helper", h.helpersOf(ps), 1)
	st := &sessionTail{name: "w"}
	cards := h.chat.lostSubagents(st)
	same(t, "lostSubagents emits waiting helper card", len(cards), 2)
	same(t, "lostSubagents tool id", cards[0]["id"], "toolu_AGENT")
}
