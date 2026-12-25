//! Read-only SQLite access to the databases of the agents (OpenCode, Hermes, Antigravity). One connection for each database
//! is kept open. Each open of a WAL database writes its -shm file, and the chats of OpenCode and Hermes are read several
//! times a second: an open and a close for each read wrote about 500 KB a minute. A new file (the agent made the database
//! again) opens a new connection.

use rusqlite::{Connection, OpenFlags};
use std::collections::HashMap;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use crate::util::LockExt;

type Slot = Arc<Mutex<Connection>>;
/// The inode stands beside the connection: a look at the map waits for no query.
static DBS: Mutex<Option<HashMap<PathBuf, (u64, Slot)>>> = Mutex::new(None);

/// Opens a database read only, without a kept connection.
pub fn open(path: &Path) -> rusqlite::Result<Connection> {
    let c = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX)?;
    let _ = c.busy_timeout(std::time::Duration::from_millis(2000));
    // A kept connection holds its page cache for good: 256 KB, not the default 2 MB, on a phone.
    let _ = c.execute_batch("PRAGMA cache_size = -256");
    Ok(c)
}

/// Runs `f` on the kept read-only connection of the database at `path`. None when the database is missing or `f` fails: a
/// reader of a store that is not there shows nothing. `f` must not call `with_db` for the same path.
pub fn with_db<T>(path: &Path, f: impl FnOnce(&Connection) -> rusqlite::Result<T>) -> Option<T> {
    let ino = std::fs::metadata(path).ok()?.ino();
    let slot = {
        let mut g = DBS.lock_ok();
        let map = g.get_or_insert_with(HashMap::new);
        match map.get(path) {
            Some((i, s)) if *i == ino => s.clone(),
            _ => {
                let s: Slot = Arc::new(Mutex::new(open(path).ok()?));
                map.insert(path.to_path_buf(), (ino, s.clone()));
                s
            }
        }
    };
    let g = slot.lock_ok();
    f(&g).ok()
}

/// Runs `f` on a connection of its own: a long search must not hold up the open chats.
pub fn with_own_db<T>(path: &Path, f: impl FnOnce(&Connection) -> rusqlite::Result<T>) -> Option<T> {
    path.exists().then(|| open(path).ok()).flatten().and_then(|c| f(&c).ok())
}

/// The OpenCode 2.x table of chats is `session_v2`, older versions `session`.
/// Cached per `(path, inode)` so callers polling every ~700 ms do not query `sqlite_master` repeatedly.
pub fn oc_session_table(db: &Connection) -> &'static str {
    static CACHE: Mutex<Option<HashMap<PathBuf, (u64, &'static str)>>> = Mutex::new(None);
    if let Some(p) = db.path().filter(|s| !s.is_empty()) {
        let path = PathBuf::from(p);
        if let Ok(meta) = std::fs::metadata(&path) {
            let ino = meta.ino();
            {
                let g = CACHE.lock_ok();
                if let Some(&(cached_ino, tbl)) = g.as_ref().and_then(|m| m.get(&path)) {
                    if cached_ino == ino {
                        return tbl;
                    }
                }
            }
            let tbl = if db.query_row("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'session_v2'", [], |_| Ok(())).is_ok() { "session_v2" } else { "session" };
            CACHE.lock_ok().get_or_insert_with(HashMap::new).insert(path, (ino, tbl));
            return tbl;
        }
    }
    if db.query_row("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'session_v2'", [], |_| Ok(())).is_ok() { "session_v2" } else { "session" }
}
