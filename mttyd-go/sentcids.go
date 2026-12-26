package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"slices"
	"sync"
)

const sentCidsMax = 500

// sentCids keeps the ids of the messages that arrived, also over a restart of mttyd: the app sends a message again when the
// answer to it got lost.
type sentCids struct {
	mu   sync.Mutex
	file string              // set once, by load
	done []string            // oldest first
	now  map[string]*cidSend // on their way
}

type cidSend struct {
	end chan struct{}
	err string // read it after end
}

func (s *sentCids) load(dir string) {
	s.file, s.now = filepath.Join(dir, "sent-cids.json"), map[string]*cidSend{}
	if b, err := os.ReadFile(s.file); err == nil {
		_ = json.Unmarshal(b, &s.done)
	}
}

// once runs send for a message that did not arrive yet. A second call for the same one waits for the first and gives its
// answer. The answer is the error for the user, or "". A message that failed can go again.
func (s *sentCids) once(cid string, send func() string) string {
	s.mu.Lock()
	if slices.Contains(s.done, cid) {
		s.mu.Unlock()
		return ""
	}
	if x := s.now[cid]; x != nil {
		s.mu.Unlock()
		<-x.end
		return x.err
	}
	x := &cidSend{end: make(chan struct{}), err: "The message did not go out."}
	s.now[cid] = x
	s.mu.Unlock()
	defer func() { // also after a panic: nobody may wait for ever
		s.mu.Lock()
		defer s.mu.Unlock()
		delete(s.now, cid)
		if x.err == "" {
			s.done = append(s.done, cid)
			s.done = s.done[max(0, len(s.done)-sentCidsMax):]
			_ = ceWriteJSONAtomic(s.file, s.done) // a lost note costs only the check after a restart
		}
		close(x.end)
	}()
	x.err = send()
	return x.err
}
