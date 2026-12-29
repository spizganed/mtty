package main

import (
	"bytes"
	"encoding/base64"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"
	"unicode"
)

// allocated is how many bytes fn takes from the heap.
func allocated(fn func()) uint64 {
	var a, b runtime.MemStats
	runtime.ReadMemStats(&a)
	fn()
	runtime.ReadMemStats(&b)
	return b.TotalAlloc - a.TotalAlloc
}

// New prices that come in the middle of a count must not mark the old costs as new.
func TestNewPricesWaitForTheCount(t *testing.T) {
	h := chatHub(t)
	line := Msg{"type": "assistant", "timestamp": time.Now().UTC().Format(time.RFC3339), "message": Msg{"id": "m1", "model": "neon", "usage": Msg{"input_tokens": 1_000_000}}}
	chatWrite(t, filepath.Join(h.home, ".claude/projects/-a/one.jsonl"), line)
	pricesMu.Lock()
	list, at, try, was := prices, pricesAt, pricesTry, loadPrices
	prices, pricesAt, pricesTry = map[string]apiPrice{"neon": {In: 1}}, time.Now().Add(-2*pricesKept), time.Time{}
	pricesMu.Unlock()
	hold := make(chan struct{})
	loadPrices = func() map[string]apiPrice { <-hold; return map[string]apiPrice{"neon": {In: 2}} }
	t.Cleanup(func() {
		pricesMu.Lock()
		defer pricesMu.Unlock()
		prices, pricesAt, pricesTry, loadPrices = list, at, try, was
	})
	price := func() float64 { p, _ := priceOf("neon"); return p.In }
	scanMu.Lock()
	h.freshPrices()
	close(hold)
	time.Sleep(200 * time.Millisecond)
	same(t, "during a count", price(), 1.0)
	scanMu.Unlock()
	coreWait(t, "after it", func() bool { return price() == 2 })
	scanMu.Lock() // the end of the write
	scanMu.Unlock()
	same(t, "cost", h.buildUsageHistory(2)["models"].(usageMap)["neon"].API, 2.0)
}

func TestStatusWatcherNeedsNoFolderAndSeesACut(t *testing.T) {
	h := chatHub(t)
	a := chatDial(t, h)
	info := &SessionInfo{Name: "w", Window: "claude", Gen: 1, StatusFile: filepath.Join(h.cacheDir, "none", "w.claude.json")}
	h.mu.Lock()
	h.sessions["w"] = info
	h.mu.Unlock()
	h.chat.StartStatusWatcher(info)
	defer h.chat.OnSessionKilled("w")
	events := info.StatusFile + ".events"
	coreWait(t, "the file", func() bool { return pathExists(events) })
	stop := `{"hook_event_name":"Stop"}`
	chatWrite(t, events, `{"hook_event_name":"`+strings.Repeat("x", 200)+`"}`, stop)
	a.wait("the first alert", func(m Msg) bool { return m["t"] == "alert" })
	time.Sleep(300 * time.Millisecond)
	same(t, "cut", os.Truncate(events, 0), nil)
	time.Sleep(300 * time.Millisecond)
	chatWrite(t, events, stop)
	a.wait("the alert after a cut", func(m Msg) bool { return m["t"] == "alert" })
}

func TestKeyMaskHoldsNoEmptyLines(t *testing.T) {
	secret := "kkkkkkkk5678kkkk"
	mask := &keyMask{}
	mask.secret(secret, "K")
	text := base64.StdEncoding.EncodeToString([]byte(secret))
	var out bytes.Buffer
	m := newMaskWriter(&out, mask)
	for range 50 {
		_, _ = m.Write([]byte(text[:1]))
		_, _ = m.Write(bytes.Repeat([]byte("\n"), 4096))
		if len(m.held) > 100 {
			t.Fatalf("it holds %d bytes", len(m.held))
		}
	}
	m.flush(true)
	same(t, "all of it comes", out.Len(), 50*4097)
	out.Reset()
	_, _ = m.Write([]byte(text[:9] + "\r\n" + text[9:]))
	m.flush(true)
	same(t, "a value over two lines", strings.Contains(out.String(), "[key K]") && !strings.Contains(out.String(), text[10:18]), true)
}

