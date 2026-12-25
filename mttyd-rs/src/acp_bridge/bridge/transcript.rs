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
        let line = format!("{v}\n");
        let err = self.st(|s| {
            let Some(p) = s.transcript.as_ref() else { return None };
            let need_open = s.transcript_file.as_ref().is_none_or(|(opened, _)| opened != p);
            if need_open {
                match std::fs::OpenOptions::new().append(true).create(true).open(p) {
                    Ok(f) => s.transcript_file = Some((p.clone(), f)),
                    Err(e) => return Some(format!("transcript {}: {e}\n", p.display())),
                }
            }
            if let Some((_, f)) = s.transcript_file.as_mut() {
                if let Err(e) = f.write_all(line.as_bytes()) {
                    let msg = format!("transcript {}: {e}\n", p.display());
                    s.transcript_file = None;
                    return Some(msg);
                }
            }
            None
        });
        if let Some(msg) = err {
            (self.err)(&msg);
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
