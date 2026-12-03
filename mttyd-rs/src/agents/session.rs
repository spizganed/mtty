//! New sessions (newSessionNow of server.js): the window of an agent in the PTY host, a resume of a saved chat, a window that
//! follows a chat that runs outside mtty, the status files of a window, and the open sessions that survive a restart.

use super::claude::{self, Opts};
use super::{commands, conf, home, notes, opensessions};
use crate::util::{read_json, write_atomic};
use crate::{Config, Hub};
use anyhow::{Result, bail};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, LazyLock};

/// What a `new` message asks for.
#[derive(Default, Clone, Debug)]
pub struct NewArgs {
    pub name: Option<String>,
    pub cwd: Option<String>,
    pub harness: String,
    pub mode: Option<String>,
    pub bypass: bool,
    pub shell: Option<String>,
    pub model: Option<String>,
    pub effort: Option<String>,
    pub resume: Option<String>,
    pub headless: bool,
    /// A sign-in command that runs in a shell window before the shell of the user.
    pub login: Option<String>,
}

impl NewArgs {
    pub fn from_message(m: &Value) -> NewArgs {
        let s = |k: &str| m.get(k).and_then(Value::as_str).filter(|v| !v.is_empty()).map(str::to_string);
        let truthy = |k: &str| m.get(k).is_some_and(|v| v.as_bool().unwrap_or(!v.is_null() && v != &json!(0) && v != &json!("")));
        NewArgs {
            name: s("name"),
            cwd: s("cwd"),
            harness: s("harness").unwrap_or_else(|| "claude".into()),
            mode: s("mode"),
            bypass: truthy("bypass"),
            shell: s("shell"),
            model: s("model"),
            effort: s("effort"),
            resume: s("resume"),
            headless: truthy("headless"),
            login: s("login"),
        }
    }
}

static NAME_BAD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[^\w-]").unwrap());

/// A session name: no leading "_" (a hidden window of mttyd), only word characters and "-".
fn base_name(name: Option<&str>, dir: &Path) -> String {
    let raw = name.map(str::to_string).or_else(|| dir.file_name().map(|f| f.to_string_lossy().into_owned())).unwrap_or_default();
    let raw = if raw.is_empty() { "home".to_string() } else { raw };
    let s = NAME_BAD.replace_all(&raw, "-").trim_start_matches('_').to_string();
    if s.is_empty() { "home".into() } else { s }
}

/// A random UUID (version 4).
pub fn uuid() -> String {
    let mut b: [u8; 16] = rand::random();
    b[6] = (b[6] & 0x0f) | 0x40;
    b[8] = (b[8] & 0x3f) | 0x80;
    let h: String = b.iter().map(|x| format!("{x:02x}")).collect();
    format!("{}-{}-{}-{}-{}", &h[..8], &h[8..12], &h[12..16], &h[16..20], &h[20..])
}

/// When the agent ends, the window becomes the user's shell: the user can work in the userland by hand.
pub fn with_shell(cfg: &Config, harness: &str, cmd: &str, shell: Option<&str>) -> String {
    if harness == "shell" {
        return cmd.to_string();
    }
    format!("{cmd}; {}", crate::harness::user_shell(shell, false, true, &cfg.dir.join("shell")))
}

/// The environment of a host session: the one of mttyd without the variables of an SSH login or a parent agent.
fn host_env(id: &str, status: &Path) -> Map<String, Value> {
    let mut env: Map<String, Value> = std::env::vars().filter(|(k, _)| !crate::strip_env(k)).map(|(k, v)| (k, json!(v))).collect();
    for (k, v) in [("SHELL", "/bin/bash"), ("COLORTERM", "truecolor"), ("TERM", "xterm-256color")] {
        env.insert(k.into(), json!(v));
    }
    env.insert("MTTY_SESSION".into(), json!(id));
    env.insert("MTTY_STATUS".into(), json!(status.display().to_string()));
    env
}

// ---- the status files

/// Oh My Pi (harness pi) keeps the old folder; pi (pimono) has its own, so History resumes a chat with the agent that wrote it.
fn pi_history(cfg: &Config, harness: &str) -> PathBuf {
    home(cfg).join(".local/share/mtty").join(if harness == "pimono" { "pimono-history" } else { "pi-history" })
}

/// The session files of pi below [dir]. A session of Oh My Pi keeps its subagents in a folder with its own name: those files
/// are not chats of the user.
fn pi_files(dir: &Path) -> Vec<PathBuf> {
    fn walk(d: &Path, depth: u32, out: &mut Vec<PathBuf>) {
        for f in crate::util::safe_list(d) {
            let path = d.join(&f);
            let Ok(md) = std::fs::metadata(&path) else { continue };
            if md.is_dir() && depth < 2 {
                walk(&path, depth + 1, out);
            } else if f.ends_with(".jsonl") && !PathBuf::from(format!("{}.jsonl", path.parent().map(|p| p.display().to_string()).unwrap_or_default())).exists() {
                out.push(path);
            }
        }
    }
    let mut out = vec![];
    walk(dir, 0, &mut out);
    out
}

