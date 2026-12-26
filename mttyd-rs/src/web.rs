//! mtty in the browser of a PC: a listener of its own for the network, off by default. It serves the page (`<mttyd>/web`),
//! pairs a PC with a code from the phone, and gives a paired PC a link with a fixed list of messages.
//! The loopback port and the socket of mttyd stay as they are: their token never goes to a browser.
//!
//! A paired PC has the terminal and can start agents, so it can do in the Linux system what the user can. The gates:
//! - only peers of a private network or the tailnet get an answer;
//! - the code has 6 digits, lives 3 minutes, works once, and dies after 5 wrong tries;
//! - each PC has its own key in an HttpOnly cookie, mttyd keeps only its SHA-256, and Remove ends its open links at once;
//! - a request that can change something must come from the page itself (`Origin` is the `Host`).

use crate::util::{LockExt, write_atomic_private};
use crate::{Hub, Out, Sender, send_json};
use axum::Router;
use axum::extract::ws::WebSocketUpgrade;
use axum::extract::{ConnectInfo, FromRequestParts, Query, State as Ax};
use axum::http::{HeaderMap, HeaderValue, Method, StatusCode, header};
use axum::response::{IntoResponse, Response};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};

const CODE_LIFE: Duration = Duration::from_secs(180);
const CODE_TRIES: u32 = 5;
/// A cookie of a browser lives at most 400 days.
const COOKIE_AGE: u64 = 400 * 86400;

/// What a paired PC may ask for. Everything else (keys, accounts, installs, files, services, pairing) stays on the phone.
const ASKS: [&str; 31] = [
    "list", "visible", "new", "follow", "kill", "send", "unqueue", "stop", "answer", "mode", "model", "effort", "commands", "image", "upload", "history",
    "history-search", "history-peek", "chat-size", "projects", "models", "agents", "subagent", "subagent-stop", "subagent-say", "rewind-look", "rewind", "usage-refresh",
    "attach", "resize", "scroll-end",
];

#[derive(Clone, Serialize, Deserialize)]
struct Pc {
    id: String,
    name: String,
    /// SHA-256 of its key, in hex.
    hash: String,
    /// Milliseconds since 1970: when it was paired and when its last link opened.
    added: u64,
    #[serde(default)]
    seen: u64,
}

#[derive(Default, Serialize, Deserialize)]
struct Conf {
    on: bool,
    #[serde(default)]
    pcs: Vec<Pc>,
}

struct Code {
    text: String,
    until: Instant,
    tries: u32,
}

#[derive(Default)]
struct Inner {
    conf: Conf,
    code: Option<Code>,
    /// Why the listener does not run (a taken port).
    error: Option<String>,
}

pub struct State {
    inner: StdMutex<Inner>,
    /// Serializes async disk saves so writes happen outside `inner` without reordering.
    save_lock: tokio::sync::Mutex<()>,
    /// The open links of PCs: they get the messages for all links, not the ones for the phone (`hub.clients`).
    pub clients: tokio::sync::Mutex<HashMap<u64, Sender>>,
    /// The PC of each open link.
    links: StdMutex<HashMap<u64, String>>,
    /// Goes up when the switch or the list of PCs changed: the listener and each link look again.
    change: tokio::sync::watch::Sender<u64>,
}

impl Default for State {
    fn default() -> Self {
        State { inner: Default::default(), save_lock: tokio::sync::Mutex::new(()), clients: Default::default(), links: Default::default(), change: tokio::sync::watch::channel(0).0 }
    }
}

fn file(hub: &Hub) -> std::path::PathBuf {
    hub.cfg.conf.join("web.json")
}

pub fn port(hub: &Hub) -> u16 {
    hub.cfg.port.wrapping_add(1)
}

/// Each app has its own cookie name: the Dev app and the release app share the host.
fn cookie_name(hub: &Hub) -> String {
    format!("mtty_pc_{}", port(hub))
}

fn hash(key: &str) -> String {
    use sha2::Digest;
    sha2::Sha256::digest(key.as_bytes()).iter().map(|b| format!("{b:02x}")).collect()
}

fn same(a: &str, b: &str) -> bool {
    use subtle::ConstantTimeEq;
    a.len() == b.len() && bool::from(a.as_bytes().ct_eq(b.as_bytes()))
}

