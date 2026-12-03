//! Chats: the `claude -p` stream-json driver (chat only), the bridges that speak the same stream (acp-bridge, pi-rpc-bridge),
//! the queue, permissions and prompts, the chat feed of each session, and messages to terminal windows.
//! Port of headless.js, fifo.js, permission.js, local-commands.js, chatfeed.js, transcript.js, text.js, tools.js,
//! attachments.js, sessionstate.js, notices.js, titles.js and the chat parts of server.js.
//! Owner: the chat worker. Contract: the functions below keep their signatures.

use crate::{Hub, Link};
use anyhow::{Result, bail};
use serde_json::{Map, Value};
use std::sync::Arc;
use std::time::Duration;

/// The chat state of all sessions.
#[derive(Default)]
pub struct State {}

/// Handles a message of a link that belongs to chats. Returns false for a message of another module.
/// Messages: send, stop, answer, unqueue, mode, model, effort, limit-wait, account, commands, image, upload, report.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let _ = (l, t, m);
    Ok(false)
}

/// Adds the chat fields of one session to its row in `sessions`/`status`: busy, prompt, mode, shells, shellTools,
/// cronTools, chat, caps, login, headless, limit, external, update, title, reply, replyAt, ready.
/// `host` is the PTY host entry of the session (id, name, cwd, title, status).
pub async fn decorate(hub: &Arc<Hub>, row: &mut Map<String, Value>, host: &Value) {
    let _ = (hub, row, host);
}

/// A link follows a session (`follow`, `attach`): join its chat feed, send the queue and the chat (a reset first).
pub async fn on_follow(l: &mut Link, session: &str) {
    let _ = (l, session);
}

/// A link stops following `session` (another follow or a close).
pub async fn on_leave(l: &mut Link, session: &str) {
    let _ = (l, session);
}

/// Sends a message to a session. A shell gets the text and a Return; an agent in a terminal a bracketed paste and a Return.
pub async fn send(hub: &Arc<Hub>, session: &str, text: &str) -> Result<()> {
    let list = hub.host_sessions().await;
    let Some(x) = list.iter().find(|x| x.get("id").and_then(Value::as_str) == Some(session)) else { bail!("can't find session: {session}") };
    let c = hub.host().await?;
    if x.get("name").and_then(Value::as_str).unwrap_or("shell") == "shell" {
        return c.write(session, format!("{text}\r").as_bytes()).await;
    }
    c.write(session, format!("\x1b[200~{text}\x1b[201~").as_bytes()).await?;
    tokio::time::sleep(Duration::from_millis(100)).await;
    c.write(session, b"\r").await
}

/// Background jobs of chats (the queue drain, the watcher of chat-only streams). Started once.
pub async fn start(hub: Arc<Hub>) {
    let _ = hub;
}
