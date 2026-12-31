package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"unicode/utf8"
)

// toolHub is a mttyd with its socket and an app that answers each call with its command and text.
func toolHub(t *testing.T) (*Hub, *coreLink) {
	cliHome(t)
	h := coreHub(t)
	ln, err := net.Listen("unix", filepath.Join(h.configDir, "mttyd.sock"))
	if err != nil {
		t.Skip(err) // the path of a socket has 107 bytes at most
	}
	unix := &http.Server{Handler: h.routes()}
	go func() { _ = unix.Serve(ln) }()
	t.Cleanup(func() { _ = unix.Close() })
	app := coreDial(t, h, coreServer(t, h))
	coreWait(t, "the link", func() bool { return len(h.phoneClients(nil)) == 1 })
	return h, app
}

func (l *coreLink) echo() {
	for {
		var m Msg
		if l.ReadJSON(&m) != nil {
			return
		}
		switch m["t"] {
		case "api":
			_ = l.WriteJSON(Msg{"t": "api", "req": m["req"], "ok": true, "text": m.Str("cmd") + "|" + m.Str("text") + "|" + m.Str("session")})
		case "svc":
			_ = l.WriteJSON(Msg{"t": "svc", "req": m["req"], "ok": true, "state": m.Str("cmd") + "ed"})
		}
	}
}

func TestToolCalls(t *testing.T) {
	h, app := toolHub(t)
	go app.echo()
	writeFile(t, filepath.Join(os.Getenv("MTTYD_DIR"), "help/phone.md"), "# phone: x\nBody", 0o600)
	call := func(name, args string) string {
		t.Helper()
		var a Msg
		if err := json.Unmarshal([]byte(args), &a); err != nil {
			t.Fatal(err)
		}
		r := h.callTool(context.Background(), name, "s1", a)
		if r == nil {
			return "none"
		}
		return ssJStr(r["text"]) + ssJStr(r["error"])
	}
	for _, c := range [][3]string{
		{"notify", `{"title":"a\nb","text":"t"}`, "notify|a b\nt|s1"},
		{"ask_user", `{"question":"ok?","options":["a","b","c","d"]}`, `dialog|{"kind":"confirm","options":["a","b","c"],"question":"ok?"}|s1`},
		{"clipboard", `{}`, "clipboard-get||s1"}, {"clipboard", `{"text":"x"}`, "clipboard-set|x|s1"},
		{"device", `{"what":"network"}`, "network||s1"}, {"device", `{"what":"rm"}`, "what is battery, network or location"},
		{"open", `{"url":"https://x"}`, "open|https://x|s1"}, {"open", `{"path":"/a"}`, "share|/a|s1"}, {"open", `{"path":"a"}`, "path must be absolute"},
		{"open", `{"text":"t"}`, "share-text|t|s1"}, {"open", `{}`, "Give url, path or text"}, {"speak", `{"text":"hi"}`, "speak|hi|s1"},
		{"help", `{"topic":"phone"}`, "# phone: x\nBody"}, {"help", `{"topic":"../x"}`, `no topic "../x". Topics: phone`},
		{"delegate", `{"action":"status"}`, "No delegates."}, {"delegate", `{"action":"start","agent":"--help","prompt":"x"}`, "agent is one of " + strings.Join(dlgHarnesses, ", ")},
		{"delegate", `{"agent":"codex"}`, "Give the prompt"}, {"delegate", `{"action":"result","id":"../x"}`, "Delegate not found: ../x"},
		{"delegate", `{"action":"stop"}`, "action is start, status, result, wait or accounts"},
		{"plan", `{"steps":[{"content":"a","status":"pending"}]}`, "Shown"}, {"plan", `{}`, "Give steps: a list of {content, status}"},
		{"service", `{"action":"start","id":"-x"}`, "Give the id of a service (action list names them)"}, {"service", `{"action":"rm"}`, "action is list, status, start, stop, restart or logs"},
		{"app", `{}`, "Give the steps, one per line"},
		// the names of the older server
		{"clipboard_get", `{}`, "clipboard-get||s1"}, {"clipboard_set", `{"text":"x"}`, "clipboard-set|x|s1"}, {"battery", `{}`, "battery||s1"}, {"toast", `{"text":"x"}`, "toast|x|s1"},
		{"share", `{"path":"/a"}`, "share|/a|s1"}, {"delegate_status", `{}`, "No delegates."}, {"delegate_wait", `{"id":"no"}`, "Delegate not found: no"}, {"delegate_result", `{}`, "Missing delegate id"},
		{"rm", `{}`, "none"},
	} {
		same(t, c[0]+c[1], call(c[0], c[1]), c[2])
	}
	// The commands behind service and app run as the chat: this binary is mttyd then.
	t.Setenv("MTTY_CLI_TEST", "1")
	same(t, "service", call("service", `{"action":"restart","id":"web"}`), "web: restarted\n")
	home := os.Getenv("HOME")
	writeFile(t, filepath.Join(home, ".config/agentADB/limits.json"), `{"screen":"hidden","apps":"project"}`, 0o600)
	has(t, "a bad step runs nothing", call("app", `{"steps":"tap \"a\"\nreboot"}`), "no app is set")
	has(t, "the limits of the user hold", call("app", `{"steps":"use com.bank.app\ntap \"Pay\""}`), "com.bank.app is not an app of this project")
	has(t, "the exit code", call("app", `{"steps":"use com.bank.app"}`), "exit status 13")
	has(t, "help of pp", call("app", `{"steps":"pp help tap"}`), "tap \"label\"")
}

