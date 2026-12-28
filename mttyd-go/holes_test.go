package main

import (
	"bytes"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

// streamDump is all that a start took from the output of a program.
func streamDump(ps *ptySession) string {
	s := &ps.stream
	s.mu.Lock()
	defer s.mu.Unlock()
	return fmt.Sprintf("%v %v %+v %q %q %q %v %q %q %q %q %q %q %q %d %q %d %q %v %v %v %v %v %v %+v %v %v %v %v %v %v", s.busy, s.turnSeen, s.asks, s.model, s.mode, s.effort,
		s.efforts, s.modeAsked, s.modeWas, s.live, s.think, s.toolID, s.toolText, s.reply, s.replyAt, s.auth, s.errAt, s.err, s.errs, s.running, s.lastAt, s.lastUsage, s.windows, s.limits, s.jobs,
		s.cost, s.steps, s.pausing, s.paused, s.cmds, s.commands)
}

// holesLoad reads an output as a new mttyd does.
func holesLoad(t *testing.T, h *Hub, path string) *ptySession {
	t.Helper()
	f, err := os.OpenFile(path, os.O_RDWR, 0)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = f.Close() })
	if err := seekToEnd(f, true); err != nil {
		t.Fatal(err)
	}
	ps := newPTYSession(&SessionInfo{Name: "x", Window: "claude"}, nil)
	ps.holes.f = f
	h.pty.readOldHead(ps, f)
	h.pty.readHeadless(ps, f, true)
	ps.oldAt = time.Time{}
	return ps
}

func holesDisk(t *testing.T, path string) int64 {
	t.Helper()
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	return fi.Sys().(*syscall.Stat_t).Blocks * 512
}

func holesDelta(text string) string {
	return `{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"` + text + `"}}}` + "\n"
}

// holesTurn is a turn of about 170 KB. Claude Code writes the type of a result behind other keys.
func holesTurn(i int) string {
	return fmt.Sprintf(`{"type":"command_lifecycle","command_uuid":"u%d","state":"completed"}`, i) + "\n" +
		`{"type":"stream_event","event":{"type":"message_start"}}` + "\n" + strings.Repeat(holesDelta(strings.Repeat("d", 900)), 100) +
		`{"type":"assistant","message":{"content":[{"type":"text","text":"reply"}]}}` + "\n" +
		`{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t","content":"` + strings.Repeat("r", 60000) + `"}]}}` + "\n" +
		fmt.Sprintf(`{"duration_api_ms":1,"type":"result","is_error":false,"result":"reply","total_cost_usd":%d}`, i) + "\n"
}

func TestHolesChangeNothingAtAnyStep(t *testing.T) {
	h := chatHub(t)
	head := `{"type":"system","subtype":"init","model":"m1","permissionMode":"plan","slash_commands":["a"]}` + "\n" +
		`{"type":"system","subtype":"task_started","task_id":"b1","tool_use_id":"tb","task_type":"local_bash","is_backgrounded":true}` + "\n" +
		`{"type":"user","tool_use_result":{"id":"c1","humanSchedule":"daily","recurring":true},"message":{"content":[{"type":"tool_result","tool_use_id":"tc"}]}}` + "\n" +
		`{"type":"user","tool_use_result":{"id":"c2","humanSchedule":"daily","recurring":true},"message":{"content":[{"type":"tool_result","tool_use_id":"td"}]}}` + "\n" + holesTurn(1) +
		`{"type":"assistant","message":{"content":[{"type":"tool_use","id":"te","name":"CronDelete","input":{"id":"c2"}}]}}` + "\n" + holesTurn(2) +
		// An answered request, and one of a background agent that waits.
		`{"type":"control_request","request_id":"q1","request":{"subtype":"can_use_tool","agent_id":"g","tool_use_id":"t9"}}` + "\n" +
		`{"type":"control_request","request_id":"q2","request":{"subtype":"can_use_tool","agent_id":"g","tool_use_id":"t8"}}` + "\n" + holesDelta(strings.Repeat("x", 9000)) +
		`{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t9","content":"` + strings.Repeat("y", 9000) + `"}]}}` + "\n" +
		`{"type":"command_lifecycle","command_uuid":"wait","state":"queued"}` + "\n" +
		holesTurn(3) + holesTurn(4) + holesTurn(5) + holesTurn(6)
	// A bridge: its assistant line has no text.
	bridge := `{"type":"stream_event","event":{"type":"message_start"}}` + "\n" + strings.Repeat(holesDelta("part "), 5000) + `{"type":"assistant","message":{"content":[{"type":"text","text":""}]}}` + "\n"
	for name, tail := range map[string]string{
		"idle":              "",
		"in a turn":         `{"type":"stream_event","event":{"type":"message_start"}}` + "\n" + holesDelta("half"),
		"a long turn":       strings.TrimSuffix(holesTurn(7), "\n") + "\n" + strings.Repeat(holesDelta(strings.Repeat("d", 900)), 400),
		"half a line":       `{"type":"stream_ev`,
		"a bridge":          bridge + `{"type":"result","is_error":false}` + "\n",
		"a bridge, limited": `{"type":"stream_event","event":{"type":"message_start"}}` + "\n" + holesDelta("⚠ You hit your limit · resets 6pm") + `{"type":"result","is_error":false}` + "\n",
	} {
		t.Run(name, func(t *testing.T) {
			path, all := filepath.Join(t.TempDir(), "x.stream"), head+tail
			writeText(t, path, all)
			at := time.Now().Add(-time.Hour).Truncate(time.Second)
			load := func() *ptySession {
				if err := os.Chtimes(path, at, at); err != nil {
					t.Fatal(err)
				}
				return holesLoad(t, h, path)
			}
			ps := load()
			want, before := streamDump(ps), holesDisk(t, path)
			for _, x := range []string{`"m1"`, "tb", "wait:queued", "u1:completed", "q2", "c1"} {
				if !strings.Contains(want, x) {
					t.Errorf("no %s in %s", x, want)
				}
			}
			if strings.Contains(want, "c2") || strings.Contains(want, "q1") {
				t.Errorf("a job or a request that ended: %s", want)
			}
			limit := min(ps.holes.turnEnd, int64(len(all))-ptyBufCap)
			steps := 0
			for end := int64(5000); ; end += 30011 { // each step is a stop of mttyd; the next one has only the file
				end = min(end, limit)
				if err := ps.holes.free(end); err != nil {
					t.Skipf("no holes here: %v", err)
				}
				ps = load()
				if got := streamDump(ps); got != want {
					t.Fatalf("after %d\n%s\nwant\n%s", end, got, want)
				}
				if steps++; end == limit {
					break
				}
			}
			b, _ := os.ReadFile(path)
			if len(b) != len(all) || string(b[limit:]) != all[limit:] {
				t.Error("the end of the output changed")
			}
			if now := holesDisk(t, path); steps < 10 || now > before-limit/2 { // the user lines while a request waits stay
				t.Errorf("%d bytes, %d before, %d could go", now, before, limit)
			}
			// The program goes on.
			f, _ := os.OpenFile(path, os.O_WRONLY|os.O_APPEND, 0)
			_, _ = f.WriteString("\n" + holesTurn(8))
			_ = f.Close()
			if got := load(); got.stream.busy || got.stream.reply != "reply" || got.stream.model != "m1" {
				t.Errorf("after a new turn: %s", streamDump(got))
			}
		})
	}
}

