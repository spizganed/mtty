//! mtty-delegate: run another installed CLI agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a tracked
//! subagent of the current mtty session ($MTTY_SESSION). mtty shows it live in the Subagents UI with its harness icon,
//! model, effort and streaming steps. Port of mtty-delegate.mjs.
//! Usage:
//!   mtty-delegate <harness> [--role "Title"] [--model M] [--effort E] [--cwd DIR] [--bg] [prompt...]
//!   mtty-delegate list [--all] | status <id> | result <id> | wait <id> [--timeout S] | stop <id>

use super::net::{self, Ws};
use crate::delegates::engine::{self, HARNESSES, RunOpts, delegates_dir};
use serde_json::{Value, json};
use std::io::Read;
use std::os::unix::process::CommandExt;
use std::path::Path;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicI32, Ordering};
use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

fn usage() {
    eprint!(
        "Usage:\n  mtty-delegate <harness> [--role \"Title\"] [--model M] [--effort E] [--cwd DIR] [--bg] <prompt>\n  mtty-delegate list [--all]\n  mtty-delegate status <id>\n  mtty-delegate result <id>\n  mtty-delegate wait <id> [--timeout S]\n  mtty-delegate stop <id>\nHarnesses: {}\n",
        HARNESSES.join(", ")
    );
}

struct Opts {
    harness: Option<String>,
    role: String,
    model: Option<String>,
    effort: Option<String>,
    cwd: String,
    bg: bool,
    prompt: String,
}

/// `path.resolve(p)`.
fn resolve(p: &str) -> String {
    let base = if p.starts_with('/') { String::new() } else { std::env::current_dir().map(|d| d.display().to_string()).unwrap_or_default() };
    let mut parts: Vec<&str> = Vec::new();
    for seg in base.split('/').chain(p.split('/')) {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            s => parts.push(s),
        }
    }
    format!("/{}", parts.join("/"))
}

/// None after `-h` (usage printed, exit 0).
fn parse_args(argv: &[String]) -> Option<Opts> {
    let mut o = Opts { harness: None, role: String::new(), model: None, effort: None, cwd: resolve("."), bg: false, prompt: String::new() };
    let mut rest: Vec<&str> = Vec::new();
    let mut i = 0;
    while i < argv.len() {
        let a = argv[i].as_str();
        let has_next = i + 1 < argv.len();
        if a == "-h" || a == "--help" {
            usage();
            return None;
        } else if a == "--bg" {
            o.bg = true;
        } else if a == "--role" && has_next {
            i += 1;
            o.role = argv[i].clone();
        } else if let Some(v) = a.strip_prefix("--role=") {
            o.role = v.into();
        } else if a == "--model" && has_next {
            i += 1;
            o.model = Some(argv[i].clone());
        } else if let Some(v) = a.strip_prefix("--model=") {
            o.model = Some(v.into());
        } else if a == "--effort" && has_next {
            i += 1;
            o.effort = Some(argv[i].clone());
        } else if let Some(v) = a.strip_prefix("--effort=") {
            o.effort = Some(v.into());
        } else if a == "--cwd" && has_next {
            i += 1;
            o.cwd = resolve(&argv[i]);
        } else if let Some(v) = a.strip_prefix("--cwd=") {
            o.cwd = resolve(v);
        } else if o.harness.is_none() && !a.starts_with('-') {
            o.harness = Some(a.to_lowercase());
        } else {
            rest.push(a);
        }
        i += 1;
    }
    o.prompt = rest.join(" ").trim().to_string();
    if o.prompt.is_empty() && unsafe { libc::isatty(0) } == 0 {
        let mut s = String::new();
        let _ = std::io::stdin().read_to_string(&mut s);
        o.prompt = s.trim().to_string();
    }
    Some(o)
}

/// Best-effort WebSocket notification to the local mttyd. Never fails the delegate if mttyd is unreachable. False: it did not go.
fn notify_mttyd(msg: &Value) -> bool {
    let Ok(token) = net::token() else { return false };
    let Ok(mut ws) = Ws::connect(&token) else { return false };
    let sent = ws.send(msg);
    ws.close();
    sent
}

