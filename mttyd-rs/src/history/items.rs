//! The chat items of the native stores: the Codex rollout, an OpenCode chat, a pi session, a Hermes session and an
//! Antigravity transcript. Port of codex-store.js, opencode-store.js and the readers of server.js and agy.js that the
//! subagent view needs. An item is `{ id, kind, ... }`, as the app draws it. Pure, except `codex_usage`.

use super::timeutil::parse_ts;
use regex::Regex;
use serde_json::{Map, Value, json};
use std::sync::OnceLock;

const MAX_FIELD: usize = 4000;

/// `s` cut to 4000 characters (UTF-16 units, as the app counts), with an ellipsis line when it was longer.
pub fn cut(s: &str) -> String {
    if s.encode_utf16().count() <= MAX_FIELD {
        return s.to_string();
    }
    let mut n = 0;
    let mut out = String::new();
    for c in s.chars() {
        n += c.len_utf16();
        if n > MAX_FIELD {
            break;
        }
        out.push(c);
    }
    out.push_str("\n…");
    out
}

fn re(cell: &'static OnceLock<Regex>, p: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(p).expect("regex"))
}

/// The app name of tool `name` of `agent`, or the real name when the table has none (tools.js).
pub fn tool_name(agent: &str, name: &str) -> String {
    let low = name.to_lowercase();
    let hit = match agent {
        "opencode" => match low.as_str() {
            "write" => "Write", "bash" | "shell" => "Bash", "read" => "Read", "edit" => "Edit", "glob" => "Glob", "grep" => "Grep",
            "webfetch" => "WebFetch", "websearch" => "WebSearch", "task" | "subagent" => "Task", "todowrite" => "TodoWrite", _ => "",
        },
        "hermes" => match low.as_str() {
            "terminal" => "Bash", "read_file" => "Read", "write_file" => "Write", "patch" => "Edit", "search_files" => "Grep", "delegate_task" => "Task", _ => "",
        },
        "pi" => match low.as_str() {
            "bash" => "Bash", "read" => "Read", "write" => "Write", "edit" => "Edit", "find" => "Glob", "grep" => "Grep", "ls" => "LS", "task" => "Task", _ => "",
        },
        "codex" => match low.as_str() {
            "exec_command" | "shell" | "local_shell" | "container_exec" | "shell_command" => "Bash", "view_image" => "Read", "apply_patch" => "Edit",
            "web_search" => "WebSearch", "spawn_agent" => "Task", _ => "",
        },
        "agy" => match low.as_str() {
            "run_command" => "Bash", "read_file" => "Read", "write_file" => "Write", "search_web" => "WebSearch", "invoke_subagent" => "Task",
            "ask_question" => "AskUserQuestion", "schedule" => "CronCreate", "manage_task" => "BashOutput", _ => "",
        },
        _ => "",
    };
    if hit.is_empty() { name.to_string() } else { hit.to_string() }
}

/// The input of a tool in the field names of the app cards (the Claude Code names): file_path, old_string, new_string.
pub fn tool_input(app: &str, mut out: Map<String, Value>) -> Map<String, Value> {
    if matches!(app, "Read" | "Write" | "Edit") && !out.contains_key("file_path") {
        if let Some(p) = out.remove("path") {
            out.insert("file_path".into(), p);
        }
    }
    if !out.contains_key("old_string") {
        if let Some(v) = out.remove("oldString") {
            out.insert("old_string".into(), v);
        }
    }
    if !out.contains_key("new_string") {
        if let Some(v) = out.remove("newString") {
            out.insert("new_string".into(), v);
        }
    }
    out
}

/// Each field of a tool input as the app wants it: a string cut, anything else as JSON text.
fn fields(input: Map<String, Value>) -> Value {
    Value::Object(input.into_iter().map(|(k, v)| { let s = match &v { Value::String(s) => cut(s), o => o.to_string() }; (k, Value::String(s)) }).collect())
}

/// An item with the time set only when known (JSON has no `undefined`).
fn item(mut v: Value, ts: Option<i64>) -> Value {
    if let Some(t) = ts {
        v["ts"] = json!(t);
    }
    v
}

fn text_of(v: &Value, k: &str) -> String {
    v.get(k).and_then(Value::as_str).unwrap_or("").to_string()
}

/// A JS-truthy string field: non-empty.
fn str_of<'a>(v: &'a Value, k: &str) -> Option<&'a str> {
    v.get(k).and_then(Value::as_str).filter(|s| !s.is_empty())
}

// ---- Codex ----

/// The text of a Codex message that is no chat (the environment, the user instructions ...).
pub fn codex_hidden(text: &str) -> bool {
    static R: OnceLock<Regex> = OnceLock::new();
    re(&R, r"^\s*<(environment_context|user_instructions|turn_aborted|permissions)|^# AGENTS\.md").is_match(text)
}

/// The command of a Codex tool call: its `cmd` or `command`, an array joined, without a leading `bash -lc`.
pub fn codex_command_text(args: &Value) -> String {
    let mut a = args.clone();
    if let Value::String(s) = &a {
        match serde_json::from_str::<Value>(s) {
            Ok(v) => a = v,
            Err(_) => return s.clone(),
        }
    }
    let c = match a.get("cmd").filter(|v| !v.is_null()) { Some(v) => v.clone(), None => a.get("command").cloned().unwrap_or(Value::Null) };
    match c {
        Value::Array(list) => {
            static R: OnceLock<Regex> = OnceLock::new();
            let joined = list.iter().map(|x| match x { Value::String(s) => s.clone(), Value::Null => String::new(), o => o.to_string() }).collect::<Vec<_>>().join(" ");
            re(&R, r"^(?:bash|sh) -lc ").replace(&joined, "").into_owned()
        }
        Value::String(s) => s,
        Value::Null => String::new(),
        o => o.to_string(),
    }
}

/// An apply_patch body as one Edit: the removed lines and the added lines.
pub fn codex_patch(input: &str) -> Value {
    static R: OnceLock<Regex> = OnceLock::new();
    let files: Vec<String> = re(&R, r"(?m)^\*\*\* (?:Update|Add|Delete) File: (.+)$").captures_iter(input).map(|c| c[1].to_string()).collect();
    let (mut old, mut add) = (Vec::new(), Vec::new());
    for l in input.split('\n') {
        if l.starts_with('+') && !l.starts_with("+++") {
            add.push(&l[1..]);
        } else if l.starts_with('-') && !l.starts_with("---") {
            old.push(&l[1..]);
        }
    }
    json!({ "file_path": files.join(", "), "old_string": cut(&old.join("\n")), "new_string": cut(&add.join("\n")) })
}

/// The tool name without a namespace ("multi_agent.spawn_agent" gives "spawn_agent").
fn codex_base_name(name: &str) -> &str {
    name.rsplit(['.', ':', '/']).next().and_then(|s| s.rsplit("__").next()).unwrap_or(name)
}

fn args_of(p: &Value) -> Value {
    match p.get("arguments") {
        Some(Value::String(s)) => serde_json::from_str(s).unwrap_or_else(|_| json!({})),
        Some(v) => v.clone(),
        None => Value::Null,
    }
}

