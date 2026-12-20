//! The runtime of the ACP bridge: one agent process on stdio (JSON-RPC lines, protocol 1) and the stream of `claude -p` for mttyd
//! (user messages and control requests in, stream events out). Single threaded: every handler runs to its end between two
//! awaits, so the state needs no lock. Port of main() of acp-bridge.mjs. Facts: docs/ANTIGRAVITY.md.
//!
//! The JSON-RPC is hand-written on serde_json values. The bridge passes the fields of the agent on (rawInput, content, _meta,
//! configOptions, the `_x.ai` notifications) and merges partial tool calls, so the raw JSON is the right shape: the typed
//! schema of the agent-client-protocol crate drops fields it does not know.

use super::agy::*;
use super::jsx::*;
use super::presets::*;
use super::pure::*;
use serde_json::{Map, Value, json};
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet, VecDeque};
use std::future::Future;
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::process::Command;
use tokio::sync::{mpsc, oneshot, watch};
use tokio::task::{JoinHandle, spawn_local};

const SUBAGENT_POLL_MS: u64 = 3000;
const IDLE_FLUSH_MS: u64 = 1500;

/// The environment of one bridge: what `process.env` and `process.cwd()` are for the Node bridge.
pub struct Env {
    pub vars: HashMap<String, String>,
    pub cwd: PathBuf,
    /// Kill the agent when the bridge ends (the tests do; mttyd leaves it to its own stdin EOF).
    pub kill_agent_on_drop: bool,
}

/// The lines in and out of one bridge.
pub struct Io {
    /// Lines of stdin (user messages, control requests, control responses).
    pub input: mpsc::UnboundedReceiver<String>,
    /// Lines of stdout (stream events).
    pub out: mpsc::UnboundedSender<String>,
    /// Text of stderr (the agent's stderr and the errors of the bridge).
    pub err: Rc<dyn Fn(&str)>,
}

/// An error answer of the agent (or the end of the agent before its answer).
#[derive(Debug, Clone)]
pub struct RpcErr {
    pub message: String,
    pub code: Option<i64>,
}

impl std::fmt::Display for RpcErr {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.message)
    }
}

fn err_of(e: impl std::fmt::Display) -> RpcErr {
    RpcErr { message: e.to_string(), code: None }
}

/// A map that keeps the order of insertion (a JavaScript Map).
struct OMap<V>(Vec<(String, V)>);

impl<V> Default for OMap<V> {
    fn default() -> Self {
        OMap(Vec::new())
    }
}

impl<V> OMap<V> {
    fn get(&self, k: &str) -> Option<&V> {
        self.0.iter().find(|(x, _)| x == k).map(|(_, v)| v)
    }
    fn has(&self, k: &str) -> bool {
        self.get(k).is_some()
    }
    fn insert(&mut self, k: String, v: V) {
        match self.0.iter_mut().find(|(x, _)| *x == k) {
            Some(e) => e.1 = v,
            None => self.0.push((k, v)),
        }
    }
    fn remove(&mut self, k: &str) -> Option<V> {
        let i = self.0.iter().position(|(x, _)| x == k)?;
        Some(self.0.remove(i).1)
    }
    fn len(&self) -> usize {
        self.0.len()
    }
    fn clear(&mut self) {
        self.0.clear();
    }
    fn keys(&self) -> Vec<String> {
        self.0.iter().map(|(k, _)| k.clone()).collect()
    }
}

#[derive(Clone)]
struct Task {
    tool: String,
    command: String,
    at: i64,
    cron_id: Option<String>,
}

#[derive(Clone)]
struct Ask {
    questions: Option<Value>,
    plan: Option<String>,
    shown: bool,
}

#[derive(Default)]
struct Caps {
    mcp_http: bool,
    load_session: bool,
    session_capabilities: Value,
    prompt: Value,
}

#[derive(Default)]
struct S {
    quiet: HashSet<String>,
    session: Option<String>,
    transcript: Option<PathBuf>,
    model: Option<String>,
    models: Vec<Value>,
    bypass: bool,
    want_mode: Option<String>,
    want_effort: Option<String>,
    busy: bool,
    in_flight: i64,
    text: String,
    thought: String,
    live_block: bool,
    waiting: OMap<Vec<Value>>,
    tools: OMap<Value>,
    running: HashSet<String>,
    queue: VecDeque<Value>,
    open: HashSet<String>,
    watch: Option<JoinHandle<()>>,
    bg: OMap<Task>,
    bg_watch: Option<JoinHandle<()>>,
    asks: OMap<Ask>,
    answered: HashSet<String>,
    plan_id: String,
    plan_shown: HashSet<String>,
    idle_gen: u64,
    auth_methods: Vec<Value>,
    caps: Caps,
    authing: bool,
    auth_err: String,
    modes: Option<Modes>,
    plan_opt: Option<PlanOpt>,
    effort_opt: Option<EffortOpt>,
    model_config: Option<String>,
    windows: Vec<(String, f64)>,
    ctx: Option<(f64, f64)>,
    loading: bool,
    sent: bool,
    replay: Option<Vec<Value>>,
    extra_dirs: Vec<String>,
}

/// A client terminal (ACP terminal/*) that the agent asked the bridge to run.
struct Term {
    pid: Option<u32>,
    out: TailBuffer,
    exit: Option<Value>,
    /// The ids of the terminal/wait_for_exit requests that wait for the end.
    waits: Vec<Value>,
    tool: Option<String>,
    timer_on: bool,
    timer_gen: u64,
}

type TermRef = Rc<RefCell<Term>>;

pub struct B {
    env: Env,
    kind: String,
    row: &'static Row,
    cwd: PathBuf,
    home: PathBuf,
    dir: PathBuf,
    notes_only: bool,
    auth_url_file: PathBuf,
    mcp_servers: Vec<Value>,
    phone: Option<Value>,
    out_tx: mpsc::UnboundedSender<String>,
    err: Rc<dyn Fn(&str)>,
    agent_tx: mpsc::UnboundedSender<String>,
    pending: RefCell<HashMap<i64, oneshot::Sender<Result<Value, RpcErr>>>>,
    /// The stdout of the agent ended: no answer comes any more, so a new request fails at once.
    stdout_closed: Cell<bool>,
    seq: Cell<i64>,
    terms: RefCell<Vec<(String, TermRef)>>,
    term_seq: Cell<u32>,
    live_tools: RefCell<HashSet<String>>,
    backlog: RefCell<Vec<Value>>,
    /// True while a /new has taken the old session and the new one is not set: control frames of the old turn do not queue.
    renewing: Cell<bool>,
    exit: watch::Sender<Option<i32>>,
    s: RefCell<S>,
}

impl B {
    fn var(&self, k: &str) -> Option<&str> {
        self.env.vars.get(k).map(String::as_str)
    }

    fn st<R>(&self, f: impl FnOnce(&mut S) -> R) -> R {
        f(&mut self.s.borrow_mut())
    }

    fn out(&self, v: Value) {
        let _ = self.out_tx.send(v.to_string());
    }

    fn exit(&self, code: i32) {
        let _ = self.exit.send(Some(code));
    }

    /// Writes one JSON-RPC message to the agent.
    fn write(&self, o: Value) {
        let mut m = Map::new();
        m.insert("jsonrpc".into(), json!("2.0"));
        if let Value::Object(o) = o { m.extend(o); }
        let _ = self.agent_tx.send(Value::Object(m).to_string());
    }

    /// Sends a request to the agent now; the future gives the answer.
    fn call(&self, method: &str, params: Value) -> impl Future<Output = Result<Value, RpcErr>> + use<> {
        let id = self.seq.get() + 1;
        self.seq.set(id);
        let (tx, rx) = oneshot::channel();
        if self.stdout_closed.get() {
            let _ = tx.send(Err(err_of("the agent closed its output")));
        } else {
            self.pending.borrow_mut().insert(id, tx);
            self.write(json!({ "id": id, "method": method, "params": params }));
        }
        async move { rx.await.unwrap_or_else(|_| Err(err_of("the agent ended"))) }
    }

    // ---- the transcript ------------------------------------------------------------------------------------------------

    /// Each line carries the folder: the History list of mttyd reads it (chatHead).
    fn line(&self, ty: &str, message: Value) -> Value {
        json!({ "timestamp": iso_now(), "isSidechain": false, "type": ty, "uuid": uuid4(), "cwd": self.cwd.to_string_lossy(), "message": message })
    }

    fn append(&self, v: &Value) {
        use std::io::Write;
        if let Some(p) = self.st(|s| s.transcript.clone()) {
            if let Ok(mut f) = std::fs::OpenOptions::new().append(true).create(true).open(p) {
                let _ = writeln!(f, "{v}");
            }
        }
    }

    fn note(&self, ty: &str, message: Value) {
        let l = self.line(ty, message);
        self.append(&l);
    }

    /// A note of the chat that the bridge writes even when the agent has its own store.
    fn say(&self, user: &str, text: &str) {
        self.note("user", json!({ "role": "user", "content": user }));
        self.note("assistant", json!({ "role": "assistant", "content": [{ "type": "text", "text": text }] }));
    }

    /// The transcript line of the chat itself: nothing when the agent has its own store (notes only).
    fn log(&self, ty: &str, message: Value) {
        if !self.notes_only { self.note(ty, message); }
    }

    fn assistant(&self, content: Value) {
        self.log("assistant", json!({ "role": "assistant", "content": content }));
    }

    /// The live text ends: the transcript has it.
    fn end_live(&self) {
        self.out(json!({ "type": "assistant", "message": { "role": "assistant", "content": [] } }));
    }

    fn flush(&self) {
        let (thought, text) = self.st(|s| (s.thought.clone(), s.text.clone()));
        if !thought.trim().is_empty() { self.assistant(json!([{ "type": "thinking", "thinking": thought.trim() }])); }
        if !text.trim().is_empty() { self.assistant(json!([{ "type": "text", "text": text }])); }
        if !thought.is_empty() || !text.is_empty() { self.end_live(); }
        self.st(|s| { s.thought.clear(); s.text.clear(); s.live_block = false; });
    }

    fn flush_thought(&self) {
        let t = self.st(|s| std::mem::take(&mut s.thought));
        if !t.trim().is_empty() { self.assistant(json!([{ "type": "thinking", "thinking": t.trim() }])); }
    }

    // ---- the session ---------------------------------------------------------------------------------------------------

    fn servers(&self) -> Vec<Value> {
        let http = self.st(|s| s.caps.mcp_http);
        with_http_phone(&self.mcp_servers, http, self.phone.as_ref())
    }

