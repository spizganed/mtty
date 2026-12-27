package main

import (
	"context"
	"errors"
	"regexp"
	"sync"

	"github.com/spizganed/agentADB/pp"
)

// ---- the hidden screens of agentADB, live in the chat

// screenViews are the live views that links show now, one for each link. A display that ended leaves its name in dead: the
// files of pp can still name it.
type screenViews struct {
	mu   sync.Mutex
	runs map[*Client]screenRun
	dead map[string]bool
}

type screenRun struct {
	token string
	end   context.CancelFunc
}

type hiddenScreen struct {
	view, app string
	w, h      int
}

// screenOf is the hidden screen of the agent of a session now. No view: it has none.
func (h *Hub) screenOf(session string) hiddenScreen {
	var s hiddenScreen
	s.view, s.app, s.w, s.h = pp.Screen(session)
	h.screens.mu.Lock()
	defer h.screens.mu.Unlock()
	if h.screens.dead[s.view] || s.w <= 0 || s.h <= 0 {
		return hiddenScreen{}
	}
	return s
}

var (
	providerRe = regexp.MustCompile(`^[\w.]+$`)
	tokenRe    = regexp.MustCompile(`^[0-9a-f-]{16,64}$`)
)

// dropScreen ends the view of a link that is gone. Its done channel is closed before this.
func (h *Hub) dropScreen(c *Client) {
	h.screens.mu.Lock()
	defer h.screens.mu.Unlock()
	if run := h.screens.runs[c]; run.end != nil {
		run.end()
		delete(h.screens.runs, c)
	}
}

// embedScreen makes the hidden screen of a session draw into a view of the app, in place of the view before. No token: the view with
// the token was is gone. It can come after the message of the next view, and that one stays.
func (h *Hub) embedScreen(c *Client, session, provider, token, was string) {
	v := &h.screens
	ctx, cancel := context.WithCancel(context.Background())
	v.mu.Lock()
	select {
	case <-c.done: // the link is gone already: dropScreen ran
		v.mu.Unlock()
		cancel()
		return
	default:
	}
	if v.runs == nil {
		v.runs, v.dead = map[*Client]screenRun{}, map[string]bool{}
	}
	on := token != ""
	if old := v.runs[c]; old.end != nil && (on || old.token == was) {
		old.end()
		delete(v.runs, c)
	}
	if on {
		v.runs[c] = screenRun{token, cancel}
	}
	v.mu.Unlock()
	view := h.screenOf(session).view
	if !on || view == "" || !providerRe.MatchString(provider) || !tokenRe.MatchString(token) {
		cancel()
		return
	}
	h.spawn("screen view", func() {
		defer cancel()
		stop := make(chan struct{})
		defer close(stop)
		go func() { // the link of the app is gone: its view too
			select {
			case <-c.done:
				cancel()
			case <-stop:
			}
		}()
		if err := pp.Embed(ctx, view, provider, token); err != nil && !errors.Is(err, pp.ErrNoSurface) {
			v.mu.Lock()
			v.dead[view] = true // the display ended, or adb is gone
			v.mu.Unlock()
		}
	})
}