static RESTORE_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[\w.-]+\.jsonl$").unwrap());

/// A new window starts with an empty status file: no old transcript, and the reader waits for the new one. pi sessions that a
/// new window would delete are kept first, so History can resume them. [restore]: the name of a kept pi session file; it goes
/// into the session folder of the new window. TODO(chat): the old code also dropped the in-memory run of the chat reader here.
pub fn fresh_status(cfg: &Config, session: &str, harness: &str, restore: Option<&str>) -> Result<PathBuf> {
    std::fs::create_dir_all(&cfg.status)?;
    let f = cfg.status.join(format!("{session}.{harness}.json"));
    std::fs::write(&f, "{}")?;
    let pi = PathBuf::from(format!("{}.pi", f.display()));
    let files = pi_files(&pi);
    if !files.is_empty() {
        let keep = pi_history(cfg, harness);
        std::fs::create_dir_all(&keep)?;
        for file in files {
            if let Some(n) = file.file_name() {
                let _ = std::fs::copy(&file, keep.join(n));
            }
        }
    }
    let _ = std::fs::remove_dir_all(&pi);
    if let Some(r) = restore {
        if !RESTORE_OK.is_match(r) {
            bail!("bad session file");
        }
        std::fs::create_dir_all(&pi)?;
        std::fs::copy(pi_history(cfg, harness).join(r), pi.join(r))?;
    }
    for x in ["headless", "stream", "in", "err", "external"] {
        let _ = std::fs::remove_file(format!("{}.{x}", f.display()));
    }
    Ok(f)
}

/// The status of a new window. A headless window also gets its marker file: the sign for the readers that it has no screen.
#[allow(clippy::too_many_arguments)]
fn fresh(cfg: &Config, session: &str, harness: &str, restore: Option<&str>, session_id: Option<&str>, mode: Option<&str>, model: Option<&str>, effort: Option<&str>) -> Result<PathBuf> {
    let f = fresh_status(cfg, session, harness, restore)?;
    if let Some(id) = session_id {
        let marker = json!({ "sessionId": id, "mode": mode, "model": model, "effort": effort, "at": crate::util::now_ms() });
        write_atomic(&PathBuf::from(format!("{}.headless", f.display())), marker.to_string().as_bytes())?;
    }
    Ok(f)
}

// ---- the model and the effort of a saved chat

/// The lines of a file from the end, up to the last 8 MB.
fn lines_back(file: &Path) -> Vec<String> {
    use std::io::{Read, Seek, SeekFrom};
    let Ok(mut f) = std::fs::File::open(file) else { return vec![] };
    let len = f.metadata().map(|m| m.len()).unwrap_or(0);
    let start = len.saturating_sub(8 << 20);
    let mut buf = Vec::new();
    if f.seek(SeekFrom::Start(start)).is_err() || f.read_to_end(&mut buf).is_err() {
        return vec![];
    }
    String::from_utf8_lossy(&buf).lines().rev().map(str::to_string).collect()
}

fn parse(line: &str) -> Option<Value> {
    serde_json::from_str(line).ok()
}

type Last = (Option<String>, Option<String>);

/// Claude Code transcript: the model of the last assistant message and the effort of the last API request.
fn claude_last(file: &Path) -> Last {
    let (mut model, mut effort, mut saw) = (None, None, false);
    for line in lines_back(file) {
        if model.is_none() && line.contains("\"assistant\"") {
            if let Some(e) = parse(&line).filter(|e| e["type"] == json!("assistant")) {
                if let Some(m) = e.pointer("/message/model").and_then(Value::as_str).filter(|m| !m.is_empty() && *m != "<synthetic>") {
                    model = Some(m.to_string());
                }
            }
        }
        if !saw && line.contains("\"api-request\"") {
            if let Some(e) = parse(&line).filter(|e| e["type"] == json!("api-request")) {
                saw = true;
                effort = e.pointer("/params/output_config/effort").and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string);
            }
        }
        if model.is_some() && saw {
            break;
        }
    }
    (model, effort)
}

/// Codex rollout: the last `turn_context` names the model and the reasoning effort.
fn codex_last(file: &Path) -> Last {
    for line in lines_back(file) {
        if !line.contains("\"turn_context\"") {
            continue;
        }
        let Some(p) = parse(&line).and_then(|e| e.get("payload").cloned()) else { continue };
        let s = |v: Option<&Value>| v.and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string);
        return (s(p.get("model")), s(p.get("effort")).or_else(|| s(p.pointer("/collaboration_mode/settings/reasoning_effort"))));
    }
    (None, None)
}

