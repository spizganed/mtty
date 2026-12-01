// The icon of a project: a picture file that the project has already. The app shows it next to the project name (Chats,
// New Chat). Raster files only (PNG, JPEG, WebP): the app decodes them with Android. The first match wins.
import { existsSync } from 'node:fs';
import { join } from 'node:path';

/** The places to look, in order: the icon that an agent made for mtty, then the usual places of web, app and IDE projects. */
export const ICON_FILES = [
  '.mtty/icon.png',
  '.idea/icon.png', // JetBrains IDEs show this file as the project icon
  'icon.png', 'logo.png', 'icon.webp', 'logo.webp',
  'assets/icon.png', 'assets/logo.png', 'art/icon.png', 'docs/img/icon.png', 'docs/icon.png',
  'public/apple-touch-icon.png', 'public/favicon.png', 'public/logo.png', 'public/icon.png', 'static/favicon.png', 'static/logo.png',
  'src-tauri/icons/128x128.png', 'src-tauri/icons/icon.png',
  'app/src/main/res/mipmap-xxxhdpi/ic_launcher.png', 'app/src/main/res/mipmap-xxhdpi/ic_launcher.png',
  'app/src/main/ic_launcher-playstore.png', 'favicon.png',
];

/** Pure (with [exists]): the full path of the first icon file of [dir], or null. */
export function projectIcon(dir, exists = existsSync) {
  for (const f of ICON_FILES) if (exists(join(dir, f))) return join(dir, f);
  return null;
}
