//! New sessions (newSessionNow of server.js): the window of an agent in the PTY host, a resume of a saved chat, a window that
//! follows a chat that runs outside mtty, the status files of a window, and the open sessions that survive a restart.

use crate::util::LockExt;
use super::claude::{self, Opts};
use super::{commands, conf, home, notes, opensessions};
use crate::util::{read_json, write_atomic};
use crate::{Config, Hub};
use crate::history::env::{Env, pi_files};
use anyhow::{Result, bail};
use regex::Regex;
use serde_json::{Map, Value, json};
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
    /// The agent may change only its project, not the other folders of the user ([guard_folders]).
    pub guard: bool,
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
            guard: truthy("guard"),
        }
    }
}

static NAME_BAD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[^0-9A-Za-z_-]").unwrap());

/// A session name: no leading "_" (a hidden window of mttyd), only word characters and "-".
fn base_name(name: Option<&str>, dir: &Path) -> String {
    let raw = name.map(str::to_string).or_else(|| dir.file_name().map(|f| f.to_string_lossy().into_owned())).unwrap_or_default();
    let raw = if raw.is_empty() { "home".to_string() } else { raw };
    let s = NAME_BAD.replace_all(&raw, "-").trim_start_matches('_').to_string();
    // The host takes 80 characters: this leaves room for the number of a second session.
    let s: String = s.chars().take(72).collect();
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

/// The folders that a guarded agent may change, for FR_GUARD of fastroot: the git top folder of `cwd` (else `cwd`), and the .git
/// folder outside it that a worktree writes to. The home as a whole is no project: a chat there may change none of its folders.
/// fastroot compares real paths, so no links are in them. It stops accidents; it is no security boundary.
fn guard_folders(home: &Path, cwd: &Path) -> Result<String> {
    let real = |p: &Path| std::fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
    let (home, cwd) = (real(home), real(cwd));
    let project = |d: &Path| !home.starts_with(d);
    let top = cwd.ancestors().find(|d| d.join(".git").exists()).filter(|d| project(d)).unwrap_or(&cwd);
    let mut dirs: Vec<PathBuf> = vec![if project(top) { top.to_path_buf() } else { "/tmp".into() }]; // free anyway: the list must not be empty
    // A worktree: .git is a file that names its folder in the main .git, and "commondir" there leads to the main one.
    if let Some(git) = std::fs::read_to_string(top.join(".git")).ok().filter(|_| project(top)).and_then(|t| Some(top.join(t.strip_prefix("gitdir:")?.trim()))) {
        let common = std::fs::read_to_string(git.join("commondir")).map(|c| git.join(c.trim())).unwrap_or(git);
        let common = real(&common);
        if project(&common) && !common.starts_with(top) {
            dirs.push(common);
        }
    }
    let dirs: Vec<String> = dirs.iter().map(|d| d.display().to_string()).collect();
    if let Some(d) = dirs.iter().find(|d| d.contains(':')) {
        bail!("A folder with a colon in its name cannot be guarded: {d}");
    }
    Ok(dirs.join(":"))
}

/// The command of an agent with its guard. Only the agent gets it: the shell of the user after it has none.
fn guarded(cmd: String, guard: Option<&str>) -> String {
    match guard {
        Some(g) => format!("export FR_GUARD={}; {cmd}; unset FR_GUARD", crate::util::sh_quote(g)),
        None => cmd,
    }
}

/// Keeps the guard of a window in its status files (`delegates::guard_of` reads it): a restore, an account switch and a delegate use it.
fn keep_guard(status: &Path, guard: Option<&str>) -> Result<()> {
    if let Some(g) = guard {
        write_atomic(&PathBuf::from(format!("{}.guard", status.display())), g.as_bytes())?;
    }
    Ok(())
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

static RESTORE_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_.-]+\.jsonl$").unwrap());

/// A new window starts with an empty status file: no old transcript, and the reader waits for the new one. pi sessions that a
/// new window would delete are kept first, so History can resume them. [restore]: the name of a pi session file; its newest copy
/// goes into the session folder of the new window. The chat reader drops the run of an older window by the identity of its marker file (`Inner::run_for`).
pub fn fresh_status(cfg: &Config, session: &str, harness: &str, restore: Option<&str>) -> Result<PathBuf> {
    std::fs::create_dir_all(&cfg.status)?;
    let f = cfg.status.join(format!("{session}.{harness}.json"));
    std::fs::write(&f, "{}")?;
    let pi = PathBuf::from(format!("{}.pi", f.display()));
    let env = Env::of_cfg(cfg);
    let files = pi_files(&pi);
    if !files.is_empty() {
        let keep = env.pi_history(harness);
        std::fs::create_dir_all(&keep)?;
        for file in files {
            if let Some(n) = file.file_name() {
                // The folder goes after this: an error here must stop, or the only copy of the session is lost.
                let to = keep.join(n);
                let at = |p: &Path| p.metadata().and_then(|m| m.modified()).ok();
                if to.is_file() && at(&to) > at(&file) {
                    continue; // the chat went on in another window
                }
                if std::fs::rename(&file, &to).is_err() {
                    std::fs::copy(&file, &to)?;
                }
            }
        }
    }
    let _ = std::fs::remove_dir_all(&pi);
    if let Some(r) = restore {
        if !RESTORE_OK.is_match(r) {
            bail!("bad session file");
        }
        let Some(from) = env.pi_file(harness, r) else { bail!("The file of this chat is gone: {r}") };
        std::fs::create_dir_all(&pi)?;
        std::fs::copy(from, pi.join(r))?;
    }
    for x in ["headless", "stream", "in", "err", "external", "cmds", "run", "events", "pid", "shelltype", "guard"] {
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

/// Keeps the shell that the user picked for this window: the list of open sessions opens it again with the same one.
fn keep_shell(status: &Path, shell: Option<&str>) {
    if let Some(shell) = shell {
        if let Err(e) = write_atomic(&PathBuf::from(format!("{}.shelltype", status.display())), shell.as_bytes()) {
            eprintln!("mttyd: keep the shell type: {e}");
        }
    }
}

fn kept_shell(status: &Path) -> Option<String> {
    std::fs::read_to_string(format!("{}.shelltype", status.display())).ok()
}

// ---- the model and the effort of a saved chat

type Last = (Option<String>, Option<String>);

static ID_FILE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_.-]+\.jsonl$").unwrap());

/// The rollout file of a Codex chat, found by the chat id in its name (the history module finds it).
pub fn codex_resume_file(cfg: &Config, id: &str) -> Option<PathBuf> {
    if id.contains('/') {
        return None;
    }
    crate::history::env::codex_resume_file(home(cfg), id)
}

/// The model and the effort that the chat [id] used last, from the store of its agent (the history module reads it, also
/// OpenCode's SQLite database). Hermes keeps its own on a resume (`hermes chat -r` refuses -m); an agent with no store that
/// mttyd reads gives none.
fn resume_settings(hub: &Hub, harness: &str, cwd: &str, id: &str) -> Last {
    // The id becomes a file name in the transcript folder of Claude Code: no path in it.
    if crate::harness::is_claude(conf(&hub.cfg), harness) && !(ID_FILE.is_match(id) || !id.contains('/')) {
        return (None, None);
    }
    let v = crate::history::resume_settings(hub, harness, cwd, id);
    let s = |k: &str| v[k].as_str().map(str::to_string);
    (s("model"), s("effort"))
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

/// A chat that runs outside mtty: the process (none for a Codex rollout with no process to name) and when it began. The
/// history module finds it (`history::outside_of`).
pub use crate::history::external::Outside;
use crate::history::{RECENT_MS, outside_of};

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
    let marker = json!({ "pid": outside.pid, "since": outside.since, "procStart": outside.pid.and_then(|p| proc_start(p as u32)), "id": id, "harness": harness, "cwd": cwd, "wanted": wanted });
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
async fn respawn_fresh(hub: &Arc<Hub>, session: &str, win: &str, cwd: &str, command: &str, restore: Option<&str>, session_id: Option<&str>, mode: Option<&str>, model: Option<&str>, effort: Option<&str>, guard: Option<&str>) -> Result<()> {
    let cfg = &hub.cfg;
    let sf = status_file(cfg, session, win);
    let moved: Vec<&str> = ["", ".headless", ".stream", ".in", ".err", ".guard"].into_iter().filter(|x| PathBuf::from(format!("{}{x}", sf.display())).exists()).collect();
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
        keep_guard(&status, guard)?;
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
    let guard = if wanted["guard"] == json!(true) { Some(guard_folders(home(cfg), Path::new(&cwd))?) } else { None };
    let command = with_shell(cfg, harness, &guarded(cmd, guard.as_deref()), o.shell.as_deref());
    // The marker moves aside, not away: a failed restart leaves the window that still follows the chat, with its marker.
    let ext = format!("{}.external", status_file(cfg, session, harness).display());
    let kept = format!("{ext}.keep");
    let moved = std::fs::rename(&ext, &kept).is_ok();
    let old_id = hub.agents.chat_ids.lock_ok().insert(session.to_string(), id.clone());
    let restore = crate::harness::is_pi(c, harness).then_some(id.as_str());
    let r = respawn_fresh(hub, session, harness, &cwd, &command, restore, session_id.as_deref(), o.mode.as_deref(), used.0.as_deref(), used.1.as_deref(), guard.as_deref()).await;
    if r.is_err() {
        if moved {
            let _ = std::fs::rename(&kept, &ext);
        }
        let mut ids = hub.agents.chat_ids.lock_ok();
        match old_id {
            Some(o) => ids.insert(session.to_string(), o),
            None => ids.remove(session),
        };
    } else {
        let _ = std::fs::remove_file(&kept);
    }
    r
}

// ---- the account of a chat

/// What the chat knows of the run of a chat-only Claude Code window that switches its account.
pub struct Switch {
    /// The conversation id the process named, else the one the window started with.
    pub id: Option<String>,
    pub model: Option<String>,
    pub effort: Option<String>,
    /// The permission mode as the app names it ("manual", "plan" ...).
    pub mode: Option<String>,
}

static SWITCH_MODEL_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_./:-]{1,100}$").unwrap());
static RESUME_FAILED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"Failed to resume session[^\n]*").unwrap());

