package main

import (
	"bytes"
	"cmp"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"maps"
	"os"
	"path/filepath"
	"reflect"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"unicode/utf8"
)

// The MCP servers and the skills of all agents in one list. The files of the agents hold the truth: mtty keeps no list of its
// own. A server that is off stays in the file of its agent, marked as off, so its keys are not lost.

// ---- The files: read a value, change one value, keep every other byte ----

// rawText is a value that mtty does not read (a number, a date, a YAML tag). It goes back as it stood.
type rawText string

type confFormat struct {
	read func(text string) (any, error)
	set  func(text string, path []string, v any) (string, error) // v nil: remove
}

var (
	errConfEdit = errors.New("The settings file is written in a way that mtty cannot change.")
	jsonConf    = confFormat{read: func(s string) (any, error) { return readJSONC(s, true) }, set: setJSONC}
	jsoncConf   = confFormat{read: func(s string) (any, error) { return readJSONC(s, false) }, set: setJSONC}
	tomlConf    = confFormat{read: func(s string) (any, error) { f, err := parseTOML(s); return f.root, err }, set: setTOML}
	hermesConf  = confFormat{read: readHermes, set: setHermes}
	yamlConf    = confFormat{read: func(s string) (any, error) { n, err := parseYAML(s); return n.val, err }, set: setYAML}
)

// confError names the line, never its text: the text can be a key.
func confError(text string, at int) error {
	return fmt.Errorf("a mistake in line %d", 1+strings.Count(text[:min(at, len(text))], "\n"))
}

// syncConf writes the parts of next that differ from old.
func syncConf(f confFormat, text string, path []string, old, next any) (string, error) {
	if reflect.DeepEqual(old, next) {
		return text, nil
	}
	a, isA := old.(map[string]any)
	b, isB := next.(map[string]any)
	if !isA || !isB || len(b) == 0 {
		return f.set(text, path, next)
	}
	both := maps.Clone(a)
	maps.Copy(both, b)
	for _, k := range sortedKeys(both) {
		var err error
		if text, err = syncConf(f, text, append(slices.Clone(path), k), a[k], b[k]); err != nil {
			return "", err
		}
	}
	return text, nil
}

func nest(path []string, v any) any {
	for _, k := range slices.Backward(path) {
		v = map[string]any{k: v}
	}
	return v
}

// putIn returns a copy of m with one value changed.
func putIn(m map[string]any, path []string, v any) map[string]any {
	out := maps.Clone(m)
	if out == nil {
		out = map[string]any{}
	}
	switch {
	case len(path) > 1:
		out[path[0]] = putIn(plainObj(out[path[0]]), path[1:], v)
	case v == nil:
		delete(out, path[0])
	default:
		out[path[0]] = v
	}
	return out
}

func quoteText(s string) string {
	b, _ := encodeJSON(s)
	return string(b)
}

// lineCut widens a cut to the whole line when nothing else is on it.
func lineCut(text string, from, to int) (int, int) {
	a := strings.LastIndexByte(text[:from], '\n') + 1
	b := to
	for b < len(text) && (text[b] == ' ' || text[b] == '\t' || text[b] == '\r') {
		b++
	}
	if strings.TrimSpace(text[a:from]) == "" && b < len(text) && text[b] == '\n' {
		return a, b + 1
	}
	return from, to
}

func lineIndent(text string, at int) string {
	line := text[strings.LastIndexByte(text[:at], '\n')+1:]
	return line[:len(line)-len(strings.TrimLeft(line, " \t"))]
}

// ---- JSON, with comments for OpenCode

type jsonNode struct {
	val           any
	key, from, to int // the places of the key and of the value
	comma         int // the comma after the value, -1: none
	kids          map[string]*jsonNode
	order         []string
}

type jsonScan struct {
	s string
	i int
}

func (p *jsonScan) bad() error { return confError(p.s, p.i) }

func (p *jsonScan) space() {
	for p.i < len(p.s) {
		rest := p.s[p.i:]
		switch {
		case strings.IndexByte(" \t\r\n", rest[0]) >= 0:
			p.i++
		case strings.HasPrefix(rest, "//"):
			n := strings.IndexByte(rest, '\n')
			if n < 0 {
				n = len(rest)
			}
			p.i += n
		case strings.HasPrefix(rest, "/*"):
			n := strings.Index(rest[2:], "*/")
			if n < 0 {
				return
			}
			p.i += n + 4
		default:
			return
		}
	}
}

func (p *jsonScan) peek() byte {
	if p.i < len(p.s) {
		return p.s[p.i]
	}
	return 0
}

func (p *jsonScan) text() (string, error) {
	for j := p.i + 1; j < len(p.s); j++ {
		if p.s[j] == '\\' {
			j++
		} else if p.s[j] == '"' {
			var out string
			if json.Unmarshal([]byte(p.s[p.i:j+1]), &out) != nil {
				return "", p.bad()
			}
			p.i = j + 1
			return out, nil
		}
	}
	return "", p.bad()
}

func (p *jsonScan) value() (*jsonNode, error) {
	p.space()
	n := &jsonNode{from: p.i, comma: -1}
	var err error
	switch c := p.peek(); c {
	case '"':
		if n.val, err = p.text(); err != nil {
			return nil, err
		}
	case '{', '[':
		p.i++
		object, list := map[string]any{}, []any{}
		n.kids = map[string]*jsonNode{}
		for {
			p.space()
			if p.peek() == c+2 { // } and ]
				p.i++
				break
			}
			if len(n.order) > 0 && n.kids[n.order[len(n.order)-1]].comma < 0 {
				return nil, p.bad()
			}
			key, at := strconv.Itoa(len(list)), p.i
			if c == '{' {
				if p.peek() != '"' {
					return nil, p.bad()
				}
				if key, err = p.text(); err != nil {
					return nil, err
				}
				if p.space(); p.peek() != ':' {
					return nil, p.bad()
				}
				p.i++
			}
			kid, err := p.value()
			if err != nil {
				return nil, err
			}
			kid.key = at
			if p.space(); p.peek() == ',' {
				kid.comma = p.i
				p.i++
			}
			object[key], list = kid.val, append(list, kid.val)
			n.kids[key], n.order = kid, append(n.order, key)
		}
		if n.val = object; c == '[' {
			n.val, n.kids = list, nil
		}
	default:
		end := p.i
		for end < len(p.s) && strings.IndexByte(",]}/ \t\r\n", p.s[end]) < 0 {
			end++
		}
		word := p.s[p.i:end]
		if !json.Valid([]byte(word)) {
			return nil, p.bad()
		}
		switch word {
		case "true", "false":
			n.val = word == "true"
		case "null":
		default:
			n.val = rawText(word)
		}
		p.i = end
	}
	n.to = p.i
	return n, nil
}

func parseJSONC(text string) (*jsonNode, error) {
	p := &jsonScan{s: text}
	n, err := p.value()
	if err != nil {
		return nil, err
	}
	if p.space(); p.i < len(text) || n.kids == nil {
		return nil, p.bad()
	}
	return n, nil
}

func readJSONC(text string, strict bool) (any, error) {
	if strings.TrimSpace(text) == "" {
		return map[string]any{}, nil
	}
	if strict {
		var v any
		var at *json.SyntaxError
		if err := json.Unmarshal([]byte(text), &v); errors.As(err, &at) {
			return nil, confError(text, int(at.Offset))
		}
	}
	n, err := parseJSONC(text)
	if err != nil {
		return nil, err
	}
	return n.val, nil
}

// numbers gives the values that JSON can store.
func numbers(v any) any {
	switch x := v.(type) {
	case rawText:
		if json.Valid([]byte(x)) {
			return json.Number(x)
		}
		return string(x)
	case map[string]any:
		out := map[string]any{}
		for k, v := range x {
			out[k] = numbers(v)
		}
		return out
	case []any:
		out := make([]any, len(x))
		for i, v := range x {
			out[i] = numbers(v)
		}
		return out
	}
	return v
}

func jsonText(v any, indent string) string {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	e.SetIndent(indent, "  ")
	_ = e.Encode(numbers(v))
	return strings.TrimSuffix(b.String(), "\n")
}

func setJSONC(text string, path []string, v any) (string, error) {
	if strings.TrimSpace(text) == "" {
		text = "{}\n"
	}
	n, err := parseJSONC(text)
	if err != nil {
		return "", err
	}
	var parent *jsonNode
	for i, k := range path {
		kid := n.kids[k]
		if kid != nil {
			parent, n = n, kid
			continue
		}
		if v == nil {
			return text, nil
		}
		if n.kids == nil {
			return "", errConfEdit
		}
		outer := lineIndent(text, n.from)
		indent := outer + "  "
		if len(n.order) > 0 {
			first := n.kids[n.order[0]]
			if at := strings.LastIndexByte(text[:first.key], '\n') + 1; at > n.from && strings.TrimSpace(text[at:first.key]) == "" {
				indent = text[at:first.key]
			}
			if last := n.kids[n.order[len(n.order)-1]]; last.comma < 0 {
				text = text[:last.to] + "," + text[last.to:]
				n.to++
			}
		}
		at := n.from + 1 + len(strings.TrimRight(text[n.from+1:n.to-1], " \t\r\n"))
		tail := text[at:]
		if !strings.Contains(text[at:n.to-1], "\n") {
			tail = "\n" + outer + strings.TrimLeft(tail, " \t")
		}
		return text[:at] + "\n" + indent + quoteText(k) + ": " + jsonText(nest(path[i+1:], v), indent) + tail, nil
	}
	if v != nil {
		return text[:n.from] + jsonText(v, lineIndent(text, n.from)) + text[n.to:], nil
	}
	if n.comma >= 0 {
		a, b := lineCut(text, n.key, n.comma+1)
		return text[:a] + text[b:], nil
	}
	a, b := lineCut(text, n.key, n.to)
	text = text[:a] + text[b:]
	if i := slices.Index(parent.order, path[len(path)-1]); i > 0 {
		c := parent.kids[parent.order[i-1]].comma
		text = text[:c] + text[c+1:]
	}
	return text, nil
}

// ---- TOML of Codex and Grok

type tomlItem struct {
	path               []string
	table              int // the header above it, -1: none
	at, from, to, next int // its line, the value, the line after it
	val                any
}

type tomlTable struct {
	path     []string
	at, next int // the header, and the line after its last value
}

type tomlFile struct {
	root   map[string]any
	items  []tomlItem
	tables []tomlTable
}

type tomlScan struct{ jsonScan }

func (p *tomlScan) blank() {
	for p.peek() == ' ' || p.peek() == '\t' {
		p.i++
	}
}