fn fmt_ts(v: Option<&Value>) -> String {
    match v.and_then(Value::as_u64).filter(|&ms| ms > 0) {
        Some(ms) => engine::iso(ms),
        None => "-".into(),
    }
}

fn format_list_row(meta: &Value) -> String {
    let s = |k: &str| meta.get(k).and_then(Value::as_str).unwrap_or("");
    let id = s("id");
    let agent = s("harness");
    let role = s("role");
    let cwd = s("cwd");
    let state = engine::delegate_state(meta);
    let started = fmt_ts(meta.get("startedAt"));
    let ended = fmt_ts(meta.get("endedAt"));
    format!("{id}\t{agent}\t{role}\t{cwd}\t{state}\t{started}\t{ended}")
}

fn print_text(text: &str) {
    if text.ends_with('\n') {
        print!("{text}");
    } else if !text.is_empty() {
        println!("{text}");
    }
}

fn run_subcommand(sub: &str, rest: &[String], session: Option<&str>, root: &Path) -> i32 {
    match sub {
        "list" => {
            let mut all = false;
            for a in rest {
                if a == "--all" {
                    all = true;
                } else if a == "-h" || a == "--help" {
                    usage();
                    return 0;
                }
            }
            let list = engine::list_all_delegates(if all { None } else { session }, root);
            if list.is_empty() {
                println!("No delegates.");
            } else {
                for meta in &list {
                    println!("{}", format_list_row(meta));
                }
            }
            0
        }
        "status" => {
            let Some(id) = rest.first().filter(|s| !s.is_empty()) else {
                usage();
                return 2;
            };
            let Some((_, meta)) = engine::find_delegate(id, session, root) else {
                eprintln!("mtty-delegate: delegate not found: {id}");
                return 1;
            };
            println!("{}", engine::format_status_line(&meta));
            0
        }
        "result" => {
            let Some(id) = rest.first().filter(|s| !s.is_empty()) else {
                usage();
                return 2;
            };
            let Some((text, _)) = engine::delegate_result(id, session, root) else {
                eprintln!("mtty-delegate: delegate not found: {id}");
                return 1;
            };
            print_text(&text);
            0
        }
        "wait" => {
            let mut id: Option<&str> = None;
            let mut timeout_secs: Option<u64> = None;
            let mut i = 0;
            while i < rest.len() {
                let a = rest[i].as_str();
                if a == "-h" || a == "--help" {
                    usage();
                    return 0;
                } else if a == "--timeout" && i + 1 < rest.len() {
                    i += 1;
                    match rest[i].parse::<u64>() {
                        Ok(s) => timeout_secs = Some(s),
                        Err(_) => {
                            eprintln!("mtty-delegate: invalid --timeout: {}", rest[i]);
                            return 2;
                        }
                    }
                } else if let Some(v) = a.strip_prefix("--timeout=") {
                    match v.parse::<u64>() {
                        Ok(s) => timeout_secs = Some(s),
                        Err(_) => {
                            eprintln!("mtty-delegate: invalid --timeout: {v}");
                            return 2;
                        }
                    }
                } else if id.is_none() && !a.starts_with('-') {
                    id = Some(a);
                }
                i += 1;
            }
            let Some(id) = id else {
                usage();
                return 2;
            };
            let deadline = timeout_secs.map(|s| Instant::now() + Duration::from_secs(s));
            loop {
                let Some((_, meta)) = engine::find_delegate(id, session, root) else {
                    eprintln!("mtty-delegate: delegate not found: {id}");
                    return 1;
                };
                if meta.get("done").is_some_and(engine::is_truthy) {
                    if let Some((text, _)) = engine::delegate_result(id, session, root) {
                        print_text(&text);
                    }
                    return if engine::delegate_state(&meta) == "ok" { 0 } else { 1 };
                }
                if let Some(end) = deadline {
                    if Instant::now() >= end {
                        eprintln!("mtty-delegate: timed out waiting for {id}");
                        return 1;
                    }
                }
                std::thread::sleep(Duration::from_millis(250));
            }
        }
        "stop" => {
            let Some(id) = rest.first().filter(|s| !s.is_empty()) else {
                usage();
                return 2;
            };
            let Some((meta_path, meta)) = engine::find_delegate(id, session, root) else {
                eprintln!("mtty-delegate: delegate not found: {id}");
                return 1;
            };
            let del_session = meta
                .get("session")
                .and_then(Value::as_str)
                .filter(|s| !s.is_empty())
                .map(String::from)
                .or_else(|| meta_path.parent().and_then(|p| p.file_name()).map(|n| n.to_string_lossy().into_owned()))
                .or_else(|| session.map(String::from))
                .unwrap_or_else(|| "standalone".into());
            let pid = meta.get("pid").and_then(Value::as_i64).unwrap_or(0);
            let was_done = meta.get("done").is_some_and(engine::is_truthy);
            engine::stop_delegate(&del_session, id, root, 2000);
            // stop_delegate kills the group on a detached thread; run it synchronously too so CLI exit does not cut it short.
            if pid != 0 && !was_done {
                engine::kill_group(pid, 2000);
            }
            println!("Stopped {id}");
            0
        }
        _ => {
            usage();
            2
        }
    }
}

