//! Settings and the system: accounts (GitHub, GitLab), schedules, skills, MCP servers, agent CLI settings, projects,
//! workspaces and branches, storage and /tmp clean, files (cat, save, open), voice, the system update, tools info,
//! the svc/api/run relays to the app, the phone tools over HTTP (`POST /mcp`), process rules and the fake /proc files.
//! Port of schedules.js, skills.mjs, mcp.mjs, agent-config.mjs, workspaces.js, storage.js, storageinfo.js, tmpclean.js,
//! openpath.js, projecticon.js, voice.js, system-update.js, procs.js, installed.js, mcp-phone.mjs and those parts of server.js.
//! Owner: the settings worker.

use crate::{Hub, Link};
use anyhow::Result;
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::Value;
use std::sync::Arc;

#[derive(Default)]
pub struct State {}

/// Messages: svc, api, run (relays), accounts, account-*, schedules, schedule-*, skills, skill-*, mcp, agent_config,
/// projects, project-*, repos, workspace-*, branches, branch-use, storage-*, tmp-clean*, tools-info, cat, save, open,
/// voice-*, system, system-update, shells, visible-free settings.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let _ = (l, t, m);
    Ok(false)
}

/// `POST /mcp`: the phone tools as an MCP server over HTTP. Called for every HTTP request that is no WebSocket upgrade.
pub async fn mcp_http(hub: Arc<Hub>, method: &str, path: &str, headers: &HeaderMap, body: &[u8]) -> Response {
    let _ = (hub, method, path, headers, body);
    StatusCode::NOT_FOUND.into_response()
}

/// Startup work and background jobs: schedules, the /tmp clean, process rules, fake /proc files, CLI links.
pub async fn start(hub: Arc<Hub>) {
    let _ = hub;
}
