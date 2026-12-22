//! The safe settings of an agent CLI: the "Settings" page of Settings, Agents, an agent. Port of agent-config.mjs.
//! Only the keys in FIELDS are read or written. Every other key (and every login file) stays untouched: a write loads the
//! file, changes the keys of the request, and saves it again. A value of null removes the key.

use super::common::{jstr, to_json_indent};
use super::mcpconf::{js_string, plain, truthy};
use crate::util::{read_object, write_user_file};
use anyhow::{Result, bail};
use serde_json::{Map, Value, json};
use std::path::{Path, PathBuf};

#[derive(Clone, Copy, PartialEq, Debug)]
enum Ty {
    Bool,
    Str,
    List,
    Strings,
    Flags,
    Plugins,
    Permissions,
}

struct Field {
    key: &'static str,
    file: &'static str,
    ty: Ty,
    options: Option<&'static [&'static str]>,
}

const fn f(key: &'static str, file: &'static str, ty: Ty) -> Field {
    Field { key, file, ty, options: None }
}

fn files(harness: &str) -> Option<&'static [(&'static str, &'static [&'static str])]> {
    match harness {
        "claude" => Some(&[("settings", &[".claude", "settings.json"])]),
        "antigravity" => Some(&[("settings", &[".gemini", "antigravity-cli", "settings.json"]), ("config", &[".gemini", "config", "config.json"])]),
        _ => None,
    }
}

fn fields(harness: &str) -> &'static [Field] {
    const CLAUDE: &[Field] = &[
        f("autoMemoryEnabled", "settings", Ty::Bool),
        f("skipDangerousModePermissionPrompt", "settings", Ty::Bool),
        f("permissions", "settings", Ty::Permissions),
        f("enabledPlugins", "settings", Ty::Flags),
        f("theme", "settings", Ty::Str),
        Field { key: "effortLevel", file: "settings", ty: Ty::Str, options: Some(&["low", "medium", "high", "xhigh"]) },
        f("model", "settings", Ty::Str),
    ];
    const AGY: &[Field] = &[
        f("model", "settings", Ty::Str),
        f("orchestrator", "settings", Ty::Strings),
        f("queuedMessages", "settings", Ty::Str),
        f("showTips", "settings", Ty::Bool),
        f("trustedWorkspaces", "settings", Ty::List),
        f("plugins", "config", Ty::Plugins),
    ];
    match harness {
        "claude" => CLAUDE,
        "antigravity" => AGY,
        _ => &[],
    }
}

fn path_of(home: &Path, harness: &str, file: &str) -> PathBuf {
    let parts = files(harness).and_then(|fs| fs.iter().find(|(k, _)| *k == file)).map(|(_, p)| *p).unwrap_or(&[]);
    parts.iter().fold(home.to_path_buf(), |p, x| p.join(x))
}

fn str_list(v: Option<&Value>) -> Vec<Value> {
    v.and_then(Value::as_array).map(|a| a.iter().map(|x| Value::String(js_string(x))).collect()).unwrap_or_default()
}

/// The value of a field as the UI sees it.
fn shown(f: &Field, raw: Option<&Value>) -> Value {
    let is_obj = raw.is_some_and(Value::is_object) || raw.is_some_and(Value::is_array);
    match f.ty {
        Ty::Bool => raw.filter(|v| v.is_boolean()).cloned().unwrap_or(Value::Null),
        Ty::Str => raw.filter(|v| v.is_string()).cloned().unwrap_or(Value::Null),
        Ty::List => if raw.is_some_and(Value::is_array) { Value::Array(str_list(raw)) } else { Value::Null },
        Ty::Strings => if is_obj { Value::Object(plain(raw).iter().map(|(k, v)| (k.clone(), Value::String(js_string(v)))).collect()) } else { Value::Null },
        Ty::Flags => if is_obj { Value::Object(plain(raw).iter().map(|(k, v)| (k.clone(), json!(*v == json!(true)))).collect()) } else { Value::Null },
        Ty::Plugins => if is_obj { Value::Object(plain(raw).iter().map(|(k, v)| (k.clone(), json!(plain(Some(v)).get("enabled") != Some(&json!(false))))).collect()) } else { Value::Null },
        Ty::Permissions => {
            let p = plain(raw);
            json!({ "allow": str_list(p.get("allow")), "deny": str_list(p.get("deny")) })
        }
    }
}

