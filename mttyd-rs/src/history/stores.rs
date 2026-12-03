//! What the stores of the agents hold about a chat: the model and the effort of its last turn, the title, the last reply and
//! who started the last turn. Port of stores.js. A resume passes the model and the effort to the new process: a resume
//! with no --model starts on the default model of the account, not on the model of the chat.

use super::timeutil::parse_ts;
use regex::Regex;
use rusqlite::Connection;
use serde_json::{Value, json};
use std::collections::HashSet;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::sync::OnceLock;

/// A resume reads at most this much from the end of a big chat file.
const MAX_BACK: u64 = 32 * 1024 * 1024;

/// Calls `visit` with each line of `file`, from the last line to the first, until it returns true. A half-written last line
/// is skipped by the JSON parse of the caller.
pub fn each_line_back(file: &Path, mut visit: impl FnMut(&str) -> bool) {
    let Ok(mut f) = std::fs::File::open(file) else { return };
    let Ok(size) = f.metadata().map(|m| m.len()) else { return };
    let from = size.saturating_sub(MAX_BACK);
    let mut buf = Vec::with_capacity((size - from) as usize);
    if f.seek(SeekFrom::Start(from)).is_err() || f.read_to_end(&mut buf).is_err() {
        return;
    }
    let mut end = buf.len();
    for i in (0..buf.len()).rev() {
        if buf[i] != b'\n' {
            continue;
        }
        if i + 1 < end && visit(&String::from_utf8_lossy(&buf[i + 1..end])) {
            return;
        }
        end = i;
    }
    // The first line is whole only when the read began at the file start.
    if from == 0 && end > 0 {
        visit(&String::from_utf8_lossy(&buf[..end]));
    }
}

fn parse(line: &str) -> Option<Value> {
    serde_json::from_str(line).ok()
}

fn s(v: &Value) -> Option<String> {
    v.as_str().filter(|x| !x.is_empty()).map(str::to_string)
}

pub type Last = (Option<String>, Option<String>);

pub fn last_json((model, effort): Last) -> Value {
    json!({ "model": model, "effort": effort })
}

/// Claude Code transcript: the model of the last assistant message (`<synthetic>` is an error message of Claude Code, not a
/// model) and the effort of the last API request (`params.output_config.effort`, newer versions only).
pub fn claude_last(file: &Path) -> Last {
    let (mut model, mut effort, mut saw) = (None, None, false);
    each_line_back(file, |line| {
        if model.is_none() && line.contains("\"assistant\"") {
            if let Some(e) = parse(line) {
                if e["type"] == "assistant" {
                    if let Some(m) = s(&e["message"]["model"]).filter(|m| m != "<synthetic>") {
                        model = Some(m);
                    }
                }
            }
        }
        if !saw && line.contains("\"api-request\"") {
            if let Some(e) = parse(line) {
                if e["type"] == "api-request" {
                    saw = true;
                    effort = s(&e["params"]["output_config"]["effort"]);
                }
            }
        }
        model.is_some() && saw
    });
    (model, effort)
}

/// Codex rollout: the last `turn_context` names the model and the reasoning effort.
pub fn codex_last(file: &Path) -> Last {
    let mut out = (None, None);
    each_line_back(file, |line| {
        if !line.contains("\"turn_context\"") {
            return false;
        }
        let Some(e) = parse(line) else { return false };
        let p = &e["payload"];
        if !p.is_object() {
            return false;
        }
        out = (s(&p["model"]), s(&p["effort"]).or_else(|| s(&p["collaboration_mode"]["settings"]["reasoning_effort"])));
        true
    });
    out
}

/// pi and Oh My Pi session file: the last `model_change` (provider, modelId) and `thinking_level_change` (thinkingLevel).
/// An assistant message names its provider and model too.
pub fn pi_last(file: &Path) -> Last {
    let (mut model, mut effort) = (None::<String>, None::<String>);
    each_line_back(file, |line| {
        if !(line.contains("model") || line.contains("thinking")) {
            return false;
        }
        let Some(e) = parse(line) else { return false };
        let ty = e["type"].as_str().unwrap_or("");
        if model.is_none() && ty == "model_change" {
            if let Some(id) = s(&e["modelId"]) {
                model = Some(match s(&e["provider"]) { Some(p) => format!("{p}/{id}"), None => id });
            }
        }
        if model.is_none() && ty == "message" && e["message"]["role"] == "assistant" {
            if let Some(m) = s(&e["message"]["model"]) {
                model = Some(match s(&e["message"]["provider"]) { Some(p) => format!("{p}/{m}"), None => m });
            }
        }
        if effort.is_none() && ty == "thinking_level_change" {
            effort = s(&e["thinkingLevel"]);
        }
        model.is_some() && effort.is_some()
    });
    (model, effort)
}

