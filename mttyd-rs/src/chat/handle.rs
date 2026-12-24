//! The chat messages of a link (`handle`) and the glitch report.

use super::*;

/// A report for a glitch: what the window shows and what mttyd knows of it. It stays on the phone.
pub(super) async fn glitch_report(hub: &Arc<Hub>, session: &str) -> Result<String> {
    let (window, _) = window_of(hub, session).await.ok_or_else(|| anyhow!("can't find session: {session}"))?;
    let sf = lock(hub).status_file(session, &window);
    let r = hub.host().await?.request("screen", json!({ "id": session, "from": 0, "joined": true })).await?;
    let screen = r.get("lines").and_then(Value::as_array).map(|l| l.iter().filter_map(Value::as_str).collect::<Vec<_>>().join("\n")).unwrap_or_default();
    // From the end: a stream can be over 100 MB.
    let tail = |p: PathBuf| {
        if !p.exists() {
            return "(none)".to_string();
        }
        let mut lines = vec![];
        watch::each_line_back(&p, &mut |l| {
            lines.push(l.to_string());
            lines.len() >= 60
        });
        lines.reverse();
        lines.join("\n")
    };
    let status = read_json(&sf);
    let out = [
        format!("mtty report {}", local_commands::iso_now()),
        format!("session {session}, window {window}"),
        format!("version {}, model {}", status.get("version").and_then(Value::as_str).unwrap_or("?"), status.pointer("/model/id").and_then(Value::as_str).unwrap_or("?")),
        String::new(), "--- screen ---".into(), screen, "--- stream (last 60) ---".into(), tail(side(&sf, "stream")), "--- errors ---".into(), tail(side(&sf, "err")),
    ]
    .join("\n");
    let dir = hub.cfg.home.join(".local").join("share").join("mtty").join("reports");
    std::fs::create_dir_all(&dir)?;
    let path = dir.join(format!("{}.txt", now_ms()));
    std::fs::write(&path, out)?;
    Ok(path.display().to_string())
}

