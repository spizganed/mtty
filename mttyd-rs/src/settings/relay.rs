//! The svc, api and run relays between the CLI links (mtty-svc, mtty-api, mtty-run) and the app links, and the phone calls of
//! the MCP server. A request without `req` comes from the CLI; the answer with `req` comes from the app.
//! Port of those parts of server.js.

use crate::util::LockExt;
use super::State;
use crate::{Hub, Link, Out, Sender};
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::sync::Arc;
use std::sync::Mutex as StdMutex;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};
use tokio::sync::{mpsc::WeakUnboundedSender, oneshot};

const NO_ANSWER: &str = "The app did not answer. Open mtty and try again.";

/// Who waits for an answer: a CLI link (a weak handle, so a gone link is not held open), or a task of mttyd.
pub enum Waiter {
    Link(WeakUnboundedSender<Out>),
    Once(oneshot::Sender<Value>),
}

impl Waiter {
    pub fn link(tx: &Sender) -> Waiter {
        Waiter::Link(tx.downgrade())
    }
    fn send(self, v: Value) {
        match self {
            Waiter::Link(w) => {
                if let Some(tx) = w.upgrade() {
                    let _ = tx.send(Out::Text(v.to_string()));
                }
            }
            Waiter::Once(o) => {
                let _ = o.send(v);
            }
        }
    }
}

/// A run that waits for the app. `last` is the time of its newest output; one watchdog task reads it.
pub struct RunWait {
    tx: WeakUnboundedSender<Out>,
    last: Instant,
}

/// A run that is quiet this long ends: the app may be closed or hung.
const RUN_IDLE: Duration = Duration::from_secs(15 * 60);

#[derive(Default)]
pub struct Relays {
    pub svc: StdMutex<HashMap<u64, Waiter>>,
    pub api: StdMutex<HashMap<u64, Waiter>>,
    pub run: StdMutex<HashMap<u64, RunWait>>,
}

/// `{...m, t}` with the type replaced.
fn retype(m: &Value, t: &str) -> Value {
    let mut o: Map<String, Value> = m.as_object().cloned().unwrap_or_default();
    o.insert("t".into(), json!(t));
    Value::Object(o)
}

fn session_ok(s: &str) -> bool {
    (1..=80).contains(&s.chars().count()) && s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '-'))
}

/// Sends `v` to every link except `me`.
async fn to_others(hub: &Arc<Hub>, me: &Sender, v: &Value) {
    let text = v.to_string();
    for c in hub.clients.lock().await.values() {
        if !c.same_channel(me) {
            let _ = c.send(Out::Text(text.clone()));
        }
    }
}

fn has_req(m: &Value) -> Option<u64> {
    m.get("req").filter(|r| !r.is_null()).map(|r| r.as_u64().unwrap_or(u64::MAX))
}

/// The app tries again every 2 s when its link broke.
const APP_BACK: std::time::Duration = std::time::Duration::from_secs(3);

