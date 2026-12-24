//! Attachments are part of the message, for every agent. mttyd keeps a copy of each sent image and a record of the
//! message. The chat layer then adds the image items before the matching user item for every agent: the picture shows
//! whether the agent's own store keeps it or not. Port of attachments.js.

use crate::util::{now_ms, write_atomic};
use regex::Regex;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::LazyLock;

pub fn image_mime(ext: &str) -> Option<&'static str> {
    Some(match ext.to_ascii_lowercase().as_str() {
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "bmp" => "image/bmp",
        _ => return None,
    })
}

const MAX_RECORDS: usize = 500;
/// A user item matches a record that is at most this old. A queued message gets its record when it goes in, not when it was typed.
/// A shorter text matches only the whole message: "ok" ends many of them.
const TAIL_MIN: usize = 12;
const MATCH_MS: i64 = 30 * 60 * 1000;

/// The words of a user message, without image marks of a terminal ("[Image #1]") and @path mentions.
pub fn plain_text(text: &str) -> String {
    static IMG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\[Image #[0-9]+\]").unwrap());
    static AT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(^|\s)@\S+").unwrap());
    let a = IMG.replace_all(text, " ");
    // The JavaScript regex consumes the space before each mention; run it until no mention is left.
    let mut b = a.to_string();
    loop {
        let n = AT.replace_all(&b, " ").to_string();
        if n == b {
            break;
        }
        b = n;
    }
    b.split_whitespace().collect::<Vec<_>>().join(" ")
}

#[derive(Clone, Debug)]
pub struct Record {
    pub id: String,
    pub cwd: String,
    /// The chat of the send ([window_key]). A record from before this field has none and matches nothing.
    pub chat: String,
    pub text: String,
    pub images: Vec<String>,
    pub at: i64,
}

impl Record {
    fn from(v: &Value) -> Option<Record> {
        Some(Record {
            id: v.get("id")?.as_str()?.to_string(),
            cwd: v.get("cwd").and_then(Value::as_str).unwrap_or("").to_string(),
            chat: v.get("chat").and_then(Value::as_str).unwrap_or("").to_string(),
            text: v.get("text").and_then(Value::as_str).unwrap_or("").to_string(),
            images: v.get("images").and_then(Value::as_array).map(|a| a.iter().filter_map(Value::as_str).map(str::to_string).collect()).unwrap_or_default(),
            at: v.get("at").and_then(Value::as_i64).unwrap_or(0),
        })
    }
    fn to_json(&self) -> Value {
        json!({ "id": self.id, "cwd": self.cwd, "chat": self.chat, "text": self.text, "images": self.images, "at": self.at })
    }
}

/// The state of one chat stream between calls. A new one on a reset.
#[derive(Default)]
pub struct SentState {
    pub used: HashSet<String>,
    pub prev_image: bool,
}

/// The key of one chat: a window with the name and harness of a killed one is a new chat, so its start time (ms) is part of
/// it. It is the same after a restart of mttyd. The reader and the record of a sent image use the same key.
pub fn window_key(session: &str, harness: &str, created: u64) -> String {
    format!("{session}.{harness}.{created}")
}

/// The chat items with the sent images added. A record with text matches the first user item with the same words. A
/// record with no text (an image with no words) matches the first user item or image item after its time. An item that
/// has image items right before it already (the agent stored the picture) gets none.
pub fn with_sent_images(items: Vec<Value>, records: &[Record], chat: &str, st: &mut SentState) -> Vec<Value> {
    let open: Vec<&Record> = records.iter().filter(|r| !r.chat.is_empty() && r.chat == chat && !st.used.contains(&r.id)).collect();
    let kind = |v: &Value| v.get("kind").and_then(Value::as_str).unwrap_or("").to_string();
    if open.is_empty() {
        if let Some(l) = items.last() {
            st.prev_image = kind(l) == "image";
        }
        return items;
    }
    let mut out = Vec::with_capacity(items.len());
    for n in 0..items.len() {
        let it = &items[n];
        let ts = it.get("ts").and_then(Value::as_i64);
        let in_time = |r: &Record| ts.is_none_or(|t| t >= r.at - 5000 && t <= r.at + MATCH_MS);
        if kind(it) == "image" {
            // The agent stored the picture of a message with no words: that record is done.
            if let Some(own) = open.iter().find(|r| !st.used.contains(&r.id) && r.text.is_empty() && ts.is_some() && in_time(r)) {
                st.used.insert(own.id.clone());
            }
            out.push(it.clone());
            st.prev_image = true;
            continue;
        }
        let words = if kind(it) == "user" { Some(plain_text(it.get("text").and_then(Value::as_str).unwrap_or(""))) } else { None };
        // Only a user item matches: a reply of the turn that ran when the message was sent is not its place.
        let rec = words.as_ref().and_then(|w| {
            open.iter().find(|r| !st.used.contains(&r.id) && in_time(r) && if !r.text.is_empty() { !w.is_empty() && (*w == r.text || (r.text.len() >= TAIL_MIN && w.ends_with(&r.text))) } else { ts.is_some() })
        });
        if let Some(rec) = rec {
            st.used.insert(rec.id.clone());
            let next_image = items.get(n + 1).is_some_and(|x| kind(x) == "image");
            if !st.prev_image && !next_image {
                let id = it.get("id").map(|v| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string())).unwrap_or_default();
                for (i, src) in rec.images.iter().enumerate() {
                    let mut m = json!({ "id": format!("{id}.sent{i}"), "kind": "image", "src": src });
                    if let Some(t) = ts {
                        m["ts"] = json!(t);
                    }
                    out.push(m);
                }
            }
        }
        out.push(it.clone());
        st.prev_image = false;
    }
    out
}

