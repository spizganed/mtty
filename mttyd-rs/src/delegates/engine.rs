//! The delegate engine: the store under ~/.local/share/mtty/delegates, the command of each harness, the run itself.
//! Plain threads and std I/O only: the `mttyd delegate` command (no async runtime) and the daemon both use it.
//! Port of delegates.js.

use regex::Regex;
use serde_json::{Map, Value, json};
use sha1::{Digest, Sha1};
use std::collections::{BTreeMap, HashSet};
use std::io::{BufRead, BufReader, Read, Write};
use std::os::unix::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, channel};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const HARNESSES: &[&str] = &["claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"];
/// The harnesses that run over ACP through `mttyd acp-bridge`.
const ACP: &[&str] = &["codex", "opencode", "antigravity", "hermes"];

pub fn home() -> PathBuf {
    std::env::var("HOME").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from("/root"))
}

pub fn delegates_dir() -> PathBuf {
    home().join(".local/share/mtty/delegates")
}

/// The folder of the mttyd resources: the guides, pi-rpc-bridge.mjs.
pub fn mttyd_dir() -> PathBuf {
    std::env::var("MTTYD_DIR").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from("/opt/mtty/mttyd"))
}

pub fn is_harness(h: &str) -> bool {
    HARNESSES.contains(&h)
}

/// `^[\w-]{1,100}$`
pub fn safe_id(s: &str) -> bool {
    (1..=100).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn safe_model(s: &str) -> bool {
    Regex::new(r"^[\w./:@-]{1,100}(\[1m\])?$").unwrap().is_match(s)
}

fn safe_effort(s: &str) -> bool {
    (1..=12).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_lowercase())
}

fn str_of<'a>(v: &'a Value, k: &str) -> &'a str {
    v.get(k).and_then(Value::as_str).unwrap_or("")
}

// ---------------------------------------------------------------- time

/// An ISO 8601 time with milliseconds, in UTC, as `Date#toISOString` writes it.
pub fn iso(ms: u64) -> String {
    let secs = (ms / 1000) as i64;
    let days = secs.div_euclid(86400);
    let rem = secs.rem_euclid(86400);
    // civil from days (Howard Hinnant)
    let z = days + 719468;
    let era = z.div_euclid(146097);
    let doe = z.rem_euclid(146097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}.{:03}Z", rem / 3600, rem % 3600 / 60, rem % 60, ms % 1000)
}

fn now_ms() -> u64 {
    crate::util::now_ms()
}

fn uuid() -> String {
    let mut b: [u8; 16] = rand::random();
    b[6] = b[6] & 0x0f | 0x40;
    b[8] = b[8] & 0x3f | 0x80;
    let h: String = b.iter().map(|x| format!("{x:02x}")).collect();
    format!("{}-{}-{}-{}-{}", &h[0..8], &h[8..12], &h[12..16], &h[16..20], &h[20..32])
}

// ---------------------------------------------------------------- pure helpers

/// `[mtty-delegate:<id>:<harness>]` markers in a text: (id, harness) pairs.
fn markers(text: &str) -> Vec<(String, String)> {
    let re = Regex::new(r"\[mtty-delegate:(del-[\w-]+):([a-z_]+)\]").unwrap();
    re.captures_iter(text).map(|c| (c[1].to_string(), c[2].to_string())).collect()
}

/// The first marker of a tool output, or None.
pub fn extract_delegate_marker(text: &str) -> Option<(String, String)> {
    markers(text).into_iter().next()
}

/// The state of `delegate_ids_in` between calls: a call reads only the bytes that the file got since the last call.
#[derive(Default)]
pub struct Scan {
    file: Option<PathBuf>,
    off: u64,
    rest: String,
    pub ids: HashSet<String>,
}

fn read_from(file: &Path, off: u64, len: usize) -> Option<Vec<u8>> {
    use std::os::unix::fs::FileExt;
    let f = std::fs::File::open(file).ok()?;
    let mut buf = vec![0u8; len];
    let n = f.read_at(&mut buf, off).ok()?;
    buf.truncate(n);
    Some(buf)
}

/// The ids of the delegates that the chat [file] started: each start writes its marker into a tool result of the chat.
/// The session folder holds the delegates of every chat of the session, so the chat shows only these.
pub fn delegate_ids_in<'a>(file: Option<&Path>, scan: &'a mut Scan) -> &'a HashSet<String> {
    if scan.file.as_deref() != file {
        *scan = Scan { file: file.map(Path::to_path_buf), ..Default::default() };
    }
    let Some(file) = file else { return &scan.ids };
    let Ok(md) = std::fs::metadata(file) else { return &scan.ids };
    let size = md.len();
    if size < scan.off {
        // The file was written again.
        *scan = Scan { file: Some(file.to_path_buf()), ..Default::default() };
    }
    if size == scan.off {
        return &scan.ids;
    }
    let Some(buf) = read_from(file, scan.off, (size - scan.off) as usize) else { return &scan.ids };
    scan.off = size;
    let text = format!("{}{}", scan.rest, String::from_utf8_lossy(&buf));
    for (id, _) in markers(&text) {
        scan.ids.insert(id);
    }
    // A marker cut at the end of this read is found in the next one.
    let n = text.chars().count();
    scan.rest = text.chars().skip(n.saturating_sub(120)).collect();
    &scan.ids
}

#[derive(Debug, PartialEq)]
pub struct BashDelegate {
    pub harness: String,
    pub role: Option<String>,
    pub model: Option<String>,
    pub effort: Option<String>,
}

