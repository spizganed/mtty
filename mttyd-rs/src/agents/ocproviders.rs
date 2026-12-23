//! Custom BYOK providers for OpenCode: reads and writes `~/.config/opencode/opencode.json` (provider definitions
//! and models) and `~/.local/share/opencode/auth.json` (API keys, mode 0600).
//!
//! Security invariants:
//! - mttyd never sends an API key back to the Android app; list responses expose only `hasKey: bool`.
//! - Leaving `apiKey` null or empty on save preserves the existing key. Any legacy plaintext `options.apiKey`
//!   found in `opencode.json` is migrated into `auth.json` (mode 0600) so SmallBackup never includes secrets.
//! - Live connection tests pass auth headers to `curl` over stdin (`-K -`) rather than argv so keys never appear
//!   in `/proc/<pid>/cmdline`.

use crate::util::{write_atomic, write_atomic_private};
use anyhow::{Result, anyhow, bail};
use serde_json::{Map, Value, json};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::time::{Duration, Instant};
use tokio::io::AsyncWriteExt;
use tokio::process::Command;

const ALLOWED_NPMS: [&str; 2] = ["@ai-sdk/openai-compatible", "@ai-sdk/anthropic"];
const DEFAULT_NPM: &str = "@ai-sdk/openai-compatible";
const MAX_DISCOVERED_MODELS: usize = 200;

fn config_path(home: &Path) -> PathBuf {
    home.join(".config").join("opencode").join("opencode.json")
}

fn auth_path(home: &Path) -> PathBuf {
    home.join(".local").join("share").join("opencode").join("auth.json")
}

fn plain(v: Option<&Value>) -> Map<String, Value> {
    v.and_then(Value::as_object).cloned().unwrap_or_default()
}

/// Reads a JSON object file. Missing file returns an empty map; malformed JSON returns an error so we never
/// overwrite a user's broken config file.
fn read_object(path: &Path) -> Result<Map<String, Value>> {
    if !path.exists() {
        return Ok(Map::new());
    }
    let raw = std::fs::read(path)?;
    if raw.iter().all(|b| b.is_ascii_whitespace()) {
        return Ok(Map::new());
    }
    let v: Value = serde_json::from_slice(&raw).map_err(|e| anyhow!("Invalid JSON in {}: {e}", path.display()))?;
    match v {
        Value::Object(m) => Ok(m),
        _ => bail!("Expected a JSON object in {}", path.display()),
    }
}

fn to_pretty_json(m: &Map<String, Value>) -> Result<Vec<u8>> {
    let mut s = serde_json::to_string_pretty(&Value::Object(m.clone()))?;
    s.push('\n');
    Ok(s.into_bytes())
}

fn valid_id(id: &str) -> bool {
    let bytes = id.as_bytes();
    (1..=64).contains(&bytes.len())
        && bytes[0].is_ascii_alphanumeric()
        && bytes.iter().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'.' | b'_' | b'-'))
}

fn valid_url(url: &str) -> bool {
    let ok_scheme = url.starts_with("https://") || url.starts_with("http://");
    let host_part = url.strip_prefix("https://").or_else(|| url.strip_prefix("http://")).unwrap_or("");
    ok_scheme
        && !host_part.is_empty()
        && !host_part.starts_with('/')
        && url.len() <= 512
        && url.bytes().all(|b| (0x21..=0x7e).contains(&b))
}

fn valid_key(key: &str) -> bool {
    (6..=512).contains(&key.len()) && key.bytes().all(|b| (0x21..=0x7e).contains(&b))
}

fn valid_model_id(id: &str) -> bool {
    (1..=160).contains(&id.len()) && id.bytes().all(|b| (0x21..=0x7e).contains(&b))
}

