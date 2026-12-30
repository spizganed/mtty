package main

import (
	"bufio"
	"bytes"
	"cmp"
	"database/sql"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"hash/fnv"
	"io"
	"maps"
	"net/url"
	"os"
	"path/filepath"
	"reflect"
	"regexp"
	"slices"
	"sort"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode"
	"unicode/utf8"

	_ "modernc.org/sqlite"
)

const (
	historyMax     = 200
	searchMax      = 40
	usageMaxDays   = 366
	maxScanLineLen = 16 * 1024 * 1024
)

var (
	reCodexHidden = regexp.MustCompile(`^\s*<(environment_context|user_instructions|turn_aborted|permissions)|^# AGENTS\.md`)
	reSysReminder = regexp.MustCompile(`(?s)<system-reminder>.*?</system-reminder>`)
	reReqTags     = regexp.MustCompile(`</?(?:USER_REQUEST|image)[^>]*>`)
	reWhitespace  = regexp.MustCompile(`\s+`)
	reOCSessionID = regexp.MustCompile(`^ses_[A-Za-z0-9]+$`)
)

// scanMu: one usage scan at a time. It guards usageFiles.
var scanMu sync.Mutex

func (h *Hub) handleChatHistoryMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "follow":
		h.chat.Follow(c, m.Str("session"))
	case "history":
		h.refreshACPLists()
		_ = c.SendJSON(Msg{"t": "history", "list": h.buildHistory(historyMax)})
	case "history-delete":
		if err := h.deleteChat(m.Str("harness"), m.Str("id")); err != nil {
			c.SendError(err.Error())
			return true
		}
		list := h.buildHistory(historyMax)
		for _, o := range h.clientList(func(*Client) bool { return true }) {
			_ = o.SendJSON(Msg{"t": "history", "list": list})
		}
	case "history-search":
		q := strings.TrimSpace(m.Str("q"))
		stop := func() bool { return c.waits("search") } // a newer search: nobody wants this one
		list, more := h.searchHistory(q, stop)
		if stop() {
			return true
		}
		_ = c.SendJSON(Msg{"t": "history-search", "q": q, "more": more, "list": list})
	case "usage-history":
		days := 14
		if d, ok := ceAsFloat(m["days"]); ok && d != 0 {
			days = int(min(max(d, 1), usageMaxDays))
		}
		resp := h.buildUsageHistory(days)
		resp["t"] = "usage-history"
		_ = c.SendJSON(resp)
	default:
		return false
	}
	return true
}

// eachLine calls fn for each line of r, with no line end. A line over maxScanLineLen is skipped, and the lines after it still
// come. fn returns false to stop. The slice is only valid during the call.
func eachLine(r io.Reader, fn func([]byte) bool) {
	br := bufio.NewReaderSize(r, 64*1024)
	var long []byte
	skip := false
	for {
		part, err := br.ReadSlice('\n')
		if err == bufio.ErrBufferFull {
			if skip = skip || len(long)+len(part) > maxScanLineLen; skip {
				long = long[:0]
			} else {
				long = append(long, part...)
			}
			continue
		}
		line := part
		skip = skip || len(long)+len(part) > maxScanLineLen+1
		if len(long) > 0 && !skip {
			long = append(long, part...)
			line = long
		}
		if line = bytes.TrimRight(line, "\r\n"); !skip && len(line) > 0 && !fn(line) {
			return
		}
		long, skip = long[:0], false
		if err != nil {
			return
		}
	}
}

// ---- databases of the agents ----

type keptDB struct {
	ino uint64
	db  *sql.DB
}

var (
	roMu  sync.Mutex
	roDBs = map[string]keptDB{}
)

// readOnlyDB gives the kept read-only connection of a database. Do not close it. Each open of a WAL database writes its -shm
// file, so one stays open; a database that the agent made again (another inode) opens anew.
func readOnlyDB(path string) (*sql.DB, error) {
	fi, err := os.Stat(path)
	if err != nil {
		return nil, err
	}
	var ino uint64
	if sys, ok := fi.Sys().(*syscall.Stat_t); ok {
		ino = sys.Ino
	}
	roMu.Lock()
	defer roMu.Unlock()
	old, had := roDBs[path]
	if had && old.ino == ino {
		return old.db, nil
	}
	u := url.URL{Scheme: "file", Path: path, RawQuery: "mode=ro&_pragma=busy_timeout(2000)&_pragma=cache_size(-256)"}
	db, err := sql.Open("sqlite", u.String())
	if err != nil {
		return nil, err
	}
	db.SetMaxIdleConns(1)
	if had {
		_ = old.db.Close()
	}
	roDBs[path] = keptDB{ino, db}
	return db, nil
}

func (h *Hub) openCodeDB() (*sql.DB, error) {
	return readOnlyDB(filepath.Join(h.home, ".local", "share", "opencode", "opencode.db"))
}

func (h *Hub) hermesDB() (*sql.DB, error) {
	return readOnlyDB(filepath.Join(h.home, ".hermes", "state.db"))
}

// openCodeSessions names the table of chats: `session_v2` in OpenCode 2, `session` before it.
func openCodeSessions(db *sql.DB) string {
	var one int
	if db.QueryRow("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'session_v2'").Scan(&one) == nil {
		return "session_v2"
	}
	return "session"
}

