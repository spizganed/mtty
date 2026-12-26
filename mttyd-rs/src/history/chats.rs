//! The saved chats of every agent: the list for History, the preview, the search and the size. Port of chatFiles, chatHistory,
//! chatHead, claudeTitle, withOpenCodeChats, hermesChats, agyChats, peekChat, searchChats and chatSize of server.js.

use crate::util::LockExt;
use super::db::{oc_session_table, with_db};
use super::env::{BRIDGE_AGENTS, Env, LIST_AGENTS, pi_files};
use super::items::codex_hidden;
use super::search::{line_message, snippet};
use super::stores::{acp_listed_chats, agy_folders, agy_time, unique_chats};
use regex::Regex;
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

const CHUNK: usize = 256 * 1024;
/// The head of a chat file: read up to 4 MB to find the folder and the first message.
const HEAD_MAX: usize = 4 * 1024 * 1024;
/// A run that failed before its first turn has a small file; a chat that ran has a real reply near its start.
const FAIL_HEAD: usize = 1024 * 1024;
const TITLE_TAIL: u64 = 512 * 1024;
/// The version of the head rules (2: a script run is no chat). An entry of an older version is read again.
const HEAD_VERSION: i64 = 2;
pub const HISTORY_MAX: usize = 200;
const PEEK_MAX: usize = 300;
const PEEK_TEXT: usize = 6000;
const PEEK_FILE_MAX: u64 = 32 * 1024 * 1024;
const SEARCH_MAX: usize = 40;
const SEARCH_BUDGET_MS: u128 = 6000;
const SEARCH_FILE_MAX: u64 = 32 * 1024 * 1024;

