//! Antigravity: its transcript (brain/<id>/.system_generated/logs/transcript.jsonl) as chat items, its usage JSON, and the
//! subagents and background tasks of a chat read from the files of agy. Port of agy.js and agy-subagents.js. Pure apart
//! from the file reads.

use super::jsx::{cut, decode_uri_component, jstr, jstr0, now_ms, parse_date, truthy};
use super::presets::{agy_schedule_input, tool_name};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::cell::RefCell;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};
use std::time::SystemTime;

/// The usage of `agy -p "/usage" --output-format json`: the card shape and the plan limits shape (used_percentage 0..100,
/// resets_at unix seconds). `{ ok: false, error }` on invalid or empty JSON.
pub fn agy_usage_json(text: &str) -> Value {
    let raw = text.trim();
    // agy may print spinner/warnings before the JSON line; take the last JSON object line.
    let line = raw.lines().rev().find(|l| l.trim().starts_with('{')).unwrap_or(raw);
    let Ok(doc) = serde_json::from_str::<Value>(line) else { return json!({ "ok": false, "error": "Could not read agy usage JSON" }) };
    if truthy(&doc["status"]) && doc["status"] != "SUCCESS" {
        let e = [&doc["error"], &doc["response"]].into_iter().find(|v| truthy(v)).map(jstr).unwrap_or_else(|| "agy usage failed".into());
        return json!({ "ok": false, "error": e });
    }
    let Some(groups) = doc["command"]["data"]["groups"].as_array().filter(|g| !g.is_empty()) else { return json!({ "ok": false, "error": "No usage groups returned" }) };
    let fmt_reset = |iso: &Value| -> (i64, String) {
        let ms = parse_date(&jstr0(iso));
        match ms {
            Some(ms) if ms > 86_400_000 => {
                let diff = ((ms - now_ms()) / 60_000).max(0);
                let (d, h, m) = (diff / 1440, diff % 1440 / 60, diff % 60);
                let rel = if d > 0 { format!("{d}d {h}h") } else if h > 0 { format!("{h}h {m}m") } else { format!("{m}m") };
                (ms.div_euclid(1000), format!("Refreshes in {rel}"))
            }
            _ => (0, "Quota available".into()),
        }
    };
    let (mut five_hour, mut seven_day, mut windows) = (Value::Null, Value::Null, Vec::new());
    let mut out_groups = Vec::new();
    for g in groups {
        let gname = if truthy(&g["name"]) { jstr(&g["name"]) } else { "Models".into() };
        let is_gemini = gname.to_lowercase().contains("gemini");
        let short = if is_gemini { "Gemini".to_string() } else if gname.to_lowercase().contains("claude") { "Claude/GPT".into() } else { gname.clone() };
        let mut limits = Vec::new();
        for b in g["buckets"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
            let rem = if b["remaining_fraction"].is_null() { 1.0 } else { super::jsx::jnum0(&b["remaining_fraction"]) }.clamp(0.0, 1.0);
            let pct_left = (rem * 1000.0).round() / 10.0;
            let used_pct = ((1.0 - rem) * 1000.0).round() / 10.0;
            let (resets_at, note) = fmt_reset(&b["reset_time"]);
            let win = jstr0(&b["window"]);
            let name = if truthy(&b["name"]) { jstr(&b["name"]) } else { "Limit".into() };
            let label = match win.as_str() {
                "5h" => "5 hours".to_string(),
                "weekly" => "7 days".into(),
                _ => name.strip_suffix("Remaining").map(|n| n.trim_end().to_string()).unwrap_or(name),
            };
            let lim = json!({ "used_percentage": used_pct, "resets_at": resets_at });
            if is_gemini && win == "5h" {
                five_hour = lim;
            } else if is_gemini && win == "weekly" {
                seven_day = lim;
            } else {
                let w = match win.as_str() { "5h" => "5h".to_string(), "weekly" => "7d".into(), _ => label.clone() };
                let mut o = json!({ "label": format!("{short} {w}") });
                if let (Some(o), Some(l)) = (o.as_object_mut(), lim.as_object()) { o.extend(l.clone()); }
                windows.push(o);
            }
            limits.push(json!({ "label": label, "pct": pct_left, "note": note }));
        }
        out_groups.push(json!({ "name": gname, "limits": limits }));
    }
    json!({ "ok": true, "account": "", "groups": out_groups, "fiveHour": five_hour, "sevenDay": seven_day, "windows": windows })
}

