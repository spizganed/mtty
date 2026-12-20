//! Helpers of the settings parts: running programs, JSON text, JavaScript-like coercions.

use crate::util::LockExt;
use anyhow::{Result, anyhow};
use serde::Serialize;
use serde_json::Value;
use std::process::Stdio;
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::process::Command;

/// Options of `run`.
#[derive(Default, Clone)]
pub struct RunOpts {
    pub cwd: Option<String>,
    pub env: Vec<(String, String)>,
    pub timeout: Option<Duration>,
}

/// Runs a program and returns its stdout. A failure is an error with the stderr text (as the Node `run` does).
pub async fn run(cmd: &str, args: &[&str], o: RunOpts) -> Result<String> {
    let mut c = Command::new(cmd);
    c.args(args).stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()).kill_on_drop(true);
    if let Some(d) = &o.cwd {
        c.current_dir(d);
    }
    for (k, v) in &o.env {
        c.env(k, v);
    }
    let fut = c.output();
    let out = match o.timeout {
        Some(t) => tokio::time::timeout(t, fut).await.map_err(|_| anyhow!("Command failed: {cmd} (timeout)"))??,
        None => fut.await?,
    };
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return Err(anyhow!(if err.is_empty() { format!("Command failed: {cmd} {}", args.join(" ")) } else { err }));
    }
    Ok(String::from_utf8_lossy(&out.stdout).into_owned())
}

pub async fn run_simple(cmd: &str, args: &[&str]) -> Result<String> {
    run(cmd, args, RunOpts::default()).await
}

/// The result of `capture`: the exit code (127 when the program did not start) and stdout and stderr together.
pub struct Cap {
    pub code: i32,
    pub text: String,
}

/// Runs a program and collects its output, also when it fails. `input` goes to stdin. The tools that read the terminal
/// colors or look for updates are told not to.
pub async fn capture(cmd: &str, args: &[&str], input: Option<&str>, env: &[(&str, &str)]) -> Cap {
    let mut c = Command::new(cmd);
    c.args(args).env("NO_COLOR", "1").env("GH_NO_UPDATE_NOTIFIER", "1").stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped()).kill_on_drop(true);
    for (k, v) in env {
        c.env(k, v);
    }
    let mut child = match c.spawn() {
        Ok(c) => c,
        Err(e) => return Cap { code: 127, text: e.to_string() },
    };
    let buf: Arc<StdMutex<Vec<u8>>> = Arc::new(StdMutex::new(Vec::new()));
    let mut readers = Vec::new();
    if let Some(mut o) = child.stdout.take() {
        let b = buf.clone();
        readers.push(tokio::spawn(async move {
            let mut chunk = [0u8; 4096];
            while let Ok(n) = o.read(&mut chunk).await {
                if n == 0 {
                    break;
                }
                b.lock_ok().extend_from_slice(&chunk[..n]);
            }
        }));
    }
    if let Some(mut o) = child.stderr.take() {
        let b = buf.clone();
        readers.push(tokio::spawn(async move {
            let mut chunk = [0u8; 4096];
            while let Ok(n) = o.read(&mut chunk).await {
                if n == 0 {
                    break;
                }
                b.lock_ok().extend_from_slice(&chunk[..n]);
            }
        }));
    }
    if let Some(mut i) = child.stdin.take() {
        let _ = i.write_all(input.unwrap_or("").as_bytes()).await;
    }
    let status = child.wait().await;
    for r in readers {
        let _ = r.await;
    }
    let text = String::from_utf8_lossy(&buf.lock_ok()).trim().to_string();
    Cap { code: status.ok().and_then(|s| s.code()).unwrap_or(-1), text }
}

/// JSON text with `indent` spaces, as `JSON.stringify(v, null, indent)` writes it.
pub fn to_json_indent<T: Serialize>(v: &T, indent: usize) -> String {
    let pad = vec![b' '; indent];
    let mut out = Vec::new();
    let f = serde_json::ser::PrettyFormatter::with_indent(&pad);
    let mut ser = serde_json::Serializer::with_formatter(&mut out, f);
    if v.serialize(&mut ser).is_err() {
        return String::new();
    }
    String::from_utf8(out).unwrap_or_default()
}

/// `String(v || '')` of JavaScript for a message field.
pub fn jstr(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) if n.as_f64() != Some(0.0) => n.to_string(),
        Value::Bool(true) => "true".into(),
        _ => String::new(),
    }
}

/// `String(v ?? '')`.
pub fn jstr_nullish(v: Option<&Value>) -> String {
    match v {
        None | Some(Value::Null) => String::new(),
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        Some(Value::Bool(b)) => b.to_string(),
        Some(other) => other.to_string(),
    }
}

/// A number as JSON: a whole one with no fraction.
pub fn num(f: f64) -> Value {
    if f.is_finite() && f.fract() == 0.0 && f.abs() < 9e15 { Value::from(f as i64) } else { serde_json::Number::from_f64(f).map(Value::Number).unwrap_or(Value::Null) }
}

/// The first `n` characters (the JavaScript `slice(0, n)`).
pub fn head(s: &str, n: usize) -> String {
    s.chars().take(n).collect()
}

pub fn is_dir(p: &std::path::Path) -> bool {
    std::fs::metadata(p).map(|m| m.is_dir()).unwrap_or(false)
}

/// `\w` of JavaScript regular expressions: ASCII word characters.
pub fn is_word(c: char) -> bool {
    c.is_ascii_alphanumeric() || c == '_'
}

/// A fresh folder for a test.
#[cfg(test)]
pub fn temp_dir(tag: &str) -> std::path::PathBuf {
    use std::sync::atomic::{AtomicU64, Ordering};
    static N: AtomicU64 = AtomicU64::new(0);
    let p = std::env::temp_dir().join(format!("mttyd-{tag}-{}-{}", std::process::id(), N.fetch_add(1, Ordering::SeqCst)));
    let _ = std::fs::remove_dir_all(&p);
    std::fs::create_dir_all(&p).unwrap();
    p
}
