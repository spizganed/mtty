//! Live plan usage of a Claude Code account, from the OAuth usage API. Port of planusage.js. Pure parts and one fetch function.
//! The user allowed mttyd to read the access token of each account for this one purpose (2026-11-17). The token stays inside
//! `fetch_plan_usage`: it is never logged, stored or sent anywhere else, and the login file is never written or refreshed.

use super::timeutil::parse_ts;
use serde_json::{Value, json};
use std::path::Path;

/// The poll interval while an app is connected (ms).
pub const POLL_MS: i64 = 30_000;
/// After a 429 or a 401.
pub const SLOW_MS: i64 = 60_000;
/// The longest wait after 429s in a row.
pub const MAX_MS: i64 = 300_000;

fn window_of(w: &Value) -> Option<Value> {
    let u = w["utilization"].as_f64()?;
    let at = w["resets_at"].as_str().and_then(parse_ts).map(|ms| ms.div_euclid(1000)).filter(|s| *s != 0);
    Some(json!({ "used_percentage": super::usage::num(u), "resets_at": at }))
}

/// The answer of the API as the status line shape: `{ fiveHour, sevenDay, windows }`. None when it has neither window.
pub fn parse_plan_usage(j: &Value) -> Option<Value> {
    let (five, seven) = (window_of(&j["five_hour"]), window_of(&j["seven_day"]));
    if five.is_none() && seven.is_none() {
        return None;
    }
    let mut windows: Vec<Value> = [("seven_day_opus", "Opus"), ("seven_day_sonnet", "Sonnet")].iter().filter_map(|(k, name)| {
        let mut w = window_of(&j[*k])?;
        w["label"] = json!(format!("{name} (7 days)"));
        Some(w)
    }).collect();
    // The weekly limit of one model (Fable) comes only as a row of `limits`.
    for l in j["limits"].as_array().into_iter().flatten().filter(|l| l["kind"] == "weekly_scoped") {
        let Some(name) = l["scope"]["model"]["display_name"].as_str() else { continue };
        let label = json!(format!("{name} (7 days)"));
        if windows.iter().any(|w| w["label"] == label) {
            continue;
        }
        if let Some(mut w) = window_of(&json!({ "utilization": l["percent"], "resets_at": l["resets_at"] })) {
            w["label"] = label;
            windows.push(w);
        }
    }
    Some(json!({ "fiveHour": five, "sevenDay": seven, "windows": windows }))
}

/// The state of the poll of one account.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct PollState {
    pub data: Option<Value>,
    pub at: i64,
    pub stale: bool,
    pub fails: u32,
    pub slow: bool,
    pub next: i64,
}

/// The next state of one account's poll after an answer. `status`: the HTTP status, 0 for no answer or no token. `now` is in ms.
/// A 429 or a 401 waits 60 s; each 429 in a row doubles the wait, up to 5 min. After a 429 the account polls every 60 s, not
/// 30 s: the endpoint limits its callers (measured 2026-11-17: 30 s polls plus extra calls got 429, 75 s apart got 200).
pub fn poll_step(state: Option<&PollState>, status: u16, data: Option<Value>, now: i64) -> PollState {
    let slow = state.is_some_and(|s| s.slow);
    if status == 200 && data.is_some() {
        return PollState { data, at: now, stale: false, fails: 0, slow, next: now + if slow { SLOW_MS } else { POLL_MS } };
    }
    let fails = if status == 429 { state.map_or(0, |s| s.fails) + 1 } else { 0 };
    // 401: the token is old; Claude Code refreshes it on its next run. The old data stays but is stale.
    PollState {
        data: state.and_then(|s| s.data.clone()),
        at: state.map_or(0, |s| s.at),
        stale: status == 401 || state.is_some_and(|s| s.stale),
        fails,
        slow: status == 429 || slow,
        next: now + if status == 429 { (SLOW_MS * 2i64.pow((fails - 1).min(4))).min(MAX_MS) } else if status == 401 || slow { SLOW_MS } else { POLL_MS },
    }
}