/// A peer of the home network or of the tailnet (its addresses are the shared range of RFC 6598).
fn near(ip: IpAddr) -> bool {
    match ip.to_canonical() {
        IpAddr::V4(v) => v.is_loopback() || v.is_private() || v.is_link_local() || (v.octets()[0] == 100 && (64..128).contains(&v.octets()[1])),
        IpAddr::V6(v) => v.is_loopback() || v.is_unique_local() || v.is_unicast_link_local(),
    }
}

/// True when the page itself sent the request. Another site in the same browser has another `Origin`.
fn own_origin(h: &HeaderMap) -> bool {
    let get = |k| h.get(k).and_then(|v: &HeaderValue| v.to_str().ok());
    matches!((get(header::ORIGIN), get(header::HOST)), (Some(o), Some(host)) if o.split_once("://").is_some_and(|(_, x)| x == host))
}

impl State {
    /// Changes the settings and saves them outside `StdMutex` on a blocking thread.
    async fn save<T>(&self, hub: &Hub, f: impl FnOnce(&mut Inner) -> T) -> std::io::Result<T> {
        let _guard = self.save_lock.lock().await;
        let (out, data) = {
            let mut g = self.inner.lock_ok();
            let out = f(&mut g);
            let data = serde_json::to_string_pretty(&g.conf).unwrap_or_default().into_bytes();
            (out, data)
        };
        let path = file(hub);
        tokio::task::spawn_blocking(move || write_atomic_private(&path, &data))
            .await
            .map_err(std::io::Error::other)??;
        Ok(out)
    }

    fn changed(&self) {
        self.change.send_modify(|n| *n += 1);
    }

    /// The id of the paired PC of a request.
    fn pc_of(&self, hub: &Hub, h: &HeaderMap) -> Option<String> {
        let name = cookie_name(hub);
        let g = self.inner.lock_ok();
        if !g.conf.on {
            return None;
        }
        let cookies = h.get_all(header::COOKIE).iter().filter_map(|v| v.to_str().ok()).flat_map(|v| v.split(';'));
        for (k, v) in cookies.filter_map(|c| c.trim().split_once('=')) {
            let Some((id, key)) = v.split_once('.').filter(|_| k == name) else { continue };
            if let Some(pc) = g.conf.pcs.iter().find(|p| p.id == id) {
                return same(&pc.hash, &hash(key)).then(|| pc.id.clone());
            }
        }
        None
    }

    fn still_paired(&self, id: &str) -> bool {
        let g = self.inner.lock_ok();
        g.conf.on && g.conf.pcs.iter().any(|p| p.id == id)
    }

    /// Makes the code that the phone shows. A new code ends the old one.
    fn new_code(&self) -> String {
        let text = format!("{:06}", rand::random_range(0..1_000_000u32));
        self.inner.lock_ok().code = Some(Code { text: text.clone(), until: Instant::now() + CODE_LIFE, tries: 0 });
        text
    }

    /// Uses the code. Err: what the page says.
    fn take_code(&self, given: &str) -> Result<(), &'static str> {
        const NONE: &str = "Get a new code on your phone.";
        let mut g = self.inner.lock_ok();
        let Some(c) = g.code.as_mut().filter(|c| c.until > Instant::now()) else {
            g.code = None;
            return Err(NONE);
        };
        if same(&c.text, given) {
            g.code = None;
            return Ok(());
        }
        c.tries += 1;
        if c.tries >= CODE_TRIES {
            g.code = None;
            return Err(NONE);
        }
        Err("Wrong code.")
    }

    fn view(&self, hub: &Hub) -> Value {
        let open: Vec<String> = self.links.lock_ok().values().cloned().collect();
        let g = self.inner.lock_ok();
        let code = g.code.as_ref().and_then(|c| Some((c, c.until.checked_duration_since(Instant::now())?)));
        json!({
            "t": "web", "on": g.conf.on, "port": port(hub), "error": g.error,
            "code": code.as_ref().map(|(c, _)| &c.text), "seconds": code.as_ref().map(|(_, left)| left.as_secs()),
            "pcs": g.conf.pcs.iter().map(|p| json!({ "id": p.id, "name": p.name, "added": p.added, "seen": p.seen, "open": open.contains(&p.id) })).collect::<Vec<_>>(),
        })
    }
}

