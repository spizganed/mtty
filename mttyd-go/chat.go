package main

import (
	"bufio"
	"bytes"
	"cmp"
	"encoding/json"
	"io"
	"maps"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	chatTailInterval = 50 * time.Millisecond
	chatIdleInterval = time.Second
	chatIdleAfter    = 100 // quiet polls before the slow pace
	maxChatField     = 4000

	// A big transcript opens at its end: 3 MB first, then twice as far back until it has chatResetItems.
	chatTailBytes  = 3 * 1024 * 1024
	chatTailMax    = 48 * 1024 * 1024
	chatResetItems = 400
	chatKeepItems  = 2000 // the replay of a link that joins late

	// How long a chat-only program has to end its turn after a Stop. A bridge gets more: it ends its own agent after 10 s.
	stopGrace       = 10 * time.Second
	stopGraceBridge = 15 * time.Second
	stopTermWait    = 500 * time.Millisecond // from SIGTERM to SIGKILL
	stopPoll        = 50 * time.Millisecond

	maxTxImages     = chatKeepItems // most are only a place in a file: with fewer, a long chat could not load its older pictures
	maxTxImageBytes = 48 * 1024 * 1024
)

var (
	reCmdName     = regexp.MustCompile(`<command-name>([^<]*)</command-name>`)
	reCmdArgs     = regexp.MustCompile(`<command-args>([^<]*)</command-args>`)
	rePlanTool    = regexp.MustCompile(`^(?:mcp__mtty__?|mtty[_.])plan$`)
	reInterrupted = regexp.MustCompile(`^\[Request interrupted by user[^\]]*\]$`)
	reBgSummary   = regexp.MustCompile(`(?s)^Background command "(.*)" (completed|failed|was stopped)(.*)$`)
	// What an agent itself writes as a message of the user. The words of the user can start with a tag too: "<div> is not centered".
	reSystemTag = regexp.MustCompile(`^<(?:local-command-|command-|bash-|system-(?:reminder|note)|task-notification|teammate-message|cross-session-message|` +
		`user-prompt-submit-hook|user-memory-input|ide_|mcp-|new-diagnostics|fork-boilerplate|previous-conversation|persisted-output|session[-_]context|environment_context|user_instructions|channel |tick>)`)
	reAnyTag      = regexp.MustCompile(`<[^>]*>`)
	entityDecoder = strings.NewReplacer("&lt;", "<", "&gt;", ">", "&quot;", `"`, "&#39;", "'", "&amp;", "&")
)

// txImages holds the newest image blocks of a chat. An item names one as "tx:<id>"; the app asks for it with `image`.
type txImages struct {
	order []string
	byID  map[string]txImage
	bytes int
	line  fileLine // the line that is read now. None: keep holds the pictures themselves
	only  string   // the one picture to keep; "": all
}

// txImage is a picture, or the line of a file that has it: a chat with many screenshots would hold them all in memory.
type txImage struct {
	mime, data string
	size       [2]int
	at         fileLine
}

// fileLine is one line of a file.
type fileLine struct {
	path string
	from int64
	size int
}

func (t *txImages) keep(id string, block map[string]any) string {
	src, _ := block["source"].(map[string]any)
	if src["type"] == "path" { // the kept copy, in the transcript of the ACP bridge
		return jstr(src["path"])
	}
	if t == nil || src["type"] != "base64" {
		return ""
	}
	mime, _ := src["media_type"].(string)
	data, _ := src["data"].(string)
	img := txImage{mime: mime, data: data, size: headSize(data)}
	if t.line.path != "" {
		img.data, img.at = "", t.line
	}
	t.put(id, img)
	return "tx:" + id
}

func (t *txImages) put(id string, img txImage) {
	if t.only != "" && id != t.only {
		return
	}
	if t.byID == nil {
		t.byID = make(map[string]txImage)
	}
	if old, ok := t.byID[id]; ok {
		t.bytes -= len(old.data)
		t.order = slices.DeleteFunc(t.order, func(x string) bool { return x == id })
	}
	t.byID[id] = img
	t.order = append(t.order, id)
	t.bytes += len(img.data)
	for len(t.order) > maxTxImages || (t.bytes > maxTxImageBytes && len(t.order) > 1) {
		t.bytes -= len(t.byID[t.order[0]].data)
		delete(t.byID, t.order[0])
		t.order = t.order[1:]
	}
}

// load reads the picture from its line.
func (img txImage) load(id string) (txImage, bool) {
	if img.at.path == "" {
		return img, true
	}
	b, err := readRange(img.at.path, img.at.from, img.at.from+int64(img.at.size))
	if err != nil {
		return img, false
	}
	found := txImages{only: id}
	parseChatLine(b, &found, true)
	img, ok := found.byID[id]
	return img, ok
}

// tailFile is one file of a chat and how far it was read.
type tailFile struct {
	effort string // of the newest reply read, for the model pill; sync takes it
	path   string
	ino    uint64
	offset int64
	rest   []byte // the open line at the end
	agy    agyReader
}

// sessionTail follows the transcript of one session for every link that shows it.
type sessionTail struct {
	name     string
	gen      int
	key      string // checkpointKey
	cwd      string
	headless bool
	stopOnce sync.Once
	stopCh   chan struct{}
	wakeCh   chan struct{} // runTail looks now

	// sendMu keeps the messages of the chat in order (a reset never passes a delta). Take it before mu.
	sendMu sync.Mutex
	// mu guards the fields below. No send runs under it, so a slow link cannot hold up UnfollowAll.
	mu        sync.Mutex
	files     []*tailFile
	items     []Msg
	images    txImages
	followers map[*Client]bool
	chat      string // its conversation id
	root      int    // the first process of its program
	helpers   helperFacts

	// What the links know of the stream and of the checkpoints. sendMu guards them.
	sent      map[string]string
	marks     map[string]string
	changes   map[string][]cpChange
	steps     map[string][]cpChange // of each command, by its tool call
	marksSeen string
	marksSig  string
	sentPics  sentPicsState
	planID    string    // the card of the checklist of this turn. st.mu guards it
	liveAt    time.Time // the last send of a live text
}

