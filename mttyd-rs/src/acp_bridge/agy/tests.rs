//! The tests of agy.test.js and agy-subagents.test.js.

use super::*;
use serde_json::json;

fn tmp(prefix: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("{prefix}{}", &crate::acp_bridge::jsx::uuid4()[..8]));
    std::fs::create_dir_all(&d).unwrap();
    d
}

fn kinds(items: &[Value]) -> Vec<String> {
    items.iter().map(|i| i["kind"].as_str().unwrap().to_string()).collect()
}

fn fixture() -> String {
    let rel = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../mttyd/fixtures/agy/plan-transcript.jsonl");
    let p = if rel.exists() { rel } else { PathBuf::from("/root/projects/mtty/mtty/mttyd/fixtures/agy/plan-transcript.jsonl") };
    std::fs::read_to_string(p).unwrap()
}

#[test]
fn an_antigravity_terminal_chat_pairs_results_with_calls() {
    let mut r = agy_transcript(false);
    let items: Vec<Value> = fixture().split('\n').filter(|l| !l.is_empty()).flat_map(|l| r.feed(l)).collect();
    assert_eq!(kinds(&items), ["user", "tool", "result", "text", "user", "tool", "tool", "tool", "result", "result", "result", "text"]);
    assert_eq!(items[4]["text"], "I approve the plan. Go ahead.", "the metadata of agy is cut away");
    let by_id: HashMap<String, &Value> = items.iter().filter(|i| i["kind"] == "tool").map(|i| (i["id"].as_str().unwrap().to_string(), i)).collect();
    let names: Vec<&str> = items.iter().filter(|i| i["kind"] == "result").map(|i| by_id[i["tool"].as_str().unwrap()]["name"].as_str().unwrap()).collect();
    assert_eq!(names, ["Write", "Write", "Bash", "Write"]);
    let bash = items.iter().find(|i| i["kind"] == "result" && by_id[i["tool"].as_str().unwrap()]["name"] == "Bash").unwrap();
    assert_eq!(bash["text"], "hi", "the command frame is cut away");
    let ids: std::collections::HashSet<&str> = items.iter().map(|i| i["id"].as_str().unwrap()).collect();
    assert_eq!(ids.len(), items.len());
}

use std::collections::HashMap;

#[test]
fn failed_commands_errors_images_task_messages_and_bad_lines() {
    let l = |o: Value| o.to_string();
    let mut r = agy_transcript(false);
    let lines = [
        "nope".to_string(), l(json!({ "type": "USER_INPUT" })),
        l(json!({ "step_index": 0, "type": "PLANNER_RESPONSE", "tool_calls": [{ "name": "run_command", "args": { "CommandLine": "\"false\"", "toolSummary": "\"Fail\"" } }, { "name": "read_file", "args": { "AbsolutePath": "\"/a.png\"" } }] })),
        l(json!({ "step_index": 1, "type": "GENERIC", "status": "DONE", "content": "Created At: x\nCompleted At: y\nCommand exited with code 1.\n\nCommand output:\nboom" })),
        l(json!({ "step_index": 2, "type": "GENERIC", "status": "DONE", "content": "Showing binary file", "media": [{ "uri": "file:///a%20b.png" }, { "uri": "http://x" }] })),
        l(json!({ "step_index": 3, "type": "GENERIC", "status": "DONE", "content": "no call is open" })),
        l(json!({ "step_index": 4, "type": "ERROR_MESSAGE", "error": { "message": "quota" } })),
        l(json!({ "step_index": 5, "type": "SYSTEM_MESSAGE", "content": "<SYSTEM_MESSAGE>\n[Message] sender=p content=Do it.\n</SYSTEM_MESSAGE>" })),
    ];
    let items: Vec<Value> = lines.iter().flat_map(|x| r.feed(x)).collect();
    assert_eq!(kinds(&items), ["tool", "tool", "result", "result", "error"]);
    assert_eq!(items[0]["input"], json!({ "command": "false", "description": "Fail" }));
    assert_eq!(items[1]["input"]["file_path"], "/a.png");
    assert_eq!([items[2]["error"].clone(), items[2]["text"].clone()], [json!(true), json!("boom")]);
    assert_eq!(items[3]["images"], json!(["/a b.png"]));
    assert_eq!(items[4]["text"], "quota");
    let t = agy_transcript(true).feed(&l(json!({ "step_index": 5, "type": "SYSTEM_MESSAGE", "content": "<SYSTEM_MESSAGE>\n[Message] sender=p content=Do it.\n</SYSTEM_MESSAGE>" })));
    assert_eq!(t.iter().map(|i| i["text"].clone()).collect::<Vec<_>>(), [json!("Do it.")]);
}

