//! The helper scripts that mttyd writes into the config folder (`~/.config/mtty`) at each start: they start OpenCode,
//! Codex, Oh My Pi, pi and Antigravity with the keys of mtty, and install Oh My Pi.

use std::path::Path;

/// `curl` the install script into a file and run it with no stdin. An install script runs from a file: in a pipe from curl, a
/// program that reads stdin eats the rest of the script, and the install stops halfway with no error.
pub fn from_url(url: &str, name: &str, run: &str, args: &str) -> String {
    format!("curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 {url} -o /tmp/mtty-{name}-install.sh && {run} /tmp/mtty-{name}-install.sh{} </dev/null", if args.is_empty() { String::new() } else { format!(" {args}") })
}

/// OpenCode 2 installs from the dev branch of the project (it adds an `opencode2` shim). opencode.ai/install is the v1 branch.
pub fn opencode_install() -> String {
    from_url("https://raw.githubusercontent.com/anomalyco/opencode/refs/heads/dev/install", "opencode", "bash", "")
}

/// The OpenCode harness: OpenCode with its terminal screen (version 1 has no `mini` command and starts the full screen). The
/// script installs it on the first start, loads the Go key from the key file, and sets the model through a config file.
pub fn opencode_script() -> String {
    format!(
        r#"set -e
export PATH="$HOME/.opencode/bin:$PATH"
if ! command -v opencode >/dev/null; then
  echo "Installing OpenCode."
  {}
fi
# The installer puts OpenCode on the PATH of bash only: a link in ~/.local/bin reaches every shell.
[ -x "$HOME/.opencode/bin/opencode" ] && mkdir -p "$HOME/.local/bin" && ln -sf "$HOME/.opencode/bin/opencode" "$HOME/.local/bin/opencode"
C="$HOME/.config/mtty"
[ -f "$C/opencode.env" ] && {{ set -a; . "$C/opencode.env"; set +a; }}
case "$(opencode --version 2>/dev/null)" in 2.*) exec opencode mini "$@" ;; *) exec opencode "$@" ;; esac
"#,
        opencode_install()
    )
}

/// The Codex harness: OpenAI's Codex CLI with its own terminal screen. Settings, Agents installs it; the script only starts it.
pub const CODEX_SCRIPT: &str = r#"set -e
export PATH="$HOME/.local/bin:$HOME/.local/share/mtty/lfm3/node/bin:$PATH"
if ! command -v codex >/dev/null; then
  echo "Codex is not installed. Install it in Settings, Agents."
  exec "${SHELL:-bash}"
fi
# Codex starts its own sandbox (bubblewrap) for each command. That does not run in the app's Linux system,
# which is a sandbox already: without this every command fails. No background server: it would outlive the window.
# Codex 0.165 knows two policies: on-request (ask when a command needs it) and never (no question).
FLAGS="-s danger-full-access -a ${MTTY_CODEX_APPROVAL:-on-request}"
codex --help 2>&1 | grep -q -- --no-daemon && FLAGS="$FLAGS --no-daemon"
# "resume ID": the flags go after the subcommand.
if [ "$1" = resume ]; then shift; exec codex resume $FLAGS "$@"; fi
exec codex $FLAGS "$@"
"#;

/// With a Google key on the accounts page agy runs on that key (modelProvider gemini). Without one it asks for a Google sign-in.
pub const AGY_SCRIPT: &str = r#"#!/bin/sh
# Written by mttyd: runs Antigravity with the Google key of mtty, if there is one.
C="$HOME/.config/mtty"
S="$HOME/.gemini/antigravity-cli/settings.json"
# Only the Google key: the other keys of omp.env are not for Antigravity and its children.
[ -f "$C/omp.env" ] && k=$(. "$C/omp.env"; printf %s "$GEMINI_API_KEY") && [ -n "$k" ] && export GEMINI_API_KEY="$k"
unset k
if [ -n "$GEMINI_API_KEY" ]; then
  mkdir -p "$(dirname "$S")"; [ -f "$S" ] || echo '{}' > "$S"
  jq '.modelProvider="gemini"' "$S" > "$S.tmp.$$" && mv -f "$S.tmp.$$" "$S"; rm -f "$S.tmp.$$"; : > "$C/agy-key-mode"
