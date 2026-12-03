//! mttyd: runs agent and terminal sessions and serves them to the mtty app over a loopback WebSocket.
//! Text frames are JSON messages. Binary frames are terminal bytes in both directions. docs/PROTOCOL.md.

mod harness;
mod ptyhost;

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
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;
use tokio::sync::{Mutex, mpsc};

/// The paths and settings of this daemon.
pub struct Config {
    home: PathBuf,
    conf: PathBuf,
    status: PathBuf,
    port: u16,
    /// The mttyd resource folder: shell hooks, prebuilt helpers.
    dir: PathBuf,
    ptyhost_sock: PathBuf,
    token: String,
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
    if let Ok(t) = std::fs::read_to_string(&path) {
        return Ok(t.trim().to_string());
    }
    let bytes: [u8; 24] = rand::random();
    let t: String = bytes.iter().map(|b| format!("{b:02x}")).collect();
    use std::os::unix::fs::OpenOptionsExt;
    use std::io::Write;
    std::fs::OpenOptions::new().write(true).create(true).truncate(true).mode(0o600).open(&path)?.write_all(format!("{t}\n").as_bytes())?;
    Ok(t)
}

/// The variables that a new window must not get from the shell that started mttyd.
fn strip_env(k: &str) -> bool {
    k.starts_with("SSH_")
        || k.starts_with("CLAUDE")
        || k.starts_with("TMUX")
        || matches!(k, "MTTY_STATUS" | "MTTY_SESSION" | "MTTY_TRANSCRIPT_DIR")
        || k.starts_with("MTTY_AGY_")
        || k.starts_with("MTTY_ACP_")
        || k.starts_with("MTTY_PI_")
}

/// What goes out on one WebSocket link.
enum Out {
    Text(String),
    Binary(Vec<u8>),
}

type Sender = mpsc::UnboundedSender<Out>;

fn send_json(tx: &Sender, v: Value) {
    let _ = tx.send(Out::Text(v.to_string()));
}

/// The state that all links share.
pub struct Hub {
    cfg: Config,
    host: Mutex<Option<Arc<Conn>>>,
    /// The live sessions of the host at the last list, with the last OSC 7501 status of each.
    host_list: Mutex<Vec<Value>>,
    clients: Mutex<HashMap<u64, Sender>>,
    next_client: AtomicU64,
    /// One start at a time: two starts with one name must not choose the same id.
    new_lock: Mutex<()>,
    /// A change that the links must see now: each link checks its session at once.
    poke: tokio::sync::Notify,
}