// lineMatcher must see each letter whose lowercase is in the query.
func TestLineMatcherSeesEachLetter(t *testing.T) {
	for f := rune(1); f <= unicode.MaxRune; f++ {
		if low := unicode.ToLower(f); low != f {
			for _, q := range []string{string(low) + "z", "z" + string(low)} {
				if line := strings.Replace(q, string(low), string(f), 1); !lineMatcher(q)([]byte("- " + line)) {
					t.Errorf("%q does not match %q (%U)", q, line, f)
				}
			}
		}
	}
}

func TestPictureOverTheLimitLeavesNoCopy(t *testing.T) {
	dir := t.TempDir()
	p := loadPicStore(dir, "sent.json", 0)
	p.add(picEntry{ID: "1"}, []string{putAt(t, filepath.Join(dir, "a.png"), "x")}, func(e *picEntry, c []string) { e.Images = c })
	left, _ := os.ReadDir(filepath.Join(dir, "images"))
	same(t, "entries and copies", []int{len(p.all()), len(left)}, []int{0, 0})
}

func TestPictureSizesAreReadOnce(t *testing.T) {
	c := putAt(t, filepath.Join(t.TempDir(), "a"), "12345")
	sizes := map[string]int64{}
	list := []picEntry{{Images: []string{c, "/none"}}}
	newestPics(list, 9, 100, sizes)
	same(t, "sizes", sizes, map[string]int64{c: 5})
}

func TestUpdateOfAnEndedCallIsSaved(t *testing.T) {
	a, _ := updates(t)
	text := strings.Repeat("x", 5000)
	up := func(content string) {
		a.update(Msg{"sessionUpdate": "tool_call_update", "toolCallId": "c", "title": "Write", "kind": "edit", "status": "completed", "rawInput": Msg{"path": "/a", "content": content}})
	}
	up(text)
	up(text + "LAST")
	b, _ := os.ReadFile(a.b.transcript.Name())
	same(t, "the last input", bytes.Contains(b, []byte("LAST")), true)
}

func TestAGrowingInputMakesNoJSON(t *testing.T) {
	a, _ := updates(t)
	text := strings.Repeat("x", 200_000)
	var list []map[string]any
	for i := 1; i <= 400; i++ {
		list = append(list, wire(Msg{"sessionUpdate": "tool_call_update", "toolCallId": "c", "title": "Write", "kind": "edit", "status": "pending", "rawInput": Msg{"path": "/a", "content": text[:i*500]}}))
	}
	a.b.mu.Lock()
	defer a.b.mu.Unlock()
	n := allocated(func() {
		for _, u := range list {
			a.b.onUpdateLocked(u)
		}
	})
	if n > 40<<20 {
		t.Errorf("%d MB for an input of 200 KB", n>>20)
	}
}

func TestReleasedOutputGoesWithTheResult(t *testing.T) {
	a, items := updates(t)
	call := func(u Msg) { a.update(u) }
	for _, id := range []string{"before", "after"} {
		term := a.start(Msg{"command": "echo hi"})
		a.call("terminal/wait_for_exit", Msg{"terminalId": term})
		call(Msg{"sessionUpdate": "tool_call", "toolCallId": id, "title": "echo hi", "kind": "execute", "status": "in_progress", "content": []any{Msg{"type": "terminal", "terminalId": term}}})
		if id == "before" {
			a.call("terminal/release", Msg{"terminalId": term})
		}
		call(Msg{"sessionUpdate": "tool_call_update", "toolCallId": id, "status": "completed"})
		if id == "after" {
			a.call("terminal/release", Msg{"terminalId": term})
		}
		l := items()
		same(t, id+": result", l[len(l)-1]["text"], "hi")
		a.b.mu.Lock()
		same(t, id+": kept", a.b.tools[id][acpReleased], nil)
		a.b.mu.Unlock()
	}
}