    /// The model list goes to a file: mttyd reads it for the model list of the app (there is no other way to ask agy for it).
    fn save_models(&self) {
        let Some(file) = self.var("MTTY_AGY_MODELS").filter(|f| !f.is_empty()) else { return };
        let (models, effort, windows) = self.st(|s| (s.models.clone(), s.effort_opt.clone(), s.windows.clone()));
        if models.is_empty() { return; }
        let list: Vec<Value> = models.iter().map(|m| {
            let mut o = json!({ "id": m["modelId"], "name": if truthy(&m["name"]) { m["name"].clone() } else { m["modelId"].clone() } });
            if m["efforts"].is_array() { o["efforts"] = m["efforts"].clone(); } else if let Some(e) = &effort { o["efforts"] = json!(e.values); }
            // The window size last seen: the next start knows it before a turn runs.
            if let Some((_, w)) = windows.iter().find(|(k, _)| m["modelId"].as_str() == Some(k.as_str())) { o["contextWindow"] = json!(w); }
            o
        }).collect();
        let file = Path::new(file);
        if let Some(d) = file.parent() { let _ = std::fs::create_dir_all(d); }
        let _ = std::fs::write(file, Value::Array(list).to_string());
    }

    fn apply_config_options(&self, opts: &Value) -> bool {
        if !opts.is_array() { return false; }
        let m_opt = model_option(opts);
        let e_opt = effort_option(opts);
        let md = modes_of(&json!({ "configOptions": opts }));
        let plan = plan_option_of(opts, self.row.plan_option);
        self.st(|s| {
            if let Some(m) = &m_opt { if !m.current.is_empty() { s.model = Some(m.current.clone()); } }
            s.effort_opt = e_opt;
            if let (Some(md), Some(modes)) = (&md, s.modes.as_mut()) { if modes.config.is_some() { modes.current = md.current.clone(); } }
            if let Some(p) = plan { s.plan_opt = Some(p); }
        });
        true
    }

    async fn set_model(self: &Rc<Self>, id: &str) -> Result<Value, RpcErr> {
        let (models, model_config, session) = self.st(|s| (s.models.clone(), s.model_config.clone(), s.session.clone()));
        let (base, effort) = split_model_effort(id, &models);
        let target = base.filter(|b| !b.is_empty()).unwrap_or_else(|| id.to_string());
        let res = match &model_config {
            Some(cfg) => {
                let value = models.iter().find(|m| m["modelId"] == target.as_str()).map(|m| m["value"].clone()).filter(|v| !v.is_null()).unwrap_or_else(|| json!(target));
                self.call("session/set_config_option", json!({ "sessionId": session, "configId": cfg, "value": value })).await?
            }
            None => self.call("session/set_model", json!({ "sessionId": session, "modelId": target })).await?,
        };
        self.st(|s| s.model = Some(target.clone()));
        if res.get("configOptions").is_some_and(truthy) { self.apply_config_options(&res["configOptions"]); }
        if let Some(e) = effort {
            if self.st(|s| s.effort_opt.is_some()) { let _ = self.set_effort(&e).await; }
        }
        Ok(res)
    }

    /// The permission mode that the app shows: bypass is the bridge's own (it allows every request), the others are modes of the agent.
    fn shown_mode(&self) -> String {
        self.st(|s| {
            if s.bypass { "bypassPermissions".into() }
            else if s.plan_opt.as_ref().is_some_and(|p| p.current.as_deref() == Some("plan")) { "plan".into() }
            else if let Some(m) = &s.modes { app_mode(m.current.as_deref().unwrap_or("")).into() }
            else { "default".into() }
        })
    }

    fn write_meta(&self) {
        if self.notes_only { return; }
        let (has, model, effort) = self.st(|s| (s.transcript.is_some(), s.model.clone(), s.effort_opt.as_ref().and_then(|e| e.current.clone())));
        if let (true, Some(model)) = (has, model.filter(|m| !m.is_empty())) {
            self.append(&json!({ "type": "mtty-meta", "model": model, "effort": effort }));
        }
    }

    fn status(&self) {
        self.write_meta();
        let (model, effort) = self.st(|s| (s.model.clone(), s.effort_opt.as_ref().and_then(|e| e.current.clone())));
        let mut o = json!({ "type": "system", "subtype": "status", "permissionMode": self.shown_mode() });
        if let Some(m) = model.filter(|m| !m.is_empty()) { o["model"] = json!(m); }
        o["effort"] = json!(effort);
        self.out(o);
    }

    /// A mode the agent does not have changes nothing: the status line tells the app the mode that holds. When switching to
    /// Bypass, the underlying ACP mode goes back to default so auto (sandbox) or plan does not stay stuck.
    async fn set_mode(self: &Rc<Self>, mode: &str) -> Result<(), RpcErr> {
        let bypass = mode == "bypassPermissions";
        let (plan, session) = self.st(|s| { s.want_mode = Some(mode.to_string()); s.bypass = bypass; (s.plan_opt.clone(), s.session.clone()) });
        // Plan mode as a config option (Codex): on for plan, off for every other mode.
        let plan_value = if mode == "plan" { "plan" } else { "default" };
        if let Some(p) = &plan {
            if p.current.as_deref() != Some(plan_value) && p.values.iter().any(|v| v == plan_value) {
                self.call("session/set_config_option", json!({ "sessionId": session, "configId": p.id, "value": plan_value })).await?;
                self.st(|s| if let Some(po) = s.plan_opt.as_mut() { po.current = Some(plan_value.into()); });
            }
        }
        let want = if bypass || (mode == "plan" && plan.is_some()) { "default" } else { mode };
        let modes = self.st(|s| s.modes.clone());
        let Some(id) = row_mode(want, modes.as_ref(), self.row.mode_alias) else { return Ok(()) };
        let Some(modes) = modes else { return Ok(()) };
        if modes.current.as_deref() == Some(id.as_str()) { return Ok(()); }
        match &modes.config {
            Some(cfg) => self.call("session/set_config_option", json!({ "sessionId": session, "configId": cfg, "value": id })).await?,
            None => self.call("session/set_mode", json!({ "sessionId": session, "modeId": id })).await?,
        };
        self.st(|s| if let Some(m) = s.modes.as_mut() { m.current = Some(id); });
        Ok(())
    }

    async fn set_effort(self: &Rc<Self>, level: &str) -> Result<(), RpcErr> {
        let (opt, session) = self.st(|s| { s.want_effort = Some(level.to_string()); (s.effort_opt.clone(), s.session.clone()) });
        let Some(v) = effort_value(level, opt.as_ref()) else { return Ok(()) };
        let Some(opt) = opt else { return Ok(()) };
        if opt.current.as_deref() == Some(v.as_str()) { return Ok(()); }
        let res = self.call("session/set_config_option", json!({ "sessionId": session, "configId": opt.id, "value": v })).await?;
        if res.get("configOptions").is_some_and(truthy) {
            self.apply_config_options(&res["configOptions"]);
        } else {
            self.st(|s| if let Some(e) = s.effort_opt.as_mut() { e.current = Some(v); });
        }
        Ok(())
    }

    fn dir_params(&self) -> Value {
        let d = self.st(|s| s.extra_dirs.clone());
        if d.is_empty() { json!({}) } else { json!({ "additionalDirectories": d }) }
    }

    fn session_params(&self, session: Option<&str>) -> Value {
        let mut p = Map::new();
        if let Some(s) = session { p.insert("sessionId".into(), json!(s)); }
        p.insert("cwd".into(), json!(self.cwd.to_string_lossy()));
        p.insert("mcpServers".into(), json!(self.servers()));
        if let Value::Object(d) = self.dir_params() { p.extend(d); }
        Value::Object(p)
    }