func newSessionTail(s SessionInfo) *sessionTail {
	chat, _ := chatIDOf(s.JSONLFile).(string)
	return &sessionTail{
		chat:      cmp.Or(chat, s.Resume),
		name:      s.Name,
		gen:       s.Gen,
		key:       checkpointKey(s),
		cwd:       s.Path,
		headless:  s.Headless,
		items:     []Msg{},
		followers: make(map[*Client]bool),
		stopCh:    make(chan struct{}),
		wakeCh:    make(chan struct{}, 1),
	}
}

func (st *sessionTail) wake() {
	select {
	case st.wakeCh <- struct{}{}:
	default:
	}
}

func (st *sessionTail) stop() { st.stopOnce.Do(func() { close(st.stopCh) }) }

func (st *sessionTail) dead() bool {
	select {
	case <-st.stopCh:
		return true
	default:
		return false
	}
}

// setFiles makes the tail follow these files. True when the chat before is void.
func (st *sessionTail) setFiles(paths []string) bool {
	if len(paths) == 0 || slices.EqualFunc(st.files, paths, func(f *tailFile, p string) bool { return f.path == p }) {
		return false
	}
	had := len(st.files) > 0
	st.files = nil
	for _, p := range paths {
		st.files = append(st.files, &tailFile{path: p})
	}
	st.items, st.images = []Msg{}, txImages{}
	return had
}

type statusWatcher struct {
	name    string
	gen     int
	file    string
	offset  int64
	stopCh  chan struct{}
	stopped bool
}

// ChatManager manages live JSONL transcript tailing and Stop-hook status watchers.
type ChatManager struct {
	h        *Hub
	mu       sync.Mutex
	tails    map[string]*sessionTail
	watchers map[string]*statusWatcher
	// answered: the permission requests of each session that got an answer.
	answered map[string]map[string]bool

	state     *sessionState
	resending sync.Map // the sessions whose last message goes again now
	taking    sync.Map // the sessions that take an outside chat over now
	outside   outsideScan
	rollouts  sync.Map // the file of a Codex thread, by its id: the search looks through all day folders
	userCids  cidMatcher
	sentPics  *picStore // the pictures that the user sent
	pins      *picStore // the pictures of the replies
	agy       keptLooks[agyLook]
	helpers   keptLooks[helperLook]
}

func NewChatManager(h *Hub) *ChatManager {
	data := filepath.Join(h.home, ".local", "share", "mtty")
	return &ChatManager{
		h:        h,
		tails:    make(map[string]*sessionTail),
		watchers: make(map[string]*statusWatcher),
		answered: make(map[string]map[string]bool),
		state:    loadSessionState(filepath.Join(h.configDir, "session-state.json")),
		sentPics: loadPicStore(filepath.Join(data, "sent"), "sent.json", sentMax),
		pins:     loadPicStore(filepath.Join(data, "pins"), "pins.json", pinsMax),
	}
}

// addTail registers a tail and starts its reader. cm.mu is held.
func (cm *ChatManager) addTail(s SessionInfo) *sessionTail {
	st := newSessionTail(s)
	cm.tails[s.Name] = st
	if s.Headless {
		go cm.runTail(st)
	}
	return st
}

// sessionCopy reads a session under the hub lock: the headless reader sets JSONLFile while the chat runs.
func (cm *ChatManager) sessionCopy(name string) (SessionInfo, bool) {
	cm.h.mu.RLock()
	defer cm.h.mu.RUnlock()
	if s := cm.h.sessions[name]; s != nil {
		return *s, true
	}
	return SessionInfo{}, false
}

func (cm *ChatManager) OnSessionCreated(s *SessionInfo) {
	if s == nil {
		return
	}
	cm.h.mu.RLock()
	info := *s
	// Links that follow this name already: they followed it before it started, or the session before it had the name.
	var waiting []*Client
	for c := range cm.h.clients {
		c.mu.Lock()
		if c.followed[info.Name] {
			waiting = append(waiting, c)
		}
		c.mu.Unlock()
	}
	cm.h.mu.RUnlock()

	cm.mu.Lock()
	if old := cm.tails[info.Name]; old != nil {
		old.stop()
	}
	delete(cm.answered, info.Name)
	st := cm.addTail(info)
	cm.mu.Unlock()

	for _, c := range waiting {
		cm.sync(st, info, c)
	}
	if info.StatusFile != "" {
		cm.StartStatusWatcher(s)
	}
	if m := cm.h.outsideMark(&info); m != nil {
		cm.h.spawn("outside chat", func() { cm.watchOutside(st, m) })
	}
}

func (cm *ChatManager) OnSessionKilled(name string) {
	cm.h.rewoundMu.Lock()
	delete(cm.h.rewound, name)
	cm.h.rewoundMu.Unlock()
	cm.mu.Lock()
	st := cm.tails[name]
	if st != nil {
		st.stop()
		delete(cm.tails, name)
	}
	if sw, ok := cm.watchers[name]; ok {
		if !sw.stopped {
			sw.stopped = true
			close(sw.stopCh)
		}
		delete(cm.watchers, name)
	}
	delete(cm.answered, name)
	cm.mu.Unlock()
	if st != nil {
		st.mu.Lock()
		cm.outside.closed(st.chat, st.root)
		st.mu.Unlock()
		// A send that is under way ends first: nothing of the old chat goes out after this call.
		st.sendMu.Lock()
		st.sendMu.Unlock() //nolint:staticcheck
	}
}

func (cm *ChatManager) UnfollowAll(c *Client) { cm.unfollow(c, "") }

// unfollow ends every follow of the link but the one of keep.
func (cm *ChatManager) unfollow(c *Client, keep string) {
	c.mu.Lock()
	for k := range c.followed {
		if k != keep || keep == "" {
			delete(c.followed, k)
		}
	}
	c.mu.Unlock()
	cm.mu.Lock()
	tails := make([]*sessionTail, 0, len(cm.tails))
	for name, st := range cm.tails {
		if name != keep || keep == "" {
			tails = append(tails, st)
		}
	}
	cm.mu.Unlock()
	for _, st := range tails {
		st.mu.Lock()
		delete(st.followers, c)
		st.mu.Unlock()
	}
}

// Follow makes the link show one chat: it leaves the chat before it. An empty name only leaves.
func (cm *ChatManager) Follow(c *Client, name string) {
	cm.unfollow(c, name)
	if name == "" {
		return
	}
	c.mu.Lock()
	c.followed[name] = true
	c.mu.Unlock()

	sess, live := cm.sessionCopy(name)
	cm.mu.Lock()
	st := cm.tails[name]
	if st == nil && live {
		st = cm.addTail(sess)
	}
	cm.mu.Unlock()
	if st == nil {
		_ = c.SendJSON(Msg{"t": "chat", "session": name, "items": []Msg{}, "reset": true})
		return
	}
	if sess.Gen != st.gen {
		sess = SessionInfo{}
	}
	cm.sync(st, sess, c)
}

