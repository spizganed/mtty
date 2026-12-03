//! mtty-delegate: run another installed CLI agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a tracked
//! subagent of the current mtty session ($MTTY_SESSION). mtty shows it live in the Subagents UI with its harness icon,
//! model, effort and streaming steps. Port of mtty-delegate.mjs.
//! Usage: mtty-delegate <harness> [--role "Title"] [--model M] [--effort E] [--cwd DIR] [--bg] [prompt...]

use crate::delegates::engine::{self, HARNESSES, RunOpts, delegates_dir};
use std::io::Read;
use std::os::unix::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicI32, Ordering};
use std::sync::mpsc::RecvTimeoutError;
use std::time::{Duration, Instant};

fn usage() {
    eprint!("Usage: mtty-delegate <harness> [--role \"Title\"] [--model M] [--effort E] [--cwd DIR] [--bg] <prompt>\nHarnesses: {}\n", HARNESSES.join(", "));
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

/// The signal that reached this process, or 0.
static SIGNAL: AtomicI32 = AtomicI32::new(0);

extern "C" fn on_signal(sig: libc::c_int) {
    SIGNAL.store(sig, Ordering::SeqCst);
    // The next one of the same kind ends the process, as `process.once` did in Node.
    unsafe { libc::signal(sig, libc::SIG_DFL) };
}

pub fn run(args: &[String]) -> i32 {
    let Some(o) = parse_args(args) else { return 0 };
    let harness = match &o.harness {
        Some(h) if engine::is_harness(h) && !o.prompt.is_empty() => h.clone(),
        _ => {
            usage();
            return 2;
        }
    };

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
            Ok(child) => {
                println!("[mtty-delegate:{id}:{harness}] Started in background (pid {})", child.id());
                0
            }
            Err(e) => {
                eprintln!("mtty-delegate: {e}");
                1
            }
        };
    }

    let session = std::env::var("MTTY_SESSION").ok().filter(|s| !s.is_empty()).unwrap_or_else(|| "standalone".into());
    let id = std::env::var("MTTY_DELEGATE_ID").ok().filter(|s| !s.is_empty()).unwrap_or_else(engine::new_delegate_id);
    let mut ro = RunOpts::new(&session, &id, &harness, &o.prompt, &o.cwd);
    ro.role = o.role.clone();
    ro.model = o.model.clone();
    ro.effort = o.effort.clone();
    ro.root = delegates_dir();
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
    let watch_parent = std::env::var("MTTY_DELEGATE_BG").ok().as_deref() != Some("1");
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
}
