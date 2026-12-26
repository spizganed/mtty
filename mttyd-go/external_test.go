package main

import (
	"fmt"
	"maps"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

type outsideProc struct {
	t            *testing.T
	proc, config string
}

func (f outsideProc) add(pid, ppid, sid int, args ...string) {
	d := filepath.Join(f.proc, strconv.Itoa(pid))
	writeText(f.t, filepath.Join(d, "stat"), fmt.Sprintf("%d (%s ) x) S %d 0 %d%s %d 0 0\n", pid, args[0], ppid, sid, strings.Repeat(" 0", 15), 1000+pid))
	writeText(f.t, filepath.Join(d, "cmdline"), strings.Join(args, "\x00")+"\x00")
}

func (f outsideProc) registry(pid int, id string, start int) {
	chatWrite(f.t, filepath.Join(f.config, "sessions", strconv.Itoa(pid)+".json"), Msg{"pid": pid, "sessionId": id, "procStart": strconv.Itoa(start), "startedAt": 5000 + pid})
}

func pidSet(l ...int) map[int]bool {
	m := map[int]bool{}
	for _, p := range l {
		m[p] = true
	}
	return m
}

func TestOutsideChats(t *testing.T) {
	f := outsideProc{t, t.TempDir(), t.TempDir()}
	f.add(100, 1, 100, "/opt/ptyhost")
	f.add(200, 100, 200, "/bin/sh", "-c", "claude; exec fish") // an agent window
	f.add(201, 200, 200, "claude", "--resume", "own-chat-0001")
	f.add(300, 201, 200, "/bin/bash", "-c", "claude -p job")
	f.add(301, 300, 200, "claude", "-p", "job") // a job that the agent of mtty started
	f.add(400, 1, 400, "claude", "--resume", "other-term-0001")
	f.add(399, 400, 400, "claude", "--resume", "other-term-0001") // its child before the exec
	f.add(410, 1, 410, "vim", "-s", "other-term-0002")            // no agent
	f.add(120, 100, 120, "fish")                                  // a shell window
	f.add(130, 120, 130, "node", "--x", "/usr/bin/codex", "resume", "-m", "gpt", "01a1d204-5dd2-7c63-855a-6a324945fb07")
	f.add(601, 1, 600, "claude", "--resume", "closed-0001") // its session was just closed
	f.registry(201, "own-chat-0001", 1201)
	f.registry(301, "job-chat-0001", 1301)
	f.registry(500, "gone-chat-0001", 1500)  // the process ended
	f.registry(400, "reused-pid-0001", 9999) // another process has the pid now
	found := outsideChats(f.proc, []string{f.config}, procOwners{pidSet(200), pidSet(120), pidSet(600)})
	same(t, "chats", slices.Sorted(maps.Keys(found)), []string{"01a1d204-5dd2-7c63-855a-6a324945fb07", "job-chat-0001", "other-term-0001"})
	same(t, "the process", found["job-chat-0001"], outsideChat{301, "1301", 5301})
	same(t, "the parent, not its child", found["other-term-0001"].pid, 400)
}

func TestOutsideArgs(t *testing.T) {
	const uuid = "0b9aceee-a4ad-4d1b-b139-61137e0ca0a6"
	for line, want := range map[string][]string{
		"claude --resume " + uuid + " --model x": {uuid}, "claude -p hi --session-id aaaaaaaa-1111": {"aaaaaaaa-1111"},
		"codex resume -m gpt " + uuid: {uuid}, "codex resume " + uuid: {uuid}, "opencode --session ses_abcdefgh12": {"ses_abcdefgh12"},
		"hermes chat -r local-3f9a1fab": {"local-3f9a1fab"}, "claude --resume=abcdefgh-12": {"abcdefgh-12"}, "ls -r x": nil,
	} {
		same(t, line, chatsInArgs(strings.Fields(line)), want)
	}
}

// outsideAgent starts a process that looks like `claude --resume id` and is no child of mtty.
func outsideAgent(t *testing.T, id string) int {
	t.Helper()
	file := filepath.Join(t.TempDir(), "pid")
	script := `setsid bash -c 'echo $$ > ` + file + `; exec -a claude sh -c "sleep 60; :" --resume ` + id + `' >/dev/null 2>&1 </dev/null &`
	if err := exec.Command("sh", "-c", script).Run(); err != nil {
		t.Skip(err)
	}
	pid := 0
	coreWait(t, "the outside agent", func() bool {
		b, _ := os.ReadFile(file)
		pid, _ = strconv.Atoi(strings.TrimSpace(string(b)))
		cmd, _ := os.ReadFile(fmt.Sprintf("/proc/%d/cmdline", pid))
		return pid > 1 && strings.HasPrefix(string(cmd), "claude\x00")
	})
	t.Cleanup(func() { _ = syscall.Kill(-pid, syscall.SIGKILL) })
	return pid
}

func TestOutsideChatIsFollowedThenTakenOver(t *testing.T) {
	h := chatHub(t)
	t.Cleanup(func() { h.pty.Shutdown(2 * time.Second) })
	args, got := filepath.Join(h.home, "args"), filepath.Join(h.home, "got")
	bin := filepath.Join(h.home, ".local/bin/claude")
	writeText(t, bin, "#!/bin/sh\necho \"$@\" >> "+args+"\nexec cat >> "+got+"\n")
	_ = os.Chmod(bin, 0o755)
	id := "chat-" + newUUID()
	file := h.transcriptPath("claude", h.home, id)
	chatWrite(t, file, chatUser("1", "from outside"))
	pid := outsideAgent(t, id)
	want := Msg{"name": "s", "cwd": h.home, "harness": "claude", "headless": true, "resume": id, "effort": "low", "mode": "plan"}
	name, err := h.newSession(want)
	if err != nil {
		t.Fatal(err)
	}
	row := limitRow(h, name)
	same(t, "the row", []any{mapOf(map[string]any(row["external"].(Msg)))["pid"], row["ready"], row["headless"], row["chat"]}, []any{pid, false, true, id})
	l := chatDial(t, h)
	same(t, "its chat", wireTexts(l.ask(Msg{"t": "follow", "session": name}, "chat")), "from outside")
	chatWrite(t, file, chatUser("2", "more"))
	l.wait("the live chat", func(m Msg) bool { return m["t"] == "chat" && wireTexts(m) == "more" })
	hist := h.buildHistory(historyMax)
	same(t, "history", hist[0]["external"].(Msg)["pid"], pid)

	refused := l.ask(Msg{"t": "send", "session": name, "text": "me too", "cid": "c1"}, "send-failed")
	same(t, "refused", refused["error"], fmt.Sprintf("This chat runs outside mtty (process %d). It stays read only until that process ends.", pid))
	h.chat.StopTurn(name)
	h.Dispatch(&Client{}, Msg{"t": "effort", "session": name, "level": "high"})
	if _, err := os.Stat(args); err == nil {
		t.Fatal("a second claude started")
	}
	if syscall.Kill(pid, 0) != nil {
		t.Fatal("mtty ended the outside agent")
	}
	if err := h.switchAccount(name, "claude"); err != nil {
		t.Error(err)
	}

	_ = syscall.Kill(-pid, syscall.SIGKILL)
	l.wait("the end of the other program", func(m Msg) bool {
		rows := listOf(m["list"])
		return m["t"] == "sessions" && len(rows) == 1 && mapOf(rows[0])["external"] == nil && mapOf(rows[0])["ready"] == true
	})
	// Two messages at once start one claude.
	done := make(chan string, 2)
	for _, text := range []string{"one", "two"} {
		go func() { done <- h.sendMessage(name, Msg{"text": text}) }()
	}
	same(t, "sent", []string{<-done, <-done}, []string{"", ""})
	coreWait(t, "both messages", func() bool {
		b, _ := os.ReadFile(got)
		return strings.Contains(string(b), `"one"`) && strings.Contains(string(b), `"two"`)
	})
	a := strings.Split(strings.TrimSpace(readText(t, args)), "\n")
	if len(a) != 1 || !strings.Contains(a[0], "--resume "+id) || !strings.Contains(a[0], "--permission-mode plan") || !strings.Contains(a[0], "--effort low") {
		t.Errorf("claude: %q", a)
	}
}

func TestOutsideReusedPid(t *testing.T) {
	h := chatHub(t)
	s := &SessionInfo{Name: "s", Window: "claude", StatusFile: filepath.Join(h.cacheDir, "status", "s.claude.json")}
	for start, alive := range map[string]bool{procFields("/proc", os.Getpid())[19]: true, "5": false, "": false} {
		chatWrite(t, s.StatusFile+".external", Msg{"pid": os.Getpid(), "procStart": start, "id": "x"})
		same(t, "start "+start, h.outsideMark(s).runs(h), alive)
		_ = os.Remove(s.StatusFile + ".external")
	}
}

func TestOutsideCodexRollout(t *testing.T) {
	h := chatHub(t)
	id := "11111111-2222-3333-4444-555555555555"
	file := filepath.Join(h.home, ".codex/sessions/2026/01/02/rollout-x-"+id+".jsonl")
	chatWrite(t, file, Msg{"type": "response_item", "payload": Msg{"type": "message", "role": "user", "content": []any{Msg{"type": "input_text", "text": "hi codex"}}}})
	if x := h.outsideOf("codex", "/w", id); x == nil || x.pid != 0 {
		t.Errorf("a rollout that grows: %v", x)
	}
	s := SessionInfo{Name: "s", Window: "codex", JSONLFile: h.transcriptPath("codex", "/w", id), StatusFile: filepath.Join(h.cacheDir, "status", "s.codex.json")}
	chatWrite(t, s.StatusFile+".external", Msg{"pid": 0, "id": id})
	same(t, "it shows its own file", h.chat.transcripts(s), []string{file})
	st := &sessionTail{}
	st.setFiles([]string{file})
	items, _ := readNewChatItems(st)
	same(t, "items", chatTexts(items), "hi codex")
	h.chat.outside.closed(id, 0)
	same(t, "a chat that mtty just closed", h.outsideOf("codex", "/w", id) == nil, true)
}