/// Copies a folder with its files (the subagent chats and big tool results of a Claude Code chat).
fn copy_tree(from: &Path, to: &Path) -> std::io::Result<()> {
    std::fs::create_dir_all(to)?;
    for e in std::fs::read_dir(from)?.flatten() {
        let (src, dst) = (e.path(), to.join(e.file_name()));
        if e.file_type()?.is_dir() {
            copy_tree(&src, &dst)?;
        } else {
            std::fs::copy(&src, &dst)?;
        }
    }
    Ok(())
}

/// Removes the status files of window `win` of `session` (`<session>.<win>.json` and its side files).
fn drop_status(cfg: &Config, session: &str, win: &str) {
    let pre = format!("{session}.{win}.json");
    for x in crate::util::safe_list(&cfg.status) {
        if x.starts_with(&pre) {
            let p = cfg.status.join(&x);
            let _ = if p.is_dir() { std::fs::remove_dir_all(&p) } else { std::fs::remove_file(&p) };
        }
    }
}

/// The same chat on another Claude Code account (the limit card offers it). The window restarts with `--resume <chat id>`
/// under the other config folder and gets the name of that account; chat only, mode, model and effort stay. A chat folder
/// that the two accounts do not share gets a copy of the transcript first. `win` is the window now, `to` the account.
pub async fn switch_account(hub: &Arc<Hub>, session: &str, win: &str, to: &str, cwd: &str, st: Switch) -> Result<()> {
    let cfg = &hub.cfg;
    let slug = claude::project_slug(cwd);
    let (from_dir, dest) = (claude::config_dir(cfg, win).join("projects").join(&slug), claude::config_dir(cfg, to).join("projects").join(&slug));
    let mut id = st.id.clone();
    // A chat with no saved message yet starts fresh under the other account: nothing to copy, nothing to resume.
    if !id.as_deref().is_some_and(|i| from_dir.join(format!("{i}.jsonl")).exists()) {
        id = None;
    }
    let real = |p: &Path| std::fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
    if let Some(i) = &id {
        if real(&from_dir) != real(&dest) {
            std::fs::create_dir_all(&dest)?;
            std::fs::copy(from_dir.join(format!("{i}.jsonl")), dest.join(format!("{i}.jsonl")))?;
            if from_dir.join(i).is_dir() {
                copy_tree(&from_dir.join(i), &dest.join(i))?;
            }
        }
    }
    claude::onboard(cfg, to, cwd);
    let model = st.model.clone().filter(|m| SWITCH_MODEL_OK.is_match(m));
    let effort = st.effort.clone().filter(|e| claude::EFFORTS.contains(&e.as_str()));
    // `claude -p` cannot sign in: a chat only window goes to the terminal of an account with no login.
    let headless = claude::signed_in(cfg, to);
    // A fresh chat gets its own id, as a new chat-only window does.
    let session_id = headless.then(|| id.clone().unwrap_or_else(uuid));
    let opts = Opts { mode: st.mode.clone(), bypass: st.mode.as_deref() == Some("bypassPermissions"), shell: None, model: model.clone(), effort: effort.clone(), resume: id, cwd: Some(cwd.into()), headless, session_id: session_id.clone(), replay: false };
    let guard = crate::delegates::guard_of(cfg, session, win);
    let command = with_shell(cfg, to, &guarded(commands::command(cfg, to, &opts)?, guard.as_deref()), None);
    let status = fresh(cfg, session, to, None, session_id.as_deref(), st.mode.as_deref(), model.as_deref(), effort.as_deref())?;
    let go = async {
        keep_guard(&status, guard.as_deref())?;
        hub.host().await?.request("spawn", json!({ "id": session, "replace": true, "name": to, "file": "/bin/sh", "args": ["-c", command], "cwd": cwd, "env": host_env(session, &status) })).await?;
        Ok::<(), anyhow::Error>(())
    };
    if let Err(e) = go.await {
        // The old window still runs: keep its files, drop the files of the new one.
        drop_status(cfg, session, to);
        return Err(e);
    }
    drop_status(cfg, session, win);
    hub.host_sessions().await;
    // Claude Code can refuse the chat ("Failed to resume session"): the window then falls back to the shell. Say so, not nothing.
    // An account with no login runs in the terminal, where Claude Code shows its own sign-in.
    if !headless {
        return Ok(());
    }
    let err = PathBuf::from(format!("{}.err", status_file(cfg, session, to).display()));
    // Ready: claude -p wrote its first stream-json line (the init event). A refused resume writes to .err and no stream.
    let stream = PathBuf::from(format!("{}.stream", status_file(cfg, session, to).display()));
    for _ in 0..80 {
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
        if std::fs::metadata(&stream).is_ok_and(|m| m.len() > 0) {
            break;
        }
        let out = std::fs::read_to_string(&err).unwrap_or_default();
        if let Some(m) = RESUME_FAILED.find(&out) {
            eprintln!("mttyd: account switch: {}", m.as_str());
            bail!("Claude Code could not open this chat on the other account: {}", m.as_str());
        }
    }
    Ok(())
}