// lines skips spaces, comments and line ends.
func (p *tomlScan) lines() {
	for p.i < len(p.s) {
		switch p.s[p.i] {
		case ' ', '\t', '\r', '\n':
			p.i++
		case '#':
			for p.i < len(p.s) && p.s[p.i] != '\n' {
				p.i++
			}
		default:
			return
		}
	}
}

func (p *tomlScan) endLine() error {
	if p.blank(); p.peek() == '#' {
		for p.i < len(p.s) && p.s[p.i] != '\n' {
			p.i++
		}
	}
	if p.peek() == '\r' {
		p.i++
	}
	if p.i < len(p.s) && p.s[p.i] != '\n' {
		return p.bad()
	}
	p.i = min(p.i+1, len(p.s))
	return nil
}

func (p *tomlScan) quoted() (string, error) {
	q := p.s[p.i : p.i+1]
	if long := strings.Repeat(q, 3); strings.HasPrefix(p.s[p.i:], long) {
		start := p.i + 3
		for j := start; j < len(p.s); j++ {
			if q == `"` && p.s[j] == '\\' {
				j++
			} else if strings.HasPrefix(p.s[j:], long) {
				for strings.HasPrefix(p.s[j+1:], long) { // a quote can stand before the end
					j++
				}
				body := strings.TrimPrefix(strings.TrimPrefix(p.s[start:j], "\r"), "\n")
				out, ok := body, true
				if q == `"` {
					out, ok = unescape(body)
				}
				if !ok {
					return "", p.bad()
				}
				p.i = j + 3
				return out, nil
			}
		}
		return "", p.bad()
	}
	for j := p.i + 1; j < len(p.s) && p.s[j] != '\n'; j++ {
		if q == `"` && p.s[j] == '\\' {
			j++
		} else if p.s[j:j+1] == q {
			out, ok := p.s[p.i+1:j], true
			if q == `"` {
				out, ok = unescape(out)
			}
			if !ok {
				return "", p.bad()
			}
			p.i = j + 1
			return out, nil
		}
	}
	return "", p.bad()
}

// unescape reads the escapes of a double-quoted text of TOML and YAML.
func unescape(s string) (string, bool) {
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		if s[i] != '\\' {
			b.WriteByte(s[i])
			continue
		}
		if i++; i >= len(s) {
			return "", false
		}
		if at := strings.IndexByte(`btnfr"\/e0`, s[i]); at >= 0 {
			b.WriteByte("\b\t\n\f\r\"\\/\x1b\x00"[at])
			continue
		}
		if size := map[byte]int{'x': 2, 'u': 4, 'U': 8}[s[i]]; size > 0 && i+size < len(s) {
			n, err := strconv.ParseUint(s[i+1:i+1+size], 16, 32)
			if err != nil || !utf8.ValidRune(rune(n)) {
				return "", false
			}
			b.WriteRune(rune(n))
			i += size
			continue
		}
		if rest := strings.TrimLeft(s[i:], " \t\r"); strings.HasPrefix(rest, "\n") { // the text goes on in the next line
			i = len(s) - len(strings.TrimLeft(rest, " \t\r\n")) - 1
			continue
		}
		return "", false
	}
	return b.String(), true
}

func bareKey(s string) bool { return safeID(s) }

func (p *tomlScan) keys() (path []string, err error) {
	for {
		p.blank()
		var k string
		if c := p.peek(); c == '"' || c == '\'' {
			if k, err = p.quoted(); err != nil {
				return nil, err
			}
		} else {
			start := p.i
			for p.i < len(p.s) && bareKey(p.s[p.i:p.i+1]) {
				p.i++
			}
			if k = p.s[start:p.i]; k == "" {
				return nil, p.bad()
			}
		}
		path = append(path, k)
		if p.blank(); p.peek() != '.' {
			return path, nil
		}
		p.i++
	}
}

func (p *tomlScan) val() (any, error) {
	switch p.peek() {
	case '"', '\'':
		return p.quoted()
	case '[':
		p.i++
		out := []any{}
		for {
			if p.lines(); p.peek() == ']' {
				p.i++
				return out, nil
			}
			v, err := p.val()
			if err != nil {
				return nil, err
			}
			out = append(out, v)
			if p.lines(); p.peek() == ',' {
				p.i++
			} else if p.peek() != ']' {
				return nil, p.bad()
			}
		}
	case '{':
		p.i++
		out := map[string]any{}
		for {
			if p.lines(); p.peek() == '}' {
				p.i++
				return out, nil
			}
			path, err := p.keys()
			if err != nil {
				return nil, err
			}
			if p.peek() != '=' {
				return nil, p.bad()
			}
			p.i++
			p.blank()
			v, err := p.val()
			if err != nil {
				return nil, err
			}
			if !tomlPut(out, path, v) {
				return nil, p.bad()
			}
			if p.lines(); p.peek() == ',' {
				p.i++
			} else if p.peek() != '}' {
				return nil, p.bad()
			}
		}
	}
	start := p.i
	for p.i < len(p.s) && strings.IndexByte(",]}#\r\n", p.s[p.i]) < 0 {
		p.i++
	}
	word := strings.TrimRight(p.s[start:p.i], " \t")
	p.i = start + len(word)
	switch {
	case word == "true", word == "false":
		return word == "true", nil
	case tomlNumber.MatchString(word):
		return rawText(word), nil
	}
	p.i = start
	return nil, p.bad()
}

var tomlNumber = regexp.MustCompile(`^([+-]?(\d[\d_]*(\.[\d_]+)?([eE][+-]?[\d_]+)?|inf|nan)|0[xob][0-9a-fA-F_]+|\d\d(\d\d-\d\d-\d\d)?[T :0-9.Z+-]*)$`)

// tomlOpen gives the table at path and makes it. A list of tables gives its last one.
func tomlOpen(m map[string]any, path []string) map[string]any {
	for _, k := range path {
		next := m[k]
		if l, ok := next.([]any); ok && len(l) > 0 {
			next = l[len(l)-1]
		}
		if next == nil {
			next = map[string]any{}
			m[k] = next
		}
		t, ok := next.(map[string]any)
		if !ok {
			return nil
		}
		m = t
	}
	return m
}

func tomlPut(m map[string]any, path []string, v any) bool {
	t := tomlOpen(m, path[:len(path)-1])
	k := path[len(path)-1]
	if t == nil || t[k] != nil {
		return false
	}
	t[k] = v
	return true
}

func parseTOML(text string) (tomlFile, error) {
	f := tomlFile{root: map[string]any{}}
	p := &tomlScan{jsonScan{s: text}}
	table, here := f.root, []string(nil)
	seen := map[string]bool{}
	fail := func(at int) (tomlFile, error) { return tomlFile{}, confError(text, at) }
	for {
		if p.lines(); p.i >= len(text) {
			return f, nil
		}
		start := p.i
		if p.peek() == '[' {
			list := strings.HasPrefix(text[p.i:], "[[")
			end := "]"
			if p.i++; list {
				p.i++
				end = "]]"
			}
			path, err := p.keys()
			if err != nil {
				return tomlFile{}, err
			}
			if !strings.HasPrefix(text[p.i:], end) {
				return fail(start)
			}
			p.i += len(end)
			if err := p.endLine(); err != nil {
				return tomlFile{}, err
			}
			if list {
				up := tomlOpen(f.root, path[:len(path)-1])
				if up == nil {
					return fail(start)
				}
				k := path[len(path)-1]
				l, isList := up[k].([]any)
				if up[k] != nil && !isList {
					return fail(start)
				}
				up[k] = append(l, map[string]any{})
				path = append(path, "") // no value of a list is changed here
			} else if id := fmt.Sprintf("%q", path); seen[id] {
				return fail(start)
			} else if !slices.ContainsFunc(f.tables, func(t tomlTable) bool { return t.path[len(t.path)-1] == "" && len(t.path) <= len(path) }) {
				seen[id] = true
			}
			here = path
			if table = tomlOpen(f.root, slices.DeleteFunc(slices.Clone(path), func(s string) bool { return s == "" })); table == nil {
				return fail(start)
			}
			f.tables = append(f.tables, tomlTable{path: path, at: start, next: p.i})
			continue
		}
		path, err := p.keys()
		if err != nil {
			return tomlFile{}, err
		}
		if p.peek() != '=' {
			return fail(p.i)
		}
		p.i++
		p.blank()
		it := tomlItem{path: append(slices.Clone(here), path...), table: len(f.tables) - 1, at: start, from: p.i}
		if it.val, err = p.val(); err != nil {
			return tomlFile{}, err
		}
		it.to = p.i
		if err := p.endLine(); err != nil {
			return tomlFile{}, err
		}
		if !tomlPut(table, path, it.val) {
			return fail(start)
		}
		it.next = p.i
		f.items = append(f.items, it)
		if it.table >= 0 {
			f.tables[it.table].next = p.i
		}
	}
}

func tomlKey(path []string) string {
	out := []string{}
	for _, k := range path {
		if !bareKey(k) {
			k = quoteText(k)
		}
		out = append(out, k)
	}
	return strings.Join(out, ".")
}

func tomlText(v any) string {
	parts := []string{}
	switch x := v.(type) {
	case map[string]any:
		for _, k := range sortedKeys(x) {
			parts = append(parts, tomlKey([]string{k})+" = "+tomlText(x[k]))
		}
		if len(parts) == 0 {
			return "{}"
		}
		return "{ " + strings.Join(parts, ", ") + " }"
	case []any:
		for _, e := range x {
			parts = append(parts, tomlText(e))
		}
		return "[" + strings.Join(parts, ", ") + "]"
	case string:
		return quoteText(x)
	}
	return ssJStr(v)
}

func hasPath(p, head []string) bool { return len(p) >= len(head) && slices.Equal(p[:len(head)], head) }

