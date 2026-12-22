//! The chat of a session over its life: the row decoration, follow and leave, alerts, forget, respawn and the new-session hook.

use super::*;

/// A newer Codex: Codex checks it itself and writes ~/.codex/version.json. Its terminal asks; a chat only window has no
/// screen, so the chat gets the notice. None when the installed version is the latest or the user skipped this one in Codex.
pub(super) fn codex_update(home: &Path) -> Option<Value> {
    let v = read_json(&home.join(".codex").join("version.json"));
    let latest = v.get("latest_version").and_then(Value::as_str).filter(|x| !x.is_empty())?;
    let have = read_json(&home.join(".local/lib/node_modules/@openai/codex/package.json")).get("version").and_then(Value::as_str).filter(|x| !x.is_empty())?.to_string();
    if v.get("dismissed_version").and_then(Value::as_str) == Some(latest) {
        return None;
    }
    // Each part as JS `Number()` gives it, NaN for a missing or odd one; `||` skips a 0 and a NaN.
    let parts = |x: &str| -> Vec<f64> { x.split(['.', '-']).take(3).map(|p| if p.trim().is_empty() { 0.0 } else { p.trim().parse().unwrap_or(f64::NAN) }).collect() };
    let (a, b) = (parts(latest), parts(&have));
    let d = |i: usize| a.get(i).copied().unwrap_or(f64::NAN) - b.get(i).copied().unwrap_or(f64::NAN);
    let newer = [d(0), d(1)].into_iter().find(|x| *x != 0.0 && !x.is_nan()).unwrap_or(d(2));
    (newer > 0.0).then(|| json!({ "agent": "codex", "name": "Codex", "version": latest, "have": have }))
}

/// Maximum automatic retries when a usage limit has no known reset time.
pub(crate) const MAX_UNKNOWN_LIMIT_RETRIES: u64 = 3;

/// Applies auto-wait arming, retry cap, dismissal check, and cache-aware handoff fields to a raw limit object.
/// Returns `None` when no limit applies or when the current limit was dismissed.
pub(crate) fn decorate_limit(g: &mut Inner, name: &str, sf: &Path, st: Option<&headless::StreamState>, raw_limit: Option<Value>, now_sec: f64) -> Option<Value> {
    let mut l = raw_limit?;
    let err = st.and_then(|s| s.error.as_deref());
    if is_limit_dismissed(g.durable.get("limitDismissed", name).and_then(Value::as_str), &l, err) {
        return None;
    }
    let unknown_reset = l.get("resetsAt").is_none_or(Value::is_null);
    let retries = g.durable.get("limitRetries", name).and_then(Value::as_u64).unwrap_or(0);
    let capped = unknown_reset && retries >= MAX_UNKNOWN_LIMIT_RETRIES;
    // The account can be at 100 % because of another chat: only a limit that failed the last turn of this chat waits by itself.
    let failed = err.is_some_and(|e| notices::limit_info(e, 0).is_some());
    // The last message goes again after the reset, or after 15 min when no reset is known.
    if failed && !g.durable.has("limitDeclined", name) && !g.durable.has("limitWaits", name) && !capped {
        let at = l.get("resetsAt").and_then(Value::as_f64).unwrap_or(now_sec + 15.0 * 60.0);
        g.durable.set("limitWaits", name, json!(at));
        if unknown_reset {
            g.durable.set("limitWaitUnknown", name, json!(true));
        } else {
            g.durable.delete("limitWaitUnknown", name);
        }
        g.limit_clear.insert(name.to_string(), sf.to_path_buf());
    }
    let wait = g.durable.get("limitWaits", name).cloned();
    let at_val = wait.clone().or_else(|| l.get("resetsAt").cloned()).unwrap_or(Value::Null);
    let at_sec = at_val.as_f64().unwrap_or(now_sec);
    let mode = limit_mode_of(&g.durable, name);
    let (will_hand_off, cold_tokens) = st.map(|s| usage::limit_handoff(s, at_sec, &mode)).unwrap_or((mode == "new", None));
    l["wait"] = json!(wait.is_some());
    l["at"] = at_val;
    l["mode"] = json!(mode);
    l["willHandOff"] = json!(will_hand_off);
    l["coldTokens"] = json!(cold_tokens);
    Some(l)
}

