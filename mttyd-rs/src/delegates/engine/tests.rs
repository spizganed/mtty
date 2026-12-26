use super::*;
use std::os::unix::fs::PermissionsExt;

fn tmp(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("mtty-del-{name}-{}-{}", std::process::id(), uuid()));
    std::fs::create_dir_all(&d).unwrap();
    d
}

/// The built mttyd (`cargo build`), when it has `pi-bridge`: a delegate runs the bridge as its own process.
fn mttyd_bin() -> Option<PathBuf> {
    let b = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("target/debug/mttyd");
    let out = Command::new(&b).arg("pi-bridge").env_clear().output().ok()?;
    String::from_utf8_lossy(&out.stdout).contains("needs MTTY_PI_SCRIPT").then_some(b)
}

#[test]
fn parse_delegate_bash_extracts_harness_role_model_effort() {
    assert_eq!(
        parse_delegate_bash(r#"mtty-delegate claude --role "Fix parser" --model claude-sonnet-5-5 --effort medium "fix it""#),
        Some(BashDelegate { harness: "claude".into(), role: Some("Fix parser".into()), model: Some("claude-sonnet-5-5".into()), effort: Some("medium".into()) })
    );
    assert_eq!(parse_delegate_bash("ls -la"), None);
    assert_eq!(parse_delegate_bash(r#"mtty-delegate unknown "hi""#), None);
}

#[test]
fn extract_delegate_marker_finds_id_and_harness() {
    assert_eq!(extract_delegate_marker("out [mtty-delegate:del-abc123-ff00aa:claude]\nDone"), Some(("del-abc123-ff00aa".into(), "claude".into())));
    assert_eq!(extract_delegate_marker("nothing"), None);
}

#[test]
fn ids_and_hashes() {
    let id = new_delegate_id();
    assert!(id.starts_with("del-") && safe_id(&id), "{id}");
    // sha1("hello") = aaf4c61d...
    assert_eq!(prompt_hash("  hello \n"), "aaf4c61d");
    assert_eq!(prompt_hash("   "), "");
    assert_eq!(prompt_head("a  b\n c"), "a b c");
    assert_eq!(iso(0), "1970-01-01T00:00:00.000Z");
    assert_eq!(iso(1_764_756_000_123), "2025-12-03T10:00:00.123Z");
}

fn env(pairs: &[(&str, &str)]) -> Vec<(String, String)> {
    pairs.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect()
}

#[test]
fn delegate_command_claude_acp_and_pi() {
    let home = tmp("home");
    let base = CmdOpts { home: Some(home.clone()), ..Default::default() };
    let with = |prompt: &str, f: &dyn Fn(&mut CmdOpts)| {
        let mut o = CmdOpts { prompt: prompt.into(), ..base.clone() };
        f(&mut o);
        o
    };
    let e = env(&[("PATH", "/usr/bin"), ("MTTY_AGY_RESUME", "old"), ("MTTY_AGY_NOTES_ONLY", "1"), ("MTTY_DELEGATE_ID", "del-parent"), ("MTTY_HELPER_DEPTH", "1"), ("KEEP", "1")]);

    let c = delegate_command("claude", &with("hello", &|o| { o.model = Some("claude-sonnet-5-5".into()); o.effort = Some("medium".into()); }), &e).unwrap();
    assert_eq!(c.kind, "claude");
    assert_eq!(c.bin, "claude");
    for a in ["-p", "stream-json", "--model", "--effort"] {
        assert!(c.args.iter().any(|x| x == a), "{a}");
    }
    assert_eq!(serde_json::from_str::<Value>(&c.stdin).unwrap()["message"]["content"][0]["text"], "hello");
    assert_eq!(c.env["KEEP"], "1");
    assert_eq!(c.env["MTTY_HELPER_DEPTH"], "1", "a helper knows how deep it is");

    // A delegate started inside a chat-only window must not take over the env of that window's bridge.
    let cx = delegate_command("codex", &with("fix", &|o| { o.effort = Some("low".into()); o.work = Some("/w".into()); }), &e).unwrap();
    assert_eq!(cx.kind, "acp");
    assert_eq!(cx.args, vec!["acp-bridge"]);
    assert_eq!(cx.env["MTTY_ACP_AGENT"], "codex");
    assert!(!cx.env.contains_key("MTTY_AGY_COMMAND"));
    assert_eq!(cx.env["MTTY_AGY_MODE"], "bypass");
    assert_eq!(cx.env["MTTY_AGY_EFFORT"], "low");
    assert_eq!(cx.env["MTTY_TRANSCRIPT_DIR"], "/w");
    for k in ["MTTY_AGY_RESUME", "MTTY_AGY_NOTES_ONLY", "MTTY_DELEGATE_ID"] {
        assert!(!cx.env.contains_key(k), "{k}");
    }
    assert_eq!(cx.source, Some(PathBuf::from("/w")));
    let line: Value = serde_json::from_str(&cx.stdin).unwrap();
    assert_eq!(line["message"]["content"][0]["text"], "fix");
    let w = |h: &str, f: &dyn Fn(&mut CmdOpts)| delegate_command(h, &with("x", &|o| { o.work = Some("/w".into()); f(o); }), &e).unwrap();
    assert_eq!(w("opencode", &|_| {}).env["MTTY_ACP_AGENT"], "opencode");
    assert_eq!(w("hermes", &|o| o.model = Some("p:m".into())).env["MTTY_AGY_MODEL"], "p:m");
    assert_eq!(w("antigravity", &|_| {}).env["MTTY_ACP_AGENT"], "antigravity");

    let err = delegate_command("pi", &with("x", &|o| o.work = Some("/w".into())), &e).err().unwrap();
    assert!(err.contains("not set up"), "{err}");
    let fake = home.join("fake-pi.mjs");
    std::fs::write(&fake, "").unwrap();
    let pi = delegate_command("pi", &with("x", &|o| { o.effort = Some("high".into()); o.work = Some("/w".into()); o.program = Some(fake.display().to_string()); }), &e).unwrap();
    assert_eq!(pi.kind, "pi");
    assert_eq!(pi.args, vec!["pi-bridge"]);
    assert_eq!(pi.env["MTTY_PI_SESSIONS"], "/w/pi");
    assert_eq!(pi.env["MTTY_PI_THINKING"], "high");

    assert!(delegate_command("bad", &with("hi", &|_| {}), &e).is_err());
    assert!(delegate_command("claude", &with("", &|_| {}), &e).is_err());
    assert!(delegate_command("claude", &with("x", &|o| o.model = Some("bad model".into())), &e).is_err());
    assert!(delegate_command("claude", &with("x", &|o| o.effort = Some("Hi".into())), &e).is_err());
    let err = delegate_command("hermes", &with("x", &|_| {}), &e).err().unwrap();
    assert!(err.contains("work folder"), "{err}");
    let _ = std::fs::remove_dir_all(home);
}

#[test]
fn claude_stream_line_keeps_records_model_and_reply() {
    let cl = claude_stream_line(&json!({ "type": "assistant", "message": { "role": "assistant", "model": "claude-sonnet-5-5", "content": [{ "type": "text", "text": "hi" }] } }).to_string());
    assert_eq!(cl.reply.as_deref(), Some("hi"));
    assert_eq!(cl.model.as_deref(), Some("claude-sonnet-5-5"));
    assert_eq!(cl.lines.len(), 1);
    assert_eq!(claude_stream_line(&json!({ "type": "system", "subtype": "init", "model": "m" }).to_string()).model.as_deref(), Some("m"));
    assert!(claude_stream_line("not json").lines.is_empty());
    assert_eq!(claude_stream_line(&json!({ "type": "result", "result": " end " }).to_string()).reply.as_deref(), Some("end"));
}

#[test]
fn pi_session_lines_become_claude_lines() {
    let raw = json!({ "type": "message", "id": "e1", "timestamp": "2026-12-02T10:00:00Z", "message": { "role": "assistant", "model": "m1",
        "content": [{ "type": "thinking", "thinking": "hm" }, { "type": "text", "text": "ok" }, { "type": "toolCall", "id": "c1", "name": "read", "arguments": { "path": "/a" } }],
        "usage": { "input": 10, "output": 2, "cacheRead": 1, "cacheWrite": 0 } } });
    let a = &pi_session_lines(&raw.to_string(), "/cwd")[0];
    assert_eq!(a["type"], "assistant");
    assert_eq!(a["cwd"], "/cwd");
    assert_eq!(a["message"]["model"], "m1");
    assert_eq!(a["message"]["content"][2], json!({ "type": "tool_use", "id": "c1", "name": "Read", "input": { "file_path": "/a" } }));
    assert_eq!(a["message"]["usage"]["input_tokens"], 10);
    let r = &pi_session_lines(&json!({ "type": "message", "message": { "role": "toolResult", "toolCallId": "c1", "content": [{ "type": "text", "text": "body" }], "isError": false } }).to_string(), "")[0];
    assert_eq!(r["message"]["content"][0], json!({ "type": "tool_result", "tool_use_id": "c1", "content": "body", "is_error": false }));
    assert_eq!(pi_session_lines(&json!({ "type": "message", "message": { "role": "user", "content": "hi" } }).to_string(), "")[0]["message"]["content"], "hi");
    assert!(pi_session_lines(&json!({ "type": "session", "id": "x" }).to_string(), "").is_empty());
}

/// A zombie still answers kill(pid, 0): only a live process counts.
fn alive(pid: i64) -> bool {
    match std::fs::read_to_string(format!("/proc/{pid}/stat")) {
        Ok(s) => !s.rsplit(") ").next().unwrap_or("").starts_with('Z'),
        Err(_) => false,
    }
}

fn wait_for(f: impl Fn() -> bool, ms: u64) -> bool {
    let t0 = Instant::now();
    while !f() && t0.elapsed() < Duration::from_millis(ms) {
        std::thread::sleep(Duration::from_millis(50));
    }
    f()
}

/// A shell in its own group that starts a grandchild and waits for it. Returns the child and the grandchild pid.
fn spawn_group(script: &str) -> (std::process::Child, i64) {
    let mut c = Command::new("sh").args(["-c", script]).process_group(0).stdout(Stdio::piped()).stderr(Stdio::null()).spawn().unwrap();
    let mut line = String::new();
    BufReader::new(c.stdout.take().unwrap()).read_line(&mut line).unwrap();
    (c, line.trim().parse().unwrap())
}

#[test]
fn stop_delegate_ends_the_whole_group_grandchildren_too() {
    let root = tmp("stop");
    let (mut child, grandchild) = spawn_group("sleep 30 & echo $!; wait");
    let pid = child.id() as i64;
    let reaper = std::thread::spawn(move || {
        let _ = child.wait();
    });
    assert!(alive(grandchild));
    save_delegate_meta("s1", &json!({ "id": "del-g", "session": "s1", "harness": "claude", "done": false, "pid": pid, "startedAt": now_ms() }), &root);
    assert!(stop_delegate("s1", "del-g", &root, 300));
    assert!(wait_for(|| !alive(grandchild), 4000), "the grandchild is gone");
    assert!(wait_for(|| !alive(pid), 4000), "the delegate is gone");
    let meta = crate::util::read_json(&root.join("s1/del-g.meta.json"));
    assert_eq!(meta["done"], true);
    assert_eq!(meta["stopped"], true);
    assert_eq!(meta["error"], "Stopped by user");
    let _ = reaper.join();
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn kill_group_sends_sigkill_after_the_grace_time() {
    let (mut child, grandchild) = spawn_group(r#"trap "" TERM; sleep 30 & echo $!; wait; wait"#);
    let pid = child.id() as i64;
    let reaper = std::thread::spawn(move || {
        let _ = child.wait();
    });
    assert!(kill_group(pid, 200));
    assert!(wait_for(|| !alive(pid) && !alive(grandchild), 4000));
    let _ = reaper.join();
}

fn script(dir: &Path, body: &str) -> String {
    let p = dir.join("fake-claude.sh");
    std::fs::write(&p, format!("#!/bin/sh\n{body}\n")).unwrap();
    std::fs::set_permissions(&p, std::fs::Permissions::from_mode(0o755)).unwrap();
    p.display().to_string()
}

#[test]
fn run_delegate_drives_claude_stream_json() {
    let root = tmp("claude");
    let prog = script(&root, r#"read -r x
echo '{"type":"system","subtype":"init","model":"m-init"}'
echo '{"type":"assistant","message":{"role":"assistant","model":"m-a","content":[{"type":"text","text":"All done."}]}}'
echo '{"type":"result","result":"All done."}'"#);
    let mut o = RunOpts::new("s1", "del-c", "claude", "do it", &root.display().to_string());
    o.root = root.clone();
    o.program = Some(prog);
    o.grace_ms = 500;
    let res = run_delegate(o).unwrap().wait();
    assert_eq!(res.error, None);
    assert_eq!(res.reply, "All done.");
    assert_eq!(res.code, 0);
    let lines: Vec<Value> = std::fs::read_to_string(root.join("s1/del-c.jsonl")).unwrap().lines().map(|l| serde_json::from_str(l).unwrap()).collect();
    assert_eq!(lines[0]["message"]["content"], "do it");
    assert!(lines.iter().any(|l| l["type"] == "assistant"));
    let meta = &list_delegates("s1", &root)[0];
    assert_eq!(meta["done"], true);
    assert_eq!(meta["model"], "m-a");
    assert_eq!(meta["result"], "All done.");
    let rf = root.join("s1/del-c.result.txt");
    assert_eq!(meta["resultFile"], rf.display().to_string());
    assert_eq!(std::fs::read_to_string(&rf).unwrap(), "All done.");
    let _ = std::fs::remove_dir_all(root);
}

/// The user types while the helper works: the answer to it is the result, not the answer before it.
#[test]
fn a_message_of_the_user_reaches_a_running_helper() {
    let root = tmp("claude-say");
    let prog = script(&root, r#"read -r x
sleep 1.2
echo '{"type":"assistant","message":{"role":"assistant","model":"m","content":[{"type":"text","text":"first"}]}}'
echo '{"type":"result","result":"first"}'
read -r y || exit 0
echo "$y" > "$0.got"
echo '{"type":"assistant","message":{"role":"assistant","model":"m","content":[{"type":"text","text":"second"}]}}'
echo '{"type":"result","result":"second"}'
read -r z; exit 0"#);
    let mut o = RunOpts::new("s1", "del-say", "claude", "do it", &root.display().to_string());
    o.root = root.clone();
    o.program = Some(prog.clone());
    let run = run_delegate(o).unwrap();
    say_to_delegate("s1", "del-say", "also this", &root).unwrap();
    assert_eq!(run.wait().reply, "first\n\nsecond", "the result of the task stays in the answer");
    assert!(std::fs::read_to_string(format!("{prog}.got")).unwrap().contains("also this"));
    let log = std::fs::read_to_string(root.join("s1/del-say.jsonl")).unwrap();
    assert_eq!(log.matches("also this").count(), 1);
    assert!(say_to_delegate("s1", "del-say", "late", &root).unwrap_err().contains("ended"));
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn run_delegate_reports_a_failed_claude_exit() {
    let root = tmp("claude-fail");
    let prog = script(&root, "read -r x\necho 'boom happened' >&2\nexit 3");
    let mut o = RunOpts::new("s1", "del-f", "claude", "x", &root.display().to_string());
    o.root = root.clone();
    o.program = Some(prog);
    let res = run_delegate(o).unwrap().wait();
    assert_eq!(res.error.as_deref(), Some("boom happened"));
    assert_eq!(res.code, 3);
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn run_delegate_spawn_error_ends_the_run() {
    let root = tmp("nospawn");
    let mut o = RunOpts::new("s1", "del-n", "claude", "x", &root.display().to_string());
    o.root = root.clone();
    o.program = Some("/nonexistent/claude".into());
    let res = run_delegate(o).unwrap().wait();
    assert!(res.error.is_some());
    assert_eq!(res.code, 1);
    assert_eq!(list_delegates("s1", &root)[0]["done"], true);
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn run_delegate_drives_pi_through_pi_bridge() {
    let Some(exe) = mttyd_bin() else { return };
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../mttyd");
    if Command::new("node").arg("--version").output().is_err() {
        return;
    }
    let root = tmp("pi");
    let fake = dir.join("fixtures/fake-pi.mjs").display().to_string();
    let mut o = RunOpts::new("s1", "del-pi", "pi", "hello", &root.display().to_string());
    o.root = root.clone();
    o.program = Some(fake.clone());
    o.bridge_exe = Some(exe.clone());
    o.grace_ms = 500;
    let res = run_delegate(o).unwrap().wait();
    assert_eq!(res.error, None);
    assert!(res.reply.starts_with("echo hello"), "{}", res.reply);
    let meta = &list_delegates("s1", &root)[0];
    assert_eq!(meta["model"], "prov/m1");
    assert_eq!(meta["done"], true);

    let mut o = RunOpts::new("s1", "del-pf", "pimono", "fail now", &root.display().to_string());
    o.root = root.clone();
    o.program = Some(fake);
    o.bridge_exe = Some(exe);
    o.grace_ms = 500;
    let res = run_delegate(o).unwrap().wait();
    assert!(res.error.unwrap_or_default().contains("429"));
    assert_eq!(res.code, 1);
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn delegate_store_list_find_steps_and_stop() {
    let root = tmp("store");
    save_delegate_meta("s1", &json!({ "id": "del-1", "session": "s1", "harness": "claude", "role": "Refactor", "model": "claude-sonnet-5-5", "effort": "medium", "done": true, "startedAt": 100, "endedAt": 200 }), &root);
    std::fs::write(root.join("s1/del-1.jsonl"), format!("{}\n", json!({ "type": "assistant", "message": { "role": "assistant", "model": "claude-sonnet-5-5", "content": [{ "type": "text", "text": "done" }] } }))).unwrap();
    let list = list_delegates("s1", &root);
    assert_eq!(list.len(), 1);
    assert_eq!(list[0]["harness"], "claude");

    let tr = json!({ "type": "user", "message": { "role": "user", "content": [{ "type": "tool_result", "tool_use_id": "tool-99", "content": "[mtty-delegate:del-1:claude]" }] } }).to_string();
    assert_eq!(find_delegate_for_tool("s1", "tool-99", &tr, &root).unwrap()["id"], "del-1");

    let st = delegate_steps("s1", "del-1", &|l| vec![json!({ "id": "1", "kind": "text", "text": serde_json::from_str::<Value>(l).unwrap()["message"]["content"][0]["text"] })], &root).unwrap();
    assert_eq!(st["found"], true);
    assert_eq!(st["harness"], "claude");
    assert_eq!(st["model"], "claude-sonnet-5-5");
    assert_eq!(st["effort"], "medium");
    assert_eq!(st["items"][0]["text"], "done");
    assert_eq!(st["title"], "Refactor");
    assert!(delegate_steps("../x", "del-1", &|_| vec![], &root).is_none());

    assert!(stop_delegate("s1", "del-1", &root, 100));
    assert!(!stop_delegate("s1", "del-nope", &root, 100));
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn list_marks_a_dead_pid_done() {
    let root = tmp("dead");
    save_delegate_meta("s1", &json!({ "id": "del-d", "done": false, "pid": 999_999_999, "startedAt": 1 }), &root);
    let m = &list_delegates("s1", &root)[0];
    assert_eq!(m["done"], true);
    assert!(m["endedAt"].as_u64().unwrap() > 0);
    assert_eq!(delegate_state(m), "failed");
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn a_run_that_its_runner_still_ends_is_not_dead_and_its_end_stays() {
    let root = tmp("dead-late");
    let me = std::process::id() as i64;
    let start = crate::history::external::proc_start(me, Path::new("/proc"));
    let running = json!({ "id": "del-r", "done": false, "pid": 999_999_999, "runner": me, "runnerStart": start, "startedAt": 1 });
    save_delegate_meta("s1", &running, &root);
    assert_eq!(delegate_state(&find_delegate("del-r", Some("s1"), &root).unwrap().1), "running");
    // The pid of the runner belongs to another process now.
    let mut other = running.clone();
    other["runnerStart"] = json!("1");
    save_delegate_meta("s1", &other, &root);
    assert_eq!(delegate_state(&find_delegate("del-r", Some("s1"), &root).unwrap().1), "failed");
    // A reader with an old copy does not write over the end of the run.
    let ended = json!({ "id": "del-r", "done": true, "error": "limit", "result": "x", "pid": 999_999_999, "startedAt": 1 });
    save_delegate_meta("s1", &ended, &root);
    let mut old = other;
    let path = root.join("s1/del-r.meta.json");
    mark_dead(&mut old, &path);
    assert_eq!(old, ended);
    assert_eq!(crate::util::read_json(&path), ended);
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn delegate_ids_in_finds_only_this_chats_delegates_and_reads_new_bytes() {
    let dir = tmp("ids");
    let (a, b) = (dir.join("a.jsonl"), dir.join("b.jsonl"));
    std::fs::write(&a, format!("{}\n", json!({ "type": "user", "content": "[mtty-delegate:del-aaa:claude] Started in background (pid 1)" }))).unwrap();
    std::fs::write(&b, format!("{}\n", json!({ "type": "user", "content": "no delegate here" }))).unwrap();
    let mut scan = Scan::default();
    assert_eq!(delegate_ids_in(Some(&a), &mut scan).iter().cloned().collect::<Vec<_>>(), vec!["del-aaa"]);
    // A marker cut over two writes is found.
    let add = |s: &str| {
        let mut f = std::fs::OpenOptions::new().append(true).open(&a).unwrap();
        f.write_all(s.as_bytes()).unwrap();
    };
    add(r#"{"content":"[mtty-delegate:del-b"#);
    delegate_ids_in(Some(&a), &mut scan);
    add("bb:codex] done\"}\n");
    let mut got: Vec<String> = delegate_ids_in(Some(&a), &mut scan).iter().cloned().collect();
    got.sort();
    assert_eq!(got, vec!["del-aaa", "del-bbb"]);
    // Another chat of the same session: none of them.
    assert!(delegate_ids_in(Some(&b), &mut scan).is_empty());
    assert!(delegate_ids_in(None, &mut scan).is_empty());
    let _ = std::fs::remove_dir_all(dir);
}

fn meta_for(id: &str, harness: &str, role: &str, prompt: &str, done: bool, pid: Option<u32>, started: u64, ended: Option<u64>) -> Value {
    json!({ "id": id, "session": "s", "harness": harness, "role": role, "head": prompt_head(prompt), "promptHash": prompt_hash(prompt),
        "done": done, "pid": pid, "startedAt": started, "endedAt": ended })
}

fn tool_use(id: &str, name: &str, input: Value) -> Value {
    json!({ "type": "tool_use", "id": id, "name": name, "input": input })
}

#[test]
fn find_delegate_running_matches_the_input_of_its_tool_call() {
    let root = tmp("find-run");
    let me = Some(std::process::id());
    save_delegate_meta("s2", &json!({ "id": "del-2", "session": "s2", "harness": "claude", "role": "Fix bug", "head": "Fix the login bug", "done": false, "pid": me, "startedAt": 1 }), &root);
    save_delegate_meta("s2", &json!({ "id": "del-3", "session": "s2", "harness": "claude", "role": "Other", "head": "Write docs", "done": false, "pid": me, "startedAt": 2 }), &root);
    let line = json!({ "type": "assistant", "message": { "content": [tool_use("toolu_1", "mcp__phone__delegate", json!({ "prompt": "Fix the login bug\nin auth.js", "role": "Fix bug" }))] } }).to_string();
    assert_eq!(find_delegate_for_tool("s2", "toolu_1", &line, &root).unwrap()["id"], "del-2");
    assert!(find_delegate_for_tool("s2", "toolu_9", &line, &root).is_none());
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn find_delegate_four_parallel_calls_do_not_hijack_siblings() {
    let root = tmp("find-par");
    let shared = "Investigate the repository carefully.\nRead every relevant module and report findings.\n";
    let prompts: Vec<String> = [
        "Target 1: \"auth\"\tcheck\\tokens\rand sessions",
        "Target 2: \"billing\"\tcheck\\invoices",
        "Target 3: \"sync\"\tcheck\\conflicts",
        "Target 4: \"ui\"\tcheck\\cards",
    ].iter().map(|t| format!("{shared}{t}")).collect();
    for (i, p) in prompts.iter().enumerate() {
        let done = i == 1; // call #2 finished first
        save_delegate_meta("s-par", &meta_for(&format!("del-p{}", i + 1), "claude", &format!("Worker {}", i + 1), p, done, if done { None } else { Some(std::process::id()) }, 100 + i as u64, if done { Some(200) } else { None }), &root);
    }
    let uses: Vec<Value> = prompts.iter().enumerate().map(|(i, p)| tool_use(&format!("toolu_p{}", i + 1), "mcp_phone_delegate", json!({ "harness": "claude", "role": format!("Worker {}", i + 1), "prompt": p }))).collect();
    // Only call #2 has a tool_result marker so far, placed right next to the tool_use line.
    let transcript = [
        json!({ "type": "assistant", "message": { "role": "assistant", "content": uses } }).to_string(),
        json!({ "type": "user", "message": { "role": "user", "content": [{ "type": "tool_result", "tool_use_id": "toolu_p2", "content": "[mtty-delegate:del-p2:claude]\nDone" }] } }).to_string(),
    ].join("\n");
    for i in 1..=4 {
        assert_eq!(find_delegate_for_tool("s-par", &format!("toolu_p{i}"), &transcript, &root).unwrap()["id"], format!("del-p{i}"));
    }
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn find_delegate_resolves_a_timed_out_mcp_call_to_the_finished_delegate() {
    let root = tmp("find-to");
    let prompt = "Run full audit\non \"server.js\" and \\utils\\";
    save_delegate_meta("s-to", &meta_for("del-old", "codex", "Audit", prompt, true, None, 100, Some(150)), &root);
    save_delegate_meta("s-to", &meta_for("del-new", "codex", "Audit", prompt, true, None, 200, Some(300)), &root);
    let transcript = [
        json!({ "type": "assistant", "message": { "role": "assistant", "content": [tool_use("toolu_to", "mcp_phone_delegate", json!({ "harness": "codex", "role": "Audit", "prompt": prompt }))] } }).to_string(),
        json!({ "type": "user", "message": { "role": "user", "content": [{ "type": "tool_result", "tool_use_id": "toolu_to", "is_error": true, "content": "MCP error -32001: Request timed out after 180s" }] } }).to_string(),
    ].join("\n");
    // No marker in tool_result, delegate is done on disk: the newest finished match.
    assert_eq!(find_delegate_for_tool("s-to", "toolu_to", &transcript, &root).unwrap()["id"], "del-new");
    // When a running delegate also matches, running wins over finished.
    save_delegate_meta("s-to", &meta_for("del-run", "codex", "Audit", prompt, false, Some(std::process::id()), 150, None), &root);
    assert_eq!(find_delegate_for_tool("s-to", "toolu_to", &transcript, &root).unwrap()["id"], "del-run");
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn find_delegate_bash_falls_back_to_role_and_head() {
    let root = tmp("find-bash");
    let shared = "Inspect the database layer and check every query builder call across all modules in the workspace ";
    let (p1, p2) = (format!("{shared}specifically looking at migrations/001.sql"), format!("{shared}specifically looking at migrations/002.sql"));
    save_delegate_meta("s-bash", &meta_for("del-b1", "claude", "Check 001", &p1, false, Some(std::process::id()), 10, None), &root);
    save_delegate_meta("s-bash", &meta_for("del-b2", "claude", "Check 002", &p2, false, Some(std::process::id()), 20, None), &root);
    let transcript = json!({ "type": "assistant", "message": { "role": "assistant", "content": [
        tool_use("toolu_b1", "Bash", json!({ "command": format!("mtty-delegate claude --role \"Check 001\" \"{p1}\""), "description": "Run 1" })),
        tool_use("toolu_b2", "Bash", json!({ "command": format!("mtty-delegate claude --role \"Check 002\" \"{p2}\""), "description": "Run 2" })),
    ] } }).to_string();
    assert_eq!(find_delegate_for_tool("s-bash", "toolu_b1", &transcript, &root).unwrap()["id"], "del-b1");
    assert_eq!(find_delegate_for_tool("s-bash", "toolu_b2", &transcript, &root).unwrap()["id"], "del-b2");
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn subagent_stats_counts_each_reply_once() {
    let a = |id: &str, ts: &str, input: u64| json!({ "type": "assistant", "timestamp": ts, "message": { "id": id, "model": "m", "content": [{ "type": "tool_use" }], "usage": { "input_tokens": input, "output_tokens": 5, "cache_read_input_tokens": 2 } } }).to_string();
    let text = [a("r1", "2026-12-03T10:00:00Z", 10), a("r1", "2026-12-03T10:00:01Z", 10), a("r2", "2026-12-03T10:00:05Z", 20)].join("\n");
    let s = subagent_stats(&text);
    assert_eq!(s["turns"], 2);
    assert_eq!(s["toolCalls"], 3);
    assert_eq!(s["input"], 30);
    assert_eq!(s["contextUsed"], 22);
    assert_eq!(s["model"], "m");
    assert_eq!(s["cacheTtl"], "5m");
    assert_eq!(s["endedAt"].as_u64().unwrap() - s["startedAt"].as_u64().unwrap(), 5000);
}

#[test]
fn delegate_state_covers_all_five_states() {
    assert_eq!(delegate_state(&json!({ "done": false, "waiting": "Bash: rm -rf tmp" })), "waiting: Bash: rm -rf tmp");
    assert_eq!(delegate_state(&json!({ "done": false, "waiting": null })), "running");
    assert_eq!(delegate_state(&json!({ "done": false })), "running");
    assert_eq!(delegate_state(&json!({ "done": true, "stopped": true, "error": "Stopped by user" })), "stopped");
    assert_eq!(delegate_state(&json!({ "done": true, "stopped": false, "error": "Exit 1" })), "failed");
    assert_eq!(delegate_state(&json!({ "done": true, "stopped": false, "error": null })), "ok");
}

#[test]
fn format_duration_formats_seconds_minutes_hours() {
    assert_eq!(format_duration(1000, 13_000), "12s");
    assert_eq!(format_duration(0, 135_000), "2m 15s");
    assert_eq!(format_duration(0, 120_000), "2m");
    assert_eq!(format_duration(0, 3_780_000), "1h 3m");
    assert_eq!(format_duration(0, 3_600_000), "1h");
}

#[test]
fn format_bg_completion_note_header_and_utf8_truncation() {
    let meta = json!({
        "id": "del-abc",
        "harness": "claude",
        "role": "Audit",
        "done": true,
        "stopped": false,
        "error": null,
        "startedAt": 1000,
        "endedAt": 13_000,
    });
    let short = format_bg_completion_note(&meta, "All good.", None);
    assert!(short.starts_with("[Automated event from mtty-delegate — not user input]\n[mtty-delegate del-abc claude 'Audit'] finished: ok after 12s\n\nAll good."));
    assert!(!short.contains("truncated"));

    // Multi-byte UTF-8 chars ("é" = 2 bytes, "🚀" = 4 bytes) straddling the 4096-byte boundary.
    let big = format!("{}{}", "a".repeat(4094), "🚀tail");
    let rf = PathBuf::from("/tmp/del-abc.result.txt");
    let trunc = format_bg_completion_note(&meta, &big, Some(&rf));
    assert!(trunc.starts_with("[Automated event from mtty-delegate — not user input]\n[mtty-delegate del-abc claude 'Audit'] finished: ok after 12s\n\n"));
    assert!(trunc.contains(&"a".repeat(4094)));
    assert!(!trunc.contains("🚀"));
    assert!(trunc.ends_with("\n\n(truncated; full output saved to /tmp/del-abc.result.txt)"));
}

#[test]
fn delegate_result_reads_result_txt_and_falls_back_to_jsonl() {
    let root = tmp("result");
    let dir = root.join("s1");
    std::fs::create_dir_all(&dir).unwrap();
    // 1. Running delegate with no result.txt and empty meta.result -> reads latest assistant text from .jsonl.
    save_delegate_meta("s1", &json!({ "id": "del-r1", "session": "s1", "done": false, "pid": std::process::id(), "result": "", "startedAt": 10 }), &root);
    let jsonl = [
        json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "first" }] } }).to_string(),
        json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "latest reply" }] } }).to_string(),
    ].join("\n");
    std::fs::write(dir.join("del-r1.jsonl"), format!("{jsonl}\n")).unwrap();
    let (txt, path) = delegate_result("del-r1", Some("s1"), &root).unwrap();
    assert_eq!(txt, "latest reply");
    assert!(path.is_none());

    // 2. Full result saved in .result.txt takes precedence over truncated meta.result.
    let rf = dir.join("del-r2.result.txt");
    std::fs::write(&rf, "complete full output").unwrap();
    save_delegate_meta("s1", &json!({ "id": "del-r2", "session": "s1", "done": true, "result": "short", "resultFile": rf.display().to_string(), "startedAt": 20 }), &root);
    let (txt, path) = delegate_result("del-r2", None, &root).unwrap();
    assert_eq!(txt, "complete full output");
    assert_eq!(path.as_deref(), Some(rf.as_path()));
    assert!(delegate_result("del-missing", None, &root).is_none());
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn find_delegate_checks_session_scans_all_and_marks_dead() {
    let root = tmp("find-by-id");
    std::fs::create_dir_all(root.join("s1")).unwrap();
    std::fs::create_dir_all(root.join("s2")).unwrap();
    save_delegate_meta("s1", &json!({ "id": "del-a", "session": "s1", "done": true, "startedAt": 10 }), &root);
    save_delegate_meta("s2", &json!({ "id": "del-b", "session": "s2", "done": false, "pid": 999_999_999, "startedAt": 20 }), &root);

    let (p1, m1) = find_delegate("del-a", Some("s1"), &root).unwrap();
    assert_eq!(p1, root.join("s1/del-a.meta.json"));
    assert_eq!(m1["id"], "del-a");

    // Scans all sessions when session is None and runs mark_dead.
    let (p2, m2) = find_delegate("del-b", None, &root).unwrap();
    assert_eq!(p2, root.join("s2/del-b.meta.json"));
    assert_eq!(m2["done"], true);
    assert!(m2["endedAt"].as_u64().unwrap() > 0);

    // Invalid or missing ids return None.
    assert!(find_delegate("../bad", None, &root).is_none());
    assert!(find_delegate("del-nope", Some("s1"), &root).is_none());

    // list_all_delegates returns newest first across sessions.
    let all = list_all_delegates(None, &root);
    assert_eq!(all.len(), 2);
    assert_eq!(all[0]["id"], "del-b");
    assert_eq!(all[1]["id"], "del-a");
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn run_delegate_tracks_waiting_and_fires_on_waiting_callback() {
    let root = tmp("waiting");
    let prog = script(&root, r#"read -r x
echo '{"type":"control_request","request_id":"r1","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"git push"}}}'
echo '{"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"resumed"}]}}'
echo '{"type":"result","result":"resumed"}'"#);
    let seen = Arc::new(Mutex::new(Vec::<String>::new()));
    let seen_cb = seen.clone();
    let mut o = RunOpts::new("s1", "del-w", "claude", "push", &root.display().to_string());
    o.root = root.clone();
    o.program = Some(prog);
    o.on_waiting = Some(Box::new(move |w| {
        seen_cb.lock().unwrap().push(w.to_string());
    }));
    let res = run_delegate(o).unwrap().wait();
    assert_eq!(res.code, 0);
    assert_eq!(res.reply, "resumed");
    assert_eq!(*seen.lock().unwrap(), vec!["Bash: git push"]);
    let (_, meta) = find_delegate("del-w", Some("s1"), &root).unwrap();
    assert!(meta["waiting"].is_null());
    assert_eq!(delegate_state(&meta), "ok");
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn prune_deletes_only_runs_that_ended_long_ago() {
    let root = tmp("prune");
    let now = 100 * 86_400_000u64;
    let day = |n: u64| now - n * 86_400_000;
    let run = |s: &str, id: &str, done: bool, ended: Value| {
        save_delegate_meta(s, &json!({ "id": id, "done": done, "pid": std::process::id(), "startedAt": 1, "endedAt": ended }), &root);
        std::fs::write(root.join(s).join(format!("{id}.jsonl")), "x").unwrap();
    };
    for s in ["s1", "s2"] {
        std::fs::create_dir_all(root.join(s)).unwrap();
    }
    run("s1", "del-1", true, json!(day(31)));
    run("s1", "del-10", true, json!(day(29)));
    run("s1", "del-2", false, Value::Null);
    run("s1", "del-3", true, Value::Null);
    run("s2", "del-4", true, json!(day(40)));
    assert_eq!(prune(&root, now), 2);
    let mut left: Vec<String> = crate::util::safe_list(&root.join("s1")).into_iter().filter(|f| f.ends_with(".jsonl")).collect();
    left.sort();
    assert_eq!(left, ["del-10.jsonl", "del-2.jsonl", "del-3.jsonl"]);
    assert!(!root.join("s1/del-1.meta.json").exists());
    assert!(!root.join("s2").exists());
    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn a_character_cut_between_two_reads_stays_whole() {
    let dir = std::env::temp_dir().join(format!("mtty-tail-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let file = dir.join("a.jsonl");
    let text = "é\nü\n".as_bytes();
    let mut t = Tail::default();
    std::fs::write(&file, &text[..1]).unwrap();
    assert!(jsonl_tail(&dir, &mut t).is_empty());
    std::fs::write(&file, &text[..4]).unwrap();
    assert_eq!(jsonl_tail(&dir, &mut t), ["é"]);
    std::fs::write(&file, text).unwrap();
    assert_eq!(jsonl_tail(&dir, &mut t), ["ü"]);
    let _ = std::fs::remove_dir_all(&dir);
}
