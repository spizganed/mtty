//! Chat-only pi and Oh My Pi: a bridge between `pi --mode rpc` (or `omp --mode rpc`) and mttyd. Facts: docs/PI-RPC.md.
//! Run as `mttyd pi-bridge`. mttyd talks to it as it talks to `claude -p --input-format stream-json --output-format
//! stream-json`: user messages and control requests in on stdin, stream events out on stdout. The chat itself is the session
//! file that pi writes to --session-dir, the same store as in the terminal: mttyd reads it (`pi_items`), so the bridge writes no
//! transcript. The stream carries the live text, the busy state, the usage, the turn ends and the dialogs of pi extensions.
//!
//! Env: MTTY_PI_SCRIPT (omp.sh or pimono.sh, required), MTTY_PI_SESSIONS (the session folder, required), MTTY_PI_MODEL
//! (provider/model), MTTY_PI_THINKING (a thinking level), MTTY_PI_CONTINUE=1 (go on with the newest session),
//! MTTY_TRANSCRIPT_DIR (the notes: the replies of the bridge to its own slash commands, <dir>/<session id>.jsonl, as the ACP
//! bridge writes them), MTTY_PI_START_MS (how long to wait for pi to answer get_state, default 30000).

use base64::Engine;
use indexmap::IndexMap;
use regex::Regex;
use serde_json::{Map, Value, json};
use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::io::{BufRead, Write};
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::LazyLock;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::process::Command;
use tokio::sync::{Notify, mpsc, oneshot, watch};
use tokio::task::spawn_local;

#[cfg(test)]
mod tests;

/// The thinking levels of pi (set_thinking_level).
pub const PI_LEVELS: [&str; 7] = ["off", "minimal", "low", "medium", "high", "xhigh", "max"];

/// The slash commands of a chat-only pi window that the bridge answers (the TUI commands of pi do not run in RPC mode).
pub const SLASH: [(&str, &str); 5] = [
    ("model", "Show or change the model"),
    ("new", "Start a new conversation"),
    ("compact", "Summarise the conversation to free context"),
    ("status", "Show the model and the session"),
    ("help", "Show the commands"),
];

fn truthy(v: &Value) -> bool {
    crate::util::is_truthy(v)
}

/// `String(v)` for the values pi sends (strings, numbers).
fn jstr(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Null => "null".into(),
        o => o.to_string(),
    }
}

fn or_null(v: &Option<String>) -> &str {
    v.as_deref().unwrap_or("null")
}

/// (provider, model id) of "provider/model" (the model id can hold more slashes), or None.
pub fn model_ref(name: &str) -> Option<(String, String)> {
    let s = name.trim();
    let at = s.find('/')?;
    (at > 0 && at < s.len() - 1).then(|| (s[..at].to_string(), s[at + 1..].to_string()))
}

/// "provider/model" of a pi Model object, or None.
pub fn model_name(m: &Value) -> Option<String> {
    (truthy(&m["provider"]) && truthy(&m["id"])).then(|| format!("{}/{}", jstr(&m["provider"]), jstr(&m["id"])))
}

/// The pi images of the content of a user message (the app sends image blocks with the path of its kept copy).
pub fn images_of(content: &Value, read: &dyn Fn(&str) -> std::io::Result<Vec<u8>>) -> Vec<Value> {
    let mut out = vec![];
    for b in content.as_array().into_iter().flatten() {
        if b["type"] != "image" {
            continue;
        }
        let src = &b["source"];
        let data = if src["type"] == "path" && truthy(&src["path"]) {
            read(&jstr(&src["path"])).ok().map(|d| Value::String(base64::engine::general_purpose::STANDARD.encode(d)))
        } else if src["type"] == "base64" {
            Some(src["data"].clone())
        } else {
            None
        };
        if let Some(data) = data.filter(truthy) {
            let mime = if truthy(&src["media_type"]) { src["media_type"].clone() } else { json!("image/png") };
            out.push(json!({ "type": "image", "data": data, "mimeType": mime }));
        }
    }
    out
}

/// The text of the content of a user message.
pub fn text_of(content: &Value) -> String {
    match content {
        Value::String(s) => s.clone(),
        Value::Array(a) => a.iter().filter(|b| b["type"] == "text" && truthy(&b["text"])).map(|b| jstr(&b["text"])).collect::<Vec<_>>().join("\n"),
        _ => String::new(),
    }
}

/// The question form of the app (AskUserQuestion questions) for a dialog of a pi extension, or None for a method with no
/// answer (notify, setStatus, setWidget, setTitle, set_editor_text).
pub fn ui_questions(req: &Value) -> Option<Value> {
    let title = if truthy(&req["title"]) { jstr(&req["title"]) } else { "Pi asks".into() };
    let q = |question: String, options: Vec<Value>| json!([{ "question": question, "header": "", "multiSelect": false, "options": options }]);
    let opt = |label: &str| json!({ "label": label, "description": "" });
    match req["method"].as_str() {
        Some("select") => {
            let labels: Vec<Value> = req["options"].as_array().into_iter().flatten().map(jstr).filter(|s| !s.is_empty()).map(|s| opt(&s)).collect();
            Some(q(title, labels))
        }
        Some("confirm") => {
            let question = if truthy(&req["message"]) { format!("{title}\n{}", jstr(&req["message"])) } else { title };
            Some(q(question, vec![opt("Yes"), opt("No")]))
        }
        // input and editor: a typed answer (a form with no options).
        Some("input" | "editor") => Some(q(title, vec![])),
        _ => None,
    }
}

