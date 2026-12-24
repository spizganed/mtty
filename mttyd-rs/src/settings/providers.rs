//! The user's own OpenAI-compatible providers (`providers`, `provider-save`, `-remove`, `-models`, `-test`).
//! `~/.config/mtty/providers.json` lists them (no keys). A save writes the provider into the config of OpenCode, pi and
//! Oh My Pi. The key lives in `opencode.env` (mode 0600), which the start scripts of those agents load: the configs only name
//! the variable. No answer, log or error holds a key or a text of the server.

use crate::Config;
use crate::agents::keys;
use crate::util::{LockExt, read_object, read_user_file, write_user_file};
use anyhow::{Result, anyhow, bail};
use serde_json::{Map, Value, json};
use std::net::{Ipv4Addr, Ipv6Addr};
use std::path::{Path, PathBuf};
use std::time::Duration;

const LIST_TIMEOUT: Duration = Duration::from_secs(15);
const TEST_TIMEOUT: Duration = Duration::from_secs(30);
/// One save or remove at a time: each is a read and a write of several files.
static LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());
/// Ids that OpenCode or pi already use for a provider of their own: an entry of the user must not replace one.
const RESERVED: [&str; 14] = ["anthropic", "openai", "google", "openrouter", "deepseek", "opencode", "opencode-go", "github-copilot", "groq", "mistral", "xai", "cerebras", "zai", "amazon-bedrock"];

const BAD_URL: &str = "Enter the base URL, for example https://api.example.com/v1.";
const NOT_HTTPS: &str = "Use https. Plain http works only for this phone and for addresses of your own network.";
const KEY_AGAIN: &str = "Paste the key again: the address changed, and a saved key only goes to its own address.";

/// The base URL with no slash at the end. https, or http to this device or a private network.
pub fn base_url(raw: &str) -> Result<String> {
    let mut url = raw.trim().trim_end_matches('/');
    url = url.strip_suffix("/chat/completions").or_else(|| url.strip_suffix("/models")).unwrap_or(url);
    if url.len() > 300 || url.chars().any(|c| !c.is_ascii_graphic() || matches!(c, '\\' | '?' | '#' | '{' | '}')) {
        bail!(BAD_URL);
    }
    let (https, rest) = match (url.strip_prefix("https://"), url.strip_prefix("http://")) {
        (Some(r), _) => (true, r),
        (_, Some(r)) => (false, r),
        _ => bail!(BAD_URL),
    };
    let authority = rest.split('/').next().unwrap_or("");
    // A name before "@" would hide the real host.
    if authority.contains('@') {
        bail!(BAD_URL);
    }
    let (host, port) = match authority.strip_prefix('[') {
        Some(v6) => {
            let (h, after) = v6.split_once(']').ok_or_else(|| anyhow!(BAD_URL))?;
            if !after.is_empty() && !after.starts_with(':') {
                bail!(BAD_URL);
            }
            (h, after.strip_prefix(':'))
        }
        None => authority.split_once(':').map_or((authority, None), |(h, p)| (h, Some(p))),
    };
    if host.is_empty() || port.is_some_and(|p| p.parse::<u16>().is_err()) {
        bail!(BAD_URL);
    }
    if !https && !is_private(host) {
        bail!(NOT_HTTPS);
    }
    Ok(url.to_string())
}

fn is_private(host: &str) -> bool {
    if let Ok(ip) = host.parse::<Ipv4Addr>() {
        return ip.is_loopback() || ip.is_private() || ip.is_link_local();
    }
    if let Ok(ip) = host.parse::<Ipv6Addr>() {
        return ip.is_loopback() || ip.is_unique_local() || ip.is_unicast_link_local();
    }
    let h = host.to_ascii_lowercase();
    h == "localhost" || h.ends_with(".localhost") || h.ends_with(".local")
}

fn check_key(key: &str) -> Result<()> {
    if key.len() > 300 || !key.bytes().all(|b| (0x21..=0x7e).contains(&b) && b != b'\'') {
        bail!("That does not look like a key");
    }
    Ok(())
}

