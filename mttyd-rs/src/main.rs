//! mttyd: runs agent and terminal sessions and serves them to the mtty app over a loopback WebSocket.
//! Text frames are JSON messages. Binary frames are terminal bytes in both directions. docs/PROTOCOL.md.

#[global_allocator]
static GLOBAL: mimalloc::MiMalloc = mimalloc::MiMalloc;

mod acp_bridge;
mod agents;
mod chat;
mod checkpoints;
mod cli;
mod delegates;
mod fastnode;
mod harness;
mod history;
mod pi_bridge;
mod ptyhost;
mod screen;
mod settings;
mod util;
mod web;

use crate::util::LockExt;
use anyhow::{Result, anyhow, bail};
use axum::Router;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{Query, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use futures_util::{SinkExt, StreamExt};
use ptyhost::{Conn, Incoming};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::time::Duration;
use tokio::sync::{Mutex, mpsc};

/// The paths and settings of this daemon.
pub struct Config {
    pub home: PathBuf,
    pub conf: PathBuf,
    pub status: PathBuf,
    pub port: u16,
    /// The mttyd resource folder: shell hooks, prebuilt helpers.
    pub dir: PathBuf,
    pub ptyhost_sock: PathBuf,
    pub token: String,
}

impl Config {
    fn load() -> Result<Config> {
        let home = PathBuf::from(std::env::var("HOME").map_err(|_| anyhow!("HOME is not set"))?);
        let conf = home.join(".config").join("mtty");
        let port = std::env::var("MTTY_PORT").ok().and_then(|p| p.parse().ok()).unwrap_or(8767);
        let dir = std::env::var("MTTYD_DIR").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from("/opt/mtty/mttyd"));
        std::fs::create_dir_all(&conf)?;
        let token = token(&conf)?;
        Ok(Config { status: home.join(".cache").join("mtty").join("status"), ptyhost_sock: conf.join("ptyhost.sock"), home, conf, port, dir, token })
    }
}

/// The token of the WebSocket link: `~/.config/mtty/token`, made on the first start.
fn token(conf: &Path) -> Result<String> {
    let path = conf.join("token");
    // A file with less was cut (a full disk, a kill during the write): an empty token would let every app in.
    if let Some(t) = std::fs::read_to_string(&path).ok().map(|t| t.trim().to_string()).filter(|t| t.len() >= 32) {
        return Ok(t);
    }
    let bytes: [u8; 24] = rand::random();
    let t: String = bytes.iter().map(|b| format!("{b:02x}")).collect();
    util::write_atomic_private(&path, format!("{t}\n").as_bytes())?;
    Ok(t)
}

/// The variables that a new window must not get from the shell that started mttyd.
pub fn strip_env(k: &str) -> bool {
    k.starts_with("SSH_")
        || k.starts_with("CLAUDE")
        || k.starts_with("TMUX")
        || matches!(k, "MTTY_STATUS" | "MTTY_SESSION" | "MTTY_TRANSCRIPT_DIR")
        || k.starts_with("MTTY_AGY_")
        || k.starts_with("MTTY_ACP_")
        || k.starts_with("MTTY_PI_")
}

/// What goes out on one WebSocket link.
pub enum Out {
    Text(String),
    Binary(bytes::Bytes),
}

pub type Sender = mpsc::UnboundedSender<Out>;

pub fn send_json(tx: &Sender, v: Value) {
    let _ = tx.send(Out::Text(v.to_string()));
}

/// How long the timers share one look at the sessions. A little under 1 s, the pace of the fastest timer.
const LOOK_AGE: Duration = Duration::from_millis(900);

/// When this much terminal output waits for a slow or frozen app, the link lets go of the session until the app took it all.
const TERM_QUEUE_MAX: usize = 8 * 1024 * 1024;

/// The state that all links share.
pub struct Hub {
    pub cfg: Config,
    host: Mutex<Option<Arc<Conn>>>,
    /// The live sessions of the host at the last list, with the last OSC 7501 status of each.
    host_list: Mutex<Vec<Value>>,
    /// The last look of a timer at the sessions: when, the count of pokes before it, and the rows (`sessions_shared`).
    look: Mutex<Option<(tokio::time::Instant, u64, Vec<Value>)>>,
    /// A new PTY host took the place of one that died with sessions in it: agents::start opens them again.
    pub host_replaced: AtomicBool,
    pub clients: Mutex<HashMap<u64, Sender>>,
    next_client: AtomicU64,
    /// True while an agent works (the last `wake`).
    busy: AtomicBool,
    /// One start at a time: two starts with one name must not choose the same id.
    pub new_lock: Mutex<()>,
    /// A change that the links must see now: each link checks its session at once.
    pub poke: tokio::sync::watch::Sender<u64>,
    pub chat: chat::State,
    pub agents: agents::State,
    pub history: history::State,
    pub settings: settings::State,
    pub delegates: delegates::State,
    pub web: web::State,
    /// Auto-deny timeout for background subagent permission prompts in minutes (0 = off).
    pub subagent_perm_timeout_mins: AtomicU64,
    /// The hub itself, for code that has only `&self` (the host events).
    me: std::sync::OnceLock<std::sync::Weak<Hub>>,
}

impl Hub {
    pub fn subagent_perm_timeout_mins(&self) -> u64 {
        self.subagent_perm_timeout_mins.load(Ordering::Relaxed)
    }

    pub fn set_subagent_perm_timeout_mins(&self, mins: u64) {
        self.subagent_perm_timeout_mins.store(mins, Ordering::Relaxed);
        let _ = util::write_atomic(&self.cfg.conf.join("subagent-perm-timeout"), mins.to_string().as_bytes());
    }

    /// Wakes every link and the session watcher without losing pokes sent mid-tick.
    pub fn poke(&self) {
        self.poke.send_modify(|n| *n = n.wrapping_add(1));
    }

    /// The shared host connection; started or connected again when needed.
    pub async fn host(self: &Arc<Self>) -> Result<Arc<Conn>> {
        let mut g = self.host.lock().await;
        if let Some(c) = g.as_ref() {
            if !c.is_closed() {
                return Ok(c.clone());
            }
        }
        let had_host = tokio::net::UnixStream::connect(&self.cfg.ptyhost_sock).await.is_ok();
        let (tx, mut rx) = mpsc::unbounded_channel();
        let c = ptyhost::ensure_host(&self.cfg.ptyhost_sock, &ptyhost::host_binary(&self.cfg.dir), tx).await?;
        let hub = self.clone();
        tokio::spawn(async move {
            while let Some(m) = rx.recv().await {
                match m {
                    Incoming::Event(e) => hub.host_event(e).await,
                    Incoming::Closed => break,
                    Incoming::Data(..) => {}
                }
            }
        });
        // Android can end the host alone. The next list is empty then, and the file of open sessions must not follow it.
        if g.is_some() && !self.host_list.lock().await.is_empty() && !had_host {
            self.host_replaced.store(true, Ordering::SeqCst);
        }
        *g = Some(c.clone());
        Ok(c)
    }