impl Hub {
    /// The shared host connection; started or connected again when needed.
    async fn host(self: &Arc<Self>) -> Result<Arc<Conn>> {
        let mut g = self.host.lock().await;
        if let Some(c) = g.as_ref() {
            if !c.is_closed() {
                return Ok(c.clone());
            }
        }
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
            self.poke.notify_waiters();
        }
    }

    /// The live host sessions. An ended one is forgotten. No host runs: none.
    async fn host_sessions(self: &Arc<Self>) -> Vec<Value> {
        if !self.cfg.ptyhost_sock.exists() {
            self.host_list.lock().await.clear();
            return vec![];
        }
        let Ok(c) = self.host().await else { return vec![] };
        let Ok(r) = c.request("list", json!({})).await else { return vec![] };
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

    async fn hosted(self: &Arc<Self>, name: &str) -> bool {
        self.host_sessions().await.iter().any(|x| x.get("id").and_then(Value::as_str) == Some(name))
    }

    /// The sessions as the app sees them (the `sessions` message).
    async fn sessions(self: &Arc<Self>) -> Vec<Value> {
        let list = self.host_sessions().await;
        let names = harness::list(&self.cfg.conf);
        list.iter()
            .map(|x| {
                let s = |k: &str| x.get(k).and_then(Value::as_str).unwrap_or("").to_string();
                let name = s("id");
                let path = Some(s("cwd")).filter(|p| !p.is_empty()).unwrap_or_else(|| self.cfg.home.display().to_string());
                let win = s("name");
                let window = if names.contains(&win) { win } else { "shell".into() };
                let busy = x.get("status").and_then(|st| st.get("state")).and_then(Value::as_str) == Some("working");
                json!({
                    "name": name, "path": path, "project": project_of(&self.cfg.home, &path), "window": window,
                    "chat": null, "limit": null, "external": null, "update": null, "title": s("title"),
                    "busy": busy, "prompt": null, "mode": null, "shells": 0, "ready": true, "login": null,
                    "headless": false, "attached": x.get("clients").and_then(Value::as_u64).unwrap_or(0) > 0, "hosted": true,
                })
            })
            .collect()
    }

    async fn broadcast(&self, v: Value) {
        let text = v.to_string();
        for tx in self.clients.lock().await.values() {
            let _ = tx.send(Out::Text(text.clone()));
        }
    }

    /// Starts a session. Each session runs one program in the PTY host.
    async fn new_session(self: &Arc<Self>, m: &Value) -> Result<String> {
        let _g = self.new_lock.lock().await;
        let harness = m.get("harness").and_then(Value::as_str).unwrap_or("claude");
        if !harness::is_harness(&self.cfg.conf, harness) {
            bail!("unknown harness: {harness}");
        }
        let dir = m.get("cwd").and_then(Value::as_str).map(PathBuf::from).unwrap_or_else(|| self.cfg.home.clone());
        if !dir.is_dir() {
            bail!("No such folder: {}", dir.display());
        }
        let name = m.get("name").and_then(Value::as_str).map(str::to_string).or_else(|| dir.file_name().map(|f| f.to_string_lossy().into_owned())).unwrap_or_default();
        let base = clean_name(&name);
        let taken: Vec<String> = self.host_sessions().await.iter().filter_map(|x| x.get("id").and_then(Value::as_str).map(str::to_string)).collect();
        let mut id = base.clone();
        let mut n = 2;
        while taken.contains(&id) {
            id = format!("{base}-{n}");
            n += 1;
        }
        let shell = m.get("shell").and_then(Value::as_str);
        let command = match harness::custom_command(&self.cfg.conf, harness) {
            Some(c) if c != "shell" => c,
            _ if harness == "shell" => harness::user_shell(shell, true, false, &self.cfg.dir.join("shell")),
            _ => bail!("{harness} is not in the Rust mttyd yet"),
        };
        let status = self.fresh_status(&id, harness)?;
        let mut env: serde_json::Map<String, Value> = std::env::vars().filter(|(k, _)| !strip_env(k)).map(|(k, v)| (k, json!(v))).collect();
        for (k, v) in [("SHELL", "/bin/bash"), ("COLORTERM", "truecolor"), ("TERM", "xterm-256color")] {
            env.insert(k.into(), json!(v));
        }
        env.insert("MTTY_SESSION".into(), json!(id));
        env.insert("MTTY_STATUS".into(), json!(status.display().to_string()));
        let c = self.host().await?;
        c.request("spawn", json!({ "id": id, "name": harness, "file": "/bin/sh", "args": ["-c", command], "cwd": dir.display().to_string(), "env": env, "cols": 80, "rows": 24 })).await?;
        self.host_sessions().await;
        Ok(id)
    }

    /// A new window starts with an empty status file and no side files of an earlier window with its name.
    fn fresh_status(&self, session: &str, harness: &str) -> Result<PathBuf> {
        std::fs::create_dir_all(&self.cfg.status)?;
        let f = self.cfg.status.join(format!("{session}.{harness}.json"));
        std::fs::write(&f, "{}")?;
        for x in ["headless", "stream", "in", "err", "external"] {
            let _ = std::fs::remove_file(format!("{}.{x}", f.display()));
        }
        Ok(f)
    }

    /// Sends a message to a session. A shell has no paste box: the text and a Return go as typed.
    async fn send(self: &Arc<Self>, session: &str, text: &str) -> Result<()> {
        let list = self.host_sessions().await;
        let Some(x) = list.iter().find(|x| x.get("id").and_then(Value::as_str) == Some(session)) else { bail!("can't find session: {session}") };
        let c = self.host().await?;
        if x.get("name").and_then(Value::as_str).unwrap_or("shell") == "shell" {
            return c.write(session, format!("{text}\r").as_bytes()).await;
        }
        // An agent in a terminal: a bracketed paste, then Return.
        c.write(session, format!("\x1b[200~{text}\x1b[201~").as_bytes()).await?;
        tokio::time::sleep(Duration::from_millis(100)).await;
        c.write(session, b"\r").await
    }

    async fn screen(self: &Arc<Self>, session: &str, history: i64) -> Result<Value> {
        let c = self.host().await?;
        let r = c.request("screen", json!({ "id": session, "from": -history.max(0) })).await?;
        Ok(json!({ "session": session, "lines": r.get("lines").cloned().unwrap_or(json!([])), "cursor": r.get("cursor").cloned().unwrap_or(Value::Null) }))
    }
}

