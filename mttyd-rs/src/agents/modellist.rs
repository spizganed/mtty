//! The model lists of the agents as the app shows them (`models`, modelList of server.js): one adapter for each kind.
//! A list is `{ list, efforts, ready, info? }`; the handler adds `t` and `harness`.

use crate::util::LockExt;
use super::claude;
use super::commands::{Adapter, CODEX_EFFORTS, OC_EFFORTS, PI_EFFORTS, adapter_of, codex_own_models, omp_sh, pimono_sh};
use super::models::{acp_model_label, parse_pi_model_table};
use super::table::{acp_agent, AcpRow};
use super::{OC_PATH, conf, fetch_json, home, run_out};
use crate::util::{read_json, write_atomic};
use crate::{Config, Hub};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};

/// The pi providers whose keys are kept in the auth.json of the pi agent folder.
pub const PI_PROVIDERS: [(&str, &str); 5] = [("deepseek", "DeepSeek"), ("openrouter", "OpenRouter"), ("anthropic", "Anthropic (API key)"), ("openai", "OpenAI"), ("google", "Google Gemini")];

pub fn pi_provider_name(id: &str) -> Option<&'static str> {
    PI_PROVIDERS.iter().find(|(i, _)| *i == id).map(|(_, n)| *n)
}

const OPENCODE_INFO: &str = "OpenCode installs on the first start. Free models need no account. Connect an account in Settings, OpenCode accounts, to use more models.";
const OC_VARIANTS: [&str; 6] = ["none", "low", "medium", "high", "xhigh", "max"];

fn no_models() -> Value {
    json!({ "list": [], "efforts": [], "ready": true })
}

/// The caches of the lists that cost a process or a download.
#[derive(Default)]
pub struct Caches {
    /// The catalog of OpenCode Go and the free models, kept 1 h and on disk.
    go: Option<(u64, Vec<Value>)>,
    go_loaded: bool,
    or: Option<(Instant, Vec<Value>)>,
    oc_ids: Option<(Instant, Vec<String>)>,
    /// The lists of pi and Oh My Pi with the generation of the keys they were made with.
    memo: HashMap<&'static str, (Instant, u64, Vec<Value>)>,
    gen_: u64,
}

impl Caches {
    /// A new key can add models: the lists of pi are made again.
    pub fn clear_memo(&mut self) {
        self.gen_ += 1;
        self.memo.clear();
    }

    /// A custom OpenCode provider or key changed: drop the cached `opencode models` list.
    pub fn clear_oc_ids(&mut self) {
        self.oc_ids = None;
    }
}

fn go_cache_file(cfg: &Config) -> std::path::PathBuf {
    home(cfg).join(".cache/mtty/go-models.json")
}

/// The OpenCode Go key is read from opencode.env (OpenCode and Codex): `OPENCODE_API_KEY=<key>`.
pub fn go_key(cfg: &Config) -> Option<String> {
    let text = std::fs::read_to_string(conf(cfg).join("opencode.env")).ok()?;
    text.lines().find_map(|l| l.strip_prefix("OPENCODE_API_KEY=")).filter(|k| !k.is_empty() && !k.contains(char::is_whitespace)).map(str::to_string)
}

pub fn go_ready(cfg: &Config) -> bool {
    go_key(cfg).is_some()
}

fn or_settings_path(cfg: &Config) -> std::path::PathBuf {
    claude::config_dir(cfg, "openrouter").join("settings.json")
}

pub fn or_ready(cfg: &Config) -> bool {
    read_json(&or_settings_path(cfg)).pointer("/env/ANTHROPIC_AUTH_TOKEN").is_some_and(|v| v.as_str().is_some_and(|s| !s.is_empty()))
}

pub fn pi_installed(cfg: &Config) -> bool {
    home(cfg).join(".local/bin/omp").exists()
}

pub fn pimono_installed(cfg: &Config) -> bool {
    home(cfg).join(".local/bin/pi").exists()
}

/// Used when models.dev cannot be reached.
fn go_fallback() -> Vec<Value> {
    [("qwen3.8-max", "Qwen3.8 Max"), ("qwen3.8-flash", "Qwen3.8 Flash"), ("minimax-m3", "MiniMax-M3"), ("claude-haiku-5-5", "Claude Haiku 5.5")]
        .iter()
        .map(|(id, n)| json!({ "id": id, "name": super::models::pretty_model(n), "group": "Go plan", "note": "", "usable": true, "route": "anthropic" }))
        .collect()
}

