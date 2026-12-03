//! Antigravity: the usage card (`agy usage --json`) and the Orchestrator settings (planner and executor).
//! TODO(usage): the old code also kept the five-hour and weekly numbers of the poll for the plan-usage reader
//! (agyPlanPoll.data, planVersion++). Only the card is answered here.

use super::{conf_home, run_out};
use crate::Config;
use serde_json::{Value, json};
use std::path::PathBuf;
use std::time::Duration;

/// Seconds since 1970 of an ISO time ("2026-11-20T03:51:01.227Z", "+01:00" offsets), or none.
fn parse_iso(s: &str) -> Option<i64> {
    let s = s.trim();
    let (date, rest) = s.split_once(['T', ' '])?;
    let mut d = date.split('-').map(|x| x.parse::<i64>().ok());
    let (y, m, day) = (d.next()??, d.next()??, d.next()??);
    let time_end = rest.find(['Z', '+', '-']).unwrap_or(rest.len());
    let (clock, zone) = rest.split_at(time_end);
    let mut t = clock.split(':');
    let h: i64 = t.next()?.parse().ok()?;
    let mi: i64 = t.next()?.parse().ok()?;
    let sec: i64 = t.next().map(|x| x.split('.').next().unwrap_or("0").parse().unwrap_or(0)).unwrap_or(0);
    let off = if zone.is_empty() || zone == "Z" {
        0
    } else {
        let sign = if zone.starts_with('-') { -1 } else { 1 };
        let z = zone[1..].replace(':', "");
        if z.len() < 4 { return None; }
        sign * (z[..2].parse::<i64>().ok()? * 3600 + z[2..4].parse::<i64>().ok()? * 60)
    };
    // days from civil
    let y2 = if m <= 2 { y - 1 } else { y };
    let era = y2.div_euclid(400);
    let yoe = y2 - era * 400;
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + day - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146097 + doe - 719468;
    Some(days * 86400 + h * 3600 + mi * 60 + sec - off)
}

fn fmt_reset(iso: &str) -> String {
    match parse_iso(iso) {
        Some(secs) if secs * 1000 > 86_400_000 => {
            let now = (crate::util::now_ms() / 1000) as i64;
            let diff = ((secs - now) / 60).max(0);
            let (d, h, m) = (diff / 1440, (diff % 1440) / 60, diff % 60);
            format!("Refreshes in {}", if d > 0 { format!("{d}d {h}h") } else if h > 0 { format!("{h}h {m}m") } else { format!("{m}m") })
        }
        _ => "Quota available".into(),
    }
}

/// Parses the stdout of `agy usage --json`: the card shape `{ account, groups: [{ name, limits: [{ label, pct, note }] }] }`.
pub fn usage_json(text: &str) -> Result<Value, String> {
    let raw = text.trim();
    let line = raw.lines().rev().find(|l| l.trim().starts_with('{')).unwrap_or(raw);
    let doc: Value = serde_json::from_str(line).map_err(|_| "Could not read agy usage JSON".to_string())?;
    if let Some(st) = doc.get("status").and_then(Value::as_str).filter(|s| *s != "SUCCESS") {
        let _ = st;
        return Err(doc.get("error").or_else(|| doc.get("response")).and_then(Value::as_str).unwrap_or("agy usage failed").to_string());
    }
    let src = doc.pointer("/command/data/groups").and_then(Value::as_array).filter(|g| !g.is_empty()).ok_or("No usage groups returned")?;
    let groups: Vec<Value> = src
        .iter()
        .map(|g| {
            let name = g.get("name").and_then(Value::as_str).filter(|n| !n.is_empty()).unwrap_or("Models");
            let limits: Vec<Value> = g
                .get("buckets")
                .and_then(Value::as_array)
                .map(|a| a.as_slice())
                .unwrap_or_default()
                .iter()
                .map(|b| {
                    let rem = b.get("remaining_fraction").and_then(Value::as_f64).unwrap_or(1.0).clamp(0.0, 1.0);
                    let win = b.get("window").and_then(Value::as_str).unwrap_or("");
                    let label = match win {
                        "5h" => "5 hours".to_string(),
                        "weekly" => "7 days".to_string(),
                        _ => {
                            let n = b.get("name").and_then(Value::as_str).filter(|n| !n.is_empty()).unwrap_or("Limit");
                            n.strip_suffix("Remaining").or_else(|| n.strip_suffix("remaining")).map(|s| s.trim_end().to_string()).unwrap_or_else(|| n.to_string())
                        }
                    };
                    json!({ "label": label, "pct": (rem * 1000.0).round() / 10.0, "note": fmt_reset(b.get("reset_time").and_then(Value::as_str).unwrap_or("")) })
                })
                .collect();
            json!({ "name": name, "limits": limits })
        })
        .collect();
    Ok(json!({ "account": "", "groups": groups }))
}

/// The usage card: runs `agy usage --json` (1 to 2 s, no tokens). A check that runs already gets the last answer.
pub async fn usage(cfg: &Config, st: &super::State) -> Value {
    {
        let mut p = st.agy.lock().unwrap();
        if p.busy {
            return match &p.raw {
                Some(r) => with_ok(r.clone()),
                None => json!({ "ok": false, "error": "A check is running" }),
            };
        }
        p.busy = true;
    }
    let bin = conf_home(cfg).join(".local/bin/agy");
    let prog = if bin.exists() { bin.display().to_string() } else { "agy".into() };
    let out = match run_out(&prog, &["usage", "--json"], Duration::from_secs(25)).await {
        Some((_, o, _)) => o,
        None => String::new(),
    };
    let res = usage_json(&out);
    let mut p = st.agy.lock().unwrap();
    p.busy = false;
    match res {
        Ok(v) => {
            p.raw = Some(v.clone());
            with_ok(v)
        }
        Err(e) => json!({ "ok": false, "error": e }),
    }
}