/// Handles a message of a link that belongs to chats. Returns false for a message of another module.
/// Messages: send, stop, answer, unqueue, mode, model, effort, limit-wait, account, commands, image, upload, report.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let hub = l.hub.clone();
    let target = m.get("session").and_then(Value::as_str).map(str::to_string).or_else(|| l.session.clone()).unwrap_or_default();
    // A link that a screen shows reads its chat fast: the pace of its feed follows it.
    if let Some(s) = &l.session {
        if let Some(f) = lock(&hub).feeds.get_mut(s) {
            f.links.set_visible(&l.tx, l.visible); // a late message must not join a feed that the link left
        }
    }
    match t {
        "send" => {
            {
                let mut g = lock(&hub);
                g.durable.delete("limitWaits", &target);
                g.durable.delete("limitWaitUnknown", &target);
                g.durable.delete("limitDeclined", &target); // a new message of the user: the next limit waits by itself again
                g.durable.delete("limitRetries", &target);
                g.durable.flush();
            }
            let cid = m.get("cid").filter(|c| truthy(Some(c))).map(|c| c.as_str().map(str::to_string).unwrap_or_else(|| c.to_string()));
            if let Some(c) = &cid {
                let known = lock(&hub).durable.get("sentCids", c).cloned();
                if let Some(q) = known {
                    l.reply(json!({ "t": "sent", "session": target, "cid": c, "queued": q }));
                    return Ok(true);
                }
            }
            let (job, was_inflight) = hub.chat.chain.send(&target, cid.as_deref(), {
                let (hub, s, m, cid, tx) = (hub.clone(), target.clone(), m.clone(), cid.clone(), l.tx.clone());
                async move { send_message(hub, s, m, cid, tx).await.map_err(|e| e.to_string()) }
            });
            // The send runs on its own: the link reads its next message while a long write goes on.
            let (tx, s) = (l.tx.clone(), target.clone());
            let hub2 = hub.clone();
            tokio::spawn(async move {
                match job.await {
                    Ok(()) => {
                        if let (true, Some(c)) = (was_inflight, &cid) {
                            let q = lock(&hub2).durable.get("sentCids", c).cloned().unwrap_or(json!(false));
                            crate::send_json(&tx, json!({ "t": "sent", "session": s, "cid": c, "queued": q }));
                        }
                    }
                    Err(e) => match &cid {
                        Some(c) => {
                            lock(&hub2).cids.cancel(&s, c);
                            crate::send_json(&tx, json!({ "t": "send-failed", "session": s, "cid": c, "error": e }));
                        }
                        None => crate::send_json(&tx, json!({ "t": "error", "error": e })),
                    },
                }
                hub2.poke();
            });
        }
        "unqueue" => {
            let id = m.get("id").cloned().unwrap_or(Value::Null);
            let item = lock(&hub).queues.get(&target).and_then(|q| q.iter().find(|x| x.get("id") == Some(&id)).cloned());
            if let Some(item) = item.filter(|x| truthy(x.get("claude")) && x.get("uuid").is_some_and(Value::is_string)) {
                if let Some(sf) = headless_of(&hub, &target).await {
                    // Chat only: Claude Code withdraws the waiting message itself. The chip goes at once.
                    headless_write(&hub, &sf, &control_request(&format!("cancel-{}", now_ms()), json!({ "subtype": "cancel_async_message", "message_uuid": item["uuid"] }))).await?;
                }
            }
            let mut g = lock(&hub);
            let list = g.queues.get(&target).cloned().unwrap_or_default();
            // A message in the write, or one that left the queue, is with the agent: it cannot come back.
            let taken = list.iter().find(|x| x.get("id") == Some(&id) && !truthy(x.get("sending"))).cloned();
            l.reply(json!({ "t": "unqueued", "session": target, "id": id, "ok": taken.is_some() }));
            if let Some(x) = taken {
                if let Some(c) = x.get("cid").and_then(Value::as_str) {
                    g.cids.cancel(&target, c);
                }
                g.set_queue(&target, list.into_iter().filter(|x| x.get("id") != Some(&id)).collect());
                g.tell_queue(&target);
            }
        }
        "stop" => match headless_of(&hub, &target).await {
            Some(sf) => {
                let window = window_of(&hub, &target).await.map(|w| w.0).unwrap_or_default();
                stop_turn(&hub, &sf, &window, "stop-").await?;
            }
            // A terminal window: Esc stops the turn of the agent.
            None => hub.host().await?.write(&target, b"\x1b").await?,
        },
        "answer" => {
            let id = m.get("id").and_then(Value::as_str).filter(|x| !x.is_empty());
            answer(&hub, &target, m.get("index").and_then(Value::as_u64).map(|i| i as usize), m.get("answers"), id).await?;
        }
        // The chat settings: the fields that are here change, the answer has all of them.
        "chat-prefs" => {
            let (prefs, again) = {
                let mut g = lock(&hub);
                let was = g.checkpoints_on();
                let mut p = json!({ "checkpoints": was, "stepLimit": g.step_limit(), "guard": g.guard_on() });
                if let Some(on) = m.get("checkpoints").filter(|v| v.is_boolean()) {
                    p["checkpoints"] = on.clone();
                }
                if let Some(n) = m.get("stepLimit").filter(|v| v.is_u64()) {
                    p["stepLimit"] = n.clone();
                }
                if let Some(on) = m.get("guard").filter(|v| v.is_boolean()) {
                    p["guard"] = on.clone();
                }
                if ["checkpoints", "stepLimit", "guard"].iter().any(|k| m.get(*k).is_some()) {
                    write_atomic(&hub.cfg.conf.join("chat-prefs.json"), p.to_string().as_bytes())?;
                    g.prefs = p.clone();
                }
                (p, !was && g.checkpoints_on())
            };
            if again {
                crate::checkpoints::clear_off(&hub.cfg.home);
            }
            l.reply(json!({ "t": "chat-prefs", "checkpoints": prefs["checkpoints"], "stepLimit": prefs["stepLimit"], "guard": prefs["guard"] }));
        }
        "rewind-look" | "rewind" => {
            let r = crate::checkpoints::handle(&hub, &target, m).await;
            // The app waits for this answer: an error names what it belongs to.
            l.reply(r.unwrap_or_else(|e| json!({ "t": t, "session": target, "id": m.get("id"), "error": e.to_string() })));
        }
        "set-subagent-timeout" => {
            let mins = m.get("minutes").and_then(Value::as_u64).unwrap_or(0);
            hub.set_subagent_perm_timeout_mins(mins);
        }
        "mode" => set_mode(&hub, &target, s(m, "mode")).await?,
        "model" => {
            let model = s(m, "model");
            static OK: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new(r"^[0-9A-Za-z_./:-]{1,100}(\[1m\])?$").unwrap());
            if !OK.is_match(model) {
                bail!("bad model name");
            }
            let (window, _) = window_of(&hub, &target).await.ok_or_else(|| anyhow!("can't find session: {target}"))?;
            let hl = headless_of(&hub, &target).await;
            kinds::set_model(&kinds::kind_of(&hub.cfg.conf, &window), hl.is_some()).map_err(|e| anyhow!(e))?;
            let Some(sf) = hl else { bail!("Change the model in the terminal of the agent") };
            // The answer of the process sets the model (the stream keeps it, so a restart of mttyd reads it again).
            headless_write(&hub, &sf, &control_request(&format!("model-{}", now_ms()), json!({ "subtype": "set_model", "model": model }))).await?;
        }
        "effort" => {
            let level = s(m, "level").to_string();
            let (window, _) = window_of(&hub, &target).await.ok_or_else(|| anyhow!("can't find session: {target}"))?;
            let hl = headless_of(&hub, &target).await;
            let how = kinds::set_effort(&kinds::kind_of(&hub.cfg.conf, &window), hl.is_some()).map_err(|e| anyhow!(e))?;
            let Some(sf) = hl else { bail!("Change the effort in the terminal of the agent") };
            // The pill shows the new level only after a good write, as for the mode.
            if how == "control" {
                headless_write(&hub, &sf, &control_request(&format!("effort-{}", now_ms()), json!({ "subtype": "set_effort", "effort": level }))).await?;
            } else {
                // slash: chat-only Claude Code takes `/effort` as a message.
                if !EFFORTS.contains(&level.as_str()) {
                    bail!("unknown effort: {level}");
                }
                send_effort(&hub, &target, &sf, &level).await?;
            }
            if let Some(r) = lock(&hub).runs.get_mut(&sf) {
                r.parser.state.effort = Some(level.clone()); // the bridge takes it for the next turn
            }
        }
        // The limit card: toggle auto-resume (`on`), pick resume mode (`mode`), dismiss (`dismiss`), or retry now (`retryNow`).
        "limit-wait" => {
            let retry_now = {
                let mut g = lock(&hub);
                if let Some(mode) = m.get("mode").and_then(Value::as_str).filter(|x| matches!(*x, "auto" | "same" | "new")) {
                    g.durable.set("limitModes", &target, json!(mode));
                }
                if let Some(on) = m.get("on").and_then(Value::as_bool) {
                    if on {
                        let resets_at = m.get("resetsAt").and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|x| x.parse().ok()))).filter(|v| v.is_finite() && *v > 0.0);
                        let at = resets_at.unwrap_or((now_ms() / 1000 + 15 * 60) as f64);
                        g.durable.set("limitWaits", &target, json!(at));
                        if resets_at.is_none() {
                            g.durable.set("limitWaitUnknown", &target, json!(true));
                        } else {
                            g.durable.delete("limitWaitUnknown", &target);
                        }
                        g.durable.delete("limitDeclined", &target);
                        g.durable.delete("limitRetries", &target);
                    } else {
                        g.durable.delete("limitWaits", &target);
                        g.durable.delete("limitWaitUnknown", &target);
                        g.durable.set("limitDeclined", &target, json!(true));
                    }
                }
                if truthy(m.get("dismiss")) {
                    let computed = current_limit_dismiss_key(&hub, &mut g, &target);
                    let key = if computed != "err:" {
                        computed
                    } else if let Some(r) = m.get("resetsAt").and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|x| x.parse().ok()))).filter(|v| v.is_finite() && *v > 0.0) {
                        format!("at:{}", r.round() as i64)
                    } else {
                        computed
                    };
                    g.durable.set("limitDismissed", &target, json!(key));
                    g.durable.delete("limitWaits", &target);
                    g.durable.delete("limitWaitUnknown", &target);
                }
                let retry = if truthy(m.get("retryNow")) {
                    g.durable.delete("limitWaits", &target);
                    g.durable.delete("limitWaitUnknown", &target);
                    g.durable.delete("limitDeclined", &target);
                    g.durable.delete("limitRetries", &target);
                    g.durable.delete("limitDismissed", &target);
                    let mode = limit_mode_of(&g.durable, &target);
                    let sf = g.limit_clear.remove(&target).or_else(|| g.rows.get(&target).map(|row| g.status_file(&target, &row.window)));
                    let now_sec = now_ms() as f64 / 1000.0;
                    let will_hand_off = if let Some(r) = sf.as_deref().and_then(|sf| g.run_for(sf)) {
                        let (ho, _) = usage::limit_handoff(&r.parser.state, now_sec, &mode);
                        ho
                    } else {
                        mode == "new"
                    };
                    if will_hand_off {
                        let key = current_limit_dismiss_key(&hub, &mut g, &target);
                        g.durable.set("limitDeclined", &target, json!(true));
                        g.durable.set("limitDismissed", &target, json!(key));
                    }
                    if let Some(r) = sf.as_deref().and_then(|sf| g.run_for(sf)) {
                        r.parser.state.error = None;
                        r.parser.state.frozen_limit = None;
                    }
                    let last = g.last_sent(&target);
                    let files = g.last_files(&target);
                    Some((will_hand_off, watch::resend_text(&last, &files), files))
                } else {
                    None
                };
                g.durable.flush();
                retry
            };
            hub.poke();
            if let Some((will_hand_off, text, files)) = retry_now {
                let (hub, target) = (hub.clone(), target.clone());
                tokio::spawn(async move {
                    watch::resume_after_limit(hub, target, will_hand_off, text, files).await;
                });
            }
        }
        // The same chat on another Claude Code account: the limit card offers it.
        // [retry] (the limit card): the message that hit the limit goes again on the new account.
        "account" => {
            let (last, files) = if m.get("retry").and_then(Value::as_bool).unwrap_or(false) {
                let g = lock(&hub);
                (g.last_sent(&target), g.last_files(&target))
            } else {
                Default::default()
            };
            switch_account(&hub, &target, s(m, "to")).await?;
            {
                let mut g = lock(&hub);
                g.durable.delete("limitWaits", &target);
                g.durable.delete("limitWaitUnknown", &target);
                g.durable.delete("limitDeclined", &target);
                g.durable.delete("limitDismissed", &target);
                g.durable.delete("limitRetries", &target);
                g.limit_clear.remove(&target);
                g.durable.flush();
            }
            l.reply(json!({ "t": "interface", "session": target, "to": m.get("to") }));
            if !last.trim().is_empty() || !files.is_empty() {
                send_chained(&hub, &target, &last, &files).await?;
            }
        }
        "commands" => {
            let list = match l.session.clone() {
                Some(sess) => {
                    let hl = headless_of(&hub, &sess).await;
                    let (window, cwd) = window_of(&hub, &sess).await.unwrap_or_default();
                    let from = hl.as_ref().and_then(|sf| lock(&hub).runs.get(sf).map(|r| r.parser.state.commands.clone())).unwrap_or_default();
                    commands_of(&hub, Some(&cwd), l.window.as_deref().unwrap_or(&window), hl.is_some(), &from)
                }
                None => vec![],
            };
            l.reply(json!({ "t": "commands", "list": list }));
        }
        "image" => {
            let src = s(m, "src");
            let if_mtime = m.get("mtime").and_then(|v| v.as_u64());
            // The chat that asks: the link can follow another one by now.
            let asked = s(m, "session");
            let session = if asked.is_empty() { l.session.clone() } else { Some(asked.to_string()) };
            let send = |mut r: Value| {
                r["t"] = json!("image");
                r["src"] = json!(src);
                r["session"] = m["session"].clone();
                l.reply(r);
            };
            match image(&hub, src, session.as_deref(), if_mtime).await {
                Ok(ImageResult::Unchanged) => send(json!({ "unchanged": true })),
                Ok(ImageResult::Data { mime, data, mtime }) => send(json!({ "mime": mime, "data": data, "mtime": mtime })),
                Err(e) => send(json!({ "error": e.to_string() })),
            }
        }
        "upload" => {
            let path = upload(&hub, s(m, "name"), s(m, "data"))?;
            // `to` comes back as it came: the app tells the uploads of New Chat from the ones of an open chat.
            l.reply(json!({ "t": "uploaded", "path": path, "to": m.get("to") }));
        }
        "report" => {
            let path = glitch_report(&hub, &target).await?;
            l.reply(json!({ "t": "reported", "path": path }));
        }
        _ => return Ok(false),
    }
    Ok(true)
}

