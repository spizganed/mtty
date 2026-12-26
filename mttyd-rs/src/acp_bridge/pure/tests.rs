//! The pure tests of acp-bridge.test.js.

use super::*;
use crate::acp_bridge::presets::{SpawnIo, agent_spawn};
use std::collections::HashMap;
use std::path::Path;

fn t(name: &str, input: Value) -> ToolUse {
    ToolUse { name: name.into(), input }
}

#[test]
fn tool_of_and_result_text_map_acp_tool_calls() {
    assert_eq!(tool_of(&json!({ "kind": "execute", "rawInput": { "CommandLine": "ls" } })), t("Bash", json!({ "command": "ls" })));
    assert_eq!(tool_of(&json!({ "kind": "edit", "locations": [{ "path": "/a" }], "rawInput": { "Content": "x" } })), t("Write", json!({ "file_path": "/a", "content": "x" })));
    // The first event of an Antigravity edit has only the path: no empty Write before the diff arrives.
    assert_eq!(tool_of(&json!({ "kind": "edit", "locations": [{ "path": "/a" }], "rawInput": {} })), t("Edit", json!({ "file_path": "/a" })));
    assert_eq!(result_text(&json!({ "rawOutput": { "output": "Command exited with code 0.\n\nCommand output:\nhi" } })), "hi");
}

#[test]
fn antigravity_shows_its_checklist_and_its_web_search_as_such() {
    let c = json!({ "name": "update_steps", "kind": "other", "rawInput": { "steps": [{ "status": "done", "title": "Build" }, { "status": "in_progress", "title": "Test" }, { "status": "x", "title": "Ship" }] } });
    assert_eq!(json!(plan_todos(&agy_steps(&c).unwrap())), json!([{ "content": "Build", "status": "completed" }, { "content": "Test", "status": "in_progress" }, { "content": "Ship", "status": "pending" }]));
    assert!(agy_steps(&json!({ "name": "update_steps", "rawInput": {} })).is_none());
    assert_eq!(tool_of(&json!({ "name": "search_web", "kind": "search", "rawInput": { "query": "cats", "domain": "a.b" } })), t("WebSearch", json!({ "query": "cats" })));
    assert_eq!(tool_of(&json!({ "kind": "search", "rawInput": { "query": "x" }, "title": "Find x" })).name, "Grep");
}

#[test]
fn edit_calls_of_each_agent_become_edit_write_or_multiedit() {
    assert_eq!(tool_of(&json!({ "kind": "edit", "locations": [{ "path": "/a" }], "content": [{ "type": "diff", "path": "/a", "oldText": "a\nb", "newText": "a\nc" }] })),
        t("Edit", json!({ "file_path": "/a", "old_string": "a\nb", "new_string": "a\nc" })));
    assert_eq!(tool_of(&json!({ "kind": "edit", "content": [{ "type": "diff", "path": "/n", "oldText": null, "newText": "hi" }] })), t("Write", json!({ "file_path": "/n", "content": "hi" })));
    assert_eq!(tool_of(&json!({ "kind": "edit", "rawInput": { "AbsolutePath": "/g", "TargetContent": "foo", "ReplacementContent": "bar" } })),
        t("Edit", json!({ "file_path": "/g", "old_string": "foo", "new_string": "bar" })));
    assert_eq!(tool_of(&json!({ "kind": "edit", "rawInput": { "filePath": "x", "path": "/o", "oldString": "p", "newString": "q" } })),
        t("Edit", json!({ "file_path": "/o", "old_string": "p", "new_string": "q" })));
    assert_eq!(tool_of(&json!({ "kind": "edit", "rawInput": { "path": "/c", "old_string": "p", "new_string": "q" } })),
        t("Edit", json!({ "file_path": "/c", "old_string": "p", "new_string": "q" })));
    assert_eq!(tool_of(&json!({ "kind": "edit", "content": [{ "type": "diff", "path": "/m", "oldText": "a", "newText": "b" }, { "type": "diff", "path": "/m", "oldText": "c", "newText": "d" }] })),
        t("MultiEdit", json!({ "file_path": "/m", "edits": [{ "old_string": "a", "new_string": "b" }, { "old_string": "c", "new_string": "d" }] })));
    assert_eq!(tool_of(&json!({ "kind": "other", "content": [{ "type": "diff", "path": "/z", "oldText": "a", "newText": "b" }] })).name, "Edit");
}

