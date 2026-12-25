//! The client side of the PTY host (`tools/ptyhost/host.c`, the binary `mtty-ptyhost`). docs/PTYHOST.md.
//!
//! Frames on a Unix socket: `[type: 1 byte][length: 4 bytes, big endian][payload]`.
//! `J` is a JSON object (`{op, rid?, ...}`); the host answers with the same `rid`.
//! `D` is terminal bytes: `[id length: 1 byte][id][bytes]`.

use crate::util::LockExt;
use anyhow::{Context, Result, anyhow, bail};
use bytes::{Buf, Bytes, BytesMut};
use serde_json::{Map, Value, json};
use std::collections::{HashMap, HashSet};
use std::os::unix::process::CommandExt;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::UnixStream;
use tokio::net::unix::OwnedWriteHalf;
use tokio::sync::{Mutex, mpsc, oneshot};

/// The host version this mttyd speaks. An older host keeps running while it has sessions.
pub const VERSION: u64 = 7;

/// One frame.
pub fn frame(kind: u8, payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(5 + payload.len());
    out.push(kind);
    out.extend_from_slice(&(payload.len() as u32).to_be_bytes());
    out.extend_from_slice(payload);
    out
}

/// A `D` frame: the bytes for one session.
pub fn data_frame(id: &str, bytes: &[u8]) -> Vec<u8> {
    let name = id.as_bytes();
    let mut p = Vec::with_capacity(1 + name.len() + bytes.len());
    p.push(name.len().min(255) as u8);
    p.extend_from_slice(&name[..name.len().min(255)]);
    p.extend_from_slice(bytes);
    frame(b'D', &p)
}

/// How long a request waits for the host. A stalled host must not freeze the callers (a link's status tick awaits it).
const REQUEST_TIMEOUT: Duration = Duration::from_secs(10);

/// The largest payload the host may send in one frame.
const MAX_FRAME: usize = 16 * 1024 * 1024;

/// Splits a byte stream into frames. `push` adds a chunk; `next` gives each whole frame as zero-copy `Bytes`.
#[derive(Default)]
pub struct Reader {
    buf: BytesMut,
}

impl Reader {
    pub fn push(&mut self, chunk: &[u8]) {
        self.buf.extend_from_slice(chunk);
    }
    pub fn buf_mut(&mut self) -> &mut BytesMut {
        &mut self.buf
    }
    /// The next whole frame, `None` when more bytes are needed, an error for a length above `MAX_FRAME`.
    pub fn next(&mut self) -> std::io::Result<Option<(u8, Bytes)>> {
        if self.buf.len() < 5 {
            return Ok(None);
        }
        let n = u32::from_be_bytes([self.buf[1], self.buf[2], self.buf[3], self.buf[4]]) as usize;
        if n > MAX_FRAME {
            return Err(std::io::Error::new(std::io::ErrorKind::InvalidData, "ptyhost frame too large"));
        }
        if self.buf.len() < 5 + n {
            return Ok(None);
        }
        let kind = self.buf[0];
        self.buf.advance(5);
        let payload = self.buf.split_to(n).freeze();
        Ok(Some((kind, payload)))
    }
}

/// The id and the bytes of a `D` payload.
pub fn parse_data(p: &[u8]) -> Option<(String, &[u8])> {
    let n = *p.first()? as usize;
    if p.len() < 1 + n {
        return None;
    }
    Some((String::from_utf8_lossy(&p[1..1 + n]).into_owned(), &p[1 + n..]))
}

/// Zero-copy split of a `D` payload into `(id, bytes)`.
pub fn parse_data_bytes(mut p: Bytes) -> Option<(String, Bytes)> {
    let n = *p.first()? as usize;
    if p.len() < 1 + n {
        return None;
    }
    p.advance(1);
    let id_bytes = p.split_to(n);
    Some((String::from_utf8_lossy(&id_bytes).into_owned(), p))
}

/// What a connection gets from the host apart from answers.
pub enum Incoming {
    Data(String, Bytes),
    Event(Value),
    Closed,
}

type Waiting = Arc<Mutex<HashMap<u64, oneshot::Sender<Result<Value>>>>>;

