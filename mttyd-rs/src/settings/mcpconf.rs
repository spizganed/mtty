//! The MCP servers of the user, per agent: the "MCP" page of Settings, Agents, an agent. Port of mcp.mjs.
//! claude: ~/.claude.json, key mcpServers. antigravity: ~/.config/mtty/agy-mcp.json, key mcpServers (mtty reads it for each
//! ACP session). Both files may hold other keys: a write changes only mcpServers and mttyDisabledMcpServers. A disabled
//! server moves to mttyDisabledMcpServers (same shape), so the agent does not load it and the entry stays complete. The files
//! hold env values and headers (secrets): a list gives their keys only.

use super::common::{jstr, to_json_indent};
use crate::util::{read_object, write_user_file};
use anyhow::{Result, bail};
use serde_json::{Map, Value, json};
use std::path::{Path, PathBuf};

const DISABLED: &str = "mttyDisabledMcpServers";

fn file_of(home: &Path, harness: &str) -> Option<PathBuf> {
    match harness {
        "claude" => Some(home.join(".claude.json")),
        "antigravity" => Some(home.join(".config").join("mtty").join("agy-mcp.json")),
        _ => None,
    }
}

pub fn plain(v: Option<&Value>) -> Map<String, Value> {
    v.and_then(Value::as_object).cloned().unwrap_or_default()
}

/// `String(v)` of JavaScript.
pub fn js_string(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Null => "null".into(),
        Value::Bool(b) => b.to_string(),
        Value::Number(n) => n.to_string(),
        other => other.to_string(),
    }
}

/// `!!v` of JavaScript.
pub fn truthy(v: &Value) -> bool {
    crate::util::is_truthy(v)
}

/// The builtin servers that mtty adds to every antigravity session. The user cannot change them.
fn builtin() -> Vec<Value> {
    vec![
        json!({ "name": "phone", "transport": "stdio", "command": "mtty-api", "args": ["mcp"] }),
        json!({ "name": "browser", "transport": "stdio", "command": "mtty-browser", "args": ["mcp"] }),
    ]
}

/// The view of one server entry. Values of env and headers stay out.
pub fn view(name: &str, s: &Map<String, Value>, enabled: bool) -> Value {
    let url = s.get("url").and_then(Value::as_str).unwrap_or("");
    let transport = if !url.is_empty() { if s.get("type").and_then(Value::as_str) == Some("sse") { "sse" } else { "http" } } else { "stdio" };
    json!({
        "name": name, "transport": transport, "enabled": enabled, "builtin": false,
        "command": s.get("command").and_then(Value::as_str).unwrap_or(""),
        "args": s.get("args").and_then(Value::as_array).map(|a| a.iter().map(js_string).collect::<Vec<_>>()).unwrap_or_default(),
        "url": url,
        "env": plain(s.get("env")).keys().cloned().collect::<Vec<_>>(),
        "headers": plain(s.get("headers")).keys().cloned().collect::<Vec<_>>(),
    })
}

/// { harness, file, servers } of the parsed config.
pub fn list_mcp(harness: &str, j: &Map<String, Value>) -> Vec<Value> {
    let entries = |key: &str, on: bool| plain(j.get(key)).iter().map(|(n, s)| view(n, &plain(Some(s)), on)).collect::<Vec<_>>();
    let mut out: Vec<Value> = Vec::new();
    if harness == "antigravity" {
        for mut b in builtin() {
            let o = b.as_object_mut().unwrap();
            o.insert("url".into(), json!(""));
            o.insert("env".into(), json!([]));
            o.insert("headers".into(), json!([]));
            o.insert("enabled".into(), json!(true));
            o.insert("builtin".into(), json!(true));
            out.push(b);
        }
    }
    out.extend(entries("mcpServers", true));
    out.extend(entries(DISABLED, false));
    out
}