/// Tells the phone what changed: the page in Settings shows it.
async fn tell_phone(hub: &Arc<Hub>) {
    let text = hub.web.view(hub).to_string();
    for tx in hub.clients.lock().await.values() {
        let _ = tx.send(Out::Text(text.clone()));
    }
}

/// The messages of the phone: `web` (`on`), `web-code`, `web-remove` (`id`). A link of a PC never gets here ([allowed]).
pub async fn handle(hub: &Arc<Hub>, t: &str, m: &Value) -> anyhow::Result<bool> {
    let w = &hub.web;
    match t {
        "web" => {
            if let Some(on) = m.get("on").and_then(Value::as_bool) {
                w.save(hub, |g| {
                    g.conf.on = on;
                    g.code = None;
                    g.error = None;
                }).await?;
                w.changed();
            }
        }
        "web-code" => {
            w.new_code();
        }
        "web-remove" => {
            let id = m.get("id").and_then(Value::as_str).unwrap_or("");
            w.save(hub, |g| g.conf.pcs.retain(|p| p.id != id)).await?;
            w.changed();
        }
        _ => return Ok(false),
    }
    tell_phone(hub).await;
    Ok(true)
}

/// A message of a paired PC as mttyd runs it, or None when the browser may not ask for it.
pub fn allowed(mut m: Value) -> Option<Value> {
    let t = m.get("t").and_then(Value::as_str)?.to_string();
    if !ASKS.contains(&t.as_str()) {
        return None;
    }
    if t == "new" {
        // `login` is a command line, and the guard follows the setting of the phone.
        let o = m.as_object_mut()?;
        o.remove("login");
        o.remove("guard");
    }
    Some(m)
}

/// Runs the listener while the switch is on.
pub async fn start(hub: Arc<Hub>) {
    match tokio::fs::read(file(&hub)).await {
        Ok(b) => match serde_json::from_slice(&b) {
            Ok(c) => hub.web.inner.lock_ok().conf = c,
            Err(e) => crate::util::log_error(&hub.cfg.conf, "web.json", &e.to_string()),
        },
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
        Err(e) => crate::util::log_error(&hub.cfg.conf, "web.json", &e.to_string()),
    }
    let mut change = hub.web.change.subscribe();
    loop {
        change.borrow_and_update();
        if !hub.web.inner.lock_ok().conf.on {
            if change.changed().await.is_err() {
                return;
            }
            continue;
        }
        let bound = tokio::net::TcpListener::bind((Ipv4Addr::UNSPECIFIED, port(&hub))).await;
        let error = bound.as_ref().err().map(|e| e.to_string());
        let news = std::mem::replace(&mut hub.web.inner.lock_ok().error, error.clone()) != error;
        if news {
            tell_phone(&hub).await;
        }
        let off = async {
            while hub.web.inner.lock_ok().conf.on {
                if change.changed().await.is_err() {
                    return;
                }
            }
        };
        match bound {
            Ok(l) => {
                let app = Router::new().fallback(serve).with_state(hub.clone()).into_make_service_with_connect_info::<SocketAddr>();
                tokio::select! { _ = axum::serve(l, app) => {} _ = off => {} }
            }
            Err(_) => tokio::select! { _ = tokio::time::sleep(Duration::from_secs(5)) => {} _ = off => {} },
        }
    }
}

fn text(code: StatusCode, t: &str) -> Response {
    (code, t.to_string()).into_response()
}

async fn serve(Ax(hub): Ax<Arc<Hub>>, ConnectInfo(peer): ConnectInfo<SocketAddr>, req: axum::extract::Request) -> Response {
    // The listener is gone with the switch, but a connection that was open lives on.
    if !near(peer.ip()) || !hub.web.inner.lock_ok().conf.on {
        return StatusCode::FORBIDDEN.into_response();
    }
    let mut r = route(hub, req).await;
    let h = r.headers_mut();
    let set = [
        ("content-security-policy", "default-src 'self'; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"),
        ("x-content-type-options", "nosniff"),
        ("referrer-policy", "no-referrer"),
    ];
    for (k, v) in set {
        h.insert(k, HeaderValue::from_static(v));
    }
    r
}