    /// An event of the host. A new OSC 7501 state changes the busy mark: the links check at once.
    async fn host_event(&self, e: Value) {
        if e.get("op").and_then(Value::as_str) == Some("status") {
            let id = e.get("id").and_then(Value::as_str).unwrap_or("");
            if let Some(x) = self.host_list.lock().await.iter_mut().find(|x| x.get("id").and_then(Value::as_str) == Some(id)) {
                x["status"] = e.get("status").cloned().unwrap_or(Value::Null);
            }
            self.poke();
        }
        // A desktop notification (OSC 9, 99, 777) of an agent is a done alert. Claude Code has its Stop hook for that.
        if e.get("op").and_then(Value::as_str) == Some("notify") {
            let id = e.get("id").and_then(Value::as_str).unwrap_or("").to_string();
            let x = self.host_list.lock().await.iter().find(|x| x.get("id").and_then(Value::as_str) == Some(&id)).cloned();
            if let Some(x) = x {
                let name = x.get("name").and_then(Value::as_str).unwrap_or("").to_string();
                if name != "claude" && name != "shell" {
                    let cwd = x.get("cwd").and_then(Value::as_str).map(str::to_string).unwrap_or_else(|| self.cfg.home.display().to_string());
                    let base = cwd.rsplit('/').next().unwrap_or("").to_string();
                    let title = e.get("title").and_then(Value::as_str).filter(|t| !t.is_empty()).unwrap_or(&name).to_string();
                    let text = e.get("body").and_then(Value::as_str).filter(|t| !t.is_empty()).map(str::to_string).unwrap_or(format!("{name} finished in {base}"));
                    if let Some(hub) = self.me.get().and_then(|w| w.upgrade()) {
                        chat::alert(&hub, json!({ "session": id, "kind": "done", "title": title, "text": text })).await;
                    }
                }
            }
        }
    }

    /// The live host sessions. An ended one is forgotten. No host runs: none. A host that gives no answer (a phone under load): the last
    /// list, for an empty one would end the queues and the saved sessions of chats that still run.
    pub async fn host_sessions(self: &Arc<Self>) -> Vec<Value> {
        if !tokio::fs::try_exists(&self.cfg.ptyhost_sock).await.unwrap_or(false) {
            self.host_list.lock().await.clear();
            return vec![];
        }
        let Ok(c) = self.host().await else { return self.host_list.lock().await.clone() };
        let Ok(r) = c.request("list", json!({})).await else { return self.host_list.lock().await.clone() };
        let all = r.get("list").and_then(Value::as_array).cloned().unwrap_or_default();
        let mut live = Vec::new();
        let old = self.host_list.lock().await.clone();
        for mut x in all {
            let id = x.get("id").and_then(Value::as_str).unwrap_or("").to_string();
            if x.get("exit").is_some_and(|v| !v.is_null()) {
                let _ = c.request("forget", json!({ "id": id })).await;
                continue;
            }
            if x.get("status").is_none() {
                if let Some(o) = old.iter().find(|o| o.get("id").and_then(Value::as_str) == Some(&id)) {
                    x["status"] = o.get("status").cloned().unwrap_or(Value::Null);
                }
            }
            live.push(x);
        }
        *self.host_list.lock().await = live.clone();
        live
    }

    pub async fn hosted(self: &Arc<Self>, name: &str) -> bool {
        self.host_sessions().await.iter().any(|x| x.get("id").and_then(Value::as_str) == Some(name))
    }

    /// The sessions as the app sees them (the `sessions` message).
    pub async fn sessions(self: &Arc<Self>) -> Vec<Value> {
        let list = self.host_sessions().await;
        let hub = self.clone();
        let list_for_build = list.clone();
        let mut rows = tokio::task::spawn_blocking(move || {
            let names = harness::list(&hub.cfg.conf);
            list_for_build
                .iter()
                .map(|x| {
                    let s = |k: &str| x.get(k).and_then(Value::as_str).unwrap_or("").to_string();
                    let name = s("id");
                    let path = Some(s("cwd")).filter(|p| !p.is_empty()).unwrap_or_else(|| hub.cfg.home.display().to_string());
                    let win = s("name");
                    let window = if names.contains(&win) { win } else { "shell".into() };
                    let busy = x.get("status").and_then(|st| st.get("state")).and_then(Value::as_str) == Some("working");
                    json!({
                        "name": name, "path": path, "project": project_of(&hub.cfg.home, &path), "window": window,
                        "chat": null, "limit": null, "external": null, "update": null, "title": s("title"),
                        "busy": busy, "prompt": null, "mode": null, "shells": 0, "ready": true, "login": null,
                        "headless": false, "attached": x.get("clients").and_then(Value::as_u64).unwrap_or(0) > 0, "hosted": true,
                        "caps": agents::caps(&window, false), "guard": delegates::guard_of(&hub.cfg, &name, &window).is_some(),
                    })
                })
                .collect::<Vec<_>>()
        })
        .await
        .unwrap_or_default();
        for (row, x) in rows.iter_mut().zip(list.iter()) {
            if let Value::Object(m) = row {
                chat::decorate(self, m, x).await;
            }
        }
        rows
    }

    /// The sessions for a timer. All timers (the watchers and each link) share one look: it asks the host and reads the stream of
    /// each chat. A look is good for LOOK_AGE, or until a poke tells of a change.
    pub async fn sessions_shared(self: &Arc<Self>) -> Vec<Value> {
        let mut g = self.look.lock().await;
        let pokes = *self.poke.borrow();
        if let Some((at, p, list)) = g.as_ref() {
            if *p == pokes && at.elapsed() < LOOK_AGE {
                return list.clone();
            }
        }
        let at = tokio::time::Instant::now();
        let list = self.sessions().await;
        *g = Some((at, pokes, list.clone()));
        list
    }

    /// A new link gets the messages for all links, first the busy state: `wake` goes out only on a change.
    async fn add_client(&self, tx: &Sender) -> u64 {
        let id = self.next_client.fetch_add(1, Ordering::SeqCst);
        let mut clients = self.clients.lock().await;
        clients.insert(id, tx.clone());
        // Under the lock, so a change at this moment goes out after it.
        send_json(tx, json!({ "t": "wake", "busy": self.busy.load(Ordering::SeqCst) }));
        id
    }

    pub fn busy(&self) -> bool {
        self.busy.load(Ordering::SeqCst)
    }

    /// Sends `v` to every link of the phone. The paired PCs get only what the page shows.
    pub async fn broadcast(&self, v: Value) {
        let text = v.to_string();
        if matches!(util::s(&v, "t"), "sessions" | "wake" | "projects" | "agents") {
            for tx in self.web.clients.lock().await.values() {
                let _ = tx.send(Out::Text(text.clone()));
            }
        }
        for tx in self.clients.lock().await.values() {
            let _ = tx.send(Out::Text(text.clone()));
        }
    }
}