fn is_free(m: &Value) -> bool {
    m.pointer("/cost/input").and_then(Value::as_f64) == Some(0.0) && m.pointer("/cost/output").and_then(Value::as_f64) == Some(0.0)
}

fn price_note(m: &Value) -> String {
    let mut parts = vec![];
    if is_free(m) {
        parts.push("free".to_string());
    } else if let (Some(i), Some(o)) = (m.pointer("/cost/input").and_then(Value::as_f64), m.pointer("/cost/output").and_then(Value::as_f64)) {
        parts.push(format!("${i} in · ${o} out"));
    }
    if let Some(c) = m.pointer("/limit/context").and_then(Value::as_f64).filter(|c| *c > 0.0) {
        parts.push(format!("{}K context", (c / 1000.0).round()));
    }
    parts.join(" · ")
}

/// The live catalog from models.dev, the source OpenCode itself uses. Kept for 1 h.
/// "Go plan": the models of the Go subscription. "Free": models with no price, also from the Zen catalog.
/// `route`: "anthropic" (the model speaks the Anthropic format) or "chat" (OpenAI chat completions, through the proxy).
/// `usable`: Claude Code can use the model. Models on other routes (OpenAI Responses, Google) stay unusable.
/// The context windows of these models go to the usage reader (`chat::seed_windows`): the OpenCode bridge cannot ask OpenCode
/// for the window of a free model (its API lists only connected providers), so the context ring shows from the catalog.
pub async fn go_models(hub: &Arc<Hub>) -> Vec<Value> {
    let list = go_models_list(hub).await;
    crate::chat::seed_windows(hub, list.iter().filter_map(|m| Some((format!("{}/{}", m["provider"].as_str()?, m["id"].as_str()?), m.get("context")?.as_f64()?))));
    list
}

async fn go_models_list(hub: &Arc<Hub>) -> Vec<Value> {
    let cfg = &hub.cfg;
    {
        let mut c = hub.agents.caches.lock_ok();
        if !c.go_loaded {
            c.go_loaded = true;
            let saved = read_json(&go_cache_file(cfg));
            if let Some(list) = saved.get("list").and_then(Value::as_array).filter(|l| !l.is_empty()) {
                c.go = Some((saved.get("at").and_then(Value::as_u64).unwrap_or(0), list.clone()));
            }
        }
        // A list saved before the free models kept their window (no `context` field) is read again.
        if let Some((at, list)) = &c.go {
            if crate::util::now_ms().saturating_sub(*at) < 3_600_000 && list.iter().all(|m| m.get("provider").and_then(Value::as_str) != Some("opencode") || m.get("context").is_some()) {
                return list.clone();
            }
        }
    }
    if let Some(api) = fetch_json("https://models.dev/api.json", 8).await {
        let mut all: Vec<(String, Value)> = Vec::new();
        let go = &api["opencode-go"];
        if let Some(models) = go.get("models").and_then(Value::as_object) {
            for (id, m) in models {
                let npm = m.pointer("/provider/npm").and_then(Value::as_str).or_else(|| go.get("npm").and_then(Value::as_str)).unwrap_or("@ai-sdk/openai-compatible");
                let route = match npm {
                    "@ai-sdk/anthropic" => Some("anthropic"),
                    "@ai-sdk/openai-compatible" => Some("chat"),
                    _ => None,
                };
                let row = json!({
                    "id": id, "name": m.get("name").cloned().unwrap_or(Value::Null), "group": if is_free(m) { "Free" } else { "Go plan" }, "note": price_note(m),
                    "usable": route.is_some(), "route": route, "context": m.pointer("/limit/context").cloned().filter(|c| c.as_f64().is_some_and(|f| f != 0.0)).unwrap_or(Value::Null), "provider": "opencode-go",
                });
                all.retain(|(k, _)| k != id);
                all.push((id.clone(), row));
            }
        }
        if let Some(models) = api.pointer("/opencode/models").and_then(Value::as_object) {
            for (id, m) in models {
                if is_free(m) && !all.iter().any(|(k, _)| k == id) {
                    let row = json!({ "id": id, "name": m.get("name").cloned().unwrap_or(Value::Null), "group": "Free", "note": price_note(m), "usable": false, "provider": "opencode", "context": m.pointer("/limit/context").cloned().filter(|c| c.as_f64().is_some_and(|f| f != 0.0)).unwrap_or(Value::Null) });
                    all.push((id.clone(), row));
                }
            }
        }
        let mut list: Vec<Value> = all.into_iter().map(|(_, v)| v).collect();
        let rank = |m: &Value| if m["group"] == json!("Go plan") { 0 } else { 1 };
        let usable = |m: &Value| m["usable"] == json!(true);
        list.sort_by(|a, b| {
            let g = if a["group"] == b["group"] { 0 } else if a["group"] == json!("Go plan") { -1 } else { 1 };
            let _ = rank;
            g.cmp(&0).then((usable(b) as i32).cmp(&(usable(a) as i32)))
        });
        if !list.is_empty() {
            let at = crate::util::now_ms();
            let _ = write_atomic(&go_cache_file(cfg), json!({ "at": at, "list": list }).to_string().as_bytes());
            hub.agents.caches.lock_ok().go = Some((at, list));
        }
    }
    hub.agents.caches.lock_ok().go.as_ref().map(|(_, l)| l.clone()).unwrap_or_else(go_fallback)
}