/// The server entry for a save request. `old` is the entry now: a secret value that the request leaves null stays, and so
/// does a key that this page does not know (timeout, cwd, oauth).
pub fn build_server(m: &Value, old: &Map<String, Value>) -> Result<Value> {
    let keep = |next: Option<&Value>, was: Option<&Value>| -> Map<String, Value> {
        let was = plain(was);
        let mut out = Map::new();
        for (k, v) in plain(next) {
            if v.is_null() {
                if let Some(w) = was.get(&k) {
                    out.insert(k, w.clone());
                }
            } else {
                out.insert(k, Value::String(js_string(&v)));
            }
        }
        out
    };
    let transport = match m.get("transport").and_then(Value::as_str) {
        Some(t @ ("http" | "sse")) => t,
        _ => "stdio",
    };
    if transport == "stdio" {
        let command = m.get("command").map(jstr).unwrap_or_default().trim().to_string();
        if command.is_empty() {
            bail!("The command is empty.");
        }
        let env = keep(m.get("env"), old.get("env"));
        let args: Vec<Value> = m.get("args").and_then(Value::as_array).map(|a| a.iter().map(|x| Value::String(js_string(x))).collect()).unwrap_or_default();
        let mut o = old.clone();
        for k in ["type", "url", "headers", "env"] {
            o.shift_remove(k);
        }
        o.insert("command".into(), json!(command));
        o.insert("args".into(), Value::Array(args));
        if !env.is_empty() {
            o.insert("env".into(), Value::Object(env));
        }
        return Ok(Value::Object(o));
    }
    let url = m.get("url").map(jstr).unwrap_or_default().trim().to_string();
    if !(url.starts_with("http://") || url.starts_with("https://")) {
        bail!("The URL must start with http:// or https://.");
    }
    let headers = keep(m.get("headers"), old.get("headers"));
    let mut o = old.clone();
    for k in ["command", "args", "env", "headers"] {
        o.shift_remove(k);
    }
    o.insert("type".into(), json!(transport));
    o.insert("url".into(), json!(url));
    if !headers.is_empty() {
        o.insert("headers".into(), Value::Object(headers));
    }
    Ok(Value::Object(o))
}

fn good_name(n: &str) -> bool {
    let c = n.chars().count();
    (1..=64).contains(&c) && n.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '-'))
}

fn servers_mut<'a>(out: &'a mut Map<String, Value>, key: &str) -> &'a mut Map<String, Value> {
    out.get_mut(key).and_then(Value::as_object_mut).expect("the map was set")
}

/// The config after the action. Errors with a message for the user. Other keys stay as they are.
pub fn apply_mcp(harness: &str, j: &Map<String, Value>, m: &Value) -> Result<Map<String, Value>> {
    let name = m.get("name").map(jstr).unwrap_or_default();
    if !good_name(&name) {
        bail!("The name needs 1 to 64 letters, digits, \".\", \"_\" or \"-\".");
    }
    if harness == "antigravity" && builtin().iter().any(|b| b["name"] == name.as_str()) {
        bail!("\"{name}\" is a built-in server of mtty.");
    }
    let mut out = j.clone();
    out.insert("mcpServers".into(), Value::Object(plain(j.get("mcpServers"))));
    out.insert(DISABLED.into(), Value::Object(plain(j.get(DISABLED))));
    // Where a name lives now: "mcpServers" or the disabled map.
    let at = |out: &Map<String, Value>, n: &str| -> Option<&'static str> {
        if out["mcpServers"].as_object().is_some_and(|o| o.contains_key(n)) {
            Some("mcpServers")
        } else if out[DISABLED].as_object().is_some_and(|o| o.contains_key(n)) {
            Some(DISABLED)
        } else {
            None
        }
    };
    let action = m.get("action").and_then(Value::as_str).unwrap_or("");
    let where_ = at(&out, &name);
    match action {
        "remove" => {
            if let Some(w) = where_ {
                servers_mut(&mut out, w).shift_remove(&name);
            }
        }
        "toggle" => {
            let Some(w) = where_ else { bail!("No server \"{name}\".") };
            let to = if m.get("enabled").is_some_and(truthy) { "mcpServers" } else { DISABLED };
            if w != to {
                let v = servers_mut(&mut out, w).shift_remove(&name).unwrap_or(Value::Null);
                servers_mut(&mut out, to).insert(name.clone(), v);
            }
        }
        "save" => {
            let old_name = m.get("oldName").map(jstr).unwrap_or_default();
            let rename = if !old_name.is_empty() && old_name != name { old_name } else { String::new() };
            if !rename.is_empty() && where_.is_some() {
                bail!("A server \"{name}\" exists.");
            }
            let from = if !rename.is_empty() { at(&out, &rename) } else { where_ };
            let old = from.and_then(|f| out[f].get(if rename.is_empty() { &name } else { &rename }).cloned());
            let old = plain(old.as_ref());
            let target = match m.get("enabled") {
                Some(v) if !v.is_null() => if truthy(v) { "mcpServers" } else { DISABLED },
                _ => if from == Some(DISABLED) { DISABLED } else { "mcpServers" },
            };
            if let (false, Some(f)) = (rename.is_empty(), from) {
                servers_mut(&mut out, f).shift_remove(&rename);
            }
            servers_mut(&mut out, "mcpServers").shift_remove(&name);
            servers_mut(&mut out, DISABLED).shift_remove(&name);
            let entry = build_server(m, &old)?;
            servers_mut(&mut out, target).insert(name, entry);
        }
        _ => bail!("Unknown action."),
    }
    if out[DISABLED].as_object().is_some_and(|o| o.is_empty()) {
        out.shift_remove(DISABLED);
    }
    Ok(out)
}

