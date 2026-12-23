//! The transcript of the bridge: lines, notes, flushes of the reply and the thinking.

use super::*;

impl B {
    // ---- the transcript ------------------------------------------------------------------------------------------------

    /// Each line carries the folder: the History list of mttyd reads it (chatHead).
    pub(super) fn line(&self, ty: &str, message: Value) -> Value {
        json!({ "timestamp": iso_now(), "isSidechain": false, "type": ty, "uuid": uuid4(), "cwd": self.cwd.to_string_lossy(), "message": message })
    }

    pub(super) fn append(&self, v: &Value) {
        use std::io::Write;
        if let Some(p) = self.st(|s| s.transcript.clone()) {
            // One write for the whole line: `writeln!` of a Value writes each piece of the JSON by itself.
            let r = std::fs::OpenOptions::new().append(true).create(true).open(&p).and_then(|mut f| f.write_all(format!("{v}\n").as_bytes()));
            if let Err(e) = r { (self.err)(&format!("transcript {}: {e}\n", p.display())); }
        }
    }

    pub(super) fn note(&self, ty: &str, message: Value) {
        let l = self.line(ty, message);
        self.append(&l);
    }

    /// A note of the chat that the bridge writes even when the agent has its own store.
    pub(super) fn say(&self, user: &str, text: &str) {
        self.note("user", json!({ "role": "user", "content": user }));
        self.note("assistant", json!({ "role": "assistant", "content": [{ "type": "text", "text": text }] }));
    }

    /// The transcript line of the chat itself: nothing when the agent has its own store (notes only).
    pub(super) fn log(&self, ty: &str, message: Value) {
        if !self.notes_only { self.note(ty, message); }
    }

    pub(super) fn assistant(&self, content: Value) {
        self.log("assistant", json!({ "role": "assistant", "content": content }));
    }

    /// The live text ends: the transcript has it.
    pub(super) fn end_live(&self) {
        self.out(json!({ "type": "assistant", "message": { "role": "assistant", "content": [] } }));
    }

    pub(super) fn flush(&self) {
        let (thought, text) = self.st(|s| (s.thought.clone(), s.text.clone()));
        if !thought.trim().is_empty() { self.assistant(json!([{ "type": "thinking", "thinking": thought.trim() }])); }
        if !text.trim().is_empty() { self.assistant(json!([{ "type": "text", "text": text }])); }
        if !thought.is_empty() || !text.is_empty() { self.end_live(); }
        self.st(|s| { s.thought.clear(); s.text.clear(); s.live_block = false; });
    }

    pub(super) fn flush_thought(&self) {
        let t = self.st(|s| std::mem::take(&mut s.thought));
        if !t.trim().is_empty() { self.assistant(json!([{ "type": "thinking", "thinking": t.trim() }])); }
    }
}