fn re(cell: &'static OnceLock<Regex>, p: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(p).expect("regex"))
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum TextKind {
    Claude,
    Codex,
    Pi,
    None,
}

/// One chat of this machine: where it is kept and what the list needs.
#[derive(Clone, Debug)]
pub struct ChatFile {
    pub file: String,
    pub harness: String,
    pub id: String,
    pub modified: f64,
    pub text: TextKind,
    /// A chat that has its head already: Hermes, Antigravity and the ACP session lists have no file to read.
    pub entry: Option<(String, String)>,
}

/// A slash command in the transcript looks like `<command-name>/effort</command-name><command-args>low</command-args>`.
pub fn user_text(text: &str) -> Option<String> {
    // A message of voice mode starts with a note to the agent on one line (VoiceMode.kt).
    let text = text.strip_prefix("[Voice mode: ").and_then(|r| r.split_once("]\n")).map_or(text, |(_, words)| words);
    static C: OnceLock<Regex> = OnceLock::new();
    static A: OnceLock<Regex> = OnceLock::new();
    static I: OnceLock<Regex> = OnceLock::new();
    if let Some(c) = re(&C, r"<command-name>([^<]*)</command-name>").captures(text) {
        let args = re(&A, r"<command-args>([^<]*)</command-args>").captures(text).map(|a| a[1].to_string());
        return Some([Some(c[1].to_string()), args].into_iter().flatten().filter(|s| !s.is_empty()).collect::<Vec<_>>().join(" "));
    }
    if text.starts_with('<') {
        return None;
    }
    // A stopped turn ends with a note from Claude Code: it is not a message of the user.
    if re(&I, r"^\[Request interrupted by user[^\]]*\]$").is_match(text.trim()) {
        return None;
    }
    Some(text.to_string())
}

fn without_reminders(t: &str) -> String {
    static R: OnceLock<Regex> = OnceLock::new();
    re(&R, r"(?s)<system-reminder>.*?</system-reminder>").replace_all(t, "").trim().to_string()
}

fn first_text(kind: TextKind, e: &Value) -> Option<String> {
    match kind {
        TextKind::Claude => {
            if e["type"] != "user" || e["isSidechain"].as_bool().unwrap_or(false) || e["isMeta"].as_bool().unwrap_or(false) {
                return None;
            }
            let c = &e["message"]["content"];
            let t = match c {
                Value::String(s) => s.clone(),
                Value::Array(l) => l.iter().filter(|x| x["type"] == "text").map(|x| x["text"].as_str().unwrap_or("").to_string()).collect::<Vec<_>>().join("\n"),
                _ => String::new(),
            };
            user_text(&without_reminders(&t))
        }
        TextKind::Codex => {
            let p = if e["type"] == "response_item" { &e["payload"] } else { &Value::Null };
            if p["type"] != "message" || p["role"] != "user" {
                return None;
            }
            static R: OnceLock<Regex> = OnceLock::new();
            let r = re(&R, r"^<image\b[^>]*>$|^</image>$");
            let t = p["content"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().map(|c| c["text"].as_str().unwrap_or("")).filter(|t| !r.is_match(t)).collect::<Vec<_>>().join("\n").trim().to_string();
            if t.is_empty() || codex_hidden(&t) { None } else { Some(t) }
        }
        TextKind::Pi => {
            let m = if e["type"] == "message" { &e["message"] } else { &Value::Null };
            if m["role"] != "user" {
                return None;
            }
            Some(match &m["content"] {
                Value::String(s) => s.clone(),
                Value::Array(l) => l.iter().filter(|x| x["type"] == "text").map(|x| x["text"].as_str().unwrap_or("").to_string()).collect::<Vec<_>>().join("\n"),
                _ => String::new(),
            })
        }
        TextKind::None => None,
    }
}

fn one_line(t: &str, max: usize) -> String {
    static W: OnceLock<Regex> = OnceLock::new();
    re(&W, r"\s+").replace_all(t.trim(), " ").chars().take(max).collect()
}

/// The first lines of a chat file hold its folder and its first message. None when it has neither, or when a script ran it.
pub fn chat_head(file: &Path, kind: TextKind) -> Option<(String, String)> {
    let mut f = std::fs::File::open(file).ok()?;
    let (mut cwd, mut title, mut script) = (None::<String>, None::<String>, false);
    let look = |e: &Value, cwd: &mut Option<String>, title: &mut Option<String>, script: &mut bool| {
        if !e.is_object() {
            return;
        }
        if cwd.is_none() {
            *cwd = e["cwd"].as_str().filter(|s| !s.is_empty()).or_else(|| e["payload"]["cwd"].as_str().filter(|s| !s.is_empty())).map(str::to_string);
        }
        // A `claude -p` of a script or another agent (entrypoint sdk-cli): not a chat of the user. mtty's own runs say `mtty`.
        if e["entrypoint"] == "sdk-cli" {
            *script = true;
        }
        if title.is_none() {
            if let Some(t) = first_text(kind, e).filter(|t| !t.trim().is_empty()) {
                *title = Some(one_line(&t, 120));
            }
        }
    };
    // One line can hold a long paste (almost 1 MB): read chunk by chunk and parse whole lines only.
    let mut rest: Vec<u8> = Vec::new();
    let mut pos = 0usize;
    let mut buf = vec![0u8; CHUNK];
    while !(cwd.is_some() && title.is_some()) && pos < HEAD_MAX {
        let n = f.read(&mut buf).unwrap_or(0);
        if n == 0 {
            break;
        }
        pos += n;
        rest.extend_from_slice(&buf[..n]);
        while let Some(i) = rest.iter().position(|b| *b == b'\n') {
            let line: Vec<u8> = rest.drain(..=i).collect();
            if let Ok(e) = serde_json::from_slice::<Value>(&line[..line.len() - 1]) {
                look(&e, &mut cwd, &mut title, &mut script);
            }
            if cwd.is_some() && title.is_some() {
                break;
            }
        }
    }
    // The end of a short file: the last line has no line end, and it is complete.
    if !(cwd.is_some() && title.is_some()) && !rest.iter().all(u8::is_ascii_whitespace) {
        if let Ok(e) = serde_json::from_slice::<Value>(&rest) {
            look(&e, &mut cwd, &mut title, &mut script);
        }
    }
    match (cwd, title) {
        (Some(c), Some(t)) if !script => Some((c, t)),
        _ => None,
    }
}

fn read_head(file: &Path, max: usize) -> String {
    let Ok(mut f) = std::fs::File::open(file) else { return String::new() };
    let size = f.metadata().map(|m| m.len() as usize).unwrap_or(0);
    let mut buf = vec![0u8; size.min(max)];
    let n = f.read(&mut buf).unwrap_or(0);
    String::from_utf8_lossy(&buf[..n]).into_owned()
}

/// The title of a Claude Code chat, as its own /resume list shows it: the last agent name, else /rename title, else the AI title in the file.
pub fn claude_title(file: &Path) -> Option<String> {
    let mut f = std::fs::File::open(file).ok()?;
    let size = f.metadata().ok()?.len();
    let len = size.min(TITLE_TAIL);
    f.seek(SeekFrom::Start(size - len)).ok()?;
    let mut buf = Vec::with_capacity(len as usize);
    f.read_to_end(&mut buf).ok()?;
    let (mut agent, mut custom, mut ai) = (None, None, None);
    static R: OnceLock<Regex> = OnceLock::new();
    let r = re(&R, r#""(?:agentName|customTitle|aiTitle)""#);
    for line in String::from_utf8_lossy(&buf).split('\n') {
        if !r.is_match(line) {
            continue;
        }
        if let Ok(e) = serde_json::from_str::<Value>(line) {
            for (k, slot) in [("agentName", &mut agent), ("customTitle", &mut custom), ("aiTitle", &mut ai)] {
                if let Some(t) = e[k].as_str().map(str::trim).filter(|t| !t.is_empty()) {
                    *slot = Some(t.to_string());
                }
            }
        }
    }
    agent.or(custom).or(ai)
}

/// The error of a Claude Code run that never ran a turn (a `claude -p` that failed to sign in), from the text of its chat file.
/// Claude Code writes such an error as an assistant line of the model "<synthetic>" with `isApiErrorMessage`. A real reply
/// (any other model) means the chat ran: None. None too for a file with no error.
pub fn run_failure(text: &str) -> Option<String> {
    let mut error: Option<String> = None;
    for line in text.split('\n') {
        if !line.contains("\"assistant\"") {
            continue;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { continue };
        if e["type"] != "assistant" {
            continue;
        }
        if e["message"]["model"] != "<synthetic>" {
            return None;
        }
        if e["isApiErrorMessage"].as_bool().unwrap_or(false) && error.is_none() {
            let c = &e["message"]["content"];
            let t = match c {
                Value::Array(l) => l.iter().filter(|x| x["type"] == "text").map(|x| x["text"].as_str().unwrap_or("").to_string()).collect::<Vec<_>>().join("\n"),
                Value::String(s) => s.clone(),
                _ => String::new(),
            };
            let t = t.trim().to_string();
            error = Some(if t.is_empty() { e["error"].as_str().unwrap_or("Failed").to_string() } else { t });
        }
    }
    error
}

/// The titles of the sessions as the app showed them, kept by transcript id (History and Recent show them after the session ended).
static TITLES_CACHE: std::sync::OnceLock<std::sync::Mutex<Option<(std::path::PathBuf, crate::util::FileStamp, Value)>>> = std::sync::OnceLock::new();

pub fn saved_titles_file(path: &std::path::Path) -> Value {
    let stamp = crate::util::file_stamp(path);
    let mut g = TITLES_CACHE.get_or_init(|| std::sync::Mutex::new(None)).lock_ok();
    if let Some((p, s, v)) = g.as_ref() {
        if p == path && *s == stamp {
            return v.clone();
        }
    }
    let v = crate::util::read_json(path);
    let v = if v.is_object() { v } else { json!({}) };
    *g = Some((path.to_path_buf(), stamp, v.clone()));
    v
}

pub fn saved_title_of(path: &std::path::Path, id: &str) -> Option<String> {
    let stamp = crate::util::file_stamp(path);
    let mut g = TITLES_CACHE.get_or_init(|| std::sync::Mutex::new(None)).lock_ok();
    let map = match g.as_ref() {
        Some((p, s, v)) if p == path && *s == stamp => v,
        _ => {
            let v = crate::util::read_json(path);
            let v = if v.is_object() { v } else { json!({}) };
            *g = Some((path.to_path_buf(), stamp, v));
            &g.as_ref().unwrap().2
        }
    };
    map.get(id).and_then(Value::as_str).map(str::to_string)
}

pub fn saved_titles(env: &Env) -> Value {
    saved_titles_file(&env.cache_dir().join("session-titles.json"))
}

/// The account that runs or ran each Claude Code chat: chat id to harness, from the process files of each config folder.
/// Linked accounts share one transcript folder, so the folder does not tell the account.
pub fn claude_owners(env: &Env) -> HashMap<String, String> {
    let mut best: HashMap<String, (String, i64)> = HashMap::new();
    for (dir, harness) in env.claude_configs() {
        for p in super::external::claude_processes(&dir) {
            let since = p.since.unwrap_or(0);
            if best.get(&p.id).is_none_or(|b| since > b.1) {
                best.insert(p.id, (harness.clone(), since));
            }
        }
    }
    best.into_iter().map(|(k, v)| (k, v.0)).collect()
}

fn mtime_ms(p: &Path) -> Option<f64> {
    let t = std::fs::metadata(p).ok()?.modified().ok()?.duration_since(std::time::UNIX_EPOCH).ok()?;
    Some(t.as_secs_f64() * 1000.0)
}

/// The Hermes chats of the terminal and of chat only, from its database, as History entries (with their head: no file to read).
fn hermes_chats(env: &Env) -> Vec<ChatFile> {
    let db = env.hermes_db();
    with_db(&db, |c| {
        let mut st = c.prepare("SELECT s.id, s.cwd, s.title, COALESCE(s.last_activity_at, s.started_at) AS at,
            (SELECT content FROM messages m WHERE m.session_id = s.id AND m.role = 'user' AND m.content <> '' ORDER BY m.id LIMIT 1) AS first
            FROM sessions s WHERE s.created_source IN ('cli', 'acp') AND s.cwd IS NOT NULL AND s.message_count > 0")?;
        let rows = st.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, Option<String>>(2)?, r.get::<_, Option<f64>>(3)?, r.get::<_, Option<String>>(4)?)))?;
        Ok(rows.flatten().filter_map(|(id, cwd, title, at, first)| {
            let t = title.filter(|t| !t.is_empty()).or(first.filter(|t| !t.is_empty()))?;
            Some(ChatFile { file: db.display().to_string(), harness: "hermes".into(), id, modified: at.unwrap_or(0.0) * 1000.0, text: TextKind::None, entry: Some((cwd, one_line(&t, 120))) })
        }).collect())
    }).unwrap_or_default()
}

/// The Antigravity chats of the terminal (and the ACP chats whose bridge transcript is gone) for History, from the index of agy.
/// A chat with a bridge transcript is listed from that file.
fn agy_chats(env: &Env) -> Vec<ChatFile> {
    let index = env.agy_index();
    let chat_dir = env.acp_chat_dir("antigravity").unwrap();
    static R: OnceLock<Regex> = OnceLock::new();
    with_db(&index, |c| {
        let mut st = c.prepare("SELECT conversation_id, title, preview, workspace_uris, last_modified_time FROM conversation_summaries WHERE nesting_depth = 0 AND step_count > 0 ORDER BY last_modified_time DESC LIMIT 200")?;
        let rows = st.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?, r.get::<_, Option<String>>(2)?, r.get::<_, Option<String>>(3)?, r.get::<_, Option<String>>(4)?)))?;
        Ok(rows.flatten().filter_map(|(id, title, preview, uris, at)| {
            if !re(&R, r"^[0-9A-Za-z_-]{1,80}$").is_match(&id) || chat_dir.join(format!("{id}.jsonl")).exists() {
                return None;
            }
            let t = title.filter(|t| !t.is_empty()).or(preview.filter(|t| !t.is_empty()))?;
            let cwd = agy_folders(&uris.unwrap_or_default()).into_iter().next()?;
            Some(ChatFile { file: index.display().to_string(), harness: "antigravity".into(), id, modified: agy_time(&at.unwrap_or_default()) as f64, text: TextKind::None, entry: Some((cwd, one_line(&t, 120))) })
        }).collect())
    }).unwrap_or_default()
}