// transcripts names the files of a chat-only chat. pi keeps the chat in its own session file; its bridge writes only the
// answers to its slash commands, beside it.
func (cm *ChatManager) transcripts(s SessionInfo) []string {
	if s.Window == "pi" || s.Window == "pimono" {
		var newest chatFile
		eachJSONL(s.StatusFile+".pi", 2, func(p string, fi os.FileInfo) {
			if f := newChatFile(p, s.Window, filepath.Base(p), kindPi, fi); !piSubagentFile(p) && f.modMs > newest.modMs {
				newest = f
			}
		})
		if newest.path == "" {
			return nil
		}
		return []string{newest.path, filepath.Join(cm.h.home, ".local", "share", "mtty", "pi-chat", newest.id+".jsonl")}
	}
	if s.JSONLFile == "" {
		return nil
	}
	// A Codex outside mtty has no bridge: its chat is in its own file.
	if s.Window == "codex" && pathExists(s.StatusFile+".external") {
		if p := cm.h.codexRollout(chatIDOf(s.JSONLFile).(string)); p != "" {
			return []string{p}
		}
	}
	return []string{s.JSONLFile}
}

// lostSubagents gives the cards of the subagents that work now and started before the items that were read: a long chat opens
// at its end, and the app takes its list of subagents from the items.
func (cm *ChatManager) lostSubagents(st *sessionTail) (cards []Msg) {
	ps := cm.h.pty.get(st.name)
	if ps == nil {
		return nil
	}
	has := map[string]bool{}
	for _, it := range st.items {
		has[jstr(it["id"])] = true
	}
	ps.stream.mu.Lock()
	defer ps.stream.mu.Unlock()
	jobs := &ps.stream.jobs
	seen := map[string]bool{}
	add := func(task, desc string) {
		if seen[task] {
			return
		}
		seen[task] = true
		if tool := jobs.starts[task]; tool != "" && !has[tool] {
			cards = append(cards, Msg{"kind": "tool", "id": tool, "name": "Agent", "input": Msg{"description": desc}, "subagent": true},
				Msg{"kind": "result", "tool": tool, "error": false, "text": "", "running": true})
		}
	}
	for _, task := range slices.Sorted(maps.Keys(jobs.agents)) {
		add(task, jobs.agents[task])
	}
	for _, task := range slices.Sorted(maps.Keys(jobs.waiting)) {
		add(task, jobs.waiting[task])
	}
	return cards
}

// sync reads what the transcript added and sends it to the links. A joiner gets the whole chat as a reset, the other links
// only the new items: the read of a joiner must not swallow lines that they did not see.
func (cm *ChatManager) sync(st *sessionTail, sess SessionInfo, joiner *Client) bool {
	st.sendMu.Lock()
	defer st.sendMu.Unlock()

	st.mu.Lock()
	if id, _ := chatIDOf(sess.JSONLFile).(string); id != "" {
		st.chat = id
	}
	var fresh []Msg
	reset := false
	// A terminal window has no chat: its screen text never becomes chat items. With no link there is nothing to read for.
	if st.headless && !st.dead() && (joiner != nil || len(st.followers) > 0) {
		reset = st.setFiles(cm.transcripts(sess))
		items, replaced := readNewChatItems(st)
		for _, f := range st.files {
			if ps := cm.h.pty.get(st.name); f.effort != "" && ps != nil {
				ps.stream.mu.Lock()
				ps.stream.effort = f.effort
				ps.stream.mu.Unlock()
			}
			f.effort = ""
		}
		cm.userCids.mark(st.name, items)
		reset = reset || replaced
		if fresh = items; len(items) > 0 {
			st.mu.Unlock() // it copies files
			fresh = cm.withPictures(st, items, reset)
			st.mu.Lock()
			st.items = slices.Concat(st.items[:max(len(st.items)-len(items), 0)], fresh)
		}
		if joiner != nil || reset {
			st.items = append(cm.lostSubagents(st), st.items...)
		}
		// A helper writes its own transcript after the call: its card comes again with what it really runs on.
		if base, ok := strings.CutSuffix(sess.JSONLFile, ".jsonl"); ok && (isClaudeHarness(sess.Window) || sess.Window == "opencode") {
			if changed := st.helpers.apply(filepath.Join(base, "subagents"), st.items); len(changed) > 0 {
				fresh = append(slices.Clip(fresh), changed...)
			}
		}
	}
	others := make([]*Client, 0, len(st.followers))
	for c := range st.followers {
		if c != joiner {
			others = append(others, c)
		}
	}
	if joiner != nil {
		st.followers[joiner] = true
		st.wake()
	}
	var all []Msg
	if joiner != nil || reset {
		all = slices.Clone(st.items)
	}
	dead := st.dead()
	now := st.items[:len(st.items):len(st.items)]
	var images map[string]txImage
	if joiner != nil || len(fresh) > 0 {
		images = maps.Clone(st.images.byID)
	}
	st.mu.Unlock()

	send := func(c *Client, m Msg) {
		if m["t"] == "chat" && m["sizes"] == nil {
			addPicSizes(m, images, cm.h.home, st.cwd)
		}
		if c.SendJSON(m) != nil {
			st.mu.Lock()
			delete(st.followers, c)
			st.mu.Unlock()
		}
	}
	if all == nil {
		all = []Msg{} // never null on the wire
	}
	whole := Msg{"t": "chat", "session": st.name, "items": all, "reset": true}
	if joiner != nil {
		send(joiner, whole)
	}
	if !dead && (reset || len(fresh) > 0) {
		m := whole
		if !reset {
			m = Msg{"t": "chat", "session": st.name, "items": fresh}
		}
		for _, c := range others {
			send(c, m)
		}
	}
	news := false
	if st.headless && !dead && (joiner != nil || len(others) > 0) {
		news = cm.sendStream(st, sess, joiner, others, now, reset, send)
	}
	return news || reset || len(fresh) > 0
}