    /// `resume`: session/load continues an earlier chat. The agent replays the old messages as updates first. A transcript that
    /// has the chat skips them; a missing or empty one gets them (a chat begun in another client, or a lost file).
    async fn start_session(self: &Rc<Self>, resume: Option<String>) -> Result<(), RpcErr> {
        let r = if let Some(resume) = &resume {
            self.st(|s| { s.loading = true; s.sent = true; });
            let file = self.dir.join(format!("{resume}.jsonl"));
            let had = std::fs::read_to_string(&file).is_ok_and(|t| !t.trim().is_empty());
            // MTTY_AGY_REPLAY=1 (a switch from the terminal): the transcript misses the turns of the terminal, so the replay replaces it.
            let replace = self.var("MTTY_AGY_REPLAY") == Some("1");
            self.st(|s| s.replay = if self.notes_only || (had && !replace) { None } else { Some(vec![]) });
            // session/resume (DeepSeek Harness) does not replay the chat; session/load does.
            let method = if self.st(|s| !s.caps.load_session && truthy(&s.caps.session_capabilities["resume"])) { "session/resume" } else { "session/load" };
            let res = self.call(method, self.session_params(Some(resume))).await;
            self.st(|s| s.loading = false);
            let r = res?;
            let replay = self.st(|s| { s.session = Some(resume.clone()); s.replay.take() }).unwrap_or_default();
            if !replay.is_empty() {
                let text: String = replay_lines(&replay, &|t, m| self.line(t, m)).iter().map(|l| format!("{l}\n")).collect();
                let _ = std::fs::write(&file, text);
            }
            r
        } else {
            self.st(|s| s.open.clear()); // the tabs of the old conversation stay as they are
            // /new: the agent frees the old session (session/close, where the agent has it: Antigravity, DeepSeek Harness).
            // The old id goes at once: the messages that come meanwhile wait in the backlog for the new session, not go to
            // the old one. A failed start gives the old id back.
            let (old, can_close) = self.st(|s| (s.session.take(), truthy(&s.caps.session_capabilities["close"])));
            self.renewing.set(old.is_some());
            if let (Some(old), true) = (old.clone(), can_close) { let _ = self.call("session/close", json!({ "sessionId": old })).await; }
            let r = match self.call("session/new", self.session_params(None)).await {
                Ok(r) => r,
                Err(e) => {
                    self.renewing.set(false);
                    self.st(|s| if s.session.is_none() { s.session = old });
                    return Err(e);
                }
            };
            self.st(|s| s.session = Some(jstr0(&r["sessionId"])));
            self.renewing.set(false);
            r
        };
        let cat = acp_model_catalog(&r);
        let modes = modes_of(&r);
        let plan = plan_option_of(&r["configOptions"], self.row.plan_option);
        self.st(|s| {
            s.modes = modes;
            s.plan_opt = plan;
            s.effort_opt = cat.effort_opt.clone();
            s.model_config = cat.model_config.clone();
            if !cat.models.is_empty() { s.models = cat.models.clone(); }
            for (k, w) in windows_of(&r["models"]["availableModels"]) { set_window(s, k, w); }
        });
        // The sizes of the last run fill what the agent does not say (Antigravity gives a size only in usage_update).
        if let Some(file) = self.var("MTTY_AGY_MODELS").filter(|f| !f.is_empty()) {
            let saved = std::fs::read_to_string(file).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).map(|v| saved_windows(&v)).unwrap_or_default();
            self.st(|s| for (k, w) in saved { if !s.windows.iter().any(|(x, _)| *x == k) { s.windows.push((k, w)); } });
        }
        self.save_models();
        let current = cat.current;
        let (model, models) = self.st(|s| (s.model.clone(), s.models.clone()));
        if let Some(model) = model.filter(|m| !m.is_empty()) {
            let (base, effort) = split_model_effort(&model, &models);
            if let Some(e) = effort { self.st(|s| if s.want_effort.is_none() { s.want_effort = Some(e) }); }
            match &base {
                Some(b) if Some(b) != current.as_ref() => { let _ = self.set_model(b).await; }
                _ => self.st(|s| s.model = current.clone().or(base)),
            }
        } else {
            self.st(|s| s.model = current.clone().or_else(|| s.model.take()));
        }
        let session = self.st(|s| s.session.clone()).unwrap_or_default();
        let transcript = self.dir.join(format!("{}.jsonl", Path::new(&session).file_name().map(|f| f.to_string_lossy().into_owned()).unwrap_or_default()));
        self.st(|s| s.transcript = Some(transcript.clone()));
        if !self.notes_only && (resume.is_none() || !transcript.exists()) { let _ = std::fs::write(&transcript, ""); }
        if resume.is_some() && !self.notes_only { self.reopen_subagents(); }
        // The mode and the thinking level that the window was started with go to the new session too (a /new keeps them).
        let (want_mode, want_effort) = self.st(|s| (s.want_mode.clone(), s.want_effort.clone()));
        if let Some(m) = want_mode.filter(|m| !m.is_empty()) { let _ = self.set_mode(&m).await; }
        if let Some(e) = want_effort.filter(|e| !e.is_empty()) { let _ = self.set_effort(&e).await; }
        let (model, effort) = self.st(|s| (s.model.clone(), s.effort_opt.as_ref().and_then(|e| e.current.clone())));
        let mut init = json!({ "type": "system", "subtype": "init", "session_id": session, "model": model, "permissionMode": self.shown_mode() });
        if let Some(e) = effort.filter(|e| !e.is_empty()) { init["effort"] = json!(e); }
        init["slash_commands"] = json!(SLASH.iter().map(|(n, _)| *n).collect::<Vec<_>>());
        init["tools"] = json!([]);
        init["mcp_servers"] = json!(self.servers().iter().map(|s| json!({ "name": s["name"], "status": "connected" })).collect::<Vec<_>>());
        self.out(init);
        // A new chat with a known window shows 0 % at once.
        if resume.is_none() { self.context(0.0); }
        Ok(())
    }

    /// The context of the chat for the app: used tokens of the window of the model, when its size is known.
    fn context(&self, used: f64) {
        let (model, size) = self.st(|s| (s.model.clone(), s.model.as_ref().and_then(|m| s.windows.iter().find(|(k, _)| k == m)).map(|(_, w)| *w).filter(|w| *w > 0.0).or(s.ctx.map(|c| c.1).filter(|w| *w > 0.0))));
        let (Some(model), Some(size)) = (model, size) else { return };
        self.out(json!({ "type": "system", "subtype": "context", "model": model, "used": used, "size": size }));
    }

    /// The agent is not signed in: try its sign-in methods of `initialize` (authMethods) in their order, but not one that needs a
    /// terminal or an env var. A method that opens a page shows its link in the chat as live text. True: one method worked.
    async fn sign_in(self: &Rc<Self>) -> bool {
        let methods: Vec<Value> = self.st(|s| s.auth_methods.clone()).into_iter().filter(|m| !truthy(&m["type"]) || m["type"] == "agent").collect();
        for m in methods {
            self.st(|s| { s.authing = true; s.auth_err.clear(); });
            let _ = std::fs::write(&self.auth_url_file, "");
            let shown = Rc::new(RefCell::new(String::new()));
            let me = Rc::clone(self);
            let (sh, label) = (Rc::clone(&shown), if truthy(&m["name"]) { jstr(&m["name"]) } else { jstr0(&m["id"]) });
            let poll = spawn_local(async move {
                loop {
                    tokio::time::sleep(Duration::from_millis(500)).await;
                    let mut url = std::fs::read_to_string(&me.auth_url_file).ok().and_then(|t| t.trim().rsplit('\n').next().map(str::to_string)).unwrap_or_default();
                    if url.is_empty() {
                        let e = me.st(|s| s.auth_err.clone());
                        url = auth_url_in(&e).unwrap_or_default();
                    }
                    if url.is_empty() || url == *sh.borrow() { continue; }
                    *sh.borrow_mut() = url.clone();
                    // The app opens its sign-in sheet with the link (mttyd puts it in `login` of the session).
                    me.out(json!({ "type": "system", "subtype": "auth", "url": url, "method": label }));
                }
            });
            let res = self.call("authenticate", json!({ "methodId": m["id"] })).await;
            poll.abort();
            self.st(|s| s.authing = false);
            if !shown.borrow().is_empty() { self.out(json!({ "type": "system", "subtype": "auth", "url": null })); }
            if res.is_ok() { return true; }
        }
        false
    }

    // ---- a turn --------------------------------------------------------------------------------------------------------

    /// Antigravity ACP supports mid-turn steering: sending session/prompt while a turn runs injects the message after the
    /// active step instead of holding until turn end. Other ACP agents queue locally until the turn finishes.
    fn can_steer(&self) -> bool {
        self.row.steer
    }

    fn send(self: &Rc<Self>, message: Value) {
        let me = Rc::clone(self);
        let f: std::pin::Pin<Box<dyn Future<Output = ()>>> = Box::pin(async move { me.send_inner(message).await });
        spawn_local(f);
    }

    async fn send_inner(self: &Rc<Self>, message: Value) {
        let caps = self.st(|s| s.caps.prompt.clone());
        let prompt = prompt_of(&message["content"], &caps, &|p| std::fs::read(p).ok().map(|b| base64(&b)), &file_text);
        let session = self.st(|s| s.session.clone());
        if prompt.is_empty() {
            self.out(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "", "session_id": session }));
            return;
        }
        if self.st(|s| s.busy) && !self.can_steer() {
            self.st(|s| s.queue.push_back(message));
            return;
        }
        let steering = self.st(|s| { let b = s.busy; s.busy = true; s.in_flight += 1; s.sent = true; b });
        if !steering { self.st(|s| s.plan_id = format!("plan-{}", now_ms())); } // a plan of this turn gets its own card (unique after a resume too)
        self.st(|s| s.idle_gen += 1);
        self.flush(); // flush any buffered text before the user message in transcript order
        // The message of the user goes into the transcript too: the chat shows it after a reload, and History takes its title from it.
        let said: Vec<&str> = prompt.iter().filter(|b| b["type"] == "text").filter_map(|b| b["text"].as_str()).collect();
        if !said.is_empty() { self.log("user", json!({ "role": "user", "content": said.join("\n") })); }
        if !steering { self.out(json!({ "type": "stream_event", "event": { "type": "message_start" } })); }
        let res = self.call("session/prompt", json!({ "sessionId": session, "prompt": prompt })).await;
        let left = self.st(|s| { s.in_flight = (s.in_flight - 1).max(0); s.in_flight });
        if left > 0 { return; } // a newer steering prompt owns the active turn and will emit the final result
        self.flush();
        let session = self.st(|s| s.session.clone());
        match res {
            Err(e) => self.out(json!({ "type": "result", "subtype": "error", "is_error": true, "result": e.message, "session_id": session })),
            Ok(res) => {
                // The context is what the last model call read: usage_update (Antigravity, DeepSeek Harness) or the last
                // response_completed (Grok) give it. The usage of a turn sums every call of it, so a turn with tool calls would
                // count the context many times. Grok puts the usage of the turn in _meta. DeepSeek Harness reports no usage here.
                let u = [&res["usage"], &res["_meta"]["usage"]].into_iter().find(|v| truthy(v)).cloned().unwrap_or_else(|| json!({}));
                let n = |k: &str| if truthy(&u[k]) { u[k].clone() } else { json!(0) };
                let (ctx, windows, model) = self.st(|s| (s.ctx, s.windows.clone(), s.model.clone()));
                let usage = match ctx {
                    Some((used, _)) => json!({ "input_tokens": used, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0, "output_tokens": n("outputTokens") }),
                    None => json!({
                        "input_tokens": n("inputTokens"), "cache_read_input_tokens": n("cachedReadTokens"),
                        "cache_creation_input_tokens": if truthy(&u["cachedWriteTokens"]) { n("cachedWriteTokens") } else { n("cacheCreationTokens") },
                        "output_tokens": n("outputTokens"),
                    }),
                };
                self.out(json!({ "type": "assistant", "message": { "role": "assistant", "content": [], "usage": usage } }));
                let mut r = json!({ "type": "result", "subtype": "success", "is_error": false, "result": "", "session_id": session, "total_cost_usd": 0, "usage": {} });
                if truthy(&res["stopReason"]) { r["stop_reason"] = res["stopReason"].clone(); }
                let size = ctx.map(|c| c.1).filter(|s| *s != 0.0).or_else(|| model.as_ref().and_then(|m| windows.iter().find(|(k, _)| k == m)).map(|(_, w)| *w));
                if let Some(size) = size {
                    r["modelUsage"] = json!({ model.clone().unwrap_or_else(|| "null".into()): { "contextWindow": size } });
                }
                self.out(r);
                self.ask_open();
            }
        }
        self.st(|s| { s.busy = false; s.running.clear(); });
        if let Some(next) = self.st(|s| s.queue.pop_front()) { self.send(next); } // no gap: send sets busy at once, so a new message cannot pass the queue
    }

    async fn slash(self: &Rc<Self>, name: &str, args: &str) {
        let echo = format!("/{name}{}", if args.is_empty() { String::new() } else { format!(" {args}") });
        let r: Result<(), RpcErr> = async {
            match name {
                "new" => {
                    self.ask_close();
                    let r = self.start_session(None).await;
                    // The messages that came during the start go now, to the new session (or to the old one after a failure).
                    let backlog = std::mem::take(&mut *self.backlog.borrow_mut());
                    for m in backlog { self.handle(&m); }
                    r?;
                    self.say(&echo, "A new conversation started.");
                }
                "model" if !args.is_empty() => {
                    let a = args.trim();
                    let models = self.st(|s| s.models.clone());
                    let id = models.iter().find(|m| m["modelId"] == a || m["name"] == a).map(|m| jstr0(&m["modelId"])).filter(|s| !s.is_empty()).unwrap_or_else(|| a.to_string());
                    // set_model keeps the base model of a flattened id ("gemini-4-neon-high" sets gemini-4-neon and the level high).
                    self.set_model(&id).await?;
                    self.status();
                    self.say(&echo, &format!("Model: {}", self.st(|s| s.model.clone()).unwrap_or_else(|| "null".into())));
                }
                "model" => {
                    let (models, model) = self.st(|s| (s.models.clone(), s.model.clone()));
                    let list: Vec<String> = models.iter().map(|m| format!("- `{}`: {}", jstr0(&m["modelId"]), jstr0(&m["name"]))).collect();
                    self.say(&echo, &format!("**Models** (now {})\n\n{}", model.unwrap_or_else(|| "null".into()), list.join("\n")));
                }
                "status" => {
                    let (model, session) = self.st(|s| (s.model.clone(), s.session.clone()));
                    self.say(&echo, &["**Status**".to_string(), String::new(), format!("- Model: {}", model.unwrap_or_else(|| "null".into())), format!("- Session: `{}`", session.unwrap_or_default()), format!("- Folder: `{}`", self.cwd.display())].join("\n"));
                }
                "add-dir" => {
                    let a = args.trim();
                    let expanded = if a == "~" || a.starts_with("~/") { format!("{}{}", self.home.display(), &a[1..]) } else { a.to_string() };
                    let dir = resolve(&self.cwd, &expanded);
                    let (can, busy, sent, extra) = self.st(|s| (truthy(&s.caps.session_capabilities["additionalDirectories"]), s.busy, s.sent, s.extra_dirs.clone()));
                    if !can { self.say(&echo, "This agent cannot use more folders."); }
                    else if a.is_empty() {
                        let now = if extra.is_empty() { String::new() } else { format!("\n\nNow: {}", extra.iter().map(|d| format!("`{d}`")).collect::<Vec<_>>().join(", ")) };
                        self.say(&echo, &format!("Give a folder: `/add-dir ~/projects/other`.{now}"));
                    }
                    else if !dir.is_dir() { self.say(&echo, &format!("No such folder: `{}`", dir.display())); }
                    else if busy { self.say(&echo, "Wait for the reply to end, then add the folder."); }
                    else {
                        let d = dir.to_string_lossy().into_owned();
                        self.st(|s| if !s.extra_dirs.contains(&d) { s.extra_dirs.push(d.clone()) });
                        // A chat with no turn yet has nothing to load: it starts new. Otherwise load the same session with the new list.
                        if sent { let s = self.st(|s| s.session.clone()); self.start_session(s).await?; } else { self.start_session(None).await?; }
                        self.say(&echo, &format!("Folder added: `{d}`"));
                    }
                }
                "help" => {
                    let list: Vec<String> = SLASH.iter().map(|(n, d)| format!("- `/{n}`: {d}")).collect();
                    self.say(&echo, &format!("**Commands**\n\n{}", list.join("\n")));
                }
                _ => {}
            }
            Ok(())
        }.await;
        if let Err(e) = r { self.say(&echo, &format!("The command failed: {}", e.message)); }
        let session = self.st(|s| s.session.clone());
        self.out(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "", "session_id": session }));
    }

    fn control(self: &Rc<Self>, m: &Value) {
        let r = &m["request"];
        let sub = r["subtype"].as_str().unwrap_or("");
        if sub == "slash" {
            let me = Rc::clone(self);
            let (c, a) = (jstr0(&r["command"]), if truthy(&r["args"]) { jstr(&r["args"]) } else { String::new() });
            spawn_local(async move { me.slash(&c, &a).await });
        }
        if sub == "interrupt" && self.st(|s| s.busy) {
            let session = self.st(|s| s.session.clone());
            self.write(json!({ "method": "session/cancel", "params": { "sessionId": session } }));
            for (_, t) in self.terms.borrow().iter() { self.term_kill(t); } // a Stop ends the commands that the agent runs here too
            // ACP: every pending permission request gets the outcome "cancelled". The app card goes away too.
            for id in self.st(|s| s.waiting.keys()) {
                self.st(|s| s.waiting.remove(&id));
                self.write(json!({ "id": id_value(&id), "result": { "outcome": { "outcome": "cancelled" } } }));
                self.out(json!({ "type": "control_cancel_request", "request_id": id }));
            }
        }
        if sub == "set_model" && truthy(&r["model"]) {
            let (me, model) = (Rc::clone(self), jstr(&r["model"]));
            spawn_local(async move { let _ = me.set_model(&model).await; me.status(); });
        }
        if sub == "set_permission_mode" {
            let (me, mode) = (Rc::clone(self), jstr0(&r["mode"]));
            spawn_local(async move { let _ = me.set_mode(&mode).await; me.status(); });
        }
        if sub == "set_effort" && truthy(&r["effort"]) {
            let (me, effort) = (Rc::clone(self), jstr(&r["effort"]));
            spawn_local(async move { let _ = me.set_effort(&effort).await; me.status(); });
        }
        self.out(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": m["request_id"], "response": {} } }));
    }

    // ---- the updates of the agent --------------------------------------------------------------------------------------

    fn on_update(self: &Rc<Self>, u: &Value) {
        if self.st(|s| s.loading) {
            // the replay of a resumed chat
            self.st(|s| if let Some(r) = s.replay.as_mut() { r.push(u.clone()) });
            return;
        }
        let kind = u["sessionUpdate"].as_str().unwrap_or("");
        match kind {
            "agent_message_chunk" => {
                let t = jstr0(&u["content"]["text"]);
                if self.st(|s| !s.thought.is_empty()) { self.flush_thought(); }
                let first = self.st(|s| { s.text.push_str(&t); !std::mem::replace(&mut s.live_block, true) });
                if first { self.out(json!({ "type": "stream_event", "event": { "type": "content_block_start", "content_block": { "type": "text" } } })); }
                self.out(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "text_delta", "text": t } } }));
            }
            "agent_thought_chunk" => {
                let t = jstr0(&u["content"]["text"]);
                let text = self.st(|s| s.text.clone());
                if !text.is_empty() {
                    // the text came first: write it before the thought
                    if !text.trim().is_empty() { self.assistant(json!([{ "type": "text", "text": text }])); }
                    self.end_live();
                    self.st(|s| { s.text.clear(); s.live_block = false; });
                }
                self.st(|s| s.thought.push_str(&t));
                self.out(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "thinking_delta", "thinking": t } } }));
            }
            "tool_call" | "tool_call_update" => self.on_tool(u),
            // The checklist of the agent (Grok sends it; Antigravity and Cursor do not). The app shows TodoWrite as a checklist
            // card: one card for each turn, updated in place by the same id. Its result marks it as no longer pending.
            "plan" => {
                self.flush();
                let id = self.st(|s| s.plan_id.clone());
                self.assistant(json!([{ "type": "tool_use", "id": id, "name": "TodoWrite", "input": { "todos": plan_todos(&u["entries"]) } }]));
                if self.st(|s| s.plan_shown.insert(id.clone())) {
                    self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": "Plan updated" }] }));
                }
            }
            // The slash commands of the agent: the hints of the app (the parser of mttyd keeps them).
            "available_commands_update" => self.out(json!({ "type": "system", "subtype": "commands", "slash_commands": command_hints(&u["availableCommands"]) })),
            // Switching model can change available/active thinking levels (or remove thought_level for Orchestrator).
            "config_option_update" => { if self.apply_config_options(&u["configOptions"]) { self.status(); } }
            // The agent changed its mode itself (plan mode ends): the pill of the app follows.
            "current_mode_update" => {
                if truthy(&u["currentModeId"]) && self.st(|s| s.modes.is_some()) {
                    let id = jstr(&u["currentModeId"]);
                    self.st(|s| if let Some(m) = s.modes.as_mut() { m.current = Some(id) });
                    self.status();
                }
            }
            "usage_update" => {
                if let (Some(used), Some(size)) = (u["used"].as_f64(), u["size"].as_f64()) {
                    if used >= 0.0 && size > 0.0 {
                        let (new, model) = self.st(|s| {
                            s.ctx = Some((used, size));
                            let model = s.model.clone().filter(|m| !m.is_empty());
                            let new = model.clone().is_some_and(|m| s.windows.iter().find(|(k, _)| *k == m).map(|(_, w)| *w) != Some(size));
                            if let (true, Some(m)) = (new, model.clone()) { set_window(s, m, size); }
                            (new, model)
                        });
                        if new && model.is_some() { self.save_models(); }
                        self.context(used);
                    }
                }
            }
            // The agent names the chat (Antigravity): History reads the title line of the transcript (`claudeTitle`).
            "session_info_update" => {
                if let Some(t) = u["title"].as_str().filter(|t| !t.trim().is_empty()) {
                    if !self.notes_only {
                        let session = self.st(|s| s.session.clone());
                        self.append(&json!({ "type": "ai-title", "aiTitle": t.trim(), "sessionId": session }));
                    }
                }
            }
            _ => {}
        }
        // agy answers on its own when a subagent ends: text between turns, then a usage_update, and no turn end. The bridge
        // writes that text after a quiet IDLE_FLUSH_MS, or at the usage_update. In a turn a slow provider can pause mid-reply,
        // so only a usage_update (agy sends it when its message ends) arms the quiet flush: while a background command runs,
        // session/prompt stays open after the reply (a later chunk starts a new item). An agent with its own store writes
        // the reply itself, maybe only at the turn end: its live text stays until then.
        if self.st(|s| !s.text.is_empty() || !s.thought.is_empty()) {
            let gn = self.st(|s| { s.idle_gen += 1; s.idle_gen });
            let busy = self.st(|s| s.busy);
            if kind == "usage_update" && !busy {
                self.flush();
            } else if !busy || (kind == "usage_update" && !self.notes_only) {
                let me = Rc::clone(self);
                spawn_local(async move {
                    tokio::time::sleep(Duration::from_millis(IDLE_FLUSH_MS)).await;
                    if me.st(|s| s.idle_gen) == gn { me.flush(); }
                });
            }
        }
    }

    fn on_tool(self: &Rc<Self>, u: &Value) {
        // An update can bring the input (rawInput, title, locations) after the first tool_call, and a tool_call can come done.
        // The call keeps all fields it got; a changed input writes the tool_use again with the same id (the chat item updates).
        // agy marks an answered question done at the next turn: its card has the answer already.
        let id = jstr0(&u["toolCallId"]);
        if self.st(|s| s.answered.contains(&id) || s.quiet.contains(&id)) { return; }
        let prev = self.st(|s| s.tools.get(&id).cloned());
        let step = tool_step(prev.as_ref(), u, now_ms());
        if is_plan_toggle(&step.call) {
            self.st(|s| { s.quiet.insert(id.clone()); s.tools.remove(&id); });
            return;
        }
        self.flush();
        self.st(|s| s.tools.insert(id.clone(), step.call.clone()));
        // A call that shows a client terminal: its output goes live to this card.
        for c in u["content"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
            if c["type"] == "terminal" {
                if let Some(t) = self.term_get(&jstr0(&c["terminalId"])) {
                    t.borrow_mut().tool = Some(id.clone());
                    self.term_live(&t);
                }
            }
        }
        // A question that agy leaves pending: the form of the app opens when the turn ends (ask_open).
        let questions = agy_questions(&step.call);
        if let (Some(q), false) = (&questions, step.done) { self.st(|s| s.asks.insert(id.clone(), Ask { questions: Some(q.clone()), plan: None, shown: false })); }
        if step.done { self.st(|s| s.asks.remove(&id)); }
        // A plan to approve: the approval card of the app opens when the turn ends, as ExitPlanMode of Claude Code.
        let in_plan = self.st(|s| s.modes.as_ref().is_some_and(|m| m.current.as_deref() == Some("plan")));
        let plan = if step.done && step.call["status"] == "completed" && in_plan { agy_plan(&step.call) } else { None };
        if let Some(p) = plan { self.st(|s| s.asks.insert(id.clone(), Ask { questions: None, plan: Some(p), shown: false })); }
        if let Some(use_) = &step.use_ { self.assistant(json!([{ "type": "tool_use", "id": id, "name": use_.name, "input": use_.input }])); }
        // The tool calls go to the transcript only: the stream says that one runs, so mttyd does not take a long tool for a
        // silent service (headless.js, trackTools).
        if !step.done && self.st(|s| s.running.insert(id.clone())) { self.out(json!({ "type": "system", "subtype": "tool_started", "tool_use_id": id })); }
        if step.done && self.st(|s| s.running.remove(&id)) { self.out(json!({ "type": "system", "subtype": "tool_ended", "tool_use_id": id })); }
        if step.done {
            self.st(|s| s.tools.remove(&id));
            // The final result follows: no live output may come after it.
            for (_, t) in self.terms.borrow().iter() {
                let mut t = t.borrow_mut();
                if t.tool.as_deref() == Some(id.as_str()) { t.timer_on = false; t.timer_gen += 1; t.tool = None; }
            }
            if self.live_tools.borrow_mut().remove(&id) { self.out(json!({ "type": "tool_progress", "tool_use_id": id, "done": true })); }
            let failed = step.call["status"] == "failed";
            // A started Antigravity subagent works on after its call: the result says so in the words of Claude Code, so mttyd
            // and the app mark the tab as running. The tab ends with the notice of watch_subagents.
            // A command that went on as a background task, or a timer: the frames of Claude Code, so mttyd and the app list them
            // in the background tasks (headless.js, trackShells and trackCrons).
            if let (false, Some((bg_id, _))) = (failed, bg_task(&step.call)) {
                if !self.st(|s| s.bg.has(&bg_id)) {
                    let command = jstr0(&tool_of(&step.call).input["command"]);
                    let at = step.call["at"].as_f64().filter(|a| *a != 0.0).map(|a| a as i64).unwrap_or_else(now_ms);
                    self.st(|s| s.bg.insert(bg_id.clone(), Task { tool: id.clone(), command, at, cron_id: None }));
                    self.out(json!({ "type": "system", "subtype": "task_started", "task_id": bg_id, "tool_use_id": id, "task_type": "local_bash", "is_backgrounded": true }));
                    self.watch_tasks();
                }
            }
            if let (false, Some(job)) = (failed, agy_job(&step.call)) {
                let task_id = bg_task_id(&raw_text(&step.call));
                let mut o = json!({ "type": "system", "subtype": "cron_scheduled", "id": job.id });
                if let Some(t) = &task_id { o["task_id"] = json!(t); }
                o["tool_use_id"] = json!(id);
                o["once"] = json!(job.cron.is_none());
                o["next"] = json!(job.next);
                self.out(o);
                if let Some(t) = task_id {
                    if !self.st(|s| s.bg.has(&t)) {
                        let at = step.call["at"].as_f64().filter(|a| *a != 0.0).map(|a| a as i64).unwrap_or_else(now_ms);
                        self.st(|s| s.bg.insert(t, Task { tool: id.clone(), command: String::new(), at, cron_id: Some(job.id.clone()) }));
                        self.watch_tasks();
                    }
                }
            }
            if !failed && is_agy_tool(&step.call, "manage_task") {
                let raw = or(or(&step.call["rawInput"], &step.call["args"]), &Value::Null).clone();
                if jstr0(&raw["Action"]).to_lowercase() == "kill" && truthy(&raw["TaskId"]) {
                    let tid = jstr(&raw["TaskId"]);
                    match self.st(|s| s.bg.get(&tid).cloned()) {
                        Some(task) => self.end_task(&tid, &task, "stopped", None),
                        None => self.out(json!({ "type": "system", "subtype": "cron_cancelled", "id": tid })),
                    }
                }
            }
            let sub = is_agy_subagent(&step.call) && !failed;
            if sub { self.st(|s| s.open.insert(id.clone())); self.watch_subagents(); }
            let content = if sub {
                format!("Async agent launched: {}", jstr0(&tool_of(&step.call).input["description"]))
            } else {
                let t = result_text(&step.call);
                if t.is_empty() { self.term_text(&step.call) } else { t }
            };
            self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": content, "is_error": failed }] }));
        }
        if step.use_.is_some() || step.done { self.end_live(); }
    }

    // ---- subagents and background tasks of agy --------------------------------------------------------------------------

    fn brain(&self) -> PathBuf {
        agy_brain(&self.home)
    }

    /// The open Antigravity subagents (their tool call ids). agy ends a turn before its subagents end and tells the chat nothing
    /// over ACP: the bridge reads the files of agy every 3 s and writes a notice for each subagent that ended. No new turn
    /// starts: the results come with the next message of the user (a turn of its own would spend quota).
    fn watch_subagents(self: &Rc<Self>) {
        if self.st(|s| s.watch.is_some() || s.open.is_empty()) { return; }
        let me = Rc::clone(self);
        let h = spawn_local(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(SUBAGENT_POLL_MS)).await;
                let session = me.st(|s| s.session.clone()).unwrap_or_default();
                for s in agy_subagents(&session, &me.brain()) {
                    let Some(tool) = s.tool.clone().filter(|_| s.done) else { continue };
                    if !me.st(|st| st.open.remove(&tool)) { continue; }
                    me.note("user", json!({ "role": "user", "content": agy_end_notice(&tool, &s.role, s.result.as_deref()) }));
                }
                if me.st(|s| s.open.is_empty()) {
                    me.st(|s| s.watch = None);
                    break;
                }
            }
        });
        self.st(|s| s.watch = Some(h));
    }

    /// The background tasks of agy (a command past WaitMsBeforeAsync). agy tells the chat nothing over ACP when one ends: it
    /// writes a message "Task id <id> finished|was canceled with result" to the files of the chat. A Stop ends them all
    /// ("user force cancellation"): agy cancels every task of the chat with its turn.
    fn end_task(&self, id: &str, task: &Task, status: &'static str, e: Option<&TaskEnd>) {
        self.st(|s| s.bg.remove(id));
        if let Some(c) = &task.cron_id {
            self.out(json!({ "type": "system", "subtype": "cron_cancelled", "id": c }));
            return;
        }
        self.out(json!({ "type": "system", "subtype": "task_notification", "task_id": id, "tool_use_id": task.tool, "status": status }));
        let end = e.cloned().unwrap_or(TaskEnd { id: id.into(), status, code: None, result: String::new(), at: None });
        self.note("user", json!({ "role": "user", "content": agy_task_notice(&task.tool, &task.command, &end) }));
    }

    fn watch_tasks(self: &Rc<Self>) {
        if self.st(|s| s.bg_watch.is_some() || s.bg.len() == 0) { return; }
        let me = Rc::clone(self);
        let h = spawn_local(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(SUBAGENT_POLL_MS)).await;
                let session = me.st(|s| s.session.clone()).unwrap_or_default();
                for e in agy_task_ends(&session, &me.brain()) {
                    if e.id == "*" {
                        let all: Vec<(String, Task)> = me.st(|s| s.bg.0.clone());
                        for (id, task) in all {
                            let at = e.at.unwrap_or(0);
                            if at == 0 || task.at == 0 || at + 1000 >= task.at { me.end_task(&id, &task, e.status, Some(&e)); }
                        }
                        continue;
                    }
                    if let Some(task) = me.st(|s| s.bg.get(&e.id).cloned()) { me.end_task(&e.id, &task, e.status, Some(&e)); }
                }
                if me.st(|s| s.bg.len() == 0) {
                    me.st(|s| s.bg_watch = None);
                    break;
                }
            }
        });
        self.st(|s| s.bg_watch = Some(h));
    }

    /// A resumed chat: the subagents that it started and that have no notice yet are open again.
    fn reopen_subagents(self: &Rc<Self>) {
        let Some(path) = self.st(|s| s.transcript.clone()) else { return };
        let Ok(text) = std::fs::read_to_string(path) else { return };
        let session = self.st(|s| s.session.clone()).unwrap_or_default();
        for s in agy_subagents(&session, &self.brain()) {
            if let Some(t) = &s.tool {
                if text.contains(&format!("\"tool_use_id\":\"{t}\"")) && !text.contains(&format!("<tool-use-id>{t}</tool-use-id>")) {
                    self.st(|st| st.open.insert(t.clone()));
                }
            }
        }
        self.watch_subagents();
    }

    // ---- questions and plans -------------------------------------------------------------------------------------------

    /// The questions of the turn that ended go to the app as the form of AskUserQuestion. After the result: a result clears the
    /// open cards of mttyd. The answer comes back as the next message of the user, since agy ended the turn already.
    fn ask_open(&self) {
        let asks: Vec<(String, Ask)> = self.st(|s| s.asks.0.clone());
        for (id, a) in asks {
            if a.shown { continue; }
            self.st(|s| if let Some((_, x)) = s.asks.0.iter_mut().find(|(k, _)| *k == id) { x.shown = true });
            let request = match &a.plan {
                Some(p) => json!({ "subtype": "can_use_tool", "tool_name": "ExitPlanMode", "input": { "plan": p }, "permission_suggestions": [] }),
                None => json!({ "subtype": "can_use_tool", "tool_name": "AskUserQuestion", "input": { "questions": a.questions }, "permission_suggestions": [] }),
            };
            self.out(json!({ "type": "control_request", "request_id": format!("ask-{id}"), "request": request }));
        }
    }

    /// The card of a closed question ends too: a tool_use with no result spins for ever.
    fn ask_close(&self) {
        let asks: Vec<(String, Ask)> = self.st(|s| s.asks.0.clone());
        if asks.is_empty() { return; }
        for (id, a) in asks {
            self.out(json!({ "type": "control_cancel_request", "request_id": format!("ask-{id}") }));
            if a.plan.is_some() { continue; } // the card of the plan file ended already
            self.st(|s| { s.tools.remove(&id); s.answered.insert(id.clone()); });
            self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": "Answered in the chat" }] }));
        }
        self.st(|s| s.asks.clear());
        self.end_live();
    }

    fn ask_answer(self: &Rc<Self>, id: &str, response: &Value) {
        let Some(a) = self.st(|s| s.asks.remove(id)) else { return };
        // An approved plan: agy leaves plan mode (to default: it asks before edits and commands) and goes on. No: it keeps
        // planning, and the user says what to change in a message.
        if a.plan.is_some() {
            if response["behavior"] != "allow" { return; }
            let me = Rc::clone(self);
            spawn_local(async move {
                let _ = me.set_mode("manual").await;
                me.status();
                me.send(json!({ "role": "user", "content": [{ "type": "text", "text": "I approve the plan. Go ahead." }] }));
            });
            return;
        }
        self.st(|s| { s.tools.remove(id); s.answered.insert(id.to_string()); });
        let given = if response["behavior"] == "allow" { response["updatedInput"]["answers"].clone() } else { Value::Null };
        let text = if truthy(&given) { answer_text(a.questions.as_ref().unwrap_or(&Value::Null), &given) } else { String::new() };
        self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": if text.is_empty() { "The user closed the questions without an answer".to_string() } else { text.clone() }, "is_error": text.is_empty() }] }));
        self.end_live();
        if !text.is_empty() { self.send(json!({ "role": "user", "content": [{ "type": "text", "text": text }] })); }
    }

    // ---- client terminals (ACP terminal/*) -----------------------------------------------------------------------------
    // The agent asks the bridge to run a command (Grok does; Antigravity and Cursor run their own). The bridge runs it in the
    // folder of the chat, keeps the newest output up to outputByteLimit, and sends the output live to the tool card of the call
    // that shows the terminal (tool_progress; mttyd makes it a running result item).

    fn term_get(&self, id: &str) -> Option<TermRef> {
        self.terms.borrow().iter().find(|(k, _)| k == id).map(|(_, t)| Rc::clone(t))
    }

    fn term_live(self: &Rc<Self>, t: &TermRef) {
        let gn = {
            let mut g = t.borrow_mut();
            if g.tool.is_none() || g.timer_on { return; }
            g.timer_on = true;
            g.timer_gen += 1;
            g.timer_gen
        };
        let (me, t) = (Rc::clone(self), Rc::clone(t));
        spawn_local(async move {
            tokio::time::sleep(Duration::from_millis(250)).await;
            let (tool, text) = {
                let mut g = t.borrow_mut();
                if g.timer_gen != gn || !g.timer_on { return; }
                g.timer_on = false;
                let Some(tool) = g.tool.clone() else { return };
                (tool, g.out.text(Some(4000)))
            };
            me.live_tools.borrow_mut().insert(tool.clone());
            me.out(json!({ "type": "tool_progress", "tool_use_id": tool, "output": text }));
        });
    }

    fn term_end(self: &Rc<Self>, t: &TermRef, exit: Value) {
        let waits = {
            let mut g = t.borrow_mut();
            if g.exit.is_some() { return; }
            g.exit = Some(exit.clone());
            std::mem::take(&mut g.waits)
        };
        self.term_live(t);
        for id in waits { self.write(json!({ "id": id, "result": exit })); }
    }

    fn term_create(self: &Rc<Self>, p: &Value) -> Value {
        let command = jstr0(&p["command"]);
        let args: Vec<String> = p["args"].as_array().map(|a| a.iter().map(jstr).collect()).unwrap_or_default();
        let mut cmd = if args.is_empty() { let mut c = Command::new("/bin/sh"); c.arg("-c").arg(&command); c } else { let mut c = Command::new(&command); c.args(&args); c };
        cmd.current_dir(if truthy(&p["cwd"]) { PathBuf::from(jstr(&p["cwd"])) } else { self.cwd.clone() });
        cmd.env_clear().envs(&self.env.vars);
        for e in p["env"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) { cmd.env(jstr0(&e["name"]), jstr0(&e["value"])); }
        cmd.stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped());
        // Its own process group: a kill ends the command and the programs it started, not only the shell.
        cmd.process_group(0);
        // The agent names the limit; a huge one would keep all the output in memory.
        const MAX_TERM_OUTPUT: usize = 16 * 1024 * 1024;
        let limit = if truthy(&p["outputByteLimit"]) { p["outputByteLimit"].as_f64().filter(|v| v.is_finite() && *v > 0.0).map_or(1_000_000, |v| (v as usize).min(MAX_TERM_OUTPUT)) } else { 1_000_000 };
        let t: TermRef = Rc::new(RefCell::new(Term { pid: None, out: TailBuffer::new(limit), exit: None, waits: vec![], tool: None, timer_on: false, timer_gen: 0 }));
        let spawned = cmd.spawn();
        let me = Rc::clone(self);
        let tt = Rc::clone(&t);
        match spawned {
            Ok(mut child) => {
                t.borrow_mut().pid = child.id();
                spawn_local(async move {
                    let _stdin = child.stdin.take();
                    let (so, se) = (child.stdout.take(), child.stderr.take());
                    tokio::join!(me.pump(so, &tt), me.pump(se, &tt));
                    let exit = match child.wait().await {
                        Ok(st) => json!({ "exitCode": st.code(), "signal": signal_name(&st) }),
                        Err(_) => json!({ "exitCode": 127, "signal": null }),
                    };
                    me.term_end(&tt, exit);
                });
            }
            Err(e) => {
                let msg = if e.kind() == std::io::ErrorKind::NotFound { format!("spawn {command} ENOENT") } else { e.to_string() };
                spawn_local(async move {
                    tokio::task::yield_now().await;
                    tt.borrow_mut().out.push(format!("{msg}\n").as_bytes());
                    me.term_live(&tt);
                    me.term_end(&tt, json!({ "exitCode": 127, "signal": null }));
                });
            }
        }
        let id = format!("term-{}", self.term_seq.get() + 1);
        self.term_seq.set(self.term_seq.get() + 1);
        self.terms.borrow_mut().push((id.clone(), Rc::clone(&t)));
        // Grok names no terminal in its tool call: the open command call whose command is in this one (else the newest) shows it.
        let tool = self.term_tool_for(&command, &args);
        t.borrow_mut().tool = tool;
        json!({ "terminalId": id })
    }

    async fn pump<R: tokio::io::AsyncRead + Unpin>(self: &Rc<Self>, r: Option<R>, t: &TermRef) {
        let Some(mut r) = r else { return };
        let mut buf = vec![0u8; 8192];
        loop {
            match r.read(&mut buf).await {
                Ok(0) | Err(_) => break,
                Ok(n) => { t.borrow_mut().out.push(&buf[..n]); self.term_live(t); }
            }
        }
    }

    fn term_tool_for(&self, command: &str, args: &[String]) -> Option<String> {
        let line = std::iter::once(command.to_string()).chain(args.iter().cloned()).collect::<Vec<_>>().join(" ");
        let open: Vec<(String, Value)> = self.st(|s| s.tools.0.iter().filter(|(_, c)| c["kind"] == "execute" || tool_of(c).name == "Bash").cloned().collect());
        let cmd_of = |c: &Value| -> String {
            let t = tool_of(c);
            let v = [&t.input["command"], &c["_meta"]["x.ai/tool"]["input"]["command"]].into_iter().find(|v| truthy(v)).cloned().unwrap_or(Value::Null);
            jstr0(&v)
        };
        open.iter().rev().find(|(_, c)| { let x = cmd_of(c); !x.is_empty() && line.contains(&x) }).or(open.last()).map(|(k, _)| k.clone())
    }

    fn term_kill(&self, t: &TermRef) {
        let g = t.borrow();
        if g.exit.is_none() {
            if let Some(pid) = g.pid { unsafe { libc::kill(-(pid as i32), libc::SIGTERM); } }
        }
    }

    fn terminal(self: &Rc<Self>, id: &Value, method: &str, p: &Value) {
        if method == "terminal/create" {
            let r = self.term_create(p);
            return self.write(json!({ "id": id, "result": r }));
        }
        let tid = if p["terminalId"].is_null() { "undefined".to_string() } else { jstr(&p["terminalId"]) };
        let Some(t) = self.term_get(&tid) else {
            return self.write(json!({ "id": id, "error": { "code": -32602, "message": format!("unknown terminal: {tid}") } }));
        };
        match method {
            "terminal/output" => {
                let g = t.borrow();
                let mut r = json!({ "output": g.out.text(None), "truncated": g.out.truncated() });
                if let Some(e) = &g.exit { r["exitStatus"] = e.clone(); }
                self.write(json!({ "id": id, "result": r }));
            }
            "terminal/wait_for_exit" => {
                let exit = t.borrow().exit.clone();
                match exit {
                    Some(e) => self.write(json!({ "id": id, "result": e })),
                    None => t.borrow_mut().waits.push(id.clone()),
                }
            }
            "terminal/kill" => { self.term_kill(&t); self.write(json!({ "id": id, "result": {} })); }
            "terminal/release" => {
                self.term_kill(&t);
                { let mut g = t.borrow_mut(); g.timer_on = false; g.timer_gen += 1; }
                self.terms.borrow_mut().retain(|(k, _)| *k != tid);
                self.write(json!({ "id": id, "result": {} }));
            }
            _ => self.write(json!({ "id": id, "error": { "code": -32601, "message": format!("unsupported: {method}") } })),
        }
    }

    /// The output of the terminal that a tool call shows: its result when the agent sends no text of its own.
    fn term_text(&self, call: &Value) -> String {
        call["content"].as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().filter(|c| c["type"] == "terminal")
            .map(|c| self.term_get(&jstr0(&c["terminalId"])).map(|t| t.borrow().out.text(None)).unwrap_or_default()).collect::<String>().trim().to_string()
    }

    // ---- requests of the agent ---------------------------------------------------------------------------------------

    fn on_request(self: &Rc<Self>, id: &Value, method: &str, p: &Value) {
        if method.starts_with("terminal/") { return self.terminal(id, method, p); }
        if method != "session/request_permission" {
            return self.write(json!({ "id": id, "error": { "code": -32601, "message": format!("unsupported: {method}") } }));
        }
        let options: Vec<Value> = p["options"].as_array().cloned().unwrap_or_default();
        let allow = options.iter().find(|o| o["kind"] == "allow_once").or(options.first());
        if self.st(|s| s.bypass) {
            let mut o = json!({ "outcome": "selected" });
            if let Some(a) = allow.filter(|a| !a["optionId"].is_null()) { o["optionId"] = a["optionId"].clone(); }
            return self.write(json!({ "id": id, "result": { "outcome": o } }));
        }
        let t = tool_of(&p["toolCall"]);
        let key = jstr(id);
        self.st(|s| s.waiting.insert(key.clone(), options.clone()));
        // An "always" option of the agent is the "always" button of the app: a suggestion that the answer sends back.
        let always = if options.iter().any(|o| o["kind"] == "allow_always") { json!([{ "type": "addRules", "behavior": "allow", "destination": "session", "rules": [{ "toolName": t.name }] }]) } else { json!([]) };
        let mut input = t.input.as_object().cloned().unwrap_or_default();
        input.insert("description".into(), if truthy(&p["toolCall"]["title"]) { p["toolCall"]["title"].clone() } else { json!("") });
        self.out(json!({ "type": "control_request", "request_id": key, "request": { "subtype": "can_use_tool", "tool_name": t.name, "input": input, "permission_suggestions": always } }));
    }

    fn answer(self: &Rc<Self>, m: &Value) {
        let id = if m["response"]["request_id"].is_null() { "undefined".to_string() } else { jstr(&m["response"]["request_id"]) };
        if let Some(rest) = id.strip_prefix("ask-") {
            self.ask_answer(rest, &m["response"]["response"]);
            return;
        }
        let Some(options) = self.st(|s| s.waiting.remove(&id)) else { return };
        let pick = permission_pick(&options, &m["response"]["response"]);
        let outcome = match pick { Some(p) => json!({ "outcome": "selected", "optionId": p["optionId"] }), None => json!({ "outcome": "cancelled" }) };
        self.write(json!({ "id": id_value(&id), "result": { "outcome": outcome } }));
    }

    // ---- the two input streams -----------------------------------------------------------------------------------------

    fn on_agent_line(self: &Rc<Self>, line: &str) {
        let Ok(m) = serde_json::from_str::<Value>(line) else { return };
        if !m.is_object() { return; }
        let has_id = m.get("id").is_some();
        let method = m["method"].as_str().filter(|s| !s.is_empty());
        if let (true, Some(method)) = (has_id, method) {
            let p = if truthy(&m["params"]) { m["params"].clone() } else { json!({}) };
            self.on_request(&m["id"], method, &p);
        } else if has_id {
            let waiter = m["id"].as_i64().and_then(|i| self.pending.borrow_mut().remove(&i));
            if let Some(tx) = waiter {
                let _ = tx.send(if truthy(&m["error"]) { Err(RpcErr { message: acp_error_text(&m["error"]), code: m["error"]["code"].as_i64() }) } else { Ok(m["result"].clone()) });
            }
        } else if method == Some("session/update") {
            self.on_update(&m["params"]["update"]);
        } else if method == Some("_x.ai/session_notification") {
            // Grok: its usage and its retries come as its own notifications, its model list with the window sizes too.
            let u = &m["params"]["update"];
            let used = if u["sessionUpdate"] == "response_completed" { grok_context_used(u) } else { None };
            if let Some(used) = used {
                self.st(|s| {
                    let size = s.model.as_ref().and_then(|m| s.windows.iter().find(|(k, _)| k == m)).map(|(_, w)| *w).filter(|w| *w != 0.0).or(s.ctx.map(|c| c.1)).unwrap_or(0.0);
                    s.ctx = Some((used, size));
                });
            }
            if u["sessionUpdate"] == "retry_state" && u["type"] == "retrying" {
                self.out(json!({ "type": "system", "subtype": "api_retry", "attempt": u["attempt"], "max_retries": u["max_retries"], "retry_delay_ms": if truthy(&u["delay_ms"]) { u["delay_ms"].clone() } else { json!(0) }, "error": u["reason"] }));
            }
        } else if method == Some("_x.ai/models/update") {
            let w = windows_of(&m["params"]["availableModels"]);
            self.st(|s| for (k, v) in w { set_window(s, k, v) });
        }
    }

    fn handle(self: &Rc<Self>, m: &Value) {
        // A message that the user typed answers the open questions too: their forms close.
        match m["type"].as_str() {
            Some("user") => { self.ask_close(); self.send(if truthy(&m["message"]) { m["message"].clone() } else { json!({}) }); }
            Some("control_request") => self.control(m),
            Some("control_response") => self.answer(m),
            _ => {}
        }
    }

    fn on_input_line(self: &Rc<Self>, line: &str) {
        let Ok(m) = serde_json::from_str::<Value>(line) else { return };
        if !m.is_object() { return; }
        if self.st(|s| s.session.is_some()) { return self.handle(&m); }
        if self.renewing.get() {
            // The old turn is over: its permission answer has no request, and its interrupt has nothing to stop.
            match m["type"].as_str() {
                Some("control_response") => return,
                Some("control_request") if m["request"]["subtype"] == "interrupt" => {
                    self.out(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": m["request_id"], "response": {} } }));
                    return;
                }
                _ => {}
            }
        }
        self.backlog.borrow_mut().push(m);
    }

    /// The start: initialize, then the session (with a sign-in on the way when the agent asks), then the messages that came
    /// before the session.
    async fn boot(self: &Rc<Self>) {
        let r = self.call("initialize", json!({ "protocolVersion": 1, "clientCapabilities": { "terminal": true } })).await;
        let res = match r {
            Err(e) => Err(e),
            Ok(r) => {
                let ac = &r["agentCapabilities"];
                self.st(|s| {
                    s.auth_methods = r["authMethods"].as_array().cloned().unwrap_or_default();
                    s.caps = Caps {
                        mcp_http: truthy(&ac["mcpCapabilities"]["http"]), load_session: truthy(&ac["loadSession"]),
                        session_capabilities: ac["sessionCapabilities"].clone(), prompt: if truthy(&ac["promptCapabilities"]) { ac["promptCapabilities"].clone() } else { json!({}) },
                    };
                });
                let resume = self.var("MTTY_AGY_RESUME").filter(|r| !r.is_empty()).map(str::to_string);
                match self.start_session(resume.clone()).await {
                    // ACP: -32000 is "authentication required". The agent signs in over ACP where it can, then the session starts.
                    Err(e) if (e.code == Some(-32000) || AUTH_ERR.is_match(&e.message)) && self.sign_in().await => self.start_session(resume).await,
                    other => other,
                }
            }
        };
        match res {
            Ok(()) => {
                let backlog = std::mem::take(&mut *self.backlog.borrow_mut());
                for m in backlog { self.handle(&m); }
            }
            Err(e) => {
                let name = self.row.name;
                let signin = SIGNIN_ERR.is_match(&e.message);
                // The next step of each agent: the Sign In button under this error opens its sign-in page (AgentSignIn).
                let step = acp_sign_in(&self.kind);
                self.out(json!({ "type": "result", "subtype": "error", "is_error": true, "result": if signin { step } else { format!("{name} did not start: {}", e.message) } }));
                tokio::time::sleep(Duration::from_millis(300)).await;
                self.exit(1);
            }
        }
    }
}