/// True when no other link is there, also after one try of the app to come back: nobody can answer.
async fn no_app(l: &Link) -> bool {
    let end = tokio::time::Instant::now() + APP_BACK;
    while !l.hub.clients.lock().await.values().any(|c| !c.same_channel(&l.tx)) {
        if tokio::time::Instant::now() >= end {
            return true;
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    false
}

/// `svc`, `api` and `run`. Returns false for another message.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> bool {
    let st: &State = &l.hub.settings;
    match t {
        "svc" => {
            if let Some(req) = has_req(m) {
                if let Some(w) = st.relays.svc.lock_ok().remove(&req) {
                    w.send(retype(m, "svc-res"));
                }
                return true;
            }
            if no_app(l).await {
                l.reply(json!({ "t": "svc-res", "ok": false, "error": NO_ANSWER }));
                return true;
            }
            let req = st.svc_seq.fetch_add(1, Ordering::SeqCst) + 1;
            st.relays.svc.lock_ok().insert(req, Waiter::link(&l.tx));
            // The app answers when the service really started or stopped: a stop can wait 5 s, a restart 10 s.
            let hub = l.hub.clone();
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_secs(20)).await;
                if let Some(w) = hub.settings.relays.svc.lock_ok().remove(&req) {
                    w.send(json!({ "t": "svc-res", "req": req, "ok": false, "error": NO_ANSWER }));
                }
            });
            to_others(&l.hub, &l.tx, &json!({ "t": "svc", "req": req, "cmd": m.get("cmd"), "id": m.get("id"), "lines": m.get("lines"), "session": m.get("session").and_then(Value::as_str).filter(|s| session_ok(s)) })).await;
            true
        }
        "api" => {
            if let Some(req) = has_req(m) {
                if let Some(w) = st.relays.api.lock_ok().remove(&req) {
                    w.send(retype(m, "api-res"));
                }
                return true;
            }
            let cmd = m.get("cmd").and_then(Value::as_str).unwrap_or("");
            let sess = m.get("session").and_then(Value::as_str).filter(|s| session_ok(s)).unwrap_or("").to_string();
            // delegate commands run inside mttyd, not in the app: delegates::handle answers them.
            if matches!(cmd, "delegate" | "delegate_status" | "delegate_result" | "delegate_wait") {
                return false;
            }
            if no_app(l).await {
                l.reply(json!({ "t": "api-res", "ok": false, "error": NO_ANSWER }));
                return true;
            }
            let req = st.api_seq.fetch_add(1, Ordering::SeqCst) + 1;
            st.relays.api.lock_ok().insert(req, Waiter::link(&l.tx));
            arm_api_timeout(&l.hub, req, cmd == "dialog");
            // from: the agent that asks (MCP); session: its chat. The app names both when the call asks the user or reads the location.
            let from: String = m.get("from").and_then(Value::as_str).unwrap_or("").chars().take(40).collect();
            to_others(&l.hub, &l.tx, &json!({ "t": "api", "req": req, "cmd": m.get("cmd"), "text": m.get("text"), "from": from, "session": sess })).await;
            true
        }
        "run" => {
            if let Some(req) = has_req(m) {
                let next = {
                    let mut g = st.relays.run.lock_ok();
                    match g.get_mut(&req) {
                        Some(_) if m.get("done").is_some_and(super::mcpconf::truthy) => g.remove(&req).map(|w| w.tx),
                        Some(w) => {
                            w.last = Instant::now();
                            Some(w.tx.clone())
                        }
                        None => None,
                    }
                };
                if let Some(tx) = next {
                    Waiter::Link(tx).send(retype(m, "run-res"));
                }
                return true;
            }
            if no_app(l).await {
                l.reply(json!({ "t": "run-res", "done": true, "code": 3, "error": NO_ANSWER }));
                return true;
            }
            let req = st.run_seq.fetch_add(1, Ordering::SeqCst) + 1;
            st.relays.run.lock_ok().insert(req, RunWait { tx: l.tx.downgrade(), last: Instant::now() });
            // The app may never answer (it closed, or hangs): a quiet run ends after 15 minutes.
            watch_run_idle(&l.hub, req);
            // The CLI closing the link cancels the run.
            let (hub, weak) = (l.hub.clone(), l.tx.downgrade());
            tokio::spawn(async move {
                loop {
                    tokio::time::sleep(Duration::from_secs(1)).await;
                    if weak.upgrade().is_none_or(|t| t.is_closed()) {
                        break;
                    }
                    if !hub.settings.relays.run.lock_ok().contains_key(&req) {
                        return;
                    }
                }
                if hub.settings.relays.run.lock_ok().remove(&req).is_some() {
                    hub.broadcast(json!({ "t": "run", "req": req, "cancel": true })).await;
                }
            });
            to_others(&l.hub, &l.tx, &json!({ "t": "run", "req": req, "op": m.get("op"), "distro": m.get("distro"), "command": m.get("command"), "what": m.get("what") })).await;
            true
        }
        _ => false,
    }
}

fn arm_api_timeout(hub: &Arc<Hub>, req: u64, dialog: bool) {
    let hub = hub.clone();
    // location waits up to 8 s for a fix; dialog up to 5 minutes for the user
    let secs = if dialog { 310 } else { 18 };
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_secs(secs)).await;
        if let Some(w) = hub.settings.relays.api.lock_ok().remove(&req) {
            w.send(json!({ "t": "api-res", "req": req, "ok": false, "error": NO_ANSWER }));
        }
    });
}

/// One task for the whole run: it sleeps until the idle time could have passed, and looks at `last` again.
fn watch_run_idle(hub: &Arc<Hub>, req: u64) {
    let hub = hub.clone();
    tokio::spawn(async move {
        loop {
            let idle = match hub.settings.relays.run.lock_ok().get(&req) {
                Some(w) => w.last.elapsed(),
                None => return, // the run is done or cancelled
            };
            if idle < RUN_IDLE {
                tokio::time::sleep(RUN_IDLE - idle).await;
                continue;
            }
            let w = {
                let mut g = hub.settings.relays.run.lock_ok();
                // Output may have come since the look above.
                if g.get(&req).is_some_and(|w| w.last.elapsed() >= RUN_IDLE) { g.remove(&req) } else { None }
            };
            if let Some(w) = w {
                hub.broadcast(json!({ "t": "run", "req": req, "cancel": true })).await;
                Waiter::Link(w.tx).send(json!({ "t": "run-res", "req": req, "done": true, "code": 3, "error": "The app did not answer." }));
                return;
            }
        }
    });
}

/// One call of the phone through the app (the same way as `mtty-api`): { ok, text?, data?, error? }. `delegate` runs inside
/// mttyd so every MCP-capable agent can delegate to another CLI harness.
pub async fn phone_api(hub: &Arc<Hub>, cmd: &str, text: &str, from: &str, session: &str) -> Value {
    match cmd {
        "delegate" => return crate::delegates::run_mcp(hub, text, session).await,
        "delegate_status" => return crate::delegates::mcp_status(text, session),
        "delegate_result" => return crate::delegates::mcp_result(text, session),
        "delegate_wait" => return crate::delegates::mcp_wait(text, session).await,
        _ => {}
    }
    let st = &hub.settings;
    let req = st.api_seq.fetch_add(1, Ordering::SeqCst) + 1;
    let (tx, rx) = oneshot::channel();
    st.relays.api.lock_ok().insert(req, Waiter::Once(tx));
    arm_api_timeout(hub, req, cmd == "dialog");
    hub.broadcast(json!({ "t": "api", "req": req, "cmd": cmd, "text": text, "from": from.chars().take(40).collect::<String>(), "session": session })).await;
    rx.await.unwrap_or_else(|_| json!({ "ok": false, "error": NO_ANSWER }))
}
