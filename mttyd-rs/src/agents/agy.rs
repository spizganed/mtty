//! Antigravity: the usage card (`agy usage --json`) and the Orchestrator settings (planner and executor).
//! The poll keeps the five-hour and weekly numbers for the Usage page of the history module.

use crate::util::LockExt;
use super::{conf_home, run_out};
use crate::acp_bridge::agy_usage_json;
use crate::{Config, Hub};
use serde_json::{Value, json};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

/// The Antigravity token file of the agy login: a login exists when it has content.
fn signed_in(cfg: &Config) -> bool {
    std::fs::metadata(conf_home(cfg).join(".gemini/antigravity-cli/antigravity-oauth-token")).is_ok_and(|m| m.len() > 0)
}

/// How long an answer of `agy usage` counts while a chat is busy.
const ACTIVE_POLL_MS: i64 = 60_000;

/// The usage card: runs `agy usage --json` (1 to 2 s, no tokens). A check that runs already gets the last answer. With `force`
/// false, an answer younger than the poll gap is reused. Each answer goes to the Usage page (`history::set_agy_plan`).
pub async fn usage(hub: &Hub, force: bool) -> Value {
    let cfg = &hub.cfg;
    {
        let mut p = hub.agents.agy.lock_ok();
        if p.busy {
            return match &p.raw {
                Some(r) => with_ok(r.clone()),
                None => json!({ "ok": false, "error": "A check is running" }),
            };
        }
        if !force && p.raw.is_some() && (crate::util::now_ms() as i64) < p.next {
            return with_ok(p.raw.clone().unwrap());
        }
        p.busy = true;
    }
    let bin = conf_home(cfg).join(".local/bin/agy");
    let prog = if bin.exists() { bin.display().to_string() } else { "agy".into() };
    let out = match run_out(&prog, &["usage", "--json"], Duration::from_secs(25)).await {
        Some((_, o, _)) => o,
        None => String::new(),
    };
    let parsed = agy_usage_json(&out);
    let now = crate::util::now_ms() as i64;
    let reply = {
        let mut p = hub.agents.agy.lock_ok();
        p.busy = false;
        p.next = now + ACTIVE_POLL_MS;
        if parsed["ok"] == json!(true) {
            p.data = Some(json!({ "fiveHour": parsed["fiveHour"], "sevenDay": parsed["sevenDay"], "windows": parsed["windows"] }));
            p.raw = Some(json!({ "account": parsed["account"], "groups": parsed["groups"] }));
            p.at = now;
            p.fresh = true;
            let _ = crate::util::write_atomic(&cache_file(cfg), json!({ "data": p.data, "raw": p.raw, "at": p.at }).to_string().as_bytes());
            with_ok(p.raw.clone().unwrap())
        } else {
            p.fresh = false;
            json!({ "ok": false, "error": parsed["error"].as_str().unwrap_or("Could not read Antigravity usage") })
        }
    };
    share_plan(hub);
    reply
}

fn cache_file(cfg: &Config) -> PathBuf {
    cfg.conf.join("agy-usage.json")
}

/// Daemon start: loads the last saved answer (shown as stale) and asks `agy usage` once in the background.
pub fn load_cache(hub: &Arc<Hub>) {
    let v = crate::util::read_json(&cache_file(&hub.cfg));
    if v["data"].is_object() && v["raw"].is_object() {
        let mut p = hub.agents.agy.lock_ok();
        p.data = Some(v["data"].clone());
        p.raw = Some(v["raw"].clone());
        p.at = v["at"].as_i64().unwrap_or(0);
    }
    if conf_home(&hub.cfg).join(".local/bin/agy").exists() {
        let h = hub.clone();
        tokio::spawn(async move { refresh(&h, true).await });
    }
    share_plan(hub);
}

/// Hands the poll state to the Usage page (`usage-all`), with the login state of now.
fn share_plan(hub: &Hub) {
    let signed = signed_in(&hub.cfg);
    let p = hub.agents.agy.lock_ok();
    crate::history::set_agy_plan(hub, crate::history::AgyPlan { signed_in: signed, data: p.data.clone(), stale: !p.fresh, at: p.at });
}

/// Asks `agy usage` now when signed in (`usage-all`: an answer younger than the poll gap is reused; `usage-refresh`: `force`).
pub async fn refresh(hub: &Hub, force: bool) {
    if signed_in(&hub.cfg) {
        usage(hub, force).await;
    } else {
        share_plan(hub);
    }
}

/// One step of the Antigravity plan poll (pollPlanAll of server.js). Antigravity has no plan API: `agy usage` is the poll, so it
/// runs on a request (`force`: usage-refresh, usage-all) or while an Antigravity window works (every 60 s), and once when one opens.
pub async fn poll_plan(hub: &Arc<Hub>, force: bool) {
    if !signed_in(&hub.cfg) {
        share_plan(hub);
        return;
    }
    let due = if force {
        true
    } else {
        let rows = hub.sessions().await;
        let ag = |r: &&Value| r["window"] == json!("antigravity");
        let (busy, open) = (rows.iter().filter(ag).any(|r| r["busy"] == json!(true)), rows.iter().any(|r| ag(&r)));
        let p = hub.agents.agy.lock_ok();
        (busy && (crate::util::now_ms() as i64) >= p.next) || (p.at == 0 && open)
    };
    if due {
        usage(hub, force).await;
    } else {
        share_plan(hub);
    }
}

/// The reply of `agy-usage`: `{ ok, account, groups }`.
fn with_ok(v: Value) -> Value {
    json!({ "ok": true, "account": v["account"], "groups": v["groups"] })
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