/// A connection to the host.
pub struct Conn {
    writer: Mutex<OwnedWriteHalf>,
    waiting: Waiting,
    rid: AtomicU64,
    closed: Arc<std::sync::atomic::AtomicBool>,
    /// The sessions with input that the host dropped (its `error` event), until the next [Conn::write_whole].
    dropped: Arc<std::sync::Mutex<HashSet<String>>>,
    pub hello: Mutex<Value>,
}

impl Conn {
    /// Connects to the socket at `path`. Output and events go to `tx`.
    pub async fn connect(path: &Path, tx: mpsc::UnboundedSender<Incoming>) -> Result<Arc<Conn>> {
        let sock = UnixStream::connect(path).await.with_context(|| format!("connect {}", path.display()))?;
        let (mut rd, wr) = sock.into_split();
        let waiting: Waiting = Arc::default();
        let closed = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let dropped: Arc<std::sync::Mutex<HashSet<String>>> = Arc::default();
        let conn = Arc::new(Conn { writer: Mutex::new(wr), waiting: waiting.clone(), rid: AtomicU64::new(0), closed: closed.clone(), dropped: dropped.clone(), hello: Mutex::new(Value::Null) });
        tokio::spawn(async move {
            let mut reader = Reader { buf: BytesMut::with_capacity(64 * 1024) };
            'read: loop {
                if reader.buf_mut().capacity() - reader.buf_mut().len() < 64 * 1024 {
                    reader.buf_mut().reserve(64 * 1024);
                }
                match rd.read_buf(reader.buf_mut()).await {
                    Ok(0) | Err(_) => break,
                    Ok(_) => {}
                }
                loop {
                    let (kind, p) = match reader.next() {
                        Ok(Some(f)) => f,
                        Ok(None) => break,
                        Err(_) => break 'read,
                    };
                    if kind == b'D' {
                        if let Some((id, bytes)) = parse_data_bytes(p) {
                            let _ = tx.send(Incoming::Data(id, bytes));
                        }
                        continue;
                    }
                    let Ok(m) = serde_json::from_slice::<Value>(&p) else { continue };
                    let rid = m.get("rid").and_then(Value::as_u64);
                    let w = match rid {
                        Some(r) => waiting.lock().await.remove(&r),
                        None => None,
                    };
                    match w {
                        Some(w) => {
                            let r = if m.get("op").and_then(Value::as_str) == Some("error") {
                                Err(anyhow!(m.get("error").and_then(Value::as_str).unwrap_or("PTY host error").to_string()))
                            } else {
                                Ok(m)
                            };
                            let _ = w.send(r);
                        }
                        None => {
                            if let (Some("error"), Some(id)) = (m.get("op").and_then(Value::as_str), m.get("id").and_then(Value::as_str)) {
                                dropped.lock_ok().insert(id.to_string());
                            }
                            let _ = tx.send(Incoming::Event(m));
                        }
                    }
                }
            }
            closed.store(true, Ordering::SeqCst);
            for (_, w) in waiting.lock().await.drain() {
                let _ = w.send(Err(anyhow!("the PTY host closed the connection")));
            }
            let _ = tx.send(Incoming::Closed);
        });
        Ok(conn)
    }

    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    /// Sends `{op, rid, ...fields}` and waits for the answer. An `error` answer is an `Err`.
    pub async fn request(&self, op: &str, fields: Value) -> Result<Value> {
        let rid = self.rid.fetch_add(1, Ordering::SeqCst) + 1;
        let mut m = match fields {
            Value::Object(m) => m,
            _ => Map::new(),
        };
        m.insert("op".into(), json!(op));
        m.insert("rid".into(), json!(rid));
        let (tx, rx) = oneshot::channel();
        self.waiting.lock().await.insert(rid, tx);
        let bytes = frame(b'J', serde_json::to_vec(&Value::Object(m))?.as_slice());
        if let Err(e) = self.send(&bytes).await {
            self.waiting.lock().await.remove(&rid);
            return Err(e);
        }
        match tokio::time::timeout(REQUEST_TIMEOUT, rx).await {
            Ok(r) => r.map_err(|_| anyhow!("the PTY host closed the connection"))?,
            Err(_) => {
                self.waiting.lock().await.remove(&rid);
                bail!("the PTY host did not answer {op} in {} s", REQUEST_TIMEOUT.as_secs())
            }
        }
    }

    /// Writes one frame. A host that does not read blocks no caller for ever: after the time limit the connection is closed,
    /// since a cut frame leaves the stream unusable.
    async fn send(&self, frame: &[u8]) -> Result<()> {
        let write = async {
            let mut w = self.writer.lock().await;
            if self.is_closed() {
                bail!("the PTY host closed the connection");
            }
            w.write_all(frame).await.context("PTY host write")
        };
        match tokio::time::timeout(REQUEST_TIMEOUT, write).await {
            Ok(r) => r,
            Err(_) => {
                self.closed.store(true, Ordering::SeqCst);
                self.close().await;
                bail!("the PTY host took no input for {} s", REQUEST_TIMEOUT.as_secs())
            }
        }
    }

    /// Input for session `id`.
    pub async fn write(&self, id: &str, bytes: &[u8]) -> Result<()> {
        self.send(&data_frame(id, bytes)).await
    }

    /// Input for session `id` that must arrive whole: an error when its program reads nothing and the queue of the host is full.
    pub async fn write_whole(&self, id: &str, bytes: &[u8]) -> Result<()> {
        self.dropped.lock_ok().remove(id);
        self.write(id, bytes).await?;
        // The host takes its frames in order: the `error` event for these bytes comes before the answer to this request. A host
        // that is only slow still has the bytes.
        if let Err(e) = self.request("hello", json!({})).await {
            if self.is_closed() {
                return Err(e);
            }
        }
        if self.dropped.lock_ok().remove(id) {
            bail!("The program in this window does not read its input.");
        }
        Ok(())
    }

    pub async fn close(&self) {
        let _ = self.writer.lock().await.shutdown().await;
    }
}