/// The project of a folder: the folder under a `projects` folder, if it exists.
fn project_of(home: &Path, dir: &str) -> Value {
    let parts: Vec<&str> = dir.split('/').collect();
    let Some(at) = parts.iter().position(|x| x.eq_ignore_ascii_case("projects")) else { return Value::Null };
    let Some(name) = parts.get(at + 1).filter(|n| !n.is_empty()) else { return Value::Null };
    let pdir = home.join("projects");
    let stamp = util::file_stamp(&pdir);
    static CACHE: std::sync::OnceLock<std::sync::Mutex<Option<(PathBuf, util::FileStamp, Vec<String>)>>> = std::sync::OnceLock::new();
    let mut g = CACHE.get_or_init(|| std::sync::Mutex::new(None)).lock_ok();
    let names = match g.as_ref() {
        Some((p, s, names)) if *p == pdir && *s == stamp => names,
        _ => {
            let list = std::fs::read_dir(&pdir).map(|d| d.filter_map(|e| e.ok()).map(|e| e.file_name().to_string_lossy().into_owned()).collect::<Vec<_>>()).unwrap_or_default();
            *g = Some((pdir, stamp, list));
            &g.as_ref().unwrap().2
        }
    };
    names.iter().find(|x| x.eq_ignore_ascii_case(name)).map(|x| Value::from(x.clone())).unwrap_or(Value::Null)
}

/// The terminal view of one link: its own host connection for one session.
struct Term {
    conn: Arc<Conn>,
    session: String,
    cols: u64,
    rows: u64,
}

/// Passes the output of session `id` from its host connection to a link. `queued` counts the bytes that wait for the app. An app
/// that is too far behind (a flood of output, a frozen app) loses the session for a while: once it took all that waits, it gets
/// the snapshot of a new attach, which holds what it missed.
async fn forward(conn: Arc<Conn>, mut rx: mpsc::UnboundedReceiver<Incoming>, id: String, out: Sender, queued: Arc<AtomicUsize>, drained: Arc<tokio::sync::Notify>) {
    let send = |b: bytes::Bytes| {
        queued.fetch_add(b.len(), Ordering::SeqCst);
        out.send(Out::Binary(b)).is_ok()
    };
    let gone = || send_json(&out, json!({ "t": "detached", "session": id }));
    while let Some(m) = rx.recv().await {
        match m {
            Incoming::Data(i, b) if i == id => {
                if queued.load(Ordering::SeqCst) <= TERM_QUEUE_MAX {
                    if !send(b) {
                        return;
                    }
                    continue;
                }
                if conn.request("detach", json!({ "id": id })).await.is_err() {
                    return;
                }
                while queued.load(Ordering::SeqCst) > 0 {
                    if out.is_closed() || conn.is_closed() {
                        return;
                    }
                    let notified = drained.notified();
                    if queued.load(Ordering::SeqCst) == 0 {
                        break;
                    }
                    tokio::select! {
                        _ = notified => {}
                        _ = out.closed() => return,
                        _ = tokio::time::sleep(Duration::from_secs(1)) => {}
                    }
                }
                // What came before the answer of `detach` is in the snapshot too.
                while let Ok(m) = rx.try_recv() {
                    if is_exit(&m, &id) {
                        gone();
                    }
                }
                match conn.request("attach", json!({ "id": id })).await {
                    // The snapshot waits in `rx`. It draws on an empty terminal.
                    Ok(_) => drop(send(bytes::Bytes::from_static(b"\x1bc"))),
                    Err(e) if e.to_string() == "no session" => return gone(),
                    Err(_) => return,
                }
            }
            Incoming::Closed => return,
            m if is_exit(&m, &id) => gone(),
            _ => {}
        }
    }
}

/// The `exit` event of session `id`.
fn is_exit(m: &Incoming, id: &str) -> bool {
    matches!(m, Incoming::Event(e) if util::s(e, "op") == "exit" && util::s(e, "id") == id)
}

/// One WebSocket link: the app, a bubble, or an mtty-* command.
pub struct Link {
    pub hub: Arc<Hub>,
    pub tx: Sender,
    pub session: Option<String>,
    term: Option<Term>,
    last_status: String,
    pub visible: bool,
    /// The bytes of terminal output that wait in `tx`.
    queued: Arc<AtomicUsize>,
    drained: Arc<tokio::sync::Notify>,
    /// The window and the folder of the followed session, from the last status.
    pub window: Option<String>,
    pub cwd: Option<String>,
    /// The module queues of this link (`queue_of`), each with its task: messages of chat, agents, history, settings and delegates.
    modules: HashMap<&'static str, mpsc::UnboundedSender<ModuleMsg>>,
}

/// The queue of a module message. A queue runs in order, beside the others: Send, Stop and Answer (`chat`) never wait for a
/// search, a model list or a big delete. Messages whose order matters share a queue.
fn queue_of(t: &str) -> &'static str {
    match t {
        "models" | "oc-auth-list" => "models",
        "history" | "history-hide" | "history-peek" | "chat-size" | "subagent" => "history",
        "history-search" => "search",
        "usage-all" | "usage-history" | "usage-refresh" | "agy-usage" => "usage",
        "projects" | "project-new" | "project-trash" | "workspace-add" | "workspace-remove" | "branches" | "branch-use" => "projects",
        "repos" | "project-clone" => "github",
        "workspace-find" => "find",
        "storage-clean" | "storage-delete" => "storage",
        "open" | "cat" | "save" => "files",
        "sound-enable" | "sound-set" => "sound",
        "rewind-look" | "rewind" => "rewind",
        _ => "chat",
    }
}

/// A module message with the state of its link when it came.
struct ModuleMsg {
    m: Value,
    session: Option<String>,
    window: Option<String>,
    cwd: Option<String>,
    visible: bool,
}

/// Runs the messages of one module queue of a link in order, beside the keys, the resize and the attach of the link.
async fn module_task(hub: Arc<Hub>, tx: Sender, mut rx: mpsc::UnboundedReceiver<ModuleMsg>) {
    let mut l = Link { hub: hub.clone(), tx, session: None, term: None, last_status: String::new(), visible: true, queued: Default::default(), drained: Default::default(), window: None, cwd: None, modules: HashMap::new() };
    while let Some(mut x) = rx.recv().await {
        // The app shows only the search for the text that is in the field now.
        if util::s(&x.m, "t") == "history-search" {
            while let Ok(newer) = rx.try_recv() {
                x = newer;
            }
        }
        l.session = x.session;
        l.window = x.window;
        l.cwd = x.cwd;
        l.visible = x.visible;
        let t = x.m.get("t").and_then(Value::as_str).unwrap_or("").to_string();
        let r = async {
            Ok::<bool, anyhow::Error>(
                chat::handle(&mut l, &t, &x.m).await?
                    || agents::handle(&mut l, &t, &x.m).await?
                    || history::handle(&mut l, &t, &x.m).await?
                    || settings::handle(&mut l, &t, &x.m).await?
                    || delegates::handle(&mut l, &t, &x.m).await?
                    || web::handle(&l.hub, &t, &x.m).await?,
            )
        }
        .await;
        match r {
            Ok(true) => {}
            Ok(false) => l.reply(json!({ "t": "error", "id": x.m.get("id"), "error": format!("unknown message: {t}") })),
            Err(e) => {
                let msg = e.to_string();
                if !util::expected_error(&msg, &t) {
                    util::log_error(&hub.cfg.conf, &format!("{t} failed"), &msg);
                }
                l.reply(json!({ "t": "error", "id": x.m.get("id"), "error": msg }));
            }
        }
        hub.poke();
    }
}

