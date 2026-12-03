//! The notices of an agent transcript: the queued messages and task notifications of Claude Code (also written by the ACP
//! bridge), the subagent marks of a tool result, the usage limit in an error text, and the gateway notes of Hermes.
//! Pure: no I/O. Port of notices.js.

use super::text::{char_len, head};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::sync::LazyLock;

fn s<'a>(v: &'a Value, k: &str) -> Option<&'a str> {
    v.get(k).and_then(Value::as_str)
}

/// The text of a message that the user sent during a turn: Claude Code writes it as a "queued_command" attachment.
/// The prompt is a string, or a list of content blocks (newer versions, with no `origin`). A command of the system
/// (a task notification, a hook) has an `origin` that is not "human": it is no bubble. Returns "" for those.
pub fn queued_prompt(a: &Value) -> String {
    if s(a, "type") != Some("queued_command") {
        return String::new();
    }
    let origin = a.get("origin").filter(|o| !o.is_null() && *o != &Value::Bool(false));
    if let Some(o) = origin {
        if s(o, "kind") != Some("human") {
            return String::new();
        }
    }
    if let Some(m) = s(a, "commandMode") {
        if !m.is_empty() && m != "prompt" && origin.is_none() {
            return String::new();
        }
    }
    let text = match a.get("prompt") {
        Some(Value::String(p)) => p.clone(),
        Some(Value::Array(l)) => l.iter().filter(|b| s(b, "type") == Some("text")).filter_map(|b| s(b, "text")).collect::<Vec<_>>().join("\n"),
        _ => String::new(),
    };
    if text.trim().is_empty() { String::new() } else { text }
}

fn decode_entities(t: &str) -> String {
    t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
}

fn tag(raw: &str, name: &str) -> String {
    let open = format!("<{name}>");
    let close = format!("</{name}>");
    let Some(a) = raw.find(&open) else { return String::new() };
    let rest = &raw[a + open.len()..];
    let Some(b) = rest.find(&close) else { return String::new() };
    decode_entities(rest[..b].trim())
}

/// A `<task-notification>` of Claude Code (also written by the ACP bridge for a subagent that ended): a background task
/// ended, or a monitor sent an event. None for any other text. `text` is the summary, `event` the line that a monitor
/// saw, `status` completed, failed, killed or stopped (no status: an event, the task runs on), `tool` the call that started it.
pub fn task_notice(raw: &str) -> Option<Map<String, Value>> {
    if !raw.contains("<task-notification>") {
        return None;
    }
    let (event, status, tool) = (tag(raw, "event"), tag(raw, "status"), tag(raw, "tool-use-id"));
    let summary = short_summary(&tag(raw, "summary"));
    let mut m = Map::new();
    m.insert("text".into(), json!(if summary.is_empty() { "A background task sent an update".to_string() } else { summary }));
    m.insert("task".into(), json!(true));
    if !event.is_empty() {
        m.insert("event".into(), json!(if char_len(&event) > 400 { format!("{}...", head(&event, 397)) } else { event }));
    }
    if !status.is_empty() {
        m.insert("status".into(), json!(status));
    }
    if !tool.is_empty() {
        m.insert("tool".into(), json!(tool));
    }
    Some(m)
}

static BG_TASK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"(?s)^Background command "(.*)" (completed|failed|was stopped)(.*)$"#).unwrap());
static WS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s+").unwrap());

/// A summary in one line. A finished background command names the whole command: keep its first words.
fn short_summary(summary: &str) -> String {
    if let Some(c) = BG_TASK.captures(summary) {
        let cmd = WS.replace_all(&c[1], " ").trim().to_string();
        let cmd = if char_len(&cmd) > 40 { format!("{}...", head(&cmd, 37)) } else { cmd };
        return format!("Background command \"{cmd}\" {}{}", &c[2], &c[3]);
    }
    if char_len(summary) > 160 { format!("{}...", head(summary, 157)) } else { summary.to_string() }
}

