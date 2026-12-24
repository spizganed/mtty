//! The daemon half of "Check mtty" (`self-check`, the app has the other half): the engine, the terminal host, the network of
//! the Linux system and the version and sign-in of each installed agent. One `self-check` answer for each part, as soon as
//! it is known, each with its own time limit. Only versions and yes or no go out: no path, name or login.

use super::common::capture;
use super::storage::first_version;
use super::sysops::{NODE_DIR, installed_agents, tool_bin, tool_signed_in};
use crate::{Hub, Sender};
use serde_json::{Value, json};
use std::sync::Arc;
use std::time::Duration;

const HOST_LIMIT: Duration = Duration::from_secs(5);

pub fn run(hub: Arc<Hub>, tx: Sender) {
    let send = move |part: &str, mut v: Value| {
        v["t"] = json!("self-check");
        v["part"] = json!(part);
        crate::send_json(&tx, v);
    };
    send("engine", json!({ "ok": true }));
    tokio::spawn(async move {
        let agents = installed_agents(&hub.cfg.home);
        let host = async {
            let v = tokio::time::timeout(HOST_LIMIT, async {
                let c = hub.host().await.ok()?;
                c.request("list", json!({})).await.ok()?;
                c.hello.lock().await.get("version").and_then(Value::as_u64)
            })
            .await
            .ok()
            .flatten();
            send("host", json!({ "ok": v.is_some(), "version": v, "old": v.is_some_and(|v| v < crate::ptyhost::VERSION) }));
        };
        let network = async {
            let c = capture("curl", &["-sS", "-o", "/dev/null", "--max-time", "6", "https://github.com"], None, &[]).await;
            send("network", json!({ "ok": c.code == 0 }));
        };
        let each = futures_util::future::join_all(agents.iter().map(|id| {
            let (hub, send) = (&hub, &send);
            async move {
                let version = match tool_bin(id) {
                    Some(b) => {
                        let cmd = format!("PATH=\"$HOME/.local/bin:$HOME/.opencode/bin:{NODE_DIR}/node/bin:$PATH\"; {b} --version 2>&1 | head -1");
                        first_version(&capture("timeout", &["8", "sh", "-c", &cmd], None, &[]).await.text)
                    }
                    None => None,
                };
                let signed = if *id == "claude" { json!(crate::agents::claude::account_list(&hub.cfg).iter().any(|a| a["signedIn"] == json!(true))) } else { tool_signed_in(&hub.cfg.home, id) };
                send("agent", json!({ "id": id, "version": version, "signedIn": signed }));
            }
        }));
        tokio::join!(host, network, each);
        send("done", json!({}));
    });
}