static AUTH_ERR: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new(r"(?i)auth|sign.?in|log.?in|api key").unwrap());
static SIGNIN_ERR: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new(r"(?i)auth|sign|login|log in|provider|api key").unwrap());

fn set_window(s: &mut S, k: String, w: f64) {
    match s.windows.iter_mut().find(|(x, _)| *x == k) {
        Some(e) => e.1 = w,
        None => s.windows.push((k, w)),
    }
}

/// A request id back as the agent sent it: a number when the text is one.
fn id_value(id: &str) -> Value {
    match id.parse::<f64>() {
        Ok(n) if !id.trim().is_empty() => if n.fract() == 0.0 { json!(n as i64) } else { json!(n) },
        _ => json!(id),
    }
}

fn signal_name(st: &std::process::ExitStatus) -> Value {
    use std::os::unix::process::ExitStatusExt;
    match st.signal() {
        Some(1) => json!("SIGHUP"), Some(2) => json!("SIGINT"), Some(3) => json!("SIGQUIT"), Some(6) => json!("SIGABRT"), Some(9) => json!("SIGKILL"),
        Some(11) => json!("SIGSEGV"), Some(13) => json!("SIGPIPE"), Some(14) => json!("SIGALRM"), Some(15) => json!("SIGTERM"),
        Some(n) => json!(format!("SIG{n}")),
        None => Value::Null,
    }
}

