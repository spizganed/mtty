package pp

import (
	"fmt"
	"html"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
)

// node is an element of a screen dump.
type node struct {
	attr map[string]string
	box  [4]int
	ok   bool // it has a box
	kids []*node
}

var (
	tagRe  = regexp.MustCompile(`<node [^>]*>|</node>`)
	attrRe = regexp.MustCompile(`([\w-]+)=(?:"([^"]*)"|'([^']*)')`)
	boxRe  = regexp.MustCompile(`^\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]$`)
)

// parse reads the nodes of a dump in document order, each with its children. Regular expressions, not an XML parser: a
// character that XML does not allow in one text must not hide the screen.
func parse(xml string) []*node {
	var all, open []*node
	for _, tag := range tagRe.FindAllString(xml, -1) {
		if tag == "</node>" {
			if len(open) > 0 {
				open = open[:len(open)-1]
			}
			continue
		}
		n := &node{attr: map[string]string{}}
		for _, m := range attrRe.FindAllStringSubmatch(tag, -1) {
			n.attr[m[1]] = html.UnescapeString(m[2] + m[3])
		}
		if m := boxRe.FindStringSubmatch(n.attr["bounds"]); m != nil {
			n.ok = true
			for i := range n.box {
				n.box[i], _ = strconv.Atoi(m[i+1])
			}
		}
		if len(open) > 0 {
			up := open[len(open)-1]
			up.kids = append(up.kids, n)
		}
		all = append(all, n)
		if !strings.HasSuffix(tag, "/>") {
			open = append(open, n)
		}
	}
	return all
}

func (n *node) is(attr string) bool { return n.attr[attr] == "true" }

func (n *node) text() string {
	if t := n.attr["text"]; t != "" {
		return t
	}
	return n.attr["content-desc"]
}

// label is the text of a control: its own, else the first text of a child that is not a control itself. Compose puts the
// text of a button on a child node; TalkBack reads it as the label of the button. PpServe.node() does the same.
func (n *node) label() string {
	if t := n.text(); t != "" {
		return t
	}
	for _, k := range n.kids {
		if !k.is("clickable") {
			if t := k.label(); t != "" {
				return t
			}
		}
	}
	return ""
}

func cut(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return string(r[:n]) + "…"
	}
	return s
}

func oneLine(s string) string { return strings.ReplaceAll(s, "\n", " / ") }

// textLines lists the texts of the app that match the pattern, a repeated one once with its count. most 0: no limit.
// With all, the texts of other packages come too, with the name of the package.
func textLines(xml, pkg string, pattern *regexp.Regexp, all bool, most int) []string {
	var lines []string
	count := map[string]int{}
	for _, n := range parse(xml) {
		t := oneLine(n.text())
		if t == "" || pattern != nil && !pattern.MatchString(t) {
			continue
		}
		t = cut(t, 80)
		if p := n.attr["package"]; p != pkg {
			if !all {
				continue
			}
			t = "[other: " + p + "] " + t
		}
		if count[t]++; count[t] == 1 {
			lines = append(lines, t)
		}
	}
	rest := 0
	if most > 0 && len(lines) > most {
		rest = len(lines) - most
		lines = lines[:most]
	}
	for i, l := range lines {
		if count[l] > 1 {
			lines[i] = fmt.Sprintf(`"%s" (x%d)`, l, count[l])
		}
	}
	if rest > 0 {
		lines = append(lines, fmt.Sprintf("+%d more: pp texts <pattern>", rest))
	}
	return lines
}

// change says what a step did to the screen: at most 12 new labels, and how many went away.
func change(before, after []string) string {
	old := map[string]int{}
	for _, l := range before {
		old[l]++
	}
	var added []string
	for _, l := range after {
		if old[l] > 0 {
			old[l]--
		} else if t := `"` + cut(oneLine(l), 60) + `"`; !slices.Contains(added, t) {
			added = append(added, t)
		}
	}
	gone := 0
	for _, n := range old {
		gone += n
	}
	var parts []string
	if n := len(added); n > 0 {
		more := ""
		if n > 12 {
			added, more = added[:12], fmt.Sprintf(" +%d more", n-12)
		}
		parts = append(parts, "+ "+strings.Join(added, ", ")+more)
	}
	if gone > 0 {
		parts = append(parts, fmt.Sprintf("(-%d)", gone))
	}
	if parts == nil {
		return "no change"
	}
	return strings.Join(parts, " ")
}

func fold(s string) string { return strings.ToLower(strings.ToUpper(s)) }

