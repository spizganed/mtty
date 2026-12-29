package main

import (
	"bytes"
	"encoding/base64"
	"io"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

// The mask of `mtty-key run`: it takes secret values out of a stream while it runs, in clear and in the usual codings.

const (
	keyMaskMin  = 6  // a shorter value is in too much text
	keyMaskLine = 20 // a line of a key file, long enough to be secret
	keyMaskPeek = 3  // so much of a possible value may show while the stream waits (the end of a question, for example)
	keyMaskWait = 100 * time.Millisecond
	keyMaskGap  = 4 // line end bytes in a row inside a base64 text; more are not of its line breaks
)

type maskPattern struct {
	text  []byte
	label string
	b64   bool // line ends in it do not count: base64 breaks its lines
}

type keyMask [256][]maskPattern // by the first byte

func (k *keyMask) add(text, label string, b64 bool) {
	if len(text) < keyMaskMin {
		return
	}
	p := maskPattern{[]byte(text), "[key " + label + "]", b64}
	if !slices.ContainsFunc(k[text[0]], func(o maskPattern) bool { return bytes.Equal(o.text, p.text) }) {
		k[text[0]] = append(k[text[0]], p)
	}
}

var hexEscapeRe = regexp.MustCompile(`%[0-9A-F]{2}`)

// secret adds a value in each form that it can have in an output.
func (k *keyMask) secret(value, label string) {
	if len(value) < keyMaskMin {
		return
	}
	k.add(value, label, false)
	k.add(strings.ReplaceAll(value, "\n", "\r\n"), label, false) // a terminal does that
	// URL: all escaped, a space as + or %20, what encodeURIComponent leaves, and small hex letters.
	all := url.QueryEscape(value)
	some := strings.NewReplacer("+", "%20", "%21", "!", "%27", "'", "%28", "(", "%29", ")", "%2A", "*").Replace(all)
	for _, v := range []string{all, strings.ReplaceAll(all, "+", "%20"), some, url.PathEscape(value)} {
		k.add(v, label, false)
		k.add(hexEscapeRe.ReplaceAllStringFunc(v, strings.ToLower), label, false)
	}
	// JSON: with and without the escapes for HTML, and with \/.
	if b, err := encodeJSON(value); err == nil {
		text := string(b[1 : len(b)-1])
		k.add(text, label, false)
		k.add(strings.ReplaceAll(text, "/", `\/`), label, false)
		k.add(strings.NewReplacer("<", `\u003c`, ">", `\u003e`, "&", `\u0026`).Replace(text), label, false)
	}
	// Base64, alone and inside a longer text: the value can begin at each of 3 places in a group. The characters at the ends that
	// also hold bits of the neighbours stay out of the pattern.
	for at := range 3 {
		raw := append(make([]byte, at), value...)
		for _, enc := range []*base64.Encoding{base64.RawStdEncoding, base64.RawURLEncoding} {
			text := enc.EncodeToString(raw)
			if at > 0 {
				text = text[at+1:]
			}
			if len(raw)%3 != 0 {
				text = text[:len(text)-1]
			}
			k.add(text, label, true)
		}
	}
}

// file adds the text of a key file, and its long lines: JSON holds a private key with \n in place of line ends.
func (k *keyMask) file(b []byte, label string) {
	if len(b) > 64<<10 || bytes.IndexByte(b, 0) >= 0 {
		return // a binary file: no command prints it as text
	}
	text := strings.TrimSpace(string(b))
	k.secret(text, label)
	k.lines(text, label)
}

func (k *keyMask) lines(text, label string) {
	lines := strings.FieldsFunc(strings.ReplaceAll(text, `\n`, "\n"), func(r rune) bool { return r == '\n' || r == '\r' })
	if len(lines) < 2 {
		return
	}
	for _, l := range lines {
		if l = strings.TrimSpace(l); len(l) >= keyMaskLine && !strings.HasPrefix(l, "-----") {
			k.add(l, label, false)
		}
	}
}

// match looks for a value at the start of b: how long it is there, and whether b ends inside one.
func (k *keyMask) match(b []byte) (n int, label string, partial bool) {
	for _, p := range k[b[0]] {
		i, cut := p.match(b)
		if i > n {
			n, label = i, p.label
		}
		partial = partial || cut
	}
	return n, label, partial
}

func (p *maskPattern) match(b []byte) (n int, partial bool) {
	i, j, gap := 0, 0, 0
	for i < len(b) && j < len(p.text) {
		if b[i] == p.text[j] {
			i, j, gap = i+1, j+1, 0
		} else if p.b64 && gap < keyMaskGap && (b[i] == '\n' || b[i] == '\r') {
			i, gap = i+1, gap+1
		} else {
			break
		}
	}
	if j == len(p.text) {
		return i, false
	}
	return 0, i == len(b)
}

// maskWriter writes to w what comes, with the label of its key for each value. It holds back only what can be the start of a value.
type maskWriter struct {
	w     io.Writer
	mask  *keyMask
	mu    sync.Mutex
	held  []byte
	shown int // of held: already written
	timer *time.Timer
	err   error
}

func newMaskWriter(w io.Writer, mask *keyMask) *maskWriter {
	m := &maskWriter{w: w, mask: mask}
	m.timer = time.AfterFunc(time.Hour, func() { m.flush(false) })
	return m
}

func (m *maskWriter) Write(b []byte) (int, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.timer.Stop()
	m.held = append(m.held, b...)
	m.pass(false, false)
	if len(m.held) > m.shown {
		m.timer.Reset(keyMaskWait)
	}
	return len(b), m.err
}

// flush: the stream is quiet, or at its end. A value that is complete goes now, and a question shows its last characters.
func (m *maskWriter) flush(end bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.timer.Stop()
	m.pass(true, end)
	if n := len(m.held); !end && n > m.shown && n <= keyMaskPeek {
		m.put(m.held[m.shown:])
		m.shown = n
	}
}

func (m *maskWriter) put(b []byte) {
	if len(b) > 0 && m.err == nil {
		_, m.err = m.w.Write(b)
	}
}

func (m *maskWriter) pass(quiet, end bool) {
	b, i := m.held, 0
	out := make([]byte, 0, len(b))
	for {
		from := i
		for i < len(b) && m.mask[b[i]] == nil {
			i++
		}
		if from = max(from, m.shown); from < i {
			out = append(out, b[from:i]...)
		}
		if i == len(b) {
			break
		}
		n, label, partial := m.mask.match(b[i:])
		if partial && !end && (n == 0 || !quiet) {
			break
		}
		if n == 0 && partial && end && len(b)-i > keyMaskPeek {
			// The stream ends inside a value: a cut value is a leak too.
			n, label = len(b)-i, m.labelAt(b[i:])
		}
		if n > 0 {
			out, i = append(out, label...), i+n
			continue
		}
		if i >= m.shown {
			out = append(out, b[i])
		}
		i++
	}
	m.held, m.shown = slices.Clone(b[i:]), max(0, m.shown-i)
	m.put(out)
}

// labelAt is the label of the value that b is the start of.
func (m *maskWriter) labelAt(b []byte) string {
	for _, p := range m.mask[b[0]] {
		if _, partial := p.match(b); partial {
			return p.label
		}
	}
	return ""
}
