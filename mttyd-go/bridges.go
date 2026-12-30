package main

import (
	"bytes"
	"cmp"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"maps"
	"net/url"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"reflect"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

type acpPreset struct {
	Key      string
	Name     string
	Slug     string
	Program  string
	Args     []string
	Script   string
	NpmPkg   string
	NpmMain  string
	PathDirs []string
	EnvFiles []string
	Env      [][2]string
	Store    string
	// Steer: a message during a turn goes in at once. The other agents get it after the turn.
	Steer bool
	// PlanOption: the category of the config option that holds plan mode.
	PlanOption string
	SignIn     string
	// List: History asks the agent for its chats (acp_lists.go).
	List bool
}

var acpPresets = []acpPreset{
	{
		Key:      "antigravity",
		Name:     "Antigravity",
		Slug:     "agy",
		Program:  "agy",
		Args:     []string{"acp"},
		Script:   "agy.sh",
		EnvFiles: []string{"omp", "opencode"},
		Env:      [][2]string{{"MTTY_AGY_TRUST", "1"}},
		Store:    "bridge",
		Steer:    true,
	},
	{
		Key:      "hermes",
		Name:     "Hermes",
		Slug:     "hermes",
		Program:  "hermes",
		Args:     []string{"acp"},
		EnvFiles: []string{"omp", "opencode"},
		Store:    "hermes",
	},
	{
		Key:      "cursor",
		Name:     "Cursor",
		Slug:     "cursor",
		Program:  "cursor-agent",
		Args:     []string{"--trust", "acp"}, // it refuses a folder that it does not know; the user picked this one
		EnvFiles: []string{"omp", "opencode"},
		Store:    "bridge",
		List:     true,
	},
	{
		Key:      "grok",
		Name:     "Grok",
		Slug:     "grok",
		Program:  "grok",
		Args:     []string{"agent", "stdio"},
		EnvFiles: []string{"omp", "opencode"},
		Store:    "bridge",
		List:     true,
	},
	{
		Key:      "deepseek",
		Name:     "DeepSeek",
		Slug:     "deepseek",
		Program:  "dsh",
		Args:     []string{"--profile", "acp"},
		EnvFiles: []string{"omp", "opencode"},
		Env:      [][2]string{{"DSH_PERMISSION_MODE", "danger-full-access"}},
		Store:    "bridge",
		List:     true,
		SignIn:   "DeepSeek Harness has no key. Put DEEPSEEK_API_KEY in ~/.dsh/.env, or a provider in ~/.dsh/cordis.patch.yml.",
	},
	{
		Key:      "opencode",
		Name:     "OpenCode",
		Slug:     "opencode",
		Program:  "opencode",
		Args:     []string{"acp"},
		PathDirs: []string{"$HOME/.opencode/bin"},
		EnvFiles: []string{"opencode"},
		Store:    "opencode",
	},
	{
		Key:     "codex",
		Name:    "Codex",
		Slug:    "codex",
		Program: "codex-acp",
		NpmPkg:  "@agentclientprotocol/codex-acp",
		NpmMain: "dist/index.js",
		Env:     [][2]string{{"INITIAL_AGENT_MODE", "agent-full-access"}, {"CODEX_PATH", "$HOME/.local/bin/codex"}},
		Store:   "codex",

		PlanOption: "collaboration_mode",
	},
}

var acpSlashCmds = [][2]string{
	{"model", "Show or change the model"},
	{"new", "Start a new conversation"},
	{"status", "Show the model and the folder"},
	{"add-dir", "Let the agent use one more folder"},
	{"help", "Show the commands"},
}

var piSlashCmds = [][2]string{
	{"model", "Show or change the model"},
	{"new", "Start a new conversation"},
	{"compact", "Summarise the conversation to free context"},
	{"status", "Show the model and the session"},
	{"help", "Show the commands"},
}

var (
	// These say it for sure. reLoginMaybe does too, but not in a line about the network, a certificate or a proxy.
	reLoginSure  = regexp.MustCompile(`(?i)not (logged|signed) in|no api key|\b401\W{0,3}unauthori[sz]ed|\b(http|status|code|error)\W{0,4}(code\W{0,3})?401\b`)
	reLoginMaybe = regexp.MustCompile(`(?i)api key (is )?(missing|not (set|found)|required)|please (log|sign).?in|(log|sign).?in (is )?required|unauthori[sz]ed|\b401\b|no credentials|invalid (api )?key|` +
		`not authenticated|unauthenticated|authentication[ _](is )?(required|failed|failure|error|expired)|invalid authentication|(failed|unable|need|have|must) to (re-?)?authenticate|(not|cannot|please|re-?) ?(re-?)?authenticate\b`)
	reNetErr   = regexp.MustCompile(`(?i)certificate|x509|\b(tls|ssl)\b|handshake|proxy|time[d ]*.?out|deadline exceeded|ETIMEDOUT|ECONN|EHOSTUNREACH|ENETUNREACH|ENOTFOUND|EAI_AGAIN|network|no such host|resolve host|connection (refused|reset|closed|error)|fetch failed|socket hang up|offline|\b\d+ ?ms\b`)
	reSlashCmd = regexp.MustCompile(`^/([A-Za-z0-9_][A-Za-z0-9_:-]*)(?:\s+(?s:(.*)))?$`)
	reAuthErr  = regexp.MustCompile(`(?i)auth|sign.?in|log.?in|api key`)
	reSGR      = regexp.MustCompile(`\x1b\[[0-9;]*m`)
)

func acpPresetFor(kind string) acpPreset {
	for _, p := range acpPresets {
		if p.Key == kind {
			return p
		}
	}
	return acpPresets[0]
}

func acpSignInText(kind string) string {
	for _, p := range acpPresets {
		if p.Key == kind {
			if p.SignIn != "" {
				return p.SignIn
			}
			return p.Name + " is not signed in. Tap Sign In."
		}
	}
	return "The agent is not signed in. Tap Sign In."
}

// signedOut: the text of an error says that the login is missing or refused.
func signedOut(text string) bool {
	for line := range strings.Lines(text) {
		if reLoginSure.MatchString(line) || reLoginMaybe.MatchString(line) && !reNetErr.MatchString(line) {
			return true
		}
	}
	return false
}

func signInError(text, who string) string {
	if signedOut(text) {
		return who + " is not signed in. Tap Sign In.\n" + text
	}
	return text
}

func bridgeUUID() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%s-%s-%s-%s-%s",
		hex.EncodeToString(b[0:4]),
		hex.EncodeToString(b[4:6]),
		hex.EncodeToString(b[6:8]),
		hex.EncodeToString(b[8:10]),
		hex.EncodeToString(b[10:16]),
	)
}

func expandHomeVar(v, home string) string {
	return strings.ReplaceAll(v, "$HOME", home)
}

func parseEnvFile(text string) [][2]string {
	var out [][2]string
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		line = strings.TrimPrefix(line, "export ")
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		k = strings.TrimSpace(k)
		v = strings.TrimSpace(v)
		if len(v) >= 2 && ((v[0] == '"' && v[len(v)-1] == '"') || (v[0] == '\'' && v[len(v)-1] == '\'')) {
			v = v[1 : len(v)-1]
		}
		if k != "" {
			out = append(out, [2]string{k, v})
		}
	}
	return out
}

func splitShellWords(s string) ([]string, error) {
	var out []string
	var cur strings.Builder
	inToken := false
	quote := byte(0)
	for i := 0; i < len(s); i++ {
		ch := s[i]
		if quote != 0 {
			if ch == quote {
				quote = 0
				continue
			}
			if quote == '"' && ch == '\\' && i+1 < len(s) {
				i++
				cur.WriteByte(s[i])
				continue
			}
			cur.WriteByte(ch)
			continue
		}
		switch ch {
		case ' ', '\t', '\n', '\r':
			if inToken {
				out = append(out, cur.String())
				cur.Reset()
				inToken = false
			}
		case '\'', '"':
			quote = ch
			inToken = true
		case '\\':
			if i+1 < len(s) {
				i++
				cur.WriteByte(s[i])
				inToken = true
			}
		default:
			cur.WriteByte(ch)
			inToken = true
		}
	}
	if quote != 0 {
		return nil, fmt.Errorf("unterminated quote")
	}
	if inToken {
		out = append(out, cur.String())
	}
	return out, nil
}

func envMap() map[string]string {
	m := make(map[string]string)
	for _, kv := range os.Environ() {
		if k, v, ok := strings.Cut(kv, "="); ok {
			m[k] = v
		}
	}
	return m
}

func mapToEnvSlice(m map[string]string) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	out := make([]string, 0, len(keys))
	for _, k := range keys {
		out = append(out, k+"="+m[k])
	}
	return out
}

// jstr is the text of a JSON value: "" for null, an integer with no exponent, JSON for a list or an object.
func jstr(v any) string {
	switch x := v.(type) {
	case string:
		return x
	case nil:
		return ""
	case float64:
		return strconv.FormatFloat(x, 'f', -1, 64)
	case bool:
		return strconv.FormatBool(x)
	}
	b, err := encodeJSON(v)
	if err != nil {
		return ""
	}
	return string(b)
}

func extractUserText(content any) string {
	switch c := content.(type) {
	case string:
		return c
	case []any:
		var parts []string
		for _, raw := range c {
			b, _ := raw.(map[string]any)
			if b != nil && b["type"] == "text" {
				if t := jstr(b["text"]); t != "" {
					parts = append(parts, t)
				}
			}
		}
		return strings.Join(parts, "\n")
	}
	return ""
}

func extractImages(content any) []map[string]any {
	arr, ok := content.([]any)
	if !ok {
		return nil
	}
	var out []map[string]any
	for _, raw := range arr {
		b, _ := raw.(map[string]any)
		if b == nil || b["type"] != "image" {
			continue
		}
		src, _ := b["source"].(map[string]any)
		if src == nil {
			continue
		}
		var data string
		switch src["type"] {
		case "path":
			p := jstr(src["path"])
			if p != "" {
				if rawBytes, err := os.ReadFile(p); err == nil {
					data = base64.StdEncoding.EncodeToString(rawBytes)
				}
			}
		case "base64":
			data = jstr(src["data"])
		}
		if data == "" {
			continue
		}
		mime := jstr(src["media_type"])
		if mime == "" {
			mime = "image/png"
		}
		out = append(out, map[string]any{
			"type":     "image",
			"data":     data,
			"mimeType": mime,
		})
	}
	return out
}

func appendNoteJSONL(notesDir, sessionID, echo, text string) {
	if notesDir == "" || sessionID == "" {
		return
	}
	var body []byte
	for _, m := range []map[string]any{
		{"role": "user", "content": echo},
		{"role": "assistant", "content": []any{map[string]any{"type": "text", "text": text}}},
	} {
		if m["content"] == "" { // a note with no message before it
			continue
		}
		line, err := encodeJSON(map[string]any{"timestamp": bridgeNow(), "isSidechain": false, "uuid": bridgeUUID(), "type": m["role"], "message": m})
		if err != nil {
			return
		}
		body = append(append(body, line...), '\n')
	}
	_ = os.MkdirAll(notesDir, 0o700)
	f, err := os.OpenFile(filepath.Join(notesDir, filepath.Base(sessionID)+".jsonl"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return
	}
	_, _ = f.Write(body)
	_ = f.Close()
}

type lfSplitter struct {
	buf []byte
}

// feed gives the records that end in this chunk. What was there has no LF: only the new bytes are searched.
func (l *lfSplitter) feed(chunk []byte) []string {
	var out []string
	for {
		i := bytes.IndexByte(chunk, '\n')
		if i < 0 {
			break
		}
		line := chunk[:i]
		if len(l.buf) > 0 {
			line = append(l.buf, line...)
			l.buf = nil
		}
		if line = bytes.TrimSuffix(line, []byte{'\r'}); len(line) > 0 {
			out = append(out, string(line))
		}
		chunk = chunk[i+1:]
	}
	l.buf = append(l.buf, chunk...)
	return out
}

func reasonTail(s string) string {
	plain := reSGR.ReplaceAllString(s, "")
	var lines []string
	for _, l := range strings.Split(strings.TrimSpace(plain), "\n") {
		if l != "" {
			lines = append(lines, l)
		}
	}
	if len(lines) > 6 {
		lines = lines[len(lines)-6:]
	}
	return strings.Join(lines, "\n")
}

// ============================================================================
// Parts that both bridges share
// ============================================================================

// streamLine is one record of the stream for mttyd. The type comes first: mttyd reads it from the start of the line.
func streamLine(v map[string]any) []byte {
	if len(v) == 2 && v["type"] == "stream_event" {
		if ev, ok := v["event"].(map[string]any); ok && len(ev) == 2 && ev["type"] == "content_block_delta" {
			if d, ok := ev["delta"].(map[string]any); ok && len(d) == 2 {
				var prefix, s string
				switch d["type"] {
				case "text_delta":
					if text, ok := d["text"].(string); ok {
						prefix = `{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":`
						s = text
					}
				case "thinking_delta":
					if text, ok := d["thinking"].(string); ok {
						prefix = `{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":`
						s = text
					}
				}
				if prefix != "" {
					if b, err := encodeJSON(s); err == nil {
						line := make([]byte, 0, len(prefix)+len(b)+4)
						line = append(line, prefix...)
						line = append(line, b...)
						return append(line, "}}}\n"...)
					}
				}
			}
		}
	}
	rest := make(map[string]any, len(v))
	for k, x := range v {
		if k != "type" {
			rest[k] = x
		}
	}
	typ, _ := json.Marshal(v["type"])
	b, err := encodeJSON(rest)
	if err != nil {
		return nil
	}
	line := append([]byte(`{"type":`), typ...)
	if len(rest) > 0 {
		line = append(append(line, ','), b[1:len(b)-1]...)
	}
	return append(line, "}\n"...)
}

// fifo is a queue with no limit: push never waits, so a reader never stops on a slow writer.
type fifo[T any] struct {
	mu     sync.Mutex
	ready  sync.Cond
	items  []T
	closed bool
}

func newFifo[T any]() *fifo[T] {
	q := &fifo[T]{}
	q.ready.L = &q.mu
	return q
}

func (q *fifo[T]) push(v T) {
	q.mu.Lock()
	if !q.closed {
		q.items = append(q.items, v)
	}
	q.mu.Unlock()
	q.ready.Signal()
}

func (q *fifo[T]) close() {
	q.mu.Lock()
	q.closed = true
	q.mu.Unlock()
	q.ready.Broadcast()
}

// each calls fn for every item in order, until the queue is closed or fn returns false.
func (q *fifo[T]) each(fn func(T) bool) {
	for {
		q.mu.Lock()
		for len(q.items) == 0 && !q.closed {
			q.ready.Wait()
		}
		if len(q.items) == 0 {
			q.mu.Unlock()
			return
		}
		batch := q.items
		q.items = nil
		q.mu.Unlock()
		for _, v := range batch {
			if !fn(v) {
				return
			}
		}
	}
}

// pumpLines gives fn each LF record of r. A record has no size limit: a message with pictures is many MB.
func pumpLines(r io.Reader, fn func(string)) {
	buf := make([]byte, 64*1024)
	var lf lfSplitter
	for {
		n, err := r.Read(buf)
		for _, line := range lf.feed(buf[:n]) {
			fn(line)
		}
		if err != nil {
			return
		}
	}
}

const (
	bridgeErrTail   = 4096
	bridgeDrainWait = 300 * time.Millisecond
	bridgeTermWait  = 200 * time.Millisecond
)

// bridgeProc is the agent of a bridge. It leads its own process group: its end takes its children along.
type bridgeProc struct {
	cmd    *exec.Cmd
	in     *fifo[[]byte]
	exited chan struct{} // closed when the program is reaped and its last output is through
	code   int

	mu      sync.Mutex
	err     []byte
	errSize int // of all the stderr so far; err holds its end
}

// startBridgeProc starts the program. onClosed runs once, when no more output comes.
func startBridgeProc(cmd *exec.Cmd, errw io.Writer, onLine func(string), onClosed func()) (*bridgeProc, error) {
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	// Own pipes: Wait closes the ones of StdoutPipe at the exit, also with output still in them.
	outR, outW, err := os.Pipe()
	if err != nil {
		return nil, err
	}
	errR, errW, err := os.Pipe()
	if err != nil {
		_, _ = outR.Close(), outW.Close()
		return nil, err
	}
	cmd.Stdout, cmd.Stderr = outW, errW
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	err = cmd.Start()
	_, _ = outW.Close(), errW.Close()
	if err != nil {
		_, _ = outR.Close(), errR.Close()
		return nil, err
	}
	p := &bridgeProc{cmd: cmd, in: newFifo[[]byte](), exited: make(chan struct{})}
	go p.in.each(func(b []byte) bool {
		_, err := stdin.Write(b)
		return err == nil
	})
	var readers sync.WaitGroup
	readers.Add(2)
	go func() {
		defer readers.Done()
		pumpLines(outR, onLine)
		onClosed()
	}()
	go func() {
		defer readers.Done()
		buf := make([]byte, 8192)
		for {
			n, err := errR.Read(buf)
			if n > 0 {
				_, _ = errw.Write(buf[:n])
				p.mu.Lock()
				p.errSize += n
				p.err = append(p.err, buf[:n]...)
				if len(p.err) > bridgeErrTail {
					p.err = append(p.err[:0], p.err[len(p.err)-bridgeErrTail:]...)
				}
				p.mu.Unlock()
			}
			if err != nil {
				return
			}
		}
	}()
	go func() {
		_ = cmd.Wait()
		p.code = cmd.ProcessState.ExitCode()
		if p.code < 0 { // a signal
			p.code = 1
		}
		drained := make(chan struct{})
		go func() {
			readers.Wait()
			close(drained)
		}()
		select {
		case <-drained:
		case <-time.After(bridgeDrainWait): // a child in the background holds the output
		}
		_, _ = outR.Close(), errR.Close()
		p.in.close()
		onClosed()
		close(p.exited)
	}()
	return p, nil
}

func (p *bridgeProc) send(v any) {
	if b, err := encodeJSON(v); err == nil {
		p.in.push(append(b, '\n'))
	}
}

// errTail is the end of the stderr, with no terminal colors and no keys.
func (p *bridgeProc) errTail() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return redactTokens(reasonTail(strings.ToValidUTF8(string(p.err), "")))
}

// errFrom is the stderr after its first n bytes, as far as it is kept, and its size.
func (p *bridgeProc) errFrom(n int) (string, int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	return string(p.err[max(len(p.err)-(p.errSize-n), 0):]), p.errSize
}

// kill ends the group of the program: TERM, then KILL for what is still there.
func (p *bridgeProc) kill() {
	pid := p.cmd.Process.Pid
	if syscall.Kill(-pid, syscall.SIGTERM) != nil {
		return
	}
	for end := time.Now().Add(bridgeTermWait); time.Now().Before(end); time.Sleep(10 * time.Millisecond) {
		if syscall.Kill(-pid, 0) != nil {
			return
		}
	}
	_ = syscall.Kill(-pid, syscall.SIGKILL)
}