/// The chat files of this machine, one entry for each chat, newest first. Claude Code keeps them by config folder, pi in the
/// kept session files.
pub fn chat_files(env: &Env) -> Vec<ChatFile> {
    let mut found: Vec<ChatFile> = Vec::new();
    // Linked accounts share one transcript folder (claude-links.txt): list its chats once.
    let mut seen_dirs: HashSet<PathBuf> = HashSet::new();
    for harness in crate::harness::list(&env.conf).into_iter().filter(|h| h != "shell" && env.is_claude(h)) {
        let root = env.config_dir(&harness).join("projects");
        for d in crate::util::safe_list(&root) {
            let Ok(real) = std::fs::canonicalize(root.join(&d)) else { continue };
            if !seen_dirs.insert(real) {
                continue;
            }
            for f in crate::util::safe_list(&root.join(&d)).into_iter().filter(|f| f.ends_with(".jsonl")) {
                let file = root.join(&d).join(&f);
                if let Some(m) = mtime_ms(&file) {
                    found.push(ChatFile { file: file.display().to_string(), harness: harness.clone(), id: f[..f.len() - 6].into(), modified: m, text: TextKind::Claude, entry: None });
                }
            }
        }
    }
    // A file name once: the live copy and the kept copy are the same chat. The folder says the agent.
    let mut kept: HashMap<String, ChatFile> = HashMap::new();
    for (dir, harness) in env.pi_dirs() {
        for file in pi_files(&dir) {
            let Some(modified) = mtime_ms(&file) else { continue };
            let name = file.file_name().unwrap().to_string_lossy().into_owned();
            if kept.get(&name).is_none_or(|o| modified > o.modified) {
                kept.insert(name.clone(), ChatFile { file: file.display().to_string(), harness: harness.into(), id: name, modified, text: TextKind::Pi, entry: None });
            }
        }
    }
    found.extend(kept.into_values());
    // Codex keeps one rollout file for each chat: sessions/Y/M/D/rollout-<time>-<id>.jsonl.
    fn walk(d: &Path, depth: usize, out: &mut Vec<ChatFile>) {
        static R: OnceLock<Regex> = OnceLock::new();
        let r = re(&R, r"^rollout-.*?([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.jsonl$");
        for f in crate::util::safe_list(d) {
            let path = d.join(&f);
            let Ok(st) = std::fs::metadata(&path) else { continue };
            if st.is_dir() && depth < 3 {
                walk(&path, depth + 1, out);
            } else if let Some(m) = r.captures(&f) {
                let modified = mtime_ms(&path).unwrap_or(0.0);
                out.push(ChatFile { file: path.display().to_string(), harness: "codex".into(), id: m[1].to_string(), modified, text: TextKind::Codex, entry: None });
            }
        }
    }
    walk(&env.home.join(".codex/sessions"), 0, &mut found);
    // The ACP agents with no own store: the bridge writes a Claude-format transcript for each session (<dir>/<session id>.jsonl).
    for harness in BRIDGE_AGENTS {
        let dir = env.acp_chat_dir(harness).unwrap();
        for f in crate::util::safe_list(&dir).into_iter().filter(|f| f.ends_with(".jsonl")) {
            let file = dir.join(&f);
            if let Some(m) = mtime_ms(&file) {
                found.push(ChatFile { file: file.display().to_string(), harness: (*harness).into(), id: f[..f.len() - 6].into(), modified: m, text: TextKind::Claude, entry: None });
            }
        }
    }
    found.extend(hermes_chats(env));
    found.extend(agy_chats(env));
    // Cursor, Grok and DeepSeek Harness: the chats they list (session/list), also those made outside mtty.
    let lists = crate::util::read_json(&env.conf.join("acp-sessions.json"));
    for harness in LIST_AGENTS {
        let l = &lists[*harness];
        let dir = env.acp_chat_dir(harness).unwrap();
        for v in acp_listed_chats(harness, &l["sessions"], |id| dir.join(format!("{id}.jsonl")).exists(), l["at"].as_i64().unwrap_or(0)) {
            found.push(ChatFile {
                file: v["file"].as_str().unwrap_or("").into(), harness: (*harness).into(), id: v["id"].as_str().unwrap_or("").into(), modified: v["modified"].as_f64().unwrap_or(0.0), text: TextKind::None,
                entry: Some((v["entry"]["cwd"].as_str().unwrap_or("").into(), v["entry"]["title"].as_str().unwrap_or("").into())),
            });
        }
    }
    found.sort_by(|a, b| b.modified.partial_cmp(&a.modified).unwrap_or(std::cmp::Ordering::Equal));
    // `is_claude` reads two files: ask once for each harness, not for each chat.
    let claude: std::cell::RefCell<HashMap<String, bool>> = Default::default();
    let kind = |h: &ChatFile| {
        let is = h.text == TextKind::Claude && *claude.borrow_mut().entry(h.harness.clone()).or_insert_with(|| env.is_claude(&h.harness));
        if is { "claude".into() } else { h.harness.clone() }
    };
    unique_chats(found, kind, |h| h.id.clone())
}