/// The raw text of the prompt of a queued command.
pub fn queued_raw(a: &Value) -> String {
    match a.get("prompt") {
        Some(Value::String(p)) => p.clone(),
        Some(Value::Array(l)) => l.iter().map(|b| s(b, "text").unwrap_or("")).collect::<Vec<_>>().join("\n"),
        _ => String::new(),
    }
}

static TAGS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"<[^>]*>").unwrap());

/// A line of status for a system message that Claude Code queues: a finished background task or monitor event
/// (`<task-notification>` with a `<summary>`), or a prompt from a schedule. It is no bubble of the user. "" for a human prompt.
pub fn queued_notice(a: &Value) -> String {
    if s(a, "type") != Some("queued_command") || !queued_prompt(a).is_empty() {
        return String::new();
    }
    let raw = queued_raw(a);
    let summary = tag(&raw, "summary");
    if !summary.is_empty() {
        return short_summary(&summary);
    }
    let origin_kind = a.get("origin").and_then(|o| s(o, "kind")).unwrap_or("");
    let mode = s(a, "commandMode").unwrap_or("");
    if mode == "task-notification" || origin_kind == "task-notification" {
        return "A background task sent an update".into();
    }
    let text = WS.replace_all(&TAGS.replace_all(&raw, " "), " ").trim().to_string();
    let who = if !origin_kind.is_empty() && origin_kind != "human" { origin_kind } else if !mode.is_empty() && mode != "prompt" { mode } else { "" };
    if text.is_empty() || who.is_empty() {
        return String::new();
    }
    format!("{who}: {}", if char_len(&text) > 120 { format!("{}...", head(&text, 117)) } else { text })
}

/// The Hermes gateway writes the results of background subagents into the chat as a user message, marked as an internal
/// notification. It is not the user's words: a muted notice with its first line. None for a message of the user.
pub fn hermes_gateway_note(text: &str) -> Option<String> {
    static MARK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\[INTERNAL NOTIFICATION\b").unwrap());
    if !MARK.is_match(text) {
        return None;
    }
    let first = text
        .split('\n')
        .map(|l| l.trim_matches(|c: char| c == '-' || c.is_whitespace()).to_string())
        .find(|l| !l.is_empty() && !l.starts_with("[INTERNAL NOTIFICATION"))
        .unwrap_or_else(|| "A background task ended".into());
    Some(if char_len(&first) > 160 { format!("{}...", head(&first, 157)) } else { first })
}

static LIMIT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)(usage|rate|plan|session|weekly|5-hour|free usage) limit|limit (reached|exceeded)|hit your (usage )?limit|quota (exceeded|exhausted|reached)|exceeded your (current )?quota|RESOURCE_EXHAUSTED|FreeUsageLimit|too many requests|rate[- ]?limited|\b429\b").unwrap()
});
static ISO: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\b([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?:\.[0-9]+)?(?:Z|[+-][0-9]{2}:?[0-9]{2}))\b").unwrap());
static WAIT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)(?:try again|retry|resets?|available again|wait)\s+(?:in|after)\s+((?:[0-9]+\s*(?:hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b[\s,and]*)+)").unwrap()
});
static RETRY_AFTER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)retry-after:?\s*(([0-9]+))\b").unwrap());
static PART: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)([0-9]+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)?").unwrap());
static CLOCK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)(?:resets?|try again|available again|until)\s+(?:at\s+)?([0-9]{1,2})(?::([0-9]{2}))?\s*([ap]\.?m\.?)?").unwrap());

