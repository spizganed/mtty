//! The usage message that the app shows (the rings, the model pill), built from what each kind of agent reports. Port of
//! usage.js. The input is what the agent wrote; the output is the object for `{ t: 'usage', usage }`.

use super::timeutil::parse_ts;
use regex::Regex;
use serde_json::{Map, Value, json};
use std::sync::OnceLock;

/// A number as JSON the way JavaScript prints it: an integer value has no fraction.
pub fn num(x: f64) -> Value {
    if x.is_finite() && x.fract() == 0.0 && x.abs() < 9e15 { json!(x as i64) } else { json!(x) }
}

fn re(cell: &'static OnceLock<Regex>, p: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(p).expect("regex"))
}

/// "claude-opus-4-1-20250805" shows as "Opus 4.1". The prefix of the Hermes plugin goes ("claude-subscription-directsdk-experimental:haiku"
/// shows as "Haiku"). A "provider/model" id shows the model only. A display name drops its maker prefix ("Claude Haiku 5.5" shows
/// as "Haiku 5.5"). Only a Claude id gets a made name; another id keeps its spelling.
pub fn pretty_model(id: &str) -> String {
    static A: OnceLock<Regex> = OnceLock::new();
    static B: OnceLock<Regex> = OnceLock::new();
    static C: OnceLock<Regex> = OnceLock::new();
    static D: OnceLock<Regex> = OnceLock::new();
    static T: OnceLock<Regex> = OnceLock::new();
    static K: OnceLock<Regex> = OnceLock::new();
    static V: OnceLock<Regex> = OnceLock::new();
    let bare = re(&A, r"^claude-subscription[0-9A-Za-z_-]*:").replace(id, "claude-").into_owned();
    let bare = re(&B, r"^[0-9A-Za-z_.-]+/").replace(&bare, "").into_owned();
    let bare = re(&C, r"\[.*\]$").replace(&bare, "").into_owned();
    let bare = re(&D, r"^(Claude|Gemini) (\S)").replace(&bare, "$2").into_owned();
    // Gemini ids of the tiered, internal line ("gemini-4-hydrogen-tiered-high") show the code name and the version: "Hydrogen 4".
    if let Some(t) = re(&T, r"^gemini-([0-9]+(?:\.[0-9]+)?)-([a-z]+)-tiered(?:-[a-z]+)?$").captures(&bare) {
        let name = &t[2];
        let mut c = name.chars();
        let first = c.next().map(|x| x.to_uppercase().collect::<String>()).unwrap_or_default();
        return format!("{first}{} {}", c.as_str(), &t[1]);
    }
    if !re(&K, r"^claude-|^(opus|sonnet|haiku|fable)\b").is_match(&bare) {
        return bare;
    }
    let s = bare.strip_prefix("claude-").unwrap_or(&bare).to_string();
    let s = re(&V, r"-([0-9]+)-([0-9]+)(?:-[0-9]+)?$").replace(&s, " $1.$2").into_owned();
    let mut c = s.chars();
    match c.next() {
        Some(f) => format!("{}{}", f.to_uppercase(), c.as_str()),
        None => s,
    }
}

fn nz(v: &Value) -> f64 {
    v.as_f64().unwrap_or(0.0)
}

fn context_window_of(st: &Value) -> Option<Value> {
    let all = st["modelUsage"].as_object()?;
    let model = st["model"].as_str().unwrap_or("");
    if let Some(m) = all.get(model) {
        return Some(m.clone());
    }
    if all.len() == 1 {
        return all.values().next().cloned();
    }
    static R: OnceLock<Regex> = OnceLock::new();
    let r = re(&R, r"\[.*\]$");
    let base = r.replace(model, "").into_owned();
    let hits: Vec<&Value> = all.iter().filter(|(k, _)| !base.is_empty() && (k.starts_with(&base) || base.starts_with(r.replace(k, "").as_ref()))).map(|(_, v)| v).collect();
    if hits.len() == 1 { Some(hits[0].clone()) } else { None }
}

