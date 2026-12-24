//! mtty-browser: a web browser for agents. Headless Chromium through Playwright, in ~/.local/share/mtty/browser.
//!   mtty-browser install | status | text <url> | shot <url> <png> | mcp
//! Chromium, because agents expect it. It needs fastroot with the /proc/self/exe exec fix: Chromium starts its zygote with
//! it. Playwright knows no Ubuntu 26.04 or Debian 13 build: the Ubuntu 24.04 build runs on them. No Chromium sandbox: it
//! needs namespaces that Android does not give; the app is the sandbox.
//! Playwright is a Node library: the page commands and the MCP server run `node` (the install is Node too). Port of
//! mtty-browser.mjs.

use std::os::unix::process::CommandExt;
use std::path::PathBuf;
use std::process::Command;

/// Playwright 1.56: tested under fastroot.
const MCP_VERSION: &str = "0.0.40";
/// The libraries of Chromium (the list that Playwright asks for) and one font. Debian 13 and Ubuntu 26.04 use these names.
const CHROMIUM_LIBS: &[&str] = &["libasound2t64", "libatk-bridge2.0-0t64", "libatk1.0-0t64", "libatspi2.0-0t64", "libcairo2", "libcups2t64",
    "libdbus-1-3", "libdrm2", "libgbm1", "libglib2.0-0t64", "libnspr4", "libnss3", "libpango-1.0-0", "libx11-6", "libxcb1",
    "libxcomposite1", "libxdamage1", "libxext6", "libxfixes3", "libxkbcommon0", "libxrandr2", "fonts-dejavu-core"];

/// The page commands: [url] is argv[1]; text prints title and text, shot saves a full page screenshot to argv[2].
const PAGE_JS: &str = r#"
const { createRequire } = require('node:module');
const [dir, mode, url, file] = process.argv.slice(1);
const { chromium } = createRequire(dir + '/package.json')('playwright');
(async () => {
  const browser = await chromium.launch({ headless: true, channel: 'chromium-headless-shell', chromiumSandbox: false, args: ['--no-sandbox', '--disable-dev-shm-usage'] });
  try {
    const p = await browser.newPage();
    await p.goto(url, { timeout: 45000, waitUntil: 'load' });
    if (mode === 'text') {
      console.log(`Title: ${await p.title()}\nURL: ${p.url()}\n`);
      console.log(await p.evaluate(() => (document.body ? document.body.innerText : '')));
    } else {
      await p.screenshot({ path: file, fullPage: true });
      console.log(file);
    }
  } finally { await browser.close(); }
})();
"#;

fn die(text: &str, code: i32) -> i32 {
    eprintln!("{text}");
    code
}

fn has_browser(browsers: &std::path::Path) -> bool {
    crate::util::safe_list(browsers).iter().any(|n| n.starts_with("chromium_headless_shell") && browsers.join(n).join("INSTALLATION_COMPLETE").exists())
}

pub fn run(args: &[String]) -> i32 {
    let dir: PathBuf = crate::delegates::engine::home().join(".local/share/mtty/browser");
    let mcp_cli = dir.join("node_modules/@playwright/mcp/cli.js");
    let pw_cli = dir.join("node_modules/playwright/cli.js");
    let mcp_config = dir.join("mcp-config.json");
    // Playwright writes the marker when a download is complete: a failed one leaves the folder.
    let installed = || mcp_cli.exists() && has_browser(&dir.join("browsers"));
    let arch = if cfg!(target_arch = "aarch64") { "ubuntu24.04-arm64" } else { "ubuntu24.04-x64" };
    let env = [("PLAYWRIGHT_BROWSERS_PATH", dir.join("browsers").display().to_string()), ("PLAYWRIGHT_HOST_PLATFORM_OVERRIDE", arch.to_string())];
    let cmd = args.first().map(String::as_str).unwrap_or("");
    let rest = if args.is_empty() { &[][..] } else { &args[1..] };
    match cmd {
        "install" => {
            let _ = std::fs::create_dir_all(&dir);
            let step = |c: &str, a: &[&str]| -> bool { Command::new(c).args(a).current_dir(&dir).envs(env.clone()).status().is_ok_and(|s| s.success()) };
            // Old package lists point to removed files: update first. Fedora and Arch: not done yet; Playwright names what is missing.
            if Command::new("sh").args(["-c", "command -v apt-get"]).output().is_ok_and(|o| o.status.success()) {
                let apt = |a: &[&str]| Command::new("apt-get").args(a).envs(env.clone()).status().is_ok_and(|s| s.success());
                let mut install = vec!["install", "-y", "--no-install-recommends"];
                install.extend(CHROMIUM_LIBS);
                if !apt(&["update"]) || !apt(&install) {
                    eprintln!("apt-get failed: the browser can miss a library.");
                }
            }
            let fail = |c: &str, a: &[&str]| die(&format!("Failed: {c} {}", a.join(" ")), 1);
            if !dir.join("package.json").exists() && !step("npm", &["init", "-y", "--silent"]) {
                return fail("npm", &["init", "-y", "--silent"]);
            }
            let pkg = format!("@playwright/mcp@{MCP_VERSION}");
            if !step("npm", &["install", "--silent", &pkg]) {
                return fail("npm", &["install", "--silent", &pkg]);
            }
            let pw = pw_cli.display().to_string();
            if !step("node", &[&pw, "install", "chromium-headless-shell"]) {
                return fail("node", &[&pw, "install", "chromium-headless-shell"]);
            }
            println!("The browser is installed.");
            0
        }
        "status" => {
            println!("{}", if installed() { "installed" } else { "not installed" });
            0
        }
        "text" | "shot" => {
            let url = rest.first().map(String::as_str).unwrap_or("");
            if cmd == "shot" && rest.get(1).is_none_or(|f| f.is_empty()) {
                return die("usage: mtty-browser shot <url> <file.png>", 2);
            }
            if !installed() {
                return die("The browser is not installed. Run: mtty-browser install", 1);
            }
            let ok_url = ["http:", "https:", "file:", "data:"].iter().any(|p| url.starts_with(p)) || url.starts_with("http:") || url.starts_with("https:");
            if !ok_url {
                return die("Give a URL that starts with http://, https://, file: or data:", 1);
            }
            let file = rest.get(1).cloned().unwrap_or_default();
            let st = Command::new("node").args(["-e", PAGE_JS, &dir.display().to_string(), cmd, url, &file]).envs(env.clone()).status();
            st.ok().and_then(|s| s.code()).unwrap_or(1)
        }
        "mcp" => {
            if !installed() {
                return die("The browser is not installed. Run: mtty-browser install", 1);
            }
            let cfg = serde_json::json!({ "browser": { "browserName": "chromium", "isolated": true, "launchOptions": { "headless": true, "channel": "chromium-headless-shell", "chromiumSandbox": false, "args": ["--no-sandbox"] } } });
            let _ = std::fs::write(&mcp_config, cfg.to_string());
            // The server takes this process over (exec): the Playwright CLI reads its arguments from argv.
            let e = Command::new("node").arg(&mcp_cli).arg("--config").arg(&mcp_config).envs(env.clone()).exec();
            die(&format!("mtty-browser: {e}"), 1)
        }
        _ => die("usage: mtty-browser install | status | text <url> | shot <url> <file.png> | mcp", 2),
    }
}