#[test]
fn a_failed_turn_of_hermes_shows_its_reason() {
    let e = "Internal error: admitted_turn_failed";
    assert_eq!(failed_turn_text("Internal error: x", "y"), "Internal error: x");
    assert_eq!(failed_turn_text(e, "Rate limited: HTTP 429\n\nTry later"), "Rate limited: HTTP 429");
    assert!(failed_turn_text(e, "Billing or credits exhausted: HTTP 402: no\n\nmore").starts_with("This model costs more than the credit"));
    assert!(failed_turn_text(e, " ").contains("errors.log"));
}

#[test]
fn acp_error_text_adds_the_reason_in_data() {
    assert_eq!(acp_error_text(&json!({ "code": -32603, "message": "Internal error", "data": { "details": "unknown_execution: send /discard x" } })), "Internal error: unknown_execution: send /discard x");
    assert_eq!(acp_error_text(&json!({ "message": "Bad", "data": "why" })), "Bad: why");
    assert_eq!(acp_error_text(&json!({ "message": "Authentication required" })), "Authentication required");
    assert_eq!(acp_error_text(&json!({ "message": "no key: x", "data": { "message": "no key: x" } })), "no key: x");
}

#[test]
fn deepseek_model_option_tool_names_and_text_results() {
    let v = "[\"amd-tokenlab\",\"DeepSeek-V4.1-Flash\"]";
    let o = model_option(&json!([{ "id": "model", "category": "model", "type": "select", "currentValue": v, "options": [{ "group": "amd-tokenlab", "name": "AMD Token Lab", "options": [{ "value": v, "name": "DeepSeek V4.1 Flash" }] }] }])).unwrap();
    assert_eq!(o, ModelOpt { id: "model".into(), current: "amd-tokenlab/DeepSeek-V4.1-Flash".into(),
        models: vec![json!({ "modelId": "amd-tokenlab/DeepSeek-V4.1-Flash", "value": v, "name": "AMD Token Lab · DeepSeek V4.1 Flash" })] });
    assert!(model_option(&json!([])).is_none());
    assert_eq!(tool_of(&json!({ "kind": "other", "title": "bash", "rawInput": { "command": "echo hi" } })), t("Bash", json!({ "command": "echo hi" })));
    assert_eq!(tool_of(&json!({ "kind": "other", "title": "read", "rawInput": { "path": "/a" } })).input["file_path"], "/a");
    assert_eq!(result_text(&json!({ "status": "completed", "content": [{ "type": "content", "content": { "type": "text", "text": "hi\n" } }] })), "hi");
}

#[test]
fn tool_step_merges_updates_and_writes_a_tool_use_only_when_the_input_changes() {
    let a = tool_step(None, &json!({ "toolCallId": "t1", "kind": "execute", "status": "pending" }), 0);
    assert!(a.use_.is_some() && !a.done);
    let b = tool_step(Some(&a.call), &json!({ "toolCallId": "t1", "status": "in_progress" }), 0);
    assert!(b.use_.is_none());
    let c = tool_step(Some(&b.call), &json!({ "toolCallId": "t1", "rawInput": { "command": "ls" }, "status": "completed" }), 0);
    assert!(c.use_.is_some() && c.done);
}