/// A helper may ask a helper, and that one works alone. More levels, or more helpers of one chat at once, are a loop that burns
/// the plan of the user.
const MAX_DEPTH: u32 = 2;
const MAX_RUNNING: usize = 8;
/// How many helpers stand above this process. The name must not start with MTTY_DELEGATE_: a helper does not take those over.
const DEPTH: &str = "MTTY_HELPER_DEPTH";

/// Why no helper may start now. `depth`: the helpers above, `running`: the helpers of the chat that work now.
fn too_many(depth: u32, running: usize) -> Option<String> {
    if depth >= MAX_DEPTH {
        return Some("a helper of a helper cannot ask another one. Do this part yourself.".into());
    }
    (running >= MAX_RUNNING).then(|| format!("{running} helpers of this chat work already. Wait for one of them (mtty-delegate list), or do this part yourself."))
}

/// The signal that reached this process, or 0.
static SIGNAL: AtomicI32 = AtomicI32::new(0);

extern "C" fn on_signal(sig: libc::c_int) {
    SIGNAL.store(sig, Ordering::SeqCst);
    // The next one of the same kind ends the process, as `process.once` did in Node.
    unsafe { libc::signal(sig, libc::SIG_DFL) };
}

pub fn run(args: &[String]) -> i32 {
    if let Some(sub) = args.first().map(String::as_str) {
        if matches!(sub, "list" | "status" | "result" | "wait" | "stop") {
            let session = std::env::var("MTTY_SESSION").ok().filter(|s| !s.is_empty());
            return run_subcommand(sub, &args[1..], session.as_deref(), &delegates_dir());
        }
    }
    let Some(o) = parse_args(args) else { return 0 };
    let harness = match &o.harness {
        Some(h) if engine::is_harness(h) && !o.prompt.is_empty() => h.clone(),
        _ => {
            usage();
            return 2;
        }
    };

    let depth = std::env::var(DEPTH).ok().and_then(|d| d.parse().ok()).unwrap_or(0);
    // The copy of a --bg run has its place already.
    if std::env::var("MTTY_DELEGATE_BG").is_err() {
        let chat = std::env::var("MTTY_SESSION").unwrap_or_default();
        if let Some(why) = too_many(depth, if chat.is_empty() { 0 } else { crate::delegates::running(&chat) }) {
            eprintln!("mtty-delegate: {why}");
            return 1;
        }
    }

    // Background mode spawns a detached copy of itself without --bg and prints the marker immediately.
    if o.bg {
        let id = engine::new_delegate_id();
        let session = std::env::var("MTTY_SESSION").ok().filter(|s| !s.is_empty()).unwrap_or_else(|| "standalone".into());
        let exe = std::env::current_exe().unwrap_or_else(|_| "mttyd".into());
        let mut a: Vec<String> = vec!["delegate".into(), harness.clone(), "--cwd".into(), o.cwd.clone()];
        if !o.role.is_empty() {
            a.extend(["--role".into(), o.role.clone()]);
        }
        if let Some(m) = &o.model {
            a.extend(["--model".into(), m.clone()]);
        }
        if let Some(e) = &o.effort {
            a.extend(["--effort".into(), e.clone()]);
        }
        a.push(o.prompt.clone());
        let mut c = Command::new(exe);
        c.args(&a).current_dir(&o.cwd).env("MTTY_DELEGATE_ID", &id).env("MTTY_SESSION", &session).env("MTTY_DELEGATE_BG", "1")
            .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
        unsafe {
            c.pre_exec(|| {
                libc::setsid();
                Ok(())
            });
        }
        return match c.spawn() {
            Ok(mut child) => {
                // A `wait <id>` right after this line must find the run: wait for its meta file, 5 s at most.
                let end = Instant::now() + Duration::from_secs(5);
                while engine::find_delegate(&id, Some(&session), &delegates_dir()).is_none() && child.try_wait().is_ok_and(|s| s.is_none()) && Instant::now() < end {
                    std::thread::sleep(Duration::from_millis(50));
                }
                println!("[mtty-delegate:{id}:{harness}] Started in background (pid {})", child.id());
                0
            }
            Err(e) => {
                eprintln!("mtty-delegate: {e}");
                1
            }
        };
    }

    let is_bg = std::env::var("MTTY_DELEGATE_BG").ok().as_deref() == Some("1");
    let session = std::env::var("MTTY_SESSION").ok().filter(|s| !s.is_empty()).unwrap_or_else(|| "standalone".into());
    let id = std::env::var("MTTY_DELEGATE_ID").ok().filter(|s| !s.is_empty()).unwrap_or_else(engine::new_delegate_id);
    let mut ro = RunOpts::new(&session, &id, &harness, &o.prompt, &o.cwd);
    ro.role = o.role.clone();
    ro.model = o.model.clone();
    ro.effort = o.effort.clone();
    ro.root = delegates_dir();
    if is_bg {
        let (id_c, sess_c) = (id.clone(), session.clone());
        ro.on_waiting = Some(Box::new(move |w: &str| {
            notify_mttyd(&json!({
                "t": "delegate-notify",
                "event": "waiting",
                "id": id_c,
                "session": sess_c,
                "waiting": w,
            }));
        }));
    }
    // No other thread runs yet: the agent takes this environment over.
    unsafe { std::env::set_var(DEPTH, (depth + 1).to_string()) };
    let run = match engine::run_delegate(ro) {
        Ok(r) => r,
        Err(e) => {
            eprintln!("mtty-delegate: {e}");
            return 1;
        }
    };

    // The agent runs in its own process group, so a signal to this process does not reach it: pass it on to the group.
    for sig in [libc::SIGTERM, libc::SIGINT, libc::SIGHUP] {
        unsafe { libc::signal(sig, on_signal as *const () as libc::sighandler_t) };
    }
    // A foreground run belongs to its caller (mttyd, or the Bash tool of an agent). When the caller is gone (this process
    // got a new parent), the agent ends too. A --bg run is meant to go on alone.
    let watch_parent = !is_bg;
    let parent = unsafe { libc::getppid() };
    let mut last_check = Instant::now();
    let mut stopped = false;
    let outcome = loop {
        match run.done.recv_timeout(Duration::from_millis(100)) {
            Ok(r) => break r,
            Err(RecvTimeoutError::Disconnected) => break engine::Outcome { code: 1, reply: String::new(), error: Some("the run ended without an outcome".into()) },
            Err(RecvTimeoutError::Timeout) => {}
        }
        if !stopped && SIGNAL.load(Ordering::SeqCst) != 0 {
            stopped = true;
            run.stop();
        }
        if !stopped && watch_parent && last_check.elapsed() >= Duration::from_secs(2) {
            last_check = Instant::now();
            if unsafe { libc::getppid() } != parent {
                stopped = true;
                run.stop();
            }
        }
    };
    if is_bg {
        // The chat was told to wait for this note. It goes again until mttyd wrote `noted`: a restart of mttyd, or a chat that
        // could not take it, must not lose it.
        let note = json!({ "t": "delegate-notify", "event": "finished", "id": id, "session": session });
        let end = Instant::now() + Duration::from_secs(600);
        while Instant::now() < end {
            notify_mttyd(&note);
            std::thread::sleep(Duration::from_secs(3));
            if session == "standalone" || engine::find_delegate(&id, Some(&session), &delegates_dir()).is_none_or(|(_, m)| m.get("noted").is_some_and(engine::is_truthy)) {
                break;
            }
        }
    }
    let stopped = stopped || SIGNAL.load(Ordering::SeqCst) != 0;
    let marker = format!("[mtty-delegate:{id}:{harness}]");
    if !outcome.reply.is_empty() {
        println!("{marker}\n{}", outcome.reply);
    } else if let Some(e) = &outcome.error {
        println!("{marker}\nError: {e}");
    } else {
        println!("{marker}\nDone");
    }
    if stopped && outcome.error.is_none() { 143 } else { outcome.code }
}