var (
	reBearer   = regexp.MustCompile(`(?i)\b(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}`)
	reKeyShape = regexp.MustCompile(`\b(?:sk-ant-|sk-|xai-|AIza|ghp_|gho_)[A-Za-z0-9_-]{12,}`)
	reKeyPair  = regexp.MustCompile(`(?i)\b((?:api[_-]?key|access[_-]?token|auth[_-]?token|secret[_-]?key)\s*[=:]\s*["']?)([^\s"']{8,})`)
)

func redactTokens(s string) string {
	s = reBearer.ReplaceAllString(s, "${1}[REDACTED]")
	s = reKeyShape.ReplaceAllString(s, "[REDACTED]")
	return reKeyPair.ReplaceAllString(s, "${1}[REDACTED]")
}

func signalCode(s os.Signal) int {
	if n, ok := s.(syscall.Signal); ok {
		return 128 + int(n)
	}
	return 1
}

func envDuration(env map[string]string, key string, def time.Duration) time.Duration {
	if n, err := strconv.Atoi(strings.TrimSpace(env[key])); err == nil && n > 0 {
		return time.Duration(n) * time.Millisecond
	}
	return def
}

// ============================================================================
// ACP: what the messages of an agent mean (pure functions)
// ============================================================================

func mapOf(v any) map[string]any { m, _ := v.(map[string]any); return m }

func listOf(v any) []any { l, _ := v.([]any); return l }

// firstText is the first of the values that is a string.
func firstText(vs ...any) (string, bool) {
	for _, v := range vs {
		if s, ok := v.(string); ok {
			return s, true
		}
	}
	return "", false
}

type acpTool struct {
	name  string
	input map[string]any
}

var (
	acpKindTools  = map[string]string{"execute": "Bash", "edit": "Edit", "read": "Read", "search": "Grep", "fetch": "WebFetch", "delete": "Bash", "move": "Bash"}
	acpTitleTools = map[string]string{"bash": "Bash", "read": "Read", "write": "Write", "edit": "Edit", "glob": "Glob", "grep": "Grep"}
	rePlanToggle  = regexp.MustCompile(`(?i)^(plan mode (entered|exited)|(enter|exit)_?plan_?mode)$`)
	reExitFrame   = regexp.MustCompile(`^Command exited with code [0-9]+\.\s*(?:Command output:\s*)?`)
	reEffortTail  = regexp.MustCompile(`^(.+)-(low|medium|high|xhigh|max)$`)
	reAttachWord  = regexp.MustCompile(`(?:^|\s)@(/[^\s]+)`)
)

func acpRaw(call map[string]any) map[string]any {
	if m := mapOf(call["rawInput"]); len(m) > 0 {
		return m
	}
	return mapOf(call["args"])
}

// isAgyTool: the call is the Antigravity tool name (its own name, or the title "Run <name>").
func isAgyTool(call map[string]any, name string) bool {
	if call["name"] == name {
		return true
	}
	rest, ok := strings.CutPrefix(jstr(call["title"]), "Run "+name)
	return ok && (rest == "" || !regexpWord(rest[0]))
}

// agyQuestions gives the questions of an Antigravity ask_question call in the shape of AskUserQuestion, or nil.
func agyQuestions(call map[string]any) []any {
	if !isAgyTool(call, "ask_question") {
		return nil
	}
	var out []any
	for _, x := range listOf(acpRaw(call)["questions"]) {
		q := mapOf(x)
		text, _ := q["question"].(string)
		if text = strings.TrimSpace(text); text == "" {
			continue
		}
		multi, ok := q["is_multi_select"]
		if !ok || multi == nil {
			multi = q["multiSelect"]
		}
		options := []any{}
		for _, o := range listOf(q["options"]) {
			label, _ := firstText(o, mapOf(o)["label"])
			if label = strings.TrimSpace(label); label != "" {
				options = append(options, map[string]any{"label": label, "description": ""})
			}
		}
		out = append(out, map[string]any{"question": text, "header": "", "multiSelect": isTruthy(multi), "options": options})
	}
	return out
}

// agyPlan is the plan that Antigravity wrote and wants an approval for, or "".
func agyPlan(call map[string]any) string {
	raw := acpRaw(call)
	text, _ := raw["Content"].(string)
	if mapOf(raw["ArtifactMetadata"])["RequestFeedback"] != true || strings.TrimSpace(text) == "" {
		return ""
	}
	return text
}

// answerText is the message that carries the answers of a question form (question -> label or labels).
func answerText(questions []any, answers map[string]any) string {
	lines := make([]string, len(questions))
	for i, x := range questions {
		q := jstr(mapOf(x)["question"])
		var picks []string
		given, many := answers[q].([]any)
		if !many {
			given = []any{answers[q]}
		}
		for _, a := range given {
			if s := jstr(a); s != "" {
				picks = append(picks, s)
			}
		}
		lines[i] = q + " " + cmp.Or(strings.Join(picks, ", "), "(no answer)")
	}
	return strings.Join(lines, "\n")
}

// authURLIn is the first https link in a text of the agent, with no terminal colors and no punctuation of the sentence
// around it.
func authURLIn(text string) string {
	text = ansiCSIRe.ReplaceAllString(ansiOSCRe.ReplaceAllString(text, ""), "")
	_, rest, ok := strings.Cut(text, "https://")
	f := strings.Fields(rest)
	if !ok || len(f) == 0 || !strings.HasPrefix(rest, f[0]) {
		return ""
	}
	if link := strings.TrimRight(f[0], ")]>.,;'\""); link != "" {
		return "https://" + link
	}
	return ""
}