#[test]
fn permission_pick_always_picks_allow_always() {
    let options = vec![json!({ "kind": "allow_once", "optionId": "o" }), json!({ "kind": "allow_always", "optionId": "a" }), json!({ "kind": "reject_once", "optionId": "r" })];
    assert_eq!(permission_pick(&options, &json!({ "behavior": "allow", "updatedPermissions": [{}] })).unwrap()["optionId"], "a");
    assert_eq!(permission_pick(&options, &json!({ "behavior": "allow" })).unwrap()["optionId"], "o");
    assert_eq!(permission_pick(&options, &json!({ "behavior": "deny" })).unwrap()["optionId"], "r");
}

#[test]
fn permission_pick_enforces_strict_polarity() {
    let allow_only = vec![json!({ "kind": "allow_always", "optionId": "a" }), json!({ "kind": "allow_once", "optionId": "o" })];
    assert_eq!(permission_pick(&allow_only, &json!({ "behavior": "allow" })).unwrap()["optionId"], "o");
    assert!(permission_pick(&allow_only, &json!({ "behavior": "deny" })).is_none(), "deny must not fall back to an allow option");

    let reject_only = vec![json!({ "kind": "reject_always", "optionId": "ra" })];
    assert!(permission_pick(&reject_only, &json!({ "behavior": "allow" })).is_none(), "allow must not fall back to a reject option");
    assert_eq!(permission_pick(&reject_only, &json!({ "behavior": "deny" })).unwrap()["optionId"], "ra");

    // Reordered: reject first, allow_always last, no allow_once.
    let reordered = vec![json!({ "kind": "reject_once", "optionId": "r" }), json!({ "kind": "allow_always", "optionId": "a" })];
    assert_eq!(permission_pick(&reordered, &json!({ "behavior": "allow" })).unwrap()["optionId"], "a");
    assert_eq!(permission_pick(&reordered, &json!({ "behavior": "deny" })).unwrap()["optionId"], "r");

    // Unknown/non-matching kinds return None for both polarities.
    let unknown = vec![json!({ "kind": "other", "optionId": "x" })];
    assert!(permission_pick(&unknown, &json!({ "behavior": "allow" })).is_none());
    assert!(permission_pick(&unknown, &json!({ "behavior": "deny" })).is_none());
}

#[test]
fn redact_tokens_scrubs_bearer_and_api_keys() {
    assert_eq!(redact_tokens("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload"), "Authorization: Bearer [REDACTED]");
    assert_eq!(redact_tokens("bad key sk-ant-api03-abcdef1234567890"), "bad key [REDACTED]");
    assert_eq!(redact_tokens("api_key=supersecretvalue123 done"), "api_key=[REDACTED] done");
    assert_eq!(redact_tokens("plain stderr message"), "plain stderr message");
}

#[test]
fn command_hints_drops_the_slash_and_nameless_entries() {
    assert_eq!(command_hints(&json!([{ "name": "/help", "description": "x" }, {}])), [json!({ "name": "help", "description": "x" })]);
}

#[test]
fn the_replay_of_a_resumed_chat_becomes_transcript_lines() {
    let line = |ty: &str, m: Value| json!({ "type": ty, "message": m });
    let lines = replay_lines(&[
        json!({ "sessionUpdate": "user_message_chunk", "content": { "text": "list " } }), json!({ "sessionUpdate": "user_message_chunk", "content": { "text": "files" } }),
        json!({ "sessionUpdate": "agent_thought_chunk", "content": { "text": "plan" } }),
        json!({ "sessionUpdate": "tool_call", "toolCallId": "t1", "kind": "execute", "rawInput": { "command": "ls" }, "status": "in_progress" }),
        json!({ "sessionUpdate": "tool_call_update", "toolCallId": "t1", "status": "completed", "rawOutput": { "output": "a.txt" } }),
        json!({ "sessionUpdate": "agent_message_chunk", "content": { "text": "One file." } }),
        json!({ "sessionUpdate": "session_info_update" }),
    ], &line);
    let got: Vec<(String, String)> = lines.iter().map(|l| (l["type"].as_str().unwrap().into(), l["message"]["content"].as_str().map(str::to_string).unwrap_or_else(|| l["message"]["content"][0]["type"].as_str().unwrap().into()))).collect();
    let want: Vec<(String, String)> = [("user", "list files"), ("assistant", "thinking"), ("assistant", "tool_use"), ("user", "tool_result"), ("assistant", "text")].iter().map(|(a, b)| (a.to_string(), b.to_string())).collect();
    assert_eq!(got, want);
    assert_eq!(lines[3]["message"]["content"][0]["content"], "a.txt");
}