#[cfg(test)]
mod tests {
    #[test]
    fn a_helper_may_ask_a_helper_and_eight_at_once_are_enough() {
        assert!(super::too_many(0, 0).is_none() && super::too_many(1, 7).is_none());
        assert!(super::too_many(2, 0).unwrap().contains("yourself"));
        assert!(super::too_many(0, 8).unwrap().starts_with("8 helpers"));
    }

    use super::*;

    fn a(s: &[&str]) -> Vec<String> {
        s.iter().map(|x| x.to_string()).collect()
    }

    #[test]
    fn parses_flags_harness_and_prompt() {
        let o = parse_args(&a(&["Claude", "--role", "Fix", "--model=m1", "--effort", "low", "--cwd", "/a/../b", "do", "it"])).unwrap();
        assert_eq!(o.harness.as_deref(), Some("claude"));
        assert_eq!((o.role.as_str(), o.model.as_deref(), o.effort.as_deref(), o.cwd.as_str()), ("Fix", Some("m1"), Some("low"), "/b"));
        assert_eq!(o.prompt, "do it");
        assert!(!o.bg);
        // A flag with no value stays in the prompt, as in Node.
        let o = parse_args(&a(&["codex", "--bg", "x", "--role"])).unwrap();
        assert!(o.bg);
        assert_eq!(o.prompt, "x --role");
    }

