package main

import "testing"

func TestReplyEffortFromTranscript(t *testing.T) {
	read := func(lines string) string {
		f := &tailFile{path: "a.jsonl"}
		f.parse([]byte(lines), 0, &txImages{})
		return f.effort
	}
	low := `{"type":"assistant","effort":"low","message":{"role":"assistant","content":[]}}` + "\n"
	same(t, "the newest reply", read(low+`{"type":"assistant","effort":"high","message":{"role":"assistant","content":[]}}`+"\n"), "high")
	same(t, "a subagent does not count", read(low+`{"type":"assistant","isSidechain":true,"effort":"max","message":{"content":[]}}`+"\n"), "low")
	same(t, "words in a message do not count", read(`{"type":"user","message":{"role":"user","content":"\"effort\":\"max\""},"x":{"effort":"max"}}`+"\n"), "")
}