const OR_FIRST: [&str; 5] = ["poolside/laguna-s-2.1:free", "cohere/north-mini-code:free", "poolside/laguna-xs-2.1:free", "liquid/lfm-2.5-2.6b:free", "google/gemma-4-31b-it:free"];
const OR_CHEAP: [&str; 1] = ["liquid/lfm-2.5-24b-a2b"];

/// The free OpenRouter models that can call tools (Claude Code needs tool calls), without NVIDIA, plus the cheap Liquid 24B.
/// The coding models come first, then the biggest context. Cached for an hour.
async fn or_models(hub: &Arc<Hub>) -> Vec<Value> {
    {
        let c = hub.agents.caches.lock_ok();
        if let Some((at, list)) = &c.or {
            if at.elapsed() < Duration::from_secs(3600) && !list.is_empty() {
                return list.clone();
            }
        }
    }
    if let Some(api) = fetch_json("https://openrouter.ai/api/v1/models", 15).await {
        let data: Vec<&Value> = api.get("data").and_then(Value::as_array).map(|a| a.iter().collect()).unwrap_or_default();
        let rank = |id: &str| OR_FIRST.iter().position(|x| *x == id).unwrap_or(OR_FIRST.len());
        let ok = |m: &Value| m.get("supported_parameters").and_then(Value::as_array).is_some_and(|p| p.iter().any(|x| x == "tools")) && !m["id"].as_str().unwrap_or("").starts_with("nvidia/");
        let num = |m: &Value, k: &str| m.pointer(&format!("/pricing/{k}")).and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|s| s.parse().ok())));
        let free = |m: &Value| num(m, "prompt") == Some(0.0) && num(m, "completion") == Some(0.0);
        let ctx = |m: &Value| m.get("context_length").and_then(Value::as_f64).filter(|c| *c > 0.0).map(|c| format!("{}K context", (c / 1000.0).round())).unwrap_or_default();
        let ctxn = |m: &Value| m.get("context_length").and_then(Value::as_f64).unwrap_or(0.0);
        let strip_free = |n: &str| {
            let t = n.trim_end();
            t.strip_suffix("(free)").or_else(|| t.strip_suffix("(Free)")).map(|s| s.trim_end().to_string()).unwrap_or_else(|| n.to_string())
        };
        let mut frees: Vec<&Value> = data.iter().copied().filter(|m| ok(m) && free(m)).collect();
        frees.sort_by(|a, b| rank(a["id"].as_str().unwrap_or("")).cmp(&rank(b["id"].as_str().unwrap_or(""))).then(ctxn(b).partial_cmp(&ctxn(a)).unwrap_or(std::cmp::Ordering::Equal)));
        let mut list: Vec<Value> = frees.into_iter().take(30).map(|m| json!({ "id": m["id"], "name": strip_free(m["name"].as_str().unwrap_or("")), "group": "Free", "note": ctx(m), "usable": true })).collect();
        for m in data.iter().filter(|m| ok(m) && !free(m) && OR_CHEAP.contains(&m["id"].as_str().unwrap_or(""))) {
            let per = num(m, "prompt").unwrap_or(0.0) * 1e6;
            list.push(json!({ "id": m["id"], "name": format!("{} (paid)", strip_free(m["name"].as_str().unwrap_or(""))), "group": "Cheap", "note": format!("${per:.2} per million tokens in · {}", ctx(m)), "usable": true }));
        }
        hub.agents.caches.lock_ok().or = Some((Instant::now(), list));
    }
    hub.agents.caches.lock_ok().or.as_ref().map(|(_, l)| l.clone()).unwrap_or_default()
}