// ---- the start

/// Starts a session for a `new` message. Each session runs one program in the PTY host. The chat reader sees the name as a
/// new chat.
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
    // A resume keeps the permission mode of the chat, when the app names none.
    let mode = a.mode.clone().or_else(|| resume.as_deref().filter(|_| headless).and_then(|id| kept_mode(hub, id)));
    let bypass = a.bypass || (a.mode.is_none() && mode.as_deref() == Some("bypassPermissions"));
    let mut wanted = json!({ "headless": headless, "mode": mode, "bypass": bypass, "shell": a.shell, "model": a.model, "effort": a.effort, "guard": a.guard });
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
        (model, effort) = resume_settings(hub, harness, &dir_s, resume.as_deref().unwrap());
    } else if harness == "hermes" && model.is_none() {
        model = crate::history::hermes_model(hub);
    }
    let opts = Opts { mode: mode.clone(), bypass, shell: a.shell.clone(), model: model.clone(), effort: effort.clone(), resume: resume.clone(), cwd: Some(dir_s.clone()), headless, session_id: session_id.clone(), replay: false };
    // Not for a shell of the user or a sign-in.
    let guard = if a.guard && harness != "shell" && a.login.is_none() { Some(guard_folders(home(cfg), &dir)?) } else { None };
    let command = if let Some(login) = &a.login {
        format!("{login}; echo; {}", crate::harness::user_shell(a.shell.as_deref(), false, true, &cfg.dir.join("shell")))
    } else if let Some(o) = &outside {
        watch_command(o)
    } else if kept {
        let (cmd, used) = command_with_fallback(cfg, harness, &opts)?;
        (model, effort) = used;
        with_shell(cfg, harness, &guarded(cmd, guard.as_deref()), a.shell.as_deref())
    } else {
        with_shell(cfg, harness, &guarded(commands::command(cfg, harness, &opts)?, guard.as_deref()), a.shell.as_deref())
    };
    let restore = if crate::harness::is_pi(c, harness) { resume.clone() } else { None };
    // One program for each host session: a resumed chat gets its own session, not a window in the session of its project.
    let id = pick(&taken(hub).await);
    if let Some(r) = &resume {
        hub.agents.chat_ids.lock_ok().insert(id.clone(), r.clone());
    } else {
        hub.agents.chat_ids.lock_ok().remove(&id);
    }
    let status = if harness == "shell" { fresh_status(cfg, &id, harness, None)? } else { fresh(cfg, &id, harness, restore.as_deref(), session_id.as_deref(), mode.as_deref(), model.as_deref(), effort.as_deref())? };
    keep_shell(&status, a.shell.as_deref());
    keep_guard(&status, guard.as_deref())?;
    // The marker goes in before the spawn: the readers never see the window of an outside chat as a normal one.
    if let (Some(o), Some(r)) = (&outside, &resume) {
        wanted["model"] = json!(a.model.clone().or(model));
        wanted["effort"] = json!(a.effort.clone().or(effort));
        mark_external(cfg, &id, harness, &dir_s, r, o, &wanted);
    }
    let spawned = async {
        hub.host().await?.request("spawn", json!({ "id": id, "name": harness, "file": "/bin/sh", "args": ["-c", command], "cwd": dir_s, "env": host_env(&id, &status), "cols": 80, "rows": 24 })).await?;
        Ok::<(), anyhow::Error>(())
    };
    if let Err(e) = spawned.await {
        let _ = std::fs::remove_file(format!("{}.external", status.display()));
        return Err(e);
    }
    hub.host_sessions().await;
    Ok(id)
}