/// Adds the chat fields of one session to its row in `sessions`/`status`: busy, prompt, mode, shells, shellTools,
/// cronTools, chat, caps, login, headless, limit, external, update, title, reply, replyAt, ready.
/// `host` is the PTY host entry of the session (id, name, cwd, title, status).
pub async fn decorate(hub: &Arc<Hub>, row: &mut Map<String, Value>, host: &Value) {
    let name = row.get("name").and_then(Value::as_str).unwrap_or("").to_string();
    let window = row.get("window").and_then(Value::as_str).unwrap_or("shell").to_string();
    let path = row.get("path").and_then(Value::as_str).unwrap_or("").to_string();
    let conf = hub.cfg.conf.clone();
    let sf = hub.cfg.status.join(format!("{name}.{window}.json"));
    let claude = kinds::is_claude(&conf, &window);
    let kind = kinds::kind_of(&conf, &window);
    let capable = kinds::headless_capable(&conf, &window);
    // The stream is read with no chat lock held; under the lock the run then only takes the new state.
    if capable {
        let (h, f) = (hub.clone(), sf.clone());
        let _ = tokio::task::spawn_blocking(move || sync_run(&h, &f)).await;
    }
    let (st, prompt, limit, reply) = {
        let mut g = lock(hub);
        g.rows.insert(name.clone(), RowInfo { window: window.clone(), cwd: path.clone(), created: host.get("created").and_then(Value::as_u64).unwrap_or(0) });
        let mut st = if capable {
            let st = g.run_for(&sf).map(|r| r.parser.state.clone());
            g.clear_limit_on_ok_turn(&name, &sf);
            st
        } else {
            None
        };
        let prompt = if st.is_some() { pending_permission(&mut g, &sf, hub.subagent_perm_timeout_mins(), None).map(|(_, c)| c.prompt).unwrap_or(Value::Null) } else { Value::Null };
        // A plan limit stops the window: when it resets, and whether the chat waits for it.
        let raw_limit = st.as_mut().and_then(|st| if claude { reader::limit_of(hub, &mut g, &window, st) } else { reader::other_limit(st) });
        if let (Some(st), Some(r)) = (&st, g.runs.get_mut(&sf)) {
            r.parser.state.frozen_limit = st.frozen_limit.clone();
        }
        let limit = decorate_limit(&mut g, &name, &sf, st.as_ref(), raw_limit, (now_ms() / 1000) as f64);
        (st, prompt, limit, g.last_replies.get(&name).cloned())
    };
    // A terminal window is a plain terminal: its busy state is the OSC 7501 state of the program (set by the caller). A
    // chat-only window has its state from the stream of its process.
    if let Some(st) = &st {
        row.insert("busy".into(), json!(st.busy));
        row.insert("mode".into(), json!(st.permission_mode.as_deref().and_then(hl_mode)));
        row.insert("shells".into(), json!(st.bg.len()));
        row.insert("shellTools".into(), Value::Array(st.bg.values().cloned().collect()));
        row.insert("cronTools".into(), json!(cron_tools(st, now_ms())));
        // The helpers that work on after the turn (its own subagents and the other agents it handed a task to), and a last turn that ended with an error (a limit has its own card).
        row.insert("helpers".into(), json!(st.agents.len() + crate::delegates::running(&name)));
        row.insert("failed".into(), json!(!st.busy && st.error.is_some() && limit.is_none()));
        row.insert("prompt".into(), prompt);
        // A bridge that signs its agent in over ACP names the link of the sign-in page.
        let login = st.auth.as_ref().map(|(url, _)| {
            let code = url.split(['?', '&']).find_map(|p| p.strip_prefix("user_code=")).map(str::to_string);
            let mut l = json!({ "url": url, "code": false, "title": format!("Sign In to {}", kinds::agent_name(&kind).unwrap_or(&window)) });
            if let Some(c) = code.filter(|c| !c.is_empty()) {
                l["shown"] = json!(c);
            }
            l
        });
        row.insert("login".into(), login.unwrap_or(Value::Null));
    }
    // The conversation id: a resume of a chat that is open already opens this session. A Claude Code terminal names it in
    // its status line.
    let chat = match &st {
        Some(st) => st.session_id.clone().or_else(|| read_json(&side(&sf, "headless")).get("sessionId").and_then(Value::as_str).map(str::to_string)),
        None if claude => read_json(&sf).get("session_id").and_then(Value::as_str).map(str::to_string),
        None => crate::agents::chat_id(hub, &name),
    };
    row.insert("chat".into(), json!(chat));
    if let Some(lim) = limit {
        row.insert("limit".into(), lim);
    } else {
        row.remove("limit");
    }
    // A window that follows a chat that runs outside mtty: the other process while it lives (the same start time, so a
    // reused pid does not count; a Codex chat with no process counts while its rollout is new). It takes a message only
    // after that process ended.
    let ext = crate::agents::external_of(&hub.cfg, &name, &window);
    let mut ready = true;
    if let Some((m, alive)) = &ext {
        ready = !alive;
        row.insert("external".into(), if *alive { json!({ "pid": m.get("pid"), "since": m.get("since") }) } else { Value::Null });
    }
    let chat_mode = st.is_some() || ext.is_some();
    row.insert("caps".into(), crate::agents::caps(&window, chat_mode));
    row.insert("headless".into(), json!(chat_mode));
    if window == "codex" && st.is_some() {
        row.insert("update".into(), codex_update(&hub.cfg.home).unwrap_or(Value::Null));
    }
    row.insert("ready".into(), json!(ready));
    // The app shows the plain title. pi and Oh My Pi put their state in the title: they get none, so the app shows the name.
    let plain = if kind == "pi" { String::new() } else { text::plain_title(s(host, "title")) };
    let snap = reader::title_snap(&lock(hub), &name, chat.as_deref());
    let (title, live) = {
        let (h, home, conf, window, path, chat) = (hub.clone(), hub.cfg.home.clone(), conf.clone(), window.clone(), path.clone(), chat.clone());
        tokio::task::spawn_blocking(move || reader::title_for(&h, &home, &conf, &snap, &plain, &window, &path, chat.as_deref())).await.unwrap_or_default()
    };
    if let (Some(t), Some(c)) = (live, &chat) {
        lock(hub).live_titles.insert(c.clone(), (now_ms(), t));
    }
    row.insert("title".into(), json!(title));
    if let Some((text, at)) = reply {
        row.insert("reply".into(), json!(text));
        row.insert("replyAt".into(), json!(at));
    }
}

