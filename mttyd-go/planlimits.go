package main

// The live plan limits of the Claude Code accounts, from the OAuth usage API: the port of history/planusage.rs. The user
// allowed mttyd to read the access token of each account for this one purpose. The token stays in fetchPlanUsage: it is
// never logged, stored or sent anywhere else, and the login file is never written or refreshed.

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"path/filepath"
	"reflect"
	"slices"
	"sync"
	"time"
)

const (
	planTick = 5 * time.Second
	planPoll = 30 * time.Second // the interval while an app is connected
	planSlow = time.Minute      // after a 401, and from the first 429 on
	planMax  = 5 * time.Minute  // the longest wait after 429s in a row
	planWait = 8 * time.Second  // the Usage page waits this long for an answer
	agyFresh = 10 * time.Second // a tap or the end of a turn asks agy again only after this

	resetGrace = 2 * time.Second // after the reset time of a limit, before the next request
	resetRetry = time.Minute     // the first wait when the old limit is still there; it doubles
	resetMax   = 16 * time.Minute
)

var (
	planUsageURL = "https://api.anthropic.com/api/oauth/usage"
	// A redirect would take the token to another address.
	planHTTP = &http.Client{Timeout: 15 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
)

// planState is the poll of one account.
type planState struct {
	data  Msg // the last answer: fiveHour, sevenDay, windows
	at    int64
	stale bool // the token is old
	was   int  // the status of the last answer
	slow  bool
	fails int // 429s in a row
	next  time.Time
	busy  chan struct{}  // a request runs: closed at its end
	kept  map[string]any // of limits.json, read once while there is no answer
}

type planPolls struct {
	fileMu   sync.Mutex // over each change of limits.json
	mu       sync.Mutex
	accounts map[string]*planState
	others   map[string]Msg // the last row of an agent that nobody polls: Codex, Antigravity
	due      time.Time      // the next reset of the rows that the Usage page got; zero: none
	retries  int
}

// resets calls fn for the reset time of each limit in a row of the Usage page, or in an answer of an account.
func resets(row Msg, fn func(at time.Time)) {
	windows, _ := row["windows"].([]any)
	for _, v := range append([]any{row["fiveHour"], row["sevenDay"]}, windows...) {
		w, ok := v.(Msg)
		if !ok {
			w = mapOf(v)
		}
		if at, _ := ceAsFloat(w["resets_at"]); at > 0 {
			fn(time.Unix(int64(at), 0))
		}
	}
}

// nextReset is the first reset after now; zero: none.
func nextReset(row Msg, now time.Time) (next time.Time) {
	resets(row, func(at time.Time) {
		if at.After(now) && (next.IsZero() || at.Before(next)) {
			next = at
		}
	})
	return next
}

// resetPassed: a limit of the row ended, so its number is old.
func resetPassed(row Msg, now time.Time) (passed bool) {
	resets(row, func(at time.Time) { passed = passed || !at.After(now) })
	return passed
}

func planWindow(v any) Msg {
	w := mapOf(v)
	used, ok := w["utilization"].(float64)
	if !ok {
		return nil
	}
	var at any
	if ms, ok := parseISOMs(jstr(w["resets_at"])); ok && ms/1000 != 0 {
		at = ms / 1000
	}
	return Msg{"used_percentage": used, "resets_at": at}
}

// parsePlanUsage gives the answer of the API in the shape of the status line, or nil when it has no window.
func parsePlanUsage(j map[string]any) Msg {
	out := Msg{"fiveHour": nil, "sevenDay": nil}
	for k, from := range map[string]string{"fiveHour": "five_hour", "sevenDay": "seven_day"} {
		if w := planWindow(j[from]); w != nil {
			out[k] = w
		}
	}
	if out["fiveHour"] == nil && out["sevenDay"] == nil {
		return nil
	}
	windows, have := []any{}, map[string]bool{}
	add := func(name string, w Msg) {
		if label := name + " (7 days)"; w != nil && !have[label] {
			have[label], w["label"] = true, label
			windows = append(windows, w)
		}
	}
	add("Opus", planWindow(j["seven_day_opus"]))
	add("Sonnet", planWindow(j["seven_day_sonnet"]))
	// The weekly limit of one model (Fable) comes only as a row of `limits`.
	for _, v := range listOf(j["limits"]) {
		l := mapOf(v)
		if name := jstr(mapOf(mapOf(l["scope"])["model"])["display_name"]); l["kind"] == "weekly_scoped" && name != "" {
			add(name, planWindow(map[string]any{"utilization": l["percent"], "resets_at": l["resets_at"]}))
		}
	}
	out["windows"] = windows
	return out
}

// step takes the answer of a request. status 0: no login or no network.
func (s *planState) step(status int, data Msg, now time.Time) {
	wait := planPoll
	if status == http.StatusOK && data != nil {
		s.data, s.at, s.stale, s.fails = data, now.UnixMilli(), false, 0
	} else if status == http.StatusTooManyRequests {
		s.slow = true // the API limits its callers: this account stays at one request a minute
		s.next = now.Add(min(planSlow<<min(s.fails, 4), planMax))
		s.fails++
		return
	} else {
		s.fails = 0
		if status == http.StatusUnauthorized { // Claude Code refreshes the token at its next run
			s.stale, wait = true, planSlow
		}
	}
	if s.slow {
		wait = planSlow
	}
	s.next = now.Add(wait)
	if at := nextReset(data, now); !s.slow && !at.IsZero() && at.Add(resetGrace).Before(s.next) {
		s.next = at.Add(resetGrace)
	}
}

// fetchPlanUsage asks the API with the login of the config folder dir.
func fetchPlanUsage(dir string) (int, Msg) {
	var login struct {
		ClaudeAiOauth struct{ AccessToken string }
	}
	if !ceReadJSON(filepath.Join(dir, ".credentials.json"), &login) || login.ClaudeAiOauth.AccessToken == "" {
		return 0, nil
	}
	req, err := http.NewRequest(http.MethodGet, planUsageURL, nil)
	if err != nil {
		return 0, nil
	}
	req.Header.Set("Authorization", "Bearer "+login.ClaudeAiOauth.AccessToken)
	req.Header.Set("anthropic-beta", "oauth-2025-04-20")
	res, err := planHTTP.Do(req)
	if err != nil {
		return 0, nil
	}
	defer res.Body.Close()
	var body map[string]any
	if res.StatusCode != http.StatusOK || json.NewDecoder(io.LimitReader(res.Body, 1<<20)).Decode(&body) != nil {
		return res.StatusCode, nil
	}
	return res.StatusCode, parsePlanUsage(body)
}

// askPlan starts a request for an account when it is due or force is set. The channel closes at its end; nil: not due.
func (h *Hub) askPlan(a claudeAccount, force bool) <-chan struct{} {
	p := &h.plans
	p.mu.Lock()
	defer p.mu.Unlock()
	s := p.accounts[a.Harness]
	if s == nil {
		s = &planState{}
		if p.accounts == nil {
			p.accounts = map[string]*planState{}
		}
		p.accounts[a.Harness] = s
	}
	if s.busy != nil {
		return s.busy
	}
	if !force && time.Now().Before(s.next) {
		return nil
	}
	done := make(chan struct{})
	s.busy = done
	h.spawn("plan limits", func() {
		status, data, news := 0, Msg(nil), false
		defer func() { // also after a panic: the account must not wait for ever
			now := time.Now()
			if status == http.StatusOK && data != nil {
				h.keepLimits(a.Harness, data, now.UnixMilli())
			}
			p.mu.Lock()
			news = data != nil && sigOf(data) != sigOf(s.data) || (status == http.StatusUnauthorized) != (s.was == http.StatusUnauthorized)
			if status != s.was && status != http.StatusOK && status != http.StatusTooManyRequests && status != 0 { // once, not at each try; step waits out a 429
				h.logError("usage of "+a.Harness, http.StatusText(status))
			}
			s.was = status
			s.step(status, data, now)
			s.busy = nil
			close(done)
			p.mu.Unlock()
			if news {
				h.tellAccounts(false)
			}
		}()
		status, data = fetchPlanUsage(a.Dir)
	})
	return done
}

// keepLimits writes the limits of an account to limits.json, for the time after a restart.
func (h *Hub) keepLimits(harness string, data Msg, at int64) {
	if data["fiveHour"] == nil && data["sevenDay"] == nil {
		return
	}
	h.plans.fileMu.Lock()
	defer h.plans.fileMu.Unlock()
	file := filepath.Join(h.cacheDir, "limits.json")
	all := map[string]any{}
	if ceReadJSON(file, &all); all == nil {
		all = map[string]any{}
	}
	old := mapOf(all[harness])
	if was, _ := ceAsFloat(old["at"]); int64(was) >= at {
		return
	}
	row := map[string]any{"fiveHour": data["fiveHour"], "sevenDay": data["sevenDay"], "at": at}
	var next map[string]any
	if b, err := json.Marshal(row); err != nil || json.Unmarshal(b, &next) != nil {
		return
	}
	if reflect.DeepEqual(old["fiveHour"], next["fiveHour"]) && reflect.DeepEqual(old["sevenDay"], next["sevenDay"]) {
		return // planRow has the newer time: no write every 30 s
	}
	all[harness] = row
	if err := ceWriteJSONAtomic(file, all); err != nil {
		h.logError("limits.json", err.Error())
	}
}

// pollPlans asks for the limits of each signed-in account while an app is connected.
func (h *Hub) pollPlans(ctx context.Context) {
	h.spawn("limit waits", func() { h.chat.limitLoop(ctx) })
	tick := time.NewTicker(planTick)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			if len(h.clientList(func(*Client) bool { return true })) > 0 {
				h.askPlans(false)
				if agyDue() && h.agyWorks() && h.apAgySignedIn() {
					h.askAgy(false)
				}
				h.tellReset(time.Now())
			}
		}
	}
}