fn model_ok(id: &str) -> bool {
    (1..=80).contains(&id.len()) && id.chars().all(|c| c.is_ascii_alphanumeric() || "_./:-".contains(c))
}

// ---- Files ----

fn registry_file(cfg: &Config) -> PathBuf {
    cfg.conf.join("providers.json")
}

fn opencode_file(cfg: &Config) -> PathBuf {
    cfg.home.join(".config/opencode/opencode.json")
}

/// The variable in opencode.env that holds the key of a provider.
fn env_name(id: &str) -> String {
    format!("MTTY_KEY_{}", id.to_ascii_uppercase().replace('-', "_"))
}

fn opencode_object(cfg: &Config) -> Result<Map<String, Value>> {
    read_object(&opencode_file(cfg)).map_err(|_| anyhow!("OpenCode's settings file (~/.config/opencode/opencode.json) has comments or a mistake, so mtty did not change it. Fix the file or add the provider there."))
}

fn write_json(path: &Path, o: Map<String, Value>) -> Result<()> {
    write_user_file(path, (serde_json::to_string_pretty(&o)? + "\n").as_bytes())
}

/// Sets `providers.<id>` or the like in `o` (None removes it). An empty parent goes too.
fn set_entry(o: &mut Map<String, Value>, parent: &str, id: &str, v: Option<Value>) -> Result<()> {
    let p = o.entry(parent).or_insert_with(|| json!({}));
    if p.is_null() {
        *p = json!({});
    }
    let p = p.as_object_mut().ok_or_else(|| anyhow!("\"{parent}\" is not an object"))?;
    match v {
        Some(v) => {
            p.insert(id.to_string(), v);
        }
        None => {
            p.shift_remove(id);
        }
    }
    Ok(())
}

/// The YAML of a models.yml with no provider in it, as Oh My Pi writes it from an empty models.json.
fn empty_models(text: &str) -> bool {
    text.lines().map(str::trim).filter(|l| !l.is_empty() && !l.starts_with('#')).all(|l| l == "providers: {}" || l == "providers:" || l == "{}" || l.starts_with("$schema:"))
}

/// The custom providers of Oh My Pi: models.yml (JSON is valid YAML). With no models.yml yet it starts from models.json,
/// which omp reads only until a models.yml is there. None: a real YAML file, which mtty does not rewrite.
fn omp_object(cfg: &Config) -> Option<(PathBuf, Map<String, Value>)> {
    let dir = keys::omp_dir(cfg);
    let yml = dir.join("models.yml");
    let o = match read_user_file(&yml).ok()? {
        Some(b) => {
            let text = String::from_utf8(b).ok()?;
            match serde_json::from_str::<Value>(&text) {
                Ok(Value::Object(o)) => o,
                _ if empty_models(&text) => Map::new(),
                _ => return None,
            }
        }
        None if dir.join("models.yaml").exists() => return None,
        None => read_object(&dir.join("models.json")).ok()?,
    };
    Some((yml, o))
}

/// The entry of pi (`omp` false) or Oh My Pi. pi reads `$NAME` as a variable, omp reads the bare name.
fn pi_entry(id: &str, url: &str, models: &[String], key: bool, omp: bool) -> Value {
    let api_key = match (key, omp) {
        (false, _) => "none".to_string(),
        (true, true) => env_name(id),
        (true, false) => format!("${}", env_name(id)),
    };
    json!({ "baseUrl": url, "api": "openai-completions", "apiKey": api_key, "models": models.iter().map(|m| json!({ "id": m })).collect::<Vec<_>>() })
}

/// Writes (Some) or removes (None) the provider in pi and Oh My Pi. Returns the agents whose file took it.
fn write_pi(cfg: &Config, id: &str, entry: Option<(&str, &[String], bool)>) -> Vec<&'static str> {
    let mut done = Vec::new();
    let pi_file = keys::pi_dir(cfg).join("models.json");
    for (agent, target) in [("pimono", read_object(&pi_file).ok().map(|o| (pi_file.clone(), o))), ("pi", omp_object(cfg))] {
        let Some((file, mut o)) = target else { continue };
        let v = entry.map(|(url, models, key)| pi_entry(id, url, models, key, agent == "pi"));
        if set_entry(&mut o, "providers", id, v).and_then(|()| write_json(&file, o)).is_ok() {
            done.push(agent);
        }
    }
    done
}

