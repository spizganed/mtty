//! History, search and usage: the saved chats of every agent, their search, the token usage by day, chat sizes and the
//! subagent steps of native stores. Port of stores.js, codex-store.js, opencode-store.js, external.js, search.js,
//! usage.js, usagehistory.js, planusage.js, subagent-stats.js, chatsize.js, agy-subagents.js and those parts of server.js.
//! Owner: the history worker.

use crate::{Hub, Link};
use anyhow::Result;
use serde_json::Value;
use std::sync::Arc;

#[derive(Default)]
pub struct State {}

/// Messages: history, history-peek, history-hide, history-search, chat-size, usage-history, usage-all, usage-refresh, subagent.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let _ = (l, t, m);
    Ok(false)
}

/// Background jobs (the plan usage poll). Started once.
pub async fn start(hub: Arc<Hub>) {
    let _ = hub;
}
