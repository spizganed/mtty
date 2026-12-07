//! Small helpers that every module uses.

use serde_json::Value;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

/// File or directory metadata fingerprint for cache invalidation:
/// `(dev, ino, ctime, ctime_nsec, mtime, mtime_nsec, len)`.
/// Returns `None` if the path does not exist or cannot be stat'd.
pub type FileStamp = Option<(u64, u64, i64, i64, i64, i64, u64)>;

pub fn file_stamp(path: &Path) -> FileStamp {
    use std::os::unix::fs::MetadataExt;
    std::fs::metadata(path).ok().map(|m| (m.dev(), m.ino(), m.ctime(), m.ctime_nsec(), m.mtime(), m.mtime_nsec(), m.len()))
}

/// JavaScript truthiness of a JSON value.
pub fn is_truthy(v: &Value) -> bool {
    match v {
        Value::Null => false,
        Value::Bool(b) => *b,
        Value::Number(n) => n.as_f64().map(|f| f != 0.0 && !f.is_nan()).unwrap_or(true),
        Value::String(s) => !s.is_empty(),
        _ => true,
    }
}

/// A JSON file, or `Value::Null` when it is missing or bad.
pub fn read_json(path: &Path) -> Value {
    std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or(Value::Null)
}

/// Writes a file through a temporary file and a rename: a reader never sees half a file.
pub fn write_atomic(path: &Path, data: &[u8]) -> std::io::Result<()> {
    use std::sync::atomic::{AtomicU64, Ordering};
    static SEQ: AtomicU64 = AtomicU64::new(0);
    if let Some(d) = path.parent() {
        std::fs::create_dir_all(d)?;
    }
    let tmp = std::path::PathBuf::from(format!("{}.tmp.{}.{}", path.display(), std::process::id(), SEQ.fetch_add(1, Ordering::Relaxed)));
    std::fs::write(&tmp, data)?;
    std::fs::rename(&tmp, path)
}

/// Milliseconds since 1970.
pub fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

/// The names in a folder; none when it cannot be read.
pub fn safe_list(dir: &Path) -> Vec<String> {
    std::fs::read_dir(dir).map(|d| d.filter_map(|e| e.ok()).map(|e| e.file_name().to_string_lossy().into_owned()).collect()).unwrap_or_default()
}

/// A string field of a message, or "".
pub fn s<'a>(m: &'a Value, k: &str) -> &'a str {
    m.get(k).and_then(Value::as_str).unwrap_or("")
}

/// A refusal that the user sees in the app (busy, a missing file, a closed window): not a fault of mttyd, so errors.log
/// skips it.
pub fn expected_error(msg: &str, t: &str) -> bool {
    static RE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    let re = RE.get_or_init(|| {
        regex::Regex::new(r"^(Wait until|This project has|Send a message first|unknown harness|Only Claude Code accounts)|no current target|can't find (session|window)|is not running").unwrap()
    });
    re.is_match(msg) || (t == "open" && msg.starts_with("No such file"))
}

/// One line in ~/.config/mtty/errors.log (Settings and the Logs screen show it) and on stderr.
pub fn log_error(conf: &Path, what: &str, msg: &str) {
    use std::io::Write;
    let first: String = msg.lines().next().unwrap_or("").chars().take(300).collect();
    let line = format!("{what}: {first}");
    eprintln!("{line}");
    let at = chrono::Utc::now().format("%Y-%m-%dT%H:%M:%S%.3fZ");
    if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(conf.join("errors.log")) {
        let _ = writeln!(f, "{at} {line}");
    }
}


#[cfg(test)]
mod tests {
    /// The regex crate reads `\w` and `\d` as Unicode classes: one `[\w-]{8,100}` compiled to megabytes and stayed for
    /// good. JavaScript (the spec of the port) reads them as ASCII. Patterns use `[0-9A-Za-z_]` and `[0-9]`.
    #[test]
    fn no_unicode_word_or_digit_class_in_patterns() {
        let src = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
        let mut bad = Vec::new();
        let mut stack = vec![src];
        while let Some(d) = stack.pop() {
            for e in std::fs::read_dir(&d).unwrap().flatten() {
                let p = e.path();
                if p.is_dir() {
                    stack.push(p);
                    continue;
                }
                if p.extension().is_none_or(|x| x != "rs") {
                    continue;
                }
                for (n, line) in std::fs::read_to_string(&p).unwrap().lines().enumerate() {
                    let code = line.trim_start();
                    if code.starts_with("//") {
                        continue;
                    }
                    if code.contains("r\"") || code.contains("r#\"") {
                        for k in ["\\w", "\\d", "\\W", "\\D"] {
                            if code.contains(k) && !code.contains(&format!("\\{k}")) {
                                bad.push(format!("{}:{}", p.display(), n + 1));
                            }
                        }
                    }
                }
            }
        }
        assert!(bad.is_empty(), "Unicode \\w or \\d in a pattern: {bad:?}");
    }
}
