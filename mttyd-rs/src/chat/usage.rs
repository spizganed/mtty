//! The usage and the working row of a chat-only session, from the state of its stream. Port of the parts of usage.js that
//! the chat reader uses (headlessUsage, headlessWorking, prettyModel, seedLimits, claudeSeedUsage).

use super::headless::StreamState;
use serde_json::{Value, json};

pub use crate::agents::pretty_model;

fn context_window_of(st: &StreamState) -> Option<Value> {
    let all = st.model_usage.as_ref()?.as_object()?;
    let model = st.model.clone().unwrap_or_default();
    if let Some(v) = all.get(&model) {
        return Some(v.clone());
    }
    if all.len() == 1 {
        return all.values().next().cloned();
    }
    let base = model.split('[').next().unwrap_or("").to_string();
    let hit: Vec<&String> = all.keys().filter(|k| !base.is_empty() && (k.starts_with(&base) || base.starts_with(k.split('[').next().unwrap_or("")))).collect();
    if hit.len() == 1 { all.get(hit[0]).cloned() } else { None }
}

fn n(u: &Value, k: &str) -> f64 {
    u.get(k).and_then(Value::as_f64).unwrap_or(0.0)
}

/// The context of the last request.
fn headless_context(st: &StreamState) -> Value {
    let (Some(u), Some(size)) = (st.last_usage.as_ref(), context_window_of(st).and_then(|w| w.get("contextWindow").and_then(Value::as_f64)).filter(|s| *s > 0.0)) else { return Value::Null };
    let used = n(u, "input_tokens") + n(u, "cache_read_input_tokens") + n(u, "cache_creation_input_tokens");
    json!({ "used_percentage": (used / size * 100.0).min(100.0), "total_input_tokens": used, "context_window_size": size })
}

/// The prompt cache: it lives from the last reply on, 1 h if the last cache write went to the 1 h cache, else 5 min.
fn headless_cache(st: &StreamState) -> Value {
    let (Some(u), Some(at)) = (st.last_usage.as_ref(), st.last_usage_at) else { return Value::Null };
    if at == 0 || n(u, "cache_read_input_tokens") + n(u, "cache_creation_input_tokens") == 0.0 {
        return Value::Null;
    }
    let one_hour = u.pointer("/cache_creation/ephemeral_1h_input_tokens").and_then(Value::as_f64).unwrap_or(0.0) > 0.0;
    let ttl = if one_hour { "1h".to_string() } else { st.cache_ttl.clone().unwrap_or_else(|| "5m".into()) };
    let used = n(u, "input_tokens") + n(u, "cache_read_input_tokens") + n(u, "cache_creation_input_tokens");
    json!({ "ttl": ttl, "expiresAt": at + if ttl == "1h" { 3600 } else { 300 }, "hitRatio": null, "coldTokens": used })
}

/// Threshold of context tokens at which a cold cache triggers auto-handoff to a fresh session.
pub const COLD_HANDOFF_TOKENS: u64 = 100_000;

/// Cache warmth and handoff decision for auto-resume at `at_sec` (Unix seconds).
/// Returns `(will_hand_off, cold_tokens)`:
/// - `cold_tokens`: context tokens when prompt cache will be cold at `at_sec`, else `None`.
/// - `will_hand_off`: true when `mode == "new"`, or `mode == "auto"` with cold cache and `tokens >= 100_000`.
pub fn limit_handoff(st: &StreamState, at_sec: f64, mode: &str) -> (bool, Option<u64>) {
    let cache = headless_cache(st);
    let cold_tokens = match (cache.get("expiresAt").and_then(Value::as_f64), cache.get("coldTokens").and_then(Value::as_f64)) {
        (Some(exp), Some(tok)) if exp <= at_sec && tok > 0.0 => Some(tok.round() as u64),
        _ => None,
    };
    let will_hand_off = match mode {
        "new" => true,
        "same" => false,
        _ => cold_tokens.is_some_and(|t| t >= COLD_HANDOFF_TOKENS),
    };
    (will_hand_off, cold_tokens)
}