func setTOML(text string, path []string, v any) (string, error) {
	f, err := parseTOML(text)
	if err != nil {
		return "", err
	}
	for _, it := range f.items {
		if slices.Equal(it.path, path) {
			if v == nil {
				return text[:it.at] + text[it.next:], nil
			}
			return text[:it.from] + tomlText(v) + text[it.to:], nil
		}
		if inline, ok := it.val.(map[string]any); ok && hasPath(path, it.path) {
			return text[:it.from] + tomlText(putIn(inline, path[len(it.path):], v)) + text[it.to:], nil
		}
	}
	// What is there now goes: the tables at path and under it, and the values with long names.
	type span struct{ from, to int }
	cuts := []span{}
	for _, t := range f.tables {
		if hasPath(t.path, path) {
			cuts = append(cuts, span{t.at, t.next})
		}
	}
	for _, it := range f.items {
		if hasPath(it.path, path) && (it.table < 0 || !hasPath(f.tables[it.table].path, path)) {
			cuts = append(cuts, span{it.at, it.next})
		}
	}
	slices.SortFunc(cuts, func(a, b span) int { return b.from - a.from })
	if v == nil {
		for _, c := range cuts {
			text = text[:c.from] + text[c.to:]
		}
		return text, nil
	}
	if len(cuts) > 0 {
		return "", errConfEdit
	}
	line := func(at int, s string) string {
		head := text[:at]
		if head != "" && !strings.HasSuffix(head, "\n") {
			head += "\n"
		}
		return head + s + "\n" + text[at:]
	}
	parent := path[:len(path)-1]
	for _, t := range f.tables {
		if slices.Equal(t.path, parent) && len(parent) > 1 {
			return line(t.next, tomlKey(path[len(parent):])+" = "+tomlText(v)), nil
		}
	}
	for _, it := range slices.Backward(f.items) { // a server written as "name.command = ..."
		if len(parent) > 1 && hasPath(it.path, parent) {
			base := 0
			if it.table >= 0 {
				base = len(f.tables[it.table].path)
			}
			if base < len(parent) {
				return line(it.next, tomlKey(path[base:])+" = "+tomlText(v)), nil
			}
		}
	}
	if len(path) == 1 {
		at := 0
		for _, it := range f.items {
			if it.table < 0 {
				at = it.next
			}
		}
		return line(at, tomlKey(path)+" = "+tomlText(v)), nil
	}
	body, isMap := v.(map[string]any)
	if !isMap || len(path) > 2 {
		body, path = map[string]any{path[len(path)-1]: v}, parent
	}
	lines := []string{"[" + tomlKey(path) + "]"}
	for _, k := range sortedKeys(body) {
		lines = append(lines, tomlKey([]string{k})+" = "+tomlText(body[k]))
	}
	if strings.TrimSpace(text) != "" {
		lines[0] = "\n" + lines[0]
	}
	return line(len(text), strings.Join(lines, "\n")), nil
}

// ---- YAML of Hermes and DeepSeek: the block style with plain, quoted and [flow] values. Else it is an error, never a guess.

type yamlNode struct {
	val      any
	kids     map[string]*yamlNode // of a block; a list has the keys "0", "1", ...
	list     bool
	indent   int // the column of its keys or dashes
	line     int // the line of its key
	head     int // the place after the colon or the dash
	from, to int // a value in the line
	last     int // the line after it
}

type yamlScan struct {
	text  string
	lines []string
	at    []int
}

func newYAML(text string) *yamlScan {
	p := &yamlScan{text: text}
	at := 0
	for _, l := range strings.SplitAfter(text, "\n") {
		if l != "" {
			p.lines, p.at = append(p.lines, l), append(p.at, at)
		}
		at += len(l)
	}
	p.at = append(p.at, at)
	return p
}

func (p *yamlScan) bad(line int) error {
	return fmt.Errorf("a mistake or an unknown form in line %d", line+1)
}

func yamlEmpty(s string) bool {
	s = strings.TrimSpace(s)
	return s == "" || s[0] == '#'
}

func (p *yamlScan) next(i int) int {
	for i < len(p.lines) && yamlEmpty(p.lines[i]) {
		i++
	}
	return i
}

func (p *yamlScan) indent(i int) int {
	if i >= len(p.lines) {
		return -1
	}
	return len(p.lines[i]) - len(strings.TrimLeft(p.lines[i], " "))
}

func isDash(s string) bool {
	return strings.HasPrefix(s, "-") && (len(s) == 1 || strings.IndexByte(" \r\n", s[1]) >= 0)
}

// yamlKey reads "key:" and gives the length up to the place after the colon.
func yamlKey(s string) (key string, n int, ok bool) {
	if s == "" {
		return "", 0, false
	}
	if s[0] == '"' || s[0] == '\'' {
		p := &tomlScan{jsonScan{s: s}}
		if v, err := p.quoted(); err == nil && p.peek() == ':' && (p.i+1 == len(s) || strings.IndexByte(" \r\n", s[p.i+1]) >= 0) {
			return v, p.i + 1, true
		}
		return "", 0, false
	}
	if strings.IndexByte(" ?[]{},#&*!|>%@`:\n\r\t", s[0]) >= 0 || isDash(s) {
		return "", 0, false
	}
	for i := 0; i < len(s); i++ {
		if s[i] == '#' && s[i-1] == ' ' {
			return "", 0, false
		}
		if s[i] == ':' && (i+1 == len(s) || strings.IndexByte(" \r\n", s[i+1]) >= 0) {
			return strings.TrimSpace(s[:i]), i + 1, true
		}
	}
	return "", 0, false
}

func (p *yamlScan) block(i, col int) (*yamlNode, error) {
	n := &yamlNode{kids: map[string]*yamlNode{}, indent: col, line: i, list: isDash(p.lines[i][col:])}
	object, list := map[string]any{}, []any{}
	for {
		rest := p.lines[i][col:]
		key, size, ok := strconv.Itoa(len(list)), 1, isDash(rest)
		if !n.list {
			key, size, ok = yamlKey(rest)
		}
		if !ok || n.kids[key] != nil || strings.HasPrefix(rest, "\t") {
			return nil, p.bad(i)
		}
		c := col + size
		for c < len(p.lines[i]) && p.lines[i][c] == ' ' {
			c++
		}
		var kid *yamlNode
		var err error
		rest = p.lines[i][c:]
		_, _, isKey := yamlKey(rest)
		switch j := p.next(i + 1); {
		case yamlEmpty(rest):
			in := p.indent(j)
			if in > col || in == col && !n.list && isDash(p.lines[j][in:]) {
				kid, err = p.block2(j, in, col)
			} else {
				end := p.at[i] + col + size
				kid = &yamlNode{from: end, to: end, last: i + 1}
			}
		case n.list && (isKey || isDash(rest)):
			kid, err = p.block(i, c)
		default:
			kid, err = p.scalar(i, c, col)
		}
		if err != nil {
			return nil, err
		}
		kid.line, kid.head = i, p.at[i]+col+size
		n.kids[key], object[key], list = kid, kid.val, append(list, kid.val)
		n.last = kid.last
		if i = p.next(kid.last); p.indent(i) < col || n.list && p.indent(i) == col && !isDash(p.lines[i][col:]) {
			break
		}
		if p.indent(i) > col || strings.HasPrefix(p.lines[i], "---") || strings.HasPrefix(p.lines[i], "...") {
			return nil, p.bad(i)
		}
	}
	if n.val = object; n.list {
		n.val = list
	}
	return n, nil
}

// block2 reads what stands under a key: a block, or a value on a line of its own.
func (p *yamlScan) block2(i, in, parent int) (*yamlNode, error) {
	rest := p.lines[i][in:]
	if _, _, ok := yamlKey(rest); ok || isDash(rest) {
		return p.block(i, in)
	}
	return p.scalar(i, in, parent)
}

func (p *yamlScan) scalar(i, c, parent int) (*yamlNode, error) {
	n := &yamlNode{from: p.at[i] + c}
	inLine := func(to int) error { // the line that holds the end of the value
		for n.last = i + 1; p.at[n.last] < to; n.last++ {
		}
		if n.to = to; !yamlEmpty(p.text[to:p.at[n.last]]) {
			return p.bad(n.last - 1)
		}
		return nil
	}
	rest := p.lines[i][c:]
	switch rest[0] {
	case '|', '>', '!', '&', '*':
		n.last = i + 1
		for j := i + 1; j < len(p.lines) && (strings.TrimSpace(p.lines[j]) == "" || p.indent(j) > parent); j++ {
			if strings.TrimSpace(p.lines[j]) != "" {
				n.last = j + 1
			}
		}
		n.to = n.from + len(strings.TrimRight(p.text[n.from:p.at[n.last]], " \r\n"))
		n.val = rawText(p.text[n.from:n.to])
		return n, nil
	case '"', '\'', '[', '{':
		v, to, err := p.flow(n.from)
		if err != nil {
			return nil, err
		}
		n.val = v
		return n, inLine(to)
	case '%', '@', '`', '\t':
		return nil, p.bad(i)
	}
	words := []string{}
	for j := i; j == i || j < len(p.lines) && !yamlEmpty(p.lines[j]) && p.indent(j) > parent; j++ {
		s, start := rest, n.from
		if j > i {
			start = p.at[j] + p.indent(j)
			s = p.lines[j][p.indent(j):]
		}
		if k := strings.Index(s, " #"); k >= 0 {
			s = s[:k]
		}
		s = strings.TrimRight(s, " \t\r\n")
		if strings.Contains(s, ": ") || strings.HasSuffix(s, ":") {
			return nil, p.bad(j)
		}
		words = append(words, s)
		n.to, n.last = start+len(s), j+1
	}
	n.val = yamlPlain(strings.Join(words, " "))
	return n, nil
}

var yamlNumber = regexp.MustCompile(`^([-+]?(\.\d+|\d[\d_]*(\.\d*)?)([eE][-+]?\d+)?|0[xo][0-9a-fA-F]+|[-+]?\.(inf|nan)|\d{4}-\d\d-\d\d.*)$`)

func yamlPlain(s string) any {
	switch strings.ToLower(s) {
	case "", "~", "null":
		return nil
	case "true", "false":
		return strings.ToLower(s) == "true"
	}
	if yamlNumber.MatchString(s) {
		return rawText(s)
	}
	return s
}

// flow reads a quoted text, a [list] or a {map} at a place of the text.
func (p *yamlScan) flow(at int) (v any, to int, err error) {
	t := &tomlScan{jsonScan{s: p.text, i: at}}
	var read func() (any, error)
	read = func() (any, error) {
		switch c := t.peek(); c {
		case '"', '\'':
			start := t.i + 1
			for j := start; j < len(t.s); j++ {
				if c == '"' && t.s[j] == '\\' {
					j++
				} else if t.s[j] == c {
					if c == '\'' && j+1 < len(t.s) && t.s[j+1] == c {
						j++
						continue
					}
					body, ok := yamlFold(t.s[start:j]), true
					if t.i = j + 1; c == '"' {
						body, ok = unescape(body)
					} else {
						body = strings.ReplaceAll(body, "''", "'")
					}
					if !ok {
						return nil, t.bad()
					}
					return body, nil
				}
			}
			return nil, t.bad()
		case '[', '{':
			t.i++
			object, list := map[string]any{}, []any{}
			for {
				if t.lines(); t.peek() == c+2 {
					t.i++
					if c == '[' {
						return list, nil
					}
					return object, nil
				}
				v, err := read()
				if err != nil {
					return nil, err
				}
				t.lines()
				if c == '{' {
					k := ssJStr(v)
					if v = nil; t.peek() == ':' {
						t.i++
						if t.lines(); strings.IndexByte(",}", t.peek()) < 0 {
							if v, err = read(); err != nil {
								return nil, err
							}
							t.lines()
						}
					}
					object[k] = v
				} else {
					list = append(list, v)
				}
				if t.peek() == ',' {
					t.i++
				} else if t.peek() != c+2 {
					return nil, t.bad()
				}
			}
		}
		start := t.i
		if strings.IndexByte("!&*|>%@`#,]}:", t.peek()) >= 0 {
			return nil, t.bad()
		}
		for t.i < len(t.s) && strings.IndexByte(",[]{}\r\n", t.s[t.i]) < 0 && !strings.HasPrefix(t.s[t.i:], " #") &&
			!(t.s[t.i] == ':' && (t.i+1 == len(t.s) || strings.IndexByte(" ,]}\r\n", t.s[t.i+1]) >= 0)) {
			t.i++
		}
		if t.i == start {
			return nil, t.bad()
		}
		return yamlPlain(strings.TrimSpace(t.s[start:t.i])), nil
	}
	v, err = read()
	return v, t.i, err
}