fn stored_auth_key(auth: &Map<String, Value>, id: &str) -> Option<String> {
    auth.get(id)
        .and_then(|v| v.get("key"))
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn legacy_config_key(entry: &Map<String, Value>) -> Option<String> {
    entry
        .get("options")
        .and_then(|o| o.get("apiKey"))
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn view_provider(id: &str, entry: &Map<String, Value>, auth: &Map<String, Value>) -> Value {
    let name = entry.get("name").and_then(Value::as_str).filter(|s| !s.is_empty()).unwrap_or(id);
    let npm = entry.get("npm").and_then(Value::as_str).filter(|s| !s.is_empty()).unwrap_or(DEFAULT_NPM);
    let base_url = entry.get("options").and_then(|o| o.get("baseURL")).and_then(Value::as_str).unwrap_or("");
    let has_key = stored_auth_key(auth, id).is_some() || legacy_config_key(entry).is_some();
    let models: Vec<Value> = plain(entry.get("models"))
        .into_iter()
        .map(|(mid, mv)| {
            let mname = mv.get("name").and_then(Value::as_str).filter(|s| !s.is_empty()).unwrap_or(&mid).to_string();
            json!({ "id": mid, "name": mname })
        })
        .collect();
    json!({
        "id": id,
        "name": name,
        "npm": npm,
        "baseUrl": base_url,
        "hasKey": has_key,
        "models": models,
    })
}

/// Lists custom providers defined in `~/.config/opencode/opencode.json`.
pub fn list_providers(home: &Path) -> Value {
    let res = (|| -> Result<Vec<Value>> {
        let cfg = read_object(&config_path(home))?;
        let auth = read_object(&auth_path(home)).unwrap_or_default();
        let providers = plain(cfg.get("provider"));
        let list = providers
            .iter()
            .filter_map(|(id, v)| v.as_object().map(|e| view_provider(id, e, &auth)))
            .collect();
        Ok(list)
    })();
    match res {
        Ok(providers) => json!({ "providers": providers }),
        Err(e) => json!({ "providers": [], "error": e.to_string() }),
    }
}

/// Adds or updates a custom provider in `opencode.json` and stores its API key in `auth.json` (mode 0600).
pub fn save_provider(home: &Path, m: &Value) -> Value {
    let res = (|| -> Result<String> {
        let id = m.get("id").and_then(Value::as_str).unwrap_or("").trim().to_ascii_lowercase();
        let old_id = m.get("oldId").and_then(Value::as_str).map(|s| s.trim().to_ascii_lowercase()).filter(|s| !s.is_empty());
        if !valid_id(&id) {
            bail!("Provider ID must start with a letter or digit and use only lowercase letters, digits, '.', '_' or '-'.");
        }
        let name = m.get("name").and_then(Value::as_str).map(str::trim).filter(|s| !s.is_empty()).unwrap_or(&id);
        let npm = m.get("npm").and_then(Value::as_str).map(str::trim).filter(|s| !s.is_empty()).unwrap_or(DEFAULT_NPM);
        if !ALLOWED_NPMS.contains(&npm) {
            bail!("Unsupported API format: {npm}");
        }
        let base_url = m.get("baseUrl").and_then(Value::as_str).unwrap_or("").trim().trim_end_matches('/');
        if !valid_url(base_url) {
            bail!("Base URL must start with http:// or https:// and contain no spaces.");
        }
        let new_key = m.get("apiKey").and_then(Value::as_str).map(str::trim).filter(|s| !s.is_empty());
        if let Some(k) = new_key {
            if !valid_key(k) {
                bail!("API key must be 6 to 512 printable ASCII characters with no spaces.");
            }
        }

        let mut cfg = read_object(&config_path(home))?;
        let mut auth = read_object(&auth_path(home))?;
        let mut providers = plain(cfg.get("provider"));

        let lookup_id = old_id.as_deref().unwrap_or(&id);
        if old_id.as_deref().is_some_and(|old| old != id) && providers.contains_key(&id) {
            bail!("A provider with ID '{id}' already exists.");
        }

        let mut entry = providers.get(lookup_id).and_then(Value::as_object).cloned().unwrap_or_default();
        let legacy_key = legacy_config_key(&entry);

        // Preserve any extra options (e.g. headers, timeout) while removing legacy plaintext apiKey.
        let mut options = plain(entry.get("options"));
        options.insert("baseURL".into(), json!(base_url));
        options.shift_remove("apiKey");

        // Build models map, preserving any extra per-model fields (e.g. limit, cost) for kept models.
        let old_models = plain(entry.get("models"));
        let mut next_models = Map::new();
        if let Some(arr) = m.get("models").and_then(Value::as_array) {
            for item in arr {
                let mid = item.get("id").and_then(Value::as_str).unwrap_or("").trim();
                if mid.is_empty() {
                    continue;
                }
                if !valid_model_id(mid) {
                    bail!("Invalid model ID: {mid}");
                }
                let mname = item.get("name").and_then(Value::as_str).map(str::trim).filter(|s| !s.is_empty()).unwrap_or(mid);
                let mut mobj = old_models.get(mid).and_then(Value::as_object).cloned().unwrap_or_default();
                mobj.insert("name".into(), json!(mname));
                next_models.insert(mid.to_string(), Value::Object(mobj));
            }
        }

        entry.insert("npm".into(), json!(npm));
        entry.insert("name".into(), json!(name));
        entry.insert("options".into(), Value::Object(options));
        entry.insert("models".into(), Value::Object(next_models));

        if let Some(old) = old_id.as_deref().filter(|o| *o != id) {
            providers.shift_remove(old);
        }
        providers.insert(id.clone(), Value::Object(entry));

        if !cfg.contains_key("$schema") {
            cfg.insert("$schema".into(), json!("https://opencode.ai/config.json"));
        }
        cfg.insert("provider".into(), Value::Object(providers));

        // Update auth.json (mode 0600): rename existing entry if needed, write new key or migrate legacy key.
        let mut auth_dirty = false;
        let existing_auth_entry = old_id.as_deref().filter(|o| *o != id).and_then(|old| {
            auth_dirty = auth.contains_key(old);
            auth.shift_remove(old)
        });
        if let Some(k) = new_key {
            auth.insert(id.clone(), json!({ "type": "api", "key": k }));
            auth_dirty = true;
        } else if let Some(prev) = existing_auth_entry {
            auth.insert(id.clone(), prev);
            auth_dirty = true;
        } else if stored_auth_key(&auth, &id).is_none() {
            if let Some(lk) = legacy_key {
                auth.insert(id.clone(), json!({ "type": "api", "key": lk }));
                auth_dirty = true;
            }
        }

        // Write auth.json first so a crash never leaves opencode.json referencing a missing key.
        if auth_dirty {
            write_atomic_private(&auth_path(home), &to_pretty_json(&auth)?)?;
        }
        write_atomic(&config_path(home), &to_pretty_json(&cfg)?)?;
        Ok(id)
    })();

    let mut reply = list_providers(home);
    match res {
        Ok(saved) => {
            reply["saved"] = json!(saved);
        }
        Err(e) => {
            reply["error"] = json!(e.to_string());
        }
    }
    reply
}

/// Removes a custom provider from `opencode.json` and deletes its key from `auth.json`.
pub fn remove_provider(home: &Path, m: &Value) -> Value {
    let res = (|| -> Result<()> {
        let id = m.get("id").and_then(Value::as_str).unwrap_or("").trim().to_ascii_lowercase();
        if !valid_id(&id) {
            bail!("Invalid provider ID.");
        }
        let mut cfg = read_object(&config_path(home))?;
        let mut providers = plain(cfg.get("provider"));
        if providers.shift_remove(&id).is_some() {
            if providers.is_empty() {
                cfg.shift_remove("provider");
            } else {
                cfg.insert("provider".into(), Value::Object(providers));
            }
            write_atomic(&config_path(home), &to_pretty_json(&cfg)?)?;
        }
        let ap = auth_path(home);
        if ap.exists() {
            let mut auth = read_object(&ap)?;
            if auth.shift_remove(&id).is_some() {
                write_atomic_private(&ap, &to_pretty_json(&auth)?)?;
            }
        }
        Ok(())
    })();

    let mut reply = list_providers(home);
    if let Err(e) = res {
        reply["error"] = json!(e.to_string());
    }
    reply
}

fn curl_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '"' => out.push_str("\\\""),
            '\r' | '\n' => {}
            c => out.push(c),
        }
    }
    out
}

