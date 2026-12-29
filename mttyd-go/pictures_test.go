package main

import (
	"encoding/base64"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

const picGIF = "GIF89a\x0a\x00\x05\x00"

func picWrite(t *testing.T, path, data string) string {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(data), 0o644); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestPictureSize(t *testing.T) {
	jpg := []byte{0xff, 0xd8, 0xff, 0xe1, 0, 4, 1, 1, 0xff, 0xc4, 0, 3, 9, 0xff, 0xc2, 0, 17, 8, 1, 0, 2, 0}
	for _, c := range []struct {
		name, in string
		w, h     int
	}{
		{"png", "\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x07\xd0\x00\x00\x04\x38", 2000, 1080},
		{"gif", picGIF, 10, 5},
		{"bmp from the top", "BM" + strings.Repeat("\x00", 16) + "\x07\x00\x00\x00\xfd\xff\xff\xff", 7, 3},
		{"jpeg", string(jpg), 512, 256},
		{"webp", "RIFF\x00\x00\x00\x00WEBPVP8X\x00\x00\x00\x00\x00\x00\x00\x00\x63\x00\x00\x31\x00\x00", 100, 50},
		{"webp with no loss", "RIFF\x00\x00\x00\x00WEBPVP8L\x00\x00\x00\x00\x2f\x63\x40\x0c\x00\x00\x00\x00\x00\x00", 100, 50},
		{"cut jpeg", string(jpg[:12]), 0, 0},
		{"text", "no picture", 0, 0},
		{"nothing", "", 0, 0},
	} {
		same(t, c.name, pictureSize([]byte(c.in)), [2]int{c.w, c.h})
	}
	for i := range jpg { // no cut may end in a panic
		pictureSize(jpg[:i])
	}
}

func TestPictureFilesThatAreNoPictures(t *testing.T) {
	d := t.TempDir()
	pipe := filepath.Join(d, "p.png")
	if err := syscall.Mkfifo(pipe, 0o600); err != nil {
		t.Skip(err)
	}
	big := picWrite(t, filepath.Join(d, "big.png"), "x")
	if err := os.Truncate(big, ceMaxImage+1); err != nil {
		t.Fatal(err)
	}
	for _, f := range []string{pipe, big, d, filepath.Join(d, "none.png"), picWrite(t, filepath.Join(d, "id_rsa"), "secret")} {
		if b, _, err := readPicture(f, 0); err == nil || b != nil {
			t.Errorf("%s was read", f)
		}
	}
	same(t, "a path that climbs has no other rule", picturePath("/h", "/w", "../x/a.png"), "/x/a.png")
	same(t, "home", picturePath("/h", "/w", "~/a.png"), "/h/a.png")
	same(t, "no folder", picturePath("/h", "", "a.png"), "/h/a.png")
}

func TestSentPicturesMatch(t *testing.T) {
	rec := func(f func(*picEntry)) picEntry {
		r := picEntry{ID: "r", Cwd: "/p", Chat: "s.claude.1", Text: "look at this", Images: []string{"/i/a.png"}, At: 900}
		f(&r)
		return r
	}
	user := Msg{"id": "u", "kind": "user", "text": "look  at this [Image #1] @/tmp/x.png", "ts": int64(1000)}
	pic := Msg{"id": "i", "kind": "image", "src": "tx:1", "ts": int64(1000)}
	for _, c := range []struct {
		name  string
		r     picEntry
		items []Msg
		want  int
	}{
		{"the same words", rec(func(*picEntry) {}), []Msg{user}, 2},
		{"the agent has it", rec(func(*picEntry) {}), []Msg{pic, user}, 2},
		{"too old", rec(func(r *picEntry) { r.At = 1000 - sentMatch - 1 }), []Msg{user}, 1},
		{"other words", rec(func(r *picEntry) { r.Text = "this" }), []Msg{user}, 1},
		{"no words", rec(func(r *picEntry) { r.Text = "" }), []Msg{{"id": "u", "kind": "user", "text": "@/tmp/x.png", "ts": int64(1000)}}, 2},
		{"a record of the Rust mttyd", rec(func(r *picEntry) { r.Chat = "s.claude.1764000000000" }), []Msg{user}, 2},
		{"the same with no words", rec(func(r *picEntry) { r.Chat, r.Text = "s.claude.1764000000000", "" }), []Msg{{"id": "u", "kind": "user", "text": "", "ts": int64(1000)}}, 1},
		{"another window", rec(func(r *picEntry) { r.Chat = "s2.claude.1" }), []Msg{user}, 1},
		{"another folder", rec(func(r *picEntry) { r.Chat, r.Cwd = "s.claude.7", "/q" }), []Msg{user}, 1},
		{"its transcript in a new window", rec(func(r *picEntry) { r.Chat, r.Conv = "x.claude.4", "c" }), []Msg{user}, 2},
		{"another transcript", rec(func(r *picEntry) { r.Conv = "d" }), []Msg{user}, 1},
		{"a rewind of its chat", rec(func(r *picEntry) { r.Chat, r.Conv, r.Also = "x.claude.4", "d", []string{"b", "c"} }), []Msg{user}, 2},
		{"no window", rec(func(r *picEntry) { r.Chat = "" }), []Msg{user}, 1},
	} {
		var st sentPicsState
		got := st.withSentPics(c.items, []picEntry{c.r}, "s.claude.1", "c", "/p", func(string) {})
		same(t, c.name, len(got), c.want)
		if c.want > len(c.items) {
			same(t, c.name, got[0], Msg{"id": "u.sent0", "kind": "image", "src": "/i/a.png", "ts": int64(1000)})
			same(t, c.name+": once", len(st.withSentPics(c.items, []picEntry{c.r}, "s.claude.1", "c", "/p", func(string) {})), len(c.items))
		}
	}
}

func TestPicStoreKeepsWhatIsNamed(t *testing.T) {
	d := t.TempDir()
	dir := filepath.Join(d, "store")
	p := loadPicStore(dir, "sent.json", 2)
	add := func(id, data string) string {
		var c string
		p.add(picEntry{ID: id}, []string{picWrite(t, filepath.Join(d, "a.PNG"), data), filepath.Join(d, "none.png")}, func(e *picEntry, copies []string) {
			c, e.Images = copies[0], copies[:1]
		})
		return c
	}
	one, two := add("1", "one"), add("2", "two")
	if again := add("3", "two"); again != two || filepath.Ext(two) != ".png" { // entry 1 went
		t.Errorf("copies: %s, %s", two, again)
	}
	p.forget("2")
	if pathExists(one) || !pathExists(two) {
		t.Error("the wrong copy went")
	}
	p.bind("3", "conv")
	same(t, "after a restart", loadPicStore(dir, "sent.json", 2).all(), []picEntry{{ID: "3", Conv: "conv", Images: []string{two}}})

	// A list that names another file does not delete it.
	out := picWrite(t, filepath.Join(d, "mine.png"), "mine")
	p.editLocked(func(l []picEntry) []picEntry { return append(l, picEntry{ID: "4", Images: []string{out}}) })
	p.forget("4")
	if !pathExists(out) {
		t.Error("a file outside the store went")
	}
	if p.add(picEntry{ID: "5"}, []string{"/none.png"}, func(*picEntry, []string) { t.Error("filled") }) {
		t.Error("an entry with no copy")
	}
}

// A sent picture and a picture of a reply show in the chat, with sizes, also in the next window of the chat and after their
// files are gone or changed.
func TestChatShowsPictures(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.home, "chat1.jsonl")
	chatWrite(t, file)
	info := chatSession(t, h, "s", "codex", file)
	up := picWrite(t, filepath.Join(ceAttachDir(), "ab-x.gif"), picGIF)
	_, _, forget := h.keepPictures(info, "look at this\n\n"+rewoundNote, []any{up, "/etc/hosts"})
	same(t, "records", len(h.chat.sentPics.all()), 1)
	shot := picWrite(t, filepath.Join(h.home, "shot.gif"), picGIF)

	now := time.Now().UTC().Format(time.RFC3339Nano)
	u := chatUser("u-0000000000000000", "look at this @"+up+" @/etc/hosts")
	u["timestamp"] = now
	chatWrite(t, file, u, Msg{"type": "assistant", "uuid": "a-0000000000000000", "timestamp": now, "message": Msg{"content": []any{Msg{"type": "text", "text": "see ![x](shot.gif) ![y](gone.gif)"}}}})

	check := func(what string) {
		t.Helper()
		l := chatDial(t, h)
		l.send(Msg{"t": "follow", "session": "s"})
		m := l.wait("chat", func(m Msg) bool { return m["t"] == "chat" && len(listOf(m["items"])) == 3 })
		items := listOf(m["items"])
		sent, pin := jstr(mapOf(items[0])["src"]), jstr(mapOf(mapOf(items[2])["pics"])["shot.gif"])
		if !strings.HasPrefix(sent, filepath.Join(h.home, ".local/share/mtty/sent/images")+"/") || !strings.HasPrefix(pin, filepath.Join(h.home, ".local/share/mtty/pins/images")+"/") {
			t.Fatalf("%s: %v", what, items)
		}
		same(t, what+": sizes", m["sizes"], map[string]any{sent: []any{10.0, 5.0}, pin: []any{10.0, 5.0}})
		same(t, what+": the bytes", l.ask(Msg{"t": "image", "src": pin}, "image")["data"], base64.StdEncoding.EncodeToString([]byte(picGIF)))
	}
	check("first")
	_ = os.Remove(up)
	picWrite(t, shot, "GIF89a\x01\x00\x01\x00")
	if goneFile([]any{up}) == "" {
		t.Error("a file that is gone goes out")
	}

	h.chat.OnSessionKilled("s")
	h.chat = NewChatManager(h) // mttyd started again
	chatSession(t, h, "s", "codex", file)
	check("a restart")
	same(t, "the record has its chat", h.chat.sentPics.all()[0].Conv, "chat1")
	kept := h.chat.sentPics.all()[0].Images[0]
	forget() // as after a write that failed
	if pathExists(kept) || len(loadPicStore(filepath.Join(h.home, ".local/share/mtty/sent"), "sent.json", sentMax).all()) != 0 {
		t.Error("a message that did not go in keeps its picture")
	}
}

