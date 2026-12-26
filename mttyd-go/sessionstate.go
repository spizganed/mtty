package main

import (
	"bytes"
	"encoding/json"
	"os"
	"slices"
	"strings"
	"sync"
	"time"
)

// session-state.json holds what a chat must know after a restart of mttyd: the last message, and the wait of a usage limit.
// The format is the one of the Rust mttyd: {map: [[key, value], ...]}, the oldest key first. Maps that this file does not
// know stay as they are.

type stateMaps struct {
	m     map[string][][2]any
	dirty bool
}

func (s *stateMaps) index(name, key string) int {
	return slices.IndexFunc(s.m[name], func(p [2]any) bool { return p[0] == key })
}

func (s *stateMaps) get(name, key string) any {
	if i := s.index(name, key); i >= 0 {
		return s.m[name][i][1]
	}
	return nil
}

func (s *stateMaps) has(name, key string) bool { return s.index(name, key) >= 0 }

func (s *stateMaps) num(name, key string) (float64, bool) {
	if n, ok := s.get(name, key).(json.Number); ok {
		f, err := n.Float64()
		return f, err == nil
	}
	return ceAsFloat(s.get(name, key))
}

func (s *stateMaps) set(name, key string, v any) {
	s.dirty = true
	if i := s.index(name, key); i >= 0 {
		s.m[name][i][1] = v
		return
	}
	s.m[name] = append(s.m[name], [2]any{key, v})
}

func (s *stateMaps) del(key string, names ...string) {
	for _, name := range names {
		if i := s.index(name, key); i >= 0 {
			s.m[name] = slices.Delete(s.m[name], i, i+1)
			s.dirty = true
		}
	}
}

// dropSessions removes the keys "<session>" and "<session>.<...>" of the sessions that gone names.
func (s *stateMaps) dropSessions(gone func(session string) bool) {
	for name, pairs := range s.m {
		if name == "sentCids" { // its keys are message ids
			continue
		}
		left := slices.DeleteFunc(pairs, func(p [2]any) bool {
			session, _, _ := strings.Cut(jstr(p[0]), ".")
			return gone(session)
		})
		s.dirty = s.dirty || len(left) != len(pairs)
		s.m[name] = left
	}
}

type sessionState struct {
	file   string
	loaded time.Time

	mu   sync.Mutex
	maps stateMaps
	rev  int

	saveMu sync.Mutex // the writers of the file take turns. No reader waits for it
	saved  int
}

func loadSessionState(file string) *sessionState {
	st := &sessionState{file: file, loaded: time.Now(), maps: stateMaps{m: map[string][][2]any{}}}
	data, err := os.ReadFile(file)
	if err != nil {
		return st
	}
	var raw map[string]any
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.UseNumber() // the marks of the Rust mttyd have numbers that a float cuts
	if dec.Decode(&raw) != nil {
		return st
	}
	for name, v := range raw {
		for _, p := range listOf(v) {
			if l := listOf(p); len(l) == 2 {
				st.maps.m[name] = append(st.maps.m[name], [2]any{jstr(l[0]), l[1]})
			}
		}
	}
	return st
}

// read runs fn on the maps. fn must not change them.
func (st *sessionState) read(fn func(*stateMaps)) {
	st.mu.Lock()
	defer st.mu.Unlock()
	fn(&st.maps)
}

// change runs fn on the maps and gives the write of the file, which the caller runs with no lock: nil when nothing changed.
func (st *sessionState) change(fn func(*stateMaps)) (save func() error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	fn(&st.maps)
	if !st.maps.dirty {
		return nil
	}
	st.maps.dirty = false
	st.rev++
	rev := st.rev
	data, err := encodeJSON(st.maps.m)
	return func() error {
		if err != nil {
			return err
		}
		st.saveMu.Lock()
		defer st.saveMu.Unlock()
		if rev <= st.saved { // a newer state is in the file
			return nil
		}
		err := writeAtomicFile(st.file, data, 0o600)
		if err == nil {
			st.saved = rev
		}
		return err
	}
}

// keep changes the maps and writes them. An error is in the log, and the state lives on in memory.
func (cm *ChatManager) keep(fn func(*stateMaps)) error {
	save := cm.state.change(fn)
	if save == nil {
		return nil
	}
	err := save()
	if err != nil {
		cm.h.logError("session state", err.Error())
	}
	return err
}