/// { harness, supported, servers } for an agent.
pub fn mcp_list(harness: &str, home: &Path) -> Result<Value> {
    let Some(file) = file_of(home, harness) else { return Ok(json!({ "harness": harness, "servers": [], "supported": false })) };
    Ok(json!({ "harness": harness, "supported": true, "servers": list_mcp(harness, &read_object(&file)?) }))
}

/// Runs a request { action: list|save|remove|toggle, harness, name, ... } and gives the reply body.
pub fn mcp_request(m: &Value, home: &Path) -> Value {
    let harness = m.get("harness").map(jstr).unwrap_or_default();
    let Some(file) = file_of(home, &harness) else {
        return json!({ "harness": harness, "servers": [], "supported": false, "error": "This agent has no MCP page." });
    };
    let action = m.get("action").map(jstr).unwrap_or_default();
    if action == "list" || action.is_empty() {
        return mcp_list(&harness, home).unwrap_or_else(|e| json!({ "harness": harness, "supported": true, "servers": [], "error": e.to_string() }));
    }
    let done = (|| -> Result<Value> {
        let next = apply_mcp(&harness, &read_object(&file)?, m)?;
        write_user_file(&file, (to_json_indent(&Value::Object(next), 2) + "\n").as_bytes())?;
        mcp_list(&harness, home)
    })();
    match done {
        Ok(v) => v,
        Err(e) => {
            let mut now = mcp_list(&harness, home).unwrap_or_else(|_| json!({ "harness": harness, "supported": true, "servers": [] }));
            now["error"] = json!(e.to_string());
            now
        }
    }
}

