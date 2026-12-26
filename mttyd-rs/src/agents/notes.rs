//! The notes that mtty gives each agent: where it runs and how the user sees it (port of notes.js). The facts come in, the
//! text goes out. The text comes from the facts, with a block for a module only when it is installed.

use std::collections::HashSet;
use std::path::Path;

/// The programs the notes name when they are on PATH.
pub const TOOLS: [&str; 14] = ["git", "gh", "curl", "node", "npm", "tmux", "python3", "rg", "jq", "adb", "gcc", "make", "java", "tailscale"];
/// `pp` is a tool too; it is last in the Node list.
const TOOL_PP: &str = "pp";

/// The facts of the system. distro: "Ubuntu 26.04 LTS". tools: names from TOOLS (and pp). android_builds: the SDK is set up.
/// icon_offer: agents may offer to make an icon for a project that has none. reactions: quick reactions are on.
#[derive(Default, Clone)]
pub struct Facts {
    pub distro: String,
    pub tools: HashSet<String>,
    pub android_builds: bool,
    pub icon_offer: bool,
    pub reactions: bool,
}

/// The web tools of each agent, by its own names.
fn web(kind: &str) -> &'static str {
    match kind {
        "claude" => "Use the WebSearch and WebFetch tools or curl to reach the internet.",
        "pi" => "Use the web_search and web_fetch tools or curl to reach the internet.",
        _ => "Use your web tools or curl to reach the internet.",
    }
}

