//! Small helpers that every module uses.

use anyhow::{Context, Result, bail};
use serde_json::{Map, Value};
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

static TMP_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// A temp name next to `path`: the full file name plus pid and a counter, so no two writers share it.
fn tmp_path(path: &Path) -> std::path::PathBuf {
    let seq = TMP_SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let mut os = path.as_os_str().to_os_string();
    os.push(format!(".tmp.{}.{seq}", std::process::id()));
    os.into()
}

/// Writes `data` to a new temp file (mode `mode`), then renames it over `path`. The temp file goes on any error.
fn write_via_tmp(path: &Path, data: &[u8], mode: u32, exact: bool) -> std::io::Result<()> {
    use std::io::Write;
    use std::os::unix::fs::OpenOptionsExt;
    if let Some(d) = path.parent() {
        std::fs::create_dir_all(d)?;
    }
    let tmp = tmp_path(path);
    let res = (|| {
        let mut f = std::fs::OpenOptions::new().write(true).create_new(true).mode(mode).open(&tmp)?;
        f.write_all(data)?;
        if exact {
            f.set_permissions(std::os::unix::fs::PermissionsExt::from_mode(mode))?;
        }
        std::fs::rename(&tmp, path)
    })();
    if res.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    res
}

/// Writes a file through a temporary file and a rename: a reader never sees half a file.
pub fn write_atomic(path: &Path, data: &[u8]) -> std::io::Result<()> {
    write_via_tmp(path, data, 0o666, false)
}

/// Like `write_atomic`, but the new file gets exactly `mode` (the umask does not apply): an edit keeps the mode of the old file.
fn write_atomic_mode(path: &Path, data: &[u8], mode: u32) -> std::io::Result<()> {
    write_via_tmp(path, data, mode, true)
}

/// Like `write_atomic`, but the file is readable by the owner only (mode 0600 from the first byte).
pub fn write_atomic_private(path: &Path, data: &[u8]) -> std::io::Result<()> {
    write_via_tmp(path, data, 0o600, false)
}

/// A file that the user can edit, or None when it is missing. Any other read error is an error: never write over such a file.
pub fn read_user_file(path: &Path) -> Result<Option<Vec<u8>>> {
    match std::fs::read(path) {
        Ok(b) => Ok(Some(b)),
        // A link to a missing file is not "missing": a write would replace the link.
        Err(e) if e.kind() == std::io::ErrorKind::NotFound && path.symlink_metadata().is_err() => Ok(None),
        Err(e) => Err(e).with_context(|| path.display().to_string()),
    }
}

/// A JSON object that the user can edit: missing is empty; a file that does not read or parse is an error (never write over it).
pub fn read_object(path: &Path) -> Result<Map<String, Value>> {
    let Some(b) = read_user_file(path)? else { return Ok(Map::new()) };
    match serde_json::from_slice(&b).with_context(|| path.display().to_string())? {
        Value::Object(o) => Ok(o),
        _ => bail!("{}: not a JSON object", path.display()),
    }
}

/// Writes a file that the user can edit: atomic, through a link to the file it names, with the mode of the old file (0600 for a new one).
pub fn write_user_file(path: &Path, data: &[u8]) -> Result<()> {
    use std::os::unix::fs::PermissionsExt;
    if path.symlink_metadata().is_err() {
        return Ok(write_atomic_private(path, data)?);
    }
    let file = std::fs::canonicalize(path).with_context(|| path.display().to_string())?;
    let mode = std::fs::metadata(&file)?.permissions().mode() & 0o7777;
    Ok(write_atomic_mode(&file, data, mode)?)
}

/// Lets `f` change a JSON object that the user can edit, and writes it when it changed.
pub fn edit_object(path: &Path, f: impl FnOnce(&mut Map<String, Value>)) -> Result<()> {
    let old = read_object(path)?;
    let mut o = old.clone();
    f(&mut o);
    if o != old {
        write_user_file(path, (serde_json::to_string_pretty(&o)? + "\n").as_bytes())?;
    }
    Ok(())
}

/// `s` as one shell word. A plain path stays as it is; anything else goes in single quotes.
pub fn sh_quote(s: &str) -> String {
    let plain = !s.is_empty() && s.chars().all(|c| c.is_ascii_alphanumeric() || "_@%+=:,./-".contains(c));
    if plain { s.to_string() } else { format!("'{}'", s.replace('\'', "'\\''")) }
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
    let file = conf.join("errors.log");
    trim_log(&file);
    if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(file) {
        let _ = writeln!(f, "{at} {line}");
    }
}