var yamlBreak = regexp.MustCompile(`[ \t\r]*\n[ \t\r]*(\n[ \t\r]*)*`)

// yamlFold joins the lines of a quoted text: one line end is a space.
func yamlFold(s string) string {
	return yamlBreak.ReplaceAllStringFunc(s, func(b string) string {
		if n := strings.Count(b, "\n"); n > 1 {
			return strings.Repeat("\n", n-1)
		}
		return " "
	})
}

func parseYAML(text string) (*yamlNode, error) {
	p := newYAML(text)
	i := p.next(0)
	if i < len(p.lines) && strings.TrimSpace(p.lines[i]) == "---" {
		i = p.next(i + 1)
	}
	if i >= len(p.lines) {
		return &yamlNode{from: len(text), to: len(text), last: len(p.lines)}, nil
	}
	n, err := p.block2(i, p.indent(i), -1)
	if err != nil {
		return &yamlNode{}, err
	}
	if j := p.next(n.last); j < len(p.lines) {
		return &yamlNode{}, p.bad(j)
	}
	return n, nil
}

var yamlSafe = regexp.MustCompile(`^[A-Za-z/][A-Za-z0-9_./@+=:-]*$`)

func yamlString(s string) string {
	if !yamlSafe.MatchString(s) || strings.HasSuffix(s, ":") || slices.Contains([]string{"true", "false", "null", "yes", "no", "on", "off", "y", "n"}, strings.ToLower(s)) {
		return quoteText(s)
	}
	return s
}

func yamlText(v any) string {
	parts := []string{}
	switch x := v.(type) {
	case nil:
		return "null"
	case map[string]any:
		for _, k := range sortedKeys(x) {
			parts = append(parts, yamlString(k)+": "+yamlText(x[k]))
		}
		return "{" + strings.Join(parts, ", ") + "}"
	case []any:
		for _, e := range x {
			parts = append(parts, yamlText(e))
		}
		return "[" + strings.Join(parts, ", ") + "]"
	case string:
		return yamlString(x)
	}
	return ssJStr(v)
}

func yamlBlock(m map[string]any, indent int) string {
	var b strings.Builder
	for _, k := range sortedKeys(m) {
		b.WriteString(strings.Repeat(" ", indent) + yamlString(k) + ":")
		if in, ok := m[k].(map[string]any); ok && len(in) > 0 {
			b.WriteString("\n" + yamlBlock(in, indent+2))
		} else {
			b.WriteString(" " + yamlText(m[k]) + "\n")
		}
	}
	return b.String()
}

func setYAML(text string, path []string, v any) (string, error) {
	if text != "" && !strings.HasSuffix(text, "\n") {
		text += "\n"
	}
	n, err := parseYAML(text)
	if err != nil {
		return "", err
	}
	if n.val == nil {
		if v == nil {
			return text, nil
		}
		return text + yamlBlock(nest(path, v).(map[string]any), 0), nil
	}
	p := newYAML(text)
	var parent *yamlNode
	for i, k := range path {
		if kid := n.kids[k]; kid != nil {
			parent, n = n, kid
			continue
		}
		if v == nil {
			return text, nil
		}
		add := nest(path[i:], v).(map[string]any)
		if n.kids != nil && !n.list {
			return text[:p.at[n.last]] + yamlBlock(add, n.indent) + text[p.at[n.last]:], nil
		}
		old, isMap := n.val.(map[string]any)
		switch {
		case len(old) > 0:
			return text[:n.from] + yamlText(putIn(old, path[i:], v)) + text[n.to:], nil
		case parent != nil && !parent.list && (isMap || n.val == nil) && p.at[n.last] == p.at[n.line+1]:
			return text[:n.from] + text[n.to:p.at[n.last]] + yamlBlock(add, parent.indent+2) + text[p.at[n.last]:], nil
		}
		return "", errConfEdit
	}
	if parent == nil {
		return "", errConfEdit
	}
	if v != nil {
		if n.kids == nil {
			gap := ""
			if n.from == n.head {
				gap = " "
			}
			return text[:n.from] + gap + yamlText(v) + text[n.to:], nil
		}
		return text[:n.head] + " " + yamlText(v) + text[n.head:p.at[n.line+1]] + text[p.at[n.last]:], nil
	}
	start := p.at[n.line]
	if strings.TrimSpace(text[start:start+parent.indent]) != "" {
		return "", errConfEdit // the first key of a list item
	}
	text = text[:start] + text[p.at[n.last]:]
	if len(parent.kids) == 1 {
		empty := "{}"
		if parent.list {
			empty = "[]"
		}
		if parent.head == 0 && parent.line == n.line {
			return text[:start] + empty + "\n" + text[start:], nil // the whole file
		}
		text = text[:parent.head] + " " + empty + text[parent.head:]
	}
	return text, nil
}

const hermesKey = "mcp_servers"

// hermesBlock finds the servers in the config.yaml of Hermes: only these lines are read and changed.
func hermesBlock(text string) (from, to int, err error) {
	at, found := 0, false
	from, to = len(text), len(text)
	for _, l := range strings.SplitAfter(text, "\n") {
		key, _, ok := yamlKey(l)
		switch {
		case ok && key == hermesKey && found:
			return 0, 0, confError(text, at)
		case ok && key == hermesKey:
			from, to, found = at, len(text), true
		case found && to == len(text) && !yamlEmpty(l) && l[0] != ' ' && l[0] != '\t':
			to = at
		}
		at += len(l)
	}
	return from, to, nil
}

func readHermes(text string) (any, error) {
	from, to, err := hermesBlock(text)
	if err != nil {
		return nil, err
	}
	n, err := parseYAML(strings.Repeat("\n", strings.Count(text[:from], "\n")) + text[from:to]) // the lines count from the top
	if err != nil {
		return nil, fmt.Errorf("%s: %w", hermesKey, err)
	}
	if n.val == nil {
		return map[string]any{}, nil
	}
	return n.val, nil
}

func setHermes(text string, path []string, v any) (string, error) {
	from, to, err := hermesBlock(text)
	if err != nil {
		return "", err
	}
	if from == len(text) && text != "" && !strings.HasSuffix(text, "\n") {
		text += "\n"
		from, to = len(text), len(text)
	}
	block, err := setYAML(text[from:to], path, v)
	if err != nil {
		return "", err
	}
	return text[:from] + block + text[to:], nil
}

// ---- The agents ----

// mcpSpot is a place in a file that holds servers.
type mcpSpot struct {
	path []string
	flag string // the key that turns a server off or on; "": the spot itself says it
	off  bool
}

type mcpHost struct {
	id           string
	files        func(h *Hub) []string // where a new server goes comes first
	every        bool                  // each file gets every server (the accounts of Claude Code)
	conf         confFormat
	spots        []mcpSpot
	offList      string // a list of names that are off
	noURL, noSSE bool
	noRef        bool // it does not fill in ${NAME}
	names        *regexp.Regexp
	in, out      func(map[string]any) map[string]any // its own form to the one of Claude Code, and back
}

var (
	plainName = regexp.MustCompile(`^[A-Za-z0-9_-]+$`)
	mcpRef    = regexp.MustCompile(`\$\{([A-Z_][A-Z0-9_]*)\}`)
	mcpHosts  = []*mcpHost{
		{id: "claude", files: (*Hub).claudeFiles, every: true, conf: jsonConf, spots: claudeSpots, names: plainName},
		{id: "codex", files: homeFiles(".codex/config.toml"), conf: tomlConf, spots: []mcpSpot{{path: []string{"mcp_servers"}, flag: "enabled"}},
			noSSE: true, noRef: true, names: plainName, in: codexIn, out: codexOut},
		{id: "opencode", files: (*Hub).openCodeFiles, conf: jsoncConf,
			spots: []mcpSpot{{path: []string{"mcp", "servers"}, flag: "disabled"}, {path: []string{"mcp"}, flag: "enabled"}}, noSSE: true, in: openCodeIn, out: openCodeOut},
		{id: "antigravity", files: func(h *Hub) []string { return []string{filepath.Join(h.configDir, "agy-mcp.json")} }, conf: jsonConf, spots: claudeSpots, noURL: true, noRef: true},
		{id: "pi", files: func(h *Hub) []string { return []string{filepath.Join(h.apOmpDir(), "mcp.json")} }, conf: jsonConf,
			spots: []mcpSpot{{path: []string{"mcpServers"}, flag: "enabled"}}, offList: "disabledServers"},
		{id: "pimono", files: func(h *Hub) []string { return []string{filepath.Join(h.apPiDir(), "mcp.json")} }, conf: jsonConf,
			spots: []mcpSpot{{path: []string{"mcpServers"}, flag: "enabled"}}, noSSE: true, names: plainName},
		{id: "hermes", files: homeFiles(".hermes/config.yaml"), conf: hermesConf, spots: []mcpSpot{{path: []string{hermesKey}, flag: "enabled"}}, in: hermesIn, out: hermesOut},
		{id: "cursor", files: homeFiles(".cursor/mcp.json"), conf: jsonConf, spots: claudeSpots,
			in: refsIn(regexp.MustCompile(`\$\{env:([A-Z_][A-Z0-9_]*)\}`)), out: refsOut("${env:$1}")},
		{id: "grok", files: homeFiles(".grok/config.toml"), conf: tomlConf, spots: []mcpSpot{{path: []string{"mcp_servers"}, flag: "enabled"}},
			offList: "disabled_mcp_servers", noSSE: true, names: regexp.MustCompile(`^[A-Za-z_]([A-Za-z0-9_-]*[A-Za-z0-9-])?$`), out: withoutType},
		{id: "deepseek", files: homeFiles(".dsh/cordis.patch.yml", ".dsh/profiles/acp/cordis.patch.yml"), conf: yamlConf, spots: []mcpSpot{{flag: "disabled"}},
			noSSE: true, names: regexp.MustCompile(`^[A-Za-z0-9_-]{1,32}$`), in: dshIn, out: dshOut},
	}
	claudeSpots = []mcpSpot{{path: []string{"mcpServers"}}, {path: []string{mcpDisabled}, off: true}}
)