fn used_tokens(u: &Value) -> f64 {
    nz(&u["input_tokens"]) + nz(&u["cache_read_input_tokens"]) + nz(&u["cache_creation_input_tokens"])
}

/// The context of the last request, from a chat-only (headless) state `st`. The key of modelUsage can differ from the init
/// model (a date or a [1m] suffix): fall back to the only entry, or to the one key that starts like the model. With several
/// models and no match, the size is unknown.
pub fn headless_context(st: &Value) -> Value {
    let u = &st["lastUsage"];
    let size = context_window_of(st).map(|w| nz(&w["contextWindow"])).unwrap_or(0.0);
    if !u.is_object() || size == 0.0 {
        return Value::Null;
    }
    let used = used_tokens(u);
    json!({ "used_percentage": ((used / size) * 100.0).min(100.0), "total_input_tokens": num(used), "context_window_size": num(size) })
}

/// The prompt cache of a chat-only session: it lives from the last reply on, 1 h if the last cache write went to the 1 h
/// cache, else 5 min.
pub fn headless_cache(st: &Value) -> Value {
    let u = &st["lastUsage"];
    let at = nz(&st["lastUsageAt"]);
    if !u.is_object() || at == 0.0 || nz(&u["cache_read_input_tokens"]) + nz(&u["cache_creation_input_tokens"]) == 0.0 {
        return Value::Null;
    }
    let ttl = if nz(&u["cache_creation"]["ephemeral_1h_input_tokens"]) > 0.0 { "1h" } else { st["cacheTtl"].as_str().filter(|s| !s.is_empty()).unwrap_or("5m") };
    json!({ "ttl": ttl, "expiresAt": num(at + if ttl == "1h" { 3600.0 } else { 300.0 }), "hitRatio": null, "coldTokens": num(used_tokens(u)) })
}