/// The enabled servers of the user for the ACP agents: a Claude-style config. Stdio only.
#[allow(dead_code)]
pub fn user_acp_config(home: &Path) -> Value {
    match file_of(home, "antigravity").map(|f| read_object(&f)) {
        Some(Ok(j)) => json!({ "mcpServers": plain(j.get("mcpServers")) }),
        _ => json!({ "mcpServers": {} }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::common::temp_dir;
    use std::fs;

    fn claude_file(h: &Path) -> PathBuf {
        h.join(".claude.json")
    }
    fn file_json(h: &Path) -> Value {
        serde_json::from_slice(&fs::read(claude_file(h)).unwrap()).unwrap()
    }

    #[test]
    fn claude_save_keeps_the_other_keys_and_the_list_hides_env_values() {
        let h = temp_dir("mcp");
        fs::write(claude_file(&h), json!({ "userID": "x", "projects": { "/a": { "k": 1 } }, "mcpServers": { "old": { "command": "a" } } }).to_string()).unwrap();
        let r = mcp_request(&json!({ "harness": "claude", "action": "save", "name": "gh", "transport": "stdio", "command": "npx", "args": ["-y", "gh"], "env": { "TOKEN": "secret" } }), &h);
        let gh = r["servers"].as_array().unwrap().iter().find(|s| s["name"] == "gh").unwrap().clone();
        assert_eq!((&gh["transport"], &gh["command"], &gh["args"], &gh["env"], &gh["enabled"]), (&json!("stdio"), &json!("npx"), &json!(["-y", "gh"]), &json!(["TOKEN"]), &json!(true)));
        assert!(!r.to_string().contains("secret"));
        let f = file_json(&h);
        assert_eq!(f["userID"], "x");
        assert_eq!(f["projects"], json!({ "/a": { "k": 1 } }));
        assert_eq!(f["mcpServers"]["gh"]["env"]["TOKEN"], "secret");
        assert!(f["mcpServers"]["old"].is_object());
    }

    #[test]
    fn update_with_a_null_env_value_keeps_the_secret() {
        let h = temp_dir("mcp");
        mcp_request(&json!({ "harness": "claude", "action": "save", "name": "s", "command": "c", "env": { "A": "1" } }), &h);
        mcp_request(&json!({ "harness": "claude", "action": "save", "name": "s", "command": "c2", "env": { "A": null, "B": "2" } }), &h);
        assert_eq!(file_json(&h)["mcpServers"]["s"], json!({ "command": "c2", "args": [], "env": { "A": "1", "B": "2" } }));
    }

    #[test]
    fn a_save_keeps_unknown_keys_and_drops_those_of_the_other_transport() {
        let old = plain(Some(&json!({ "command": "a", "env": { "K": "v" }, "timeout": 5, "cwd": "/x" })));
        assert_eq!(build_server(&json!({ "command": "b" }), &old).unwrap(), json!({ "command": "b", "args": [], "timeout": 5, "cwd": "/x" }));
        let http = build_server(&json!({ "transport": "http", "url": "https://x.test" }), &old).unwrap();
        assert_eq!(http, json!({ "type": "http", "url": "https://x.test", "timeout": 5, "cwd": "/x" }));
    }

    #[test]
    fn toggle_moves_a_server_out_of_and_back_into_mcp_servers() {
        let h = temp_dir("mcp");
        mcp_request(&json!({ "harness": "claude", "action": "save", "name": "s", "transport": "http", "url": "https://x.test/mcp", "headers": { "Authorization": "Bearer z" } }), &h);
        let r = mcp_request(&json!({ "harness": "claude", "action": "toggle", "name": "s", "enabled": false }), &h);
        let f = file_json(&h);
        assert!(f["mcpServers"].get("s").is_none());
        assert!(f[DISABLED]["s"].is_object());
        assert_eq!((&r["servers"][0]["enabled"], &r["servers"][0]["transport"], &r["servers"][0]["headers"]), (&json!(false), &json!("http"), &json!(["Authorization"])));
        mcp_request(&json!({ "harness": "claude", "action": "toggle", "name": "s", "enabled": true }), &h);
        let f = file_json(&h);
        assert!(f["mcpServers"]["s"].is_object());
        assert!(f.get(DISABLED).is_none());
    }

    #[test]
    fn remove_deletes_from_both_places_and_rename_moves_the_entry() {
        let h = temp_dir("mcp");
        mcp_request(&json!({ "harness": "claude", "action": "save", "name": "a", "command": "c" }), &h);
        mcp_request(&json!({ "harness": "claude", "action": "save", "oldName": "a", "name": "b", "command": "c" }), &h);
        let names = |r: Value| r["servers"].as_array().unwrap().iter().map(|s| s["name"].as_str().unwrap().to_string()).collect::<Vec<_>>();
        assert_eq!(names(mcp_request(&json!({ "harness": "claude", "action": "list" }), &h)), ["b"]);
        mcp_request(&json!({ "harness": "claude", "action": "toggle", "name": "b", "enabled": false }), &h);
        assert_eq!(mcp_request(&json!({ "harness": "claude", "action": "remove", "name": "b" }), &h)["servers"], json!([]));
    }

    #[test]
    fn antigravity_builtins_are_listed_read_only_and_user_servers_feed_acp() {
        let h = temp_dir("mcp");
        let r = mcp_request(&json!({ "harness": "antigravity", "action": "list" }), &h);
        let built: Vec<_> = r["servers"].as_array().unwrap().iter().filter(|s| s["builtin"] == true).map(|s| s["name"].clone()).collect();
        assert_eq!(built, [json!("phone"), json!("browser")]);
        let r = mcp_request(&json!({ "harness": "antigravity", "action": "save", "name": "phone", "command": "x" }), &h);
        assert!(r["error"].as_str().unwrap().contains("built-in"));
        mcp_request(&json!({ "harness": "antigravity", "action": "save", "name": "a", "command": "node", "args": ["s.js"], "env": { "K": "v" } }), &h);
        mcp_request(&json!({ "harness": "antigravity", "action": "save", "name": "b", "command": "node" }), &h);
        mcp_request(&json!({ "harness": "antigravity", "action": "toggle", "name": "b", "enabled": false }), &h);
        let keys: Vec<_> = user_acp_config(&h)["mcpServers"].as_object().unwrap().keys().cloned().collect();
        assert_eq!(keys, ["a"]);
    }

    #[test]
    fn bad_input_errors_and_a_broken_file_is_not_overwritten() {
        let h = temp_dir("mcp");
        let err = |m: Value| mcp_request(&m, &h)["error"].as_str().unwrap_or("").to_string();
        assert!(err(json!({ "harness": "claude", "action": "save", "name": "a b", "command": "c" })).contains("name"));
        assert!(err(json!({ "harness": "claude", "action": "save", "name": "a", "transport": "http", "url": "x" })).contains("URL"));
        assert!(err(json!({ "harness": "claude", "action": "toggle", "name": "zz", "enabled": true })).contains("No server"));
        fs::write(claude_file(&h), "{broken").unwrap();
        mcp_request(&json!({ "harness": "claude", "action": "save", "name": "a", "command": "c" }), &h);
        assert_eq!(fs::read_to_string(claude_file(&h)).unwrap(), "{broken");
        assert_eq!(mcp_request(&json!({ "harness": "codex" }), &h)["supported"], false);
    }
}
