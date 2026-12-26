//! Sending a message to a chat: the window and pipe of a session, the queue, local commands, mode and account switches, permission answers.

use super::*;

/// The window and the folder of a live session, from the host list.
pub(super) async fn window_of(hub: &Arc<Hub>, session: &str) -> Option<(String, String)> {
    let list = hub.host_sessions().await;
    let x = list.iter().find(|x| x.get("id").and_then(Value::as_str) == Some(session))?;
    let names = crate::harness::list(&hub.cfg.conf);
    let win = s(x, "name").to_string();
    let window = if names.contains(&win) { win } else { "shell".into() };
    let cwd = Some(s(x, "cwd").to_string()).filter(|c| !c.is_empty()).unwrap_or_else(|| hub.cfg.home.display().to_string());
    Some((window, cwd))
}

/// The status file of the chat-only run of a session, or None for a terminal window or no session.
pub(super) async fn headless_of(hub: &Arc<Hub>, session: &str) -> Option<PathBuf> {
    let (window, _) = window_of(hub, session).await?;
    if !kinds::headless_capable(&hub.cfg.conf, &window) {
        return None;
    }
    let sf = hub.cfg.status.join(format!("{session}.{window}.json"));
    let (h, f) = (hub.clone(), sf.clone());
    let _ = tokio::task::spawn_blocking(move || sync_run(&h, &f)).await;
    lock(hub).run_for(&sf).map(|r| r.sf.clone())
}

pub(super) fn pipe_of(hub: &Hub, sf: &Path) -> Option<Arc<tokio::sync::Mutex<fifo::Pipe>>> {
    lock(hub).runs.get(sf).map(|r| r.pipe.clone())
}

/// Writes one JSON line into the input pipe of a chat-only run: never into a pipe with no reader or an old FIFO.
pub(super) async fn headless_write(hub: &Hub, sf: &Path, message: &Value) -> Result<()> {
    let pipe = pipe_of(hub, sf).ok_or_else(|| anyhow!(fifo::GONE))?;
    let mut p = pipe.lock().await;
    p.write(sf, json_line(message).as_bytes(), Duration::from_secs(30)).await
}

