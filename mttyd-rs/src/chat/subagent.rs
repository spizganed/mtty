//! The steps of one Claude Code subagent (the Agent or Task tool) for the subagent view. Port of subagentSteps of server.js.
//! Claude Code writes each subagent next to the chat: `<chat>/subagents/agent-<id>.jsonl`, and `agent-<id>.meta.json` names the
//! tool call (`toolUseId`) that started it. The image blocks of a step go into the images of the feed of the session, so the
//! app can ask for them with `image`.

use super::items::{Images, chat_items};
use super::lock;
use crate::Hub;
use crate::history::agysub::subagent_stats;
use crate::util::{read_json, safe_list};
use anyhow::{Result, bail};
use regex::Regex;
use serde_json::{Value, json};
use std::path::Path;
use std::sync::{Arc, LazyLock};

/// Items of the subagent view (the same cap as the chat on a reset).
const MAX_HISTORY: usize = 400;

static TOOL_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_-]{1,100}$").unwrap());
static RESUMED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"\\?"resumedAgentId\\?":\s*\\?"([0-9A-Za-z_-]{1,100})"#).unwrap());

/// The chat items of one transcript line, with the images of the feed of `session` (a delegate transcript has the same shape).
pub fn feed_items(hub: &Hub, session: &str, line: &str) -> Vec<Value> {
    let mut g = lock(hub);
    let mut none = Images::new();
    let images = match g.feeds.get_mut(session) {
        Some(f) => &mut f.images,
        None => &mut none,
    };
    chat_items(line, images, false)
}

fn meta_done(meta: &Value) -> bool {
    ["finished", "stoppedByUser", "worktreeCleanlyRemoved"].iter().any(|k| super::headless::truthy(meta.get(*k)))
}

fn transcript_notified_done(transcript: &Path, tool: &str) -> bool {
    let Ok(text) = std::fs::read_to_string(transcript) else { return false };
    let needle = format!("<tool-use-id>{tool}</tool-use-id>");
    text.split('\n').any(|l| l.contains("<task-notification>") && l.contains(&needle) && l.contains("<status>"))
}

/// The steps of the subagent that tool call `tool` of the chat at `transcript` started: `{ found, title, done, items, stats }`.
pub fn claude_steps(hub: &Arc<Hub>, session: &str, transcript: &Path, tool: &str) -> Result<Value> {
    if !TOOL_OK.is_match(tool) {
        bail!("bad tool id");
    }
    let windows = read_json(&hub.cfg.status.parent().map(|p| p.join("context-windows.json")).unwrap_or_default());
    let window_of = |id: &str| windows.get(id).and_then(|w| w.get("contextWindow")).and_then(Value::as_i64);
    let mut g = lock(hub);
    let mut none = Images::new();
    let images = match g.feeds.get_mut(session) {
        Some(f) => &mut f.images,
        None => &mut none,
    };
    let mut steps = |text: &str, meta: &Value, done: bool| {
        let items: Vec<Value> = text.split('\n').filter(|l| !l.is_empty()).flat_map(|l| chat_items(l, images, true)).collect();
        let title = ["description", "agentType"].iter().find_map(|k| meta.get(*k).and_then(Value::as_str).filter(|s| !s.is_empty())).unwrap_or("Subagent");
        json!({ "found": true, "title": title, "done": done, "items": items[items.len().saturating_sub(MAX_HISTORY)..], "stats": subagent_stats(text, &window_of) })
    };
    let Some(dir) = transcript.to_str().and_then(|t| t.strip_suffix(".jsonl")).map(|t| Path::new(t).join("subagents")) else {
        return Ok(json!({ "found": false, "title": "Subagent", "done": true, "items": [] }));
    };
    for f in safe_list(&dir).into_iter().filter(|x| x.ends_with(".meta.json")) {
        let meta = read_json(&dir.join(&f));
        if meta.get("toolUseId").and_then(Value::as_str) != Some(tool) {
            continue;
        }
        let text = std::fs::read_to_string(dir.join(f.replace(".meta.json", ".jsonl"))).unwrap_or_default();
        let done = meta_done(&meta) || transcript_notified_done(transcript, tool);
        return Ok(steps(&text, &meta, done));
    }
    // A SendMessage that resumed a subagent: its result names the agent (resumedAgentId), which writes on in agent-<id>.jsonl.
    let mut agent = None;
    for l in std::fs::read_to_string(transcript).unwrap_or_default().split('\n') {
        if l.contains(tool) && l.contains("resumedAgentId") {
            agent = RESUMED.captures(l).map(|c| c[1].to_string()).or(agent);
        }
    }
    if let Some(a) = agent.filter(|a| dir.join(format!("agent-{a}.jsonl")).exists()) {
        let meta = read_json(&dir.join(format!("agent-{a}.meta.json")));
        let text = std::fs::read_to_string(dir.join(format!("agent-{a}.jsonl"))).unwrap_or_default();
        let done = meta_done(&meta) || transcript_notified_done(transcript, tool);
        return Ok(steps(&text, &meta, done));
    }
    Ok(json!({ "found": false, "title": "Subagent", "done": true, "items": [] }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_resumed_agent_is_named_in_the_result_line() {
        let l = r#"{"x":"{\"resumedAgentId\": \"ab-12\"}"}"#;
        assert_eq!(&RESUMED.captures(l).unwrap()[1], "ab-12");
    }

    #[test]
    fn meta_done_recognizes_worktree_removal() {
        assert!(meta_done(&json!({ "worktreeCleanlyRemoved": true })));
        assert!(meta_done(&json!({ "stoppedByUser": true })));
        assert!(meta_done(&json!({ "finished": true })));
        assert!(!meta_done(&json!({ "worktreeCleanlyRemoved": false })));
    }
}
