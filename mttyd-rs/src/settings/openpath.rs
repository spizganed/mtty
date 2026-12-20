//! The file that an agent named in a reply. Agents write a path relative to the folder of the chat, a path in the phone
//! storage ("Download/x.apk"), or only a file name ("INSTALL-LINUX.md" for docs/INSTALL-LINUX.md). Port of openpath.js.
//! Pure apart from the `Fs` it gets.

use std::collections::HashSet;
use std::path::{Path, PathBuf};

/// The top folders of the phone storage: a relative path that starts with one of them is in /sdcard.
const PHONE_TOPS: &[&str] = &["Download", "Documents", "DCIM", "Pictures", "Movies", "Music", "Android"];
const SKIP: &[&str] = &["node_modules", ".git", "build", ".gradle", "dist", "target", ".cache"];
const MAX_DEPTH: usize = 4;
const MAX_ENTRIES: usize = 20_000;

/// The file system that the search reads: exists(path), list(dir) (names of a folder, empty on an error) and is_dir(path).
pub trait Fs {
    fn exists(&self, p: &str) -> bool;
    fn list(&self, d: &str) -> Vec<String>;
    fn is_dir(&self, p: &str) -> bool;
}

pub struct RealFs;
impl Fs for RealFs {
    fn exists(&self, p: &str) -> bool {
        Path::new(p).exists()
    }
    fn list(&self, d: &str) -> Vec<String> {
        crate::util::safe_list(Path::new(d))
    }
    fn is_dir(&self, p: &str) -> bool {
        std::fs::metadata(p).map(|m| m.is_dir()).unwrap_or(false)
    }
}

fn join(a: &str, b: &str) -> String {
    super::skills::normalize(&format!("{}/{}", if a.is_empty() { "/" } else { a }, b))
}

fn resolve(base: &str, p: &str) -> String {
    if p.starts_with('/') { super::skills::normalize(p) } else { join(base, p) }
}

fn dirname(p: &str) -> String {
    match p.rfind('/') {
        Some(0) => "/".into(),
        Some(i) => p[..i].to_string(),
        None => ".".into(),
    }
}

/// The full path of `raw` (a ":line" end already cut), or None. `base` is the folder of the chat. Order: the path as written;
/// a phone storage path in `sdcard`; the folders above `base`; the nearest match of the name or path end under `base`, then
/// under `home` and `sdcard`.
pub fn resolve_named(raw: &str, base: &str, home: &str, fs: &dyn Fs, sdcard: &str) -> Option<String> {
    let found = resolve_exact(raw, base, home, fs, sdcard);
    // A word tapped in a sentence: "usage." is "usage"; a bare name can also be a project folder.
    let bare = raw.trim_end_matches(['.', ',', ';', ':', '!', '?', ')', '"', '\'']);
    if found.is_some() || bare.is_empty() {
        return found;
    }
    if bare != raw {
        if let Some(p) = resolve_exact(bare, base, home, fs, sdcard) {
            return Some(p);
        }
    }
    project_folder(bare, home, fs)
}

/// A folder of ~/projects (or ~/projects/<group>) named `name`, any case.
fn project_folder(name: &str, home: &str, fs: &dyn Fs) -> Option<String> {
    if name.contains('/') {
        return None;
    }
    let root = join(home, "projects");
    let hit = |d: &str| fs.list(d).into_iter().find(|n| n.eq_ignore_ascii_case(name)).map(|n| join(d, &n)).filter(|p| fs.is_dir(p));
    hit(&root).or_else(|| fs.list(&root).into_iter().map(|g| join(&root, &g)).filter(|g| fs.is_dir(g)).find_map(|g| hit(&g)))
}

fn resolve_exact(raw: &str, base: &str, home: &str, fs: &dyn Fs, sdcard: &str) -> Option<String> {
    let first = if let Some(r) = raw.strip_prefix("~/") { join(home, r) } else if raw == "~" { home.to_string() } else { resolve(base, raw) };
    if fs.exists(&first) {
        return Some(first);
    }
    if PHONE_TOPS.iter().any(|t| raw.strip_prefix(t).is_some_and(|r| r.starts_with('/'))) && fs.exists(&join(sdcard, raw)) {
        return Some(join(sdcard, raw));
    }
    if raw.trim().is_empty() || raw.starts_with('/') || raw.starts_with('~') {
        return None;
    }
    // A relative path of an agent that worked in another folder: the folders above the chat folder, then the home folder.
    let mut dir = dirname(base);
    while dir != dirname(&dir) {
        if fs.exists(&join(&dir, raw)) {
            return Some(join(&dir, raw));
        }
        dir = dirname(&dir);
    }
    // A name or the end of a path: the match nearest to the chat folder wins, then one anywhere under the home folder and the phone storage.
    let tail = format!("/{}", raw.strip_prefix("./").or_else(|| raw.strip_prefix('/')).unwrap_or(raw));
    let last = raw.trim_end_matches('/').rsplit('/').next().unwrap_or(raw).to_string();
    let mut seen: HashSet<String> = HashSet::new();
    for root in [base, home, sdcard] {
        let mut n = 0;
        let mut level = vec![root.to_string()];
        let mut depth = 0;
        while depth <= MAX_DEPTH && !level.is_empty() {
            let mut next = Vec::new();
            'dirs: for d in &level {
                for name in fs.list(d) {
                    n += 1;
                    if n > MAX_ENTRIES {
                        let _ = &level;
                        break 'dirs;
                    }
                    let path = join(d, &name);
                    if !seen.insert(path.clone()) {
                        continue;
                    }
                    if name == last && (path.ends_with(&tail) || !raw.contains('/')) {
                        return Some(path);
                    }
                    if !SKIP.contains(&name.as_str()) && !name.starts_with('.') && fs.is_dir(&path) {
                        next.push(path);
                    }
                }
            }
            next.sort();
            level = next;
            depth += 1;
        }
    }
    None
}

