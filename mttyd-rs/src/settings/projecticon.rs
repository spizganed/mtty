//! The icon of a project: a picture file that the project has already. The app shows it before the project name (drawer,
//! Chats, New Chat, pickers). Raster files only (PNG, JPEG, WebP): the app decodes them with Android.
//! Two steps. First the fixed list [`ICON_FILES`]: the first file that exists wins. Then a bounded search of the folder tree
//! ([`search_icon`]): the best file by name kind, by density folder, by depth and by size. The result of the search is cached.

use std::collections::{HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

/// The places to look, in order: the icon that an agent made for mtty, then the usual places of web, app and IDE projects.
pub const ICON_FILES: &[&str] = &[
    ".mtty/icon.png",
    ".idea/icon.png", // JetBrains IDEs show this file as the project icon
    "icon.png", "logo.png", "icon.webp", "logo.webp",
    "assets/icon.png", "assets/logo.png", "art/icon.png", "docs/img/icon.png", "docs/icon.png",
    "public/apple-touch-icon.png", "public/favicon.png", "public/logo.png", "public/icon.png", "static/favicon.png", "static/logo.png",
    "src-tauri/icons/128x128.png", "src-tauri/icons/icon.png",
    "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png", "app/src/main/res/mipmap-xxhdpi/ic_launcher.png",
    "app/src/main/ic_launcher-playstore.png", "favicon.png",
];

/// The folder levels the search goes down, and the most entries it reads in one project.
const MAX_DEPTH: usize = 6;
const MAX_ENTRIES: usize = 4000;
/// A bigger file is not an icon (a photo, a banner). It would also cost the app time to decode.
const MAX_BYTES: u64 = 4 * 1024 * 1024;
/// How long the result of a search stays. The fixed list is never cached: a new `.mtty/icon.png` shows at once.
const CACHE_TTL: Duration = Duration::from_secs(60);

/// The folders the search does not enter (build output, dependencies, copies, caches). Hidden folders are skipped too,
/// except `.mtty` and `.idea`.
const SKIP_DIRS: &[&str] = &["node_modules", "build", "target", "dist", "out", "local", "refs", "vendor", "third_party", "third-party", "__pycache__"];
const RASTER: &[&str] = &["png", "jpg", "jpeg", "webp"];

/// The names the search accepts, for the agent notes (the same rule, in words).
pub const SEARCH_RULE: &str = "a PNG, JPEG or WebP file named icon, logo, favicon, apple-touch-icon, app-icon, ic_launcher, <project>-icon or <project>-logo, in the first 6 folder levels (not in build, node_modules, target, dist, out, vendor or a hidden folder)";

/// The full path of the first icon file of `dir` for which `exists` says yes, or None.
pub fn project_icon_with(dir: &Path, exists: impl Fn(&Path) -> bool) -> Option<String> {
    ICON_FILES.iter().map(|f| dir.join(f)).find(|p| exists(p)).map(|p| p.display().to_string())
}

/// The kind of a file name: lower is better. None: not an icon name. `project` is the lower case name of the project folder.
fn name_kind(stem: &str, project: &str) -> Option<u8> {
    let s = stem.to_lowercase();
    // "icon-512" and "logo_256" are sizes of the same name.
    let s = s.trim_end_matches(|c: char| c.is_ascii_digit()).trim_end_matches(['-', '_']);
    let proj = |suffix: &str| !project.is_empty() && s == format!("{project}-{suffix}");
    match s {
        "icon" | "app-icon" | "app_icon" | "appicon" => Some(0),
        _ if proj("icon") => Some(0),
        "ic_launcher" => Some(1),
        "apple-touch-icon" => Some(2),
        "logo" => Some(3),
        _ if proj("logo") => Some(3),
        "favicon" => Some(4),
        "ic_launcher_round" => Some(5),
        _ => None,
    }
}

/// 0 for the biggest Android density folder, then smaller ones. 9 outside a density folder.
fn density_rank(dir_name: &str) -> u8 {
    match dir_name {
        "mipmap-xxxhdpi" | "drawable-xxxhdpi" => 0,
        "mipmap-xxhdpi" | "drawable-xxhdpi" => 1,
        "mipmap-xhdpi" | "drawable-xhdpi" => 2,
        "mipmap-hdpi" | "drawable-hdpi" => 3,
        "mipmap-mdpi" | "drawable-mdpi" => 4,
        _ => 9,
    }
}

/// The best icon file in the tree of `dir`, or None. Breadth first, so shallow files come first and a huge tree costs at most
/// [`MAX_ENTRIES`] reads. Ranked by name kind, density folder, depth, then the bigger file.
pub fn search_icon(dir: &Path) -> Option<String> {
    let project = dir.file_name().map(|n| n.to_string_lossy().to_lowercase()).unwrap_or_default();
    let mut queue: VecDeque<(PathBuf, usize)> = VecDeque::from([(dir.to_path_buf(), 0)]);
    let mut seen = 0;
    // (kind, density, depth, bigger first) of the best file so far.
    let mut best: Option<((u8, u8, usize, std::cmp::Reverse<u64>), PathBuf)> = None;
    'walk: while let Some((d, depth)) = queue.pop_front() {
        let Ok(rd) = std::fs::read_dir(&d) else { continue };
        let folder = d.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
        for e in rd.flatten() {
            seen += 1;
            if seen > MAX_ENTRIES {
                break 'walk;
            }
            let name = e.file_name().to_string_lossy().to_string();
            let Ok(t) = e.file_type() else { continue };
            if t.is_dir() {
                let hidden = name.starts_with('.') && name != ".mtty" && name != ".idea";
                if depth + 1 < MAX_DEPTH && !hidden && !SKIP_DIRS.contains(&name.as_str()) {
                    queue.push_back((e.path(), depth + 1));
                }
                continue;
            }
            let path = e.path();
            let Some((stem, ext)) = name.rsplit_once('.') else { continue };
            if !RASTER.contains(&ext.to_lowercase().as_str()) {
                continue;
            }
            let Some(kind) = name_kind(stem, &project) else { continue };
            // A symlink counts when it points to a file.
            let Ok(meta) = std::fs::metadata(&path) else { continue };
            if !meta.is_file() || meta.len() == 0 || meta.len() > MAX_BYTES {
                continue;
            }
            let key = (kind, density_rank(&folder), depth, std::cmp::Reverse(meta.len()));
            if best.as_ref().map_or(true, |(k, _)| key < *k) {
                best = Some((key, path));
            }
        }
    }
    best.map(|(_, p)| p.display().to_string())
}