impl Link {
    pub fn reply(&self, v: Value) {
        send_json(&self.tx, v);
    }

    /// Sends the status of the session when it changed. `all`: the sessions now.
    fn status(&mut self, all: Vec<Value>) {
        let Some(s) = self.session.clone() else { return };
        let one = all.into_iter().find(|x| x["name"] == json!(s)).unwrap_or(Value::Null);
        let text = one.to_string();
        self.window = one.get("window").and_then(Value::as_str).map(str::to_string);
        self.cwd = one.get("path").and_then(Value::as_str).map(str::to_string);
        if text != self.last_status {
            self.last_status = text;
            self.reply(json!({ "t": "status", "session": one }));
        }
    }

    async fn status_tick(&mut self) {
        if self.session.is_some() {
            let all = self.hub.sessions_shared().await;
            self.status(all);
        }
    }

    async fn detach(&mut self) {
        if let Some(t) = self.term.take() {
            t.conn.close().await;
        }
    }

    async fn follow(&mut self, m: &Value) {
        self.detach().await;
        let next = m.get("session").and_then(Value::as_str).map(str::to_string);
        if next != self.session {
            if let Some(old) = self.session.clone() {
                chat::on_leave(self, &old).await;
            }
        }
        self.session = next;
        self.last_status.clear();
        self.window = None;
        if let Some(s) = self.session.clone() {
            let all = self.hub.sessions().await;
            self.status(all);
            chat::on_follow(self, &s).await;
        }
    }

    async fn attach(&mut self, m: &Value) -> Result<()> {
        self.follow(m).await;
        let Some(s) = self.session.clone() else { return Ok(()) };
        if !self.hub.hosted(&s).await {
            bail!("can't find session: {s}");
        }
        let (tx, rx) = mpsc::unbounded_channel();
        let conn = Conn::connect(&self.hub.cfg.ptyhost_sock, tx).await?;
        tokio::spawn(forward(conn.clone(), rx, s.clone(), self.tx.clone(), self.queued.clone(), self.drained.clone()));
        let cols = m.get("cols").and_then(Value::as_u64).unwrap_or(80);
        let rows = m.get("rows").and_then(Value::as_u64).unwrap_or(24);
        conn.request("resize", json!({ "id": s, "cols": cols, "rows": rows })).await?;
        conn.request("attach", json!({ "id": s })).await?;
        self.term = Some(Term { conn, session: s, cols, rows });
        Ok(())
    }

    /// One message of the link. An error goes back as `{t: "error"}`.
    async fn handle(&mut self, m: Value) -> Result<()> {
        let t = m.get("t").and_then(Value::as_str).unwrap_or("").to_string();
        let target = || m.get("session").and_then(Value::as_str).map(str::to_string).or_else(|| self.session.clone()).unwrap_or_default();
        match t.as_str() {
            "visible" => {
                self.visible = m.get("on") != Some(&json!(false));
                chat::set_visible(&self.hub, &self.tx, self.session.as_deref(), self.visible);
                if self.visible {
                    self.status_tick().await;
                }
            }
            "list" => {
                let list = self.hub.sessions().await;
                self.reply(json!({ "t": "sessions", "list": list, "harness": harness::list(&self.hub.cfg.conf) }));
            }
            "new" => {
                let created = util::now_ms();
                let s = agents::new_session(&self.hub, &m).await?;
                self.reply(json!({ "t": "created", "session": s }));
                chat::on_new(&self.hub, &s, &m);
                let text = m.get("text").and_then(Value::as_str).unwrap_or("");
                // Paths from `uploaded`: the attachments of the first message of New Chat.
                let files: Vec<Value> = m.get("files").and_then(Value::as_array).into_iter().flatten().filter(|f| f.is_string()).cloned().collect();
                if !text.trim().is_empty() || !files.is_empty() {
                    // A first message (New Chat, or a chat moved from another agent) goes in when the window is ready, in the
                    // order of the session.
                    let (hub, tx) = (self.hub.clone(), self.tx.clone());
                    let text: String = text.chars().take(200_000).collect();
                    tokio::spawn(async move {
                        if chat::ready_soon(&hub, &s, 90_000, created).await {
                            if let Err(e) = chat::send_in_order(&hub, &s, json!({ "text": text, "files": files }), &tx).await {
                                send_json(&tx, json!({ "t": "error", "session": s, "error": e }));
                            }
                        } else if !chat::queue_first(&hub, &s, &text, &files) {
                            send_json(&tx, json!({ "t": "error", "session": s, "error": "The chat ended before its first message went in." }));
                        }
                    });
                }
            }
            "follow" => self.follow(&m).await,
            "attach" => self.attach(&m).await?,
            "resize" => {
                if let Some(term) = self.term.as_mut() {
                    term.cols = m.get("cols").and_then(Value::as_u64).unwrap_or(term.cols);
                    term.rows = m.get("rows").and_then(Value::as_u64).unwrap_or(term.rows);
                    let _ = term.conn.request("resize", json!({ "id": term.session, "cols": term.cols, "rows": term.rows })).await;
                }
            }
            "scroll-end" => {
                // A tap: this view takes the session size again.
                if let Some(term) = self.term.as_ref() {
                    let _ = term.conn.request("resize", json!({ "id": term.session, "cols": term.cols, "rows": term.rows })).await;
                }
                self.reply(json!({ "t": "scrollbar", "session": target(), "mode": false, "pos": 0, "hist": 0, "rows": 0 }));
            }
            "screen" => {
                let s = target();
                let history = m.get("history").and_then(Value::as_i64).unwrap_or(0);
                match screen::pane_screen(&self.hub, &s, history).await {
                    Ok(Value::Object(mut o)) => {
                        o.insert("t".into(), json!("screen"));
                        self.reply(Value::Object(o));
                    }
                    Ok(_) => {}
                    Err(e) => self.reply(json!({ "t": "screen", "session": s, "error": e.to_string() })),
                }
            }
            "shell-commands" => {
                let s = target();
                let count = m.get("count").and_then(Value::as_i64).unwrap_or(20);
                let outputs = m.get("outputs").and_then(Value::as_i64).unwrap_or(1);
                match screen::pane_commands(&self.hub, &s, count, outputs).await {
                    Ok(list) => self.reply(json!({ "t": "shell-commands", "session": s, "list": list })),
                    Err(e) => self.reply(json!({ "t": "shell-commands", "session": s, "error": e.to_string() })),
                }
            }
            // The app scrolls its own history of a host session: no copy mode, no position from mttyd.
            "scrollbar" | "scroll-to" => self.reply(json!({ "t": "scrollbar", "session": target(), "mode": false, "pos": 0, "hist": 0, "rows": 0 })),
            "capture" => {
                let s = target();
                let lines = m.get("lines").and_then(Value::as_i64).unwrap_or(2000);
                let r = self.hub.host().await?.request("screen", json!({ "id": s, "from": -lines, "joined": true })).await?;
                let text = r.get("lines").and_then(Value::as_array).map(|l| l.iter().filter_map(Value::as_str).collect::<Vec<_>>().join("\n")).unwrap_or_default();
                self.reply(json!({ "t": "capture", "text": text.trim_end() }));
            }
            "kill" => {
                let s = m.get("session").and_then(Value::as_str).unwrap_or("").to_string();
                if self.hub.hosted(&s).await {
                    self.hub.host().await?.request("kill", json!({ "id": s })).await?;
                }
                agents::forget(&self.hub, &s);
                chat::forget(&self.hub, &s);
                self.reply(json!({ "t": "killed", "session": s }));
            }
            _ => {
                let (hub, tx) = (&self.hub, &self.tx);
                let queue = self.modules.entry(queue_of(&t)).or_insert_with(|| {
                    let (mtx, mrx) = mpsc::unbounded_channel();
                    tokio::spawn(module_task(hub.clone(), tx.clone(), mrx));
                    mtx
                });
                let _ = queue.send(ModuleMsg { m: m.clone(), session: self.session.clone(), window: self.window.clone(), cwd: self.cwd.clone(), visible: self.visible });
            }
        }
        Ok(())
    }
}

