//! The subagents of an Antigravity (agy) chat, read from the files of agy, and the numbers of a Claude Code subagent. Port of
//! agy-subagents.js and subagent-stats.js. agy writes each conversation to `<brain>/<conversation id>/.system_generated/`:
//! - `subagents/<sub id>.json`: one subagent of the chat (`{ conversationId, subagentDescriptor: { role } }`). Its state stays
//!   SUBAGENT_STATE_ALIVE after the subagent ends: the state does not say "done".
//! - `messages/<id>.json`: the messages to the conversation. The first message of a subagent comes from its parent and names
//!   the tool call that started it (`sourceMetadata.tool.toolCall.id`, the toolCallId of ACP). When a subagent ends, agy sends
//!   its parent a system message: "Subagent <sub id> has gone idle. This was the subagent's most recent response: <text>".
//! - `logs/transcript.jsonl`: the steps (SYSTEM_MESSAGE, PLANNER_RESPONSE with content, thinking and tool_calls, ERROR_MESSAGE).

use crate::util::LockExt;
use super::items::AgyTranscript;
use super::timeutil::parse_ts;
use regex::Regex;
use serde_json::{Value, json};
use std::cell::Cell;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};

/// The brain folder of agy in a home folder.
pub fn brain_of(home: &Path) -> PathBuf {
    home.join(".gemini").join("antigravity-cli").join("brain")
}

fn id_ok(s: &str) -> bool {
    static R: OnceLock<Regex> = OnceLock::new();
    R.get_or_init(|| Regex::new(r"^[0-9A-Za-z_-]{1,100}$").unwrap()).is_match(s)
}

fn generated(brain: &Path, id: &str) -> PathBuf {
    brain.join(id).join(".system_generated")
}

fn list(dir: &Path) -> Vec<String> {
    let mut v: Vec<String> = crate::util::safe_list(dir).into_iter().filter(|f| f.ends_with(".json") && f != "read.json").collect();
    v.sort();
    v
}

thread_local! {
    /// The files that this thread read from disk (the tests count them).
    static READS: Cell<usize> = const { Cell::new(0) };
}

fn read_json(file: &Path) -> Option<Value> {
    READS.with(|r| r.set(r.get() + 1));
    serde_json::from_slice(&std::fs::read(file).ok()?).ok()
}

struct Cached {
    size: u64,
    mtime: std::time::SystemTime,
    value: Value,
}

/// One cache for each scope (a parent conversation and a call kind): each call keeps only the files it used, so a deleted file
/// or folder leaves the cache.
static CACHE: Mutex<Option<HashMap<String, HashMap<PathBuf, Cached>>>> = Mutex::new(None);

/// The message and subagent files of agy never change once written, so each is read and parsed once. Size and mtime guard
/// against a rewrite. A file that does not parse (maybe half written) is not cached.
fn scoped<T>(key: String, f: impl FnOnce(&mut dyn FnMut(&Path) -> Option<Value>) -> T) -> T {
    let mut prev = CACHE.lock_ok().get_or_insert_with(HashMap::new).remove(&key).unwrap_or_default();
    let mut next: HashMap<PathBuf, Cached> = HashMap::new();
    let out = {
        let mut read = |file: &Path| -> Option<Value> {
            let st = std::fs::metadata(file).ok()?;
            let mtime = st.modified().ok()?;
            if let Some(e) = prev.remove(file) {
                if e.size == st.len() && e.mtime == mtime {
                    let v = e.value.clone();
                    next.insert(file.to_path_buf(), e);
                    return Some(v);
                }
            }
            let value = read_json(file)?;
            next.insert(file.to_path_buf(), Cached { size: st.len(), mtime, value: value.clone() });
            Some(value)
        };
        f(&mut read)
    };
    if !next.is_empty() {
        CACHE.lock_ok().get_or_insert_with(HashMap::new).insert(key, next);
    }
    out
}

const FORCE_STOP: &str = "All your subagents and background tasks have been stopped";

fn force_stop(text: &str) -> bool {
    text.to_lowercase().contains(&FORCE_STOP.to_lowercase())
}