/// The file to read for a chat: the transcript of an Antigravity chat that only the index knows is in the brain folder.
fn real_file(env: &Env, h: &ChatFile) -> PathBuf {
    if h.harness == "antigravity" && h.file == env.agy_index().display().to_string() {
        return env.agy_brain().join(&h.id).join(".system_generated/logs/transcript.jsonl");
    }
    PathBuf::from(&h.file)
}

/// The chats of this machine for History, newest first. The index file keeps each head, so only new chats cost a read.
pub fn chat_history(env: &Env, index_mem: &std::sync::Mutex<Option<Value>>, limit: usize) -> Vec<Value> {
    let unique = chat_files(env);
    chat_history_from(env, index_mem, limit, &unique)
}

fn chat_history_from(env: &Env, index_mem: &std::sync::Mutex<Option<Value>>, limit: usize, unique: &[ChatFile]) -> Vec<Value> {
    let index_file = env.cache_dir().join("history-index.json");
    let old = {
        let mut g = index_mem.lock_ok();
        g.get_or_insert_with(|| crate::util::read_json(&index_file)).clone()
    };
    let mut index = serde_json::Map::new();
    let owners = claude_owners(env);
    let titles = saved_titles(env);
    let mut list = Vec::new();
    let hidden = hidden_ids(env);
    for h in unique {
        if list.len() >= limit {
            break;
        }
        let key = format!("{}:{}", h.harness, h.file);
        let claude = h.text == TextKind::Claude;
        let entry: Value = if let Some((cwd, title)) = &h.entry {
            json!({ "m": h.modified, "e": { "cwd": cwd, "title": title } })
        } else if old[&key]["m"].as_f64() == Some(h.modified) && old[&key]["v"].as_i64() == Some(HEAD_VERSION) {
            old[&key].clone()
        } else {
            let head = chat_head(Path::new(&h.file), h.text);
            let e = head.map(|(cwd, title)| {
                let title = if claude { claude_title(Path::new(&h.file)).unwrap_or(title) } else { title };
                let mut e = json!({ "cwd": cwd, "title": title });
                if claude {
                    e["failed"] = json!(run_failure(&read_head(Path::new(&h.file), FAIL_HEAD)));
                }
                e
            });
            json!({ "m": h.modified, "v": HEAD_VERSION, "e": e })
        };
        if h.entry.is_none() {
            index.insert(key, entry.clone());
        }
        // Left out here, before the cut to `limit` and before a title is made for it.
        if let Some(e) = entry["e"].as_object().filter(|_| !hidden.contains(&h.id)) {
            let mut row = json!({ "id": h.id, "harness": (if claude { owners.get(&h.id).cloned() } else { None }).unwrap_or(h.harness.clone()) });
            for (k, v) in e {
                row[k] = v.clone();
            }
            if let Some(t) = titles[&h.id].as_str().filter(|t| !t.is_empty()) {
                row["title"] = json!(t);
            }
            row["modified"] = json!(h.modified);
            list.push(row);
        }
    }
    // The heads past `limit` stay while their file is there: the next search needs them.
    for (k, v) in old.as_object().into_iter().flatten() {
        if !index.contains_key(k) && k.split_once(':').is_some_and(|(_, f)| Path::new(f).exists()) {
            index.insert(k.clone(), v.clone());
        }
    }
    let index = Value::Object(index);
    if index != old {
        let _ = std::fs::create_dir_all(env.cache_dir());
        if crate::util::write_atomic(&index_file, index.to_string().as_bytes()).is_ok() {
            *index_mem.lock_ok() = Some(index);
        }
    }
    list
}

