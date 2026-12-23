//! The open sessions of mttyd, kept in a file (port of opensessions.js). Android ends the PTY host when it ends the whole
//! app (Force stop, low memory). The agents then stop. The file names each open session with the conversation in the store
//! of its agent, so the next start of mttyd opens each one again (a resume) in its folder. The same idea as the Program
//! Resume Protocol (OSC 7577): the host knows the command that brings a program back.

use regex::Regex;
use serde_json::{Map, Value, json};
use std::path::Path;
use std::sync::LazyLock;

static ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_.-]{1,120}$").unwrap());
static DOTS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\.+$").unwrap());

/// One entry of the file for one session row `s`, with its conversation id [id] (none: no id known). [extra] adds fields.
pub fn entry_of(s: &Value, id: Option<&str>, extra: Map<String, Value>) -> Value {
    let text = |k: &str| s.get(k).cloned().unwrap_or(Value::Null);
    let mut e = Map::new();
    e.insert("name".into(), text("name"));
    e.insert("cwd".into(), text("path"));
    e.insert("harness".into(), text("window"));
    e.insert("headless".into(), json!(s.get("headless").is_some_and(|v| v.as_bool().unwrap_or(!v.is_null()))));
    if let Some(id) = id.filter(|i| ID.is_match(i) && !DOTS.is_match(i)) {
        e.insert("resume".into(), json!(id));
    }
    if let Some(mode) = s.get("mode").filter(|m| m.as_str().is_some_and(|m| !m.is_empty())) {
        e.insert("mode".into(), mode.clone());
    }
    e.extend(extra);
    Value::Object(e)
}

/// `restoring`: a restore of these sessions runs. An mttyd that ends in the middle of it leaves the mark for the next one.
pub fn save_open(file: &Path, entries: &[Value], restoring: bool) -> std::io::Result<()> {
    let doc = json!({ "at": crate::util::now_ms(), "sessions": entries, "restoring": restoring });
    crate::util::write_atomic(file, doc.to_string().as_bytes())
}

/// The sessions of the file, or none for a missing or bad file.
pub fn read_open(file: &Path) -> Vec<Value> {
    let d = crate::util::read_json(file);
    d.get("sessions")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter(|x| ["name", "cwd", "harness"].iter().all(|k| x.get(k).is_some_and(Value::is_string))).cloned().collect())
        .unwrap_or_default()
}

/// True when a restore of the saved sessions did not run to its end.
pub fn is_restoring(file: &Path) -> bool {
    crate::util::read_json(file)["restoring"] == json!(true)
}

/// The sessions to open again at the start of mttyd: when no session runs (the whole app ended), or when the last restore was cut
/// off (`restoring`). After a restart of mttyd alone the sessions still run. A session that runs never opens twice.
pub fn to_restore(saved: Vec<Value>, running: &[Value], restoring: bool) -> Vec<Value> {
    if !running.is_empty() && !restoring {
        return vec![];
    }
    saved.into_iter().filter(|e| !running.iter().any(|r| r["name"] == e["name"])).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("mtty-open-{}-{name}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn an_entry_names_the_conversation_a_bad_id_is_left_out() {
        let s = json!({ "name": "mtty", "path": "/root/projects/mtty", "window": "claude", "headless": true, "mode": "bypassPermissions" });
        let mut extra = Map::new();
        extra.insert("model".into(), json!("haiku"));
        assert_eq!(
            entry_of(&s, Some("abc-123"), extra),
            json!({ "name": "mtty", "cwd": "/root/projects/mtty", "harness": "claude", "headless": true, "resume": "abc-123", "mode": "bypassPermissions", "model": "haiku" })
        );
        assert!(entry_of(&s, Some("../x"), Map::new()).get("resume").is_none());
        assert!(entry_of(&s, Some(".."), Map::new()).get("resume").is_none());
        let plain = json!({ "name": "mtty", "path": "/x", "window": "shell", "headless": false, "mode": null });
        assert!(entry_of(&plain, None, Map::new()).get("resume").is_none());
        assert!(entry_of(&plain, None, Map::new()).get("mode").is_none());
    }

    #[test]
    fn the_file_goes_and_comes_back_a_bad_file_gives_no_sessions() {
        let d = tmp("file");
        let f = d.join("open.json");
        let e = json!({ "name": "a", "cwd": "/x", "harness": "shell", "headless": false });
        save_open(&f, &[e.clone()], true).unwrap();
        assert!(is_restoring(&f));
        assert_eq!(read_open(&f), vec![e.clone()]);
        save_open(&f, &[e], false).unwrap();
        assert!(!is_restoring(&f));
        std::fs::write(&f, r#"{"sessions":[{"name":1}]"#).unwrap();
        assert!(read_open(&f).is_empty());
        std::fs::write(&f, r#"{"sessions":[{"name":1}]}"#).unwrap();
        assert!(read_open(&f).is_empty());
        assert!(read_open(&d.join("none.json")).is_empty());
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn sessions_open_again_only_when_none_runs() {
        let saved = vec![json!({ "name": "a", "cwd": "/x", "harness": "shell" })];
        assert_eq!(to_restore(saved.clone(), &[], false), saved);
        assert!(to_restore(saved.clone(), &[json!({ "name": "a" })], false).is_empty());
        // A restore that was cut off after the first session goes on with the rest.
        let two = vec![saved[0].clone(), json!({ "name": "b", "cwd": "/x", "harness": "shell" })];
        assert_eq!(to_restore(two.clone(), &[json!({ "name": "a" })], true), two[1..]);
    }
}
