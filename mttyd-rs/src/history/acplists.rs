//! The session lists of the ACP agents with no store that mttyd reads (the rows of ACP_AGENTS with `list`: Cursor, Grok,
//! DeepSeek Harness), kept in `acp-sessions.json` (`{ <harness>: { at, sessions } }`) across restarts. A refresh starts the
//! agent and asks `session/list` (0.3 s for Grok, 2 s for Cursor, 9 s for DeepSeek Harness), so it runs in the background, one
//! at a time, at most every 10 minutes for each agent. History reads the file (`chats::chat_files`). Port of refreshAcpLists
//! and acpSessionList of server.js.

use crate::Hub;
use crate::acp_bridge::{ACP_AGENTS, SpawnIo, agent_spawn};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

/// An agent is asked at most this often.
const EVERY_MS: i64 = 10 * 60_000;
/// The agent must answer all pages within this time.
const ANSWER: Duration = Duration::from_secs(30);

#[derive(Default)]
pub struct Lists {
    busy: std::sync::atomic::AtomicBool,
}

/// Asks each listing agent whose list is older than 10 minutes, and writes the file. Returns at once; one refresh runs at a time.
pub fn refresh(hub: &Arc<Hub>) {
    if hub.history.acp_lists.busy.swap(true, std::sync::atomic::Ordering::AcqRel) {
        return;
    }
    let hub = hub.clone();
    tokio::spawn(async move {
        run(&hub).await;
        hub.history.acp_lists.busy.store(false, std::sync::atomic::Ordering::Release);
    });
}

async fn run(hub: &Arc<Hub>) {
    let file = hub.cfg.conf.join("acp-sessions.json");
    let mut data = crate::util::read_json(&file);
    if !data.is_object() {
        data = json!({});
    }
    let mut changed = false;
    for row in ACP_AGENTS.iter().filter(|r| r.list) {
        let now = crate::util::now_ms() as i64;
        let at = data[row.key]["at"].as_i64().unwrap_or(0);
        if now - at < EVERY_MS || !hub.cfg.home.join(".local/bin").join(row.program).exists() {
            continue;
        }
        let mut env: HashMap<String, String> = std::env::vars().collect();
        env.insert("HOME".into(), hub.cfg.home.display().to_string());
        let spawn = agent_spawn(row.key, &env, &SpawnIo::real());
        let found = match spawn {
            Ok(sp) => session_list(&sp.command, &sp.args, &sp.env, &hub.cfg.home).await,
            Err(e) => Err(e),
        };
        let sessions = match found {
            Ok(mut s) => {
                date_undated(&mut s, &data[row.key]["sessions"], &chrono::Utc::now().to_rfc3339());
                s
            }
            Err(e) => {
                eprintln!("session list of {}: {e}", row.key);
                data[row.key]["sessions"].as_array().cloned().unwrap_or_default()
            }
        };
        // A failed ask keeps the old sessions and counts as a try: the next one is in 10 minutes.
        data[row.key] = json!({ "at": crate::util::now_ms() as i64, "sessions": sessions });
        changed = true;
    }
    if changed && let Err(e) = crate::util::write_atomic(&file, data.to_string().as_bytes()) {
        eprintln!("acp session lists: {e}");
    }
}

/// A session with no `updatedAt` keeps the date of its first listing: the time of the refresh would put it on top each time.
fn date_undated(sessions: &mut [Value], old: &Value, now: &str) {
    for s in sessions.iter_mut().filter(|s| s.is_object() && !s["updatedAt"].is_string()) {
        let before = old.as_array().into_iter().flatten().find(|o| o["sessionId"] == s["sessionId"]);
        s["updatedAt"] = before.and_then(|o| o["updatedAt"].as_str()).unwrap_or(now).into();
    }
}

