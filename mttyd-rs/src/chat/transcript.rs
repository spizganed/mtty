//! Follows a chat file (a transcript) that an agent appends to: reads the new lines and parses them into chat items.
//! It keeps the file, how far it read and the part line at the end. Port of transcript.js.

use serde_json::Value;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

/// A new window of a big chat shows the end of it: it reads the last 3 MB first.
pub const TAIL_BYTES: u64 = 3 * 1024 * 1024;
/// The most that the first read of a big chat takes from its end (pictures make a chat big with few messages).
pub const TAIL_MAX_BYTES: u64 = 48 * 1024 * 1024;

/// The file that a tail follows. `Unset`: none chosen yet (a new key). `None`: the window has none.
#[derive(Clone, Debug, PartialEq)]
pub enum Followed {
    Unset,
    None,
    File(PathBuf),
}

pub struct Tail {
    pub file: Followed,
    offset: u64,
    rest: Vec<u8>,
    tail_bytes: u64,
    max_bytes: u64,
}

impl Default for Tail {
    fn default() -> Self {
        Self::new(TAIL_BYTES, TAIL_MAX_BYTES)
    }
}

fn read_range(file: &Path, from: u64, to: u64) -> Vec<u8> {
    let Ok(mut f) = std::fs::File::open(file) else { return vec![] };
    let mut buf = vec![0u8; (to - from) as usize];
    if f.seek(SeekFrom::Start(from)).is_err() {
        return vec![];
    }
    let mut got = 0;
    while got < buf.len() {
        match f.read(&mut buf[got..]) {
            Ok(0) | Err(_) => break,
            Ok(n) => got += n,
        }
    }
    buf.truncate(got);
    buf
}

/// Splits bytes at "\n"; the last part (maybe empty) is the open line.
fn split_lines(b: &[u8]) -> (Vec<String>, Vec<u8>) {
    let mut parts: Vec<&[u8]> = b.split(|c| *c == b'\n').collect();
    let last = parts.pop().unwrap_or(&[]).to_vec();
    (parts.into_iter().map(|p| String::from_utf8_lossy(p).into_owned()).collect(), last)
}

impl Tail {
    pub fn new(tail_bytes: u64, max_bytes: u64) -> Self {
        Tail { file: Followed::Unset, offset: 0, rest: vec![], tail_bytes, max_bytes }
    }

    /// Follow another file from its start.
    pub fn switch_to(&mut self, f: Followed) {
        self.file = f;
        self.offset = 0;
        self.rest.clear();
    }

    /// Reads the bytes after the offset and returns the items of the whole lines. A part line waits for the next read.
    /// With `tail`, the first read of a file bigger than the tail size starts near its end and drops the part line at the
    /// cut. It reads twice as far back each time until it has `want` items, the whole file or the byte limit. A chat with
    /// pictures holds few messages in 3 MB: the bubble showed only the last few.
    pub fn read(&mut self, parse: &mut dyn FnMut(&str) -> Vec<Value>, tail: bool, want: usize) -> Vec<Value> {
        let Followed::File(file) = &self.file else { return vec![] };
        let file = file.clone();
        let Ok(meta) = std::fs::metadata(&file) else { return vec![] };
        let size = meta.len();
        if size < self.offset {
            self.offset = 0;
            self.rest.clear();
        }
        if size == self.offset {
            return vec![];
        }
        if !(tail && self.offset == 0 && size > self.tail_bytes) {
            let mut all = std::mem::take(&mut self.rest);
            all.extend(read_range(&file, self.offset, size));
            self.offset = size;
            let (lines, rest) = split_lines(&all);
            self.rest = rest;
            return lines.iter().flat_map(|l| parse(l)).collect();
        }
        let mut bytes = self.tail_bytes;
        loop {
            let from = size.saturating_sub(bytes);
            let (mut lines, last) = split_lines(&read_range(&file, from, size));
            if from > 0 && !lines.is_empty() {
                lines.remove(0); // the part line at the cut
            }
            let items: Vec<Value> = lines.iter().flat_map(|l| parse(l)).collect();
            if items.len() >= want || from == 0 || bytes >= self.max_bytes {
                self.offset = size;
                self.rest = last;
                return items;
            }
            bytes *= 2;
        }
    }
}

