//! Reader: the Claude Code transcript JSONL (and the transcript of a bridge, which has the same shape) as chat items for the
//! app. An item is { id, kind: user | text | thinking | tool | result | image | notice | error, ... }. A result names its
//! tool in `tool`. Port of resultText, userText, keepImage and chatItems of server.js.

use super::headless::truthy;
use super::notices::{queued_notice, queued_prompt, queued_raw, subagent_result, task_notice};
use super::text::cut;
use indexmap::IndexMap;
use regex::Regex;
use serde_json::{Map, Value, json};
use std::sync::LazyLock;

/// Image blocks stay in mttyd. A chat item names one as "tx:<id>"; the app asks for it with `image`.
pub const MAX_IMAGES: usize = 64;

/// The images of one chat feed, by id: (mime, base64 data).
pub type Images = IndexMap<String, (String, String)>;

fn s<'a>(v: &'a Value, k: &str) -> Option<&'a str> {
    v.get(k).and_then(Value::as_str)
}

pub fn result_text(content: Option<&Value>) -> String {
    match content {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Array(a)) => a
            .iter()
            .map(|c| if s(c, "type") == Some("text") { s(c, "text").unwrap_or("").to_string() } else { format!("[{}]", s(c, "type").unwrap_or("undefined")) })
            .collect::<Vec<_>>()
            .join("\n"),
        _ => String::new(),
    }
}

/// A slash command in the transcript looks like <command-name>/effort</command-name><command-args>low</command-args>.
pub fn user_text(text: &str) -> Option<String> {
    static NAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"<command-name>([^<]*)</command-name>").unwrap());
    static ARGS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"<command-args>([^<]*)</command-args>").unwrap());
    static STOPPED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\[Request interrupted by user[^\]]*\]$").unwrap());
    if let Some(c) = NAME.captures(text) {
        let mut parts = vec![c[1].to_string()];
        if let Some(a) = ARGS.captures(text).map(|a| a[1].to_string()).filter(|a| !a.is_empty()) {
            parts.push(a);
        }
        return Some(parts.into_iter().filter(|p| !p.is_empty()).collect::<Vec<_>>().join(" "));
    }
    if text.starts_with('<') {
        return None; // command output and other tool frames
    }
    // A stopped turn ends with a note from Claude Code: it is not a message of the user.
    if STOPPED.is_match(text.trim()) {
        return None;
    }
    Some(text.to_string())
}

pub fn keep_image(images: &mut Images, id: &str, block: &Value) -> Option<String> {
    if block.pointer("/source/type").and_then(Value::as_str) != Some("base64") {
        return None;
    }
    let mime = block.pointer("/source/media_type").and_then(Value::as_str).unwrap_or("").to_string();
    let data = block.pointer("/source/data").and_then(Value::as_str).unwrap_or("").to_string();
    images.shift_remove(id);
    images.insert(id.to_string(), (mime, data));
    while images.len() > MAX_IMAGES {
        images.shift_remove_index(0);
    }
    Some(format!("tx:{id}"))
}

/// The time of a transcript line in ms, if it has one.
pub fn ts_of(e: &Value) -> Option<i64> {
    s(e, "timestamp").and_then(super::notices::parse_iso)
}

fn with_ts(mut m: Map<String, Value>, ts: Option<i64>) -> Value {
    if let Some(t) = ts {
        m.insert("ts".into(), json!(t));
    }
    Value::Object(m)
}