// runTail polls while the chat has news. After that a wake (output of the program, a link that follows) brings it back, and with
// no link nothing else does: an idle chat must not wake the phone.
func (cm *ChatManager) runTail(st *sessionTail) {
	timer := time.NewTimer(chatTailInterval)
	defer timer.Stop()
	quiet := 0
	for {
		select {
		case <-st.stopCh:
			return
		case <-timer.C:
		case <-st.wakeCh:
			if quiet > chatIdleAfter && st.followed() {
				quiet = 0
			}
			select { // no faster than the pace, also when each line of the output wakes it
			case <-st.stopCh:
				return
			case <-time.After(chatTailInterval):
			}
		}
		if cm.pollTail(st) {
			quiet = 0
		} else {
			quiet++
		}
		switch {
		case quiet <= chatIdleAfter:
			timer.Reset(chatTailInterval)
		case st.followed():
			timer.Reset(chatIdleInterval)
		default:
			timer.Stop()
		}
	}
}

func (st *sessionTail) followed() bool {
	st.mu.Lock()
	defer st.mu.Unlock()
	return len(st.followers) > 0
}

// wake makes the reader of a chat look now. With no link there is nothing to read for: each line of the output calls this.
func (cm *ChatManager) wake(name string) {
	cm.mu.Lock()
	st := cm.tails[name]
	cm.mu.Unlock()
	if st != nil && st.followed() {
		st.wake()
	}
}

func (cm *ChatManager) pollTail(st *sessionTail) bool {
	sess, ok := cm.sessionCopy(st.name)
	if !ok || sess.Gen != st.gen {
		return false
	}
	if st.root == 0 { // only this goroutine writes it
		if ps := cm.h.pty.get(st.name); ps != nil && ps.gen == st.gen {
			st.mu.Lock()
			st.root = ps.cmd.Process.Pid
			st.mu.Unlock()
		}
	}
	return cm.sync(st, sess, nil)
}

// Image gives an image block of the transcript of a session.
func (cm *ChatManager) Image(session, id string) (txImage, bool) {
	cm.mu.Lock()
	st := cm.tails[session]
	cm.mu.Unlock()
	if st == nil {
		return txImage{}, false
	}
	st.mu.Lock()
	img, ok := st.images.byID[id]
	st.mu.Unlock()
	if !ok {
		return img, false
	}
	return img.load(id)
}

// keepPictures puts the pictures of a helper's page with those of the chat, where the app asks for them (Image).
func (cm *ChatManager) keepPictures(session string, pics txImages) {
	cm.mu.Lock()
	st := cm.tails[session]
	cm.mu.Unlock()
	if st == nil {
		return
	}
	st.mu.Lock()
	defer st.mu.Unlock()
	for _, id := range pics.order {
		st.images.put(id, pics.byID[id])
	}
}

// StopTurn stops the turn of a chat-only session: an interrupt, and an end of the program when the turn goes on after the
// grace time. False: the program takes no input any more.
func (cm *ChatManager) StopTurn(name string) bool {
	ps := cm.h.pty.get(name)
	return ps != nil && cm.stopTurn(ps, "stop-")
}

// SkipStep ends one running step of a chat-only session so the agent can go on with its turn.
func (cm *ChatManager) SkipStep(name, toolID string) bool {
	if name == "" || toolID == "" {
		return false
	}
	ps := cm.h.pty.get(name)
	if ps == nil || !ps.headless {
		return false
	}
	ps.stream.mu.Lock()
	bridgeOwned := ps.stream.skippable[toolID]
	rc, hasCmd := ps.stream.runningCmds[toolID]
	var allCmds map[string]runningCmd
	if !bridgeOwned && hasCmd && !rc.background && strings.TrimSpace(rc.cmd) != "" {
		allCmds = maps.Clone(ps.stream.runningCmds)
	}
	ps.stream.mu.Unlock()

	if bridgeOwned {
		return cm.h.writeControlRequest(name, "skip-"+strconv.FormatInt(time.Now().UnixMilli(), 10), Msg{"subtype": "skip_tool", "tool_use_id": toolID})
	}
	rootPid := ps.livePid()
	if len(allCmds) == 0 || rootPid <= 1 {
		return false
	}
	matched := findSkippableSteps(rootPid, allCmds)
	target, ok := matched[toolID]
	if !ok {
		ps.stream.mu.Lock()
		delete(ps.stream.procSkippable, toolID)
		ps.stream.mu.Unlock()
		return false
	}
	if !killProcTree(target, skipKillGrace) {
		return false
	}
	ps.stream.mu.Lock()
	delete(ps.stream.procSkippable, toolID)
	ps.stream.mu.Unlock()
	return true
}

func (h *Hub) handleSkipStep(c *Client, m Msg) {
	name := m.Str("session")
	if name == "" {
		c.writeMu.Lock()
		name = c.session
		c.writeMu.Unlock()
	}
	h.chat.SkipStep(name, m.Str("tool"))
}

// stopTurn is StopTurn with the start of the request id, which says who stops.
func (cm *ChatManager) stopTurn(ps *ptySession, id string) bool {
	name := ps.name
	turn := ps.stream.busyTurn() // before the interrupt: an idle program has no turn to wait for
	sent := cm.h.writeControlRequest(name, id+strconv.FormatInt(time.Now().UnixMilli(), 10), Msg{"subtype": "interrupt"})
	if turn > 0 {
		grace := stopGraceBridge
		if sess, _ := cm.sessionCopy(name); cm.h.isClaude(sess.Window) {
			grace = stopGrace
		}
		go cm.confirmStop(ps, turn, grace)
	}
	return sent
}

// confirmStop waits for the end of this turn: the next one is not the one that the user stopped. A program that still works after grace gets SIGTERM, then SIGKILL.
func (cm *ChatManager) confirmStop(ps *ptySession, turn int, grace time.Duration) {
	defer cm.h.guard("stop")
	limit := time.After(grace)
	tick := time.NewTicker(stopPoll)
	defer tick.Stop()
	for ps.stream.busyTurn() == turn {
		select {
		case <-ps.exited:
			return
		case <-tick.C:
			continue
		case <-limit:
		}
		select {
		case <-ps.exited: // reaped: the pid can be of another process now
			return
		default:
		}
		killGroup(ps.cmd.Process.Pid, stopTermWait)
		cm.h.Broadcast(Msg{"t": "error", "session": ps.name, "error": "The agent did not stop, so mtty ended it. Close the chat and open it again."})
		return
	}
}

