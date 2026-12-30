package main

import (
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

var picB64 = base64.StdEncoding.EncodeToString([]byte(picGIF))

// lineAgent runs a program that notes its input, and gives the content of the messages that it got.
func lineAgent(t *testing.T, h *Hub, name, window string) func() []any {
	t.Helper()
	in := filepath.Join(h.home, name+".in")
	fixAgent(t, h, name, window, `while read -r l; do printf "%s\n" "$l" >> `+in+`; echo '{"type":"result","result":"ok"}'; done`, true)
	return func() (out []any) {
		b, _ := os.ReadFile(in)
		for _, l := range strings.Split(strings.TrimSpace(string(b)), "\n") {
			var e map[string]any
			if json.Unmarshal([]byte(l), &e) == nil && e["type"] != "control_request" {
				out = append(out, mapOf(e["message"])["content"])
			}
		}
		return out
	}
}

func image(typ, key, value, mime string) map[string]any {
	return map[string]any{"type": "image", "source": map[string]any{"type": typ, key: value, "media_type": mime}}
}

func words(text string) map[string]any { return map[string]any{"type": "text", "text": text} }

func TestPicturesGoAsImageBlocks(t *testing.T) {
	h := limitHub(t)
	queueLoop(t, h)
	up := picWrite(t, filepath.Join(ceAttachDir(), "ab-x.gif"), picGIF)
	big := picWrite(t, filepath.Join(ceAttachDir(), "ab-big.png"), strings.Repeat("x", picInline))
	files := []any{up, "/etc/hosts", big}
	for _, window := range []string{"claude", "pi", "codex", "antigravity"} {
		got := lineAgent(t, h, window, window)
		send := func(text string, files []any) {
			t.Helper()
			n := len(got())
			same(t, "send", h.sendMessage(window, Msg{"text": text, "files": files}), "")
			coreWait(t, "the line", func() bool { return len(got()) > n })
		}
		send("look\u2028at this", files)
		pic := h.chat.sentPics.all()
		copies := pic[len(pic)-1].Images
		want := []any{image("path", "path", copies[0], "image/gif"), image("path", "path", copies[1], "image/png"), words("look\u2028at this @/etc/hosts")}
		if window == "claude" { // the big one does not fit beside the first
			want = []any{image("base64", "data", picB64, "image/gif"), words("look\u2028at this @/etc/hosts @" + big)}
		}
		same(t, window, got()[0], any(want))
		send("", files[:1])
		same(t, window+": no words", len(listOf(got()[1])), 1)
		send("only words", nil)
		same(t, window+": no picture", got()[2], any("only words"))
		// The queue and the resend after a limit go the same way.
		item := Msg{"id": "q1", "text": "later", "files": files[:1]}
		h.queue.change(window, func([]Msg) []Msg { return []Msg{item} })
		h.queue.kick()
		coreWait(t, "the queued one", func() bool { return len(got()) == 4 })
		same(t, window+": queued", mapOf(listOf(got()[3])[0])["type"], "image")
	}
	raw := readText(t, filepath.Join(h.home, "claude.in"))
	if strings.Contains(raw, "\u2028") || !strings.Contains(raw, `\u2028`) {
		t.Error("U+2028 ends a line for a reader")
	}
}

func TestFirstMessageHasItsPicture(t *testing.T) {
	h := limitHub(t)
	in := filepath.Join(h.home, "in")
	writeFile(t, filepath.Join(h.home, ".local/bin/claude"), "#!/bin/sh\nread -r l; echo \"$l\" > "+in+"\nexec sleep 60\n", 0o755)
	up := picWrite(t, filepath.Join(ceAttachDir(), "ab-x.gif"), picGIF)
	if _, err := h.newSession(Msg{"harness": "claude", "headless": true, "text": "look", "files": []any{"/none/mtty-attach/x", up}}); err != nil {
		t.Fatal(err)
	}
	coreWait(t, "the message", func() bool { b, _ := os.ReadFile(in); return strings.HasSuffix(string(b), "\n") })
	if b := readText(t, in); !strings.Contains(b, picB64) || strings.Contains(b, "ab-x.gif") {
		t.Errorf("the first message: %s", b)
	}
	if _, err := h.newSession(Msg{"harness": "claude", "headless": true, "text": "x", "files": []any{filepath.Join(ceAttachDir(), "gone.gif")}}); err == nil {
		t.Error("a file that is gone goes out")
	}
}

func TestACPPromptOfPictures(t *testing.T) {
	pic := picWrite(t, filepath.Join(t.TempDir(), "a.gif"), picGIF)
	content := []any{image("path", "path", pic, "image/gif"), words("look @" + pic)}
	types := func(caps map[string]any) (out string) {
		for _, x := range acpPromptOf(content, caps) {
			out += jstr(mapOf(x)["type"]) + ":" + jstr(mapOf(x)["mimeType"]) + " "
		}
		return out
	}
	// The word is one that the user typed: only the block is the picture.
	same(t, "it takes images", types(map[string]any{"image": true, "embeddedContext": true}), "image:image/gif text: resource_link:image/gif ")
	same(t, "it takes none", types(nil), "resource_link:image/gif text: resource_link:image/gif ")
	_ = os.Remove(pic)
	same(t, "a file that is gone", types(map[string]any{"image": true}), "resource_link:image/gif text: ")
}

func TestPiGetsThePicture(t *testing.T) {
	r, _ := piTestBridge(t, nil)
	r.one("init", ofSubtype("init"))
	pic := picWrite(t, filepath.Join(t.TempDir(), "a.gif"), picGIF)
	r.send(Msg{"type": "user", "message": Msg{"role": "user", "content": []any{image("path", "path", pic, "image/gif"), words("look")}}})
	r.one("the picture", func(m map[string]any) bool {
		return mapOf(mapOf(m["event"])["delta"])["text"] == "image/gif "+picB64
	})
	r.result()
}

// The chat shows a sent picture once, whatever the agent keeps of it.
func TestAChatShowsASentPictureOnce(t *testing.T) {
	h := chatHub(t)
	up := picWrite(t, filepath.Join(ceAttachDir(), "ab-x.gif"), picGIF)
	r, dir := acpTestBridge(t, nil)
	r.one("init", ofSubtype("init"))
	for _, window := range []string{"claude", "pi", "grok"} {
		for _, text := range []string{"look at this", ""} {
			name := window + itoa(len(text))
			file := filepath.Join(h.home, name+".jsonl")
			info := &SessionInfo{Name: name, Path: h.home, Window: window, Headless: true, Gen: 1}
			line, _ := h.agentInput(info, text, []any{up})
			var m map[string]any
			if err := json.Unmarshal(line, &m); err != nil {
				t.Fatal(err)
			}
			now := time.Now().UTC().Format(time.RFC3339Nano)
			content := mapOf(m["message"])["content"]
			switch window {
			case "claude":
				chatWrite(t, file, Msg{"type": "user", "uuid": "u1", "timestamp": now, "message": m["message"]})
			case "pi":
				blocks := []any{words(text)}
				for _, x := range extractImages(content) {
					blocks = append(blocks, x)
				}
				chatWrite(t, file, Msg{"type": "message", "id": "u1", "timestamp": now, "message": Msg{"role": "user", "content": blocks}})
			case "grok": // the bridge writes the transcript
				r.send(m)
				r.result()
				file = filepath.Join(dir, "s1.jsonl")
			}
			st := &sessionTail{key: checkpointKey(*info), cwd: h.home, files: []*tailFile{{path: file}}}
			items, _ := readNewChatItems(st)
			pics, said := 0, ""
			for _, it := range h.chat.withPictures(st, items, true) {
				switch it["kind"] {
				case "image":
					pics++
				case "user":
					said += jstr(it["text"])
				}
			}
			if window == "grok" && text == "" { // the same transcript has the first one too: its picture was in the read before
				pics--
				said = strings.TrimPrefix(said, "look at this")
			}
			same(t, name, []any{pics, said}, []any{1, text})
		}
	}
}