/// Serves one WebSocket link until it closes. `pc`: the paired PC of a browser link (`web.rs`), else the link is the phone's own.
pub async fn link(hub: Arc<Hub>, ws: WebSocket, pc: Option<String>) {
    let (mut sink, mut stream) = ws.split();
    let (tx, mut rx) = mpsc::unbounded_channel::<Out>();
    let (mut id, mut pc_link) = (0, None);
    match pc {
        // The alerts are for the phone: a PC that got them would take them from it.
        Some(pc) => pc_link = Some(web::PcLink::open(&hub, hub.next_client.fetch_add(1, Ordering::SeqCst), pc, &tx).await),
        None => {
            id = hub.add_client(&tx).await;
            chat::replay_alerts(&hub, &tx).await;
        }
    }
    let of_pc = pc_link.is_some();
    let queued = Arc::new(AtomicUsize::new(0));
    let drained = Arc::new(tokio::sync::Notify::new());
    let sent = queued.clone();
    let drained_notify = drained.clone();
    // The writer: the only task that writes to the socket. A link that answers no ping in 60 s goes.
    let writer = tokio::spawn(async move {
        let mut ping = tokio::time::interval(Duration::from_secs(30));
        ping.tick().await;
        'write: loop {
            tokio::select! {
                m = rx.recv() => {
                    let Some(first) = m else { break };
                    let mut drained_bytes = 0usize;
                    let mut batch_count = 1usize;
                    let mut batch_bytes = 0usize;
                    let (msg, n) = match first {
                        Out::Text(t) => { batch_bytes += t.len(); (Message::Text(t.into()), 0) }
                        Out::Binary(b) => { let n = b.len(); batch_bytes += n; (Message::Binary(b), n) }
                    };
                    drained_bytes += n;
                    if sink.feed(msg).await.is_err() { break 'write; }
                    while batch_count < 64 && batch_bytes < 256 * 1024 {
                        let Ok(next) = rx.try_recv() else { break };
                        batch_count += 1;
                        let (msg, n) = match next {
                            Out::Text(t) => { batch_bytes += t.len(); (Message::Text(t.into()), 0) }
                            Out::Binary(b) => { let n = b.len(); batch_bytes += n; (Message::Binary(b), n) }
                        };
                        drained_bytes += n;
                        if sink.feed(msg).await.is_err() { break 'write; }
                    }
                    if sink.flush().await.is_err() { break 'write; }
                    if drained_bytes > 0 {
                        if sent.fetch_sub(drained_bytes, Ordering::SeqCst) == drained_bytes {
                            drained_notify.notify_waiters();
                        }
                    }
                }
                _ = ping.tick() => { if sink.send(Message::Ping(bytes::Bytes::new())).await.is_err() { break 'write; } }
            }
        }
    });
    let mut l = Link { hub: hub.clone(), tx: tx.clone(), session: None, term: None, last_status: String::new(), visible: true, queued, drained, window: None, cwd: None, modules: HashMap::new() };
    let mut tick = tokio::time::interval(Duration::from_secs(1));
    let mut skip = 0u64;
    let mut last_tick = tokio::time::Instant::now() - Duration::from_secs(1);
    let mut poke_due: Option<tokio::time::Instant> = None;
    let mut poke_rx = hub.poke.subscribe();
    // Any frame from the peer (a pong too) shows the link lives. The writer pings every 30 s.
    let mut last_seen = tokio::time::Instant::now();
    let mut alive = tokio::time::interval(Duration::from_secs(30));
    alive.tick().await;
    loop {
        tokio::select! {
            _ = async { match pc_link.as_mut() { Some(p) => p.gone().await, None => std::future::pending().await } } => break,
            _ = alive.tick() => {
                if last_seen.elapsed() > Duration::from_secs(60) { break; }
            }
            msg = stream.next() => {
                let Some(Ok(msg)) = msg else { break };
                last_seen = tokio::time::Instant::now();
                match msg {
                    Message::Binary(b) => {
                        if let Some(t) = l.term.as_ref() { let _ = t.conn.write(&t.session, &b).await; }
                    }
                    Message::Text(text) => {
                        let m: Value = match serde_json::from_str(&text) {
                            Ok(v @ Value::Object(_)) => v,
                            Ok(_) => { l.reply(json!({ "t": "error", "error": "bad message" })); continue; }
                            Err(_) => { l.reply(json!({ "t": "error", "error": "bad json" })); continue; }
                        };
                        let mid = m.get("id").cloned();
                        let t = m.get("t").and_then(Value::as_str).unwrap_or("").to_string();
                        let m = if of_pc { web::allowed(m) } else { Some(m) };
                        let Some(m) = m else {
                            l.reply(json!({ "t": "error", "id": mid, "error": "That works only on the phone." }));
                            continue;
                        };
                        if let Err(e) = l.handle(m).await {
                            let msg = e.to_string();
                            if !util::expected_error(&msg, &t) {
                                util::log_error(&hub.cfg.conf, &format!("{t} failed"), &msg);
                            }
                            l.reply(json!({ "t": "error", "id": mid, "error": msg }));
                        }
                        hub.poke();
                    }
                    Message::Close(_) => break,
                    _ => {}
                }
            }
            _ = tick.tick() => {
                skip += 1;
                if l.visible || skip % 5 == 0 {
                    poke_due = None;
                    last_tick = tokio::time::Instant::now();
                    l.status_tick().await;
                }
            }
            Ok(()) = poke_rx.changed() => {
                if l.session.is_some() {
                    if last_tick.elapsed() >= Duration::from_millis(150) {
                        poke_due = None;
                        last_tick = tokio::time::Instant::now();
                        l.status_tick().await;
                    } else if poke_due.is_none() {
                        poke_due = Some(last_tick + Duration::from_millis(150));
                    }
                }
            }
            _ = async {
                match poke_due {
                    Some(d) => tokio::time::sleep_until(d).await,
                    None => std::future::pending::<()>().await,
                }
            } => {
                poke_due = None;
                last_tick = tokio::time::Instant::now();
                l.status_tick().await;
            }
        }
    }
    l.detach().await;
    if let Some(s) = l.session.clone() {
        chat::on_leave(&mut l, &s).await;
    }
    match pc_link {
        Some(p) => p.close().await,
        None => { hub.clients.lock().await.remove(&id); }
    }
    drop(l);
    // Nobody reads any more. A write to a frozen app would wait on, with all that is queued.
    writer.abort();
}

/// What a list of chats shows of each session: who it is and its state. Every chat that is not on the screen of an app has its state
/// only from the list, so a change of any of these sends it again. The numbers that move all the time (shells, times) stay out.
fn list_shape(all: &[Value]) -> String {
    let mut rows: Vec<String> = all
        .iter()
        .map(|s| {
            json!([s["name"], s["window"], s["title"], s["busy"], s["ready"], s["prompt"]["id"], s["prompt"]["question"], s["login"].is_null(), s["limit"].is_null(), s["helpers"], s["failed"], s["paused"], s["external"].is_null(), s["chat"], s["mode"]]).to_string()
        })
        .collect();
    rows.sort();
    rows.join(",")
}

/// Watches the session list. A session that another client started or ended, and a new state of any session, reaches every open
/// link; the `wake` mark tells the app while an agent works. A poke runs a look at once.
async fn watch_sessions(hub: Arc<Hub>) {
    let mut shape: Option<String> = None;

    let mut poke_rx = hub.poke.subscribe();
    loop {
        let ran = tokio::time::Instant::now();
        let all = hub.sessions_shared().await;
        let now = list_shape(&all);
        if shape.as_ref().is_some_and(|old| *old != now) {
            hub.broadcast(json!({ "t": "sessions", "list": all, "harness": harness::list(&hub.cfg.conf) })).await;
        }
        shape = Some(now);
        let busy = all.iter().any(|s| s["busy"] == json!(true));
        if hub.busy.swap(busy, Ordering::SeqCst) != busy {
            hub.broadcast(json!({ "t": "wake", "busy": busy })).await;
        }
        tokio::select! {
            _ = tokio::time::sleep(Duration::from_secs(if busy { 1 } else { 2 })) => {}
            Ok(()) = poke_rx.changed() => {
                if let Some(rem) = Duration::from_millis(150).checked_sub(ran.elapsed()) {
                    tokio::time::sleep(rem).await;
                }
            }
        }
    }
}

pub fn good_token(hub: &Hub, t: Option<&String>) -> bool {
    same_token(&hub.cfg.token, t.map(String::as_str).unwrap_or(""))
}

/// Compares the token in the same time for every wrong token. An empty server token lets nobody in.
fn same_token(server: &str, given: &str) -> bool {
    use subtle::ConstantTimeEq;
    !server.is_empty() && server.len() == given.len() && bool::from(server.as_bytes().ct_eq(given.as_bytes()))
}

fn upload_token(headers: &HeaderMap, q: &HashMap<String, String>) -> Option<String> {
    headers
        .get("x-mtty-token")
        .and_then(|v| v.to_str().ok())
        .map(str::to_string)
        .or_else(|| {
            headers
                .get(axum::http::header::AUTHORIZATION)
                .and_then(|v| v.to_str().ok())
                .and_then(|s| s.strip_prefix("Bearer "))
                .map(str::to_string)
        })
        .or_else(|| q.get("token").cloned())
}

/// Any app on the phone and any web page can reach a loopback port: the token is the gate. A browser always sends Origin
/// and our clients never do, so a request with Origin is refused before the upgrade.
/// 403 for a browser request (an `Origin` header), 401 for a missing or wrong token. The app reads the 401 as "bad token".
fn check_auth(has_origin: bool, token_ok: bool) -> Result<(), StatusCode> {
    if has_origin {
        Err(StatusCode::FORBIDDEN)
    } else if !token_ok {
        Err(StatusCode::UNAUTHORIZED)
    } else {
        Ok(())
    }
}

async fn upgrade(State(hub): State<Arc<Hub>>, headers: HeaderMap, Query(q): Query<HashMap<String, String>>, req: axum::extract::Request) -> Response {
    let (mut parts, body) = req.into_parts();
    use axum::extract::FromRequestParts;
    let ws = WebSocketUpgrade::from_request_parts(&mut parts, &()).await;
    let Ok(ws) = ws else {
        // Streaming HTTP upload (`POST /upload`) bypasses the 1 MB body cap below.
        if parts.method == axum::http::Method::POST && parts.uri.path() == "/upload" {
            let token = upload_token(&headers, &q);
            if let Err(code) = check_auth(headers.contains_key("origin"), good_token(&hub, token.as_ref())) {
                return code.into_response();
            }
            let name = q.get("name").map(String::as_str).unwrap_or("file");
            return chat::upload_http(hub, name, body).await;
        }
        // No upgrade: the phone tools over HTTP (`POST /mcp`). The headers are checked before the body is read, so another app
        // cannot make mttyd hold its bytes.
        if parts.uri.path() != "/mcp" {
            return StatusCode::NOT_FOUND.into_response();
        }
        let token = headers.get("x-mtty-token").and_then(|v| v.to_str().ok()).map(str::to_string);
        if headers.contains_key("origin") || !good_token(&hub, token.as_ref()) {
            return StatusCode::FORBIDDEN.into_response();
        }
        let Ok(bytes) = axum::body::to_bytes(body, 1 << 20).await else { return StatusCode::PAYLOAD_TOO_LARGE.into_response() };
        return settings::mcp_http(hub, parts.method.as_str(), parts.uri.path(), &headers, &bytes).await;
    };
    if let Err(code) = check_auth(headers.contains_key("origin"), good_token(&hub, q.get("token"))) {
        return code.into_response();
    }
    ws.max_message_size(64 << 20).on_upgrade(move |s| link(hub, s, None))
}

/// The daemon starts only with no argument at all: a mistyped option must not start one on the real files. Ok: the version to
/// print (`--version`). Err: an argument that mttyd does not know. The commands went to [cli::which] before.
fn no_start(argv: &[String]) -> Option<Result<String, String>> {
    let arg = argv.get(1)?;
    Some(if arg == "--version" { Ok(format!("mttyd {}", include_str!("../../VERSION").trim())) } else { Err(format!("mttyd: unknown option {arg}. With no option the daemon starts.")) })
}

fn main() -> Result<()> {
    let argv: Vec<String> = std::env::args().collect();
    if let Some((name, args)) = cli::which(&argv) {
        std::process::exit(cli::run(&name, &args));
    }
    match no_start(&argv) {
        Some(Ok(version)) => {
            println!("{version}");
            return Ok(());
        }
        Some(Err(e)) => {
            eprintln!("{e}");
            std::process::exit(2);
        }
        None => {}
    }
    tokio::runtime::Builder::new_multi_thread()
        // Few threads: each keeps its own caches (allocator, regex), and the phone has little memory.
        .worker_threads(2)
        .max_blocking_threads(16)
        .enable_all()
        .build()?
        .block_on(serve())
}

async fn serve() -> Result<()> {
    let cfg = Config::load()?;
    // A panic ends only its task (tokio catches it); errors.log keeps the cause, as Node's uncaught-exception handler did.
    let conf = cfg.conf.clone();
    std::panic::set_hook(Box::new(move |info| util::log_error(&conf, "panic", &info.to_string())));
    let port = cfg.port;
    // Before anything starts: a second copy must not touch the state of the first.
    let Some(socket) = listen(&socket_path(&cfg.conf))? else {
        eprintln!("mttyd: another mttyd runs: this copy stops.");
        std::process::exit(1);
    };
    std::fs::write(cfg.conf.join("mttyd.port"), port.to_string())?;
    let subagent_timeout = std::fs::read_to_string(cfg.conf.join("subagent-perm-timeout"))
        .ok()
        .and_then(|t| t.trim().parse::<u64>().ok())
        .unwrap_or(0);
    let hub = Arc::new(Hub {
        cfg,
        host: Mutex::new(None),
        host_list: Mutex::new(vec![]),
        look: Mutex::new(None),
        host_replaced: AtomicBool::new(false),
        clients: Mutex::new(HashMap::new()),
        next_client: AtomicU64::new(1),
        busy: AtomicBool::new(false),
        new_lock: Mutex::new(()),
        poke: tokio::sync::watch::channel(0).0,
        chat: Default::default(),
        agents: Default::default(),
        history: Default::default(),
        settings: Default::default(),
        delegates: Default::default(),
        web: Default::default(),
        subagent_perm_timeout_mins: AtomicU64::new(subagent_timeout),
        me: std::sync::OnceLock::new(),
    });
    let _ = hub.me.set(Arc::downgrade(&hub));
    settings::start(hub.clone()).await;
    tokio::spawn(chat::start(hub.clone()));
    tokio::spawn(history::start(hub.clone()));
    tokio::spawn(agents::start(hub.clone()));
    tokio::spawn(web::start(hub.clone()));
    // The official node build starts 3-4 times faster than the distribution's (fastnode.rs). Two minutes after the start,
    // so the download does not slow the first screens.
    let mark = hub.cfg.conf.join("fastnode");
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_secs(120)).await;
        match tokio::task::spawn_blocking(move || fastnode::ensure(&mark)).await {
            Ok(Ok(Some(v))) => println!("fastnode: {v} in /usr/local/lib/mtty-node-{v}"),
            Ok(Err(e)) => println!("fastnode: {e}"),
            _ => {}
        }
    });
    tokio::spawn(watch_sessions(hub.clone()));
    let app = Router::new().fallback(upgrade).with_state(hub.clone());
    // The port is for the MCP servers of the agents and for tests. The app and the mtty commands use the socket: another app can
    // take the port first, but it cannot reach this file. A taken port must not stop the app, so the bind tries again.
    let tcp = app.clone();
    tokio::spawn(async move {
        let mut told = false;
        loop {
            match tokio::net::TcpListener::bind(("127.0.0.1", port)).await {
                Ok(l) => {
                    println!("mttyd on ws://127.0.0.1:{port}");
                    let _ = axum::serve(l, tcp).await;
                    return;
                }
                Err(e) if !told => eprintln!("mttyd: port {port}: {e}. The phone tools of the agents wait for it."),
                Err(_) => {}
            }
            told = true;
            tokio::time::sleep(Duration::from_secs(1)).await;
        }
    });
    let shutdown = async {
        let mut term = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()).expect("SIGTERM handler");
        term.recv().await;
        // An open request (a tool call that waits up to 10 min) must not keep this process next to the new one.
        tokio::spawn(async {
            tokio::time::sleep(Duration::from_secs(2)).await;
            std::process::exit(0);
        });
    };
    axum::serve(socket, app).with_graceful_shutdown(shutdown).await?;
    Ok(())
}

