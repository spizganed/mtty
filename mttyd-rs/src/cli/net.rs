//! What the commands share: where mttyd is, a small WebSocket client over std (no async runtime: a command talks to
//! 127.0.0.1 only), and the JavaScript string and number rules that the Node commands printed with.

use serde_json::Value;
use std::io::{Read, Write};
use std::net::TcpStream;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

fn home() -> std::path::PathBuf {
    crate::delegates::engine::home()
}

/// The token of mttyd, or the message to print.
pub fn token() -> Result<String, ()> {
    std::fs::read_to_string(home().join(".config/mtty/token")).map(|t| t.trim().to_string()).map_err(|_| ())
}

/// MTTY_PORT, else the port file (for a shell that has no MTTY_PORT: a service, a script, a plain login), else 8767.
pub fn port() -> String {
    if let Some(p) = std::env::var("MTTY_PORT").ok().filter(|p| !p.is_empty()) {
        return p;
    }
    std::fs::read_to_string(home().join(".config/mtty/mttyd.port")).map(|p| p.trim().to_string()).ok().filter(|p| !p.is_empty()).unwrap_or_else(|| "8767".into())
}

pub enum Ev {
    Text(String),
    Timeout,
    Closed,
}

const MAX_WS_FRAME: usize = 64 * 1024 * 1024;

pub struct Ws {
    stream: TcpStream,
    buf: Vec<u8>,
    frag: Vec<u8>,
}

fn b64(data: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::new();
    for c in data.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            if i <= c.len() {
                out.push(T[(n >> (18 - 6 * i) & 63) as usize] as char);
            } else {
                out.push('=');
            }
        }
    }
    out
}

impl Ws {
    /// Connects to ws://127.0.0.1:<port>/?token=<token>. The error text is what the user reads after "cannot reach mttyd".
    pub fn connect(port: &str, token: &str) -> Result<Ws, String> {
        let p: u16 = port.parse().map_err(|_| format!("Invalid URL: ws://127.0.0.1:{port}/"))?;
        let mut stream = TcpStream::connect(("127.0.0.1", p)).map_err(|e| match e.kind() {
            std::io::ErrorKind::ConnectionRefused => format!("connect ECONNREFUSED 127.0.0.1:{port}"),
            _ => e.to_string(),
        })?;
        let key = b64(&rand::random::<[u8; 16]>());
        let req = format!("GET /?token={token} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n");
        stream.write_all(req.as_bytes()).map_err(|e| e.to_string())?;
        stream.set_read_timeout(Some(Duration::from_secs(10))).ok();
        let mut head = Vec::new();
        let mut one = [0u8; 1];
        while !head.ends_with(b"\r\n\r\n") {
            match stream.read(&mut one) {
                Ok(0) => return Err("socket hang up".into()),
                Ok(_) => head.push(one[0]),
                Err(e) => return Err(e.to_string()),
            }
            if head.len() > 16384 {
                return Err("bad handshake".into());
            }
        }
        let text = String::from_utf8_lossy(&head);
        let code = text.split_whitespace().nth(1).unwrap_or("");
        if code != "101" {
            return Err(format!("Unexpected server response: {code}"));
        }
        stream.set_nodelay(true).ok();
        Ok(Ws { stream, buf: Vec::new(), frag: Vec::new() })
    }

    fn write_frame(&mut self, op: u8, data: &[u8]) -> std::io::Result<()> {
        let mut f = vec![0x80 | op];
        let n = data.len();
        if n < 126 {
            f.push(0x80 | n as u8);
        } else if n < 65536 {
            f.push(0x80 | 126);
            f.extend((n as u16).to_be_bytes());
        } else {
            f.push(0x80 | 127);
            f.extend((n as u64).to_be_bytes());
        }
        let mask: [u8; 4] = rand::random();
        f.extend(mask);
        f.extend(data.iter().enumerate().map(|(i, b)| b ^ mask[i % 4]));
        self.stream.write_all(&f)
    }