/// OpenCode keeps its chats in its own database. Read it directly: `opencode session list` starts a server and takes about 20 s.
pub fn with_open_code_chats(env: &Env, list: Vec<Value>, limit: usize) -> Vec<Value> {
    static R: OnceLock<Regex> = OnceLock::new();
    let chats = with_db(&env.oc_db(), |db| {
        let q = format!("SELECT id, directory, title, time_updated, time_created FROM {} WHERE parent_id IS NULL AND time_archived IS NULL ORDER BY time_updated DESC LIMIT ?", oc_session_table(db));
        let mut st = db.prepare(&q)?;
        let rows = st.query_map([limit as i64], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?, r.get::<_, Option<String>>(2)?, r.get::<_, Option<f64>>(3)?, r.get::<_, Option<f64>>(4)?)))?;
        Ok(rows.flatten().filter(|(id, dir, title, ..)| re(&R, r"^ses_[A-Za-z0-9]+$").is_match(id) && dir.as_deref().is_some_and(|d| !d.is_empty()) && title.as_deref().is_some_and(|t| !t.is_empty()))
            .map(|(id, dir, title, up, cr)| json!({ "id": id, "harness": "opencode", "cwd": dir, "title": one_line_keep(&title.unwrap(), 120), "modified": up.filter(|x| *x != 0.0).or(cr).unwrap_or(0.0) }))
            .collect::<Vec<_>>())
    });
    let Some(chats) = chats else { return list };
    let hidden = hidden_ids(env);
    let chats = chats.into_iter().filter(|c| !c["id"].as_str().is_some_and(|i| hidden.contains(i)));
    let mut all: Vec<Value> = list.into_iter().chain(chats).collect();
    all.sort_by(|a, b| b["modified"].as_f64().partial_cmp(&a["modified"].as_f64()).unwrap_or(std::cmp::Ordering::Equal));
    all.truncate(limit);
    all
}

/// `replace(/\s+/g, ' ').slice(0, n)` with no trim.
fn one_line_keep(t: &str, max: usize) -> String {
    static W: OnceLock<Regex> = OnceLock::new();
    re(&W, r"\s+").replace_all(t, " ").chars().take(max).collect()
}