/// Parses `mtty-delegate <harness> [--role ...] [--model ...] [--effort ...]` from a Bash command line.
pub fn parse_delegate_bash(command: &str) -> Option<BashDelegate> {
    let re = Regex::new(r"(?:^|[;&|(\s])mtty-delegate\s+([a-z_]+)\b([\s\S]*)").unwrap();
    let hit = re.captures(command)?;
    let harness = hit[1].to_lowercase();
    if !is_harness(&harness) {
        return None;
    }
    let rest = hit.get(2).map(|m| m.as_str()).unwrap_or("");
    let flag = |name: &str| -> Option<String> {
        let re = Regex::new(&format!(r#"--{name}(?:=|\s+)(?:"([^"]+)"|'([^']+)'|([^\s;|&]+))"#)).unwrap();
        let m = re.captures(rest)?;
        Some((m.get(1).or(m.get(2)).or(m.get(3)).map(|x| x.as_str()).unwrap_or("")).trim().to_string())
    };
    Some(BashDelegate { harness, role: flag("role"), model: flag("model"), effort: flag("effort") })
}

/// A new safe delegate id.
pub fn new_delegate_id() -> String {
    let b: [u8; 3] = rand::random();
    format!("del-{}-{:02x}{:02x}{:02x}", base36(now_ms()), b[0], b[1], b[2])
}

fn base36(mut n: u64) -> String {
    if n == 0 {
        return "0".into();
    }
    let mut v = Vec::new();
    while n > 0 {
        v.push(b"0123456789abcdefghijklmnopqrstuvwxyz"[(n % 36) as usize]);
        n /= 36;
    }
    v.reverse();
    String::from_utf8(v).unwrap()
}

/// The first 200 chars of the whitespace-normalized prompt: the fallback prefix match.
pub fn prompt_head(prompt: &str) -> String {
    prompt.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(200).collect()
}

/// The 8-char sha1 prefix of the trimmed prompt, for exact tool-call matching.
pub fn prompt_hash(prompt: &str) -> String {
    let s = prompt.trim();
    if s.is_empty() {
        return String::new();
    }
    let d = Sha1::digest(s.as_bytes());
    d.iter().take(4).map(|b| format!("{b:02x}")).collect()
}

// ---------------------------------------------------------------- the command of a harness

pub struct Cmd {
    /// claude, pi or acp
    pub kind: &'static str,
    pub bin: String,
    pub args: Vec<String>,
    pub stdin: String,
    pub env: BTreeMap<String, String>,
    pub source: Option<PathBuf>,
}

#[derive(Default, Clone)]
pub struct CmdOpts {
    pub prompt: String,
    pub model: Option<String>,
    pub effort: Option<String>,
    pub home: Option<PathBuf>,
    /// The folder of this run for the files of the bridge.
    pub work: Option<PathBuf>,
    /// The program instead of the default (tests).
    pub program: Option<String>,
    /// The folder of pi-rpc-bridge.mjs (default: `mttyd_dir()`).
    pub bridge_dir: Option<PathBuf>,
}

/// The env of a chat-only window that a delegate must not take over from its parent.
fn bridge_env(k: &str) -> bool {
    ["MTTY_DELEGATE_", "MTTY_AGY_", "MTTY_ACP_", "MTTY_PI_", "MTTY_CODEX_"].iter().any(|p| k.starts_with(p))
        || matches!(k, "MTTY_TRANSCRIPT_DIR" | "CLAUDECODE" | "CLAUDE_CODE_ENTRYPOINT")
}

/// Builds the command for delegating to [harness]. Each delegate talks a structured protocol, never the text of a TUI:
/// - claude: the real `claude -p --output-format stream-json`; its stdout lines are the transcript.
/// - acp (Antigravity, Hermes, OpenCode, Codex): `mttyd acp-bridge`, the bridge of a chat-only window.
/// - pi (pi, Oh My Pi): pi-rpc-bridge.mjs (kept in Node).
/// Both bridges take stream-json user messages on stdin and send stream events on stdout, as `claude -p` does.
pub fn delegate_command(harness: &str, o: &CmdOpts, env_in: &[(String, String)]) -> Result<Cmd, String> {
    let h = harness.to_lowercase();
    if !is_harness(&h) {
        return Err(format!("Unsupported delegate harness: {harness}"));
    }
    let model = o.model.as_deref().filter(|s| !s.is_empty());
    let effort = o.effort.as_deref().filter(|s| !s.is_empty());
    if let Some(m) = model {
        if !safe_model(m) {
            return Err(format!("Invalid model: {m}"));
        }
    }
    if let Some(e) = effort {
        if !safe_effort(e) {
            return Err(format!("Invalid effort: {e}"));
        }
    }
    let text = o.prompt.trim();
    if text.is_empty() {
        return Err("Prompt is empty".into());
    }
    let home = o.home.clone().unwrap_or_else(home);
    let conf = home.join(".config/mtty");
    let mut env: BTreeMap<String, String> = env_in.iter().filter(|(k, _)| !bridge_env(k)).cloned().collect();
    let path = env_in.iter().find(|(k, _)| k == "PATH").map(|(_, v)| v.as_str()).unwrap_or("");
    env.insert("PATH".into(), format!("{}:{}:{path}", home.join(".local/bin").display(), home.join(".opencode/bin").display()));
    let level = effort.filter(|e| *e != "default");
    let user_line = format!("{}\n", json!({ "type": "user", "message": { "role": "user", "content": [{ "type": "text", "text": text }] } }));

    if h == "claude" {
        let mut args: Vec<String> = ["-p", "--output-format", "stream-json", "--verbose", "--permission-mode", "bypassPermissions"].map(String::from).into();
        if let Some(m) = model {
            args.extend(["--model".into(), m.into()]);
        }
        if let Some(l) = level {
            args.extend(["--effort".into(), l.into()]);
        }
        env.insert("IS_SANDBOX".into(), "1".into());
        env.insert("DISABLE_AUTOUPDATER".into(), "1".into());
        return Ok(Cmd { kind: "claude", bin: o.program.clone().unwrap_or_else(|| "claude".into()), args, stdin: text.into(), env, source: None });
    }
    let work = o.work.clone().ok_or("No work folder for the delegate")?;

    if h == "pi" || h == "pimono" {
        let script = o.program.clone().unwrap_or_else(|| conf.join(if h == "pi" { "omp.sh" } else { "pimono.sh" }).display().to_string());
        if !Path::new(&script).exists() {
            return Err(format!("{} is not set up: {script} is missing. Open it once in mtty.", if h == "pi" { "Oh My Pi" } else { "pi" }));
        }
        let source = work.join("pi");
        env.insert("MTTY_PI_SCRIPT".into(), script);
        env.insert("MTTY_PI_SESSIONS".into(), source.display().to_string());
        env.insert("MTTY_TRANSCRIPT_DIR".into(), work.join("notes").display().to_string());
        if let Some(m) = model {
            env.insert("MTTY_PI_MODEL".into(), m.into());
        }
        if let Some(l) = level {
            env.insert("MTTY_PI_THINKING".into(), l.into());
        }
        return Ok(Cmd { kind: "pi", bin: "node".into(), args: vec![o.bridge_dir.clone().unwrap_or_else(mttyd_dir).join("pi-rpc-bridge.mjs").display().to_string()], stdin: user_line, env, source: Some(source) });
    }

    if !ACP.contains(&h.as_str()) {
        return Err(format!("Unsupported delegate harness: {harness}"));
    }
    for (k, v) in [
        ("MTTY_ACP_AGENT", h.clone()),
        ("MTTY_TRANSCRIPT_DIR", work.display().to_string()),
        ("MTTY_AGY_MODELS", work.join("models.json").display().to_string()),
        // No one answers a permission question of a delegate: the bridge allows each action.
        ("MTTY_AGY_MODE", "bypass".into()),
    ] {
        env.insert(k.into(), v);
    }
    if let Some(p) = &o.program {
        env.insert("MTTY_AGY_COMMAND".into(), p.clone());
    }
    if let Some(m) = model {
        env.insert("MTTY_AGY_MODEL".into(), m.into());
    }
    if let Some(l) = level {
        env.insert("MTTY_AGY_EFFORT".into(), l.into());
    }
    let exe = std::env::current_exe().map(|p| p.display().to_string()).unwrap_or_else(|_| "mttyd".into());
    Ok(Cmd { kind: "acp", bin: exe, args: vec!["acp-bridge".into()], stdin: user_line, env, source: Some(work) })
}

// ---------------------------------------------------------------- transcript lines

fn mk_line(cwd: &str, typ: &str, message: Value, ts: Option<String>) -> Value {
    json!({ "timestamp": ts.unwrap_or_else(|| iso(now_ms())), "isSidechain": false, "type": typ, "uuid": uuid(), "cwd": cwd, "message": message })
}

fn text_of_blocks(c: &Value) -> String {
    match c {
        Value::Array(a) => a.iter().filter(|b| b.get("type").and_then(Value::as_str) == Some("text")).map(|b| str_of(b, "text")).collect::<Vec<_>>().join("\n").trim().to_string(),
        Value::String(s) => s.trim().to_string(),
        _ => String::new(),
    }
}

/// One stdout line of `claude -p --output-format stream-json`: the transcript lines, the reply, the model.
#[derive(Default, Debug)]
pub struct StreamLine {
    pub lines: Vec<Value>,
    pub reply: Option<String>,
    pub model: Option<String>,
}

pub fn claude_stream_line(raw: &str) -> StreamLine {
    let Ok(obj) = serde_json::from_str::<Value>(raw.trim()) else { return StreamLine::default() };
    if !obj.is_object() {
        return StreamLine::default();
    }
    let typ = str_of(&obj, "type");
    if typ == "assistant" || typ == "user" {
        let reply = if typ == "assistant" { text_of_blocks(&obj["message"]["content"]) } else { String::new() };
        let model = obj["message"].get("model").and_then(Value::as_str).filter(|s| !s.is_empty()).map(String::from);
        return StreamLine { lines: vec![obj], reply: Some(reply).filter(|r| !r.is_empty()), model };
    }
    if typ == "system" && str_of(&obj, "subtype") == "init" && !str_of(&obj, "model").is_empty() {
        return StreamLine { model: Some(str_of(&obj, "model").into()), ..Default::default() };
    }
    if typ == "result" {
        if let Some(r) = obj.get("result").and_then(Value::as_str).map(str::trim).filter(|r| !r.is_empty()) {
            return StreamLine { reply: Some(r.into()), ..Default::default() };
        }
    }
    StreamLine::default()
}

/// The app name of a pi tool (the `pi` row of tools.js).
fn pi_tool_name(name: &str) -> String {
    match name.to_lowercase().as_str() {
        "bash" => "Bash",
        "read" => "Read",
        "write" => "Write",
        "edit" => "Edit",
        "find" => "Glob",
        "grep" => "Grep",
        "ls" => "LS",
        "task" => "Task",
        _ => return name.to_string(),
    }
    .to_string()
}

/// The input of a tool in the field names of the app cards: file_path, old_string, new_string.
fn tool_input(app_name: &str, input: &Value) -> Value {
    let mut out = input.as_object().cloned().unwrap_or_default();
    if ["Read", "Write", "Edit"].contains(&app_name) && !out.contains_key("file_path") {
        if let Some(p) = out.shift_remove("path") {
            out.insert("file_path".into(), p);
        }
    }
    for (new, old) in [("old_string", "oldString"), ("new_string", "newString")] {
        if !out.contains_key(new) {
            if let Some(v) = out.shift_remove(old) {
                out.insert(new.into(), v);
            }
        }
    }
    Value::Object(out)
}

/// One line of a pi session file as Claude-format transcript lines: a user message, an assistant message (text, thinking,
/// tool calls; the usage in Claude names) or a tool result.
pub fn pi_session_lines(raw: &str, cwd: &str) -> Vec<Value> {
    let Ok(e) = serde_json::from_str::<Value>(raw.trim()) else { return vec![] };
    if str_of(&e, "type") != "message" {
        return vec![];
    }
    let m = &e["message"];
    if !m.is_object() {
        return vec![];
    }
    let ts = match (e.get("timestamp"), m.get("timestamp")) {
        (Some(Value::String(s)), _) if !s.is_empty() => Some(s.clone()),
        (_, Some(Value::Number(n))) => n.as_u64().map(iso),
        (_, Some(Value::String(s))) => Some(s.clone()),
        _ => None,
    };
    let blocks: Vec<Value> = match &m["content"] {
        Value::String(s) => vec![json!({ "type": "text", "text": s })],
        Value::Array(a) => a.clone(),
        _ => vec![],
    };
    let role = str_of(m, "role");
    if role == "user" {
        let text = blocks.iter().filter(|b| str_of(b, "type") == "text").map(|b| str_of(b, "text")).collect::<Vec<_>>().join("\n");
        return if text.trim().is_empty() { vec![] } else { vec![mk_line(cwd, "user", json!({ "role": "user", "content": text }), ts)] };
    }
    if role == "toolResult" {
        let text = blocks.iter().map(|b| if str_of(b, "type") == "text" { str_of(b, "text").to_string() } else { format!("[{}]", str_of(b, "type")) }).collect::<Vec<_>>().join("\n");
        let body: String = text.chars().take(8000).collect();
        let msg = json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": m.get("toolCallId").cloned().unwrap_or(Value::Null), "content": body, "is_error": m.get("isError").map(is_truthy).unwrap_or(false) }] });
        return vec![mk_line(cwd, "user", msg, ts)];
    }
    if role != "assistant" {
        return vec![];
    }
    let mut content = Vec::new();
    for b in &blocks {
        match str_of(b, "type") {
            "text" if !str_of(b, "text").trim().is_empty() => content.push(json!({ "type": "text", "text": str_of(b, "text") })),
            "thinking" if !str_of(b, "thinking").trim().is_empty() => content.push(json!({ "type": "thinking", "thinking": str_of(b, "thinking") })),
            "toolCall" => {
                let name = pi_tool_name(Some(str_of(b, "name")).filter(|n| !n.is_empty()).unwrap_or("Tool"));
                let input = tool_input(&name, b.get("arguments").unwrap_or(&json!({})));
                content.push(json!({ "type": "tool_use", "id": b.get("id").cloned().unwrap_or(Value::Null), "name": name, "input": input }));
            }
            _ => {}
        }
    }
    if str_of(m, "stopReason") == "error" && !str_of(m, "errorMessage").is_empty() {
        content.push(json!({ "type": "text", "text": format!("Error: {}", str_of(m, "errorMessage")) }));
    }
    if content.is_empty() {
        return vec![];
    }
    let mut msg = Map::new();
    msg.insert("role".into(), json!("assistant"));
    if !str_of(m, "model").is_empty() {
        msg.insert("model".into(), json!(str_of(m, "model")));
    }
    msg.insert("content".into(), Value::Array(content));
    if let Some(u) = m.get("usage").filter(|u| u.is_object()) {
        let n = |k: &str| u.get(k).and_then(Value::as_u64).unwrap_or(0);
        msg.insert("usage".into(), json!({ "input_tokens": n("input"), "cache_read_input_tokens": n("cacheRead"), "cache_creation_input_tokens": n("cacheWrite"), "output_tokens": n("output") }));
    }
    vec![mk_line(cwd, "assistant", Value::Object(msg), ts)]
}

/// JavaScript truthiness of a JSON value.
pub fn is_truthy(v: &Value) -> bool {
    match v {
        Value::Null => false,
        Value::Bool(b) => *b,
        Value::Number(n) => n.as_f64().map(|f| f != 0.0 && !f.is_nan()).unwrap_or(true),
        Value::String(s) => !s.is_empty(),
        _ => true,
    }
}

// ---------------------------------------------------------------- the transcript tail of a bridge

/// The newest .jsonl file in [dir] and its subfolders (not a pi subagent file: <chat>/<agent>.jsonl next to <chat>.jsonl).
fn newest_jsonl(dir: &Path) -> Option<PathBuf> {
    fn walk(d: &Path, depth: u32, best: &mut Option<(PathBuf, std::time::SystemTime)>) {
        let Ok(rd) = std::fs::read_dir(d) else { return };
        for e in rd.filter_map(|e| e.ok()) {
            let path = e.path();
            let Ok(md) = std::fs::metadata(&path) else { continue };
            let name = e.file_name().to_string_lossy().into_owned();
            if md.is_dir() && depth < 1 {
                walk(&path, depth + 1, best);
            } else if name.ends_with(".jsonl") {
                let parent = path.parent().map(|p| PathBuf::from(format!("{}.jsonl", p.display())));
                if parent.is_some_and(|p| p.exists()) {
                    continue;
                }
                let m = md.modified().unwrap_or(std::time::UNIX_EPOCH);
                if best.as_ref().is_none_or(|b| m > b.1) {
                    *best = Some((path, m));
                }
            }
        }
    }
    let mut best = None;
    walk(dir, 0, &mut best);
    best.map(|b| b.0)
}

#[derive(Default)]
struct Tail {
    file: Option<PathBuf>,
    off: u64,
    rest: String,
}

/// The complete lines that the newest .jsonl file in [dir] got since the last call.
fn jsonl_tail(dir: &Path, t: &mut Tail) -> Vec<String> {
    let Some(file) = newest_jsonl(dir) else { return vec![] };
    if t.file.as_ref() != Some(&file) {
        *t = Tail { file: Some(file.clone()), ..Default::default() };
    }
    let Ok(md) = std::fs::metadata(&file) else { return vec![] };
    let size = md.len();
    if size <= t.off {
        return vec![];
    }
    let Some(buf) = read_from(&file, t.off, (size - t.off) as usize) else { return vec![] };
    t.off = size;
    let text = format!("{}{}", t.rest, String::from_utf8_lossy(&buf));
    let mut lines: Vec<&str> = text.split('\n').collect();
    t.rest = lines.pop().unwrap_or("").to_string();
    lines.into_iter().filter(|l| !l.is_empty()).map(String::from).collect()
}

// ---------------------------------------------------------------- process groups

fn group_alive(pid: i32) -> bool {
    unsafe { libc::kill(-pid, 0) == 0 || *libc::__errno_location() == libc::EPERM }
}

pub fn pid_alive(pid: i64) -> bool {
    if pid <= 0 || pid > i32::MAX as i64 {
        return false;
    }
    unsafe { libc::kill(pid as i32, 0) == 0 || *libc::__errno_location() == libc::EPERM }
}

/// Stops the process group [pid] (a delegate runs as the leader of its own group): SIGTERM to the group, then SIGKILL to
/// what is left after [grace_ms]. So the tool commands and MCP servers of the agent end too. A pid that leads no group
/// gets the signals alone. Returns when the group is gone or got SIGKILL; false when the pid was not found.
pub fn kill_group(pid: i64, grace_ms: u64) -> bool {
    if pid <= 1 || pid > i32::MAX as i64 {
        return false;
    }
    let pid = pid as i32;
    let mut target = -pid;
    unsafe {
        if libc::kill(target, libc::SIGTERM) != 0 {
            target = pid;
            if libc::kill(pid, libc::SIGTERM) != 0 {
                return false;
            }
        }
    }
    let alive = |t: i32| if t < 0 { group_alive(pid) } else { pid_alive(pid as i64) };
    let t0 = Instant::now();
    loop {
        if !alive(target) {
            return true;
        }
        if t0.elapsed() >= Duration::from_millis(grace_ms) {
            unsafe { libc::kill(target, libc::SIGKILL) };
            return true;
        }
        std::thread::sleep(Duration::from_millis(50));
    }
}

// ---------------------------------------------------------------- the run

pub struct RunOpts {
    pub session: String,
    pub id: String,
    pub harness: String,
    pub prompt: String,
    pub role: String,
    pub model: Option<String>,
    pub effort: Option<String>,
    pub cwd: String,
    pub root: PathBuf,
    pub program: Option<String>,
    pub bridge_dir: Option<PathBuf>,
    pub grace_ms: u64,
}

impl RunOpts {
    pub fn new(session: &str, id: &str, harness: &str, prompt: &str, cwd: &str) -> RunOpts {
        RunOpts { session: session.into(), id: id.into(), harness: harness.into(), prompt: prompt.into(), role: String::new(), model: None, effort: None, cwd: cwd.into(), root: delegates_dir(), program: None, bridge_dir: None, grace_ms: 2000 }
    }
}

#[derive(Debug, Clone)]
pub struct Outcome {
    pub code: i32,
    pub reply: String,
    pub error: Option<String>,
}

pub struct Run {
    pub pid: i32,
    stopping: Arc<AtomicBool>,
    grace_ms: u64,
    pub done: Receiver<Outcome>,
}

impl Run {
    /// Ends the agent with its group. Once.
    pub fn stop(&self) {
        if !self.stopping.swap(true, Ordering::SeqCst) {
            let (pid, grace) = (self.pid as i64, self.grace_ms);
            std::thread::spawn(move || {
                kill_group(pid, grace);
            });
        }
    }

    pub fn wait(&self) -> Outcome {
        self.done.recv().unwrap_or(Outcome { code: 1, reply: String::new(), error: Some("the run ended without an outcome".into()) })
    }
}

#[derive(Default)]
struct St {
    meta: Value,
    reply: String,
    live: String,
    live_last: String,
    stderr: String,
    /// Some(error) once the agent sent its result.
    outcome: Option<Option<String>>,
    prompt_seen: bool,
    tail: Tail,
}

struct Shared {
    st: Mutex<St>,
    session: String,
    root: PathBuf,
    cwd: String,
    prompt: String,
    log_file: PathBuf,
    source: Option<PathBuf>,
    kind: &'static str,
}

impl Shared {
    fn append(&self, lines: &[Value]) {
        if lines.is_empty() {
            return;
        }
        let text: String = lines.iter().map(|l| format!("{l}\n")).collect();
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(&self.log_file) {
            let _ = f.write_all(text.as_bytes());
        }
    }

    fn set_model(&self, st: &mut St, m: &str) {
        if !m.is_empty() && st.meta.get("model").and_then(Value::as_str) != Some(m) {
            st.meta["model"] = json!(m);
            save_delegate_meta(&self.session, &st.meta, &self.root);
        }
    }

    /// Reads what the bridge wrote to its transcript since the last call into the log.
    fn pull(&self) {
        let Some(src) = &self.source else { return };
        let mut st = self.st.lock().unwrap();
        let raws = jsonl_tail(src, &mut st.tail);
        let mut lines = Vec::new();
        for raw in raws {
            if self.kind == "pi" {
                lines.extend(pi_session_lines(&raw, &self.cwd));
            } else if let Ok(v) = serde_json::from_str::<Value>(&raw) {
                lines.push(v);
            }
        }
        let mut kept = Vec::new();
        for l in lines {
            // The bridge writes the prompt into its transcript as well: the log has it already.
            if !st.prompt_seen && str_of(&l, "type") == "user" && l["message"]["content"].as_str().is_some_and(|c| c.trim() == self.prompt.trim()) {
                st.prompt_seen = true;
                continue;
            }
            if matches!(str_of(&l, "type"), "user" | "assistant") {
                kept.push(l);
            }
        }
        for l in &kept {
            if str_of(l, "type") != "assistant" {
                continue;
            }
            let t = text_of_blocks(&l["message"]["content"]);
            if !t.is_empty() {
                st.reply = t;
            }
            if let Some(m) = l["message"].get("model").and_then(Value::as_str) {
                self.set_model(&mut st, m);
            }
        }
        self.append(&kept);
    }
}

/// Runs one delegate: writes its metadata and transcript to [root]/<session>/<id>.{meta.json,jsonl} while it works.
/// The agent runs in its own process group: `stop` (and `stop_delegate`) end it with its children.
pub fn run_delegate(o: RunOpts) -> Result<Run, String> {
    let dir = o.root.join(&o.session);
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let log_file = dir.join(format!("{}.jsonl", o.id));
    let work = dir.join(format!("{}.run", o.id));
    let env_in: Vec<(String, String)> = std::env::vars().collect();
    let cmd = delegate_command(&o.harness, &CmdOpts { prompt: o.prompt.clone(), model: o.model.clone(), effort: o.effort.clone(), home: None, work: Some(work), program: o.program.clone(), bridge_dir: o.bridge_dir.clone() }, &env_in)?;
    if let Some(s) = &cmd.source {
        std::fs::create_dir_all(s).map_err(|e| e.to_string())?;
    }
    let first_line: String = o.prompt.split('\n').next().unwrap_or("").chars().take(60).collect();
    let meta = json!({
        "id": o.id, "session": o.session, "harness": o.harness, "role": if o.role.is_empty() { first_line } else { o.role.clone() },
        // Start of normalized prompt + sha1 prefix: matches parent tool_use while running or after MCP timeout.
        "head": prompt_head(&o.prompt), "promptHash": prompt_hash(&o.prompt),
        "model": o.model, "effort": o.effort, "cwd": o.cwd,
        "done": false, "error": null, "startedAt": now_ms(), "endedAt": null, "pid": std::process::id(), "result": "",
    });
    save_delegate_meta(&o.session, &meta, &o.root);
    let sh = Arc::new(Shared {
        st: Mutex::new(St { meta, ..Default::default() }),
        session: o.session.clone(),
        root: o.root.clone(),
        cwd: o.cwd.clone(),
        prompt: o.prompt.clone(),
        log_file,
        source: cmd.source.clone(),
        kind: cmd.kind,
    });
    // First bubble in SubagentScreen is the delegated task prompt.
    sh.append(&[mk_line(&o.cwd, "user", json!({ "role": "user", "content": o.prompt }), None)]);

    let mut c = Command::new(&cmd.bin);
    c.args(&cmd.args).current_dir(&o.cwd).env_clear().envs(&cmd.env).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped()).process_group(0);
    // A spawn error ends the run with that error, as in Node (the 'error' event).
    let (tx, rx) = channel();
    let stopping = Arc::new(AtomicBool::new(false));
    let mut child = match c.spawn() {
        Ok(c) => c,
        Err(e) => {
            let msg = e.to_string();
            let mut st = sh.st.lock().unwrap();
            if let Some(m) = st.meta.as_object_mut() {
                m.extend([("done".to_string(), json!(true)), ("endedAt".into(), json!(now_ms())), ("error".into(), json!(msg.clone()))]);
            }
            save_delegate_meta(&o.session, &st.meta, &o.root);
            let _ = tx.send(Outcome { code: 1, reply: String::new(), error: Some(msg) });
            return Ok(Run { pid: std::process::id() as i32, stopping, grace_ms: o.grace_ms, done: rx });
        }
    };
    let ch = &mut child;
    let pid = ch.id() as i32;
    {
        let mut st = sh.st.lock().unwrap();
        st.meta["pid"] = json!(pid);
        save_delegate_meta(&o.session, &st.meta, &o.root);
    }
    let stdin = Arc::new(Mutex::new(ch.stdin.take()));
    if let Some(w) = stdin.lock().unwrap().as_mut() {
        let _ = w.write_all(cmd.stdin.as_bytes());
    }
    if cmd.kind == "claude" {
        stdin.lock().unwrap().take();
    }
    let run = Run { pid, stopping: stopping.clone(), grace_ms: o.grace_ms, done: rx };
    let finished = Arc::new(AtomicBool::new(false));
    if sh.source.is_some() {
        let (sh, finished) = (sh.clone(), finished.clone());
        std::thread::spawn(move || {
            while !finished.load(Ordering::SeqCst) {
                for _ in 0..7 {
                    std::thread::sleep(Duration::from_millis(100));
                    if finished.load(Ordering::SeqCst) {
                        return;
                    }
                }
                sh.pull();
            }
        });
    }
    // stderr: the last 4000 chars.
    let mut err = ch.stderr.take().unwrap();
    let err_sh = sh.clone();
    let t_err = std::thread::spawn(move || {
        let mut buf = [0u8; 4096];
        while let Ok(n) = err.read(&mut buf) {
            if n == 0 {
                break;
            }
            let mut st = err_sh.st.lock().unwrap();
            st.stderr.push_str(&String::from_utf8_lossy(&buf[..n]));
            let len = st.stderr.chars().count();
            if len > 4000 {
                st.stderr = st.stderr.chars().skip(len - 4000).collect();
            }
        }
    });
    let out = ch.stdout.take().unwrap();
    let (out_sh, out_stdin, out_stop, grace) = (sh.clone(), stdin.clone(), stopping.clone(), o.grace_ms);
    let t_out = std::thread::spawn(move || {
        for line in BufReader::new(out).split(b'\n').map_while(Result::ok) {
            let line = String::from_utf8_lossy(&line).into_owned();
            out_sh_line(&out_sh, &out_stdin, &out_stop, grace, pid, &line);
        }
    });
    let (done_sh, done_stop) = (sh.clone(), finished.clone());
    let kind = cmd.kind;
    let session = o.session.clone();
    let id = o.id.clone();
    let root = o.root.clone();
    std::thread::spawn(move || {
        let status = child.wait();
        let _ = t_out.join();
        let _ = t_err.join();
        done_stop.store(true, Ordering::SeqCst);
        use std::os::unix::process::ExitStatusExt;
        let (code, signal) = match status {
            Ok(s) => (s.code(), s.signal()),
            Err(_) => (Some(1), None),
        };
        done_sh.pull();
        let mut st = done_sh.st.lock().unwrap();
        if st.reply.is_empty() {
            st.reply = if !st.live.trim().is_empty() { st.live.trim().to_string() } else { st.live_last.trim().to_string() };
        }
        let last_err = || signal.map(|s| format!("Killed ({})", signal_name(s))).unwrap_or_else(|| st.stderr.trim().split('\n').next_back().filter(|l| !l.is_empty()).map(String::from).unwrap_or_else(|| format!("Exit {}", code.map(|c| c.to_string()).unwrap_or("null".into()))));
        let mut error: Option<String> = None;
        if let Some(o) = &st.outcome {
            error = o.clone();
        } else if kind == "claude" && code != Some(0) {
            error = Some(last_err());
        } else if kind != "claude" {
            error = Some(last_err());
        }
        // stopDelegate wrote its own reason first: keep it.
        let disk = crate::util::read_json(&root.join(&session).join(format!("{id}.meta.json")));
        let disk_done = disk.get("done").is_some_and(is_truthy);
        if disk_done && disk.get("error").is_some_and(is_truthy) {
            error = disk.get("error").and_then(Value::as_str).map(String::from);
        }
        let ended = if disk_done && disk.get("endedAt").is_some_and(is_truthy) { disk["endedAt"].clone() } else { json!(now_ms()) };
        let model = match st.meta.get("model") {
            Some(m) if is_truthy(m) => m.clone(),
            _ => disk.get("model").filter(|m| is_truthy(m)).cloned().unwrap_or(Value::Null),
        };
        let result: String = st.reply.chars().take(4000).collect();
        let reply = st.reply.clone();
        st.meta["done"] = json!(true);
        st.meta["endedAt"] = ended;
        st.meta["result"] = json!(result);
        st.meta["error"] = json!(error);
        st.meta["model"] = model;
        save_delegate_meta(&session, &st.meta, &root);
        let c = if error.is_some() { if kind == "claude" && code.unwrap_or(0) != 0 { code.unwrap_or(1) } else { 1 } } else { 0 };
        let _ = tx.send(Outcome { code: c, reply, error });
    });
    Ok(run)
}

fn signal_name(s: i32) -> String {
    match s {
        1 => "SIGHUP".into(),
        2 => "SIGINT".into(),
        9 => "SIGKILL".into(),
        15 => "SIGTERM".into(),
        n => format!("SIG{n}"),
    }
}

/// One stdout line of the agent.
fn out_sh_line(sh: &Arc<Shared>, stdin: &Arc<Mutex<Option<std::process::ChildStdin>>>, stopping: &Arc<AtomicBool>, grace: u64, pid: i32, line: &str) {
    if sh.kind == "claude" {
        let p = claude_stream_line(line);
        let mut st = sh.st.lock().unwrap();
        if let Some(m) = &p.model {
            sh.set_model(&mut st, m);
        }
        if let Some(r) = p.reply {
            st.reply = r;
        }
        drop(st);
        sh.append(&p.lines);
        return;
    }
    let Ok(o) = serde_json::from_str::<Value>(line) else { return };
    if !o.is_object() {
        return;
    }
    let typ = str_of(&o, "type");
    {
        let mut st = sh.st.lock().unwrap();
        if typ == "system" && !str_of(&o, "model").is_empty() {
            sh.set_model(&mut st, str_of(&o, "model"));
        }
        // The live text: the reply when the transcript has none (pi writes its session file on its own schedule).
        if typ == "stream_event" && str_of(&o["event"], "type") == "content_block_start" {
            if !st.live.trim().is_empty() {
                st.live_last = std::mem::take(&mut st.live);
            }
            st.live.clear();
        }
        if typ == "stream_event" && str_of(&o["event"]["delta"], "type") == "text_delta" {
            st.live.push_str(str_of(&o["event"]["delta"], "text"));
        }
    }
    // A question of the agent (a pi extension dialog, a permission): no one is there to answer it.
    if typ == "control_request" && o.get("request_id").is_some_and(|v| !v.is_null()) {
        let r = json!({ "type": "control_response", "response": { "request_id": o["request_id"], "response": { "behavior": "deny", "message": "A delegate cannot ask the user." } } });
        if let Some(w) = stdin.lock().unwrap().as_mut() {
            let _ = w.write_all(format!("{r}\n").as_bytes());
        }
    }
    if typ == "result" {
        let first = {
            let mut st = sh.st.lock().unwrap();
            if st.outcome.is_none() {
                let err = if o.get("is_error").is_some_and(is_truthy) { Some(Some(str_of(&o, "result").trim().to_string()).filter(|s| !s.is_empty()).unwrap_or_else(|| "Error".into())) } else { None };
                st.outcome = Some(err);
                true
            } else {
                false
            }
        };
        if first {
            sh.pull();
            // One task, one turn: the bridge and the agent end with their group.
            if !stopping.swap(true, Ordering::SeqCst) {
                std::thread::spawn(move || {
                    kill_group(pid as i64, grace);
                });
            }
        }
    }
}

// ---------------------------------------------------------------- the store

/// Lists all delegate runs of [session] (newest first). A dead pid is marked done.
pub fn list_delegates(session: &str, root: &Path) -> Vec<Value> {
    if !safe_id(session) {
        return vec![];
    }
    let dir = root.join(session);
    let Ok(rd) = std::fs::read_dir(&dir) else { return vec![] };
    let mut out = Vec::new();
    for e in rd.filter_map(|e| e.ok()) {
        let name = e.file_name().to_string_lossy().into_owned();
        if !name.ends_with(".meta.json") {
            continue;
        }
        let mut m = crate::util::read_json(&dir.join(&name));
        if !m.is_object() || !m.get("id").is_some_and(is_truthy) {
            continue;
        }
        mark_dead(&mut m, &dir.join(&name));
        out.push(m);
    }
    out.sort_by_key(|m| std::cmp::Reverse(m.get("startedAt").and_then(Value::as_u64).unwrap_or(0)));
    out
}

/// A meta whose process is gone is done.
fn mark_dead(m: &mut Value, path: &Path) {
    let done = m.get("done").is_some_and(is_truthy);
    let pid = m.get("pid").and_then(Value::as_i64).unwrap_or(0);
    if !done && pid != 0 && !pid_alive(pid) {
        m["done"] = json!(true);
        if !m.get("endedAt").is_some_and(is_truthy) {
            m["endedAt"] = json!(now_ms());
        }
        let _ = crate::util::write_atomic(path, m.to_string().as_bytes());
    }
}

/// The numbers of one Claude Code subagent, from its transcript lines. A reply (message.id) can come several times: count it once.
pub fn subagent_stats(text: &str) -> Value {
    let mut order: Vec<String> = Vec::new();
    let mut replies: std::collections::HashMap<String, (Value, Value, Option<u64>)> = Default::default();
    let (mut started, mut ended, mut tool_calls) = (None::<u64>, None::<u64>, 0u64);
    let parse_ts = |s: &str| -> Option<u64> { parse_iso(s) };
    for line in text.split('\n') {
        if line.is_empty() {
            continue;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { continue };
        let t = e.get("timestamp").and_then(Value::as_str).and_then(parse_ts);
        if let Some(t) = t {
            started.get_or_insert(t);
            ended = Some(t);
        }
        if str_of(&e, "type") != "assistant" || !e["message"].get("usage").is_some_and(is_truthy) {
            continue;
        }
        if let Some(c) = e["message"]["content"].as_array() {
            tool_calls += c.iter().filter(|b| str_of(b, "type") == "tool_use").count() as u64;
        }
        let key = e["message"].get("id").filter(|v| is_truthy(v)).or(e.get("uuid")).map(|v| v.to_string()).unwrap_or_default();
        if !replies.contains_key(&key) {
            order.push(key.clone());
        }
        replies.insert(key, (e["message"].get("model").cloned().unwrap_or(Value::Null), e["message"]["usage"].clone(), t));
    }
    let n = |u: &Value, k: &str| u.get(k).and_then(Value::as_u64).unwrap_or(0);
    let (mut input, mut output, mut cache_read, mut cache_write) = (0, 0, 0, 0);
    for k in &order {
        let u = &replies[k].1;
        input += n(u, "input_tokens");
        output += n(u, "output_tokens");
        cache_read += n(u, "cache_read_input_tokens");
        cache_write += n(u, "cache_creation_input_tokens");
    }
    let mut s = Map::new();
    s.insert("turns".into(), json!(order.len()));
    s.insert("toolCalls".into(), json!(tool_calls));
    s.insert("input".into(), json!(input));
    s.insert("output".into(), json!(output));
    s.insert("cacheRead".into(), json!(cache_read));
    s.insert("cacheWrite".into(), json!(cache_write));
    if let Some(last) = order.last().map(|k| &replies[k]) {
        let u = &last.1;
        if is_truthy(&last.0) {
            s.insert("model".into(), last.0.clone());
        }
        let used = n(u, "input_tokens") + n(u, "cache_read_input_tokens") + n(u, "cache_creation_input_tokens");
        s.insert("contextUsed".into(), json!(used));
        if used > 0 {
            if let Some(at) = last.2 {
                let one_h = u["cache_creation"].get("ephemeral_1h_input_tokens").and_then(Value::as_u64).unwrap_or(0) > 0;
                s.insert("cacheTtl".into(), json!(if one_h { "1h" } else { "5m" }));
                s.insert("cacheAt".into(), json!(at));
            }
        }
    }
    if let Some(st) = started {
        s.insert("startedAt".into(), json!(st));
        s.insert("endedAt".into(), json!(ended));
    }
    Value::Object(s)
}

/// `Date.parse` of an ISO 8601 time (UTC or an offset); None when it does not parse.
pub fn parse_iso(s: &str) -> Option<u64> {
    let re = Regex::new(r"^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?)?\s*(Z|[+-]\d{2}:?\d{2})?$").unwrap();
    let c = re.captures(s.trim())?;
    let g = |i: usize| c.get(i).and_then(|m| m.as_str().parse::<i64>().ok()).unwrap_or(0);
    let (y, mo, d) = (g(1), g(2), g(3));
    let y2 = if mo <= 2 { y - 1 } else { y };
    let era = y2.div_euclid(400);
    let yoe = y2.rem_euclid(400);
    let doy = (153 * (if mo > 2 { mo - 3 } else { mo + 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146097 + doe - 719468;
    let frac = c.get(7).map(|m| format!("{:0<3}", &m.as_str()[..m.as_str().len().min(3)]).parse::<i64>().unwrap_or(0)).unwrap_or(0);
    let mut ms = ((days * 24 + g(4)) * 60 + g(5)) * 60 * 1000 + g(6) * 1000 + frac;
    if let Some(z) = c.get(8).map(|m| m.as_str()).filter(|z| *z != "Z") {
        let sign = if z.starts_with('-') { -1 } else { 1 };
        let digits: String = z.chars().filter(|c| c.is_ascii_digit()).collect();
        let off = digits[..2].parse::<i64>().unwrap_or(0) * 60 + digits[2..].parse::<i64>().unwrap_or(0);
        ms -= sign * off * 60_000;
    }
    u64::try_from(ms).ok()
}

/// The steps and stats of one delegate [id] in [session], parsed line by line with [parse_lines]. None when not found.
pub fn delegate_steps(session: &str, id: &str, parse_lines: &dyn Fn(&str) -> Vec<Value>, root: &Path) -> Option<Value> {
    if !safe_id(session) || !safe_id(id) {
        return None;
    }
    let dir = root.join(session);
    let meta_path = dir.join(format!("{id}.meta.json"));
    if !meta_path.exists() {
        return None;
    }
    let mut meta = std::fs::read(&meta_path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok())?;
    mark_dead(&mut meta, &meta_path);
    let raw = std::fs::read_to_string(dir.join(format!("{id}.jsonl"))).unwrap_or_default();
    let items: Vec<Value> = if raw.is_empty() { vec![] } else { raw.split('\n').filter(|l| !l.is_empty()).flat_map(parse_lines).collect() };
    let mut stats = subagent_stats(&raw);
    let meta_model = meta.get("model").filter(|m| is_truthy(m)).cloned();
    if !stats.get("model").is_some_and(is_truthy) {
        if let Some(m) = &meta_model {
            stats["model"] = m.clone();
        }
    }
    let harness = meta.get("harness").filter(|h| is_truthy(h)).cloned().unwrap_or(Value::Null);
    let title = meta.get("role").filter(|r| is_truthy(r)).cloned().unwrap_or_else(|| json!(harness.as_str().unwrap_or("Subagent")));
    Some(json!({
        "found": true,
        "title": title,
        "harness": harness,
        "model": stats.get("model").filter(|m| is_truthy(m)).cloned().or(meta_model).unwrap_or(Value::Null),
        "effort": meta.get("effort").filter(|e| is_truthy(e)).cloned().unwrap_or(Value::Null),
        "done": meta.get("done").is_some_and(is_truthy),
        "delegateId": meta["id"],
        "items": items,
        "stats": stats,
    }))
}

fn result_text_of(c: &Value) -> String {
    match c {
        Value::String(s) => s.clone(),
        Value::Array(a) => a.iter().map(|b| match b {
            Value::String(s) => s.clone(),
            _ => str_of(b, "text").to_string(),
        }).collect::<Vec<_>>().join("\n"),
        _ => String::new(),
    }
}

/// The `tool_result` marker and the `tool_use` input that belong only to [tool_id]. Parses JSONL lines instead of
/// slicing, so parallel sibling results never hijack each other.
fn find_tool_call(text: &str, tool_id: &str) -> (Option<(String, String)>, Option<Value>) {
    let (mut marker, mut input) = (None, None);
    let input_of = |v: &Value| v.get("input").filter(|i| i.is_object()).cloned().unwrap_or_else(|| json!({}));
    for line in text.split('\n') {
        if line.is_empty() || !line.contains(tool_id) {
            continue;
        }
        let Ok(obj) = serde_json::from_str::<Value>(line) else { continue };
        if str_of(&obj, "type") == "tool_result" && (str_of(&obj, "tool_use_id") == tool_id || str_of(&obj, "id") == tool_id) {
            let c = obj.get("content").filter(|v| !v.is_null()).or(obj.get("output")).cloned().unwrap_or(Value::Null);
            if let Some(h) = extract_delegate_marker(&result_text_of(&c)) {
                marker = Some(h);
            }
            continue;
        }
        if str_of(&obj, "type") == "tool_use" && str_of(&obj, "id") == tool_id {
            input = Some(input_of(&obj));
            continue;
        }
        let content = obj["message"].get("content").filter(|v| !v.is_null()).or(obj.get("content"));
        let Some(content) = content.and_then(Value::as_array) else { continue };
        for b in content.iter().filter(|b| b.is_object()) {
            if str_of(b, "type") == "tool_result" && str_of(b, "tool_use_id") == tool_id {
                let c = b.get("content").filter(|v| !v.is_null()).or(b.get("output")).cloned().unwrap_or(Value::Null);
                if let Some(h) = extract_delegate_marker(&result_text_of(&c)) {
                    marker = Some(h);
                }
            } else if str_of(b, "type") == "tool_use" && str_of(b, "id") == tool_id {
                input = Some(input_of(b));
            }
        }
    }
    (marker, input)
}

/// Finds a delegate that matches a parent tool call id (or a delegate id directly) in [session].
pub fn find_delegate(session: &str, tool_or_id: &str, transcript: &str, root: &Path) -> Option<Value> {
    if !safe_id(session) {
        return None;
    }
    let list = list_delegates(session, root);
    if list.is_empty() {
        return None;
    }
    if let Some(d) = list.iter().find(|d| str_of(d, "id") == tool_or_id || str_of(d, "tool") == tool_or_id) {
        return Some(d.clone());
    }
    if transcript.is_empty() || tool_or_id.is_empty() {
        return None;
    }
    let (marker, input) = find_tool_call(transcript, tool_or_id);
    if let Some((id, _)) = marker {
        return list.iter().find(|d| str_of(d, "id") == id).cloned();
    }
    let input = input?;
    // No marker in tool_result (still running, or timed out on MCP): match by promptHash, then role + head.
    // Prefer running (!done) first, then the newest finished match.
    let done = |d: &Value| d.get("done").is_some_and(is_truthy);
    let pick = |m: Vec<&Value>| -> Option<Value> { m.iter().find(|d| !done(d)).or(m.first()).map(|d| (*d).clone()) };
    let bash = input.get("command").and_then(Value::as_str).and_then(parse_delegate_bash);
    let harness = input.get("harness").and_then(Value::as_str).map(str::to_lowercase).filter(|h| !h.is_empty()).or(bash.as_ref().map(|b| b.harness.clone()));
    let by_harness: Vec<&Value> = list.iter().filter(|d| match &harness { Some(h) => !d.get("harness").is_some_and(is_truthy) || str_of(d, "harness") == h, None => true }).collect();
    let prompt = input.get("prompt").and_then(Value::as_str);
    if let Some(p) = prompt.filter(|p| !p.trim().is_empty()) {
        let hash = prompt_hash(p);
        let exact: Vec<&Value> = by_harness.iter().filter(|d| !str_of(d, "promptHash").is_empty() && str_of(d, "promptHash") == hash).cloned().collect();
        if !exact.is_empty() {
            let role = input.get("role").and_then(Value::as_str).map(str::trim).unwrap_or("");
            let with_role: Vec<&Value> = if role.is_empty() { vec![] } else { exact.iter().filter(|d| str_of(d, "role") == role).cloned().collect() };
            return pick(if with_role.is_empty() { exact } else { with_role });
        }
    }
    let role: String = match input.get("role").and_then(Value::as_str) {
        Some(r) => r.trim().to_string(),
        None => bash.as_ref().and_then(|b| b.role.clone()).unwrap_or_default(),
    };
    let raw_hay = prompt.map(String::from).or_else(|| input.get("command").and_then(Value::as_str).map(String::from)).unwrap_or_default();
    let hay = raw_hay.split_whitespace().collect::<Vec<_>>().join(" ");
    if hay.is_empty() {
        return None;
    }
    let mut heads: Vec<&Value> = by_harness.into_iter().filter(|d| {
        let h = prompt_head(str_of(d, "head"));
        !h.is_empty() && hay.contains(&h) && (role.is_empty() || str_of(d, "role") == role)
    }).collect();
    if heads.is_empty() {
        return None;
    }
    heads.sort_by(|a, b| {
        (done(a) as u8).cmp(&(done(b) as u8)).then(prompt_head(str_of(b, "head")).chars().count().cmp(&prompt_head(str_of(a, "head")).chars().count()))
    });
    Some(heads[0].clone())
}

/// Stops a running delegate [id] of [session]. True when found.
pub fn stop_delegate(session: &str, id: &str, root: &Path, grace_ms: u64) -> bool {
    if !safe_id(session) || !safe_id(id) {
        return false;
    }
    let meta_path = root.join(session).join(format!("{id}.meta.json"));
    if !meta_path.exists() {
        return false;
    }
    let Some(mut meta) = std::fs::read(&meta_path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else { return false };
    // The agent leads its own process group: its tool commands and MCP servers end with it.
    let pid = meta.get("pid").and_then(Value::as_i64).unwrap_or(0);
    if pid != 0 && !meta.get("done").is_some_and(is_truthy) {
        std::thread::spawn(move || {
            kill_group(pid, grace_ms);
        });
    }
    meta["done"] = json!(true);
    meta["error"] = json!("Stopped by user");
    meta["endedAt"] = json!(now_ms());
    let _ = crate::util::write_atomic(&meta_path, meta.to_string().as_bytes());
    true
}

/// Saves initial or updated delegate metadata.
pub fn save_delegate_meta(session: &str, meta: &Value, root: &Path) {
    let id = str_of(meta, "id");
    if !safe_id(session) || !safe_id(id) {
        return;
    }
    let _ = crate::util::write_atomic(&root.join(session).join(format!("{id}.meta.json")), meta.to_string().as_bytes());
}

#[cfg(test)]
mod tests;