func regexpWord(c byte) bool {
	return c == '_' || (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
}

// acpToolOf gives an ACP call the tool name and the input that the app draws cards for (those of Claude Code).
func acpToolOf(call map[string]any) acpTool {
	raw := acpRaw(call)
	kind, title := jstr(call["kind"]), jstr(call["title"])
	path := ""
	if l := listOf(call["locations"]); len(l) > 0 {
		path = jstr(mapOf(l[0])["path"])
	}
	for _, k := range []string{"Path", "AbsolutePath", "path", "file_path"} {
		if path == "" {
			path = jstr(raw[k])
		}
	}
	switch {
	case strings.HasPrefix(title, "delegate_task"): // Hermes
		return acpTool{"Task", map[string]any{"description": strings.TrimSpace(strings.TrimPrefix(title, "delegate_task:"))}}
	case isOpenCodeSub(call):
		return acpTool{"Task", map[string]any{"description": cmp.Or(jstr(raw["description"]), "Subagent"), "prompt": jstr(raw["prompt"])}}
	case agyQuestions(call) != nil:
		return acpTool{"AskUserQuestion", map[string]any{"questions": agyQuestions(call)}}
	case isAgyTool(call, "invoke_subagent"):
		return acpTool{"Task", map[string]any{"description": cmp.Or(jstr(raw["Role"]), "Subagent"), "prompt": jstr(raw["Prompt"])}}
	case isAgyTool(call, "search_web"), kind == "search" && jstr(raw["query"]) != "" && strings.Contains(strings.ToLower(title), "web"):
		return acpTool{"WebSearch", map[string]any{"query": raw["query"]}}
	}
	if t, ok := agyTool(call, raw); ok {
		return t
	}
	// DeepSeek Harness sends the kind "other" and the tool name as the title.
	if name := acpTitleTools[strings.ToLower(title)]; name != "" && (kind == "" || kind == "other") {
		in := maps.Clone(raw)
		if in == nil {
			in = map[string]any{}
		}
		if in["path"] != nil && in["file_path"] == nil {
			in["file_path"] = in["path"]
		}
		return acpTool{name, in}
	}
	hasDiff := slices.ContainsFunc(listOf(call["content"]), func(x any) bool { return mapOf(x)["type"] == "diff" })
	switch {
	case kind == "execute":
		command, _ := firstText(raw["CommandLine"], raw["command"], call["title"])
		if l := listOf(raw["command"]); len(l) > 0 { // Codex: a list of words
			words := make([]string, len(l))
			for i, w := range l {
				words[i] = jstr(w)
			}
			command = strings.Join(words, " ")
		}
		in := map[string]any{"command": command}
		if s := jstr(raw["toolSummary"]); s != "" {
			in["description"] = s
		}
		if agyBackground(call) != "" {
			in["run_in_background"] = true
		}
		if s, _ := ceAsFloat(raw["NotificationTimeoutSeconds"]); s > 0 {
			in["timeout"] = int64(s * 1000)
		}
		return acpTool{"Bash", in}
	case kind == "edit" || hasDiff:
		return acpEdit(call, raw, path)
	case kind == "read":
		return acpTool{"Read", map[string]any{"file_path": path}}
	}
	if raw == nil {
		raw = map[string]any{}
	}
	return acpTool{cmp.Or(acpKindTools[kind], jstr(call["name"]), title, kind, "Tool"), raw}
}

// acpEdit: an Edit, a Write (a new file: no old text) or a MultiEdit (one pair for each diff block). The text comes from the
// diff blocks, else from the raw input of the agent.
func acpEdit(call, raw map[string]any, path string) acpTool {
	var diffs []map[string]any
	for _, x := range listOf(call["content"]) {
		if d := mapOf(x); d["type"] == "diff" {
			diffs = append(diffs, d)
		}
	}
	if len(diffs) > 0 {
		path = cmp.Or(jstr(diffs[0]["path"]), path)
	}
	if len(diffs) > 1 {
		edits := make([]any, len(diffs))
		for i, d := range diffs {
			edits[i] = map[string]any{"old_string": jstr(d["oldText"]), "new_string": jstr(d["newText"])}
		}
		return acpTool{"MultiEdit", map[string]any{"file_path": path, "edits": edits}}
	}
	var old, next string
	var hasOld, hasNext bool
	if len(diffs) == 1 {
		old, hasOld = firstText(diffs[0]["oldText"])
		next, hasNext = firstText(diffs[0]["newText"])
	} else {
		old, hasOld = firstText(raw["TargetContent"], raw["old_string"], raw["OldString"], raw["oldString"])
		next, hasNext = firstText(raw["ReplacementContent"], raw["new_string"], raw["NewString"], raw["newString"], raw["Content"], raw["content"])
	}
	switch {
	case !hasOld && !hasNext: // the first event can carry only the path: the diff comes in a later update
		return acpTool{"Edit", map[string]any{"file_path": path}}
	case old == "":
		return acpTool{"Write", map[string]any{"file_path": path, "content": next}}
	}
	return acpTool{"Edit", map[string]any{"file_path": path, "old_string": old, "new_string": next}}
}

// acpMerge puts an update into a call: an update names only what changed.
func acpMerge(prev, update map[string]any) map[string]any {
	call := maps.Clone(prev)
	if call == nil {
		call = map[string]any{}
	}
	for k, v := range update {
		if v != nil {
			call[k] = v
		}
	}
	return call
}

func acpDone(call map[string]any) bool {
	return call["status"] == "completed" || call["status"] == "failed"
}

// isPlanToggle: the call only enters or leaves plan mode (Grok). The mode pill shows it.
func isPlanToggle(call map[string]any) bool {
	raw := mapOf(call["rawInput"])
	for _, v := range []any{raw["variant"], call["name"], raw["name"], call["title"]} {
		if rePlanToggle.MatchString(jstr(v)) {
			return true
		}
	}
	return false
}

func acpResultText(call map[string]any) string {
	if s := agyResult(call); s != "" {
		return s
	}
	if s, ok := mapOf(call["rawOutput"])["output"].(string); ok {
		return strings.TrimSpace(reExitFrame.ReplaceAllString(s, ""))
	}
	if slices.ContainsFunc(listOf(call["content"]), func(x any) bool { return mapOf(x)["type"] == "diff" }) {
		return "Applied"
	}
	if s := strings.TrimSpace(acpOutput(call)); s != "" {
		return s
	}
	if call["status"] == "failed" {
		return "Failed"
	}
	return ""
}

// permissionPick is the option of the agent for an answer of the app. "Always" (the app sends updatedPermissions) takes a
// standing option when there is one. A Yes never takes a refusal, nor a No a permission: "" then.
func permissionPick(options []map[string]any, allow, always bool) any {
	kinds := []string{"reject_once", "reject_always"}
	if allow {
		kinds = []string{"allow_once", "allow_always"}
		if always {
			kinds = []string{"allow_always", "allow_once"}
		}
	}
	for _, k := range append(kinds, kinds[0][:strings.IndexByte(kinds[0], '_')+1]) {
		for _, o := range options {
			if kind := jstr(o["kind"]); o["optionId"] != nil && (kind == k || (strings.HasSuffix(k, "_") && strings.HasPrefix(kind, k))) {
				return o["optionId"]
			}
		}
	}
	return nil
}

func permissionOutcome(option any) map[string]any {
	if option == nil {
		return map[string]any{"outcome": map[string]any{"outcome": "cancelled"}}
	}
	return map[string]any{"outcome": map[string]any{"outcome": "selected", "optionId": option}}
}

func acpHasOption(options []map[string]any, kind string) bool {
	return slices.ContainsFunc(options, func(o map[string]any) bool { return o["kind"] == kind })
}

// permissionInput is the input for the card. The user must see what a Yes means: the title, and that the agent has only a
// standing answer when that is so.
func permissionInput(call map[string]any, options []map[string]any) map[string]any {
	in := maps.Clone(acpToolOf(call).input)
	if in == nil || in["command"] == "" || in["file_path"] == "" {
		if raw := acpRaw(call); len(raw) > 0 {
			in = maps.Clone(raw)
		}
	}
	if in == nil {
		in = map[string]any{}
	}
	var about []string
	add := func(s string) {
		if strings.TrimSpace(s) != "" && !slices.Contains(about, s) {
			about = append(about, s)
		}
	}
	if title := jstr(call["title"]); title != in["command"] {
		add(title)
	}
	if d, ok := in["description"]; ok {
		s, isText := d.(string)
		if !isText {
			return in
		}
		add(s)
	}
	if acpHasOption(options, "allow_always") && !acpHasOption(options, "allow_once") {
		add("Yes allows this from now on: the agent offers no Yes for one time.")
	}
	if acpHasOption(options, "reject_always") && !acpHasOption(options, "reject_once") {
		add("No refuses this from now on: the agent offers no No for one time.")
	}
	if len(about) > 0 {
		in["description"] = strings.Join(about, "\n")
	}
	return in
}

// acpErrorText: "Internal error" alone says nothing, the reason is in data.
func acpErrorText(e map[string]any) string {
	msg := cmp.Or(jstr(e["message"]), "Error")
	why, _ := e["data"].(string)
	if d := mapOf(e["data"]); d != nil {
		why, _ = firstText(d["details"], d["message"], d["error"])
	}
	if why = strings.TrimSpace(why); why != "" && !strings.Contains(msg, why) {
		return msg + ": " + why
	}
	return msg
}

// failedTurnText: Hermes answers only "admitted_turn_failed". The reason is the text that it streamed last.
func failedTurnText(msg, last string) string {
	if !strings.Contains(msg, "admitted_turn_failed") {
		return msg
	}
	why, _, _ := strings.Cut(strings.TrimSpace(last), "\n\n")
	if strings.Contains(why, "HTTP 402") {
		return "This model costs more than the credit on your key allows. Pick a cheaper model, or add credit.\n" + why
	}
	return cmp.Or(why, "Hermes could not finish this turn. The reason is in ~/.hermes/logs/errors.log.")
}

// acpMCPServers turns a Claude-style MCP config into the list of ACP: env is a list of pairs there.
func acpMCPServers(config map[string]any) []any {
	out := []any{}
	servers := mapOf(config["mcpServers"])
	for _, name := range slices.Sorted(maps.Keys(servers)) {
		s := mapOf(servers[name])
		command, _ := s["command"].(string)
		if command == "" {
			continue
		}
		// mttyd puts its commands there, and the PATH of the agent may not have it.
		if full := "/usr/local/bin/" + command; !strings.Contains(command, "/") && pathExists(full) {
			command = full
		}
		args := []string{}
		for _, a := range listOf(s["args"]) {
			args = append(args, jstr(a))
		}
		env := []any{}
		vars := mapOf(s["env"])
		for _, k := range slices.Sorted(maps.Keys(vars)) {
			env = append(env, map[string]any{"name": k, "value": jstr(vars[k])})
		}
		out = append(out, map[string]any{"name": name, "command": command, "args": args, "env": env})
	}
	return out
}

func planTodos(entries any) []any {
	todos := []any{}
	for _, x := range listOf(entries) {
		e := mapOf(x)
		text, ok := e["content"].(string)
		if !ok {
			continue
		}
		status := jstr(e["status"])
		if status != "in_progress" && status != "completed" {
			status = "pending"
		}
		todos = append(todos, map[string]any{"content": text, "status": status})
	}
	return todos
}

// acpSelect is a choice of an agent: the model, the mode, the thinking level or the plan switch. config is its option id;
// "" is a choice with a method of its own (session/set_model, session/set_mode).
type acpSelect struct {
	config, current string
	values          []any
	ids, names      []string
}

func (s *acpSelect) index(id string) int {
	if s == nil {
		return -1
	}
	return slices.Index(s.ids, id)
}

// configSelect finds the select option of a category in configOptions. A value can be a JSON list ('["provider","model"]'):
// its id for the app is "provider/model".
func configSelect(options any, category string) *acpSelect {
	id := func(v any) string {
		s := jstr(v)
		var parts []any
		if !strings.HasPrefix(s, "[") || json.Unmarshal([]byte(s), &parts) != nil {
			return s
		}
		words := make([]string, len(parts))
		for i, p := range parts {
			words[i] = jstr(p)
		}
		return strings.Join(words, "/")
	}
	for _, x := range listOf(options) {
		o := mapOf(x)
		if category == "" || o["category"] != category || o["type"] != "select" {
			continue
		}
		s := &acpSelect{config: jstr(o["id"]), current: id(o["currentValue"])}
		var add func(list []any, group string)
		add = func(list []any, group string) {
			for _, x := range list {
				v := mapOf(x)
				if inner := listOf(v["options"]); inner != nil {
					add(inner, jstr(v["name"])+" · ")
					continue
				}
				s.values = append(s.values, v["value"])
				s.ids = append(s.ids, id(v["value"]))
				s.names = append(s.names, group+cmp.Or(jstr(v["name"]), id(v["value"])))
			}
		}
		add(listOf(o["options"]), "")
		if len(s.ids) == 0 {
			return nil
		}
		return s
	}
	return nil
}

func acpModes(r map[string]any) *acpSelect {
	m := mapOf(r["modes"])
	s := &acpSelect{current: jstr(m["currentModeId"])}
	for _, x := range listOf(m["availableModes"]) {
		s.ids = append(s.ids, jstr(mapOf(x)["id"]))
		s.names = append(s.names, cmp.Or(jstr(mapOf(x)["name"]), jstr(mapOf(x)["id"])))
	}
	if len(s.ids) > 0 {
		return s
	}
	return configSelect(r["configOptions"], "mode")
}

func acpModels(r map[string]any) *acpSelect {
	if s := configSelect(r["configOptions"], "model"); s != nil {
		return s
	}
	m := mapOf(r["models"])
	s := &acpSelect{current: jstr(m["currentModelId"])}
	for _, x := range listOf(m["availableModels"]) {
		v := mapOf(x)
		if id := jstr(v["modelId"]); id != "" {
			s.ids = append(s.ids, id)
			s.names = append(s.names, cmp.Or(jstr(v["name"]), id))
		}
	}
	return s
}

func normName(s string) string {
	return strings.Map(func(r rune) rune {
		if (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9') {
			return r
		}
		return -1
	}, strings.ToLower(s))
}

// modeID is the mode of the agent with this id, or "" when it has none.
func (s *acpSelect) modeID(mode string) string {
	if s == nil {
		return ""
	}
	i := slices.IndexFunc(s.ids, func(id string) bool { return normName(id) == normName(mode) })
	if i < 0 {
		return ""
	}
	return s.ids[i]
}

// effortIndex finds the value for a level of the app. The values go from low to high: a level above the top takes the top.
func (s *acpSelect) effortIndex(level string) int {
	if s == nil {
		return -1
	}
	if i := slices.IndexFunc(s.ids, func(id string) bool { return normName(id) == normName(level) }); i >= 0 {
		return i
	}
	switch level {
	case "xhigh", "max", "ultra":
		return len(s.ids) - 1
	case "off", "minimal":
		return 0
	}
	return -1
}

// splitModelEffort splits a flat id ("gemini-4-neon-high") when the list has only the model without the level.
func splitModelEffort(id string, models *acpSelect) (string, string) {
	if models.index(id) < 0 {
		if m := reEffortTail.FindStringSubmatch(id); m != nil && models.index(m[1]) >= 0 {
			return m[1], m[2]
		}
	}
	return id, ""
}

// modelEfforts gives the levels of each model of models, from a flat list (r.models) that names a model once for each of its
// levels. A model with no such name has no level (Orchestrator). order: the levels of the model in use, which come first and
// in that order. nil: the list does not tell.
func modelEfforts(r map[string]any, models *acpSelect, order []string) map[string][]string {
	out, found := map[string][]string{}, false
	for _, id := range models.ids {
		out[id] = []string{}
	}
	for _, x := range listOf(mapOf(r["models"])["availableModels"]) {
		id := jstr(mapOf(x)["modelId"])
		if _, ok := out[id]; ok || models.config == "" {
			continue
		}
		if i := strings.LastIndex(id, "-"); i > 0 && models.index(id[:i]) >= 0 {
			out[id[:i]], found = append(out[id[:i]], id[i+1:]), true
		}
	}
	if !found {
		return nil
	}
	rank := func(l string) int {
		if i := slices.Index(order, l); i >= 0 {
			return i
		}
		return len(order)
	}
	for id, l := range out {
		slices.SortStableFunc(l, func(a, b string) int { return rank(a) - rank(b) })
		out[id] = levelNames(l)
	}
	return out
}

// httpPhone gives the tools of mtty over HTTP to an agent that takes it: that needs no process, and Android allows few.
func httpPhone(servers []any, env map[string]string, home string) []any {
	token, _ := os.ReadFile(filepath.Join(home, ".config", "mtty", mcpTokenFile))
	session := env["MTTY_SESSION"]
	if len(bytes.TrimSpace(token)) == 0 || session == "" {
		return servers
	}
	out := slices.Clone(servers)
	for i, s := range out {
		if mapOf(s)["name"] == "mtty" {
			out[i] = map[string]any{"type": "http", "name": "mtty", "url": "http://127.0.0.1:" + cmp.Or(env["MTTY_PORT"], "8767") + "/mcp", "headers": []any{
				map[string]any{"name": "X-Mtty-Token", "value": string(bytes.TrimSpace(token))}, map[string]any{"name": "X-Mtty-Session", "value": session},
				map[string]any{"name": dlgAloneHeader, "value": cmp.Or(env[dlgNoSubagentsEnv], "0")}}}
		}
	}
	return out
}

const acpEmbedMax = 256 * 1024

func fileURI(path string) string { return (&url.URL{Scheme: "file", Path: path}).String() }

// acpPromptOf is the ACP prompt of a message. An image goes as an image only to an agent that takes images, else as a link.
// An attached file is an "@/path" word in the text: its text goes along to an agent with embeddedContext, else a link.
func acpPromptOf(content any, caps map[string]any) []any {
	var out []any
	link := func(path, mime string) {
		m := map[string]any{"type": "resource_link", "uri": fileURI(path), "name": filepath.Base(path)}
		if mime != "" {
			m["mimeType"] = mime
		}
		out = append(out, m)
	}
	addText := func(text string) {
		if text == "" {
			return
		}
		out = append(out, map[string]any{"type": "text", "text": text})
		for _, m := range reAttachWord.FindAllStringSubmatch(text, -1) {
			fi, err := os.Stat(m[1])
			if err != nil || !fi.Mode().IsRegular() {
				continue
			}
			mime, pic := ceImageMime(filepath.Ext(m[1])) // one that the user attached is an image block
			if !pic && isTruthy(caps["embeddedContext"]) && fi.Size() <= acpEmbedMax {
				if data, err := os.ReadFile(m[1]); err == nil && bytes.IndexByte(data, 0) < 0 {
					out = append(out, map[string]any{"type": "resource", "resource": map[string]any{"uri": fileURI(m[1]), "mimeType": "text/plain", "text": strings.ToValidUTF8(string(data), "\uFFFD")}})
					continue
				}
			}
			link(m[1], mime)
		}
	}
	if s, ok := content.(string); ok {
		addText(s)
	}
	for _, raw := range listOf(content) {
		b := mapOf(raw)
		if b["type"] == "text" {
			addText(jstr(b["text"]))
			continue
		}
		if b["type"] != "image" {
			continue
		}
		src := mapOf(b["source"])
		mime := cmp.Or(jstr(src["media_type"]), "image/png")
		if img := extractImages([]any{b}); len(img) > 0 && isTruthy(caps["image"]) {
			out = append(out, img[0])
		} else if p := jstr(src["path"]); src["type"] == "path" && p != "" {
			link(p, mime)
		}
	}
	return out
}

// acpReplay turns the replay of a resumed chat (the updates that session/load sends first) into transcript messages: chunks
// of one kind in a row are one message.
func acpReplay(updates []map[string]any, add func(typ string, content any)) {
	kind := ""
	var text strings.Builder
	end := func() {
		if t := text.String(); strings.TrimSpace(t) != "" {
			switch kind {
			case "user":
				add("user", strings.TrimSpace(t))
			case "text":
				add("assistant", []any{map[string]any{"type": "text", "text": t}})
			case "thinking":
				add("assistant", []any{map[string]any{"type": "thinking", "thinking": strings.TrimSpace(t)}})
			}
		}
		text.Reset()
		kind = ""
	}
	tools := map[string]map[string]any{}
	kinds := map[string]string{"user_message_chunk": "user", "agent_message_chunk": "text", "agent_thought_chunk": "thinking"}
	for _, u := range updates {
		what := jstr(u["sessionUpdate"])
		if k := kinds[what]; k != "" {
			if k != kind {
				end()
				kind = k
			}
			text.WriteString(jstr(mapOf(u["content"])["text"]))
			continue
		}
		if what != "tool_call" && what != "tool_call_update" {
			continue
		}
		end()
		id := jstr(u["toolCallId"])
		prev := tools[id]
		call := acpMerge(prev, u)
		tools[id] = call
		if t := acpToolOf(call); prev == nil || !reflect.DeepEqual(t, acpToolOf(prev)) {
			add("assistant", []any{map[string]any{"type": "tool_use", "id": id, "name": t.name, "input": t.input}})
		}
		if acpDone(call) {
			delete(tools, id)
			add("user", []any{map[string]any{"type": "tool_result", "tool_use_id": id, "content": acpResultText(call), "is_error": call["status"] == "failed"}})
		}
	}
	end()
}

// ============================================================================
// ACP Bridge (JSON-RPC 2.0 over stdio <-> mtty stream-json)
// ============================================================================

const (
	acpRPCTimeout     = 30 * time.Second
	acpSessionTimeout = 120 * time.Second // the agent starts the MCP servers first, and npx downloads one on its first run
	acpLoadIdle       = 15 * time.Second
	acpCancelTimeout  = 10 * time.Second
	acpIdleFlush      = 1500 * time.Millisecond
	acpAuthRequired   = -32000
	acpSignInWait     = 10 * time.Minute // the user signs in on a web page
	acpSignInPoll     = 200 * time.Millisecond
)

type acpPendingPerm struct {
	rpcID   any // as the agent sent it: "1" is not 1
	options []map[string]any
	kid     string // the subagent of OpenCode that asks, or ""
}

// acpAsk is a question or a plan that Antigravity left open. It ends its turn then: the answer goes back as a message.
type acpAsk struct {
	tool      string
	questions []any
	plan      string // set: a plan to approve, no question
	shown     bool   // the app has the card
}

// bridgeOp is one step of the ordered queue: a setter or a slash command (run), or a message of the user. The next one starts
// when it is done, so a message goes to the agent after every setter before it. A Stop and an answer never wait in it.
type bridgeOp struct {
	message map[string]any
	run     func() // without mu
}

// acpLateLoad is a session/load with no answer yet: the chat is open, but its replay can still go on.
type acpLateLoad struct {
	id int64
	ch chan bridgeRPCResult
}

type bridgeRPCResult struct {
	result any
	err    string
	code   int
}

// acpBridge runs one agent. mu guards every field below it. A method that ends in Locked, and each handler of the agent and
// of mttyd, runs with mu held; rpc and the set* methods run without it, since they wait for the agent.
type acpBridge struct {
	preset     acpPreset
	env        map[string]string
	cwd, home  string
	dir        string // the transcripts; "": none
	notesOnly  bool   // the agent has its own store: the transcript holds only the answers of the bridge
	modelsFile string
	mcpServers []any
	out, errw  io.Writer
	proc       *bridgeProc
	exitCh     chan int
	authFile   string // the opener script puts the sign-in link here; "": none

	mu       sync.Mutex
	seq      int64
	pending  map[int64]chan bridgeRPCResult
	noOutput bool // the agent closed its output: no answer comes any more

	session    string
	closed     []string // the sessions that /new replaced: their late updates belong to no chat
	ready      bool     // the session has its model and mode: messages can go to the agent
	renewing   bool     // /new starts the next session
	backlog    []map[string]any
	transcript *os.File
	caps       map[string]any
	promptCaps map[string]any
	sessCaps   map[string]any
	extraDirs  []string
	sent       bool

	model, wantMode, wantEffort       string
	bypass                            bool       // of a delegate: nobody is there to answer, so the bridge allows each request
	start                             *agentMode // the mode that the agent started in, when it takes it only then
	models, modes, effortOpt, planOpt *acpSelect
	windows                           map[string]float64
	ctxUsed, ctxSize, ctxCached       float64
	loading                           bool
	replay                            []map[string]any
	keepReplay, mergeReplay           bool
	lastReplay                        time.Time
	late                              *acpLateLoad

	ops        []bridgeOp
	opsRunning bool

	busy        bool
	inFlight    int
	turnGen     int
	cancelTimer *time.Timer // from a Stop to the end of its turn
	queue       []map[string]any
	text        strings.Builder
	thought     strings.Builder
	liveBlock   bool
	perms       map[string]acpPendingPerm
	asks        []acpAsk
	tools       map[string]map[string]any
	quiet       map[string]bool
	planID      string
	idleTimer   *time.Timer
	lastAt      float64             // the time of the newest call (ms)
	efforts     map[string][]string // the levels of each model that the agent told, also in earlier chats
	flatEfforts bool                // the flat list of the agent told them for all
	hasOptions  bool                // the session has config options: no option for the level means no levels

	termEnv    map[string]string // for the commands of the agent
	terms      []*acpTerm
	termSeq    int
	termStarts sync.WaitGroup
	termGroups map[int]bool // the process groups that live. true: the command ended, and left something in the background
	liveTools  map[string]bool
	stops      int

	tasks    []agyTask       // open background tasks and timers of Antigravity
	subs     map[string]bool // the calls whose subagent works on
	watching bool

	kids     map[string]*acpKid // the subagents of OpenCode
	kidWatch bool
	ownTurn  bool // the agent works with no message of the user

	done  chan struct{} // closed at the end of the bridge
	ended bool
}

func (b *acpBridge) emit(v map[string]any) { _, _ = b.out.Write(streamLine(v)) }

func (b *acpBridge) emitEvent(event map[string]any) {
	b.emit(map[string]any{"type": "stream_event", "event": event})
}

func (b *acpBridge) exit(code int) {
	select {
	case b.exitCh <- code:
	default:
	}
}

// ---- JSON-RPC ----

func (b *acpBridge) replyLocked(id any, body map[string]any) {
	body["jsonrpc"], body["id"] = "2.0", id
	b.proc.send(body)
}

func (b *acpBridge) requestLocked(method string, params map[string]any) (int64, chan bridgeRPCResult) {
	b.seq++
	ch := make(chan bridgeRPCResult, 1)
	if b.noOutput {
		ch <- bridgeRPCResult{err: "the agent closed its output"}
		return b.seq, ch
	}
	b.pending[b.seq] = ch
	b.proc.send(map[string]any{"jsonrpc": "2.0", "id": b.seq, "method": method, "params": params})
	return b.seq, ch
}

func (b *acpBridge) forget(id int64) {
	b.mu.Lock()
	delete(b.pending, id)
	b.mu.Unlock()
}

// rpc sends a request and waits for its answer, at most for the limit.
func (b *acpBridge) rpc(method string, params map[string]any, limit time.Duration) bridgeRPCResult {
	limit = envDuration(b.env, "MTTY_ACP_RPC_TIMEOUT_MS", limit)
	b.mu.Lock()
	id, ch := b.requestLocked(method, params)
	b.mu.Unlock()
	timer := time.NewTimer(limit)
	defer timer.Stop()
	select {
	case r := <-ch:
		return r
	case <-timer.C:
		b.forget(id)
		return bridgeRPCResult{err: fmt.Sprintf("%s timed out after %dms", method, limit.Milliseconds())}
	}
}

// onClosed: the output of the agent ended. Every caller that waits gets an error now.
func (b *acpBridge) onClosed() {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.noOutput = true
	for id, ch := range b.pending {
		ch <- bridgeRPCResult{err: "the agent closed its output"}
		delete(b.pending, id)
	}
}

func (b *acpBridge) handleSubLine(line string) {
	var msg map[string]any
	if json.Unmarshal([]byte(line), &msg) != nil || msg == nil {
		if strings.HasPrefix(line, "{") { // a plain log line on stdout is no loss
			_, _ = fmt.Fprintf(b.errw, "bad line of the agent: %.200s\n", line)
		}
		return
	}
	method, _ := msg["method"].(string)
	id, hasID := msg["id"]
	params := mapOf(msg["params"])

	b.mu.Lock()
	defer b.mu.Unlock()
	switch {
	case hasID && method != "":
		b.onRequestLocked(id, method, params)
	case hasID:
		n, ok := id.(float64)
		ch := b.pending[int64(n)]
		if !ok || ch == nil {
			return
		}
		delete(b.pending, int64(n))
		if e := mapOf(msg["error"]); e != nil {
			code, _ := e["code"].(float64)
			ch <- bridgeRPCResult{err: acpErrorText(e), code: int(code)}
		} else {
			ch <- bridgeRPCResult{result: msg["result"]}
		}
	case method == "session/update":
		if !slices.Contains(b.closed, jstr(params["sessionId"])) {
			b.onUpdateLocked(mapOf(params["update"]))
		}
	case method == "_x.ai/session_notification": // Grok
		u := mapOf(params["update"])
		if usage := mapOf(u["usage"]); u["sessionUpdate"] == "response_completed" && usage != nil {
			b.ctxUsed = 0
			for _, k := range []string{"input_tokens", "cache_read_input_tokens", "cache_creation_input_tokens"} {
				n, _ := usage[k].(float64)
				b.ctxUsed += n
			}
		}
		if u["sessionUpdate"] == "retry_state" && u["type"] == "retrying" {
			b.emit(map[string]any{"type": "system", "subtype": "api_retry", "attempt": u["attempt"], "max_retries": u["max_retries"], "retry_delay_ms": u["delay_ms"], "error": u["reason"]})
		}
	case method == "_x.ai/models/update":
		b.noteWindowsLocked(params["availableModels"])
	}
}

// ---- the transcript ----

// lineLocked appends one line of the Claude format. Each line has the folder: History reads it.
func (b *acpBridge) lineLocked(typ string, content any) {
	b.appendLocked(map[string]any{
		"timestamp": bridgeNow(), "isSidechain": false, "uuid": bridgeUUID(), "type": typ, "cwd": b.cwd,
		"message": map[string]any{"role": typ, "content": content},
	})
}

func (b *acpBridge) appendLocked(v any) {
	if b.transcript == nil {
		return
	}
	data, err := encodeJSON(v)
	if err == nil {
		_, err = b.transcript.Write(append(data, '\n'))
	}
	if err != nil {
		_, _ = fmt.Fprintf(b.errw, "transcript %s: %v\n", b.transcript.Name(), err)
	}
}

// logLocked is a line of the chat itself: nothing when the agent has its own store.
func (b *acpBridge) logLocked(typ string, content any) {
	if !b.notesOnly {
		b.lineLocked(typ, content)
	}
}

func (b *acpBridge) assistantLocked(block map[string]any) { b.logLocked("assistant", []any{block}) }

func (b *acpBridge) toolResultLocked(id, text string, failed bool) {
	b.logLocked("user", []any{map[string]any{"type": "tool_result", "tool_use_id": id, "content": text, "is_error": failed}})
}

// endLiveLocked ends the live text: the transcript has it.
func (b *acpBridge) endLiveLocked() {
	b.emit(map[string]any{"type": "assistant", "message": map[string]any{"role": "assistant", "content": []any{}}})
}

func (b *acpBridge) flushThoughtLocked() {
	if t := strings.TrimSpace(b.thought.String()); t != "" {
		b.assistantLocked(map[string]any{"type": "thinking", "thinking": t})
	}
	b.thought.Reset()
}

func (b *acpBridge) flushLocked() {
	live := b.thought.Len() > 0 || b.text.Len() > 0
	b.flushThoughtLocked()
	if t := b.text.String(); strings.TrimSpace(t) != "" {
		b.assistantLocked(map[string]any{"type": "text", "text": t})
	}
	b.text.Reset()
	b.liveBlock = false
	if live {
		b.endLiveLocked()
	}
}

// sayLocked is the answer of the bridge to its own command.
func (b *acpBridge) sayLocked(echo, text string) {
	b.lineLocked("user", echo)
	b.lineLocked("assistant", []any{map[string]any{"type": "text", "text": text}})
}

// noTurnLocked ends what was no turn of the agent. A turn that runs beside it ends with its own result.
func (b *acpBridge) noTurnLocked() {
	if !b.busy {
		b.emit(map[string]any{"type": "result", "subtype": "success", "is_error": false, "result": "", "session_id": b.session})
	}
}

// ---- the updates of the agent ----

func (b *acpBridge) onUpdateLocked(u map[string]any) {
	kind := jstr(u["sessionUpdate"])
	if b.preset.Key == "opencode" && u != nil {
		u["mttyAgent"] = "opencode"
		if b.loading && mapOf(u["_meta"])[acpChildMeta] != nil { // its page comes from the database
			b.lastReplay = time.Now()
			return
		}
	}
	if b.loading { // the replay of a resumed chat is no live text
		if strings.HasSuffix(kind, "_chunk") || strings.HasPrefix(kind, "tool_call") || kind == "plan" {
			b.lastReplay = time.Now()
			if b.keepReplay {
				b.replay = append(b.replay, u)
			}
		}
		return
	}
	if k := b.kidOfLocked(u); k != nil {
		b.kidUpdateLocked(k, u)
		return
	}
	if !b.busy && !b.ownTurn && (kind == "tool_call" || (strings.HasSuffix(kind, "_chunk") && jstr(mapOf(u["content"])["text"]) != "")) {
		b.ownTurnLocked()
	}
	switch kind {
	case "agent_message_chunk":
		text := jstr(mapOf(u["content"])["text"])
		if text == "" {
			return
		}
		b.flushThoughtLocked()
		if !b.liveBlock {
			b.liveBlock = true
			b.emitEvent(map[string]any{"type": "content_block_start", "content_block": map[string]any{"type": "text"}})
		}
		b.text.WriteString(text)
		b.emitEvent(map[string]any{"type": "content_block_delta", "delta": map[string]any{"type": "text_delta", "text": text}})
	case "agent_thought_chunk":
		text := jstr(mapOf(u["content"])["text"])
		if text == "" {
			return
		}
		if b.thought.Len() == 0 && strings.TrimSpace(b.text.String()) != "" { // the text before it stays before it
			b.flushLocked()
		}
		b.thought.WriteString(text)
		b.emitEvent(map[string]any{"type": "content_block_delta", "delta": map[string]any{"type": "thinking_delta", "thinking": text}})
	case "tool_call", "tool_call_update":
		b.onToolLocked(u)
	case "plan":
		b.planLocked(u["entries"])
	case "available_commands_update":
		hints := []any{}
		for _, x := range listOf(u["availableCommands"]) {
			c := mapOf(x)
			if name := strings.TrimPrefix(jstr(c["name"]), "/"); name != "" {
				hints = append(hints, map[string]any{"name": name, "description": jstr(c["description"])})
			}
		}
		b.emit(map[string]any{"type": "system", "subtype": "commands", "slash_commands": hints})
	case "config_option_update":
		b.takeOptionsLocked(u["configOptions"])
		b.statusLocked()
	case "current_mode_update":
		if id := jstr(u["currentModeId"]); id != "" && b.modes != nil {
			b.modes.current = id
			b.statusLocked()
		}
	case "usage_update":
		used, ok := u["used"].(float64)
		size, _ := u["size"].(float64)
		if ok && used >= 0 && size > 0 {
			b.ctxUsed, b.ctxSize = used, size
			if b.model != "" && b.windows[b.model] != size {
				b.windows[b.model] = size
				b.saveModelsLocked()
			}
			b.contextLocked(used)
		}
	case "session_info_update": // the agent names the chat: History reads this line
		if t := strings.TrimSpace(jstr(u["title"])); t != "" && !b.notesOnly {
			b.appendLocked(map[string]any{"type": "ai-title", "aiTitle": t, "sessionId": b.session})
		}
	}
	// Text between the turns has no turn end, and in a turn a usage_update ends a message while the turn can stay open: that
	// text goes to the transcript after a short rest.
	if b.text.Len() == 0 && b.thought.Len() == 0 {
		return
	}
	if b.idleTimer != nil {
		b.idleTimer.Stop()
		b.idleTimer = nil
	}
	if kind == "usage_update" && !b.busy {
		b.flushLocked()
	} else if !b.busy || (kind == "usage_update" && !b.notesOnly) {
		var timer *time.Timer
		timer = time.AfterFunc(acpIdleFlush, func() {
			b.mu.Lock()
			defer b.mu.Unlock()
			if b.idleTimer == timer { // no result: no turn ended, and it would drop the open cards
				b.flushLocked()
				b.ownTurn = false
			}
		})
		b.idleTimer = timer
	}
}

// planLocked shows the checklist: one card for each turn, and a later one updates it in place.
func (b *acpBridge) planLocked(entries any) {
	b.flushLocked()
	first := b.planID == ""
	if first {
		b.planID = "plan-" + bridgeUUID()
	}
	b.assistantLocked(map[string]any{"type": "tool_use", "id": b.planID, "name": "TodoWrite", "input": map[string]any{"todos": planTodos(entries)}})
	if first {
		b.toolResultLocked(b.planID, "Plan updated", false)
	}
}

func (b *acpBridge) onToolLocked(u map[string]any) {
	id := jstr(u["toolCallId"])
	if id == "" || b.quiet[id] {
		return
	}
	prev := b.tools[id]
	call := acpMerge(prev, u)
	if prev["at"] == nil { // a timer counts from the first event, and it is the order of the calls
		b.lastAt = max(float64(time.Now().UnixMilli()), b.lastAt+1)
		call["at"] = b.lastAt
	}
	if steps := agySteps(call); steps != nil {
		b.quiet[id] = true
		if prev != nil { // it came first without its steps
			b.endToolLocked(id)
			b.toolResultLocked(id, "", false)
			delete(b.tools, id)
		}
		b.planLocked(steps)
		return
	}
	if isPlanToggle(call) {
		b.quiet[id] = true
		delete(b.tools, id)
		return
	}
	if isOpenCodeSub(call) && prev == nil && len(acpRaw(call)) == 0 && !acpDone(call) {
		return // its task comes with the next update: the card needs it from the start
	}
	b.flushLocked()
	// An update can bring the input after the first event: the same id again updates the card.
	t := acpToolOf(call)
	changed := prev == nil || !reflect.DeepEqual(t, acpToolOf(prev))
	if changed || call[acpUnsaved] != nil {
		b.saveCallLocked(id, t, call, call["status"] != prev["status"] || acpDone(call))
	}
	emitStart := func() {
		m := map[string]any{"type": "system", "subtype": "tool_started", "tool_use_id": id, "name": t.name}
		if cmd := jstr(t.input["command"]); t.name == "Bash" && cmd != "" {
			m["command"] = cmd
		}
		if isTruthy(t.input["run_in_background"]) {
			m["run_in_background"] = true
		}
		b.emit(m)
	}
	if prev == nil || (changed && !acpDone(call) && t.name == "Bash" && jstr(t.input["command"]) != "") {
		emitStart()
	}
	b.tools[id] = call
	b.showsTermsLocked(id, u)
	if !acpDone(call) && (b.hasLiveTermLocked(id) || (b.preset.Key == "grok" && t.name == "Bash")) {
		b.emit(map[string]any{"type": "system", "subtype": "tool_skippable", "tool_use_id": id})
	}
	b.noteAskLocked(id, call)
	// The output can come after the status: a new text writes the result again.
	ended := acpDone(call) && (!acpDone(prev) || acpResultText(call) != acpResultText(prev))
	if ended {
		failed := call["status"] == "failed"
		text := cmp.Or(acpResultText(call), b.termTextLocked(call))
		if isAgyTool(call, "invoke_subagent") && !failed { // in the words of Claude Code: the tab stays open
			text = "Async agent launched: " + jstr(t.input["description"])
		}
		b.endToolLocked(id)
		if isOpenCodeSub(call) {
			text = b.kidCallLocked(id, call, true, text)
		}
		if !failed {
			b.agyLeftLocked(id, call, !acpDone(prev))
		}
		b.toolResultLocked(id, text, failed)
		delete(call, acpReleased) // up to 16 MB, and the transcript has it now
	}
	if !ended && isOpenCodeSub(call) {
		b.kidCallLocked(id, call, false, "")
	}
	if changed || ended {
		b.endLiveLocked()
	}
}

// The keys of the bridge in a call: the bytes of the input that the transcript has, and that it misses a newer one.
const acpSaved, acpUnsaved = "mttySaved", "mttyUnsaved"

// saveCallLocked writes the card of a call. An input that still grows (a file that the agent writes) goes out when it doubled, and
// at the next status: each update has all of it. now: write it in any case. After the end of the call no status comes any more.
func (b *acpBridge) saveCallLocked(id string, t acpTool, call map[string]any, now bool) {
	size := textSize(t.input)
	saved, _ := call[acpSaved].(int)
	if !now && size > maxChatField && size >= saved && size < 2*saved {
		call[acpUnsaved] = true
		return
	}
	call[acpSaved] = size
	delete(call, acpUnsaved)
	b.assistantLocked(map[string]any{"type": "tool_use", "id": id, "name": t.name, "input": t.input})
}

// textSize is about how long v is as JSON. It makes no JSON of it.
func textSize(v any) (n int) {
	switch v := v.(type) {
	case string:
		return len(v)
	case map[string]any:
		for k, x := range v {
			n += len(k) + textSize(x)
		}
	case []any:
		for _, x := range v {
			n += textSize(x)
		}
	case nil, bool, float64, int:
		return 4
	default:
		b, _ := encodeJSON(v)
		return len(b)
	}
	return n
}

// closeToolsLocked ends the open cards: a call with no result spins for ever.
func (b *acpBridge) closeToolsLocked(why string) {
	for _, id := range slices.Sorted(maps.Keys(b.tools)) {
		call := b.tools[id]
		if acpDone(call) {
			continue
		}
		if call[acpUnsaved] != nil {
			b.saveCallLocked(id, acpToolOf(call), call, true)
		}
		b.endToolLocked(id)
		b.toolResultLocked(id, why, true)
		if k := b.kidOfCallLocked(id); k != nil {
			b.endKidLocked(k, "stopped", id)
		}
		b.quiet[id] = true
	}
	clear(b.tools)
	b.asks = nil
}

// ---- questions and plans of Antigravity ----

func (b *acpBridge) noteAskLocked(id string, call map[string]any) {
	i := slices.IndexFunc(b.asks, func(a acpAsk) bool { return a.tool == id })
	ask := acpAsk{tool: id}
	if !acpDone(call) {
		ask.questions = agyQuestions(call)
	} else if call["status"] == "completed" && b.modes != nil && b.modes.current == "plan" {
		ask.plan = agyPlan(call)
	}
	switch open := ask.questions != nil || ask.plan != ""; {
	case open && i < 0:
		b.asks = append(b.asks, ask)
	case open:
		ask.shown = b.asks[i].shown
		b.asks[i] = ask
	case i >= 0:
		b.asks = slices.Delete(b.asks, i, i+1)
	}
}

// openAsksLocked shows the cards. After the result of the turn: a result clears the open cards of mttyd.
func (b *acpBridge) openAsksLocked() {
	for i, a := range b.asks {
		if a.shown {
			continue
		}
		b.asks[i].shown = true
		tool, input := "AskUserQuestion", map[string]any{"questions": a.questions}
		if a.plan != "" {
			tool, input = "ExitPlanMode", map[string]any{"plan": a.plan}
		}
		b.emit(map[string]any{
			"type": "control_request", "request_id": "ask-" + a.tool,
			"request": map[string]any{"subtype": "can_use_tool", "tool_name": tool, "input": input, "permission_suggestions": []any{}},
		})
	}
}

// endAskLocked ends the tool card of a question. A late update of the agent changes it no more.
func (b *acpBridge) endAskLocked(id, text string, failed bool) {
	delete(b.tools, id)
	b.quiet[id] = true
	b.endToolLocked(id)
	b.toolResultLocked(id, text, failed)
	b.endLiveLocked()
}

// closeAsksLocked: a message that the user typed answers what is open.
func (b *acpBridge) closeAsksLocked() {
	asks := b.asks
	b.asks = nil
	for _, a := range asks {
		if a.shown {
			b.emit(map[string]any{"type": "control_cancel_request", "request_id": "ask-" + a.tool})
		}
		if a.plan == "" { // the card of the plan file ended already
			b.endAskLocked(a.tool, "Answered in the chat", false)
		}
	}
}

func (b *acpBridge) answerAskLocked(id string, response map[string]any) {
	i := slices.IndexFunc(b.asks, func(a acpAsk) bool { return a.tool == id })
	if i < 0 {
		return
	}
	a := b.asks[i]
	b.asks = slices.Delete(b.asks, i, i+1)
	allow := response["behavior"] == "allow"
	say := func(text string) map[string]any {
		return map[string]any{"role": "user", "content": []any{map[string]any{"type": "text", "text": text}}}
	}
	if a.plan != "" {
		if !allow { // it keeps planning: the user says in a message what to change
			return
		}
		b.setLocked("set_mode", b.afterPlanLocked(), b.setMode) // the agent leaves plan mode first
		b.enqueueLocked(bridgeOp{message: say("I approve the plan. Go ahead.")})
		return
	}
	answers := mapOf(mapOf(response["updatedInput"])["answers"])
	if !allow || len(answers) == 0 {
		b.endAskLocked(id, "The user closed the questions without an answer", true)
		return
	}
	text := answerText(a.questions, answers)
	b.endAskLocked(id, text, false)
	b.enqueueLocked(bridgeOp{message: say(text)})
}

// ---- requests of the agent ----

func (b *acpBridge) onRequestLocked(id any, method string, p map[string]any) {
	if strings.HasPrefix(method, "terminal/") {
		b.onTerminalLocked(id, method, p)
		return
	}
	if method != "session/request_permission" {
		// An answer in every case: an agent that waits for one stands still.
		b.replyLocked(id, map[string]any{"error": map[string]any{"code": -32601, "message": "unsupported: " + method}})
		return
	}
	var options []map[string]any
	for _, o := range listOf(p["options"]) {
		if m := mapOf(o); m != nil {
			options = append(options, m)
		}
	}
	if b.cancelTimer != nil { // it crossed a Stop on its way
		b.replyLocked(id, map[string]any{"result": permissionOutcome(nil)})
		return
	}
	if b.bypass {
		b.replyLocked(id, map[string]any{"result": permissionOutcome(permissionPick(options, true, false))})
		return
	}
	// toolCall can hold only what changed: the card needs the whole call.
	tc := mapOf(p["toolCall"])
	open, kid := b.tools, b.kidOfLocked(tc, p)
	if kid != nil {
		open = kid.tools
	}
	call := acpMerge(open[jstr(tc["toolCallId"])], tc)
	t := acpToolOf(call)
	// A standing option of the agent is the "always" button of the app: a suggestion that the answer sends back.
	suggestions := []any{}
	if acpHasOption(options, "allow_always") {
		suggestions = append(suggestions, map[string]any{"type": "addRules", "behavior": "allow", "destination": "session", "rules": []any{map[string]any{"toolName": t.name}}})
	}
	key := "perm-" + jstr(id)
	perm := acpPendingPerm{rpcID: id, options: options}
	req := map[string]any{"subtype": "can_use_tool", "tool_name": t.name, "input": permissionInput(call, options), "permission_suggestions": suggestions}
	if kid != nil { // the card names it, and it can wait after the turn
		perm.kid, req["agent_id"] = kid.id, kid.id
	}
	b.perms[key] = perm
	b.emit(map[string]any{"type": "control_request", "request_id": key, "request": req})
}

// cancelPermsLocked takes back the requests that wait. which: only those (nil: all).
func (b *acpBridge) cancelPermsLocked(which func(acpPendingPerm) bool) {
	for key, p := range b.perms {
		if which != nil && !which(p) {
			continue
		}
		b.replyLocked(p.rpcID, map[string]any{"result": permissionOutcome(nil)})
		b.emit(map[string]any{"type": "control_cancel_request", "request_id": key})
		delete(b.perms, key)
	}
}

func (b *acpBridge) answerLocked(m map[string]any) {
	outer := mapOf(m["response"])
	key := jstr(outer["request_id"])
	if id, ok := strings.CutPrefix(key, "ask-"); ok {
		b.answerAskLocked(id, mapOf(outer["response"]))
		return
	}
	p, ok := b.perms[key]
	if !ok {
		return
	}
	delete(b.perms, key)
	r := mapOf(outer["response"])
	b.replyLocked(p.rpcID, map[string]any{"result": permissionOutcome(permissionPick(p.options, r["behavior"] == "allow", len(listOf(r["updatedPermissions"])) > 0))})
}

// ---- the session ----

func (b *acpBridge) sessionParamsLocked(id string) map[string]any {
	p := map[string]any{"cwd": b.cwd, "mcpServers": b.mcpServers}
	if id != "" {
		p["sessionId"] = id
	}
	if len(b.extraDirs) > 0 {
		p["additionalDirectories"] = b.extraDirs
	}
	if b.start != nil && b.start.meta != nil {
		p["_meta"] = b.start.meta
	}
	return p
}

func (b *acpBridge) boot() bridgeRPCResult {
	r := b.rpc("initialize", map[string]any{
		"protocolVersion":    1,
		"clientCapabilities": map[string]any{"terminal": true, "fs": map[string]any{"readTextFile": false, "writeTextFile": false}},
		"clientInfo":         map[string]any{"name": "mtty", "version": "1.0.0"},
	}, acpRPCTimeout)
	if r.err != "" {
		return r
	}
	res := mapOf(r.result)
	if v, _ := res["protocolVersion"].(float64); v > 1 {
		return bridgeRPCResult{err: fmt.Sprintf("it speaks ACP version %v, mtty speaks version 1", v)}
	}
	b.mu.Lock()
	b.caps = mapOf(res["agentCapabilities"])
	b.promptCaps, b.sessCaps = mapOf(b.caps["promptCapabilities"]), mapOf(b.caps["sessionCapabilities"])
	if isTruthy(mapOf(b.caps["mcpCapabilities"])["http"]) {
		b.mcpServers = httpPhone(b.mcpServers, b.env, b.home)
	}
	b.mu.Unlock()
	r = b.startSession(b.env["MTTY_AGY_RESUME"], nil)
	if (r.code == acpAuthRequired || reAuthErr.MatchString(r.err)) && b.signIn(listOf(res["authMethods"])) {
		r = b.startSession(b.env["MTTY_AGY_RESUME"], nil)
	}
	return r
}

// signIn tries the sign-in methods of the agent in their order, but none that needs a terminal or an env var. A method that
// opens a page gives its link to the app. True: one worked.
func (b *acpBridge) signIn(methods []any) bool {
	for _, x := range methods {
		m := mapOf(x)
		if typ := jstr(m["type"]); m["id"] == nil || (typ != "" && typ != "agent") {
			continue
		}
		if b.authFile != "" {
			_ = os.WriteFile(b.authFile, nil, 0o600)
		}
		if b.signInWith(m) {
			return true
		}
	}
	return false
}

func (b *acpBridge) signInWith(m map[string]any) bool {
	_, before := b.proc.errFrom(0)
	b.mu.Lock()
	id, ch := b.requestLocked("authenticate", map[string]any{"methodId": m["id"]})
	b.mu.Unlock()
	show := func(link any) {
		b.mu.Lock()
		b.emit(map[string]any{"type": "system", "subtype": "auth", "url": link, "method": cmp.Or(jstr(m["name"]), jstr(m["id"]))})
		b.mu.Unlock()
	}
	shown := ""
	defer func() {
		if shown != "" {
			show(nil)
		}
	}()
	tick := time.NewTicker(acpSignInPoll)
	defer tick.Stop()
	limit := time.After(acpSignInWait)
	for {
		select {
		case r := <-ch:
			return r.err == ""
		case <-limit:
			b.forget(id)
			return false
		case <-tick.C:
		}
		data, _ := os.ReadFile(b.authFile)
		lines := strings.Split(strings.TrimSpace(string(data)), "\n")
		link := lines[len(lines)-1]
		if link == "" { // some agents only print it
			text, _ := b.proc.errFrom(before)
			link = authURLIn(text)
		}
		if link != "" && link != shown {
			shown = link
			show(link)
		}
	}
}

// authOpener: an agent opens its sign-in page with $BROWSER or xdg-open. Both are a script that saves the link to a file. It
// gives the folder of the script, which the caller removes; "": none.
func (b *acpBridge) authOpener() string {
	dir, err := os.MkdirTemp("", "mtty-acp-auth-")
	if err != nil {
		_, _ = fmt.Fprintf(b.errw, "sign-in: %v\n", err)
		return ""
	}
	opener := filepath.Join(dir, "xdg-open")
	if err := os.WriteFile(opener, []byte("#!/bin/sh\nprintf '%s\\n' \"$1\" >> \"$MTTY_AUTH_URL_FILE\"\n"), 0o700); err != nil {
		_, _ = fmt.Fprintf(b.errw, "sign-in: %v\n", err)
		return dir
	}
	b.authFile = filepath.Join(dir, "url")
	b.env["MTTY_AUTH_URL_FILE"], b.env["BROWSER"], b.env["PATH"] = b.authFile, opener, dir+":"+b.env["PATH"]
	return dir
}

// startSession opens a session, new or resumed. The messages that came meanwhile go to it, or to the old one when it failed.
// said gives the answer of the bridge to the command that asked for it (nil: none): it stands before those messages.
func (b *acpBridge) startSession(resume string, said func(bridgeRPCResult)) bridgeRPCResult {
	b.mu.Lock()
	b.ready, b.late = false, nil
	b.mu.Unlock()
	var r bridgeRPCResult
	if resume != "" {
		r = b.loadSession(resume)
	} else {
		r = b.newSession()
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	b.loading, b.renewing = b.late != nil, false
	if said != nil {
		said(r)
	}
	if late := b.late; late != nil { // before everything that waits
		b.ops = append([]bridgeOp{{run: func() { b.finishLoad(late) }}}, b.ops...)
		b.enqueueLocked()
	}
	if b.ready = b.session != ""; b.ready {
		held := b.backlog
		b.backlog = nil
		for _, m := range held {
			b.handleLocked(m)
		}
	}
	return r
}

func (b *acpBridge) newSession() bridgeRPCResult {
	b.mu.Lock()
	old := b.session
	b.session = "" // messages wait for the new one from here on
	if old != "" {
		b.closed = append(b.closed, old)
		if b.busy {
			b.cancelPermsLocked(nil)
			b.stopTermsLocked()
			b.proc.send(map[string]any{"jsonrpc": "2.0", "method": "session/cancel", "params": map[string]any{"sessionId": old}})
			b.dropTurnLocked()
			for _, m := range slices.Backward(b.queue) { // they waited for the end of the turn
				b.backlog = slices.Insert(b.backlog, 0, map[string]any{"type": "user", "message": m})
			}
			b.queue = nil
		}
	}
	canClose := isTruthy(b.sessCaps["close"]) || mapOf(b.sessCaps["close"]) != nil
	params := b.sessionParamsLocked("")
	b.mu.Unlock()
	if old != "" && canClose {
		b.rpc("session/close", map[string]any{"sessionId": old}, acpRPCTimeout)
	}
	r := b.rpc("session/new", params, acpSessionTimeout)
	id := jstr(mapOf(r.result)["sessionId"])
	if r.err == "" && id == "" {
		r.err = "the agent gave no session"
	}
	b.mu.Lock()
	if r.err != "" {
		b.session = old
		b.closed = slices.DeleteFunc(b.closed, func(s string) bool { return s == old })
		b.mu.Unlock()
		return r
	}
	b.closed = slices.DeleteFunc(b.closed, func(s string) bool { return s == id })
	b.dropAgyLocked() // the transcript is still the old one
	b.session, b.sent = id, false
	b.mu.Unlock()
	b.openSession(mapOf(r.result), false)
	return r
}

func (b *acpBridge) transcriptPath(id string) string {
	if b.dir == "" {
		return ""
	}
	return filepath.Join(b.dir, filepath.Base(id)+".jsonl")
}

// loadSession continues an earlier chat. The agent replays the old messages first. A transcript that has the chat skips them;
// a missing or empty one gets them (a chat begun in another client). An agent with its own store (Codex, OpenCode, Hermes) has
// the turns of the terminal too, as Antigravity has when its own transcript is newer: the ones that ours misses go to its end.
func (b *acpBridge) loadSession(id string) bridgeRPCResult {
	path := b.transcriptPath(id)
	fi, err := os.Stat(path)
	b.mu.Lock()
	had := err == nil && fi.Size() > 0
	b.mergeReplay = had && b.session == "" && (b.preset.Store != "bridge" || b.agyWentOn(id, fi.ModTime()))
	b.keepReplay = path != "" && !b.notesOnly && (!had || b.mergeReplay)
	b.loading, b.replay, b.lastReplay, b.sent = true, nil, time.Time{}, true
	params := b.sessionParamsLocked(id)
	// session/resume (DeepSeek Harness) does not replay the chat.
	resumeOnly := !isTruthy(b.caps["loadSession"]) && (isTruthy(b.sessCaps["resume"]) || mapOf(b.sessCaps["resume"]) != nil)
	b.mu.Unlock()

	var r bridgeRPCResult
	if resumeOnly {
		r = b.rpc("session/resume", params, acpSessionTimeout)
	} else {
		r = b.loadCall(params)
	}
	if r.err != "" {
		return r
	}
	b.mu.Lock()
	b.session = id
	b.loading = b.late != nil
	merge := b.mergeReplay
	var replay []map[string]any
	if !b.loading || !merge { // a merge needs the whole replay
		replay, b.replay = b.replay, nil
	}
	b.mu.Unlock()
	if len(replay) > 0 && !merge {
		_ = os.MkdirAll(b.dir, 0o700)
		_ = os.WriteFile(path, nil, 0o600)
	}
	b.openSession(mapOf(r.result), true)
	b.mu.Lock()
	b.writeReplayLocked(replay)
	b.lostKidsLocked()
	b.mu.Unlock()
	b.openCodeContext(id)
	b.reopenAgy()
	return r
}

func (b *acpBridge) writeReplayLocked(replay []map[string]any) {
	if !b.mergeReplay {
		acpReplay(replay, b.lineLocked)
		return
	}
	type line struct {
		typ     string
		content any
	}
	var lines []line
	acpReplay(replay, func(typ string, content any) { lines = append(lines, line{typ, content}) })
	plain := func(s string) string { return strings.Join(strings.Fields(s), "") }
	var said []string // the messages of the user in the replay, and the line of each
	var at []int
	for i, l := range lines {
		if text, ok := l.content.(string); ok && l.typ == "user" {
			said, at = append(said, plain(text)), append(at, i)
		}
	}
	var have []string // the ones of the transcript
	if f, err := os.Open(b.transcriptPath(b.session)); err == nil {
		eachLine(f, func(data []byte) bool {
			var l map[string]any
			if json.Unmarshal(data, &l) == nil && l["type"] == "user" {
				if text, ok := mapOf(l["message"])["content"].(string); ok {
					if name, _ := acpSlashOf(text); name == "" {
						have = append(have, plain(text))
					}
				}
			}
			return true
		})
		_ = f.Close()
	}
	for _, l := range lines[missingFrom(have, said, append(at, len(lines))):] {
		b.lineLocked(l.typ, l.content)
	}
}

// missingFrom gives the start of what comes after the last message that both have. at holds the start of each message of said,
// and the end. The same text can come twice: the place with the most equal messages before it is the right one. A message of
// have that the agent never took is not in said.
func missingFrom(have, said []string, at []int) int {
	for ; len(have) > 0; have = have[:len(have)-1] {
		best, from := 0, 0
		for i := range said {
			n := 0
			for n <= i && n < len(have) && said[i-n] == have[len(have)-1-n] {
				n++
			}
			if n > best {
				best, from = n, at[i+1]
			}
		}
		if best > 0 {
			return from
		}
	}
	return 0
}

// loadCall sends session/load. An agent that replays the chat and then never answers still opens it: after a quiet time. The
// answer stays awaited then (finishLoad). A replay that runs has no other limit: a long chat takes its time.
func (b *acpBridge) loadCall(params map[string]any) bridgeRPCResult {
	limit := envDuration(b.env, "MTTY_ACP_RPC_TIMEOUT_MS", acpSessionTimeout)
	idle := envDuration(b.env, "MTTY_ACP_LOAD_IDLE_MS", acpLoadIdle)
	b.mu.Lock()
	id, ch := b.requestLocked("session/load", params)
	b.mu.Unlock()
	if r, ok := b.awaitLoad(ch, limit, idle); ok {
		return r
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.lastReplay.IsZero() {
		delete(b.pending, id)
		return bridgeRPCResult{err: fmt.Sprintf("session/load timed out after %dms", limit.Milliseconds())}
	}
	b.late = &acpLateLoad{id, ch}
	return bridgeRPCResult{result: map[string]any{}}
}

// awaitLoad waits for the answer of session/load. False: no replay came in the limit, or none any more for the idle time.
func (b *acpBridge) awaitLoad(ch chan bridgeRPCResult, limit, idle time.Duration) (bridgeRPCResult, bool) {
	start := time.Now()
	tick := time.NewTicker(min(idle/4+time.Millisecond, time.Second))
	defer tick.Stop()
	for {
		select {
		case r := <-ch:
			return r, true
		case <-tick.C:
			b.mu.Lock()
			last := b.lastReplay
			b.mu.Unlock()
			if (last.IsZero() && time.Since(start) > limit) || (!last.IsZero() && time.Since(last) > idle) {
				return bridgeRPCResult{}, false
			}
		}
	}
}

// finishLoad waits for a late answer of session/load. Until then every update is replay, and the messages wait: nothing else
// tells old text from a reply. An agent that stays quiet for the whole limit never answers.
func (b *acpBridge) finishLoad(late *acpLateLoad) {
	limit := envDuration(b.env, "MTTY_ACP_RPC_TIMEOUT_MS", acpSessionTimeout)
	r, ok := b.awaitLoad(late.ch, limit, limit)
	b.mu.Lock()
	delete(b.pending, late.id)
	b.late, b.loading = nil, false
	b.writeReplayLocked(b.replay)
	b.replay = nil
	b.mu.Unlock()
	if r.err != "" {
		_, _ = fmt.Fprintf(b.errw, "session/load: %s\n", r.err)
	} else if ok {
		b.openSession(mapOf(r.result), true) // the modes, the models and the levels come only with the answer
	}
}

// openSession takes what the answer says, sets the wanted model, mode and level, and tells the app.
func (b *acpBridge) openSession(r map[string]any, resumed bool) {
	b.mu.Lock()
	b.modes, b.effortOpt = acpModes(r), configSelect(r["configOptions"], "thought_level")
	b.hasOptions = listOf(r["configOptions"]) != nil
	b.planOpt = configSelect(r["configOptions"], b.preset.PlanOption)
	if m := acpModels(r); len(m.ids) > 0 || b.models == nil {
		b.models = m
	}
	if len(b.models.ids) > 0 {
		var order []string
		if b.effortOpt != nil {
			order = b.effortOpt.ids
		}
		flat := modelEfforts(r, b.models, order)
		if b.flatEfforts = flat != nil; b.flatEfforts {
			b.efforts = flat
		}
	}
	b.learnEffortsLocked()
	b.noteWindowsLocked(mapOf(r["models"])["availableModels"])
	b.ctxUsed, b.ctxSize, b.ctxCached = 0, 0, 0
	b.saveModelsLocked()
	want := b.model
	if want == "" {
		b.model = b.models.current
	}
	if b.transcript != nil {
		_ = b.transcript.Close()
		b.transcript = nil
	}
	if path := b.transcriptPath(b.session); path != "" {
		_ = os.MkdirAll(b.dir, 0o700)
		f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
		if err != nil {
			_, _ = fmt.Fprintf(b.errw, "transcript %s: %v\n", path, err)
		} else {
			b.transcript = f
		}
	}
	mode, effort := b.wantMode, b.wantEffort
	b.mu.Unlock()

	warn := func(what, err string) {
		if err != "" {
			_, _ = fmt.Fprintf(b.errw, "%s: %s\n", what, err)
		}
	}
	if want != "" {
		if err := b.setModel(want); err != "" {
			b.mu.Lock()
			b.modelFailedLocked(want, err)
			b.mu.Unlock()
		}
	}
	if mode != "" {
		if err := b.setMode(mode); err != "" {
			b.mu.Lock()
			b.modeFailedLocked(mode, err)
			b.mu.Unlock()
		}
	}
	if effort != "" {
		warn("set_effort", b.setEffort(effort))
	}

	b.mu.Lock()
	defer b.mu.Unlock()
	hints := make([]any, 0, len(acpSlashCmds))
	for _, c := range acpSlashCmds {
		hints = append(hints, map[string]any{"name": c[0], "description": c[1]})
	}
	servers := []any{}
	for _, s := range b.mcpServers {
		servers = append(servers, map[string]any{"name": mapOf(s)["name"], "status": "connected"})
	}
	init := map[string]any{
		"type": "system", "subtype": "init", "session_id": b.session, "model": b.model, "permissionMode": b.shownModeLocked(), "modes": b.modeListLocked(),
		"slash_commands": hints, "tools": []any{}, "mcp_servers": servers,
	}
	if b.effortOpt != nil {
		init["effort"] = b.effortOpt.current
	}
	init["efforts"] = b.levelsLocked()
	b.emit(init)
	b.metaLocked()
	if !resumed {
		b.contextLocked(0)
	}
}

func (b *acpBridge) noteWindowsLocked(models any) {
	for _, x := range listOf(models) {
		m := mapOf(x)
		if w, _ := mapOf(m["_meta"])["totalContextTokens"].(float64); w > 0 {
			b.windows[jstr(m["modelId"])] = w
		}
	}
}

// levelsLocked are the levels of the model in use. nil: the agent did not tell.
func (b *acpBridge) levelsLocked() any {
	if b.flatEfforts && b.models != nil {
		if l, ok := b.efforts[b.models.current]; ok {
			return l
		}
	}
	if b.effortOpt != nil {
		return levelNames(b.effortOpt.ids)
	}
	if b.hasOptions {
		return []string{}
	}
	return nil
}

// learnEffortsLocked keeps the levels that the session has now for its model.
func (b *acpBridge) learnEffortsLocked() {
	l, ok := b.levelsLocked().([]string)
	if !ok || b.flatEfforts || b.models == nil || b.models.current == "" {
		return
	}
	if old, ok := b.efforts[b.models.current]; ok && slices.Equal(old, l) {
		return
	}
	if b.efforts == nil {
		b.efforts = map[string][]string{}
	}
	b.efforts[b.models.current] = l
	b.saveModelsLocked()
}

// saveModelsLocked writes the model list for the app: there is no other way to ask the agent for it.
func (b *acpBridge) saveModelsLocked() {
	if b.modelsFile == "" || b.models == nil || len(b.models.ids) == 0 {
		return
	}
	list := make([]any, len(b.models.ids))
	for i, id := range b.models.ids {
		m := map[string]any{"id": id, "name": b.models.names[i]}
		if e, ok := b.efforts[id]; ok {
			m["efforts"], m["told"] = e, true
		}
		if w := b.windows[id]; w > 0 {
			m["contextWindow"] = w
		}
		list[i] = m
	}
	// Two chats write it and mttyd reads it: never half a file.
	_ = ceWriteJSONAtomic(b.modelsFile, list)
}

func (b *acpBridge) takeOptionsLocked(options any) {
	if listOf(options) == nil {
		return
	}
	m := configSelect(options, "model")
	if m != nil {
		b.models, b.model = m, cmp.Or(m.current, b.model)
	}
	if m := configSelect(options, "mode"); m != nil && b.modes != nil && b.modes.config != "" {
		b.modes = m
	}
	b.effortOpt, b.hasOptions = configSelect(options, "thought_level"), true
	if m != nil { // else the answer to a change of the model can still be on its way: the end of the turn tells (emitTurnLocked)
		b.learnEffortsLocked()
	}
	if p := configSelect(options, b.preset.PlanOption); p != nil {
		b.planOpt = p
	}
}

// afterPlanLocked is the mode after an approved plan: the one beside a plan switch (Codex), else the first of the agent.
func (b *acpBridge) afterPlanLocked() string {
	if b.modes == nil {
		return "default"
	}
	if b.modes.current != "plan" {
		return b.modes.current
	}
	for _, m := range agentModeTable[b.preset.Key] {
		if m.ID != "plan" && b.modes.index(m.ID) >= 0 {
			return m.ID
		}
	}
	i := slices.IndexFunc(b.modes.ids, func(id string) bool { return id != "plan" })
	return b.modes.ids[max(i, 0)]
}

// modeListLocked are the modes of the agent: its own list, with those that it takes only at its start.
func (b *acpBridge) modeListLocked() []any {
	list := []any{}
	table := agentModeTable[b.preset.Key]
	add := func(id, name string) {
		m := agentMode{ID: id, Name: name}
		if known := modeByID(table, id); known != nil {
			m.Kind = known.Kind
		}
		list = append(list, m)
	}
	if b.modes != nil {
		for i, id := range b.modes.ids {
			add(id, b.modes.names[i])
		}
	}
	for _, m := range table {
		if m.Start || m.ID == "plan" && b.planOpt != nil {
			add(m.ID, m.Name)
		}
	}
	return list
}

func (b *acpBridge) shownModeLocked() string {
	switch {
	case b.bypass:
		return "bypassPermissions"
	case b.start != nil:
		return b.start.ID
	case b.planOpt != nil && b.planOpt.current == "plan":
		return "plan"
	case b.modes != nil:
		return b.modes.current
	}
	if l := agentModeTable[b.preset.Key]; len(l) > 0 && l[0].Start { // it names none: it runs in its first
		return l[0].ID
	}
	return ""
}

func (b *acpBridge) metaLocked() {
	if b.notesOnly || b.model == "" {
		return
	}
	m := map[string]any{"type": "mtty-meta", "model": b.model}
	if b.effortOpt != nil {
		m["effort"] = b.effortOpt.current
	}
	b.appendLocked(m)
}

func (b *acpBridge) statusLocked() {
	b.metaLocked()
	o := map[string]any{"type": "system", "subtype": "status", "permissionMode": b.shownModeLocked(), "modes": b.modeListLocked(), "effort": nil, "efforts": b.levelsLocked()}
	if b.model != "" {
		o["model"] = b.model
	}
	if b.effortOpt != nil {
		o["effort"] = b.effortOpt.current
	}
	b.emit(o)
}

func (b *acpBridge) windowLocked() float64 { return cmp.Or(b.windows[b.model], b.ctxSize) }

func (b *acpBridge) contextLocked(used float64) {
	if size := b.windowLocked(); b.model != "" && size > 0 {
		b.emit(map[string]any{"type": "system", "subtype": "context", "model": b.model, "used": used, "size": size, "cached": b.ctxCached})
	}
}

// setOption changes a config option. The answer can bring new options: another model has other levels.
func (b *acpBridge) setOption(config string, value any) string {
	b.mu.Lock()
	session := b.session
	b.mu.Unlock()
	r := b.rpc("session/set_config_option", map[string]any{"sessionId": session, "configId": config, "value": value}, acpRPCTimeout)
	if r.err == "" {
		b.mu.Lock()
		b.takeOptionsLocked(mapOf(r.result)["configOptions"])
		b.mu.Unlock()
	}
	return r.err
}

func (b *acpBridge) setModel(id string) string {
	b.mu.Lock()
	target, effort := splitModelEffort(id, b.models)
	if b.models != nil && b.models.current == target {
		b.model = target
		b.mu.Unlock()
	} else {
		config, session := "", b.session
		value := any(target)
		if b.models != nil {
			config = b.models.config
			if i := b.models.index(target); i >= 0 && config != "" {
				value = b.models.values[i]
			}
		}
		b.mu.Unlock()
		err := ""
		if config != "" {
			err = b.setOption(config, value)
		} else {
			err = b.rpc("session/set_model", map[string]any{"sessionId": session, "modelId": target}, acpRPCTimeout).err
		}
		b.mu.Lock()
		if err != "" {
			// The old model still runs: do not show the wanted one.
			if b.models != nil && b.models.current != "" {
				b.model = b.models.current
			}
			b.mu.Unlock()
			return err
		}
		b.model = target
		if b.models != nil {
			b.models.current = target
		}
		b.mu.Unlock()
	}
	if effort != "" {
		return b.setEffort(effort)
	}
	return ""
}

// setMode: "bypass" is that of a delegate, the others are modes of the agent. A mode that the agent does
// not have changes nothing, and the status tells the app the mode that holds.
func (b *acpBridge) setMode(mode string) string {
	b.mu.Lock()
	b.wantMode, b.bypass = mode, mode == "bypass"
	if b.bypass { // the cards that wait are allowed now
		for key, p := range b.perms {
			b.replyLocked(p.rpcID, map[string]any{"result": permissionOutcome(permissionPick(p.options, true, false))})
			b.emit(map[string]any{"type": "control_cancel_request", "request_id": key})
			delete(b.perms, key)
		}
		mode = "default" // the agent leaves plan mode too
	}
	if plan := b.planOpt; plan != nil { // plan mode as a switch of its own (Codex)
		value := "default"
		if mode == "plan" {
			value, mode = "plan", "default"
		}
		if i := plan.index(value); i >= 0 && plan.current != value {
			b.mu.Unlock()
			if err := b.setOption(plan.config, plan.values[i]); err != "" {
				return err
			}
			b.mu.Lock()
			if b.planOpt != nil {
				b.planOpt.current = value
			}
		}
	}
	id, session := b.modes.modeID(mode), b.session
	if id == "" || b.modes == nil || b.modes.current == id {
		b.mu.Unlock()
		return ""
	}
	config := b.modes.config
	b.mu.Unlock()
	err := ""
	if config != "" {
		err = b.setOption(config, id)
	} else {
		err = b.rpc("session/set_mode", map[string]any{"sessionId": session, "modeId": id}, acpRPCTimeout).err
	}
	if err == "" {
		b.mu.Lock()
		if b.modes != nil {
			b.modes.current = id
		}
		b.mu.Unlock()
	}
	return err
}

// modeFailedLocked tells the user that the mode did not change: the next message runs in the old one.
func (b *acpBridge) modeFailedLocked(mode, err string) {
	_, _ = fmt.Fprintf(b.errw, "set_mode: %s\n", err)
	b.lineLocked("assistant", []any{map[string]any{"type": "text", "text": fmt.Sprintf("The agent did not change to the mode %s: %s. The mode is still %s.", mode, err, b.shownModeLocked())}})
}

// modelFailedLocked tells the user that the chat runs on another model than the one they picked.
func (b *acpBridge) modelFailedLocked(model, err string) {
	_, _ = fmt.Fprintf(b.errw, "set_model: %s\n", err)
	b.lineLocked("assistant", []any{map[string]any{"type": "text", "text": fmt.Sprintf("The agent did not take the model %s. This chat runs on %s.", model, cmp.Or(b.model, "its default model"))}})
}

func (b *acpBridge) setEffort(level string) string {
	b.mu.Lock()
	b.wantEffort = level
	opt := b.effortOpt
	i := opt.effortIndex(level)
	if i < 0 || opt.current == opt.ids[i] {
		b.mu.Unlock()
		return ""
	}
	b.mu.Unlock()
	err := b.setOption(opt.config, opt.values[i])
	if err == "" {
		b.mu.Lock()
		if b.effortOpt == opt { // no new options came
			opt.current = opt.ids[i]
		}
		b.mu.Unlock()
	}
	return err
}

// ---- the ordered queue ----

func (b *acpBridge) enqueueLocked(ops ...bridgeOp) {
	b.ops = append(b.ops, ops...)
	if !b.opsRunning && len(b.ops) > 0 {
		b.opsRunning = true
		go b.runOps()
	}
}

func (b *acpBridge) runOps() {
	b.mu.Lock()
	defer b.mu.Unlock()
	for len(b.ops) > 0 {
		op := b.ops[0]
		b.ops = b.ops[1:]
		if op.run == nil { // with mu held: a Stop finds the message in the queue or in a turn
			b.sendLocked(op.message)
			continue
		}
		b.mu.Unlock()
		op.run()
		b.mu.Lock()
	}
	b.opsRunning = false
}

// dropMessagesLocked: a Stop takes back the messages that wait, for a setter or for the end of a turn that never came. True: there were some.
func (b *acpBridge) dropMessagesLocked() bool {
	held := b.queue
	b.queue = nil
	b.ops = slices.DeleteFunc(b.ops, func(op bridgeOp) bool {
		if op.message != nil {
			held = append(held, op.message)
		}
		return op.message != nil
	})
	for _, m := range held {
		b.sayLocked(extractUserText(m["content"]), bridgeDropped)
	}
	return len(held) > 0
}

const bridgeDropped = "Stopped before the message was sent."

// ---- a turn ----

// acpSlashOf gives the command of the bridge in a message, or "".
func acpSlashOf(text string) (name, rest string) {
	m := reSlashCmd.FindStringSubmatch(strings.TrimSpace(text))
	if m == nil || !slices.ContainsFunc(acpSlashCmds, func(c [2]string) bool { return c[0] == m[1] }) {
		return "", ""
	}
	return m[1], strings.TrimSpace(m[2])
}

func (b *acpBridge) sendLocked(message map[string]any) {
	content := message["content"]
	// A message during a turn goes in at once only when the agent can steer. After a Stop it waits for the end of the stopped
	// turn: as a part of it, it would be cancelled too.
	if b.busy && (b.cancelTimer != nil || !b.preset.Steer) {
		b.queue = append(b.queue, message)
		return
	}
	prompt := acpPromptOf(content, b.promptCaps)
	if len(prompt) == 0 {
		b.noTurnLocked()
		return
	}
	steering := b.busy
	b.busy, b.sent, b.ownTurn = true, true, false
	b.inFlight++
	if b.idleTimer != nil {
		b.idleTimer.Stop()
		b.idleTimer = nil
	}
	b.flushLocked()
	if !steering {
		b.turnGen++
		b.planID = ""
		maps.DeleteFunc(b.tools, func(_ string, call map[string]any) bool { return acpDone(call) })
	}
	// The message goes into the transcript too: the chat shows it after a reload, and History takes its title from it.
	var said []string
	for _, x := range prompt {
		if p := mapOf(x); p["type"] == "text" {
			said = append(said, jstr(p["text"]))
		}
	}
	if len(said) > 0 {
		b.logLocked("user", strings.Join(said, "\n"))
	} else {
		b.logLocked("user", content) // only pictures: the chat shows them from here
	}
	if !steering {
		b.emitEvent(map[string]any{"type": "message_start"})
	}
	gen := b.turnGen
	_, ch := b.requestLocked("session/prompt", map[string]any{"sessionId": b.session, "prompt": prompt})
	go func() {
		r := <-ch
		b.mu.Lock()
		defer b.mu.Unlock()
		b.endPromptLocked(gen, r)
	}()
}

func (b *acpBridge) endPromptLocked(gen int, r bridgeRPCResult) {
	if gen != b.turnGen || !b.busy { // the Stop timer ended this turn already
		return
	}
	b.inFlight--
	if b.inFlight > 0 {
		// Another prompt owns the turn. A refused one must still be seen.
		if r.err != "" && b.cancelTimer == nil {
			b.flushLocked()
			b.lineLocked("assistant", []any{map[string]any{"type": "text", "text": "The agent refused a message: " + r.err}})
			b.endLiveLocked()
		}
		return
	}
	stopped := b.cancelTimer != nil
	if stopped {
		b.cancelTimer.Stop()
		b.cancelTimer = nil
	}
	last := b.text.String()
	b.flushLocked()
	b.cancelPermsLocked(func(p acpPendingPerm) bool { return p.kid == "" }) // a background subagent works on
	res := mapOf(r.result)
	reason := jstr(res["stopReason"])
	switch {
	case r.err != "":
		b.closeToolsLocked("The turn failed before this ended")
	case stopped || reason == "cancelled":
		b.closeToolsLocked("Stopped")
	}
	if stopped || reason == "cancelled" {
		b.stopKidsLocked()
	}
	b.busy = false
	if r.err != "" {
		msg := signInError(failedTurnText(r.err, last), b.preset.Name)
		if b.noOutput {
			if tail := b.proc.errTail(); tail != "" && !strings.Contains(msg, tail) {
				msg += "\n\n" + tail
			}
		}
		o := map[string]any{"type": "result", "subtype": "error", "is_error": true, "result": msg, "session_id": b.session}
		if stopped {
			o["stop_reason"] = "cancelled"
		}
		b.emit(o)
	} else {
		b.emitTurnLocked(res, reason)
		go b.openCodeContext(b.session)
		b.openAsksLocked()
	}
	if len(b.queue) > 0 {
		next := b.queue[0]
		b.queue = b.queue[1:]
		if b.ready { // at once: a newer message in the ordered queue must not pass it
			b.closeAsksLocked()
			b.sendLocked(next)
		} else {
			b.handleLocked(map[string]any{"type": "user", "message": next})
		}
	}
}

func (b *acpBridge) emitTurnLocked(res map[string]any, reason string) {
	b.learnEffortsLocked()
	u := mapOf(res["usage"])
	if u == nil {
		u = mapOf(mapOf(res["_meta"])["usage"])
	}
	n := func(keys ...string) float64 {
		for _, k := range keys {
			if v, _ := u[k].(float64); v != 0 {
				return v
			}
		}
		return 0
	}
	usage := map[string]any{
		"input_tokens": n("inputTokens"), "cache_read_input_tokens": n("cachedReadTokens"),
		"cache_creation_input_tokens": n("cachedWriteTokens", "cacheCreationTokens"), "output_tokens": n("outputTokens"),
	}
	// The usage of a turn sums every call of it. The context is what the last call read.
	if b.ctxUsed > 0 {
		usage["input_tokens"], usage["cache_read_input_tokens"], usage["cache_creation_input_tokens"] = b.ctxUsed, 0, 0
	}
	b.emit(map[string]any{"type": "assistant", "message": map[string]any{"role": "assistant", "content": []any{}, "usage": usage}})
	o := map[string]any{"type": "result", "subtype": "success", "is_error": false, "result": "", "session_id": b.session, "total_cost_usd": 0, "usage": map[string]any{}}
	if reason != "" {
		o["stop_reason"] = reason
	}
	if size := b.windowLocked(); size > 0 && b.model != "" {
		o["modelUsage"] = map[string]any{b.model: map[string]any{"contextWindow": size}}
	}
	b.emit(o)
}

// dropTurnLocked ends the turn here, whatever the agent still does.
func (b *acpBridge) dropTurnLocked() {
	if b.cancelTimer != nil {
		b.cancelTimer.Stop()
		b.cancelTimer = nil
	}
	b.turnGen++
	b.busy, b.inFlight = false, 0
	b.flushLocked()
	b.closeToolsLocked("Stopped")
	b.stopKidsLocked()
}

// stopLocked cancels the turn. An agent that does not end it in time is ended, else the chat works for ever.
func (b *acpBridge) stopLocked() {
	if !b.busy {
		if len(b.backgroundKidsLocked()) > 0 {
			b.proc.send(map[string]any{"jsonrpc": "2.0", "method": "session/cancel", "params": map[string]any{"sessionId": b.session}})
			b.stopKidsLocked()
		}
		if b.dropMessagesLocked() {
			b.noTurnLocked()
		}
		return
	}
	if b.cancelTimer != nil {
		return
	}
	b.proc.send(map[string]any{"jsonrpc": "2.0", "method": "session/cancel", "params": map[string]any{"sessionId": b.session}})
	b.cancelPermsLocked(nil)
	b.stopTermsLocked()
	gen := b.turnGen
	b.cancelTimer = time.AfterFunc(envDuration(b.env, "MTTY_ACP_CANCEL_TIMEOUT_MS", acpCancelTimeout), func() {
		b.mu.Lock()
		if !b.busy || b.turnGen != gen {
			b.mu.Unlock()
			return
		}
		b.dropTurnLocked()
		b.dropMessagesLocked()
		b.emit(map[string]any{"type": "result", "subtype": "error", "is_error": true, "stop_reason": "cancelled", "session_id": b.session, "result": "Interrupted (agent did not respond to cancel)"})
		b.mu.Unlock()
		b.exit(1)
	})
}

func (b *acpBridge) startSlashLocked(name, rest string) {
	echo := strings.TrimSpace("/" + name + " " + rest)
	b.enqueueLocked(bridgeOp{run: func() {
		if name == "new" {
			b.mu.Lock()
			b.closeAsksLocked()
			b.flushLocked()
			b.ready, b.renewing = false, true
			b.mu.Unlock()
			b.startSession("", func(r bridgeRPCResult) {
				text := "A new conversation started."
				if r.err != "" {
					text = "The command failed: " + r.err
				}
				b.sayLocked(echo, text)
				b.noTurnLocked()
			})
			return
		}
		text := b.slash(name, rest)
		b.mu.Lock()
		defer b.mu.Unlock()
		b.sayLocked(echo, text)
		b.noTurnLocked()
	}})
}

func (b *acpBridge) slash(name, rest string) string {
	failed := func(err string) string { return "The command failed: " + err }
	switch name {
	case "model":
		b.mu.Lock()
		models, now := b.models, b.model
		b.mu.Unlock()
		if rest == "" {
			var lines []string
			if models != nil {
				for i, id := range models.ids {
					lines = append(lines, fmt.Sprintf("- `%s`: %s", id, models.names[i]))
				}
			}
			return fmt.Sprintf("**Models** (now %s)\n\n%s", now, strings.Join(lines, "\n"))
		}
		if models != nil { // the name of a model works too
			if i := slices.Index(models.names, rest); i >= 0 {
				rest = models.ids[i]
			}
		}
		err := b.setModel(rest)
		b.mu.Lock()
		defer b.mu.Unlock()
		b.statusLocked()
		if err != "" {
			return failed(err)
		}
		return "Model: " + b.model
	case "status":
		b.mu.Lock()
		defer b.mu.Unlock()
		return fmt.Sprintf("**Status**\n\n- Model: %s\n- Session: `%s`\n- Folder: `%s`", b.model, b.session, b.cwd)
	case "add-dir":
		return b.addDir(rest)
	case "help":
		lines := make([]string, 0, len(acpSlashCmds))
		for _, c := range acpSlashCmds {
			lines = append(lines, fmt.Sprintf("- `/%s`: %s", c[0], c[1]))
		}
		return "**Commands**\n\n" + strings.Join(lines, "\n")
	}
	return "Unknown command: /" + name
}

func (b *acpBridge) addDir(rest string) string {
	if rest == "" {
		text := "Give a folder: `/add-dir ~/projects/other`."
		b.mu.Lock()
		defer b.mu.Unlock()
		if len(b.extraDirs) > 0 {
			text += "\n\nNow: `" + strings.Join(b.extraDirs, "`, `") + "`"
		}
		return text
	}
	dir := rest
	if dir == "~" || strings.HasPrefix(dir, "~/") {
		dir = b.home + dir[1:]
	}
	if !filepath.IsAbs(dir) {
		dir = filepath.Join(b.cwd, dir)
	}
	dir = filepath.Clean(dir)
	b.mu.Lock()
	can := isTruthy(b.sessCaps["additionalDirectories"]) || mapOf(b.sessCaps["additionalDirectories"]) != nil
	busy, sent, session := b.busy, b.sent, b.session
	b.mu.Unlock()
	switch fi, err := os.Stat(dir); {
	case !can:
		return "This agent cannot use more folders."
	case err != nil || !fi.IsDir():
		return "No such folder: `" + dir + "`"
	case busy:
		return "Wait for the reply to end, then add the folder."
	}
	b.mu.Lock()
	if !slices.Contains(b.extraDirs, dir) {
		b.extraDirs = append(b.extraDirs, dir)
	}
	b.mu.Unlock()
	if !sent { // a chat with no turn has nothing to load
		session = ""
	}
	if r := b.startSession(session, nil); r.err != "" {
		return "The command failed: " + r.err
	}
	return "Folder added: `" + dir + "`"
}

// ---- the input from mttyd ----

func controlDone(m map[string]any) map[string]any {
	resp := map[string]any{"subtype": "success", "response": map[string]any{}}
	if id, ok := m["request_id"]; ok {
		resp["request_id"] = id
	}
	return map[string]any{"type": "control_response", "response": resp}
}

// setLocked puts a setter into the ordered queue: it waits for the agent, and the messages after it wait for it.
func (b *acpBridge) setLocked(what, value string, fn func(string) string) {
	if value == "" {
		return
	}
	b.enqueueLocked(bridgeOp{run: func() {
		err := fn(value)
		b.mu.Lock()
		defer b.mu.Unlock()
		if err != "" && what == "set_mode" {
			b.modeFailedLocked(value, err)
		} else if err != "" {
			_, _ = fmt.Fprintf(b.errw, "%s: %s\n", what, err)
		}
		b.statusLocked() // what holds now, also after a refusal
	}})
}

func (b *acpBridge) hasLiveTermLocked(toolID string) bool {
	if toolID == "" {
		return false
	}
	for _, t := range b.terms {
		if t.tool == toolID && t.exit == nil {
			return true
		}
	}
	return false
}

// skipToolLocked kills the client-managed terminal of a running step so the command exits and the agent can go on.
func (b *acpBridge) skipToolLocked(toolID string) {
	if toolID == "" {
		return
	}
	for _, t := range b.terms {
		if t.tool == toolID && t.exit == nil {
			t.kill()
		}
	}
}

func (b *acpBridge) controlLocked(m map[string]any) {
	req := mapOf(m["request"])
	switch sub := jstr(req["subtype"]); sub {
	case "interrupt":
		b.stopLocked()
	case "skip_tool":
		b.skipToolLocked(jstr(req["tool_use_id"]))
	case "set_model":
		b.setLocked(sub, jstr(req["model"]), b.setModel)
	case "set_effort":
		b.setLocked(sub, jstr(req["effort"]), b.setEffort)
	case "set_mode", "set_permission_mode":
		mode := jstr(req["mode"])
		if mode != "" && mode != "bypass" {
			b.bypass = false // at once, also for the turn that runs
		}
		b.setLocked("set_mode", mode, b.setMode)
	case "slash":
		if cmd := jstr(req["command"]); cmd != "" {
			b.startSlashLocked(cmd, strings.TrimSpace(jstr(req["args"])))
		}
	}
	b.emit(controlDone(m))
}

func (b *acpBridge) handleLocked(m map[string]any) {
	if !b.ready {
		if b.renewing {
			// The old turn is over: its permission answer has no request, and a Stop has nothing to stop.
			if m["type"] == "control_response" {
				return
			}
			if m["type"] == "control_request" && mapOf(m["request"])["subtype"] == "interrupt" {
				b.emit(controlDone(m))
				return
			}
		}
		b.backlog = append(b.backlog, m)
		return
	}
	switch m["type"] {
	case "user":
		b.closeAsksLocked()
		msg := mapOf(m["message"])
		if name, rest := acpSlashOf(extractUserText(msg["content"])); name != "" {
			b.startSlashLocked(name, rest)
		} else {
			b.enqueueLocked(bridgeOp{message: msg})
		}
	case "control_request":
		b.controlLocked(m)
	case "control_response":
		b.answerLocked(m)
	}
}

func bridgeNow() string { return time.Now().UTC().Format("2006-01-02T15:04:05.000Z") }

// acpCommand gives the program, the arguments and the environment of the agent. env gets the keys of mtty for it.
func acpCommand(preset acpPreset, env map[string]string, home string) (string, []string, error) {
	confDir := filepath.Join(home, ".config", "mtty")
	script := ""
	if p := filepath.Join(confDir, preset.Script); preset.Script != "" && pathExists(p) {
		script = p
	}
	own := env["MTTY_AGY_COMMAND"]
	name := preset.Program
	switch npm := filepath.Join(home, ".local", "lib", "node_modules", preset.NpmPkg, preset.NpmMain); {
	case own != "":
		name = own
	case script != "":
		name = "sh"
	case preset.NpmPkg != "" && pathExists(npm):
		name = npm
	}
	var args []string
	if raw, ok := env["MTTY_AGY_ARGS"]; ok {
		parsed, err := splitShellWords(raw)
		if err != nil {
			return "", nil, fmt.Errorf("bad MTTY_AGY_ARGS: %w", err)
		}
		args = parsed
	} else {
		if script != "" && own == "" {
			args = append(args, script)
		}
		args = append(args, preset.Args...)
		if m := startModeOf(preset.Key, env["MTTY_AGY_MODE"]); m != nil {
			args = slices.Insert(args, len(args)-1, m.flags...)
		}
	}
	if strings.HasSuffix(name, ".js") || strings.HasSuffix(name, ".mjs") {
		args = append([]string{name}, args...)
		name = "node"
	}
	for _, ef := range preset.EnvFiles {
		if data, err := os.ReadFile(filepath.Join(confDir, ef+".env")); err == nil {
			for _, kv := range parseEnvFile(string(data)) {
				env[kv[0]] = kv[1]
			}
		}
	}
	for _, kv := range preset.Env {
		env[kv[0]] = expandHomeVar(kv[1], home)
	}
	var path []string
	for _, pd := range preset.PathDirs {
		path = append(path, expandHomeVar(pd, home))
	}
	path = append(path, filepath.Join(home, ".local", "bin"))
	if p := env["PATH"]; p != "" {
		path = append(path, p)
	}
	env["PATH"] = strings.Join(path, ":")
	// exec looks in the PATH of the bridge, but the program is on the PATH that the agent gets.
	return lookPath(env, name), args, nil
}

func runACPBridge([]string) int {
	cwd, err := os.Getwd()
	if err != nil {
		cwd = "/"
	}
	sig := make(chan os.Signal, 2)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGHUP, syscall.SIGINT)
	return acpBridgeMain(envMap(), cwd, os.Stdin, os.Stdout, os.Stderr, sig)
}

// acpBridgeMain runs the bridge until the agent, the input or a signal ends it. It returns the exit code.
func acpBridgeMain(env map[string]string, cwd string, in io.Reader, out, errw io.Writer, sig <-chan os.Signal) int {
	preset := acpPresetFor(cmp.Or(env["MTTY_ACP_AGENT"], "antigravity"))
	home := cmp.Or(env["HOME"], "/root")
	b := &acpBridge{
		preset: preset, env: env, cwd: cwd, home: home, out: out, errw: errw,
		dir: env["MTTY_TRANSCRIPT_DIR"], notesOnly: env["MTTY_AGY_NOTES_ONLY"] == "1", modelsFile: env["MTTY_AGY_MODELS"],
		model: env["MTTY_AGY_MODEL"], wantMode: env["MTTY_AGY_MODE"], wantEffort: env["MTTY_AGY_EFFORT"],
		pending: map[int64]chan bridgeRPCResult{}, perms: map[string]acpPendingPerm{}, tools: map[string]map[string]any{},
		quiet: map[string]bool{}, windows: map[string]float64{}, exitCh: make(chan int, 1),
		termEnv: maps.Clone(env), termGroups: map[int]bool{}, liveTools: map[string]bool{}, subs: map[string]bool{}, done: make(chan struct{}),
	}
	b.bypass = b.wantMode == "bypass"
	b.start = startModeOf(preset.Key, b.wantMode)
	b.mcpServers = acpMCPServers(ceReadJSONMap(env["MTTY_AGY_MCP"]))
	// The servers of the user come after the tools of mtty, which win a name.
	for _, s := range acpMCPServers(ceReadJSONMap(filepath.Join(home, ".config", "mtty", "agy-mcp.json"))) {
		if !slices.ContainsFunc(b.mcpServers, func(o any) bool { return mapOf(o)["name"] == mapOf(s)["name"] }) {
			b.mcpServers = append(b.mcpServers, s)
		}
	}
	// The sizes and the levels of earlier chats fill what the agent does not say at the start.
	kept := readModelFile(b.modelsFile)
	b.efforts = learnedEfforts(kept)
	for _, m := range kept {
		if w, _ := m["contextWindow"].(float64); w > 0 {
			b.windows[m.Str("id")] = w
		}
	}
	fail := func(msg string) int {
		b.mu.Lock()
		defer b.mu.Unlock()
		b.emit(map[string]any{"type": "result", "subtype": "error", "is_error": true, "result": msg})
		return 1
	}
	if preset.Key == "opencode" {
		openCodePort(home)
	}
	name, args, err := acpCommand(preset, env, home)
	if err != nil {
		return fail(preset.Name + " did not start: " + err.Error())
	}
	if dir := b.authOpener(); dir != "" {
		defer os.RemoveAll(dir)
	}
	noKey, end := waitProviderKeys(preset.Key, home, env, sig)
	if end != nil {
		return signalCode(end)
	}
	cmd := exec.Command(name, args...)
	cmd.Dir = cwd
	cmd.Env = mapToEnvSlice(env)
	b.mu.Lock() // no line of the agent before b.proc is set
	b.proc, err = startBridgeProc(cmd, errw, b.handleSubLine, b.onClosed)
	b.mu.Unlock()
	if err != nil {
		return fail(preset.Name + " did not start: " + err.Error())
	}
	defer b.proc.kill()
	defer b.endTerms()
	defer close(b.done)
	defer func() {
		b.mu.Lock()
		defer b.mu.Unlock()
		b.flushLocked() // the text of a turn that the end cut off
		b.stopKidsLocked()
		if b.transcript != nil {
			_ = b.transcript.Close()
			b.transcript = nil
		}
	}()

	go func() {
		pumpLines(in, func(line string) {
			var m map[string]any
			if json.Unmarshal([]byte(line), &m) == nil && m != nil {
				b.mu.Lock()
				b.handleLocked(m)
				b.mu.Unlock()
			}
		})
		b.exit(0) // mttyd is gone, or it closed the chat
	}()

	booted := make(chan bridgeRPCResult, 1)
	go func() { booted <- b.boot() }()
	started := false
	exited := b.proc.exited
	for {
		select {
		case r := <-booted:
			if r.err != "" {
				tail := ""
				if b.noOutputNow() {
					select { // its last words name the reason
					case <-b.proc.exited:
					case <-time.After(bridgeDrainWait):
					}
					tail = b.proc.errTail()
				}
				return fail(acpStartError(preset, r, tail))
			}
			if noKey != "" {
				b.mu.Lock()
				b.lineLocked("assistant", []any{map[string]any{"type": "text", "text": noKey}})
				b.mu.Unlock()
			}
			started = true
			if exited == nil {
				return b.proc.code
			}
		case <-exited:
			if started {
				// The prompt that the end cut off reports its error first.
				for end := time.Now().Add(bridgeDrainWait); b.busyNow() && time.Now().Before(end); time.Sleep(5 * time.Millisecond) {
				}
				return b.proc.code
			}
			exited = nil // boot tells why
		case code := <-b.exitCh:
			return code
		case s := <-sig:
			return signalCode(s)
		}
	}
}

func (b *acpBridge) noOutputNow() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.noOutput
}

func (b *acpBridge) busyNow() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.busy || b.opsRunning
}