/// The session that has the chat [id] open: a resume of it opens that session (two processes on one conversation break it).
async fn chat_open_in(hub: &Arc<Hub>, id: &str) -> Option<String> {
    let rows = hub.sessions().await;
    if let Some(n) = rows.iter().find(|x| x["chat"] == json!(id)).and_then(|x| x["name"].as_str()) {
        return Some(n.to_string());
    }
    let ids = hub.agents.chat_ids.lock_ok();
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

// ---- the permission mode of each chat

const MODES_KEPT: usize = 300;

fn modes_file(cfg: &Config) -> PathBuf {
    conf(cfg).join("chat-modes.json")
}

fn read_modes(cfg: &Config) -> Vec<(String, String)> {
    std::fs::read(modes_file(cfg)).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

fn kept_mode(hub: &Hub, id: &str) -> Option<String> {
    let mut g = hub.agents.modes.lock_ok();
    g.get_or_insert_with(|| read_modes(&hub.cfg)).iter().find(|(i, _)| i == id).map(|(_, m)| m.clone())
}

/// Remembers the permission mode of the chat `id`: a sleeping chat wakes with it.
pub fn keep_mode(hub: &Hub, id: &str, mode: &str) {
    let mut g = hub.agents.modes.lock_ok();
    let all = g.get_or_insert_with(|| read_modes(&hub.cfg));
    if all.iter().any(|(i, m)| i == id && m == mode) {
        return;
    }
    all.retain(|(i, _)| i != id);
    all.push((id.into(), mode.into()));
    let extra = all.len().saturating_sub(MODES_KEPT);
    all.drain(..extra);
    if let Err(e) = write_atomic(&modes_file(&hub.cfg), json!(all).to_string().as_bytes()) {
        eprintln!("chat modes save: {e}");
    }
}

// ---- the open sessions

fn open_file(cfg: &Config) -> PathBuf {
    conf(cfg).join("open-sessions.json")
}

/// Saves the open sessions: the next start of mttyd after the end of the whole app opens them again. Only after the start
/// has opened the saved ones: an empty first list must not clear the file. Writes only when the serialized entries change.
/// Skips saving if `forget_open` ran while `all` was being fetched (stale snapshot).
pub fn save_open_sessions(hub: &Arc<Hub>, all: &[Value], epoch: u64) {
    for s in all.iter().filter(|s| s["headless"] == json!(true)) {
        if let (Some(id), Some(mode)) = (s["chat"].as_str(), s["mode"].as_str().filter(|m| !m.is_empty())) {
            keep_mode(hub, id, mode);
        }
    }
    let mut st = hub.agents.open.lock_ok();
    if st.epoch != epoch {
        return;
    }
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
            let id = s["chat"].as_str().map(str::to_string).or_else(|| hub.agents.chat_ids.lock_ok().get(s["name"].as_str().unwrap_or("")).cloned());
            let mut extra = Map::new();
            let status = hub.cfg.status.join(format!("{}.{}.json", s["name"].as_str().unwrap_or(""), s["window"].as_str().unwrap_or("")));
            if let Some(shell) = kept_shell(&status) {
                extra.insert("shell".into(), json!(shell));
            }
            if crate::delegates::guard_of(&hub.cfg, s["name"].as_str().unwrap_or(""), s["window"].as_str().unwrap_or("")).is_some() {
                extra.insert("guard".into(), json!(true));
            }
            opensessions::entry_of(s, id.as_deref(), extra)
        })
        .collect();
    let entries_json = Value::Array(entries.clone()).to_string();
    let mut st = hub.agents.open.lock_ok();
    if st.epoch != epoch || st.last_entries == entries_json {
        return;
    }
    match opensessions::save_open(&open_file(&hub.cfg), &entries, false) {
        Ok(()) => st.last_entries = entries_json,
        Err(e) => eprintln!("open sessions save: {e}"),
    }
}