/// A link follows a session (`follow`, `attach`): join its chat feed, send the queue and the chat (a reset first).
pub async fn on_follow(l: &mut Link, session: &str) {
    let hub = l.hub.clone();
    {
        let mut g = lock(&hub);
        let followers = g.followers.entry(session.to_string()).or_default();
        let new_link = !followers.iter().any(|t| t.same_channel(&l.tx));
        if new_link {
            followers.push(l.tx.clone());
        }
        let fresh_feed = !g.feeds.contains_key(session);
        let f = g.feeds.entry(session.to_string()).or_insert_with(|| Feed { links: Default::default(), log: Default::default(), reader: reader::Reader::default(), images: Default::default(), reading: 0, delegate_ids: Default::default(), forget: false });
        let joined = f.links.list.iter().any(|(t, _)| t.same_channel(&l.tx));
        if !joined {
            if !f.links.list.is_empty() {
                // One reset with every item of the log: the app merges the items in order but draws the chat once.
                match f.log.replay() {
                    Some(msgs) => {
                        for m in msgs {
                            l.reply(m);
                        }
                    }
                    // The replay is too long: the next read sends the whole chat to every link.
                    None if f.reading != 0 => f.forget = true,
                    None => f.reader.forget(),
                }
            }
            f.links.add(l.tx.clone(), l.visible);
        }
        if fresh_feed {
            reader::spawn_ticker(hub.clone(), session.to_string());
        }
        // The messages that wait from an earlier look at this session.
        l.reply(json!({ "t": "queue", "session": session, "list": g.queue_list(session) }));
    }
    // The chat is read once the status names the window, not at the next tick: a tab switch shows its chat at once.
    let s = session.to_string();
    let _ = tokio::task::spawn_blocking(move || reader::tick(&hub, &s)).await;
}

/// A link stops following `session` (another follow or a close).
pub async fn on_leave(l: &mut Link, session: &str) {
    let mut g = lock(&l.hub);
    if let Some(f) = g.followers.get_mut(session) {
        f.retain(|t| !t.same_channel(&l.tx));
        if f.is_empty() {
            g.followers.remove(session);
        }
    }
    let empty = g.feeds.get_mut(session).is_some_and(|f| f.links.remove(&l.tx));
    if empty {
        g.feeds.remove(session); // its ticker sees the feed gone and stops
    }
}