fn has_table(db: &Connection, name: &str) -> bool {
    db.query_row("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", [name], |_| Ok(())).is_ok()
}

/// OpenCode database `db` (read only), chat `id`. OpenCode 2.x: the last assistant row of `session_message` has
/// `model: { id, providerID, variant }`; the variant is the effort ("default" is none). Older: `message` rows with
/// `providerID` and `modelID`.
pub fn opencode_last(db: &Connection, id: &str) -> Last {
    if has_table(db, "session_message") {
        let row: Option<String> = db.query_row("SELECT data FROM session_message WHERE session_id = ? AND type = 'assistant' ORDER BY seq DESC LIMIT 1", [id], |r| r.get(0)).ok();
        if let Some(m) = row.and_then(|d| parse(&d)).map(|d| d["model"].clone()) {
            if let Some(mid) = s(&m["id"]) {
                let model = match s(&m["providerID"]) { Some(p) => format!("{p}/{mid}"), None => mid };
                let effort = s(&m["variant"]).filter(|v| v != "default");
                return (Some(model), effort);
            }
        }
    }
    if has_table(db, "message") {
        if let Ok(mut st) = db.prepare("SELECT data FROM message WHERE session_id = ? ORDER BY time_created DESC LIMIT 20") {
            if let Ok(rows) = st.query_map([id], |r| r.get::<_, String>(0)) {
                for d in rows.flatten().filter_map(|d| parse(&d)) {
                    if d["role"] == "assistant" {
                        if let Some(m) = s(&d["modelID"]) {
                            return (Some(match s(&d["providerID"]) { Some(p) => format!("{p}/{m}"), None => m }), None);
                        }
                    }
                }
            }
        }
    }
    (None, None)
}

/// The session that a Hermes terminal follows after `id`. `/new` ends a session with end_reason "new_session", and a context
/// compression ends it with "compression": the next terminal session of the folder (or the child row) goes on. Else `id`.
pub fn hermes_follow(db: &Connection, id: &str, cwd: &str, taken: &HashSet<String>) -> String {
    let mut id = id.to_string();
    for _ in 0..20 {
        let row: Option<(Option<f64>, Option<String>)> = db.query_row("SELECT ended_at, end_reason FROM sessions WHERE id = ?", [&id], |r| Ok((r.get(0)?, r.get(1)?))).ok();
        let Some((ended, reason)) = row else { return id };
        if !matches!(reason.as_deref(), Some("new_session") | Some("compression")) {
            return id;
        }
        let next = db.prepare("SELECT id FROM sessions WHERE (parent_session_id = ? OR (created_source = 'cli' AND cwd = ? AND started_at >= ?)) AND id != ? ORDER BY started_at")
            .and_then(|mut st| st.query_map(rusqlite::params![&id, cwd, ended.unwrap_or(0.0) - 5.0, &id], |r| r.get::<_, String>(0)).map(|rows| rows.flatten().collect::<Vec<_>>()));
        match next.ok().and_then(|l| l.into_iter().find(|x| !taken.contains(x))) {
            Some(n) => id = n,
            None => return id,
        }
    }
    id
}

/// One row for each chat, the newest copy first. `list` is sorted newest first; `family` names the store of a row, so that
/// two copies of one chat get one key. An account switch copies a Claude Code transcript to the other config folder: both
/// copies have the same chat id.
pub fn unique_chats<T>(list: Vec<T>, family: impl Fn(&T) -> String, id: impl Fn(&T) -> String) -> Vec<T> {
    let mut seen = HashSet::new();
    list.into_iter().filter(|h| seen.insert(format!("{}:{}", family(h), id(h)))).collect()
}

fn main_text(e: &Value) -> String {
    let c = &e["message"]["content"];
    match c {
        Value::String(t) => t.clone(),
        Value::Array(l) => l.iter().filter(|b| b["type"] == "text").map(|b| b["text"].as_str().unwrap_or("").to_string()).collect::<Vec<_>>().join("\n"),
        _ => String::new(),
    }
}