// acpStartError: the Sign In button of the app shows under the text about a missing login.
func acpStartError(p acpPreset, r bridgeRPCResult, tail string) string {
	if r.code == acpAuthRequired || signedOut(r.err+"\n"+tail) {
		return strings.TrimSpace(acpSignInText(p.Key) + "\n" + r.err + "\n" + tail)
	}
	msg := p.Name + " did not start: " + r.err
	if tail != "" && !strings.Contains(r.err, tail) {
		msg += "\n\n" + tail
	}
	return msg
}

// ============================================================================
// Pi Bridge (`pi --mode rpc` / `omp --mode rpc` <-> mtty stream-json)
// ============================================================================

type piBridge struct {
	who       string
	omp       bool
	mode      string // the approval mode of Oh My Pi, "" when nothing says it
	notesDir  string
	stopLimit time.Duration

	out, errw io.Writer
	outMu     sync.Mutex
	proc      *bridgeProc
	ops       *fifo[func()] // messages, setters and slash commands, one at a time

	mu            sync.Mutex
	got, dropped  int64 // the messages so far, and the last one that a Stop took back
	seq           int64
	pending       map[string]chan bridgeRPCResult
	dialogs       map[string]map[string]any
	busy          bool
	started       bool
	cost          float64
	contextWindow any
	model         string
	session       string
	level         string
	levelAsk      int // counts the questions of tellLevels: only the newest answer counts
	lastErr       string
	lastResultID  string
	settled       uint64
	ready         bool
	noOutput      bool // pi closed its output: no answer comes any more
	backlog       []map[string]any
	exitCh        chan int
}

