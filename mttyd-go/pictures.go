package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/rand/v2"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
)

// The pictures of the chats. mttyd keeps a copy of each picture that the user sends (sent) and of each one that a reply
// names (pins), under ~/.local/share/mtty: an old chat shows them when the file is gone or is another picture by now.

const (
	sentMax   = 500
	pinsMax   = 300
	picsMax   = 1 << 30        // bytes of the copies of one store
	sentEarly = 5000           // ms: how far the clock of a transcript line can be before the send
	sentMatch = 30 * 60 * 1000 // ms: a line this long after a message is another one
	sentTail  = 12             // a shorter text must be the whole line: "ok" ends many of them
	pinFresh  = 2 * 60 * 1000  // ms: the file of an older reply can be another picture by now
	pinID     = 16             // a shorter item id can come again in another chat
	picHead   = 192 * 1024     // the size stands in the first bytes; a JPEG can have a thumbnail before it
	picSizes  = 2048
)

var (
	reReplyPic  = regexp.MustCompile(`!\[[^\]]*\]\(<?([^)>\s]+)>?[^)]*\)`)
	reFileURL   = regexp.MustCompile(`^file://(?:localhost)?/`)
	reImageMark = regexp.MustCompile(`\[Image #[0-9]+\]`)
	reMention   = regexp.MustCompile(`(^|\s)@\S+`)
)

// picEntry is a sent message with its pictures (sent.json), or a reply with its pins (pins.json).
type picEntry struct {
	ID     string            `json:"id"`
	Cwd    string            `json:"cwd,omitempty"`
	Chat   string            `json:"chat,omitempty"` // the window: name.harness.start
	Conv   string            `json:"conv,omitempty"` // the id of the chat, from its first turn on: a resume has another window
	Also   []string          `json:"also,omitempty"` // the chats that a rewind made: they have the message too
	Text   string            `json:"text,omitempty"`
	Images []string          `json:"images,omitempty"`
	At     int64             `json:"at,omitempty"`
	Pics   map[string]string `json:"pics,omitempty"` // the source in the reply -> its copy
}

// picStore is a list file and the copies that it names.
type picStore struct {
	dir, file string
	max       int
	work      sync.Mutex // one writer at a time: a copy must not go while another entry takes it
	mu        sync.Mutex // guards list. No file work runs under it, and a list never changes: a change makes a new one
	list      []picEntry
	sizes     map[string]int64 // of the copies: a copy never changes. work guards it
}

func loadPicStore(dir, file string, max int) *picStore {
	p := &picStore{dir: dir, file: filepath.Join(dir, file), max: max, sizes: map[string]int64{}}
	if b, err := os.ReadFile(p.file); err == nil {
		_ = json.Unmarshal(b, &p.list)
	}
	return p
}

func (p *picStore) all() []picEntry {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.list
}

func (e *picEntry) eachCopy(fn func(c string)) {
	for _, c := range e.Images {
		fn(c)
	}
	for _, c := range e.Pics {
		fn(c)
	}
}

func picCopies(list []picEntry) map[string]bool {
	out := map[string]bool{}
	for i := range list {
		list[i].eachCopy(func(c string) { out[c] = true })
	}
	return out
}

// newestPics cuts the oldest entries: at most n stay, with at most size bytes of copies. sizes keeps what it learned of the copies.
func newestPics(list []picEntry, n int, size int64, sizes map[string]int64) []picEntry {
	seen := map[string]bool{}
	for i := len(list) - 1; i >= 0; i-- {
		list[i].eachCopy(func(c string) {
			if seen[c] {
				return
			}
			seen[c] = true
			if _, ok := sizes[c]; !ok {
				fi, err := os.Stat(c)
				if err != nil {
					return
				}
				sizes[c] = fi.Size()
			}
			size -= sizes[c]
		})
		if len(list)-i > n || size < 0 {
			return list[i+1:]
		}
	}
	return list
}

// editLocked changes the list and its file. The copies that no entry names any more go. p.work is held.
func (p *picStore) editLocked(fn func([]picEntry) []picEntry) {
	old := p.all()
	all := fn(slices.Clone(old))
	list := newestPics(all, p.max, picsMax, p.sizes)
	p.mu.Lock()
	p.list = list
	p.mu.Unlock()
	b, err := encodeJSON(list)
	if err != nil || writeAtomicFile(p.file, b, 0o600) != nil {
		return // the file still names the old copies
	}
	named := picCopies(list)
	for c := range picCopies(slices.Concat(old, all)) { // a new entry can be over the limit itself
		if !named[c] && filepath.Dir(c) == filepath.Join(p.dir, "images") {
			delete(p.sizes, c)
			_ = os.Remove(c)
		}
	}
}