/// Starts an ACP agent, asks `session/list` (up to 5 pages) and ends it. Err after 30 s.
pub async fn session_list(command: &str, args: &[String], env: &[(String, String)], cwd: &std::path::Path) -> Result<Vec<Value>, String> {
    let mut child = tokio::process::Command::new(command)
        .args(args)
        .current_dir(cwd)
        .env_clear()
        .envs(env.iter().map(|(k, v)| (k, v)))
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::null())
        .kill_on_drop(true)
        .spawn()
        .map_err(|e| e.to_string())?;
    let mut stdin = child.stdin.take().ok_or("no stdin")?;
    let mut lines = BufReader::new(child.stdout.take().ok_or("no stdout")?).lines();
    let talk = async {
        let mut id = 0u32;
        let mut sessions: Vec<Value> = Vec::new();
        let ask = |method: &str, params: Value, id: &mut u32| {
            *id += 1;
            format!("{}\n", json!({ "jsonrpc": "2.0", "id": *id, "method": method, "params": params }))
        };
        stdin.write_all(ask("initialize", json!({ "protocolVersion": 1, "clientCapabilities": {} }), &mut id).as_bytes()).await.map_err(|e| e.to_string())?;
        while let Some(l) = lines.next_line().await.map_err(|e| e.to_string())? {
            let Ok(m) = serde_json::from_str::<Value>(&l) else { continue };
            // A line that answers no ask, a request or a notification of the agent: skip.
            if m["id"].as_u64() != Some(id as u64) || !m["method"].is_null() {
                continue;
            }
            if !m["error"].is_null() && m["error"] != json!(false) {
                return Err(m["error"]["message"].as_str().unwrap_or("error").to_string());
            }
            if id == 1 {
                stdin.write_all(ask("session/list", json!({}), &mut id).as_bytes()).await.map_err(|e| e.to_string())?;
                continue;
            }
            sessions.extend(m["result"]["sessions"].as_array().cloned().unwrap_or_default());
            match m["result"]["nextCursor"].as_str().filter(|c| !c.is_empty()) {
                Some(c) if id < 6 => stdin.write_all(ask("session/list", json!({ "cursor": c }), &mut id).as_bytes()).await.map_err(|e| e.to_string())?,
                _ => return Ok(sessions),
            }
        }
        Err("the agent ended".to_string())
    };
    let r = tokio::time::timeout(ANSWER, talk).await.unwrap_or_else(|_| Err("no answer in 30 s".into()));
    let _ = child.start_kill();
    r
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A fake agent in sh: answers initialize, then two pages of session/list.
    #[tokio::test]
    async fn the_pages_of_session_list_are_joined() {
        let script = r#"read a; echo '{"jsonrpc":"2.0","id":1,"result":{}}'; read b; echo '{"jsonrpc":"2.0","method":"note"}'; echo '{"jsonrpc":"2.0","id":2,"result":{"sessions":[{"sessionId":"a"}],"nextCursor":"c"}}'; read c; echo '{"jsonrpc":"2.0","id":3,"result":{"sessions":[{"sessionId":"b"}]}}'"#;
        let env = vec![("PATH".to_string(), std::env::var("PATH").unwrap_or_default())];
        let got = session_list("sh", &["-c".into(), script.into()], &env, std::path::Path::new("/")).await.unwrap();
        assert_eq!(got, vec![json!({ "sessionId": "a" }), json!({ "sessionId": "b" })]);
    }

    #[test]
    fn a_session_with_no_date_keeps_its_first_one() {
        let mut s = vec![json!({ "sessionId": "a" }), json!({ "sessionId": "b" }), json!({ "sessionId": "c", "updatedAt": "own" })];
        date_undated(&mut s, &json!([{ "sessionId": "a", "updatedAt": "first" }]), "now");
        assert_eq!(s.iter().map(|x| x["updatedAt"].as_str().unwrap()).collect::<Vec<_>>(), ["first", "now", "own"]);
    }

    #[tokio::test]
    async fn an_error_answer_fails_the_list() {
        let script = r#"read a; echo '{"jsonrpc":"2.0","id":1,"error":{"message":"no"}}'"#;
        let r = session_list("sh", &["-c".into(), script.into()], &[], std::path::Path::new("/")).await;
        assert_eq!(r.unwrap_err(), "no");
    }
}
