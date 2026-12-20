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
        let st = if capable { g.run_for(&sf).map(|r| r.parser.state.clone()) } else { None };
        let prompt = if st.is_some() { pending_permission(&mut g, &sf).map(|(_, c)| c.prompt).unwrap_or(Value::Null) } else { Value::Null };
        // A plan limit stops the window: when it resets, and whether the chat waits for it.
        let limit = st.as_ref().and_then(|st| if claude { reader::limit_of(hub, &mut g, &window, st) } else { reader::other_limit(st) });
        if let Some(lim) = &limit {
            // Every limit waits by itself: the last message goes again after the reset, or after 15 min when no reset is known.
            if !g.limit_declined.contains(&name) && !g.durable.has("limitWaits", &name) {
                let at = lim.get("resetsAt").and_then(Value::as_f64).unwrap_or((now_ms() / 1000 + 15 * 60) as f64);
                g.durable.set("limitWaits", &name, json!(at));
                g.limit_clear.insert(name.clone(), sf.clone());
            }
        }
        let limit = limit.map(|mut l| {
            let wait = g.durable.get("limitWaits", &name).cloned();
            l["wait"] = json!(wait.is_some());
            l["at"] = wait.or_else(|| l.get("resetsAt").cloned()).unwrap_or(Value::Null);
            l
        });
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
    row.insert("limit".into(), limit.unwrap_or(Value::Null));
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