#[allow(dead_code)]
pub fn path_buf(s: &str) -> PathBuf {
    PathBuf::from(s)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    enum Node {
        Dir(Vec<&'static str>),
        File,
    }
    struct Tree(HashMap<&'static str, Node>);
    impl Fs for Tree {
        fn exists(&self, p: &str) -> bool {
            self.0.contains_key(p)
        }
        fn list(&self, d: &str) -> Vec<String> {
            match self.0.get(d) {
                Some(Node::Dir(l)) => l.iter().map(|s| s.to_string()).collect(),
                _ => vec![],
            }
        }
        fn is_dir(&self, p: &str) -> bool {
            matches!(self.0.get(p), Some(Node::Dir(_)))
        }
    }
    fn tree(items: Vec<(&'static str, Node)>) -> Tree {
        Tree(items.into_iter().collect())
    }
    fn find(raw: &str, base: &str, fs: &Tree) -> Option<String> {
        resolve_named(raw, base, "/root", fs, "/sdcard")
    }

    #[test]
    fn a_path_as_written_from_the_folder_of_the_chat_or_home() {
        let fs = tree(vec![("/p/app", Node::Dir(vec!["a.kt"])), ("/p/app/a.kt", Node::File), ("/root/x", Node::File)]);
        assert_eq!(find("app/a.kt", "/p", &fs).as_deref(), Some("/p/app/a.kt"));
        assert_eq!(find("~/x", "/p", &fs).as_deref(), Some("/root/x"));
    }

    #[test]
    fn trailing_punctuation_is_cut_and_a_project_name_finds_its_folder() {
        let fs = tree(vec![
            ("/root", Node::Dir(vec!["projects"])), ("/root/projects", Node::Dir(vec!["Revry", "mtty"])), ("/root/projects/Revry", Node::Dir(vec![])),
            ("/root/projects/mtty", Node::Dir(vec!["mtty", "x.md"])), ("/root/projects/mtty/mtty", Node::Dir(vec![])), ("/root/projects/mtty/x.md", Node::File),
            ("/p", Node::Dir(vec!["usage"])), ("/p/usage", Node::File),
        ]);
        assert_eq!(find("usage.", "/p", &fs).as_deref(), Some("/p/usage"));
        assert_eq!(find("revry,", "/p", &fs).as_deref(), Some("/root/projects/Revry"));
        assert_eq!(find("MTTY:", "/p", &fs).as_deref(), Some("/root/projects/mtty"));
        assert_eq!(find("x.md.", "/p", &fs).as_deref(), Some("/root/projects/mtty/x.md"));
        assert_eq!(find("nothing.", "/p", &fs), None);
    }

    #[test]
    fn a_phone_storage_path_goes_to_sdcard() {
        let fs = tree(vec![("/sdcard/Download/meowTTY/m.apk", Node::File)]);
        assert_eq!(find("Download/meowTTY/m.apk", "/p", &fs).as_deref(), Some("/sdcard/Download/meowTTY/m.apk"));
    }

    #[test]
    fn a_bare_name_is_found_under_the_folder_nearest_first_never_in_node_modules() {
        let fs = tree(vec![
            ("/p", Node::Dir(vec!["docs", "node_modules", "z"])), ("/p/docs", Node::Dir(vec!["INSTALL-LINUX.md"])), ("/p/docs/INSTALL-LINUX.md", Node::File),
            ("/p/node_modules", Node::Dir(vec!["README.md"])), ("/p/z", Node::Dir(vec!["deep"])), ("/p/z/deep", Node::Dir(vec!["README.md"])), ("/p/z/deep/README.md", Node::File),
            ("/p/node_modules/README.md", Node::File),
        ]);
        assert_eq!(find("INSTALL-LINUX.md", "/p", &fs).as_deref(), Some("/p/docs/INSTALL-LINUX.md"));
        assert_eq!(find("README.md", "/p", &fs).as_deref(), Some("/p/z/deep/README.md"));
        assert_eq!(find("nope.md", "/p", &fs), None);
        assert_eq!(find("a/nope.md", "/p", &fs), None);
    }

    #[test]
    fn a_file_that_exists_is_found_from_any_folder() {
        let fs = tree(vec![
            ("/root", Node::Dir(vec!["projects"])), ("/root/projects", Node::Dir(vec!["a", "b"])), ("/root/projects/a", Node::Dir(vec!["docs"])),
            ("/root/projects/a/docs", Node::Dir(vec!["x.md"])), ("/root/projects/a/docs/x.md", Node::File), ("/root/projects/b", Node::Dir(vec![])),
            ("/sdcard", Node::Dir(vec!["notes"])), ("/sdcard/notes", Node::Dir(vec!["t.txt"])), ("/sdcard/notes/t.txt", Node::File),
        ]);
        let b = "/root/projects/b";
        assert_eq!(find("x.md", b, &fs).as_deref(), Some("/root/projects/a/docs/x.md"));
        assert_eq!(find("docs/x.md", b, &fs).as_deref(), Some("/root/projects/a/docs/x.md"));
        assert_eq!(find("t.txt", b, &fs).as_deref(), Some("/sdcard/notes/t.txt"));
        assert_eq!(find("a/docs/x.md", b, &fs).as_deref(), Some("/root/projects/a/docs/x.md"));
    }
}
