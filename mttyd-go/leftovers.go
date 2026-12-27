package main

import (
	"cmp"
	"context"
	"encoding/json"
	"io"
	"maps"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

// Leftovers that a normal Linux rotates, or that no program removes: they go with the /tmp clean.

const (
	dpkgDir      = "/var/lib/dpkg"
	dpkgLogMax   = 1 << 20
	delegateKeep = 30 * 24 * time.Hour
)

// cleanSpots cleans the folders beside /tmp. tmp is /tmp and root is / (tests have their own).
func (h *Hub) cleanSpots(now time.Time, tmp, root string, chats map[string]bool, open []string) (count int, freed int64) {
	spot := func(dir string, age time.Duration, only func(name string) bool) {
		n, b := cleanDir(dir, now.Add(-age), func(name string) bool { return !only(name) })
		count, freed = count+n, freed+b
	}
	ends := func(ext string) func(string) bool { return func(n string) bool { return strings.HasSuffix(n, ext) } }
	day, status := 24*time.Hour, filepath.Join(h.cacheDir, "status")
	isOpen := func(n string) bool {
		return slices.ContainsFunc(open, func(s string) bool { return strings.HasPrefix(n, s+".") })
	}
	dirs := []string{h.claudeDir("claude")}
	for _, a := range h.readAccounts() {
		dirs = append(dirs, h.claudeDir("claude_"+a.ID))
	}
	for _, d := range dirs { // a folder for each session of Claude Code
		spot(filepath.Join(d, "session-env"), day, func(n string) bool { return !chats[n] })
	}
	// <session>.pi.json.pi holds the only copy of the last chats of a pi window (freshPi moves them later).
	spot(status, 7*day, func(n string) bool { return !isOpen(n) && !strings.HasSuffix(n, ".pi") })
	spot(status, time.Hour, func(n string) bool {
		fi, err := os.Lstat(filepath.Join(status, n))
		return err == nil && fi.Mode().IsRegular() && fi.Size() == 0 && !isOpen(n)
	})
	spot(h.cacheDir, day, ends(".cpuprofile"))
	// Build leftovers that the clean of /tmp keeps too long, and lock files that no process holds.
	spot(tmp, time.Hour, func(n string) bool {
		log := strings.HasSuffix(n, ".log")
		return strings.HasPrefix(n, "mtty-acp-auth-") || strings.HasSuffix(n, ".apk") || log && (strings.Contains(n, "build") || strings.HasPrefix(n, "kotlin-daemon"))
	})
	spot(tmp, time.Hour, func(n string) bool {
		fi, err := os.Lstat(filepath.Join(tmp, n))
		return err == nil && fi.Mode().IsRegular() && strings.HasSuffix(n, ".lock")
	})
	if len(heldPaths(filepath.Join(root, dpkgDir))) == 0 { // apt does not run
		spot(filepath.Join(root, "/var/cache/apt/archives"), time.Hour, ends(".deb"))
		log := filepath.Join(root, "/var/log/dpkg.log")
		if fi, err := os.Lstat(log); err == nil && fi.Mode().IsRegular() && fi.Size() > dpkgLogMax && os.Truncate(log, 0) == nil {
			count, freed = count+1, freed+fi.Size()
		}
	}
	return count, freed
}

// pruneDelegates deletes the files of the helpers that ended 30 days ago. One that works, or with no known end, stays.
func pruneDelegates(root string, now time.Time) {
	for _, s := range dlgSessions(root) {
		old := map[string]bool{}
		for _, m := range dlgList(root, s) {
			if end := m.Int("endedAt"); truthyVal(m["done"]) && end > 0 && now.Sub(time.UnixMilli(int64(end))) > delegateKeep {
				old[m.Str("id")] = true
			}
		}
		if len(old) == 0 {
			continue
		}
		dir := filepath.Join(root, s)
		for _, f := range ssSafeList(dir) {
			if id, _, ok := strings.Cut(f, "."); ok && old[id] { // an id has no dot
				_ = os.Remove(filepath.Join(dir, f))
			}
		}
		_ = os.Remove(dir) // only an empty one goes
	}
}

// sweepCheckpoints drops the old checkpoints of every project once a day, also of one that is no longer used.
func (h *Hub) sweepCheckpoints(ctx context.Context) {
	wait := 2 * time.Minute
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		wait = 24 * time.Hour
		stores, _ := filepath.Glob(filepath.Join(h.home, ".local/share/mtty/checkpoints", "*", "mtty.json"))
		for _, f := range stores {
			h.sweepCheckpoint(ctx, filepath.Dir(f))
		}
		cpVersion.Add(1)
	}
}