/// The usage of a chat-only session, or null before the first message names a model.
pub fn headless_usage(st: &StreamState) -> Value {
    let Some(model) = st.model.as_ref().filter(|m| !m.is_empty()) else { return Value::Null };
    let lim = |k: &str| st.limits.as_ref().and_then(|l| l.get(k)).filter(|v| !v.is_null()).cloned().unwrap_or(Value::Null);
    let windows: Vec<Value> = st
        .limits
        .as_ref()
        .and_then(|l| l.get("extra"))
        .and_then(Value::as_array)
        .map(|a| a.iter().map(|x| json!({ "label": x["label"], "used_percentage": x["used_percentage"], "resets_at": x["resets_at"] })).collect())
        .unwrap_or_default();
    json!({
        "fiveHour": lim("fiveHour"), "sevenDay": lim("sevenDay"), "context": headless_context(st), "model": pretty_model(model), "modelId": model,
        "effort": st.effort, "cache": headless_cache(st), "windows": windows,
    })
}

/// A turn with no line from the agent for this long counts as silent.
pub const STALL_MS: u64 = 20_000;
/// The same for a message that an agent with no retry reports did not take yet: it can think on before it reads it.
const UNTAKEN_QUIET_MS: u64 = 120_000;

/// The working row of a chat-only session and a signature that changes when it changes. `retries`: the agent reports its
/// own failed requests (Claude Code and pi send api_retry); its silence is a long think. The others (Antigravity) report none, and they think in silence too: the row says how long,
/// never that a connection is lost. mttyd cannot know that.
pub fn headless_working(st: &StreamState, now: u64, retries: bool) -> (Value, String) {
    let count = st.retry.as_ref().map(|r| format!("Retry {}{}", r.attempt, r.max.map(|m| format!("/{m}")).unwrap_or_default()));
    let wait = st.retry.as_ref().and_then(|r| r.until).map(|u| ((u as f64 - now as f64) / 1000.0).ceil() as i64).unwrap_or(0);
    let quiet = if st.busy && st.retry.is_none() && st.pending.is_empty() && st.running.is_empty() && st.last_at > 0 { now.saturating_sub(st.last_at) } else { 0 };
    let why = st.retry.as_ref().map(|r| [r.cause.clone(), if wait > 0 { Some(format!("next try in {wait} s")) } else { None }].into_iter().flatten().collect::<Vec<_>>().join(" · ")).unwrap_or_default();
    let untaken = if quiet > 0 && st.sent_at > st.last_at { now.saturating_sub(st.sent_at) } else { 0 };
    let detail: Option<String> = if st.retry.is_some() {
        Some(if why.is_empty() { count.unwrap_or_default() } else { format!("{}: {why}", count.unwrap_or_default()) })
    } else if untaken > 0 {
        (untaken >= if retries { STALL_MS } else { UNTAKEN_QUIET_MS }).then(|| format!("No answer since your message for {} s. If it stays, close the chat and resume it from History", untaken / 1000))
    } else if quiet >= STALL_MS && !retries {
        Some(if quiet < 60_000 { format!("Thinking for {} s", quiet / 1000) } else { format!("Thinking for {} min", quiet / 60_000) })
    } else {
        None
    };
    if !st.busy {
        return (Value::Null, "null".into());
    }
    let sig = format!("busy|{}", detail.clone().unwrap_or_else(|| "null".into()));
    (json!({ "detail": detail }), sig)
}

/// A new chat reports its own plan limits only after its first request: until then it shows `limits` of an earlier chat.
/// A window that has reset since is left out. `now` is in s since 1970.
pub fn seed_limits(mut usage: Value, limits: &Value, now: f64) -> Value {
    let fresh = |w: &Value| if !w.is_null() && !w.get("resets_at").and_then(Value::as_f64).is_some_and(|r| r > 0.0 && r < now) { w.clone() } else { Value::Null };
    for k in ["fiveHour", "sevenDay"] {
        if usage[k].is_null() {
            usage[k] = fresh(limits.get(k).unwrap_or(&Value::Null));
        }
    }
    usage
}

/// The usage of a new Claude Code window before its first message: the default model and the limits of an earlier chat.
pub fn claude_seed_usage(model_id: Option<&str>, limits: &Value, now: f64) -> Value {
    let u = seed_limits(
        json!({ "fiveHour": null, "sevenDay": null, "context": null, "model": model_id.map(pretty_model), "modelId": model_id, "effort": null, "cache": null }),
        limits,
        now,
    );
    if u["model"].is_null() && u["fiveHour"].is_null() && u["sevenDay"].is_null() { Value::Null } else { u }
}

