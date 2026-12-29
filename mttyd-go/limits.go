package main

import (
	"cmp"
	"context"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

// The usage limit of a chat: its card in the session row, the wait until the reset, and the last message that goes again.
// The port of decorate_limit, limit_waits and resume_after_limit of the Rust mttyd.

const (
	limitTick       = 30 * time.Second
	limitSlack      = 60      // the message goes this long after the reset (s)
	limitRetryAfter = 15 * 60 // no reset is known (s)
	limitRetryMax   = 3
	limitColdTokens = 100_000 // from here on a cold cache makes a new chat cheaper
	// The sessions of the app come back in this time after the start of mttyd: until then no state is stale.
	stateGrace = 5 * time.Minute
)

var (
	limitRe = regexp.MustCompile(`(?i)(usage|rate|plan|session|weekly|5-hour|free usage) limit|limit (reached|exceeded)|hit your (usage )?limit|quota (exceeded|exhausted|reached)|exceeded your (current )?quota|RESOURCE_EXHAUSTED|FreeUsageLimit|too many requests|rate[- ]?limited|\b429\b`)
	// The limit line of Claude Code. Only at the start of a line: a chat about limits must not count.
	claudeLimitRe   = regexp.MustCompile(`(?im)^[\s⎿]*(?:You['’]ve hit your (?:usage )?limit|(?:5-hour|weekly|Opus weekly|session) limit reached|Claude AI usage limit reached)`)
	limitISORe      = regexp.MustCompile(`\b([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?:\.[0-9]+)?(?:Z|[+-][0-9]{2}:?[0-9]{2}))\b`)
	limitWaitRe     = regexp.MustCompile(`(?i)(?:try again|retry|resets?|available again|wait)\s+(?:in|after)\s+((?:[0-9]+\s*(?:hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)[\s,and]*)+)`)
	limitRetryRe    = regexp.MustCompile(`(?i)retry-after:?\s*([0-9]+)\b`)
	limitPartRe     = regexp.MustCompile(`(?i)([0-9]+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)?`)
	limitClockRe    = regexp.MustCompile(`(?i)(?:resets?|try again|available again|until)\s+(?:at\s+)?([0-9]{1,2})(?::([0-9]{2}))?\s*([ap]\.?m\.?)?(?:\s*\(([A-Za-z][\w+/-]*)\))?`)
	limitStateNames = []string{"limitWaits", "limitWaitUnknown", "limitDeclined", "limitDismissed", "limitRetries", "limitSent"}
)

// limitInfo finds a usage or rate limit in an error text of the time now. reset: when it ends (s since 1970), 0 when the text
// does not say.
func limitInfo(text string, now time.Time) (reset int64, ok bool) {
	if !limitRe.MatchString(text) {
		return 0, false
	}
	if m := limitISORe.FindString(text); m != "" {
		if ms, ok := parseISOMs(m); ok && ms > now.UnixMilli() {
			return ms / 1000, true
		}
	}
	wait := limitWaitRe.FindStringSubmatch(text)
	if wait == nil {
		wait = limitRetryRe.FindStringSubmatch(text)
	}
	if wait != nil {
		var s int64
		for _, p := range limitPartRe.FindAllStringSubmatch(wait[1], -1) {
			n, _ := strconv.ParseInt(p[1], 10, 32) // an absurd number counts as 0
			switch strings.ToLower(p[2] + "s")[0] {
			case 'h':
				n *= 3600
			case 'm':
				n *= 60
			}
			s += n
		}
		if s > 0 {
			return now.Unix() + s, true
		}
	}
	if m := limitClockRe.FindStringSubmatch(text); m != nil && (m[2] != "" || m[3] != "") {
		hour, _ := strconv.Atoi(m[1])
		minute, _ := strconv.Atoi(m[2])
		hour %= 24
		switch half := strings.ToLower(m[3]); {
		case strings.HasPrefix(half, "p") && hour < 12:
			hour += 12
		case strings.HasPrefix(half, "a") && hour == 12:
			hour = 0
		}
		zone := ssZone()
		if named, err := time.LoadLocation(m[4]); err == nil && m[4] != "" {
			zone = named
		}
		day := now.In(zone)
		at := time.Date(day.Year(), day.Month(), day.Day(), hour, minute, 0, 0, day.Location())
		if !at.After(now) {
			at = time.Date(day.Year(), day.Month(), day.Day()+1, hour, minute, 0, 0, day.Location())
		}
		return at.Unix(), true
	}
	return 0, true
}

// limitReply is true for a limit that the agent said as its reply, in a turn that it calls good (Antigravity). A normal
// answer about limits is not one: it has no warning sign at its start, or it is long.
func limitReply(reply string, now time.Time) bool {
	_, limit := limitInfo(reply, now)
	return limit && strings.HasPrefix(reply, "⚠") && len(reply) < 300
}

// limitView is what the stream says of a limit at one moment.
type limitView struct {
	busy     bool
	err      string
	errAt    time.Time
	limits   map[string]any
	limitsAt int64
	cold     float64 // the tokens of the context, cached until warmTo
	warmTo   int64
	mode     string
	model    string
	effort   string
	reply    string
}

func (s *streamState) limitView() limitView {
	s.mu.Lock()
	defer s.mu.Unlock()
	v := limitView{busy: s.busy, err: s.err, errAt: time.UnixMilli(s.errAt), limits: s.limits, limitsAt: s.limitsAt,
		mode: s.appMode(), model: s.model, effort: s.effort, reply: s.reply}
	v.cold, v.warmTo = s.cached()
	return v
}

// handOff: the message goes to a new chat. cold: the tokens that the old one would read again, nil when its cache is warm.
func (v limitView) handOff(mode string, at float64) (yes bool, cold any) {
	if v.cold > 0 && float64(v.warmTo) <= at {
		cold = int64(v.cold)
	}
	return mode == "new" || (mode == "auto" && cold != nil && v.cold >= limitColdTokens), cold
}

func windowFull(v any, now time.Time) (reset float64, full bool) {
	m, ok := v.(Msg)
	if !ok {
		m = mapOf(v)
	}
	used, _ := ceAsFloat(m["used_percentage"])
	reset, _ = ceAsFloat(m["resets_at"])
	return reset, used >= 100 && (reset == 0 || reset > float64(now.Unix()))
}

// limitReset is when the full windows of an account end, or nil.
func limitReset(limits map[string]any, now time.Time) (reset any, full bool) {
	last := 0.0
	for _, k := range []string{"fiveHour", "sevenDay"} {
		if at, f := windowFull(limits[k], now); f {
			full, last = true, max(last, at)
		}
	}
	if last > 0 {
		reset = int64(last)
	}
	return reset, full
}

// limitOf is the limit that stops a chat, with no wait: resetsAt, accounts and retry. nil: none.
func (h *Hub) limitOf(window string, v limitView, now time.Time) Msg {
	named, hit := limitInfo(v.err, v.errAt)
	var reset any
	accounts := []Msg{}
	if h.isClaude(window) {
		limits := v.limits
		if limits != nil {
			limits = h.newestLimits(window, limits, v.limitsAt)
		}
		reset, hit = limitReset(limits, now)
		if !hit && !claudeLimitRe.MatchString(v.err) {
			return nil
		}
		for _, a := range h.loadClaudeAccounts() {
			if a.Harness == window {
				continue
			}
			row := Msg{"harness": a.Harness, "name": a.Name, "signedIn": a.SignedIn, "used": nil, "resetsAt": nil}
			l := h.newestLimits(a.Harness, nil, 0) // of the last poll: the files are many
			if l == nil {
				l = h.accountLimits(a.Harness)
			}
			if l != nil {
				five, _ := ceAsFloat(mapOf(l["fiveHour"])["used_percentage"])
				seven, _ := ceAsFloat(mapOf(l["sevenDay"])["used_percentage"])
				row["used"] = max(five, seven)
				row["resetsAt"], _ = limitReset(l, now)
			}
			accounts = append(accounts, row)
		}
	} else if !hit {
		return nil
	}
	if reset == nil && named > 0 {
		reset = named
	}
	return Msg{"resetsAt": reset, "accounts": accounts, "retry": reset == nil}
}

// newestLimits is the limits of the stream (seen at at, ms) or the ones of the last poll. A stale poll never wins.
func (h *Hub) newestLimits(harness string, limits map[string]any, at int64) map[string]any {
	h.plans.mu.Lock()
	defer h.plans.mu.Unlock()
	p := h.plans.accounts[harness]
	if p == nil || p.data == nil || p.stale || p.at < at {
		return limits
	}
	return map[string]any{"fiveHour": cmp.Or(p.data["fiveHour"], limits["fiveHour"]), "sevenDay": cmp.Or(p.data["sevenDay"], limits["sevenDay"])}
}

// accountLimits is the newest known limits of an account: the kept ones, or the status line file of one of its terminals.
func (h *Hub) accountLimits(harness string) map[string]any {
	kept := mapOf(ceReadJSONMap(filepath.Join(h.cacheDir, "limits.json"))[harness])
	at, _ := ceAsFloat(kept["at"])
	files, _ := filepath.Glob(filepath.Join(globEscape(h.cacheDir), "status", "*."+harness+".json"))
	for _, f := range files {
		st := ceReadJSONMap(f)
		// The numbers are as old as the last request: its cache ends one TTL later. The file itself is written again and again.
		cache := mapOf(st["prompt_cache"])
		end, _ := ceAsFloat(cache["expires_at"])
		ttl := map[string]float64{"5m": 300, "1h": 3600}[jstr(cache["ttl"])]
		limits := mapOf(st["rate_limits"])
		if ms := (end - ttl) * 1000; ttl > 0 && ms > at && (mapOf(limits["five_hour"]) != nil || mapOf(limits["seven_day"]) != nil) {
			kept, at = map[string]any{"fiveHour": limits["five_hour"], "sevenDay": limits["seven_day"]}, ms
		}
	}
	return kept
}

func limitMode(st *stateMaps, session string) string {
	if m := jstr(st.get("limitModes", session)); m == "same" || m == "new" {
		return m
	}
	return "auto"
}

// limitKey names a limit that the user dismissed. The error text comes first: a relative wait has another reset each time.
func limitKey(l Msg, err string) string {
	if err = strings.TrimSpace(err); err == "" {
		if at, ok := ceAsFloat(l["resetsAt"]); ok && at > 0 {
			return fmt.Sprintf("at:%.0f", at)
		}
	}
	return "err:" + err
}

// limitCard is the limit of a chat-only session as its row shows it, or nil. A limit that failed the last turn starts to wait
// here by itself.
func (cm *ChatManager) limitCard(ps *ptySession, now time.Time) Msg {
	if ps.stream.replays.Load() { // half of the old output says nothing of now
		return nil
	}
	v, name := ps.stream.limitView(), ps.name
	l := cm.h.limitOf(ps.window, v, now)
	_, failed := limitInfo(v.err, v.errAt)
	save := cm.state.change(func(st *stateMaps) {
		if l == nil {
			// The chat that waits can run in a new program, which has not seen the limit.
			at, ok := st.num("limitWaits", name)
			if !ok || v.busy {
				return
			}
			l = Msg{"resetsAt": int64(at), "accounts": []Msg{}, "retry": st.has("limitWaitUnknown", name)}
			if l["retry"] == true {
				l["resetsAt"] = nil
			}
		}
		if key := jstr(st.get("limitDismissed", name)); key != "" && (key == limitKey(l, v.err) || (strings.HasPrefix(key, "at:") && key == limitKey(l, ""))) {
			l = nil
			return
		}
		reset, known := l["resetsAt"].(int64)
		retries, _ := st.num("limitRetries", name)
		// An account can be full because of another chat: only a limit that failed this one waits. After limitSent the error is
		// older than the last message: a second send of it must come from the user.
		if failed && !v.busy && !st.has("limitDeclined", name) && !st.has("limitWaits", name) && !st.has("limitSent", name) && (known || retries < limitRetryMax) {
			if known {
				st.del(name, "limitWaitUnknown")
			} else {
				reset = now.Unix() + limitRetryAfter
				st.set("limitWaitUnknown", name, true)
			}
			st.set("limitWaits", name, reset)
		}
		at, waits := st.num("limitWaits", name)
		l["wait"], l["at"] = waits, l["resetsAt"]
		when := float64(now.Unix())
		if waits {
			l["at"], when = int64(at), at
		} else if known {
			when = float64(reset)
		}
		mode := limitMode(st, name)
		l["mode"] = mode
		l["willHandOff"], l["coldTokens"] = v.handOff(mode, when)
	})
	if save != nil {
		cm.h.spawn("session state", func() {
			if err := save(); err != nil {
				cm.h.logError("session state", err.Error())
			}
		})
	}
	return l
}

// limited is true when a usage limit stopped the chat: a queued message would only fail too.
func (cm *ChatManager) limited(ps *ptySession) bool {
	v, waits := ps.stream.limitView(), false
	_, hit := limitInfo(v.err, v.errAt)
	cm.state.read(func(st *stateMaps) { waits = st.has("limitWaits", ps.name) })
	return hit || waits
}

// noteSent keeps the last message of the user: a limit sends it again.
func (cm *ChatManager) noteSent(s *SessionInfo, text string, files any) {
	_ = cm.keep(func(st *stateMaps) {
		st.set("lastSent", s.Name, text)
		if l, _ := files.([]any); len(l) > 0 {
			st.set("lastFiles", s.Name, l)
		} else {
			st.del(s.Name, "lastFiles")
		}
		st.set("limitSent", s.Name, true)
		noteStateChat(st, s)
	})
}

func noteStateChat(st *stateMaps, s *SessionInfo) {
	if id, _ := chatIDOf(s.JSONLFile).(string); id != "" && st.get("limitChat", s.Name) != id {
		st.set("limitChat", s.Name, id)
	}
}

// noteTurnEnd: the stream is newer than the last message again. A turn that ended well ends the limit too.
func (cm *ChatManager) noteTurnEnd(s *SessionInfo, failed bool) {
	_ = cm.keep(func(st *stateMaps) {
		st.del(s.Name, "limitSent")
		if !failed {
			st.del(s.Name, "limitWaits", "limitWaitUnknown", "limitDismissed", "limitRetries")
		}
		noteStateChat(st, s)
	})
}

// userSends: a new message of the user ends the wait, and the next limit waits by itself again.
func (cm *ChatManager) userSends(session string) {
	_ = cm.keep(func(st *stateMaps) {
		st.del(session, "limitWaits", "limitWaitUnknown", "limitDeclined", "limitRetries")
	})
}

// forgetOther drops the state of an earlier session with this name, but not when the session is the same chat again (the
// app opens its chats after a restart). The Rust mttyd kept no chat id: then a resume right after the start counts.
func (cm *ChatManager) forgetOther(session, resume string) {
	other := false
	_ = cm.keep(func(st *stateMaps) {
		was := jstr(st.get("limitChat", session))
		if resume != "" && (was == resume || (was == "" && time.Since(cm.state.loaded) < stateGrace)) {
			return
		}
		other = true
		st.dropSessions(func(s string) bool { return s == session })
	})
	if other {
		cm.h.queue.drop(session)
	}
}

// handleLimitWait is the limit card of the app: wait or not (`on`), the way to go on (`mode`), `dismiss`, and `retryNow`.
func (cm *ChatManager) handleLimitWait(m Msg) {
	name := m.Str("session")
	ps := cm.h.pty.get(name)
	if ps == nil || !ps.headless {
		return
	}
	now := time.Now()
	v := ps.stream.limitView()
	raw := cm.h.limitOf(ps.window, v, now)
	reset, known := ceAsFloat(m["resetsAt"])
	known = known && reset > 0
	_ = cm.keep(func(st *stateMaps) {
		if mode := m.Str("mode"); mode == "auto" || mode == "same" || mode == "new" {
			st.set("limitModes", name, mode)
		}
		if on, ok := m["on"].(bool); ok {
			st.del(name, "limitWaits", "limitWaitUnknown")
			switch {
			case !on:
				st.set("limitDeclined", name, true)
			case known:
				st.set("limitWaits", name, int64(reset))
			default:
				st.set("limitWaits", name, now.Unix()+limitRetryAfter)
				st.set("limitWaitUnknown", name, true)
			}
			if on {
				st.del(name, "limitDeclined", "limitRetries")
			}
		}
		if isTruthy(m["dismiss"]) {
			key := limitKey(raw, v.err)
			if key == "err:" && known {
				key = limitKey(Msg{"resetsAt": reset}, "")
			}
			st.set("limitDismissed", name, key)
			st.del(name, "limitWaits", "limitWaitUnknown")
		}
	})
	if isTruthy(m["retryNow"]) {
		cm.resendLimited(ps, now, true)
	}
	cm.h.BroadcastSessions()
}

// limitLoop sends the messages whose limit is over.
func (cm *ChatManager) limitLoop(ctx context.Context) {
	tick := time.NewTicker(limitTick)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			cm.lookAtLimits(time.Now())
		}
	}
}