func TestOutputWakesNoReaderWithoutALink(t *testing.T) {
	h := chatHub(t)
	st, c := newSessionTail(SessionInfo{Name: "x"}), &Client{}
	h.chat.mu.Lock()
	h.chat.tails["x"] = st
	h.chat.mu.Unlock()
	defer func() { h.chat.mu.Lock(); delete(h.chat.tails, "x"); h.chat.mu.Unlock() }()
	h.chat.wake("x")
	same(t, "no link", len(st.wakeCh), 0)
	st.mu.Lock()
	st.followers[c] = true
	st.mu.Unlock()
	h.chat.wake("x")
	same(t, "a link", len(st.wakeCh), 1)
}

func TestLongLineIsNotCopiedForEachPart(t *testing.T) {
	path := putAt(t, filepath.Join(t.TempDir(), "a"), strings.Repeat("x", 10<<20)+"\nend")
	var tail lineTail
	got := 0
	n := allocated(func() { tail.read(path, func() {}, func(l []byte) { got = len(l) }) })
	same(t, "line and rest", []any{got, string(tail.rest)}, []any{10 << 20, "end"})
	if n > 80<<20 {
		t.Errorf("%d MB for a line of 10 MB", n>>20)
	}
}

// A line with more pictures than the store holds: each one still loads.
func TestEachPictureOfABigLineLoads(t *testing.T) {
	data := strings.Repeat("A", 13<<20)
	var content []any
	for range 4 {
		content = append(content, Msg{"type": "image", "source": Msg{"type": "base64", "media_type": "image/png", "data": data}})
	}
	b, _ := encodeJSON(Msg{"type": "user", "uuid": "u1", "message": Msg{"role": "user", "content": content}})
	path := putAt(t, filepath.Join(t.TempDir(), "a"), string(b)+"\n")
	images := txImages{line: fileLine{path: path, size: len(b)}}
	parseChatLine(b, &images, true)
	same(t, "pictures", len(images.order), 4)
	for _, id := range images.order {
		if img, ok := images.byID[id].load(id); !ok || len(img.data) != len(data) {
			t.Errorf("%s: %v, %d bytes", id, ok, len(img.data))
		}
	}
}

func TestFrontmatterKeepsTheQuotesOfTheText(t *testing.T) {
	for value, want := range map[string]string{
		"|\n  Run \"git status\"": `Run "git status"`, `Run "git status"`: `Run "git status"`, `"a b"`: "a b", "'a b'": "a b", `"`: `"`,
	} {
		same(t, value, frontmatter(putAt(t, filepath.Join(t.TempDir(), "S.md"), "---\nname: x\ndescription: "+value+"\n---\n"), "description"), want)
	}
}

func TestChatStartEndsAtAMessageWithAPicture(t *testing.T) {
	path := filepath.Join(t.TempDir(), "c.jsonl")
	image := Msg{"type": "image", "source": Msg{"type": "path", "path": "/a.png"}} // as a bridge writes it
	chatWrite(t, path, Msg{"type": "user", "uuid": "1", "message": Msg{"role": "user", "content": []any{Msg{"type": "text", "text": "first"}, image}}}, chatUser("2", "second"))
	if got := fmt.Sprint(readChatStart(path)); !strings.Contains(got, "first") || strings.Contains(got, "second") {
		t.Error(got)
	}
}

func TestFileTailReadsAfterACut(t *testing.T) {
	f, err := os.Open(putAt(t, filepath.Join(t.TempDir(), "a"), "long text"))
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	end := make(chan struct{})
	r := newFileTail(f, end)
	b := make([]byte, 20)
	n, _ := r.Read(b)
	same(t, "first", string(b[:n]), "long text")
	same(t, "cut", os.WriteFile(f.Name(), []byte("new"), 0o600), nil)
	stuck := time.AfterFunc(5*time.Second, func() { close(end) })
	n, _ = r.Read(b)
	same(t, "after", string(b[:n]), "new")
	if stuck.Stop() {
		close(end)
	}
	n, err = r.Read(b)
	same(t, "end", []any{n, err}, []any{0, io.EOF})
}
