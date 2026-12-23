//! The file viewer and editor: `cat` and `save`. Port of readTextFile and saveTextFile of server.js.

use anyhow::{Result, anyhow, bail};
use serde_json::{Value, json};
use std::io::Read;
use std::os::unix::fs::MetadataExt;
use std::path::Path;

/// The file viewer shows up to this much text: it draws lines lazily.
pub const MAX_FILE: u64 = 1024 * 1024;

/// An I/O error in the words of Node, which the app shows as it is.
pub fn node_error(e: &std::io::Error, call: &str, p: &Path) -> String {
    let (code, text) = match e.raw_os_error() {
        Some(2) => ("ENOENT", "no such file or directory"),
        Some(13) => ("EACCES", "permission denied"),
        Some(20) => ("ENOTDIR", "not a directory"),
        Some(21) => ("EISDIR", "illegal operation on a directory"),
        _ => return e.to_string(),
    };
    format!("{code}: {text}, {call} '{}'", p.display())
}

/// A path of the app: absolute, or from HOME (with or without ~).
pub fn home_path(home: &Path, p: &str) -> String {
    let p = if p.is_empty() { "." } else { p };
    let p = if p == "~" { ".".to_string() } else if let Some(r) = p.strip_prefix("~/") { format!("./{r}") } else { p.to_string() };
    super::skills::normalize(&if p.starts_with('/') { p } else { format!("{}/{p}", home.display()) })
}

/// A path of a reply is absolute, from the home folder (~/...), or relative to the folder of the session.
pub fn file_path(p: &str, home: &Path, session_dir: Option<&str>) -> String {
    if p.starts_with('/') {
        return p.to_string();
    }
    if let Some(r) = p.strip_prefix("~/") {
        return format!("{}/{r}", home.display());
    }
    super::skills::normalize(&format!("{}/{p}", session_dir.map(str::to_string).unwrap_or_else(|| home.display().to_string())))
}

pub fn read_text_file(file: &str) -> Result<Value> {
    let path = Path::new(file);
    let st = std::fs::metadata(path).map_err(|e| anyhow!(node_error(&e, "stat", path)))?;
    // A pipe would block the open.
    if !st.is_file() {
        bail!("{file} is not a file");
    }
    // Read what the file holds now: one byte past the cap shows a cut, and a file that shrank since the stat leaves no zero padding.
    let mut buf = Vec::new();
    std::fs::File::open(path).map_err(|e| anyhow!(node_error(&e, "open", path)))?.take(MAX_FILE + 1).read_to_end(&mut buf).map_err(|e| anyhow!(node_error(&e, "read", path)))?;
    let cut = buf.len() as u64 > MAX_FILE;
    buf.truncate(MAX_FILE as usize);
    let size = if cut { st.len().max(MAX_FILE + 1) } else { buf.len() as u64 };
    let mtime = (st.mtime() as f64 * 1000.0 + st.mtime_nsec() as f64 / 1e6).round() as i64;
    if buf.contains(&0) {
        return Ok(json!({ "path": file, "size": size, "mtime": mtime, "binary": true, "text": "" }));
    }
    // utf8 false: the bytes are not valid UTF-8 (or the cut split a character); the editor refuses such a file, its save would damage it.
    let text = String::from_utf8_lossy(&buf).into_owned();
    Ok(json!({ "path": file, "size": size, "mtime": mtime, "binary": false, "truncated": cut, "utf8": text.as_bytes() == &buf[..], "text": text }))
}

/// The save error that a save with `force` passes.
pub const CONFLICT: &str = "The file changed after you opened it.";

/// Saves the text of the file editor. `mtime` is the time of the file as the editor loaded it: a file that changed since (an
/// agent wrote it) is refused, so the save does not throw away the other change. The write goes to a temp file first.
pub fn save_text_file(home: &Path, path: &str, text: &Value, mtime: Option<i64>) -> Result<Value> {
    // A link: write the file that it names, and keep the link.
    let full = home_path(home, path);
    let file = std::fs::canonicalize(&full).map_err(|e| anyhow!(node_error(&e, "realpath", Path::new(&full))))?;
    let st = std::fs::metadata(&file)?;
    if !st.is_file() {
        bail!("{} is not a file", file.display());
    }
    let ms = |m: &std::fs::Metadata| (m.mtime() as f64 * 1000.0 + m.mtime_nsec() as f64 / 1e6).round() as i64;
    if mtime.is_some_and(|m| m != 0 && ms(&st) != m) {
        bail!(CONFLICT);
    }
    let Some(text) = text.as_str().filter(|t| t.len() as u64 <= MAX_FILE) else { bail!("The text is too long to save here.") };
    crate::util::write_atomic_mode(&file, text.as_bytes(), st.mode() & 0o7777)?;
    Ok(json!({ "path": file.display().to_string(), "mtime": ms(&std::fs::metadata(&file)?) }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::common::temp_dir;

    #[test]
    fn small_file_is_text_and_a_big_one_is_cut() {
        let d = temp_dir("files-cut");
        let small = d.join("s.txt");
        std::fs::write(&small, "hello").unwrap();
        let r = read_text_file(&small.display().to_string()).unwrap();
        assert_eq!((r["binary"].as_bool(), r["truncated"].as_bool(), r["size"].as_u64()), (Some(false), Some(false), Some(5)));
        let big = d.join("b.txt");
        std::fs::write(&big, vec![b'a'; MAX_FILE as usize + 10]).unwrap();
        let r = read_text_file(&big.display().to_string()).unwrap();
        assert_eq!((r["truncated"].as_bool(), r["text"].as_str().map(str::len)), (Some(true), Some(MAX_FILE as usize)));
        assert_eq!(r["size"].as_u64(), Some(MAX_FILE + 10));
    }

    #[test]
    fn read_and_save_refuse_a_changed_file() {
        let d = temp_dir("files");
        let f = d.join("a.txt");
        std::fs::write(&f, "hi").unwrap();
        let r = read_text_file(&f.display().to_string()).unwrap();
        assert_eq!(r["text"], "hi");
        let m = r["mtime"].as_i64();
        assert!(save_text_file(&d, &f.display().to_string(), &json!("new"), m).is_ok());
        assert!(save_text_file(&d, &f.display().to_string(), &json!("x"), Some(5)).is_err());
        assert!(read_text_file(&d.display().to_string()).is_err());
    }
}