/// The store of sent images: `dir` holds the copies and the record list.
pub struct SentStore {
    dir: PathBuf,
    list: Option<Vec<Record>>,
}

impl SentStore {
    pub fn new(dir: PathBuf) -> Self {
        SentStore { dir, list: None }
    }

    fn load(&mut self) -> &mut Vec<Record> {
        let dir = self.dir.clone();
        self.list.get_or_insert_with(|| {
            let v = crate::util::read_json(&dir.join("sent.json"));
            v.as_array().map(|a| a.iter().filter_map(Record::from).collect()).unwrap_or_default()
        })
    }

    fn save(&mut self) {
        let data = Value::Array(self.load().iter().map(Record::to_json).collect()).to_string();
        let _ = write_atomic(&self.dir.join("sent.json"), data.as_bytes());
    }

    /// The folder of the store: [SentStore::keep] runs with it outside the chat lock.
    pub fn dir(&self) -> PathBuf {
        self.dir.clone()
    }

    /// A copy of the image that stays (the upload folder is swept after 10 min). Same bytes, same copy. Returns its path.
    /// `dir`: the folder of the store ([SentStore::dir]). It reads and writes up to 15 MB: the caller holds no lock.
    pub fn keep(dir: &Path, abs: &Path) -> std::io::Result<PathBuf> {
        let ext = abs.extension().map(|e| e.to_string_lossy().to_lowercase()).unwrap_or_default();
        let bytes = std::fs::read(abs)?;
        let hash: String = Sha256::digest(&bytes).iter().map(|b| format!("{b:02x}")).collect();
        let to = dir.join("images").join(format!("{}.{ext}", &hash[..24]));
        if !to.exists() {
            std::fs::create_dir_all(dir.join("images"))?;
            write_atomic(&to, &bytes)?; // a cut file under its content hash would be used again
        }
        Ok(to)
    }

    /// Records a sent message with images. The oldest records and the images that no record names go. Returns the id of
    /// the record (None: no images, no record).
    pub fn record(&mut self, cwd: &str, chat: &str, text: &str, images: Vec<String>) -> Option<String> {
        if images.is_empty() {
            return None;
        }
        let now = now_ms() as i64;
        let id = format!("{now}-{:06x}", rand::random::<u32>() & 0xffffff);
        let rec = Record { id: id.clone(), cwd: cwd.to_string(), chat: chat.to_string(), text: plain_text(text), images, at: now };
        let all = self.load();
        all.push(rec);
        let n = all.len().saturating_sub(MAX_RECORDS);
        let gone: Vec<Record> = all.drain(..n).collect();
        self.drop_unnamed(&gone);
        self.save();
        Some(id)
    }