// ---- The list ----

fn view(cfg: &Config, id: &str, v: &Value) -> Value {
    let key = keys::env_key(cfg, &env_name(id));
    let last4 = key.as_deref().filter(|k| k.len() >= 8).map(|k| k[k.len() - 4..].to_string());
    json!({ "id": id, "name": v["name"], "baseUrl": v["baseUrl"], "models": v["models"], "agents": v["agents"], "keySet": key.is_some(), "last4": last4 })
}

pub fn list(cfg: &Config) -> Result<Value> {
    let reg = read_object(&registry_file(cfg)).map_err(|_| anyhow!("The list of your providers (~/.config/mtty/providers.json) does not read."))?;
    Ok(json!({ "list": reg.iter().map(|(id, v)| view(cfg, id, v)).collect::<Vec<_>>() }))
}

/// The key for a request to `url`: the pasted one, else the saved one of `id`, but only for its own address.
fn key_for(cfg: &Config, m: &Value, url: &str) -> Result<Option<String>> {
    let pasted = crate::util::s(m, "key").trim();
    if !pasted.is_empty() {
        check_key(pasted)?;
        return Ok(Some(pasted.to_string()));
    }
    let id = crate::util::s(m, "id");
    let reg = read_object(&registry_file(cfg))?;
    let Some(old) = reg.get(id) else { return Ok(None) };
    let Some(key) = keys::env_key(cfg, &env_name(id)) else { return Ok(None) };
    if old["baseUrl"].as_str() != Some(url) {
        bail!(KEY_AGAIN);
    }
    Ok(Some(key))
}

fn new_id(name: &str, taken: impl Fn(&str) -> bool) -> String {
    let mut slug = String::new();
    for c in name.chars().map(|c| c.to_ascii_lowercase()) {
        if c.is_ascii_alphanumeric() {
            slug.push(c);
        } else if !slug.is_empty() && !slug.ends_with('-') {
            slug.push('-');
        }
    }
    slug.truncate(32);
    let slug = slug.trim_end_matches('-');
    let slug = if slug.is_empty() { "provider" } else { slug };
    if !taken(slug) && !RESERVED.contains(&slug) {
        return slug.to_string();
    }
    (2..).map(|n| format!("{slug}-{n}")).find(|s| !taken(s)).unwrap_or_default()
}

