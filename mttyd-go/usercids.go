package main

import (
	"slices"
	"strings"
	"sync"
)

const (
	cidsWaiting = 50 // of one session
	cidsKept    = 2000
	cidEarly    = 5000 // ms: how far the clock of a transcript line can be before the send
)

type waitingCid struct {
	cid, words string
	at         int64
}

// cidMatcher gives a user line of a transcript the id (`cid`) of the app message that made it: the app replaces the bubble by
// the id, not by the words. An agent can join messages that came close together into one line: the line then has all their ids (`cids`).
// The first line with the words takes it, and keeps it in each later read.
type cidMatcher struct {
	mu      sync.Mutex
	waiting map[string][]waitingCid // by session
	order   [][2]string             // session and line, oldest first
	lines   map[[2]string][]string
}

func cidWords(t string) string { return strings.ToLower(strings.Join(strings.Fields(t), " ")) }

func (c *cidMatcher) sent(session, cid, text string, at int64) {
	if cid == "" {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.waiting == nil {
		c.waiting, c.lines = map[string][]waitingCid{}, map[[2]string][]string{}
	}
	l := slices.DeleteFunc(c.waiting[session], func(w waitingCid) bool { return w.cid == cid })
	l = append(l, waitingCid{cid, cidWords(text), at})
	c.waiting[session] = l[max(0, len(l)-cidsWaiting):]
}

// cancel: the message makes no line, because it did not go in.
func (c *cidMatcher) cancel(session, cid string) {
	if cid == "" {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if l := c.waiting[session]; l != nil {
		c.waiting[session] = slices.DeleteFunc(l, func(w waitingCid) bool { return w.cid == cid })
	}
}

func (c *cidMatcher) forget(session string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	delete(c.waiting, session)
	c.order = slices.DeleteFunc(c.order, func(k [2]string) bool {
		if k[0] == session {
			delete(c.lines, k)
		}
		return k[0] == session
	})
}

// mark puts the ids into the new items of a session.
func (c *cidMatcher) mark(session string, items []Msg) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, it := range items {
		if it["kind"] != "user" {
			continue
		}
		key := [2]string{session, jstr(it["id"])}
		cids := c.lines[key]
		if cids == nil {
			words, l := cidWords(jstr(it["text"])), c.waiting[session]
			ts, dated := it["ts"].(int64)
			i := slices.IndexFunc(l, func(w waitingCid) bool {
				// An old line can have the same words ("continue"). The files of a message come after its words.
				return w.words != "" && (!dated || ts >= w.at-cidEarly) && (words == w.words || strings.HasPrefix(words, w.words+" "))
			})
			if i < 0 {
				continue
			}
			for i >= 0 {
				cids, words = append(cids, l[i].cid), strings.TrimSpace(strings.TrimPrefix(words, l[i].words))
				l = slices.Delete(l, i, i+1)
				i = slices.IndexFunc(l, func(w waitingCid) bool {
					return w.words != "" && (words == w.words || strings.HasPrefix(words, w.words+" "))
				})
			}
			c.waiting[session], c.lines[key] = l, cids
			if c.order = append(c.order, key); len(c.order) > cidsKept {
				delete(c.lines, c.order[0])
				c.order = c.order[1:]
			}
		}
		it["cid"] = cids[0]
		if len(cids) > 1 {
			it["cids"] = cids
		}
	}
}
