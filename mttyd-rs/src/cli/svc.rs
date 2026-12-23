//! mtty-svc: the Services screen from a shell. It asks the app through mttyd, which runs in the same Linux system.
//! The list itself is ~/.config/mtty/services.toml: an agent adds an entry there, and the app starts it.
//!   mtty-svc list [--json] | status <id> [--json] | start|stop|restart <id> | logs <id> [lines]
//! Exit code 0 on success, 1 when the app says no or a start fails, 3 when mttyd does not answer. Port of mtty-svc.mjs.

use super::net::{self, Ws, cannot_reach, js_number, js_str, pretty, truthy};
use serde_json::{Value, json};

pub fn run(args: &[String]) -> i32 {
    let json_out = args.iter().any(|a| a == "--json");
    let rest: Vec<&String> = args.iter().filter(|a| *a != "--json").collect();
    let Some(cmd) = rest.first() else {
        eprintln!("usage: mtty-svc list [--json] | status <id> | start|stop|restart <id> | logs <id> [lines]");
        return 2;
    };
    let id = rest.get(1).map(|s| s.as_str());
    let lines = js_number(rest.get(2).map(|s| s.as_str()), 200.0);
    let Ok(token) = net::token() else {
        eprintln!("mtty-svc: no token in ~/.config/mtty/token. Open mtty first.");
        return 3;
    };
    let mut ws = match Ws::connect(&token) {
        Ok(w) => w,
        Err(e) => {
            eprintln!("{}", cannot_reach("mtty-svc", &e));
            return 3;
        }
    };
    let mut req = json!({ "t": "svc", "cmd": cmd, "session": std::env::var("MTTY_SESSION").unwrap_or_default() });
    if let Some(i) = id {
        req["id"] = json!(i);
    }
    req["lines"] = lines;
    ws.send(&req);
    // The app waits for the service: 25 s.
    let Some(m) = ws.wait_for("svc-res", 25) else {
        eprintln!("mtty-svc: the app did not answer");
        return 3;
    };
    ws.close();
    if !truthy(m.get("ok")) {
        eprintln!("mtty-svc: {}", js_str(m.get("error")));
        return 1;
    }
    if json_out {
        let v = [m.get("services"), m.get("service")].into_iter().flatten().find(|v| !v.is_null()).unwrap_or(&m);
        println!("{}", pretty(v));
        return 0;
    }
    if truthy(m.get("services")) {
        let rows: Vec<[String; 4]> = m["services"].as_array().map(|a| {
            a.iter().map(|s| [js_str(s.get("id")), js_str(s.get("state")), js_str(s.get("label")), if s.get("port").is_none_or(Value::is_null) { String::new() } else { js_str(s.get("port")) }]).collect()
        }).unwrap_or_default();
        let w: Vec<usize> = (0..4).map(|i| rows.iter().map(|r| r[i].chars().count()).max().unwrap_or(0).max(4)).collect();
        for r in &rows {
            let line: Vec<String> = (0..4).map(|i| format!("{:<width$}", r[i], width = w[i])).collect();
            println!("{}", line.join("  ").trim_end());
        }
    } else if truthy(m.get("service")) {
        let s = &m["service"];
        let port = if truthy(s.get("port")) { format!(" on 127.0.0.1:{}", js_str(s.get("port"))) } else { String::new() };
        let err = if truthy(s.get("error")) { format!(" ({})", js_str(s.get("error"))) } else { String::new() };
        println!("{}: {}{port}{err} \u{2014} {}", js_str(s.get("id")), js_str(s.get("state")), js_str(s.get("label")));
    } else if truthy(m.get("lines")) {
        for l in m["lines"].as_array().into_iter().flatten() {
            println!("{}", js_str(Some(l)));
        }
    } else if truthy(m.get("state")) {
        println!("{}: {}", id.unwrap_or("undefined"), js_str(m.get("state")));
        // The app answers ok also when the start failed. "stopped" is fine: a one-time script can be done already.
        if cmd.as_str() != "stop" && js_str(m.get("state")) == "failed" {
            return 1;
        }
    } else {
        println!("{m}");
    }
    0
}