/// The time (ms) of the plan numbers in a Claude Code status line, or 0 when unknown. The numbers come from the last
/// request, and the prompt cache expires one TTL after it. The file time is no sample time: Claude Code writes the file again
/// with the same old numbers.
pub fn status_sample_at(status: &Value) -> i64 {
    let c = &status["prompt_cache"];
    let ttl = match c["ttl"].as_str() { Some("5m") => 300, Some("1h") => 3600, _ => return 0 };
    c["expires_at"].as_f64().map_or(0, |e| (e as i64 - ttl) * 1000)
}

/// The poll data of an account as the pick functions read it.
pub struct PollView<'a> {
    pub data: Option<&'a Value>,
    pub at: i64,
    pub stale: bool,
}

/// The limits to show: the status line numbers `base` (`{ fiveHour, sevenDay }`, seen at `base_at` ms) or the poll. The
/// newest wins. Stale poll data (a 401) never wins: the status line numbers show.
pub fn pick_limits(base: &Value, base_at: i64, poll: Option<&PollView>) -> Value {
    let Some(p) = poll else { return base.clone() };
    let Some(d) = p.data.filter(|_| !p.stale && p.at >= base_at) else { return base.clone() };
    let or = |k: &str| if d[k].is_object() { d[k].clone() } else if base[k].is_object() { base[k].clone() } else { Value::Null };
    json!({ "fiveHour": or("fiveHour"), "sevenDay": or("sevenDay") })
}

/// `usage` with the newest limits (see `pick_limits`). The model windows of the poll join the ones that it has, also when the
/// status line is newer: it never has them.
pub fn overlay_usage(usage: &Value, base_at: i64, poll: Option<&PollView>) -> Value {
    if usage.is_null() {
        return Value::Null;
    }
    let base = json!({ "fiveHour": usage["fiveHour"], "sevenDay": usage["sevenDay"] });
    let l = pick_limits(&base, base_at, poll);
    let have = usage["windows"].as_array().cloned().unwrap_or_default();
    let extra: Vec<Value> = poll.filter(|p| !p.stale).and_then(|p| p.data).and_then(|d| d["windows"].as_array()).map(Vec::as_slice).unwrap_or(&[]).iter().filter(|w| !have.iter().any(|o| o["label"] == w["label"])).cloned().collect();
    let mut out = usage.clone();
    out["fiveHour"] = l["fiveHour"].clone();
    out["sevenDay"] = l["sevenDay"].clone();
    if !extra.is_empty() {
        out["windows"] = json!([have, extra].concat());
    }
    out
}


/// The request to the usage API. The headers are the ones Claude Code sends.
pub fn call_usage_api(token: &str) -> (u16, Option<Value>) {
    let agent: ureq::Agent = ureq::Agent::config_builder().timeout_global(Some(std::time::Duration::from_secs(15))).http_status_as_error(false).build().into();
    let r = agent.get("https://api.anthropic.com/api/oauth/usage").header("Authorization", &format!("Bearer {token}")).header("anthropic-beta", "oauth-2025-04-20").call();
    match r {
        Ok(mut resp) => {
            let status = resp.status().as_u16();
            let body = if status == 200 { resp.body_mut().read_json::<Value>().ok() } else { None };
            (status, body)
        }
        Err(_) => (0, None),
    }
}