// StartStatusWatcher watches <StatusFile>.events for Stop hook events and broadcasts done alerts.
func (cm *ChatManager) StartStatusWatcher(s *SessionInfo) {
	if s == nil || s.StatusFile == "" || !cm.h.isClaude(s.Window) { // only its hook writes the file
		return
	}
	eventsPath := s.StatusFile + ".events"
	cm.mu.Lock()
	if old, ok := cm.watchers[s.Name]; ok {
		if old.gen == s.Gen && old.file == eventsPath && !old.stopped {
			cm.mu.Unlock()
			return
		}
		if !old.stopped {
			old.stopped = true
			close(old.stopCh)
		}
	}
	sw := &statusWatcher{
		name:   s.Name,
		gen:    s.Gen,
		file:   eventsPath,
		stopCh: make(chan struct{}),
	}
	// The events of a closed chat of the same name, and of the turns before, are no news. After a restart of mttyd the newest one
	// can be: nobody told it yet.
	if fi, err := os.Stat(eventsPath); err == nil {
		sw.offset = fi.Size()
		if time.Since(fi.ModTime()) <= 2*time.Second {
			if b, err := readRange(eventsPath, 0, sw.offset); err == nil {
				sw.offset = int64(bytes.LastIndexByte(bytes.TrimSuffix(b, []byte{'\n'}), '\n') + 1)
			}
		}
	}
	cm.watchers[s.Name] = sw
	cm.mu.Unlock()

	go cm.runStatusWatcher(sw)
}

// runStatusWatcher waits for the lines of the file. It makes the file, so that it can wait for a write.
func (cm *ChatManager) runStatusWatcher(sw *statusWatcher) {
	_ = os.MkdirAll(filepath.Dir(sw.file), 0o700)
	f, err := os.OpenFile(sw.file, os.O_RDONLY|os.O_CREATE, 0o600)
	if err == nil {
		defer f.Close()
		_, err = f.Seek(sw.offset, io.SeekStart)
	}
	if err != nil {
		cm.h.logError("chat events", err.Error())
		return
	}
	for r := bufio.NewReader(newFileTail(f, sw.stopCh)); ; {
		line, err := r.ReadBytes('\n')
		select {
		case <-sw.stopCh:
			return
		default:
		}
		if err != nil {
			return
		}
		var ev struct {
			Name string `json:"hook_event_name"`
		}
		if json.Unmarshal(line, &ev) != nil || ev.Name != "Stop" || cm.h.queue.goesOn(sw.name) {
			continue
		}
		sess, _ := cm.sessionCopy(sw.name)
		m := Msg{"t": "alert", "session": sw.name, "kind": "done", "title": sess.Title}
		if ps := cm.h.pty.get(sw.name); ps != nil {
			m["helpers"] = cm.h.helpersOf(ps)
		}
		cm.h.Broadcast(m)
	}
}

// readRange reads the bytes of a file from one offset up to another.
func readRange(path string, from, to int64) ([]byte, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	buf := make([]byte, to-from)
	n, err := f.ReadAt(buf, from)
	if err == io.EOF {
		err = nil
	}
	return buf[:n], err
}

// eachCompleteLine calls fn for each line that ends in b, and returns the open line at the end: a copy, or b itself when no line
// ends in it (a long line comes in many parts).
func eachCompleteLine(b []byte, fn func([]byte)) []byte {
	if bytes.IndexByte(b, '\n') < 0 {
		return b
	}
	for {
		i := bytes.IndexByte(b, '\n')
		if i < 0 {
			break
		}
		fn(b[:i])
		b = b[i+1:]
	}
	if len(b) == 0 {
		return nil
	}
	return bytes.Clone(b)
}

// readNewChatItems reads the lines that the files of the chat got since the last read. reset: the items before are void
// (another file at a path, a cut file, or more new bytes than one read takes), and st.items holds the whole chat.
// st.mu is held.
func readNewChatItems(st *sessionTail) (fresh []Msg, reset bool) {
	sizes := make([]int64, len(st.files))
	whole := false
	for i, f := range st.files {
		fi, err := os.Stat(f.path)
		if err != nil || !fi.Mode().IsRegular() {
			sizes[i] = -1
			continue
		}
		sizes[i] = fi.Size()
		var ino uint64
		if sys, ok := fi.Sys().(*syscall.Stat_t); ok {
			ino = sys.Ino
		}
		whole = whole || sizes[i] < f.offset || (f.ino != 0 && ino != f.ino) || sizes[i]-f.offset > chatTailMax // not for a few pictures: a new start drops the older items
		f.ino = ino
	}
	if whole {
		for _, f := range st.files {
			reset = reset || f.offset > 0
			f.offset, f.rest, f.agy = 0, nil, agyReader{}
		}
		st.items, st.images, st.planID = []Msg{}, txImages{}, ""
	}
	for i, f := range st.files {
		switch {
		case sizes[i] <= f.offset:
		case sizes[i] > chatTailBytes && f.offset == 0:
			fresh = mergeByTime(fresh, f.readEnd(sizes[i], &st.images))
		default:
			fresh = mergeByTime(fresh, f.readOn(sizes[i], &st.images))
		}
	}
	for _, it := range fresh { // one card for all updates of a checklist in a turn: Claude Code and pi call their tool again
		if it["kind"] == "user" {
			st.planID = ""
		} else if it["kind"] == "tool" && it["name"] == "TodoWrite" {
			st.planID = cmp.Or(st.planID, jstr(it["id"]))
			it["id"] = st.planID
		}
	}
	for _, it := range fresh { // the note of a rewind is for the agent
		if text, _ := it["text"].(string); it["kind"] == "user" && strings.Contains(text, rewoundNote) {
			it["text"] = strings.TrimSpace(strings.ReplaceAll(text, rewoundNote, ""))
		}
	}
	st.items = append(st.items, fresh...)
	if len(st.items) > chatKeepItems {
		st.items = slices.Clone(st.items[len(st.items)-chatKeepItems/2:])
	}
	return fresh, reset
}