/// True when `<sf>.in` exists and currently has a reader (the headless process is still alive).
fn fifo_has_reader(sf: &Path) -> bool {
    use std::os::unix::fs::OpenOptionsExt;
    std::fs::OpenOptions::new().write(true).custom_flags(libc::O_NONBLOCK).open(side(sf, "in")).is_ok()
}

/// What names the turn that runs now in a run.
pub(super) type Turn = ((u64, i64, i64), u64, u64, u64);

/// The turn that runs now, or None when the run is idle.
pub(super) fn busy_turn(r: &Run) -> Option<Turn> {
    let st = &r.parser.state;
    st.busy.then_some((r.mark, st.turns, st.sent_at, st.after_stop))
}

/// Stops the turn of a chat-only run. `id`: the start of the request id, it says who stops ([headless::STOP_STEPS]).
pub(super) async fn stop_turn(hub: &Arc<Hub>, sf: &Path, window: &str, id: &str) -> Result<()> {
    let turn = lock(hub).runs.get(sf).and_then(busy_turn);
    headless_write(hub, sf, &control_request(&format!("{id}{}", now_ms()), json!({ "subtype": "interrupt" }))).await?;
    if let Some(turn) = turn.filter(|_| kinds::is_claude(&hub.cfg.conf, window)) {
        schedule_claude_stop_confirm(hub.clone(), sf.to_path_buf(), turn, Duration::from_secs(10));
    }
    Ok(())
}