    #[test]
    fn subcommands_handle_list_status_result_wait_stop() {
        let dir = std::env::temp_dir().join(format!("mtty-del-cli-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("s1")).unwrap();
        let meta = json!({
            "id": "del-1", "session": "s1", "harness": "codex", "role": "Test",
            "cwd": "/tmp", "done": true, "stopped": false, "waiting": null, "error": null,
            "startedAt": 1_700_000_000_000u64, "endedAt": 1_700_000_010_000u64, "pid": 0,
            "result": "all good", "resultFile": null,
        });
        engine::save_delegate_meta("s1", &meta, &dir);

        let row = format_list_row(&meta);
        assert!(row.starts_with("del-1\tcodex\tTest\t/tmp\tok\t"));

        assert_eq!(run_subcommand("list", &a(&[]), Some("s1"), &dir), 0);
        assert_eq!(run_subcommand("list", &a(&["--all"]), Some("other"), &dir), 0);
        assert_eq!(run_subcommand("status", &a(&["del-1"]), Some("s1"), &dir), 0);
        assert_eq!(run_subcommand("status", &a(&["del-missing"]), Some("s1"), &dir), 1);
        assert_eq!(run_subcommand("result", &a(&["del-1"]), Some("s1"), &dir), 0);
        assert_eq!(run_subcommand("result", &a(&["del-missing"]), Some("s1"), &dir), 1);
        assert_eq!(run_subcommand("wait", &a(&["del-1", "--timeout", "1"]), Some("s1"), &dir), 0);
        assert_eq!(run_subcommand("wait", &a(&["del-missing"]), Some("s1"), &dir), 1);
        assert_eq!(run_subcommand("stop", &a(&["del-1"]), Some("s1"), &dir), 0);
        assert_eq!(run_subcommand("stop", &a(&["del-missing"]), Some("s1"), &dir), 1);
        // A stop after the end keeps the good result.
        assert_eq!(run_subcommand("wait", &a(&["del-1"]), Some("s1"), &dir), 0);

        let _ = std::fs::remove_dir_all(&dir);
    }
}
