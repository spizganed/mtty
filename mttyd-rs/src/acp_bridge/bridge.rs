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

mod requests;
mod session;
mod subagents;
mod terminals;
mod transcript;
mod turn;
mod updates;

const SUBAGENT_POLL_MS: u64 = 3000;
const IDLE_FLUSH_MS: u64 = 1500;
const RPC_TIMEOUT_MS: u64 = 30_000;
/// session/new and session/load: the agent starts the MCP servers of the user first, and `npx -y` downloads one on its first run.
const SESSION_TIMEOUT_MS: u64 = 120_000;
const CANCEL_TIMEOUT_MS: u64 = 10_000;
const LOAD_IDLE_TIMEOUT_MS: u64 = 15_000;
/// How long a command may take to end after TERM, before KILL.
const TERM_KILL_MS: u64 = 2000;
/// After a command ends: how long its last output may take. A background child can hold the pipes for ever.
const TERM_DRAIN_MS: u64 = 200;
const STDERR_TAIL_BYTES: usize = 4096;
const STDERR_DRAIN_MS: u64 = 250;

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

/// A map that keeps the order of insertion (a JavaScript Map), backed by `IndexMap` for O(1) lookups.
struct OMap<V>(indexmap::IndexMap<String, V>);

impl<V> Default for OMap<V> {
    fn default() -> Self {
        OMap(indexmap::IndexMap::new())
    }
}

impl<V> OMap<V> {
    fn get(&self, k: &str) -> Option<&V> {
        self.0.get(k)
    }
    fn get_mut(&mut self, k: &str) -> Option<&mut V> {
        self.0.get_mut(k)
    }
    fn has(&self, k: &str) -> bool {
        self.0.contains_key(k)
    }
    fn insert(&mut self, k: String, v: V) {
        self.0.insert(k, v);
    }
    fn remove(&mut self, k: &str) -> Option<V> {
        self.0.shift_remove(k)
    }
    fn len(&self) -> usize {
        self.0.len()
    }
    fn clear(&mut self) {
        self.0.clear();
    }
    fn keys(&self) -> Vec<String> {
        self.0.keys().cloned().collect()
    }
}

impl<V: Clone> OMap<V> {
    fn entries(&self) -> Vec<(String, V)> {
        self.0.iter().map(|(k, v)| (k.clone(), v.clone())).collect()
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
    /// The session has its model, transcript and mode: messages can go to the agent. Until then they wait in the backlog.
    ready: bool,
    transcript: Option<PathBuf>,
    transcript_file: Option<(PathBuf, std::fs::File)>,
    model: Option<String>,
    models: Vec<Value>,
    bypass: bool,
    want_mode: Option<String>,
    want_effort: Option<String>,
    busy: bool,
    in_flight: i64,
    turn_gen: u64,
    cancel_watch: Option<JoinHandle<()>>,
    text: String,
    thought: String,
    live_block: bool,
    /// The open permission requests: the key for the app, then the id as the agent sent it ("1" is not 1) and its options.
    waiting: OMap<(Value, Vec<Value>)>,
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
    idle_task: Option<JoinHandle<()>>,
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
    /// The replay went quiet with no answer to session/load: the chat is open, and `loading` drops the rest of the replay.
    late: bool,
    /// Counts the starts: a late answer belongs to its own start only.
    starts: u64,
    sent: bool,
    /// The sessions that `/new` replaced: their late updates belong to no chat.
    closed: Vec<String>,
    replay: Option<Vec<Value>>,
    extra_dirs: Vec<String>,
}

impl S {
    /// From a Stop to the end of its turn.
    fn stopping(&self) -> bool {
        self.cancel_watch.is_some()
    }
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
    /// True while a /new starts the new session: control frames of the old turn do not queue.
    renewing: Cell<bool>,
    agent_pid: Cell<Option<u32>>,
    stderr_tail: RefCell<TailBuffer>,
    stderr_done: watch::Sender<bool>,
    replay_seq: watch::Sender<u64>,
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

    pub(super) fn timeout_ms(&self, var: &str, default_ms: u64) -> Duration {
        let ms = self.var(var).and_then(|v| v.parse::<u64>().ok()).filter(|&n| n > 0).unwrap_or(default_ms);
        Duration::from_millis(ms)
    }

    /// Sends a request to the agent and fails with a timeout error if no response arrives within `limit`.
    pub(super) async fn call_timeout(&self, method: &str, params: Value, limit: Duration) -> Result<Value, RpcErr> {
        let id = self.seq.get() + 1;
        self.seq.set(id);
        let (tx, rx) = oneshot::channel();
        if self.stdout_closed.get() {
            return Err(err_of("the agent closed its output"));
        }
        self.pending.borrow_mut().insert(id, tx);
        self.write(json!({ "id": id, "method": method, "params": params }));
        match tokio::time::timeout(limit, rx).await {
            Ok(Ok(r)) => r,
            Ok(Err(_)) => Err(err_of("the agent ended")),
            Err(_) => {
                self.pending.borrow_mut().remove(&id);
                Err(err_of(format!("{method} timed out after {}ms", limit.as_millis())))
            }
        }
    }

