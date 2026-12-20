//! The phone as MCP tools for `mtty-api mcp` (stdio). Port of mcp-phone.mjs. The tool table and the shape of the answers are
//! in `settings::phone` (one copy, also served over `POST /mcp`); this file is the blocking JSON-RPC loop of the stdio server.

use crate::util::LockExt;
use crate::settings::phone::{agent_name, call_result, initialize_result, tool_call, tools_list_result, unknown_tool};
use serde_json::{Value, json};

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
            *agent.lock_ok() = agent_name(params["clientInfo"].get("name").and_then(Value::as_str).unwrap_or(""));
            result(initialize_result(&params))
        }
        "ping" => result(json!({})),
        "tools/list" => result(tools_list_result()),
        "tools/call" => {
            let Some((cmd, text)) = tool_call(&params) else { return error(-32602, unknown_tool(&params)) };
            let from = agent.lock_ok().clone();
            result(call_result(&api(&cmd, &text, &from)))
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
    fn lists_fourteen_tools_and_initializes() {
        let st = Mutex::new(String::new());
        let r = handle(&json!({ "jsonrpc": "2.0", "id": 1, "method": "initialize", "params": { "clientInfo": { "name": "claude-code" } } }), &api, &st).unwrap();
        assert_eq!(r["result"]["protocolVersion"], "2025-06-18");
        assert_eq!(r["result"]["serverInfo"]["name"], "mtty-phone");
        let l = handle(&json!({ "jsonrpc": "2.0", "id": 2, "method": "tools/list" }), &api, &st).unwrap();
        assert_eq!(l["result"]["tools"].as_array().unwrap().len(), 14);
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
        let call = |name: &str, a: Value| tool_call(&json!({ "name": name, "arguments": a }));
        assert_eq!(call("share", json!({ "path": "/a" })).unwrap(), ("share".into(), "/a".into()));
        assert_eq!(call("share", json!({ "text": "t" })).unwrap(), ("share-text".into(), "t".into()));
        let (c, t) = call("delegate", json!({ "harness": "claude", "prompt": "p", "role": "R" })).unwrap();
        assert_eq!(c, "delegate");
        assert_eq!(t, r#"{"harness":"claude","prompt":"p","role":"R"}"#);
        assert_eq!(call("delegate_status", json!({})).unwrap(), ("delegate_status".into(), "{}".into()));
        assert_eq!(call("delegate_status", json!({ "id": "del-1" })).unwrap(), ("delegate_status".into(), r#"{"id":"del-1"}"#.into()));
        assert_eq!(call("delegate_result", json!({ "id": "del-1" })).unwrap(), ("delegate_result".into(), r#"{"id":"del-1"}"#.into()));
        assert_eq!(call("delegate_wait", json!({ "id": "del-1" })).unwrap(), ("delegate_wait".into(), r#"{"id":"del-1"}"#.into()));
        assert_eq!(call("delegate_wait", json!({ "id": "del-1", "timeout": 30 })).unwrap(), ("delegate_wait".into(), r#"{"id":"del-1","timeout":30}"#.into()));
    }
}