#[cfg(test)]
mod tests {
    use super::*;
    use super::super::headless::Retry;

    #[test]
    fn model_names() {
        assert_eq!(pretty_model("claude-opus-4-1-20250805"), "Opus 4.1");
        assert_eq!(pretty_model("claude-haiku-5-5"), "Haiku 5.5");
        assert_eq!(pretty_model("deepseek/deepseek-chat"), "deepseek-chat");
        assert_eq!(pretty_model("Claude Haiku 5.5"), "Haiku 5.5");
        assert_eq!(pretty_model("gemini-4-hydrogen-tiered-high"), "Hydrogen 4");
    }

    #[test]
    fn a_retry_shows_its_cause_and_the_wait() {
        let now = 1_000_000;
        let st = StreamState { busy: true, since: now - 12_000, retry: Some(Retry { attempt: 2.0, max: Some(10.0), error: String::new(), cause: Some("No connection to the service".into()), until: Some(now + 4_200) }), ..Default::default() };
        assert_eq!(headless_working(&st, now, false).0["detail"], "Retry 2/10: No connection to the service · next try in 5 s");
        let st = StreamState { busy: true, since: now, ..Default::default() };
        assert_eq!(headless_working(&st, now, false).0["detail"], Value::Null);
    }

    #[test]
    fn a_silent_turn_says_how_long_but_not_while_a_tool_runs() {
        let now = 5_000_000;
        let base = StreamState { busy: true, since: now - 60_000, ..Default::default() };
        let st = StreamState { last_at: now - STALL_MS - 25_000, ..base.clone() };
        assert_eq!(headless_working(&st, now, false).0["detail"], "Thinking for 45 s");
        assert_eq!(headless_working(&StreamState { last_at: now - 130_000, ..base.clone() }, now, false).0["detail"], "Thinking for 2 min");
        let st = StreamState { last_at: now - 5_000, ..base.clone() };
        assert_eq!(headless_working(&st, now, false).0["detail"], Value::Null);
        let untaken = StreamState { last_at: now - 600_000, sent_at: now - STALL_MS - 5_000, ..base.clone() };
        assert!(headless_working(&untaken, now, true).0["detail"].as_str().unwrap().starts_with("No answer since your message for 25 s"));
        assert_eq!(headless_working(&untaken, now, false).0["detail"], Value::Null, "a silent agent can think on before it reads a message");
        let st = StreamState { sent_at: now - 5_000, ..untaken };
        assert_eq!(headless_working(&st, now, false).0["detail"], Value::Null);
        let mut st = StreamState { last_at: now - 60_000, ..base.clone() };
        st.running.insert("t1".into());
        assert_eq!(headless_working(&st, now, false).0["detail"], Value::Null);
    }

    #[test]
    fn limit_handoff_respects_cache_warmth_threshold_and_mode() {
        let mut big = StreamState::default();
        big.last_usage = Some(json!({ "input_tokens": 5_000, "cache_read_input_tokens": 115_000, "cache_creation_input_tokens": 0 }));
        big.last_usage_at = Some(1_000);
        big.cache_ttl = Some("5m".into()); // expiresAt = 1300

        // Warm cache (at_sec = 1200 < 1300): never cold; only mode == "new" hands off.
        assert_eq!(limit_handoff(&big, 1200.0, "auto"), (false, None));
        assert_eq!(limit_handoff(&big, 1200.0, "same"), (false, None));
        assert_eq!(limit_handoff(&big, 1200.0, "new"), (true, None));

        // Cold cache (at_sec = 1300 >= 1300) with 120k >= 100k tokens: auto & new hand off, same stays.
        assert_eq!(limit_handoff(&big, 1300.0, "auto"), (true, Some(120_000)));
        assert_eq!(limit_handoff(&big, 1500.0, "same"), (false, Some(120_000)));
        assert_eq!(limit_handoff(&big, 1500.0, "new"), (true, Some(120_000)));

        // Cold cache with < 100k tokens: auto stays in same session, coldTokens still reported.
        let mut small = big.clone();
        small.last_usage = Some(json!({ "input_tokens": 1_000, "cache_read_input_tokens": 50_000 }));
        assert_eq!(limit_handoff(&small, 1500.0, "auto"), (false, Some(51_000)));
        assert_eq!(limit_handoff(&small, 1500.0, "new"), (true, Some(51_000)));
    }
}