func (cm *ChatManager) lookAtLimits(now time.Time) {
	var due []string
	cm.state.read(func(st *stateMaps) {
		for _, p := range st.m["limitWaits"] {
			due = append(due, jstr(p[0]))
		}
	})
	for _, name := range due {
		if ps := cm.h.pty.get(name); ps != nil && ps.headless {
			// Its own task: a start of a new chat takes long, and the other chats must not wait. resendLimited lets one in.
			cm.h.spawn("limit wait", func() { cm.resendLimited(ps, now, false) })
		}
	}
	if time.Since(cm.state.loaded) > stateGrace {
		live := map[string]bool{}
		cm.h.mu.RLock()
		for s := range cm.h.sessions {
			live[s] = true
		}
		cm.h.mu.RUnlock()
		_ = cm.keep(func(st *stateMaps) { st.dropSessions(func(s string) bool { return !live[s] }) })
	}
}

// resendLimited sends the last message of a chat again when its wait is over, or now: into the same chat, or into a new one with
// a summary. The claim is in the file before the send: a stop of mttyd in between loses the wait, and never sends twice.
func (cm *ChatManager) resendLimited(ps *ptySession, now time.Time, force bool) {
	h, name := cm.h, ps.name
	s := h.sessionByName(name)
	if s == nil || s.Gen != ps.gen || ps.stream.replays.Load() {
		return
	}
	if _, runs := cm.resending.LoadOrStore(name, true); runs {
		return
	}
	defer cm.resending.Delete(name)
	card := cm.limitCard(ps, now)
	v := ps.stream.limitView()
	if v.busy || (force && card == nil) {
		return
	}
	key := limitKey(h.limitOf(ps.window, v, now), v.err)
	claimed, handOff := false, false
	var text string
	var files []any
	err := cm.keep(func(st *stateMaps) {
		at, waits := st.num("limitWaits", name)
		if !force && (!waits || float64(now.Unix()) < at+limitSlack) {
			return
		}
		claimed = true
		if force {
			st.del(name, "limitDeclined", "limitRetries", "limitDismissed")
		} else if st.has("limitWaitUnknown", name) {
			n, _ := st.num("limitRetries", name)
			st.set("limitRetries", name, n+1)
		}
		st.del(name, "limitWaits", "limitWaitUnknown")
		st.set("limitSent", name, true)
		if handOff, _ = v.handOff(limitMode(st, name), float64(now.Unix())); handOff {
			st.set("limitDeclined", name, true)
			st.set("limitDismissed", name, key)
		}
		text, files = strings.TrimSpace(jstr(st.get("lastSent", name))), slices.Clone(listOf(st.get("lastFiles", name)))
	})
	if !claimed {
		return
	}
	if text == "" && len(files) == 0 {
		text = "Continue."
	}
	why := ""
	switch {
	case err != nil: // not in the file: after a restart the message would go again
		why = err.Error()
	case handOff:
		var to string
		if to, why = h.handOffChat(s, v, text, files); why == "" {
			h.queue.move(name, to) // the messages that wait go on there too
		}
	default:
		why = h.sendMessage(name, Msg{"text": text, "files": files})
	}
	if why != "" {
		h.logError("limit wait: the message did not go in", why)
		// The card stays with no wait: the user sends it from there.
		_ = cm.keep(func(st *stateMaps) {
			st.del(name, "limitDismissed")
			st.set("limitDeclined", name, true)
		})
		h.Broadcast(Msg{"t": "error", "session": name, "error": "The message did not go out after the limit: " + why})
	} else if handOff {
		ps.stream.mu.Lock()
		if ps.stream.err == v.err {
			ps.stream.err = ""
		}
		ps.stream.mu.Unlock()
	}
	h.BroadcastSessions()
}