/// After sending `interrupt` to headless Claude, confirm within `wait` (10s) that `turn` stopped; if the process is
/// still alive and busy on the same turn, escalate with SIGTERM -> SIGKILL and clear busy state.
fn schedule_claude_stop_confirm(hub: Arc<Hub>, sf: PathBuf, turn: Turn, wait: Duration) {
    tokio::spawn(async move {
        tokio::time::sleep(wait).await;
        let (h, f) = (hub.clone(), sf.clone());
        let _ = tokio::task::spawn_blocking(move || sync_run(&h, &f)).await;
        let still_stuck = lock(&hub).runs.get(&sf).is_some_and(|r| busy_turn(r) == Some(turn));
        if !still_stuck {
            return;
        }
        if fifo_has_reader(&sf) {
            if let Some(pid) = std::fs::read_to_string(side(&sf, "pid")).ok().and_then(|t| t.trim().parse::<i32>().ok()).filter(|&p| p > 1) {
                if unsafe { libc::kill(pid, 0) } == 0 {
                    let target = if unsafe { libc::getpgid(pid) } == pid { -pid } else { pid };
                    unsafe { libc::kill(target, libc::SIGTERM) };
                    tokio::time::sleep(Duration::from_millis(500)).await;
                    if unsafe { libc::kill(pid, 0) } == 0 {
                        unsafe { libc::kill(target, libc::SIGKILL) };
                    }
                }
            }
        }
        {
            let mut g = lock(&hub);
            if let Some(r) = g.runs.get_mut(&sf).filter(|r| busy_turn(r) == Some(turn)) {
                let st = &mut r.parser.state;
                st.busy = false;
                st.running.clear();
                st.steps.clear();
                st.errors += 1;
                st.error = Some("Stopped (Claude did not respond to interrupt)".into());
                st.error_at = now_ms();
            }
        }
        hub.poke();
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn claude_stop_confirm_terminates_wedged_process_and_clears_busy() {
        use std::os::unix::fs::OpenOptionsExt;
        let d = std::env::temp_dir().join(format!("mttyd-stop-confirm-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let hub = Hub::for_test(&d);
        let sf = d.join("s.claude.json");
        std::fs::write(side(&sf, "headless"), "{}").unwrap();
        let in_path = side(&sf, "in");
        let c = std::ffi::CString::new(in_path.to_str().unwrap()).unwrap();
        assert_eq!(unsafe { libc::mkfifo(c.as_ptr(), 0o600) }, 0);
        let _reader = std::fs::OpenOptions::new().read(true).custom_flags(libc::O_NONBLOCK).open(&in_path).unwrap();

        let mut child = std::process::Command::new("sleep").arg("60").spawn().unwrap();
        let pid = child.id() as i32;
        std::fs::write(side(&sf, "pid"), format!("{pid}\n")).unwrap();

        let turn = {
            let mut g = lock(&hub);
            let run = g.run_for(&sf).unwrap();
            run.mark_sent();
            busy_turn(run).unwrap()
        };
        schedule_claude_stop_confirm(hub.clone(), sf.clone(), turn, Duration::from_millis(100));

        // Wait up to 2s for stop-confirm to fire and terminate the wedged process.
        for _ in 0..40 {
            let _ = child.try_wait();
            if !lock(&hub).runs.get(&sf).unwrap().parser.state.busy {
                break;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        let status = child.wait().unwrap();
        assert!(!status.success(), "wedged process should have been terminated");
        let st = lock(&hub).runs.get(&sf).unwrap().parser.state.clone();
        assert!(!st.busy);
        assert!(st.error.as_deref().unwrap_or("").contains("did not respond to interrupt"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[tokio::test]
    async fn answer_with_stale_request_id_does_not_pop_another_prompt() {
        use std::io::Read;
        use std::os::unix::fs::OpenOptionsExt;
        let d = std::env::temp_dir().join(format!("mttyd-answer-id-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let hub = Hub::for_test(&d);
        let sf = d.join("s.claude.json");
        std::fs::write(side(&sf, "headless"), "{}").unwrap();
        let in_path = side(&sf, "in");
        let c = std::ffi::CString::new(in_path.to_str().unwrap()).unwrap();
        assert_eq!(unsafe { libc::mkfifo(c.as_ptr(), 0o600) }, 0);
        let mut reader = std::fs::OpenOptions::new().read(true).custom_flags(libc::O_NONBLOCK).open(&in_path).unwrap();

        {
            let mut g = lock(&hub);
            let run = g.run_for(&sf).unwrap();
            let mut none = |_: &str| vec![];
            run.parser.feed(&json!({ "type": "control_request", "request_id": "req-1", "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": { "command": "echo 1" } } }).to_string(), &mut none);
            run.parser.feed(&json!({ "type": "control_request", "request_id": "req-2", "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": { "command": "echo 2" } } }).to_string(), &mut none);
        }

        // Stale id: succeeds cleanly without popping req-1 or req-2 or writing to FIFO.
        answer_headless(&hub, &sf, Some(0), None, Some("stale-req")).await.unwrap();
        {
            let g = lock(&hub);
            let pending = &g.runs.get(&sf).unwrap().parser.state.pending;
            assert_eq!(pending.len(), 2);
            assert!(pending.contains_key("req-1") && pending.contains_key("req-2"));
        }
        let mut buf = [0u8; 256];
        // O_NONBLOCK read on a FIFO with no writer returns Ok(0) (EOF) or WouldBlock.
        assert!(matches!(reader.read(&mut buf), Ok(0) | Err(_)));

        // Matching id: pops only req-2 and writes its control_response.
        answer_headless(&hub, &sf, Some(0), None, Some("req-2")).await.unwrap();
        {
            let g = lock(&hub);
            let pending = &g.runs.get(&sf).unwrap().parser.state.pending;
            assert_eq!(pending.len(), 1);
            assert!(pending.contains_key("req-1"));
        }
        let n = reader.read(&mut buf).unwrap();
        let written: Value = serde_json::from_slice(&buf[..n]).unwrap();
        assert_eq!(written["response"]["request_id"], "req-2");
        assert_eq!(written["response"]["response"]["behavior"], "allow");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[tokio::test]
    async fn subagent_auto_deny_timeout_denies_with_expected_message() {
        use std::io::Read;
        use std::os::unix::fs::OpenOptionsExt;
        let d = std::env::temp_dir().join(format!("mttyd-auto-deny-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let hub = Hub::for_test(&d);
        hub.set_subagent_perm_timeout_mins(2);
        let sf = d.join("s.claude.json");
        std::fs::write(side(&sf, "headless"), "{}").unwrap();
        let in_path = side(&sf, "in");
        let c = std::ffi::CString::new(in_path.to_str().unwrap()).unwrap();
        assert_eq!(unsafe { libc::mkfifo(c.as_ptr(), 0o600) }, 0);
        let mut reader = std::fs::OpenOptions::new().read(true).custom_flags(libc::O_NONBLOCK).open(&in_path).unwrap();

        let base_t = 1_000_000u64;
        {
            let mut g = lock(&hub);
            let run = g.run_for(&sf).unwrap();
            let mut none = |_: &str| vec![];
            run.parser.feed(&json!({ "type": "control_request", "request_id": "main-1", "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": { "command": "ls" } } }).to_string(), &mut none);
            run.parser.feed(&json!({ "type": "control_request", "request_id": "sub-old", "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": { "command": "rm -rf /tmp/x" }, "agent_id": "ag-1" } }).to_string(), &mut none);
            run.parser.feed(&json!({ "type": "control_request", "request_id": "sub-fresh", "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": { "command": "pwd" }, "agent_id": "ag-2" } }).to_string(), &mut none);
            run.parser.state.pending.get_mut("main-1").unwrap().at = base_t;
            run.parser.state.pending.get_mut("sub-old").unwrap().at = base_t;
            run.parser.state.pending.get_mut("sub-fresh").unwrap().at = base_t + 100_000;
        }

        // At base_t + 120_000 (2 min): only sub-old expires; main-1 (no agent_id) and sub-fresh stay.
        let expired = watch::expire_subagent_permissions(&hub, base_t + 120_000).await;
        assert_eq!(expired.len(), 1);
        assert_eq!(expired[0].1, "sub-old");
        {
            let g = lock(&hub);
            let pending = &g.runs.get(&sf).unwrap().parser.state.pending;
            assert!(pending.contains_key("main-1"));
            assert!(!pending.contains_key("sub-old"));
            assert!(pending.contains_key("sub-fresh"));
        }
        let mut buf = [0u8; 512];
        let n = reader.read(&mut buf).unwrap();
        let written: Value = serde_json::from_slice(&buf[..n]).unwrap();
        assert_eq!(written["response"]["request_id"], "sub-old");
        assert_eq!(written["response"]["response"]["behavior"], "deny");
        assert_eq!(written["response"]["response"]["message"], "the user did not answer");
        let _ = std::fs::remove_dir_all(&d);
    }
}