/// The models OpenCode can use with the accounts that are connected: `opencode models`, one "provider/model" id on each
/// line. It is slow (seconds), so the answer is kept for 2 minutes; a finished sign-in clears it.
async fn oc_model_ids(hub: &Arc<Hub>) -> Option<Vec<String>> {
    {
        let c = hub.agents.caches.lock_ok();
        if let Some((at, ids)) = &c.oc_ids {
            if at.elapsed() < Duration::from_secs(120) {
                return Some(ids.clone());
            }
        }
    }
    if let Some(out) = run_out("sh", &["-c", &format!("{OC_PATH}; opencode models 2>/dev/null")], Duration::from_secs(45)).await {
        let ids: Vec<String> = out.1.lines().map(str::trim).filter(|l| l.contains('/') && !l.starts_with('/') && !l.contains(char::is_whitespace) && l.split('/').next().is_some_and(|p| !p.is_empty() && p.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '.' || c == '-'))).map(str::to_string).collect();
        if !ids.is_empty() {
            hub.agents.caches.lock_ok().oc_ids = Some((Instant::now(), ids));
        }
    }
    hub.agents.caches.lock_ok().oc_ids.as_ref().map(|(_, i)| i.clone())
}

fn oc_group(p: &str) -> String {
    match p {
        "opencode-go" => "Go plan".into(),
        "opencode" => "OpenCode Zen".into(),
        o => o.into(),
    }
}

async fn opencode_model_list(hub: &Arc<Hub>) -> Value {
    if let Some(ids) = oc_model_ids(hub).await {
        // Names and notes come from the public model list when it knows the model.
        let known: HashMap<String, Value> = go_models(hub).await.into_iter().filter(|m| m.get("provider").is_some()).map(|m| (format!("{}/{}", m["provider"].as_str().unwrap_or(""), m["id"].as_str().unwrap_or("")), m)).collect();
        let mut list: Vec<Value> = ids
            .iter()
            .map(|id| {
                let m = known.get(id);
                let (provider, rest) = id.split_once('/').unwrap_or((id, ""));
                let free = m.is_some_and(|m| m["group"] == json!("Free"));
                json!({
                    "id": id, "name": m.and_then(|m| m["name"].as_str()).filter(|n| !n.is_empty()).unwrap_or(rest),
                    "group": if free { "Free".to_string() } else { oc_group(provider) }, "note": m.and_then(|m| m["note"].as_str()).unwrap_or(""), "usable": true, "provider": provider,
                })
            })
            .collect();
        list.sort_by(|a, b| {
            let (ga, gb) = (a["group"].as_str().unwrap_or(""), b["group"].as_str().unwrap_or(""));
            if ga == gb { std::cmp::Ordering::Equal } else if ga == "Free" { std::cmp::Ordering::Less } else if gb == "Free" { std::cmp::Ordering::Greater } else { ga.to_lowercase().cmp(&gb.to_lowercase()) }
        });
        let mut efforts = vec!["default"];
        efforts.extend(OC_VARIANTS);
        return json!({ "list": list, "efforts": efforts, "ready": true, "info": "The models of the accounts you connected, and the free models. Connect more in Settings, OpenCode accounts." });
    }
    let list: Vec<Value> = go_models(hub)
        .await
        .into_iter()
        .filter(|m| m.get("provider").is_some())
        .map(|mut m| {
            m["id"] = json!(format!("{}/{}", m["provider"].as_str().unwrap_or(""), m["id"].as_str().unwrap_or("")));
            m["usable"] = json!(true);
            m
        })
        .collect();
    json!({ "list": list, "efforts": OC_EFFORTS, "ready": go_ready(&hub.cfg), "info": OPENCODE_INFO })
}

