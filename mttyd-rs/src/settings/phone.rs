//! The phone as MCP tools (MCP 2025-06-18, JSON-RPC). Each tool is one call of mtty-api. mttyd serves them over HTTP
//! (`POST /mcp`, see mod.rs) to each agent that takes MCP servers. The app shows the name of the agent (from `initialize`) and
//! the chat when a tool asks the user or reads the location. Port of mcp-phone.mjs.

use super::common::jstr_nullish;
use serde_json::{Value, json};
use std::future::Future;
use std::pin::Pin;

pub struct Tool {
    pub name: &'static str,
    pub description: &'static str,
    pub schema: Value,
    /// The mtty-api call (command and text) for the arguments.
    pub call: fn(&Value) -> (String, String),
}

fn s(a: &Value, k: &str) -> String {
    jstr_nullish(a.get(k))
}

/// The tools: name, description, input schema, and the mtty-api call.
pub fn tools() -> Vec<Tool> {
    vec![
        Tool { name: "clipboard_get", description: "Read the text on the Android clipboard of the phone. Android allows it only while the mtty app is in front.",
            schema: json!({ "type": "object", "properties": {} }), call: |_| ("clipboard-get".into(), String::new()) },
        Tool { name: "clipboard_set", description: "Put text on the Android clipboard of the phone, so the user can paste it into another app.",
            schema: json!({ "type": "object", "properties": { "text": { "type": "string", "description": "The text to copy" } }, "required": ["text"] }),
            call: |a| ("clipboard-set".into(), s(a, "text")) },
        Tool { name: "notify", description: "Post a notification on the phone. Use it to tell the user that a long job ended or needs them.",
            schema: json!({ "type": "object", "properties": { "title": { "type": "string", "description": "One short line" }, "text": { "type": "string", "description": "More detail (optional)" } }, "required": ["title"] }),
            call: |a| ("notify".into(), format!("{}\n{}", s(a, "title").replace('\n', " "), s(a, "text"))) },
        Tool { name: "toast", description: "Show a short message at the bottom of the phone screen for a few seconds.",
            schema: json!({ "type": "object", "properties": { "text": { "type": "string" } }, "required": ["text"] }), call: |a| ("toast".into(), s(a, "text")) },
        Tool { name: "speak", description: "Read a text aloud on the phone with the Android voice, after the texts that already wait. Use it only when the user asks to hear something. An empty text stops the speech.",
            schema: json!({ "type": "object", "properties": { "text": { "type": "string" } }, "required": ["text"] }), call: |a| ("speak".into(), s(a, "text")) },
        Tool { name: "ask_user",
            description: "Ask the user a question in a phone notification and wait up to 5 minutes for the answer. kind \"confirm\" gives yes or no, \"choice\" one of 1 to 3 options, \"text\" a typed answer. The notification shows your agent name and chat. An error means no answer.",
            schema: json!({ "type": "object", "properties": {
                "question": { "type": "string" },
                "kind": { "type": "string", "enum": ["confirm", "choice", "text"], "description": "confirm by default" },
                "options": { "type": "array", "items": { "type": "string" }, "maxItems": 3, "description": "The options for kind \"choice\"" } }, "required": ["question"] }),
            call: |a| {
                let kind = a.get("kind").filter(|k| super::mcpconf::truthy(k)).cloned().unwrap_or(json!("confirm"));
                let options: Vec<String> = a.get("options").and_then(Value::as_array).map(|o| o.iter().map(super::mcpconf::js_string).take(3).collect()).unwrap_or_default();
                ("dialog".into(), json!({ "kind": kind, "question": s(a, "question"), "options": options }).to_string())
            } },
        Tool { name: "location", description: "Get the location of the phone as JSON: latitude, longitude, accuracy in m, altitude, provider, time. The user sees a notification that your agent read it. Needs the Location permission of mtty.",
            schema: json!({ "type": "object", "properties": {} }), call: |_| ("location".into(), String::new()) },
        Tool { name: "battery", description: "Get the battery of the phone as JSON: percent, charging, temperature.",
            schema: json!({ "type": "object", "properties": {} }), call: |_| ("battery".into(), String::new()) },
        Tool { name: "network", description: "Get the network of the phone as JSON: connected, transport (wifi, cellular, vpn), internet, metered.",
            schema: json!({ "type": "object", "properties": {} }), call: |_| ("network".into(), String::new()) },
        Tool { name: "share", description: "Open the Android share sheet for a file of the Linux system (an absolute path) or for a text, so the user can send it to another app.",
            schema: json!({ "type": "object", "properties": { "path": { "type": "string", "description": "Absolute path of a file" }, "text": { "type": "string", "description": "Text to share, when there is no path" } } }),
            call: |a| if a.get("path").is_some_and(super::mcpconf::truthy) { ("share".into(), s(a, "path")) } else { ("share-text".into(), s(a, "text")) } },
        Tool { name: "open", description: "Open an http: or https: link in the matching app of the phone.",
            schema: json!({ "type": "object", "properties": { "url": { "type": "string" } }, "required": ["url"] }), call: |a| ("open".into(), s(a, "url")) },
        Tool { name: "delegate",
            description: "Run another installed CLI coding agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a tracked subagent of this chat. The user sees it live in mtty with its icon, model, effort and steps. When a user message names one of these agents with an @ (for example @Codex check this), give that part to that agent with this tool.",
            schema: json!({ "type": "object", "properties": {
                "harness": { "type": "string", "enum": ["claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"], "description": "Target CLI harness" },
                "prompt": { "type": "string", "description": "Clear task prompt for the delegated agent" },
                "role": { "type": "string", "description": "Short 2-5 word title shown in mtty" },
                "model": { "type": "string", "description": "Optional model id for the target harness" },
                "effort": { "type": "string", "description": "Optional effort/thinking level (low, medium, high, xhigh)" },
                "cwd": { "type": "string", "description": "Optional working directory (defaults to session folder)" } }, "required": ["harness", "prompt"] }),
            call: |a| {
                let mut o = serde_json::Map::new();
                o.insert("harness".into(), json!(s(a, "harness")));
                o.insert("prompt".into(), json!(s(a, "prompt")));
                for k in ["role", "model", "effort", "cwd"] {
                    if a.get(k).is_some_and(super::mcpconf::truthy) {
                        o.insert(k.into(), json!(s(a, k)));
                    }
                }
                ("delegate".into(), Value::Object(o).to_string())
            } },
        Tool { name: "delegate_status",
            description: "Check the status of a delegated subagent by id, or list all delegates of this chat when id is omitted.",
            schema: json!({ "type": "object", "properties": {
                "id": { "type": "string", "description": "Optional delegate id (omit to list all delegates)" } } }),
            call: |a| {
                let mut o = serde_json::Map::new();
                if a.get("id").is_some_and(super::mcpconf::truthy) {
                    o.insert("id".into(), json!(s(a, "id")));
                }
                ("delegate_status".into(), Value::Object(o).to_string())
            } },
        Tool { name: "delegate_result",
            description: "Read the full saved answer (or latest streaming reply) of a delegated subagent by id.",
            schema: json!({ "type": "object", "properties": {
                "id": { "type": "string", "description": "Delegate id" } }, "required": ["id"] }),
            call: |a| ("delegate_result".into(), json!({ "id": s(a, "id") }).to_string()) },
        Tool { name: "delegate_wait",
            description: "Wait for a delegated subagent to finish and return its full answer, with an optional timeout in seconds.",
            schema: json!({ "type": "object", "properties": {
                "id": { "type": "string", "description": "Delegate id" },
                "timeout": { "type": "integer", "description": "Optional timeout in seconds (default 600)" } }, "required": ["id"] }),
            call: |a| {
                let mut o = serde_json::Map::new();
                o.insert("id".into(), json!(s(a, "id")));
                if let Some(t) = a.get("timeout").and_then(Value::as_u64) {
                    o.insert("timeout".into(), json!(t));
                }
                ("delegate_wait".into(), Value::Object(o).to_string())
            } },
    ]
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

/// The `initialize` answer: the protocol version of the client when it names one.
pub fn initialize_result(params: &Value) -> Value {
    json!({
        "protocolVersion": params.get("protocolVersion").filter(|v| super::mcpconf::truthy(v)).cloned().unwrap_or(json!("2025-06-18")),
        "capabilities": { "tools": {} },
        "serverInfo": { "name": "mtty-phone", "version": "1" },
        "instructions": "Tools for the Android phone that runs this Linux system (the mtty app).",
    })
}

/// The `tools/list` answer.
pub fn tools_list_result() -> Value {
    json!({ "tools": tools().into_iter().map(|t| json!({ "name": t.name, "description": t.description, "inputSchema": t.schema })).collect::<Vec<_>>() })
}

/// The mtty-api call (command and text) of tool `name` for `params.arguments`. None for an unknown tool.
pub fn tool_call(params: &Value) -> Option<(String, String)> {
    let name = params.get("name").and_then(Value::as_str).unwrap_or("");
    let tool = tools().into_iter().find(|t| t.name == name)?;
    let args = params.get("arguments").filter(|v| super::mcpconf::truthy(v)).cloned().unwrap_or(json!({}));
    Some((tool.call)(&args))
}

/// The error of a `tools/call` for a tool that does not exist.
pub fn unknown_tool(params: &Value) -> String {
    format!("Unknown tool: {}", jstr_nullish(params.get("name")))
}

/// The `tools/call` answer for the result `r` ({ok, text?, data?, error?}) of the mtty-api call.
pub fn call_result(r: &Value) -> Value {
    let ok = r.get("ok").is_some_and(super::mcpconf::truthy);
    let out = if ok {
        match r.get("text") {
            Some(t) if !t.is_null() => super::mcpconf::js_string(t),
            _ => match r.get("data") { Some(d) if super::mcpconf::truthy(d) => d.to_string(), _ => "Done".into() },
        }
    } else {
        r.get("error").filter(|e| super::mcpconf::truthy(e)).map(super::mcpconf::js_string).unwrap_or_else(|| "The call failed".into())
    };
    json!({ "content": [{ "type": "text", "text": out }], "isError": !ok })
}

pub type Api<'a> = &'a (dyn Fn(String, String, String) -> Pin<Box<dyn Future<Output = Value> + Send>> + Sync);

/// Answers one JSON-RPC message. `api(cmd, text, from)` does the mtty-api call and gives {ok, text?, data?, error?}. Returns the
/// answer object, or None for a notification. `agent` keeps the agent name between calls.
pub async fn handle(msg: &Value, api: Api<'_>, agent: &mut String) -> Option<Value> {
    let id = msg.get("id").filter(|v| !v.is_null())?.clone();
    let method = msg.get("method").and_then(Value::as_str).unwrap_or("");
    let params = msg.get("params").cloned().unwrap_or(Value::Null);
    let result = |r: Value| Some(json!({ "jsonrpc": "2.0", "id": id, "result": r }));
    let error = |code: i64, message: String| Some(json!({ "jsonrpc": "2.0", "id": id, "error": { "code": code, "message": message } }));
    match method {
        "initialize" => {
            *agent = agent_name(params.pointer("/clientInfo/name").and_then(Value::as_str).unwrap_or(""));
            result(initialize_result(&params))
        }
        "ping" => result(json!({})),
        "tools/list" => result(tools_list_result()),
        "tools/call" => {
            let Some((cmd, text)) = tool_call(&params) else { return error(-32602, unknown_tool(&params)) };
            let r = api(cmd, text, agent.clone()).await;
            result(call_result(&r))
        }
        _ => error(-32601, format!("Unknown method: {method}")),
    }
}

#[cfg(test)]
mod tests {
    use crate::util::LockExt;
    use super::*;
    use std::sync::{Arc, Mutex};

    fn no_api() -> impl Fn(String, String, String) -> Pin<Box<dyn Future<Output = Value> + Send>> + Sync {
        |_, _, _| Box::pin(async { json!({ "ok": true }) })
    }

    #[tokio::test]
    async fn initialize_names_the_agent_and_tools_list_has_every_tool_with_a_description() {
        let mut agent = String::new();
        let api = no_api();
        let init = handle(&json!({ "jsonrpc": "2.0", "id": 1, "method": "initialize", "params": { "protocolVersion": "2025-06-18", "clientInfo": { "name": "claude-code" } } }), &api, &mut agent).await.unwrap();
        assert_eq!(init["result"]["serverInfo"]["name"], "mtty-phone");
        assert_eq!(agent, "Claude Code");
        let list = handle(&json!({ "jsonrpc": "2.0", "id": 2, "method": "tools/list" }), &api, &mut agent).await.unwrap();
        let l = list["result"]["tools"].as_array().unwrap();
        assert_eq!(l.len(), tools().len());
        for t in l {
            assert!(t["description"].as_str().unwrap().len() > 20, "{}", t["name"]);
        }
        assert!(handle(&json!({ "jsonrpc": "2.0", "method": "notifications/initialized" }), &api, &mut agent).await.is_none());
    }

    #[tokio::test]
    async fn tools_call_maps_arguments_to_the_mtty_api_call_and_passes_the_agent_name() {
        let calls: Arc<Mutex<Vec<(String, String, String)>>> = Arc::new(Mutex::new(vec![]));
        let c = calls.clone();
        let api = move |cmd: String, text: String, from: String| -> Pin<Box<dyn Future<Output = Value> + Send>> {
            c.lock_ok().push((cmd.clone(), text, from));
            Box::pin(async move { if cmd == "location" { json!({ "ok": false, "error": "no access" }) } else { json!({ "ok": true, "text": "yes" }) } })
        };
        let mut agent = "Codex".to_string();
        let call = |id: i64, name: &str, args: Value| json!({ "jsonrpc": "2.0", "id": id, "method": "tools/call", "params": { "name": name, "arguments": args } });
        let r = handle(&call(3, "ask_user", json!({ "question": "Go?" })), &api, &mut agent).await.unwrap();
        assert_eq!(r["result"]["content"], json!([{ "type": "text", "text": "yes" }]));
        let first: Value = serde_json::from_str(&calls.lock_ok()[0].1).unwrap();
        assert_eq!(first, json!({ "kind": "confirm", "question": "Go?", "options": [] }));
        assert_eq!(calls.lock_ok()[0].2, "Codex");
        let loc = handle(&json!({ "jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": { "name": "location" } }), &api, &mut agent).await.unwrap();
        assert_eq!(loc["result"]["isError"], true);
        handle(&call(5, "notify", json!({ "title": "a\nb", "text": "c" })), &api, &mut agent).await.unwrap();
        assert_eq!(calls.lock_ok()[2].1, "a b\nc");
        let bad = handle(&json!({ "jsonrpc": "2.0", "id": 6, "method": "tools/call", "params": { "name": "nope" } }), &api, &mut agent).await.unwrap();
        assert_eq!(bad["error"]["code"], -32602);
        assert_eq!(agent_name("codex-mcp-client"), "Codex");
    }

    #[tokio::test]
    async fn delegate_maps_to_the_delegate_call_that_mttyd_runs_itself() {
        let calls: Arc<Mutex<Vec<(String, String)>>> = Arc::new(Mutex::new(vec![]));
        let c = calls.clone();
        let api = move |cmd: String, text: String, _: String| -> Pin<Box<dyn Future<Output = Value> + Send>> {
            c.lock_ok().push((cmd, text));
            Box::pin(async { json!({ "ok": true, "text": "ok" }) })
        };
        let mut agent = String::new();
        handle(&json!({ "jsonrpc": "2.0", "id": 7, "method": "tools/call", "params": { "name": "delegate", "arguments": { "harness": "codex", "prompt": "hi", "role": "R" } } }), &api, &mut agent).await;
        let c = calls.lock_ok();
        assert_eq!(c[0].0, "delegate");
        assert_eq!(serde_json::from_str::<Value>(&c[0].1).unwrap(), json!({ "harness": "codex", "prompt": "hi", "role": "R" }));
    }
}