/// An argument value of the Antigravity transcript is JSON text ("\"ls -la\"", "[{...}]"): the value it holds, else the text.
fn agy_arg(v: &Value) -> Value {
    match v.as_str() {
        Some(s) if s.starts_with(['"', '[', '{']) => serde_json::from_str(s).unwrap_or_else(|_| v.clone()),
        _ => v.clone(),
    }
}

/// The input of an Antigravity tool call in the field names of the app cards.
fn agy_input(name: &str, args: &Value, at: f64) -> Value {
    let a: Map<String, Value> = args.as_object().into_iter().flatten().map(|(k, v)| (k.clone(), agy_arg(v))).collect();
    let a = Value::Object(a);
    let path = [&a["AbsolutePath"], &a["Path"], &a["path"]].into_iter().find(|v| !v.is_null()).cloned().unwrap_or(Value::Null);
    let s0 = |v: &Value| jstr0(v);
    match name {
        "run_command" => {
            let cmd = if !a["CommandLine"].is_null() { &a["CommandLine"] } else { &a["command"] };
            let mut o = json!({ "command": s0(cmd) });
            if truthy(&a["toolSummary"]) { o["description"] = json!(jstr(&a["toolSummary"])); }
            o
        }
        "read_file" => json!({ "file_path": s0(&path) }),
        "write_file" => json!({ "file_path": s0(&path), "content": s0(&a["Content"]) }),
        "search_web" => json!({ "query": if !a["query"].is_null() { s0(&a["query"]) } else { s0(&a["Query"]) } }),
        "invoke_subagent" => json!({ "description": if truthy(&a["Role"]) { jstr(&a["Role"]) } else { "Subagent".into() }, "prompt": s0(&a["Prompt"]) }),
        "schedule" => agy_schedule_input(&a, at),
        "manage_task" => {
            if jstr0(&a["Action"]).to_lowercase() == "kill" { json!({ "shell_id": s0(&a["TaskId"]) }) } else { json!({ "bash_id": if truthy(&a["TaskId"]) { jstr(&a["TaskId"]) } else { "all".into() } }) }
        }
        "ask_question" => {
            let qs: Vec<Value> = a["questions"].as_array().map(|q| q.as_slice()).unwrap_or(&[]).iter().filter(|q| q["question"].is_string()).map(|q| {
                let options: Vec<Value> = q["options"].as_array().map(|o| o.as_slice()).unwrap_or(&[]).iter()
                    .map(|o| json!({ "label": if o.is_string() { jstr(o) } else { s0(&o["label"]) }, "description": "" })).collect();
                json!({ "question": q["question"], "header": "", "multiSelect": truthy(&q["is_multi_select"]), "options": options })
            }).collect();
            json!({ "questions": qs })
        }
        _ => a,
    }
}

static AT_LINES: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(?:(?:Created|Completed) At: [^\n]*\n)+").unwrap());
static EXIT_CODE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^Command exited with code ([0-9]+)\.").unwrap());
static USER_REQUEST: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"<USER_REQUEST>\n?([\s\S]*?)\n?</USER_REQUEST>").unwrap());
static CHILD_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#""conversationId":\s*"([A-Za-z0-9_-]{1,100})""#).unwrap());
static SENDER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\[Message\][^\n]*?\bsender=([A-Za-z0-9_-]{1,100})").unwrap());
static TASK_CONTENT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"content=([\s\S]*?)\n?</SYSTEM_MESSAGE>").unwrap());