async fn route(hub: Arc<Hub>, req: axum::extract::Request) -> Response {
    let (mut parts, body) = req.into_parts();
    let path = parts.uri.path().to_string();
    let read = matches!(parts.method, Method::GET | Method::HEAD);
    match path.as_str() {
        "/ws" => {
            let Some(pc) = hub.web.pc_of(&hub, &parts.headers).filter(|_| own_origin(&parts.headers)) else { return StatusCode::UNAUTHORIZED.into_response() };
            match WebSocketUpgrade::from_request_parts(&mut parts, &()).await {
                Ok(ws) => ws.max_message_size(16 << 20).on_upgrade(move |s| crate::link(hub, s, Some(pc))),
                Err(e) => e.into_response(),
            }
        }
        // The page asks this first: a browser hides the status of a refused WebSocket.
        "/me" if read => match hub.web.pc_of(&hub, &parts.headers) {
            Some(_) => StatusCode::NO_CONTENT.into_response(),
            None => StatusCode::UNAUTHORIZED.into_response(),
        },
        "/pair" if parts.method == Method::POST => {
            if !own_origin(&parts.headers) {
                return StatusCode::FORBIDDEN.into_response();
            }
            let Ok(b) = axum::body::to_bytes(body, 4096).await else { return StatusCode::PAYLOAD_TOO_LARGE.into_response() };
            pair(&hub, &serde_json::from_slice(&b).unwrap_or(Value::Null)).await
        }
        "/upload" if parts.method == Method::POST => {
            if !own_origin(&parts.headers) || hub.web.pc_of(&hub, &parts.headers).is_none() {
                return StatusCode::UNAUTHORIZED.into_response();
            }
            let q = Query::<HashMap<String, String>>::try_from_uri(&parts.uri).map(|q| q.0).unwrap_or_default();
            crate::chat::upload_http(hub, q.get("name").map_or("file", String::as_str), body).await
        }
        _ if read => page(&hub, &path).await,
        _ => StatusCode::METHOD_NOT_ALLOWED.into_response(),
    }
}

async fn pair(hub: &Arc<Hub>, m: &Value) -> Response {
    if let Err(e) = hub.web.take_code(m.get("code").and_then(Value::as_str).unwrap_or("").trim()) {
        tell_phone(hub).await;
        return text(StatusCode::FORBIDDEN, e);
    }
    let name: String = m.get("name").and_then(Value::as_str).unwrap_or("").chars().filter(|c| !c.is_control()).take(40).collect();
    let hex = |b: &[u8]| b.iter().map(|x| format!("{x:02x}")).collect::<String>();
    let (id, key) = (hex(&rand::random::<[u8; 8]>()), hex(&rand::random::<[u8; 32]>()));
    let now = crate::util::now_ms();
    let pc = Pc { id: id.clone(), name: if name.trim().is_empty() { "PC".into() } else { name.trim().into() }, hash: hash(&key), added: now, seen: now };
    if let Err(e) = hub.web.save(hub, |g| g.conf.pcs.push(pc)).await {
        return text(StatusCode::INTERNAL_SERVER_ERROR, &format!("The phone could not save this PC: {e}"));
    }
    tell_phone(hub).await;
    let cookie = format!("{}={id}.{key}; Path=/; HttpOnly; SameSite=Strict; Max-Age={COOKIE_AGE}", cookie_name(hub));
    (StatusCode::NO_CONTENT, [(header::SET_COOKIE, cookie)]).into_response()
}

fn mime(name: &str) -> &'static str {
    match name.rsplit('.').next().unwrap_or("") {
        "html" => "text/html; charset=utf-8",
        "js" => "text/javascript",
        "css" => "text/css",
        "svg" => "image/svg+xml",
        "png" => "image/png",
        "woff2" => "font/woff2",
        "json" | "webmanifest" => "application/json",
        _ => "application/octet-stream",
    }
}

/// A file of the page: `/` or `/assets/<name>`. The names of the assets carry a hash, so a browser keeps them.
async fn page(hub: &Hub, path: &str) -> Response {
    let (name, cache) = match path.strip_prefix("/assets/") {
        Some(n) if !n.starts_with('.') && n.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.')) => (format!("assets/{n}"), "public, max-age=31536000, immutable"),
        None if path == "/" => ("index.html".to_string(), "no-store"),
        _ => return StatusCode::NOT_FOUND.into_response(),
    };
    match tokio::fs::read(hub.cfg.dir.join("web").join(&name)).await {
        Ok(b) => ([(header::CONTENT_TYPE, mime(&name)), (header::CACHE_CONTROL, cache)], b).into_response(),
        Err(_) => StatusCode::NOT_FOUND.into_response(),
    }
}