/// The value to store for a request value `v`. `old` is the stored value.
fn stored(f: &Field, v: &Value, old: Option<&Value>) -> Result<Value> {
    let bad = || anyhow::anyhow!("Bad value for {}.", f.key);
    let obj = v.as_object().filter(|_| !v.is_array());
    Ok(match f.ty {
        Ty::Bool => if v.is_boolean() { v.clone() } else { return Err(bad()) },
        Ty::Str => if v.is_string() { v.clone() } else { return Err(bad()) },
        Ty::List => if v.is_array() { Value::Array(str_list(Some(v))) } else { return Err(bad()) },
        Ty::Strings => Value::Object(obj.ok_or_else(bad)?.iter().map(|(k, x)| (k.clone(), Value::String(js_string(x)))).collect()),
        Ty::Flags => Value::Object(obj.ok_or_else(bad)?.iter().map(|(k, x)| (k.clone(), json!(truthy(x)))).collect()),
        Ty::Plugins => {
            let old = plain(old);
            Value::Object(
                obj.ok_or_else(bad)?
                    .iter()
                    .map(|(k, x)| {
                        let mut e = plain(old.get(k));
                        e.insert("enabled".into(), json!(truthy(x)));
                        (k.clone(), Value::Object(e))
                    })
                    .collect(),
            )
        }
        Ty::Permissions => {
            if !(v.is_object() || v.is_array()) {
                return Err(bad());
            }
            let mut out = plain(old);
            for k in ["allow", "deny"] {
                if let Some(x) = v.get(k) {
                    out.insert(k.into(), Value::Array(str_list(Some(x))));
                }
            }
            Value::Object(out)
        }
    })
}

/// A short summary of the hooks in the settings: [{ event, count }]. Read only.
pub fn hooks_summary(hooks: Option<&Value>) -> Vec<Value> {
    plain(hooks)
        .iter()
        .map(|(event, groups)| {
            let count: usize = groups.as_array().map(|g| g.iter().map(|x| x.get("hooks").and_then(Value::as_array).map(Vec::len).unwrap_or(0)).sum()).unwrap_or(0);
            json!({ "event": event, "count": count })
        })
        .collect()
}

/// { harness, supported, fields: [{ key, type, options?, value }], hooks? }
pub fn config_list(harness: &str, home: &Path) -> Result<Value> {
    let Some(fs) = files(harness) else { return Ok(json!({ "harness": harness, "supported": false, "fields": [] })) };
    let mut docs: Map<String, Value> = Map::new();
    for (k, _) in fs {
        docs.insert((*k).into(), Value::Object(read_object(&path_of(home, harness, k))?));
    }
    let list: Vec<Value> = fields(harness)
        .iter()
        .map(|f| {
            let ty = match f.ty { Ty::Bool => "bool", Ty::Str => "string", Ty::List => "list", Ty::Strings => "strings", Ty::Flags => "flags", Ty::Plugins => "plugins", Ty::Permissions => "permissions" };
            let mut o = Map::new();
            o.insert("key".into(), json!(f.key));
            o.insert("type".into(), json!(ty));
            if let Some(op) = f.options {
                o.insert("options".into(), json!(op));
            }
            o.insert("value".into(), shown(f, docs[f.file].get(f.key)));
            Value::Object(o)
        })
        .collect();
    let mut out = json!({ "harness": harness, "supported": true, "fields": list });
    if harness == "claude" {
        out["hooks"] = Value::Array(hooks_summary(docs["settings"].get("hooks")));
    }
    Ok(out)
}