fn with_ok(mut v: Value) -> Value {
    v["ok"] = json!(true);
    // the old reply: { ok, account, groups }
    let mut o = serde_json::Map::new();
    o.insert("ok".into(), json!(true));
    o.insert("account".into(), v["account"].clone());
    o.insert("groups".into(), v["groups"].clone());
    Value::Object(o)
}

fn settings_path(cfg: &Config) -> PathBuf {
    conf_home(cfg).join(".gemini/antigravity-cli/settings.json")
}

const PLANNERS: [&str; 3] = ["Gemini 4 Neon", "Gemini 4 Carbon", "Claude Opus 5.5"];
const EXECUTORS: [&str; 3] = ["Gemini 4 Hydrogen", "Gemini 4 Neon", "Claude Sonnet 5.5"];

fn orch_efforts(n: &str) -> &'static [&'static str] {
    match n {
        "Gemini 4 Neon" | "Gemini 4 Hydrogen" => &["Low", "Medium", "High", "XHigh"],
        _ => &["Low", "Medium", "High"],
    }
}

fn expand(names: &[&str]) -> Vec<String> {
    names.iter().flat_map(|n| orch_efforts(n).iter().map(move |e| format!("{n} ({e})"))).collect()
}

/// The planner and executor of Antigravity Orchestrator in ~/.gemini/antigravity-cli/settings.json.
pub fn orchestrator_state(cfg: &Config) -> Value {
    let doc = crate::util::read_json(&settings_path(cfg));
    let orch = doc.get("orchestrator").filter(|o| o.is_object());
    let pick = |k: &str, d: &str| orch.and_then(|o| o.get(k)).and_then(Value::as_str).unwrap_or(d).to_string();
    json!({ "planner": pick("planner", "Gemini 4 Neon (Medium)"), "executor": pick("executor", "Gemini 4 Hydrogen (Medium)"), "planners": expand(&PLANNERS), "executors": expand(&EXECUTORS) })
}

pub fn orchestrator_save(cfg: &Config, planner: Option<&str>, executor: Option<&str>) -> anyhow::Result<Value> {
    let path = settings_path(cfg);
    let mut doc = crate::util::read_json(&path);
    if !doc.is_object() {
        doc = json!({});
    }
    let valid = |s: Option<&str>| s.map(str::trim).filter(|s| (3..=80).contains(&s.chars().count()) && s.chars().all(|c| c.is_alphanumeric() || c == '_' || " .()-".contains(c))).map(str::to_string);
    let mut next = doc.get("orchestrator").filter(|o| o.is_object()).cloned().unwrap_or_else(|| json!({}));
    if let Some(p) = valid(planner) {
        next["planner"] = json!(p);
    }
    if let Some(e) = valid(executor) {
        next["executor"] = json!(e);
    }
    doc["orchestrator"] = next;
    crate::util::write_atomic(&path, (serde_json::to_string_pretty(&doc)? + "\n").as_bytes())?;
    Ok(orchestrator_state(cfg))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn usage_json_reads_the_groups() {
        let t = r#"spinner
{"status":"SUCCESS","command":{"data":{"groups":[{"name":"Gemini Models","buckets":[{"window":"5h","remaining_fraction":0.25,"reset_time":"1970-01-01T00:00:00Z"},{"name":"Daily Remaining","remaining_fraction":1}]}]}}}"#;
        let v = usage_json(t).unwrap();
        assert_eq!(v["groups"][0]["limits"][0], json!({ "label": "5 hours", "pct": 25.0, "note": "Quota available" }));
        assert_eq!(v["groups"][0]["limits"][1]["label"], json!("Daily"));
        assert_eq!(usage_json("nope").unwrap_err(), "Could not read agy usage JSON");
        assert_eq!(usage_json(r#"{"status":"ERR","error":"x"}"#).unwrap_err(), "x");
        assert_eq!(usage_json(r#"{"command":{"data":{"groups":[]}}}"#).unwrap_err(), "No usage groups returned");
    }

    #[test]
    fn iso_times_parse() {
        assert_eq!(parse_iso("1970-01-02T00:00:00Z"), Some(86400));
        assert_eq!(parse_iso("2026-11-20 03:51:01.227+01:00"), parse_iso("2026-11-20T02:51:01Z"));
        assert_eq!(parse_iso("bad"), None);
    }

    #[test]
    fn the_orchestrator_defaults_and_saves() {
        let home = std::env::temp_dir().join(format!("mtty-agy-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        let cfg = Config { status: home.join("s"), ptyhost_sock: home.join("p"), home: home.clone(), conf: home.join("c"), port: 1, dir: home.clone(), token: "t".into() };
        assert_eq!(orchestrator_state(&cfg)["planner"], json!("Gemini 4 Neon (Medium)"));
        let s = orchestrator_save(&cfg, Some("Claude Opus 5.5 (High)"), Some("bad;x")).unwrap();
        assert_eq!(s["planner"], json!("Claude Opus 5.5 (High)"));
        assert_eq!(s["executor"], json!("Gemini 4 Hydrogen (Medium)"));
        assert_eq!(s["planners"].as_array().unwrap().len(), 4 + 3 + 3);
        let _ = std::fs::remove_dir_all(&home);
    }
}