// add copies the files and adds the entry that fill made of the copies ("": no copy). With no copy there is no entry.
func (p *picStore) add(e picEntry, files []string, fill func(e *picEntry, copies []string)) bool {
	p.work.Lock()
	defer p.work.Unlock()
	copies, any := make([]string, len(files)), false
	for i, f := range files {
		if c, err := p.copy(f); err == nil {
			copies[i], any = c, true
		}
	}
	if !any {
		return false
	}
	fill(&e, copies)
	p.editLocked(func(l []picEntry) []picEntry { return append(l, e) })
	return true
}

func (p *picStore) forget(id string) {
	p.work.Lock()
	defer p.work.Unlock()
	p.editLocked(func(l []picEntry) []picEntry {
		return slices.DeleteFunc(l, func(e picEntry) bool { return e.ID == id })
	})
}

// inChat is true for a message that is known to stand in the chat conv.
func (e *picEntry) inChat(conv string) bool {
	return conv != "" && (e.Conv == conv || slices.Contains(e.Also, conv))
}

// change edits the entries that pick wants. With none it writes nothing.
func (p *picStore) change(pick func(e *picEntry) bool, edit func(e *picEntry)) {
	some := func(l []picEntry) bool { return slices.ContainsFunc(l, func(e picEntry) bool { return pick(&e) }) }
	if !some(p.all()) {
		return
	}
	p.work.Lock()
	defer p.work.Unlock()
	p.editLocked(func(l []picEntry) []picEntry {
		for i := range l {
			if pick(&l[i]) {
				edit(&l[i])
			}
		}
		return l
	})
}

// tieSentPics gives the messages of a window the id of its chat, also when nobody looks at it: a resume finds them by that.
func (h *Hub) tieSentPics(s SessionInfo) {
	key := checkpointKey(s)
	wants := func(e *picEntry) bool { return e.Conv == "" && e.Chat == key }
	if !slices.ContainsFunc(h.chat.sentPics.all(), func(e picEntry) bool { return wants(&e) }) {
		return
	}
	if files := h.chat.transcripts(s); len(files) > 0 {
		conv := convOf(files[0])
		h.chat.sentPics.change(wants, func(e *picEntry) { e.Conv = conv })
	}
}

// shareSentPics notes that the chat to begins with the messages of the chat from.
func (h *Hub) shareSentPics(from, to string) {
	h.chat.sentPics.change(func(e *picEntry) bool { return e.inChat(from) && !e.inChat(to) }, func(e *picEntry) {
		e.Also = append(slices.Clone(e.Also), to) // the old list is in use
	})
}

func convOf(transcript string) string { return strings.TrimSuffix(filepath.Base(transcript), ".jsonl") }

// bind ties a sent message to its transcript.
func (p *picStore) bind(id, conv string) {
	p.change(func(e *picEntry) bool { return e.ID == id }, func(e *picEntry) { e.Conv = conv })
}

// copy keeps a picture under the hash of its bytes: the same picture has one copy.
func (p *picStore) copy(file string) (string, error) {
	b, _, err := readPicture(file, 0)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(b)
	to := filepath.Join(p.dir, "images", hex.EncodeToString(sum[:])[:24]+strings.ToLower(filepath.Ext(file)))
	if pathExists(to) {
		return to, nil
	}
	return to, writeAtomicFile(to, b, 0o600)
}

// ---- the files

// picturePath is the file of a picture that a message of the chat in cwd names.
func picturePath(home, cwd, src string) string {
	if reFileURL.MatchString(src) {
		if u, err := url.Parse(src); err == nil {
			src = u.Path
		}
	}
	if rest, ok := strings.CutPrefix(src, "~/"); ok {
		return filepath.Join(home, rest)
	}
	if filepath.IsAbs(src) {
		return filepath.Clean(src)
	}
	if cwd == "" {
		cwd = home
	}
	return filepath.Join(cwd, src)
}