/// pi and Oh My Pi session file: the last `model_change` and `thinking_level_change`.
fn pi_last(file: &Path) -> Last {
    let (mut model, mut effort) = (None, None);
    for line in lines_back(file) {
        if !(line.contains("model") || line.contains("thinking")) {
            continue;
        }
        let Some(e) = parse(&line) else { continue };
        let s = |p: &str| e.pointer(p).and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string);
        if model.is_none() && e["type"] == json!("model_change") {
            if let Some(id) = s("/modelId") {
                model = Some(match s("/provider") { Some(p) => format!("{p}/{id}"), None => id });
            }
        }
        if model.is_none() && e["type"] == json!("message") && e.pointer("/message/role") == Some(&json!("assistant")) {
            if let Some(id) = s("/message/model") {
                model = Some(match s("/message/provider") { Some(p) => format!("{p}/{id}"), None => id });
            }
        }
        if effort.is_none() && e["type"] == json!("thinking_level_change") {
            effort = s("/thinkingLevel");
        }
        if model.is_some() && effort.is_some() {
            break;
        }
    }
    (model, effort)
}

/// Antigravity / ACP bridge transcript: the last `mtty-meta` line names the model and effort.
fn agy_last(file: &Path) -> Last {
    for line in lines_back(file) {
        if !line.contains("\"mtty-meta\"") {
            continue;
        }
        if let Some(e) = parse(&line).filter(|e| e["type"] == json!("mtty-meta")) {
            let s = |k: &str| e.get(k).and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string);
            return (s("model"), s("effort"));
        }
    }
    (None, None)
}

static ID_FILE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[\w.-]+\.jsonl$").unwrap());
static AGY_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[\w-]{1,80}$").unwrap());

/// The rollout file of a Codex chat, found by the chat id in its name.
pub fn codex_resume_file(cfg: &Config, id: &str) -> Option<PathBuf> {
    if id.is_empty() || id.contains('/') {
        return None;
    }
    fn walk(d: &Path, depth: u32, id: &str) -> Option<PathBuf> {
        for f in crate::util::safe_list(d) {
            let path = d.join(&f);
            if f.ends_with(&format!("{id}.jsonl")) {
                return Some(path);
            }
            if depth < 3 && path.is_dir() {
                if let Some(p) = walk(&path, depth + 1, id) {
                    return Some(p);
                }
            }
        }
        None
    }
    walk(&home(cfg).join(".codex/sessions"), 0, id)
}

/// The model and the effort that the chat [id] used last, from the store of its agent. Hermes keeps its own on a resume
/// (`hermes chat -r` refuses -m); an agent with no store that mttyd reads gives none.
/// TODO(history): OpenCode keeps its chats in a SQLite database (opencodeLast); no SQLite reader is here, so an OpenCode
/// resume takes the model and the effort of the app only.
fn resume_settings(cfg: &Config, harness: &str, cwd: &str, id: &str) -> Last {
    match crate::harness::kind_of(conf(cfg), harness) {
        "claude" if ID_FILE.is_match(id) || !id.contains('/') => claude_last(&claude::config_dir(cfg, harness).join("projects").join(claude::project_slug(cwd)).join(format!("{id}.jsonl"))),
        "codex" => codex_resume_file(cfg, id).map(|f| codex_last(&f)).unwrap_or((None, None)),
        "pi" if ID_FILE.is_match(id) => pi_last(&pi_history(cfg, harness).join(id)),
        "antigravity" if AGY_ID.is_match(id) => agy_last(&home(cfg).join(".local/share/mtty/agy-chat").join(format!("{id}.jsonl"))),
        _ => (None, None),
    }
}

/// The command of [harness] with [o] and the model and effort of a resumed chat. A value that the harness refuses now (a
/// model that left its list) is dropped: the window still starts. Returns the command and the values in it.
pub fn command_with_fallback(cfg: &Config, harness: &str, o: &Opts) -> Result<(String, Last)> {
    let mut error = None;
    for (drop_model, drop_effort) in [(false, false), (false, true), (true, false), (true, true)] {
        let mut x = o.clone();
        if drop_model {
            x.model = None;
        }
        if drop_effort {
            x.effort = None;
        }
        match commands::command(cfg, harness, &x) {
            Ok(c) => return Ok((c, (x.model.clone(), x.effort.clone()))),
            Err(e) => {
                error.get_or_insert(e);
            }
        }
    }
    Err(error.unwrap())
}

// ---- chats that run outside mtty

/// A chat that runs outside mtty: the process (none for a Codex rollout with no process to name) and when it began.
#[derive(Clone, Debug)]
pub struct Outside {
    pub pid: Option<u32>,
    pub since: u64,
}

/// A Codex rollout written in the last 30 s with no mtty Codex window in its folder runs elsewhere too.
const RECENT_MS: u64 = 30_000;

/// The chats that run outside mtty: conversation id to process.
/// TODO(history): the detection (external.js: the process files of Claude Code, the `--resume <id>` command lines, the root
/// processes of the windows) belongs to the history module. Until it offers a function, no chat counts as outside.
async fn external_now(_hub: &Arc<Hub>) -> HashMap<String, Outside> {
    HashMap::new()
}