/// The socket of mttyd: only the app and its Linux system reach it.
pub fn socket_path(conf: &Path) -> PathBuf {
    conf.join("mttyd.sock")
}

/// Listens on `path`. None: another mttyd answers there. The file of a killed one stays behind and goes here.
fn listen(path: &Path) -> std::io::Result<Option<tokio::net::UnixListener>> {
    if std::os::unix::net::UnixStream::connect(path).is_ok() {
        return Ok(None);
    }
    let _ = std::fs::remove_file(path);
    let l = tokio::net::UnixListener::bind(path)?;
    use std::os::unix::fs::PermissionsExt;
    std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))?;
    Ok(Some(l))
}

#[cfg(test)]
impl Hub {
    /// A hub with all its files in `dir` and no PTY host.
    pub fn for_test(dir: &Path) -> Arc<Hub> {
        let d = dir.to_path_buf();
        Arc::new(Hub {
            cfg: Config { home: d.clone(), conf: d.clone(), status: d.clone(), port: 0, dir: d.clone(), ptyhost_sock: d.join("ptyhost.sock"), token: "test-token".into() },
            host: Mutex::new(None),
            host_list: Mutex::new(vec![]),
            look: Mutex::new(None),
            host_replaced: AtomicBool::new(false),
            clients: Mutex::new(HashMap::new()),
            next_client: AtomicU64::new(1),
            busy: AtomicBool::new(false),
            new_lock: Mutex::new(()),
            poke: tokio::sync::watch::channel(0).0,
            chat: Default::default(),
            agents: Default::default(),
            history: Default::default(),
            settings: Default::default(),
            delegates: Default::default(),
            web: Default::default(),
            subagent_perm_timeout_mins: AtomicU64::new(0),
            me: std::sync::OnceLock::new(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn only_one_mttyd_listens_and_a_stale_socket_file_goes() {
        let d = settings::common::temp_dir("sock");
        let path = socket_path(&d);
        let first = listen(&path).unwrap().unwrap();
        assert!(listen(&path).unwrap().is_none());
        drop(first); // killed: the file stays
        assert!(path.exists() && listen(&path).unwrap().is_some());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn the_list_goes_out_again_on_a_new_state_only() {
        let row = |busy: bool, shells: u64, prompt: Value| json!([{ "name": "a", "window": "claude", "title": "t", "busy": busy, "shells": shells, "prompt": prompt }]);
        let shape = |v: Value| list_shape(v.as_array().unwrap());
        let idle = shape(row(false, 0, Value::Null));
        assert_eq!(idle, shape(row(false, 3, Value::Null)));
        assert_ne!(idle, shape(row(true, 0, Value::Null)));
        assert_ne!(shape(row(true, 0, Value::Null)), shape(row(true, 0, json!({ "id": "p1", "question": "Allow Bash?" }))));
    }

    fn test_link(hub: &Arc<Hub>) -> (Link, mpsc::UnboundedReceiver<Out>) {
        let (tx, rx) = mpsc::unbounded_channel();
        (Link { hub: hub.clone(), tx, session: None, term: None, last_status: String::new(), visible: true, queued: Default::default(), drained: Default::default(), window: None, cwd: None, modules: HashMap::new() }, rx)
    }

    async fn next_json(rx: &mut mpsc::UnboundedReceiver<Out>) -> Value {
        match tokio::time::timeout(Duration::from_secs(5), rx.recv()).await {
            Ok(Some(Out::Text(t))) => serde_json::from_str(&t).unwrap(),
            _ => panic!("no message"),
        }
    }

    #[tokio::test]
    async fn a_slow_scan_holds_no_chat_message_and_one_queue_keeps_its_order() {
        let d = settings::common::temp_dir("queues");
        let hub = Hub::for_test(&d);
        let (mut l, mut rx) = test_link(&hub);
        let scan = hub.history.scan.lock().await; // a usage scan that does not end
        l.handle(json!({ "t": "usage-history" })).await.unwrap();
        l.handle(json!({ "t": "commands" })).await.unwrap();
        l.handle(json!({ "t": "answer", "session": "none" })).await.unwrap();
        assert_eq!(next_json(&mut rx).await["t"], "commands");
        assert_eq!(next_json(&mut rx).await["t"], "error");
        drop(scan);
        for t in ["send", "stop", "answer", "mode", "window", "schedule-save", "mcp"] {
            assert_eq!(queue_of(t), "chat");
        }
        assert_eq!(queue_of("project-new"), queue_of("projects"));
        assert_eq!(queue_of("history-hide"), queue_of("history"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[tokio::test]
    async fn the_timers_share_one_look_until_a_poke() {
        let d = settings::common::temp_dir("look");
        let hub = Hub::for_test(&d);
        *hub.look.lock().await = Some((tokio::time::Instant::now(), 0, vec![json!({ "name": "a" })]));
        assert_eq!(hub.sessions_shared().await.len(), 1);
        hub.poke();
        assert_eq!(hub.sessions_shared().await.len(), 0, "a change makes a new look");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[tokio::test]
    async fn an_app_that_reads_nothing_gets_a_new_snapshot_and_no_endless_queue() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let d = settings::common::temp_dir("flood");
        let path = d.join("host.sock");
        let l = tokio::net::UnixListener::bind(&path).unwrap();
        // A host that floods until `detach`, and answers `attach` with a snapshot.
        tokio::spawn(async move {
            let (mut s, _) = l.accept().await.unwrap();
            for _ in 0..12 {
                s.write_all(&ptyhost::data_frame("s", &vec![b'y'; 1 << 20])).await.unwrap();
            }
            let (mut r, mut buf) = (ptyhost::Reader::default(), [0u8; 4096]);
            loop {
                let n = s.read(&mut buf).await.unwrap();
                r.push(&buf[..n]);
                while let Some((_, p)) = r.next().unwrap() {
                    let m: Value = serde_json::from_slice(&p).unwrap();
                    if m["op"] == "attach" {
                        s.write_all(&ptyhost::data_frame("s", b"shot")).await.unwrap();
                    }
                    s.write_all(&ptyhost::frame(b'J', json!({ "op": "ok", "rid": m["rid"] }).to_string().as_bytes())).await.unwrap();
                }
            }
        });
        let (htx, hrx) = mpsc::unbounded_channel();
        let conn = Conn::connect(&path, htx).await.unwrap();
        let (tx, mut rx) = mpsc::unbounded_channel();
        let queued = Arc::new(AtomicUsize::new(0));
        let drained = Arc::new(tokio::sync::Notify::new());
        tokio::spawn(forward(conn, hrx, "s".into(), tx, queued.clone(), drained.clone()));
        tokio::time::sleep(Duration::from_millis(700)).await;
        assert!(queued.load(Ordering::SeqCst) <= TERM_QUEUE_MAX + (1 << 20));
        let mut got = vec![];
        while !got.ends_with(b"\x1bcshot") {
            let Ok(Some(Out::Binary(b))) = tokio::time::timeout(Duration::from_secs(5), rx.recv()).await else { panic!("no snapshot") };
            if queued.fetch_sub(b.len(), Ordering::SeqCst) == b.len() {
                drained.notify_waiters();
            }
            got.extend_from_slice(&b);
        }
        let _ = std::fs::remove_dir_all(&d);
    }

    #[tokio::test]
    async fn a_new_link_gets_the_busy_state() {
        let d = settings::common::temp_dir("wake");
        let hub = Hub::for_test(&d);
        for busy in [true, false] {
            hub.busy.store(busy, Ordering::SeqCst);
            let (tx, mut rx) = mpsc::unbounded_channel();
            hub.add_client(&tx).await;
            assert_eq!(next_json(&mut rx).await, json!({ "t": "wake", "busy": busy }));
        }
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn only_a_start_with_no_argument_is_a_daemon() {
        let argv = |a: &[&str]| a.iter().map(|x| x.to_string()).collect::<Vec<_>>();
        let plain = argv(&["/opt/mtty/mttyd/mttyd"]);
        assert!(cli::which(&plain).is_none() && no_start(&plain).is_none());
        assert!(no_start(&argv(&["mttyd", "--version"])).unwrap().unwrap().starts_with("mttyd "));
        for a in ["--help", "-v", "--port=1", "--", ""] {
            let a = argv(&["mttyd", a]);
            let refused = match cli::which(&a) {
                Some((n, args)) => cli::run(&n, &args) == 2,
                None => no_start(&a).unwrap().is_err(),
            };
            assert!(refused, "{a:?}");
        }
        assert_eq!(cli::which(&argv(&["mttyd", "nonsense"])).map(|(n, a)| cli::run(&n, &a)), Some(2));
    }

    #[test]
    fn login_variables_are_stripped() {
        assert!(strip_env("SSH_CONNECTION") && strip_env("CLAUDECODE") && strip_env("MTTY_STATUS"));
        assert!(!strip_env("MTTY_PORT") && !strip_env("PATH"));
    }

    #[test]
    fn upload_token_sources() {
        let mut h = HeaderMap::new();
        let mut q = HashMap::new();
        assert_eq!(upload_token(&h, &q), None);
        q.insert("token".into(), "qtok".into());
        assert_eq!(upload_token(&h, &q).as_deref(), Some("qtok"));
        h.insert(axum::http::header::AUTHORIZATION, "Bearer btok".parse().unwrap());
        assert_eq!(upload_token(&h, &q).as_deref(), Some("btok"));
        h.insert("x-mtty-token", "htok".parse().unwrap());
        assert_eq!(upload_token(&h, &q).as_deref(), Some("htok"));
    }

    #[test]
    fn a_short_token_file_gets_a_new_token_and_an_empty_token_lets_nobody_in() {
        use std::os::unix::fs::PermissionsExt;
        let d = settings::common::temp_dir("token");
        for old in ["", "\n", "abc"] {
            std::fs::write(d.join("token"), old).unwrap();
            let t = token(&d).unwrap();
            assert_eq!(t.len(), 48);
            assert_eq!(token(&d).unwrap(), t, "a good token stays");
            assert_eq!(std::fs::metadata(d.join("token")).unwrap().permissions().mode() & 0o777, 0o600);
        }
        assert!(!same_token("", "") && !same_token("abc", "") && !same_token("abc", "abd") && same_token("abc", "abc"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn auth_codes() {
        assert_eq!(check_auth(true, true), Err(StatusCode::FORBIDDEN));
        assert_eq!(check_auth(false, false), Err(StatusCode::UNAUTHORIZED));
        assert_eq!(check_auth(false, true), Ok(()));
    }
}
