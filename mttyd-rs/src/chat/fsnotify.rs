//! Lightweight Linux `inotify` watcher using `libc::inotify_init1` + `tokio::io::unix::AsyncFd`.
//! Wakes active chat readers and watchers immediately on file changes, with a caller-chosen timeout heartbeat
//! so an unwatched or late-created directory can never miss an event.

use std::collections::HashSet;
use std::ffi::CString;
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::time::Duration;
use tokio::io::unix::AsyncFd;

const MASK: u32 = libc::IN_MODIFY | libc::IN_CLOSE_WRITE | libc::IN_MOVED_TO | libc::IN_CREATE | libc::IN_ATTRIB;

pub struct Watcher {
    fd: Option<AsyncFd<OwnedFd>>,
    dirs: HashSet<PathBuf>,
}

impl Watcher {
    pub fn new() -> Self {
        let raw = unsafe { libc::inotify_init1(libc::IN_NONBLOCK | libc::IN_CLOEXEC) };
        let fd = if raw >= 0 {
            let owned = unsafe { OwnedFd::from_raw_fd(raw) };
            // SAFETY: `owned` is a freshly created non-blocking inotify fd owned exclusively by AsyncFd.
            unsafe { AsyncFd::register(owned) }.ok()
        } else {
            None
        };
        Self { fd, dirs: HashSet::new() }
    }

    /// Watches `dir` if not already watched. Silently ignores missing or unwatched directories
    /// (the caller's fallback heartbeat covers them until they exist).
    pub fn watch(&mut self, dir: &Path) {
        let Some(fd) = self.fd.as_ref() else { return };
        if self.dirs.contains(dir) {
            return;
        }
        let Ok(cpath) = CString::new(dir.as_os_str().as_bytes()) else { return };
        let wd = unsafe { libc::inotify_add_watch(fd.as_raw_fd(), cpath.as_ptr(), MASK) };
        if wd >= 0 {
            self.dirs.insert(dir.to_path_buf());
        }
    }

    /// Waits up to `timeout` for any watched directory event. Returns `true` if woken by an event,
    /// `false` on timeout (or if inotify is unavailable).
    pub async fn wait(&self, timeout: Duration) -> bool {
        let Some(fd) = self.fd.as_ref() else {
            tokio::time::sleep(timeout).await;
            return false;
        };
        let fut = async {
            loop {
                let Ok(mut guard) = fd.readable().await else {
                    tokio::time::sleep(timeout).await;
                    return false;
                };
                let mut buf = [0u8; 4096];
                let mut got = false;
                loop {
                    let n = unsafe { libc::read(fd.as_raw_fd(), buf.as_mut_ptr().cast(), buf.len()) };
                    if n > 0 {
                        got = true;
                        continue;
                    }
                    break;
                }
                guard.clear_ready();
                if got {
                    return true;
                }
            }
        };
        tokio::time::timeout(timeout, fut).await.unwrap_or(false)
    }
}