fn str_of(v: &Value) -> String {
    match v { Value::String(s) => s.clone(), Value::Null => String::new(), o => o.to_string() }
}

/// The subagents of the agy conversation `parent`: `[{ id, role, tool, done, result }]`. `tool` is the ACP tool call id that
/// started the subagent (null: not found). `done` is true after the idle message; `result` is its last reply.
pub fn agy_subagents(parent: &str, brain: &Path) -> Vec<Value> {
    if !id_ok(parent) {
        return vec![];
    }
    scoped(format!("subs\0{}\0{parent}", brain.display()), |read| subagents_of(parent, brain, read))
}

fn subagents_of(parent: &str, brain: &Path, read: &mut dyn FnMut(&Path) -> Option<Value>) -> Vec<Value> {
    static IDLE: OnceLock<Regex> = OnceLock::new();
    let idle_re = IDLE.get_or_init(|| Regex::new(r"^Subagent ([0-9A-Za-z_-]+) has gone idle\.(?: This was the subagent's most recent response: ([\s\S]*))?").unwrap());
    let mut idle: HashMap<String, String> = HashMap::new();
    let mut stopped_at = 0i64;
    let mdir = generated(brain, parent).join("messages");
    for f in list(&mdir) {
        let Some(m) = read(&mdir.join(&f)) else { continue };
        let sender = m["sender"].as_str().unwrap_or("");
        let content = str_of(&m["content"]);
        if sender == "system" {
            if let Some(h) = idle_re.captures(&content) {
                idle.insert(h[1].to_string(), h.get(2).map(|x| x.as_str()).unwrap_or("").trim().to_string());
                continue;
            }
        }
        // agy 1.5.21+: a finished subagent sends its reply straight to the parent with sender === subagent conversationId.
        if !sender.is_empty() && sender != "system" && sender != parent && !sender.contains('/') {
            idle.insert(sender.to_string(), content.trim().to_string());
            continue;
        }
        if sender == "system" && force_stop(&content) {
            let t = m["timestamp"].as_str().and_then(parse_ts).unwrap_or(0);
            stopped_at = stopped_at.max(t);
        }
    }
    let sdir = generated(brain, parent).join("subagents");
    list(&sdir).into_iter().map(|f| {
        let s = read(&sdir.join(&f)).unwrap_or(json!({}));
        let id = s["conversationId"].as_str().filter(|x| !x.is_empty()).map(str::to_string).unwrap_or_else(|| f[..f.len() - 5].to_string());
        let (mut tool, mut started_at) = (None::<String>, 0i64);
        if id_ok(&id) {
            let cdir = generated(brain, &id).join("messages");
            for g in list(&cdir) {
                let Some(m) = read(&cdir.join(&g)) else { continue };
                if m["sender"] == json!(parent) {
                    if let Some(t) = m["sourceMetadata"]["tool"]["toolCall"]["id"].as_str().filter(|x| !x.is_empty()) {
                        tool = Some(t.to_string());
                        started_at = m["timestamp"].as_str().and_then(parse_ts).unwrap_or(0);
                        break;
                    }
                }
            }
        }
        let model = s["subagentDescriptor"]["model"].as_str().filter(|x| !x.is_empty()).or_else(|| s["model"].as_str().filter(|x| !x.is_empty())).map(str::to_string);
        let done = idle.contains_key(&id) || (stopped_at > 0 && started_at > 0 && stopped_at >= started_at);
        let mut o = json!({ "id": id, "role": s["subagentDescriptor"]["role"].as_str().filter(|x| !x.is_empty()).unwrap_or("Subagent"), "tool": tool, "done": done, "result": idle.get(&id) });
        if let Some(m) = model {
            o["model"] = json!(m);
        }
        o
    }).collect()
}