/// A date of ISO 8601 as ms since 1970, or None.
pub fn parse_iso(t: &str) -> Option<i64> {
    let b = t.as_bytes();
    let num = |a: usize, n: usize| -> Option<i64> { t.get(a..a + n)?.parse().ok() };
    let (y, mo, d, h, mi) = (num(0, 4)?, num(5, 2)?, num(8, 2)?, num(11, 2)?, num(14, 2)?);
    if b.get(4) != Some(&b'-') || b.get(10) != Some(&b'T') {
        return None;
    }
    let mut at = 16;
    let mut sec = 0.0f64;
    if b.get(at) == Some(&b':') {
        let end = t[at + 1..].find(|c: char| !(c.is_ascii_digit() || c == '.')).map(|e| at + 1 + e).unwrap_or(t.len());
        sec = t[at + 1..end].parse().ok()?;
        at = end;
    }
    let off_min: i64 = match b.get(at) {
        Some(b'Z') | None => 0,
        Some(c @ (b'+' | b'-')) => {
            let r = t[at + 1..].replace(':', "");
            let hh: i64 = r.get(0..2)?.parse().ok()?;
            let mm: i64 = r.get(2..4).and_then(|x| x.parse().ok()).unwrap_or(0);
            let v = hh * 60 + mm;
            if *c == b'+' { v } else { -v }
        }
        _ => return None,
    };
    let days = days_from_civil(y, mo, d);
    Some((days * 86400 + h * 3600 + mi * 60 - off_min * 60) * 1000 + (sec * 1000.0).round() as i64)
}

fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146097 + doe - 719468
}

/// The local time `h:m` of the day of `now_ms` (ms), or of the next day when it is past.
fn next_local(now_ms: i64, h: i32, m: i32) -> i64 {
    unsafe {
        let t: libc::time_t = (now_ms / 1000) as libc::time_t;
        let mut tm: libc::tm = std::mem::zeroed();
        libc::localtime_r(&t, &mut tm);
        tm.tm_hour = h;
        tm.tm_min = m;
        tm.tm_sec = 0;
        tm.tm_isdst = -1;
        let mut at = libc::mktime(&mut tm) as i64 * 1000;
        if at <= now_ms {
            tm.tm_mday += 1;
            tm.tm_isdst = -1;
            at = libc::mktime(&mut tm) as i64 * 1000;
        }
        at
    }
}

/// A usage or rate limit in the error text of an agent, or None. `Some(Some(s))`: the reset (seconds since 1970) when the
/// text names it: a clock time ("resets 6pm", "try again at 18:30"), a wait ("try again in 2 hours 5 minutes", "retry
/// after 120 seconds") or a date ("2026-11-24T03:00:00Z"). `Some(None)` when it names none. `now`: milliseconds.
/// The words come from the agents: Claude Code, Codex, OpenCode ("Free usage limit reached"), OpenRouter (429,
/// "rate-limited"), Antigravity and Gemini ("RESOURCE_EXHAUSTED", "quota"), Grok and Cursor ("usage limit").
pub fn limit_info(t: &str, now: i64) -> Option<Option<i64>> {
    if !LIMIT.is_match(t) {
        return None;
    }
    let sec = |ms: i64| ((ms as f64) / 1000.0).round() as i64;
    if let Some(c) = ISO.captures(t) {
        if let Some(at) = parse_iso(&c[1]) {
            if at > now {
                return Some(Some(sec(at)));
            }
        }
    }
    let wait = WAIT.captures(t).map(|c| c[1].to_string()).or_else(|| RETRY_AFTER.captures(t).map(|c| c[1].to_string()));
    if let Some(w) = wait {
        let mut ms: i64 = 0;
        for c in PART.captures_iter(&w) {
            let n: i64 = c[1].parse().unwrap_or(0);
            let k = c.get(2).map(|u| u.as_str().to_ascii_lowercase().chars().next().unwrap_or('s')).unwrap_or('s');
            ms += n * match k {
                'h' => 3_600_000,
                'm' => 60_000,
                _ => 1000,
            };
        }
        if ms > 0 {
            return Some(Some(sec(now + ms)));
        }
    }
    if let Some(c) = CLOCK.captures(t) {
        if c.get(2).is_some() || c.get(3).is_some() {
            let mut h: i32 = c[1].parse::<i32>().unwrap_or(0) % 24;
            let m: i32 = c.get(2).and_then(|x| x.as_str().parse().ok()).unwrap_or(0);
            let ap = c.get(3).map(|x| x.as_str().to_ascii_lowercase().chars().next().unwrap_or(' ')).unwrap_or(' ');
            if ap == 'p' && h < 12 {
                h += 12;
            }
            if ap == 'a' && h == 12 {
                h = 0;
            }
            return Some(Some(sec(next_local(now, h, m))));
        }
    }
    Some(None)
}