func (p *piBridge) emit(v map[string]any) {
	line := streamLine(v)
	p.outMu.Lock()
	_, _ = p.out.Write(line)
	p.outMu.Unlock()
}

func (p *piBridge) emitDone() {
	p.emit(map[string]any{"type": "result", "subtype": "success", "is_error": false, "result": ""})
}

func (p *piBridge) call(typ string, fields map[string]any) bridgeRPCResult {
	var limit <-chan time.Time
	switch typ {
	case "get_state", "get_commands", "get_available_models", "get_available_thinking_levels", "set_model": // the others can wait for the user or for a model
		limit = time.After(acpRPCTimeout)
	}
	select {
	case r := <-p.request(typ, fields):
		return r
	case <-limit:
		return bridgeRPCResult{err: typ + " timed out"}
	}
}

// set waits for a setter, but not for ever: the messages after it wait too.
func (p *piBridge) set(typ string, fields map[string]any, done func(result any)) {
	r := bridgeRPCResult{err: "timed out"}
	select {
	case r = <-p.request(typ, fields):
	case <-time.After(acpRPCTimeout):
	}
	if r.err != "" {
		fmt.Fprintf(p.errw, "%s: %s\n", typ, r.err)
		return
	}
	done(r.result)
}

func (p *piBridge) request(typ string, fields map[string]any) chan bridgeRPCResult {
	p.mu.Lock()
	defer p.mu.Unlock()
	ch := make(chan bridgeRPCResult, 1)
	if p.noOutput {
		ch <- bridgeRPCResult{err: "pi closed"}
		return ch
	}
	p.seq++
	id := fmt.Sprintf("b%d", p.seq)
	p.pending[id] = ch
	msg := map[string]any{"id": id, "type": typ}
	for k, v := range fields {
		msg[k] = v
	}
	p.proc.send(msg)
	return ch
}