#[test]
fn schedule_and_manage_task_map_to_cron_bashoutput_killshell() {
    let mut r = agy_transcript(false);
    let created = "2026-12-02T14:00:00.000Z";
    let items = r.feed(&json!({ "step_index": 0, "type": "PLANNER_RESPONSE", "created_at": created, "tool_calls": [
        { "name": "schedule", "args": { "DurationSeconds": 180, "Prompt": "\"ping\"" } },
        { "name": "schedule", "args": { "CronExpression": "\"*/5 * * * *\"", "Prompt": "\"poll\"" } },
        { "name": "manage_task", "args": { "Action": "\"status\"", "TaskId": "\"c1/task-1\"" } },
        { "name": "manage_task", "args": { "Action": "\"kill\"", "TaskId": "\"c1/task-1\"" } },
    ] }).to_string());
    let next = (parse_date(created).unwrap() + 180_000).to_string();
    let got: Vec<(Value, Value)> = items.iter().map(|i| (i["name"].clone(), i["input"].clone())).collect();
    assert_eq!(got, [
        (json!("CronCreate"), json!({ "prompt": "ping", "recurring": false, "after": "3 min", "next": next })),
        (json!("CronCreate"), json!({ "prompt": "poll", "cron": "*/5 * * * *", "recurring": true })),
        (json!("BashOutput"), json!({ "bash_id": "c1/task-1" })),
        (json!("KillShell"), json!({ "shell_id": "c1/task-1" })),
    ]);
}

fn put(brain: &Path, id: &str, path: &str, text: &str) {
    let f = brain.join(id).join(".system_generated").join(path);
    std::fs::create_dir_all(f.parent().unwrap()).unwrap();
    std::fs::write(f, text).unwrap();
}

fn putj(brain: &Path, id: &str, path: &str, o: Value) {
    put(brain, id, path, &o.to_string());
}

fn lines(v: &[Value]) -> String {
    v.iter().map(|x| format!("{x}\n")).collect()
}