#[test]
fn modes_and_thinking_levels_pure_maps() {
    let m = modes_of(&json!({ "modes": { "currentModeId": "default", "availableModes": [{ "id": "default" }, { "id": "accept-edits" }, { "id": "plan" }] } })).unwrap();
    assert_eq!(m, Modes { config: None, current: Some("default".into()), ids: vec!["default".into(), "accept-edits".into(), "plan".into()] });
    assert_eq!(acp_mode("acceptEdits", Some(&m)).as_deref(), Some("accept-edits"));
    assert_eq!(acp_mode("manual", Some(&m)).as_deref(), Some("default"));
    assert_eq!(acp_mode("auto", Some(&m)), None, "a mode the agent has not");
    assert_eq!(acp_mode("plan", None), None);
    assert_eq!(app_mode("accept-edits"), "acceptEdits");
    assert_eq!(app_mode("something"), "default");
    let c = modes_of(&json!({ "configOptions": [{ "id": "mode", "category": "mode", "type": "select", "currentValue": "ask", "options": [{ "value": "ask" }, { "value": "plan" }] }] })).unwrap();
    assert_eq!(c, Modes { config: Some("mode".into()), current: Some("ask".into()), ids: vec!["ask".into(), "plan".into()] });
    assert!(modes_of(&json!({})).is_none());
    let e = effort_option(&json!([{ "id": "thought_level", "category": "thought_level", "type": "select", "currentValue": "high", "options": [{ "value": "low" }, { "value": "medium" }, { "value": "high" }] }])).unwrap();
    assert_eq!(e, EffortOpt { id: "thought_level".into(), current: Some("high".into()), values: vec!["low".into(), "medium".into(), "high".into()] });
    assert_eq!(effort_value("medium", Some(&e)).as_deref(), Some("medium"));
    assert_eq!(effort_value("max", Some(&e)).as_deref(), Some("high"));
    assert_eq!(effort_value("minimal", Some(&e)).as_deref(), Some("low"));
    assert_eq!(effort_value("weird", Some(&e)), None);
    assert_eq!(effort_value("low", None), None);
    assert!(effort_option(&json!([])).is_none());
}

#[test]
fn agy_questions_and_answer_text() {
    let call = json!({ "name": "ask_question", "title": "Run ask_question", "kind": "other", "rawInput": { "questions": [{ "is_multi_select": true, "options": ["A", { "label": "B" }, "", 3], "question": " Pick? " }, { "question": "" }] } });
    let qs = agy_questions(&call).unwrap();
    assert_eq!(qs, json!([{ "question": "Pick?", "header": "", "multiSelect": true, "options": [{ "label": "A", "description": "" }, { "label": "B", "description": "" }] }]));
    assert_eq!(tool_of(&call), t("AskUserQuestion", json!({ "questions": qs })));
    assert!(agy_questions(&json!({ "name": "ask_question", "rawInput": {} })).is_none());
    assert!(agy_questions(&json!({ "name": "run_command", "rawInput": { "questions": [{ "question": "x" }] } })).is_none());
    assert_eq!(answer_text(&qs, &json!({ "Pick?": ["A", "B"] })), "Pick? A, B");
    assert_eq!(answer_text(&qs, &json!({})), "Pick? (no answer)");
}