// onClosed: the output of pi ended. Every caller that waits gets an error now.
func (p *piBridge) onClosed() {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.noOutput = true
	for id, ch := range p.pending {
		ch <- bridgeRPCResult{err: "pi closed"}
		delete(p.pending, id)
	}
}

func (p *piBridge) exit(code int) {
	select {
	case p.exitCh <- code:
	default:
	}
}

func (p *piBridge) emitError(text string) {
	p.emit(map[string]any{"type": "result", "subtype": "error", "is_error": true, "result": signInError(text, p.who)})
}

func splitModelRef(name string) (string, string, bool) {
	s := strings.TrimSpace(name)
	prov, id, ok := strings.Cut(s, "/")
	if !ok || prov == "" || id == "" {
		return "", "", false
	}
	return prov, id, true
}

func piModelName(v any) string {
	m, _ := v.(map[string]any)
	if m == nil {
		return ""
	}
	prov, id := jstr(m["provider"]), jstr(m["id"])
	if prov == "" || id == "" {
		return ""
	}
	return prov + "/" + id
}

func piUsageOf(u any) map[string]any {
	m, _ := u.(map[string]any)
	n := func(k string) any {
		if m != nil && m[k] != nil {
			return m[k]
		}
		return 0
	}
	return map[string]any{
		"input_tokens":                n("input"),
		"cache_read_input_tokens":     n("cacheRead"),
		"cache_creation_input_tokens": n("cacheWrite"),
		"output_tokens":               n("output"),
	}
}