/// The text of the last reply in a Claude Code transcript (the main chat, not a subagent), cut to `max` characters, or None.
/// The done alert shows it, so the user can answer from the shade.
pub fn claude_last_reply(file: &Path, max: usize) -> Option<String> {
    let mut text = None;
    each_line_back(file, |line| {
        if !line.contains("\"assistant\"") {
            return false;
        }
        let Some(e) = parse(line) else { return false };
        if e["type"] != "assistant" || e["isSidechain"].as_bool().unwrap_or(false) {
            return false;
        }
        let t = main_text(&e).trim().to_string();
        if !t.is_empty() {
            text = Some(if t.encode_utf16().count() > max { format!("{}...", t.chars().take(max - 3).collect::<String>()) } else { t });
        }
        text.is_some()
    });
    text
}

/// Who started the last turn of a Claude Code transcript (the main chat): the `origin.kind` of its last prompt line,
/// "task-notification" for a finished background task or subagent, "human" for a message of the user. None when the file has none.
pub fn claude_turn_origin(file: &Path) -> Option<String> {
    let mut kind = None;
    each_line_back(file, |line| {
        if !line.contains("\"user\"") && !line.contains("queued_command") {
            return false;
        }
        let Some(e) = parse(line) else { return false };
        if e["isSidechain"].as_bool().unwrap_or(false) || e["isMeta"].as_bool().unwrap_or(false) {
            return false;
        }
        if e["type"] == "attachment" && e["attachment"]["type"] == "queued_command" {
            let a = &e["attachment"];
            kind = Some(s(&a["origin"]["kind"]).unwrap_or_else(|| if a["commandMode"] == "task-notification" { "task-notification".into() } else { "human".into() }));
            return true;
        }
        if e["type"] != "user" {
            return false;
        }
        let c = &e["message"]["content"];
        if c.as_array().is_some_and(|l| l.iter().any(|b| b["type"] == "tool_result")) {
            return false;
        }
        static R: OnceLock<Regex> = OnceLock::new();
        let note = c.as_str().is_some_and(|t| R.get_or_init(|| Regex::new(r"^<task-notification>").unwrap()).is_match(t));
        kind = Some(s(&e["origin"]["kind"]).unwrap_or_else(|| if note { "task-notification".into() } else { "human".into() }));
        true
    });
    kind
}

/// Antigravity / ACP bridge transcript: the last `mtty-meta` line names the model and effort.
pub fn agy_last(file: &Path) -> Last {
    let mut out = (None, None);
    each_line_back(file, |line| {
        if !line.contains("\"mtty-meta\"") {
            return false;
        }
        let Some(e) = parse(line) else { return false };
        if e["type"] != "mtty-meta" {
            return false;
        }
        out = (s(&e["model"]), s(&e["effort"]));
        true
    });
    out
}

/// The folders of the workspace_uris of an Antigravity conversation (a JSON list of file URIs). Bad input: none.
pub fn agy_folders(uris: &str) -> Vec<String> {
    let Ok(Value::Array(list)) = serde_json::from_str::<Value>(uris) else { return vec![] };
    list.iter().filter_map(Value::as_str).filter(|u| u.starts_with("file://")).filter_map(|u| {
        let p = super::items::file_path_of(u)?;
        // The trailing slashes go, as `replace(/(.)\/+$/, '$1')`: a lone "/" stays.
        let t = p.trim_end_matches('/');
        Some(if t.is_empty() && !p.is_empty() { "/".to_string() } else { t.to_string() })
    }).collect()
}

/// Epoch ms of an Antigravity time ("2026-11-20 03:51:01.227928738+00:00": nanoseconds), or 0.
pub fn agy_time(t: &str) -> i64 {
    static R: OnceLock<Regex> = OnceLock::new();
    let r = R.get_or_init(|| Regex::new(r"^([0-9]{4}-[0-9][0-9]-[0-9][0-9])[ T]([0-9][0-9]:[0-9][0-9]:[0-9][0-9])(\.[0-9]+)?(Z|[+-][0-9][0-9]:?[0-9][0-9])?$").unwrap());
    let Some(m) = r.captures(t.trim()) else { return 0 };
    // Milliseconds only: the nanoseconds are cut.
    let frac = m.get(3).map(|f| f.as_str().chars().take(4).collect::<String>()).unwrap_or_default();
    let zone = m.get(4).map(|z| z.as_str()).unwrap_or("Z");
    parse_ts(&format!("{}T{}{}{}", &m[1], &m[2], frac, zone)).unwrap_or(0)
}