/// A session name: no leading "_" (a hidden window), only word characters and "-".
fn clean_name(name: &str) -> String {
    let s: String = name.chars().map(|c| if c.is_alphanumeric() || c == '_' || c == '-' { c } else { '-' }).collect();
    let s = s.trim_start_matches('_').to_string();
    if s.is_empty() { "home".into() } else { s }
}

/// The project of a folder: the folder under a `projects` folder, if it exists.
fn project_of(home: &Path, dir: &str) -> Value {
    let parts: Vec<&str> = dir.split('/').collect();
    let Some(at) = parts.iter().position(|x| x.eq_ignore_ascii_case("projects")) else { return Value::Null };
    let Some(name) = parts.get(at + 1).filter(|n| !n.is_empty()) else { return Value::Null };
    let names = std::fs::read_dir(home.join("projects")).map(|d| d.filter_map(|e| e.ok()).map(|e| e.file_name().to_string_lossy().into_owned()).collect::<Vec<_>>()).unwrap_or_default();
    names.into_iter().find(|x| x.eq_ignore_ascii_case(name)).map(Value::from).unwrap_or(Value::Null)
}

/// The terminal view of one link: its own host connection for one session.
struct Term {
    conn: Arc<Conn>,
    session: String,
    cols: u64,
    rows: u64,
}

/// One WebSocket link: the app, a bubble, or an mtty-* command.
struct Link {
    hub: Arc<Hub>,
    tx: Sender,
    session: Option<String>,
    term: Option<Term>,
    last_status: String,
    visible: bool,
    attach_gen: u64,
}

impl Link {
    fn reply(&self, v: Value) {
        send_json(&self.tx, v);
    }

    async fn status_tick(&mut self) {
        let Some(s) = self.session.clone() else { return };
        let one = self.hub.sessions().await.into_iter().find(|x| x["name"] == json!(s)).unwrap_or(Value::Null);
        let text = one.to_string();
        if text != self.last_status {
            self.last_status = text;
            self.reply(json!({ "t": "status", "session": one }));
        }
    }

    async fn detach(&mut self) {
        self.attach_gen += 1;
        if let Some(t) = self.term.take() {
            t.conn.close().await;
        }
    }

    async fn follow(&mut self, m: &Value) {
        self.detach().await;
        self.session = m.get("session").and_then(Value::as_str).map(str::to_string);
        self.last_status.clear();
        if let Some(s) = self.session.clone() {
            self.reply(json!({ "t": "queue", "session": s, "list": [] }));
            self.status_tick().await;
        }
    }