#[test]
fn subagents_role_tool_and_end_and_steps() {
    let brain = tmp("agy-brain-");
    putj(&brain, "p", "subagents/a.json", json!({ "conversationId": "a", "subagentDescriptor": { "typeName": "self", "role": "File Counter" }, "state": "SUBAGENT_STATE_ALIVE" }));
    putj(&brain, "p", "subagents/b.json", json!({ "conversationId": "b", "subagentDescriptor": { "typeName": "self", "role": "Timer" }, "state": "SUBAGENT_STATE_ALIVE" }));
    putj(&brain, "a", "messages/m1.json", json!({ "sender": "p", "recipient": "a", "content": "count", "sourceMetadata": { "tool": { "toolCall": { "id": "call_1", "name": "invoke_subagent" } } } }));
    putj(&brain, "a", "messages/read.json", json!({ "m1": true }));
    putj(&brain, "b", "messages/m2.json", json!({ "sender": "p", "recipient": "b", "content": "wait", "sourceMetadata": { "tool": { "toolCall": { "id": "call_2" } } } }));
    putj(&brain, "p", "messages/m3.json", json!({ "sender": "system", "recipient": "p", "content": "Subagent a has gone idle. This was the subagent's most recent response: 1520 files" }));
    put(&brain, "a", "logs/transcript.jsonl", &lines(&[
        json!({ "step_index": 0, "source": "SYSTEM", "type": "SYSTEM_MESSAGE", "created_at": "2026-11-17T22:43:17Z", "content": "<SYSTEM_MESSAGE>\n[Message] sender=p content=Count the files.\n</SYSTEM_MESSAGE>" }),
        json!({ "step_index": 1, "source": "SYSTEM", "type": "ERROR_MESSAGE", "error": "API error (attempt 1): 429" }),
        json!({ "step_index": 2, "source": "MODEL", "type": "PLANNER_RESPONSE", "thinking": "Plan.", "tool_calls": [{ "name": "run_command", "args": { "CommandLine": "\"find /usr/include | wc -l\"", "toolSummary": "\"Count\"" } }] }),
        json!({ "step_index": 3, "source": "MODEL", "type": "PLANNER_RESPONSE", "content": "1520 files" }),
    ]));
    let mut list = agy_subagents("p", &brain);
    list.sort_by(|x, y| x.id.cmp(&y.id));
    assert_eq!(list, [
        Subagent { id: "a".into(), role: "File Counter".into(), tool: Some("call_1".into()), done: true, result: Some("1520 files".into()), model: None },
        Subagent { id: "b".into(), role: "Timer".into(), tool: Some("call_2".into()), done: false, result: None, model: None },
    ]);
    assert!(agy_subagents("missing", &brain).is_empty());
    assert!(agy_subagents("../x", &brain).is_empty());
    // the steps of a subagent as chat items
    let s = agy_subagent_steps("p", "call_1", &brain).unwrap();
    assert_eq!(s.title, "File Counter");
    assert!(s.done);
    assert_eq!(kinds(&s.items), ["user", "error", "thinking", "tool", "text"]);
    assert_eq!(s.items[0]["text"], "Count the files.");
    assert_eq!([s.items[3]["name"].clone(), s.items[3]["input"]["command"].clone()], [json!("Bash"), json!("find /usr/include | wc -l")]);
    assert!(agy_subagent_steps("p", "call_x", &brain).is_none());
    assert!(agy_transcript(false).feed("not json").is_empty());

    // a terminal subagent, from its start to its message (shapes of agy 1.5.13)
    putj(&brain, "a", "messages/m1.json", json!({ "sender": "p", "recipient": "a", "content": "count" })); // a terminal call has no ACP id
    put(&brain, "p", "logs/transcript.jsonl", &lines(&[
        json!({ "step_index": 0, "source": "MODEL", "type": "PLANNER_RESPONSE", "tool_calls": [{ "name": "invoke_subagent", "args": { "Role": "\"File Counter\"", "Prompt": "\"Count.\"" } }] }),
        json!({ "step_index": 1, "source": "MODEL", "type": "GENERIC", "status": "DONE", "content": "Created the following subagent:\n{\n  \"conversationId\":  \"a\",\n  \"logAbsoluteUri\":  \"file:///x\"\n}" }),
        json!({ "step_index": 2, "source": "SYSTEM", "type": "SYSTEM_MESSAGE", "content": "<SYSTEM_MESSAGE>\n[Message] timestamp=2026-11-20T03:55:04Z sender=a priority=MESSAGE_PRIORITY_HIGH content=1520 files\n</SYSTEM_MESSAGE>" }),
    ]));
    let mut r = agy_transcript(false);
    let items: Vec<Value> = [
        json!({ "step_index": 0, "type": "PLANNER_RESPONSE", "tool_calls": [{ "name": "invoke_subagent", "args": { "Role": "\"File Counter\"" } }] }),
        json!({ "step_index": 1, "type": "GENERIC", "content": "Created the following subagent:\n{ \"conversationId\":  \"a\" }" }),
        json!({ "step_index": 2, "type": "SYSTEM_MESSAGE", "content": "[Message] sender=a content=done" }),
    ].iter().flat_map(|x| r.feed(&x.to_string())).collect();
    assert_eq!(items[0]["name"], "Task");
    assert_eq!([items[1]["running"].clone(), items[1]["child"].clone(), items[1]["tool"].clone()], [json!(true), json!("a"), json!("agy0.0")]);
    assert_eq!([items[2]["kind"].clone(), items[2]["tool"].clone()], [json!("notice"), json!("agy0.0")]);
    let s = agy_subagent_steps("p", "agy0.0", &brain).unwrap();
    assert_eq!(s.title, "File Counter");
    assert!(s.done);
    assert_eq!(s.items[0]["text"], "Count the files.");
    assert!(agy_subagent_steps("p", "agy9.0", &brain).is_none());
}

#[test]
fn agy_end_notice_names_the_call() {
    assert_eq!(agy_end_notice("call_1", "R", Some("a <b>\nc")), "<task-notification><tool-use-id>call_1</tool-use-id><summary>R ended: a ‹b> c</summary></task-notification>");
    assert_eq!(agy_end_notice("call_1", "R", None), "<task-notification><tool-use-id>call_1</tool-use-id><summary>R ended</summary></task-notification>");
}

#[test]
fn agy_1_5_21_direct_sender_and_force_cancel_end_subagents() {
    let b = tmp("agy-brain2-");
    putj(&b, "p", "subagents/s1.json", json!({ "conversationId": "s1", "subagentDescriptor": { "typeName": "research", "role": "Inspector" }, "state": "SUBAGENT_STATE_ALIVE" }));
    putj(&b, "p", "subagents/s2.json", json!({ "conversationId": "s2", "subagentDescriptor": { "typeName": "research", "role": "Stopped" }, "state": "SUBAGENT_STATE_ALIVE" }));
    putj(&b, "s1", "messages/m1.json", json!({ "sender": "p", "recipient": "s1", "timestamp": "2026-12-01T16:18:00Z", "sourceMetadata": { "tool": { "toolCall": { "id": "c1" } } } }));
    putj(&b, "s2", "messages/m1.json", json!({ "sender": "p", "recipient": "s2", "timestamp": "2026-12-01T16:18:00Z", "sourceMetadata": { "tool": { "toolCall": { "id": "c2" } } } }));
    putj(&b, "p", "messages/r1.json", json!({ "sender": "s1", "recipient": "p", "timestamp": "2026-12-01T16:18:30Z", "content": "Summary ready" }));
    putj(&b, "p", "messages/c1.json", json!({ "sender": "system", "recipient": "p", "timestamp": "2026-12-01T16:19:00Z", "content": "[Notice] All your subagents and background tasks have been stopped due to user force cancellation." }));
    let mut list = agy_subagents("p", &b);
    list.sort_by(|x, y| x.id.cmp(&y.id));
    assert!(list[0].done);
    assert_eq!(list[0].result.as_deref(), Some("Summary ready"));
    assert!(list[1].done);
}