/// A log over 512 KB keeps its newer half, from a line start.
fn trim_log(file: &Path) {
    if std::fs::metadata(file).map_or(true, |m| m.len() <= 512 * 1024) {
        return;
    }
    let Ok(all) = std::fs::read(file) else { return };
    let tail = &all[all.len().saturating_sub(256 * 1024)..];
    let from = tail.iter().position(|b| *b == b'\n').map_or(0, |i| i + 1);
    let _ = write_atomic(file, &tail[from..]);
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

    use super::*;

    fn scratch(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("mttyd-util-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn write_atomic_concurrent_same_stem() {
        let dir = scratch("conc");
        let (a, b) = (dir.join("config.json"), dir.join("config.toml"));
        std::thread::scope(|s| {
            for i in 0..8 {
                let (a, b) = (a.clone(), b.clone());
                s.spawn(move || {
                    for j in 0..25 {
                        write_atomic(&a, format!("{i}-{j}").as_bytes()).unwrap();
                        write_atomic(&b, format!("{i}-{j}").as_bytes()).unwrap();
                    }
                });
            }
        });
        assert!(a.exists() && b.exists());
        assert!(safe_list(&dir).iter().all(|n| !n.contains(".tmp.")));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn sh_quote_words() {
        assert_eq!(sh_quote("/a b/c'd"), "'/a b/c'\\''d'");
        assert_eq!(sh_quote("/root/.config/mtty"), "/root/.config/mtty");
        assert_eq!(sh_quote(""), "''");
        assert_eq!(sh_quote("a;b"), "'a;b'");
    }

    #[test]
    fn write_atomic_private_is_0600() {
        use std::os::unix::fs::PermissionsExt;
        let dir = scratch("priv");
        let f = dir.join("sub").join("secret.json");
        write_atomic_private(&f, b"x").unwrap();
        assert_eq!(std::fs::metadata(&f).unwrap().permissions().mode() & 0o777, 0o600);
        assert_eq!(std::fs::read(&f).unwrap(), b"x");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn edit_object_never_writes_over_a_file_that_does_not_parse() {
        let dir = scratch("obj");
        let f = dir.join("a.json");
        let edit = || edit_object(&f, |o| drop(o.insert("k".into(), 1.into())));
        for bad in ["{\"a\": 1,}", "\u{feff}{\"a\": 1}", "", "[1]"] {
            std::fs::write(&f, bad).unwrap();
            assert!(edit().is_err(), "{bad:?}");
            assert_eq!(std::fs::read_to_string(&f).unwrap(), bad);
        }
        std::fs::remove_file(&f).unwrap();
        edit().unwrap();
        assert_eq!(read_json(&f), serde_json::json!({ "k": 1 }));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn edit_object_follows_a_link_and_keeps_the_mode() {
        use std::os::unix::fs::PermissionsExt;
        let dir = scratch("link");
        let (real, link) = (dir.join("real.json"), dir.join("link.json"));
        std::os::unix::fs::symlink(&real, &link).unwrap();
        assert!(edit_object(&link, |o| drop(o.insert("k".into(), 1.into()))).is_err(), "a link to nothing stays");
        std::fs::write(&real, "{\"a\":1}").unwrap();
        std::fs::set_permissions(&real, std::fs::Permissions::from_mode(0o640)).unwrap();
        edit_object(&link, |o| drop(o.insert("k".into(), 1.into()))).unwrap();
        assert!(link.symlink_metadata().unwrap().is_symlink());
        assert_eq!(read_json(&real), serde_json::json!({ "a": 1, "k": 1 }));
        assert_eq!(std::fs::metadata(&real).unwrap().permissions().mode() & 0o777, 0o640);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn errors_log_stays_bounded_and_starts_at_a_line() {
        let dir = scratch("log");
        std::fs::write(dir.join("errors.log"), "old line\n".repeat(70_000)).unwrap();
        log_error(&dir, "x", "new");
        let text = std::fs::read_to_string(dir.join("errors.log")).unwrap();
        assert!(text.len() <= 256 * 1024 + 100 && text.starts_with("old line\n") && text.ends_with("x: new\n"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn write_atomic_failure_leaves_no_temp() {
        let dir = scratch("fail");
        let target = dir.join("d");
        std::fs::create_dir(&target).unwrap();
        assert!(write_atomic(&target, b"x").is_err());
        assert!(safe_list(&dir).iter().all(|n| !n.contains(".tmp.")));
        let _ = std::fs::remove_dir_all(&dir);
    }
}

/// Lock a std `Mutex` and ignore poisoning: a panic in one holder must not
/// make every later `lock()` panic too.
pub trait LockExt<T> {
    fn lock_ok(&self) -> std::sync::MutexGuard<'_, T>;
}

impl<T> LockExt<T> for std::sync::Mutex<T> {
    fn lock_ok(&self) -> std::sync::MutexGuard<'_, T> {
        self.lock().unwrap_or_else(|e| e.into_inner())
    }
}