func TestToolSwitches(t *testing.T) {
	h, app := toolHub(t)
	names := func() string {
		var l []string
		for _, x := range toolList(toolsOff(h.configDir)) {
			l = append(l, x.Str("name"))
		}
		return strings.Join(l, " ")
	}
	same(t, "all", names(), "help notify ask_user clipboard device open speak delegate plan app key ask_secret service")
	all, _ := json.Marshal(Msg{"tools": toolList(map[string]bool{planGroup: true})})
	if len(all) >= 4600 {
		t.Errorf("tools/list has %d bytes", len(all))
	}

	stream, err := mcpHTTP(t.Context(), http.MethodGet, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer stream.Body.Close()
	lines := bufio.NewScanner(stream.Body)
	lines.Scan()
	set := func(id string, on bool) Msg {
		app.send(Msg{"t": "agent-tools-set", "id": id, "on": on})
		m, _ := app.until("agent-tools")
		return m
	}
	m := set("apps", false)
	for lines.Scan() && !strings.HasPrefix(lines.Text(), "data:") {
	}
	has(t, "the running chats", lines.Text(), "notifications/tools/list_changed")
	if s := m.Str("prompt"); strings.Contains(s, "Android apps") || !strings.Contains(s, "delegate") || m.Int("promptChars") != utf8.RuneCountInString(s) {
		t.Errorf("%v", m)
	}
	set("location", false)
	set("agents", false)
	same(t, "some", names(), "help notify ask_user clipboard device open speak plan key ask_secret service")
	same(t, "file", readText(t, agentToolsFile(h.configDir)), `{"off":["location","agents","apps"]}`)
	for _, c := range [][2]string{{"app", "x"}, {"location", ""}, {"delegate", ""}, {"delegate_status", ""}} {
		same(t, c[0], h.callTool(t.Context(), c[0], "", Msg{"steps": "x"}), toolFail(toolOffText))
	}
	if n := envNotes(h.noteFacts(), "claude", viewChat); strings.Contains(n, "delegate") || strings.Contains(n, "location") || !strings.Contains(n, "claude -p") {
		t.Error(n)
	}
	has(t, "the notes of the other agents", readText(t, filepath.Join(h.apPiDir(), "AGENTS.md")), "mtty can notify and ask the user")

	// The commands: refused for an agent, not without a chat.
	t.Setenv("MTTY_SESSION", "s1")
	for _, args := range [][]string{{"mtty-delegate", "list"}, {"pp", "help"}, {"mtty-api", "location"}} {
		t.Setenv("MTTY_AGENT", "claude")
		code, _, errOut := capture(t, "", func() int { _, c := runCLI(args); return c })
		same(t, strings.Join(args, " "), []any{code, errOut}, []any{13, toolOffText + "\n"})
	}
	t.Setenv("MTTY_AGENT", "")
	code, _, _ := capture(t, "", func() int { _, c := runCLI([]string{"pp", "help"}); return c })
	same(t, "the user", code, 0)

	set("agents", true)
	same(t, "on again", names(), "help notify ask_user clipboard device open speak delegate plan key ask_secret service")

	// Subagents in Delegates: default off, stands right after agents, toggles cleanly, fails closed on corrupt file.
	same(t, "delegate-subagents default off", delegateSubagentsOn(h.configDir), false)
	m = set(delegateSubagentsGroup, true)
	same(t, "delegate-subagents on", delegateSubagentsOn(h.configDir), true)
	groups, _ := m["groups"].([]any)
	foundAfterAgents := false
	for i := 0; i+1 < len(groups); i++ {
		if mapOf(groups[i])["id"] == "agents" && mapOf(groups[i+1])["id"] == delegateSubagentsGroup {
			foundAfterAgents = mapOf(groups[i+1])["on"] == true
		}
	}
	same(t, "delegate-subagents right after agents", foundAfterAgents, true)
	set(delegateSubagentsGroup, false)
	same(t, "delegate-subagents off again", delegateSubagentsOn(h.configDir), false)

	// stdioMCP blocks delegate start when MTTY_NO_SUBAGENTS=1.
	t.Setenv(dlgNoSubagentsEnv, "1")
	listRes := stdioMCP([]byte(`{"jsonrpc":"2.0","id":1,"method":"tools/list"}`))
	if strings.Contains(ssJStr(listRes), `"name":"delegate"`) {
		t.Errorf("stdioMCP should hide delegate when MTTY_NO_SUBAGENTS=1: %v", listRes)
	}
	callRes := stdioMCP([]byte(`{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"delegate","arguments":{"action":"start","agent":"codex","prompt":"hi"}}}`))
	has(t, "stdioMCP denies delegate start", ssJStr(callRes), dlgNoSubagentsText)
	t.Setenv(dlgNoSubagentsEnv, "")

	writeFile(t, agentToolsFile(h.configDir), "{", 0o600)
	same(t, "a broken file opens nothing", names(), "help plan")
	same(t, "a broken file keeps delegate-subagents off", delegateSubagentsOn(h.configDir), false)
	app.send(Msg{"t": "agent-tools-set", "id": "nope", "on": true})
	if m, _ := app.until("error"); !strings.Contains(m.Str("error"), "nope") {
		t.Error(m)
	}
}

func TestToolsFirstStart(t *testing.T) {
	h := chatHub(t)
	h.writeAgentNotes()
	same(t, "a new user", toolsOff(h.configDir), map[string]bool{"location": true})
	_ = os.Remove(agentToolsFile(h.configDir))
	h.writeAgentNotes()
	same(t, "an older install", toolsOff(h.configDir), map[string]bool{})
}

func TestStdioMCPCalls(t *testing.T) {
	_, app := toolHub(t)
	go app.echo()
	t.Setenv("MTTY_SESSION", "s9")
	var out bytes.Buffer
	in := `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"opencode"}}}` + "\n" +
		`{"jsonrpc":"2.0","id":9007199254740993,"method":"tools/call","params":{"name":"clipboard","arguments":{"text":"<x>"}}}`
	runAPIMCP(strings.NewReader(in), &out)
	same(t, "the agent", mcpAgent("s9"), "OpenCode")
	has(t, "the id", out.String(), `"id":9007199254740993`)
	has(t, "the call", out.String(), `clipboard-set|`)
}

func TestPiMCPFile(t *testing.T) {
	h := chatHub(t)
	pi, omp := filepath.Join(h.apPiDir(), "mcp.json"), filepath.Join(h.apOmpDir(), "mcp.json")
	writeFile(t, pi, `{"big":12345678901234567890,"mcpServers":{"own":{"command":"x"},"mtty":{"url":"old","enabled":false}}}`, 0o644)
	writeFile(t, omp, `{"mcpServers": // mine`, 0o644)
	h.writePiMCP()
	var v struct {
		Big        json.Number
		McpServers map[string]Msg
	}
	if err := json.Unmarshal([]byte(readText(t, pi)), &v); err != nil {
		t.Fatal(err)
	}
	m := v.McpServers["mtty"]
	same(t, "merged", []any{v.Big.String(), v.McpServers["own"].Str("command"), m["enabled"], mapOf(m["headers"])["X-Mtty-Session"], mapOf(m["headers"])["X-Mtty-Token"]},
		[]any{"12345678901234567890", "x", false, "${MTTY_SESSION}", h.mcpToken})
	st, _ := os.Stat(pi)
	same(t, "mode", st.Mode().Perm(), os.FileMode(0o600))
	same(t, "a file that does not parse stays", readText(t, omp), `{"mcpServers": // mine`)
	_ = os.Remove(omp)
	h.writePiMCP()
	has(t, "a new file", readText(t, omp), `"type": "http"`)
	_ = os.WriteFile(pi, []byte(`{"mcpServers":{"mtty":{"command":"mine"}}}`), 0o600)
	h.writePiMCP()
	same(t, "a server of the user", readText(t, pi), `{"mcpServers":{"mtty":{"command":"mine"}}}`)
}

func TestNotesAreShort(t *testing.T) {
	f := noteFacts{distro: "Ubuntu 26.04 LTS", iconOffer: true, reactions: true}
	for _, kind := range []string{"claude", "pi"} {
		if n := utf8.RuneCountInString(envNotes(f, kind, viewChat)); n >= 1600 {
			t.Errorf("%s: %d characters", kind, n)
		}
	}
	has(t, "the guide has the list of the code", readText(t, "../mttyd/help/icons.md"), strings.Join(projectIconFiles, ", "))
	if os.Getenv("SHOW") != "" {
		b, _ := encodeJSON(Msg{"tools": toolList(nil)})
		n := envNotes(f, "claude", viewChat)
		t.Logf("\n%s\n%d characters, antigravity %d; tools/list %d bytes", n, utf8.RuneCountInString(n), utf8.RuneCountInString(envNotes(f, "antigravity", viewChat)), len(b))
	}
}
