//! The chat messages of a link (`handle`) and the glitch report.

use super::*;

/// A report for a glitch: what the window shows and what mttyd knows of it. It stays on the phone.
pub(super) async fn glitch_report(hub: &Arc<Hub>, session: &str) -> Result<String> {
    let (window, _) = window_of(hub, session).await.ok_or_else(|| anyhow!("can't find session: {session}"))?;
    let sf = lock(hub).status_file(session, &window);
    let r = hub.host().await?.request("screen", json!({ "id": session, "from": 0, "joined": true })).await?;
    let screen = r.get("lines").and_then(Value::as_array).map(|l| l.iter().filter_map(Value::as_str).collect::<Vec<_>>().join("\n")).unwrap_or_default();
    let tail = |p: PathBuf| std::fs::read_to_string(p).map(|t| { let l: Vec<&str> = t.split('\n').collect(); l[l.len().saturating_sub(60)..].join("\n") }).unwrap_or_else(|_| "(none)".into());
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
            f.links.add(l.tx.clone(), l.visible);
        }
    }
    match t {
        "send" => {
            {
                let mut g = lock(&hub);
                g.durable.delete("limitWaits", &target);
                g.limit_declined.remove(&target); // a new message of the user: the next limit waits by itself again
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
                        Some(c) => crate::send_json(&tx, json!({ "t": "send-failed", "session": s, "cid": c, "error": e })),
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
            let q: Vec<Value> = g.queues.get(&target).cloned().unwrap_or_default().into_iter().filter(|x| x.get("id") != Some(&id)).collect();
            g.set_queue(&target, q);
            g.tell_queue(&target);
        }
        "stop" => match headless_of(&hub, &target).await {
            Some(sf) => headless_write(&hub, &sf, &control_request(&format!("stop-{}", now_ms()), json!({ "subtype": "interrupt" }))).await?,
            // A terminal window: Esc stops the turn of the agent.
            None => hub.host().await?.write(&target, b"\x1b").await?,
        },
        "answer" => answer(&hub, &target, m.get("index").and_then(Value::as_u64).map(|i| i as usize), m.get("answers")).await?,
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
                send_text(&hub, &target, &format!("/effort {level}"), None).await?;
            }
            if let Some(r) = lock(&hub).runs.get_mut(&sf) {
                r.parser.state.effort = Some(level.clone()); // the bridge takes it for the next turn
            }
        }
        // The limit card: every limit waits by itself. `on` false: Don't Continue; `on` true: continue at `resetsAt`.
        "limit-wait" => {
            let at = m.get("resetsAt").and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|x| x.parse().ok()))).unwrap_or(f64::NAN);
            let mut g = lock(&hub);
            if truthy(m.get("on")) && at.is_finite() && at > 0.0 {
                g.durable.set("limitWaits", &target, json!(at));
                g.limit_declined.remove(&target);
            } else {
                g.durable.delete("limitWaits", &target);
                g.limit_declined.insert(target.clone());
            }
        }
        // The same chat on another Claude Code account: the limit card offers it.
        // [retry] (the limit card): the message that hit the limit goes again on the new account.
        "account" => {
            let last = if m.get("retry").and_then(Value::as_bool).unwrap_or(false) { lock(&hub).last_sent(&target) } else { String::new() };
            switch_account(&hub, &target, s(m, "to")).await?;
            l.reply(json!({ "t": "interface", "session": target, "to": m.get("to") }));
            if !last.trim().is_empty() {
                send_chained(&hub, &target, &last).await?;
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
            let mtime = std::fs::metadata(src)
                .ok()
                .and_then(|md| md.modified().ok())
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64);
            if let (Some(want), Some(have)) = (m.get("mtime").and_then(|v| v.as_u64()), mtime) {
                if want == have {
                    l.reply(json!({ "t": "image", "src": src, "unchanged": true }));
                    return Ok(true);
                }
            }
            match image(&hub, src, l.session.as_deref()).await {
                Ok((mime, data)) => l.reply(json!({ "t": "image", "src": src, "mime": mime, "data": data, "mtime": mtime })),
                Err(e) => l.reply(json!({ "t": "image", "src": src, "error": e.to_string() })),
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