// near gives up to 6 labels of the app close to the given one: those that contain it, then those with a similar spelling.
func near(xml, pkg, label string) []string {
	if label == "" {
		return nil
	}
	names := map[string]string{}
	var keys []string
	for _, n := range parse(xml) {
		for _, t := range []string{n.attr["text"], n.attr["content-desc"]} {
			if t == "" || n.attr["package"] != pkg {
				continue
			}
			if _, known := names[fold(t)]; !known {
				keys = append(keys, fold(t))
			}
			names[fold(t)] = t
		}
	}
	low := fold(label)
	var close []string
	type scored struct {
		key   string
		ratio float64
	}
	var like []scored
	for _, k := range keys {
		if strings.Contains(k, low) {
			close = append(close, k)
		}
		if r := similar(k, low); r >= 0.6 {
			like = append(like, scored{k, r})
		}
	}
	sort.Slice(like, func(i, j int) bool {
		return like[i].ratio > like[j].ratio || like[i].ratio == like[j].ratio && like[i].key > like[j].key
	})
	for _, s := range like[:min(5, len(like))] {
		close = append(close, s.key)
	}
	var out []string
	for _, k := range close[:min(6, len(close))] {
		if t := `"` + cut(oneLine(names[k]), 60) + `"`; !slices.Contains(out, t) {
			out = append(out, t)
		}
	}
	return out
}

// similar is the ratio of difflib.SequenceMatcher: twice the length of the common blocks over the length of both.
func similar(a, b string) float64 {
	x, y := []rune(a), []rune(b)
	if len(x)+len(y) == 0 {
		return 1
	}
	return 2 * float64(common(x, y)) / float64(len(x)+len(y))
}

func common(x, y []rune) int {
	best, bi, bj := 0, 0, 0
	run := make([]int, len(y)+1)
	for i := range x {
		for j := len(y) - 1; j >= 0; j-- { // from the end: run[j] still holds the row before
			if x[i] != y[j] {
				run[j+1] = 0
				continue
			}
			run[j+1] = run[j] + 1
			if k := run[j+1]; k > best || k == best && i-k+1 == bi && j-k+1 < bj {
				best, bi, bj = k, i-k+1, j-k+1
			}
		}
	}
	if best == 0 {
		return 0
	}
	return best + common(x[:bi], y[:bj]) + common(x[bi+best:], y[bj+best:])
}

// audit lists the targets under 48 dp and the controls without a label.
func audit(xml string, dpi int) []string {
	var out []string
	scale := float64(dpi) / 160
	for _, n := range parse(xml) {
		if !n.is("clickable") || !n.ok || n.box[0] < 0 || n.box[1] < 0 {
			continue
		}
		w, h := float64(n.box[2]-n.box[0])/scale, float64(n.box[3]-n.box[1])/scale
		name := n.label()
		at := fmt.Sprintf("at %d,%d", (n.box[0]+n.box[2])/2, (n.box[1]+n.box[3])/2)
		if w < 48 || h < 48 {
			show := string([]rune(name)[:min(40, len([]rune(name)))])
			if show == "" {
				show = "(no label)"
			}
			out = append(out, fmt.Sprintf("small  %dx%d dp  %s  %s", int(w), int(h), show, at))
		}
		if name == "" {
			class := n.attr["class"]
			out = append(out, fmt.Sprintf("nolabel  %dx%d dp  %s  %s", int(w), int(h), class[strings.LastIndex(class, ".")+1:], at))
		}
	}
	return append(out, fmt.Sprintf("%d finding(s)", len(out)))
}

// control is a numbered line of pp ui. The phone finds it again by all of these, or refuses.
type control struct {
	Label string `json:"label"`
	Class string `json:"class"`
	ID    string `json:"id"`
	Box   [4]int `json:"box"`
	show  string
}

// controls lists what can be tapped, held or typed into.
func controls(xml, pkg string, w, h, dpi int) []control {
	var out []control
	for _, n := range parse(xml) {
		b := n.box
		if n.attr["package"] != pkg || !n.ok || !(n.is("clickable") || n.is("long-clickable") || n.is("editable")) ||
			b[2] <= max(b[0], 0) || b[3] <= max(b[1], 0) || b[0] >= w || b[1] >= h {
			continue
		}
		c := control{Label: n.label(), Class: n.attr["class"], ID: n.attr["resource-id"], Box: b}
		c.show = `"` + cut(oneLine(c.Label), 60) + `"`
		if c.Label == "" {
			c.show = "icon (no label)"
		}
		if n.is("editable") {
			c.show = "field " + c.show
		}
		if n.is("checked") || n.is("selected") {
			c.show += " on"
		}
		if n.attr["enabled"] == "false" {
			c.show += " disabled"
		}
		c.show += fmt.Sprintf(" %dx%d", (b[2]-b[0])*160/dpi, (b[3]-b[1])*160/dpi)
		out = append(out, c)
	}
	return out
}