func mcpHostOf(id string) *mcpHost {
	if i := slices.IndexFunc(mcpHosts, func(a *mcpHost) bool { return a.id == id }); i >= 0 {
		return mcpHosts[i]
	}
	return nil
}

func homeFiles(rel ...string) func(*Hub) []string {
	return func(h *Hub) (out []string) {
		for _, r := range rel {
			out = append(out, filepath.Join(h.home, r))
		}
		return out
	}
}

// openCodeFiles: OpenCode reads both, and writes into the one that is there.
func (h *Hub) openCodeFiles() []string {
	l := homeFiles(".config/opencode/opencode.json", ".config/opencode/opencode.jsonc")(h)
	if !pathExists(l[0]) && pathExists(l[1]) {
		slices.Reverse(l)
	}
	return l
}

// mapTexts changes the texts of a server that can hold ${NAME}.
func mapTexts(e map[string]any, f func(string) string) map[string]any {
	out := maps.Clone(e)
	for _, k := range []string{"command", "cwd", "url"} {
		if s, ok := e[k].(string); ok {
			out[k] = f(s)
		}
	}
	for _, k := range []string{"env", "headers"} {
		if m, ok := e[k].(map[string]any); ok {
			in := map[string]any{}
			for n, v := range m {
				if in[n] = v; reflect.TypeOf(v) == reflect.TypeFor[string]() {
					in[n] = f(v.(string))
				}
			}
			out[k] = in
		}
	}
	if l, ok := e["args"].([]any); ok {
		in := slices.Clone(l)
		for i, v := range in {
			if s, ok := v.(string); ok {
				in[i] = f(s)
			}
		}
		out["args"] = in
	}
	return out
}

func refsIn(re *regexp.Regexp) func(map[string]any) map[string]any {
	return func(e map[string]any) map[string]any {
		return mapTexts(e, func(s string) string { return re.ReplaceAllString(s, "$${$1}") })
	}
}

func refsOut(form string) func(map[string]any) map[string]any {
	form = strings.Replace(form, "${env", "$${env", 1)
	return func(e map[string]any) map[string]any {
		return mapTexts(e, func(s string) string { return mcpRef.ReplaceAllString(s, form) })
	}
}

func rename(e map[string]any, from, to string) {
	if v, ok := e[from]; ok {
		delete(e, from)
		e[to] = v
	}
}

func withoutType(e map[string]any) map[string]any {
	out := maps.Clone(e)
	delete(out, "type")
	return out
}

var openCodeRefs = refsIn(regexp.MustCompile(`\{env:([A-Z_][A-Z0-9_]*)\}`))

func openCodeIn(e map[string]any) map[string]any {
	out := withoutType(e)
	if l, ok := out["command"].([]any); ok && len(l) > 0 {
		out["command"], out["args"] = l[0], slices.Clone(l[1:])
	}
	rename(out, "environment", "env")
	return openCodeRefs(out)
}

func openCodeOut(e map[string]any) map[string]any {
	out := mapTexts(withoutType(e), func(s string) string { return mcpRef.ReplaceAllString(s, "{env:$1}") })
	if c, ok := out["command"]; ok {
		args, _ := out["args"].([]any)
		out["command"], out["type"] = append([]any{c}, args...), "local"
		delete(out, "args")
	} else {
		out["type"] = "remote"
	}
	rename(out, "env", "environment")
	return out
}

func hermesIn(e map[string]any) map[string]any {
	out := maps.Clone(e)
	if out["transport"] == "sse" {
		delete(out, "transport")
		out["type"] = "sse"
	}
	return out
}

func hermesOut(e map[string]any) map[string]any {
	out := withoutType(e)
	if e["type"] == "sse" {
		out["transport"] = "sse"
	}
	return out
}

// codexIn: Codex names a variable of the system in keys of its own.
func codexIn(e map[string]any) map[string]any {
	out := maps.Clone(e)
	headers, env := map[string]any{}, maps.Clone(plainObj(e["env"]))
	maps.Copy(headers, plainObj(e["http_headers"]))
	for k, v := range plainObj(e["env_http_headers"]) {
		headers[k] = "${" + ssJStr(v) + "}"
	}
	if v := ssJStr(e["bearer_token_env_var"]); v != "" {
		headers["Authorization"] = "Bearer ${" + v + "}"
	}
	for _, k := range []string{"http_headers", "env_http_headers", "bearer_token_env_var"} {
		delete(out, k)
	}
	if l, ok := e["env_vars"].([]any); ok && !slices.ContainsFunc(l, func(v any) bool { _, ok := v.(string); return !ok }) {
		delete(out, "env_vars")
		for _, v := range l {
			env[v.(string)] = "${" + v.(string) + "}"
		}
	}
	if delete(out, "env"); len(env) > 0 {
		out["env"] = env
	}
	if len(headers) > 0 {
		out["headers"] = headers
	}
	return out
}

func codexOut(e map[string]any) map[string]any {
	out := withoutType(e)
	headers, fromEnv, env, vars := map[string]any{}, map[string]any{}, map[string]any{}, []any{}
	for k, v := range plainObj(e["headers"]) {
		s := ssJStr(v)
		if m := mcpRef.FindStringSubmatch(s); m != nil && s == "Bearer "+m[0] && k == "Authorization" {
			out["bearer_token_env_var"] = m[1]
		} else if m != nil && s == m[0] {
			fromEnv[k] = m[1]
		} else {
			headers[k] = v
		}
	}
	was := plainObj(e["env"])
	for _, k := range sortedKeys(was) {
		if was[k] == "${"+k+"}" {
			vars = append(vars, k)
		} else {
			env[k] = was[k]
		}
	}
	delete(out, "headers")
	delete(out, "env")
	for k, m := range map[string]map[string]any{"http_headers": headers, "env_http_headers": fromEnv, "env": env} {
		if len(m) > 0 {
			out[k] = m
		}
	}
	if len(vars) > 0 {
		out["env_vars"] = vars
	}
	return out
}

const dshPlugin = "@deepseek-ai/dsh-mcp-client"

var (
	dshRefs = refsIn(regexp.MustCompile(`\$\{credential:([A-Z_][A-Z0-9_]*)\}`))
	dshExpr = regexp.MustCompile(`^!!js process\.env\.([A-Z_][A-Z0-9_]*)$`)
)

func dshIn(row map[string]any) map[string]any {
	e := maps.Clone(plainObj(row["config"]))
	for _, k := range []string{"serverName", "transport", "expandTemplates"} {
		delete(e, k)
	}
	for _, k := range []string{"env", "headers"} {
		if m, ok := e[k].(map[string]any); ok {
			m = maps.Clone(m)
			for n, v := range m {
				if raw, ok := v.(rawText); ok {
					if x := dshExpr.FindStringSubmatch(string(raw)); x != nil {
						m[n] = "${" + x[1] + "}"
					}
				}
			}
			e[k] = m
		}
	}
	return dshRefs(e)
}

// dshOut is the config of the row; the row itself comes from dshRow.
func dshOut(e map[string]any) map[string]any {
	found := false
	out := mapTexts(withoutType(e), func(s string) string {
		found = found || mcpRef.MatchString(s)
		return mcpRef.ReplaceAllString(s, "$${credential:$1}")
	})
	if out["transport"] = "stdio"; e["url"] != nil {
		out["transport"] = "streamable-http"
	}
	if found {
		out["expandTemplates"] = true
	}
	return out
}

// mcpItem is one server in a file.
type mcpItem struct {
	path  []string
	flag  string
	entry map[string]any
	on    bool
}

func (a *mcpHost) toEntry(native map[string]any, flag string) map[string]any {
	e := maps.Clone(native)
	if flag != "" {
		delete(e, flag)
	}
	if a.in != nil {
		e = a.in(e)
	}
	if e["url"] != nil && e["type"] == nil {
		e["type"] = "http"
	}
	for _, k := range []string{"env", "headers"} { // YAML writes a port as a number
		if m, ok := e[k].(map[string]any); ok {
			m = maps.Clone(m)
			for n, v := range m {
				m[n] = mcpText(v)
			}
			e[k] = m
		}
	}
	if l, ok := e["args"].([]any); ok {
		l = slices.Clone(l)
		for i := range l {
			l[i] = mcpText(l[i])
		}
		e["args"] = l
	}
	return e
}

// mcpText is a value as text. An expression stays rawText: only its own agent can read it.
func mcpText(v any) any {
	if raw, ok := v.(rawText); ok && strings.IndexByte("!&*|>", raw[0]) >= 0 {
		return raw
	}
	return ssJStr(v)
}

func (a *mcpHost) toNative(e map[string]any) map[string]any {
	if a.out != nil {
		return a.out(e)
	}
	return maps.Clone(e)
}

// isOn reads a switch. YAML 1.1 has more words for no.
func isOn(v any, flag string) bool {
	if v == nil {
		return true
	}
	s := strings.ToLower(ssJStr(v))
	return !slices.Contains([]string{"false", "no", "off"}, s) == (flag == "enabled")
}

func (a *mcpHost) items(root any) map[string]mcpItem {
	out := map[string]mcpItem{}
	if a.id == "deepseek" {
		patches, _ := root.([]any)
		for i, p := range patches {
			rows, _ := plainObj(p)["insert"].([]any)
			for j, r := range rows {
				row := plainObj(r)
				name, _ := plainObj(row["config"])["serverName"].(string)
				if row["name"] != dshPlugin || name == "" {
					continue
				}
				on, known := row["disabled"], true
				if _, raw := on.(rawText); raw {
					known = false
				}
				out[name] = mcpItem{path: []string{strconv.Itoa(i), "insert", strconv.Itoa(j)}, flag: "disabled", entry: a.toEntry(row, ""), on: !known || isOn(on, "disabled")}
			}
		}
		return out
	}
	doc := plainObj(root)
	off := strList(doc[a.offList])
	for _, s := range a.spots {
		here := doc
		for _, k := range s.path {
			here = plainObj(here[k])
		}
		for name, v := range here {
			native, ok := v.(map[string]any)
			if _, twice := out[name]; !ok || twice || a.id == "opencode" && len(s.path) == 1 && native["type"] == nil {
				continue
			}
			if name == "mtty" && plainObj(native["headers"])["X-Mtty-Token"] != nil {
				continue // the tools of mtty, written by writePiMCP
			}
			on := !s.off
			if s.flag != "" {
				on = isOn(native[s.flag], s.flag) && !slices.Contains(off, name)
			}
			out[name] = mcpItem{path: append(slices.Clone(s.path), name), flag: s.flag, entry: a.toEntry(native, s.flag), on: on}
		}
	}
	return out
}