/// The error of an agent about a missing or refused login (the ACP bridge asks this too).
pub static LOGIN_ERR: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)no api key|api key (is )?(missing|not (set|found)|required)|not (logged|signed) in|please (log|sign).?in|(log|sign).?in (is )?required|unauthori[sz]ed|\b401\b|no credentials|invalid (api )?key|authenticat").unwrap()
});

/// An error of pi as the chat shows it. An error about a missing or refused login becomes "<name> is not signed in. Tap Sign
/// In." with the error after it: the app gives that text a Sign In button (needsSignIn). Other errors stay as they are.
pub fn sign_in_error(text: &str, name: &str) -> String {
    if LOGIN_ERR.is_match(text) { format!("{name} is not signed in. Tap Sign In.\n{text}") } else { text.to_string() }
}

/// The extension_ui_response for the answer of the app to the dialog [req] (AskUserQuestion: answers question -> text).
pub fn ui_answer(req: &Value, response: &Value) -> Value {
    let q = ui_questions(req).map(|q| q[0]["question"].clone()).unwrap_or(Value::Null);
    let given = if response["behavior"] == "allow" { q.as_str().map(|k| &response["updatedInput"]["answers"][k]) } else { None };
    let value = match given {
        Some(Value::Array(a)) => Some(a.iter().map(|x| if x.is_null() { String::new() } else { jstr(x) }).collect::<Vec<_>>().join(", ")),
        Some(Value::String(s)) => Some(s.clone()),
        _ => None,
    };
    match value {
        None => json!({ "type": "extension_ui_response", "id": req["id"], "cancelled": true }),
        Some(v) if req["method"] == "confirm" => json!({ "type": "extension_ui_response", "id": req["id"], "confirmed": v == "Yes" }),
        Some(v) => json!({ "type": "extension_ui_response", "id": req["id"], "value": v }),
    }
}

/// The usage of an assistant message of pi in the shape of a Claude stream usage.
pub fn usage_of(u: &Value) -> Value {
    let n = |k: &str| if truthy(&u[k]) { u[k].clone() } else { json!(0) };
    json!({ "input_tokens": n("input"), "cache_read_input_tokens": n("cacheRead"), "cache_creation_input_tokens": n("cacheWrite"), "output_tokens": n("output") })
}

/// The state of the bridge that `stream_of` reads and changes.
#[derive(Default)]
pub struct St {
    pub busy: bool,
    /// An accepted prompt counts as a run before pi reports agent_start.
    pub started: bool,
    pub cost: f64,
    pub context_window: Option<Value>,
    pub model: Option<String>,
    pub error: Option<String>,
    pub session: Option<String>,
    pub level: Option<String>,
    /// The name in the Sign In text: "Oh My Pi" or "pi".
    pub who: String,
}

fn num0(v: &Value) -> f64 {
    let n = match v {
        Value::Number(n) => n.as_f64().unwrap_or(0.0),
        Value::String(s) if s.trim().is_empty() => 0.0,
        Value::String(s) => s.trim().parse().unwrap_or(0.0),
        Value::Bool(b) => f64::from(*b),
        _ => 0.0,
    };
    if n.is_nan() { 0.0 } else { n }
}

/// True when a turn-end event ends the turn. In Oh My Pi a message that never reached the agent (`agentInvoked` false: it
/// failed before, or it was a command of its own) is a turn only when no other run is live.
fn ends_turn(ev: &Value, busy: bool) -> bool {
    busy != (ev["agentInvoked"] == false)
}