func TestHolesNotPossible(t *testing.T) {
	path := filepath.Join(t.TempDir(), "x")
	writeText(t, path, strings.Repeat("x", 20000))
	f, _ := os.Open(path) // read only: no hole
	defer f.Close()
	h := streamHoles{f: f}
	h.note(20000, false, false)
	if h.free(20000) == nil || h.f != nil || h.runs != nil || h.free(20000) != nil {
		t.Errorf("%+v", h)
	}
}

// The program writes with its own offset all the time, mttyd restarts, and each message goes in once.
func TestHolesUnderARunningProgram(t *testing.T) {
	h, restart := hostHub(t)
	turn := filepath.Join(h.home, "turn")
	writeText(t, turn, strings.TrimSuffix(holesTurn(1)+holesTurn(2), "\n")+"\n")
	got := filepath.Join(h.home, "got")
	fixAgent(t, h, "big", "claude", `echo '{"type":"system","subtype":"init","model":"m1"}'; n=0
while read -r line; do echo x >> `+got+`; cat `+turn+`; n=$((n+1)); echo '{"type":"system","subtype":"status","model":"m'$n'"}'; done`, true)
	file := h.sessionByName("big").StatusFile + ".stream"
	model := func() string {
		ps := h.pty.get("big")
		if ps == nil || ps.stream.replays.Load() {
			return ""
		}
		ps.stream.mu.Lock()
		defer ps.stream.mu.Unlock()
		return ps.stream.model
	}
	const turns = 8
	for i := 1; i <= turns; i++ {
		if !h.pty.get("big").enqueueInput([]byte("go\n")) {
			t.Fatal("the message did not go in")
		}
		if i%3 == 0 { // in the middle of the output
			h = restart()
		}
		coreWait(t, fmt.Sprintf("turn %d", i), func() bool { return model() == fmt.Sprintf("m%d", i) })
	}
	b, _ := os.ReadFile(got)
	same(t, "messages", strings.Count(string(b), "x"), turns)
	fi, _ := os.Stat(file)
	if fi.Size() < turns*300_000 {
		t.Fatalf("size %d", fi.Size())
	}
	if disk := holesDisk(t, file); disk > fi.Size()/2 {
		t.Errorf("%d of %d bytes on the disk", disk, fi.Size())
	}
	b, _ = os.ReadFile(file)
	same(t, "results", bytes.Count(b, []byte(`"type":"result"`)), 2*turns)

	h.pty.Kill("big") // a chat that ends gives all back
	coreWait(t, "the empty file", func() bool { fi, err := os.Stat(file); return err == nil && fi.Size() == 0 })
}