// mcpDoc is the content of a file in the form of Claude Code.
func mcpDoc(items map[string]mcpItem) map[string]any {
	on, off := map[string]any{}, map[string]any{}
	for name, it := range items {
		if it.on {
			on[name] = it.entry
		} else {
			off[name] = it.entry
		}
	}
	return map[string]any{"mcpServers": on, mcpDisabled: off}
}

// docEntry finds a server in an mcpDoc.
func docEntry(doc map[string]any, name string) (entry map[string]any, on bool) {
	if e, ok := plainObj(doc["mcpServers"])[name]; ok {
		return plainObj(e), true
	}
	if e, ok := plainObj(doc[mcpDisabled])[name]; ok {
		return plainObj(e), false
	}
	return nil, false
}

// rest is all that is not a server: it must be the same after a change.
func (a *mcpHost) rest(root any) any {
	if m, ok := root.(map[string]any); ok {
		m = maps.Clone(m)
		for _, s := range a.spots {
			delete(m, s.path[0])
		}
		delete(m, a.offList)
		return m
	}
	return nil
}

// write gives the text of a file with the servers of doc. It reads the result again: a change that did anything else is an error.
func (a *mcpHost) write(text string, doc map[string]any) (string, error) {
	root, err := a.conf.read(text)
	if err != nil {
		return "", err
	}
	old := a.items(root)
	names := map[string]any{}
	for n := range old {
		names[n] = nil
	}
	maps.Copy(names, plainObj(doc["mcpServers"]))
	maps.Copy(names, plainObj(doc[mcpDisabled]))
	next := text
	list := sortedKeys(names)
	slices.Reverse(list)
	for _, name := range list {
		// The numbers in a path of DeepSeek move with each change.
		now, err := a.conf.read(next)
		if err != nil {
			return "", err
		}
		was, had := a.items(now)[name]
		entry, on := docEntry(doc, name)
		if entry == nil && !had || had && entry != nil && on == was.on && reflect.DeepEqual(entry, was.entry) {
			continue
		}
		if next, err = a.writeOne(next, now, name, was, had, entry, on); err != nil {
			return "", err
		}
	}
	after, err := a.conf.read(next)
	if err != nil {
		return "", errConfEdit
	}
	items := a.items(after)
	for name := range names {
		entry, on := docEntry(doc, name)
		it, has := items[name]
		if has != (entry != nil) || has && (it.on != on || mcpSpec(it.entry) != mcpSpec(entry)) {
			return "", errConfEdit
		}
	}
	if !reflect.DeepEqual(a.rest(root), a.rest(after)) {
		return "", errConfEdit
	}
	return next, nil
}

func (a *mcpHost) writeOne(text string, root any, name string, was mcpItem, had bool, entry map[string]any, on bool) (string, error) {
	var err error
	if off := strList(plainObj(root)[a.offList]); a.offList != "" && slices.Contains(off, name) && (on || entry == nil) {
		left := []any{}
		for _, n := range off {
			if n != name {
				left = append(left, n)
			}
		}
		if text, err = a.conf.set(text, []string{a.offList}, left); err != nil {
			return "", err
		}
	}
	if entry == nil {
		return a.remove(text, root, was)
	}
	native := a.toNative(entry)
	if a.id == "deepseek" {
		native["serverName"] = name
	}
	if !had {
		if a.id == "deepseek" {
			return dshAdd(text, name, native, on)
		}
		s := a.spots[0]
		if s.flag == "" && !on {
			s = a.spots[1]
		}
		// A file in the old form of OpenCode stays in it.
		if a.id == "opencode" && plainObj(plainObj(root)["mcp"])["servers"] == nil && len(a.items(root)) > 0 {
			s = a.spots[1]
		}
		if s.flag != "" && !on {
			native[s.flag] = s.flag == "disabled"
		}
		return a.conf.set(text, append(slices.Clone(s.path), name), native)
	}
	if was.flag == "" && on != was.on {
		if text, err = a.conf.set(text, was.path, nil); err != nil {
			return "", err
		}
		s := a.spots[0]
		if !on {
			s = a.spots[1]
		}
		return a.conf.set(text, append(slices.Clone(s.path), name), native)
	}
	before, at := a.toNative(was.entry), was.path
	if a.id == "deepseek" {
		before["serverName"] = name
		at = append(slices.Clone(at), "config")
	}
	if text, err = syncConf(a.conf, text, at, before, native); err != nil {
		return "", err
	}
	if on != was.on {
		return a.conf.set(text, append(slices.Clone(was.path), was.flag), on == (was.flag == "enabled"))
	}
	return text, nil
}

func (a *mcpHost) remove(text string, root any, was mcpItem) (string, error) {
	path := was.path
	if a.id == "deepseek" {
		i, _ := strconv.Atoi(path[0])
		patch := plainObj(root.([]any)[i])
		if rows, _ := patch["insert"].([]any); len(rows) == 1 && len(patch) == 1 {
			path = path[:1]
		}
	}
	return a.conf.set(text, path, nil)
}

// dshAdd puts a row at the end of the patch list of DeepSeek Harness.
func dshAdd(text, name string, config map[string]any, on bool) (string, error) {
	n, err := parseYAML(text)
	if err != nil {
		return "", err
	}
	if l, isList := n.val.([]any); n.val != nil && !isList || isList && len(l) > 0 && !n.list {
		return "", errConfEdit
	} else if isList && len(l) == 0 {
		a, b := lineCut(text, n.from, n.to)
		text = text[:a] + text[b:]
	}
	if text != "" && !strings.HasSuffix(text, "\n") {
		text += "\n"
	}
	row := "- insert:\n    - id: " + yamlString("mcp-"+name) + "\n      name: " + quoteText(dshPlugin) + "\n"
	if !on {
		row += "      disabled: true\n"
	}
	row += yamlBlock(map[string]any{"config": config}, 6)
	if n.list && n.indent > 0 {
		pad := strings.Repeat(" ", n.indent)
		row = pad + strings.TrimSuffix(strings.ReplaceAll(row, "\n", "\n"+pad), pad)
	}
	return text + row, nil
}

// ---- One change for all agents ----

type mcpFile struct {
	path, text string
	root       any
	doc        map[string]any
}

// mcpLoad reads the files of an agent. A file that does not parse is the error; the others still come.
func (h *Hub) mcpLoad(a *mcpHost) (files []*mcpFile, err error) {
	for _, path := range a.files(h) {
		b, e := os.ReadFile(path)
		if errors.Is(e, fs.ErrNotExist) {
			if e = nil; linkOnly(path) {
				e = errors.New("a link to a missing file")
			}
		}
		f := &mcpFile{path: path, text: string(b), doc: mcpDoc(nil)}
		if e == nil {
			if f.root, e = a.conf.read(f.text); e == nil {
				if _, isList := f.root.([]any); f.root != nil && isList != (a.id == "deepseek") {
					e = errors.New("not the form of a settings file")
				}
				f.doc = mcpDoc(a.items(f.root))
			}
		}
		if e != nil {
			var pe *fs.PathError
			if errors.As(e, &pe) {
				e = pe.Err
			}
			if err == nil {
				err = fmt.Errorf("%s: %w", strings.Replace(path, h.home, "~", 1), e)
			}
			continue
		}
		files = append(files, f)
	}
	return files, err
}

func linkOnly(path string) bool {
	_, err := os.Lstat(path)
	return err == nil
}

// mcpEdit changes the servers of an agent. It writes no file until every one has read and changed well.
func (h *Hub) mcpEdit(a *mcpHost, names []string, fill bool, fn func(doc map[string]any) error) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	files, err := h.mcpLoad(a)
	if err != nil {
		return err
	}
	if !a.every && len(files) > 1 {
		with := slices.DeleteFunc(slices.Clone(files), func(f *mcpFile) bool {
			return !slices.ContainsFunc(names, func(n string) bool { e, _ := docEntry(f.doc, n); return e != nil })
		})
		if len(with) == 0 {
			with = files[:1]
		}
		files = with
	}
	all := map[string]any{}
	for _, f := range files {
		mcpFill(all, f.doc)
	}
	texts := make([]string, len(files))
	for i, f := range files {
		if a.every && fill {
			mcpFill(f.doc, all, names...) // an account that does not have the server gets it
		}
		if err := fn(f.doc); err != nil {
			return err
		}
		if texts[i], err = a.write(f.text, f.doc); err != nil {
			return err
		}
	}
	for i, f := range files {
		if texts[i] == f.text {
			continue
		}
		if err := writeUserFile(f.path, []byte(texts[i])); err != nil {
			return err
		}
	}
	return nil
}

var mcpKnown = []string{"command", "args", "env", "cwd", "type", "url", "headers"}

// mcpPortable is the part of a server that every agent has.
func mcpPortable(e map[string]any) map[string]any {
	out := map[string]any{}
	for _, k := range mcpKnown {
		v := e[k]
		if m, ok := v.(map[string]any); v == nil || ok && len(m) == 0 {
			continue
		}
		out[k] = v
	}
	if out["url"] == nil {
		delete(out, "type")
	}
	return out
}

// mcpSpec tells if two servers are the same. It holds secrets: it stays in here.
func mcpSpec(e map[string]any) string {
	p := mcpPortable(e)
	if p["url"] != nil {
		headers := map[string]any{}
		for k, v := range plainObj(p["headers"]) {
			headers[strings.ToLower(k)] = v
		}
		p = map[string]any{"url": p["url"], "sse": p["type"] == "sse", "headers": headers}
	} else {
		p["args"] = strList(p["args"])
	}
	b, _ := encodeJSON(p)
	return string(b)
}

// refuses says why an agent cannot take a server. "": it can.
func (a *mcpHost) refuses(name string, e map[string]any) string {
	p := mcpPortable(e)
	b, _ := encodeJSON(p)
	raw := false
	for _, k := range []string{"env", "headers"} {
		for _, v := range plainObj(p[k]) {
			_, is := v.(rawText)
			raw = raw || is
		}
	}
	native, _ := encodeJSON(a.toNative(p))
	switch {
	case p["url"] != nil && a.noURL:
		return "Programs only"
	case p["type"] == "sse" && a.noSSE:
		return "No SSE"
	case a.names != nil && !a.names.MatchString(name), a.id == "opencode" && (name == "servers" || name == "timeout"):
		return "Not with this name"
	case raw, bytes.Contains(b, []byte(":-")) && strings.Contains(string(b), "${") && a.id != "claude":
		return "Not with these values"
	case a.noRef && mcpRef.Match(native):
		return "No variables"
	}
	return ""
}

type hubRow struct {
	name, spec, of string
	entry          map[string]any
	on             bool
}

