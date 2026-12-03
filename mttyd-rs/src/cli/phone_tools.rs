//! The phone as MCP tools for `mtty-api mcp` (stdio). Port of mcp-phone.mjs. The settings module holds the same table for
//! `POST /mcp`; this copy is data for the stdio server, so a change to the tools goes into both.

use super::net::{js_str, js_str_or_empty, truthy};
use serde_json::{Value, json};

/// The tools for `tools/list`: name, description, input schema.
pub fn tool_list() -> Vec<Value> {
    let none = || json!({ "type": "object", "properties": {} });
    vec![
        json!({ "name": "clipboard_get", "description": "Read the text on the Android clipboard of the phone. Android allows it only while the mtty app is in front.", "inputSchema": none() }),
        json!({ "name": "clipboard_set", "description": "Put text on the Android clipboard of the phone, so the user can paste it into another app.",
            "inputSchema": { "type": "object", "properties": { "text": { "type": "string", "description": "The text to copy" } }, "required": ["text"] } }),
        json!({ "name": "notify", "description": "Post a notification on the phone. Use it to tell the user that a long job ended or needs them.",
            "inputSchema": { "type": "object", "properties": { "title": { "type": "string", "description": "One short line" }, "text": { "type": "string", "description": "More detail (optional)" } }, "required": ["title"] } }),
        json!({ "name": "toast", "description": "Show a short message at the bottom of the phone screen for a few seconds.",
            "inputSchema": { "type": "object", "properties": { "text": { "type": "string" } }, "required": ["text"] } }),
        json!({ "name": "ask_user",
            "description": "Ask the user a question in a phone notification and wait up to 5 minutes for the answer. kind \"confirm\" gives yes or no, \"choice\" one of 1 to 3 options, \"text\" a typed answer. The notification shows your agent name and chat. An error means no answer.",
            "inputSchema": { "type": "object", "properties": {
                "question": { "type": "string" },
                "kind": { "type": "string", "enum": ["confirm", "choice", "text"], "description": "confirm by default" },
                "options": { "type": "array", "items": { "type": "string" }, "maxItems": 3, "description": "The options for kind \"choice\"" },
            }, "required": ["question"] } }),
        json!({ "name": "location", "description": "Get the location of the phone as JSON: latitude, longitude, accuracy in m, altitude, provider, time. The user sees a notification that your agent read it. Needs the Location permission of mtty.", "inputSchema": none() }),
        json!({ "name": "battery", "description": "Get the battery of the phone as JSON: percent, charging, temperature.", "inputSchema": none() }),
        json!({ "name": "network", "description": "Get the network of the phone as JSON: connected, transport (wifi, cellular, vpn), internet, metered.", "inputSchema": none() }),
        json!({ "name": "share", "description": "Open the Android share sheet for a file of the Linux system (an absolute path) or for a text, so the user can send it to another app.",
            "inputSchema": { "type": "object", "properties": { "path": { "type": "string", "description": "Absolute path of a file" }, "text": { "type": "string", "description": "Text to share, when there is no path" } } } }),
        json!({ "name": "open", "description": "Open a link (https:, mailto:, geo: and similar) in the matching app of the phone.",
            "inputSchema": { "type": "object", "properties": { "url": { "type": "string" } }, "required": ["url"] } }),
        json!({ "name": "delegate",
            "description": "Run another installed CLI coding agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a tracked subagent of this chat. The user sees it live in mtty with its icon, model, effort and steps.",
            "inputSchema": { "type": "object", "properties": {
                "harness": { "type": "string", "enum": ["claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"], "description": "Target CLI harness" },
                "prompt": { "type": "string", "description": "Clear task prompt for the delegated agent" },
                "role": { "type": "string", "description": "Short 2-5 word title shown in mtty" },
                "model": { "type": "string", "description": "Optional model id for the target harness" },
                "effort": { "type": "string", "description": "Optional effort/thinking level (low, medium, high, xhigh)" },
                "cwd": { "type": "string", "description": "Optional working directory (defaults to session folder)" },
            }, "required": ["harness", "prompt"] } }),
    ]
}