/// kind: "claude", "pi", "codex", "opencode", "hermes", "antigravity". headless: the session has a chat view and no terminal
/// (Claude Code only: its notes are written for each session; the other agents read one file for all sessions).
pub fn env_notes(facts: &Facts, kind: &str, headless: Option<bool>) -> String {
    let has = |t: &str| facts.tools.contains(t);
    let all_tools = TOOLS.iter().chain([TOOL_PP].iter());
    let installed: Vec<String> = all_tools.filter(|t| has(t) && **t != "pp" && **t != "tailscale").map(|t| if *t == "rg" { "ripgrep (rg)".to_string() } else { t.to_string() }).collect();
    let missing: Vec<&str> = ["gcc", "make"].into_iter().filter(|t| !has(t)).collect();
    let view = match headless {
        Some(true) => "in a chat view (this session has no terminal)",
        Some(false) => "in a chat view; they can also open your terminal",
        None => "in a chat view or in your terminal",
    };
    let mut lines: Vec<String> = Vec::new();
    let mut add = |s: &str| lines.push(s.to_string());
    add(&format!("You run inside mtty, an Android app. The user is on their phone and reads your replies {view}."));
    add("These notes are a short index. mtty has more (the desktop, sync, scheduled chats, backup, the phone API and others): run \"mtty-help\" for the list of guides and \"mtty-help <topic>\" for one, before you guess how mtty works or say that it cannot do something.");
    add("");
    add("Where you run");
    add(&format!("- The phone of the user (Android, ARM64), in the {} userland under fastroot, inside the mtty app. Not a PC, a server or a cloud sandbox.", if facts.distro.is_empty() { "Linux" } else { &facts.distro }));
    add("- You look like root, but you have no real root access. There is no systemd, no Docker and no kernel module. Programs built only for x86 do not run.");
    add("- Your commands run in bash. The user's own terminal windows run fish.");
    add(&format!(
        "- Installed: {}.{} Check with \"command -v\". \"apt install\" (or the package manager of the system) adds what you need.",
        if installed.is_empty() { "few tools".to_string() } else { installed.join(", ") },
        if missing.is_empty() { String::new() } else { format!(" Not installed: {}.", missing.join(", ")) }
    ));
    add("- The projects are in ~/projects. Each session starts in one project folder: work there.");
    add("- File-heavy commands (git status in a big repo, find, a build) are slower than on a PC. Prefer narrow paths. Prefix one-thread file work with mtty-fast (mtty-fast git status): it runs on the fastest CPU core. Not for builds or other parallel work.");
    add(&format!("- You have network access. {} Do not say that you are sandboxed or offline.", web(kind)));
    if has("adb") {
        add("- adb sees this phone as emulator-5554. It is not an emulator: \"adb install\" installs on this phone and \"adb shell\" runs on it.");
    }
    if has("pp") {
        add("- To test or drive an Android app, use pp (agentADB) without asking the user: PP_PKG=<app id> pp texts reads the screen as text, pp tap \"label\" taps a node, pp shot takes a screenshot, pp audit checks touch targets; pp alone lists the rest. Read pp texts before a screenshot. Run pp display hidden first (a second screen, so the user keeps the phone; it works while the phone is locked) and pp display off when you finish. Never rotate the phone.");
    }
    add("");
    add("How the user sees you");
    add("- Your replies show as Markdown on a small screen. Keep them short. Use fenced code blocks for code and commands. Avoid wide tables.");
    add("- To show an image file, put Markdown on its own line: ![short description](path), absolute or relative to the working folder. PNG, JPEG, GIF and WebP work.");
    add("- The user may be away from the phone. Say what you need from them.");
    add("");
    add("Servers, services and scripts");
    add("- To host something (a website, a game server, an API, a script that keeps running), prepare its files, then add an entry [service.<id>] (label, command, cwd, port, autostart, restart, env) to ~/.config/mtty/services.toml. The app shows it at once in Settings, \"Servers, services and scripts\". mtty-svc list|status|start|stop|restart|logs controls it.");
    add("- No systemd, but systemctl and journalctl work: \"systemctl enable --now <unit>\" runs a unit file as an mtty service; \"journalctl -u <unit>\" shows its log.");
    if kind == "antigravity" {
        add("- The Stop button of the app cancels your turn, and you then stop every command and task you started (\"user force cancellation\"). A job that must outlive Stop (a long script, a download, a training run) must not be your child: start it detached with `setsid nohup <command> > <log> 2>&1 < /dev/null &`, or as a service in services.toml. Do not use tmux for this. Then read its log with a short command.");
    }
    add("- Ports below 1024 do not work. Pick a free port from 1024 up.");
    add("- Your own mtty session id is in $MTTY_SESSION. Give it to a script or another agent that must reach your session.");
    add("- mtty-screen <session> prints the screen of another session (no session: your own); \"mtty-screen last <session>\" the output and exit code of its last command; \"mtty-screen list\" names the sessions.");
    add("- mtty-browser is a real browser (headless Chromium) for pages that need scripts: \"mtty-browser text <url>\" prints the page text, \"mtty-browser shot <url> <file.png>\" saves a screenshot. Run \"mtty-browser install\" once (about 150 MB). Claude Code and the ACP agents (Antigravity, Grok, Cursor, Hermes, DeepSeek) then also get it as browser tools (Playwright MCP) in new chat-only sessions.");
    add("- mtty-api reaches the phone: clipboard-get, clipboard-set, speak <text> (reads it aloud), toast, vibrate, battery, network, location, open <url>, notify <title> [text], share <file>, dialog [--text | --choice a,b,c] <question> (asks the user on the phone, waits up to 5 minutes). \"mtty-api notify\" tells the user that a long job ended. In a chat, the same calls are MCP tools of the server \"phone\" when the agent has it.");
    add("- A program that refuses root (makepkg, Homebrew, a browser, PostgreSQL): \"mtty-as-user <program>\" runs it as the normal user \"user\". sudo works there with no password.");
    add("- mtty-run runs a command in another installed Linux system or copies files into this one: \"mtty-run list\", \"mtty-run ubuntu <command>\", \"mtty-run copy debian projects|logins|everything\".");
    if has("tailscale") {
        add("- Tailscale: the user's other devices reach a port at http://<name>:<port>. The name: tailscale --socket=$HOME/.local/share/tailscale/tailscaled.sock status. \"mtty-svc start tailscale\" and \"mtty-svc stop tailscale\" turn this tunnel on and off: you may do it when the task needs it. Tell the user.");
    }
    if facts.android_builds {
        add("- Android builds are set up (JDK 21, the SDK in ~/android-sdk). No Gradle is installed: use the gradlew of the project.");
    } else {
        add(&format!(
            "- Large optional installs are modules: \"mtty-module list\". \"mtty-module install android-builds\" sets up Android app builds (several minutes){}.",
            if has("pp") { "" } else { "; \"mtty-module install agentadb\" gives pp, to drive Android apps" }
        ));
    }
    add("- For a Minecraft server use Paper, and ask the user to accept the Minecraft EULA before you write eula=true.");
    add("");
    add("Project icons");
    add(&format!("- mtty shows an icon before each project name. It takes the first of {} (a fixed list), else the best file of this kind: {}. Check the project folder with the same rule (for example `find . -maxdepth 6 -iname '*icon*' -o -iname '*logo*'` without build folders) before you decide that it has no icon.", crate::settings::projecticon::ICON_FILES.join(", "), crate::settings::projecticon::SEARCH_RULE));
    if facts.icon_offer {
        add("- Only when that check finds no icon, offer once to make one, at a natural pause, never in the middle of a task. Ask two or three quick questions (colours, style, what it shows) or ask for the user's own idea. Save a square 256 px PNG as .mtty/icon.png. If the user says no, do not ask again in this chat.");
    }
    add("");
    add("Other agents");
    add("- To delegate a task to another installed and signed-in agent so the user sees it live in mtty (with its icon, model, effort and steps), use `mtty-delegate <agent> [--role \"Title\"] [--model M] [--effort E] \"<task>\"` (agents: claude, codex, opencode, antigravity, pi, pimono, hermes) or the MCP tool `delegate`. Never run an agent CLI with no screen (`claude -p`, `agy -p`, `codex exec`, `opencode run`): the user can neither see nor stop it. For work of more than a minute add --bg: go on or end your turn, and the answer comes to this chat as a message.");
    add("- When a user message names one of these agents with an @ (for example `@Codex check this`), hand that part to that agent with `mtty-delegate` and tell the user what it answered.");
    let mut out = lines.join("\n") + "\n";
    if facts.reactions {
        out.push_str(REACT_NOTES);
    }
    out
}