/// The models of the bridge: the list that it saved at its last start (ACP `models`), as the app shows them.
fn bridge_models(cfg: &Config, row: &AcpRow, info: &str) -> Value {
    let list: Vec<Value> = read_json(&super::commands::acp_models_file(cfg, row)).as_array().cloned().unwrap_or_default();
    if list.is_empty() {
        return no_models();
    }
    // The bridge writes the thinking levels of each model (ACP thought_level); an empty array means a fixed effort.
    let rows: Vec<Value> = list
        .iter()
        .map(|m| {
            let name = m.get("name").and_then(Value::as_str).filter(|s| !s.is_empty()).or_else(|| m.get("id").and_then(Value::as_str)).unwrap_or("");
            let mut o = acp_model_label(name, row.name).as_object().cloned().unwrap_or_default();
            let mut r = serde_json::Map::new();
            r.insert("id".into(), m.get("id").cloned().unwrap_or(Value::Null));
            r.append(&mut o);
            r.insert("usable".into(), json!(true));
            if let Some(e) = m.get("efforts").filter(|e| e.is_array()) {
                r.insert("efforts".into(), e.clone());
            }
            Value::Object(r)
        })
        .collect();
    let efforts = list.iter().find(|m| m.get("efforts").and_then(Value::as_array).is_some_and(|e| !e.is_empty())).and_then(|m| m.get("efforts").cloned()).unwrap_or(json!([]));
    json!({ "list": rows, "efforts": efforts, "ready": true, "info": info })
}

/// The info line of an ACP agent in the model sheet.
fn acp_info(kind: &str) -> &'static str {
    match kind {
        "opencode" => "The models of the accounts you connected, and the free models. Connect more in Settings, OpenCode accounts.",
        "codex" => "Codex models need your Codex sign-in.",
        "hermes" => "The models of your last Hermes chat. Hermes sets its provider in `hermes model`.",
        "antigravity" => "The models of your last Antigravity chat. Orchestrator uses the Planner and Executor in Settings.",
        "deepseek" => "The models of your last DeepSeek chat. Set providers in ~/.dsh/cordis.patch.yml.",
        "cursor" => "The models of your last Cursor chat. Cursor needs a Cursor sign-in: Settings, Agents, Cursor, Sign In.",
        "grok" => "The models of your last Grok chat. Grok needs a sign-in: Settings, Agents, Grok, Sign In.",
        _ => "",
    }
}

/// A model list of pi or Oh My Pi takes some seconds (a process each). One run serves all the requests that come while it
/// runs, and a full list stays for 10 min. An empty list is not kept: the next request tries again.
async fn memo_models(hub: &Arc<Hub>, name: &'static str, mono: bool) -> Vec<Value> {
    let _g = hub.agents.memo_lock.lock().await;
    {
        let c = hub.agents.caches.lock_ok();
        if let Some((at, gen_, list)) = c.memo.get(name) {
            if *gen_ == c.gen_ && at.elapsed() < Duration::from_secs(600) {
                return list.clone();
            }
        }
    }
    let gen_ = hub.agents.caches.lock_ok().gen_;
    let list = if mono { pimono_models_now(&hub.cfg).await } else { pi_models_now(&hub.cfg).await };
    let mut c = hub.agents.caches.lock_ok();
    if !list.is_empty() {
        c.memo.insert(name, (Instant::now(), gen_, list.clone()));
    } else {
        c.memo.remove(name);
    }
    list
}

/// The models of the providers that have a key, from `omp models --json`. A model id is "provider/model".
async fn pi_models_now(cfg: &Config) -> Vec<Value> {
    let sh = omp_sh(cfg).display().to_string();
    let Some((_, out, _)) = run_out("sh", &[&sh, "models", "--json"], Duration::from_secs(60)).await else { return vec![] };
    let models = serde_json::from_str::<Value>(&out).ok().and_then(|d| d.get("models").cloned()).and_then(|m| m.as_array().cloned()).unwrap_or_default();
    models
        .iter()
        .filter(|m| m.get("kind").and_then(Value::as_str) == Some("chat"))
        .map(|m| {
            let provider = m.get("provider").and_then(Value::as_str).unwrap_or("");
            let id = m.get("id").and_then(Value::as_str).unwrap_or("");
            json!({
                "id": m.get("selector").and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string).unwrap_or_else(|| format!("{provider}/{id}")),
                "name": m.get("name").and_then(Value::as_str).filter(|s| !s.is_empty()).unwrap_or(id),
                "group": pi_provider_name(provider).unwrap_or(provider),
                "note": m.get("contextWindow").and_then(Value::as_f64).filter(|c| *c > 0.0).map(|c| format!("{}K context", (c / 1000.0).round())).unwrap_or_default(),
            })
        })
        .collect()
}

