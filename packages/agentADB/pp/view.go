package pp

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// What mtty shows of the hidden display of a session.

// sessionApp is the state of the session with this name, as pp itself finds it (Main).
func sessionApp(session string) *app {
	return &app{tag: session, out: filepath.Join(os.TempDir(), "pp-"+session), in: eof{}, stdout: io.Discard, err: io.Discard}
}

type eof struct{}

func (eof) Read([]byte) (int, error) { return 0, io.EOF }

// Screen is the socket of the live view of a session, its app under test and the size of the display. "": it has no hidden display.
func Screen(session string) (view, pkg string, w, h int) {
	a := sessionApp(session)
	if other := a.state("chat.screen"); other != "" && a.state("view") == "" {
		a = sessionApp(other)
	}
	if view = a.state("view"); view != "" {
		pkg = a.state("app")
		fmt.Sscanf(a.state("size"), "%dx%d", &w, &h)
	}
	return view, pkg, w, h
}

// tellChat notes the display of a session with a name of its own (PP_SESSION) for the chat that opened it: the app shows it there.
func (a *app) tellChat() {
	chat := os.Getenv("MTTY_SESSION")
	if chat == "" || chat == a.tag || strings.ContainsAny(chat+a.tag, "/\\") {
		return
	}
	c := sessionApp(chat)
	if os.MkdirAll(c.out, 0o700) == nil {
		c.save("chat.screen", a.tag)
	}
}

// Embed makes the display of a live view draw into the surface that a content provider of an app gives for this token. It lasts
// until ctx ends (nil), or the display does.
func Embed(ctx context.Context, view, provider, token string) error {
	c, err := sessionApp("").openService("localabstract:" + view)
	if err != nil {
		return err
	}
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	if _, err := fmt.Fprintf(c, "%s %s\n", provider, token); err != nil {
		return err
	}
	r := bufio.NewReader(c)
	said, err := r.ReadString('\n')
	if err == nil && said != "ok\n" {
		return ErrNoSurface
	}
	c.SetDeadline(time.Time{})
	if err == nil {
		_, err = r.ReadByte() // nothing comes: it ends with the display
	}
	if ctx.Err() != nil {
		return nil
	}
	return err
}

// ErrNoSurface: the display is there, but the app that asked shows no view any more.
var ErrNoSurface = errors.New("no surface")