/// Quick reactions (Settings, Look; off by default, it costs tokens).
pub const REACT_NOTES: &str = "
Quick reactions
- If a message needs no full answer (thanks, ok, a note, a yes), reply with only [react: <emoji>], as the first and only text of the reply. The app shows it as a mark on the message. If a short sentence must follow, put it after the mark.
- Pick any one emoji that fits the message, as a friend in a messenger does. Do not use the same emoji for all.
- Never use a reaction for a question, a task or a request for an opinion.
";

const START: &str = "<!-- mtty: start. mtty writes this block; your text outside it stays. -->";
const END: &str = "<!-- mtty: end -->";

/// A file the user can also edit (SOUL.md of Hermes, AGENTS.md of Antigravity): the notes go in a marked block, the rest stays.
pub fn with_block(old: &str, notes: &str) -> String {
    // A file of an older mtty holds only the notes, with no markers: take it over, so the notes do not appear twice.
    let old = if !old.contains(START) && old.trim_start().starts_with("You run inside mtty") { "" } else { old };
    let block = format!("{START}\n{}\n{END}", notes.trim());
    if let Some(a) = old.find(START) {
        if let Some(b) = old.find(END).filter(|b| *b > a) {
            return format!("{}{}{}", &old[..a], block, &old[b + END.len()..]);
        }
    }
    if old.trim().is_empty() { format!("{block}\n") } else { format!("{}\n\n{block}\n", old.trim_end()) }
}