async fn outside_of(hub: &Arc<Hub>, harness: &str, cwd: &str, id: &str) -> Option<Outside> {
    if let Some(x) = external_now(hub).await.get(id) {
        return Some(x.clone());
    }
    if harness != "codex" {
        return None;
    }
    let file = codex_resume_file(&hub.cfg, id)?;
    let m = file.metadata().ok()?.modified().ok()?.duration_since(std::time::UNIX_EPOCH).ok()?.as_millis() as u64;
    let live = hub.sessions().await;
    let busy = live.iter().any(|s| s["window"] == json!("codex") && s["path"] == json!(cwd));
    (crate::util::now_ms().saturating_sub(m) < RECENT_MS && !busy).then_some(Outside { pid: None, since: m })
}

/// The program of a window that follows an outside chat: a note on the screen, then nothing. It never writes to the chat.
pub fn watch_command(o: &Outside) -> String {
    let who = o.pid.map(|p| format!("process {p}")).unwrap_or_else(|| "another program".into());
    format!("printf '%s\\n' 'This chat runs outside mtty ({who}).' 'mtty shows it here and does not write to it.' 'When that process ends, send a message to continue the chat here.'; exec sleep 2147483647")
}

/// The start time of [pid] in clock ticks (field 22 of /proc/<pid>/stat). None when the process is gone.
pub fn proc_start(pid: u32) -> Option<String> {
    let stat = std::fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
    // The name (field 2) is in parentheses and can hold spaces: count from the last ')'.
    stat[stat.rfind(')')? + 2..].split(' ').nth(19).map(str::to_string)
}

fn status_file(cfg: &Config, session: &str, harness: &str) -> PathBuf {
    cfg.status.join(format!("{session}.{harness}.json"))
}

/// The marker of a window that follows an outside chat (<status file>.external): the other process, the chat, and the options
/// that a takeover starts the agent with. A Claude Code window also gets a status file that names the transcript, the model
/// and the effort: the reader of a terminal window then follows the chat with no Claude Code process.
fn mark_external(cfg: &Config, session: &str, harness: &str, cwd: &str, id: &str, outside: &Outside, wanted: &Value) {
    let sf = status_file(cfg, session, harness);
    let marker = json!({ "pid": outside.pid, "since": outside.since, "procStart": outside.pid.and_then(proc_start), "id": id, "harness": harness, "cwd": cwd, "wanted": wanted });
    let _ = write_atomic(&PathBuf::from(format!("{}.external", sf.display())), marker.to_string().as_bytes());
    if crate::harness::is_claude(conf(cfg), harness) {
        let model = wanted.get("model").and_then(Value::as_str).filter(|m| !m.is_empty());
        let name = model.map(|m| claude::models(cfg, harness).iter().find(|x| x["id"] == json!(m)).and_then(|x| x["name"].as_str().map(str::to_string)).unwrap_or_else(|| super::models::pretty_model(m)));
        let transcript = claude::config_dir(cfg, harness).join("projects").join(claude::project_slug(cwd)).join(format!("{id}.jsonl"));
        let mut st = json!({ "session_id": id, "transcript_path": transcript.display().to_string() });
        if let Some(m) = model {
            st["model"] = json!({ "id": m, "display_name": name });
        }
        if let Some(e) = wanted.get("effort").and_then(Value::as_str).filter(|e| !e.is_empty()) {
            st["effort"] = json!({ "level": e });
        }
        let _ = write_atomic(&sf, st.to_string().as_bytes());
    }
}

/// The outside chat of a window: the marker, and whether its process is alive. None for a normal window. The process is alive
/// while /proc has it with the same start time; a Codex rollout with no process is alive while it was written in the last 30 s.
pub fn external_of(cfg: &Config, session: &str, harness: &str) -> Option<(Value, bool)> {
    let marker = read_json(&PathBuf::from(format!("{}.external", status_file(cfg, session, harness).display())));
    let id = marker.get("id").and_then(Value::as_str).filter(|s| !s.is_empty())?.to_string();
    let alive = match marker.get("pid").and_then(Value::as_u64).filter(|p| *p != 0) {
        Some(pid) => marker.get("procStart").and_then(Value::as_str).is_some_and(|s| proc_start(pid as u32).as_deref() == Some(s)),
        None => codex_resume_file(cfg, &id).and_then(|f| f.metadata().ok()?.modified().ok()?.elapsed().ok()).is_some_and(|e| e.as_millis() < RECENT_MS as u128),
    };
    Some((marker, alive))
}

/// Refuses a write to a window that follows a chat that still runs outside mtty.
pub fn refuse_outside(cfg: &Config, session: &str, harness: &str) -> Result<Option<Value>> {
    match external_of(cfg, session, harness) {
        Some((m, true)) => {
            let who = m.get("pid").and_then(Value::as_u64).filter(|p| *p != 0).map(|p| format!(" (process {p})")).unwrap_or_default();
            bail!("This chat runs outside mtty{who}. It stays read only until that process ends.")
        }
        Some((m, false)) => Ok(Some(m)),
        None => Ok(None),
    }
}