/// The mtty-api call (command and text) of tool [name] for the arguments [a]. None for an unknown tool.
pub fn tool_call(name: &str, a: &Value) -> Option<(String, String)> {
    let s = |k: &str| js_str_or_empty(a.get(k));
    Some(match name {
        "clipboard_get" => ("clipboard-get".into(), String::new()),
        "clipboard_set" => ("clipboard-set".into(), s("text")),
        "notify" => ("notify".into(), format!("{}\n{}", s("title").replace('\n', " "), s("text"))),
        "toast" => ("toast".into(), s("text")),
        "ask_user" => {
            let kind = if truthy(a.get("kind")) { js_str(a.get("kind")) } else { "confirm".into() };
            let options: Vec<String> = a.get("options").and_then(Value::as_array).map(|o| o.iter().take(3).map(|x| js_str(Some(x))).collect()).unwrap_or_default();
            ("dialog".into(), json!({ "kind": kind, "question": s("question"), "options": options }).to_string())
        }
        "location" => ("location".into(), String::new()),
        "battery" => ("battery".into(), String::new()),
        "network" => ("network".into(), String::new()),
        "share" => if truthy(a.get("path")) { ("share".into(), js_str(a.get("path"))) } else { ("share-text".into(), s("text")) },
        "open" => ("open".into(), s("url")),
        "delegate" => {
            let mut o = serde_json::Map::new();
            o.insert("harness".into(), json!(s("harness")));
            o.insert("prompt".into(), json!(s("prompt")));
            for k in ["role", "model", "effort", "cwd"] {
                if truthy(a.get(k)) {
                    o.insert(k.into(), json!(js_str(a.get(k))));
                }
            }
            ("delegate".into(), Value::Object(o).to_string())
        }
        _ => return None,
    })
}

/// The name of the agent as the user knows it, from the clientInfo name of `initialize`.
pub fn agent_name(client: &str) -> String {
    let n = client.trim();
    match n.to_lowercase().as_str() {
        "claude-code" => "Claude Code".into(),
        "codex-mcp-client" | "codex" => "Codex".into(),
        "opencode" => "OpenCode".into(),
        "gemini-cli-mcp-client" => "Gemini".into(),
        "hermes" => "Hermes".into(),
        _ => n.chars().take(40).collect(),
    }
}