/// The history list with each chat's project, and the hidden chats left out.
pub fn visible_chats(env: &Env, list: Vec<Value>) -> Vec<Value> {
    let hidden: HashSet<String> = hidden_ids(env);
    let names = env.project_names();
    list.into_iter().filter(|h| !h["id"].as_str().is_some_and(|i| hidden.contains(i))).map(|mut h| {
        h["project"] = env.project_of(h["cwd"].as_str().unwrap_or(""), &names);
        h
    }).collect()
}

fn hidden_ids(env: &Env) -> HashSet<String> {
    crate::util::read_json(&env.conf.join("hidden-chats.json"))["ids"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter_map(|v| v.as_str().map(str::to_string)).collect()
}

/// The chats that the user removed from History (the long-press menu of an earlier chat), by chat id. The file of the agent
/// stays: only the list of mtty leaves the chat out, so a remove is never a loss.
pub fn hide_chat(env: &Env, id: &str) {
    // Two links can hide at once.
    static ONE: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _one = ONE.lock_ok();
    let mut ids = hidden_ids(env);
    ids.insert(id.to_string());
    let mut v: Vec<String> = ids.into_iter().collect();
    v.sort();
    let _ = crate::util::write_atomic(&env.conf.join("hidden-chats.json"), json!({ "ids": v }).to_string().as_bytes());
}

fn same_harness(env: &Env, a: &str, b: &str) -> bool {
    a == b || (env.is_claude(a) && env.is_claude(b))
}

/// The messages of an earlier chat for its read-only preview: `{ role, text }` each, the newest 300, each cut to 6000
/// characters. Tools and thinking stay out. A file store is read line by line; OpenCode and Hermes from their databases.
pub fn peek_chat(env: &Env, harness: &str, id: &str) -> Vec<Value> {
    let mut list: Vec<(String, String)> = Vec::new();
    if harness == "opencode" {
        let text = |d: &Value| d["text"].as_str().filter(|t| !t.is_empty()).map(str::to_string).unwrap_or_else(|| d["content"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter(|c| c["type"] == "text").map(|c| c["text"].as_str().unwrap_or("").to_string()).collect::<Vec<_>>().join("\n"));
        list = with_db(&env.oc_db(), |db| {
            let msgs = super::natives::oc_messages(db, id, true, true)?;
            Ok(msgs.iter().filter_map(|m| { let t = text(m).trim().to_string(); if t.is_empty() { None } else { Some((m["type"].as_str().unwrap_or("").to_string(), t)) } }).collect())
        }).unwrap_or_default();
    } else if harness == "hermes" {
        list = with_db(&env.hermes_db(), |db| {
            let mut st = db.prepare("SELECT role, content FROM messages WHERE session_id = ? AND active = 1 AND role IN ('user', 'assistant') ORDER BY id")?;
            let rows = st.query_map([id], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?.unwrap_or_default())))?;
            Ok(rows.flatten().filter(|(_, c)| !c.trim().is_empty()).map(|(r, c)| (r, c.trim().to_string())).collect())
        }).unwrap_or_default();
    } else if let Some(h) = chat_files(env).into_iter().find(|f| f.id == id && same_harness(env, &f.harness, harness)) {
        let file = real_file(env, &h);
        if file != env.hermes_db() {
            if let Some((t, _)) = read_tail(&file, PEEK_FILE_MAX) {
                list = t.split('\n').filter_map(line_message).map(|(r, t)| (r.to_string(), t)).collect();
            }
        }
    }
    let skip = list.len().saturating_sub(PEEK_MAX);
    list.into_iter().skip(skip).map(|(role, text)| {
        let text = if text.encode_utf16().count() > PEEK_TEXT { format!("{} […]", text.chars().take(PEEK_TEXT).collect::<String>()) } else { text };
        json!({ "role": role, "text": text })
    }).collect()
}

/// The last `max` bytes of a file, and whether that is all of it. The first line can be cut: a reader of JSON lines skips it.
fn read_tail(file: &Path, max: u64) -> Option<(String, bool)> {
    let mut f = std::fs::File::open(file).ok()?;
    let from = f.metadata().ok()?.len().saturating_sub(max);
    f.seek(SeekFrom::Start(from)).ok()?;
    let mut buf = Vec::new();
    f.take(max).read_to_end(&mut buf).ok()?;
    Some((String::from_utf8_lossy(&buf).into_owned(), from == 0))
}