// handOffChat goes on with a chat in a new one, which reads a short summary and not the whole context. It returns its
// name, or the error.
func (h *Hub) handOffChat(s *SessionInfo, v limitView, text string, files []any) (to, why string) {
	parts := []string{"Continuing from a previous chat that hit a usage limit (fresh session to avoid cold-cache cost)."}
	if recent := h.recentTurns(*s, v.reply); len(recent) > 0 {
		parts = append(append(parts, "Recent context:"), recent...)
	}
	parts = append(parts, "Please continue with this request:\n"+cmp.Or(text, "Continue."))
	m := Msg{"harness": s.Window, "cwd": s.Path, "headless": true, "mode": v.mode, "bypass": v.mode == "bypassPermissions", "model": "", "effort": "",
		"guard": pathExists(s.StatusFile + ".guard"), "text": strings.Join(parts, "\n\n"), "files": files}
	if modelRe.MatchString(v.model) {
		m["model"] = v.model
	}
	if effortRe.MatchString(v.effort) {
		m["effort"] = v.effort
	}
	to, err := h.newSession(m)
	if err != nil {
		return "", err.Error()
	}
	return to, ""
}

// recentTurns is the last messages of a chat, cut short.
func (h *Hub) recentTurns(s SessionInfo, reply string) (out []string) {
	var items []Msg
	for _, p := range h.chat.transcripts(s) {
		if fi, err := os.Stat(p); err == nil {
			items = mergeByTime(items, (&tailFile{path: p}).readEnd(fi.Size(), &txImages{}))
		}
	}
	for i := len(items) - 1; i >= 0 && len(out) < 6; i-- {
		who := map[any]string{"user": "User: ", "text": "Reply: "}[items[i]["kind"]]
		if text := strings.TrimSpace(jstr(items[i]["text"])); who != "" && text != "" {
			out = append(out, who+cutDots(text, 800))
		}
	}
	if len(out) == 0 && strings.TrimSpace(reply) != "" {
		out = append(out, "Reply: "+cutDots(strings.TrimSpace(reply), 800))
	}
	slices.Reverse(out)
	return out
}

// cached gives the tokens of the context when a part of it is in the prompt cache, and when that ends (s). s.mu is held.
func (s *streamState) cached() (tokens float64, until int64) {
	n := func(k string) float64 { v, _ := ceAsFloat(s.lastUsage[k]); return v }
	cached := n("cache_read_input_tokens") + n("cache_creation_input_tokens")
	if cached == 0 {
		return 0, 0
	}
	life := int64(300)
	if s.cacheTTL == "1h" {
		life = 3600
	}
	return math.Round(n("input_tokens") + cached), s.lastUsageAt + life
}