// readPicture reads a file with the name of a picture, at most ceMaxImage big. have: the change time (ms) of the copy that
// the caller has; for the same file the bytes are nil.
func readPicture(file string, have uint64) (data []byte, mtime uint64, err error) {
	if _, ok := ceImageMime(filepath.Ext(file)); !ok {
		return nil, 0, errors.New("not an image file")
	}
	f, err := os.OpenFile(file, os.O_RDONLY|syscall.O_NONBLOCK, 0) // the open of a pipe would wait
	if err != nil {
		return nil, 0, err
	}
	defer f.Close()
	fi, err := f.Stat()
	switch {
	case err != nil:
		return nil, 0, err
	case !fi.Mode().IsRegular():
		return nil, 0, errors.New("not an image file")
	case fi.Size() > ceMaxImage:
		return nil, 0, errors.New("image larger than 15 MB")
	}
	if mtime = uint64(fi.ModTime().UnixMilli()); have != 0 && have == mtime {
		return nil, mtime, nil
	}
	data, err = io.ReadAll(io.LimitReader(f, ceMaxImage+1))
	if err == nil && len(data) > ceMaxImage { // it grew
		err = errors.New("image larger than 15 MB")
	}
	return data, mtime, err
}

// ---- the pictures that the user sends

// messageWords is a message without the image marks of a terminal and the @path words.
func messageWords(text string) string {
	text = strings.ReplaceAll(text, rewoundNote, "")
	text = reMention.ReplaceAllString(reImageMark.ReplaceAllString(text, " "), " ")
	return strings.Join(strings.Fields(text), " ")
}

// goneFile is the error for a message with an attached file that the sweep took, or "".
func goneFile(files any) string {
	for _, f := range listOf(files) {
		if p := jstr(f); strings.HasPrefix(p, ceAttachDir()+"/") && !pathExists(p) {
			return "The attached file " + filepath.Base(p) + " is gone. Attach it again."
		}
	}
	return ""
}

// sentPic is a picture that goes to an agent: the file that the user attached, and the copy that stays.
type sentPic struct{ file, copy string }

// keepPictures copies and records the pictures of a message to a chat-only agent. rest: the other files. Call it before the
// write: the transcript can have the line at once. forget takes the record back when the message did not go in.
func (h *Hub) keepPictures(s *SessionInfo, text string, files any) (pics []sentPic, rest []any, forget func()) {
	all := listOf(files)
	forget = func() {}
	if !s.Headless || s.Window == "shell" || len(all) == 0 {
		return nil, all, forget
	}
	paths := make([]string, len(all))
	for i, f := range all {
		paths[i] = picturePath(h.home, s.Path, jstr(f))
	}
	at := time.Now().UnixMilli()
	e := picEntry{ID: fmt.Sprintf("%d-%06x", at, rand.IntN(1<<24)), Cwd: s.Path, Chat: checkpointKey(*s), Text: messageWords(text), At: at}
	if !h.chat.sentPics.add(e, paths, func(e *picEntry, copies []string) {
		for i, c := range copies {
			if c == "" { // no picture, or one that does not read
				rest = append(rest, all[i])
				continue
			}
			pics = append(pics, sentPic{jstr(all[i]), c})
			e.Images = append(e.Images, c)
		}
	}) {
		return nil, all, forget
	}
	return pics, rest, func() { h.chat.sentPics.forget(e.ID) }
}

// sentPicsState is what one read of a chat knows of the sent pictures. A reset starts a new one.
type sentPicsState struct {
	used      map[string]bool
	prevImage bool
}

