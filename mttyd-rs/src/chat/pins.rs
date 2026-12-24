//! The pictures of a reply as they were when it came. An agent writes `![x](shot.png)` and writes the same file again later: with no
//! copy, the old message would show the new picture. A pin is a copy by content, so its path never changes its picture.

use super::attachments::{SentStore, image_mime};
use crate::util::{now_ms, write_atomic};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;

/// The replies with pins that stay. The oldest go first, with the copies that no other reply names.
const MAX: usize = 300;
/// A reply older than this gets no pin: its file can be another picture by now.
const FRESH_MS: i64 = 2 * 60 * 1000;
const MAX_BYTES: u64 = 15 * 1024 * 1024;

/// A picture in the Markdown of a reply: group 1 is its source.
pub static PIC: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"!\[[^\]]*\]\(<?([^)>\s]+)>?[^)]*\)").unwrap());

/// The item id to its pictures: `{ id, pics: { src: copy } }`, the oldest first.
pub struct Pins {
    dir: PathBuf,
    list: Option<Vec<(String, Map<String, Value>)>>,
}

/// The folder of the copies and the list.
pub fn dir(home: &Path) -> PathBuf {
    home.join(".local/share/mtty/pins")
}

/// Copies the pictures that the fresh reply `item` names. Call it with no lock: it reads files. None: nothing to pin.
pub fn take(dir: &Path, item: &Value, home: &Path, cwd: &Path) -> Option<Map<String, Value>> {
    // Only a real id: a short one ("live", "3") can come again in another chat.
    if item["kind"] != "text" || item["id"].as_str().is_none_or(|i| i.len() < 16) {
        return None;
    }
    if item["ts"].as_i64().is_some_and(|t| now_ms() as i64 - t > FRESH_MS) {
        return None;
    }
    let mut out = Map::new();
    for c in PIC.captures_iter(item["text"].as_str()?) {
        let src = &c[1];
        let file = if let Some(r) = src.strip_prefix("~/") { home.join(r) } else { cwd.join(src) };
        if file.extension().and_then(|e| image_mime(&e.to_string_lossy())).is_none() || std::fs::metadata(&file).map_or(true, |m| !m.is_file() || m.len() > MAX_BYTES) {
            continue;
        }
        if let Ok(p) = SentStore::keep(dir, &file) {
            out.insert(src.to_string(), json!(p.display().to_string()));
        }
    }
    (!out.is_empty()).then_some(out)
}

impl Pins {
    pub fn new(dir: PathBuf) -> Self {
        Pins { dir, list: None }
    }

    fn load(&mut self) -> &mut Vec<(String, Map<String, Value>)> {
        let f = self.dir.join("pins.json");
        self.list.get_or_insert_with(|| {
            let v = crate::util::read_json(&f);
            v.as_array().into_iter().flatten().filter_map(|x| Some((x["id"].as_str()?.to_string(), x["pics"].as_object()?.clone()))).collect()
        })
    }

    pub fn get(&mut self, id: &str) -> Option<Map<String, Value>> {
        self.load().iter().find(|(i, _)| i == id).map(|(_, p)| p.clone())
    }

    /// Keeps the first pins of a reply: a second read of the same line must not change its pictures.
    pub fn add(&mut self, id: &str, pics: Map<String, Value>) {
        let all = self.load();
        let again = all.iter().any(|(i, _)| i == id);
        // A second read of a reply has made copies of the files as they are now: they go when no entry names them.
        let gone: Vec<_> = if again {
            vec![(id.to_string(), pics)]
        } else {
            all.push((id.to_string(), pics));
            let n = all.len().saturating_sub(MAX);
            all.drain(..n).collect()
        };
        let named: std::collections::HashSet<&str> = all.iter().flat_map(|(_, p)| p.values()).filter_map(Value::as_str).collect();
        for p in gone.iter().flat_map(|(_, p)| p.values()).filter_map(Value::as_str).filter(|p| !named.contains(p)) {
            let _ = std::fs::remove_file(p);
        }
        if again {
            return;
        }
        let data = Value::Array(all.iter().map(|(id, pics)| json!({ "id": id, "pics": pics })).collect()).to_string();
        if let Err(e) = write_atomic(&self.dir.join("pins.json"), data.as_bytes()) {
            eprintln!("mttyd: picture pins save: {e}");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_old_reply_keeps_its_picture_when_the_file_changes() {
        let d = std::env::temp_dir().join(format!("pins-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        std::fs::write(d.join("shot.png"), b"one").unwrap();
        let reply = |id: &str| json!({ "id": id, "kind": "text", "ts": now_ms(), "text": "a ![x](shot.png) b ![gone](no.png) ![t](notes.txt)" });
        let store = d.join("store");
        let first = take(&store, &reply("aaaaaaaaaaaaaaaaaa.0"), &d, &d).unwrap();
        assert_eq!(first.len(), 1);
        std::fs::write(d.join("shot.png"), b"two").unwrap();
        let second = take(&store, &reply("bbbbbbbbbbbbbbbbbb.0"), &d, &d).unwrap();
        assert_ne!(first["shot.png"], second["shot.png"]);
        assert_eq!(std::fs::read(first["shot.png"].as_str().unwrap()).unwrap(), b"one");
        let mut p = Pins::new(store.clone());
        p.add("aaaaaaaaaaaaaaaaaa.0", first.clone());
        p.add("aaaaaaaaaaaaaaaaaa.0", second.clone());
        // The copy that the second read made has no entry: it goes. The first one stays.
        let copy = |m: &Map<String, Value>| PathBuf::from(m.values().next().unwrap().as_str().unwrap());
        assert!(!copy(&second).exists() && copy(&first).exists());
        assert_eq!(Pins::new(store.clone()).get("aaaaaaaaaaaaaaaaaa.0"), Some(first));
        let mut old = reply("cccccccccccccccccc.0");
        old["ts"] = json!(now_ms() as i64 - FRESH_MS - 1000);
        assert!(take(&store, &old, &d, &d).is_none());
        assert!(take(&store, &reply("live"), &d, &d).is_none());
        std::fs::remove_dir_all(&d).unwrap();
    }
}