// hubServers gives each server of an agent, one row for each different setting. of names the file it comes from.
func (h *Hub) hubServers(a *mcpHost) (rows []hubRow, err error) {
	files, err := h.mcpLoad(a)
	for _, f := range files {
		for _, on := range []bool{true, false} {
			key := "mcpServers"
			if !on {
				key = mcpDisabled
			}
			all := plainObj(f.doc[key])
			for _, name := range sortedKeys(all) {
				r := hubRow{name: name, spec: mcpSpec(plainObj(all[name])), of: a.id + " " + f.path, entry: plainObj(all[name]), on: on}
				if i := slices.IndexFunc(rows, func(o hubRow) bool { return o.name == name && o.spec == r.spec }); i < 0 {
					rows = append(rows, r)
				} else {
					rows[i].on = rows[i].on || on
				}
			}
		}
	}
	return rows, err
}

func (h *Hub) hubAgents() (out []*mcpHost) {
	installed := ssInstalledAgents(h.home)
	for _, a := range mcpHosts {
		if slices.Contains(installed, a.id) {
			out = append(out, a)
		}
	}
	return out
}

func (h *Hub) hubState(failed map[string]string) Msg {
	agents := h.hubAgents()
	builtin := h.mcpServers()
	have := map[string][]hubRow{}
	rows := []hubRow{}
	list := []Msg{}
	for _, a := range agents {
		l, err := h.hubServers(a)
		m := Msg{"id": a.id, "mcp": true, "url": !a.noURL, "sse": !a.noURL && !a.noSSE}
		if err != nil {
			m["mcp"], m["error"] = false, err.Error()
		}
		if e := failed[a.id]; e != "" {
			m["error"] = e
		}
		list = append(list, m)
		have[a.id] = l
		for _, r := range l {
			if !slices.ContainsFunc(rows, func(o hubRow) bool { return o.name == r.name && o.spec == r.spec }) {
				rows = append(rows, r)
			}
		}
	}
	slices.SortStableFunc(rows, func(a, b hubRow) int { return strings.Compare(strings.ToLower(a.name), strings.ToLower(b.name)) })
	servers := []Msg{}
	for _, r := range rows {
		if _, ours := builtin[r.name]; ours {
			continue
		}
		states, on := Msg{}, false
		for i, a := range agents {
			state, why := "off", a.refuses(r.name, r.entry)
			if why != "" {
				state = "no"
			}
			for _, o := range have[a.id] {
				if o.name == r.name && o.spec == r.spec {
					if state, why = "off", ""; o.on {
						state, on = "on", true
					}
					break
				} else if o.name == r.name && why == "" {
					state = "other"
				}
			}
			if list[i]["mcp"] == false && state != "on" {
				state = "error"
			}
			states[a.id] = Msg{"state": state, "why": why}
		}
		m := mcpRow(r.name, r.entry, on, "")
		m["of"], m["agents"] = r.of, states
		servers = append(servers, m)
	}
	return Msg{"t": "hub", "agents": list, "servers": servers, "skills": h.hubSkills(agents)}
}

// hubServer finds the server that a request names.
func (h *Hub) hubServer(m Msg) (hubRow, error) {
	of := m.Str("of")
	id, _, _ := strings.Cut(of, " ")
	if a := mcpHostOf(id); a != nil {
		rows, _ := h.hubServers(a)
		// Two accounts can hold the name with other settings: their files differ.
		for _, r := range rows {
			if r.name == m.Str("name") && r.of == of {
				return r, nil
			}
		}
	}
	return hubRow{}, fmt.Errorf("No server %q any more.", m.Str("name"))
}

// hubSet turns a server on or off for one agent.
func (h *Hub) hubSet(a *mcpHost, r hubRow, on, replace bool) error {
	if why := a.refuses(r.name, r.entry); on && why != "" {
		return errors.New(why + ".")
	}
	return h.mcpEdit(a, []string{r.name}, false, func(doc map[string]any) error {
		entry, _ := docEntry(doc, r.name)
		same := entry != nil && mcpSpec(entry) == r.spec
		switch {
		case !on && !same:
			return nil
		case on && entry != nil && !same && !replace:
			return fmt.Errorf("It has other settings for %q.", r.name)
		case on && !same:
			entry = mcpPortable(r.entry)
		}
		mcpPlace(doc, r.name, entry, on)
		return nil
	})
}

// mcpPlace puts a server into a doc. entry nil: it goes.
func mcpPlace(doc map[string]any, name string, entry map[string]any, on bool) {
	yes, no := plainObj(doc["mcpServers"]), plainObj(doc[mcpDisabled])
	delete(yes, name)
	delete(no, name)
	if entry != nil && on {
		yes[name] = entry
	} else if entry != nil {
		no[name] = entry
	}
	doc["mcpServers"], doc[mcpDisabled] = yes, no
}

// hubSave stores a new server, or changes one in every agent that has it with the same settings.
// serverAt names the row of a server after a change: the first agent that has it.
func (h *Hub) serverAt(name, spec string) string {
	for _, a := range h.hubAgents() {
		rows, _ := h.hubServers(a)
		if i := slices.IndexFunc(rows, func(r hubRow) bool { return r.name == name && r.spec == spec }); i >= 0 {
			return rows[i].of
		}
	}
	return ""
}

func (h *Hub) hubSave(m Msg, failed map[string]string) (at string, err error) {
	name, was := m.Str("name"), hubRow{}
	if err := h.mcpName(name); err != nil {
		return "", err
	}
	if m.Str("of") != "" {
		old := maps.Clone(m)
		old["name"] = cmp.Or(m.Str("oldName"), name)
		if was, err = h.hubServer(old); err != nil {
			return "", err
		}
	}
	entry, err := mcpEntry(m, was.entry)
	if err != nil {
		return "", err
	}
	entry = mcpPortable(entry)
	picked, saved := strList(m["agents"]), 0
	for _, a := range h.hubAgents() {
		rows, _ := h.hubServers(a)
		has := slices.ContainsFunc(rows, func(r hubRow) bool { return r.name == was.name && r.spec == was.spec })
		if was.name == "" && !slices.Contains(picked, a.id) || was.name != "" && !has {
			continue
		}
		err := error(nil)
		if why := a.refuses(name, entry); why != "" {
			err = errors.New(why + ".")
		} else {
			err = h.mcpEdit(a, []string{name, cmp.Or(was.name, name)}, false, func(doc map[string]any) error {
				old, on := docEntry(doc, was.name)
				if was.name != "" && (old == nil || mcpSpec(old) != was.spec) {
					return nil // another account has its own
				}
				if there, _ := docEntry(doc, name); there != nil && name != was.name && mcpSpec(there) != mcpSpec(entry) {
					return fmt.Errorf("A server %q exists.", name)
				}
				next := maps.Clone(old)
				if next == nil {
					next, on = map[string]any{}, true
				}
				for _, k := range mcpKnown {
					delete(next, k)
				}
				maps.Copy(next, entry)
				if was.name != "" {
					mcpPlace(doc, was.name, nil, false)
				}
				mcpPlace(doc, name, next, on)
				return nil
			})
		}
		if err != nil {
			failed[a.id] = err.Error()
		} else {
			saved++
		}
	}
	if saved == 0 && len(failed) == 0 {
		return "", errors.New("Pick an agent.")
	}
	if saved == 0 {
		return "", errors.New("No agent took it.")
	}
	return h.serverAt(name, mcpSpec(entry)), nil
}

func (h *Hub) handleHub(c *Client, m Msg) {
	failed, at, err := map[string]string{}, "", error(nil)
	id := m.Str("agent")
	switch m.Str("action") {
	case "", "list":
	case "server-save":
		at, err = h.hubSave(m, failed)
	case "server-set", "server-remove":
		var r hubRow
		if r, err = h.hubServer(m); err != nil {
			break
		}
		if m.Str("action") == "server-set" {
			if a := mcpHostOf(id); a == nil {
				err = errors.New("Unknown agent.")
			} else if e := h.hubSet(a, r, isTruthy(m["on"]), isTruthy(m["replace"])); e != nil {
				failed[id] = e.Error()
			}
			at = h.serverAt(r.name, r.spec)
			break
		}
		for _, a := range h.hubAgents() {
			rows, _ := h.hubServers(a)
			if !slices.ContainsFunc(rows, func(o hubRow) bool { return o.name == r.name && o.spec == r.spec }) {
				continue
			}
			if e := h.mcpEdit(a, []string{r.name}, false, func(doc map[string]any) error {
				if entry, _ := docEntry(doc, r.name); entry != nil && mcpSpec(entry) == r.spec {
					mcpPlace(doc, r.name, nil, false)
				}
				return nil
			}); e != nil {
				failed[a.id] = e.Error()
			}
		}
	case "skill-add":
		err = h.hubSkillAdd(m, failed)
	case "skill-set":
		s, _, _ := h.skillAt(m.Str("path"))
		sum := folderSum(s.real)
		if e := h.hubSkillSet(id, m.Str("path"), isTruthy(m["on"]), isTruthy(m["replace"])); e != nil {
			failed[id] = e.Error()
		}
		all := h.allSkills()
		if i := slices.IndexFunc(all, func(o hubSkill) bool { return o.name() == s.name() && o.sum() == sum }); i >= 0 {
			at = all[i].Str("path")
		}
	case "skill-remove":
		err = h.hubSkillRemove(m.Str("path"))
	default:
		err = errors.New("Unknown action.")
	}
	r := h.hubState(failed)
	r["at"] = at
	if r["ok"] = err == nil && len(failed) == 0; err != nil {
		r["error"] = err.Error()
	}
	_ = c.SendJSON(r)
}

// ---- The skills of all agents ----

const sharedSkills = ".agents/skills"

var (
	// skillAlso are folders of others that an agent reads too: a skill there cannot be off for it alone.
	skillAlso = map[string][]string{
		"opencode": {".claude/skills", sharedSkills},
		"pi":       {".claude/skills", ".codex/skills", sharedSkills},
		"pimono":   {sharedSkills},
		"cursor":   {".claude/skills", ".codex/skills", ".grok/skills", sharedSkills},
		"grok":     {".claude/skills", ".cursor/skills", sharedSkills},
		"deepseek": {sharedSkills},
	}
	// skillLinks are the agents that follow a link to a folder. The others get a copy.
	skillLinks = []string{"claude", "codex", "opencode", "hermes", "deepseek"}
)

// skillStore keeps a skill that no agent has now.
func (h *Hub) skillStore() string { return filepath.Join(h.configDir, "skills") }

type hubSkill struct {
	Msg
	dir, real, root string        // root: the skills folder that holds it
	sum             func() string // folderSum of real, read once
}

func (s hubSkill) name() string { return s.Str("name") }