// noteReset plans the next usage-all from the rows that go out now.
func (h *Hub) noteReset(list []Msg, now time.Time) {
	var next time.Time
	old := false
	for _, row := range list {
		if row["signedIn"] != true { // nobody can ask for this account
			continue
		}
		if at := nextReset(row, now); !at.IsZero() && (next.IsZero() || at.Before(next)) {
			next = at
		}
		old = old || resetPassed(row, now)
	}
	if !next.IsZero() {
		next = next.Add(resetGrace)
	}
	p := &h.plans
	p.mu.Lock()
	defer p.mu.Unlock()
	if !old {
		p.retries = 0
	} else {
		retry := now.Add(min(resetRetry<<min(p.retries, 4), resetMax))
		if p.retries++; next.IsZero() || retry.Before(next) {
			next = retry
		}
	}
	p.due = next
}

// tellReset sends a new usage-all to the links that asked for one, when a limit that it showed has reset.
func (h *Hub) tellReset(now time.Time) {
	asked := h.clientList(func(c *Client) bool { return c.usageAll.Load() })
	p := &h.plans
	p.mu.Lock()
	due := len(asked) > 0 && !p.due.IsZero() && !now.Before(p.due)
	if due {
		p.due = time.Time{} // usageRows sets the next one
	}
	p.mu.Unlock()
	if !due {
		return
	}
	h.spawn("usage after a reset", func() {
		h.refreshPlans(false)
		h.tellAccounts(false)
	})
}