func (h *Hub) sweepCheckpoint(ctx context.Context, store string) {
	cpMu.Lock()
	p := cpProjects[store]
	if p == nil {
		p = &cpProject{store: store}
		p.top = p.meta().Top
		if p.top != "" {
			cpProjects[store] = p
		}
	}
	cpMu.Unlock()
	p.mu.Lock()
	defer p.mu.Unlock()
	now := time.Now().UnixMilli()
	keep, gone := splitOldCheckpoints(p.meta().List, now)
	switch {
	case len(keep) == 0 && !pathExists(p.offFile()): // one that is off stays off
		if err := os.RemoveAll(store); err != nil {
			h.logError("file checkpoints", err.Error())
		}
	case len(gone) > 0 && isDir(p.top): // git needs a folder that exists
		if err := p.save(keep); err != nil {
			h.logError("file checkpoints", err.Error())
			return
		}
		ctx, cancel := context.WithTimeout(ctx, checkpointPatient)
		defer cancel()
		p.prune(ctx, gone, now)
	}
}

// ---- the helpers of the chat on screen

var delegateMarkRe = regexp.MustCompile(`\[mtty-delegate:(del-[0-9A-Za-z_-]+):`)

const delegateMarkMax = 256 // a mark can lie over the end of a read

// delegateScan finds the helpers that a chat started, in its transcript. It reads only what is new.
type delegateScan struct {
	mu   sync.Mutex
	file string
	at   int64
	ids  map[string]bool
}

func (d *delegateScan) look(file string) map[string]bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	if file != d.file || d.ids == nil {
		d.file, d.at, d.ids = file, 0, map[string]bool{}
	}
	f, err := os.Open(file)
	if err != nil {
		return maps.Clone(d.ids) // the next look writes d.ids
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil || st.Size() == d.at {
		return maps.Clone(d.ids)
	}
	if st.Size() < d.at { // written again
		d.at, d.ids = 0, map[string]bool{}
	}
	from := max(0, d.at-delegateMarkMax)
	buf := make([]byte, 256<<10)
	for {
		n, err := f.ReadAt(buf, from)
		for _, m := range delegateMarkRe.FindAllSubmatch(buf[:n], -1) {
			d.ids[string(m[1])] = true
		}
		if err != nil {
			if err == io.EOF {
				d.at = from + int64(n)
			}
			return maps.Clone(d.ids)
		}
		from += int64(n - delegateMarkMax)
	}
}

// chatDelegates are the helpers that the chat of this session started: a new chat in the session shows none of the old ones.
func (h *Hub) chatDelegates(session string) []Msg {
	s := h.sessionByName(session)
	if s == nil || s.JSONLFile == "" {
		return []Msg{}
	}
	v, _ := h.dlgScans.LoadOrStore(session, &delegateScan{})
	ids := v.(*delegateScan).look(s.JSONLFile)
	if len(ids) == 0 {
		return []Msg{}
	}
	return slices.DeleteFunc(h.delegateRows(session), func(m Msg) bool { return !ids[m.Str("id")] })
}

// watchDelegates tells each link the helpers of the chats that it shows and the app on their hidden screen, when they change.
func (h *Hub) watchDelegates(ctx context.Context) {
	type view struct {
		c       *Client
		session string
	}
	told, tests := map[view]string{}, map[view]string{}
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		rows, live, liveTests := map[string][]Msg{}, map[view]string{}, map[view]string{}
		for _, c := range h.clientList(func(*Client) bool { return true }) {
			c.mu.Lock()
			var shown []string
			for s, on := range c.followed {
				if on {
					shown = append(shown, s)
				}
			}
			c.mu.Unlock()
			for _, s := range shown {
				list, ok := rows[s]
				if !ok {
					list = h.chatDelegates(s)
					rows[s] = list
				}
				b, err := json.Marshal(list)
				if err != nil {
					continue
				}
				v := view{c, s}
				live[v] = string(b)
				// The name of the view is in it: a new screen of the same app counts as another one.
				scr := h.screenOf(s)
				if liveTests[v] = scr.view + " " + scr.app; liveTests[v] != cmp.Or(tests[v], " ") {
					_ = c.SendJSON(Msg{"t": "app-screen", "session": s, "on": scr.view != "", "app": scr.app, "w": scr.w, "h": scr.h, "id": scr.view})
				}
				if told[v] != live[v] {
					_ = c.SendJSON(Msg{"t": "delegates", "session": s, "list": list})
				}
			}
		}
		told, tests = live, liveTests
		h.dlgScans.Range(func(k, _ any) bool {
			if h.sessionByName(k.(string)) == nil {
				h.dlgScans.Delete(k)
			}
			return true
		})
	}
}