/// Adds or changes a provider. `key` absent or empty keeps the saved one.
pub fn save(cfg: &Config, m: &Value) -> Result<String> {
    let _g = LOCK.lock_ok();
    let name: String = crate::util::s(m, "name").trim().chars().take(40).collect();
    if name.is_empty() || name.chars().any(char::is_control) {
        bail!("Enter a name.");
    }
    let url = base_url(crate::util::s(m, "baseUrl"))?;
    let mut models: Vec<String> = Vec::new();
    for x in m.get("models").and_then(Value::as_array).into_iter().flatten() {
        let x = x.as_str().unwrap_or("").trim();
        if !model_ok(x) {
            bail!("A model id has letters, digits and . _ - / : only, 80 at most.");
        }
        if !models.iter().any(|y| y == x) {
            models.push(x.to_string());
        }
    }
    if models.is_empty() || models.len() > 200 {
        bail!("Pick 1 to 200 models.");
    }

    // Every file that must take the change is read first: a broken one stops the save before anything changes.
    let mut reg = read_object(&registry_file(cfg)).map_err(|_| anyhow!("The list of your providers (~/.config/mtty/providers.json) does not read."))?;
    let mut oc = opencode_object(cfg)?;
    let given = crate::util::s(m, "id");
    let id = if given.is_empty() {
        let used = oc.get("provider").and_then(Value::as_object);
        new_id(&name, |s| reg.contains_key(s) || used.is_some_and(|p| p.contains_key(s)))
    } else {
        if !reg.contains_key(given) {
            bail!("This provider is gone.");
        }
        given.to_string()
    };
    let key = key_for(cfg, m, &url)?;

    let old = oc.get("provider").and_then(|p| p.get(&id)).cloned().unwrap_or_else(|| json!({}));
    let mut entry = old.as_object().cloned().unwrap_or_default();
    entry.insert("npm".into(), json!("@ai-sdk/openai-compatible"));
    entry.insert("name".into(), json!(name));
    let mut options = entry.get("options").and_then(Value::as_object).cloned().unwrap_or_default();
    options.insert("baseURL".into(), json!(url));
    match &key {
        Some(_) => options.insert("apiKey".into(), json!(format!("{{env:{}}}", env_name(&id)))),
        None => options.shift_remove("apiKey"),
    };
    entry.insert("options".into(), Value::Object(options));
    // A model that stays keeps what the user added to it.
    let was = old.get("models");
    let list: Map<String, Value> = models.iter().map(|x| (x.clone(), was.and_then(|w| w.get(x)).cloned().unwrap_or_else(|| json!({ "name": x })))).collect();
    entry.insert("models".into(), Value::Object(list));
    set_entry(&mut oc, "provider", &id, Some(Value::Object(entry)))?;

    keys::set_env_key(cfg, &env_name(&id), key.as_deref())?;
    write_json(&opencode_file(cfg), oc)?;
    let mut agents = vec!["opencode"];
    agents.extend(write_pi(cfg, &id, Some((&url, &models, key.is_some()))));
    reg.insert(id.clone(), json!({ "name": name, "baseUrl": url, "models": models, "agents": agents }));
    write_json(&registry_file(cfg), reg)?;
    Ok(id)
}

pub fn remove(cfg: &Config, id: &str) -> Result<()> {
    let _g = LOCK.lock_ok();
    let mut reg = read_object(&registry_file(cfg))?;
    if !reg.contains_key(id) {
        return Ok(());
    }
    let mut oc = opencode_object(cfg)?;
    if oc.get("provider").and_then(|p| p.get(id)).is_some() {
        set_entry(&mut oc, "provider", id, None)?;
        write_json(&opencode_file(cfg), oc)?;
    }
    write_pi(cfg, id, None);
    keys::set_env_key(cfg, &env_name(id), None)?;
    reg.shift_remove(id);
    write_json(&registry_file(cfg), reg)
}

// ---- Requests to the provider ----

/// One request. No redirect: the key goes to the base URL only. The error is a plain sentence with nothing of the server.
fn call(url: &str, key: Option<&str>, body: Option<Value>, timeout: Duration) -> Result<(u16, String)> {
    let mut c = ureq::Agent::config_builder().timeout_global(Some(timeout)).http_status_as_error(false).max_redirects(0).max_redirects_will_error(false);
    // A proxy would see the key of a plain http request to the own network.
    if url.starts_with("http://") {
        c = c.proxy(None);
    }
    let agent: ureq::Agent = c.build().into();
    let auth = key.map(|k| format!("Bearer {k}"));
    let sent = match body {
        Some(b) => {
            let mut r = agent.post(url);
            if let Some(a) = &auth {
                r = r.header("Authorization", a);
            }
            r.send_json(b)
        }
        None => {
            let mut r = agent.get(url);
            if let Some(a) = &auth {
                r = r.header("Authorization", a);
            }
            r.call()
        }
    };
    let late = || anyhow!("No answer in {} s. Check that the server runs.", timeout.as_secs().max(1));
    let mut r = sent.map_err(|e| match e {
        ureq::Error::Timeout(_) => late(),
        ureq::Error::BadUri(_) => anyhow!(BAD_URL),
        _ => anyhow!("No server answers at this address. Check the base URL and your network."),
    })?;
    let status = r.status().as_u16();
    let text = r.body_mut().read_to_string().map_err(|e| match e {
        ureq::Error::Timeout(_) => late(),
        _ => anyhow!("The answer of the server broke off."),
    })?;
    Ok((status, text))
}