/// The chat items of one transcript line. `sidechain`: the lines of a subagent transcript (Claude Code marks them
/// isSidechain); the main chat leaves them out.
pub fn chat_items(line: &str, images: &mut Images, sidechain: bool) -> Vec<Value> {
    let Ok(e) = serde_json::from_str::<Value>(line) else { return vec![] };
    if !e.is_object() {
        return vec![];
    }
    let uuid = e.get("uuid").cloned().unwrap_or(Value::Null);
    let uid = match &uuid {
        Value::String(x) => x.clone(),
        Value::Null => "undefined".into(),
        x => x.to_string(),
    };
    let ts = ts_of(&e);
    // A message that the user sent during a turn: Claude Code writes it as a "queued_command" attachment, not as a user line.
    let side = truthy(e.get("isSidechain")) && !sidechain;
    let a = if s(&e, "type") == Some("attachment") && !side { e.get("attachment").cloned() } else { None };
    let queued = a.as_ref().map(queued_prompt).unwrap_or_default();
    if !queued.is_empty() {
        let a = a.as_ref().unwrap();
        // A picture of the message is an image block in its prompt: it shows above the bubble.
        let mut out = vec![];
        if let Some(p) = a.get("prompt").and_then(Value::as_array) {
            let mut j = 0;
            for (k, b) in p.iter().enumerate() {
                if s(b, "type") == Some("image") {
                    if let Some(src) = keep_image(images, &format!("{uid}.{k}"), b) {
                        let mut m = Map::new();
                        m.insert("id".into(), json!(format!("{uid}.img{j}")));
                        m.insert("kind".into(), json!("image"));
                        m.insert("src".into(), json!(src));
                        out.push(with_ts(m, ts));
                        j += 1;
                    }
                }
            }
        }
        let mut m = Map::new();
        m.insert("id".into(), uuid.clone());
        m.insert("kind".into(), json!("user"));
        m.insert("text".into(), json!(queued));
        out.push(with_ts(m, ts));
        return out;
    }
    // A finished background task, a monitor event or a scheduled prompt: one muted line, so the turn that follows has a
    // reason. A task notification is its own kind of notice (task: true); it names its tool call, so the tab of a
    // background subagent ends.
    if let Some(a) = a.as_ref().filter(|a| s(a, "type") == Some("queued_command")) {
        let raw = queued_raw(a);
        let task = task_notice(&raw);
        let notice = if task.is_some() { String::new() } else { queued_notice(a) };
        if task.is_some() || !notice.is_empty() {
            let mut m = Map::new();
            m.insert("id".into(), uuid.clone());
            m.insert("kind".into(), json!("notice"));
            match task {
                Some(t) => m.extend(t),
                None => {
                    m.insert("text".into(), json!(notice));
                }
            }
            return vec![with_ts(m, ts)];
        }
    }
    let t = s(&e, "type").unwrap_or("");
    // Claude Code also enqueues `<task-notification>` as a `queue-operation` (`operation: "enqueue"`), e.g. when a
    // background subagent is stopped via `TaskStop` and no user/attachment turn follows.
    if t == "queue-operation" && !side && s(&e, "operation") == Some("enqueue") {
        if let Some(tn) = s(&e, "content").and_then(task_notice) {
            let id = match &uuid {
                Value::String(x) if !x.is_empty() => Value::String(x.clone()),
                _ => {
                    let tool_id = tn.get("tool").and_then(Value::as_str).unwrap_or("");
                    let ts_s = ts.map(|v| v.to_string()).unwrap_or_default();
                    json!(format!("qo:{tool_id}:{ts_s}"))
                }
            };
            let mut m = Map::new();
            m.insert("id".into(), id);
            m.insert("kind".into(), json!("notice"));
            m.extend(tn);
            return vec![with_ts(m, ts)];
        }
        return vec![];
    }
    if (t != "user" && t != "assistant") || side || truthy(e.get("isMeta")) {
        return vec![];
    }
    let content = e.pointer("/message/content");
    if let Some(Value::String(c)) = content {
        // A background task that ended (Claude Code sends it as a user line): a notice. `tool` names the call that started it.
        if c.starts_with("<task-notification>") {
            if let Some(tn) = task_notice(c) {
                let mut m = Map::new();
                m.insert("id".into(), uuid.clone());
                m.insert("kind".into(), json!("notice"));
                m.extend(tn);
                return vec![with_ts(m, ts)];
            }
        }
        return match user_text(c) {
            Some(text) if !text.is_empty() => {
                let mut m = Map::new();
                m.insert("id".into(), uuid.clone());
                m.insert("kind".into(), json!("user"));
                m.insert("text".into(), json!(text));
                vec![with_ts(m, ts)]
            }
            _ => vec![],
        };
    }
    let Some(Value::Array(content)) = content else { return vec![] };
    let mut items: Vec<Map<String, Value>> = vec![];
    for (i, c) in content.iter().enumerate() {
        let id = format!("{uid}.{i}");
        let ct = s(c, "type").unwrap_or("");
        let mut m = Map::new();
        if ct == "text" && s(c, "text").is_some_and(|x| !x.trim().is_empty()) {
            let text = s(c, "text").unwrap_or("");
            // A failed API call is an assistant message that Claude Code marks (isApiErrorMessage) and writes as "API Error: ...".
            let failed = t == "assistant" && (truthy(e.get("isApiErrorMessage")) || (e.pointer("/message/model").and_then(Value::as_str) == Some("<synthetic>") && text.starts_with("API Error")));
            if t == "assistant" {
                m.insert("id".into(), json!(id));
                m.insert("kind".into(), json!(if failed { "error" } else { "text" }));
                m.insert("text".into(), json!(if failed { cut(text) } else { text.to_string() }));
            } else if let Some(u) = user_text(text).filter(|u| !u.is_empty()) {
                m.insert("id".into(), json!(id));
                m.insert("kind".into(), json!("user"));
                m.insert("text".into(), json!(u));
            }
        } else if ct == "thinking" && t == "assistant" && s(c, "thinking").is_some_and(|x| !x.trim().is_empty()) {
            m.insert("id".into(), json!(id));
            m.insert("kind".into(), json!("thinking"));
            m.insert("text".into(), json!(cut(s(c, "thinking").unwrap_or(""))));
        } else if ct == "tool_use" {
            let input: Map<String, Value> = c.get("input").and_then(Value::as_object).map(|o| o.iter().map(|(k, v)| (k.clone(), if let Value::String(x) = v { json!(cut(x)) } else { v.clone() })).collect()).unwrap_or_default();
            m.insert("id".into(), c.get("id").cloned().unwrap_or(Value::Null));
            m.insert("kind".into(), json!("tool"));
            m.insert("name".into(), c.get("name").cloned().unwrap_or(Value::Null));
            m.insert("input".into(), Value::Object(input));
        } else if ct == "tool_result" {
            let pics: Vec<Value> = match c.get("content") {
                Some(Value::Array(a)) => a.iter().enumerate().filter(|(_, b)| s(b, "type") == Some("image")).filter_map(|(j, b)| keep_image(images, &format!("{id}.{j}"), b)).map(Value::from).collect(),
                _ => vec![],
            };
            let text = result_text(c.get("content"));
            m.insert("id".into(), json!(id));
            m.insert("kind".into(), json!("result"));
            m.insert("tool".into(), c.get("tool_use_id").cloned().unwrap_or(Value::Null));
            m.insert("error".into(), json!(truthy(c.get("is_error"))));
            m.insert("text".into(), json!(cut(&text)));
            m.insert("images".into(), json!(pics));
            m.extend(subagent_result(&text));
        } else if ct == "image" && t == "user" {
            if let Some(src) = keep_image(images, &id, c) {
                m.insert("id".into(), json!(id));
                m.insert("kind".into(), json!("image"));
                m.insert("src".into(), json!(src));
            }
        }
        if !m.is_empty() {
            items.push(m);
        }
    }
    items.into_iter().map(|m| with_ts(m, ts)).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_user_line_and_a_reply() {
        let mut img = Images::new();
        let u = json!({ "type": "user", "uuid": "u1", "timestamp": "2026-01-02T10:00:00Z", "message": { "role": "user", "content": "hello" } }).to_string();
        let it = chat_items(&u, &mut img, false);
        assert_eq!(it, vec![json!({ "id": "u1", "kind": "user", "text": "hello", "ts": 1767348000000i64 })]);
        let a = json!({ "type": "assistant", "uuid": "a1", "message": { "content": [{ "type": "text", "text": "hi" }, { "type": "tool_use", "id": "t1", "name": "Bash", "input": { "command": "ls" } }] } }).to_string();
        let it = chat_items(&a, &mut img, false);
        assert_eq!(it[0], json!({ "id": "a1.0", "kind": "text", "text": "hi" }));
        assert_eq!(it[1], json!({ "id": "t1", "kind": "tool", "name": "Bash", "input": { "command": "ls" } }));
    }

    #[test]
    fn a_slash_command_and_frames() {
        assert_eq!(user_text("<command-name>/effort</command-name><command-args>low</command-args>").as_deref(), Some("/effort low"));
        assert_eq!(user_text("<local-command-stdout>x</local-command-stdout>"), None);
        assert_eq!(user_text("[Request interrupted by user]"), None);
    }

    #[test]
    fn a_tool_result_keeps_its_images() {
        let mut img = Images::new();
        let r = json!({ "type": "user", "uuid": "r", "message": { "content": [{ "type": "tool_result", "tool_use_id": "t1", "content": [{ "type": "text", "text": "ok" }, { "type": "image", "source": { "type": "base64", "media_type": "image/png", "data": "AA" } }] }] } }).to_string();
        let it = chat_items(&r, &mut img, false);
        assert_eq!(it[0]["images"], json!(["tx:r.0.1"]));
        assert_eq!(it[0]["text"], "ok\n[image]");
        assert_eq!(img.get("r.0.1").unwrap().0, "image/png");
    }

    #[test]
    fn a_sidechain_line_is_left_out() {
        let mut img = Images::new();
        let l = json!({ "type": "user", "uuid": "s", "isSidechain": true, "message": { "content": "x" } }).to_string();
        assert!(chat_items(&l, &mut img, false).is_empty());
        assert_eq!(chat_items(&l, &mut img, true).len(), 1);
    }

    #[test]
    fn a_queue_operation_task_notification_emits_notice() {
        let mut img = Images::new();
        let l = json!({
            "type": "queue-operation",
            "operation": "enqueue",
            "timestamp": "2026-01-02T10:00:00Z",
            "content": "<task-notification>\n<task-id>a1</task-id>\n<tool-use-id>toolu_abc</tool-use-id>\n<status>killed</status>\n<summary>Agent stopped</summary>\n</task-notification>"
        })
        .to_string();
        let it = chat_items(&l, &mut img, false);
        assert_eq!(it.len(), 1);
        assert_eq!(it[0]["kind"], "notice");
        assert_eq!(it[0]["task"], true);
        assert_eq!(it[0]["tool"], "toolu_abc");
        assert_eq!(it[0]["status"], "killed");
        assert_eq!(it[0]["text"], "Agent stopped");
        assert!(it[0]["id"].as_str().is_some_and(|s| !s.is_empty()));

        // Non-enqueue or non-task-notification queue-operation is ignored.
        let deq = json!({ "type": "queue-operation", "operation": "dequeue", "content": "<task-notification><tool-use-id>toolu_abc</tool-use-id></task-notification>" }).to_string();
        assert!(chat_items(&deq, &mut img, false).is_empty());
        let plain = json!({ "type": "queue-operation", "operation": "enqueue", "content": "hello" }).to_string();
        assert!(chat_items(&plain, &mut img, false).is_empty());
    }
}