#[test]
fn agy_plan_needs_request_feedback() {
    assert_eq!(agy_plan(&json!({ "rawInput": { "ArtifactMetadata": { "RequestFeedback": true }, "Content": "# P" } })).as_deref(), Some("# P"));
    assert_eq!(agy_plan(&json!({ "rawInput": { "ArtifactMetadata": { "RequestFeedback": false }, "Content": "# P" } })), None);
    assert_eq!(agy_plan(&json!({ "rawInput": { "Content": "# P" } })), None);
}

#[test]
fn windows_of_and_grok_context_used() {
    assert_eq!(windows_of(&json!([{ "modelId": "grok-4.7", "_meta": { "totalContextTokens": 256000 } }, { "modelId": "x" }])), [("grok-4.7".to_string(), 256000.0)]);
    assert_eq!(grok_context_used(&json!({ "sessionUpdate": "response_completed", "usage": { "input_tokens": 184, "output_tokens": 59, "cache_read_input_tokens": 18688, "cache_creation_input_tokens": 0 } })), Some(18872.0));
    assert_eq!(grok_context_used(&json!({ "sessionUpdate": "turn_completed" })), None);
}

#[test]
fn saved_windows_reads_the_models_file() {
    assert_eq!(saved_windows(&json!([{ "id": "a", "contextWindow": 1000000.0 }, { "id": "b" }, { "id": "c", "contextWindow": 0 }])), [("a".to_string(), 1000000.0)]);
    assert!(saved_windows(&json!({})).is_empty());
}

#[test]
fn acp_mcp_servers_makes_stdio_servers() {
    let which = |c: &str| format!("/bin/{c}");
    assert_eq!(acp_mcp_servers(&json!({ "mcpServers": { "browser": { "command": "mtty-browser", "args": ["mcp"] }, "bad": {}, "k": { "command": "/x", "env": { "A": 1 } } } }), &which),
        [json!({ "name": "browser", "command": "/bin/mtty-browser", "args": ["mcp"], "env": [] }), json!({ "name": "k", "command": "/bin//x", "args": [], "env": [{ "name": "A", "value": "1" }] })]);
    assert!(acp_mcp_servers(&Value::Null, &which).is_empty());
}

#[test]
fn prompt_of_gives_an_attached_file_as_text_or_link() {
    let content = json!([{ "type": "text", "text": "see @/p/a.txt and @/p/bin.dat and @/p/none and mail@x.y" }]);
    let read_text = |p: &str| match p { "/p/a.txt" => FileText::Text("hello".into()), "/p/bin.dat" => FileText::Skip, _ => FileText::Missing };
    let no = |_: &str| None;
    let got = prompt_of(&content, &json!({ "embeddedContext": true }), &no, &read_text);
    assert_eq!(got[1..], [
        json!({ "type": "resource", "resource": { "uri": "file:///p/a.txt", "mimeType": "text/plain", "text": "hello" } }),
        json!({ "type": "resource_link", "uri": "file:///p/bin.dat", "name": "bin.dat" }),
    ]);
    let got = prompt_of(&content, &json!({}), &no, &read_text);
    assert_eq!(got[1..].iter().map(|b| b["type"].clone()).collect::<Vec<_>>(), ["resource_link", "resource_link"]);
}

#[test]
fn with_http_phone_only_for_an_agent_with_http_mcp() {
    let list = vec![json!({ "name": "phone", "command": "/usr/local/bin/mtty-api", "args": ["mcp"], "env": [] }), json!({ "name": "browser", "command": "b", "args": [], "env": [] })];
    let phone = json!({ "url": "http://127.0.0.1:8767/mcp", "headers": { "X-Mtty-Token": "t", "X-Mtty-Session": "s" } });
    assert_eq!(with_http_phone(&list, false, Some(&phone)), list);
    assert_eq!(with_http_phone(&list, true, None), list);
    let r = with_http_phone(&list, true, Some(&phone));
    assert_eq!(r[0], json!({ "type": "http", "name": "phone", "url": phone["url"], "headers": [{ "name": "X-Mtty-Token", "value": "t" }, { "name": "X-Mtty-Session", "value": "s" }] }));
    assert_eq!(r[1], list[1]);
}