    /// Removes record `id` (its message did not go in) and its image copies that no other record names.
    pub fn forget(&mut self, id: &str) {
        let all = self.load();
        let gone: Vec<Record> = all.iter().filter(|r| r.id == id).cloned().collect();
        if gone.is_empty() {
            return;
        }
        all.retain(|r| r.id != id);
        self.drop_unnamed(&gone);
        self.save();
    }

    fn drop_unnamed(&mut self, gone: &[Record]) {
        let named: HashSet<String> = self.load().iter().flat_map(|r| r.images.clone()).collect();
        for p in gone.iter().flat_map(|r| r.images.iter()) {
            if !named.contains(p) {
                let _ = std::fs::remove_file(p);
            }
        }
    }

    pub fn records(&mut self) -> Vec<Record> {
        self.load().clone()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rec(id: &str, text: &str, at: i64) -> Record {
        Record { id: id.into(), cwd: "/p".into(), chat: "c1".into(), text: text.into(), images: vec!["/i/a.png".into()], at }
    }

    #[test]
    fn plain_text_drops_marks_and_mentions() {
        assert_eq!(plain_text("look [Image #1] at @/tmp/a.png  this"), "look at this");
    }

    #[test]
    fn a_record_adds_its_image_before_the_matching_user_item() {
        let mut st = SentState::default();
        let items = vec![json!({ "id": "u1", "kind": "user", "text": "look at this @/tmp/x.png", "ts": 1000 }), json!({ "id": "a", "kind": "text", "text": "ok" })];
        let out = with_sent_images(items, &[rec("r1", "look at this", 900)], "c1", &mut st);
        assert_eq!(out[0], json!({ "id": "u1.sent0", "kind": "image", "src": "/i/a.png", "ts": 1000 }));
        assert_eq!(out.len(), 3);
        // The same record never matches twice.
        let again = with_sent_images(vec![json!({ "id": "u2", "kind": "user", "text": "look at this", "ts": 1000 })], &[rec("r1", "look at this", 900)], "c1", &mut st);
        assert_eq!(again.len(), 1);
    }

    #[test]
    fn a_record_matches_only_its_own_chat() {
        let items = || vec![json!({ "id": "u1", "kind": "user", "text": "look at this", "ts": 1000 })];
        let mut other = rec("r1", "look at this", 900);
        other.chat = "c2".into();
        // Same folder, other chat: no match, with words or without.
        assert_eq!(with_sent_images(items(), &[other.clone()], "c1", &mut SentState::default()).len(), 1);
        other.text.clear();
        assert_eq!(with_sent_images(items(), &[other], "c1", &mut SentState::default()).len(), 1);
        // Same chat: match.
        assert_eq!(with_sent_images(items(), &[rec("r1", "look at this", 900)], "c1", &mut SentState::default()).len(), 2);
        // A legacy record has no chat: no match, even for a reader with no key.
        let mut old = rec("r1", "", 900);
        old.chat.clear();
        assert_eq!(with_sent_images(items(), &[old.clone()], "c1", &mut SentState::default()).len(), 1);
        assert_eq!(with_sent_images(items(), &[old], "", &mut SentState::default()).len(), 1);
    }

    #[test]
    fn a_stored_picture_gets_no_copy() {
        let mut st = SentState::default();
        let items = vec![json!({ "id": "i", "kind": "image", "src": "tx:1", "ts": 1000 }), json!({ "id": "u1", "kind": "user", "text": "pic", "ts": 1000 })];
        let out = with_sent_images(items, &[rec("r1", "pic", 900)], "c1", &mut st);
        assert_eq!(out.len(), 2);
    }
}