// parse reads the lines of b, which start at the offset from of the file.
func (f *tailFile) parse(b []byte, from int64, images *txImages) (out []Msg) {
	defer func() { images.line = fileLine{} }()
	codex, agy := reRollout.MatchString(filepath.Base(f.path)), filepath.Base(f.path) == agyLogName
	f.rest = eachCompleteLine(b, func(line []byte) {
		images.line = fileLine{f.path, from, len(line)}
		from += int64(len(line)) + 1
		if agy {
			out = append(out, f.agy.feed(line)...)
			return
		}
		if codex {
			var e map[string]any
			if json.Unmarshal(line, &e) == nil {
				out = append(out, codexItems(e)...)
			}
			return
		}
		// The stream of Claude Code does not say its effort, but each reply in its transcript does.
		if bytes.Contains(line, []byte(`"effort":"`)) {
			var e struct {
				Type, Effort string
				IsSidechain  bool
			}
			if json.Unmarshal(line, &e) == nil && e.Type == "assistant" && !e.IsSidechain && e.Effort != "" {
				f.effort = e.Effort
			}
		}
		out = append(out, parseChatLine(line, images, false)...)
	})
	return out
}

// readOn reads from the last offset. Only what was read counts: after a failed read the next call tries again.
func (f *tailFile) readOn(size int64, images *txImages) []Msg {
	data, err := readRange(f.path, f.offset, size)
	if err != nil || len(data) == 0 {
		return nil
	}
	f.offset += int64(len(data))
	b := append(f.rest, data...)
	return f.parse(b, f.offset-int64(len(b)), images)
}

// readEnd reads the end of a big file, twice as far back each time until it has enough items.
func (f *tailFile) readEnd(size int64, images *txImages) []Msg {
	for back := int64(chatTailBytes); ; back *= 2 {
		from := max(size-min(back, chatTailMax), 0)
		data, err := readRange(f.path, from, size)
		if err != nil || len(data) == 0 {
			return nil
		}
		end := from + int64(len(data))
		if from > 0 { // the line at the cut
			_, data, _ = bytes.Cut(data, []byte{'\n'})
		}
		*images, f.agy = txImages{}, agyReader{}
		out := f.parse(data, end-int64(len(data)), images)
		if len(out) >= chatResetItems || from == 0 || back >= chatTailMax {
			f.offset = end
			return out[max(len(out)-chatResetItems, 0):]
		}
	}
}

// mergeByTime puts notes into items: each one before the first item that is newer. Both are in time order.
func mergeByTime(items, notes []Msg) []Msg {
	if len(items) == 0 || len(notes) == 0 {
		return append(items, notes...)
	}
	out := make([]Msg, 0, len(items)+len(notes))
	for _, it := range items {
		if at, ok := it["ts"].(int64); ok {
			for len(notes) > 0 {
				if t, ok := notes[0]["ts"].(int64); !ok || t >= at {
					break
				}
				out, notes = append(out, notes[0]), notes[1:]
			}
		}
		out = append(out, it)
	}
	return append(out, notes...)
}

func parseClaudeChatLine(line string) []Msg { return parseChatLine([]byte(line), nil, false) }

// queuedPrompt is the text of a message that the user sent during a turn (a "queued_command" attachment), or "". A command of
// the system (a task notification, a hook) has another origin: it is no bubble of the user.
func queuedPrompt(a map[string]any) string {
	if a["type"] != "queued_command" {
		return ""
	}
	origin, _ := a["origin"].(map[string]any)
	if origin != nil && origin["kind"] != "human" {
		return ""
	}
	if mode, _ := a["commandMode"].(string); mode != "" && mode != "prompt" && origin == nil {
		return ""
	}
	if text := joinContentText(a["prompt"]); strings.TrimSpace(text) != "" {
		return text
	}
	return ""
}

func cutDots(s string, limit int) string {
	if r := []rune(s); len(r) > limit {
		return string(r[:limit-3]) + "..."
	}
	return s
}

func noticeTag(raw, name string) string {
	_, rest, ok := strings.Cut(raw, "<"+name+">")
	if !ok {
		return ""
	}
	body, _, ok := strings.Cut(rest, "</"+name+">")
	if !ok {
		return ""
	}
	return entityDecoder.Replace(strings.TrimSpace(body))
}

func shortSummary(s string) string {
	if m := reBgSummary.FindStringSubmatch(s); m != nil {
		return `Background command "` + cutDots(oneLine(m[1], len(m[1])), 40) + `" ` + m[2] + m[3]
	}
	return cutDots(s, 160)
}

// taskNotice is the notice of a <task-notification>: a background task ended, or a monitor sent an event. nil: another text.
func taskNotice(raw string) Msg {
	if !strings.Contains(raw, "<task-notification>") {
		return nil
	}
	m := Msg{"kind": "notice", "task": true, "text": "A background task sent an update"}
	if s := shortSummary(noticeTag(raw, "summary")); s != "" {
		m["text"] = s
	}
	if s := noticeTag(raw, "event"); s != "" {
		m["event"] = cutDots(s, 400)
	}
	if s := noticeTag(raw, "status"); s != "" {
		m["status"] = s
	}
	if s := noticeTag(raw, "tool-use-id"); s != "" {
		m["tool"] = s
	}
	return m
}

// queuedNotice is the notice of a system command that Claude Code queues, or nil.
func queuedNotice(a map[string]any) Msg {
	if a["type"] != "queued_command" {
		return nil
	}
	raw := joinContentText(a["prompt"])
	if m := taskNotice(raw); m != nil {
		return m
	}
	if s := noticeTag(raw, "summary"); s != "" {
		return Msg{"kind": "notice", "text": shortSummary(s)}
	}
	origin, _ := a["origin"].(map[string]any)
	who, _ := origin["kind"].(string)
	mode, _ := a["commandMode"].(string)
	if who == "task-notification" || mode == "task-notification" {
		return Msg{"kind": "notice", "text": "A background task sent an update"}
	}
	if who == "" || who == "human" {
		who = mode
	}
	text := oneLine(reAnyTag.ReplaceAllString(raw, " "), len(raw))
	if text == "" || who == "" || who == "prompt" {
		return nil
	}
	return Msg{"kind": "notice", "text": who + ": " + cutDots(text, 120)}
}

// ansiRe is a color or another CSI code of a terminal.
var ansiRe = regexp.MustCompile("\x1b\\[[0-9;?]*[ -/]*[@-~]")