/// The steps of the subagent that tool call `tool` of the agy conversation `parent` started:
/// `{ found, title, harness, model, effort, done, items }`.
pub fn agy_subagent_steps(parent: &str, tool: &str, brain: &Path) -> Option<Value> {
    let subs = agy_subagents(parent, brain);
    // A terminal window names a call by its step (agy<step>.<n>), not by the ACP id: its result in the transcript of the
    // parent names the child.
    let term = if subs.iter().any(|s| s["tool"] == json!(tool)) { None } else { terminal_child(parent, tool, brain) };
    let found = subs.iter().find(|s| s["tool"] == json!(tool) || term.as_ref().is_some_and(|(c, _)| s["id"] == json!(c)))?;
    // A terminal writes no idle message: the report of the child to the parent ends it.
    let done = found["done"].as_bool().unwrap_or(false) || term.as_ref().is_some_and(|(_, reported)| *reported);
    let id = found["id"].as_str()?;
    let text = std::fs::read_to_string(generated(brain, id).join("logs").join("transcript.jsonl")).unwrap_or_default();
    let mut model = found["model"].as_str().map(str::to_string);
    if model.is_none() && !text.is_empty() {
        for l in text.split('\n').filter(|l| l.contains("\"model\"")) {
            if let Ok(e) = serde_json::from_str::<Value>(l) {
                if let Some(m) = e["model"].as_str().filter(|m| !m.is_empty()).or_else(|| e["metadata"]["model"].as_str().filter(|m| !m.is_empty())) {
                    model = Some(m.to_string());
                    break;
                }
            }
        }
    }
    let mut r = AgyTranscript::new(true);
    let items: Vec<Value> = text.split('\n').filter(|l| !l.is_empty()).flat_map(|l| r.feed(l)).collect();
    Some(json!({ "found": true, "title": found["role"], "harness": "antigravity", "model": model, "effort": null, "done": done, "items": items }))
}

/// `(child, reported)`: the child conversation that the call `tool` of the terminal transcript of `parent` started, and if it
/// sent its report. None: no such call or child.
fn terminal_child(parent: &str, tool: &str, brain: &Path) -> Option<(String, bool)> {
    static R: OnceLock<Regex> = OnceLock::new();
    if !R.get_or_init(|| Regex::new(r"^agy[0-9]+\.[0-9]+$").unwrap()).is_match(tool) {
        return None;
    }
    let text = std::fs::read_to_string(generated(brain, parent).join("logs").join("transcript.jsonl")).ok()?;
    let mut r = AgyTranscript::new(false);
    let (mut child, mut reported) = (None, false);
    for l in text.split('\n').filter(|l| !l.is_empty()) {
        for i in r.feed(l) {
            if i["kind"] == "result" && i["tool"] == json!(tool) {
                if let Some(c) = i["child"].as_str() {
                    child = Some(c.to_string());
                }
            }
            if i["kind"] == "notice" && i["tool"] == json!(tool) {
                reported = true;
            }
        }
    }
    child.map(|c| (c, reported))
}

fn esc(s: &str) -> String {
    s.replace('<', "‹")
}

/// The transcript line (Claude format) that ends the tab of the subagent `sub`: a task notification that names its call.
pub fn agy_end_notice(sub: &Value) -> String {
    static W: OnceLock<Regex> = OnceLock::new();
    let said = match sub["result"].as_str().filter(|s| !s.is_empty()) {
        Some(r) => format!(": {}", W.get_or_init(|| Regex::new(r"\s+").unwrap()).replace_all(r, " ").trim()),
        None => String::new(),
    };
    format!("<task-notification><tool-use-id>{}</tool-use-id><summary>{}</summary></task-notification>", str_of(&sub["tool"]), esc(&format!("{} ended{said}", str_of(&sub["role"]))))
}