/// The models of pi: `pi --list-models` prints a table (provider, model, context, ...).
async fn pimono_models_now(cfg: &Config) -> Vec<Value> {
    let sh = pimono_sh(cfg).display().to_string();
    let Some((_, out, _)) = run_out("sh", &[&sh, "--offline", "--list-models"], Duration::from_secs(60)).await else { return vec![] };
    parse_pi_model_table(&out)
        .into_iter()
        .map(|m| json!({ "id": format!("{}/{}", m.provider, m.model), "name": m.model, "group": pi_provider_name(&m.provider).unwrap_or(&m.provider), "note": if m.context.is_empty() { String::new() } else { format!("{} context", m.context) } }))
        .collect()
}

/// The model list of a harness (modelList): the answer of its adapter.
pub async fn model_list(hub: &Arc<Hub>, harness: &str) -> Value {
    let cfg = &hub.cfg;
    match adapter_of(cfg, harness) {
        Adapter::Claude => json!({ "list": claude::models(cfg, harness), "efforts": claude::EFFORTS, "ready": claude::signed_in(cfg, harness) }),
        Adapter::OpenRouter => {
            let ready = or_ready(cfg);
            json!({ "list": if ready { or_models(hub).await } else { vec![] }, "efforts": claude::EFFORTS, "ready": ready, "info": "Free OpenRouter models that can call tools. Set the OpenRouter key in Settings." })
        }
        Adapter::Pi => {
            let list = if pi_installed(cfg) { memo_models(hub, "pi", false).await } else { vec![] };
            json!({ "ready": !list.is_empty(), "list": list, "efforts": PI_EFFORTS, "info": "Set a key for a provider in Settings, section Pi providers." })
        }
        Adapter::PiMono => {
            let list = if pimono_installed(cfg) { memo_models(hub, "pimono", true).await } else { vec![] };
            json!({ "ready": !list.is_empty(), "list": list, "efforts": PI_EFFORTS, "info": "pi uses the keys of Settings, section Pi providers." })
        }
        Adapter::Acp(kind) => {
            let row = acp_agent(kind).unwrap();
            match row.models {
                "codex" => json!({ "list": codex_own_models(cfg), "efforts": CODEX_EFFORTS, "ready": true, "info": acp_info(kind) }),
                "opencode" => opencode_model_list(hub).await,
                _ => bridge_models(cfg, row, acp_info(kind)),
            }
        }
        Adapter::Shell | Adapter::Custom | Adapter::CustomPi => no_models(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_go_key_is_read_from_opencode_env() {
        let home = std::env::temp_dir().join(format!("mtty-ml-{}", std::process::id()));
        let conf = home.join(".config/mtty");
        std::fs::create_dir_all(&conf).unwrap();
        let cfg = Config { status: home.join("s"), ptyhost_sock: conf.join("p"), home: home.clone(), conf: conf.clone(), port: 1, dir: home.clone(), token: "t".into() };
        assert!(!go_ready(&cfg));
        std::fs::write(conf.join("opencode.env"), "OPENCODE_API_KEY=abc123def456\n").unwrap();
        assert_eq!(go_key(&cfg).as_deref(), Some("abc123def456"));
        assert!(go_ready(&cfg));
        let _ = std::fs::remove_dir_all(home);
    }

    #[test]
    fn a_price_note_names_the_cost_and_the_context() {
        assert_eq!(price_note(&json!({ "cost": { "input": 0, "output": 0 }, "limit": { "context": 200000 } })), "free · 200K context");
        assert_eq!(price_note(&json!({ "cost": { "input": 1.5, "output": 6 }, "limit": { "context": 1000 } })), "$1.5 in · $6 out · 1K context");
        assert_eq!(price_note(&json!({})), "");
    }

    #[test]
    fn the_fallback_go_models_are_usable_names() {
        let l = go_fallback();
        assert_eq!(l.len(), 4);
        assert_eq!(l[3]["name"], json!("Haiku 5.5"));
    }
}