/// The Claude stream records for one session event of pi. The chat items come from the session file, so a message only ends
/// the live block.
pub fn stream_of(ev: &Value, st: &mut St) -> Vec<Value> {
    let mut out = vec![];
    let delta = |d: Value| json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": d } });
    match ev["type"].as_str().unwrap_or("") {
        "agent_start" => {
            if !st.busy {
                st.busy = true;
                st.error = None;
                out.push(json!({ "type": "stream_event", "event": { "type": "message_start" } }));
            }
        }
        "message_update" => {
            let a = &ev["assistantMessageEvent"];
            let t = a["type"].as_str().unwrap_or("");
            if t == "text_delta" && truthy(&a["delta"]) {
                out.push(delta(json!({ "type": "text_delta", "text": a["delta"] })));
            }
            if t == "thinking_delta" && truthy(&a["delta"]) {
                out.push(delta(json!({ "type": "thinking_delta", "thinking": a["delta"] })));
            }
            // A new block (text after thinking, a tool call) ends the live text of the block before: the session file gets it.
            if matches!(t, "toolcall_start" | "text_start" | "thinking_start") {
                out.push(json!({ "type": "stream_event", "event": { "type": "content_block_start" } }));
            }
        }
        "message_end" => {
            let m = &ev["message"];
            if m["role"] == "assistant" {
                st.cost += num0(&m["usage"]["cost"]["total"]);
                // The last message counts: a retry that worked ends the error before it.
                st.error = (m["stopReason"] == "error" && truthy(&m["errorMessage"])).then(|| jstr(&m["errorMessage"]));
                out.push(json!({ "type": "assistant", "message": { "role": "assistant", "content": [], "usage": usage_of(&m["usage"]) } }));
                // The calls run after their message. The session file has them; the stream only names them, as the ACP bridge does.
                for c in m["content"].as_array().into_iter().flatten().filter(|c| c["type"] == "toolCall" && truthy(&c["id"])) {
                    out.push(json!({ "type": "system", "subtype": "tool_started", "tool_use_id": c["id"] }));
                }
            }
            if m["role"] == "toolResult" && truthy(&m["toolCallId"]) {
                out.push(json!({ "type": "system", "subtype": "tool_ended", "tool_use_id": m["toolCallId"] }));
            }
        }
        "auto_retry_start" => {
            let mut o = json!({ "type": "system", "subtype": "api_retry" });
            for (to, from) in [("attempt", "attempt"), ("max_retries", "maxAttempts"), ("retry_delay_ms", "delayMs"), ("error", "errorMessage")] {
                if let Some(v) = ev.get(from) {
                    o[to] = v.clone();
                }
            }
            out.push(o);
        }
        "thinking_level_changed" => {
            if truthy(&ev["level"]) {
                out.push(json!({ "type": "system", "subtype": "status", "effort": jstr(&ev["level"]) }));
            }
        }
        "agent_settled" | "session_settled" | "prompt_result" => {
            // Oh My Pi: prompt_result ends the turn of a message, session_settled the run that a background job started.
            if ends_turn(ev, st.busy) {
                st.busy = false;
                if let Some(e) = ev["error"]["message"].as_str().filter(|e| !e.is_empty()) {
                    st.error = Some(e.into());
                }
                let err = st.error.take();
                let mut o = json!({
                    "type": "result", "subtype": if err.is_some() { "error" } else { "success" }, "is_error": err.is_some(),
                    "result": err.map(|e| sign_in_error(&e, &st.who)).unwrap_or_default(), "total_cost_usd": st.cost, "usage": {},
                });
                if truthy(&ev["aborted"]) || ev["status"] == "aborted" {
                    o["stop_reason"] = json!("cancelled");
                }
                if let (Some(cw), Some(m)) = (&st.context_window, &st.model) {
                    o["modelUsage"] = json!({ m.clone(): { "contextWindow": cw } });
                }
                out.push(o);
            }
        }
        _ => {}
    }
    out
}

/// Splits a byte stream into LF records (pi asks for this: a line reader can also split on U+2028 and U+2029, which JSON
/// allows). A trailing CR goes; empty records are skipped.
#[derive(Default)]
pub struct LfRecords(Vec<u8>);

impl LfRecords {
    pub fn feed(&mut self, chunk: &[u8]) -> Vec<String> {
        // What was there has no LF: scan only the new bytes, or a record of many MB costs quadratic time.
        let mut from = self.0.len();
        self.0.extend_from_slice(chunk);
        let mut out = vec![];
        while let Some(i) = self.0[from..].iter().position(|b| *b == b'\n').map(|i| i + from) {
            from = 0;
            let rest = self.0.split_off(i + 1);
            let mut line = std::mem::replace(&mut self.0, rest);
            line.pop();
            if line.last() == Some(&b'\r') {
                line.pop();
            }
            if !line.is_empty() {
                out.push(String::from_utf8_lossy(&line).into_owned());
            }
        }
        out
    }
}