fn refusal(status: u16) -> String {
    match status {
        401 | 403 => "The server refused the key. Check the key and paste it again.".into(),
        404 => "Nothing is at this address. Check the base URL: it often ends with /v1.".into(),
        300..=399 => "The server sends to another address. Enter that address as the base URL.".into(),
        402 | 429 => "The server says: no credit left, or too many requests. Check your plan.".into(),
        500.. => format!("The server has an error (code {status}). Try again later."),
        _ => format!("The server refused the request (code {status})."),
    }
}

const NOT_API: &str = "The server answers, but not like an OpenAI-compatible API. Check the base URL.";

pub fn fetch_models(url: &str, key: Option<&str>, timeout: Duration) -> Result<Vec<String>> {
    let (status, text) = call(&format!("{url}/models"), key, None, timeout)?;
    if status != 200 {
        bail!(refusal(status));
    }
    let v: Value = serde_json::from_str(&text).map_err(|_| anyhow!(NOT_API))?;
    let rows = v.get("data").or_else(|| v.get("models")).unwrap_or(&v).as_array().ok_or_else(|| anyhow!(NOT_API))?;
    let mut ids: Vec<String> = rows.iter().filter_map(|m| m.get("id").or_else(|| m.get("name")).and_then(Value::as_str)).filter(|i| model_ok(i)).map(str::to_string).collect();
    ids.sort();
    ids.dedup();
    ids.truncate(1000);
    if ids.is_empty() {
        bail!("The server lists no model. Type the model id by hand.");
    }
    Ok(ids)
}

/// One tiny chat request.
pub fn test(url: &str, key: Option<&str>, model: &str, timeout: Duration) -> Result<()> {
    let body = json!({ "model": model, "messages": [{ "role": "user", "content": "Hi" }], "max_tokens": 1 });
    let (status, text) = call(&format!("{url}/chat/completions"), key, Some(body), timeout)?;
    let low = text.to_lowercase();
    match status {
        200 if serde_json::from_str::<Value>(&text).is_ok_and(|v| v.get("choices").is_some()) => Ok(()),
        200 => bail!(NOT_API),
        // The key and the model passed: only the tiny length limit of this test did not.
        400 if low.contains("max_tokens") || low.contains("max_completion_tokens") || low.contains("max_output_tokens") => Ok(()),
        400 | 404 | 422 if low.contains("model") => bail!("The server has no model with this name."),
        _ => bail!(refusal(status)),
    }
}

/// Answers one `provider*` message. It blocks (files and the network).
pub fn request(cfg: &Config, t: &str, m: &Value) -> Value {
    let url_key = || -> Result<(String, Option<String>)> {
        let url = base_url(crate::util::s(m, "baseUrl"))?;
        let key = key_for(cfg, m, &url)?;
        Ok((url, key))
    };
    match t {
        "provider-models" => match url_key().and_then(|(u, k)| fetch_models(&u, k.as_deref(), LIST_TIMEOUT)) {
            Ok(models) => json!({ "t": t, "models": models }),
            Err(e) => json!({ "t": t, "error": e.to_string() }),
        },
        "provider-test" => match url_key().and_then(|(u, k)| test(&u, k.as_deref(), crate::util::s(m, "model"), TEST_TIMEOUT)) {
            Ok(()) => json!({ "t": t, "ok": true, "text": "It works. The server answered." }),
            Err(e) => json!({ "t": t, "ok": false, "text": e.to_string() }),
        },
        _ => {
            let done = match t {
                "provider-save" => save(cfg, m).map(Some),
                "provider-remove" => remove(cfg, crate::util::s(m, "id")).map(|()| None),
                _ => Ok(None),
            };
            let mut r = list(cfg).unwrap_or_else(|e| json!({ "list": [], "error": e.to_string() }));
            r["t"] = json!("providers");
            r["op"] = json!(t);
            match done {
                Ok(Some(id)) => r["saved"] = json!(id),
                Ok(None) => {}
                Err(e) => r["error"] = json!(e.to_string()),
            }
            r
        }
    }
}

#[cfg(test)]
mod tests;