/// The enabled servers of the user (~/.config/mtty/agy-mcp.json, Settings, Agents, MCP) for the ACP agents: a Claude-style
/// config for acp_mcp_servers. Stdio only.
fn user_acp_config(home: &Path) -> Value {
    let file = home.join(".config").join("mtty").join("agy-mcp.json");
    let servers = std::fs::read_to_string(file).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).map(|j| j["mcpServers"].clone()).filter(Value::is_object).unwrap_or_else(|| json!({}));
    json!({ "mcpServers": servers })
}

/// Runs the bridge until the agent ends. Returns the exit code (the code of the agent, or 1).
pub async fn main(env: Env, io: Io) -> i32 {
    let Io { mut input, out, err } = io;
    let home = PathBuf::from(env.vars.get("HOME").filter(|h| !h.is_empty()).cloned().unwrap_or_else(|| "/root".into()));
    // The tools of mtty for the agent (MTTY_AGY_MCP: a Claude-style MCP config, now the browser of mtty-browser). Each session
    // gets them at its start. A bare command gets the path of /usr/local/bin, where mttyd puts its commands.
    let which = |c: &str| if c.contains('/') || !Path::new(&format!("/usr/local/bin/{c}")).exists() { c.to_string() } else { format!("/usr/local/bin/{c}") };
    let own: Vec<Value> = env.vars.get("MTTY_AGY_MCP").and_then(|f| std::fs::read_to_string(f).ok()).and_then(|t| serde_json::from_str::<Value>(&t).ok()).map(|c| acp_mcp_servers(&c, &which)).unwrap_or_default();
    // The enabled servers of the user (~/.config/mtty/agy-mcp.json, Settings, Agents, MCP) come after the tools of mtty.
    let mine: Vec<Value> = acp_mcp_servers(&user_acp_config(&home), &which).into_iter().filter(|s| !own.iter().any(|o| o["name"] == s["name"])).collect();
    let mcp_servers: Vec<Value> = own.into_iter().chain(mine).collect();
    // The phone tools of mttyd over HTTP for this chat, when the agent takes HTTP MCP servers (with_http_phone).
    let phone = std::fs::read_to_string(home.join(".config").join("mtty").join("token")).ok().map(|t| t.trim().to_string()).filter(|t| !t.is_empty())
        .zip(env.vars.get("MTTY_SESSION").filter(|s| !s.is_empty()))
        .map(|(token, session)| json!({
            "url": format!("http://127.0.0.1:{}/mcp", env.vars.get("MTTY_PORT").filter(|p| !p.is_empty()).map(String::as_str).unwrap_or("8767")),
            "headers": { "X-Mtty-Token": token, "X-Mtty-Session": session },
        }));
    let dir = env.vars.get("MTTY_TRANSCRIPT_DIR").filter(|d| !d.is_empty()).map(PathBuf::from).unwrap_or_else(|| std::env::temp_dir().join("agy-chat"));
    let _ = std::fs::create_dir_all(&dir);
    let bypass = env.vars.get("MTTY_AGY_MODE").map(String::as_str) == Some("bypass");
    let want_mode = if bypass { Some("bypassPermissions".to_string()) } else { env.vars.get("MTTY_AGY_MODE").filter(|m| !m.is_empty()).cloned() };
    let kind = env.vars.get("MTTY_ACP_AGENT").filter(|k| row_of(k).is_some()).cloned().unwrap_or_else(|| "antigravity".into());
    let row = row_or_default(&kind);
    let spawned = match agent_spawn(&kind, &env.vars, &SpawnIo::real()) {
        Ok(s) => s,
        Err(e) => { err(&format!("Error: {e}\n")); return 1; }
    };
    // Sign-in over ACP (authenticate): an agent opens its sign-in page with $BROWSER or xdg-open. Both are a script here that
    // saves the link to a file, and the chat shows the link (sign_in). The link can also come on stderr.
    let auth_dir = std::env::temp_dir().join(format!("mtty-acp-auth-{}", &uuid4().replace('-', "")[..10]));
    let _ = std::fs::create_dir_all(&auth_dir);
    // The folder goes on every way out of main, also when a signal drops this future (`acp_bridge::run`).
    let _auth_guard = TempDir(auth_dir.clone());
    let auth_url_file = auth_dir.join("url");
    // The file goes to the script in an env var: a path in the text of a shell script would need quoting.
    let opener = auth_dir.join("xdg-open");
    let _ = std::fs::write(&opener, OPENER_SCRIPT);
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&opener, std::fs::Permissions::from_mode(0o755));
    }
    let mut agent_env: Vec<(String, String)> = spawned.env.clone();
    let mut put = |k: &str, v: String| match agent_env.iter_mut().find(|(x, _)| x == k) { Some(e) => e.1 = v, None => agent_env.push((k.into(), v)) };
    put("MTTY_AUTH_URL_FILE", auth_url_file.to_string_lossy().into_owned());
    put("BROWSER", opener.to_string_lossy().into_owned());
    let path = spawned.env.iter().find(|(k, _)| k == "PATH").map(|(_, v)| v.clone()).unwrap_or_default();
    put("PATH", format!("{}:{path}", auth_dir.display()));
    let mut cmd = Command::new(&spawned.command);
    cmd.args(&spawned.args).current_dir(&env.cwd).env_clear().envs(agent_env.iter().map(|(k, v)| (k, v)))
        .stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped()).kill_on_drop(env.kill_agent_on_drop);
    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => {
            err(&format!("Error: spawn {} {}\n", spawned.command, if e.kind() == std::io::ErrorKind::NotFound { "ENOENT".to_string() } else { e.to_string() }));
            return 1;
        }
    };
    let (agent_tx, mut agent_rx) = mpsc::unbounded_channel::<String>();
    let (exit_tx, mut exit_rx) = watch::channel::<Option<i32>>(None);
    let notes_only = env.vars.get("MTTY_AGY_NOTES_ONLY").map(String::as_str) == Some("1");
    let state = S {
        model: env.vars.get("MTTY_AGY_MODEL").filter(|m| !m.is_empty()).cloned(), bypass, want_mode,
        want_effort: env.vars.get("MTTY_AGY_EFFORT").filter(|m| !m.is_empty()).cloned(), plan_id: format!("plan-{}", now_ms()), ..Default::default()
    };
    let b = Rc::new(B {
        kind, row, cwd: env.cwd.clone(), home, dir, notes_only, auth_url_file, mcp_servers, phone, out_tx: out, err: err.clone(), agent_tx,
        pending: RefCell::new(HashMap::new()), stdout_closed: Cell::new(false), seq: Cell::new(0), terms: RefCell::new(vec![]), term_seq: Cell::new(0), live_tools: RefCell::new(HashSet::new()),
        backlog: RefCell::new(vec![]), renewing: Cell::new(false), exit: exit_tx, s: RefCell::new(state), env,
    });
    // The agent: its stdin gets our lines, its stderr goes to ours, its stdout is the JSON-RPC.
    let mut stdin = child.stdin.take().expect("piped");
    let writer = spawn_local(async move {
        while let Some(l) = agent_rx.recv().await {
            if stdin.write_all(l.as_bytes()).await.is_err() || stdin.write_all(b"\n").await.is_err() || stdin.flush().await.is_err() { break; }
        }
    });
    let mut stderr = child.stderr.take().expect("piped");
    let me = Rc::clone(&b);
    let errs = spawn_local(async move {
        let mut buf = vec![0u8; 8192];
        loop {
            match stderr.read(&mut buf).await {
                Ok(0) | Err(_) => break,
                Ok(n) => {
                    let t = String::from_utf8_lossy(&buf[..n]).into_owned();
                    (me.err)(&t);
                    me.st(|s| if s.authing {
                        s.auth_err.push_str(&t);
                        let chars: Vec<char> = s.auth_err.chars().collect();
                        if chars.len() > 4000 { s.auth_err = chars[chars.len() - 4000..].iter().collect(); }
                    });
                }
            }
        }
    });
    let stdout = child.stdout.take().expect("piped");
    let me = Rc::clone(&b);
    let reader = spawn_local(async move {
        let mut r = BufReader::new(stdout);
        let mut line = Vec::new();
        loop {
            line.clear();
            match r.read_until(b'\n', &mut line).await {
                Ok(0) | Err(_) => break,
                Ok(_) => me.on_agent_line(String::from_utf8_lossy(&line).trim_end_matches(['\n', '\r'])),
            }
        }
        // No answer comes after the end of the output: every caller that waits gets an error now, not at the exit.
        me.stdout_closed.set(true);
        let waiting: Vec<_> = me.pending.borrow_mut().drain().map(|(_, tx)| tx).collect();
        for tx in waiting {
            let _ = tx.send(Err(err_of("the agent closed its output")));
        }
    });
    let me = Rc::clone(&b);
    let waiter = spawn_local(async move {
        let code = match child.wait().await { Ok(st) => st.code().unwrap_or(1), Err(_) => 1 };
        // Give the last lines of the agent a moment to go through before the bridge ends.
        let _ = tokio::time::timeout(Duration::from_millis(300), reader).await;
        me.exit(code);
    });
    let boot = { let me = Rc::clone(&b); spawn_local(async move { me.boot().await }) };
    let mut input_open = true;
    let code = loop {
        tokio::select! {
            line = input.recv(), if input_open => match line {
                Some(l) => b.on_input_line(&l),
                // stdin ended: the agent runs on, as in Node, where only the end of the agent ends the bridge.
                None => input_open = false,
            },
            r = exit_rx.changed() => {
                if r.is_err() { break 1; }
                if let Some(c) = *exit_rx.borrow() { break c; }
            },
        }
    };
    boot.abort();
    waiter.abort();
    writer.abort();
    errs.abort();
    for h in [b.st(|s| s.watch.take()), b.st(|s| s.bg_watch.take())].into_iter().flatten() { h.abort(); }
    code
}