#[test]
fn agy_task_ends_reads_end_messages_and_the_notice_names_the_call() {
    let b = tmp("agy-brain3-");
    let msg = |n: &str, content: &str| putj(&b, "chat1", &format!("messages/{n}.json"), json!({ "id": n, "sender": "chat1/task-1", "content": content }));
    msg("a", "Task id \"chat1/task-1\" finished with result:\nCommand exited with code 0.\n\nCommand output:\nok\nLog: file:///x/task-1.log");
    msg("b", "Task id \"chat1/task-2\" finished with result:\nCommand exited with code 2.\n\nCommand output:\nboom\nLog: file:///x/task-2.log");
    msg("c", "Task id \"chat1/task-3\" was canceled with result:\nTool execution was canceled\nLog: file:///x/task-3.log");
    msg("d", "[Notice] All your subagents and background tasks have been stopped due to user force cancellation.");
    let mut ends = agy_task_ends("chat1", &b);
    ends.sort_by(|x, y| x.id.cmp(&y.id));
    assert_eq!(ends.iter().map(|e| (e.id.as_str(), e.status, e.code)).collect::<Vec<_>>(),
        [("*", "stopped", None), ("chat1/task-1", "completed", Some(0)), ("chat1/task-2", "failed", Some(2)), ("chat1/task-3", "stopped", None)]);
    assert_eq!(ends[2].result, "boom");
    let n = agy_task_notice("t9", "make\n-j2", &ends[3]);
    assert!(n.contains("<tool-use-id>t9</tool-use-id><status>stopped</status><summary>Background command \"make -j2\" was stopped</summary>"), "{n}");
    putj(&b, "chat1", "messages/d.json", json!({ "id": "d", "sender": "system", "timestamp": "2026-12-02T14:00:00Z", "content": "[Notice] All your subagents and background tasks have been stopped due to user force cancellation." }));
    assert_eq!(agy_task_ends("chat1", &b).iter().find(|e| e.id == "*").unwrap().at, parse_date("2026-12-02T14:00:00Z"));
    assert!(agy_task_ends("../x", &b).is_empty());
}

#[test]
fn agy_subagents_reads_each_message_file_once() {
    let b = tmp("agy-brain4-");
    putj(&b, "p", "subagents/s1.json", json!({ "conversationId": "s1", "subagentDescriptor": { "role": "R" } }));
    putj(&b, "s1", "messages/m1.json", json!({ "sender": "p", "sourceMetadata": { "tool": { "toolCall": { "id": "c1" } } } }));
    putj(&b, "p", "messages/a.json", json!({ "sender": "system", "content": "hello" }));
    READS.with(|r| *r.borrow_mut() = 0);
    let reads = || READS.with(|r| *r.borrow());
    let first = agy_subagents("p", &b);
    assert_eq!(reads(), 3);
    READS.with(|r| *r.borrow_mut() = 0);
    assert_eq!(agy_subagents("p", &b), first);
    assert_eq!(reads(), 0);
    putj(&b, "p", "messages/z.json", json!({ "sender": "system", "content": "Subagent s1 has gone idle. This was the subagent's most recent response: ok" }));
    let third = agy_subagents("p", &b);
    assert_eq!(reads(), 1);
    assert_eq!((third[0].done, third[0].result.as_deref()), (true, Some("ok")));
}

#[test]
fn usage_json_reads_the_last_json_line() {
    let doc = json!({ "status": "SUCCESS", "command": { "data": { "groups": [{ "name": "Gemini Models", "buckets": [{ "window": "5h", "remaining_fraction": 0.25, "reset_time": "1970-01-01T00:00:00Z", "name": "X Remaining" }] }] } } });
    let r = agy_usage_json(&format!("spinner\n{doc}"));
    assert_eq!(r["ok"], true);
    assert_eq!(r["fiveHour"]["used_percentage"], 75.0);
    assert_eq!(r["groups"][0]["limits"][0]["note"], "Quota available");
    assert_eq!(agy_usage_json("nope")["ok"], false);
}