func piUIQuestions(req map[string]any) []map[string]any {
	title := jstr(req["title"])
	if title == "" {
		title = "Pi asks"
	}
	mk := func(q string, opts []map[string]any) []map[string]any {
		return []map[string]any{{
			"question":    q,
			"header":      "",
			"multiSelect": false,
			"options":     opts,
		}}
	}
	opt := func(label string) map[string]any {
		return map[string]any{"label": label, "description": ""}
	}
	switch jstr(req["method"]) {
	case "select":
		var opts []map[string]any
		if raw, ok := req["options"].([]any); ok {
			for _, o := range raw {
				if lbl := jstr(o); lbl != "" {
					opts = append(opts, opt(lbl))
				}
			}
		}
		return mk(title, opts)
	case "confirm":
		q := title
		if msg := jstr(req["message"]); msg != "" {
			q = title + "\n" + msg
		}
		return mk(q, []map[string]any{opt("Yes"), opt("No")})
	case "input", "editor":
		return mk(title, []map[string]any{})
	}
	return nil
}

func piUIAnswer(req, response map[string]any) map[string]any {
	qs := piUIQuestions(req)
	qText := ""
	if len(qs) > 0 {
		qText = jstr(qs[0]["question"])
	}
	var given any
	if response != nil && jstr(response["behavior"]) == "allow" {
		if ui, ok := response["updatedInput"].(map[string]any); ok {
			if ans, ok := ui["answers"].(map[string]any); ok {
				given = ans[qText]
			}
		}
	}
	if given == nil {
		return map[string]any{"type": "extension_ui_response", "id": req["id"], "cancelled": true}
	}
	val := ""
	switch x := given.(type) {
	case string:
		val = x
	case []any:
		parts := make([]string, 0, len(x))
		for _, it := range x {
			if it != nil {
				parts = append(parts, jstr(it))
			}
		}
		val = strings.Join(parts, ", ")
	default:
		val = jstr(x)
	}
	if jstr(req["method"]) == "confirm" {
		return map[string]any{"type": "extension_ui_response", "id": req["id"], "confirmed": val == "Yes"}
	}
	return map[string]any{"type": "extension_ui_response", "id": req["id"], "value": val}
}