    async fn attach(&mut self, m: &Value) -> Result<()> {
        self.follow(m).await;
        let Some(s) = self.session.clone() else { return Ok(()) };
        if !self.hub.hosted(&s).await {
            bail!("can't find session: {s}");
        }
        let (tx, mut rx) = mpsc::unbounded_channel();
        let conn = Conn::connect(&self.hub.cfg.ptyhost_sock, tx).await?;
        let out = self.tx.clone();
        let id = s.clone();
        tokio::spawn(async move {
            while let Some(m) = rx.recv().await {
                match m {
                    Incoming::Data(i, b) if i == id => {
                        if out.send(Out::Binary(b)).is_err() {
                            break;
                        }
                    }
                    Incoming::Event(e) if e.get("op").and_then(Value::as_str) == Some("exit") && e.get("id").and_then(Value::as_str) == Some(&id) => {
                        send_json(&out, json!({ "t": "detached", "session": id }));
                    }
                    Incoming::Closed => break,
                    _ => {}
                }
            }
        });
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
                if self.visible {
                    self.status_tick().await;
                }
            }
            "list" => {
                let list = self.hub.sessions().await;
                self.reply(json!({ "t": "sessions", "list": list, "harness": harness::list(&self.hub.cfg.conf) }));
            }
            "new" => {
                let s = self.hub.new_session(&m).await?;
                self.reply(json!({ "t": "created", "session": s }));
                let text = m.get("text").and_then(Value::as_str).unwrap_or("");
                if !text.trim().is_empty() {
                    // A first message goes in when the window can take it.
                    let hub = self.hub.clone();
                    let text: String = text.chars().take(200_000).collect();
                    tokio::spawn(async move {
                        tokio::time::sleep(Duration::from_millis(500)).await;
                        let _ = hub.send(&s, &text).await;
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
            }
            "send" => {
                let s = target();
                let text = m.get("text").and_then(Value::as_str).unwrap_or("");
                let cid = m.get("cid").and_then(Value::as_str).map(str::to_string);
                match (self.hub.send(&s, text).await, cid) {
                    (Ok(()), Some(cid)) => self.reply(json!({ "t": "sent", "session": s, "cid": cid, "queued": false })),
                    (Ok(()), None) => {}
                    (Err(e), Some(cid)) => self.reply(json!({ "t": "send-failed", "session": s, "cid": cid, "error": e.to_string() })),
                    (Err(e), None) => return Err(e),
                }
            }
            "stop" => {
                // A terminal window: Esc stops the turn of the agent.
                self.hub.host().await?.write(&target(), b"\x1b").await?;
            }
            "screen" => {
                let s = target();
                let history = m.get("history").and_then(Value::as_i64).unwrap_or(0);
                match self.hub.screen(&s, history).await {
                    Ok(v) => self.reply(json!({ "t": "screen" }).as_object().cloned().map(|mut o| { o.extend(v.as_object().cloned().unwrap_or_default()); Value::Object(o) }).unwrap()),
                    Err(e) => self.reply(json!({ "t": "screen", "session": s, "error": e.to_string() })),
                }
            }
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
                    let _ = self.hub.host().await?.request("kill", json!({ "id": s })).await;
                }
                self.reply(json!({ "t": "killed", "session": s }));
            }
            _ => self.reply(json!({ "t": "error", "id": m.get("id"), "error": format!("unknown message: {t}") })),
        }
        Ok(())
    }
}

/// Serves one WebSocket link until it closes.
async fn link(hub: Arc<Hub>, ws: WebSocket) {
    let (mut sink, mut stream) = ws.split();
    let (tx, mut rx) = mpsc::unbounded_channel::<Out>();
    let id = hub.next_client.fetch_add(1, Ordering::SeqCst);
    hub.clients.lock().await.insert(id, tx.clone());
    send_json(&tx, json!({ "t": "wake", "busy": false }));
    // The writer: the only task that writes to the socket. A link that answers no ping in 60 s goes.
    let writer = tokio::spawn(async move {
        let mut ping = tokio::time::interval(Duration::from_secs(30));
        ping.tick().await;
        loop {
            tokio::select! {
                m = rx.recv() => {
                    let Some(m) = m else { break };
                    let msg = match m { Out::Text(t) => Message::Text(t.into()), Out::Binary(b) => Message::Binary(b.into()) };
                    if sink.send(msg).await.is_err() { break; }
                }
                _ = ping.tick() => { if sink.send(Message::Ping(Vec::new().into())).await.is_err() { break; } }
            }
        }
    });
    let mut l = Link { hub: hub.clone(), tx: tx.clone(), session: None, term: None, last_status: String::new(), visible: true, attach_gen: 0 };
    let mut tick = tokio::time::interval(Duration::from_secs(1));
    let mut skip = 0u64;
    loop {
        tokio::select! {
            msg = stream.next() => {
                let Some(Ok(msg)) = msg else { break };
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
                        if let Err(e) = l.handle(m).await {
                            l.reply(json!({ "t": "error", "id": mid, "error": e.to_string() }));
                        }
                        hub.poke.notify_waiters();
                    }
                    Message::Close(_) => break,
                    _ => {}
                }
            }
            _ = tick.tick() => {
                skip += 1;
                if l.visible || skip % 5 == 0 { l.status_tick().await; }
            }
            _ = hub.poke.notified() => l.status_tick().await,
        }
    }
    l.detach().await;
    hub.clients.lock().await.remove(&id);
    drop(l);
    drop(tx);
    let _ = writer.await;
}