/// The thread id of the subagent that the spawn_agent call `tool` started: its output is `{ agent_id, nickname }`.
pub fn codex_spawn_id(lines: &[String], tool: &str) -> Option<(String, Option<String>)> {
    for line in lines {
        if !line.contains(tool) || !line.contains("function_call_output") {
            continue;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { continue };
        let p = &e["payload"];
        if e["type"] != "response_item" || p["type"] != "function_call_output" || p["call_id"] != json!(tool) {
            continue;
        }
        let mut out = p["output"].clone();
        if let Value::Array(list) = &out {
            out = Value::String(list.iter().map(|c| c.get("text").and_then(Value::as_str).unwrap_or("")).collect::<String>());
        }
        if let Some(c) = out.get("content").and_then(Value::as_str) {
            out = Value::String(c.to_string());
        }
        let j = match &out { Value::String(s) => serde_json::from_str::<Value>(s).ok(), o => Some(o.clone()) };
        if let Some(id) = j.as_ref().and_then(|j| j.get("agent_id")).and_then(Value::as_str) {
            static R: OnceLock<Regex> = OnceLock::new();
            if re(&R, r"^[\w-]{1,100}$").is_match(id) {
                let nick = j.as_ref().and_then(|j| j.get("nickname")).and_then(Value::as_str).map(str::to_string);
                return Some((id.to_string(), nick));
            }
        }
        return None;
    }
    None
}

/// True when the last turn of a Codex rollout has ended (its last task event is task_complete or turn_aborted).
pub fn codex_done(lines: &[String]) -> bool {
    for l in lines.iter().rev() {
        if !l.contains("\"event_msg\"") {
            continue;
        }
        let Ok(e) = serde_json::from_str::<Value>(l) else { continue };
        match e["payload"]["type"].as_str() {
            Some("task_complete") | Some("turn_aborted") => return true,
            Some("task_started") => return false,
            _ => {}
        }
    }
    false
}

/// The chat items of one line of a Codex rollout.
pub fn codex_items(line: &str) -> Vec<Value> {
    let Ok(e) = serde_json::from_str::<Value>(line) else { return vec![] };
    if !e.is_object() {
        return vec![];
    }
    let ts = e.get("timestamp").and_then(Value::as_str).and_then(parse_ts);
    let ts_text = ts.map(|t| t.to_string()).unwrap_or_else(|| "undefined".into());
    let null = Value::Null;
    let p = e.get("payload").filter(|p| p.is_object()).unwrap_or(&null);
    let etype = e["type"].as_str().unwrap_or("");
    let ptype = p["type"].as_str().unwrap_or("");
    if etype == "event_msg" && ptype == "error" {
        let m = str_of(p, "message").unwrap_or("Codex reported an error");
        return vec![item(json!({ "id": format!("err.{ts_text}"), "kind": "error", "text": cut(m) }), ts)];
    }
    if etype != "response_item" {
        return vec![];
    }
    let id = str_of(p, "id").or_else(|| str_of(p, "call_id")).map(str::to_string).unwrap_or_else(|| format!("{etype}.{ts_text}"));
    let call_id = str_of(p, "call_id").map(str::to_string).unwrap_or_else(|| id.clone());
    let name = text_of(p, "name");
    if ptype == "message" {
        // An attached image comes as <image name=[Image #1] path="/x.png"> and </image> around the image block: show the file.
        let role = text_of(p, "role");
        static R: OnceLock<Regex> = OnceLock::new();
        let tag = re(&R, r#"^<image\b[^>]*\bpath="([^"]+)"[^>]*>$"#);
        let mut pics = Vec::new();
        let mut parts = Vec::new();
        for c in p["content"].as_array().map(Vec::as_slice).unwrap_or(&[]) {
            let t = c.get("text").and_then(Value::as_str).unwrap_or("");
            if role == "user" {
                if let Some(m) = tag.captures(t) {
                    pics.push(m[1].to_string());
                    continue;
                }
                if t == "</image>" {
                    continue;
                }
            }
            parts.push(t.to_string());
        }
        let text = parts.join("\n").trim().to_string();
        if role == "user" {
            if codex_hidden(&text) {
                return vec![];
            }
            let mut out: Vec<Value> = pics.iter().enumerate().map(|(i, src)| item(json!({ "id": format!("{id}.img{i}"), "kind": "image", "src": src }), ts)).collect();
            if !text.is_empty() {
                out.push(item(json!({ "id": id, "kind": "user", "text": text }), ts));
            }
            return out;
        }
        if text.is_empty() {
            return vec![];
        }
        if role == "assistant" {
            return vec![item(json!({ "id": id, "kind": "text", "text": text }), ts)];
        }
        return vec![];
    }
    if ptype == "reasoning" {
        let text = p["summary"].as_array().map(|l| l.iter().map(|c| c.get("text").and_then(Value::as_str).unwrap_or("")).collect::<Vec<_>>().join("\n")).unwrap_or_default().trim().to_string();
        return if text.is_empty() { vec![] } else { vec![item(json!({ "id": id, "kind": "thinking", "text": cut(&text) }), ts)] };
    }
    if ptype == "local_shell_call" || (ptype == "function_call" && tool_name("codex", &name) == "Bash") {
        let args = if p.get("arguments").is_some_and(|v| !v.is_null()) { &p["arguments"] } else { &p["action"] };
        return vec![item(json!({ "id": call_id, "kind": "tool", "name": "Bash", "input": { "command": cut(&codex_command_text(args)) } }), ts)];
    }
    // A subagent (multi_agents spawn_agent). Its output names the thread of the child (codex_spawn_id); the app opens a tab for Task.
    if ptype == "function_call" && codex_base_name(&name) == "spawn_agent" {
        let a = args_of(p);
        let prompt = match a.get("message").and_then(Value::as_str) {
            Some(m) => m.to_string(),
            None => a.get("items").and_then(Value::as_array).map(|l| l.iter().map(|x| x.get("text").and_then(Value::as_str).unwrap_or("")).filter(|s| !s.is_empty()).collect::<Vec<_>>().join("\n")).unwrap_or_default(),
        };
        let desc = str_of(&a, "agent_type").unwrap_or("Subagent");
        return vec![item(json!({ "id": call_id, "kind": "tool", "name": "Task", "input": { "description": cut(desc), "prompt": cut(&prompt) } }), ts)];
    }
    // The checklist of Codex (update_plan) is TodoWrite in the app: a checklist card.
    if ptype == "function_call" && codex_base_name(&name) == "update_plan" {
        let a = args_of(p);
        let todos: Vec<Value> = a["plan"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter_map(|x| {
            let step = x.get("step").and_then(Value::as_str)?;
            let st = x.get("status").and_then(Value::as_str).filter(|s| ["pending", "in_progress", "completed"].contains(s)).unwrap_or("pending");
            Some(json!({ "content": cut(step), "status": st }))
        }).collect();
        return vec![item(json!({ "id": call_id, "kind": "tool", "name": "TodoWrite", "input": { "todos": todos } }), ts)];
    }
    if ptype == "function_call" {
        // Any other tool keeps its arguments, in the field names of the app (view_image is Read with file_path).
        let args = match p.get("arguments") {
            Some(Value::String(s)) => serde_json::from_str(s).unwrap_or_else(|_| json!({ "arguments": s })),
            Some(v) => v.clone(),
            None => Value::Null,
        };
        let n = tool_name("codex", if name.is_empty() { "tool" } else { &name });
        let map = args.as_object().cloned().unwrap_or_default();
        return vec![item(json!({ "id": call_id, "kind": "tool", "name": n, "input": fields(tool_input(&n, map)) }), ts)];
    }
    if ptype == "custom_tool_call" {
        let input = text_of(p, "input");
        if name == "apply_patch" || input.starts_with("*** Begin Patch") {
            return vec![item(json!({ "id": call_id, "kind": "tool", "name": "Edit", "input": codex_patch(&input) }), ts)];
        }
        // The "exec" tool takes a small script that calls tools.exec_command({ cmd: "..." }): show the command.
        static R: OnceLock<Regex> = OnceLock::new();
        let mut command = input.clone();
        if let Some(c) = re(&R, r#"\bcmd:\s*("(?:[^"\\]|\\.)*")"#).captures(&input) {
            if let Ok(s) = serde_json::from_str::<String>(&c[1]) {
                command = s;
            }
        }
        return vec![item(json!({ "id": call_id, "kind": "tool", "name": "Bash", "input": { "command": cut(&command) } }), ts)];
    }
    if ptype == "function_call_output" || ptype == "custom_tool_call_output" {
        let mut out = p["output"].clone();
        if let Value::Array(list) = &out {
            out = Value::String(list.iter().map(|c| c.get("text").and_then(Value::as_str).unwrap_or("")).collect::<String>());
        }
        if let Value::String(s) = &out {
            static H: OnceLock<Regex> = OnceLock::new();
            let mut s = s.clone();
            if s.starts_with("Script completed") {
                s = re(&H, r"^Script completed\nWall time [^\n]*\nOutput:\n").replace(&s, "").into_owned();
            }
            if let Ok(j) = serde_json::from_str::<Value>(&s) {
                if let Some(o) = j.as_object().and_then(|o| o.get("output")) {
                    out = o.clone();
                    if let Value::String(_) = out {} else { out = Value::String(match &out { Value::Null => "".into(), o => o.to_string() }); }
                } else {
                    out = Value::String(s);
                }
            } else {
                out = Value::String(s);
            }
        } else if out.is_object() {
            out = match out.get("content").filter(|v| !v.is_null()).or_else(|| out.get("output").filter(|v| !v.is_null())) {
                Some(Value::String(s)) => Value::String(s.clone()),
                Some(v) => Value::String(v.to_string()),
                None => Value::String(out.to_string()),
            };
        }
        let text = match &out { Value::String(s) => s.clone(), Value::Null => String::new(), o => o.to_string() };
        static E: OnceLock<Regex> = OnceLock::new();
        let error = re(&E, r"^(?:error|Exited \(status [1-9])").is_match(&text);
        let tool = p.get("call_id").cloned().unwrap_or(Value::Null);
        let rid = format!("{}.out", p.get("call_id").and_then(Value::as_str).unwrap_or("undefined"));
        return vec![item(json!({ "id": rid, "kind": "result", "tool": tool, "error": error, "text": cut(&text), "images": [] }), ts)];
    }
    vec![]
}

/// The model, effort and context use of a Codex window, from the last lines of its rollout. None when no model is named.
pub fn codex_usage(file: &std::path::Path) -> Option<Value> {
    let text = std::fs::read(file).ok()?;
    let text = String::from_utf8_lossy(&text);
    let lines: Vec<&str> = text.trim_end().split('\n').collect();
    let (mut model, mut effort, mut window, mut used, mut rate) = (None::<String>, None::<String>, None::<f64>, None::<f64>, Value::Null);
    for l in lines.iter().rev() {
        if model.is_some() && used.is_some() {
            break;
        }
        // The last line can be half written.
        let Ok(e) = serde_json::from_str::<Value>(l) else { continue };
        if !e.is_object() {
            continue;
        }
        if model.is_none() && e["type"] == "turn_context" {
            model = e["payload"]["model"].as_str().map(str::to_string);
            effort = str_of(&e["payload"], "effort").map(str::to_string);
        }
        if used.is_none() && e["type"] == "event_msg" && e["payload"]["type"] == "token_count" && e["payload"]["info"].is_object() {
            let info = &e["payload"]["info"];
            window = info["model_context_window"].as_f64();
            used = info["last_token_usage"]["total_tokens"].as_f64();
            rate = e["payload"].get("rate_limits").cloned().unwrap_or(Value::Null);
        }
    }
    let model = model?;
    let context = match (used, window) {
        (Some(u), Some(w)) if w > 0.0 => json!({ "used_percentage": ((u / w) * 100.0).min(100.0), "total_input_tokens": u, "context_window_size": w }),
        _ => Value::Null,
    };
    let mut usage = json!({ "fiveHour": null, "sevenDay": null, "windows": [], "model": model, "modelId": model, "effort": effort, "context": context });
    // Codex names each limit by its window in minutes: 300 is 5 hours, 10080 is 7 days; a plan can have another.
    for w in [&rate["primary"], &rate["secondary"]] {
        let Some(pct) = w.get("used_percent").filter(|v| !v.is_null()) else { continue };
        let limit = json!({ "used_percentage": pct, "resets_at": w.get("resets_at").cloned().unwrap_or(Value::Null) });
        let mins = w["window_minutes"].as_f64().unwrap_or(f64::NAN);
        if mins <= 360.0 {
            usage["fiveHour"] = limit;
        } else if mins == 10080.0 {
            usage["sevenDay"] = limit;
        } else {
            let label = if mins % 1440.0 == 0.0 { format!("{} days", mins / 1440.0) } else { format!("{} hours", (mins / 60.0).round()) };
            let mut x = limit;
            x["label"] = json!(label);
            // The label comes first in the JS object; the order does not matter on the wire.
            usage["windows"].as_array_mut().unwrap().push(x);
        }
    }
    Some(usage)
}

// ---- OpenCode ----

/// A text that is a whole JSON string loses its quotes; a text with other quotes stays as it is.
fn unquote(s: &str) -> String {
    if s.len() >= 2 && s.starts_with('"') && s.ends_with('"') {
        if let Ok(Value::String(v)) = serde_json::from_str::<Value>(s) {
            return v;
        }
    }
    s.to_string()
}

pub fn file_path_of(uri: &str) -> Option<String> {
    let rest = uri.strip_prefix("file://")?;
    // decodeURIComponent
    let mut out = Vec::new();
    let b = rest.as_bytes();
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' {
            if let Some(v) = rest.get(i + 1..i + 3).and_then(|h| u8::from_str_radix(h, 16).ok()) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8(out).ok()
}

/// The chat items of an OpenCode chat in the shape of `opencode session export`. `done`: only the text and the thinking of
/// finished replies (chat only streams the reply that grows, and a half reply from the database would show twice).
pub fn opencode_items(data: &Value, done: bool) -> Vec<Value> {
    let mut items = Vec::new();
    for m in data["messages"].as_array().map(Vec::as_slice).unwrap_or(&[]) {
        let mid = m.get("id").and_then(Value::as_str).unwrap_or("undefined").to_string();
        let created = m["time"]["created"].as_i64();
        match m["type"].as_str() {
            Some("user") => {
                for (i, f) in m["files"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().enumerate() {
                    let path = f["source"]["uri"].as_str().and_then(file_path_of);
                    if let Some(path) = path {
                        if f["mime"].as_str().unwrap_or("").starts_with("image/") {
                            items.push(item(json!({ "id": format!("{mid}.img{i}"), "kind": "image", "src": path }), created));
                        }
                    }
                }
                if let Some(t) = str_of(m, "text") {
                    items.push(item(json!({ "id": mid, "kind": "user", "text": unquote(t) }), created));
                }
            }
            Some("assistant") => {
                let growing = done && m["time"]["completed"].as_i64().is_none_or(|c| c == 0);
                for (i, c) in m["content"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().enumerate() {
                    let cid = c.get("id").and_then(Value::as_str).filter(|s| !s.is_empty());
                    let ctext = c.get("text").and_then(Value::as_str).unwrap_or("");
                    match c["type"].as_str() {
                        Some("reasoning") if !ctext.trim().is_empty() && !growing => {
                            let id = cid.map(str::to_string).unwrap_or_else(|| format!("{mid}.r{i}"));
                            items.push(item(json!({ "id": id, "kind": "thinking", "text": cut(ctext) }), created));
                        }
                        Some("text") if !ctext.trim().is_empty() && !growing => {
                            let id = cid.map(str::to_string).unwrap_or_else(|| if i > 0 { format!("{mid}.t{i}") } else { mid.clone() });
                            items.push(item(json!({ "id": id, "kind": "text", "text": ctext }), created));
                        }
                        Some("tool") => {
                            let name = tool_name("opencode", c.get("name").and_then(Value::as_str).unwrap_or(""));
                            let input = tool_input(&name, c["state"]["input"].as_object().cloned().unwrap_or_default());
                            let cid_s = cid.unwrap_or("undefined").to_string();
                            let tcreated = c["time"]["created"].as_i64().filter(|t| *t != 0).or(created);
                            items.push(item(json!({ "id": cid_s, "kind": "tool", "name": name, "input": fields(input) }), tcreated));
                            let result: Vec<&str> = c["state"]["content"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter_map(|x| x.get("text").and_then(Value::as_str)).filter(|s| !s.is_empty()).collect();
                            let rt = result.join("\n");
                            if !rt.is_empty() {
                                let done_ts = c["time"]["completed"].as_i64().filter(|t| *t != 0).or(m["time"]["completed"].as_i64());
                                items.push(item(json!({ "id": format!("{cid_s}.result"), "kind": "result", "tool": cid_s, "error": c["state"]["status"] != "completed", "text": cut(&rt), "images": [] }), done_ts));
                            }
                        }
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }
    items
}

// ---- pi ----

fn pi_tool_input(name: &str, a: &Value) -> Value {
    let short = |m: &Map<String, Value>| Value::Object(m.iter().map(|(k, v)| (k.clone(), if let Value::String(s) = v { json!(cut(s)) } else { v.clone() })).collect());
    let mut m = a.as_object().cloned().unwrap_or_default();
    if name == "read" || name == "write" {
        let path = m.remove("path");
        let mut out = Map::new();
        out.insert("file_path".into(), path.unwrap_or(Value::Null));
        out.extend(m);
        // `file_path: undefined` is no field in JS.
        if out["file_path"].is_null() {
            out.remove("file_path");
        }
        return short(&out);
    }
    short(&m)
}

/// The chat items of one line of a pi or Oh My Pi session file.
pub fn pi_items(line: &str) -> Vec<Value> {
    let Ok(e) = serde_json::from_str::<Value>(line) else { return vec![] };
    if !e.is_object() || e["type"] != "message" {
        return vec![];
    }
    let m = &e["message"];
    if !m.is_object() {
        return vec![];
    }
    let ts = e.get("timestamp").and_then(Value::as_str).and_then(parse_ts).or_else(|| m.get("timestamp").and_then(Value::as_str).and_then(parse_ts));
    let eid = e.get("id").and_then(Value::as_str).unwrap_or("undefined").to_string();
    let blocks: Vec<Value> = match &m["content"] {
        Value::String(s) => vec![json!({ "type": "text", "text": s })],
        Value::Array(l) => l.clone(),
        _ => vec![],
    };
    let role = m["role"].as_str().unwrap_or("");
    let btext = |c: &Value| c.get("text").and_then(Value::as_str).unwrap_or("").to_string();
    if role == "user" {
        return blocks.iter().filter(|c| c["type"] == "text" && !btext(c).trim().is_empty()).enumerate().map(|(i, c)| item(json!({ "id": format!("{eid}.{i}"), "kind": "user", "text": btext(c) }), ts)).collect();
    }
    if role == "toolResult" {
        let text = blocks.iter().map(|c| if c["type"] == "text" { btext(c) } else { format!("[{}]", c["type"].as_str().unwrap_or("undefined")) }).collect::<Vec<_>>().join("\n");
        return vec![item(json!({ "id": eid, "kind": "result", "tool": m["toolCallId"], "error": m["isError"].as_bool().unwrap_or(false), "text": cut(&text), "images": [] }), ts)];
    }
    if role != "assistant" {
        return vec![];
    }
    let mut items = Vec::new();
    for (i, c) in blocks.iter().enumerate() {
        let t = c["type"].as_str().unwrap_or("");
        if t == "text" && !btext(c).trim().is_empty() {
            items.push(item(json!({ "id": format!("{eid}.{i}"), "kind": "text", "text": btext(c) }), ts));
        } else if t == "thinking" && !c.get("thinking").and_then(Value::as_str).unwrap_or("").trim().is_empty() {
            items.push(item(json!({ "id": format!("{eid}.{i}"), "kind": "thinking", "text": cut(c["thinking"].as_str().unwrap_or("")) }), ts));
        } else if t == "toolCall" && c["name"] == "edit" && c["arguments"]["edits"].is_array() {
            // One diff for each edit. The result belongs to the first one.
            let cid = c.get("id").and_then(Value::as_str).unwrap_or("undefined");
            for (k, x) in c["arguments"]["edits"].as_array().unwrap().iter().enumerate() {
                let id = if k > 0 { format!("{cid}.{k}") } else { cid.to_string() };
                items.push(item(json!({ "id": id, "kind": "tool", "name": "Edit", "input": {
                    "file_path": c["arguments"]["path"], "old_string": cut(x.get("oldText").and_then(Value::as_str).unwrap_or("")), "new_string": cut(x.get("newText").and_then(Value::as_str).unwrap_or("")) } }), ts));
            }
        } else if t == "toolCall" {
            let cname = c.get("name").and_then(Value::as_str).unwrap_or("");
            items.push(item(json!({ "id": c["id"], "kind": "tool", "name": tool_name("pi", cname), "input": pi_tool_input(cname, &c["arguments"]) }), ts));
        }
    }
    // A turn that failed (a model that is gone, a bad key, a rate limit) has no text: show the error.
    if m["stopReason"] == "error" {
        if let Some(msg) = str_of(m, "errorMessage") {
            items.push(item(json!({ "id": format!("{eid}.error"), "kind": "error", "text": cut(msg) }), ts));
        }
    }
    items
}

// ---- Hermes ----

/// The one-line note of a Hermes gateway message ("[INTERNAL NOTIFICATION ...]"), or None for a normal message.
pub fn hermes_gateway_note(text: &str) -> Option<String> {
    static R: OnceLock<Regex> = OnceLock::new();
    if !re(&R, r"\[INTERNAL NOTIFICATION\b").is_match(text) {
        return None;
    }
    let first = text.split('\n').map(|l| l.trim_matches(|c: char| c == '-' || c.is_whitespace())).find(|l| !l.is_empty() && !l.starts_with("[INTERNAL NOTIFICATION")).unwrap_or("A background task ended").to_string();
    Some(if first.encode_utf16().count() > 160 { format!("{}...", first.chars().take(157).collect::<String>()) } else { first })
}

/// The goals of a Hermes delegate_task call ({ goal } or { tasks: [{ goal }] }) as one line.
pub fn delegate_title(args: &Value) -> String {
    let mut goals: Vec<String> = Vec::new();
    let s = |v: &Value| match v { Value::String(s) if !s.is_empty() => Some(s.clone()), Value::Number(n) => Some(n.to_string()), _ => None };
    if let Some(g) = args.get("goal").and_then(s) {
        goals.push(g);
    }
    if let Some(l) = args["tasks"].as_array() {
        goals.extend(l.iter().filter_map(|t| t.get("goal").and_then(s)));
    }
    goals.join("; ")
}

/// The chat of one Hermes session as items: the messages after row `after`. Returns the items and the last row id.
pub fn hermes_items(db: &rusqlite::Connection, session: &str, after: i64) -> rusqlite::Result<(Vec<Value>, i64)> {
    let mut items = Vec::new();
    let mut last = after;
    let mut st = db.prepare("SELECT id, role, content, tool_call_id, tool_calls, reasoning, timestamp FROM messages WHERE session_id = ? AND active = 1 AND id > ? ORDER BY id")?;
    let mut rows = st.query(rusqlite::params![session, after])?;
    while let Some(r) = rows.next()? {
        let mid: i64 = r.get(0)?;
        let role: String = r.get::<_, Option<String>>(1)?.unwrap_or_default();
        let content: String = r.get::<_, Option<String>>(2)?.unwrap_or_default();
        let tool_call_id: Option<String> = r.get(3)?;
        let tool_calls: Option<String> = r.get(4)?;
        let reasoning: Option<String> = r.get(5)?;
        let at: f64 = r.get::<_, Option<f64>>(6)?.unwrap_or(0.0);
        last = mid;
        let ts = (at * 1000.0).round() as i64;
        let id = format!("h{mid}");
        if role == "user" && !content.is_empty() {
            match hermes_gateway_note(&content) {
                Some(n) => items.push(json!({ "id": id, "kind": "notice", "text": n, "ts": ts })),
                None => items.push(json!({ "id": id, "kind": "user", "text": content, "ts": ts })),
            }
        }
        if role == "assistant" {
            if let Some(re_) = reasoning.filter(|s| !s.is_empty()) {
                items.push(json!({ "id": format!("{id}.r"), "kind": "thinking", "text": re_, "ts": ts }));
            }
            if !content.is_empty() {
                items.push(json!({ "id": id, "kind": "text", "text": content, "ts": ts }));
            }
            let calls: Vec<Value> = tool_calls.as_deref().and_then(|s| serde_json::from_str(if s.is_empty() { "[]" } else { s }).ok()).unwrap_or_default();
            for c in calls {
                let fname = c["function"]["name"].as_str().unwrap_or("");
                let mut args: Value = c["function"]["arguments"].as_str().and_then(|s| serde_json::from_str(s).ok()).unwrap_or_else(|| json!({}));
                let name = tool_name("hermes", if fname.is_empty() { "tool" } else { fname });
                if fname == "delegate_task" && args.get("description").is_none_or(|d| d.is_null() || d == "") {
                    let t = delegate_title(&args);
                    let mut m = Map::new();
                    m.insert("description".into(), json!(t));
                    if let Some(o) = args.as_object() {
                        m.extend(o.clone());
                    }
                    args = Value::Object(m);
                }
                let input = tool_input(&name, args.as_object().cloned().unwrap_or_default());
                items.push(json!({ "id": c["id"], "kind": "tool", "name": name, "input": fields(input), "ts": ts }));
            }
        }
        if role == "tool" {
            let mut out = content.clone();
            let mut error = false;
            if let Ok(o) = serde_json::from_str::<Value>(&out) {
                if o.is_object() {
                    let pick = o.get("output").filter(|v| !v.is_null()).or_else(|| o.get("content").filter(|v| !v.is_null()));
                    if let Some(p) = pick {
                        out = match p { Value::String(s) => s.clone(), v => v.to_string() };
                    }
                    let code = o.get("exit_code").and_then(Value::as_f64).unwrap_or(0.0);
                    error = o.get("error").is_some_and(|v| !v.is_null() && *v != json!(false) && *v != json!("") && *v != json!(0)) || code != 0.0;
                }
            }
            items.push(json!({ "id": id, "kind": "result", "tool": tool_call_id, "error": error, "text": cut(&out), "images": [], "ts": ts }));
        }
    }
    Ok((items, last))
}

// ---- Antigravity ----

fn agy_arg(v: &Value) -> Value {
    if let Value::String(s) = v {
        if s.starts_with(['"', '[', '{']) {
            return serde_json::from_str(s).unwrap_or_else(|_| v.clone());
        }
    }
    v.clone()
}

fn js_string(v: &Value) -> String {
    match v { Value::String(s) => s.clone(), Value::Null => String::new(), o => o.to_string() }
}

/// The CronCreate input of an Antigravity `schedule` call.
pub fn agy_schedule_input(raw: &Value, at: i64) -> Value {
    let span = |s: i64| if s < 60 { format!("{s} s") } else if s < 3600 { format!("{} min", (s as f64 / 60.0).round()) } else { format!("{} h {:02} min", s / 3600, ((s % 3600) as f64 / 60.0).round()) };
    let prompt = js_string(&raw["Prompt"]);
    if str_of(raw, "CronExpression").is_some() {
        return json!({ "prompt": prompt, "cron": js_string(&raw["CronExpression"]), "recurring": true });
    }
    let s = raw["DurationSeconds"].as_f64().unwrap_or(0.0).max(0.0) as i64;
    let next = if at != 0 { at + s * 1000 } else { 0 };
    let mut o = json!({ "prompt": prompt, "recurring": false, "after": span(s) });
    if next != 0 {
        o["next"] = json!(next.to_string());
    }
    o
}

fn agy_input(name: &str, args: &Value, at: i64) -> Value {
    let a: Map<String, Value> = args.as_object().map(|m| m.iter().map(|(k, v)| (k.clone(), agy_arg(v))).collect()).unwrap_or_default();
    let av = Value::Object(a.clone());
    let pick = |ks: &[&str]| ks.iter().find_map(|k| a.get(*k).filter(|v| !v.is_null()).cloned());
    let path = pick(&["AbsolutePath", "Path", "path"]);
    match name {
        "run_command" => {
            let mut o = json!({ "command": js_string(&pick(&["CommandLine", "command"]).unwrap_or(Value::Null)) });
            if let Some(s) = a.get("toolSummary").filter(|v| !v.is_null() && **v != json!("")) {
                o["description"] = json!(js_string(s));
            }
            o
        }
        "read_file" => json!({ "file_path": js_string(&path.unwrap_or(Value::Null)) }),
        "write_file" => json!({ "file_path": js_string(&path.unwrap_or(Value::Null)), "content": js_string(a.get("Content").unwrap_or(&Value::Null)) }),
        "search_web" => json!({ "query": js_string(&pick(&["query", "Query"]).unwrap_or(Value::Null)) }),
        "invoke_subagent" => json!({ "description": str_of(&av, "Role").unwrap_or("Subagent"), "prompt": js_string(a.get("Prompt").unwrap_or(&Value::Null)) }),
        "schedule" => agy_schedule_input(&av, at),
        "manage_task" => {
            if js_string(a.get("Action").unwrap_or(&Value::Null)).to_lowercase() == "kill" {
                json!({ "shell_id": js_string(a.get("TaskId").unwrap_or(&Value::Null)) })
            } else {
                json!({ "bash_id": str_of(&av, "TaskId").unwrap_or("all") })
            }
        }
        "ask_question" => {
            let qs: Vec<Value> = a.get("questions").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]).iter().filter(|q| q.get("question").is_some_and(Value::is_string)).map(|q| {
                let opts: Vec<Value> = q["options"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().map(|o| {
                    let label = match o { Value::String(s) => s.clone(), o => js_string(&o["label"]) };
                    json!({ "label": label, "description": "" })
                }).collect();
                json!({ "question": q["question"], "header": "", "multiSelect": q["is_multi_select"].as_bool().unwrap_or(false), "options": opts })
            }).collect();
            json!({ "questions": qs })
        }
        _ => av,
    }
}

/// The result text of a GENERIC step: without the "Created At" and "Completed At" lines and the command frame.
fn agy_result(content: &str) -> (String, bool) {
    static A: OnceLock<Regex> = OnceLock::new();
    static B: OnceLock<Regex> = OnceLock::new();
    static C: OnceLock<Regex> = OnceLock::new();
    let text = re(&A, r"^(?:(?:Created|Completed) At: [^\n]*\n)+").replace(content, "").into_owned();
    let failed = re(&B, r"^Command exited with code (\d+)\.").captures(&text).is_some_and(|c| &c[1] != "0");
    let out = re(&C, r"^Command exited with code \d+\.\s*(?:Command output:\s*)?").replace(&text, "").trim().to_string();
    (out, failed)
}

/// The reader of an Antigravity transcript: `feed(line)` gives the chat items of one step. A PLANNER_RESPONSE holds the
/// thinking, the text and the tool calls (no ids); the GENERIC steps that follow are their results, in the order of the
/// calls. So the reader keeps the open calls: one reader for each file, from its start.
#[derive(Default)]
pub struct AgyTranscript {
    pub tasks: bool,
    open: std::collections::VecDeque<String>,
    starts: std::collections::HashMap<String, String>,
    kids: std::collections::HashMap<String, (String, String)>,
}

impl AgyTranscript {
    pub fn new(tasks: bool) -> Self {
        AgyTranscript { tasks, ..Default::default() }
    }

    pub fn feed(&mut self, line: &str) -> Vec<Value> {
        let Ok(e) = serde_json::from_str::<Value>(line) else { return vec![] };
        let Some(step) = e.get("step_index").and_then(Value::as_i64) else { return vec![] };
        let id = format!("agy{step}");
        let ts = e.get("created_at").and_then(Value::as_str).and_then(parse_ts);
        let etype = e["type"].as_str().unwrap_or("");
        let content = e.get("content").map(js_string).unwrap_or_default();
        match etype {
            "USER_INPUT" => {
                // The prompt of the user sits in <USER_REQUEST>; the rest is metadata that agy adds.
                static R: OnceLock<Regex> = OnceLock::new();
                let text = re(&R, r"<USER_REQUEST>\n?([\s\S]*?)\n?</USER_REQUEST>").captures(&content).map(|c| c[1].to_string()).unwrap_or(content.clone()).trim().to_string();
                if text.is_empty() { vec![] } else { vec![item(json!({ "id": id, "kind": "user", "text": text }), ts)] }
            }
            "PLANNER_RESPONSE" => {
                let mut items = Vec::new();
                if let Some(t) = e["thinking"].as_str().filter(|t| !t.trim().is_empty()) {
                    items.push(item(json!({ "id": format!("{id}.r"), "kind": "thinking", "text": cut(t.trim()) }), ts));
                }
                if let Some(t) = e["content"].as_str().filter(|t| !t.trim().is_empty()) {
                    items.push(item(json!({ "id": id, "kind": "text", "text": t.trim() }), ts));
                }
                for (k, c) in e["tool_calls"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().enumerate() {
                    let tid = format!("{id}.{k}");
                    let raw = str_of(c, "name").unwrap_or("tool").to_string();
                    self.open.push_back(tid.clone());
                    let input = agy_input(&raw, &c["args"], ts.unwrap_or(0));
                    let name = if raw == "manage_task" && input.get("shell_id").is_some() { "KillShell".to_string() } else { tool_name("agy", &raw) };
                    if raw == "invoke_subagent" {
                        self.starts.insert(tid.clone(), js_string(&input["description"]));
                    }
                    let shown: Map<String, Value> = input.as_object().cloned().unwrap_or_default().into_iter().map(|(a, v)| (a, if let Value::String(s) = &v { json!(cut(s)) } else { v })).collect();
                    items.push(item(json!({ "id": tid, "kind": "tool", "name": name, "input": shown }), ts));
                }
                items
            }
            "GENERIC" => {
                let Some(tool) = self.open.pop_front() else { return vec![] };
                let (text, failed) = agy_result(&content);
                let images: Vec<String> = e["media"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter_map(|m| m["uri"].as_str()).filter(|u| u.starts_with("file://")).filter_map(file_path_of).collect();
                let role = self.starts.remove(&tool);
                static R: OnceLock<Regex> = OnceLock::new();
                let child = role.as_ref().and_then(|_| re(&R, r#""conversationId":\s*"([\w-]{1,100})""#).captures(&content).map(|c| c[1].to_string()));
                if let (Some(c), Some(r)) = (&child, &role) {
                    self.kids.insert(c.clone(), (tool.clone(), r.clone()));
                }
                let shown = if text.is_empty() { js_string(e.get("error").unwrap_or(&Value::Null)) } else { text };
                let mut v = json!({ "id": id, "kind": "result", "tool": tool, "error": e["status"] == "ERROR" || failed, "text": cut(&shown), "images": images });
                if let Some(c) = child {
                    v["running"] = json!(true);
                    v["child"] = json!(c);
                }
                vec![item(v, ts)]
            }
            "ERROR_MESSAGE" => {
                let m = match &e["error"] { Value::Object(o) => o.get("message").map(js_string).unwrap_or_else(|| "Antigravity reported an error".into()), Value::Null => "Antigravity reported an error".into(), v => js_string(v) };
                vec![item(json!({ "id": id, "kind": "error", "text": cut(&m) }), ts)]
            }
            _ => {
                // A subagent: its task comes from the parent as "<SYSTEM_MESSAGE>[Message] sender=<id> content=<task>". Else a
                // SYSTEM_MESSAGE is what agy tells its model.
                static S: OnceLock<Regex> = OnceLock::new();
                let sender = if etype == "SYSTEM_MESSAGE" { re(&S, r"\[Message\][^\n]*?\bsender=([\w-]{1,100})").captures(&content).map(|c| c[1].to_string()) } else { None };
                if let Some(s) = sender {
                    if let Some((tool, role)) = self.kids.remove(&s) {
                        let mut v = json!({ "id": id, "kind": "notice", "text": format!("{role} reported back"), "tool": tool });
                        if let Some(t) = ts {
                            v["ts"] = json!(t);
                        }
                        return vec![v];
                    }
                }
                if self.tasks && etype == "SYSTEM_MESSAGE" {
                    static T: OnceLock<Regex> = OnceLock::new();
                    let text = re(&T, r"content=([\s\S]*?)\n?</SYSTEM_MESSAGE>").captures(&content).map(|c| c[1].trim().to_string()).unwrap_or_default();
                    return if text.is_empty() { vec![] } else { vec![item(json!({ "id": id, "kind": "user", "text": text }), ts)] };
                }
                vec![]
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn codex(payload: Value, ty: &str) -> String {
        json!({ "timestamp": "2026-01-01T00:00:00Z", "type": ty, "payload": payload }).to_string()
    }
    fn pairs(items: &[Value], a: &str, b: &str) -> Vec<(String, String)> {
        items.iter().map(|i| (js_string(&i[a]), js_string(&i[b]))).collect()
    }
    fn p(a: &str, b: &str) -> (String, String) {
        (a.into(), b.into())
    }

    #[test]
    fn codex_messages_reasoning_command_and_output() {
        let user = codex_items(&codex(json!({ "type": "message", "role": "user", "content": [{ "type": "input_text", "text": "hello" }] }), "response_item"));
        assert_eq!(pairs(&user, "kind", "text"), vec![p("user", "hello")]);
        // The instructions of the environment are not a chat message.
        assert!(codex_items(&codex(json!({ "type": "message", "role": "user", "content": [{ "type": "input_text", "text": "<environment_context>phone</environment_context>" }] }), "response_item")).is_empty());
        let a = codex_items(&codex(json!({ "type": "message", "role": "assistant", "content": [{ "type": "output_text", "text": "hi" }] }), "response_item"));
        assert_eq!(pairs(&a, "kind", "text"), vec![p("text", "hi")]);
        let r = codex_items(&codex(json!({ "type": "reasoning", "summary": [{ "type": "summary_text", "text": "think" }] }), "response_item"));
        assert_eq!(pairs(&r, "kind", "text"), vec![p("thinking", "think")]);
        let c = codex_items(&codex(json!({ "type": "function_call", "name": "exec_command", "arguments": json!({ "cmd": ["bash", "-lc", "ls -l"] }).to_string(), "call_id": "c1" }), "response_item"));
        assert_eq!((c[0]["kind"].clone(), c[0]["name"].clone(), c[0]["input"]["command"].clone()), (json!("tool"), json!("Bash"), json!("ls -l")));
        let out = codex_items(&codex(json!({ "type": "function_call_output", "call_id": "c1", "output": "Script completed\nWall time 0.1 seconds\nOutput:\nfile.txt" }), "response_item"));
        assert_eq!((out[0]["kind"].clone(), out[0]["text"].clone(), out[0]["error"].clone()), (json!("result"), json!("file.txt"), json!(false)));
        let bad = codex_items(&codex(json!({ "type": "function_call_output", "call_id": "c2", "output": "error: no such file" }), "response_item"));
        assert_eq!(bad[0]["error"], json!(true));
        let j = codex_items(&codex(json!({ "type": "function_call_output", "call_id": "c3", "output": json!({ "output": "bye" }).to_string() }), "response_item"));
        assert_eq!(j[0]["text"], json!("bye"));
    }

    #[test]
    fn codex_apply_patch_is_one_edit() {
        let patch = "*** Begin Patch\n*** Update File: a.txt\n-old\n+new\n*** End Patch";
        let items = codex_items(&codex(json!({ "type": "custom_tool_call", "name": "apply_patch", "input": patch, "call_id": "p1" }), "response_item"));
        assert_eq!(items[0]["kind"], json!("tool"));
        assert_eq!(items[0]["name"], json!("Edit"));
        assert_eq!(items[0]["input"]["file_path"], json!("a.txt"));
        assert_eq!(items[0]["input"]["old_string"], json!("old"));
        assert_eq!(items[0]["input"]["new_string"], json!("new"));
    }

    #[test]
    fn codex_error_event_and_broken_line() {
        let e = codex_items(&codex(json!({ "type": "error", "message": "stream error" }), "event_msg"));
        assert_eq!(pairs(&e, "kind", "text"), vec![p("error", "stream error")]);
        assert!(codex_items("{not json").is_empty());
        for l in ["null", "7", "\"x\"", "true"] {
            assert!(codex_items(l).is_empty());
        }
    }

    #[test]
    fn codex_usage_model_context_and_limits() {
        let dir = std::env::temp_dir().join(format!("hist-cu-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("rollout-x.jsonl");
        let ctx = json!({ "type": "turn_context", "payload": { "model": "gpt-5-codex", "effort": "medium" } });
        let tok = json!({ "type": "event_msg", "payload": { "type": "token_count",
            "info": { "model_context_window": 200000, "last_token_usage": { "total_tokens": 50000 } },
            "rate_limits": { "primary": { "used_percent": 12.5, "window_minutes": 300, "resets_at": 100 }, "secondary": { "used_percent": 40, "window_minutes": 10080, "resets_at": 200 } } } });
        std::fs::write(&file, format!("{ctx}\n{tok}")).unwrap();
        let u = codex_usage(&file).unwrap();
        assert_eq!(u["model"], json!("gpt-5-codex"));
        assert_eq!(u["modelId"], json!("gpt-5-codex"));
        assert_eq!(u["effort"], json!("medium"));
        assert_eq!(u["context"]["used_percentage"], json!(25.0));
        assert_eq!(u["fiveHour"], json!({ "used_percentage": 12.5, "resets_at": 100 }));
        assert_eq!(u["sevenDay"], json!({ "used_percentage": 40, "resets_at": 200 }));
        assert_eq!(u["windows"], json!([]));
        // A plan with another window (30 days on the free plan) gets its own row.
        let tok2 = json!({ "type": "event_msg", "payload": { "type": "token_count", "info": { "model_context_window": 100, "last_token_usage": { "total_tokens": 10 } },
            "rate_limits": { "primary": { "used_percent": 5, "window_minutes": 43200, "resets_at": 300 } } } });
        std::fs::write(&file, format!("{}\n{tok2}", json!({ "type": "turn_context", "payload": { "model": "m" } }))).unwrap();
        assert_eq!(codex_usage(&file).unwrap()["windows"], json!([{ "label": "30 days", "used_percentage": 5, "resets_at": 300 }]));
        assert!(codex_usage(&dir.join("missing.jsonl")).is_none());
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn codex_image_is_an_image_item() {
        let line = json!({ "timestamp": "2026-10-31T12:52:26.017Z", "type": "response_item", "payload": { "type": "message", "id": "m1", "role": "user", "content": [
            { "type": "input_text", "text": "<image name=[Image #1] path=\"/root/projects/cat.png\">" },
            { "type": "input_image", "image_url": "data:image/png;base64,AAAA" },
            { "type": "input_text", "text": "</image>" },
            { "type": "input_text", "text": "[Image #1] What animal is this?" } ] } }).to_string();
        let items = codex_items(&line);
        let got: Vec<(String, String)> = items.iter().map(|i| (js_string(&i["kind"]), js_string(if i["src"].is_null() { &i["text"] } else { &i["src"] }))).collect();
        assert_eq!(got, vec![p("image", "/root/projects/cat.png"), p("user", "[Image #1] What animal is this?")]);
    }

    #[test]
    fn codex_subagents_spawn_output_and_done() {
        let call = json!({ "type": "response_item", "payload": { "type": "function_call", "name": "multi_agent_v1.spawn_agent", "call_id": "call_s", "arguments": "{\"message\":\"Count the files\",\"agent_type\":\"explorer\"}" } }).to_string();
        assert_eq!(codex_items(&call)[0], json!({ "id": "call_s", "kind": "tool", "name": "Task", "input": { "description": "explorer", "prompt": "Count the files" } }));
        let out = json!({ "type": "response_item", "payload": { "type": "function_call_output", "call_id": "call_s", "output": "{\"agent_id\":\"0199-child\",\"nickname\":\"Ada\"}" } }).to_string();
        let s = |l: &[&str]| l.iter().map(|x| x.to_string()).collect::<Vec<_>>();
        assert_eq!(codex_spawn_id(&s(&["junk", &call, &out]), "call_s"), Some(("0199-child".into(), Some("Ada".into()))));
        assert_eq!(codex_spawn_id(&s(&[&call]), "call_s"), None);
        let bad = json!({ "type": "response_item", "payload": { "type": "function_call_output", "call_id": "call_s", "output": "{\"agent_id\":\"../x\"}" } }).to_string();
        assert_eq!(codex_spawn_id(&s(&[&bad]), "call_s"), None);
        let ev = |t: &str| json!({ "type": "event_msg", "payload": { "type": t } }).to_string();
        assert!(codex_done(&[ev("task_started"), ev("task_complete")]));
        assert!(!codex_done(&[ev("task_started"), ev("task_complete"), ev("task_started")]));
        assert!(codex_done(&[ev("task_started"), ev("turn_aborted")]));
        assert!(!codex_done(&[]));
    }

    #[test]
    fn codex_update_plan_is_a_checklist() {
        let line = json!({ "type": "response_item", "timestamp": "2026-11-24T00:00:00Z", "payload": { "type": "function_call", "name": "update_plan", "call_id": "c1",
            "arguments": json!({ "explanation": "x", "plan": [{ "step": "Read", "status": "completed" }, { "step": "Write", "status": "in_progress" }] }).to_string() } }).to_string();
        let items = codex_items(&line);
        assert_eq!(items[0]["name"], json!("TodoWrite"));
        assert_eq!(items[0]["input"]["todos"], json!([{ "content": "Read", "status": "completed" }, { "content": "Write", "status": "in_progress" }]));
    }

    #[test]
    fn opencode_chat_tool_and_result() {
        let items = opencode_items(&json!({ "messages": [
            { "type": "user", "id": "u1", "text": "\"hi\"", "time": { "created": 1 } },
            { "type": "assistant", "id": "a1", "time": { "created": 2 }, "content": [
                { "type": "text", "id": "t1", "text": "hello" },
                { "type": "tool", "id": "c1", "name": "bash", "state": { "input": { "command": "ls" }, "status": "completed", "content": [{ "type": "text", "text": "file.txt" }] }, "time": { "created": 3, "completed": 4 } } ] } ] }), false);
        let got: Vec<(String, String)> = items.iter().map(|i| (js_string(&i["kind"]), js_string(if i["text"].is_null() { &i["name"] } else { &i["text"] }))).collect();
        assert_eq!(got, vec![p("user", "hi"), p("text", "hello"), p("tool", "Bash"), p("result", "file.txt")]);
        assert_eq!(items[3]["tool"], json!("c1"));
        assert_eq!(items[3]["error"], json!(false));
    }

    #[test]
    fn opencode_done_hides_a_growing_reply() {
        let data = json!({ "messages": [
            { "id": "m1", "type": "assistant", "time": { "created": 1, "completed": 2 }, "content": [{ "type": "reasoning", "text": "think" }, { "type": "text", "text": "one" }] },
            { "id": "m2", "type": "assistant", "time": { "created": 3 }, "content": [{ "type": "text", "text": "half" }, { "type": "tool", "id": "t1", "name": "bash", "state": { "status": "running", "input": { "command": "ls" } } }] } ] });
        let kinds = |d: bool| opencode_items(&data, d).iter().map(|i| js_string(&i["kind"])).collect::<Vec<_>>();
        assert_eq!(kinds(true), vec!["thinking", "text", "tool"]);
        assert_eq!(kinds(false), vec!["thinking", "text", "text", "tool"]);
    }

    #[test]
    fn opencode_image_is_an_image_item() {
        let data = json!({ "messages": [{ "id": "msg_1", "type": "user", "time": { "created": 1 }, "text": "[Image 1] What animal?", "files": [
            { "mime": "image/png", "source": { "type": "uri", "uri": "file:///root/projects/cat.png" }, "name": "cat.png" },
            { "mime": "text/plain", "source": { "type": "uri", "uri": "file:///root/projects/a.txt" }, "name": "a.txt" } ] }] });
        let got: Vec<(String, String)> = opencode_items(&data, false).iter().map(|i| (js_string(&i["kind"]), js_string(if i["src"].is_null() { &i["text"] } else { &i["src"] }))).collect();
        assert_eq!(got, vec![p("image", "/root/projects/cat.png"), p("user", "[Image 1] What animal?")]);
    }

    #[test]
    fn cut_counts_utf16() {
        assert_eq!(cut("abc"), "abc");
        assert_eq!(cut(&"x".repeat(4001)), format!("{}\n…", "x".repeat(4000)));
    }
}