/// The alerts that waited for a link (the app was closed): main.rs calls this when a link opens.
/// An alert for every app (done, waiting): kept for a link that connects later (replay_alerts).
pub async fn alert(hub: &Arc<Hub>, a: Value) {
    let clients: Vec<Sender> = hub.clients.lock().await.values().cloned().collect();
    lock(hub).alert(&clients, a);
}

pub async fn replay_alerts(hub: &Arc<Hub>, tx: &Sender) {
    let fresh: Vec<Value> = {
        let mut g = lock(hub);
        let now = now_ms();
        g.missed_alerts.drain(..).filter(|(at, _)| now - at < 600_000).map(|(_, a)| a).collect()
    };
    for a in fresh {
        let mut m = json!({ "t": "alert" });
        if let (Value::Object(o), Value::Object(x)) = (&mut m, a) {
            o.extend(x);
        }
        crate::send_json(tx, m);
    }
}

/// A session ended by `kill`: the chat forgets it (forgetSession and respawned of server.js), and its send chain ends.
pub fn forget(hub: &Hub, name: &str) {
    let mut g = lock(hub);
    g.forget_session(name);
    g.respawned(name);
    drop(g);
    hub.chat.chain.forget(name);
}

/// A session started (`newSession` of server.js): a new chat for the reader, whatever name it has.
pub fn respawned(hub: &Hub, name: &str) {
    lock(hub).respawned(name);
}

/// A `new` message made session `session`: a new chat waits for its first message (it makes the title); a resume does not.
pub fn on_new(hub: &Hub, session: &str, m: &Value) {
    let mut g = lock(hub);
    if truthy(m.get("resume")) {
        g.durable.delete("firstMessages", session);
    } else {
        g.durable.set("firstMessages", session, json!(""));
    }
}