// withSentPics puts the pictures of the sent messages before their user items. A message whose picture the agent stored has
// one there already. key: the window (checkpointKey), conv: the transcript.
func (s *sentPicsState) withSentPics(items []Msg, sent []picEntry, key, conv, cwd string, bind func(id string)) []Msg {
	window := key[:strings.LastIndexByte(key, '.')+1]
	open := slices.DeleteFunc(slices.Clone(sent), func(r picEntry) bool {
		switch {
		case s.used[r.ID]:
			return true
		case r.Conv != "":
			return !r.inChat(conv)
		case r.Chat == key:
			return false
		}
		// The window started again before the first match (or the record is of the Rust mttyd): only words can tell the chat.
		return r.Text == "" || r.Cwd != cwd || !strings.HasPrefix(r.Chat, window)
	})
	if s.used == nil {
		s.used = map[string]bool{}
	}
	find := func(ts any, ok func(r picEntry) bool) *picEntry {
		at, dated := ts.(int64)
		i := slices.IndexFunc(open, func(r picEntry) bool {
			return !s.used[r.ID] && ok(r) && (dated && at >= r.At-sentEarly && at <= r.At+sentMatch || !dated && r.Text != "" && (r.Conv != "" || r.Chat == key))
		})
		if i < 0 {
			return nil
		}
		s.used[open[i].ID] = true
		if open[i].Conv == "" && conv != "" {
			bind(open[i].ID)
		}
		return &open[i]
	}
	out := make([]Msg, 0, len(items))
	for n, it := range items {
		switch it["kind"] {
		case "image": // the agent stored the picture of a message with no words
			find(it["ts"], func(r picEntry) bool { return r.Text == "" })
			s.prevImage = true
			out = append(out, it)
			continue
		case "user":
			words := messageWords(jstr(it["text"]))
			r := find(it["ts"], func(r picEntry) bool {
				return words == r.Text || len(r.Text) >= sentTail && strings.HasSuffix(words, r.Text)
			})
			if r == nil || s.prevImage || (n+1 < len(items) && items[n+1]["kind"] == "image") {
				break
			}
			for i, src := range r.Images {
				m := Msg{"id": jstr(it["id"]) + ".sent" + itoa(i), "kind": "image", "src": src}
				if ts, ok := it["ts"]; ok {
					m["ts"] = ts
				}
				out = append(out, m)
			}
		}
		s.prevImage = false
		out = append(out, it)
	}
	return out
}

// ---- the pictures of the replies

// pin gives a reply the copies of the pictures that it names (`pics`). The first copies stay.
func (p *picStore) pin(it Msg, home, cwd string) {
	id, text := jstr(it["id"]), jstr(it["text"])
	if it["kind"] != "text" || len(id) < pinID || !strings.Contains(text, "![") {
		return
	}
	had := func() bool {
		l := p.all()
		i := slices.IndexFunc(l, func(e picEntry) bool { return e.ID == id })
		if i >= 0 {
			it["pics"] = l[i].Pics
		}
		return i >= 0
	}
	if ts, ok := it["ts"].(int64); had() || ok && time.Now().UnixMilli()-ts > pinFresh {
		return
	}
	var srcs, files []string
	for _, m := range reReplyPic.FindAllStringSubmatch(text, -1) {
		if !slices.Contains(srcs, m[1]) {
			srcs, files = append(srcs, m[1]), append(files, picturePath(home, cwd, m[1]))
		}
	}
	if p.add(picEntry{ID: id}, files, func(e *picEntry, copies []string) {
		e.Pics = map[string]string{}
		for i, c := range copies {
			if c != "" {
				e.Pics[srcs[i]] = c
			}
		}
	}) {
		had()
	}
}

// withPictures adds the pictures to the new items of a chat. It reads and copies files: call it with st.sendMu, not st.mu.
func (cm *ChatManager) withPictures(st *sessionTail, items []Msg, reset bool) []Msg {
	if reset {
		st.sentPics = sentPicsState{}
	}
	for _, it := range items {
		cm.pins.pin(it, cm.h.home, st.cwd)
	}
	conv := ""
	if len(st.files) > 0 { // only sync sets it, under sendMu
		conv = convOf(st.files[0].path)
	}
	return st.sentPics.withSentPics(items, cm.sentPics.all(), st.key, conv, st.cwd, func(id string) { cm.sentPics.bind(id, conv) })
}

// ---- the sizes

// addPicSizes adds `sizes` ({ src: [width, height] }) to a chat message: the app draws each loading box in the shape of its
// picture, so the list does not jump. A picture with no readable header is left out.
func addPicSizes(m Msg, images map[string]txImage, home, cwd string) {
	items, _ := m["items"].([]Msg)
	sizes := map[string][2]int{}
	add := func(src string) {
		if _, ok := sizes[src]; ok || src == "" {
			return
		}
		size := [2]int{}
		if id, ok := strings.CutPrefix(src, "tx:"); ok {
			size = images[id].size
		} else {
			size = fileSizeOf(picturePath(home, cwd, src))
		}
		if size[0] > 0 {
			sizes[src] = size
		}
	}
	for _, it := range items {
		switch it["kind"] {
		case "image":
			add(jstr(it["src"]))
		case "result":
			srcs, _ := it["images"].([]string)
			for _, src := range srcs {
				add(src)
			}
		case "text":
			text, _ := it["text"].(string)
			if !strings.Contains(text, "![") {
				continue
			}
			pics, _ := it["pics"].(map[string]string)
			for _, x := range reReplyPic.FindAllStringSubmatch(text, -1) {
				if c := pics[x[1]]; c != "" {
					add(c)
				} else {
					add(x[1])
				}
			}
		}
	}
	if len(sizes) > 0 {
		m["sizes"] = sizes
	}
}