type SearchCache = Mutex<HashMap<PathBuf, (Instant, Option<String>)>>;

fn cache() -> &'static SearchCache {
    static C: OnceLock<SearchCache> = OnceLock::new();
    C.get_or_init(|| Mutex::new(HashMap::new()))
}

/// The icon of the project folder `dir`: the fixed list, then the cached search.
pub fn project_icon(dir: &Path) -> Option<String> {
    if let Some(i) = project_icon_with(dir, |p| p.exists()) {
        return Some(i);
    }
    if let Some((at, hit)) = cache().lock().ok()?.get(dir) {
        // A deleted file ends the entry at once, so the app does not ask for a file that is gone.
        if at.elapsed() < CACHE_TTL && hit.as_ref().map_or(true, |p| Path::new(p).exists()) {
            return hit.clone();
        }
    }
    let found = search_icon(dir);
    cache().lock().ok()?.insert(dir.to_path_buf(), (Instant::now(), found.clone()));
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    #[test]
    fn the_icon_made_for_mtty_wins_then_the_usual_places_and_none_gives_none() {
        let files: HashSet<&str> = ["/p/logo.png", "/p/.mtty/icon.png", "/q/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png"].into();
        let exists = |p: &Path| files.contains(p.to_str().unwrap());
        assert_eq!(project_icon_with(Path::new("/p"), exists).as_deref(), Some("/p/.mtty/icon.png"));
        assert_eq!(project_icon_with(Path::new("/q"), exists).as_deref(), Some("/q/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png"));
        assert_eq!(project_icon_with(Path::new("/r"), exists), None);
    }

    fn tmp(name: &str) -> PathBuf {
        // The folder has the project name: the search reads it.
        let d = std::env::temp_dir().join(format!("mtty-icon-{}", std::process::id())).join(name);
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn put(root: &Path, rel: &str, bytes: usize) {
        let p = root.join(rel);
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        std::fs::write(p, vec![1u8; bytes]).unwrap();
    }

    #[test]
    fn the_search_finds_icons_in_nested_folders() {
        let d = tmp("quickbuds");
        put(&d, "docs/site/icon.png", 100);
        put(&d, "desktop-tauri/icons/icon.png", 900);
        // Same kind, same depth: the bigger file wins.
        assert_eq!(project_icon(&d), Some(d.join("desktop-tauri/icons/icon.png").display().to_string()));
        let e = tmp("doosha");
        put(&e, "design/doosha-icon.png", 50);
        put(&e, "site/assets/doosha-icon.png", 50);
        assert_eq!(project_icon(&e), Some(e.join("design/doosha-icon.png").display().to_string()), "the shallower path wins");
        let _ = std::fs::remove_dir_all(&d);
        let _ = std::fs::remove_dir_all(&e);
    }

    #[test]
    fn the_fixed_list_wins_over_the_search() {
        let d = tmp("fixed");
        put(&d, "a/b/icon.png", 10);
        put(&d, "logo.png", 10);
        assert_eq!(project_icon(&d), Some(d.join("logo.png").display().to_string()));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn the_android_launcher_prefers_the_biggest_density_and_skips_xml() {
        let d = tmp("android");
        put(&d, "app/src/main/res/mipmap-mdpi/ic_launcher.png", 10);
        put(&d, "app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp", 10);
        put(&d, "app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml", 10);
        put(&d, "app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png", 99);
        assert_eq!(search_icon(&d), Some(d.join("app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp").display().to_string()));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn the_search_skips_build_folders_hidden_folders_deep_files_and_other_names() {
        let d = tmp("skips");
        put(&d, "node_modules/x/icon.png", 10);
        put(&d, "build/icon.png", 10);
        put(&d, ".cache/icon.png", 10);
        put(&d, "a/b/c/d/e/f/g/icon.png", 10);
        put(&d, "docs/screenshot.png", 10);
        put(&d, "docs/icon.svg", 10);
        put(&d, "docs/empty/icon.png", 0);
        assert_eq!(search_icon(&d), None);
        put(&d, ".idea/logo.png", 10);
        assert!(search_icon(&d).unwrap().ends_with(".idea/logo.png"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn the_name_kind_is_case_insensitive_and_takes_sizes_and_the_project_name() {
        assert_eq!(name_kind("Icon", "x"), Some(0));
        assert_eq!(name_kind("icon-512", "x"), Some(0));
        assert_eq!(name_kind("Doosha-Logo", "doosha"), Some(3));
        assert_eq!(name_kind("doosha-icon", "doosha"), Some(0));
        assert_eq!(name_kind("other-icon", "doosha"), None);
        assert_eq!(name_kind("apple-touch-icon", ""), Some(2));
        assert_eq!(name_kind("photo", "x"), None);
    }

    #[test]
    fn the_search_result_is_cached_and_a_deleted_file_ends_it() {
        let d = tmp("cache");
        put(&d, "x/icon.png", 10);
        let hit = project_icon(&d).unwrap();
        // A second file does not change the cached answer inside the time to live.
        put(&d, "icon-new/app-icon.png", 10);
        assert_eq!(project_icon(&d), Some(hit.clone()));
        std::fs::remove_file(&hit).unwrap();
        assert!(project_icon(&d).unwrap().ends_with("icon-new/app-icon.png"));
        let _ = std::fs::remove_dir_all(&d);
    }
}