/// The last lines of the stderr of pi with no terminal colors: the reason pi did not start.
fn reason_of(tail: &str) -> String {
    static SGR: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\x1b\[[0-9;]*m").unwrap());
    let plain = SGR.replace_all(tail, "");
    let lines: Vec<&str> = plain.trim().split('\n').filter(|l| !l.is_empty()).collect();
    lines[lines.len().saturating_sub(6)..].join("\n")
}

/// The lines in and out of one bridge.
pub struct Io {
    /// Lines of stdin (user messages, control requests, control responses).
    pub input: mpsc::UnboundedReceiver<String>,
    /// Lines of stdout (stream events).
    pub out: mpsc::UnboundedSender<String>,
    /// Text of stderr (the stderr of pi and the errors of the bridge).
    pub err: Rc<dyn Fn(&str)>,
}

type Reply = Result<Value, String>;

struct B {
    out_tx: mpsc::UnboundedSender<String>,
    err: Rc<dyn Fn(&str)>,
    pi_tx: mpsc::UnboundedSender<String>,
    user_tx: mpsc::UnboundedSender<Value>,
    st: RefCell<St>,
    seq: Cell<u64>,
    pending: RefCell<HashMap<String, oneshot::Sender<Reply>>>,
    /// Request id of the app -> the extension_ui_request of pi.
    dialogs: RefCell<IndexMap<String, Value>>,
    notes: Option<PathBuf>,
    ready: Cell<bool>,
    failed: Cell<bool>,
    backlog: RefCell<Vec<Value>>,
    err_tail: RefCell<String>,
    exit: watch::Sender<Option<i32>>,
    kill: Notify,
    /// How many turns ended, and how long a Stop may take.
    settled: Cell<u64>,
    omp: bool,
    /// Oh My Pi: the id of the prompt that ended last.
    last_result: RefCell<String>,
    stop_limit: Duration,
}

impl B {
    fn out(&self, v: Value) {
        let _ = self.out_tx.send(v.to_string());
    }

    fn done(&self) {
        self.out(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "" }));
    }

    /// Writes a command to pi at once; the receiver gets its response (or the error of a failed one).
    fn request(&self, typ: &str, fields: Value) -> oneshot::Receiver<Reply> {
        let id = format!("b{}", self.seq.get() + 1);
        self.seq.set(self.seq.get() + 1);
        let (tx, rx) = oneshot::channel();
        self.pending.borrow_mut().insert(id.clone(), tx);
        let mut o = Map::new();
        o.insert("id".into(), json!(id));
        o.insert("type".into(), json!(typ));
        if let Value::Object(f) = fields {
            o.extend(f);
        }
        let _ = self.pi_tx.send(Value::Object(o).to_string());
        rx
    }

    async fn call(&self, typ: &str, fields: Value) -> Reply {
        self.request(typ, fields).await.unwrap_or_else(|_| Err("pi closed".into()))
    }

    fn reason(&self) -> String {
        reason_of(&self.err_tail.borrow())
    }

    /// Ends the turn with [text] and the bridge 300 ms later. Only the first failure speaks.
    fn fail(self: &Rc<Self>, text: &str) {
        if self.failed.replace(true) {
            return;
        }
        let who = self.st.borrow().who.clone();
        self.out(json!({ "type": "result", "subtype": "error", "is_error": true, "result": sign_in_error(text, &who) }));
        let me = Rc::clone(self);
        spawn_local(async move {
            tokio::time::sleep(Duration::from_millis(300)).await;
            me.exit.send_replace(Some(1));
        });
    }

    /// The conversation id for mttyd is the name of the session file: History, a resume and the switch to the terminal use it.
    fn learn(&self, s: &Value) {
        let mut st = self.st.borrow_mut();
        let file = if truthy(&s["sessionFile"]) { Path::new(&jstr(&s["sessionFile"])).file_name().map(|f| f.to_string_lossy().into_owned()).filter(|f| !f.is_empty()) } else { None };
        if let Some(id) = file.or_else(|| truthy(&s["sessionId"]).then(|| jstr(&s["sessionId"]))) {
            st.session = Some(id);
        }
        if let Some(m) = model_name(&s["model"]) {
            st.model = Some(m);
        }
        if truthy(&s["model"]["contextWindow"]) {
            st.context_window = Some(s["model"]["contextWindow"].clone());
        }
        if truthy(&s["thinkingLevel"]) {
            st.level = Some(jstr(&s["thinkingLevel"]));
        }
    }

    /// The system init record; [hints] are the slash hints (only at the start).
    fn init_record(&self, hints: Option<Vec<Value>>) -> Value {
        let st = self.st.borrow();
        let mut o = json!({ "type": "system", "subtype": "init", "session_id": st.session, "model": st.model });
        if let Some(l) = &st.level {
            o["effort"] = json!(l);
        }
        if let Some(h) = hints {
            o["slash_commands"] = json!(h);
        }
        o
    }

    async fn init(&self) -> Result<(), String> {
        let s = self.call("get_state", json!({})).await?;
        self.learn(&s);
        // An older pi has no get_commands.
        let hints: Vec<Value> = match self.call("get_commands", json!({})).await {
            Ok(r) => r["commands"].as_array().into_iter().flatten().map(|c| json!({ "name": jstr(&c["name"]), "description": if truthy(&c["description"]) { jstr(&c["description"]) } else { String::new() } })).collect(),
            Err(_) => vec![],
        };
        let own: Vec<Value> = SLASH.iter().map(|(n, d)| json!({ "name": n, "description": d })).collect();
        let all = own.into_iter().chain(hints.into_iter().filter(|h| !SLASH.iter().any(|(n, _)| h["name"] == *n))).collect();
        self.out(self.init_record(Some(all)));
        Ok(())
    }

    /// A reply of the bridge itself (a slash command it answers): pi does not know it. It goes to the notes, which mttyd merges
    /// into the chat by time, and the command ends with a result (no turn ran: mttyd counts no turn).
    fn say(&self, echo: &str, text: &str) {
        let session = self.st.borrow().session.clone();
        if let (Some(dir), Some(session)) = (&self.notes, session) {
            let t = chrono::Utc::now().format("%Y-%m-%dT%H:%M:%S%.3fZ").to_string();
            let line = |typ: &str, message: Value| format!("{}\n", json!({ "timestamp": t, "isSidechain": false, "uuid": crate::agents::uuid(), "type": typ, "message": message }));
            let body = line("user", json!({ "role": "user", "content": echo })) + &line("assistant", json!({ "role": "assistant", "content": [{ "type": "text", "text": text }] }));
            // The notes are a convenience: a failed write loses nothing of the chat.
            let _ = std::fs::create_dir_all(dir).and_then(|_| std::fs::OpenOptions::new().create(true).append(true).open(dir.join(format!("{session}.jsonl")))?.write_all(body.as_bytes()));
        }
        self.done();
    }

    async fn slash(&self, name: &str, rest: &str) -> Result<(), String> {
        let echo = if rest.is_empty() { format!("/{name}") } else { format!("/{name} {rest}") };
        match name {
            "new" => {
                // An extension can refuse the new session: the old chat goes on.
                if truthy(&self.call("new_session", json!({})).await?["cancelled"]) {
                    self.say(&echo, "pi kept this conversation.");
                    return Ok(());
                }
                self.st.borrow_mut().cost = 0.0;
                self.learn(&self.call("get_state", json!({})).await?);
                self.out(self.init_record(None));
                self.say(&echo, "A new conversation started.");
            }
            "model" if !rest.is_empty() => {
                let Some((provider, model_id)) = model_ref(rest) else {
                    self.say(&echo, "Name the model as provider/model.");
                    return Ok(());
                };
                let m = self.call("set_model", json!({ "provider": provider, "modelId": model_id })).await?;
                self.learn(&json!({ "model": m }));
                let text = format!("Model: {}", or_null(&self.st.borrow().model));
                self.say(&echo, &text);
            }
            "model" => {
                let r = self.call("get_available_models", json!({})).await?;
                let list: Vec<String> = r["models"].as_array().into_iter().flatten().take(60).map(|m| format!("- `{}`", model_name(m).as_deref().unwrap_or("null"))).collect();
                let text = format!("**Models** (now {})\n\n{}", or_null(&self.st.borrow().model), list.join("\n"));
                self.say(&echo, &text);
            }
            "compact" => {
                self.call("compact", json!({})).await?;
                self.say(&echo, "The conversation is compacted.");
            }
            "status" => {
                let text = {
                    let st = self.st.borrow();
                    format!("**Status**\n\n- Model: {}\n- Thinking: {}\n- Session: `{}`", or_null(&st.model), st.level.as_deref().unwrap_or("default"), or_null(&st.session))
                };
                self.say(&echo, &text);
            }
            "help" => {
                let lines: Vec<String> = SLASH.iter().map(|(n, d)| format!("- `/{n}`: {d}")).collect();
                self.say(&echo, &format!("**Commands**\n\n{}", lines.join("\n")));
            }
            _ => self.say(&echo, &format!("Unknown command: /{name}")),
        }
        Ok(())
    }

    /// One message at a time (the caller runs them in order): a second message must know if the first one started a run (then
    /// it steers). pi reports agent_start after the answer to prompt, so an accepted prompt counts as a run at once (started):
    /// else a fast second message went as a plain prompt, pi refused it as busy, and the error ended the turn in mttyd while pi
    /// worked on.
    async fn send_one(&self, message: &Value) {
        static CMD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^/([A-Za-z0-9_][A-Za-z0-9_:-]*)(?:\s+((?s:.*)))?$").unwrap());
        let content = &message["content"];
        let text = text_of(content).trim().to_string();
        let images = images_of(content, &|p| std::fs::read(p));
        if let Some(c) = CMD.captures(&text) {
            let name = &c[1];
            if SLASH.iter().any(|(n, _)| *n == name) && images.is_empty() {
                if let Err(e) = self.slash(name, c.get(2).map_or("", |m| m.as_str()).trim()).await {
                    self.say(&text, &format!("The command failed: {e}"));
                }
                return;
            }
        }
        if text.is_empty() && images.is_empty() {
            self.done();
            return;
        }
        // A message during a turn steers it: pi takes it after the tool calls of the current step.
        let running = { let st = self.st.borrow(); st.busy || st.started };
        let mut f = json!({ "message": text });
        if !images.is_empty() {
            f["images"] = json!(images);
        }
        if running {
            f["streamingBehavior"] = json!("steer");
        }
        match self.call("prompt", f).await {
            Ok(r) => {
                // A prompt that an extension handled starts no run: the turn ends here.
                if (r["disposition"] == "handled" || r["agentInvoked"] == false) && !running {
                    self.done();
                }
            }
            Err(e) => {
                let who = self.st.borrow().who.clone();
                self.out(json!({ "type": "result", "subtype": "error", "is_error": true, "result": sign_in_error(&e, &who) }));
            }
        }
    }

    /// Stop. An extension that waits for a dialog would keep the turn open, so each dialog gets its answer first. A pi that does not
    /// end the turn in time is ended, as an agent over ACP is: else the chat works for ever.
    fn stop(self: &Rc<Self>) {
        for (id, req) in self.dialogs.borrow_mut().drain(..) {
            let _ = self.pi_tx.send(ui_answer(&req, &Value::Null).to_string());
            self.out(json!({ "type": "control_cancel_request", "request_id": id }));
        }
        drop(self.request("abort", json!({})));
        let (me, turn) = (Rc::clone(self), self.settled.get());
        spawn_local(async move {
            tokio::time::sleep(me.stop_limit).await;
            let runs = { let st = me.st.borrow(); st.busy || st.started };
            if runs && me.settled.get() == turn {
                { let mut st = me.st.borrow_mut(); st.busy = false; st.started = false; }
                let who = me.st.borrow().who.clone();
                me.out(json!({ "type": "result", "subtype": "error", "is_error": true, "stop_reason": "cancelled", "result": format!("{who} did not stop, so mtty ended it. Send a message to go on.") }));
                me.kill.notify_one();
            }
        });
    }

    fn control(self: &Rc<Self>, m: &Value) {
        let r = &m["request"];
        match r["subtype"].as_str().unwrap_or("") {
            "interrupt" => self.stop(),
            "set_model" if truthy(&r["model"]) => {
                if let Some((provider, model_id)) = model_ref(&jstr(&r["model"])) {
                    let rx = self.request("set_model", json!({ "provider": provider, "modelId": model_id }));
                    let me = Rc::clone(self);
                    spawn_local(async move {
                        match rx.await.unwrap_or_else(|_| Err("pi closed".into())) {
                            Ok(x) => {
                                me.learn(&json!({ "model": x }));
                                let model = me.st.borrow().model.clone();
                                me.out(json!({ "type": "system", "subtype": "status", "model": model }));
                            }
                            Err(e) => (me.err)(&format!("set_model: {e}\n")),
                        }
                    });
                }
            }
            "set_effort" if r["effort"].as_str().is_some_and(|e| PI_LEVELS.contains(&e)) => {
                let effort = jstr(&r["effort"]);
                let rx = self.request("set_thinking_level", json!({ "level": effort }));
                let me = Rc::clone(self);
                spawn_local(async move {
                    match rx.await.unwrap_or_else(|_| Err("pi closed".into())) {
                        Ok(_) => {
                            me.st.borrow_mut().level = Some(effort.clone());
                            me.out(json!({ "type": "system", "subtype": "status", "effort": effort }));
                        }
                        Err(e) => (me.err)(&format!("set_thinking_level: {e}\n")),
                    }
                });
            }
            "slash" if truthy(&r["command"]) => {
                let (cmd, args) = (jstr(&r["command"]), if truthy(&r["args"]) { jstr(&r["args"]) } else { String::new() });
                let me = Rc::clone(self);
                spawn_local(async move {
                    if let Err(e) = me.slash(&cmd, &args).await {
                        me.say(&format!("/{cmd}"), &format!("The command failed: {e}"));
                    }
                });
            }
            _ => {}
        }
        let mut resp = json!({ "subtype": "success", "response": {} });
        if let Some(id) = m.get("request_id") {
            resp["request_id"] = id.clone();
        }
        self.out(json!({ "type": "control_response", "response": resp }));
    }

    fn answer(&self, m: &Value) {
        let id = m["response"].get("request_id").map(jstr).unwrap_or_else(|| "undefined".into());
        let Some(req) = self.dialogs.borrow_mut().shift_remove(&id) else { return };
        let _ = self.pi_tx.send(ui_answer(&req, &m["response"]["response"]).to_string());
    }

    fn handle(self: &Rc<Self>, m: Value) {
        match m["type"].as_str() {
            Some("user") => {
                let _ = self.user_tx.send(m["message"].clone());
            }
            Some("control_request") => self.control(&m),
            Some("control_response") => self.answer(&m),
            _ => {}
        }
    }

    fn on_input(self: &Rc<Self>, line: &str) {
        let Ok(m) = serde_json::from_str::<Value>(line) else { return };
        if !m.is_object() {
            return;
        }
        if self.ready.get() { self.handle(m) } else { self.backlog.borrow_mut().push(m) }
    }

    fn on_record(&self, line: &str) {
        let Ok(e) = serde_json::from_str::<Value>(line) else { return };
        if !e.is_object() {
            return;
        }
        match e["type"].as_str().unwrap_or("") {
            "response" => {
                let Some(p) = e["id"].as_str().filter(|s| !s.is_empty()).and_then(|id| self.pending.borrow_mut().remove(id)) else { return };
                // Here and not where the answer is awaited: a fast turn has settled by then, and the mark would stay for ever.
                // Oh My Pi names no disposition, and its prompt_result can come before this answer.
                let data = &e["data"];
                let omp_run = self.omp && e["command"] == "prompt" && data["agentInvoked"] != false && *self.last_result.borrow() != jstr(&e["id"]);
                if e["success"] == true && (data["disposition"] == "started" || omp_run) {
                    self.st.borrow_mut().started = true;
                }
                let r = if e["success"] == true {
                    Ok(e["data"].clone())
                } else if truthy(&e["error"]) {
                    Err(jstr(&e["error"]))
                } else {
                    Err(format!("{} failed", e.get("command").map(jstr).unwrap_or_else(|| "undefined".into())))
                };
                let _ = p.send(r);
                return;
            }
            "extension_ui_request" => {
                // notify, status, widget, title: nothing to answer.
                let Some(questions) = ui_questions(&e) else { return };
                let id = format!("ui-{}", e.get("id").map(jstr).unwrap_or_else(|| "undefined".into()));
                self.out(json!({ "type": "control_request", "request_id": id, "request": { "subtype": "can_use_tool", "tool_name": "AskUserQuestion", "input": { "questions": questions }, "permission_suggestions": [] } }));
                self.dialogs.borrow_mut().insert(id, e);
                return;
            }
            "thinking_level_changed" if truthy(&e["level"]) => self.st.borrow_mut().level = Some(jstr(&e["level"])),
            "agent_settled" | "session_settled" | "prompt_result" if e["agentInvoked"] != false || !self.st.borrow().busy => {
                if e["type"] == "prompt_result" {
                    *self.last_result.borrow_mut() = jstr(&e["id"]);
                }
                self.st.borrow_mut().started = false;
                self.settled.set(self.settled.get() + 1);
                for (id, _) in self.dialogs.borrow_mut().drain(..) {
                    self.out(json!({ "type": "control_cancel_request", "request_id": id }));
                }
            }
            _ => {}
        }
        let recs = stream_of(&e, &mut self.st.borrow_mut());
        for o in recs {
            self.out(o);
        }
    }
}

