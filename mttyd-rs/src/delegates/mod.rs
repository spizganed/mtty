//! Cross-harness delegates: another signed-in agent runs a task in its own process group and writes its stream.
//! Port of delegates.js and the delegate parts of server.js (runDelegateMcp, subagent-stop, delegates list).
//! Owner: the CLI worker.

use crate::{Hub, Link};
use anyhow::Result;
use serde_json::Value;
use std::sync::Arc;

#[derive(Default)]
pub struct State {}

/// Messages: subagent-stop, and `api` with cmd `delegate` (the CLI and the MCP route).
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let _ = (l, t, m);
    Ok(false)
}

/// Runs a delegate for the MCP tool `delegate` of `session`. Answers the `api-res` fields (ok, text or error).
pub async fn run_mcp(hub: &Arc<Hub>, text: &str, session: &str) -> Value {
    let _ = (hub, text, session);
    serde_json::json!({ "ok": false, "error": "delegates are not in the Rust mttyd yet" })
}

/// The steps of a delegate for the subagent view, if `tool` names one in `session`.
pub fn steps(hub: &Arc<Hub>, session: &str, tool: &str, parent_text: &str) -> Option<Value> {
    let _ = (hub, session, tool, parent_text);
    None
}