// skillRoots are all folders with skills of the user, each once, and the store at the end.
func (h *Hub) skillRoots() (out []string) {
	for _, a := range mcpHosts {
		for _, rel := range skillDirs[a.id] {
			if p := filepath.Join(h.home, rel); !slices.Contains(out, p) {
				out = append(out, p)
			}
		}
	}
	return append(out, h.skillStore())
}

func (h *Hub) allSkills() (out []hubSkill) {
	for _, root := range h.skillRoots() {
		for _, s := range skillsIn(root) {
			dir := filepath.Dir(s.Str("path"))
			if real, err := filepath.EvalSymlinks(dir); err == nil {
				out = append(out, hubSkill{s, dir, real, root, sync.OnceValue(func() string { return folderSum(real) })})
			}
		}
	}
	return out
}

func realPath(p string) string {
	if r, err := filepath.EvalSymlinks(p); err == nil {
		return r
	}
	return p
}

func (h *Hub) realSkillRoots() map[string]string {
	out := map[string]string{}
	for _, p := range h.skillRoots() {
		out[p] = realPath(p)
	}
	return out
}

// skillRootsOf gives the folder an agent has for itself, and all that it reads. A folder that is a link to the one of
// another agent is not its own. real: skillRoots with the folder that each one is.
func (h *Hub) skillRootsOf(id string, real map[string]string) (own []string, reads []string) {
	for _, rel := range skillDirs[id] {
		p := filepath.Join(h.home, rel)
		reads = append(reads, p)
		shared := rel == sharedSkills
		for o, r := range real {
			shared = shared || o != p && r == real[p]
		}
		if !shared {
			own = append(own, p)
		}
	}
	for _, rel := range skillAlso[id] {
		reads = append(reads, filepath.Join(h.home, rel))
	}
	return own, reads
}

// sameSkill compares two folders with all their files.
func sameSkill(a, b hubSkill) bool {
	return a.name() == b.name() && (a.real == b.real || a.sum() == b.sum())
}

func folderSum(dir string) string {
	sum := sha256.New()
	err := filepath.WalkDir(dir, func(p string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		rel, _ := filepath.Rel(dir, p)
		if !d.Type().IsRegular() {
			to, _ := os.Readlink(p)
			fmt.Fprintf(sum, "%q > %q\n", rel, to)
			return nil
		}
		f, err := os.Open(p)
		if err != nil {
			return err
		}
		defer f.Close()
		one := sha256.New()
		_, err = io.Copy(one, f)
		fmt.Fprintf(sum, "%q %x\n", rel, one.Sum(nil))
		return err
	})
	if err != nil {
		return dir // a folder that does not read is like no other
	}
	return string(sum.Sum(nil))
}

func (h *Hub) hubSkills(agents []*mcpHost) []Msg {
	groups := [][]hubSkill{}
	for _, s := range h.allSkills() {
		if i := slices.IndexFunc(groups, func(g []hubSkill) bool { return sameSkill(g[0], s) }); i >= 0 {
			groups[i] = append(groups[i], s)
		} else {
			groups = append(groups, []hubSkill{s})
		}
	}
	slices.SortStableFunc(groups, func(a, b []hubSkill) int {
		return strings.Compare(strings.ToLower(a[0].name()), strings.ToLower(b[0].name()))
	})
	type reach struct{ own, reads []string }
	roots, real := map[string]reach{}, h.realSkillRoots()
	for _, a := range agents {
		own, reads := h.skillRootsOf(a.id, real)
		roots[a.id] = reach{own, reads}
	}
	in := func(g []hubSkill, roots []string) bool {
		return slices.ContainsFunc(g, func(s hubSkill) bool { return slices.Contains(roots, s.root) })
	}
	out := []Msg{}
	for _, g := range groups {
		states := Msg{}
		for _, a := range agents {
			r, state := roots[a.id], "off"
			switch {
			case in(g, r.own):
				state = "on"
			case in(g, r.reads):
				state = "shared"
			case slices.ContainsFunc(groups, func(o []hubSkill) bool { return o[0].name() == g[0].name() && in(o, r.own) }):
				state = "other"
			case len(r.own) == 0:
				state = "no"
			}
			states[a.id] = Msg{"state": state, "why": ""}
		}
		m := maps.Clone(g[0].Msg)
		m["agents"] = states
		out = append(out, m)
	}
	return out
}

func (h *Hub) skillAt(path string) (hubSkill, []hubSkill, error) {
	all := h.allSkills()
	if i := slices.IndexFunc(all, func(s hubSkill) bool { return s.Str("path") == path }); i >= 0 {
		return all[i], all, nil
	}
	return hubSkill{}, nil, errors.New("This skill is gone.")
}

// hubSkillSet gives a skill to an agent or takes it away. The last copy goes to the store, never away.
func (h *Hub) hubSkillSet(id, path string, on, replace bool) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	s, all, err := h.skillAt(path)
	if err != nil {
		return err
	}
	own, _ := h.skillRootsOf(id, h.realSkillRoots())
	if len(own) == 0 {
		return errors.New("It has no skills folder of its own.")
	}
	for _, o := range all {
		if o.name() != s.name() || !slices.Contains(own, o.root) {
			continue
		}
		same := sameSkill(o, s)
		if on && same {
			return nil
		}
		if on && !replace {
			return fmt.Errorf("It has another skill %q.", s.name())
		}
		if !on && !same {
			continue
		}
		if _, err := h.ownSkillDir(id, o.Str("path")); err != nil {
			return err
		}
		if err := h.putAway(o); err != nil {
			return err
		}
	}
	if !on {
		return nil
	}
	dest := filepath.Join(own[0], filepath.Base(s.dir))
	if linkOnly(dest) {
		return fmt.Errorf("The folder %q exists there.", filepath.Base(dest))
	}
	if err := os.MkdirAll(own[0], 0o700); err != nil {
		return err
	}
	if slices.Contains(skillLinks, id) {
		return os.Symlink(s.real, dest)
	}
	return copySkill(s.real, dest)
}

// copySkill leaves no half of a folder.
func copySkill(from, to string) error {
	tmp, err := os.MkdirTemp(filepath.Dir(to), ".mtty-skill-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmp)
	if err := os.CopyFS(filepath.Join(tmp, "s"), os.DirFS(from)); err != nil {
		return err
	}
	return os.Rename(filepath.Join(tmp, "s"), to)
}

// skillLinksTo are the folders of agents that are links to dir.
func (h *Hub) skillLinksTo(dir string) (out []string) {
	real := realPath(dir)
	for _, s := range h.allSkills() {
		if st, err := os.Lstat(s.dir); s.real == real && s.dir != dir && err == nil && st.Mode()&os.ModeSymlink != 0 {
			out = append(out, s.dir)
		}
	}
	return out
}

// putAway takes a skill out of its folder. A link goes. A folder goes only when a second one like it exists and no link needs
// it; else it moves to the store and the links follow.
func (h *Hub) putAway(s hubSkill) error {
	st, err := os.Lstat(s.dir)
	if err != nil {
		return err
	}
	if st.Mode()&os.ModeSymlink != 0 {
		return os.Remove(s.dir)
	}
	links := h.skillLinksTo(s.dir)
	if len(links) == 0 && slices.ContainsFunc(h.allSkills(), func(o hubSkill) bool { return o.real != s.real && sameSkill(o, s) }) {
		return os.RemoveAll(s.dir)
	}
	dest := filepath.Join(h.skillStore(), filepath.Base(s.dir))
	for i := 2; linkOnly(dest); i++ {
		dest = filepath.Join(h.skillStore(), fmt.Sprintf("%s-%d", filepath.Base(s.dir), i))
	}
	if err := os.MkdirAll(h.skillStore(), 0o700); err != nil {
		return err
	}
	if err := os.Rename(s.dir, dest); err != nil {
		return err
	}
	for _, l := range links {
		if err := os.Remove(l); err != nil {
			return err
		}
		if err := os.Symlink(dest, l); err != nil {
			return err
		}
	}
	return nil
}

// hubSkillRemove deletes a skill in every agent, and only the ones like it.
func (h *Hub) hubSkillRemove(path string) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	s, all, err := h.skillAt(path)
	if err != nil {
		return err
	}
	gone := []string{}
	for _, o := range all {
		if !sameSkill(o, s) {
			continue
		}
		dir := o.dir
		if o.root != h.skillStore() {
			owner := slices.IndexFunc(mcpHosts, func(a *mcpHost) bool {
				return slices.ContainsFunc(skillDirs[a.id], func(rel string) bool { return filepath.Join(h.home, rel) == o.root })
			})
			if dir, err = h.ownSkillDir(mcpHosts[owner].id, o.Str("path")); err != nil {
				return err
			}
		}
		gone = append(gone, dir)
	}
	for _, dir := range gone {
		if st, err := os.Lstat(dir); err == nil && st.Mode()&os.ModeSymlink != 0 {
			err = os.Remove(dir)
			if err != nil {
				return err
			}
		} else if err := os.RemoveAll(dir); err != nil {
			return err
		}
	}
	return nil
}

// hubSkillAdd stores a new skill, from a folder with a SKILL.md or from a name and a text, and gives it to the picked agents.
func (h *Hub) hubSkillAdd(m Msg, failed map[string]string) error {
	from, name := m.Str("path"), slugify(m.Str("name"))
	if from != "" {
		s := skillOf(from, nil)
		if !filepath.IsAbs(from) || s == nil {
			return errors.New("This folder has no SKILL.md.")
		}
		name = s.Str("name")
	}
	if name == "" || strings.TrimSpace(m.Str("description")) == "" && from == "" {
		return errors.New("A skill needs a name and a description.")
	}
	for _, s := range h.allSkills() {
		if s.name() == name {
			return fmt.Errorf("A skill %q exists.", name)
		}
	}
	base := name
	if from != "" {
		base = filepath.Base(filepath.Clean(from))
	}
	dest := filepath.Join(h.skillStore(), base)
	if linkOnly(dest) {
		return fmt.Errorf("A skill %q exists.", base)
	}
	if err := os.MkdirAll(h.skillStore(), 0o700); err != nil {
		return err
	}
	file := filepath.Join(dest, "SKILL.md")
	if from != "" {
		if err := copySkill(from, dest); err != nil {
			return err
		}
	} else {
		text := "---\nname: " + name + "\ndescription: " + quoteText(strings.Join(strings.Fields(m.Str("description")), " ")) + "\n---\n\n" + strings.TrimSpace(m.Str("text")) + "\n"
		if err := writeAtomicFile(file, []byte(text), 0o600); err != nil {
			return err
		}
	}
	for _, id := range strList(m["agents"]) {
		if err := h.hubSkillSet(id, file, true, false); err != nil {
			failed[id] = err.Error()
		}
	}
	return nil
}