#[test]
fn bg_task_is_a_background_shell_card() {
    let out = "Tool is running as a background task with task id: c1/task-353\nTask Description: gradle\nTask logs are available at: file:///root/.gemini/x/tasks/task-353.log\nLog output:\nhi";
    let first = tool_step(None, &json!({ "toolCallId": "t1", "name": "run_command", "kind": "execute", "status": "in_progress", "rawInput": { "CommandLine": "gradle build", "toolSummary": "Build", "WaitMsBeforeAsync": 10000 } }), 0);
    assert_eq!(first.use_, Some(t("Bash", json!({ "command": "gradle build", "description": "Build" }))));
    let done = tool_step(Some(&first.call), &json!({ "toolCallId": "t1", "status": "completed", "rawOutput": { "output": out } }), 0);
    assert_eq!(bg_task(&done.call), Some(("c1/task-353".into(), Some("/root/.gemini/x/tasks/task-353.log".into()))));
    assert_eq!(done.use_.unwrap().input["run_in_background"], true);
    assert_eq!(result_text(&done.call), "Command running in background with ID: c1/task-353. Output is being written to: /root/.gemini/x/tasks/task-353.log");
    assert_eq!(bg_task(&json!({ "kind": "execute", "rawOutput": { "output": "Command exited with code 0.\n\nCommand output:\nhi" } })), None);
}

#[test]
fn schedule_is_a_job_card_and_manage_task_is_bashoutput_or_killshell() {
    let now = 1_000_000;
    let s = tool_step(None, &json!({ "toolCallId": "s1", "name": "schedule", "kind": "other", "status": "in_progress", "rawInput": { "DurationSeconds": 180, "Prompt": "check it" } }), now);
    assert_eq!(s.use_, Some(t("CronCreate", json!({ "prompt": "check it", "recurring": false, "after": "3 min", "next": (now + 180_000).to_string() }))));
    let done = tool_step(Some(&s.call), &json!({ "toolCallId": "s1", "status": "completed", "rawOutput": { "output": "Tool is running as a background task with task id: c1/task-263\nTask Description: Timer: 3m" } }), now + 5);
    assert_eq!(agy_job(&done.call), Some(Job { id: "task263".into(), next: now + 180_000, cron: None, after: Some("3 min".into()) }));
    assert_eq!(result_text(&done.call), "Scheduled one-shot job task263 (After 3 min)");
    let rec = tool_step(None, &json!({ "toolCallId": "s2", "name": "schedule", "kind": "other", "status": "completed", "rawInput": { "CronExpression": "*/5 * * * *", "Prompt": "poll it" }, "rawOutput": { "output": "Tool is running as a background task with task id: c1/task-264\nTask Description: Cron" } }), now);
    assert_eq!(rec.use_, Some(t("CronCreate", json!({ "prompt": "poll it", "cron": "*/5 * * * *", "recurring": true }))));
    assert_eq!(agy_job(&rec.call), Some(Job { id: "task264".into(), next: 0, cron: Some("*/5 * * * *".into()), after: None }));
    assert_eq!(result_text(&rec.call), "Scheduled recurring job task264 (*/5 * * * *)");
    assert_eq!(tool_of(&json!({ "name": "manage_task", "kind": "other", "rawInput": { "Action": "status", "TaskId": "c1/task-353" } })), t("BashOutput", json!({ "bash_id": "c1/task-353" })));
    assert_eq!(tool_of(&json!({ "name": "manage_task", "kind": "other", "rawInput": { "Action": "kill", "TaskId": "c1/task-353" } })), t("KillShell", json!({ "shell_id": "c1/task-353" })));
}

