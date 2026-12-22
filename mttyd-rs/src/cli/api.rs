//! mtty-api: the phone from a shell. The app does the work; mttyd passes the request. Port of mtty-api.mjs.
//! Exit code 0 on success, 1 when the app says no, 2 for a wrong command, 3 when mttyd or the app does not answer.

use crate::util::LockExt;
use super::net::{self, Ev, Ws, js_str, pretty};
use super::phone_tools;
use serde_json::{Value, json};
use std::io::{BufRead, Read, Write};
use std::time::{Duration, Instant};

const COMMANDS: &[&str] = &["clipboard-get", "clipboard-set", "speak", "toast", "vibrate", "battery", "open", "notify", "share", "share-text", "network", "location", "dialog"];

/// One call through mttyd to the app: {ok, text?, data?, error?, code?}. [from] names the agent that asks; mttyd adds the chat
/// ($MTTY_SESSION), and the app shows both when the call asks the user or reads the location.
pub fn call(cmd: &str, text: &str, from: &str) -> Value {
    let fail = |code: i64, error: String| json!({ "ok": false, "code": code, "error": error });
    let Ok(token) = net::token() else { return fail(3, "no token in ~/.config/mtty/token. Open mtty first.".into()) };
    let port = net::port();
    let mut ws = match Ws::connect(&port, &token) {
        Ok(w) => w,
        Err(e) => return fail(3, format!("cannot reach mttyd on 127.0.0.1:{port}: {e}")),
    };
    // location waits up to 8 s for a fix; dialog waits up to 5 minutes for the user.
    let secs = match cmd { "dialog" => 320, "delegate" | "delegate_wait" => 620, _ => 20 };
    ws.send(&json!({ "t": "api", "cmd": cmd, "text": text, "from": from, "session": std::env::var("MTTY_SESSION").unwrap_or_default() }));
    let end = Instant::now() + Duration::from_secs(secs);
    let r = loop {
        let left = end.saturating_duration_since(Instant::now());
        if left.is_zero() {
            break fail(3, "the app did not answer".into());
        }
        match ws.recv(left) {
            Ev::Text(t) => {
                let Ok(mut m) = serde_json::from_str::<Value>(&t) else { continue };
                if m.get("t").and_then(Value::as_str) == Some("api-res") {
                    if !net::truthy(m.get("ok")) {
                        m["code"] = json!(1);
                    }
                    break m;
                }
            }
            Ev::Timeout => {}
            // The link is gone: Node waits for its timer; the answer is the same.
            Ev::Closed => break fail(3, "the app did not answer".into()),
        }
    };
    ws.close();
    r
}

/// The MCP server: one JSON-RPC message per line in, one answer per line out.
fn mcp() -> i32 {
    let agent = std::sync::Arc::new(std::sync::Mutex::new(String::new()));
    let out = std::sync::Arc::new(std::sync::Mutex::new(()));
    let mut threads = Vec::new();
    for line in std::io::stdin().lock().lines().map_while(Result::ok) {
        if line.trim().is_empty() {
            continue;
        }
        let msg: Value = match serde_json::from_str(&line) {
            Ok(m) => m,
            Err(_) => {
                let _g = out.lock_ok();
                println!("{}", json!({ "jsonrpc": "2.0", "id": null, "error": { "code": -32700, "message": "Parse error" } }));
                continue;
            }
        };
        // A dialog waits for the user: other calls go on meanwhile.
        let (agent, out) = (agent.clone(), out.clone());
        threads.retain(|h: &std::thread::JoinHandle<()>| !h.is_finished());
        threads.push(std::thread::spawn(move || {
            let api = |c: &str, t: &str, f: &str| call(c, t, f);
            if let Some(r) = phone_tools::handle(&msg, &api, &agent) {
                let _g = out.lock_ok();
                let mut so = std::io::stdout().lock();
                let _ = writeln!(so, "{r}");
                let _ = so.flush();
            }
        }));
    }
    for t in threads {
        let _ = t.join();
    }
    0
}

/// A path as `path.resolve` makes it: absolute, with `.` and `..` folded away.
fn resolve(p: &str) -> String {
    let base = if p.starts_with('/') { std::path::PathBuf::new() } else { std::env::current_dir().unwrap_or_default() };
    let mut parts: Vec<String> = Vec::new();
    for seg in base.to_string_lossy().split('/').chain(p.split('/')) {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            s => parts.push(s.to_string()),
        }
    }
    format!("/{}", parts.join("/"))
}

pub fn run(args: &[String]) -> i32 {
    let cmd = args.first().map(String::as_str).unwrap_or("");
    let rest = if args.is_empty() { &[][..] } else { &args[1..] };
    if cmd == "mcp" {
        return mcp();
    }
    if !COMMANDS.contains(&cmd) {
        eprintln!("usage: mtty-api {}", COMMANDS.join(" | "));
        return 2;
    }
    let mut text = rest.join(" ");
    if ["clipboard-set", "share-text"].contains(&cmd) && rest.is_empty() {
        let mut s = String::new();
        let _ = std::io::stdin().read_to_string(&mut s);
        text = s.strip_suffix('\n').unwrap_or(&s).to_string();
    }
    if ["toast", "open", "notify", "share", "share-text"].contains(&cmd) && text.is_empty() {
        eprintln!("mtty-api: {cmd} needs a text");
        return 2;
    }
    // notify: the first word group is the title, the rest the text, one line each.
    if cmd == "notify" {
        text = format!("{}\n{}", rest[0], rest[1..].join(" "));
    }
    // dialog: the kind and the options go as JSON.
    if cmd == "dialog" {
        let mut a: Vec<String> = rest.to_vec();
        let (mut kind, mut options) = ("confirm", Vec::<String>::new());
        if a.first().map(String::as_str) == Some("--text") {
            kind = "text";
            a.remove(0);
        } else if a.first().map(String::as_str) == Some("--choice") {
            kind = "choice";
            a.remove(0);
            let list = if a.is_empty() { String::new() } else { a.remove(0) };
            options = list.split(',').map(|x| x.trim().to_string()).filter(|x| !x.is_empty()).collect();
        }
        let question = a.join(" ");
        if question.is_empty() {
            eprintln!("mtty-api: dialog needs a question");
            return 2;
        }
        if kind == "choice" && (options.is_empty() || options.len() > 3) {
            eprintln!("mtty-api: --choice takes 1 to 3 options, split by commas");
            return 2;
        }
        text = json!({ "kind": kind, "question": question, "options": options }).to_string();
    }
    // share: the app reads the file from the Linux system, so it needs the full path.
    if cmd == "share" {
        text = resolve(&text);
    }
    let r = call(cmd, &text, "");
    if !net::truthy(r.get("ok")) {
        eprintln!("mtty-api: {}", js_str(r.get("error")));
        return match r.get("code").and_then(Value::as_i64) { Some(c) if c != 0 => c as i32, _ => 1 };
    }
    let mut so = std::io::stdout().lock();
    match r.get("text") {
        Some(t) if !t.is_null() => {
            let t = js_str(Some(t));
            let _ = if t.ends_with('\n') { write!(so, "{t}") } else { writeln!(so, "{t}") };
        }
        _ if net::truthy(r.get("data")) => {
            let _ = writeln!(so, "{}", pretty(&r["data"]));
        }
        _ => {}
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_folds_dots() {
        assert_eq!(resolve("/a/b/../c/./d"), "/a/c/d");
        assert_eq!(resolve("/"), "/");
        assert!(resolve("x").ends_with("/x"));
    }
}