fn opts_from_wanted(w: &Value, resume: Option<&str>, cwd: &str, headless: bool, session_id: Option<String>) -> Opts {
    let s = |k: &str| w.get(k).and_then(Value::as_str).filter(|v| !v.is_empty()).map(str::to_string);
    Opts { mode: s("mode"), bypass: w.get("bypass").and_then(Value::as_bool).unwrap_or(false), shell: s("shell"), model: s("model"), effort: s("effort"), resume: resume.map(str::to_string), cwd: Some(cwd.into()), headless, session_id, replay: false }
}

/// Restarts the window with fresh status files (`spawn` with `replace`). A failed restart gives the old files back.
#[allow(clippy::too_many_arguments)]
async fn respawn_fresh(hub: &Arc<Hub>, session: &str, win: &str, cwd: &str, command: &str, restore: Option<&str>, session_id: Option<&str>, mode: Option<&str>, model: Option<&str>, effort: Option<&str>) -> Result<()> {
    let cfg = &hub.cfg;
    let sf = status_file(cfg, session, win);
    let moved: Vec<&str> = ["", ".headless", ".stream", ".in", ".err"].into_iter().filter(|x| PathBuf::from(format!("{}{x}", sf.display())).exists()).collect();
    for x in &moved {
        let _ = std::fs::rename(format!("{}{x}", sf.display()), format!("{}{x}.keep", sf.display()));
    }
    let undo = || {
        for x in &moved {
            let _ = std::fs::remove_file(format!("{}{x}", sf.display()));
            let _ = std::fs::rename(format!("{}{x}.keep", sf.display()), format!("{}{x}", sf.display()));
        }
    };
    let go = async {
        let status = fresh(cfg, session, win, restore, session_id, mode, model, effort)?;
        let c = hub.host().await?;
        c.request("spawn", json!({ "id": session, "replace": true, "name": win, "file": "/bin/sh", "args": ["-c", command], "cwd": cwd, "env": host_env(session, &status) })).await?;
        Ok::<(), anyhow::Error>(())
    };
    if let Err(e) = go.await {
        undo();
        return Err(e);
    }
    for x in &moved {
        let _ = std::fs::remove_file(format!("{}{x}.keep", sf.display()));
    }
    hub.host_sessions().await;
    Ok(())
}

/// Takes over a followed chat after the outside process ended: the window starts the agent on the chat, with the options of
/// the first open. [marker]: the `.external` marker from refuse_outside. The chat reader waits until the agent can take a message.
pub async fn take_over(hub: &Arc<Hub>, session: &str, harness: &str, marker: &Value) -> Result<()> {
    let cfg = &hub.cfg;
    let id = marker.get("id").and_then(Value::as_str).unwrap_or("").to_string();
    let cwd = marker.get("cwd").and_then(Value::as_str).unwrap_or("").to_string();
    let wanted = marker.get("wanted").cloned().unwrap_or(json!({}));
    let c = conf(cfg);
    let headless = wanted.get("headless").and_then(Value::as_bool).unwrap_or(false) && crate::harness::headless_capable(c, harness) && (!crate::harness::is_claude(c, harness) || claude::signed_in(cfg, harness));
    let session_id = headless.then(|| id.clone());
    let o = opts_from_wanted(&wanted, Some(&id), &cwd, headless, session_id.clone());
    let (cmd, used) = command_with_fallback(cfg, harness, &o)?;
    let command = with_shell(cfg, harness, &cmd, o.shell.as_deref());
    let _ = std::fs::remove_file(format!("{}.external", status_file(cfg, session, harness).display()));
    hub.agents.chat_ids.lock().unwrap().insert(session.to_string(), id.clone());
    let restore = crate::harness::is_pi(c, harness).then_some(id.as_str());
    respawn_fresh(hub, session, harness, &cwd, &command, restore, session_id.as_deref(), o.mode.as_deref(), used.0.as_deref(), used.1.as_deref()).await
}

// ---- the start