#[test]
fn is_plan_toggle_matches_the_enter_and_leave_calls() {
    assert!(is_plan_toggle(&json!({ "title": "Plan: Enter", "rawInput": { "variant": "EnterPlanMode" } })));
    assert!(is_plan_toggle(&json!({ "title": "Plan: Exit", "rawInput": { "variant": "ExitPlanMode" } })));
    assert!(is_plan_toggle(&json!({ "title": "Plan mode entered" })));
    assert!(!is_plan_toggle(&json!({ "title": "Run echo", "rawInput": { "command": "echo" } })));
}

#[test]
fn tail_buffer_keeps_the_newest_bytes() {
    let mut t = TailBuffer::new(10);
    for i in 0..1000 { t.push(format!("{}", i % 10).as_bytes()); }
    assert_eq!(t.text(None), "0123456789");
    assert!(t.truncated());
    assert_eq!(t.text(Some(4)), "6789");
    let mut big = TailBuffer::new(5);
    big.push(b"abcdefghij");
    assert_eq!(big.text(None), "fghij", "a chunk over the limit keeps its end");
    let mut u = TailBuffer::new(100);
    let euro = "€".as_bytes(); // 3 bytes, split over two chunks
    u.push(&euro[..1]);
    u.push(&[&euro[1..], b"x"].concat());
    assert_eq!(u.text(None), "€x", "a character split over two chunks is whole");
    assert!(!u.truncated());
    assert_eq!(TailBuffer::new(4).text(None), "");
    let mut cut = TailBuffer::new(4);
    cut.push("a€".as_bytes());
    assert_eq!(cut.text(Some(2)), "", "a cut inside a character drops the half character");
}

#[test]
fn agent_spawn_gives_program_args_key_files_and_env() {
    let files: HashMap<&str, &str> = [("/h/.config/mtty/omp.env", "GEMINI_API_KEY='k1'\n"), ("/h/.config/mtty/opencode.env", "OPENCODE_API_KEY=k2\n")].into();
    let spawn = |kind: &str, extra: &[(&str, &str)], have: &[&str]| {
        let have: Vec<String> = have.iter().map(|s| s.to_string()).collect();
        let exists = move |p: &Path| have.iter().any(|h| Path::new(h) == p);
        let read = |p: &Path| files.get(p.to_str().unwrap()).map(|s| s.to_string());
        let io = SpawnIo { exists: &exists, read: &read, node: "/node".into() };
        let mut env: HashMap<String, String> = [("HOME".to_string(), "/h".to_string()), ("PATH".to_string(), "/usr/bin".to_string())].into();
        for (k, v) in extra { env.insert((*k).into(), (*v).into()); }
        agent_spawn(kind, &env, &io).unwrap()
    };
    let get = |s: &crate::acp_bridge::presets::Spawn, k: &str| s.env.iter().find(|(x, _)| x == k).map(|(_, v)| v.clone());
    let grok = spawn("grok", &[], &[]);
    assert_eq!((grok.command.as_str(), grok.args.clone()), ("grok", vec!["agent".to_string(), "stdio".to_string()]));
    assert_eq!(get(&grok, "GEMINI_API_KEY").as_deref(), Some("k1"));
    assert_eq!(get(&grok, "OPENCODE_API_KEY").as_deref(), Some("k2"));
    assert_eq!(get(&grok, "PATH").as_deref(), Some("/h/.local/bin:/usr/bin"));
    let agy = spawn("antigravity", &[], &["/h/.config/mtty/agy.sh"]);
    assert_eq!((agy.command.as_str(), agy.args.clone(), get(&agy, "MTTY_AGY_TRUST").as_deref()), ("sh", vec!["/h/.config/mtty/agy.sh".to_string(), "acp".to_string()], Some("1")));
    assert_eq!(spawn("antigravity", &[], &[]).command, "agy", "no script: the program");
    let main = "/h/.local/lib/node_modules/@agentclientprotocol/codex-acp/dist/index.js";
    let codex = spawn("codex", &[], &[main]);
    assert_eq!((codex.command.as_str(), codex.args.clone()), ("/node", vec![main.to_string()]), "codex-acp runs through node, no npx");
    assert_eq!(get(&codex, "CODEX_PATH").as_deref(), Some("/h/.local/bin/codex"));
    assert_eq!(get(&codex, "INITIAL_AGENT_MODE").as_deref(), Some("agent-full-access"));
    assert_eq!(get(&codex, "GEMINI_API_KEY"), None, "Codex loads no key file");
    let oc = spawn("opencode", &[], &[]);
    assert_eq!((oc.command.as_str(), oc.args.clone(), get(&oc, "PATH").as_deref()), ("opencode", vec!["acp".to_string()], Some("/h/.opencode/bin:/h/.local/bin:/usr/bin")));
    assert_eq!(get(&spawn("deepseek", &[], &[]), "DSH_PERMISSION_MODE").as_deref(), Some("danger-full-access"));
    let own = spawn("hermes", &[("MTTY_AGY_COMMAND", "/x/fake.mjs"), ("MTTY_AGY_ARGS", "acp --name \"two words\" 'it''s' a\\ b")], &[]);
    assert_eq!((own.command.as_str(), own.args), ("/node", ["/x/fake.mjs", "acp", "--name", "two words", "its", "a b"].map(String::from).to_vec()));
    assert!(spawn("cursor", &[("MTTY_AGY_ARGS", "")], &[]).args.is_empty(), "an empty MTTY_AGY_ARGS is no arguments");
    assert_eq!(spawn("nobody", &[], &[]).command, "agy", "an unknown kind is Antigravity");
}