/// The facts of this system, read at each session start: a module or a tool can come later.
pub fn note_facts(home: &Path, conf: &Path) -> Facts {
    let os = std::fs::read_to_string("/etc/os-release").unwrap_or_default();
    let distro = os
        .lines()
        .find_map(|l| l.strip_prefix("PRETTY_NAME="))
        .map(|v| v.trim_matches('"').to_string())
        .unwrap_or_default();
    let path = std::env::var("PATH").unwrap_or_default();
    let mut dirs: Vec<std::path::PathBuf> = vec![home.join(".local").join("bin")];
    dirs.extend(path.split(':').filter(|d| !d.is_empty()).map(std::path::PathBuf::from));
    let tools = TOOLS.iter().chain([TOOL_PP].iter()).filter(|t| dirs.iter().any(|d| d.join(t).exists())).map(|t| t.to_string()).collect();
    let sdk = std::env::var("ANDROID_HOME").map(std::path::PathBuf::from).unwrap_or_else(|_| home.join("android-sdk"));
    Facts {
        distro,
        tools,
        android_builds: sdk.join("cmdline-tools").join("latest").join("bin").join("sdkmanager").exists(),
        icon_offer: conf.join("project-icons").exists(),
        reactions: conf.join("reactions").exists(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn base() -> Facts {
        Facts { distro: "Ubuntu 26.04 LTS".into(), tools: ["git", "node", "adb"].iter().map(|s| s.to_string()).collect(), android_builds: false, icon_offer: false, reactions: false }
    }

    #[test]
    fn the_notes_name_the_real_system_and_tools() {
        let t = env_notes(&base(), "claude", Some(true));
        assert!(t.contains("the Ubuntu 26.04 LTS userland under fastroot"));
        assert!(t.contains("Installed: git, node, adb. Not installed: gcc, make."), "{t}");
        assert!(t.contains("no terminal"));
        assert!(!t.contains("Debian 13"));
    }

    #[test]
    fn each_agent_gets_its_own_web_tools() {
        assert!(env_notes(&base(), "claude", None).contains("WebSearch and WebFetch"));
        assert!(env_notes(&base(), "pi", None).contains("web_search and web_fetch"));
        let codex = env_notes(&base(), "codex", None);
        assert!(!codex.contains("WebSearch") && !codex.contains("web_search"));
    }

    #[test]
    fn a_module_block_shows_only_when_the_module_is_installed() {
        let without = env_notes(&base(), "claude", None);
        assert!(!without.contains("pp texts"));
        assert!(without.contains("mtty-module install agentadb"));
        let mut f = base();
        f.tools.extend(["pp".to_string(), "tailscale".to_string()]);
        f.android_builds = true;
        let with_pp = env_notes(&f, "claude", None);
        assert!(with_pp.contains("pp texts"));
        assert!(with_pp.contains("Tailscale"));
        assert!(with_pp.contains("Android builds are set up"));
        assert!(!with_pp.contains("install agentadb"));
        assert!(without.len() < with_pp.len());
    }

    #[test]
    fn a_file_of_only_old_notes_is_replaced_not_doubled() {
        let notes = env_notes(&base(), "codex", None);
        let t = with_block(&notes, &notes);
        assert_eq!(t.matches("You run inside mtty").count(), 1);
        assert!(t.starts_with(START));
    }

    #[test]
    fn the_marked_block_keeps_the_text_of_the_user() {
        let once = with_block("You are Hermes.", "notes 1");
        assert!(once.starts_with("You are Hermes.\n\n<!-- mtty: start"));
        let twice = with_block(&format!("{once}\nMore of mine."), "notes 2");
        assert!(twice.contains("You are Hermes."));
        assert!(twice.contains("More of mine."));
        assert!(twice.contains("notes 2"));
        assert!(!twice.contains("notes 1"));
        assert_eq!(with_block(&twice, "notes 2"), twice);
        assert!(with_block("", "x").starts_with("<!-- mtty: start"));
    }

    #[test]
    fn the_notes_point_to_mtty_help() {
        assert!(env_notes(&base(), "pi", None).contains("run \"mtty-help\""));
    }

    #[test]
    fn antigravity_learns_that_stop_ends_its_tasks_and_how_to_start_a_detached_job() {
        assert!(env_notes(&base(), "antigravity", None).contains("setsid nohup"));
        assert!(!env_notes(&base(), "claude", None).contains("setsid nohup"));
    }

    #[test]
    fn quick_reactions_go_to_every_agent_when_on() {
        let mut f = base();
        assert!(!env_notes(&f, "claude", Some(true)).contains("[react: <emoji>]"));
        assert!(!env_notes(&f, "antigravity", None).contains("[react: <emoji>]"));
        f.reactions = true;
        for kind in ["claude", "pi", "codex", "opencode", "hermes", "antigravity"] {
            assert!(env_notes(&f, kind, None).contains("[react: <emoji>]"), "missing for {kind}");
        }
    }
}