func (p *piBridge) learn(raw any) {
	s, _ := raw.(map[string]any)
	if s == nil {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if sf := jstr(s["sessionFile"]); sf != "" {
		if base := filepath.Base(sf); base != "" && base != "." {
			p.session = base
		}
	} else if sid := jstr(s["sessionId"]); sid != "" {
		p.session = sid
	}
	if m := piModelName(s["model"]); m != "" {
		p.model = m
	}
	if m, ok := s["model"].(map[string]any); ok && m["contextWindow"] != nil {
		p.contextWindow = m["contextWindow"]
	}
	if lvl := jstr(s["thinkingLevel"]); lvl != "" {
		p.level = lvl
	}
}

func (p *piBridge) initRecord(hints []map[string]string) map[string]any {
	p.mu.Lock()
	defer p.mu.Unlock()
	o := map[string]any{
		"type":       "system",
		"subtype":    "init",
		"session_id": p.session,
		"model":      p.model,
	}
	if p.level != "" {
		o["effort"] = p.level
	}
	if p.mode != "" {
		o["permissionMode"], o["modes"] = p.mode, agentModeTable["pi"]
	}
	if hints != nil {
		o["slash_commands"] = hints
	}
	return o
}

// tellLevels asks pi for the levels of the model in use and tells the app. It holds nothing up: an older pi does not answer,
// and then the model list of the agent counts.
func (p *piBridge) tellLevels() {
	p.mu.Lock()
	p.levelAsk++
	ask, model := p.levelAsk, p.model
	p.mu.Unlock()
	go func() {
		levels := listOf(mapOf(p.call("get_available_thinking_levels", nil).result)["levels"])
		p.mu.Lock()
		old := ask != p.levelAsk
		p.mu.Unlock()
		if levels == nil || old {
			return
		}
		if len(levels) == 1 && levels[0] == "off" { // a model that does not think
			levels = []any{}
		}
		p.emit(map[string]any{"type": "system", "subtype": "status", "model": model, "efforts": levels})
	}()
}

func (p *piBridge) say(echo, text string) {
	p.mu.Lock()
	sid := p.session
	p.mu.Unlock()
	appendNoteJSONL(p.notesDir, sid, echo, text)
	p.emitDone()
}

func (p *piBridge) slash(name, rest string) {
	echo := "/" + name
	if rest != "" {
		echo += " " + rest
	}
	switch name {
	case "new":
		res := p.call("new_session", nil)
		if res.err != "" {
			p.say(echo, "The command failed: "+res.err)
			return
		}
		if dm, ok := res.result.(map[string]any); ok && isTruthy(dm["cancelled"]) {
			p.say(echo, "pi kept this conversation.")
			return
		}
		p.mu.Lock()
		p.cost = 0
		p.mu.Unlock()
		st := p.call("get_state", nil)
		if st.err == "" {
			p.learn(st.result)
		}
		p.emit(p.initRecord(nil))
		p.tellLevels()
		p.say(echo, "A new conversation started.")
	case "model":
		if rest != "" {
			prov, id, ok := splitModelRef(rest)
			if !ok {
				p.say(echo, "Name the model as provider/model.")
				return
			}
			res := p.call("set_model", map[string]any{"provider": prov, "modelId": id})
			if res.err != "" {
				p.say(echo, "The command failed: "+res.err)
				return
			}
			p.learn(map[string]any{"model": res.result})
			p.mu.Lock()
			cur := p.model
			p.mu.Unlock()
			p.tellLevels()
			p.say(echo, "Model: "+cur)
			return
		}
		res := p.call("get_available_models", nil)
		if res.err != "" {
			p.say(echo, "The command failed: "+res.err)
			return
		}
		var list []string
		if dm, ok := res.result.(map[string]any); ok {
			if models, ok := dm["models"].([]any); ok {
				for i, m := range models {
					if i >= 60 {
						break
					}
					list = append(list, "- `"+piModelName(m)+"`")
				}
			}
		}
		p.mu.Lock()
		cur := p.model
		p.mu.Unlock()
		p.say(echo, fmt.Sprintf("**Models** (now %s)\n\n%s", cur, strings.Join(list, "\n")))
	case "compact":
		res := p.call("compact", nil)
		if res.err != "" {
			p.say(echo, "The command failed: "+res.err)
			return
		}
		p.say(echo, "The conversation is compacted.")
	case "status":
		p.mu.Lock()
		model, lvl, sid := p.model, p.level, p.session
		p.mu.Unlock()
		if lvl == "" {
			lvl = "default"
		}
		p.say(echo, fmt.Sprintf("**Status**\n\n- Model: %s\n- Thinking: %s\n- Session: `%s`", model, lvl, sid))
	case "help":
		lines := make([]string, 0, len(piSlashCmds))
		for _, c := range piSlashCmds {
			lines = append(lines, fmt.Sprintf("- `/%s`: %s", c[0], c[1]))
		}
		p.say(echo, "**Commands**\n\n"+strings.Join(lines, "\n"))
	default:
		p.say(echo, "Unknown command: /"+name)
	}
}

func (p *piBridge) sendOne(message map[string]any) {
	content := message["content"]
	text := strings.TrimSpace(extractUserText(content))
	images := extractImages(content)
	if len(images) == 0 {
		if m := reSlashCmd.FindStringSubmatch(text); m != nil {
			for _, c := range piSlashCmds {
				if c[0] == m[1] {
					p.slash(m[1], strings.TrimSpace(m[2]))
					return
				}
			}
		}
	}
	if text == "" && len(images) == 0 {
		p.emitDone()
		return
	}
	p.mu.Lock()
	running := p.busy || p.started
	p.mu.Unlock()
	fields := map[string]any{"message": text}
	if len(images) > 0 {
		fields["images"] = images
	}
	if running {
		fields["streamingBehavior"] = "steer"
	}
	res := p.call("prompt", fields)
	if res.err != "" {
		p.emitError(res.err)
		return
	}
	if dm, ok := res.result.(map[string]any); ok {
		if (jstr(dm["disposition"]) == "handled" || dm["agentInvoked"] == false) && !running {
			p.emitDone()
		}
	}
}

func (p *piBridge) stop() {
	p.mu.Lock()
	for id, req := range p.dialogs {
		p.proc.send(piUIAnswer(req, nil))
		p.emit(map[string]any{"type": "control_cancel_request", "request_id": id})
		delete(p.dialogs, id)
	}
	turn := p.settled
	if !p.busy && !p.started { // no turn: the messages that wait do not start one
		p.dropped = p.got
	}
	p.proc.send(map[string]any{"id": fmt.Sprintf("abort-%d", time.Now().UnixMilli()), "type": "abort"})
	p.mu.Unlock()
	time.AfterFunc(p.stopLimit, func() {
		p.mu.Lock()
		stuck := (p.busy || p.started) && p.settled == turn
		if stuck {
			p.busy = false
			p.started = false
		}
		p.mu.Unlock()
		if stuck {
			p.emit(map[string]any{
				"type":        "result",
				"subtype":     "error",
				"is_error":    true,
				"stop_reason": "cancelled",
				"result":      p.who + " did not stop, so mtty ended it. Send a message to go on.",
			})
			p.exit(1)
		}
	})
}

func (p *piBridge) handleControl(m map[string]any) {
	req, _ := m["request"].(map[string]any)
	switch jstr(req["subtype"]) {
	case "interrupt":
		p.stop()
	case "set_model":
		if prov, id, ok := splitModelRef(jstr(req["model"])); ok {
			p.ops.push(func() {
				p.set("set_model", map[string]any{"provider": prov, "modelId": id}, func(result any) {
					p.learn(map[string]any{"model": result})
					p.mu.Lock()
					cur := p.model
					p.mu.Unlock()
					p.emit(map[string]any{"type": "system", "subtype": "status", "model": cur})
					p.tellLevels()
				})
			})
		}
	case "set_effort":
		if eff := jstr(req["effort"]); effortRe.MatchString(eff) {
			p.ops.push(func() {
				p.set("set_thinking_level", map[string]any{"level": eff}, func(any) {
					p.mu.Lock()
					p.level = eff
					p.mu.Unlock()
					p.emit(map[string]any{"type": "system", "subtype": "status", "effort": eff})
				})
			})
		}
	case "slash":
		if cmd := jstr(req["command"]); cmd != "" {
			args := strings.TrimSpace(jstr(req["args"]))
			p.ops.push(func() { p.slash(cmd, args) })
		}
	}
	p.emit(controlDone(m))
}

func (p *piBridge) handleInput(m map[string]any) {
	switch jstr(m["type"]) {
	case "user":
		if msg, ok := m["message"].(map[string]any); ok {
			p.mu.Lock()
			p.got++
			n := p.got
			p.mu.Unlock()
			p.ops.push(func() {
				p.mu.Lock()
				dropped := n <= p.dropped
				p.mu.Unlock()
				if dropped {
					p.say(extractUserText(msg["content"]), bridgeDropped)
				} else {
					p.sendOne(msg)
				}
			})
		}
	case "control_request":
		p.handleControl(m)
	case "control_response":
		outer, _ := m["response"].(map[string]any)
		reqID := jstr(outer["request_id"])
		p.mu.Lock()
		req, ok := p.dialogs[reqID]
		if ok {
			delete(p.dialogs, reqID)
		}
		p.mu.Unlock()
		if ok {
			inner, _ := outer["response"].(map[string]any)
			p.proc.send(piUIAnswer(req, inner))
		}
	}
}

func (p *piBridge) onRecord(line string) {
	var ev map[string]any
	if err := json.Unmarshal([]byte(line), &ev); err != nil || ev == nil {
		return
	}
	typ := jstr(ev["type"])
	switch typ {
	case "response":
		id := jstr(ev["id"])
		if id == "" {
			return
		}
		p.mu.Lock()
		ch := p.pending[id]
		delete(p.pending, id)
		if ev["success"] == true {
			dm, _ := ev["data"].(map[string]any)
			ompRun := p.omp && jstr(ev["command"]) == "prompt" && dm["agentInvoked"] != false && p.lastResultID != id
			if jstr(dm["disposition"]) == "started" || ompRun {
				p.started = true
			}
		}
		p.mu.Unlock()
		if ch == nil {
			return
		}
		if ev["success"] == true {
			ch <- bridgeRPCResult{result: ev["data"]}
		} else {
			errMsg := jstr(ev["error"])
			if errMsg == "" {
				errMsg = jstr(ev["command"]) + " failed"
			}
			ch <- bridgeRPCResult{err: errMsg}
		}
		return

	case "extension_ui_request":
		qs := piUIQuestions(ev)
		if qs == nil {
			return
		}
		id := "ui-" + jstr(ev["id"])
		p.mu.Lock()
		p.dialogs[id] = ev
		p.mu.Unlock()
		p.emit(map[string]any{
			"type":       "control_request",
			"request_id": id,
			"request": map[string]any{
				"subtype":                "can_use_tool",
				"tool_name":              "AskUserQuestion",
				"input":                  map[string]any{"questions": qs},
				"permission_suggestions": []any{},
			},
		})
		return

	case "agent_start":
		p.mu.Lock()
		if !p.busy {
			p.busy = true
			p.lastErr = ""
			p.mu.Unlock()
			p.emit(map[string]any{"type": "stream_event", "event": map[string]any{"type": "message_start"}})
			return
		}
		p.mu.Unlock()

	case "message_update":
		a, _ := ev["assistantMessageEvent"].(map[string]any)
		if a == nil {
			return
		}
		switch jstr(a["type"]) {
		case "text_delta":
			if d := jstr(a["delta"]); d != "" {
				p.emit(map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_delta", "delta": map[string]any{"type": "text_delta", "text": d}}})
			}
		case "thinking_delta":
			if d := jstr(a["delta"]); d != "" {
				p.emit(map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_delta", "delta": map[string]any{"type": "thinking_delta", "thinking": d}}})
			}
		case "toolcall_start", "text_start", "thinking_start":
			p.emit(map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_start"}})
		}

	case "message_end":
		msg, _ := ev["message"].(map[string]any)
		if msg == nil {
			return
		}
		role := jstr(msg["role"])
		if role == "assistant" {
			p.mu.Lock()
			if u, ok := msg["usage"].(map[string]any); ok {
				if c, ok := u["cost"].(map[string]any); ok {
					if total, ok := c["total"].(float64); ok {
						p.cost += total
					}
				}
			}
			if jstr(msg["stopReason"]) == "error" && jstr(msg["errorMessage"]) != "" {
				p.lastErr = jstr(msg["errorMessage"])
			} else {
				p.lastErr = ""
			}
			p.mu.Unlock()
			p.emit(map[string]any{
				"type": "assistant",
				"message": map[string]any{
					"role":    "assistant",
					"content": []any{},
					"usage":   piUsageOf(msg["usage"]),
				},
			})
			if content, ok := msg["content"].([]any); ok {
				for _, raw := range content {
					c, _ := raw.(map[string]any)
					if c != nil && jstr(c["type"]) == "toolCall" && jstr(c["id"]) != "" {
						name := jstr(c["name"])
						if mapped := piTools[strings.ToLower(name)]; mapped != "" {
							name = mapped
						}
						m := map[string]any{"type": "system", "subtype": "tool_started", "tool_use_id": c["id"], "name": name}
						if args, _ := c["arguments"].(map[string]any); name == "Bash" && args != nil {
							if cmd := jstr(args["command"]); cmd != "" {
								m["command"] = cmd
							}
						}
						p.emit(m)
					}
				}
			}
		} else if role == "toolResult" && jstr(msg["toolCallId"]) != "" {
			p.emit(map[string]any{"type": "system", "subtype": "tool_ended", "tool_use_id": msg["toolCallId"]})
		}

	case "auto_retry_start":
		o := map[string]any{"type": "system", "subtype": "api_retry"}
		for _, pair := range [][2]string{
			{"attempt", "attempt"},
			{"max_retries", "maxAttempts"},
			{"retry_delay_ms", "delayMs"},
			{"error", "errorMessage"},
		} {
			if v, ok := ev[pair[1]]; ok {
				o[pair[0]] = v
			}
		}
		p.emit(o)

	case "thinking_level_changed":
		if lvl := jstr(ev["level"]); lvl != "" {
			p.mu.Lock()
			p.level = lvl
			p.mu.Unlock()
			p.emit(map[string]any{"type": "system", "subtype": "status", "effort": lvl})
		}

	case "agent_settled", "session_settled", "prompt_result":
		p.mu.Lock()
		agentInvokedFalse := ev["agentInvoked"] == false
		endsTurn := p.busy != agentInvokedFalse
		if !agentInvokedFalse || !p.busy {
			if typ == "prompt_result" {
				p.lastResultID = jstr(ev["id"])
			}
			p.started = false
			p.settled++
			for id := range p.dialogs {
				p.emit(map[string]any{"type": "control_cancel_request", "request_id": id})
				delete(p.dialogs, id)
			}
		}
		if !endsTurn {
			p.mu.Unlock()
			return
		}
		p.busy = false
		if errObj, ok := ev["error"].(map[string]any); ok {
			if em := jstr(errObj["message"]); em != "" {
				p.lastErr = em
			}
		}
		errText := p.lastErr
		p.lastErr = ""
		cost := p.cost
		cw := p.contextWindow
		model := p.model
		p.mu.Unlock()

		sub := "success"
		isErr := false
		resText := ""
		if errText != "" {
			sub = "error"
			isErr = true
			resText = signInError(errText, p.who)
		}
		out := map[string]any{
			"type":           "result",
			"subtype":        sub,
			"is_error":       isErr,
			"result":         resText,
			"total_cost_usd": cost,
			"usage":          map[string]any{},
		}
		if isTruthy(ev["aborted"]) || jstr(ev["status"]) == "aborted" {
			out["stop_reason"] = "cancelled"
		}
		if cw != nil && model != "" {
			out["modelUsage"] = map[string]any{model: map[string]any{"contextWindow": cw}}
		}
		p.emit(out)
	}
}

func runPiBridge(args []string) int {
	if len(args) > 0 && args[0] == "run" {
		if len(args) > 1 && args[1] == "opencode" { // opencode.sh, the terminal of OpenCode
			openCodePort(cmp.Or(os.Getenv("HOME"), "/root"))
		}
		return runWithProviderKeys(args[1:])
	}
	sig := make(chan os.Signal, 2)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGHUP, syscall.SIGINT)
	return piBridgeMain(envMap(), os.Stdin, os.Stdout, os.Stderr, sig)
}

// piBridgeMain runs the bridge until pi, the input or a signal ends it. It returns the exit code.
func piBridgeMain(env map[string]string, in io.Reader, out, errw io.Writer, sig <-chan os.Signal) int {
	script, sessions := env["MTTY_PI_SCRIPT"], env["MTTY_PI_SESSIONS"]
	omp := strings.HasSuffix(script, "omp.sh")
	p := &piBridge{
		who: "pi", omp: omp, out: out, errw: errw,
		notesDir:  env["MTTY_TRANSCRIPT_DIR"],
		stopLimit: envDuration(env, "MTTY_PI_STOP_MS", 10*time.Second),
		pending:   make(map[string]chan bridgeRPCResult),
		dialogs:   make(map[string]map[string]any),
		mode:      ompMode(omp, env),
		ops:       newFifo[func()](),
		exitCh:    make(chan int, 1),
	}
	if omp {
		p.who = "Oh My Pi"
	}
	if script == "" || sessions == "" {
		p.emitError("The pi bridge needs MTTY_PI_SCRIPT and MTTY_PI_SESSIONS")
		return 1
	}
	args := []string{script, "--mode", "rpc", "--session-dir", sessions}
	if m := env["MTTY_PI_MODEL"]; m != "" {
		args = append(args, "--model", m)
	}
	if t := env["MTTY_PI_THINKING"]; effortRe.MatchString(t) {
		args = append(args, "--thinking", t)
	}
	if m := modeByID(agentModeTable["pi"], env["MTTY_PI_APPROVAL"]); m != nil && omp {
		args = append(args, m.flags...)
	}
	if env["MTTY_PI_CONTINUE"] == "1" {
		args = append(args, "-c")
	}
	if omp {
		args = append(args, "--allow-home")
	}
	runner := "sh"
	if strings.HasSuffix(script, ".mjs") {
		runner = "node"
	}
	agent := "pimono"
	if omp {
		agent = "pi"
	}
	noKey, end := waitProviderKeys(agent, cmp.Or(env["HOME"], "/root"), env, sig)
	if end != nil {
		return signalCode(end)
	}
	env[providerKeysDone] = "1"
	cmd := exec.Command(runner, args...)
	cmd.Env = mapToEnvSlice(env)
	var err error
	p.mu.Lock() // no record of pi before p.proc is set
	p.proc, err = startBridgeProc(cmd, errw, p.onRecord, p.onClosed)
	p.mu.Unlock()
	if err != nil {
		p.emitError(fmt.Sprintf("pi did not start: %v", err))
		return 1
	}
	defer p.proc.kill()

	defer p.ops.close()
	// One at a time: a message must know if the one before it started a run (then it steers), and the setters before it hold.
	go p.ops.each(func(op func()) bool {
		op()
		return true
	})
	go func() {
		pumpLines(in, func(line string) {
			var m map[string]any
			if json.Unmarshal([]byte(line), &m) != nil || m == nil {
				return
			}
			p.mu.Lock()
			if !p.ready {
				p.backlog = append(p.backlog, m)
				p.mu.Unlock()
				return
			}
			p.mu.Unlock()
			p.handleInput(m)
		})
		p.exit(0) // mttyd is gone, or it closed the chat
	}()

	booted := make(chan string, 1)
	go func() { booted <- p.boot() }()
	limit := time.NewTimer(envDuration(env, "MTTY_PI_START_MS", 30*time.Second))
	defer limit.Stop()
	exited := p.proc.exited
	started := false
	for {
		select {
		case failure := <-booted:
			if failure != "" {
				if exited == nil {
					p.emitError("pi stopped: " + cmp.Or(p.proc.errTail(), fmt.Sprintf("exit code %d", p.proc.code)))
				} else if failure == "pi closed" {
					continue // its end tells more
				} else {
					p.emitError("pi did not start: " + failure)
				}
				return 1
			}
			if noKey != "" {
				p.mu.Lock()
				chat := p.session
				p.mu.Unlock()
				appendNoteJSONL(p.notesDir, chat, "", noKey)
			}
			started = true
			limit.Stop()
			if exited == nil {
				return p.proc.code
			}
		case <-limit.C:
			if !started {
				p.emitError("pi did not start: " + cmp.Or(p.proc.errTail(), "no answer"))
				return 1
			}
		case <-exited:
			if started {
				return p.proc.code
			}
			exited = nil
			p.emitError("pi stopped: " + cmp.Or(p.proc.errTail(), fmt.Sprintf("exit code %d", p.proc.code)))
			return 1
		case code := <-p.exitCh:
			return code
		case s := <-sig:
			return signalCode(s)
		}
	}
}

// boot asks pi for its state and its commands, tells the app, and lets the messages that came meanwhile through. It returns
// the error, or "".
func (p *piBridge) boot() string {
	st := p.call("get_state", nil)
	if st.err != "" {
		return st.err
	}
	p.learn(st.result)
	var hints []map[string]string
	own := make(map[string]bool)
	for _, c := range piSlashCmds {
		own[c[0]] = true
		hints = append(hints, map[string]string{"name": c[0], "description": c[1]})
	}
	// An older pi has no get_commands.
	for _, raw := range listOf(mapOf(p.call("get_commands", nil).result)["commands"]) {
		c := mapOf(raw)
		if name := jstr(c["name"]); name != "" && !own[name] {
			hints = append(hints, map[string]string{"name": name, "description": jstr(c["description"])})
		}
	}
	p.emit(p.initRecord(hints))
	p.tellLevels()
	for {
		p.mu.Lock()
		held := p.backlog
		p.backlog = nil
		if len(held) == 0 { // only now: a new message must not pass the ones that waited
			p.ready = true
			p.mu.Unlock()
			return ""
		}
		p.mu.Unlock()
		for _, m := range held {
			p.handleInput(m)
		}
	}
}