// parseChatLine gives the chat items of one transcript line. images keeps its image blocks (nil: they are left out).
// sidechain: also the lines of a subagent transcript.
func parseChatLine(line []byte, images *txImages, sidechain bool) []Msg {
	line = bytes.TrimSpace(line)
	// Most big lines (file snapshots, progress) hold no message: skip them before the JSON parse.
	if !bytes.Contains(line, []byte(`"user"`)) && !bytes.Contains(line, []byte(`"assistant"`)) && !bytes.Contains(line, []byte(`"toolResult"`)) &&
		!bytes.Contains(line, []byte(`"attachment"`)) && !bytes.Contains(line, []byte(`"queue-operation"`)) && !bytes.Contains(line, []byte(`"local_command"`)) {
		return nil
	}
	var e map[string]any
	if json.Unmarshal(line, &e) != nil {
		return nil
	}
	if isTruthy(e["isSidechain"]) && !sidechain {
		return nil
	}
	typ, _ := e["type"].(string)
	uid := "undefined"
	if s, ok := e["uuid"].(string); ok && s != "" {
		uid = s
	}
	var ts any
	if s, ok := e["timestamp"].(string); ok {
		if ms, ok := parseISOMs(s); ok {
			ts = ms
		}
	}
	one := func(id string, m Msg) []Msg {
		if m == nil {
			return nil
		}
		m["id"] = id
		if ts != nil {
			m["ts"] = ts
		}
		return []Msg{m}
	}
	switch typ {
	case "attachment":
		a, _ := e["attachment"].(map[string]any)
		text := queuedPrompt(a)
		if text == "" {
			return one(uid, queuedNotice(a))
		}
		var out []Msg
		blocks, _ := a["prompt"].([]any)
		for k, raw := range blocks {
			if b, _ := raw.(map[string]any); b["type"] == "image" {
				if src := images.keep(uid+"."+itoa(k), b); src != "" {
					out = append(out, one(uid+".img"+itoa(len(out)), Msg{"kind": "image", "src": src})...)
				}
			}
		}
		return append(out, one(uid, Msg{"kind": "user", "text": text})...)
	case "queue-operation":
		content, _ := e["content"].(string)
		n := taskNotice(content)
		if e["operation"] != "enqueue" || n == nil {
			return nil
		}
		if uid == "undefined" {
			tool, _ := n["tool"].(string)
			stamp, _ := ts.(int64)
			uid = "qo:" + tool + ":" + strconv.FormatInt(stamp, 10)
		}
		return one(uid, n)
	case "message":
		id, _ := e["id"].(string)
		return piItems(id, e, images, one)
	case "system": // what a command of Claude Code itself printed (/context)
		raw, _ := e["content"].(string)
		text := cmp.Or(noticeTag(raw, "local-command-stdout"), noticeTag(raw, "local-command-stderr"))
		if e["subtype"] != "local_command" || text == "" {
			return nil
		}
		return one(uid, Msg{"kind": "text", "text": cutText(ansiRe.ReplaceAllString(text, ""))})
	case "user", "assistant":
	default:
		return nil
	}
	if isTruthy(e["isMeta"]) {
		return nil
	}
	msgObj, _ := e["message"].(map[string]any)
	if text, ok := msgObj["content"].(string); ok {
		if strings.HasPrefix(text, "<task-notification>") {
			return one(uid, taskNotice(text))
		}
		if text = cleanClaudeUserText(text); text == "" {
			return nil
		}
		return one(uid, Msg{"kind": "user", "text": text})
	}
	content, _ := msgObj["content"].([]any)
	var out []Msg
	for i, raw := range content {
		b, _ := raw.(map[string]any)
		id := uid + "." + itoa(i)
		var item Msg
		switch b["type"] {
		case "text":
			txt, _ := b["text"].(string)
			if strings.TrimSpace(txt) == "" {
				continue
			}
			if typ == "user" {
				if ut := cleanClaudeUserText(txt); ut != "" {
					item = Msg{"kind": "user", "text": ut}
				}
			} else if isTruthy(e["isApiErrorMessage"]) || (msgObj["model"] == "<synthetic>" && strings.HasPrefix(txt, "API Error")) {
				item = Msg{"kind": "error", "text": cutText(txt)}
			} else {
				item = Msg{"kind": "text", "text": txt}
			}
		case "thinking":
			if txt, _ := b["thinking"].(string); typ == "assistant" && strings.TrimSpace(txt) != "" {
				item = Msg{"kind": "thinking", "text": cutText(txt)}
			}
		case "image":
			if typ == "user" {
				if src := images.keep(id, b); src != "" {
					item = Msg{"kind": "image", "src": src}
				}
			}
		case "tool_use":
			item = toolItem(b)
			id, _ = b["id"].(string)
		case "tool_result":
			pics := []string{}
			blocks, _ := b["content"].([]any)
			for j, raw := range blocks {
				if p, _ := raw.(map[string]any); p["type"] == "image" {
					if src := images.keep(id+"."+itoa(j), p); src != "" {
						pics = append(pics, src)
					}
				}
			}
			text := extractResultText(b["content"])
			item = Msg{
				"kind":   "result",
				"tool":   b["tool_use_id"],
				"error":  isTruthy(b["is_error"]),
				"text":   cutResult(text),
				"images": pics,
			}
			markDelegateRun(item, text)
			// A subagent that works on after its call: the app keeps its tab as running.
			if strings.HasPrefix(text, "Async agent launched") {
				item["running"] = true
			} else if strings.HasPrefix(text, "{") && strings.Contains(text, "resumedAgentId") {
				var r map[string]any
				if json.Unmarshal([]byte(text), &r) == nil {
					if _, ok := r["resumedAgentId"].(string); ok {
						item["running"], item["subagent"] = true, true
					}
				}
			}
		}
		out = append(out, one(id, item)...)
	}
	return out
}

// cutFields copies a tool input with its long texts cut.
func cutFields(in map[string]any) map[string]any {
	out := make(map[string]any, len(in))
	for k, v := range in {
		out[k] = cutField(v)
	}
	return out
}

func cutField(v any) any {
	switch x := v.(type) {
	case string:
		return cutText(x)
	case map[string]any:
		return cutFields(x)
	case []any: // the edits of a MultiEdit
		l := make([]any, len(x))
		for i, e := range x {
			l[i] = cutField(e)
		}
		return l
	}
	return v
}

var piTools = map[string]string{"bash": "Bash", "read": "Read", "write": "Write", "edit": "Edit", "find": "Glob", "grep": "Grep", "ls": "LS", "task": "Task"}