/// The result text of a GENERIC step: without the "Created At" and "Completed At" lines and the command frame. (text, failed)
fn agy_result(content: &str) -> (String, bool) {
    let text = AT_LINES.replace(content, "").into_owned();
    let failed = EXIT_CODE.captures(&text).is_some_and(|c| &c[1] != "0");
    (super::pure::strip_exit_frame(&text), failed)
}

/// The reader of an Antigravity transcript (agy 1.5.13): `feed(line)` returns the chat items of one step. A PLANNER_RESPONSE
/// holds the thinking, the text and the tool calls (no ids); the GENERIC steps that follow are their results, in the order of
/// the calls. So the reader keeps the open calls: one reader for each file, from its start. A subagent (invoke_subagent) runs
/// on in the background: its result names the child, and the first message of the child to this chat ends its tab.
pub struct AgyTranscript {
    tasks: bool,
    /// The ids of the calls with no result yet, oldest first.
    open: Vec<String>,
    /// Tool id -> role, for the invoke_subagent calls with no result yet.
    starts: HashMap<String, String>,
    /// Child conversation id -> (tool, role).
    kids: HashMap<String, (String, String)>,
}

pub fn agy_transcript(tasks: bool) -> AgyTranscript {
    AgyTranscript { tasks, open: vec![], starts: HashMap::new(), kids: HashMap::new() }
}