func (h *Hub) askPlans(force bool) (running []<-chan struct{}) {
	for _, a := range h.loadClaudeAccounts() {
		if a.SignedIn {
			if done := h.askPlan(a, force); done != nil {
				running = append(running, done)
			}
		}
	}
	return running
}

// askAgy asks agy for its limits, which takes some seconds, and tells the links when they changed. The channel closes at the end.
// force: also when the last answer is not old yet, but not for one of the last seconds.
func (h *Hub) askAgy(force bool) <-chan struct{} {
	last := func() (int64, string) {
		apAgyMu.Lock()
		defer apAgyMu.Unlock()
		return apAgyPoll.at, sigOf(apAgyPoll.data)
	}
	done := make(chan struct{})
	h.spawn("Antigravity usage", func() {
		defer close(done)
		at, was := last()
		h.apAgyUsage(force && time.Since(time.UnixMilli(at)) > agyFresh)
		if _, now := last(); now != was {
			h.tellAccounts(true)
		}
	})
	return done
}

func agyDue() bool {
	apAgyMu.Lock()
	defer apAgyMu.Unlock()
	return !apAgyPoll.busy && time.Now().UnixMilli() >= apAgyPoll.next
}

// agyWorks: a chat of Antigravity has a turn or subagents that run. A turn can take hours, and its limits go down meanwhile.
func (h *Hub) agyWorks() bool {
	var names []string
	h.mu.RLock()
	for _, s := range h.sessions {
		if s.Window == "antigravity" {
			names = append(names, s.Name)
		}
	}
	h.mu.RUnlock()
	return slices.ContainsFunc(names, func(name string) bool {
		ps := h.pty.get(name)
		if ps == nil {
			return false
		}
		if ps.busy.Load() {
			return true
		}
		ps.stream.mu.Lock()
		defer ps.stream.mu.Unlock()
		return ps.stream.jobs.helperCount() > 0
	})
}