/// Runs { harness, set?: { key: value|null } } and gives the reply body. Without `set` it only lists.
pub fn config_request(m: &Value, home: &Path) -> Value {
    let harness = m.get("harness").map(jstr).unwrap_or_default();
    if files(&harness).is_none() {
        return json!({ "harness": harness, "supported": false, "fields": [], "error": "This agent has no settings page." });
    }
    let set = plain(m.get("set"));
    if set.is_empty() {
        return config_list(&harness, home).unwrap_or_else(|e| json!({ "harness": harness, "supported": true, "fields": [], "error": e.to_string() }));
    }
    let done = (|| -> Result<Value> {
        let fs = fields(&harness);
        if let Some(k) = set.keys().find(|k| !fs.iter().any(|f| f.key == k.as_str())) {
            bail!("Unknown setting {k}.");
        }
        let mut docs: Vec<(String, Map<String, Value>)> = Vec::new();
        for (key, v) in &set {
            let fd = fs.iter().find(|x| x.key == key).unwrap();
            if !docs.iter().any(|(k, _)| k == fd.file) {
                docs.push((fd.file.to_string(), read_object(&path_of(home, &harness, fd.file))?));
            }
            let doc = &mut docs.iter_mut().find(|(k, _)| k == fd.file).unwrap().1;
            if v.is_null() {
                doc.shift_remove(key);
            } else {
                let next = stored(fd, v, doc.get(key))?;
                doc.insert(key.clone(), next);
            }
        }
        for (k, doc) in docs {
            write_user_file(&path_of(home, &harness, &k), (to_json_indent(&Value::Object(doc), 2) + "\n").as_bytes())?;
        }
        config_list(&harness, home)
    })();
    match done {
        Ok(v) => v,
        Err(e) => {
            let mut now = config_list(&harness, home).unwrap_or_else(|_| json!({ "harness": harness, "supported": true, "fields": [] }));
            now["error"] = json!(e.to_string());
            now
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::common::temp_dir;
    use std::fs;

    fn put(h: &Path, rel: &[&str], o: Value) -> PathBuf {
        let f = rel.iter().fold(h.to_path_buf(), |p, x| p.join(x));
        fs::create_dir_all(f.parent().unwrap()).unwrap();
        fs::write(&f, o.to_string()).unwrap();
        f
    }
    fn val(r: &Value, k: &str) -> Value {
        r["fields"].as_array().unwrap().iter().find(|f| f["key"] == k).unwrap()["value"].clone()
    }
    fn read(f: &Path) -> Value {
        serde_json::from_slice(&fs::read(f).unwrap()).unwrap()
    }

    #[test]
    fn claude_list_set_unknown_keys_and_hooks_kept() {
        let h = temp_dir("cfg");
        let f = put(&h, &[".claude", "settings.json"], json!({ "env": { "A": "1" }, "hooks": { "Stop": [{ "hooks": [{}, {}] }] }, "permissions": { "allow": ["Bash(ls)"], "defaultMode": "plan" }, "theme": "dark" }));
        let r = config_request(&json!({ "harness": "claude" }), &h);
        assert_eq!(val(&r, "permissions"), json!({ "allow": ["Bash(ls)"], "deny": [] }));
        assert_eq!(r["hooks"], json!([{ "event": "Stop", "count": 2 }]));
        assert_eq!(val(&r, "autoMemoryEnabled"), Value::Null);
        let r = config_request(&json!({ "harness": "claude", "set": { "autoMemoryEnabled": false, "permissions": { "deny": ["Bash(rm:*)"] }, "theme": null, "enabledPlugins": { "p@m": true } } }), &h);
        assert!(r.get("error").is_none());
        let j = read(&f);
        assert_eq!(j["permissions"], json!({ "allow": ["Bash(ls)"], "defaultMode": "plan", "deny": ["Bash(rm:*)"] }));
        assert_eq!((&j["autoMemoryEnabled"], j.get("theme"), &j["env"], &j["enabledPlugins"]), (&json!(false), None, &json!({ "A": "1" }), &json!({ "p@m": true })));
        assert_eq!(j["hooks"]["Stop"][0]["hooks"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn rejects_unknown_keys_and_wrong_types_and_writes_nothing() {
        let h = temp_dir("cfg");
        let f = put(&h, &[".claude", "settings.json"], json!({ "a": 1 }));
        assert!(config_request(&json!({ "harness": "claude", "set": { "apiKeyHelper": "x" } }), &h)["error"].as_str().unwrap().contains("Unknown"));
        assert!(config_request(&json!({ "harness": "claude", "set": { "model": 5 } }), &h)["error"].as_str().unwrap().contains("Bad value"));
        assert_eq!(read(&f), json!({ "a": 1 }));
        assert_eq!(config_request(&json!({ "harness": "nope" }), &h)["supported"], false);
    }

    #[test]
    fn antigravity_two_files_plugin_entries_keep_other_keys() {
        let h = temp_dir("cfg");
        let s = put(&h, &[".gemini", "antigravity-cli", "settings.json"], json!({ "model": "M", "showFeedbackSurvey": false, "orchestrator": { "planner": "P", "executor": "E" }, "trustedWorkspaces": ["/"] }));
        let c = put(&h, &[".gemini", "config", "config.json"], json!({ "plugins": { "swarm": { "enabled": true, "extra": 1 } }, "other": 2 }));
        let r = config_request(&json!({ "harness": "antigravity" }), &h);
        assert_eq!(val(&r, "plugins"), json!({ "swarm": true }));
        assert_eq!(val(&r, "orchestrator"), json!({ "planner": "P", "executor": "E" }));
        let r = config_request(&json!({ "harness": "antigravity", "set": { "showTips": true, "trustedWorkspaces": ["/", "/x"], "plugins": { "swarm": false } } }), &h);
        assert!(r.get("error").is_none());
        assert_eq!(read(&s), json!({ "model": "M", "showFeedbackSurvey": false, "orchestrator": { "planner": "P", "executor": "E" }, "trustedWorkspaces": ["/", "/x"], "showTips": true }));
        assert_eq!(read(&c), json!({ "plugins": { "swarm": { "enabled": false, "extra": 1 } }, "other": 2 }));
    }
}