/// The background tasks of the agy conversation `chat` that ended: `[{ id, status, code, result }]`. A task id is
/// "<chat>/task-<n>". agy writes one message to the conversation when a task ends (messages/*.json, sender is the task).
/// status: completed (exit 0), failed (exit not 0), stopped (canceled). Force-cancel notices yield id "*".
pub fn agy_task_ends(chat: &str, brain: &Path) -> Vec<Value> {
    if !id_ok(chat) {
        return vec![];
    }
    scoped(format!("ends\0{}\0{chat}", brain.display()), |read| {
        static END: OnceLock<Regex> = OnceLock::new();
        static HEAD: OnceLock<Regex> = OnceLock::new();
        static CODE: OnceLock<Regex> = OnceLock::new();
        let end = END.get_or_init(|| Regex::new(r#"^Task id "([^"]+)" (finished|was canceled) with result:\n?([\s\S]*?)(?:\nLog: \S+)?$"#).unwrap());
        let head = HEAD.get_or_init(|| Regex::new(r"^Command exited with code [0-9]+\.\s*(?:Command output:\s*)?").unwrap());
        let code_re = CODE.get_or_init(|| Regex::new(r"^Command exited with code ([0-9]+)").unwrap());
        let mut out = Vec::new();
        let mut stopped_at = -1i64;
        let dir = generated(brain, chat).join("messages");
        for f in list(&dir) {
            let Some(m) = read(&dir.join(&f)) else { continue };
            let Some(text) = m["content"].as_str().map(str::trim) else { continue };
            if force_stop(text) {
                stopped_at = stopped_at.max(m["timestamp"].as_str().and_then(parse_ts).unwrap_or(0));
                continue;
            }
            let Some(hit) = end.captures(text) else { continue };
            let result = head.replace(&hit[3], "").trim().to_string();
            let code = code_re.captures(&hit[3]).map(|c| c[1].to_string());
            let status = if &hit[2] == "was canceled" { "stopped" } else if code.as_deref().is_some_and(|c| c != "0") { "failed" } else { "completed" };
            out.push(json!({ "id": &hit[1], "status": status, "code": code.and_then(|c| c.parse::<i64>().ok()), "result": result }));
        }
        if stopped_at >= 0 {
            out.push(json!({ "id": "*", "status": "stopped", "code": null, "result": "", "at": stopped_at }));
        }
        out
    })
}

/// The transcript line (Claude format) that ends a background command: a task notification that names its call.
pub fn agy_task_notice(task: &Value, end: &Value) -> String {
    static W: OnceLock<Regex> = OnceLock::new();
    let cmd = W.get_or_init(|| Regex::new(r"\s+").unwrap()).replace_all(&str_of(&task["command"]), " ").trim().to_string();
    let word = match end["status"].as_str() {
        Some("stopped") => "was stopped".to_string(),
        Some("failed") => format!("failed (exit code {})", str_of(&end["code"])),
        _ => "completed".to_string(),
    };
    format!("<task-notification><tool-use-id>{}</tool-use-id><status>{}</status><summary>{}</summary></task-notification>", str_of(&task["tool"]), str_of(&end["status"]), esc(&format!("Background command \"{cmd}\" {word}")))
}

/// The numbers of one Claude Code subagent, from its transcript lines (agent-<id>.jsonl). Claude Code writes one line for each
/// content block, so one reply (message.id) can come several times: count it once. `window_of` maps a model id to its context
/// window. Returns `{ model, contextUsed, contextWindow, cacheTtl, cacheAt, input, output, cacheRead, cacheWrite, turns,
/// toolCalls, startedAt, endedAt }`; a field with no data is left out. cacheAt and the times are epoch ms.
pub fn subagent_stats(text: &str, window_of: &dyn Fn(&str) -> Option<i64>) -> Value {
    struct Reply {
        model: Option<String>,
        usage: Value,
        at: Option<i64>,
    }
    let mut order: Vec<String> = Vec::new();
    let mut replies: HashMap<String, Reply> = HashMap::new();
    let (mut started, mut ended, mut tool_calls) = (None::<i64>, None::<i64>, 0i64);
    for line in text.split('\n').filter(|l| !l.is_empty()) {
        let Ok(e) = serde_json::from_str::<Value>(line) else { continue };
        let t = e["timestamp"].as_str().and_then(parse_ts);
        if let Some(t) = t {
            started.get_or_insert(t);
            ended = Some(t);
        }
        if e["type"] != "assistant" || !e["message"]["usage"].is_object() {
            continue;
        }
        tool_calls += e["message"]["content"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter(|c| c["type"] == "tool_use").count() as i64;
        let key = e["message"]["id"].as_str().filter(|s| !s.is_empty()).or_else(|| e["uuid"].as_str()).unwrap_or("").to_string();
        if !replies.contains_key(&key) {
            order.push(key.clone());
        }
        replies.insert(key, Reply { model: e["message"]["model"].as_str().map(str::to_string), usage: e["message"]["usage"].clone(), at: t });
    }
    let n = |u: &Value, k: &str| u[k].as_f64().unwrap_or(0.0) as i64;
    let mut s = json!({ "turns": order.len(), "toolCalls": tool_calls, "input": 0, "output": 0, "cacheRead": 0, "cacheWrite": 0 });
    let (mut i, mut o, mut cr, mut cw) = (0, 0, 0, 0);
    for k in &order {
        let u = &replies[k].usage;
        i += n(u, "input_tokens");
        o += n(u, "output_tokens");
        cr += n(u, "cache_read_input_tokens");
        cw += n(u, "cache_creation_input_tokens");
    }
    s["input"] = json!(i);
    s["output"] = json!(o);
    s["cacheRead"] = json!(cr);
    s["cacheWrite"] = json!(cw);
    if let Some(last) = order.last().map(|k| &replies[k]) {
        let u = &last.usage;
        if let Some(m) = last.model.as_deref().filter(|m| !m.is_empty()) {
            s["model"] = json!(m);
        }
        let used = n(u, "input_tokens") + n(u, "cache_read_input_tokens") + n(u, "cache_creation_input_tokens");
        s["contextUsed"] = json!(used);
        if let Some(w) = last.model.as_deref().and_then(window_of).filter(|w| *w != 0) {
            s["contextWindow"] = json!(w);
        }
        if used != 0 {
            if let Some(at) = last.at {
                s["cacheTtl"] = json!(if n(&u["cache_creation"], "ephemeral_1h_input_tokens") > 0 { "1h" } else { "5m" });
                s["cacheAt"] = json!(at);
            }
        }
    }
    if let Some(st) = started {
        s["startedAt"] = json!(st);
        s["endedAt"] = json!(ended);
    }
    s
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    fn tmp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("hist-agy-{}-{name}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        fs::create_dir_all(&d).unwrap();
        d
    }
    fn put(brain: &Path, id: &str, path: &str, o: &Value) {
        let f = generated(brain, id).join(path);
        fs::create_dir_all(f.parent().unwrap()).unwrap();
        fs::write(f, match o { Value::String(s) => s.clone(), o => o.to_string() }).unwrap();
    }
    fn lines(rows: &[Value]) -> Value {
        Value::String(rows.iter().map(Value::to_string).collect::<Vec<_>>().join("\n") + "\n")
    }
    fn fixture(name: &str) -> PathBuf {
        let b = tmp(name);
        put(&b, "p", "subagents/a.json", &json!({ "conversationId": "a", "subagentDescriptor": { "typeName": "self", "role": "File Counter" }, "state": "SUBAGENT_STATE_ALIVE" }));
        put(&b, "p", "subagents/b.json", &json!({ "conversationId": "b", "subagentDescriptor": { "typeName": "self", "role": "Timer" }, "state": "SUBAGENT_STATE_ALIVE" }));
        put(&b, "a", "messages/m1.json", &json!({ "sender": "p", "recipient": "a", "content": "count", "sourceMetadata": { "tool": { "toolCall": { "id": "call_1", "name": "invoke_subagent" } } } }));
        put(&b, "a", "messages/read.json", &json!({ "m1": true }));
        put(&b, "b", "messages/m2.json", &json!({ "sender": "p", "recipient": "b", "content": "wait", "sourceMetadata": { "tool": { "toolCall": { "id": "call_2" } } } }));
        put(&b, "p", "messages/m3.json", &json!({ "sender": "system", "recipient": "p", "content": "Subagent a has gone idle. This was the subagent's most recent response: 1520 files" }));
        put(&b, "a", "logs/transcript.jsonl", &lines(&[
            json!({ "step_index": 0, "source": "SYSTEM", "type": "SYSTEM_MESSAGE", "created_at": "2026-11-17T22:43:17Z", "content": "<SYSTEM_MESSAGE>\n[Message] sender=p content=Count the files.\n</SYSTEM_MESSAGE>" }),
            json!({ "step_index": 1, "source": "SYSTEM", "type": "ERROR_MESSAGE", "error": "API error (attempt 1): 429" }),
            json!({ "step_index": 2, "source": "MODEL", "type": "PLANNER_RESPONSE", "thinking": "Plan.", "tool_calls": [{ "name": "run_command", "args": { "CommandLine": "\"find /usr/include | wc -l\"", "toolSummary": "\"Count\"" } }] }),
            json!({ "step_index": 3, "source": "MODEL", "type": "PLANNER_RESPONSE", "content": "1520 files" }),
        ]));
        b
    }

    #[test]
    fn subagents_role_tool_and_end() {
        let b = fixture("f1");
        let mut l = agy_subagents("p", &b);
        l.sort_by_key(|x| x["id"].as_str().unwrap().to_string());
        assert_eq!(l, vec![
            json!({ "id": "a", "role": "File Counter", "tool": "call_1", "done": true, "result": "1520 files" }),
            json!({ "id": "b", "role": "Timer", "tool": "call_2", "done": false, "result": null }),
        ]);
        assert!(agy_subagents("missing", &b).is_empty());
        assert!(agy_subagents("../x", &b).is_empty());
    }

    #[test]
    fn steps_of_a_subagent_as_chat_items() {
        let b = fixture("f2");
        let s = agy_subagent_steps("p", "call_1", &b).unwrap();
        assert_eq!(s["title"], json!("File Counter"));
        assert_eq!(s["done"], json!(true));
        let items = s["items"].as_array().unwrap();
        assert_eq!(items.iter().map(|i| i["kind"].as_str().unwrap()).collect::<Vec<_>>(), vec!["user", "error", "thinking", "tool", "text"]);
        assert_eq!(items[0]["text"], json!("Count the files."));
        assert_eq!((&items[3]["name"], &items[3]["input"]["command"]), (&json!("Bash"), &json!("find /usr/include | wc -l")));
        assert!(agy_subagent_steps("p", "call_x", &b).is_none());
        assert!(AgyTranscript::new(false).feed("not json").is_empty());
    }

    #[test]
    fn end_notice_names_the_call() {
        assert_eq!(agy_end_notice(&json!({ "tool": "call_1", "role": "R", "result": "a <b>\nc" })), "<task-notification><tool-use-id>call_1</tool-use-id><summary>R ended: a ‹b> c</summary></task-notification>");
        assert_eq!(agy_end_notice(&json!({ "tool": "call_1", "role": "R", "result": null })), "<task-notification><tool-use-id>call_1</tool-use-id><summary>R ended</summary></task-notification>");
    }

    #[test]
    fn a_terminal_subagent_from_start_to_message() {
        let b = fixture("f3");
        put(&b, "a", "messages/m1.json", &json!({ "sender": "p", "recipient": "a", "content": "count" })); // a terminal call has no ACP id
        put(&b, "p", "logs/transcript.jsonl", &lines(&[
            json!({ "step_index": 0, "source": "MODEL", "type": "PLANNER_RESPONSE", "tool_calls": [{ "name": "invoke_subagent", "args": { "Role": "\"File Counter\"", "Prompt": "\"Count.\"" } }] }),
            json!({ "step_index": 1, "source": "MODEL", "type": "GENERIC", "status": "DONE", "content": "Created the following subagent:\n{\n  \"conversationId\":  \"a\",\n  \"logAbsoluteUri\":  \"file:///x\"\n}" }),
            json!({ "step_index": 2, "source": "SYSTEM", "type": "SYSTEM_MESSAGE", "content": "<SYSTEM_MESSAGE>\n[Message] timestamp=2026-11-20T03:55:04Z sender=a priority=MESSAGE_PRIORITY_HIGH content=1520 files\n</SYSTEM_MESSAGE>" }),
        ]));
        let mut r = AgyTranscript::new(false);
        let rows = [
            json!({ "step_index": 0, "type": "PLANNER_RESPONSE", "tool_calls": [{ "name": "invoke_subagent", "args": { "Role": "\"File Counter\"" } }] }),
            json!({ "step_index": 1, "type": "GENERIC", "content": "Created the following subagent:\n{ \"conversationId\":  \"a\" }" }),
            json!({ "step_index": 2, "type": "SYSTEM_MESSAGE", "content": "[Message] sender=a content=done" }),
        ];
        let items: Vec<Value> = rows.iter().flat_map(|x| r.feed(&x.to_string())).collect();
        assert_eq!(items[0]["name"], json!("Task"));
        assert_eq!((&items[1]["running"], &items[1]["child"], &items[1]["tool"]), (&json!(true), &json!("a"), &json!("agy0.0")));
        assert_eq!((&items[2]["kind"], &items[2]["tool"]), (&json!("notice"), &json!("agy0.0")));
        let s = agy_subagent_steps("p", "agy0.0", &b).unwrap();
        assert_eq!(s["title"], json!("File Counter"));
        assert_eq!(s["done"], json!(true));
        assert_eq!(s["items"][0]["text"], json!("Count the files."));
        assert!(agy_subagent_steps("p", "agy9.0", &b).is_none());
    }

    #[test]
    fn direct_sender_and_force_cancel_end_subagents() {
        let b = tmp("v1521");
        put(&b, "p", "subagents/s1.json", &json!({ "conversationId": "s1", "subagentDescriptor": { "typeName": "research", "role": "Inspector" }, "state": "SUBAGENT_STATE_ALIVE" }));
        put(&b, "p", "subagents/s2.json", &json!({ "conversationId": "s2", "subagentDescriptor": { "typeName": "research", "role": "Stopped" }, "state": "SUBAGENT_STATE_ALIVE" }));
        put(&b, "s1", "messages/m1.json", &json!({ "sender": "p", "recipient": "s1", "timestamp": "2026-12-01T16:18:00Z", "sourceMetadata": { "tool": { "toolCall": { "id": "c1" } } } }));
        put(&b, "s2", "messages/m1.json", &json!({ "sender": "p", "recipient": "s2", "timestamp": "2026-12-01T16:18:00Z", "sourceMetadata": { "tool": { "toolCall": { "id": "c2" } } } }));
        put(&b, "p", "messages/r1.json", &json!({ "sender": "s1", "recipient": "p", "timestamp": "2026-12-01T16:18:30Z", "content": "Summary ready" }));
        put(&b, "p", "messages/c1.json", &json!({ "sender": "system", "recipient": "p", "timestamp": "2026-12-01T16:19:00Z", "content": "[Notice] All your subagents and background tasks have been stopped due to user force cancellation." }));
        let mut l = agy_subagents("p", &b);
        l.sort_by_key(|x| x["id"].as_str().unwrap().to_string());
        assert_eq!(l[0]["done"], json!(true));
        assert_eq!(l[0]["result"], json!("Summary ready"));
        assert_eq!(l[1]["done"], json!(true));
    }

    #[test]
    fn task_ends_and_notices() {
        let b = tmp("tasks");
        let dir = generated(&b, "chat1").join("messages");
        fs::create_dir_all(&dir).unwrap();
        let msg = |n: &str, content: &str| fs::write(dir.join(format!("{n}.json")), json!({ "id": n, "sender": "chat1/task-1", "content": content }).to_string()).unwrap();
        msg("a", "Task id \"chat1/task-1\" finished with result:\nCommand exited with code 0.\n\nCommand output:\nok\nLog: file:///x/task-1.log");
        msg("b", "Task id \"chat1/task-2\" finished with result:\nCommand exited with code 2.\n\nCommand output:\nboom\nLog: file:///x/task-2.log");
        msg("c", "Task id \"chat1/task-3\" was canceled with result:\nTool execution was canceled\nLog: file:///x/task-3.log");
        msg("d", "[Notice] All your subagents and background tasks have been stopped due to user force cancellation.");
        let mut ends = agy_task_ends("chat1", &b);
        ends.sort_by_key(|x| x["id"].as_str().unwrap().to_string());
        let got: Vec<(String, String, Value)> = ends.iter().map(|e| (e["id"].as_str().unwrap().into(), e["status"].as_str().unwrap().into(), e["code"].clone())).collect();
        assert_eq!(got, vec![("*".into(), "stopped".into(), Value::Null), ("chat1/task-1".into(), "completed".into(), json!(0)), ("chat1/task-2".into(), "failed".into(), json!(2)), ("chat1/task-3".into(), "stopped".into(), Value::Null)]);
        assert_eq!(ends[2]["result"], json!("boom"));
        let n = agy_task_notice(&json!({ "tool": "t9", "command": "make\n-j2" }), &ends[3]);
        assert!(n.contains("<tool-use-id>t9</tool-use-id><status>stopped</status><summary>Background command \"make -j2\" was stopped</summary>"));
        fs::write(dir.join("d.json"), json!({ "id": "d", "sender": "system", "timestamp": "2026-12-02T14:00:00Z", "content": "[Notice] All your subagents and background tasks have been stopped due to user force cancellation." }).to_string()).unwrap();
        let star = agy_task_ends("chat1", &b).into_iter().find(|e| e["id"] == "*").unwrap();
        assert_eq!(star["at"], json!(parse_ts("2026-12-02T14:00:00Z").unwrap()));
        assert!(agy_task_ends("../x", &b).is_empty());
    }

    #[test]
    fn each_message_file_is_read_once() {
        let b = tmp("cache");
        put(&b, "p", "subagents/s1.json", &json!({ "conversationId": "s1", "subagentDescriptor": { "role": "R" } }));
        put(&b, "s1", "messages/m1.json", &json!({ "sender": "p", "sourceMetadata": { "tool": { "toolCall": { "id": "c1" } } } }));
        put(&b, "p", "messages/a.json", &json!({ "sender": "system", "content": "hello" }));
        let reads = || READS.with(Cell::get);
        let start = reads();
        let first = agy_subagents("p", &b);
        assert_eq!(reads() - start, 3);
        let mark = reads();
        assert_eq!(agy_subagents("p", &b), first);
        assert_eq!(reads() - mark, 0);
        put(&b, "p", "messages/z.json", &json!({ "sender": "system", "content": "Subagent s1 has gone idle. This was the subagent's most recent response: ok" }));
        let mark = reads();
        let third = agy_subagents("p", &b);
        assert_eq!(reads() - mark, 1);
        assert_eq!((&third[0]["done"], &third[0]["result"]), (&json!(true), &json!("ok")));
    }

    #[test]
    fn stats_count_a_reply_once() {
        let line = |id: &str, ts: &str, usage: Value, content: Value| json!({ "type": "assistant", "timestamp": ts, "uuid": format!("u{ts}"), "message": { "id": id, "model": "claude-sonnet-5-5", "usage": usage, "content": content } }).to_string();
        let text = [
            line("m1", "2026-11-15T06:00:00.000Z", json!({ "input_tokens": 2, "output_tokens": 10, "cache_creation_input_tokens": 100, "cache_read_input_tokens": 0 }), json!([{ "type": "tool_use" }])),
            line("m1", "2026-11-15T06:00:01.000Z", json!({ "input_tokens": 2, "output_tokens": 10, "cache_creation_input_tokens": 100, "cache_read_input_tokens": 0 }), json!([{ "type": "tool_use" }])),
            line("m2", "2026-11-15T06:01:00.000Z", json!({ "input_tokens": 3, "output_tokens": 20, "cache_creation_input_tokens": 5, "cache_read_input_tokens": 100 }), json!([])),
            "not json".to_string(),
        ].join("\n");
        let s = subagent_stats(&text, &|_| Some(200000));
        assert_eq!(s["turns"], json!(2));
        assert_eq!(s["toolCalls"], json!(2));
        assert_eq!(s["output"], json!(30));
        assert_eq!(s["contextUsed"], json!(108));
        assert_eq!(s["contextWindow"], json!(200000));
        assert_eq!(s["cacheTtl"], json!("5m"));
        assert_eq!(s["cacheAt"], json!(parse_ts("2026-11-15T06:01:00.000Z").unwrap()));
        assert_eq!(s["endedAt"].as_i64().unwrap() - s["startedAt"].as_i64().unwrap(), 60000);
    }

    #[test]
    fn stats_of_an_empty_transcript() {
        let s = subagent_stats("", &|_| None);
        assert_eq!(s["turns"], json!(0));
        assert!(s.get("model").is_none());
        assert!(s.get("contextUsed").is_none());
    }
}