// headSize is the size of a picture from the start of its base64 text.
func headSize(data string) [2]int {
	b, _ := base64.StdEncoding.DecodeString(data[:min(len(data), picHead)]) // 4 characters hold 3 bytes: the cut decodes
	return pictureSize(b)
}

type keptSize struct {
	mtime time.Time
	bytes int64
	size  [2]int
}

var (
	picSizeMu sync.Mutex
	picSizeOf = map[string]keptSize{}
)

// fileSizeOf reads the size of a picture file once for each change of it.
func fileSizeOf(file string) [2]int {
	fi, err := os.Stat(file)
	if err != nil || !fi.Mode().IsRegular() {
		return [2]int{}
	}
	picSizeMu.Lock()
	k, had := picSizeOf[file]
	picSizeMu.Unlock()
	if had && k.mtime.Equal(fi.ModTime()) && k.bytes == fi.Size() {
		return k.size
	}
	b, err := readRange(file, 0, min(fi.Size(), picHead))
	if err != nil {
		return [2]int{}
	}
	k = keptSize{fi.ModTime(), fi.Size(), pictureSize(b)}
	picSizeMu.Lock()
	defer picSizeMu.Unlock()
	if len(picSizeOf) >= picSizes {
		clear(picSizeOf)
	}
	picSizeOf[file] = k
	return k.size
}

// pictureSize is the width and the height of a PNG, GIF, BMP, WebP or JPEG from its first bytes, or zeros.
func pictureSize(b []byte) (size [2]int) {
	at := func(i, n int) []byte { // zeros after the end
		out := make([]byte, n)
		if i < len(b) {
			copy(out, b[i:])
		}
		return out
	}
	le, be := binary.LittleEndian, binary.BigEndian
	le24 := func(i int) int { return int(le.Uint32(at(i, 4)) & 0xffffff) }
	w, h := 0, 0
	switch {
	case bytes.HasPrefix(b, []byte("\x89PNG")):
		w, h = int(be.Uint32(at(16, 4))), int(be.Uint32(at(20, 4)))
	case bytes.HasPrefix(b, []byte("GIF8")):
		w, h = int(le.Uint16(at(6, 2))), int(le.Uint16(at(8, 2)))
	case bytes.HasPrefix(b, []byte("BM")):
		w, h = int(int32(le.Uint32(at(18, 4)))), int(int32(le.Uint32(at(22, 4))))
		h = max(h, -h) // negative: the rows go from the top
	case bytes.HasPrefix(b, []byte("RIFF")) && len(b) >= 30 && string(b[8:12]) == "WEBP":
		switch string(b[12:16]) {
		case "VP8X":
			w, h = le24(24)+1, le24(27)+1
		case "VP8L":
			v := int(le.Uint32(at(21, 4)))
			w, h = v&0x3fff+1, v>>14&0x3fff+1
		default:
			w, h = int(le.Uint16(at(26, 2)))&0x3fff, int(le.Uint16(at(28, 2)))&0x3fff
		}
	case bytes.HasPrefix(b, []byte{0xff, 0xd8}):
		for i := 2; i+1 < len(b) && b[i] == 0xff; {
			switch kind := b[i+1]; {
			case kind == 0xff: // a fill byte
				i++
				continue
			case kind >= 0xc0 && kind <= 0xcf && kind != 0xc4 && kind != 0xc8 && kind != 0xcc:
				h, w = int(be.Uint16(at(i+5, 2))), int(be.Uint16(at(i+7, 2)))
			default:
				i += 2 + int(be.Uint16(at(i+2, 2)))
				continue
			}
			break
		}
	}
	if w <= 0 || h <= 0 {
		return size
	}
	return [2]int{w, h}
}