/// The host binary: `$MTTY_PTYHOST`, else next to this binary, else `prebuilt/` of the mttyd folder.
pub fn host_binary(mttyd_dir: &Path) -> PathBuf {
    if let Ok(p) = std::env::var("MTTY_PTYHOST") {
        return p.into();
    }
    let mut c = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(d) = exe.parent() {
            c.push(d.join("mtty-ptyhost"));
        }
    }
    c.push(mttyd_dir.join("mtty-ptyhost"));
    c.push(mttyd_dir.join("prebuilt").join("mtty-ptyhost"));
    c.iter().find(|p| p.exists()).cloned().unwrap_or_else(|| c[0].clone())
}

async fn hello(c: Arc<Conn>) -> Result<Arc<Conn>> {
    let h = c.request("hello", json!({})).await?;
    let v = h.get("version").and_then(Value::as_u64).unwrap_or(0);
    if v > VERSION {
        c.close().await;
        bail!("the PTY host is newer ({v}) than this mttyd ({VERSION})");
    }
    *c.hello.lock().await = h;
    Ok(c)
}

/// Connects to the host on `path`; starts it first when none answers. The host is a new session leader, so it lives on
/// when mttyd exits. An older host with no session is asked to quit and replaced.
pub async fn ensure_host(path: &Path, host: &Path, tx: mpsc::UnboundedSender<Incoming>) -> Result<Arc<Conn>> {
    if let Ok(c) = Conn::connect(path, tx.clone()).await {
        if let Ok(c) = hello(c).await {
            let h = c.hello.lock().await.clone();
            let live = h.get("live").map(|v| v.as_bool().unwrap_or(false) || v.as_u64().unwrap_or(0) > 0).unwrap_or(false);
            if h.get("version").and_then(Value::as_u64).unwrap_or(0) >= VERSION || live {
                return Ok(c);
            }
            let _ = c.request("quit", json!({})).await;
            c.close().await;
            let end = Instant::now() + Duration::from_secs(2);
            while Instant::now() < end && path.exists() {
                tokio::time::sleep(Duration::from_millis(50)).await;
            }
        }
    }
    let mut cmd = std::process::Command::new(host);
    cmd.arg(path).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null());
    // SAFETY: setsid is async-signal-safe; it makes the host a session leader that outlives mttyd.
    unsafe {
        cmd.pre_exec(|| {
            libc::setsid();
            Ok(())
        });
    }
    cmd.spawn().with_context(|| format!("start {}", host.display()))?;
    let end = Instant::now() + Duration::from_secs(5);
    while Instant::now() < end {
        if let Ok(c) = Conn::connect(path, tx.clone()).await {
            if let Ok(c) = hello(c).await {
                return Ok(c);
            }
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    bail!("the PTY host did not start")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frames_round_trip_across_chunks() {
        let mut bytes = frame(b'J', br#"{"op":"hello"}"#);
        bytes.extend(data_frame("s1", b"hi"));
        let mut r = Reader::default();
        r.push(&bytes[..3]);
        assert!(r.next().unwrap().is_none());
        r.push(&bytes[3..]);
        let (k, p) = r.next().unwrap().unwrap();
        assert_eq!((k, p.as_ref()), (b'J', br#"{"op":"hello"}"#.as_slice()));
        let (k, p) = r.next().unwrap().unwrap();
        assert_eq!(k, b'D');
        assert_eq!(parse_data(&p).unwrap(), ("s1".to_string(), b"hi".as_slice()));
        assert!(r.next().unwrap().is_none());
        assert_eq!(r.buf.len(), 0);
    }

    #[test]
    fn oversize_frame_is_refused() {
        let mut r = Reader::default();
        let mut h = vec![b'J'];
        h.extend_from_slice(&((MAX_FRAME as u32) + 1).to_be_bytes());
        r.push(&h);
        assert_eq!(r.next().unwrap_err().kind(), std::io::ErrorKind::InvalidData);
    }

    #[test]
    fn many_frames_compact() {
        let mut r = Reader::default();
        let payload = vec![7u8; 1000];
        for _ in 0..200 {
            r.push(&frame(b'J', &payload));
        }
        let mut n = 0;
        while let Some((_, p)) = r.next().unwrap() {
            assert_eq!(p.len(), 1000);
            n += 1;
        }
        assert_eq!(n, 200);
        assert_eq!(r.buf.len(), 0);
    }

    #[tokio::test]
    async fn input_that_the_host_drops_is_an_error() {
        let d = crate::settings::common::temp_dir("dropped");
        let path = d.join("host.sock");
        let l = tokio::net::UnixListener::bind(&path).unwrap();
        tokio::spawn(async move {
            let (mut s, _) = l.accept().await.unwrap();
            let (mut r, mut buf) = (Reader::default(), [0u8; 4096]);
            while let Ok(n) = s.read(&mut buf).await {
                if n == 0 {
                    break;
                }
                r.push(&buf[..n]);
                while let Some((k, p)) = r.next().unwrap() {
                    let answer = if k == b'D' {
                        if parse_data(&p).unwrap().0 != "stuck" {
                            continue;
                        }
                        json!({ "op": "error", "id": "stuck", "error": "the program does not read its input", "dropped": 2 })
                    } else {
                        json!({ "op": "hello", "rid": serde_json::from_slice::<Value>(&p).unwrap()["rid"] })
                    };
                    s.write_all(&frame(b'J', answer.to_string().as_bytes())).await.unwrap();
                }
            }
        });
        let (tx, _rx) = mpsc::unbounded_channel();
        let c = Conn::connect(&path, tx).await.unwrap();
        assert!(c.write_whole("stuck", b"hi").await.is_err());
        c.write_whole("ok", b"hi").await.unwrap();
        let _ = std::fs::remove_dir_all(&d);
    }


    #[tokio::test]
    async fn a_host_that_does_not_read_blocks_no_caller_for_ever() {
        let d = crate::settings::common::temp_dir("ptyhost-stall");
        let path = d.join("s.sock");
        let listener = tokio::net::UnixListener::bind(&path).unwrap();
        let (tx, _rx) = mpsc::unbounded_channel();
        let conn = Conn::connect(&path, tx).await.unwrap();
        let _held = listener.accept().await.unwrap();
        let e = conn.write("s", &vec![0u8; 8 << 20]).await.unwrap_err();
        assert!(e.to_string().contains("took no input"), "{e}");
        assert!(conn.is_closed());
        let _ = std::fs::remove_dir_all(&d);
    }
}