/// Puts `notes` into `items` by time: each note goes before the first item that is newer. An item with no time keeps its
/// place; the notes that are newer than every item go at the end. Both lists are in time order.
pub fn merge_by_time(items: Vec<Value>, notes: &[Value]) -> Vec<Value> {
    if notes.is_empty() {
        return items;
    }
    let ts = |v: &Value| v.get("ts").and_then(Value::as_f64);
    let mut out = Vec::with_capacity(items.len() + notes.len());
    let mut n = 0;
    for it in items {
        if let Some(t) = ts(&it) {
            while n < notes.len() && ts(&notes[n]).unwrap_or(f64::INFINITY) < t {
                out.push(notes[n].clone());
                n += 1;
            }
        }
        out.push(it);
    }
    out.extend(notes[n..].iter().cloned());
    out
}

/// The error of a Claude Code run that never ran a turn (a `claude -p` that failed to sign in), from the text of its chat
/// file. Claude Code writes such an error as an assistant line of the model "<synthetic>" with `isApiErrorMessage`. A real
/// reply (any other model) means the chat ran: None. None too for a file with no error.
pub fn run_failure(text: &str) -> Option<String> {
    let mut error: Option<String> = None;
    for line in text.split('\n') {
        if !line.contains("\"assistant\"") {
            continue;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { continue };
        if e.get("type").and_then(Value::as_str) != Some("assistant") {
            continue;
        }
        if e.pointer("/message/model").and_then(Value::as_str) != Some("<synthetic>") {
            return None;
        }
        if super::headless::truthy(e.get("isApiErrorMessage")) && error.is_none() {
            let c = e.pointer("/message/content");
            let t = match c {
                Some(Value::Array(a)) => a.iter().filter(|x| x.get("type").and_then(Value::as_str) == Some("text")).filter_map(|x| x.get("text").and_then(Value::as_str)).collect::<Vec<_>>().join("\n"),
                Some(Value::String(s)) => s.clone(),
                _ => String::new(),
            };
            let t = t.trim().to_string();
            error = Some(if t.is_empty() { e.get("error").and_then(Value::as_str).unwrap_or("Failed").to_string() } else { t });
        }
    }
    error
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::io::Write;

    fn parse(l: &str) -> Vec<Value> {
        if l.trim().is_empty() { vec![] } else { vec![json!(l)] }
    }
    fn dir() -> PathBuf {
        let d = std::env::temp_dir().join(format!("tail-test-{}-{}", std::process::id(), rand::random::<u32>()));
        std::fs::create_dir_all(&d).unwrap();
        d
    }
    fn append(f: &Path, s: &str) {
        std::fs::OpenOptions::new().append(true).open(f).unwrap().write_all(s.as_bytes()).unwrap();
    }

    #[test]
    fn read_keeps_a_part_line_for_the_next_read() {
        let d = dir();
        let f = d.join("chat.jsonl");
        std::fs::write(&f, "a\nb\npart").unwrap();
        let mut t = Tail::default();
        t.switch_to(Followed::File(f.clone()));
        assert_eq!(t.read(&mut parse, false, 0), vec![json!("a"), json!("b")]);
        assert!(t.read(&mut parse, false, 0).is_empty());
        append(&f, "ial\nc\n");
        assert_eq!(t.read(&mut parse, false, 0), vec![json!("partial"), json!("c")]);
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn a_smaller_file_is_read_again() {
        let d = dir();
        let f = d.join("chat.jsonl");
        std::fs::write(&f, "one\ntwo\nthree\n").unwrap();
        let mut t = Tail::default();
        t.switch_to(Followed::File(f.clone()));
        t.read(&mut parse, false, 0);
        std::fs::write(&f, "x\n").unwrap();
        assert_eq!(t.read(&mut parse, false, 0), vec![json!("x")]);
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn tail_reads_near_the_end_and_further_back_when_needed() {
        let d = dir();
        let f = d.join("chat.jsonl");
        std::fs::write(&f, "aaaaaaaaaa\nbbbbbbbbbb\ncccccccccc\ndddddddddd\n").unwrap();
        let mut t = Tail::new(20, 20);
        t.switch_to(Followed::File(f.clone()));
        assert_eq!(t.read(&mut parse, true, 0), vec![json!("dddddddddd")]);
        let mut t = Tail::new(20, 20);
        t.switch_to(Followed::File(f.clone()));
        assert_eq!(t.read(&mut parse, false, 0).len(), 4);
        let mut t = Tail::new(20, 1000);
        t.switch_to(Followed::File(f.clone()));
        assert_eq!(t.read(&mut parse, true, 3), vec![json!("bbbbbbbbbb"), json!("cccccccccc"), json!("dddddddddd")]);
        append(&f, "e\n");
        assert_eq!(t.read(&mut parse, false, 0), vec![json!("e")]);
        std::fs::write(&f, "aaaaaaaaaa\nbbbbbbbbbb\ncccccccccc\ndddddddddd\n").unwrap();
        let mut t = Tail::new(20, 20);
        t.switch_to(Followed::File(f.clone()));
        assert_eq!(t.read(&mut parse, true, 400), vec![json!("dddddddddd")]);
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn a_missing_file_gives_nothing() {
        let d = dir();
        let mut t = Tail::default();
        t.switch_to(Followed::File(d.join("none.jsonl")));
        assert!(t.read(&mut parse, false, 0).is_empty());
        let f = d.join("chat.jsonl");
        std::fs::write(&f, "k\n").unwrap();
        t.switch_to(Followed::File(f));
        assert_eq!(t.read(&mut parse, false, 0), vec![json!("k")]);
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn merge_by_time_puts_notes_between_items() {
        let items = vec![json!({ "id": "a", "ts": 1 }), json!({ "id": "b", "ts": 5 }), json!({ "id": "c" }), json!({ "id": "d", "ts": 9 })];
        let notes = vec![json!({ "id": "n1", "ts": 3 }), json!({ "id": "n2", "ts": 4 }), json!({ "id": "n3", "ts": 12 })];
        let ids = |v: Vec<Value>| v.iter().map(|i| i["id"].as_str().unwrap().to_string()).collect::<Vec<_>>();
        assert_eq!(ids(merge_by_time(items.clone(), &notes)), vec!["a", "n1", "n2", "b", "c", "d", "n3"]);
        assert_eq!(merge_by_time(items.clone(), &[]), items);
        assert_eq!(ids(merge_by_time(vec![], &notes)), vec!["n1", "n2", "n3"]);
    }

    #[test]
    fn run_failure_finds_a_synthetic_error() {
        let user = json!({ "type": "user", "message": { "role": "user", "content": "Say hi" } }).to_string();
        let err = json!({ "type": "assistant", "error": "authentication_failed", "isApiErrorMessage": true, "message": { "model": "<synthetic>", "content": [{ "type": "text", "text": "Invalid API key · Fix external API key" }] } }).to_string();
        let real = json!({ "type": "assistant", "message": { "model": "claude-haiku-5-5", "content": [{ "type": "text", "text": "Hi" }] } }).to_string();
        assert_eq!(run_failure(&[user.clone(), err.clone(), String::new()].join("\n")).as_deref(), Some("Invalid API key · Fix external API key"));
        assert_eq!(run_failure(&[user.clone(), err, user.clone(), real.clone()].join("\n")), None);
        assert_eq!(run_failure(&[user.clone(), real].join("\n")), None);
        assert_eq!(run_failure(&user), None);
    }
}