/// History search: the chats whose messages hold `q` (any case), newest first, with a quote around the first hit. A file store
/// is read line by line; Hermes and OpenCode are searched in their databases. It stops after 40 hits or 6 s, so a phone with
/// many chats still answers fast; `more` says it stopped early.
pub fn search_chats(env: &Env, index_mem: &std::sync::Mutex<Option<Value>>, q: &str) -> Value {
    let start = std::time::Instant::now();
    let mut hits: Vec<Value> = Vec::new();
    let files = chat_files(env);
    let known: Vec<Value> = chat_history_from(env, index_mem, 1000, &files);
    let title_of = |harness: &str, id: &str| known.iter().find(|h| h["harness"] == harness && h["id"] == id).or_else(|| known.iter().find(|h| h["id"] == id)).cloned();
    let mut more = false;
    for h in files {
        if hits.len() >= SEARCH_MAX || start.elapsed().as_millis() > SEARCH_BUDGET_MS {
            more = true;
            break;
        }
        let file = real_file(env, &h);
        if file == env.hermes_db() {
            continue;
        }
        // History leaves out a run of a script, a delegate and a hidden chat: search does too.
        let meta = title_of(&h.harness, &h.id);
        if meta.is_none() && h.entry.is_none() {
            continue;
        }
        let Some((found, whole)) = super::search::search_file(&file, SEARCH_FILE_MAX, q) else { continue };
        more |= !whole;
        let Some((snip, count)) = found else { continue };
        let g = |k: &str| meta.as_ref().and_then(|m| m[k].as_str()).filter(|s| !s.is_empty()).map(str::to_string);
        hits.push(json!({ "id": h.id, "harness": g("harness").unwrap_or(h.harness.clone()), "cwd": g("cwd").or(h.entry.as_ref().map(|e| e.0.clone())).unwrap_or_default(),
            "title": g("title").or(h.entry.as_ref().map(|e| e.1.clone())).unwrap_or_else(|| "Chat".into()), "modified": h.modified, "snippet": snip, "count": count }));
    }
    let like = format!("%{}%", escape_like(q));
    hits.extend(super::db::with_own_db(&env.hermes_db(), |db| {
        let mut st = db.prepare("SELECT s.id, s.cwd, s.title, COALESCE(s.last_activity_at, s.started_at) AS at, m.content FROM messages m JOIN sessions s ON s.id = m.session_id WHERE s.created_source IN ('cli', 'acp') AND m.role IN ('user', 'assistant') AND m.content LIKE ?1 ESCAPE '\\' GROUP BY s.id ORDER BY at DESC LIMIT 20")?;
        let rows = st.query_map([&like], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?, r.get::<_, Option<String>>(2)?, r.get::<_, Option<f64>>(3)?, r.get::<_, Option<String>>(4)?)))?;
        Ok(rows.flatten().map(|(id, cwd, title, at, content)| {
            let t = title_of("hermes", &id).and_then(|m| m["title"].as_str().map(str::to_string)).unwrap_or_else(|| title.filter(|t| !t.is_empty()).unwrap_or_else(|| "Chat".into()));
            json!({ "id": id, "harness": "hermes", "cwd": cwd.unwrap_or_default(), "title": t, "modified": at.unwrap_or(0.0) * 1000.0, "snippet": snippet(&content.unwrap_or_default(), q, 90).unwrap_or_default(), "count": 1 })
        }).collect::<Vec<_>>())
    }).unwrap_or_default());
    // OpenCode 2: the messages of session_message (a user row has text; a reply has content parts of type text), then the titles.
    let oc_text = |data: &str| serde_json::from_str::<Value>(data).ok().map(|d| d["text"].as_str().filter(|t| !t.is_empty()).map(str::to_string).unwrap_or_else(|| d["content"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter(|c| c["type"] == "text").map(|c| c["text"].as_str().unwrap_or("").to_string()).collect::<Vec<_>>().join("\n"))).unwrap_or_default();
    hits.extend(super::db::with_own_db(&env.oc_db(), |db| {
        let tbl = oc_session_table(db);
        let q1 = format!("SELECT s.id, s.directory, s.title, s.time_updated AS at, m.data FROM session_message m JOIN {tbl} s ON s.id = m.session_id WHERE s.parent_id IS NULL AND s.time_archived IS NULL AND m.type IN ('user', 'assistant') AND m.data LIKE ?1 ESCAPE '\\' ORDER BY at DESC, m.rowid DESC");
        let mut st = db.prepare(&q1)?;
        let json_like = format!("%{}%", escape_like(&super::search::json_inner(q)));
        let rows = st.query_map([&json_like], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?, r.get::<_, Option<String>>(2)?, r.get::<_, Option<f64>>(3)?, r.get::<_, String>(4)?)))?;
        // A hit only in a tool or the reasoning is no hit. Each chat gives its newest hit.
        let mut seen = HashSet::new();
        let mut oc_hits: Vec<Value> = rows.flatten().filter_map(|(id, dir, title, at, data)| {
            if seen.contains(&id) {
                return None;
            }
            let s = snippet(&oc_text(&data), q, 90).filter(|s| !s.is_empty())?;
            seen.insert(id.clone());
            Some(json!({ "id": id, "harness": "opencode", "cwd": dir.unwrap_or_default(), "title": title.filter(|t| !t.is_empty()).unwrap_or_else(|| "Chat".into()), "modified": at.unwrap_or(0.0), "snippet": s, "count": 1 }))
        }).take(20).collect();
        let q2 = format!("SELECT id, directory, title, time_updated AS at FROM {tbl} WHERE parent_id IS NULL AND time_archived IS NULL AND title LIKE ?1 ESCAPE '\\' ORDER BY at DESC LIMIT 20");
        let mut st2 = db.prepare(&q2)?;
        let rows2 = st2.query_map([&like], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?, r.get::<_, Option<String>>(2)?, r.get::<_, Option<f64>>(3)?)))?;
        oc_hits.extend(rows2.flatten().filter(|(id, ..)| !seen.contains(id)).map(|(id, dir, title, at)| json!({ "id": id, "harness": "opencode", "cwd": dir.unwrap_or_default(), "title": title.filter(|t| !t.is_empty()).unwrap_or_else(|| "Chat".into()), "modified": at.unwrap_or(0.0), "snippet": "", "count": 1 })));
        Ok(oc_hits)
    }).unwrap_or_default());
    hits.sort_by(|a, b| b["modified"].as_f64().partial_cmp(&a["modified"].as_f64()).unwrap_or(std::cmp::Ordering::Equal));
    hits.truncate(SEARCH_MAX);
    json!({ "q": q, "more": more, "list": hits })
}