// piItems gives the chat items of a message line of a pi or Oh My Pi session file.
func piItems(eid string, e map[string]any, images *txImages, one func(string, Msg) []Msg) []Msg {
	m, _ := e["message"].(map[string]any)
	blocks, _ := m["content"].([]any)
	if s, ok := m["content"].(string); ok {
		blocks = []any{map[string]any{"type": "text", "text": s}}
	}
	var out []Msg
	role, _ := m["role"].(string)
	switch role {
	case "toolResult":
		text := extractResultText(blocks)
		item := Msg{"kind": "result", "tool": m["toolCallId"], "error": isTruthy(m["isError"]), "text": cutResult(text), "images": []string{}}
		markDelegateRun(item, text)
		return one(eid, item)
	case "user", "assistant":
	default:
		return nil
	}
	for i, raw := range blocks {
		b, _ := raw.(map[string]any)
		id := eid + "." + itoa(i)
		text, _ := b["text"].(string)
		think, _ := b["thinking"].(string)
		switch {
		case b["type"] == "text" && strings.TrimSpace(text) != "":
			kind := "text"
			if role == "user" {
				kind = "user"
			}
			out = append(out, one(id, Msg{"kind": kind, "text": text})...)
		case role == "user":
			// A message of only pictures. Else the record of the sent message brings them.
			if b["type"] == "image" && strings.TrimSpace(extractUserText(blocks)) == "" {
				if src := images.keep(id, Msg{"source": map[string]any{"type": "base64", "media_type": b["mimeType"], "data": b["data"]}}); src != "" {
					out = append(out, one(id, Msg{"kind": "image", "src": src})...)
				}
			}
		case b["type"] == "thinking" && strings.TrimSpace(think) != "":
			out = append(out, one(id, Msg{"kind": "thinking", "text": cutText(think)})...)
		case b["type"] == "toolCall":
			call, _ := b["id"].(string)
			name, _ := b["name"].(string)
			args, _ := b["arguments"].(map[string]any)
			if edits, ok := args["edits"].([]any); ok && name == "edit" {
				// One diff for each edit. The result belongs to the first one.
				for k, x := range edits {
					x, _ := x.(map[string]any)
					id := call
					if k > 0 {
						id += "." + itoa(k)
					}
					out = append(out, one(id, Msg{"kind": "tool", "name": "Edit", "input": cutFields(map[string]any{
						"file_path": args["path"], "old_string": x["oldText"], "new_string": x["newText"]})})...)
				}
				continue
			}
			input := cutFields(args)
			if p, ok := input["path"]; ok && (name == "read" || name == "write") {
				delete(input, "path")
				input["file_path"] = p
			}
			if t := piTools[strings.ToLower(name)]; t != "" {
				name = t
			}
			out = append(out, one(call, toolItem(map[string]any{"name": name, "input": input}))...)
		}
	}
	// A turn that failed (a bad key, a rate limit) has no text: show the error.
	if msg, _ := m["errorMessage"].(string); m["stopReason"] == "error" && msg != "" {
		out = append(out, one(eid+".error", Msg{"kind": "error", "text": cutText(msg)})...)
	}
	return out
}

func toolItem(b map[string]any) Msg {
	orig, _ := b["input"].(map[string]any)
	if rePlanTool.MatchString(jstr(b["name"])) { // our tool plan is a checklist, as TodoWrite
		if todos := planTodos(orig["steps"]); len(todos) > 0 {
			return Msg{"kind": "tool", "name": "TodoWrite", "input": map[string]any{"todos": todos}}
		}
	}
	item := Msg{"kind": "tool", "name": b["name"], "input": cutFields(orig)}
	if b["name"] == "Task" || b["name"] == "Agent" {
		item["subagent"] = true
		for _, k := range []string{"model", "effort"} {
			if s, _ := orig[k].(string); s != "" {
				item[k] = s
			}
		}
	}
	markDelegate(item, orig)
	return item
}

func cleanClaudeUserText(text string) string {
	if m := reCmdName.FindStringSubmatch(text); m != nil {
		parts := []string{m[1]}
		if a := reCmdArgs.FindStringSubmatch(text); a != nil && a[1] != "" {
			parts = append(parts, a[1])
		}
		return strings.TrimSpace(strings.Join(parts, " "))
	}
	if reSystemTag.MatchString(text) {
		return ""
	}
	if reInterrupted.MatchString(strings.TrimSpace(text)) {
		return ""
	}
	return text
}

func extractResultText(content any) string {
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
			if ct, _ := b["type"].(string); ct == "text" {
				t, _ := b["text"].(string)
				parts = append(parts, t)
			} else if ct != "" {
				parts = append(parts, "["+ct+"]")
			}
		}
		return strings.Join(parts, "\n")
	}
	return ""
}

func cutText(s string) string {
	if len(s) <= maxChatField {
		return s
	}
	r := []rune(s)
	if len(r) <= maxChatField {
		return s
	}
	return string(r[:maxChatField]) + "\n…"
}

// cutResult cuts a long output in its middle: a command says at its end how it went.
func cutResult(s string) string {
	r := []rune(s)
	if len(r) <= maxChatField {
		return s
	}
	const half = maxChatField / 2
	return string(r[:half]) + "\n…\n" + string(r[len(r)-half:])
}

func isTruthy(v any) bool {
	switch x := v.(type) {
	case bool:
		return x
	case string:
		return x != ""
	case float64:
		return x != 0
	}
	return false
}

func itoa(n int) string { return strconv.Itoa(n) }

// parseISOMs reads the time forms of the agents. A time with no zone is local, a date alone is UTC, as Date.parse has it.
func parseISOMs(s string) (int64, bool) {
	s = strings.TrimSpace(s)
	if len(s) > 10 && s[10] == ' ' {
		s = s[:10] + "T" + s[11:]
	}
	for _, layout := range []string{time.RFC3339Nano, "2006-01-02T15:04:05.999999999-0700"} {
		if t, err := time.Parse(layout, s); err == nil {
			return t.UnixMilli(), true
		}
	}
	for _, layout := range []string{"2006-01-02T15:04:05.999999999", "2006-01-02T15:04"} {
		if t, err := time.ParseInLocation(layout, s, time.Local); err == nil {
			return t.UnixMilli(), true
		}
	}
	if t, err := time.Parse("2006-01-02", s); err == nil {
		return t.UnixMilli(), true
	}
	return 0, false
}