/// History entries of the sessions that an ACP agent lists (session/list: `{ sessionId, cwd, title?, updatedAt? }`), for the
/// agents with no store that mttyd reads (Cursor, Grok, DeepSeek Harness). `known(id)` is true for a chat that has a bridge
/// transcript: History reads that one. `at` (ms) dates a session with no updatedAt.
pub fn acp_listed_chats(harness: &str, sessions: &Value, known: impl Fn(&str) -> bool, at: i64) -> Vec<Value> {
    static R: OnceLock<Regex> = OnceLock::new();
    let id_ok = R.get_or_init(|| Regex::new(r"^[0-9A-Za-z_.-]{1,120}$").unwrap());
    static W: OnceLock<Regex> = OnceLock::new();
    let ws = W.get_or_init(|| Regex::new(r"\s+").unwrap());
    sessions.as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter_map(|x| {
        let id = x["sessionId"].as_str()?;
        if !id_ok.is_match(id) || known(id) {
            return None;
        }
        let modified = x["updatedAt"].as_str().and_then(parse_ts).unwrap_or(at);
        let title = x["title"].as_str().filter(|t| !t.is_empty()).unwrap_or("Chat from outside mtty");
        let title: String = ws.replace_all(title.trim(), " ").chars().take(120).collect();
        Some(json!({ "file": format!("acp:{harness}"), "harness": harness, "id": id, "modified": modified,
            "entry": { "cwd": x["cwd"].as_str().unwrap_or(""), "title": title } }))
    }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("hist-st-{}-{name}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        d
    }
    fn jsonl(rows: &[Value]) -> String {
        rows.iter().map(|r| match r { Value::String(s) => s.clone(), r => r.to_string() }).collect::<Vec<_>>().join("\n")
    }

    #[test]
    fn each_line_back_gives_lines_from_the_end() {
        let d = tmp("back");
        let f = d.join("a.jsonl");
        let long = "x".repeat(300 * 1024);
        std::fs::write(&f, format!("first\n{long}\nlast\n")).unwrap();
        let mut seen = vec![];
        each_line_back(&f, |l| { seen.push(if l.len() > 20 { "long".to_string() } else { l.to_string() }); false });
        assert_eq!(seen, vec!["last", "long", "first"]);
        let mut one = vec![];
        each_line_back(&f, |l| { one.push(l.to_string()); true });
        assert_eq!(one, vec!["last"]);
        std::fs::remove_dir_all(d).ok();
    }

    #[test]
    fn claude_last_model_and_effort() {
        let d = tmp("cl");
        let f = d.join("c.jsonl");
        std::fs::write(&f, jsonl(&[
            json!({ "type": "api-request", "params": { "model": "claude-sonnet-5-5", "output_config": { "effort": "low" } } }),
            json!({ "type": "assistant", "message": { "model": "claude-sonnet-5-5", "content": [] } }),
            json!({ "type": "api-request", "params": { "model": "claude-opus-5-5", "output_config": { "effort": "medium" } } }),
            json!({ "type": "assistant", "message": { "model": "claude-opus-5-5", "content": [] } }),
            json!({ "type": "assistant", "message": { "model": "<synthetic>", "content": [] } }),
            json!("{\"type\":\"assistant\",\"mess"),
        ])).unwrap();
        assert_eq!(claude_last(&f), (Some("claude-opus-5-5".into()), Some("medium".into())));
        std::fs::write(&f, jsonl(&[json!({ "type": "user", "message": { "content": "hi" } }), json!({ "type": "assistant", "message": { "model": "claude-haiku-5-5" } })])).unwrap();
        assert_eq!(claude_last(&f), (Some("claude-haiku-5-5".into()), None));
        assert_eq!(claude_last(&d.join("none.jsonl")), (None, None));
        std::fs::remove_dir_all(d).ok();
    }

    #[test]
    fn codex_last_effort_in_either_place() {
        let d = tmp("cx");
        let f = d.join("r.jsonl");
        std::fs::write(&f, jsonl(&[
            json!({ "type": "turn_context", "payload": { "model": "gpt-old", "effort": "low" } }),
            json!({ "type": "turn_context", "payload": { "model": "gpt-6-luna", "collaboration_mode": { "settings": { "reasoning_effort": "high" } } } }),
            json!({ "type": "event_msg", "payload": { "type": "token_count" } }),
        ])).unwrap();
        assert_eq!(codex_last(&f), (Some("gpt-6-luna".into()), Some("high".into())));
        std::fs::remove_dir_all(d).ok();
    }

    #[test]
    fn pi_last_model_change_and_thinking_level() {
        let d = tmp("pi");
        let f = d.join("p.jsonl");
        std::fs::write(&f, jsonl(&[
            json!({ "type": "session", "cwd": "/root" }),
            json!({ "type": "model_change", "provider": "opencode-go", "modelId": "old" }),
            json!({ "type": "thinking_level_change", "thinkingLevel": "high" }),
            json!({ "type": "model_change", "provider": "opencode-go", "modelId": "beam-free" }),
            json!({ "type": "message", "message": { "role": "user", "content": "hi" } }),
        ])).unwrap();
        assert_eq!(pi_last(&f), (Some("opencode-go/beam-free".into()), Some("high".into())));
        let m = d.join("m.jsonl");
        std::fs::write(&m, jsonl(&[json!({ "type": "message", "message": { "role": "assistant", "provider": "deepseek", "model": "v4" } })])).unwrap();
        assert_eq!(pi_last(&m), (Some("deepseek/v4".into()), None));
        std::fs::remove_dir_all(d).ok();
    }

    #[test]
    fn opencode_last_variant_and_old_table() {
        let db = Connection::open_in_memory().unwrap();
        db.execute_batch("CREATE TABLE session_message (id TEXT, session_id TEXT, seq INTEGER, type TEXT, data TEXT)").unwrap();
        let add = |seq: i64, ty: &str, data: Value| db.execute("INSERT INTO session_message VALUES (?, 'ses_a', ?, ?, ?)", rusqlite::params![format!("m{seq}"), seq, ty, data.to_string()]).unwrap();
        add(1, "assistant", json!({ "model": { "id": "big-pickle", "providerID": "opencode", "variant": "default" } }));
        add(2, "assistant", json!({ "model": { "id": "claude-haiku-5-5", "providerID": "opencode-go", "variant": "high" } }));
        add(3, "idle", json!({ "outcome": "succeeded" }));
        assert_eq!(opencode_last(&db, "ses_a"), (Some("opencode-go/claude-haiku-5-5".into()), Some("high".into())));
        assert_eq!(opencode_last(&db, "ses_none"), (None, None));
        let old = Connection::open_in_memory().unwrap();
        old.execute_batch("CREATE TABLE message (id TEXT, session_id TEXT, time_created INTEGER, data TEXT)").unwrap();
        old.execute("INSERT INTO message VALUES ('m1', 'ses_b', 1, ?)", [json!({ "role": "assistant", "providerID": "opencode", "modelID": "big-pickle" }).to_string()]).unwrap();
        assert_eq!(opencode_last(&old, "ses_b"), (Some("opencode/big-pickle".into()), None));
    }

    #[test]
    fn hermes_follow_after_new_and_compression() {
        let db = Connection::open_in_memory().unwrap();
        db.execute_batch("CREATE TABLE sessions (id TEXT, created_source TEXT, cwd TEXT, started_at REAL, ended_at REAL, end_reason TEXT, parent_session_id TEXT)").unwrap();
        let add = |id: &str, cwd: &str, st: f64, en: Option<f64>, why: Option<&str>, parent: Option<&str>| {
            db.execute("INSERT INTO sessions VALUES (?, 'cli', ?, ?, ?, ?, ?)", rusqlite::params![id, cwd, st, en, why, parent]).unwrap();
        };
        add("a", "/p", 100.0, Some(200.0), Some("new_session"), None);
        add("b", "/p", 200.0, Some(300.0), Some("compression"), None);
        add("b2", "/p", 301.0, None, None, Some("b"));
        add("x", "/p", 205.0, None, None, None); // another window
        add("o", "/p", 100.0, None, None, None);
        let taken: HashSet<String> = ["x".to_string()].into();
        assert_eq!(hermes_follow(&db, "a", "/p", &taken), "b2");
        assert_eq!(hermes_follow(&db, "o", "/p", &HashSet::new()), "o");
        assert_eq!(hermes_follow(&db, "a", "/other", &HashSet::new()), "a");
    }

    #[test]
    fn unique_chats_keeps_the_newest_copy() {
        let list = vec![("a", "claude"), ("b", "codex"), ("a", "claude-second"), ("a", "codex")];
        let fam = |h: &(&str, &str)| if h.1.starts_with("claude") { "claude".to_string() } else { h.1.to_string() };
        let got: Vec<String> = unique_chats(list, fam, |h| h.0.to_string()).iter().map(|h| format!("{}:{}", h.1, h.0)).collect();
        assert_eq!(got, vec!["claude:a", "codex:b", "codex:a"]);
    }

    #[test]
    fn claude_last_reply_is_not_a_subagent() {
        let d = tmp("lr");
        let f = d.join("c.jsonl");
        std::fs::write(&f, jsonl(&[
            json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "first" }] } }),
            json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "BACKGROUND" }, { "type": "tool_use", "name": "x" }] } }),
            json!({ "type": "assistant", "isSidechain": true, "message": { "content": [{ "type": "text", "text": "sub" }] } }),
            json!({ "type": "user", "message": { "content": "ok" } }),
        ])).unwrap();
        assert_eq!(claude_last_reply(&f, 300).as_deref(), Some("BACKGROUND"));
        std::fs::remove_dir_all(d).ok();
    }

    #[test]
    fn agy_folders_and_time() {
        assert_eq!(agy_folders("[\"file:///tmp/a%20b/\",\"file:///root\",\"http://x\"]"), vec!["/tmp/a b", "/root"]);
        assert!(agy_folders("nope").is_empty());
        assert!(agy_folders("{\"a\":1}").is_empty());
        assert_eq!(agy_time("2026-11-20 03:51:01.227928738+00:00"), parse_ts("2026-11-20T03:51:01.227Z").unwrap());
        assert_eq!(agy_time("2026-11-20T20:50:34Z"), parse_ts("2026-11-20T20:50:34Z").unwrap());
        assert_eq!(agy_time("2026-11-20 21:50:34+01:00"), parse_ts("2026-11-20T20:50:34Z").unwrap());
        assert_eq!(agy_time(""), 0);
    }

    #[test]
    fn acp_listed_chats_skip_known_and_bad_ids() {
        let list = acp_listed_chats("grok", &json!([
            { "sessionId": "a1", "cwd": "/p", "title": "  Fix   the bug ", "updatedAt": "2026-11-24T03:00:00Z" },
            { "sessionId": "b2", "cwd": "/q" }, { "sessionId": "known" }, { "sessionId": "bad id;rm" } ]), |id| id == "known", 5);
        assert_eq!(list, vec![
            json!({ "file": "acp:grok", "harness": "grok", "id": "a1", "modified": parse_ts("2026-11-24T03:00:00Z").unwrap(), "entry": { "cwd": "/p", "title": "Fix the bug" } }),
            json!({ "file": "acp:grok", "harness": "grok", "id": "b2", "modified": 5, "entry": { "cwd": "/q", "title": "Chat from outside mtty" } }),
        ]);
    }

    #[test]
    fn claude_turn_origin_names_who_started_the_turn() {
        let d = tmp("or");
        let f = d.join("o.jsonl");
        let tn = "<task-notification><summary>x</summary></task-notification>";
        std::fs::write(&f, jsonl(&[
            json!({ "type": "user", "message": { "content": "hi" } }),
            json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "a" }] } }),
            json!({ "type": "attachment", "attachment": { "type": "queued_command", "origin": { "kind": "task-notification" }, "prompt": tn } }),
            json!({ "type": "assistant", "message": { "content": [{ "type": "tool_use", "name": "x" }] } }),
            json!({ "type": "user", "message": { "content": [{ "type": "tool_result", "content": "ok" }] } }),
        ])).unwrap();
        assert_eq!(claude_turn_origin(&f).as_deref(), Some("task-notification"));
        std::fs::write(&f, jsonl(&[json!({ "type": "user", "message": { "content": tn } }), json!({ "type": "assistant", "message": { "content": [] } })])).unwrap();
        assert_eq!(claude_turn_origin(&f).as_deref(), Some("task-notification"));
        std::fs::write(&f, jsonl(&[json!({ "type": "user", "message": { "content": "hi" } })])).unwrap();
        assert_eq!(claude_turn_origin(&f).as_deref(), Some("human"));
        std::fs::remove_dir_all(d).ok();
    }
}