/// The sign-in link in a text of the agent (its stderr): the first https:// word, with no terminal colors and no closing
/// punctuation of the sentence around it.
pub(super) fn auth_url_in(text: &str) -> Option<String> {
    static ANSI: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new(r"\x1b\[[0-9;?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)").unwrap());
    let plain = ANSI.replace_all(text, "");
    let i = plain.find("https://")?;
    let url = plain[i..].split_whitespace().next().unwrap_or("").trim_end_matches([')', ']', '>', '.', ',', ';', '\'', '"']);
    (url.len() > "https://".len()).then(|| url.to_string())
}

/// A temp folder that goes when its guard goes.
struct TempDir(PathBuf);

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

/// Signals the process group of each terminal that still runs, TERM first, then KILL for one that is still there.
fn kill_groups(pids: &[i32]) {
    let live = |p: &i32| unsafe { libc::kill(-p, 0) } == 0;
    let pids: Vec<i32> = pids.iter().copied().filter(|p| *p > 0 && live(p)).collect();
    if pids.is_empty() {
        return;
    }
    for p in &pids {
        unsafe { libc::kill(-p, libc::SIGTERM) };
    }
    std::thread::sleep(Duration::from_millis(200));
    for p in pids.iter().filter(|p| live(p)) {
        unsafe { libc::kill(-p, libc::SIGKILL) };
    }
}

/// The terminals run in their own process groups (`term_create`), so the signals of the window do not reach them: the
/// bridge ends them when it ends, also after a signal.
impl Drop for B {
    fn drop(&mut self) {
        let pids: Vec<i32> = self.terms.borrow().iter().filter_map(|(_, t)| t.try_borrow().ok().filter(|g| g.exit.is_none()).and_then(|g| g.pid)).map(|p| p as i32).collect();
        kill_groups(&pids);
    }
}