/// Waits up to 10 s until the pipe has a reader (the window can start after the message). False: no reader came.
pub(super) async fn pipe_ready(hub: &Hub, sf: &Path) -> bool {
    let Some(pipe) = pipe_of(hub, sf) else { return false };
    let end = now_ms() + 10_000;
    loop {
        if pipe.lock().await.ready(sf) {
            return true;
        }
        if now_ms() >= end {
            return false;
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
}

/// Hands one message to the agent of a chat-only run: `full` is what goes in, `text` the words of the user. `own`: a message of
/// the user, not a note of mttyd. A message of the user gets a checkpoint of the files before it, and the first one after a
/// rewind tells the agent of it.
#[allow(clippy::too_many_arguments)]
async fn hand_over(hub: &Arc<Hub>, session: &str, sf: &Path, text: &str, full: &str, images: &[headless::Image], uuid: Option<&str>, own: bool) -> Result<()> {
    if !pipe_ready(hub, sf).await {
        bail!(fifo::GONE);
    }
    // Until the message is in: no rewind starts meanwhile.
    let _gate = crate::checkpoints::before(hub, session, sf, text, own).await;
    // A slash command takes all text after it as its arguments: the note waits for the next message.
    let rewound = if own && !text.trim_start().starts_with('/') { lock(hub).durable.get("rewound", session).cloned() } else { None };
    let full = if rewound.is_some() { crate::checkpoints::with_note(full) } else { full.to_string() };
    headless_write(hub, sf, &user_message(&full, images, uuid)).await?;
    // Busy only after a good write: a write that fails leaves no turn that waits for ever.
    mark_sent(hub, sf, session, text, own);
    if rewound.is_some() {
        let mut g = lock(hub);
        g.durable.delete("rewound", session);
        g.durable.flush();
    }
    Ok(())
}

fn mark_sent(hub: &Hub, sf: &Path, session: &str, text: &str, record_last_sent: bool) {
    let mut g = lock(hub);
    if let Some(r) = g.runs.get_mut(sf) {
        r.mark_sent();
    }
    if record_last_sent {
        g.keep_last(session, text, &[]);
    }
}

/// `/effort` of a chat-only Claude Code. It is no message of the user: the message that a limit wait sends again stays, and
/// the limit card stays.
pub(super) async fn send_effort(hub: &Arc<Hub>, session: &str, sf: &Path, level: &str) -> Result<()> {
    let limit = lock(hub).runs.get(sf).map(|r| (r.parser.state.error.clone(), r.parser.state.frozen_limit.clone()));
    send_text_inner(hub, session, &format!("/effort {level}"), None, false).await?;
    if let (Some(r), Some((error, frozen))) = (lock(hub).runs.get_mut(sf), limit) {
        r.parser.state.error = error;
        r.parser.state.frozen_limit = frozen;
    }
    Ok(())
}

/// Types text into a terminal window as one bracketed paste: its line breaks do not send it. A key right after the paste
/// must come in a later read: OpenCode took an Enter in the same read as part of the paste.
pub(super) async fn paste_text(hub: &Arc<Hub>, session: &str, text: &str) -> Result<()> {
    hub.host().await?.write_whole(session, format!("\x1b[200~{text}\x1b[201~").as_bytes()).await?;
    tokio::time::sleep(Duration::from_millis(60)).await;
    Ok(())
}

/// Sends a message to a session. A shell gets the text and a Return; a chat-only agent a user message on its pipe (or a
/// local answer for a slash command it cannot run); an agent in a terminal a bracketed paste and a Return.
pub async fn send(hub: &Arc<Hub>, session: &str, text: &str) -> Result<()> {
    send_text(hub, session, text, None).await
}

pub(super) async fn send_text(hub: &Arc<Hub>, session: &str, text: &str, uuid: Option<&str>) -> Result<()> {
    send_text_inner(hub, session, text, uuid, true).await
}

async fn send_text_inner(hub: &Arc<Hub>, session: &str, text: &str, uuid: Option<&str>, record_last_sent: bool) -> Result<()> {
    let Some((window, _)) = window_of(hub, session).await else { bail!("can't find session: {session}") };
    // A shell has no paste box: the text and a Return go as typed.
    if window == "shell" {
        hub.host().await?.write_whole(session, format!("{text}\r").as_bytes()).await?;
        if record_last_sent {
            lock(hub).keep_last(session, text, &[]);
        }
        return Ok(());
    }
    if let Some(sf) = headless_of(hub, session).await {
        if try_local_command(hub, session, &sf, text).await? || try_bridge_slash(hub, session, &sf, text).await? {
            lock(hub).cids.cancel_text(session, text);
            return Ok(());
        }
        return hand_over(hub, session, &sf, text, text, &[], uuid, record_last_sent).await;
    }
    // An empty text (an image with no words) has no paste: only the Return goes.
    if !text.is_empty() {
        paste_text(hub, session, text).await?;
    }
    hub.host().await?.write_whole(session, b"\r").await?;
    if record_last_sent {
        lock(hub).keep_last(session, text, &[]);
    }
    Ok(())
}

/// The bridge slash commands of a chat-only ACP window (/model, /new, /status, /add-dir, /help): the bridge runs them (a
/// `slash` control request). Any other slash command goes to the agent as text: ACP agents run their own commands.
pub(super) async fn try_bridge_slash(hub: &Arc<Hub>, session: &str, sf: &Path, text: &str) -> Result<bool> {
    let t = text.trim();
    let Some(rest) = t.strip_prefix('/') else { return Ok(false) };
    let (name, args) = rest.split_once(char::is_whitespace).unwrap_or((rest, ""));
    if name.is_empty() || !name.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '-') {
        return Ok(false);
    }
    let Some((window, _)) = window_of(hub, session).await else { return Ok(false) };
    let name = name.to_lowercase();
    if !kinds::is_acp(&kinds::kind_of(&hub.cfg.conf, &window)) || !crate::acp_bridge::SLASH.iter().any(|(n, _)| *n == name) {
        return Ok(false);
    }
    headless_write(hub, sf, &control_request(&format!("slash-{}", now_ms()), json!({ "subtype": "slash", "command": name, "args": args.trim() }))).await?;
    Ok(true)
}

/// Sends a local reply (a user item and a text item) to the links of a session. It is not in the transcript, so a reload
/// of the chat drops it.
pub(super) fn local_reply(hub: &Hub, session: &str, text: &str, reply: &str) {
    let stamp = now_ms();
    let m = json!({ "t": "chat", "session": session, "items": [{ "id": format!("local-{stamp}-u"), "kind": "user", "text": text.trim() }, { "id": format!("local-{stamp}"), "kind": "text", "text": reply }] });
    lock(hub).to_session(session, &m);
}

/// A slash command that `claude -p` does not run ("isn't available in this environment") gets its answer here.
pub(super) async fn try_local_command(hub: &Arc<Hub>, session: &str, sf: &Path, text: &str) -> Result<bool> {
    let t = text.trim();
    let Some(rest) = t.strip_prefix('/') else { return Ok(false) };
    // The length of the name in the typed text: a lowercase letter can have more bytes than its capital ("İ").
    let raw_len = rest.char_indices().take_while(|(_, c)| c.is_alphanumeric() || *c == '_' || *c == ':' || *c == '-').map(|(i, c)| i + c.len_utf8()).last().unwrap_or(0);
    let name = rest[..raw_len].to_lowercase();
    if name.is_empty() || !rest[raw_len..].chars().next().is_none_or(char::is_whitespace) || !local_commands::local_commands().contains(&name.as_str()) {
        return Ok(false);
    }
    let Some((window, cwd)) = window_of(hub, session).await else { return Ok(false) };
    let conf = hub.cfg.conf.clone();
    if !kinds::is_claude(&conf, &window) {
        return Ok(false);
    }
    // `claude -p` has no sign-in: /login opens the sign-in of the account in a terminal window of its own.
    if name == "login" {
        let (hub, session, win, text) = (hub.clone(), session.to_string(), window.clone(), text.to_string());
        tokio::spawn(async move {
            match crate::agents::agent_login_start(&hub, &win, None, None).await {
                Ok(s) => local_reply(&hub, &session, &text, &format!("The sign-in runs in the terminal window {s}.")),
                Err(e) => eprintln!("mttyd: login {session}: {e}"),
            }
        });
        return Ok(true);
    }
    let config_dir = kinds::config_dir(&hub.cfg.home, &conf, &window);
    let version = {
        let v = lock(hub).claude_version.clone();
        match v {
            Some(v) => v,
            None => {
                let out = tokio::process::Command::new("claude").arg("--version").output().await.map(|o| String::from_utf8_lossy(&o.stdout).trim().split_whitespace().next().unwrap_or("").to_string()).unwrap_or_default();
                lock(hub).claude_version = Some(out.clone());
                out
            }
        }
    };
    let state = {
        let mut g = lock(hub);
        let Some(r) = g.run_for(sf) else { return Ok(false) };
        r.parser.state.clone()
    };
    let (transcript, chat) = {
        let sf_c = sf.to_path_buf();
        let sid = state.session_id.clone();
        let cfg_dir = config_dir.clone();
        let cwd_c = cwd.clone();
        let is_export = name == "export";
        tokio::task::spawn_blocking(move || {
            let id = sid.or_else(|| read_json(&side(&sf_c, "headless")).get("sessionId").and_then(Value::as_str).map(str::to_string));
            let transcript = id.map(|id| cfg_dir.join("projects").join(kinds::slug(&cwd_c)).join(format!("{id}.jsonl"))).filter(|p| p.exists());
            let mut images = items::Images::new();
            // Only /export shows the messages: the others need no parse of the whole transcript.
            let chat: Vec<Value> = transcript.as_ref().filter(|_| is_export).and_then(|p| std::fs::read_to_string(p).ok()).map(|t| t.split('\n').filter(|l| !l.is_empty()).flat_map(|l| items::chat_items(l, &mut images, false)).collect()).unwrap_or_default();
            (transcript, chat)
        })
        .await
        .unwrap_or((None, vec![]))
    };
    let cmds = commands_of(hub, Some(&cwd), &window, true, &state.commands).into_iter().map(|c| (s(&c, "name").to_string(), s(&c, "description").to_string())).collect();
    let ctx = local_commands::Ctx { cwd: PathBuf::from(&cwd), config_dir, version, state: &state, commands: cmds, items: chat, transcript };
    let Some(answer) = local_commands::local_command(text, &ctx).await else { return Ok(false) };
    if answer.plan {
        set_mode(hub, session, "plan").await?;
    }
    local_reply(hub, session, text, &answer.text);
    Ok(true)
}

/// The permission mode of a chat-only window: a control request of its process.
pub(super) async fn set_mode(hub: &Arc<Hub>, session: &str, mode: &str) -> Result<()> {
    if !PERMISSION_MODES.contains(&mode) {
        bail!("unknown permission mode: {mode}");
    }
    let Some(sf) = headless_of(hub, session).await else { bail!("Change the mode in the terminal of the agent") };
    let sdk = if mode == "manual" { "default" } else { mode };
    let rid = format!("mode-{}", now_ms());
    headless_write(hub, &sf, &control_request(&rid, json!({ "subtype": "set_permission_mode", "mode": sdk }))).await?;
    if let Some(r) = lock(hub).runs.get_mut(&sf) {
        r.parser.state.set_mode(rid, sdk);
    }
    let id = lock(hub).runs.get(&sf).and_then(|r| r.parser.state.session_id.clone());
    if let Some(id) = id {
        crate::agents::keep_mode(hub, &id, mode);
    }
    Ok(())
}

/// The same chat on another Claude Code account (the command of that account comes from the agents module). Chat only, and
/// only between turns: the process of the window is replaced.
pub(super) async fn switch_account(hub: &Arc<Hub>, session: &str, to: &str) -> Result<()> {
    let conf = &hub.cfg.conf;
    let Some((win, cwd)) = window_of(hub, session).await else { bail!("can't find session: {session}") };
    if !kinds::is_claude(conf, &win) || !kinds::is_claude(conf, to) || crate::harness::command_of(conf, to).is_none() {
        bail!("Only Claude Code accounts can switch");
    }
    if win == to {
        return Ok(());
    }
    if crate::agents::refuse_outside(&hub.cfg, session, &win)?.is_some() {
        bail!("Send a message first: it takes the chat over from the program that ended");
    }
    // The limit card of a chat-only window offers the switch: a terminal window is a plain terminal.
    let Some(sf) = headless_of(hub, session).await else { bail!("Only a chat-only window can switch its account") };
    let st = {
        let mut g = lock(hub);
        let Some(r) = g.run_for(&sf) else { bail!("Only a chat-only window can switch its account") };
        let st = &r.parser.state;
        if st.busy || !st.pending.is_empty() {
            bail!("Wait until the agent has finished its answer");
        }
        st.clone()
    };
    let id = match st.session_id.clone() {
        Some(id) => Some(id),
        None => {
            let p = side(&sf, "headless");
            tokio::task::spawn_blocking(move || read_json(&p).get("sessionId").and_then(Value::as_str).map(str::to_string)).await.ok().flatten()
        }
    };
    let mode = st.permission_mode.as_deref().and_then(hl_mode).map(str::to_string);
    crate::agents::switch_account(hub, session, &win, to, &cwd, crate::agents::Switch { id, model: st.model.clone(), effort: st.effort.clone(), mode }).await?;
    // The old window has its run no more.
    lock(hub).runs.remove(&sf);
    Ok(())
}

/// The base64 of a file, or an error.
pub(super) fn b64(bytes: &[u8]) -> String {
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

/// Sends a message with files. An image gets a copy that stays and a record of the message, so the chat shows it for
/// every agent. Chat only: a content block with the bytes (claude -p) or with the path (the bridges). A terminal: an image
/// path pasted alone (Claude Code, Codex and OpenCode take it as an image) or an @path word. Other files are @path words.
pub(super) async fn send_with_files(hub: &Arc<Hub>, session: &str, text: &str, files: &[String], uuid: Option<&str>) -> Result<()> {
    let Some((window, cwd)) = window_of(hub, session).await else { bail!("The chat is closed.") };
    let conf = hub.cfg.conf.clone();
    let kind = kinds::kind_of(&conf, &window);
    let hl = headless_of(hub, session).await;
    // The file mentions go after the text: the bubble shows the message first and its files under it.
    let mut images: Vec<(String, String)> = vec![];
    let mut names: Vec<String> = vec![];
    let sent_dir = lock(hub).sent.dir();
    for f in files {
        let abs = Path::new(&cwd).join(f);
        if abs.starts_with(super::attach_dir()) && !abs.exists() {
            bail!("The attached file {} is gone. Attach it again.", abs.file_name().unwrap_or_default().to_string_lossy());
        }
        let mime = abs.extension().and_then(|e| attachments::image_mime(&e.to_string_lossy()));
        let small = std::fs::metadata(&abs).is_ok_and(|m| m.is_file() && m.len() <= MAX_IMAGE);
        match (mime, small) {
            (Some(mime), true) => match attachments::SentStore::keep(&sent_dir, &abs) {
                Ok(p) => images.push((p.display().to_string(), mime.to_string())),
                Err(_) => names.push(format!("@{f}")),
            },
            _ => names.push(format!("@{f}")),
        }
    }
    // The record goes in before the write: the reader can see the user line of the agent at once, and the record gives it
    // its images. A write that fails takes the record back, so no later message gets these images.
    let record = {
        let mut g = lock(hub);
        let chat = g.rows.get(session).map(|r| attachments::window_key(session, &window, r.created)).unwrap_or_default();
        g.sent.record(&cwd, &chat, text, images.iter().map(|(p, _)| p.clone()).collect())
    };
    let r = send_with_images(hub, session, hl, &kind, text, images, names, uuid).await;
    match (&r, &record) {
        (Ok(()), _) => lock(hub).keep_last(session, text, files),
        (Err(_), Some(id)) => lock(hub).sent.forget(id),
        _ => {}
    }
    r
}

#[allow(clippy::too_many_arguments)]
pub(super) async fn send_with_images(hub: &Arc<Hub>, session: &str, hl: Option<PathBuf>, kind: &str, text: &str, images: Vec<(String, String)>, mut names: Vec<String>, uuid: Option<&str>) -> Result<()> {
    let joined = |names: &[String]| std::iter::once(text.to_string()).chain(names.iter().cloned()).filter(|x| !x.trim().is_empty()).collect::<Vec<_>>().join(" ");
    if let Some(sf) = hl {
        let how = kinds::attach_chat(kind);
        let blocks: Vec<headless::Image> = match how.as_deref() {
            Some("base64") => images.iter().map(|(p, m)| std::fs::read(p).map(|b| headless::Image { mime: m.clone(), data: Some(b64(&b)), path: None }).map_err(|e| anyhow!("Cannot read the picture {p}: {e}"))).collect::<Result<_>>()?,
            Some("path") => images.iter().map(|(p, m)| headless::Image { mime: m.clone(), data: None, path: Some(p.clone()) }).collect(),
            _ => {
                names.extend(images.iter().map(|(p, _)| format!("@{p}")));
                vec![]
            }
        };
        return hand_over(hub, session, &sf, text, &joined(&names), &blocks, uuid, true).await;
    }
    // A terminal: Claude Code takes a pasted image path; Codex, OpenCode and the rest take @path words.
    let paste = matches!(kind, "claude" | "codex" | "opencode");
    for (p, _) in &images {
        if paste {
            paste_text(hub, session, p).await?;
            tokio::time::sleep(Duration::from_millis(400)).await; // the agent reads the file and shows [Image #n]
        } else {
            names.push(format!("@{p}"));
        }
    }
    send_text(hub, session, &joined(&names), None).await
}

/// A queued message keeps its files: they go with it as the agent's own input, not as @path words.
pub(super) async fn send_queued(hub: &Arc<Hub>, session: &str, x: &Value) -> Result<()> {
    let text = s(x, "text").to_string();
    let files: Vec<String> = x.get("files").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(str::to_string).collect();
    if files.is_empty() { send_text(hub, session, &text, None).await } else { send_with_files(hub, session, &text, &files, None).await }
}

/// A message of the app for session `s`: typed into the window, or kept in the queue while the agent works. The answer
/// "sent" goes to the app after the message is in the window or in a queue. An error goes up to the caller.
pub(super) async fn send_message(hub: Arc<Hub>, session: String, m: Value, cid: Option<String>, reply: Sender) -> Result<()> {
    let text = match m.get("text") {
        Some(Value::String(t)) => t.clone(),
        Some(Value::Null) | None => String::new(),
        Some(x) => x.to_string(),
    };
    let files: Vec<String> = m.get("files").and_then(Value::as_array).into_iter().flatten().map(|f| f.as_str().map(str::to_string).unwrap_or_else(|| f.to_string())).collect();
    let done = |queued: bool| {
        lock(&hub).remember_cid(cid.as_deref(), queued);
        if let Some(c) = &cid {
            lock(&hub).drop_failed(&session, c);
            crate::send_json(&reply, json!({ "t": "sent", "session": session, "cid": c, "queued": queued }));
        }
    };
    // A retry of a cid whose first send ended after the check of the handler: the chain runs it after the first one, which
    // recorded the cid. It gets the same answer and is not typed again.
    if let Some(c) = &cid {
        let known = lock(&hub).durable.get("sentCids", c).cloned();
        if let Some(q) = known {
            crate::send_json(&reply, json!({ "t": "sent", "session": session, "cid": c, "queued": q }));
            return Ok(());
        }
    }
    if text.trim().is_empty() && files.is_empty() {
        done(false);
        return Ok(());
    }
    {
        let mut g = lock(&hub);
        if g.durable.get("firstMessages", &session).and_then(Value::as_str) == Some("") && !text.trim().is_empty() {
            g.durable.set("firstMessages", &session, json!(text));
        }
    }
    let Some((window, _)) = window_of(&hub, &session).await else { bail!("The chat is closed.") };
    // A followed outside chat: read only while the other process runs, then the first message takes it over.
    let outside = crate::agents::refuse_outside(&hub.cfg, &session, &window)?;
    if let Some(marker) = &outside {
        crate::agents::take_over(&hub, &session, &window, marker).await?;
    }
    let hl = headless_of(&hub, &session).await;
    // A takeover that went to a terminal (the account of Claude Code has no login): the agent starts on its own screen, so the
    // message goes there by hand.
    if outside.is_some() && hl.is_none() {
        bail!("The chat goes on in its terminal now: type the message there.");
    }
    // A terminal window: the text goes in as typed. The agent on its screen keeps its own queue.
    let Some(sf) = hl else {
        if files.is_empty() { send_text(&hub, &session, &text, None).await? } else { send_with_files(&hub, &session, &text, &files, None).await? }
        done(false);
        return Ok(());
    };
    let conf = hub.cfg.conf.clone();
    let claude = kinds::is_claude(&conf, &window);
    // Claude Code has a queue of its own: a message during a turn goes in at once. Claude Code reads it at its next step;
    // the transcript then has a "queued_command". An ACP agent that steers takes it into the turn.
    let steer = claude || kinds::steers(&kinds::kind_of(&conf, &window));
    let (busy, queued) = {
        let mut g = lock(&hub);
        // The messages that wait go first, also in the moment between two turns. One that failed waits for the user, not for the agent.
        let waits = !steer && g.queues.get(&session).is_some_and(|q| q.iter().any(|x| !truthy(x.get("failed"))));
        let busy = waits || g.runs.get(&sf).is_some_and(|r| r.parser.state.busy);
        g.queue_seq += 1;
        let mut q = json!({ "id": format!("q{}", g.queue_seq), "text": text, "files": files });
        if let Some(c) = &cid {
            q["cid"] = json!(c);
        }
        if !steer && busy {
            let mut list = g.queues.get(&session).cloned().unwrap_or_default();
            list.push(q.clone());
            g.set_queue(&session, list);
            g.tell_queue(&session);
        }
        (busy, q)
    };
    if !steer && busy {
        done(true);
        return Ok(());
    }
    // The message of Claude Code has a uuid, so the chip can withdraw it with cancel_async_message and the stream says when
    // it starts.
    let uuid = claude.then(crate::agents::uuid);
    lock(&hub).cids.sent(&session, cid.as_deref(), &text);
    if files.is_empty() { send_text(&hub, &session, &text, uuid.as_deref()).await? } else { send_with_files(&hub, &session, &text, &files, uuid.as_deref()).await? }
    // Claude Code queues it: a chip shows it until Claude Code takes it, and the chip can take it back.
    if claude && busy {
        let mut g = lock(&hub);
        let mut q = queued;
        q["claude"] = json!(true);
        q["uuid"] = json!(uuid);
        let mut list = g.queues.get(&session).cloned().unwrap_or_default();
        list.push(q);
        g.set_queue(&session, list);
        g.tell_queue(&session);
    }
    done(claude && busy);
    Ok(())
}

/// Sends the next queued message of a session that stopped working. The message stays in the queue file (marked
/// "sending") until the write is done: a kill of mttyd during a long write does not lose it. The mark goes on at once (the
/// next look does not pick it again); the write goes through the send chain of the session, after the sends before it.
pub(super) fn drain_queue(hub: Arc<Hub>, session: String) {
    let next = {
        let mut g = lock(&hub);
        let Some(q) = g.queues.get_mut(&session) else { return };
        let Some(x) = q.iter_mut().find(|x| sessionstate::to_send(x)) else { return };
        x["sending"] = json!(true);
        let next = x.clone();
        g.drain_sent_at.insert(session.clone(), now_ms());
        g.tell_queue(&session);
        g.cids.sent(&session, next.get("cid").and_then(Value::as_str), s(&next, "text"));
        next
    };
    let (job, _) = hub.chat.chain.send(&session, None, {
        let (hub, session) = (hub.clone(), session.clone());
        async move {
            let sent = send_queued(&hub, &session, &next).await;
            let mut g = lock(&hub);
            if let Err(e) = sent {
                eprintln!("mttyd: queued send failed: {e}");
                g.queue_failed(&session, &next, &e.to_string());
                return Ok(());
            }
            let rest: Vec<Value> = g.queues.get(&session).cloned().unwrap_or_default().into_iter().filter(|x| x.get("id") != next.get("id")).collect();
            g.set_queue(&session, rest);
            g.tell_queue(&session);
            Ok(())
        }
    });
    drop(job); // the chain runs the job by itself
}

/// Sends a text of mttyd (the resend of a limit wait, the retry of an account switch) in the order of the session: after
/// the sends before it, never inside one (a terminal paste and its Return are two writes).
pub(super) async fn send_chained(hub: &Arc<Hub>, session: &str, text: &str, files: &[String]) -> Result<()> {
    let (job, _) = hub.chat.chain.send(session, None, {
        let (hub, s, x) = (hub.clone(), session.to_string(), json!({ "text": text, "files": files }));
        async move { send_queued(&hub, &s, &x).await.map_err(|e| e.to_string()) }
    });
    job.await.map_err(|e| anyhow!(e))
}

/// Sends an automated note (e.g. a background delegate notification) in the send chain of `session`
/// without overwriting `durable["lastSent"]`.
pub async fn send_chained_note(hub: &Arc<Hub>, session: &str, text: &str) -> Result<()> {
    let (job, _) = hub.chat.chain.send(session, None, {
        let (hub, s, t) = (hub.clone(), session.to_string(), text.to_string());
        async move { send_text_inner(&hub, &s, &t, None, false).await.map_err(|e| e.to_string()) }
    });
    job.await.map_err(|e| anyhow!(e))
}

/// Stops a subagent of the agent itself (Claude Code `stop_task`). `call`: the tool call that started it. False: none runs under it.
pub async fn stop_own_subagent(hub: &Arc<Hub>, session: &str, call: &str) -> Result<bool> {
    let Some((window, _)) = window_of(hub, session).await else { return Ok(false) };
    let (sf, task) = {
        let mut g = lock(hub);
        let sf = g.status_file(session, &window);
        let task = g.run_for(&sf).and_then(|r| r.parser.state.agent_calls.get(call).cloned());
        (sf, task)
    };
    let Some(task) = task else { return Ok(false) };
    headless_write(hub, &sf, &control_request(&format!("stop-task-{}", now_ms()), json!({ "subtype": "stop_task", "task_id": task }))).await?;
    Ok(true)
}

/// The queue chips of a chat-only Claude Code window go when the stream says that Claude Code took a queued message
/// (started) or dropped it (cancelled). A message from the queue file whose uuid the stream does not know belongs to an
/// earlier run.
pub(super) fn claude_queue_check(g: &mut Inner, session: &str, sf: Option<&Path>) {
    let Some(q) = g.queues.get(session).cloned() else { return };
    if !q.iter().any(|x| truthy(x.get("claude"))) {
        return;
    }
    let cmd = sf.and_then(|sf| g.runs.get(sf)).map(|r| r.parser.state.cmd.clone());
    let gone = |x: &Value| {
        if !truthy(x.get("claude")) {
            return false;
        }
        let Some(cmd) = &cmd else { return true };
        let Some(u) = x.get("uuid").and_then(Value::as_str) else { return true };
        matches!(cmd.get(u).map(String::as_str), Some("started" | "completed" | "cancelled")) || (truthy(x.get("restored")) && !cmd.contains_key(u))
    };
    let left: Vec<Value> = q.iter().filter(|x| !gone(x)).cloned().collect();
    if left.len() != q.len() {
        g.set_queue(session, left);
        g.tell_queue(session);
    }
}

/// The card of the permission request that a chat-only process asks the app (`can_use_tool`), with its request id, tool
/// and input. When `id` is Some, looks up that exact request id without falling back to another prompt.
pub(super) fn pending_permission(g: &mut Inner, sf: &Path, timeout_mins: u64, id: Option<&str>) -> Option<(headless::Pending, permission::Card)> {
    let r = g.run_for(sf)?;
    let st = &r.parser.state;
    let p = match id {
        Some(req_id) => st.pending.get(req_id)?.clone(),
        None => st.pending.values().next()?.clone(),
    };
    let agent = p.agent_id.as_deref().map(|aid| st.agents.get(aid).map(String::as_str).unwrap_or("Subagent"));
    let expires_at = (p.agent_id.is_some() && timeout_mins > 0).then(|| p.at.saturating_add(timeout_mins.saturating_mul(60_000)));
    let card = permission::permission_card_for(&p, agent, expires_at);
    Some((p, card))
}

/// Answers the permission request or the question form of a chat-only window: option `index` of its card, or the
/// `answers` of the form. When `id` is provided and no longer pending, returns cleanly without popping another request.
pub(super) async fn answer(hub: &Arc<Hub>, session: &str, index: Option<usize>, answers: Option<&Value>, id: Option<&str>) -> Result<()> {
    let Some((window, _)) = window_of(hub, session).await else {
        if id.is_some() {
            return Ok(());
        }
        bail!("no question in this chat");
    };
    if !kinds::headless_capable(&hub.cfg.conf, &window) {
        if id.is_some() {
            return Ok(());
        }
        bail!("no question in this chat");
    }
    let sf = lock(hub).status_file(session, &window);
    answer_headless(hub, &sf, index, answers, id).await
}

pub(super) async fn answer_headless(hub: &Arc<Hub>, sf: &Path, index: Option<usize>, answers: Option<&Value>, id: Option<&str>) -> Result<()> {
    let timeout_mins = hub.subagent_perm_timeout_mins();
    let (p, out) = {
        let mut g = lock(hub);
        let Some((p, card)) = pending_permission(&mut g, sf, timeout_mins, id) else {
            if id.is_some() {
                return Ok(());
            }
            bail!("no question in this chat");
        };
        let out = if p.tool == "AskUserQuestion" {
            match answers.filter(|a| a.is_object()) {
                Some(a) => {
                    let mut input = p.input.clone();
                    input["answers"] = a.clone();
                    json!({ "behavior": "allow", "updatedInput": input })
                }
                None => json!({ "behavior": "deny", "message": "The user closed the questions without an answer" }),
            }
        } else {
            let Some(choice) = index.and_then(|i| card.choices.get(i)) else { bail!("no such option") };
            let mut a = choice.answer.clone();
            if a["behavior"] == "allow" {
                a["updatedInput"] = p.input.clone();
            }
            a
        };
        if let Some(r) = g.runs.get_mut(sf) {
            r.parser.state.pending.shift_remove(&p.id);
        }
        (p, out)
    };
    let sent = headless_write(hub, sf, &permission_answer(&p.id, &out)).await;
    let mut g = lock(hub);
    if sent.is_ok() {
        g.remember_answer(sf, &p.id);
    } else if let Some(r) = g.runs.get_mut(sf) {
        // The agent still waits: its card comes back.
        r.parser.state.pending.insert(p.id.clone(), p);
    }
    sent
}