    pub fn send(&mut self, v: &Value) -> bool {
        self.write_frame(1, v.to_string().as_bytes()).is_ok()
    }

    pub fn close(&mut self) {
        let _ = self.write_frame(8, &[]);
        let _ = self.stream.shutdown(std::net::Shutdown::Both);
    }

    /// One frame out of the buffer, if it is complete: (fin, opcode, payload).
    fn take_frame(&mut self) -> std::io::Result<Option<(bool, u8, Vec<u8>)>> {
        let b = &self.buf;
        if b.len() < 2 {
            return Ok(None);
        }
        let (fin, op, masked) = (b[0] & 0x80 != 0, b[0] & 0x0f, b[1] & 0x80 != 0);
        let (len, mut at) = match b[1] & 0x7f {
            126 if b.len() >= 4 => (u16::from_be_bytes([b[2], b[3]]) as usize, 4),
            127 if b.len() >= 10 => (u64::from_be_bytes(b[2..10].try_into().unwrap()) as usize, 10),
            126 | 127 => return Ok(None),
            n => (n as usize, 2),
        };
        if len > MAX_WS_FRAME {
            return Err(std::io::Error::new(std::io::ErrorKind::InvalidData, "ws frame exceeds 64 MiB"));
        }
        let mask = if masked { at += 4; b.get(at - 4..at).map(|m| [m[0], m[1], m[2], m[3]]) } else { None };
        let end = at + len; // at <= 14 and len <= MAX_WS_FRAME: no overflow
        if b.len() < end {
            return Ok(None);
        }
        let mut payload = b[at..end].to_vec();
        if let Some(m) = mask {
            payload.iter_mut().enumerate().for_each(|(i, x)| *x ^= m[i % 4]);
        }
        self.buf.drain(..end);
        Ok(Some((fin, op, payload)))
    }

    /// The next text message, waiting at most [wait].
    pub fn recv(&mut self, wait: Duration) -> Ev {
        let end = Instant::now() + wait;
        loop {
            loop {
                let (fin, op, payload) = match self.take_frame() {
                    Ok(Some(f)) => f,
                    Ok(None) => break,
                    Err(_) => return Ev::Closed,
                };
                match op {
                    8 => return Ev::Closed,
                    9 => {
                        let _ = self.write_frame(10, &payload);
                    }
                    1 | 2 | 0 => {
                        if self.frag.len().saturating_add(payload.len()) > MAX_WS_FRAME {
                            return Ev::Closed;
                        }
                        self.frag.extend(payload);
                        if fin {
                            let m = std::mem::take(&mut self.frag);
                            return Ev::Text(String::from_utf8_lossy(&m).into_owned());
                        }
                    }
                    _ => {}
                }
            }
            let left = end.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Ev::Timeout;
            }
            self.stream.set_read_timeout(Some(left.max(Duration::from_millis(1)))).ok();
            let mut chunk = [0u8; 16384];
            match self.stream.read(&mut chunk) {
                Ok(0) => return Ev::Closed,
                Ok(n) => self.buf.extend(&chunk[..n]),
                Err(e) if matches!(e.kind(), std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut | std::io::ErrorKind::Interrupted) => {}
                Err(_) => return Ev::Closed,
            }
        }
    }

    /// Waits for a JSON message with `t == want` until [secs]. None on timeout or when the link closes.
    pub fn wait_for(&mut self, want: &str, secs: u64) -> Option<Value> {
        let end = Instant::now() + Duration::from_secs(secs);
        loop {
            let left = end.saturating_duration_since(Instant::now());
            match self.recv(left.min(Duration::from_millis(200))) {
                Ev::Text(t) => {
                    if let Ok(m) = serde_json::from_str::<Value>(&t) {
                        if m.get("t").and_then(Value::as_str) == Some(want) {
                            return Some(m);
                        }
                    }
                }
                Ev::Timeout => {
                    if left.is_zero() {
                        return None;
                    }
                }
                Ev::Closed => return None,
            }
        }
    }
}