/// Starts a session for a `new` message. Each session runs one program in the PTY host.
pub async fn new_session_with(hub: &Arc<Hub>, a: NewArgs) -> Result<String> {
    let _g = hub.new_lock.lock().await;
    super::ensure_setup(hub);
    let cfg = &hub.cfg;
    let c = conf(cfg);
    let harness = a.harness.as_str();
    if crate::harness::command_of(c, harness).is_none() {
        bail!("unknown harness: {harness}");
    }
    let dir = a.cwd.as_deref().map(PathBuf::from).unwrap_or_else(|| home(cfg).clone());
    // A missing folder: the host would start the agent in HOME, and the chat reader looks in the project of the asked
    // folder, so the chat stays empty.
    if !dir.is_dir() {
        bail!("No such folder: {}", dir.display());
    }
    let dir_s = dir.display().to_string();
    // No leading "_": that marks a hidden window of mttyd.
    let base = base_name(a.name.as_deref(), &dir);
    let taken = |hub: &Arc<Hub>| {
        let hub = hub.clone();
        async move { hub.host_sessions().await.iter().filter_map(|x| x["id"].as_str().map(str::to_string)).collect::<Vec<String>>() }
    };
    // A second session in one folder gets a number, so a new shell does not land in the window of the chat.
    let pick = |taken: &[String]| {
        let mut id = base.clone();
        let mut n = 2;
        while taken.contains(&id) {
            id = format!("{base}-{n}");
            n += 1;
        }
        id
    };
    let mut headless = a.headless;
    if super::table::part_of(crate::harness::kind_of(c, harness), "terminal", None).is_ok_and(|v| v.is_unsupported()) {
        headless = true; // DeepSeek Harness has no terminal interface
    }
    if headless && !crate::harness::headless_capable(c, harness) {
        bail!("{}", crate::harness::headless_note());
    }
    let resume = a.resume.clone();
    // Linked accounts share one transcript folder, so History names the first account for every chat. A resume of a chat
    // that runs already gives its session: two Claude Code processes on one transcript break it.
    if let Some(r) = &resume {
        if let Some(open) = chat_open_in(hub, r).await {
            return Ok(open);
        }
    }
    // A chat that runs outside mtty gets a window that follows it read only: a second process on it would break it. A send
    // takes it over after the other process ended (take_over).
    let outside = match &resume {
        Some(r) => outside_of(hub, harness, &dir_s, r).await,
        None => None,
    };
    let mut wanted = json!({ "headless": headless, "mode": a.mode, "bypass": a.bypass, "shell": a.shell, "model": a.model, "effort": a.effort });
    if outside.is_some() {
        headless = false;
    }
    // `claude -p` cannot sign in: an account with no login starts in the terminal, where Claude Code shows its own sign-in.
    if headless && crate::harness::is_claude(c, harness) && !claude::signed_in(cfg, harness) {
        headless = false;
    }
    // A headless chat names its session id at the start: the transcript file and a later switch to the terminal need it.
    let session_id = headless.then(|| resume.clone().unwrap_or_else(uuid));
    // A module or a tool installed since the last start shows in the notes of the new session (Claude Code writes its own).
    if !crate::harness::is_claude(c, harness) {
        super::write_agent_notes(cfg, &hub.agents);
    }
    // A resume keeps the model and the effort of the chat. An explicit model or effort of the app wins.
    let (mut model, mut effort) = (a.model.clone(), a.effort.clone());
    let kept = resume.is_some() && model.is_none() && effort.is_none();
    if kept {
        (model, effort) = resume_settings(cfg, harness, &dir_s, resume.as_deref().unwrap());
    }
    let opts = Opts { mode: a.mode.clone(), bypass: a.bypass, shell: a.shell.clone(), model: model.clone(), effort: effort.clone(), resume: resume.clone(), cwd: Some(dir_s.clone()), headless, session_id: session_id.clone(), replay: false };
    let command = if let Some(login) = &a.login {
        format!("{login}; echo; {}", crate::harness::user_shell(a.shell.as_deref(), false, true, &cfg.dir.join("shell")))
    } else if let Some(o) = &outside {
        watch_command(o)
    } else if kept {
        let (cmd, used) = command_with_fallback(cfg, harness, &opts)?;
        (model, effort) = used;
        with_shell(cfg, harness, &cmd, a.shell.as_deref())
    } else {
        with_shell(cfg, harness, &commands::command(cfg, harness, &opts)?, a.shell.as_deref())
    };
    let restore = if crate::harness::is_pi(c, harness) { resume.clone() } else { None };
    // One program for each host session: a resumed chat gets its own session, not a window in the session of its project.
    let id = pick(&taken(hub).await);
    if let Some(r) = &resume {
        hub.agents.chat_ids.lock().unwrap().insert(id.clone(), r.clone());
    } else {
        hub.agents.chat_ids.lock().unwrap().remove(&id);
    }
    let status = if harness == "shell" { fresh_status(cfg, &id, harness, None)? } else { fresh(cfg, &id, harness, restore.as_deref(), session_id.as_deref(), a.mode.as_deref(), model.as_deref(), effort.as_deref())? };
    let host = hub.host().await?;
    host.request("spawn", json!({ "id": id, "name": harness, "file": "/bin/sh", "args": ["-c", command], "cwd": dir_s, "env": host_env(&id, &status), "cols": 80, "rows": 24 })).await?;
    hub.host_sessions().await;
    if let (Some(o), Some(r)) = (&outside, &resume) {
        wanted["model"] = json!(a.model.clone().or(model));
        wanted["effort"] = json!(a.effort.clone().or(effort));
        mark_external(cfg, &id, harness, &dir_s, r, o, &wanted);
    }
    Ok(id)
}

/// The session that has the chat [id] open: a resume of it opens that session (two processes on one conversation break it).
async fn chat_open_in(hub: &Arc<Hub>, id: &str) -> Option<String> {
    let rows = hub.sessions().await;
    if let Some(n) = rows.iter().find(|x| x["chat"] == json!(id)).and_then(|x| x["name"].as_str()) {
        return Some(n.to_string());
    }
    let ids = hub.agents.chat_ids.lock().unwrap();
    rows.iter().filter_map(|x| x["name"].as_str()).find(|n| ids.get(*n).is_some_and(|c| c == id)).map(str::to_string)
}