func likeText(q string) string {
	return "%" + strings.NewReplacer(`\`, `\\`, "%", `\%`, "_", `\_`).Replace(q) + "%"
}

// ---- the chats of this machine ----

const (
	kindClaude = "claude" // Claude Code and the transcripts of the ACP bridge
	kindCodex  = "codex"
	kindPi     = "pi"

	headMax   = 4 * 1024 * 1024
	failMax   = 1024 * 1024
	titleTail = 512 * 1024
)

var (
	reRollout    = regexp.MustCompile(`^rollout-.*?([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.jsonl$`)
	reCodexImage = regexp.MustCompile(`^<image\b[^>]*>$|^</image>$`)

	// The ACP agents with no store of their own: the bridge writes their chats.
	bridgeChatDirs = map[string]string{"antigravity": "agy-chat", "cursor": "cursor-chat", "grok": "grok-chat", "deepseek": "deepseek-chat"}
)

type chatFile struct {
	path    string
	harness string
	id      string
	kind    string
	modMs   float64
	size    int64
}

type historyEntry struct {
	id       string
	harness  string
	cwd      string
	title    string
	firstMsg string  // first user message, before any AI title override (not sent)
	started  float64 // epoch ms when the chat began, when known (not sent)
	modified float64
	file     string // empty for sqlite-only entries
	failed   string // the error of a run that never had a turn
}

func (e historyEntry) toMsg() Msg {
	m := Msg{
		"id":       e.id,
		"harness":  e.harness,
		"cwd":      e.cwd,
		"title":    e.title,
		"modified": int64(e.modified),
	}
	if e.failed != "" {
		m["failed"] = e.failed
	}
	return m
}

// claudeDirs gives the config folder of each Claude Code account with its harness.
func (h *Hub) claudeDirs() [][2]string {
	var out [][2]string
	for _, a := range h.loadClaudeAccounts() {
		out = append(out, [2]string{a.Harness, a.Dir})
	}
	return append(out, [2]string{"openrouter", filepath.Join(h.home, ".claude-or")})
}

// eachClaudeProject calls fn once for each project folder: linked accounts share one.
func (h *Hub) eachClaudeProject(fn func(harness, dir string)) {
	seen := map[string]bool{}
	for _, d := range h.claudeDirs() {
		root := filepath.Join(d[1], "projects")
		list, _ := os.ReadDir(root)
		for _, e := range list {
			real, err := filepath.EvalSymlinks(filepath.Join(root, e.Name()))
			if err != nil || seen[real] {
				continue
			}
			seen[real] = true
			fn(d[0], real)
		}
	}
}

// eachJSONL calls fn for each .jsonl file below dir, at most depth folders deep.
func eachJSONL(dir string, depth int, fn func(path string, fi os.FileInfo)) {
	list, _ := os.ReadDir(dir)
	for _, e := range list {
		p := filepath.Join(dir, e.Name())
		if e.IsDir() {
			if depth > 0 {
				eachJSONL(p, depth-1, fn)
			}
			continue
		}
		if !strings.HasSuffix(p, ".jsonl") {
			continue
		}
		if fi, err := os.Stat(p); err == nil && fi.Mode().IsRegular() {
			fn(p, fi)
		}
	}
}

// piFiles gives the session files of Oh My Pi and pi, by file name: the kept copy and the live one are the same chat.
func (h *Hub) piFiles() map[string]chatFile {
	out := map[string]chatFile{}
	add := func(harness, dir string) {
		eachJSONL(dir, 2, func(p string, fi os.FileInfo) {
			if piSubagentFile(p) {
				return
			}
			f := newChatFile(p, harness, filepath.Base(p), kindPi, fi)
			if old, ok := out[f.id]; !ok || f.modMs > old.modMs {
				out[f.id] = f
			}
		})
	}
	share := filepath.Join(h.home, ".local", "share", "mtty")
	add("pi", filepath.Join(share, "pi-history"))
	add("pimono", filepath.Join(share, "pimono-history"))
	live, _ := filepath.Glob(filepath.Join(h.cacheDir, "status", "*.pi"))
	for _, d := range live {
		if strings.HasSuffix(d, ".pimono.json.pi") {
			add("pimono", d)
		} else {
			add("pi", d)
		}
	}
	return out
}

// piSubagentFile: <chat>/<sub>.jsonl beside <chat>.jsonl is a subagent, no chat of the user.
func piSubagentFile(p string) bool {
	_, err := os.Stat(filepath.Dir(p) + ".jsonl")
	return err == nil
}

func newChatFile(path, harness, id, kind string, fi os.FileInfo) chatFile {
	return chatFile{path, harness, id, kind, float64(fi.ModTime().UnixMilli()), fi.Size()}
}

// chatFiles lists the chat files of this machine, newest first, each chat once. It reads no file.
// chatFiles are the chat files of every agent, newest first, each chat once.
func (h *Hub) chatFiles() []chatFile {
	all := h.allChatFiles()
	newestFirst(all)
	seen := map[[2]string]bool{}
	return slices.DeleteFunc(all, func(f chatFile) bool {
		family := f.harness
		if isClaudeHarness(family) {
			family = kindClaude
		}
		k := [2]string{family, f.id}
		dup := seen[k]
		seen[k] = true
		return dup
	})
}

// allChatFiles are the same with the copies that other accounts have.
func (h *Hub) allChatFiles() []chatFile {
	var all []chatFile
	h.eachClaudeProject(func(harness, dir string) {
		eachJSONL(dir, 0, func(p string, fi os.FileInfo) {
			all = append(all, newChatFile(p, harness, strings.TrimSuffix(filepath.Base(p), ".jsonl"), kindClaude, fi))
		})
	})
	all = append(all, h.codexFiles()...)
	for harness, dir := range bridgeChatDirs {
		eachJSONL(filepath.Join(h.home, ".local", "share", "mtty", dir), 0, func(p string, fi os.FileInfo) {
			all = append(all, newChatFile(p, harness, strings.TrimSuffix(filepath.Base(p), ".jsonl"), kindClaude, fi))
		})
	}
	for _, f := range h.piFiles() {
		all = append(all, f)
	}
	return all
}

func (h *Hub) codexFiles() (all []chatFile) {
	eachJSONL(filepath.Join(h.home, ".codex", "sessions"), 3, func(p string, fi os.FileInfo) {
		if m := reRollout.FindStringSubmatch(filepath.Base(p)); m != nil {
			all = append(all, newChatFile(p, "codex", m[1], kindCodex, fi))
		}
	})
	return all
}

func newestFirst(all []chatFile) {
	slices.SortStableFunc(all, func(a, b chatFile) int { return cmp.Compare(b.modMs, a.modMs) })
}

func isClaudeHarness(harness string) bool {
	return harness == "claude" || harness == "openrouter" || strings.HasPrefix(harness, "claude_")
}

type keptHead struct {
	modMs float64
	size  int64
	entry historyEntry
	ok    bool
}

var (
	headMu sync.Mutex
	heads  = map[string]keptHead{}
)

// chatHead gives the folder and the title of a chat. A file that did not change is not read again.
func chatHead(f chatFile) (historyEntry, bool) {
	headMu.Lock()
	k, had := heads[f.path]
	headMu.Unlock()
	if !had || k.modMs != f.modMs || k.size != f.size {
		k = keptHead{modMs: f.modMs, size: f.size}
		k.entry, k.ok = readChatHead(f)
		headMu.Lock()
		heads[f.path] = k
		headMu.Unlock()
	}
	k.entry.harness = f.harness
	return k.entry, k.ok
}

// readChatHead: ok is false for a file with no folder or no message of the user, and for a run of a script.
func readChatHead(f chatFile) (historyEntry, bool) {
	e := historyEntry{id: f.id, harness: f.harness, modified: f.modMs, file: f.path}
	fh, err := os.Open(f.path)
	if err != nil {
		return e, false
	}
	defer fh.Close()
	script := false
	eachLine(io.LimitReader(fh, headMax), func(line []byte) bool {
		var v map[string]any
		if json.Unmarshal(line, &v) != nil {
			return true
		}
		payload, _ := v["payload"].(map[string]any)
		if e.started == 0 {
			if ts, ok := parseISOMs(jstr(v["timestamp"])); ok {
				e.started = float64(ts)
			} else if ts, ok := parseISOMs(jstr(payload["timestamp"])); ok {
				e.started = float64(ts)
			}
		}
		if e.cwd == "" {
			if e.cwd, _ = v["cwd"].(string); e.cwd == "" {
				e.cwd, _ = payload["cwd"].(string)
			}
		}
		// A `claude -p` of a script or another agent is no chat of the user. The runs of mtty say `mtty`.
		if v["entrypoint"] == "sdk-cli" {
			script = true
			return false
		}
		if e.firstMsg == "" {
			if text := firstUserText(f.kind, v, payload); text != "" {
				e.firstMsg = oneLine(text, 250)
				e.title = oneLine(text, 120)
			}
		}
		return e.cwd == "" || e.firstMsg == ""
	})
	if script || e.cwd == "" || e.title == "" {
		return e, false
	}
	if e.started == 0 {
		e.started = f.modMs
	}
	if f.kind == kindClaude {
		if t := claudeTitle(f.path); t != "" {
			e.title = t
		}
		if _, err := fh.Seek(0, io.SeekStart); err == nil {
			e.failed = runFailure(io.LimitReader(fh, failMax))
		}
	}
	return e, true
}

// hideVoice removes the line that mtty puts before a message for voice mode: the note to the agent of the first spoken one,
// and the marks of a later change.
func hideVoice(text string) string {
	for _, mark := range []string{"[voice mode-on]\n", "[voice mode-off]\n"} {
		if rest, ok := strings.CutPrefix(text, mark); ok {
			return rest
		}
	}
	if strings.HasPrefix(text, "[Voice mode: ") {
		if note, rest, ok := strings.Cut(text, "]\n"); ok && !strings.Contains(note, "\n") {
			return rest
		}
	}
	return text
}

func firstUserText(kind string, v, payload map[string]any) string {
	msg, _ := v["message"].(map[string]any)
	switch kind {
	case kindClaude:
		if v["type"] != "user" || isTruthy(v["isSidechain"]) || isTruthy(v["isMeta"]) {
			return ""
		}
		return cleanClaudeUserText(hideVoice(cleanSearchText(joinContentText(msg["content"]))))
	case kindCodex:
		if v["type"] != "response_item" || payload["type"] != "message" || payload["role"] != "user" {
			return ""
		}
		var parts []string
		blocks, _ := payload["content"].([]any)
		for _, raw := range blocks {
			b, _ := raw.(map[string]any)
			if t, _ := b["text"].(string); t != "" && !reCodexImage.MatchString(t) {
				parts = append(parts, t)
			}
		}
		text := strings.TrimSpace(strings.Join(parts, "\n"))
		if reCodexHidden.MatchString(text) {
			return ""
		}
		return hideVoice(text)
	case kindPi:
		if v["type"] == "message" && msg["role"] == "user" {
			return hideVoice(joinContentText(msg["content"]))
		}
	}
	return ""
}

// claudeTitle is the title of a chat as the /resume list of Claude Code shows it: the last agent name, else the /rename
// title, else the AI title.
func claudeTitle(path string) string {
	tail, _, ok := ceReadTailBytes(path, titleTail)
	if !ok {
		return ""
	}
	var agent, custom, ai string
	eachLine(bytes.NewReader(tail), func(line []byte) bool {
		if !bytes.Contains(line, []byte("Title\"")) && !bytes.Contains(line, []byte(`"agentName"`)) {
			return true
		}
		var v struct{ AgentName, CustomTitle, AiTitle string }
		if json.Unmarshal(line, &v) == nil {
			agent = cmp.Or(strings.TrimSpace(v.AgentName), agent)
			custom = cmp.Or(strings.TrimSpace(v.CustomTitle), custom)
			ai = cmp.Or(strings.TrimSpace(v.AiTitle), ai)
		}
		return true
	})
	return cmp.Or(agent, custom, ai)
}

// runFailure is the error of a run that never had a turn (a `claude -p` that could not sign in), or "".
func runFailure(r io.Reader) string {
	failed := ""
	eachLine(r, func(line []byte) bool {
		if !bytes.Contains(line, []byte(`"assistant"`)) {
			return true
		}
		var v map[string]any
		if json.Unmarshal(line, &v) != nil || v["type"] != "assistant" {
			return true
		}
		msg, _ := v["message"].(map[string]any)
		if msg["model"] != "<synthetic>" {
			failed = "" // a real reply: the chat ran
			return false
		}
		if failed == "" && isTruthy(v["isApiErrorMessage"]) {
			kind, _ := v["error"].(string)
			failed = cmp.Or(strings.TrimSpace(joinContentText(msg["content"])), kind, "Failed")
		}
		return true
	})
	return failed
}

func (h *Hub) hermesChats() []historyEntry {
	db, err := h.hermesDB()
	if err != nil {
		return nil
	}
	rows, err := db.Query(`SELECT s.id, s.cwd, s.title, COALESCE(s.last_activity_at, s.started_at), s.started_at,
		(SELECT content FROM messages m WHERE m.session_id = s.id AND m.role = 'user' AND m.content <> '' ORDER BY m.id LIMIT 1)
		FROM sessions s WHERE s.created_source IN ('cli', 'acp') AND s.cwd IS NOT NULL AND s.message_count > 0
		ORDER BY 4 DESC LIMIT ?`, historyMax)
	if err != nil {
		return nil
	}
	defer rows.Close()
	var out []historyEntry
	for rows.Next() {
		var id, cwd string
		var title, first sql.NullString
		var at, started sql.NullFloat64
		if rows.Scan(&id, &cwd, &title, &at, &started, &first) != nil {
			continue
		}
		if t := oneLine(hideVoice(cmp.Or(title.String, first.String)), 120); t != "" {
			out = append(out, historyEntry{
				id:       id,
				harness:  "hermes",
				cwd:      cwd,
				title:    t,
				firstMsg: oneLine(hideVoice(first.String), 250),
				started:  cmp.Or(started.Float64, at.Float64) * 1000,
				modified: at.Float64 * 1000,
			})
		}
	}
	return out
}

func (h *Hub) scanOpenCodeHistory() []historyEntry {
	db, err := h.openCodeDB()
	if err != nil {
		return nil
	}
	rows, err := db.Query(
		"SELECT id, directory, title, time_updated, time_created FROM "+openCodeSessions(db)+
			" WHERE parent_id IS NULL AND time_archived IS NULL ORDER BY time_updated DESC LIMIT ?",
		historyMax,
	)
	if err != nil {
		return nil
	}
	defer rows.Close()

	var out []historyEntry
	for rows.Next() {
		var id string
		var dir, title sql.NullString
		var up, cr sql.NullFloat64
		if rows.Scan(&id, &dir, &title, &up, &cr) != nil || !reOCSessionID.MatchString(id) || dir.String == "" || title.String == "" {
			continue
		}
		clean := hideVoice(title.String)
		out = append(out, historyEntry{
			id:       id,
			harness:  "opencode",
			cwd:      dir.String,
			title:    oneLine(clean, 120),
			firstMsg: oneLine(clean, 250),
			started:  cmp.Or(cr.Float64, up.Float64),
			modified: cmp.Or(up.Float64, cr.Float64),
		})
	}
	return out
}

// buildHistory is the History list, newest first.
func (h *Hub) buildHistory(limit int) []Msg {
	hidden := h.hiddenChats()
	var entries []historyEntry
	for _, f := range h.chatFiles() {
		if len(entries) >= limit {
			break
		}
		if e, ok := chatHead(f); ok && !hidden(e) {
			entries = append(entries, e)
		}
	}
	for _, e := range slices.Concat(h.scanOpenCodeHistory(), h.hermesChats(), h.agyChats(), h.acpListedChats()) {
		if !hidden(e) {
			entries = append(entries, e)
		}
	}
	sort.SliceStable(entries, func(i, j int) bool { return entries[i].modified > entries[j].modified })
	entries = entries[:min(len(entries), limit)]

	made := make([]Msg, 0, len(entries))
	for _, e := range entries {
		made = append(made, e.toMsg())
	}
	h.makeTitles(made) // the next History shows them
	titles := h.savedTitles()
	projects := h.projectFinder()
	outside := h.outsideNow()
	out := make([]Msg, 0, len(entries))
	for _, e := range entries {
		if t, _ := titles[e.id].(string); t != "" {
			e.title = t
		}
		m := e.toMsg()
		if x, ok := outside[e.id]; ok {
			m["external"] = outsideInfo(x.pid, x.since)
		} else if e.harness == "codex" && float64(time.Now().Add(-outsideFresh).UnixMilli()) < e.modified && !h.codexHere(e.cwd) && !h.chat.outside.justClosed(e.id) {
			m["external"] = outsideInfo(0, int64(e.modified))
		}
		if p := projects(e.cwd); p != "" {
			m["project"] = p
		}
		out = append(out, m)
	}
	return out
}

// savedTitles are the titles that mtty made or kept: chat id to title.
func (h *Hub) savedTitles() map[string]any {
	return ceReadJSONMap(filepath.Join(h.cacheDir, "session-titles.json"))
}

// projectFinder gives the project of a folder: the folder after a "projects" folder, when ~/projects has it.
func (h *Hub) projectFinder() func(cwd string) string {
	aliases := ceReadJSONMap(filepath.Join(h.configDir, "project-aliases.json"))
	names := map[string]string{}
	list, _ := os.ReadDir(filepath.Join(h.home, "projects"))
	for _, e := range list {
		names[strings.ToLower(e.Name())] = e.Name()
	}
	return func(cwd string) string {
		parts := strings.Split(cwd, "/")
		i := slices.IndexFunc(parts, func(p string) bool { return strings.EqualFold(p, "projects") })
		if i < 0 || i+1 >= len(parts) {
			return ""
		}
		name := parts[i+1]
		if a, _ := aliases[name].(string); a != "" {
			name = a
		}
		return names[strings.ToLower(name)]
	}
}

// ---- search ----

const (
	searchBudget  = 6 * time.Second
	searchFileMax = 32 * 1024 * 1024
	searchAtOnce  = 4 // files read at the same time
)

// searchHistory finds the chats whose messages hold q (any case), newest first. more: it stopped early. stop
// ends it (nil: nothing does).
func (h *Hub) searchHistory(q string, stop func() bool) ([]Msg, bool) {
	hits := []Msg{}
	if n := ceUTF16Len(q); n < 2 || n > 200 {
		return hits, false
	}
	hidden := h.hiddenChats()
	titles := h.savedTitles()
	add := func(e historyEntry, snip string, count int) {
		if hidden(e) {
			return
		}
		if t, _ := titles[e.id].(string); t != "" {
			e.title = t
		}
		m := e.toMsg()
		m["title"], m["snippet"], m["count"] = cmp.Or(e.title, "Chat"), snip, count
		hits = append(hits, m)
	}
	more := false
	start := time.Now()
	match := lineMatcher(q)
	files := h.chatFiles()
	for part := range slices.Chunk(files, searchAtOnce) {
		if len(hits) >= searchMax || time.Since(start) > searchBudget || stop != nil && stop() {
			more = true
			break
		}
		var found [searchAtOnce]struct {
			e     historyEntry
			snip  string
			count int
		}
		var wg sync.WaitGroup
		for i, f := range part {
			wg.Go(func() {
				defer h.guard("search")
				e, ok := chatHead(f)
				if !ok || hidden(e) {
					return
				}
				snip, count := searchJSONLFile(f, q, match)
				if count == 0 {
					if snip = makeSnippet(e.title, q, 90); snip != "" {
						count = 1
					}
				}
				found[i].e, found[i].snip, found[i].count = e, snip, count
			})
		}
		wg.Wait()
		for i, f := range part {
			more = more || (f.size > searchFileMax && found[i].e.id != "")
			if found[i].count > 0 {
				add(found[i].e, found[i].snip, found[i].count)
			}
		}
	}
	h.searchHermes(q, add)
	h.searchOpenCode(q, add)
	sort.SliceStable(hits, func(i, j int) bool { return hits[i]["modified"].(int64) > hits[j]["modified"].(int64) })
	return hits[:min(len(hits), searchMax)], more
}

func (h *Hub) searchHermes(q string, add func(historyEntry, string, int)) {
	db, err := h.hermesDB()
	if err != nil {
		return
	}
	rows, err := db.Query(`SELECT s.id, s.cwd, s.title, COALESCE(s.last_activity_at, s.started_at) AS at, s.started_at, m.content,
		(SELECT content FROM messages m2 WHERE m2.session_id = s.id AND m2.role = 'user' AND m2.content <> '' ORDER BY m2.id LIMIT 1)
		FROM messages m JOIN sessions s ON s.id = m.session_id
		WHERE s.created_source IN ('cli', 'acp') AND m.role IN ('user', 'assistant') AND m.content LIKE ? ESCAPE '\'
		GROUP BY s.id ORDER BY at DESC LIMIT 20`, likeText(q))
	if err != nil {
		return
	}
	defer rows.Close()
	for rows.Next() {
		var id string
		var cwd, title, content, first sql.NullString
		var at, started sql.NullFloat64
		if rows.Scan(&id, &cwd, &title, &at, &started, &content, &first) != nil {
			continue
		}
		if snip := makeSnippet(hideVoice(content.String), q, 90); snip != "" {
			add(historyEntry{
				id:       id,
				harness:  "hermes",
				cwd:      cwd.String,
				title:    hideVoice(title.String),
				firstMsg: oneLine(hideVoice(first.String), 250),
				started:  cmp.Or(started.Float64, at.Float64) * 1000,
				modified: at.Float64 * 1000,
			}, snip, 1)
		}
	}
}

func (h *Hub) searchOpenCode(q string, add func(historyEntry, string, int)) {
	db, err := h.openCodeDB()
	if err != nil {
		return
	}
	table := openCodeSessions(db)
	seen := map[string]bool{}
	// The text rows first, then the titles. The LIKE can also hit a key or a tool call: the snippet decides.
	inner := jsonInner(q)
	queries := []struct{ sql, like string }{
		{"SELECT s.id, s.directory, s.title, s.time_updated AS at, s.time_created, m.data FROM session_message m JOIN " + table + ` s ON s.id = m.session_id
			WHERE s.parent_id IS NULL AND s.time_archived IS NULL AND m.type IN ('user', 'assistant') AND m.data LIKE ? ESCAPE '\' ORDER BY at DESC, m.rowid DESC LIMIT 2000`, inner},
		{"SELECT id, directory, title, time_updated AS at, time_created, NULL FROM " + table + ` WHERE parent_id IS NULL AND time_archived IS NULL AND title LIKE ? ESCAPE '\' ORDER BY at DESC LIMIT 20`, q},
	}
	for _, query := range queries {
		rows, err := db.Query(query.sql, likeText(query.like))
		if err != nil {
			continue
		}
		for n := 0; n < 20 && rows.Next(); {
			var id string
			var dir, title, data sql.NullString
			var at, cr sql.NullFloat64
			if rows.Scan(&id, &dir, &title, &at, &cr, &data) != nil || seen[id] {
				continue
			}
			snip := ""
			if data.Valid {
				var v map[string]any
				_ = json.Unmarshal([]byte(data.String), &v)
				text, _ := v["text"].(string)
				if snip = makeSnippet(hideVoice(cmp.Or(text, joinContentText(v["content"]))), q, 90); snip == "" {
					continue
				}
			}
			seen[id] = true
			n++
			clean := hideVoice(title.String)
			add(historyEntry{
				id:       id,
				harness:  "opencode",
				cwd:      dir.String,
				title:    clean,
				firstMsg: oneLine(clean, 250),
				started:  cmp.Or(cr.Float64, at.Float64),
				modified: cmp.Or(at.Float64, cr.Float64),
			}, snip, 1)
		}
		rows.Close()
	}
}

// jsonInner is q as it stands inside a JSON string: a quote, a backslash or a line break has its escape there.
func jsonInner(q string) string {
	var b strings.Builder
	enc := json.NewEncoder(&b)
	enc.SetEscapeHTML(false)
	_ = enc.Encode(q)
	s := strings.TrimSuffix(b.String(), "\n")
	return s[1 : len(s)-1]
}

// lineMatcher gives a cheap test for the raw JSON lines, before their parse: true for each line that has q in lowercase. It makes
// a lowercase copy (a line can be megabytes of tool output) only of a line with a letter that containsFold does not find.
func lineMatcher(q string) func([]byte) bool {
	low := []byte(strings.ToLower(jsonInner(q)))
	var odd [][]byte
	for _, r := range slices.Compact(slices.Sorted(slices.Values([]rune(string(low))))) {
		others := []rune{'İ'} // no fold of "i", but its lowercase is one
		for f := unicode.SimpleFold(r); f != r; f = unicode.SimpleFold(f) {
			others = append(others, f)
		}
		for _, f := range others { // K and k have another size, ǅ is not the uppercase of ǆ
			if unicode.ToLower(f) == r && (utf8.RuneLen(f) != utf8.RuneLen(r) || f != unicode.ToUpper(r)) {
				odd = append(odd, []byte(string(f)))
			}
		}
	}
	return func(line []byte) bool {
		return containsFold(line, low) ||
			slices.ContainsFunc(odd, func(c []byte) bool { return bytes.Contains(line, c) }) && bytes.Contains(bytes.ToLower(line), low)
	}
}

// containsFold: s holds low (lowercase, not empty, each letter as long as its other case) in any case.
func containsFold(s, low []byte) bool {
	next := func(c []byte, from int) int {
		if i := bytes.Index(s[from:], c); i >= 0 {
			return from + i
		}
		return len(s)
	}
	_, n := utf8.DecodeRune(low)
	a := low[:n]
	up := bytes.ToUpper(a)
	i, j := next(a, 0), len(s)
	if !bytes.Equal(a, up) { // a digit or a sign has one case
		j = next(up, 0)
	}
	for {
		at := min(i, j)
		if at+len(low) > len(s) {
			return false
		}
		if bytes.EqualFold(s[at:at+len(low)], low) {
			return true
		}
		if i == at {
			i = next(a, at+1)
		} else {
			j = next(up, at+1)
		}
	}
}

func searchJSONLFile(f chatFile, q string, match func([]byte) bool) (first string, count int) {
	fh, err := os.Open(f.path)
	if err != nil {
		return "", 0
	}
	defer fh.Close()
	if f.size > searchFileMax {
		if _, err := fh.Seek(f.size-searchFileMax, io.SeekStart); err != nil {
			return "", 0
		}
	}
	low := strings.ToLower(q)
	eachLine(fh, func(line []byte) bool {
		if !match(line) {
			return true
		}
		if _, text, ok := ceLineMessage(string(line)); ok && strings.Contains(strings.ToLower(text), low) {
			if count++; count == 1 {
				first = makeSnippet(text, q, 90)
			}
		}
		return true
	})
	return first, count
}

func joinContentText(content any) string {
	switch c := content.(type) {
	case string:
		return c
	case []any:
		var parts []string
		for _, raw := range c {
			b, _ := raw.(map[string]any)
			if b == nil {
				continue
			}
			ct, _ := b["type"].(string)
			if ct == "text" || ct == "input_text" || ct == "output_text" {
				if t, ok := b["text"].(string); ok {
					parts = append(parts, t)
				}
			}
		}
		return strings.Join(parts, "\n")
	}
	return ""
}

func cleanSearchText(t string) string {
	if strings.Contains(t, "<") { // most messages have no tag: no regexp for them
		t = reSysReminder.ReplaceAllString(t, "")
		t = reReqTags.ReplaceAllString(t, "")
	}
	return strings.TrimSpace(t)
}

func makeSnippet(text, q string, width int) string {
	low := strings.ToLower(text)
	qLow := strings.ToLower(q)
	byteIdx := strings.Index(low, qLow)
	if byteIdx < 0 {
		return ""
	}
	runes := []rune(text)
	at := utf8.RuneCountInString(low[:byteIdx])
	if at > len(runes) {
		at = len(runes)
	}
	qLen := utf8.RuneCountInString(q)
	half := (width - qLen) / 2
	if half < 0 {
		half = 0
	}
	from := at - half
	if from < 0 {
		from = 0
	}
	to := from + width
	if to > len(runes) {
		to = len(runes)
	}
	body := strings.TrimSpace(reWhitespace.ReplaceAllString(string(runes[from:to]), " "))
	prefix, suffix := "", ""
	if from > 0 {
		prefix = "…"
	}
	if to < len(runes) {
		suffix = "…"
	}
	return prefix + body + suffix
}

func oneLine(t string, max int) string {
	s := strings.TrimSpace(reWhitespace.ReplaceAllString(t, " "))
	r := []rune(s)
	if len(r) > max {
		return string(r[:max])
	}
	return s
}

type usageTotals struct {
	Input      int64   `json:"input"`
	Output     int64   `json:"output"`
	CacheRead  int64   `json:"cacheRead"`
	CacheWrite int64   `json:"cacheWrite"`
	Cost       float64 `json:"cost"`
	Turns      int64   `json:"turns"`
	API        float64 `json:"api"`      // dollars at the public API prices (prices.go)
	Saved      float64 `json:"saved"`    // dollars that the cache saved at those prices
	Unpriced   int64   `json:"unpriced"` // new tokens of models with no public price

	write1h int64 // the part of CacheWrite that lives for one hour
}

func (u *usageTotals) add(t usageTotals) {
	u.Input += t.Input
	u.Output += t.Output
	u.CacheRead += t.CacheRead
	u.CacheWrite += t.CacheWrite
	u.Cost += t.Cost
	u.Turns += t.Turns
	u.API += t.API
	u.Saved += t.Saved
	u.Unpriced += t.Unpriced
}

type usageMap map[string]*usageTotals

func (m usageMap) add(key string, t usageTotals) {
	if key == "" {
		return
	}
	if m[key] == nil {
		m[key] = &usageTotals{}
	}
	m[key].add(t)
}

// usageDay holds the totals of one local day by agent, model, folder and hour.
type usageDay struct{ Agents, Models, Projects, Hours usageMap }

type usageDays map[string]*usageDay

// add counts the usage t of one reply at the time ms.
func (d usageDays) add(ms int64, agent, model, project string, t usageTotals) {
	t = priced(model, t)
	at := time.UnixMilli(ms)
	key := at.Format("2006-01-02")
	day := d[key]
	if day == nil {
		day = &usageDay{usageMap{}, usageMap{}, usageMap{}, usageMap{}}
		d[key] = day
	}
	day.Agents.add(agent, t)
	day.Models.add(model, t)
	day.Projects.add(project, t)
	day.Hours.add(itoa(at.Hour()), t)
}

// usageFile is the reader of one transcript. It keeps its state between scans: a file that grew is read from where the last
// scan stopped.
type usageFile struct {
	Kind, Agent string
	Ino         uint64
	Offset      int64
	Days        usageDays

	Cwd, Model string
	IDs        []byte // of the replies counted here, 8 bytes each (once)
	LastTotal  any    // Codex can repeat a token_count
}

// usageFiles: the readers of the transcripts, by path. An agent deletes its old chats (Claude Code after 30 days): what they used stays
// here, the only copy. scanMu guards it.
var usageFiles = map[string]*usageFile{}

// usageIDs are the IDs of all usageFiles. A rewind and a switch of the account copy a chat, and Claude Code writes one line for each
// block of a reply, all with the same usage: a reply counts in the file that had it first. scanMu guards it.
var usageIDs = map[uint64]bool{}

// once is true for a reply that no file has counted yet.
func (u *usageFile) once(id string) bool {
	h := fnv.New64a()
	_, _ = io.WriteString(h, id)
	k := h.Sum64()
	if usageIDs[k] {
		return false
	}
	usageIDs[k] = true
	u.IDs = binary.LittleEndian.AppendUint64(u.IDs, k)
	return true
}

// own marks the replies of u as counted, or as free for another file.
func (u *usageFile) own(on bool) {
	for b := u.IDs; len(b) >= 8; b = b[8:] {
		if k := binary.LittleEndian.Uint64(b); on {
			usageIDs[k] = true
		} else {
			delete(usageIDs, k)
		}
	}
}

// usageCache is usageFiles on disk, so a new mttyd reads only what is new. Prices holds what each model cost when it was
// counted: with another price the count is old. scanMu guards usagePrices and usageDirty.
type usageCache struct {
	V      int
	Files  map[string]*usageFile
	Prices map[string]apiPrice
}

const usageCacheV = 1

var (
	usagePrices map[string]apiPrice
	usageDirty  bool
)

func loadUsage(file string) {
	var c usageCache
	if !ceReadJSON(file, &c) || c.V != usageCacheV {
		return
	}
	for path, u := range c.Files {
		old := u != nil && u.IDs == nil && len(u.Days) > 0 && (u.Kind == kindClaude || u.Kind == kindPi) // of an older mttyd: it counts again
		if u != nil && u.Days != nil && !(old && pathExists(path)) {
			usageFiles[path] = u
			u.own(true)
		}
	}
	usagePrices = c.Prices
}

func saveUsage(file string) {
	usagePrices = map[string]apiPrice{}
	for _, u := range usageFiles {
		for _, day := range u.Days {
			for model := range day.Models {
				usagePrices[model], _ = priceOf(model)
			}
		}
	}
	if ceWriteJSONAtomic(file, usageCache{usageCacheV, usageFiles, usagePrices}) == nil {
		usageDirty = false
	}
}

const kindAgy = "agy"

// agyFolders: the folder of each Antigravity conversation. scanMu guards it.
var agyFolders map[string]string

func (h *Hub) agyFolders() map[string]string {
	out := map[string]string{}
	db, err := readOnlyDB(filepath.Join(h.home, ".gemini", "antigravity-cli", "conversation_summaries.db"))
	if err != nil {
		return out
	}
	rows, err := db.Query("SELECT conversation_id, workspace_uris FROM conversation_summaries")
	if err != nil {
		return out
	}
	defer rows.Close()
	for rows.Next() {
		var id string
		var uris sql.NullString
		if rows.Scan(&id, &uris) == nil {
			out[id] = agyFolder(uris.String)
		}
	}
	return out
}

// agyFolder is the first folder of a list of workspace URIs, or "".
func agyFolder(uris string) string {
	var list []string
	if json.Unmarshal([]byte(uris), &list) != nil {
		return ""
	}
	for _, l := range list {
		if u, err := url.Parse(l); err == nil && u.Scheme == "file" && u.Path != "" {
			return filepath.Clean(u.Path)
		}
	}
	return ""
}

// agyChats are the Antigravity chats of the terminal, from the index of agy. A chat with a transcript of the bridge is in
// chatFiles.
func (h *Hub) agyChats() (out []historyEntry) {
	db, err := readOnlyDB(filepath.Join(h.home, ".gemini", "antigravity-cli", "conversation_summaries.db"))
	if err != nil {
		return nil
	}
	rows, err := db.Query(`SELECT conversation_id, title, preview, workspace_uris, last_modified_time FROM conversation_summaries
		WHERE nesting_depth = 0 AND step_count > 0 ORDER BY last_modified_time DESC LIMIT 200`)
	if err != nil {
		return nil
	}
	defer rows.Close()
	for rows.Next() {
		var id string
		var title, preview, uris, at sql.NullString
		if rows.Scan(&id, &title, &preview, &uris, &at) != nil || !ceToolIDRe.MatchString(id) || pathExists(h.transcriptPath("antigravity", "", id)) {
			continue
		}
		e := historyEntry{id: id, harness: "antigravity", cwd: agyFolder(uris.String), title: oneLine(hideVoice(cmp.Or(title.String, preview.String)), 120)}
		if e.title == "" || e.cwd == "" {
			continue
		}
		ms, _ := parseISOMs(at.String)
		e.modified = float64(ms)
		e.started = e.modified
		out = append(out, e)
	}
	return out
}

func (h *Hub) usageStore() string {
	return filepath.Join(h.home, ".local", "share", "mtty", "usage-history.json")
}

// buildUsageHistory adds up the tokens of the last numDays local days.
func (h *Hub) buildUsageHistory(numDays int) Msg {
	scanMu.Lock()
	defer scanMu.Unlock()
	store, before := h.usageStore(), filepath.Join(h.cacheDir, "usage-history.json") // up to 3.9.0 it was a cache
	if len(usageFiles) == 0 {
		clear(usageIDs)
		if pathExists(store) {
			loadUsage(store)
		} else {
			loadUsage(before)
		}
	}
	h.freshPrices()
	for model, was := range usagePrices {
		if now, _ := priceOf(model); !reflect.DeepEqual(now, was) {
			// Count again at the new price. A file that is gone keeps its count.
			maps.DeleteFunc(usageFiles, func(path string, u *usageFile) bool {
				if !pathExists(path) {
					return false
				}
				u.own(false)
				return true
			})
			break
		}
	}
	now := time.Now()
	noon := time.Date(now.Year(), now.Month(), now.Day(), 12, 0, 0, 0, now.Location())
	since := noon.AddDate(0, 0, -numDays)

	seen := map[string]bool{}
	var all []usageDays
	read := func(path, kind, agent string, fi os.FileInfo) {
		if seen[path] {
			return
		}
		seen[path] = true
		all = append(all, readUsageFile(path, kind, agent, fi))
	}
	h.eachClaudeProject(func(harness, dir string) {
		eachJSONL(dir, 0, func(p string, fi os.FileInfo) { read(p, kindClaude, harness, fi) })
		subs, _ := filepath.Glob(filepath.Join(globEscape(dir), "*", "subagents"))
		for _, d := range subs {
			eachJSONL(d, 0, func(p string, fi os.FileInfo) { read(p, kindClaude, harness, fi) })
		}
	})
	eachJSONL(filepath.Join(h.home, ".codex", "sessions"), 3, func(p string, fi os.FileInfo) { read(p, kindCodex, "codex", fi) })
	for _, f := range h.piFiles() {
		if fi, err := os.Stat(f.path); err == nil {
			read(f.path, kindPi, f.harness, fi)
		}
	}
	agyFolders = h.agyFolders()
	brains, _ := filepath.Glob(filepath.Join(globEscape(h.home), ".gemini", "antigravity-cli", "brain", "*", ".system_generated", "logs", "transcript.jsonl"))
	for _, p := range brains {
		if fi, err := os.Stat(p); err == nil {
			read(p, kindAgy, "antigravity", fi)
		}
	}
	for path, u := range usageFiles {
		if !seen[path] && !pathExists(path) {
			all = append(all, u.Days)
		}
	}
	if usageDirty {
		saveUsage(store)
	}
	all = append(all, h.openCodeUsage(since), h.hermesUsage(since))

	days := make([]Msg, numDays)
	models, projects, hours := usageMap{}, usageMap{}, usageMap{}
	for i := range days {
		key := noon.AddDate(0, 0, i+1-numDays).Format("2006-01-02")
		agents := usageMap{}
		for _, d := range all {
			day := d[key]
			if day == nil {
				continue
			}
			for _, p := range []struct{ to, from usageMap }{{agents, day.Agents}, {models, day.Models}, {projects, day.Projects}, {hours, day.Hours}} {
				for k, t := range p.from {
					p.to.add(k, *t)
				}
			}
		}
		days[i] = Msg{"day": key, "agents": agents}
	}
	return Msg{"days": days, "models": models, "projects": projects, "hours": hours}
}

func globEscape(p string) string {
	return strings.NewReplacer(`\`, `\\`, "*", `\*`, "?", `\?`, "[", `\[`).Replace(p)
}

func readUsageFile(path, kind, agent string, fi os.FileInfo) usageDays {
	var ino uint64
	if sys, ok := fi.Sys().(*syscall.Stat_t); ok {
		ino = sys.Ino
	}
	u := usageFiles[path]
	if u == nil && kind != kindAgy { // it moved? The name holds the id of the chat. The files of Antigravity all have one name
		name := "/" + filepath.Base(path)
		for was, o := range usageFiles {
			if o.Kind == kind && strings.HasSuffix(was, name) && !pathExists(was) {
				u = o
				delete(usageFiles, was)
				usageFiles[path] = u
				usageDirty = true
				break
			}
		}
	}
	if u == nil || u.Kind != kind || u.Agent != agent || u.Ino != ino || fi.Size() < u.Offset {
		if u != nil {
			u.own(false)
		}
		u = &usageFile{Kind: kind, Agent: agent, Ino: ino, Days: usageDays{}}
		usageFiles[path] = u
		usageDirty = true
	}
	if fi.Size() == u.Offset {
		return u.Days
	}
	if kind == kindAgy && u.Cwd == "" { // brain/<id>/.system_generated/logs/transcript.jsonl
		u.Cwd = agyFolders[filepath.Base(filepath.Dir(filepath.Dir(filepath.Dir(path))))]
	}
	f, err := os.Open(path)
	if err != nil {
		return u.Days
	}
	defer f.Close()
	// Only whole lines: the agent can be in the middle of the last one.
	end := lastLineEnd(f, u.Offset, fi.Size())
	if end > u.Offset {
		eachLine(io.NewSectionReader(f, u.Offset, end-u.Offset), func(line []byte) bool {
			u.feed(line)
			return true
		})
		u.Offset = end
		usageDirty = true
	}
	return u.Days
}

// lastLineEnd is the offset after the last line end in f[from:size], or from.
func lastLineEnd(f *os.File, from, size int64) int64 {
	buf := make([]byte, 64*1024)
	for end := size; end > from; {
		at := max(from, end-int64(len(buf)))
		n, err := f.ReadAt(buf[:end-at], at)
		if err != nil && err != io.EOF {
			return from
		}
		if i := bytes.LastIndexByte(buf[:n], '\n'); i >= 0 {
			return at + int64(i) + 1
		}
		end = at
	}
	return from
}

func (u *usageFile) feed(line []byte) {
	var hit bool
	switch u.Kind {
	case kindCodex:
		hit = bytes.Contains(line, []byte(`"token_count"`)) || bytes.Contains(line, []byte(`"turn_context"`))
	case kindPi:
		hit = bytes.Contains(line, []byte(`"usage"`)) || bytes.Contains(line, []byte(`"session"`))
	case kindAgy:
		hit = bytes.Contains(line, []byte(`"PLANNER_RESPONSE"`))
	default:
		hit = bytes.Contains(line, []byte(`"usage"`))
	}
	if !hit {
		return
	}
	var e map[string]any
	if json.Unmarshal(line, &e) != nil {
		return
	}
	stamp, _ := e["timestamp"].(string)
	at, timed := parseISOMs(stamp)
	if n, ok := e["timestamp"].(float64); ok {
		at, timed = int64(n), true
	}
	msg, _ := e["message"].(map[string]any)
	usage, _ := msg["usage"].(map[string]any)
	model, _ := msg["model"].(string)

	switch u.Kind {
	case kindClaude:
		if c, _ := e["cwd"].(string); c != "" {
			u.Cwd = c
		}
		id, _ := msg["id"].(string)
		if e["type"] != "assistant" || usage == nil || !timed || model == "<synthetic>" || !u.once(cmp.Or(id, jstr(e["uuid"]), stamp)) {
			return
		}
		u.Days.add(at, u.Agent, model, u.Cwd, usageTotals{
			Input:      jsonInt64(usage["input_tokens"]),
			Output:     jsonInt64(usage["output_tokens"]),
			CacheRead:  jsonInt64(usage["cache_read_input_tokens"]),
			CacheWrite: jsonInt64(usage["cache_creation_input_tokens"]),
			Turns:      1,
			write1h:    jsonInt64(mapOf(usage["cache_creation"])["ephemeral_1h_input_tokens"]),
		})
	case kindCodex:
		payload, _ := e["payload"].(map[string]any)
		if e["type"] == "turn_context" {
			m, _ := payload["model"].(string)
			c, _ := payload["cwd"].(string)
			u.Model, u.Cwd = cmp.Or(m, u.Model), cmp.Or(c, u.Cwd)
			return
		}
		info, _ := payload["info"].(map[string]any)
		last, _ := info["last_token_usage"].(map[string]any)
		sum, _ := info["total_token_usage"].(map[string]any)
		total := sum["total_tokens"]
		if e["type"] != "event_msg" || payload["type"] != "token_count" || last == nil || !timed || (total != nil && total == u.LastTotal) {
			return
		}
		u.LastTotal = total
		cached := jsonInt64(last["cached_input_tokens"])
		u.Days.add(at, u.Agent, u.Model, u.Cwd, usageTotals{
			Input:      max(jsonInt64(last["input_tokens"])-cached, 0),
			Output:     jsonInt64(last["output_tokens"]),
			CacheRead:  cached,
			CacheWrite: jsonInt64(last["cache_write_input_tokens"]),
			Turns:      1,
		})
	case kindPi:
		if e["type"] == "session" {
			c, _ := e["cwd"].(string)
			u.Cwd = cmp.Or(c, u.Cwd)
			return
		}
		if n, ok := msg["timestamp"].(float64); ok && !timed {
			at, timed = int64(n), true
		}
		if e["type"] != "message" || msg["role"] != "assistant" || usage == nil || !timed || !u.once(fmt.Sprint(e["id"], " ", at)) {
			return
		}
		cost, _ := usage["cost"].(float64)
		if c, ok := usage["cost"].(map[string]any); ok {
			cost, _ = c["total"].(float64)
		}
		u.Days.add(at, u.Agent, model, u.Cwd, usageTotals{
			Input:      jsonInt64(usage["input"]),
			Output:     jsonInt64(usage["output"]),
			CacheRead:  jsonInt64(usage["cacheRead"]),
			CacheWrite: jsonInt64(usage["cacheWrite"]),
			Cost:       cost,
			Turns:      1,
		})
	case kindAgy:
		stamp, _ := e["created_at"].(string)
		at, ok := parseISOMs(stamp)
		if !ok || e["type"] != "PLANNER_RESPONSE" || e["input_tokens"] == nil {
			return
		}
		model, _ := e["model"].(string)
		u.Days.add(at, u.Agent, model, u.Cwd, usageTotals{
			Input:     jsonInt64(e["input_tokens"]),
			Output:    jsonInt64(e["output_tokens"]),
			CacheRead: jsonInt64(e["cache_read_tokens"]),
			Turns:     1,
		})
	}
}

func (h *Hub) openCodeUsage(since time.Time) usageDays {
	out := usageDays{}
	db, err := h.openCodeDB()
	if err != nil {
		return out
	}
	rows, err := db.Query(`SELECT m.time_created, json_extract(m.data, '$.tokens.input'), json_extract(m.data, '$.tokens.output'),
		json_extract(m.data, '$.tokens.cache.read'), json_extract(m.data, '$.tokens.cache.write'), json_extract(m.data, '$.cost'),
		COALESCE(json_extract(m.data, '$.model.id'), json_extract(m.data, '$.modelID')), s.directory
		FROM session_message m LEFT JOIN `+openCodeSessions(db)+` s ON s.id = m.session_id
		WHERE m.type = 'assistant' AND m.time_created >= ?`, since.UnixMilli())
	if err != nil {
		return out
	}
	defer rows.Close()
	for rows.Next() {
		var at int64
		var in, o, cr, cw, cost sql.NullFloat64
		var model, dir sql.NullString
		if rows.Scan(&at, &in, &o, &cr, &cw, &cost, &model, &dir) == nil {
			out.add(at, "opencode", model.String, dir.String, usageTotals{Input: int64(in.Float64), Output: int64(o.Float64), CacheRead: int64(cr.Float64), CacheWrite: int64(cw.Float64), Cost: cost.Float64, Turns: 1})
		}
	}
	return out
}

// hermesUsage: Hermes keeps one row for each session and model, with the time of its last use.
func (h *Hub) hermesUsage(since time.Time) usageDays {
	out := usageDays{}
	paths, _ := filepath.Glob(filepath.Join(globEscape(h.home), ".hermes", "profiles", "*", "state.db"))
	for _, path := range append(paths, filepath.Join(h.home, ".hermes", "state.db")) {
		db, err := readOnlyDB(path)
		if err != nil {
			continue
		}
		rows, err := db.Query(`SELECT u.model, u.last_seen, u.input_tokens, u.output_tokens, u.cache_read_tokens, u.cache_write_tokens,
			u.estimated_cost_usd, u.actual_cost_usd, u.api_call_count, s.cwd
			FROM session_model_usage u LEFT JOIN sessions s ON s.id = u.session_id WHERE u.last_seen >= ?`, since.Unix())
		if err != nil {
			continue
		}
		for rows.Next() {
			var model, cwd sql.NullString
			var at float64
			var in, o, cr, cw, turns sql.NullInt64
			var guess, actual sql.NullFloat64
			if rows.Scan(&model, &at, &in, &o, &cr, &cw, &guess, &actual, &turns, &cwd) != nil {
				continue
			}
			if cwd.String == "/" {
				cwd.String = ""
			}
			out.add(int64(at*1000), "hermes", model.String, cwd.String, usageTotals{Input: in.Int64, Output: o.Int64, CacheRead: cr.Int64, CacheWrite: cw.Int64, Cost: cmp.Or(actual.Float64, guess.Float64), Turns: cmp.Or(turns.Int64, 1)})
		}
		rows.Close()
	}
	return out
}

func jsonInt64(v any) int64 {
	f, _ := v.(float64)
	return int64(f)
}

// ---- hiding runs of mtty-delegate from History ----

const (
	dlgMatchWindowMs   = 2 * 60 * 1000
	dlgContinueGraceMs = 60 * 1000
)

type dlgHistRun struct {
	id        string
	harness   string // harnessFamily
	chat      string
	cwd       string // filepath.Clean
	head      string // oneLine(..., 200)
	startedAt int64
	endedAt   int64
	done      bool
	live      Msg   // the meta of a run with no end: its processes may be gone
	wrote     int64 // when that meta was written
}

// over is when the run ended, or 0 while it works. A run that died with no end ended at its last write.
func (r *dlgHistRun) over() int64 {
	switch {
	case r.done:
		return r.endedAt
	case dlgIsDead(r.live):
		return r.wrote
	}
	return 0
}

type dlgDirCache struct {
	stamp int64 // ModTime().UnixNano()
	fresh bool  // written within 2s of scan; re-check next time
	runs  []*dlgHistRun
}

type dlgHistoryIndex struct {
	byChat map[[2]string]*dlgHistRun
	old    []*dlgHistRun
	oldByH map[string]bool
	found  sync.Map // {harness, chat id} -> *dlgHistRun of old, nil when none fits
}

type dlgHistoryCache struct {
	mu        sync.Mutex
	rootStamp int64
	dirs      map[string]dlgDirCache
	index     *dlgHistoryIndex
	resumed   map[string]int64
}

func harnessFamily(harness string) string {
	if isClaudeHarness(harness) {
		return kindClaude
	}
	return harness
}

func cleanCwd(cwd string) string {
	if cwd = strings.TrimSpace(cwd); cwd == "" {
		return ""
	}
	return filepath.Clean(cwd)
}

func parseDelegateMetaFile(path string) *dlgHistRun {
	m := dlgRead(path)
	if m == nil {
		return nil
	}
	h := strings.TrimSpace(m.Str("harness"))
	if h == "" {
		return nil
	}
	r := &dlgHistRun{
		id:        m.Str("id"),
		harness:   harnessFamily(h),
		chat:      strings.TrimSpace(m.Str("chat")),
		cwd:       cleanCwd(m.Str("cwd")),
		head:      oneLine(m.Str("head"), 200),
		startedAt: jsonInt64(m["startedAt"]),
		endedAt:   jsonInt64(m["endedAt"]),
		done:      truthyVal(m["done"]),
	}
	if !r.done {
		if st, err := os.Stat(path); err == nil {
			r.live, r.wrote = m, st.ModTime().UnixMilli()
		}
	}
	// A run that has the key but no id never got a chat from its agent: it must not take one by its words.
	if _, has := m["chat"]; has && r.chat == "" {
		return nil
	}
	return r
}

func readDelegateDirRuns(dir string) []*dlgHistRun {
	list, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	var out []*dlgHistRun
	for _, e := range list {
		if e.IsDir() || !strings.HasSuffix(e.Name(), ".meta.json") {
			continue
		}
		if r := parseDelegateMetaFile(filepath.Join(dir, e.Name())); r != nil {
			out = append(out, r)
		}
	}
	return out
}

func (h *Hub) delegateHistoryIndex() *dlgHistoryIndex {
	root := h.delegatesRoot()
	st, err := os.Stat(root)
	if err != nil {
		return &dlgHistoryIndex{}
	}
	entries, err := os.ReadDir(root)
	if err != nil {
		return &dlgHistoryIndex{}
	}
	rootStamp := st.ModTime().UnixNano()

	h.dlgHist.mu.Lock()
	defer h.dlgHist.mu.Unlock()
	if h.dlgHist.dirs == nil {
		h.dlgHist.dirs = map[string]dlgDirCache{}
	}
	changed := h.dlgHist.index == nil || h.dlgHist.rootStamp != rootStamp
	present := make(map[string]bool, len(entries))
	for _, e := range entries {
		if !e.IsDir() {
			continue
		}
		name := e.Name()
		present[name] = true
		dirPath := filepath.Join(root, name)
		fi, err := os.Stat(dirPath)
		if err != nil {
			continue
		}
		stamp := fi.ModTime().UnixNano()
		prev, ok := h.dlgHist.dirs[name]
		if !ok || prev.stamp != stamp || prev.fresh {
			h.dlgHist.dirs[name] = dlgDirCache{
				stamp: stamp,
				fresh: time.Since(fi.ModTime()) < 2*time.Second,
				runs:  readDelegateDirRuns(dirPath),
			}
			changed = true
		}
	}
	for name := range h.dlgHist.dirs {
		if !present[name] {
			delete(h.dlgHist.dirs, name)
			changed = true
		}
	}
	if changed {
		idx := &dlgHistoryIndex{
			byChat: map[[2]string]*dlgHistRun{},
			oldByH: map[string]bool{},
		}
		for _, dc := range h.dlgHist.dirs {
			for _, r := range dc.runs {
				if r.chat != "" {
					k := [2]string{r.harness, r.chat}
					if prev := idx.byChat[k]; prev == nil || !r.done || prev.done && r.endedAt > prev.endedAt {
						idx.byChat[k] = r
					}
				} else if r.cwd != "" && r.startedAt > 0 && r.head != "" {
					idx.old = append(idx.old, r)
					idx.oldByH[r.harness] = true
				}
			}
		}
		h.dlgHist.rootStamp = rootStamp
		h.dlgHist.index = idx
	}
	return h.dlgHist.index
}

func (h *Hub) noteResumedChat(id string) {
	if id == "" {
		return
	}
	h.dlgHist.mu.Lock()
	if h.dlgHist.resumed == nil {
		h.dlgHist.resumed = map[string]int64{}
	}
	h.dlgHist.resumed[id] = nowMs()
	h.dlgHist.mu.Unlock()
}

func (h *Hub) resumedChatAt(id string) int64 {
	h.dlgHist.mu.Lock()
	at := h.dlgHist.resumed[id]
	h.dlgHist.mu.Unlock()
	return at
}

func headMatches(firstMsg, title, head string) bool {
	if head == "" {
		return false
	}
	if firstMsg != "" && strings.HasPrefix(firstMsg, head) {
		return true
	}
	if title != "" && strings.HasPrefix(title, head) {
		return true
	}
	return false
}

// agyStartAndFirst reads the first USER_INPUT step of an Antigravity transcript.
// Only called when an old antigravity delegate run without `chat` matches the folder.
func agyStartAndFirst(home, id string) (startMs int64, firstMsg string) {
	f, err := os.Open(agyLog(home, id))
	if err != nil {
		return 0, ""
	}
	defer f.Close()
	eachLine(io.LimitReader(f, 256*1024), func(line []byte) bool {
		var v map[string]any
		if json.Unmarshal(line, &v) != nil || v["type"] != "USER_INPUT" {
			return true
		}
		if text := agyRequest(jstr(v["content"])); text != "" {
			firstMsg = oneLine(text, 250)
			if ts, ok := parseISOMs(jstr(v["created_at"])); ok {
				startMs = ts
			}
			return false
		}
		return true
	})
	return startMs, firstMsg
}

func (x *dlgHistoryIndex) matchOld(home string, e historyEntry) *dlgHistRun {
	fam := harnessFamily(e.harness)
	cwd := cleanCwd(e.cwd)
	if cwd == "" {
		return nil
	}
	key := [2]string{fam, e.id}
	if r, checked := x.found.Load(key); checked {
		return r.(*dlgHistRun)
	}

	var cands []*dlgHistRun
	for _, r := range x.old {
		if r.harness == fam && r.cwd == cwd {
			cands = append(cands, r)
		}
	}
	if len(cands) == 0 {
		return nil
	}

	startMs := int64(e.started)
	firstMsg := e.firstMsg
	title := oneLine(e.title, 250)
	if fam == "antigravity" && firstMsg == "" {
		if ts, msg := agyStartAndFirst(home, e.id); msg != "" {
			firstMsg = msg
			if ts > 0 {
				startMs = ts
			}
		}
	}

	var matched *dlgHistRun
	if startMs > 0 {
		for _, r := range cands {
			diff := startMs - r.startedAt
			if diff < 0 {
				diff = -diff
			}
			if diff > dlgMatchWindowMs {
				continue
			}
			if headMatches(firstMsg, title, r.head) {
				matched = r
				break
			}
		}
	}

	x.found.Store(key, matched)
	return matched
}

func (h *Hub) delegateContinued(run *dlgHistRun, chatID string, modMs int64) bool {
	if at := h.resumedChatAt(chatID); at > 0 && at >= run.startedAt {
		return true
	}
	end := run.over()
	return end > 0 && modMs > end+dlgContinueGraceMs
}

// hiddenChats tells which chats stay out of History and its search: runs of delegates, and the ones that the user deleted.
func (h *Hub) hiddenChats() func(historyEntry) bool {
	idx, open, deleted := h.delegateHistoryIndex(), h.openChatIDs(), h.deletedChats()
	return func(e historyEntry) bool {
		_, gone := deleted[deletedKey(e.harness, e.id)]
		return gone && !open[e.id] || h.isDelegateHidden(idx, open, e)
	}
}

func (h *Hub) isDelegateHidden(idx *dlgHistoryIndex, open map[string]bool, e historyEntry) bool {
	if idx == nil || (len(idx.byChat) == 0 && len(idx.old) == 0) || open[e.id] {
		return false
	}
	fam := harnessFamily(e.harness)
	run := idx.byChat[[2]string{fam, e.id}]
	if run == nil && idx.oldByH[fam] {
		run = idx.matchOld(h.home, e)
	}
	if run == nil {
		return false
	}
	return !h.delegateContinued(run, e.id, int64(e.modified))
}