elif [ -f "$C/agy-key-mode" ]; then
  [ -f "$S" ] && { jq 'del(.modelProvider)' "$S" > "$S.tmp.$$" && mv -f "$S.tmp.$$" "$S"; rm -f "$S.tmp.$$"; }
  rm -f "$C/agy-key-mode"
fi
# A resume (MTTY_AGY_TRUST, agy_terminal_command): the folder joins trustedWorkspaces, so agy asks no trust question.
if [ -n "$MTTY_AGY_TRUST" ]; then
  mkdir -p "$(dirname "$S")"; [ -f "$S" ] || echo '{}' > "$S"
  jq --arg d "$PWD" '.trustedWorkspaces = (((.trustedWorkspaces // []) + [$d]) | unique)' "$S" > "$S.tmp.$$" && mv -f "$S.tmp.$$" "$S"; rm -f "$S.tmp.$$"
fi
exec agy "$@"
"#;

/// omp.sh starts omp with the keys of mtty as environment variables (omp keeps its own logins in agent.db, not in
/// auth.json), with no setup wizard and with our agent folder. omp has web search built in.
pub fn omp_script(conf: &Path) -> String {
    format!(
        r#"#!/bin/sh
# Written by mttyd: runs Oh My Pi with the keys of mtty.
C="{}"
[ -f "$C/opencode.env" ] && {{ set -a; . "$C/opencode.env"; set +a; }}
[ -f "$C/omp.env" ] && {{ set -a; . "$C/omp.env"; set +a; }}
export OMP_SKIP_SETUP=1 PI_CODING_AGENT_DIR="$C/omp-agent"
exec "$HOME/.local/bin/omp" "$@"
"#,
        conf.display()
    )
}

/// pimono.sh starts pi the same way: the same agent folder (auth.json, models.json, AGENTS.md) and keys.
pub fn pimono_script(conf: &Path) -> String {
    format!(
        r#"#!/bin/sh
# Written by mttyd: runs pi with the keys of mtty.
C="{}"
[ -f "$C/opencode.env" ] && {{ set -a; . "$C/opencode.env"; set +a; }}
[ -f "$C/omp.env" ] && {{ set -a; . "$C/omp.env"; set +a; }}
export PI_CODING_AGENT_DIR="$C/pi-agent"
exec "$HOME/.local/bin/pi" "$@"
"#,
        conf.display()
    )
}

/// The script installs Oh My Pi (omp) and removes the old pi npm package. Usage: pi-install.sh
pub const PI_INSTALL_SCRIPT: &str = r#"set -e
D="$HOME/.local/share/mtty/lfm3"
mkdir -p "$D"
if [ ! -x "$HOME/.local/bin/omp" ]; then
  echo "Installing Oh My Pi."
  curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 https://omp.sh/install -o /tmp/mtty-omp-install.sh && sh /tmp/mtty-omp-install.sh --binary </dev/null >"$D/omp.log" 2>&1 || {
    echo "Oh My Pi install failed: $(tail -2 "$D/omp.log" | tr '\n' ' ')"
    exit 1
  }
fi
# Remove the old pi packages. The new pi package is its own agent (pimono) and stays.
if [ -d "$HOME/.local/lib/node_modules/@mariozechner/pi-coding-agent" ] || [ -d "$HOME/.local/share/mtty/pi" ]; then
  echo "Removing the old pi."
  PATH="$D/node/bin:$PATH" npm uninstall -g @mariozechner/pi-coding-agent >/dev/null 2>&1 || true
  rm -rf "$HOME/.local/share/mtty/pi"
fi
"#;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_scripts_have_no_leftover_template_marks() {
        for s in [opencode_script(), CODEX_SCRIPT.to_string(), AGY_SCRIPT.to_string(), omp_script(Path::new("/c")), pimono_script(Path::new("/c")), PI_INSTALL_SCRIPT.to_string()] {
            assert!(!s.contains("{{") && !s.contains("}}"), "{s}");
        }
        assert!(opencode_script().contains("{ set -a; . \"$C/opencode.env\"; set +a; }"));
        assert!(omp_script(Path::new("/c")).contains("C=\"/c\""));
    }

    #[test]
    fn from_url_runs_the_script_from_a_file() {
        assert_eq!(from_url("https://x/i", "n", "sh", "--binary"), "curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 https://x/i -o /tmp/mtty-n-install.sh && sh /tmp/mtty-n-install.sh --binary </dev/null");
        assert!(from_url("https://x/i", "n", "bash", "").ends_with("install.sh </dev/null"));
    }
}