/// `window`: a host session runs one program, so the window of a session is the one it has.
pub async fn select_window(hub: &Arc<Hub>, session: &str, harness: &str) -> Result<()> {
    let list = hub.host_sessions().await;
    let Some(x) = list.iter().find(|x| x["id"] == json!(session)) else { bail!("can't find session: {session}") };
    if x["name"].as_str().unwrap_or("shell") == harness {
        return Ok(());
    }
    bail!("This session runs one program. Start a new session for {harness}.")
}

// ---- the open sessions

fn open_file(cfg: &Config) -> PathBuf {
    conf(cfg).join("open-sessions.json")
}

/// Saves the open sessions: the next start of mttyd after the end of the whole app opens them again. Only after the start
/// has opened the saved ones: an empty first list must not clear the file. It writes on a change, or each minute.
pub fn save_open_sessions(hub: &Arc<Hub>, all: &[Value]) {
    let mut st = hub.agents.open.lock().unwrap();
    let mut sig: Vec<String> = all.iter().map(|s| format!("{}:{}:{}:{}", s["name"].as_str().unwrap_or(""), s["window"].as_str().unwrap_or(""), s["chat"].as_str().unwrap_or(""), s["headless"].as_bool().unwrap_or(false))).collect();
    sig.sort();
    let sig = sig.join(",");
    if !st.ready || (sig == st.sig && st.at.elapsed().as_secs() < 60) {
        return;
    }
    st.sig = sig;
    st.at = std::time::Instant::now();
    drop(st);
    let entries: Vec<Value> = all
        .iter()
        .filter(|s| s["external"].is_null()) // a chat of another process is not ours to start
        .map(|s| {
            // The conversation id: the chat-only process names it; a terminal window has the chat that it resumed.
            let id = s["chat"].as_str().map(str::to_string).or_else(|| hub.agents.chat_ids.lock().unwrap().get(s["name"].as_str().unwrap_or("")).cloned());
            opensessions::entry_of(s, id.as_deref(), Map::new())
        })
        .collect();
    if let Err(e) = opensessions::save_open(&open_file(&hub.cfg), &entries) {
        eprintln!("open sessions save: {e}");
    }
}

/// A closed session leaves the file at once.
pub fn forget_open(hub: &Arc<Hub>, name: &str) {
    let f = open_file(&hub.cfg);
    let saved = opensessions::read_open(&f);
    if !saved.iter().any(|e| e["name"] == json!(name)) {
        return;
    }
    hub.agents.open.lock().unwrap().sig.clear();
    let rest: Vec<Value> = saved.into_iter().filter(|e| e["name"] != json!(name)).collect();
    if let Err(e) = opensessions::save_open(&f, &rest) {
        eprintln!("open sessions save: {e}");
    }
}

/// Opens the saved sessions again after the whole app ended (restoreOpenSessions).
pub async fn restore_open_sessions(hub: &Arc<Hub>) {
    let running = hub.sessions().await;
    for e in opensessions::to_restore(opensessions::read_open(&open_file(&hub.cfg)), &running) {
        let name = e["name"].as_str().unwrap_or("").to_string();
        let harness = e["harness"].as_str().unwrap_or("").to_string();
        // A harness that was removed since: the entry goes, with no error.
        if crate::harness::command_of(conf(&hub.cfg), &harness).is_none() {
            forget_open(hub, &name);
            continue;
        }
        let s = |k: &str| e.get(k).and_then(Value::as_str).filter(|v| !v.is_empty()).map(str::to_string);
        let args = NewArgs {
            name: Some(name.clone()), cwd: s("cwd"), harness, headless: e["headless"] == json!(true), resume: s("resume"), bypass: e["mode"] == json!("bypassPermissions"), mode: s("mode"), model: s("model"), effort: s("effort"), ..Default::default()
        };
        if let Err(err) = new_session_with(hub, args).await {
            eprintln!("reopen {name}: {err}");
        }
    }
    hub.agents.open.lock().unwrap().ready = true;
}

