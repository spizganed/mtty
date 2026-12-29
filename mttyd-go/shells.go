package main

import (
	"cmp"
	"encoding/json"
	"maps"
	"math"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

// ---- the background shells and the scheduled jobs of a chat

// streamJobs is what an agent left running beside its turn: background shells, and scheduled jobs (CronCreate). Both live as
// long as the process of the agent. The lists keep their order. The lock is the one of streamState.
type streamJobs struct {
	shells    []bgShell
	bash      map[string]bgShell // task -> shell info of every shell task: one can go to the background later
	crons     []cronJob
	agents    map[string]string // task -> what a running subagent does
	waiting   map[string]string // task -> a subagent paused while waiting for a background job
	agentDesc map[string]string // task -> last known description of a subagent
	calls     map[string]string // the tool call of a subagent -> its task
	starts    map[string]string // task -> the last call that started or woke it
}

type bgShell struct {
	task, tool, desc, parent string
	ownedBySubagent          bool
	startedAt                int64 // ms
}

type cronJob struct {
	id, tool, task string
	once           bool
	next           float64 // ms
}

func (j *streamJobs) endShell(task string) {
	delete(j.bash, task)
	j.shells = slices.DeleteFunc(j.shells, func(s bgShell) bool { return s.task == task })
}

func (j *streamJobs) addShell(s bgShell) {
	j.shells = append(slices.DeleteFunc(j.shells, func(x bgShell) bool { return x.task == s.task }), s)
}

func (j *streamJobs) hasShellFor(task string) bool {
	return task != "" && slices.ContainsFunc(j.shells, func(s bgShell) bool { return s.parent == task })
}

func (j *streamJobs) agentName(task string) string {
	if task == "" {
		return ""
	}
	return cmp.Or(j.agents[task], j.waiting[task], j.agentDesc[task])
}

func (j *streamJobs) helperCount() int {
	n := len(j.agents)
	for task := range j.waiting {
		if _, ok := j.agents[task]; !ok {
			n++
		}
	}
	return n
}

func (j *streamJobs) helperToolIDs(set map[string]string) []string {
	if len(set) == 0 {
		return nil
	}
	out := make([]string, 0, len(set))
	for task := range set {
		if tool := j.starts[task]; tool != "" {
			out = append(out, tool)
		}
	}
	slices.Sort(out)
	return slices.Compact(out)
}

func (j *streamJobs) addCron(c cronJob) {
	j.crons = append(slices.DeleteFunc(j.crons, func(x cronJob) bool { return x.id == c.id }), c)
}

func (j *streamJobs) endCron(id string) {
	if id == "" {
		return
	}
	digits := strings.Map(func(r rune) rune {
		if r >= '0' && r <= '9' {
			return r
		}
		return -1
	}, id[strings.LastIndexByte(id, '/')+1:])
	taskLike := strings.Contains(id, "/") || (len(id) >= 4 && strings.EqualFold(id[:4], "task"))
	j.crons = slices.DeleteFunc(j.crons, func(c cronJob) bool {
		return c.id == id || c.task == id || (c.task == "" && taskLike && c.id == "task"+digits)
	})
}

// feed takes one line of the output. True: the marks of the session changed.
func (j *streamJobs) feed(e map[string]any, at time.Time) bool {
	shells, crons, agents, waiting := len(j.shells), len(j.crons), len(j.agents), len(j.waiting)
	changed := false
	switch typ := jstr(e["type"]); typ {
	case "system":
		task, tool := jstr(e["task_id"]), jstr(e["tool_use_id"])
		switch sub := jstr(e["subtype"]); {
		case sub == "task_started" && task != "" && e["task_type"] == "local_bash":
			if j.bash == nil {
				j.bash = map[string]bgShell{}
			}
			startedAt := at.UnixMilli()
			if ts, ok := parseISOMs(jstr(e["written_at"])); ok {
				startedAt = ts
			}
			parent := strings.TrimSpace(jstr(e["parent_task_id"]))
			sh := bgShell{
				task:            task,
				tool:            tool,
				desc:            strings.TrimSpace(jstr(e["description"])),
				parent:          parent,
				ownedBySubagent: isTruthy(e["owned_by_subagent"]) || parent != "",
				startedAt:       startedAt,
			}
			j.bash[task] = sh
			if isTruthy(e["is_backgrounded"]) {
				j.addShell(sh)
				changed = true
			}
		case sub == "task_started" && task != "" && e["task_type"] == "local_agent":
			if j.agents == nil {
				j.agents, j.calls, j.starts, j.agentDesc = map[string]string{}, map[string]string{}, map[string]string{}, map[string]string{}
			}
			if tool != "" {
				j.calls[tool], j.starts[task] = task, tool
			}
			desc := cmp.Or(strings.TrimSpace(jstr(e["description"])), strings.TrimSpace(jstr(e["subagent_type"])), j.agentDesc[task], "subagent")
			j.agents[task], j.agentDesc[task] = desc, desc
			if _, was := j.waiting[task]; was {
				delete(j.waiting, task)
				changed = true
			}
		case sub == "task_notification":
			if task != "" && tool != "" {
				if j.starts == nil {
					j.calls, j.starts = map[string]string{}, map[string]string{}
				}
				if j.starts[task] == "" {
					j.calls[tool], j.starts[task] = task, tool
				}
			}
			_, inAgents := j.agents[task]
			_, inWaiting := j.waiting[task]
			desc := j.agentName(task)
			status := jstr(e["status"])
			delete(j.agents, task)
			if (inAgents || inWaiting) && (status == "" || status == "completed") && j.hasShellFor(task) {
				if j.waiting == nil {
					j.waiting = map[string]string{}
				}
				j.waiting[task] = cmp.Or(desc, "subagent")
				changed = true
			} else if inWaiting {
				delete(j.waiting, task)
				changed = true
			}
			j.endShell(task)
		case sub == "task_updated":
			patch := mapOf(e["patch"])
			if st := jstr(patch["status"]); st != "" && st != "running" && st != "pending" {
				_, inAgents := j.agents[task]
				_, inWaiting := j.waiting[task]
				desc := j.agentName(task)
				delete(j.agents, task)
				if (inAgents || inWaiting) && st == "completed" && j.hasShellFor(task) {
					if j.waiting == nil {
						j.waiting = map[string]string{}
					}
					j.waiting[task] = cmp.Or(desc, "subagent")
					changed = true
				} else if inWaiting {
					delete(j.waiting, task)
					changed = true
				}
				j.endShell(task)
			} else if st == "running" && j.waiting[task] != "" {
				if j.agents == nil {
					j.agents = map[string]string{}
				}
				j.agents[task] = j.waiting[task]
				delete(j.waiting, task)
				changed = true
			} else if sh, ok := j.bash[task]; ok && isTruthy(patch["is_backgrounded"]) {
				j.addShell(sh)
				changed = true
			}
		case sub == "background_tasks_changed":
			if rawW, ok := e["waiting_task_ids"]; ok {
				nextWaiting := map[string]string{}
				for _, raw := range listOf(rawW) {
					if id := strings.TrimSpace(jstr(raw)); id != "" {
						desc := cmp.Or(j.agentName(id), "subagent")
						nextWaiting[id] = desc
						if j.agentDesc == nil {
							j.agentDesc = map[string]string{}
						}
						j.agentDesc[id] = desc
						delete(j.agents, id)
					}
				}
				if !maps.Equal(j.waiting, nextWaiting) {
					j.waiting = nextWaiting
					changed = true
				}
			}
			if rawT, ok := e["tasks"]; ok {
				liveBash := map[string]bool{}
				for _, raw := range listOf(rawT) {
					tm := mapOf(raw)
					tid := strings.TrimSpace(jstr(tm["task_id"]))
					if tid == "" || jstr(tm["task_type"]) != "local_bash" {
						continue
					}
					liveBash[tid] = true
					desc := strings.TrimSpace(jstr(tm["description"]))
					if idx := slices.IndexFunc(j.shells, func(s bgShell) bool { return s.task == tid }); idx >= 0 {
						if j.shells[idx].desc == "" && desc != "" {
							j.shells[idx].desc = desc
							changed = true
						}
					} else if sh, ok := j.bash[tid]; ok {
						if sh.desc == "" && desc != "" {
							sh.desc = desc
						}
						j.addShell(sh)
						changed = true
					} else {
						j.addShell(bgShell{task: tid, tool: tid, desc: desc, ownedBySubagent: true, startedAt: at.UnixMilli()})
						changed = true
					}
				}
				before := len(j.shells)
				j.shells = slices.DeleteFunc(j.shells, func(s bgShell) bool { return !liveBash[s.task] })
				if len(j.shells) != before {
					changed = true
				}
			}
		case sub == "cron_scheduled" && isTruthy(e["id"]): // a bridge says it with a frame
			next, _ := ceAsFloat(e["next"])
			j.addCron(cronJob{jstr(e["id"]), tool, task, e["once"] != false, next})
		case sub == "cron_cancelled":
			if id := jstr(e["id"]); id != "" {
				task = id
			}
			j.endCron(task)
		}
	case "assistant", "user": // Claude Code: the result of CronCreate names the job, CronDelete ends it
		for _, x := range listOf(mapOf(e["message"])["content"]) {
			b := mapOf(x)
			in := mapOf(b["input"])
			switch {
			case typ == "assistant" && b["type"] == "tool_use" && b["name"] == "CronDelete":
				j.endCron(jstr(in["id"]))
			case typ == "assistant" && b["type"] == "tool_use" && b["name"] == "KillShell":
				j.endCron(jstr(in["shell_id"]))
			case typ == "user" && b["type"] == "tool_result":
				r := mapOf(e["tool_use_result"])
				// The answer of a subagent ends it. One in the background only says that it started.
				if task, ok := j.calls[jstr(b["tool_use_id"])]; ok && r["status"] != "async_launched" {
					desc := j.agentName(task)
					delete(j.agents, task)
					if !isTruthy(b["is_error"]) && j.hasShellFor(task) {
						if j.waiting == nil {
							j.waiting = map[string]string{}
						}
						j.waiting[task] = cmp.Or(desc, "subagent")
						changed = true
					}
				}
				if isTruthy(r["id"]) && isTruthy(r["humanSchedule"]) {
					next, _ := ceAsFloat(r["nextFireAt"])
					j.addCron(cronJob{jstr(r["id"]), jstr(b["tool_use_id"]), "", r["recurring"] == false, next})
				}
			}
		}
	}
	return changed || len(j.shells) != shells || len(j.crons) != crons || len(j.agents) != agents || len(j.waiting) != waiting
}

// open is true while something works that the agent can still wait for. A job that repeats never ends.
func (j *streamJobs) open() bool {
	now := float64(time.Now().UnixMilli())
	return len(j.shells)+j.helperCount() > 0 || slices.ContainsFunc(j.crons, func(c cronJob) bool { return c.once && c.next > now })
}

// row puts the marks into the session row of the app. A job that fires once is gone after it did.
func (j *streamJobs) row(m Msg) {
	shells, crons := []string{}, []string{}
	var subShells []Msg
	for _, s := range j.shells {
		id := cmp.Or(s.tool, s.task)
		shells = append(shells, id)
		if s.ownedBySubagent {
			entry := Msg{"task": s.task, "tool": id, "desc": s.desc, "startedAt": s.startedAt}
			if p := j.agentName(s.parent); p != "" {
				entry["parent"] = p
			}
			if pt := j.starts[s.parent]; pt != "" {
				entry["parentTool"] = pt
			}
			subShells = append(subShells, entry)
		}
	}
	now := float64(time.Now().UnixMilli())
	for _, c := range j.crons {
		if !c.once || c.next > now {
			crons = append(crons, c.tool)
		}
	}
	m["shells"], m["shellTools"], m["cronTools"] = len(shells), shells, crons
	if len(subShells) > 0 {
		m["subagentShells"] = subShells
	}
	if w := j.helperToolIDs(j.waiting); len(w) > 0 {
		m["waitingHelpers"] = w
	}
	if r := j.helperToolIDs(j.agents); len(r) > 0 {
		m["runningHelpers"] = r
	}
}

// ---- the alerts of the phone

const (
	alertsMax = 20
	alertKeep = 10 * time.Minute
)

// missedAlerts are the alerts that came while no app was linked: Android can stop the app while the agents work.
type missedAlerts struct {
	mu   sync.Mutex
	list []missedAlert
}

type missedAlert struct {
	at time.Time
	m  Msg
}

// alert tells the phone. With no link it waits for the next one; a session keeps its newest.
func (h *Hub) alert(m Msg) {
	h.missed.mu.Lock() // a link that opens now sees the alert here or gets it as a client
	defer h.missed.mu.Unlock()
	if links := h.phoneClients(nil); len(links) > 0 {
		for _, c := range links {
			_ = c.SendJSON(m)
		}
		return
	}
	l := slices.DeleteFunc(h.missed.list, func(a missedAlert) bool { return a.m["session"] == m["session"] })
	l = append(l, missedAlert{time.Now(), m})
	h.missed.list = l[max(0, len(l)-alertsMax):]
}

func (h *Hub) replayAlerts(c *Client) {
	h.missed.mu.Lock()
	defer h.missed.mu.Unlock()
	for _, a := range h.missed.list {
		if time.Since(a.at) < alertKeep {
			_ = c.SendJSON(a.m)
		}
	}
	h.missed.list = nil
}

// hostNotify makes an alert of a desktop notification (OSC 9, 99, 777) of an agent in a terminal. Claude Code has its Stop
// hook for that.
func (h *Hub) hostNotify(m *hostMsg) {
	ps := h.pty.get(m.ID)
	if ps == nil || ps.headless || ps.window == "shell" || h.isClaude(ps.window) {
		return
	}
	title, text := m.Title, m.Body
	if title == "" {
		title = ps.window
	}
	if text == "" {
		text = ps.window + " finished in " + filepath.Base(ps.path)
	}
	h.alert(Msg{"t": "alert", "session": ps.name, "kind": "done", "title": title, "text": text})
}

// ---- the commands of a shell

const shellOutputMax = 64 << 10

// shellCommands gives the last commands of a shell from its log (mttyd/shell writes it), the newest last, and the output of
// the last `outputs` ones by the marks of the PTY host.
func (h *Hub) shellCommands(session string, count, outputs int) ([]Msg, error) {
	log, _ := os.ReadFile(filepath.Join(h.cacheDir, "status", session+".shell.json.cmds"))
	list := []Msg{}
	for _, line := range strings.Split(string(log), "\n") {
		var e map[string]any
		if json.Unmarshal([]byte(line), &e) != nil {
			continue
		}
		if _, ok := e["start"]; ok {
			list = append(list, Msg{"cmd": e["cmd"], "time": e["time"], "running": true})
		} else if _, ok := e["end"]; ok && len(list) > 0 && list[len(list)-1]["running"] == true {
			last := list[len(list)-1]
			from, _ := ceAsFloat(last["time"])
			to, _ := ceAsFloat(e["time"])
			last["running"], last["exit"], last["seconds"] = false, e["exit"], to-from
		}
	}
	list = list[max(0, len(list)-min(max(count, 1), 500)):]
	ps := h.pty.get(session)
	if ps == nil {
		return nil, errNoSession(session)
	}
	outputs = min(max(outputs, 0), len(list))
	if outputs == 0 {
		return list, nil
	}
	var marks []hostSession
	if ps.hosted {
		if r, err := h.pty.hostRequest("commands", Msg{"id": session}); err == nil {
			marks = r.List
		}
	}
	for i := len(list) - outputs; i < len(list); i++ {
		e := list[i]
		e["output"] = nil
		k := len(marks) - len(list) + i
		if k < 0 {
			continue
		}
		from, to, ok := marks[k].outputRows()
		if !ok {
			continue
		}
		r, err := h.pty.hostRequest("screen", Msg{"id": session, "from": from, "to": to, "joined": true})
		if err != nil {
			return nil, err
		}
		text := strings.TrimRight(strings.Join(r.Lines, "\n"), " \t\r\n")
		if cut := len(text) - shellOutputMax; cut > 0 {
			for cut < len(text) && !utf8.RuneStart(text[cut]) {
				cut++
			}
			text = text[cut:]
			e["cut"] = true
		}
		e["output"] = text
	}
	return list, nil
}

// outputRows is the first and the last row of the output of a command. False: the rows cannot be read now. A row is null when
// it left the history or is on the screen that does not show; only a command that still runs has no end.
func (s hostSession) outputRows() (from, to int, ok bool) {
	switch {
	case s.Start == nil:
		return 0, 0, false
	case s.End != nil:
		return *s.Start, *s.End - 1, true
	default:
		return *s.Start, math.MaxInt16, s.Running
	}
}

type errNoSession string

func (e errNoSession) Error() string { return "can't find session: " + string(e) }
