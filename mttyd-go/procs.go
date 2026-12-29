package main

import (
	"context"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// The Linux system of mtty has no systemd, no cgroups and no OOM daemon. mttyd reads /proc itself: build daemons (Gradle,
// Kotlin) get a low priority and are the first for the OOM killer. An idle one stops, and on low memory a resting one, before
// Android ends the app. mttyd also keeps the fake /proc files live that the app binds, for Android hides the real ones.

const (
	procTick     = 100 // clock ticks a second
	procEvery    = 5 * time.Second
	rulesEvery   = 30 * time.Second
	buildIdle    = 15 * time.Minute
	buildResting = 30 * time.Second // no CPU for one look of the rules: low memory may stop it
	idleCPU      = 0.005            // of a core: a daemon that waits still wakes for a timer
	lowMem       = 0.08
	lowSwap      = 0.2
)

type procRow struct {
	pid, ppid    int
	comm, state  string
	ticks, start uint64
	rss          uint64
	build        string // the name of a build daemon
	idle         time.Duration
}

func parseProcStat(text string) (r procRow, ok bool) {
	open, end := strings.IndexByte(text, '('), strings.LastIndexByte(text, ')') // the name can hold both
	if open < 0 || end < open {
		return r, false
	}
	f := strings.Fields(text[end+1:]) // f[0] is field 3
	if len(f) < 22 {
		return r, false
	}
	n := func(i int) uint64 { v, _ := strconv.ParseUint(f[i], 10, 64); return v }
	return procRow{ppid: int(n(1)), comm: text[open+1 : end], state: f[0], ticks: n(11) + n(12), start: n(19), rss: n(21) * 4096}, true
}

func readProcStat(pid int) (procRow, bool) {
	b, err := os.ReadFile(fmt.Sprintf("/proc/%d/stat", pid))
	if err != nil {
		return procRow{}, false
	}
	r, ok := parseProcStat(string(b))
	if !ok {
		return procRow{}, false
	}
	r.pid = pid
	return r, true
}

func readProcSnapshot() []procRow {
	dirs, _ := os.ReadDir("/proc")
	rows := make([]procRow, 0, len(dirs))
	for _, d := range dirs {
		pid, err := strconv.Atoi(d.Name())
		if err != nil {
			continue
		}
		if r, ok := readProcStat(pid); ok {
			rows = append(rows, r)
		}
	}
	return rows
}

// buildDaemon names a build daemon by its command line, or gives "". Only java: a prompt can hold these words too.
func buildDaemon(comm, args string) string {
	switch {
	case comm != "java":
		return ""
	case strings.Contains(args, "GradleDaemon"):
		return "Gradle daemon"
	case strings.Contains(args, "KotlinCompileDaemon"), strings.Contains(args, "--daemon-runFilesPath"): // the class, or the flag of the one that Gradle starts: a language server has kotlin-daemon.jar on its class path
		return "Kotlin daemon"
	}
	return ""
}

type procSeen struct {
	start, ticks uint64
	at, used     time.Time // the last look, the last use of the CPU
}

type procTable struct {
	last map[int]procSeen
	low  map[int]uint64 // the daemons that have their priority: pid -> start time
}

func (t *procTable) look(now time.Time) []procRow {
	dirs, _ := os.ReadDir("/proc")
	var rows []procRow
	seen := make(map[int]procSeen, len(t.last))
	for _, d := range dirs {
		pid, err := strconv.Atoi(d.Name())
		if err != nil {
			continue
		}
		b, err := os.ReadFile("/proc/" + d.Name() + "/stat")
		if err != nil {
			continue
		}
		r, ok := parseProcStat(string(b))
		if !ok {
			continue
		}
		r.pid = pid
		if r.comm == "java" {
			args, _ := os.ReadFile("/proc/" + d.Name() + "/cmdline")
			r.build = buildDaemon(r.comm, string(args))
		}
		s := procSeen{r.start, r.ticks, now, now}
		if old, ok := t.last[pid]; ok && old.start == r.start && now.After(old.at) && float64(r.ticks-old.ticks)/procTick/now.Sub(old.at).Seconds() < idleCPU {
			s.used = old.used
		}
		seen[pid] = s
		r.idle = now.Sub(s.used)
		rows = append(rows, r)
	}
	t.last = seen
	for pid, start := range t.low {
		if seen[pid].start != start {
			delete(t.low, pid)
		}
	}
	return rows
}

type procStop struct {
	row    procRow
	forMem bool
}

// planStops gives the build daemons to stop now: each idle one, or on low memory the biggest resting one. A build that works
// goes on: its OOM score already makes the kernel end it before the app.
func planStops(rows []procRow, low bool) []procStop {
	var stops []procStop
	var big *procRow
	for i, r := range rows {
		if r.build == "" {
			continue
		}
		if r.idle >= buildIdle {
			stops = append(stops, procStop{r, false})
		}
		if r.idle >= buildResting && (big == nil || r.rss > big.rss) {
			big = &rows[i]
		}
	}
	if low && len(stops) == 0 && big != nil {
		stops = append(stops, procStop{*big, true})
	}
	return stops
}

func lowMemory(meminfo string) bool {
	kb := map[string]float64{}
	for _, l := range strings.Split(meminfo, "\n") {
		if k, v, ok := strings.Cut(l, ":"); ok {
			if f := strings.Fields(v); len(f) > 0 {
				kb[k], _ = strconv.ParseFloat(f[0], 64)
			}
		}
	}
	return kb["MemTotal"] > 0 && kb["MemAvailable"]/kb["MemTotal"] < lowMem && (kb["SwapTotal"] == 0 || kb["SwapFree"]/kb["SwapTotal"] < lowSwap)
}

// lowerPriority: Linux sets it for one thread, and a JVM works in many.
func lowerPriority(pid int) {
	tasks, _ := os.ReadDir(fmt.Sprintf("/proc/%d/task", pid))
	for _, t := range tasks {
		if tid, err := strconv.Atoi(t.Name()); err == nil {
			_ = unix.Setpriority(unix.PRIO_PROCESS, tid, 10)
		}
	}
	_ = os.WriteFile(fmt.Sprintf("/proc/%d/oom_score_adj", pid), []byte("900"), 0o644)
}

func (h *Hub) stopBuild(s procStop) {
	if syscall.Kill(s.row.pid, syscall.SIGTERM) != nil {
		return
	}
	time.AfterFunc(5*time.Second, func() {
		b, err := os.ReadFile(fmt.Sprintf("/proc/%d/stat", s.row.pid))
		if r, ok := parseProcStat(string(b)); err == nil && ok && r.start == s.row.start {
			_ = syscall.Kill(s.row.pid, syscall.SIGKILL)
		}
	})
	if s.forMem {
		h.spawn("low memory", func() {
			ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
			defer cancel()
			h.phoneAPI(ctx, "notify", fmt.Sprintf("Low memory\nmtty stopped the %s (%d MB) so that Android does not close the app.", s.row.build, s.row.rss>>20), "mtty", "")
		})
	}
}

// watchProcs runs the rules and the fake /proc files until ctx ends.
func (h *Hub) watchProcs(ctx context.Context) {
	t := procTable{low: map[int]uint64{}}
	fake := newFakeProc("/proc")
	rules := time.Now().Add(procEvery)
	for ctx.Err() == nil {
		now := time.Now()
		ruled := !now.Before(rules)
		if fake != nil || ruled {
			rows := t.look(now)
			if fake != nil {
				fake.write(rows, now)
			}
			if ruled {
				rules = now.Add(rulesEvery)
				mem, _ := os.ReadFile("/proc/meminfo")
				for _, r := range rows {
					if r.build != "" && t.low[r.pid] != r.start {
						lowerPriority(r.pid)
						t.low[r.pid] = r.start
					}
				}
				for _, s := range planStops(rows, lowMemory(string(mem))) {
					h.stopBuild(s)
				}
			}
		}
		select {
		case <-ctx.Done():
		case <-time.After(procEvery):
		}
	}
}

// fakeProc writes /proc/uptime, /proc/loadavg and /proc/stat. The app binds plain files there and writes them once.
type fakeProc struct {
	dir         string
	from        time.Time // when the app wrote the uptime
	up          float64
	cpus        float64
	btime       string
	load        [3]float64
	idle, ended float64
	first       bool
	ticks       map[[2]uint64]uint64 // pid and start time -> CPU time: it still counts when the process is gone
}

// newFakeProc gives nil when dir holds the real files of the kernel: they have no size.
func newFakeProc(dir string) *fakeProc {
	st, err := os.Stat(filepath.Join(dir, "uptime"))
	if err != nil || !st.Mode().IsRegular() || st.Size() == 0 {
		return nil
	}
	b, _ := os.ReadFile(filepath.Join(dir, "uptime"))
	words := strings.Fields(string(b))
	if len(words) == 0 {
		return nil
	}
	p := &fakeProc{dir: dir, from: st.ModTime(), first: true, btime: "0"}
	if p.up, err = strconv.ParseFloat(words[0], 64); err != nil || p.up <= 0 {
		return nil
	}
	n, _ := filepath.Glob("/sys/devices/system/cpu/cpu[0-9]*")
	p.cpus = float64(max(len(n), 1))
	stat, _ := os.ReadFile(filepath.Join(dir, "stat"))
	for _, l := range strings.Split(string(stat), "\n") {
		if v, ok := strings.CutPrefix(l, "btime "); ok {
			p.btime = strings.TrimSpace(v)
		}
		if v, ok := strings.CutPrefix(l, "cpu "); ok { // the times go on from the file
			for i, x := range strings.Fields(v) {
				if f, _ := strconv.ParseFloat(x, 64); i < 3 {
					p.ended += f
				} else if i == 3 {
					p.idle = f
				}
			}
		}
	}
	return p
}

func (p *fakeProc) write(rows []procRow, now time.Time) {
	up := p.up + now.Sub(p.from).Seconds()
	running, last, live := 0, 0, 0.0
	ticks := make(map[[2]uint64]uint64, len(rows))
	for _, r := range rows {
		if r.state == "R" || r.state == "D" {
			running++
		}
		last = max(last, r.pid)
		ticks[[2]uint64{uint64(r.pid), r.start}] = r.ticks
		live += float64(r.ticks)
	}
	if p.first {
		p.first, p.ended = false, max(p.ended-live, 0)
	}
	for k, t := range p.ticks {
		if _, ok := ticks[k]; !ok {
			p.ended += float64(t)
		}
	}
	p.ticks = ticks
	var load []string
	for i, s := range []float64{60, 300, 900} {
		k := math.Exp(-procEvery.Seconds() / s)
		p.load[i] = p.load[i]*k + float64(running)*(1-k)
		load = append(load, fmt.Sprintf("%.2f", p.load[i]))
	}
	busy := math.Round(p.ended + live)
	p.idle = max(p.idle, math.Round(up*procTick*p.cpus-busy))
	var stat strings.Builder
	line := func(name string, share float64) {
		fmt.Fprintf(&stat, "%s %.0f 0 0 %.0f 0 0 0 0 0 0\n", name, math.Floor(busy/share), math.Floor(p.idle/share))
	}
	line("cpu ", 1)
	for i := range int(p.cpus) {
		line(fmt.Sprintf("cpu%d", i), p.cpus)
	}
	fmt.Fprintf(&stat, "intr 0\nctxt 0\nbtime %s\nprocesses %d\nprocs_running %d\nprocs_blocked 0\nsoftirq 0\n", p.btime, last, max(running, 1))
	for name, text := range map[string]string{
		"uptime":  fmt.Sprintf("%.2f %.2f\n", up, p.idle/procTick),
		"loadavg": fmt.Sprintf("%s %d/%d %d\n", strings.Join(load, " "), max(running, 1), len(rows), last),
		"stat":    stat.String(),
	} {
		// In place, and cut after: a reader never sees an empty file, and a rename would leave the bound file.
		if f, err := os.OpenFile(filepath.Join(p.dir, name), os.O_WRONLY, 0); err == nil {
			_, _ = f.WriteString(text)
			_ = f.Truncate(int64(len(text)))
			_ = f.Close()
		}
	}
}

// watchProjects tells the links about a folder that came or went in ~/projects.
func (h *Hub) watchProjects(ctx context.Context) {
	dir := filepath.Join(h.home, "projects")
	_ = os.MkdirAll(dir, 0o755)
	names := func() []string {
		l, _ := os.ReadDir(dir)
		out := make([]string, 0, len(l))
		for _, e := range l {
			out = append(out, e.Name())
		}
		return out
	}
	var stamp time.Time
	if st, err := os.Stat(dir); err == nil {
		stamp = st.ModTime()
	}
	last := names()
	tick := time.NewTicker(2 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		h.mu.RLock()
		clients := len(h.clients)
		h.mu.RUnlock()
		if clients == 0 {
			continue
		}
		st, err := os.Stat(dir)
		if err != nil || st.ModTime().Equal(stamp) {
			continue
		}
		stamp = st.ModTime()
		if now := names(); !slices.Equal(now, last) {
			last = now
			h.broadcastProjects()
		}
	}
}