/// Runs one bridge until pi ends. [vars] is the environment (pi gets it too). Returns the exit code.
pub async fn main(vars: HashMap<String, String>, io: Io) -> i32 {
    let Io { mut input, out, err } = io;
    let var = |k: &str| vars.get(k).filter(|v| !v.is_empty()).cloned();
    let (Some(script), Some(sessions)) = (var("MTTY_PI_SCRIPT"), var("MTTY_PI_SESSIONS")) else {
        let _ = out.send(json!({ "type": "result", "subtype": "error", "is_error": true, "result": "The pi bridge needs MTTY_PI_SCRIPT and MTTY_PI_SESSIONS" }).to_string());
        return 1;
    };
    let mut args: Vec<String> = vec!["--mode".into(), "rpc".into(), "--session-dir".into(), sessions];
    if let Some(m) = var("MTTY_PI_MODEL") {
        args.extend(["--model".into(), m]);
    }
    if let Some(t) = var("MTTY_PI_THINKING").filter(|t| PI_LEVELS.contains(&t.as_str())) {
        args.extend(["--thinking".into(), t]);
    }
    if var("MTTY_PI_CONTINUE").as_deref() == Some("1") {
        args.push("-c".into());
    }
    let omp = script.ends_with("omp.sh");
    if omp {
        args.push("--allow-home".into());
    }
    // .mjs: the fake pi of the tests.
    let mut cmd = Command::new(if script.ends_with(".mjs") { "node" } else { "sh" });
    cmd.arg(&script).args(&args).env_clear().envs(&vars).stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped());
    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => {
            let _ = out.send(json!({ "type": "result", "subtype": "error", "is_error": true, "result": format!("pi did not start: {e}") }).to_string());
            return 1;
        }
    };
    let (pi_tx, mut pi_rx) = mpsc::unbounded_channel::<String>();
    let (user_tx, mut user_rx) = mpsc::unbounded_channel::<Value>();
    let (exit_tx, mut exit_rx) = watch::channel::<Option<i32>>(None);
    let b = Rc::new(B {
        out_tx: out, err, pi_tx, user_tx,
        st: RefCell::new(St { who: if omp { "Oh My Pi" } else { "pi" }.into(), ..Default::default() }),
        seq: Cell::new(0), pending: RefCell::new(HashMap::new()), dialogs: RefCell::new(IndexMap::new()),
        notes: var("MTTY_TRANSCRIPT_DIR").map(PathBuf::from), ready: Cell::new(false), failed: Cell::new(false),
        backlog: RefCell::new(vec![]), err_tail: RefCell::new(String::new()), exit: exit_tx, kill: Notify::new(),
        settled: Cell::new(0), omp, last_result: RefCell::default(), stop_limit: Duration::from_millis(var("MTTY_PI_STOP_MS").and_then(|v| v.parse().ok()).unwrap_or(10_000)),
    });

    let mut stdin = child.stdin.take().expect("piped");
    let writer = spawn_local(async move {
        while let Some(l) = pi_rx.recv().await {
            if stdin.write_all(format!("{l}\n").as_bytes()).await.is_err() || stdin.flush().await.is_err() {
                break;
            }
        }
    });
    // The last lines of stderr go to our stderr (the .err file of the window) and, when pi stops before it is ready, into the
    // chat: "Model not found" is the only answer the user gets.
    let mut stderr = child.stderr.take().expect("piped");
    let me = Rc::clone(&b);
    let errs = spawn_local(async move {
        let mut buf = vec![0u8; 8192];
        while let Ok(n @ 1..) = stderr.read(&mut buf).await {
            let t = String::from_utf8_lossy(&buf[..n]).into_owned();
            (me.err)(&t);
            let mut tail = me.err_tail.borrow_mut();
            tail.push_str(&t);
            let n = tail.chars().count();
            if n > 2000 {
                *tail = tail.chars().skip(n - 2000).collect();
            }
        }
    });
    let mut stdout = child.stdout.take().expect("piped");
    let me = Rc::clone(&b);
    let reader = spawn_local(async move {
        let mut buf = vec![0u8; 65536];
        let mut lf = LfRecords::default();
        while let Ok(n @ 1..) = stdout.read(&mut buf).await {
            for line in lf.feed(&buf[..n]) {
                me.on_record(&line);
            }
        }
    });
    let me = Rc::clone(&b);
    let waiter = spawn_local(async move {
        let status = tokio::select! {
            s = child.wait() => s,
            _ = me.kill.notified() => { let _ = child.start_kill(); child.wait().await }
        };
        let code = status.ok().and_then(|s| s.code());
        // Give the last lines of pi a moment to go through.
        let _ = tokio::time::timeout(Duration::from_millis(300), async { let _ = reader.await; let _ = errs.await; }).await;
        if !me.ready.get() {
            let r = me.reason();
            me.fail(&format!("pi stopped: {}", if r.is_empty() { format!("exit code {}", code.map_or("null".into(), |c| c.to_string())) } else { r }));
        } else {
            me.exit.send_replace(Some(code.unwrap_or(1)));
        }
    });
    let me = Rc::clone(&b);
    let chain = spawn_local(async move {
        while let Some(m) = user_rx.recv().await {
            me.send_one(&m).await;
        }
    });
    // pi answers get_state at once when it runs; no answer in START_MS means it waits on something of its own (a model it
    // cannot find).
    let start_ms = var("MTTY_PI_START_MS").and_then(|v| v.trim().parse::<f64>().ok()).filter(|n| *n != 0.0 && !n.is_nan()).unwrap_or(30000.0).max(0.0);
    let me = Rc::clone(&b);
    let boot = spawn_local(async move {
        match tokio::time::timeout(Duration::from_millis(start_ms as u64), me.init()).await {
            Ok(Ok(())) => {
                me.ready.set(true);
                let backlog = std::mem::take(&mut *me.backlog.borrow_mut());
                for m in backlog {
                    me.handle(m);
                }
            }
            Ok(Err(e)) => {
                me.fail(&format!("pi did not start: {e}"));
                me.kill.notify_one();
            }
            Err(_) => {
                let r = me.reason();
                me.fail(&format!("pi did not start: {}", if r.is_empty() { "no answer".into() } else { r }));
                me.kill.notify_one();
            }
        }
    });
    let mut input_open = true;
    let code = loop {
        tokio::select! {
            line = input.recv(), if input_open => match line {
                Some(l) => b.on_input(&l),
                // stdin ended: pi runs on; only the end of pi ends the bridge.
                None => input_open = false,
            },
            r = exit_rx.changed() => {
                if r.is_err() { break 1; }
                if let Some(c) = *exit_rx.borrow() { break c; }
            },
        }
    };
    for h in [boot, chain, waiter, writer] {
        h.abort();
    }
    code
}