fn escape_like(q: &str) -> String {
    q.chars().flat_map(|c| if matches!(c, '\\' | '%' | '_') { vec!['\\', c] } else { vec![c] }).collect()
}

/// The tokens of the saved chat `id`: `{ tokens, exact, window }`. exact: the agent wrote the context of its last turn; else an
/// estimate from the file size. A chat of a database (OpenCode, Hermes) or a chat that is not found gives tokens null.
pub fn chat_size(env: &Env, harness: &str, id: &str) -> Value {
    let Some(h) = chat_files(env).into_iter().find(|f| f.id == id && same_harness(env, &f.harness, harness)) else { return json!({ "tokens": null }) };
    if h.file == env.hermes_db().display().to_string() {
        return json!({ "tokens": null });
    }
    let file = real_file(env, &h);
    let read = || -> Option<Value> {
        let mut f = std::fs::File::open(&file).ok()?;
        let size = f.metadata().ok()?.len();
        let n = size.min(512 * 1024);
        f.seek(SeekFrom::Start(size - n)).ok()?;
        let mut buf = Vec::new();
        f.take(n).read_to_end(&mut buf).ok()?;
        Some(match last_context(&String::from_utf8_lossy(&buf)) {
            Some((tokens, window)) => json!({ "tokens": tokens, "exact": true, "window": window }),
            None => json!({ "tokens": estimate(size), "exact": false }),
        })
    };
    read().unwrap_or(json!({ "tokens": null }))
}

/// Bytes of a transcript file for one token, for the estimate: JSON keys, tool records and ids make a line much longer than its text.
const BYTES_PER_TOKEN: f64 = 6.0;

/// The estimate for a transcript of `bytes` with no usage records.
pub fn estimate(bytes: u64) -> i64 {
    (bytes as f64 / BYTES_PER_TOKEN).round() as i64
}

/// The context of the last turn in `tail` (the end of a transcript, JSONL), or None. Claude Code: the usage of the last
/// assistant message (input, cache read, cache write and output). Codex: the last token_count event. Returns the tokens and
/// the context window when the transcript names it.
pub fn last_context(tail: &str) -> Option<(i64, Option<i64>)> {
    for l in tail.split('\n').collect::<Vec<_>>().into_iter().rev() {
        if !l.contains("usage") {
            continue;
        }
        // The first line of a tail can be cut.
        let Ok(e) = serde_json::from_str::<Value>(l) else { continue };
        let u = &e["message"]["usage"];
        if let Some(i) = u["input_tokens"].as_f64() {
            let tokens = i + u["cache_read_input_tokens"].as_f64().unwrap_or(0.0) + u["cache_creation_input_tokens"].as_f64().unwrap_or(0.0) + u["output_tokens"].as_f64().unwrap_or(0.0);
            if tokens > 0.0 {
                return Some((tokens as i64, None));
            }
        }
        let info = if e["type"] == "event_msg" && e["payload"]["type"] == "token_count" { &e["payload"]["info"] } else { &Value::Null };
        if let Some(t) = info["last_token_usage"]["total_tokens"].as_f64().filter(|t| *t > 0.0) {
            return Some((t as i64, info["model_context_window"].as_i64().filter(|w| *w != 0)));
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn claude_usage_of_the_last_assistant_message() {
        let tail = [
            r#"{"type":"assistant","message":{"usage":{"input_tokens":5,"cache_read_input_tokens":100,"cache_creation_input_tokens":10,"output_tokens":2}}}"#,
            r#"{"type":"assistant","message":{"usage":{"input_tokens":3,"cache_read_input_tokens":150000,"cache_creation_input_tokens":200,"output_tokens":800}}}"#,
            r#"{"type":"user","message":{"content":"next"}}"#,
        ].join("\n");
        assert_eq!(last_context(&tail), Some((151003, None)));
    }

    #[test]
    fn codex_last_token_count_with_its_window() {
        let tail = r#"{"type":"event_msg","payload":{"type":"token_count","info":{"model_context_window":272000,"last_token_usage":{"total_tokens":90000}}}}"#;
        assert_eq!(last_context(tail), Some((90000, Some(272000))));
    }

    #[test]
    fn a_cut_first_line_and_no_usage_give_none() {
        assert_eq!(last_context("usage\":{\"input_tok\n{\"type\":\"user\"}"), None);
    }

    #[test]
    fn the_estimate() {
        assert_eq!(estimate(600000), 100000);
    }

    #[test]
    fn user_text_rules() {
        assert_eq!(user_text("<command-name>/effort</command-name><command-args>low</command-args>").as_deref(), Some("/effort low"));
        assert_eq!(user_text("<local-command-stdout>x"), None);
        assert_eq!(user_text("[Request interrupted by user for tool use]"), None);
        assert_eq!(user_text("hi").as_deref(), Some("hi"));
    }

    #[test]
    fn run_failure_of_a_synthetic_error() {
        let err = r#"{"type":"assistant","isApiErrorMessage":true,"message":{"model":"<synthetic>","content":[{"type":"text","text":"Not logged in"}]}}"#;
        assert_eq!(run_failure(err).as_deref(), Some("Not logged in"));
        assert_eq!(run_failure(&format!("{err}\n{}", r#"{"type":"assistant","message":{"model":"claude-x","content":[]}}"#)), None);
    }
}