impl AgyTranscript {
    pub fn feed(&mut self, line: &str) -> Vec<Value> {
        let Ok(e) = serde_json::from_str::<Value>(line) else { return vec![] };
        let Some(step) = e["step_index"].as_f64().filter(|f| f.fract() == 0.0) else { return vec![] };
        let id = format!("agy{}", step as i64);
        let ts = parse_date(&jstr0(&e["created_at"])).filter(|t| *t != 0);
        let with_ts = |mut o: Value| { if let Some(t) = ts { o["ts"] = json!(t); } o };
        let kind = e["type"].as_str().unwrap_or("");
        if kind == "USER_INPUT" {
            // The prompt of the user sits in <USER_REQUEST>; the rest is metadata that agy adds.
            let c = jstr0(&e["content"]);
            let text = USER_REQUEST.captures(&c).map(|m| m[1].to_string()).unwrap_or(c);
            let text = text.trim();
            return if text.is_empty() { vec![] } else { vec![with_ts(json!({ "id": id, "kind": "user", "text": text }))] };
        }
        if kind == "PLANNER_RESPONSE" {
            let mut items = Vec::new();
            if let Some(t) = e["thinking"].as_str().filter(|t| !t.trim().is_empty()) {
                items.push(with_ts(json!({ "id": format!("{id}.r"), "kind": "thinking", "text": cut(t.trim()) })));
            }
            if let Some(t) = e["content"].as_str().filter(|t| !t.trim().is_empty()) {
                items.push(with_ts(json!({ "id": id, "kind": "text", "text": t.trim() })));
            }
            for (k, c) in e["tool_calls"].as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().enumerate() {
                let tid = format!("{id}.{k}");
                let raw = if truthy(&c["name"]) { jstr(&c["name"]) } else { "tool".into() };
                self.open.push(tid.clone());
                let input = agy_input(&raw, &c["args"], ts.unwrap_or(0) as f64);
                let name = if raw == "manage_task" && input.get("shell_id").is_some() { "KillShell".to_string() } else { tool_name("agy", &raw) };
                if raw == "invoke_subagent" { self.starts.insert(tid.clone(), jstr0(&input["description"])); }
                let cut_input: Map<String, Value> = input.as_object().into_iter().flatten().map(|(a, v)| (a.clone(), v.as_str().map(|s| json!(cut(s))).unwrap_or_else(|| v.clone()))).collect();
                items.push(with_ts(json!({ "id": tid, "kind": "tool", "name": name, "input": cut_input })));
            }
            return items;
        }
        if kind == "GENERIC" {
            if self.open.is_empty() { return vec![]; }
            let tool = self.open.remove(0);
            let content = jstr0(&e["content"]);
            let (text, failed) = agy_result(&content);
            let images: Vec<String> = e["media"].as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter()
                .map(|m| jstr0(&m["uri"])).filter(|u| u.starts_with("file://")).map(|u| decode_uri_component(&u[7..])).collect();
            let role = self.starts.remove(&tool);
            let child = role.as_ref().and_then(|_| CHILD_ID.captures(&content)).map(|c| c[1].to_string());
            if let (Some(c), Some(r)) = (&child, &role) { self.kids.insert(c.clone(), (tool.clone(), r.clone())); }
            let shown = if text.is_empty() { jstr0(&e["error"]) } else { text };
            let mut o = json!({ "id": id, "kind": "result", "tool": tool, "error": e["status"] == "ERROR" || failed, "text": cut(&shown), "images": images });
            if let Some(c) = child { o["running"] = json!(true); o["child"] = json!(c); }
            return vec![with_ts(o)];
        }
        if kind == "ERROR_MESSAGE" {
            let msg = if truthy(&e["error"]["message"]) { jstr(&e["error"]["message"]) } else if truthy(&e["error"]) { jstr(&e["error"]) } else { "Antigravity reported an error".into() };
            return vec![with_ts(json!({ "id": id, "kind": "error", "text": cut(&msg) }))];
        }
        // `tasks` (a subagent): its task comes from the parent as "<SYSTEM_MESSAGE>[Message] sender=<id> content=<task>". Else
        // a SYSTEM_MESSAGE is what agy tells its model.
        let content = jstr0(&e["content"]);
        let sender = if kind == "SYSTEM_MESSAGE" { SENDER.captures(&content).map(|c| c[1].to_string()) } else { None };
        if let Some(s) = sender.filter(|s| self.kids.contains_key(s)) {
            let (tool, role) = self.kids.remove(&s).unwrap_or_default();
            return vec![with_ts(json!({ "id": id, "kind": "notice", "text": format!("{role} reported back"), "tool": tool }))];
        }
        if self.tasks && kind == "SYSTEM_MESSAGE" {
            let text = TASK_CONTENT.captures(&content).map(|c| c[1].trim().to_string()).filter(|t| !t.is_empty());
            return text.map(|t| vec![with_ts(json!({ "id": id, "kind": "user", "text": t }))]).unwrap_or_default();
        }
        vec![]
    }
}

// ---- the subagents and background tasks of an agy chat, from the files of agy -------------------------------------------

/// `~/.gemini/antigravity-cli/brain` of `home`.
pub fn agy_brain(home: &Path) -> PathBuf {
    home.join(".gemini").join("antigravity-cli").join("brain")
}