pub fn notes_facts(cfg: &Config) -> notes::Facts {
    notes::note_facts(home(cfg), conf(cfg))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cfg(name: &str) -> Config {
        let home = std::env::temp_dir().join(format!("mtty-sess-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        let conf = home.join(".config/mtty");
        std::fs::create_dir_all(&conf).unwrap();
        Config { status: home.join(".cache/mtty/status"), ptyhost_sock: conf.join("p"), home, conf, port: 1, dir: PathBuf::from("/x"), token: "t".into() }
    }

    #[test]
    fn names_are_word_characters_without_a_leading_underscore() {
        assert_eq!(base_name(Some("my app"), Path::new("/x")), "my-app");
        assert_eq!(base_name(Some("__hidden"), Path::new("/x")), "hidden");
        assert_eq!(base_name(None, Path::new("/a/proj")), "proj");
        assert_eq!(base_name(None, Path::new("/")), "home");
        assert_eq!(base_name(Some("___"), Path::new("/x")), "home");
    }

    #[test]
    fn a_message_becomes_the_arguments_with_claude_as_the_default() {
        let a = NewArgs::from_message(&json!({ "name": "t", "headless": true, "resume": "r", "bypass": false, "text": "hi" }));
        assert_eq!(a.harness, "claude");
        assert!(a.headless && !a.bypass);
        assert_eq!(a.resume.as_deref(), Some("r"));
    }

    #[test]
    fn uuids_look_like_uuids() {
        let u = uuid();
        assert_eq!(u.len(), 36);
        assert_eq!(&u[14..15], "4");
        assert_ne!(u, uuid());
    }

    #[test]
    fn a_fresh_status_is_empty_and_keeps_old_pi_sessions() {
        let c = cfg("fresh");
        let f = fresh_status(&c, "s1", "pi", None).unwrap();
        assert_eq!(std::fs::read_to_string(&f).unwrap(), "{}");
        let pi = PathBuf::from(format!("{}.pi", f.display()));
        std::fs::create_dir_all(&pi).unwrap();
        std::fs::write(pi.join("a.jsonl"), "x").unwrap();
        std::fs::write(format!("{}.stream", f.display()), "old").unwrap();
        fresh_status(&c, "s1", "pi", None).unwrap();
        assert!(!pi.exists());
        assert!(!PathBuf::from(format!("{}.stream", f.display())).exists());
        assert!(pi_history(&c, "pi").join("a.jsonl").exists(), "kept for History");
        fresh_status(&c, "s2", "pi", Some("a.jsonl")).unwrap();
        assert!(c.status.join("s2.pi.json.pi/a.jsonl").exists(), "restored into the new window");
        assert_eq!(fresh_status(&c, "s3", "pi", Some("../x")).unwrap_err().to_string(), "bad session file");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn the_last_model_and_effort_come_from_the_store() {
        let c = cfg("last");
        let f = c.home.join("t.jsonl");
        std::fs::write(&f, "{\"type\":\"assistant\",\"message\":{\"model\":\"old\"}}\n{\"type\":\"api-request\",\"params\":{\"output_config\":{\"effort\":\"high\"}}}\n{\"type\":\"assistant\",\"message\":{\"model\":\"claude-x\"}}\n{\"type\":\"assistant\",\"message\":{\"model\":\"<synthetic>\"}}\n").unwrap();
        assert_eq!(claude_last(&f), (Some("claude-x".into()), Some("high".into())));
        std::fs::write(&f, "{\"type\":\"turn_context\",\"payload\":{\"model\":\"gpt\",\"collaboration_mode\":{\"settings\":{\"reasoning_effort\":\"low\"}}}}\n").unwrap();
        assert_eq!(codex_last(&f), (Some("gpt".into()), Some("low".into())));
        std::fs::write(&f, "{\"type\":\"thinking_level_change\",\"thinkingLevel\":\"high\"}\n{\"type\":\"model_change\",\"provider\":\"p\",\"modelId\":\"m\"}\n").unwrap();
        assert_eq!(pi_last(&f), (Some("p/m".into()), Some("high".into())));
        std::fs::write(&f, "{\"type\":\"mtty-meta\",\"model\":\"g\",\"effort\":\"low\"}\n").unwrap();
        assert_eq!(agy_last(&f), (Some("g".into()), Some("low".into())));
        assert_eq!(claude_last(&c.home.join("none")), (None, None));
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn a_command_that_refuses_the_model_starts_without_it() {
        let c = cfg("fallback");
        let o = Opts { model: Some("not a model".into()), effort: Some("high".into()), headless: false, cwd: Some("/tmp".into()), ..Default::default() };
        let (cmd, used) = command_with_fallback(&c, "pi", &o).unwrap();
        assert!(cmd.contains("omp.sh") && !cmd.contains("--model"), "{cmd}");
        assert_eq!(used, (None, Some("high".into())));
        let bad = Opts { resume: Some("x; rm".into()), cwd: Some("/tmp".into()), ..Default::default() };
        assert_eq!(command_with_fallback(&c, "claude", &bad).unwrap_err().to_string(), "bad session id");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn an_outside_chat_is_marked_and_a_dead_process_ends_the_mark() {
        let c = cfg("outside");
        let o = Outside { pid: Some(999_999_999), since: 5 };
        mark_external(&c, "s", "codex", "/x", "abc", &o, &json!({ "headless": true }));
        let (m, alive) = external_of(&c, "s", "codex").unwrap();
        assert_eq!(m["id"], json!("abc"));
        assert!(!alive);
        assert!(refuse_outside(&c, "s", "codex").unwrap().is_some());
        assert!(external_of(&c, "none", "codex").is_none());
        let me = Outside { pid: Some(std::process::id()), since: 5 };
        mark_external(&c, "t", "codex", "/x", "abc", &me, &json!({}));
        assert!(refuse_outside(&c, "t", "codex").unwrap_err().to_string().contains("runs outside mtty (process"));
        assert!(watch_command(&me).contains("process"));
        assert!(watch_command(&Outside { pid: None, since: 1 }).contains("another program"));
        let _ = std::fs::remove_dir_all(&c.home);
    }
}