/// The usage of a chat-only session, or null before the first message names a model.
pub fn headless_usage(st: &Value) -> Value {
    let Some(model) = st["model"].as_str().filter(|m| !m.is_empty()) else { return Value::Null };
    let limit = |k: &str| if st["limits"][k].is_object() { st["limits"][k].clone() } else { Value::Null };
    let windows: Vec<Value> = st["limits"]["extra"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().map(|x| {
        let mut o = Map::new();
        for k in ["label", "used_percentage", "resets_at"] {
            if let Some(v) = x.get(k) {
                o.insert(k.into(), v.clone());
            }
        }
        Value::Object(o)
    }).collect();
    json!({ "fiveHour": limit("fiveHour"), "sevenDay": limit("sevenDay"), "context": headless_context(st), "model": pretty_model(model), "modelId": model,
        "effort": st["effort"].as_str().filter(|e| !e.is_empty()), "cache": headless_cache(st), "windows": windows })
}

/// A turn with no line from the agent for this long counts as silent (see `headless_working`).
pub const STALL_MS: f64 = 20_000.0;

pub struct Retry {
    pub attempt: i64,
    pub max: Option<i64>,
    pub cause: Option<String>,
    /// Epoch ms of the next try.
    pub until: Option<f64>,
}

/// The part of a chat-only state that the working row reads.
#[derive(Default)]
pub struct WorkState {
    pub busy: bool,
    pub retry: Option<Retry>,
    /// The tool calls that wait for an answer of the user, and the tools that run.
    pub pending: usize,
    pub running: usize,
    pub last_at: f64,
    pub sent_at: f64,
}

/// The working row of a chat-only session: `(working, sig)`, the message and a signature that changes when the message
/// changes. `now` is in ms. `retries`: the agent reports its own failed requests (Claude Code and pi send api_retry). Its
/// silence is a long think, so "No answer from the service" is only for the agents that report none.
pub fn headless_working(st: &WorkState, now: f64, retries: bool) -> (Value, String) {
    // A retry: its count, its cause and the wait before the next try: "Retry 2/3: No connection to the service · next try in 4 s".
    let count = st.retry.as_ref().map(|r| format!("Retry {}{}", r.attempt, r.max.filter(|m| *m != 0).map(|m| format!("/{m}")).unwrap_or_default()));
    let wait = st.retry.as_ref().and_then(|r| r.until).map(|u| ((u - now) / 1000.0).ceil()).unwrap_or(0.0);
    // An agent that reports no retries is only silent: after STALL_MS with no line, no tool that runs and no question to the
    // user, the line says for how long. A long think streams its thoughts, so it is not silent.
    let quiet = if st.busy && st.retry.is_none() && st.pending == 0 && st.running == 0 && st.last_at != 0.0 { now - st.last_at } else { 0.0 };
    // No line since the user's message: the agent has not taken it (a dead or frozen process). The service was never asked.
    let untaken = if quiet != 0.0 && st.sent_at > st.last_at { now - st.sent_at } else { 0.0 };
    let detail: Option<String> = if let Some(r) = &st.retry {
        let why = [r.cause.clone().filter(|c| !c.is_empty()), if wait > 0.0 { Some(format!("next try in {wait} s")) } else { None }].into_iter().flatten().collect::<Vec<_>>().join(" · ");
        let count = count.unwrap_or_default();
        Some(if why.is_empty() { count } else { format!("{count}: {why}") })
    } else if untaken != 0.0 {
        if untaken >= STALL_MS { Some(format!("No answer since your message for {} s. If it stays, close the chat and resume it from History", (untaken / 1000.0).floor())) } else { None }
    } else if quiet >= STALL_MS && !retries {
        Some(format!("No answer from the service for {} s", (quiet / 1000.0).floor()))
    } else {
        None
    };
    // The app shows a spinner and only this reason: no word, time or tokens (the tool calls show the progress).
    if st.busy {
        let sig = format!("busy|{}", detail.clone().unwrap_or_else(|| "null".into()));
        (json!({ "detail": detail }), sig)
    } else {
        (Value::Null, "null".into())
    }
}

/// The plan limits of the account are the same in every chat. A new chat reports its own only after its first request: until
/// then it shows `limits` ({ fiveHour, sevenDay }) of an earlier chat. A window that has reset since is left out. `now` is in s.
pub fn seed_limits(usage: &Value, limits: &Value, now: f64) -> Value {
    let fresh = |w: &Value| if w.is_object() && !(w["resets_at"].as_f64().is_some_and(|r| r != 0.0 && r < now)) { w.clone() } else { Value::Null };
    let pick = |k: &str| if usage[k].is_object() { usage[k].clone() } else { fresh(&limits[k]) };
    let mut out = usage.clone();
    out["fiveHour"] = pick("fiveHour");
    out["sevenDay"] = pick("sevenDay");
    out
}

/// The usage of a new Claude Code window before its first status line: the default model and the limits of an earlier chat, or null.
pub fn claude_seed_usage(model_id: Option<&str>, limits: &Value, now: f64) -> Value {
    let model_id = model_id.filter(|m| !m.is_empty());
    let base = json!({ "fiveHour": null, "sevenDay": null, "context": null, "model": model_id.map(pretty_model), "modelId": model_id, "effort": null, "cache": null });
    let u = seed_limits(&base, limits, now);
    if u["model"].is_string() || u["fiveHour"].is_object() || u["sevenDay"].is_object() { u } else { Value::Null }
}

/// The weekly windows of one model ("Fable (7 days)") from the `get_usage` answer of Claude Code. resets_at is an ISO date there.
pub fn scoped_windows(rate_limits: &Value) -> Vec<Value> {
    rate_limits["model_scoped"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter(|m| m["display_name"].as_str().is_some_and(|d| !d.is_empty())).map(|m| {
        let at = m["resets_at"].as_str().and_then(parse_ts).map(|ms| ms.div_euclid(1000)).filter(|s| *s != 0);
        json!({ "label": format!("{} (7 days)", m["display_name"].as_str().unwrap_or("")), "used_percentage": m.get("utilization").filter(|v| !v.is_null()).cloned().unwrap_or(json!(0)), "resets_at": at })
    }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pretty_model_names() {
        let p = pretty_model;
        assert_eq!(p("claude-opus-4-1-20250805"), "Opus 4.1");
        assert_eq!(p("claude-subscription-directsdk-experimental:haiku"), "Haiku");
        assert_eq!(p("qwen3:8b"), "qwen3:8b");
        assert_eq!(p("gemini-4-hydrogen-tiered-high"), "Hydrogen 4");
        assert_eq!(p("claude-haiku-5-5"), "Haiku 5.5");
        assert_eq!(p("gpt-5"), "gpt-5");
        assert_eq!(p("Claude Haiku 5.5"), "Haiku 5.5");
        assert_eq!(p("Gemini Flash"), "Flash");
        assert_eq!(p("claude-sonnet-5-5[1m]"), "Sonnet 5.5");
        assert_eq!(p("anthropic/claude-sonnet-5-5"), "Sonnet 5.5");
        assert_eq!(p("custom:DeepSeek-V4.1-Flash"), "custom:DeepSeek-V4.1-Flash");
        assert_eq!(p("opus"), "Opus");
        assert_eq!(p("amd-tokenlab/DeepSeek-V4.1-Flash"), "DeepSeek-V4.1-Flash");
    }

    #[test]
    fn context_is_used_tokens_over_the_window_capped() {
        let mut st = json!({ "model": "m", "lastUsage": { "input_tokens": 10, "cache_read_input_tokens": 80, "cache_creation_input_tokens": 10 }, "modelUsage": { "m": { "contextWindow": 200 } } });
        assert_eq!(headless_context(&st), json!({ "used_percentage": 50.0, "total_input_tokens": 100, "context_window_size": 200 }));
        st["lastUsage"]["input_tokens"] = json!(1000);
        assert_eq!(headless_context(&st)["used_percentage"], json!(100.0));
    }

    #[test]
    fn context_model_key_can_differ() {
        let st = json!({ "model": "claude-haiku-5-5", "lastUsage": { "input_tokens": 50 }, "modelUsage": { "claude-haiku-5-5[1m]": { "contextWindow": 1000 } } });
        assert_eq!(headless_context(&st)["context_window_size"], json!(1000));
        let mut none = st.clone();
        none["lastUsage"] = Value::Null;
        assert_eq!(headless_context(&none), Value::Null);
        let mut none = st.clone();
        none["modelUsage"] = Value::Null;
        assert_eq!(headless_context(&none), Value::Null);
    }

    #[test]
    fn context_several_models_need_a_prefix_match() {
        let two = json!({ "model": "claude-opus-5-5", "lastUsage": { "input_tokens": 50 }, "modelUsage": { "claude-haiku-5-5": { "contextWindow": 200 }, "claude-opus-5-5[1m]": { "contextWindow": 1000 } } });
        assert_eq!(headless_context(&two)["context_window_size"], json!(1000));
        let mut none = two.clone();
        none["model"] = json!("claude-sonnet-5-5");
        assert_eq!(headless_context(&none), Value::Null);
    }

    #[test]
    fn cache_ttl_and_expiry() {
        let base = json!({ "lastUsageAt": 1000, "lastUsage": { "input_tokens": 5, "cache_read_input_tokens": 10 } });
        assert_eq!(headless_cache(&base), json!({ "ttl": "5m", "expiresAt": 1300, "hitRatio": null, "coldTokens": 15 }));
        let mut hour = base.clone();
        hour["lastUsage"]["cache_creation"] = json!({ "ephemeral_1h_input_tokens": 4 });
        assert_eq!(headless_cache(&hour)["ttl"], json!("1h"));
        let mut kept = base.clone();
        kept["cacheTtl"] = json!("1h");
        assert_eq!(headless_cache(&kept)["expiresAt"], json!(4600)); // a read-only reply keeps the 1 h TTL
        assert_eq!(headless_cache(&hour)["expiresAt"], json!(4600));
        let mut no_cache = base.clone();
        no_cache["lastUsage"] = json!({ "input_tokens": 5 });
        assert_eq!(headless_cache(&no_cache), Value::Null);
        let mut no_at = base.clone();
        no_at["lastUsageAt"] = Value::Null;
        assert_eq!(headless_cache(&no_at), Value::Null);
    }

    #[test]
    fn usage_is_null_before_a_model() {
        assert_eq!(headless_usage(&json!({ "model": null })), Value::Null);
        let u = headless_usage(&json!({ "model": "claude-opus-4-1", "effort": "high", "limits": { "fiveHour": { "used_percentage": 10 }, "extra": [{ "label": "30 days", "used_percentage": 5, "resets_at": 9, "x": 1 }] } }));
        assert_eq!(u["model"], json!("Opus 4.1"));
        assert_eq!(u["effort"], json!("high"));
        assert_eq!(u["fiveHour"], json!({ "used_percentage": 10 }));
        assert_eq!(u["windows"], json!([{ "label": "30 days", "used_percentage": 5, "resets_at": 9 }]));
        assert_eq!(u["context"], Value::Null);
    }

    #[test]
    fn working_row_signature_is_stable() {
        assert_eq!(headless_working(&WorkState::default(), 5000.0, false), (Value::Null, "null".into()));
        let busy = |now: f64| headless_working(&WorkState { busy: true, ..Default::default() }, now, false);
        let w = busy(6500.0);
        assert_eq!(w.0, json!({ "detail": null }));
        assert_eq!(busy(9500.0).1, w.1);
    }

    #[test]
    fn seed_limits_leave_out_a_reset_window() {
        let limits = json!({ "fiveHour": { "used_percentage": 40, "resets_at": 2000 }, "sevenDay": { "used_percentage": 70, "resets_at": 900 } });
        let u = claude_seed_usage(Some("claude-haiku-5-5"), &limits, 1000.0);
        assert_eq!(u["model"], json!("Haiku 5.5"));
        assert_eq!(u["fiveHour"]["used_percentage"], json!(40));
        assert_eq!(u["sevenDay"], Value::Null); // reset since: left out
        assert_eq!(claude_seed_usage(None, &Value::Null, 1000.0), Value::Null);
        let own = json!({ "fiveHour": { "used_percentage": 5, "resets_at": 3000 }, "sevenDay": null });
        assert_eq!(seed_limits(&own, &limits, 1000.0)["fiveHour"]["used_percentage"], json!(5));
    }

    #[test]
    fn model_windows_of_get_usage() {
        let rl = json!({ "model_scoped": [{ "display_name": "Fable", "utilization": 10, "resets_at": "2026-11-21T03:00:00.3+00:00" }] });
        assert_eq!(scoped_windows(&rl), vec![json!({ "label": "Fable (7 days)", "used_percentage": 10, "resets_at": 1795230000 })]);
        assert!(scoped_windows(&Value::Null).is_empty());
    }

    #[test]
    fn working_retry_and_silence() {
        let r = |attempt, max| WorkState { busy: true, retry: Some(Retry { attempt, max, cause: None, until: None }), ..Default::default() };
        assert_eq!(headless_working(&r(2, Some(3)), 5000.0, false).0["detail"], json!("Retry 2/3"));
        assert_eq!(headless_working(&r(1, None), 5000.0, false).0["detail"], json!("Retry 1"));
        assert_eq!(headless_working(&WorkState { busy: true, ..Default::default() }, 5000.0, false).0["detail"], Value::Null);
        assert_eq!(headless_working(&WorkState { busy: false, retry: Some(Retry { attempt: 1, max: None, cause: None, until: None }), ..Default::default() }, 5000.0, false).0, Value::Null);
        let st = WorkState { busy: true, last_at: 1000.0, sent_at: 500.0, ..Default::default() };
        assert!(headless_working(&st, 40_000.0, false).0["detail"].as_str().unwrap().contains("No answer from the service"));
        assert_eq!(headless_working(&st, 40_000.0, true).0["detail"], Value::Null);
    }
}
