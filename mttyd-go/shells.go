package main

import (
	"cmp"
	"encoding/json"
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
	shells []bgShell
	bash   map[string]string // task -> tool call of every shell task: one can go to the background later
	crons  []cronJob
	agents map[string]string // task -> what a running subagent does
	calls  map[string]string // the tool call of a subagent -> its task
	starts map[string]string // task -> the last call that started or woke it
}

type bgShell struct{ task, tool string }

type cronJob struct {
	id, tool, task string
	once           bool
	next           float64 // ms
}

func (j *streamJobs) endShell(task string) {
	delete(j.bash, task)
	j.shells = slices.DeleteFunc(j.shells, func(s bgShell) bool { return s.task == task })
}

func (j *streamJobs) addShell(task, tool string) {
	j.shells = append(slices.DeleteFunc(j.shells, func(s bgShell) bool { return s.task == task }), bgShell{task, tool})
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
func (j *streamJobs) feed(e map[string]any) bool {
	shells, crons, agents := len(j.shells), len(j.crons), len(j.agents)
	switch typ := jstr(e["type"]); typ {
	case "system":
		task, tool := jstr(e["task_id"]), jstr(e["tool_use_id"])
		switch sub := jstr(e["subtype"]); {
		case sub == "task_started" && task != "" && e["task_type"] == "local_bash":
			if j.bash == nil {
				j.bash = map[string]string{}
			}
			j.bash[task] = tool
			if isTruthy(e["is_backgrounded"]) {
				j.addShell(task, tool)
			}
		case sub == "task_started" && task != "" && e["task_type"] == "local_agent":
			if j.agents == nil {
				j.agents, j.calls, j.starts = map[string]string{}, map[string]string{}, map[string]string{}
			}
			j.calls[tool], j.starts[task] = task, tool
			j.agents[task] = cmp.Or(strings.TrimSpace(jstr(e["description"])), strings.TrimSpace(jstr(e["subagent_type"])), "subagent")
		case sub == "task_notification":
			delete(j.agents, task)
			j.endShell(task)
		case sub == "task_updated":
			patch := mapOf(e["patch"])
			if st := jstr(patch["status"]); st != "" && st != "running" && st != "pending" {
				delete(j.agents, task)
				j.endShell(task)
			} else if t, ok := j.bash[task]; ok && isTruthy(patch["is_backgrounded"]) {
				j.addShell(task, t)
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
					delete(j.agents, task)
				}
				if isTruthy(r["id"]) && isTruthy(r["humanSchedule"]) {
					next, _ := ceAsFloat(r["nextFireAt"])
					j.addCron(cronJob{jstr(r["id"]), jstr(b["tool_use_id"]), "", r["recurring"] == false, next})
				}
			}
		}
	}
	return len(j.shells) != shells || len(j.crons) != crons || len(j.agents) != agents
}

// row puts the marks into the session row of the app. A job that fires once is gone after it did.
func (j *streamJobs) row(m Msg) {
	shells, crons := []string{}, []string{}
	for _, s := range j.shells {
		shells = append(shells, s.tool)
	}
	now := float64(time.Now().UnixMilli())
	for _, c := range j.crons {
		if !c.once || c.next > now {
			crons = append(crons, c.tool)
		}
	}
	m["shells"], m["shellTools"], m["cronTools"] = len(shells), shells, crons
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