func TestPicSizesOfTranscriptPictures(t *testing.T) {
	images := map[string]txImage{"i": {size: headSize(base64.StdEncoding.EncodeToString([]byte(picGIF)))}}
	m := Msg{"items": []Msg{{"kind": "image", "src": "tx:i"}, {"kind": "result", "images": []string{"tx:i", "tx:none"}}, {"kind": "user", "text": "![x](a.gif)"}}}
	addPicSizes(m, images, "/h", "/w")
	same(t, "sizes", m["sizes"], map[string][2]int{"tx:i": {10, 5}})
	m = Msg{"items": []Msg{{"kind": "user", "text": "hi"}}}
	addPicSizes(m, nil, "/h", "/w")
	same(t, "none", m["sizes"], nil)
}

// A chat that nobody looked at: its message has the id of the chat after the turn, so a resume in another window and a rewind
// show the picture.
func TestSentPictureLivesThroughAResume(t *testing.T) {
	h := chatHub(t)
	file := filepath.Join(h.home, "chat1.jsonl")
	info := chatSession(t, h, "s", "codex", "")
	up := picWrite(t, filepath.Join(ceAttachDir(), "ab-x.gif"), picGIF)
	h.keepPictures(info, "look at this", []any{up})
	h.tieSentPics(*info) // no chat yet
	same(t, "no id yet", h.chat.sentPics.all()[0].Conv, "")
	info.JSONLFile = file
	other := *info
	other.Gen++
	h.tieSentPics(other)
	same(t, "another window", h.chat.sentPics.all()[0].Conv, "")
	h.tieSentPics(*info)
	same(t, "the id", h.chat.sentPics.all()[0].Conv, "chat1")
	h.shareSentPics("chat1", "chat2")
	h.shareSentPics("chat1", "chat2")
	h.shareSentPics("chat2", "chat3") // a rewind of the rewind
	h.shareSentPics("none", "chat4")
	h.chat = NewChatManager(h)
	same(t, "after a restart", h.chat.sentPics.all()[0].Also, []string{"chat2", "chat3"})

	user := Msg{"id": "u", "kind": "user", "text": "look at this", "ts": time.Now().UnixMilli()}
	for conv, want := range map[string]int{"chat1": 2, "chat2": 2, "chat3": 2, "chat4": 1} {
		var st sentPicsState
		same(t, conv, len(st.withSentPics([]Msg{user}, h.chat.sentPics.all(), "new.codex.9", conv, "/elsewhere", func(string) { t.Error("bound again") })), want)
	}
}

func TestSentPictureGetsItsChatAtTheEndOfTheTurn(t *testing.T) {
	h, _ := hostHub(t)
	fixAgent(t, h, "p", "claude", `while read -r line; do echo '{"type":"system","subtype":"init","session_id":"0c0c0000-0000-4000-8000-000000000001","model":"m"}'; echo '{"type":"result","is_error":false}'; done`, true)
	h.keepPictures(h.sessionByName("p"), "", []any{picWrite(t, filepath.Join(ceAttachDir(), "p-x.gif"), picGIF)})
	h.pty.get("p").enqueueInput([]byte("go\n"))
	coreWait(t, "the id of the chat", func() bool { return h.chat.sentPics.all()[0].Conv == "0c0c0000-0000-4000-8000-000000000001" })
}