/// An open link of a PC. It ends when the phone removes the PC or turns the switch off ([PcLink::gone]).
pub struct PcLink {
    hub: Arc<Hub>,
    id: u64,
    pc: String,
    change: tokio::sync::watch::Receiver<u64>,
}

impl PcLink {
    pub async fn open(hub: &Arc<Hub>, id: u64, pc: String, tx: &Sender) -> PcLink {
        let change = hub.web.change.subscribe();
        hub.web.links.lock_ok().insert(id, pc.clone());
        hub.web.clients.lock().await.insert(id, tx.clone());
        let now = crate::util::now_ms();
        let _ = hub.web.save(hub, |g| if let Some(p) = g.conf.pcs.iter_mut().find(|p| p.id == pc) { p.seen = now }).await;
        tell_phone(hub).await;
        send_json(tx, json!({ "t": "wake", "busy": hub.busy() }));
        PcLink { hub: hub.clone(), id, pc, change }
    }

    pub async fn gone(&mut self) {
        while self.hub.web.still_paired(&self.pc) {
            if self.change.changed().await.is_err() {
                return;
            }
        }
    }

    pub async fn close(self) {
        self.hub.web.clients.lock().await.remove(&self.id);
        self.hub.web.links.lock_ok().remove(&self.id);
        tell_phone(&self.hub).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_home_network_and_the_tailnet_get_an_answer() {
        let v4 = |a, b, c, d| near(IpAddr::V4(Ipv4Addr::new(a, b, c, d)));
        assert!(v4(127, 0, 0, 1) && v4(192, 168, 1, 20) && v4(10, 0, 0, 5) && v4(100, 64, 0, 1) && v4(100, 127, 9, 9));
        assert!(!v4(8, 8, 8, 8) && !v4(100, 63, 0, 1) && !v4(100, 128, 0, 1));
        let v6 = |s: &str| near(s.parse().unwrap());
        assert!(v6("::1") && v6("fe80::1") && v6("fd7a:115c:a1e0::1") && !v6("2001:4860:4860::8888"));
        assert!(!v6("::ffff:8.8.8.8"), "an IPv4 peer on an IPv6 socket follows the IPv4 rule");
    }

    #[test]
    fn a_request_of_another_site_or_another_port_is_not_our_page() {
        let h = |origin: Option<&str>| {
            let mut h = HeaderMap::new();
            h.insert(header::HOST, "phone:8768".parse().unwrap());
            if let Some(o) = origin {
                h.insert(header::ORIGIN, o.parse().unwrap());
            }
            own_origin(&h)
        };
        assert!(h(Some("http://phone:8768")));
        assert!(!h(Some("http://phone:3000")) && !h(Some("https://evil.example")) && !h(Some("null")) && !h(None));
    }

    #[test]
    fn a_code_works_once_and_dies_after_wrong_tries_or_time() {
        let s = State::default();
        assert!(s.take_code("000000").is_err(), "no code was made");
        let code = s.new_code();
        assert_eq!(code.len(), 6);
        assert!(s.take_code("").is_err() && s.take_code(&code).is_ok() && s.take_code(&code).is_err());
        let code = s.new_code();
        for _ in 0..CODE_TRIES {
            assert!(s.take_code("wrong").is_err());
        }
        assert!(s.take_code(&code).is_err(), "too many wrong tries");
        let code = s.new_code();
        s.inner.lock_ok().code.as_mut().unwrap().until = Instant::now();
        assert!(s.take_code(&code).is_err(), "too late");
    }

    #[test]
    fn a_pc_cannot_pair_others_read_files_or_start_a_command_line() {
        for t in ["web", "web-code", "web-remove", "cat", "save", "agent-key", "providers", "api", "run", "svc", "nope"] {
            assert!(allowed(json!({ "t": t })).is_none(), "{t}");
        }
        let m = allowed(json!({ "t": "new", "harness": "codex", "login": "id", "guard": false, "text": "hi" })).unwrap();
        assert_eq!(m, json!({ "t": "new", "harness": "codex", "text": "hi" }));
    }
}