/// Parses model IDs from OpenAI-compatible (`{ "data": [{ "id": "..." }] }`), Anthropic, or raw array responses.
pub fn parse_models_response(body: &str) -> Vec<String> {
    let Ok(v) = serde_json::from_str::<Value>(body) else {
        return Vec::new();
    };
    let arr = v
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| v.get("models").and_then(Value::as_array))
        .or_else(|| v.as_array());
    let Some(items) = arr else {
        return Vec::new();
    };
    let mut ids: Vec<String> = items
        .iter()
        .filter_map(|x| {
            x.get("id")
                .and_then(Value::as_str)
                .or_else(|| x.as_str())
                .map(str::trim)
                .filter(|s| valid_model_id(s))
                .map(str::to_string)
        })
        .collect();
    ids.sort_unstable();
    ids.dedup();
    ids.truncate(MAX_DISCOVERED_MODELS);
    ids
}

/// Tests connectivity against `<baseUrl>/models` and discovers available models.
/// Passes auth headers via `curl -K -` stdin so keys never appear in process arguments.
pub async fn test_provider(home: &Path, m: &Value) -> Value {
    let id = m.get("id").and_then(Value::as_str).unwrap_or("").trim().to_ascii_lowercase();
    let base_url = m.get("baseUrl").and_then(Value::as_str).unwrap_or("").trim().trim_end_matches('/');
    let npm = m.get("npm").and_then(Value::as_str).map(str::trim).filter(|s| !s.is_empty()).unwrap_or(DEFAULT_NPM);
    if !valid_url(base_url) {
        return json!({ "id": id, "ok": false, "latencyMs": 0, "models": [], "error": "Base URL must start with http:// or https://." });
    }
    let key: Option<String> = m
        .get("apiKey")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| {
            if id.is_empty() {
                return None;
            }
            let auth = read_object(&auth_path(home)).ok()?;
            if let Some(k) = stored_auth_key(&auth, &id) {
                return Some(k);
            }
            let cfg = read_object(&config_path(home)).ok()?;
            let entry = cfg.get("provider")?.get(&id)?.as_object()?;
            legacy_config_key(entry)
        });

    let models_url = if base_url.ends_with("/models") { base_url.to_string() } else { format!("{base_url}/models") };
    let mut curl_cfg = String::from("header = \"Accept: application/json\"\n");
    if let Some(k) = &key {
        let esc = curl_escape(k);
        if npm == "@ai-sdk/anthropic" {
            curl_cfg.push_str(&format!("header = \"x-api-key: {esc}\"\n"));
            curl_cfg.push_str("header = \"anthropic-version: 2023-06-01\"\n");
        } else {
            curl_cfg.push_str(&format!("header = \"Authorization: Bearer {esc}\"\n"));
        }
    }

    let started = Instant::now();
    let mut child = match Command::new("curl")
        .args(["-sS", "--max-time", "12", "-w", "\n%{http_code}", "-K", "-", &models_url])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(true)
        .spawn()
    {
        Ok(c) => c,
        Err(e) => return json!({ "id": id, "ok": false, "latencyMs": 0, "models": [], "error": format!("Could not run curl: {e}") }),
    };

    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(curl_cfg.as_bytes()).await;
    }

    let out = match tokio::time::timeout(Duration::from_secs(14), child.wait_with_output()).await {
        Ok(Ok(o)) => o,
        Ok(Err(e)) => return json!({ "id": id, "ok": false, "latencyMs": started.elapsed().as_millis() as u64, "models": [], "error": e.to_string() }),
        Err(_) => return json!({ "id": id, "ok": false, "latencyMs": started.elapsed().as_millis() as u64, "models": [], "error": "Connection timed out." }),
    };

    let latency_ms = started.elapsed().as_millis() as u64;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return json!({
            "id": id, "ok": false, "latencyMs": latency_ms, "models": [],
            "error": if err.is_empty() { "Could not reach provider endpoint.".to_string() } else { err }
        });
    }

    let stdout = String::from_utf8_lossy(&out.stdout);
    let (body, code_str) = stdout.rsplit_once('\n').unwrap_or(("", stdout.trim()));
    let status: u16 = code_str.trim().parse().unwrap_or(0);
    if !(200..300).contains(&status) {
        let msg = match status {
            401 | 403 => format!("Authentication failed (HTTP {status}). Check your API key."),
            404 => format!("Endpoint returned HTTP 404 for /models. Check the Base URL or add models manually."),
            _ => format!("Provider returned HTTP {status}."),
        };
        return json!({ "id": id, "ok": false, "latencyMs": latency_ms, "models": [], "error": msg });
    }

    let models = parse_models_response(body);
    json!({
        "id": id,
        "ok": true,
        "latencyMs": latency_ms,
        "models": models,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    fn tmp_home(name: &str) -> PathBuf {
        let p = std::env::temp_dir().join(format!("mtty-ocp-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&p);
        std::fs::create_dir_all(&p).unwrap();
        p
    }

    #[test]
    fn save_list_edit_rename_and_remove_preserves_other_keys_and_hides_secrets() {
        let h = tmp_home("full");
        // Seed unrelated opencode.json and auth.json keys.
        std::fs::create_dir_all(h.join(".config/opencode")).unwrap();
        std::fs::write(h.join(".config/opencode/opencode.json"), r#"{"theme":"dark","model":"tokenharbor/deepseek-v4.1-flash:free"}"#).unwrap();
        std::fs::create_dir_all(h.join(".local/share/opencode")).unwrap();
        std::fs::write(h.join(".local/share/opencode/auth.json"), r#"{"openai":{"type":"oauth","access":"tok"}}"#).unwrap();

        let r = save_provider(&h, &json!({
            "id": "tokenharbor",
            "name": "Token Harbor",
            "npm": "@ai-sdk/openai-compatible",
            "baseUrl": "https://api.tokenharbor.ai/v1/",
            "apiKey": "sk-secret-token-123456",
            "models": [{ "id": "deepseek-v4.1-flash:free", "name": "DeepSeek V4.1 Flash" }]
        }));
        assert!(r.get("error").is_none(), "unexpected error: {r}");
        assert_eq!(r["saved"], "tokenharbor");

        // Secret must never appear in list output.
        let serialized = r.to_string();
        assert!(!serialized.contains("sk-secret-token-123456"));
        assert_eq!(r["providers"][0]["hasKey"], true);
        assert_eq!(r["providers"][0]["baseUrl"], "https://api.tokenharbor.ai/v1");
        assert_eq!(r["providers"][0]["models"][0]["id"], "deepseek-v4.1-flash:free");

        // auth.json must be mode 0600 and preserve unrelated keys.
        let mode = std::fs::metadata(auth_path(&h)).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);
        let auth = read_object(&auth_path(&h)).unwrap();
        assert_eq!(auth["openai"]["access"], "tok");
        assert_eq!(auth["tokenharbor"]["key"], "sk-secret-token-123456");

        // opencode.json must preserve unrelated keys and not contain plaintext apiKey.
        let cfg = read_object(&config_path(&h)).unwrap();
        assert_eq!(cfg["theme"], "dark");
        assert!(cfg["provider"]["tokenharbor"]["options"].get("apiKey").is_none());

        // Edit without passing apiKey keeps existing key; rename moves both files.
        let r2 = save_provider(&h, &json!({
            "id": "th",
            "oldId": "tokenharbor",
            "name": "Token Harbor EU",
            "npm": "@ai-sdk/openai-compatible",
            "baseUrl": "https://api.tokenharbor.ai/v1",
            "apiKey": null,
            "models": [{ "id": "deepseek-v4.1-flash:free", "name": "DeepSeek Flash" }]
        }));
        assert!(r2.get("error").is_none());
        assert_eq!(r2["providers"].as_array().unwrap().len(), 1);
        assert_eq!(r2["providers"][0]["id"], "th");
        assert_eq!(r2["providers"][0]["hasKey"], true);
        let auth2 = read_object(&auth_path(&h)).unwrap();
        assert!(auth2.get("tokenharbor").is_none());
        assert_eq!(auth2["th"]["key"], "sk-secret-token-123456");

        // Remove cleans both files and preserves unrelated entries.
        let r3 = remove_provider(&h, &json!({ "id": "th" }));
        assert!(r3.get("error").is_none());
        assert!(r3["providers"].as_array().unwrap().is_empty());
        let auth3 = read_object(&auth_path(&h)).unwrap();
        assert!(auth3.get("th").is_none());
        assert_eq!(auth3["openai"]["access"], "tok");
        let cfg3 = read_object(&config_path(&h)).unwrap();
        assert_eq!(cfg3["theme"], "dark");
    }

    #[test]
    fn migrates_legacy_plaintext_apikey_into_auth_json_on_save() {
        let h = tmp_home("migrate");
        std::fs::create_dir_all(h.join(".config/opencode")).unwrap();
        std::fs::write(
            config_path(&h),
            r#"{"provider":{"custom":{"npm":"@ai-sdk/openai-compatible","name":"Custom","options":{"baseURL":"https://example.com/v1","apiKey":"sk-legacy-999999"}}}}"#,
        )
        .unwrap();

        let listed = list_providers(&h);
        assert_eq!(listed["providers"][0]["hasKey"], true);
        assert!(!listed.to_string().contains("sk-legacy-999999"));

        let saved = save_provider(&h, &json!({
            "id": "custom",
            "oldId": "custom",
            "name": "Custom",
            "npm": "@ai-sdk/openai-compatible",
            "baseUrl": "https://example.com/v1",
            "apiKey": null,
            "models": []
        }));
        assert!(saved.get("error").is_none());
        let cfg = read_object(&config_path(&h)).unwrap();
        assert!(cfg["provider"]["custom"]["options"].get("apiKey").is_none());
        let auth = read_object(&auth_path(&h)).unwrap();
        assert_eq!(auth["custom"]["key"], "sk-legacy-999999");
    }

    #[test]
    fn rejects_invalid_inputs_and_parses_model_lists() {
        let h = tmp_home("bad");
        assert!(save_provider(&h, &json!({ "id": "../bad", "baseUrl": "https://x.com/v1" })).get("error").is_some());
        assert!(save_provider(&h, &json!({ "id": "ok", "baseUrl": "file:///etc/passwd" })).get("error").is_some());
        assert!(save_provider(&h, &json!({ "id": "ok", "baseUrl": "https://x.com/v1", "npm": "evil" })).get("error").is_some());
        assert!(save_provider(&h, &json!({ "id": "ok", "baseUrl": "https://x.com/v1", "apiKey": "123" })).get("error").is_some());

        let ids = parse_models_response(r#"{"data":[{"id":"b"},{"id":"a"},{"id":"a"},{"id":"bad id"}]}"#);
        assert_eq!(ids, vec!["a", "b"]);
    }
}