/// Watches the session list. A session that another client started or ended reaches every open link; the `wake` mark
/// tells the app while an agent works. A poke runs a look at once.
async fn watch_sessions(hub: Arc<Hub>) {
    let mut shape: Option<String> = None;
    let mut wake_busy = false;
    loop {
        let all = hub.sessions().await;
        let mut names: Vec<String> = all.iter().map(|s| format!("{}:{}", s["name"].as_str().unwrap_or(""), s["window"].as_str().unwrap_or(""))).collect();
        names.sort();
        let now = names.join(",");
        if shape.as_ref().is_some_and(|old| *old != now) {
            hub.broadcast(json!({ "t": "sessions", "list": all, "harness": harness::list(&hub.cfg.conf) })).await;
        }
        shape = Some(now);
        let busy = all.iter().any(|s| s["busy"] == json!(true));
        if busy != wake_busy {
            wake_busy = busy;
            hub.broadcast(json!({ "t": "wake", "busy": busy })).await;
        }
        tokio::select! {
            _ = tokio::time::sleep(Duration::from_secs(if busy { 1 } else { 2 })) => {}
            _ = hub.poke.notified() => {}
        }
    }
}

/// Compares the token in the same time for every wrong token.
fn good_token(hub: &Hub, t: Option<&String>) -> bool {
    use subtle::ConstantTimeEq;
    let a = t.map(String::as_bytes).unwrap_or(b"");
    let b = hub.cfg.token.as_bytes();
    a.len() == b.len() && bool::from(a.ct_eq(b))
}

/// Any app on the phone and any web page can reach a loopback port: the token is the gate. A browser always sends Origin
/// and our clients never do, so a request with Origin is refused before the upgrade.
async fn upgrade(State(hub): State<Arc<Hub>>, headers: HeaderMap, Query(q): Query<HashMap<String, String>>, ws: Result<WebSocketUpgrade, axum::extract::ws::rejection::WebSocketUpgradeRejection>) -> Response {
    if headers.contains_key("origin") || !good_token(&hub, q.get("token")) {
        return StatusCode::FORBIDDEN.into_response();
    }
    let Ok(ws) = ws else { return StatusCode::NOT_FOUND.into_response() };
    ws.max_message_size(64 << 20).on_upgrade(move |s| link(hub, s))
}

#[tokio::main]
async fn main() -> Result<()> {
    let cfg = Config::load()?;
    let port = cfg.port;
    std::fs::write(cfg.conf.join("mttyd.port"), port.to_string())?;
    let hub = Arc::new(Hub {
        cfg,
        host: Mutex::new(None),
        host_list: Mutex::new(vec![]),
        clients: Mutex::new(HashMap::new()),
        next_client: AtomicU64::new(1),
        new_lock: Mutex::new(()),
        poke: tokio::sync::Notify::new(),
    });
    tokio::spawn(watch_sessions(hub.clone()));
    let app = Router::new().fallback(upgrade).with_state(hub.clone());
    // A second copy finds the port taken: it can never serve, so it stops.
    let listener = match tokio::net::TcpListener::bind(("127.0.0.1", port)).await {
        Ok(l) => l,
        Err(e) => {
            eprintln!("mttyd: {e}. Another mttyd holds the port: this copy stops.");
            std::process::exit(1);
        }
    };
    println!("mttyd on ws://127.0.0.1:{port}, token in {}", hub.cfg.conf.join("token").display());
    let shutdown = async {
        let mut term = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()).expect("SIGTERM handler");
        term.recv().await;
    };
    axum::serve(listener, app).with_graceful_shutdown(shutdown).await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_are_cleaned() {
        assert_eq!(clean_name("my app"), "my-app");
        assert_eq!(clean_name("__x"), "x");
        assert_eq!(clean_name(""), "home");
    }

    #[test]
    fn login_variables_are_stripped() {
        assert!(strip_env("SSH_CONNECTION") && strip_env("CLAUDECODE") && strip_env("MTTY_STATUS"));
        assert!(!strip_env("MTTY_PORT") && !strip_env("PATH"));
    }
}