// refreshPlans asks for the limits of all accounts and waits for the answers, 8 s at most. force: also those not due yet.
func (h *Hub) refreshPlans(force bool) {
	end := time.After(planWait)
	running := h.askPlans(force)
	if h.apAgySignedIn() { // a kept answer shows at once
		done := h.askAgy(force)
		if row := h.apAgyPlan(); row == nil || row["at"] == int64(0) || resetPassed(row, time.Now()) {
			running = append(running, done)
		}
	}
	for _, done := range running {
		select {
		case <-done:
		case <-end:
			return
		}
	}
}

// withPlan puts the last poll into the usage of a chat, when it is newer than what the chat heard itself (at, ms): Claude Code
// tells its limits only with a request. A chat that heard none gets the last ones of its account, as the Usage page shows them.
func (h *Hub) withPlan(harness string, usage any, at int64) any {
	u, _ := usage.(Msg)
	h.plans.mu.Lock()
	defer h.plans.mu.Unlock()
	data := map[string]any(h.plans.others[harness])
	if p := h.plans.accounts[harness]; p != nil {
		data = p.data
		if old := p.stale || p.at <= at; old && (u["fiveHour"] != nil || u["sevenDay"] != nil) {
			return usage
		} else if data == nil || old {
			if p.data == nil && p.kept == nil {
				if p.kept = h.accountLimits(harness); p.kept == nil {
					p.kept = map[string]any{}
				}
			}
			data = runningLimits(data, p.kept, time.Now())
		}
	}
	if data == nil {
		return usage
	}
	if u == nil {
		u = Msg{"context": nil, "cache": nil, "model": nil, "modelId": nil, "effort": nil, "fiveHour": nil, "sevenDay": nil, "windows": []Msg{}}
	}
	for _, k := range []string{"fiveHour", "sevenDay", "windows"} {
		if v := data[k]; v != nil {
			u[k] = v
		}
	}
	return u
}

// runningLimits is data, or else kept, without the windows that ended before now: nobody knows their new numbers.
func runningLimits(data Msg, kept map[string]any, now time.Time) map[string]any {
	from := map[string]any(data)
	if from == nil {
		from = kept
	}
	out := map[string]any{}
	for _, k := range []string{"fiveHour", "sevenDay"} {
		v := from[k]
		m := mapOf(v)
		if w, ok := v.(Msg); ok {
			m = w
		}
		if at, _ := ceAsFloat(m["resets_at"]); m != nil && (at <= 0 || int64(at) > now.Unix()) {
			out[k] = m
		}
	}
	return out
}

// tellAccounts sends the limits of all accounts to the links that asked for them once. With no such link it reads the stores of
// all agents only for the chats of Codex and Antigravity (withPlan): after their turn (others), and once after the start.
func (h *Hub) tellAccounts(others bool) {
	asked := h.clientList(func(c *Client) bool { return c.usageAll.Load() })
	h.plans.mu.Lock()
	known := h.plans.others != nil
	h.plans.mu.Unlock()
	if len(asked) == 0 && known && !others {
		return
	}
	m := Msg{"t": "usage-all", "list": h.usageRows()}
	for _, c := range asked {
		_ = c.SendJSON(m)
	}
}

// planAfterTurn reads the limits of an agent that tells them only elsewhere: Codex in its chat file, Antigravity by a command.
func (h *Hub) planAfterTurn(harness string) {
	switch harness {
	case "antigravity":
		<-h.askAgy(true)
	case "codex":
	default:
		return
	}
	h.tellAccounts(true)
}

// planRow puts the live limits of its account into a row of the Usage page. With no answer yet the kept ones stay.
func (h *Hub) planRow(row Msg) {
	h.plans.mu.Lock()
	defer h.plans.mu.Unlock()
	s := h.plans.accounts[row.Str("harness")]
	if s == nil {
		return
	}
	row["oldSignIn"] = s.was == http.StatusUnauthorized
	if s.data != nil {
		for k, v := range s.data {
			row[k] = v
		}
		row["at"], row["stale"] = s.at, s.stale
	}
}