/// A closed session leaves the file at once.
pub fn forget_open(hub: &Arc<Hub>, name: &str) {
    let mut st = hub.agents.open.lock_ok();
    st.epoch = st.epoch.wrapping_add(1);
    let f = open_file(&hub.cfg);
    let saved = opensessions::read_open(&f);
    if !saved.iter().any(|e| e["name"] == json!(name)) {
        return;
    }
    st.sig.clear();
    st.last_entries.clear();
    let rest: Vec<Value> = saved.into_iter().filter(|e| e["name"] != json!(name)).collect();
    if let Err(e) = opensessions::save_open(&f, &rest, opensessions::is_restoring(&f)) {
        eprintln!("open sessions save: {e}");
    }
}

/// Opens the saved sessions again after the whole app ended (restoreOpenSessions). `host_died`: only the PTY host ended.
pub async fn restore_open_sessions(hub: &Arc<Hub>, host_died: bool) {
    let running = hub.sessions().await;
    let f = open_file(&hub.cfg);
    let saved = opensessions::read_open(&f);
    let todo = opensessions::to_restore(saved.clone(), &running, host_died || opensessions::is_restoring(&f));
    if !todo.is_empty() {
        if let Err(e) = opensessions::save_open(&f, &saved, true) {
            eprintln!("open sessions save: {e}");
        }
    }
    for e in todo {
        let name = e["name"].as_str().unwrap_or("").to_string();
        let harness = e["harness"].as_str().unwrap_or("").to_string();
        // A harness that was removed since: the entry goes, with no error.
        if crate::harness::command_of(conf(&hub.cfg), &harness).is_none() {
            forget_open(hub, &name);
            continue;
        }
        let s = |k: &str| e.get(k).and_then(Value::as_str).filter(|v| !v.is_empty()).map(str::to_string);
        let args = NewArgs {
            name: Some(name.clone()), cwd: s("cwd"), harness, headless: e["headless"] == json!(true), resume: s("resume"), bypass: e["mode"] == json!("bypassPermissions"), mode: s("mode"), model: s("model"), effort: s("effort"), shell: s("shell"), guard: e["guard"] == json!(true), ..Default::default()
        };
        if let Err(err) = new_session_with(hub, args).await {
            eprintln!("reopen {name}: {err}");
        }
    }
    hub.agents.open.lock_ok().ready = true;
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
    fn the_guard_names_the_project_and_the_git_folder_of_a_worktree() {
        let h = std::fs::canonicalize(cfg("guard").home).unwrap();
        let dir = |p: &str| {
            std::fs::create_dir_all(h.join(p)).unwrap();
            h.join(p)
        };
        let at = |p: &str| guard_folders(&h, &h.join(p)).unwrap();
        let path = |p: &str| h.join(p).display().to_string();
        dir("projects/a/.git");
        dir("projects/a/src/deep");
        assert_eq!(at("projects/a/src/deep"), path("projects/a"));
        dir("projects/plain");
        assert_eq!(at("projects/plain"), path("projects/plain"), "no repo: the folder itself");
        // A worktree, and a repo with its .git elsewhere (a submodule).
        std::fs::write(dir("projects/a/.git/worktrees/w").join("commondir"), "../..\n").unwrap();
        std::fs::write(dir("wt/w/sub").parent().unwrap().join(".git"), format!("gitdir: {}\n", path("projects/a/.git/worktrees/w"))).unwrap();
        assert_eq!(at("wt/w/sub"), format!("{}:{}", path("wt/w"), path("projects/a/.git")));
        dir("projects/a/.git/modules/m");
        std::fs::write(dir("projects/a/m").join(".git"), "gitdir: ../.git/modules/m\n").unwrap();
        assert_eq!(at("projects/a/m"), format!("{}:{}", path("projects/a/m"), path("projects/a/.git/modules/m")));
        // A link to the project: the real folder.
        std::os::unix::fs::symlink(h.join("projects/a"), h.join("link")).unwrap();
        assert_eq!(at("link/src"), path("projects/a"));
        // The home is no project, also as a repo.
        assert_eq!(at(""), "/tmp");
        dir(".git");
        assert_eq!((at(""), at("projects/plain")), ("/tmp".into(), path("projects/plain")));
        assert!(guard_folders(&h, &dir("projects/a:b")).is_err());
        let _ = std::fs::remove_dir_all(&h);
    }

    #[test]
    fn only_the_agent_gets_the_guard_and_a_fresh_window_starts_without_one() {
        let c = cfg("guard-cmd");
        assert!(NewArgs::from_message(&json!({ "guard": true })).guard && !NewArgs::from_message(&json!({})).guard);
        let run = |cmd: String| String::from_utf8(std::process::Command::new("/bin/sh").args(["-c", &format!("{cmd}; echo after:$FR_GUARD")]).output().unwrap().stdout).unwrap();
        assert_eq!(run(guarded("printenv FR_GUARD".into(), Some("/it's a/b:/c"))), "/it's a/b:/c\nafter:\n");
        assert_eq!(run(guarded("printenv FR_GUARD".into(), None)), "after:\n");
        let f = fresh_status(&c, "s", "codex", None).unwrap();
        keep_guard(&f, Some("/p")).unwrap();
        assert_eq!(crate::delegates::guard_of(&c, "s", "codex").as_deref(), Some("/p"));
        assert_eq!(crate::delegates::guard_of(&c, "s", "claude"), None);
        fresh_status(&c, "s", "codex", None).unwrap();
        assert_eq!(crate::delegates::guard_of(&c, "s", "codex"), None, "a new chat with the name of an old one");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn names_are_word_characters_without_a_leading_underscore() {
        assert_eq!(base_name(Some("my app"), Path::new("/x")), "my-app");
        assert_eq!(base_name(Some("__hidden"), Path::new("/x")), "hidden");
        assert_eq!(base_name(None, Path::new("/a/proj")), "proj");
        assert_eq!(base_name(None, Path::new("/")), "home");
        assert_eq!(base_name(Some("___"), Path::new("/x")), "home");
        assert_eq!(base_name(Some(&"a".repeat(100)), Path::new("/x")).len(), 72);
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
        assert!(Env::of_cfg(&c).pi_history("pi").join("a.jsonl").exists(), "kept for History");
        fresh_status(&c, "s2", "pi", Some("a.jsonl")).unwrap();
        assert!(c.status.join("s2.pi.json.pi/a.jsonl").exists(), "restored into the new window");
        assert_eq!(fresh_status(&c, "s3", "pi", Some("../x")).unwrap_err().to_string(), "bad session file");
        // The chat is only in the folder of another window, then a newer copy is there.
        let b = c.status.join("s-2.pi.json.pi/b2.jsonl");
        std::fs::create_dir_all(b.parent().unwrap()).unwrap();
        std::fs::write(&b, "one").unwrap();
        fresh_status(&c, "s4", "pi", Some("b2.jsonl")).unwrap();
        fresh_status(&c, "s4", "pi", None).unwrap(); // keeps "one"
        std::fs::write(&b, "one two").unwrap();
        let later = std::time::SystemTime::now() + std::time::Duration::from_secs(60);
        std::fs::File::options().write(true).open(&b).unwrap().set_modified(later).unwrap();
        fresh_status(&c, "s5", "pi", Some("b2.jsonl")).unwrap();
        assert_eq!(std::fs::read_to_string(c.status.join("s5.pi.json.pi/b2.jsonl")).unwrap(), "one two");
        // An older copy never replaces the kept one.
        fresh_status(&c, "s-2", "pi", None).unwrap();
        fresh_status(&c, "s5", "pi", None).unwrap();
        assert_eq!(std::fs::read_to_string(Env::of_cfg(&c).pi_history("pi").join("b2.jsonl")).unwrap(), "one two");
        assert!(fresh_status(&c, "s6", "pi", Some("nope.jsonl")).unwrap_err().to_string().contains("is gone"));
        // A session that cannot be kept stays where it is.
        std::fs::create_dir_all(&pi).unwrap();
        std::fs::write(pi.join("b.jsonl"), "x").unwrap();
        std::fs::create_dir_all(Env::of_cfg(&c).pi_history("pi").join("b.jsonl")).unwrap();
        assert!(fresh_status(&c, "s1", "pi", None).is_err());
        assert!(pi.join("b.jsonl").exists());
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
        let o = Outside { pid: Some(999_999_999), since: Some(5) };
        mark_external(&c, "s", "codex", "/x", "abc", &o, &json!({ "headless": true }));
        let (m, alive) = external_of(&c, "s", "codex").unwrap();
        assert_eq!(m["id"], json!("abc"));
        assert!(!alive);
        assert!(refuse_outside(&c, "s", "codex").unwrap().is_some());
        assert!(external_of(&c, "none", "codex").is_none());
        let me = Outside { pid: Some(std::process::id() as i64), since: Some(5) };
        mark_external(&c, "t", "codex", "/x", "abc", &me, &json!({}));
        assert!(refuse_outside(&c, "t", "codex").unwrap_err().to_string().contains("runs outside mtty (process"));
        assert!(watch_command(&me).contains("process"));
        assert!(watch_command(&Outside { pid: None, since: Some(1) }).contains("another program"));
        let _ = std::fs::remove_dir_all(&c.home);
    }
}
