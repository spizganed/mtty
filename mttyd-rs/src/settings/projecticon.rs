//! The icon of a project: a picture file that the project has already. The app shows it next to the project name (Chats,
//! New Chat). Raster files only (PNG, JPEG, WebP): the app decodes them with Android. The first match wins.
//! Port of projecticon.js.

use std::path::Path;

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

/// The full path of the first icon file of `dir` for which `exists` says yes, or None.
pub fn project_icon_with(dir: &Path, exists: impl Fn(&Path) -> bool) -> Option<String> {
    ICON_FILES.iter().map(|f| dir.join(f)).find(|p| exists(p)).map(|p| p.display().to_string())
}

pub fn project_icon(dir: &Path) -> Option<String> {
    project_icon_with(dir, |p| p.exists())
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
}