/// Runs the bridge on stdin and stdout until pi ends. Returns the exit code.
pub fn run(args: &[String]) -> i32 {
    let _ = args; // the bridge takes no arguments: its settings are MTTY_PI_* variables
    let Ok(rt) = tokio::runtime::Builder::new_current_thread().enable_all().build() else {
        eprintln!("pi-bridge: no runtime");
        return 1;
    };
    let (in_tx, in_rx) = mpsc::unbounded_channel::<String>();
    let (out_tx, mut out_rx) = mpsc::unbounded_channel::<String>();
    // Stdin is read on its own thread: a read that never ends must not hold the runtime. Only LF ends a line here too.
    std::thread::spawn(move || {
        let mut r = std::io::stdin().lock();
        let mut buf = Vec::new();
        loop {
            buf.clear();
            match r.read_until(b'\n', &mut buf) {
                Ok(0) | Err(_) => break,
                Ok(_) => {
                    let l = String::from_utf8_lossy(&buf).trim_end_matches(['\n', '\r']).to_string();
                    if in_tx.send(l).is_err() {
                        break;
                    }
                }
            }
        }
    });
    let writer = std::thread::spawn(move || {
        let mut o = std::io::stdout().lock();
        while let Some(l) = out_rx.blocking_recv() {
            if writeln!(o, "{l}").and_then(|_| o.flush()).is_err() {
                break;
            }
        }
    });
    let io = Io {
        input: in_rx,
        out: out_tx,
        err: Rc::new(|t: &str| {
            let _ = std::io::stderr().lock().write_all(t.as_bytes());
        }),
    };
    let local = tokio::task::LocalSet::new();
    let code = local.block_on(&rt, main(std::env::vars().collect(), io));
    drop(local);
    let _ = writer.join();
    rt.shutdown_background();
    code
}