fn valid_id(s: &str) -> bool {
    (1..=100).contains(&s.len()) && s.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

static IDLE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^Subagent ([A-Za-z0-9_-]+) has gone idle\.(?: This was the subagent's most recent response: ([\s\S]*))?").unwrap());
static TASK_END: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"^Task id "([^"]+)" (finished|was canceled) with result:\n?([\s\S]*?)(?:\nLog: \S+)?$"#).unwrap());
static FORCE_STOP: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)All your subagents and background tasks have been stopped").unwrap());

fn gen_dir(brain: &Path, id: &str) -> PathBuf {
    brain.join(id).join(".system_generated")
}

/// The `.json` files of a folder, except read.json, sorted.
fn list_json(dir: &Path) -> Vec<String> {
    let mut v: Vec<String> = crate::util::safe_list(dir).into_iter().filter(|f| f.ends_with(".json") && f != "read.json").collect();
    v.sort();
    v
}

thread_local! {
    /// Reads of agy files on this thread (the tests count them).
    pub static READS: RefCell<usize> = const { RefCell::new(0) };
}

type CacheEntry = (u64, Option<SystemTime>, Value);
static CACHE: LazyLock<Mutex<HashMap<String, HashMap<PathBuf, CacheEntry>>>> = LazyLock::new(|| Mutex::new(HashMap::new()));

fn read_json_file(file: &Path) -> Option<Value> {
    READS.with(|r| *r.borrow_mut() += 1);
    serde_json::from_slice(&std::fs::read(file).ok()?).ok()
}

/// The message and subagent files of agy never change once written, so each is read and parsed once. One cache per scope (a
/// parent conversation and a call kind): each call keeps only the files it used, so a deleted file or folder leaves the cache.
/// Size and mtime guard against a rewrite. A file that does not parse (maybe half written) is not cached.
fn scoped<T>(key: String, f: impl FnOnce(&mut dyn FnMut(&Path) -> Option<Value>) -> T) -> T {
    let prev = CACHE.lock().ok().and_then(|c| c.get(&key).cloned()).unwrap_or_default();
    let mut next: HashMap<PathBuf, CacheEntry> = HashMap::new();
    let mut read = |file: &Path| -> Option<Value> {
        let st = std::fs::metadata(file).ok()?;
        let mtime = st.modified().ok();
        if let Some(e) = prev.get(file).filter(|e| e.0 == st.len() && e.1 == mtime) {
            next.insert(file.to_path_buf(), e.clone());
            return Some(e.2.clone());
        }
        let v = read_json_file(file)?;
        next.insert(file.to_path_buf(), (st.len(), mtime, v.clone()));
        Some(v)
    };
    let out = f(&mut read);
    if let Ok(mut c) = CACHE.lock() {
        if next.is_empty() { c.remove(&key); } else { c.insert(key, next); }
    }
    out
}

/// One subagent of an agy chat.
#[derive(Debug, Clone, PartialEq)]
pub struct Subagent {
    pub id: String,
    pub role: String,
    /// The ACP tool call id that started the subagent (None: not found).
    pub tool: Option<String>,
    /// True after the idle message.
    pub done: bool,
    /// Its last reply.
    pub result: Option<String>,
    pub model: Option<String>,
}

/// The subagents of the agy conversation `parent`.
pub fn agy_subagents(parent: &str, brain: &Path) -> Vec<Subagent> {
    if !valid_id(parent) { return vec![]; }
    scoped(format!("subs\0{}\0{parent}", brain.display()), |json| subagents_of(parent, brain, json))
}

fn subagents_of(parent: &str, brain: &Path, json: &mut dyn FnMut(&Path) -> Option<Value>) -> Vec<Subagent> {
    let mut idle: HashMap<String, String> = HashMap::new();
    let mut stopped_at = 0i64;
    let mdir = gen_dir(brain, parent).join("messages");
    for f in list_json(&mdir) {
        let Some(m) = json(&mdir.join(&f)) else { continue };
        let content = jstr0(&m["content"]);
        if m["sender"] == "system" {
            if let Some(h) = IDLE.captures(&content) {
                idle.insert(h[1].to_string(), h.get(2).map(|x| x.as_str().trim().to_string()).unwrap_or_default());
                continue;
            }
        }
        // agy 1.5.21+: a finished subagent sends its reply straight to the parent with sender === subagent conversationId.
        if truthy(&m["sender"]) && m["sender"] != "system" && m["sender"] != parent && !jstr(&m["sender"]).contains('/') {
            idle.insert(jstr(&m["sender"]), content.trim().to_string());
            continue;
        }
        if m["sender"] == "system" && FORCE_STOP.is_match(&content) {
            let t = parse_date(&jstr0(&m["timestamp"])).unwrap_or(0);
            if t > stopped_at { stopped_at = t; }
        }
    }
    let sdir = gen_dir(brain, parent).join("subagents");
    list_json(&sdir).into_iter().map(|f| {
        let s = json(&sdir.join(&f)).unwrap_or(Value::Null);
        let id = if truthy(&s["conversationId"]) { jstr(&s["conversationId"]) } else { f[..f.len() - 5].to_string() };
        let (mut tool, mut started_at) = (None, 0i64);
        if valid_id(&id) {
            let cdir = gen_dir(brain, &id).join("messages");
            for g in list_json(&cdir) {
                let m = json(&cdir.join(&g)).unwrap_or(Value::Null);
                if m["sender"] == parent && truthy(&m["sourceMetadata"]["tool"]["toolCall"]["id"]) {
                    tool = Some(jstr(&m["sourceMetadata"]["tool"]["toolCall"]["id"]));
                    started_at = parse_date(&jstr0(&m["timestamp"])).unwrap_or(0);
                    break;
                }
            }
        }
        let model = [&s["subagentDescriptor"]["model"], &s["model"]].into_iter().find(|v| truthy(v)).map(jstr);
        let done = idle.contains_key(&id) || (stopped_at > 0 && started_at > 0 && stopped_at >= started_at);
        Subagent {
            role: if truthy(&s["subagentDescriptor"]["role"]) { jstr(&s["subagentDescriptor"]["role"]) } else { "Subagent".into() },
            result: idle.get(&id).cloned(), id, tool, done, model,
        }
    }).collect()
}

/// The steps of the subagent that tool call `tool` of the agy conversation `parent` started.
#[derive(Debug, Clone, PartialEq)]
pub struct SubagentSteps {
    pub title: String,
    pub harness: &'static str,
    pub model: Option<String>,
    pub done: bool,
    pub items: Vec<Value>,
}

pub fn agy_subagent_steps(parent: &str, tool: &str, brain: &Path) -> Option<SubagentSteps> {
    let subs = agy_subagents(parent, brain);
    // A terminal window names a call by its step (agy<step>.<n>), not by the ACP id: its result in the transcript of the parent
    // names the child.
    let term = if subs.iter().any(|s| s.tool.as_deref() == Some(tool)) { None } else { terminal_child(parent, tool, brain) };
    let found = subs.iter().find(|s| s.tool.as_deref() == Some(tool) || term.as_ref().is_some_and(|t| s.id == t.0))?.clone();
    // A terminal writes no idle message: the report of the child to the parent ends it.
    let done = found.done || term.as_ref().is_some_and(|t| t.1);
    let text = std::fs::read_to_string(gen_dir(brain, &found.id).join("logs").join("transcript.jsonl")).unwrap_or_default();
    let mut model = found.model.clone();
    if model.is_none() {
        for l in text.split('\n').filter(|l| l.contains("\"model\"")) {
            let Ok(e) = serde_json::from_str::<Value>(l) else { continue };
            if let Some(m) = [&e["model"], &e["metadata"]["model"]].into_iter().find(|v| truthy(v)).and_then(Value::as_str) { model = Some(m.to_string()); break; }
        }
    }
    let mut r = agy_transcript(true);
    let items = text.split('\n').filter(|l| !l.is_empty()).flat_map(|l| r.feed(l)).collect();
    Some(SubagentSteps { title: found.role, harness: "antigravity", model, done, items })
}

/// (child, reported): the child conversation that the call `tool` of the terminal transcript of `parent` started, and if it
/// sent its report. None: no such call or child.
fn terminal_child(parent: &str, tool: &str, brain: &Path) -> Option<(String, bool)> {
    let ok = tool.strip_prefix("agy").and_then(|r| r.split_once('.')).is_some_and(|(a, b)| !a.is_empty() && !b.is_empty() && a.chars().all(|c| c.is_ascii_digit()) && b.chars().all(|c| c.is_ascii_digit()));
    if !ok { return None; }
    let text = std::fs::read_to_string(gen_dir(brain, parent).join("logs").join("transcript.jsonl")).ok()?;
    let mut r = agy_transcript(false);
    let (mut child, mut reported) = (None, false);
    for l in text.split('\n').filter(|l| !l.is_empty()) {
        for i in r.feed(l) {
            if i["kind"] == "result" && i["tool"] == tool && truthy(&i["child"]) { child = Some(jstr(&i["child"])); }
            if i["kind"] == "notice" && i["tool"] == tool { reported = true; }
        }
    }
    child.map(|c| (c, reported))
}

fn esc(s: &str) -> String {
    s.replace('<', "‹")
}

fn squash(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// The transcript line (Claude format) that ends the tab of the subagent: a task notification that names its call.
pub fn agy_end_notice(tool: &str, role: &str, result: Option<&str>) -> String {
    let said = result.filter(|r| !r.is_empty()).map(|r| format!(": {}", squash(r))).unwrap_or_default();
    format!("<task-notification><tool-use-id>{tool}</tool-use-id><summary>{}</summary></task-notification>", esc(&format!("{role} ended{said}")))
}

/// A background task of agy that ended.
#[derive(Debug, Clone, PartialEq)]
pub struct TaskEnd {
    /// The task id, or "*" for a force-cancel notice.
    pub id: String,
    /// completed (exit 0), failed (exit not 0), stopped (canceled).
    pub status: &'static str,
    pub code: Option<i64>,
    pub result: String,
    /// The time of a force-cancel notice (ms), 0 when it has none.
    pub at: Option<i64>,
}

/// The background tasks of the agy conversation `chat` that ended. A task id is "<chat>/task-<n>". agy writes one message to
/// the conversation when a task ends (messages/*.json). Force-cancel notices yield id "*".
pub fn agy_task_ends(chat: &str, brain: &Path) -> Vec<TaskEnd> {
    if !valid_id(chat) { return vec![]; }
    scoped(format!("ends\0{}\0{chat}", brain.display()), |json| {
        let mut out = Vec::new();
        let mut stopped_at = -1i64;
        let mdir = gen_dir(brain, chat).join("messages");
        for f in list_json(&mdir) {
            let Some(m) = json(&mdir.join(&f)) else { continue };
            let Some(content) = m["content"].as_str() else { continue };
            let text = content.trim();
            if FORCE_STOP.is_match(text) {
                let t = parse_date(&jstr0(&m["timestamp"])).unwrap_or(0);
                if t > stopped_at { stopped_at = t; }
                continue;
            }
            let Some(hit) = TASK_END.captures(text) else { continue };
            let body = &hit[3];
            let result = super::pure::strip_exit_frame(body);
            let code = EXIT_CODE.captures(body).and_then(|c| c[1].parse::<i64>().ok());
            let status = if &hit[2] == "was canceled" { "stopped" } else if code.is_some_and(|c| c != 0) { "failed" } else { "completed" };
            out.push(TaskEnd { id: hit[1].to_string(), status, code, result, at: None });
        }
        if stopped_at >= 0 { out.push(TaskEnd { id: "*".into(), status: "stopped", code: None, result: String::new(), at: Some(stopped_at) }); }
        out
    })
}

/// The transcript line (Claude format) that ends a background command: a task notification that names its call.
pub fn agy_task_notice(tool: &str, command: &str, end: &TaskEnd) -> String {
    let cmd = squash(command);
    let word = match end.status { "stopped" => "was stopped".to_string(), "failed" => format!("failed (exit code {})", end.code.map(|c| c.to_string()).unwrap_or_else(|| "null".into())), _ => "completed".into() };
    format!("<task-notification><tool-use-id>{tool}</tool-use-id><status>{}</status><summary>{}</summary></task-notification>", end.status, esc(&format!("Background command \"{cmd}\" {word}")))
}

#[cfg(test)]
mod tests;