/// The subagent marks of a Claude Code tool result. running: the subagent works on after this result, until a notice names
/// its call: a background subagent ("Async agent launched"), or a SendMessage that resumed a subagent (its result names
/// resumedAgentId). subagent: the call starts a subagent (the SendMessage).
pub fn subagent_result(text: &str) -> Map<String, Value> {
    // The whole result is the JSON of SendMessage. A command output that only quotes the key is no subagent.
    let resumed = text.starts_with('{') && serde_json::from_str::<Value>(text).ok().is_some_and(|v| v.get("resumedAgentId").is_some_and(Value::is_string));
    let mut m = Map::new();
    if resumed {
        m.insert("running".into(), json!(true));
        m.insert("subagent".into(), json!(true));
    } else if text.starts_with("Async agent launched") {
        m.insert("running".into(), json!(true));
    }
    m
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn queued_prompt_is_a_message_sent_during_a_turn() {
        assert_eq!(queued_prompt(&json!({ "type": "queued_command", "commandMode": "prompt", "prompt": [{ "type": "text", "text": "hello" }, { "type": "text", "text": "world" }] })), "hello\nworld");
        assert_eq!(queued_prompt(&json!({ "type": "queued_command", "origin": { "kind": "human" }, "prompt": "hi" })), "hi");
        assert_eq!(queued_prompt(&json!({ "type": "queued_command", "commandMode": "task-notification", "origin": { "kind": "task-notification" }, "prompt": "<task-notification/>" })), "");
        assert_eq!(queued_prompt(&json!({ "type": "queued_command", "commandMode": "task-notification", "prompt": "x" })), "");
        assert_eq!(queued_prompt(&json!({ "type": "other" })), "");
        assert_eq!(queued_prompt(&json!({ "type": "queued_command", "prompt": [{ "type": "image" }] })), "");
    }

    #[test]
    fn queued_notice_is_one_line() {
        let tn = "<task-notification>\n<task-id>x</task-id>\n<summary>Background command \"sleep 6\" completed (exit code 0)</summary>\n</task-notification>";
        assert_eq!(queued_notice(&json!({ "type": "queued_command", "commandMode": "task-notification", "origin": { "kind": "task-notification" }, "prompt": tn })), "Background command \"sleep 6\" completed (exit code 0)");
        assert_eq!(queued_notice(&json!({ "type": "queued_command", "commandMode": "task-notification", "prompt": "<task-notification/>" })), "A background task sent an update");
        assert_eq!(queued_notice(&json!({ "type": "queued_command", "origin": { "kind": "schedule" }, "prompt": "check the build" })), "schedule: check the build");
        assert_eq!(queued_notice(&json!({ "type": "queued_command", "commandMode": "prompt", "prompt": [{ "type": "text", "text": "hi" }] })), "");
        assert_eq!(queued_notice(&json!({ "type": "other" })), "");
    }

    #[test]
    fn queued_notice_cuts_a_long_command_and_decodes_entities() {
        let cmd = "export A=1 &amp;&amp; (sh tools/fetch-xvfb.sh; sh gradlew assembleDebug --max-workers=2)";
        let out = queued_notice(&json!({ "type": "queued_command", "commandMode": "task-notification", "prompt": format!("<summary>Background command \"{cmd}\" completed (exit code 0)</summary>") }));
        assert_eq!(out, "Background command \"export A=1 && (sh tools/fetch-xvfb.sh...\" completed (exit code 0)");
    }

    #[test]
    fn hermes_gateway_note_is_not_the_users_words() {
        assert_eq!(hermes_gateway_note("--- ✓ TASK 2/2 done ---\nout\n[INTERNAL NOTIFICATION — generated by the Hermes gateway, not written by a human user]").as_deref(), Some("✓ TASK 2/2 done"));
        assert_eq!(hermes_gateway_note("count the files"), None);
    }

    #[test]
    fn limit_info_reads_the_reset() {
        let now = next_local(0, 0, 0); // any base: build 14:00 local of a fixed day
        let base = {
            unsafe {
                let mut tm: libc::tm = std::mem::zeroed();
                tm.tm_year = 2026 - 1900;
                tm.tm_mon = 10;
                tm.tm_mday = 23;
                tm.tm_hour = 14;
                tm.tm_isdst = -1;
                libc::mktime(&mut tm) as i64 * 1000
            }
        };
        let _ = now;
        let at = |h: i32, m: i32, day: i32| unsafe {
            let mut tm: libc::tm = std::mem::zeroed();
            tm.tm_year = 2026 - 1900;
            tm.tm_mon = 10;
            tm.tm_mday = day;
            tm.tm_hour = h;
            tm.tm_min = m;
            tm.tm_isdst = -1;
            libc::mktime(&mut tm) as i64
        };
        assert_eq!(limit_info("You've hit your limit · resets 6pm", base), Some(Some(at(18, 0, 23))));
        assert_eq!(limit_info("Usage limit reached. Try again at 1:30 PM.", base), Some(Some(at(13, 30, 24))));
        assert_eq!(limit_info("You have hit your usage limit. Try again in 2 hours 5 minutes.", base), Some(Some((base + 7_500_000) / 1000)));
        assert_eq!(limit_info("429 Too Many Requests. Retry after 120 seconds", base), Some(Some((base + 120_000) / 1000)));
        assert_eq!(limit_info("RESOURCE_EXHAUSTED: quota exceeded until 2026-11-24T03:00:00Z", base), Some(Some(parse_iso("2026-11-24T03:00:00Z").unwrap() / 1000)));
        assert_eq!(limit_info("{\"type\":\"FreeUsageLimitError\",\"message\":\"Free usage limit reached.\"}", base), Some(None));
        assert_eq!(limit_info("google/gemma is temporarily rate-limited upstream. Please retry shortly", base), Some(None));
        assert_eq!(limit_info("Model not found", base), None);
        assert_eq!(limit_info("", base), None);
    }

    #[test]
    fn task_notice_reads_events_and_ends() {
        let ev = "<task-notification>\n<task-id>b2yacu3ou</task-id>\n<summary>Monitor event: \"droplet ready + upload to amd\"</summary>\n<event>READY</event>\n</task-notification>";
        assert_eq!(Value::Object(task_notice(ev).unwrap()), json!({ "text": "Monitor event: \"droplet ready + upload to amd\"", "task": true, "event": "READY" }));
        let end = "<task-notification>\n<task-id>b2yacu3ou</task-id>\n<tool-use-id>toolu_1</tool-use-id>\n<status>stopped</status>\n<summary>Background command \"tail -F x &amp;&amp; y\" was stopped</summary>\n</task-notification>";
        assert_eq!(Value::Object(task_notice(end).unwrap()), json!({ "text": "Background command \"tail -F x && y\" was stopped", "task": true, "status": "stopped", "tool": "toolu_1" }));
        assert!(task_notice("hello").is_none());
    }

    #[test]
    fn subagent_result_only_trusts_the_send_message_json() {
        assert_eq!(Value::Object(subagent_result("{\"success\":true,\"message\":\"Resuming agent a4cd6be\",\"resumedAgentId\":\"a4cd6be4b11deb936\"}")), json!({ "running": true, "subagent": true }));
        assert_eq!(Value::Object(subagent_result("function subagentResult(text) {\n  const resumed = text.includes('\"resumedAgentId\"');")), json!({}));
        assert_eq!(Value::Object(subagent_result("Async agent launched successfully.")), json!({ "running": true }));
    }
}