/// One request for the config folder `dir`: `(status, data)`. Status 0: no login or no network.
pub fn fetch_plan_usage(dir: &Path, fetch: &dyn Fn(&str) -> (u16, Option<Value>)) -> (u16, Option<Value>) {
    let token = std::fs::read(dir.join(".credentials.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()).and_then(|j| j["claudeAiOauth"]["accessToken"].as_str().map(str::to_string)).filter(|t| !t.is_empty());
    let Some(token) = token else { return (0, None) };
    let (status, body) = fetch(&token);
    (status, if status == 200 { body.and_then(|b| parse_plan_usage(&b)) } else { None })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn api() -> Value {
        json!({ "five_hour": { "utilization": 76, "resets_at": "2026-11-17T14:29:59.899272+00:00" }, "seven_day": { "utilization": 77.5, "resets_at": "2026-11-21T02:59:59+00:00" },
            "seven_day_opus": null, "seven_day_sonnet": { "utilization": 12, "resets_at": "2026-11-21T02:59:59+00:00" } })
    }

    #[test]
    fn parse_windows_in_the_status_line_shape() {
        let p = parse_plan_usage(&api()).unwrap();
        assert_eq!(p["fiveHour"]["used_percentage"], json!(76));
        assert_eq!(p["fiveHour"]["resets_at"], json!(parse_ts("2026-11-17T14:29:59.899272+00:00").unwrap() / 1000));
        assert_eq!(p["sevenDay"]["used_percentage"], json!(77.5));
        assert_eq!(p["windows"].as_array().unwrap().iter().map(|w| w["label"].clone()).collect::<Vec<_>>(), vec![json!("Sonnet (7 days)")]);
    }

    #[test]
    fn a_model_limit_comes_from_the_limits_list() {
        let mut j = api();
        let row = |kind: &str, scope: Value| json!({ "kind": kind, "percent": 10, "resets_at": "2026-11-21T02:59:59+00:00", "scope": scope });
        j["limits"] = json!([row("weekly_all", Value::Null), row("weekly_scoped", json!({ "model": { "display_name": "Fable" } })), row("weekly_scoped", json!({ "model": { "display_name": "Sonnet" } })), row("weekly_scoped", Value::Null)]);
        let w = parse_plan_usage(&j).unwrap()["windows"].clone();
        assert_eq!(w.as_array().unwrap().iter().map(|w| (w["label"].clone(), w["used_percentage"].clone())).collect::<Vec<_>>(), vec![(json!("Sonnet (7 days)"), json!(12)), (json!("Fable (7 days)"), json!(10))]);
    }

    #[test]
    fn parse_no_window_gives_none() {
        assert!(parse_plan_usage(&json!({ "five_hour": null, "seven_day": null })).is_none());
        assert!(parse_plan_usage(&Value::Null).is_none());
        assert_eq!(parse_plan_usage(&json!({ "five_hour": { "utilization": 0, "resets_at": null } })).unwrap()["fiveHour"]["used_percentage"], json!(0));
    }

    #[test]
    fn poll_step_200_429_401() {
        let d = parse_plan_usage(&api());
        let a = poll_step(None, 200, d.clone(), 1000);
        assert_eq!((a.stale, a.at, a.next), (false, 1000, 1000 + POLL_MS));
        let b = poll_step(Some(&a), 429, None, 5000);
        assert_eq!((b.stale, b.data == d, b.next), (false, true, 5000 + SLOW_MS));
        let c = poll_step(Some(&a), 401, None, 5000);
        assert_eq!((c.stale, c.data == d, c.next), (true, true, 5000 + SLOW_MS));
        assert_eq!(poll_step(Some(&b), 429, None, 9000).next, 9000 + 2 * SLOW_MS); // 429 in a row: the wait doubles
        let mut x = b.clone();
        for _ in 0..6 {
            x = poll_step(Some(&x), 429, None, 0);
        }
        assert_eq!(x.next, MAX_MS);
        assert_eq!(poll_step(Some(&b), 0, None, 9000).fails, 0);
        assert_eq!(poll_step(Some(&b), 200, d.clone(), 9000).next, 9000 + SLOW_MS); // after a 429 the interval stays 60 s
        assert!(poll_step(Some(&c), 0, None, 9000).stale); // no network does not clear a stale mark
        assert!(!poll_step(Some(&c), 200, d, 9000).stale);
    }

    #[test]
    fn pick_limits_newest_wins_stale_loses() {
        let base = json!({ "fiveHour": { "used_percentage": 10 }, "sevenDay": null });
        let data = parse_plan_usage(&api());
        let poll = PollView { data: data.as_ref(), at: 2000, stale: false };
        assert_eq!(pick_limits(&base, 1000, Some(&poll))["fiveHour"]["used_percentage"], json!(76));
        assert_eq!(pick_limits(&base, 3000, Some(&poll)), base);
        assert_eq!(pick_limits(&base, 1000, Some(&PollView { stale: true, ..PollView { data: data.as_ref(), at: 2000, stale: false } })), base);
        assert_eq!(pick_limits(&base, 1000, None), base);
        let half = json!({ "fiveHour": { "used_percentage": 5 }, "sevenDay": null, "windows": [] });
        let hp = PollView { data: Some(&half), at: 2000, stale: false };
        assert_eq!(pick_limits(&json!({ "fiveHour": null, "sevenDay": { "used_percentage": 9 } }), 1000, Some(&hp)), json!({ "fiveHour": { "used_percentage": 5 }, "sevenDay": { "used_percentage": 9 } }));
    }

    #[test]
    fn status_sample_at_is_the_time_of_the_last_request() {
        assert_eq!(status_sample_at(&json!({ "prompt_cache": { "ttl": "1h", "expires_at": 5000 } })), 1400 * 1000);
        assert_eq!(status_sample_at(&json!({ "prompt_cache": { "ttl": "5m", "expires_at": 5000 } })), 4700 * 1000);
        assert_eq!(status_sample_at(&json!({ "prompt_cache": { "ttl": "2h", "expires_at": 5000 } })), 0);
        assert_eq!(status_sample_at(&json!({ "rate_limits": {} })), 0);
        assert_eq!(status_sample_at(&Value::Null), 0);
        // An old status line written again after a poll keeps its old time, so the poll still wins.
        let data = parse_plan_usage(&api());
        let poll = PollView { data: data.as_ref(), at: 5000 * 1000, stale: false };
        let old = json!({ "fiveHour": { "used_percentage": 75 }, "sevenDay": null });
        let at = status_sample_at(&json!({ "prompt_cache": { "ttl": "1h", "expires_at": 7000 } }));
        assert_eq!(pick_limits(&old, at, Some(&poll))["fiveHour"]["used_percentage"], json!(76));
    }

    #[test]
    fn overlay_usage_limits_and_windows() {
        let data = parse_plan_usage(&api());
        let poll = PollView { data: data.as_ref(), at: 2000, stale: false };
        let u = json!({ "model": "Haiku", "fiveHour": null, "sevenDay": null, "windows": [{ "label": "Fable (7 days)" }] });
        let o = overlay_usage(&u, 1000, Some(&poll));
        assert_eq!(o["fiveHour"]["used_percentage"], json!(76));
        assert_eq!(o["windows"].as_array().unwrap().iter().map(|w| w["label"].clone()).collect::<Vec<_>>(), vec![json!("Fable (7 days)"), json!("Sonnet (7 days)")]);
        let newer = overlay_usage(&u, 3000, Some(&poll));
        assert_eq!((&newer["fiveHour"], &newer["windows"]), (&Value::Null, &o["windows"]));
        assert_eq!(overlay_usage(&Value::Null, 0, Some(&poll)), Value::Null);
        assert_eq!(overlay_usage(&o, 1000, Some(&poll)), o);
    }

    #[test]
    fn fetch_sends_the_token_and_handles_each_status() {
        let dir = std::env::temp_dir().join(format!("hist-pu-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        assert_eq!(fetch_plan_usage(&dir, &|_| (200, None)), (0, None)); // no login file
        std::fs::write(dir.join(".credentials.json"), json!({ "claudeAiOauth": { "accessToken": "tok" } }).to_string()).unwrap();
        let seen = std::cell::RefCell::new(String::new());
        let (status, data) = fetch_plan_usage(&dir, &|t| { *seen.borrow_mut() = t.to_string(); (200, Some(api())) });
        assert_eq!(status, 200);
        assert!(data.is_some());
        assert_eq!(*seen.borrow(), "tok");
        assert_eq!(fetch_plan_usage(&dir, &|_| (401, None)), (401, None));
        assert_eq!(fetch_plan_usage(&dir, &|_| (0, None)), (0, None));
        std::fs::remove_dir_all(&dir).ok();
    }
}
