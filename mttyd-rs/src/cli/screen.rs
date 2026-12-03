//! mtty-screen: read the screen and the commands of a mtty session from a shell or an agent. Port of mtty-screen.mjs.
//!   mtty-screen list [--json] | [show] [session] [--history N] [--json] | last [session] [--json] | commands [session] [-n N] [--json]
//! With no session, it reads the session this shell runs in ($MTTY_SESSION). Exit code 0 on success, 1 on an error,
//! 3 when mttyd does not answer. For "last", the exit code of the command when it is 1 to 125.
//! The Node command also asked tmux for the session name; there is no tmux now.

use super::net::{self, Ws, cannot_reach, js_number, js_str, pretty, truthy};
use serde_json::{Value, json};

fn usage() {
    eprintln!("usage: mtty-screen list | [show] [session] [--history N] | last [session] | commands [session] [-n N]  (--json for data)");
}

pub fn run(args: &[String]) -> i32 {
    let json_out = args.iter().any(|a| a == "--json");
    let opt = |name: &str| -> Option<&str> { args.iter().position(|a| a == name).and_then(|i| args.get(i + 1)).map(|s| s.as_str()) };
    let words: Vec<&str> = args.iter().enumerate().filter(|(i, a)| !a.starts_with('-') && !(*i > 0 && ["--history", "-n"].contains(&args[i - 1].as_str()))).map(|(_, a)| a.as_str()).collect();
    let commands = ["list", "show", "last", "commands"];
    let named = words.first().is_some_and(|w| commands.contains(w));
    let cmd = if named { words[0] } else { "show" };
    let mut session: Option<String> = if named { words.get(1) } else { words.first() }.map(|s| s.to_string());
    if args.iter().any(|a| a == "-h" || a == "--help") {
        usage();
        return 0;
    }
    // No session named: the session of this shell (a PTY host session names itself).
    if session.as_deref().is_none_or(str::is_empty) && cmd != "list" {
        session = std::env::var("MTTY_SESSION").ok().filter(|s| !s.is_empty());
        if session.is_none() {
            eprintln!("mtty-screen: name a session (mtty-screen list shows them)");
            return 1;
        }
    }
    let Ok(token) = net::token() else {
        eprintln!("mtty-screen: no token in ~/.config/mtty/token. Open mtty first.");
        return 3;
    };
    let port = net::port();
    let mut ws = match Ws::connect(&port, &token) {
        Ok(w) => w,
        Err(e) => {
            eprintln!("{}", cannot_reach("mtty-screen", &port, &e));
            return 3;
        }
    };
    let s = session.clone().map(Value::from).unwrap_or(Value::Null);
    let (request, answer) = match cmd {
        "list" => (json!({ "t": "list" }), "sessions"),
        "show" => (json!({ "t": "screen", "session": s, "history": js_number(opt("--history"), 0.0) }), "screen"),
        // Two: in its own session, the newest command is this one, still running.
        "last" => (json!({ "t": "shell-commands", "session": s, "count": 2, "outputs": 2 }), "shell-commands"),
        _ => (json!({ "t": "shell-commands", "session": s, "count": js_number(opt("-n"), 20.0), "outputs": 0 }), "shell-commands"),
    };
    ws.send(&request);
    let Some(m) = ws.wait_for(answer, 8) else {
        eprintln!("mtty-screen: mttyd did not answer");
        return 3;
    };
    ws.close();
    if truthy(m.get("error")) {
        eprintln!("mtty-screen: {}", js_str(m.get("error")));
        return 1;
    }
    let list = m.get("list").cloned().unwrap_or(Value::Null);
    if json_out {
        println!("{}", pretty(if cmd == "show" { &m } else { &list }));
        return 0;
    }
    let items = list.as_array().cloned().unwrap_or_default();
    match cmd {
        "list" => {
            for s in &items {
                println!("{}\t{}\t{}", js_str(s.get("name")), js_str(s.get("window")), js_str(s.get("path")));
            }
        }
        "show" => {
            for l in m.get("lines").and_then(Value::as_array).into_iter().flatten() {
                println!("{}", js_str(l.get("text")));
            }
        }
        "commands" => {
            for c in &items {
                let state = if truthy(c.get("running")) { "running".to_string() } else { format!("exit {}", js_str(c.get("exit"))) };
                let secs = if c.get("seconds").is_none_or(Value::is_null) { String::new() } else { js_str(c.get("seconds")) };
                println!("{state}\t{secs}s\t{}", js_str(c.get("cmd")));
            }
        }
        _ => {
            let done: Vec<&Value> = items.iter().filter(|x| !truthy(x.get("running"))).collect();
            let Some(c) = done.last().copied().or(items.last()) else {
                eprintln!("mtty-screen: no command yet (only shell sessions of mtty log commands)");
                return 1;
            };
            if truthy(c.get("output")) {
                println!("{}", js_str(c.get("output")));
            }
            let running = truthy(c.get("running"));
            eprintln!("[{}] {}", if running { "still running".to_string() } else { format!("exit {}", js_str(c.get("exit"))) }, js_str(c.get("cmd")));
            let exit = c.get("exit").and_then(Value::as_f64).filter(|f| f.fract() == 0.0);
            return match exit {
                Some(e) if !running => e.clamp(0.0, 125.0) as i32,
                _ => 0,
            };
        }
    }
    0
}