/// Answers one JSON-RPC message. [api](cmd, text, from) does the mtty-api call and gives {ok, text?, data?, error?}.
/// Returns the answer, or None for a notification. [agent] keeps the agent name between calls.
pub fn handle(msg: &Value, api: &dyn Fn(&str, &str, &str) -> Value, agent: &std::sync::Mutex<String>) -> Option<Value> {
    let id = msg.get("id").filter(|v| !v.is_null())?.clone();
    let method = msg.get("method").and_then(Value::as_str).unwrap_or("");
    let params = msg.get("params").cloned().unwrap_or(Value::Null);
    let result = |r: Value| Some(json!({ "jsonrpc": "2.0", "id": id, "result": r }));
    let error = |code: i64, message: String| Some(json!({ "jsonrpc": "2.0", "id": id, "error": { "code": code, "message": message } }));
    match method {
        "initialize" => {
            *agent.lock().unwrap() = agent_name(params["clientInfo"].get("name").and_then(Value::as_str).unwrap_or(""));
            result(json!({
                "protocolVersion": if truthy(params.get("protocolVersion")) { params["protocolVersion"].clone() } else { json!("2025-06-18") },
                "capabilities": { "tools": {} },
                "serverInfo": { "name": "mtty-phone", "version": "1" },
                "instructions": "Tools for the Android phone that runs this Linux system (the mtty app).",
            }))
        }
        "ping" => result(json!({})),
        "tools/list" => result(json!({ "tools": tool_list() })),
        "tools/call" => {
            let name = params.get("name").and_then(Value::as_str).unwrap_or("");
            let args = params.get("arguments").filter(|v| truthy(Some(v))).cloned().unwrap_or(json!({}));
            let Some((cmd, text)) = tool_call(name, &args) else { return error(-32602, format!("Unknown tool: {}", js_str(params.get("name")))) };
            let from = agent.lock().unwrap().clone();
            let r = api(&cmd, &text, &from);
            let ok = truthy(r.get("ok"));
            let out = if ok {
                match r.get("text") {
                    Some(t) if !t.is_null() => js_str(Some(t)),
                    _ => if truthy(r.get("data")) { r["data"].to_string() } else { "Done".into() },
                }
            } else if truthy(r.get("error")) {
                js_str(r.get("error"))
            } else {
                "The call failed".into()
            };
            result(json!({ "content": [{ "type": "text", "text": out }], "isError": !ok }))
        }
        _ => error(-32601, format!("Unknown method: {method}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    fn api(cmd: &str, text: &str, from: &str) -> Value {
        json!({ "ok": true, "text": format!("{cmd}|{text}|{from}") })
    }

    #[test]
    fn lists_eleven_tools_and_initializes() {
        let st = Mutex::new(String::new());
        let r = handle(&json!({ "jsonrpc": "2.0", "id": 1, "method": "initialize", "params": { "clientInfo": { "name": "claude-code" } } }), &api, &st).unwrap();
        assert_eq!(r["result"]["protocolVersion"], "2025-06-18");
        assert_eq!(r["result"]["serverInfo"]["name"], "mtty-phone");
        let l = handle(&json!({ "jsonrpc": "2.0", "id": 2, "method": "tools/list" }), &api, &st).unwrap();
        assert_eq!(l["result"]["tools"].as_array().unwrap().len(), 11);
        assert!(handle(&json!({ "jsonrpc": "2.0", "method": "notifications/initialized" }), &api, &st).is_none());
    }

    #[test]
    fn calls_carry_the_agent_name() {
        let st = Mutex::new(String::new());
        handle(&json!({ "id": 1, "method": "initialize", "params": { "clientInfo": { "name": "codex-mcp-client" } } }), &api, &st);
        let r = handle(&json!({ "id": 2, "method": "tools/call", "params": { "name": "notify", "arguments": { "title": "a\nb", "text": "t" } } }), &api, &st).unwrap();
        assert_eq!(r["result"]["content"][0]["text"], "notify|a b\nt|Codex");
        assert_eq!(r["result"]["isError"], false);
        let r = handle(&json!({ "id": 3, "method": "tools/call", "params": { "name": "ask_user", "arguments": { "question": "ok?", "options": ["a", "b", "c", "d"] } } }), &api, &st).unwrap();
        assert!(r["result"]["content"][0]["text"].as_str().unwrap().starts_with(r#"dialog|{"kind":"confirm","question":"ok?","options":["a","b","c"]}"#));
        let r = handle(&json!({ "id": 4, "method": "tools/call", "params": { "name": "nope" } }), &api, &st).unwrap();
        assert_eq!(r["error"]["code"], -32602);
        let r = handle(&json!({ "id": 5, "method": "x" }), &api, &st).unwrap();
        assert_eq!(r["error"]["message"], "Unknown method: x");
    }

    #[test]
    fn share_and_delegate_arguments() {
        assert_eq!(tool_call("share", &json!({ "path": "/a" })).unwrap(), ("share".into(), "/a".into()));
        assert_eq!(tool_call("share", &json!({ "text": "t" })).unwrap(), ("share-text".into(), "t".into()));
        let (c, t) = tool_call("delegate", &json!({ "harness": "claude", "prompt": "p", "role": "R" })).unwrap();
        assert_eq!(c, "delegate");
        assert_eq!(t, r#"{"harness":"claude","prompt":"p","role":"R"}"#);
    }
}
