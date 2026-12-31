package main

import (
	"path/filepath"
	"testing"
)

func TestPlanToolIsOneCardInATurn(t *testing.T) {
	call := func(uuid, id, status string) Msg {
		return Msg{"type": "assistant", "uuid": uuid, "message": Msg{"content": []any{Msg{"type": "tool_use", "id": id, "name": "mcp__mtty__plan",
			"input": Msg{"steps": []any{Msg{"content": "Build", "status": status}}}}}}}
	}
	file := filepath.Join(t.TempDir(), "c.jsonl")
	chatWrite(t, file, call("a1", "t1", "in_progress"), call("a2", "t2", "completed"),
		Msg{"type": "user", "uuid": "u1", "message": Msg{"content": "next"}}, call("a3", "t3", "pending"))
	st := &sessionTail{}
	st.setFiles([]string{file})
	readNewChatItems(st)
	var ids []string
	for _, it := range st.items {
		ids = append(ids, jstr(it["name"])+jstr(it["id"]))
	}
	same(t, "cards", ids, []string{"TodoWritet1", "TodoWritet1", "u1", "TodoWritet3"})
	same(t, "the steps", mapOf(st.items[1]["input"])["todos"], []any{map[string]any{"content": "Build", "status": "completed"}})
	same(t, "who gets it", []bool{wantsPlan("claude_second"), wantsPlan("pimono"), wantsPlan("antigravity"), wantsPlan("codex"), wantsPlan("")}, []bool{true, true, false, false, false})
}

func TestPicturePathOfAFileURL(t *testing.T) {
	same(t, "file", []string{picturePath("/h", "/c", "file:///a/b%20c.png"), picturePath("/h", "/c", "x.png"), picturePath("/h", "/c", "/a%20b.png")}, []string{"/a/b c.png", "/c/x.png", "/a%20b.png"})
}