    /// Sends a startup/session RPC bounded by the default 30s RPC timeout.
    pub(super) async fn call_rpc(&self, method: &str, params: Value) -> Result<Value, RpcErr> {
        self.call_timeout(method, params, self.timeout_ms("MTTY_ACP_RPC_TIMEOUT_MS", RPC_TIMEOUT_MS)).await
    }

    /// Drains stderr up to 250ms when the agent has exited, returning the sanitized rolling tail.
    pub(super) async fn drain_stderr(&self) -> String {
        if self.stdout_closed.get() {
            let mut rx = self.stderr_done.subscribe();
            if !*rx.borrow() {
                let _ = tokio::time::timeout(Duration::from_millis(STDERR_DRAIN_MS), rx.wait_for(|&done| done)).await;
            }
        }
        redact_tokens(&self.stderr_tail.borrow().text(None)).trim().to_string()
    }

    /// Terminates the agent's process group (SIGTERM, then SIGKILL after 200ms if still alive).
    pub(super) async fn kill_agent_group(&self) {
        let Some(pid) = self.agent_pid.get().filter(|&p| p > 0) else { return };
        let pgid = pid as i32;
        #[cfg(unix)]
        {
            if unsafe { libc::kill(-pgid, 0) } != 0 { return; }
            unsafe { libc::kill(-pgid, libc::SIGTERM) };
            tokio::time::sleep(Duration::from_millis(200)).await;
            if unsafe { libc::kill(-pgid, 0) } == 0 {
                unsafe { libc::kill(-pgid, libc::SIGKILL) };
            }
        }
    }

}

static AUTH_ERR: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new(r"(?i)auth|sign.?in|log.?in|api key").unwrap());

fn set_window(s: &mut S, k: String, w: f64) {
    match s.windows.iter_mut().find(|(x, _)| *x == k) {
        Some(e) => e.1 = w,
        None => s.windows.push((k, w)),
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
    #[cfg(unix)]
    cmd.process_group(0);
    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => {
            err(&format!("Error: spawn {} {}\n", spawned.command, if e.kind() == std::io::ErrorKind::NotFound { "ENOENT".to_string() } else { e.to_string() }));
            return 1;
        }
    };
    let agent_pid = child.id();
    let (agent_tx, mut agent_rx) = mpsc::unbounded_channel::<String>();
    let (exit_tx, mut exit_rx) = watch::channel::<Option<i32>>(None);
    let (stderr_done, _) = watch::channel::<bool>(false);
    let (replay_seq, _) = watch::channel::<u64>(0);
    let notes_only = env.vars.get("MTTY_AGY_NOTES_ONLY").map(String::as_str) == Some("1");
    let state = S {
        model: env.vars.get("MTTY_AGY_MODEL").filter(|m| !m.is_empty()).cloned(), bypass, want_mode,
        want_effort: env.vars.get("MTTY_AGY_EFFORT").filter(|m| !m.is_empty()).cloned(), plan_id: format!("plan-{}", now_ms()), ..Default::default()
    };
    let b = Rc::new(B {
        kind, row, cwd: env.cwd.clone(), home, dir, notes_only, auth_url_file, mcp_servers, phone, out_tx: out, err: err.clone(), agent_tx,
        pending: RefCell::new(HashMap::new()), stdout_closed: Cell::new(false), seq: Cell::new(0), terms: RefCell::new(vec![]), term_seq: Cell::new(0), live_tools: RefCell::new(HashSet::new()),
        backlog: RefCell::new(vec![]), renewing: Cell::new(false), agent_pid: Cell::new(agent_pid), stderr_tail: RefCell::new(TailBuffer::new(STDERR_TAIL_BYTES)),
        stderr_done, replay_seq, exit: exit_tx, s: RefCell::new(state), env,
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
                    me.stderr_tail.borrow_mut().push(&buf[..n]);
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
        let _ = me.stderr_done.send(true);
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
        // Give the last lines of stdout and stderr a moment to drain before the bridge ends.
        let _ = tokio::time::timeout(Duration::from_millis(300), reader).await;
        let mut rx = me.stderr_done.subscribe();
        if !*rx.borrow() {
            let _ = tokio::time::timeout(Duration::from_millis(STDERR_DRAIN_MS), rx.wait_for(|&done| done)).await;
        }
        // Reap any orphaned child processes left in the agent's process group.
        me.kill_agent_group().await;
        // If the agent crashed during boot, give boot() a moment to emit the formatted error result before exiting.
        if me.s.borrow().session.is_none() {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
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
    for h in [b.st(|s| s.watch.take()), b.st(|s| s.bg_watch.take()), b.st(|s| s.cancel_watch.take())].into_iter().flatten() { h.abort(); }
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

/// The agent and client terminals run in their own process groups, so the signals of the window do not reach them: the
/// bridge ends them when it ends, also after a signal.
impl Drop for B {
    fn drop(&mut self) {
        let mut pids: Vec<i32> = self.terms.borrow().iter().filter_map(|(_, t)| t.try_borrow().ok().filter(|g| g.exit.is_none()).and_then(|g| g.pid)).map(|p| p as i32).collect();
        if let Some(pid) = self.agent_pid.get().filter(|&p| p > 0) {
            pids.push(pid as i32);
        }
        kill_groups(&pids);
    }
}
