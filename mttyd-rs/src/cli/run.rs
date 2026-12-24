//! mtty-run: run a command in another installed Linux system, or copy files into this one. The app does the work.
//!   mtty-run list | <system> <command...> | copy <system> <everything|projects|logins>
//! The output comes line by line. Exit code: that of the command; 3 when mttyd or the app does not answer.
//! Ctrl+C stops the command in the other system. Port of mtty-run.mjs.

use super::net::{self, Ev, INTERRUPTED, Ws, cannot_reach, js_str};
use serde_json::{Value, json};
use std::sync::atomic::Ordering;
use std::time::Duration;

/// One word is a line for the shell of the other system ("apt update && apt upgrade"). More words are a program and its
/// arguments: each keeps its spaces and quotes.
fn command_line(words: &[String]) -> String {
    match words {
        [line] => line.clone(),
        _ => words.iter().map(|w| crate::util::sh_quote(w)).collect::<Vec<_>>().join(" "),
    }
}

pub fn run(args: &[String]) -> i32 {
    let a = args.first().map(String::as_str);
    let b = args.get(1).map(String::as_str);
    let rest: &[String] = if args.len() > 2 { &args[2..] } else { &[] };
    let msg = match (a, b) {
        (Some("list"), _) => json!({ "t": "run", "op": "list" }),
        (Some("copy"), Some(distro)) if !distro.is_empty() && rest.first().is_some_and(|w| !w.is_empty()) => json!({ "t": "run", "op": "copy", "distro": distro, "what": rest[0] }),
        (Some(distro), Some(first)) if !distro.is_empty() && distro != "copy" && !first.is_empty() => {
            let mut words = vec![first.to_string()];
            words.extend(rest.iter().cloned());
            json!({ "t": "run", "op": "exec", "distro": distro, "command": command_line(&words) })
        }
        _ => {
            eprintln!("usage: mtty-run list | <system> <command...> | copy <system> <everything|projects|logins>");
            return 2;
        }
    };
    let Ok(token) = net::token() else {
        eprintln!("mtty-run: no token in ~/.config/mtty/token. Open mtty first.");
        return 3;
    };
    // Closing the link cancels the command in the app.
    net::catch_sigint();
    let mut ws = match Ws::connect(&token) {
        Ok(w) => w,
        Err(e) => {
            eprintln!("{}", cannot_reach("mtty-run", &e));
            return 3;
        }
    };
    ws.send(&msg);
    loop {
        if INTERRUPTED.load(Ordering::SeqCst) {
            ws.close();
            return 130;
        }
        match ws.recv(Duration::from_millis(200)) {
            Ev::Text(t) => {
                let Ok(m) = serde_json::from_str::<Value>(&t) else { continue };
                if m.get("t").and_then(Value::as_str) != Some("run-res") {
                    continue;
                }
                if m.get("line").is_some_and(|l| !l.is_null()) {
                    println!("{}", js_str(m.get("line")));
                }
                if net::truthy(m.get("done")) {
                    if net::truthy(m.get("error")) {
                        eprintln!("mtty-run: {}", js_str(m.get("error")));
                    }
                    ws.close();
                    return match m.get("code") {
                        Some(c) if !c.is_null() => c.as_f64().map(|f| f as i32).unwrap_or(1),
                        _ => 1,
                    };
                }
            }
            Ev::Timeout => {}
            // mttyd ended before the command did.
            Ev::Closed => {
                eprintln!("mtty-run: the link to mttyd closed");
                return 3;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn arguments_keep_their_quotes_and_one_word_is_a_shell_line() {
        let line = |w: &[&str]| super::command_line(&w.iter().map(|x| x.to_string()).collect::<Vec<_>>());
        assert_eq!(line(&["apt update && ls"]), "apt update && ls");
        let out = std::process::Command::new("sh").args(["-c", &line(&["printf", "%s|", "a b", "it's", "$HOME"])]).output().unwrap();
        assert_eq!(String::from_utf8_lossy(&out.stdout), "a b|it's|$HOME|");
    }
}