#[test]
fn plan_option_and_row_modes() {
    let opts = json!([{ "id": "collaboration_mode", "category": "collaboration_mode", "type": "select", "currentValue": "default", "options": [{ "value": "default" }, { "value": "plan" }] }]);
    assert_eq!(plan_option_of(&opts, Some("collaboration_mode")), Some(PlanOpt { id: "collaboration_mode".into(), current: Some("default".into()), values: vec!["default".into(), "plan".into()] }));
    assert_eq!(plan_option_of(&opts, None), None);
    let one = json!([{ "id": "collaboration_mode", "category": "collaboration_mode", "type": "select", "currentValue": "default", "options": [{ "value": "default" }] }]);
    assert_eq!(plan_option_of(&one, Some("collaboration_mode")), None);
    let oc = modes_of(&json!({ "configOptions": [{ "id": "mode", "category": "mode", "type": "select", "currentValue": "build", "options": [{ "value": "build" }, { "value": "plan" }] }] }));
    let alias = [("default", "build"), ("manual", "build")];
    assert_eq!(row_mode("default", oc.as_ref(), &alias).as_deref(), Some("build"));
    assert_eq!(row_mode("manual", oc.as_ref(), &alias).as_deref(), Some("build"));
    assert_eq!(row_mode("plan", oc.as_ref(), &alias).as_deref(), Some("plan"));
    assert_eq!(row_mode("auto", oc.as_ref(), &alias), None);
}

#[test]
fn split_model_effort_and_catalog() {
    let models = [json!({ "modelId": "gemini-4-neon" })];
    assert_eq!(split_model_effort("gemini-4-neon-high", &models), (Some("gemini-4-neon".into()), Some("high".into())));
    assert_eq!(split_model_effort("gemini-4-neon", &models), (Some("gemini-4-neon".into()), None));
    let c = acp_model_catalog(&json!({ "models": { "currentModelId": "m-low", "availableModels": [{ "modelId": "m-low", "name": "M Low" }] } }));
    assert_eq!((c.current.as_deref(), c.models.len(), c.model_config), (Some("m-low"), 1, None));
}