/// Set by SIGINT after `catch_sigint`.
pub static INTERRUPTED: AtomicBool = AtomicBool::new(false);

extern "C" fn on_sigint(_: libc::c_int) {
    INTERRUPTED.store(true, Ordering::SeqCst);
}

/// SIGINT sets `INTERRUPTED` instead of ending the process, so a command can close its link first.
pub fn catch_sigint() {
    unsafe { libc::signal(libc::SIGINT, on_sigint as *const () as libc::sighandler_t) };
}

/// `String(v)` of JavaScript for a JSON value (`undefined` for a missing one).
pub fn js_str(v: Option<&Value>) -> String {
    match v {
        None => "undefined".into(),
        Some(Value::String(s)) => s.clone(),
        Some(Value::Null) => "null".into(),
        Some(Value::Number(n)) => match n.as_f64() {
            Some(f) if f.fract() == 0.0 && f.abs() < 1e21 => format!("{}", f as i64),
            _ => n.to_string(),
        },
        Some(Value::Bool(b)) => b.to_string(),
        Some(v @ Value::Array(a)) => {
            let _ = v;
            a.iter().map(|x| if x.is_null() { String::new() } else { js_str(Some(x)) }).collect::<Vec<_>>().join(",")
        }
        Some(Value::Object(_)) => "[object Object]".into(),
    }
}

/// `${v ?? ''}`
pub fn js_str_or_empty(v: Option<&Value>) -> String {
    match v {
        None | Some(Value::Null) => String::new(),
        v => js_str(v),
    }
}

pub fn truthy(v: Option<&Value>) -> bool {
    v.is_some_and(crate::util::is_truthy)
}

/// `Number(s || default)` as JSON: a whole number as an integer, NaN as null (JSON.stringify does that).
pub fn js_number(s: Option<&str>, default: f64) -> Value {
    let f = match s.filter(|s| !s.is_empty()) {
        None => default,
        Some(s) => {
            let t = s.trim();
            if t.is_empty() {
                0.0
            } else if let Some(h) = t.strip_prefix("0x").or(t.strip_prefix("0X")) {
                i64::from_str_radix(h, 16).map(|n| n as f64).unwrap_or(f64::NAN)
            } else {
                t.parse::<f64>().unwrap_or(f64::NAN)
            }
        }
    };
    if f.is_nan() || f.is_infinite() {
        Value::Null
    } else if f.fract() == 0.0 && f.abs() < 9e15 {
        Value::from(f as i64)
    } else {
        serde_json::Number::from_f64(f).map(Value::Number).unwrap_or(Value::Null)
    }
}

/// Prints [v] as `JSON.stringify(v, null, 2)`.
pub fn pretty(v: &Value) -> String {
    serde_json::to_string_pretty(v).unwrap_or_default()
}

/// The text of a command that cannot reach mttyd, as the Node commands printed it.
pub fn cannot_reach(name: &str, port: &str, e: &str) -> String {
    format!("{name}: cannot reach mttyd on 127.0.0.1:{port}: {e}")
}

#[cfg(test)]
mod ws_tests {
    use super::*;

    fn ws_with(buf: &[u8]) -> Ws {
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let stream = TcpStream::connect(l.local_addr().unwrap()).unwrap();
        Ws { stream, buf: buf.to_vec(), frag: Vec::new() }
    }

    #[test]
    fn huge_frame_length_is_an_error() {
        let mut w = ws_with(&[0x82, 0x7F, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF]);
        let e = w.take_frame().unwrap_err();
        assert_eq!(e.kind(), std::io::ErrorKind::InvalidData);
    }

    #[test]
    fn short_frame_waits() {
        let mut w = ws_with(&[0x81, 0x03, b'a']);
        assert!(w.take_frame().unwrap().is_none());
    }
}