/// A link tells whether a screen shows it: a feed that no visible link follows reads its chat slowly.
pub fn set_visible(hub: &Hub, tx: &Sender, session: Option<&str>, on: bool) {
    let Some(s) = session else { return };
    if let Some(f) = lock(hub).feeds.get_mut(s) {
        f.links.set_visible(tx, on);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mark_sent_clears_stale_error_and_frozen_limit() {
        let d = std::env::temp_dir().join(format!("mttyd-mark-sent-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let mut g = Inner::new(&d, &d, &d);
        let sf = d.join("s.codex.json");
        std::fs::write(side(&sf, "headless"), "{}").unwrap();
        {
            let r = g.run_for(&sf).unwrap();
            r.parser.state.error = Some("Rate limit exceeded, try again in 5 minutes".into());
            r.parser.state.frozen_limit = Some(("Rate limit exceeded, try again in 5 minutes".into(), Some(12345)));
            r.mark_sent();
            assert!(r.parser.state.busy);
            assert!(r.parser.state.error.is_none());
            assert!(r.parser.state.frozen_limit.is_none());
        }
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn unknown_reset_retries_cap_at_three() {
        let d = std::env::temp_dir().join(format!("mttyd-retry-cap-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let mut g = Inner::new(&d, &d, &d);
        let sf = d.join("s.codex.json");
        let st = headless::StreamState { error: Some("Usage limit reached".into()), ..Default::default() };
        let raw = json!({ "resetsAt": null, "accounts": [], "retry": true });

        // Retries 0, 1, 2: auto-arms limitWaits.
        for retry_idx in 0..MAX_UNKNOWN_LIMIT_RETRIES {
            g.durable.set("limitRetries", "s", json!(retry_idx));
            g.durable.delete("limitWaits", "s");
            let out = decorate_limit(&mut g, "s", &sf, Some(&st), Some(raw.clone()), 10_000.0).unwrap();
            assert_eq!(out["wait"], json!(true), "retry {retry_idx} should auto-arm");
            assert!(g.durable.has("limitWaits", "s"));
        }

        // Retry 3 (at cap): stops auto-re-arming.
        g.durable.set("limitRetries", "s", json!(MAX_UNKNOWN_LIMIT_RETRIES));
        g.durable.delete("limitWaits", "s");
        let out = decorate_limit(&mut g, "s", &sf, Some(&st), Some(raw), 10_000.0).unwrap();
        assert_eq!(out["wait"], json!(false));
        assert!(!g.durable.has("limitWaits", "s"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn dismiss_persists_in_durable_and_omits_limit_across_reload() {
        let d = std::env::temp_dir().join(format!("mttyd-dismiss-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let sf = d.join("s.claude.json");
        let raw = json!({ "resetsAt": 20_000.0, "accounts": [], "retry": false });
        let key = limit_dismiss_key(&raw, None);

        {
            let mut g = Inner::new(&d, &d, &d);
            g.durable.set("limitDismissed", "s", json!(key));
            g.durable.flush();
            assert!(decorate_limit(&mut g, "s", &sf, None, Some(raw.clone()), 10_000.0).is_none());
        }

        // Reload durable state (simulating mttyd restart): still dismissed for same resetsAt.
        let mut g2 = Inner::new(&d, &d, &d);
        assert!(decorate_limit(&mut g2, "s", &sf, None, Some(raw), 10_000.0).is_none());

        // A later, different limit (new resetsAt) that fails a turn is NOT dismissed and auto-arms again.
        let st = headless::StreamState { error: Some("You've hit your limit · resets 6pm".into()), ..Default::default() };
        let newer = json!({ "resetsAt": 30_000.0, "accounts": [], "retry": false });
        let out = decorate_limit(&mut g2, "s", &sf, Some(&st), Some(newer), 10_000.0).unwrap();
        assert_eq!(out["wait"], json!(true));
        assert_eq!(out["mode"], json!("auto"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn a_limit_that_another_chat_hit_arms_no_wait() {
        let d = std::env::temp_dir().join(format!("mttyd-other-limit-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let mut g = Inner::new(&d, &d, &d);
        let sf = d.join("s.claude.json");
        let raw = json!({ "resetsAt": 20_000.0, "accounts": [], "retry": false });
        // The last turn ended well, or failed for another reason: the card shows, and nothing is sent again.
        for error in [None, Some("Credit balance is too low".to_string())] {
            let st = headless::StreamState { error, ..Default::default() };
            let out = decorate_limit(&mut g, "s", &sf, Some(&st), Some(raw.clone()), 10_000.0).unwrap();
            assert_eq!((&out["wait"], &out["at"]), (&json!(false), &json!(20_000.0)));
            assert!(!g.durable.has("limitWaits", "s"));
        }
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn dismiss_survives_restart_for_relative_time_limits() {
        let d = std::env::temp_dir().join(format!("mttyd-dismiss-rel-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let sf = d.join("s.agy.json");
        let st = headless::StreamState {
            error: Some("⚠ Individual quota reached. Resets in 32m41s.".into()),
            ..Default::default()
        };
        let raw_before = json!({ "resetsAt": 20_000.0, "accounts": [], "retry": true });
        let key = limit_dismiss_key(&raw_before, st.error.as_deref());
        assert!(key.starts_with("err:"));

        {
            let mut g = Inner::new(&d, &d, &d);
            g.durable.set("limitDismissed", "s", json!(key));
            g.durable.flush();
            assert!(decorate_limit(&mut g, "s", &sf, Some(&st), Some(raw_before), 10_000.0).is_none());
        }

        // After restart, relative duration re-parses to a shifted resetsAt, but error text matches.
        let mut g2 = Inner::new(&d, &d, &d);
        let raw_after = json!({ "resetsAt": 20_600.0, "accounts": [], "retry": true });
        assert!(decorate_limit(&mut g2, "s", &sf, Some(&st), Some(raw_after), 10_600.0).is_none());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn ok_turn_clears_limit_waits_and_dismissed() {
        let d = std::env::temp_dir().join(format!("mttyd-ok-turn-{}-{}", std::process::id(), now_ms()));
        std::fs::create_dir_all(&d).unwrap();
        let mut g = Inner::new(&d, &d, &d);
        let sf = d.join("s.claude.json");
        std::fs::write(side(&sf, "headless"), "{}").unwrap();
        g.run_for(&sf).unwrap();
        g.durable.set("limitWaits", "s", json!(20_000.0));
        g.durable.set("limitDismissed", "s", json!("at:20000"));
        g.durable.set("limitRetries", "s", json!(2));

        // Feed a successful turn result.
        let mut none = |_: &str| vec![];
        g.runs.get_mut(&sf).unwrap().parser.feed(&json!({ "type": "result", "is_error": false, "result": "done" }).to_string(), &mut none);
        g.clear_limit_on_ok_turn("s", &sf);

        assert!(!g.durable.has("limitWaits", "s"));
        assert!(!g.durable.has("limitDismissed", "s"));
        assert!(!g.durable.has("limitRetries", "s"));
        let _ = std::fs::remove_dir_all(&d);
    }
}
