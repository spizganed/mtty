package main

// The work at the start of mttyd in the Linux system: the mtty-* commands, the start scripts of the agents, the defaults
// of git and npm, and the programs that every system needs. The port of settings/sysops.rs and agents/scripts.rs.

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

const (
	installedMttyd = "/opt/mtty/mttyd/mttyd" // the app unpacks and starts this one
	systemBin      = "/usr/local/bin"
)

// commandDir is the folder of the mtty-* commands, "" for none, and whether exe is the mttyd of the app. Only that one
// may touch the commands of the system: a test or a build in a temp folder would leave links to a file that goes away.
// want is MTTY_LINK_DIR, the folder of a test.
func commandDir(exe, want string) (dir string, installed bool) {
	installed = exe == installedMttyd
	if want == "" {
		want = systemBin
	}
	if !installed && pgRealPath(want) == pgRealPath(systemBin) {
		return "", false
	}
	return want, installed
}

const gnuTools = "/usr/bin/gnu"

// uutilsWithGnu gives the names of the tools that come from uutils and lie beside a GNU one, <prefix><name>.
func uutilsWithGnu(prefix string) (names []string) {
	files, _ := filepath.Glob(prefix + "*")
	for _, f := range files {
		name := strings.TrimPrefix(f, prefix)
		if to, err := os.Readlink(filepath.Join(filepath.Dir(prefix), name)); err == nil && strings.Contains(to, "/coreutils/") {
			names = append(names, name)
		}
	}
	return names
}

func (h *Hub) setupSystem(ctx context.Context) {
	exe, err := os.Executable()
	if err != nil {
		h.logError("start", err.Error())
		return
	}
	test := os.Getenv("MTTY_LINK_DIR")
	dir, installed := commandDir(exe, test)
	h.writeAgentScripts(installed)
	h.setupPiFolders()
	h.writeAgentNotes()
	dropKeyEnv()
	sweepKeyRuns()
	h.spawn("ssh agent", func() { h.serveSSHAgent(ctx) })
	h.spawn("provider keys", func() { h.serveProviderKeys(ctx) })
	if dir != "" {
		h.installCommands(exe, dir, installed)
	}
	if !installed || test != "" {
		return
	}
	// One port file: a file of the older daemon name goes.
	old, _ := filepath.Glob(filepath.Join(h.configDir, "*.port"))
	for _, f := range old {
		if filepath.Base(f) != "mttyd.port" {
			_ = os.Remove(f)
		}
	}
	h.spawn("system setup", func() {
		ensureGitDefaults(ctx)
		h.ensureNpmPrefix(ctx)
		h.ensureTools(ctx)
	})
	h.spawn("fast node", func() {
		select { // the download must not slow the first screens
		case <-ctx.Done():
			return
		case <-time.After(2 * time.Minute):
		}
		if err := h.ensureFastNode(ctx); err != nil && ctx.Err() == nil {
			h.logError("fast node", err.Error())
		}
	})
}

// mayWrite: a file that is there stays, unless the mttyd of the app runs.
func mayWrite(path string, installed bool) bool {
	_, err := os.Lstat(path)
	return installed || errors.Is(err, fs.ErrNotExist)
}

// writeAgentScripts writes the scripts that start the agents with the keys of mtty into the config folder.
func (h *Hub) writeAgentScripts(installed bool) {
	exe, _ := os.Executable()
	for name, text := range map[string]string{
		"pi-install.sh": piInstallScript,
		"omp.sh":        strings.NewReplacer("@CONF@", h.configDir, "@MTTYD@", shellQuote(exe)).Replace(ompScript),
		"pimono.sh":     strings.NewReplacer("@CONF@", h.configDir, "@MTTYD@", shellQuote(exe)).Replace(pimonoScript),
		"agy.sh":        agyScript,
		"opencode.sh":   strings.NewReplacer("@INSTALL@", apOpenCodeInstall(), "@MTTYD@", shellQuote(exe)).Replace(openCodeScript),
		"codex.sh":      codexScript,
	} {
		path := filepath.Join(h.configDir, name)
		if b, err := os.ReadFile(path); err == nil && string(b) == text || !mayWrite(path, installed) {
			continue
		}
		if err := writeUserFile(path, []byte(text)); err != nil {
			h.logError("script "+name, err.Error())
		}
	}
}

// installCommands puts the commands into dir. mtty-<name>, systemctl, journalctl and pp (agentADB) are links to this binary: it runs the
// command that the link names (runCLI). The folder comes before /usr/bin in PATH.
func (h *Hub) installCommands(exe, dir string, installed bool) {
	for _, name := range []string{"mtty-svc", "mtty-screen", "mtty-run", "mtty-api", "mtty-browser", "mtty-help", "mtty-delegate", "mtty-key", "git-credential-mtty", "mtty-systemctl", "systemctl", "journalctl", "pp", "adb-ready"} {
		link := filepath.Join(dir, name)
		if to, err := os.Readlink(link); err == nil && to == exe || !mayWrite(link, installed) {
			continue
		}
		if err := replaceLink(exe, link); err != nil {
			h.logError("command "+name, err.Error())
		}
	}
	// An adb of the user in this folder stays: only our own link is ours.
	adb := filepath.Join(dir, "adb")
	if _, err := os.Lstat(adb); errors.Is(err, fs.ErrNotExist) {
		if err := replaceLink(exe, adb); err != nil {
			h.logError("command adb", err.Error())
		}
	}
	// The timeout of Ubuntu 26.04 (uutils) is paused together with a program that wants the terminal from the background, and then
	// never ends it: an agent waits for ever. The one of GNU ends it. A tool of the user in this folder stays.
	// The other tools too: those of uutils read their texts at each start, cat 12 ms against 6 ms. The packages stay as they are, because
	// build-essential needs uutils.
	for _, name := range uutilsWithGnu(gnuTools) {
		link := filepath.Join(dir, name)
		if _, err := os.Lstat(link); errors.Is(err, fs.ErrNotExist) {
			if err := replaceLink(gnuTools+name, link); err != nil {
				h.logError("command "+name, err.Error())
			}
		}
	}
	files := map[string]string{
		"mtty-module": fmt.Sprintf(moduleScript, shellQuote(filepath.Join(h.mttydDir, "modules"))),
		"mtty-shell":  fmt.Sprintf(desktopShellScript, h.desktopShell()),
		"mtty-fast":   fastScript(),
	}
	if b, err := os.ReadFile(filepath.Join(h.mttydDir, "mtty-as-user.sh")); err == nil {
		files["mtty-as-user"] = string(b)
	}
	for name, text := range files {
		path := filepath.Join(dir, name)
		if b, err := os.ReadFile(path); err == nil && string(b) == text || !mayWrite(path, installed) {
			continue
		}
		if err := writeAtomicFile(path, []byte(text), 0o755); err != nil {
			h.logError("command "+name, err.Error())
		}
	}
}

// replaceLink puts a link in place in one step: a program that starts now finds the old one or the new one.
func replaceLink(to, link string) error {
	if err := os.MkdirAll(filepath.Dir(link), 0o755); err != nil {
		return err
	}
	tmp := link + ".new"
	_ = os.Remove(tmp)
	if err := os.Symlink(to, tmp); err != nil {
		return err
	}
	if err := os.Rename(tmp, link); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

// desktopShell is the shell of a mtty window with its PATH and hooks. The terminal of the desktop starts it as $SHELL.
func (h *Hub) desktopShell() string {
	env := `UV_LINK_MODE=copy pnpm_config_package_import_method=copy PATH="/usr/games:$HOME/.local/share/mtty/lfm3/node/bin:$HOME/.opencode/bin:$HOME/.local/bin:$PATH"`
	if os.Getuid() == 0 {
		env = "IS_SANDBOX=1 " + env
	}
	env += " SSH_AUTH_SOCK=" + shellQuote(sshAgentSocket(h.configDir))
	git := `[ -n "$GIT_CONFIG_COUNT" ] || export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=credential.helper GIT_CONFIG_VALUE_0=` + gitHelper + "\n"
	return "export " + env + "\n" + git + h.userShell("")
}

var cpuNameRe = regexp.MustCompile(`cpu([0-9]+)/cpufreq`)

// fastScript runs a command on the CPU core with the highest clock. A job of one thread is faster there.
func fastScript() string {
	core, best := "", 0
	files, _ := filepath.Glob("/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq")
	for _, f := range files {
		b, _ := os.ReadFile(f)
		freq, _ := strconv.Atoi(strings.TrimSpace(string(b)))
		if m := cpuNameRe.FindStringSubmatch(f); m != nil && freq > best {
			core, best = m[1], freq
		}
	}
	text := "#!/bin/sh\n# Written by mttyd: runs a command on the fastest CPU core.\n"
	if core != "" {
		text += "if command -v taskset >/dev/null 2>&1; then exec taskset -c " + core + " \"$@\"; fi\n"
	}
	return text + "exec \"$@\"\n"
}

// ensureGitDefaults sets defaults that the user did not set. git makes objects with link(), and fastroot turns a hard link
// into a symlink and hidden files, which break sync tools: createObject=rename avoids it. untrackedCache: each stat is slow.
func ensureGitDefaults(ctx context.Context) {
	for _, kv := range [][2]string{{"core.createObject", "rename"}, {"core.untrackedCache", "true"}} {
		if exec.CommandContext(ctx, "git", "config", "--global", "--get", kv[0]).Run() != nil {
			_ = exec.CommandContext(ctx, "git", "config", "--global", kv[0], kv[1]).Run()
		}
	}
}

var npmPrefixRe = regexp.MustCompile(`(?m)^prefix\s*=`)

// ensureNpmPrefix makes ~/.local the global npm folder, and moves the installs of older versions there once.
func (h *Hub) ensureNpmPrefix(ctx context.Context) {
	rc, local := filepath.Join(h.home, ".npmrc"), filepath.Join(h.home, ".local")
	text, err := os.ReadFile(rc)
	if (err == nil || errors.Is(err, fs.ErrNotExist)) && !npmPrefixRe.Match(text) {
		if len(text) > 0 && text[len(text)-1] != '\n' {
			text = append(text, '\n')
		}
		if err := writeUserFile(rc, append(text, "prefix="+local+"\n"...)); err != nil {
			h.logError("npm prefix", err.Error())
		}
	}
	mtty, npm := filepath.Join(local, "share/mtty"), filepath.Join(local, "lib/node_modules")
	var moves []string
	if pathExists(filepath.Join(npm, "@mariozechner/pi-coding-agent")) || pathExists(filepath.Join(mtty, "pi/node_modules")) {
		moves = append(moves, "sh "+shellQuote(filepath.Join(h.configDir, "pi-install.sh")))
	}
	if pathExists(filepath.Join(mtty, "codex/bin/codex")) && !pathExists(filepath.Join(npm, "@openai/codex")) {
		moves = append(moves, apNpm()+` install -g @openai/codex && rm -rf "$HOME/.local/share/mtty/codex"`)
	}
	if len(moves) > 0 {
		h.runSetup(ctx, "npm move", 10*time.Minute, apNodeSetup()+"\n"+strings.Join(moves, "\n"))
	}
}

func (h *Hub) runSetup(ctx context.Context, what string, limit time.Duration, script string) {
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	if err := exec.CommandContext(ctx, "sh", "-c", script).Run(); err != nil && ctx.Err() != context.Canceled {
		h.logError(what, err.Error())
	}
}

// systemTools are the programs that every system needs: the command (a name with a slash is a file), then its packages for
// apt, pacman and dnf.
var systemTools = [][4]string{
	{"fish", "fish", "fish", "fish"},
	{"man", "man-db", "man-db man-pages", "man-db man-pages"},
	{"tree", "tree", "tree", "tree"},
	{"sl", "sl", "sl", "sl"},
	{"adb", "adb", "android-tools", "android-tools"},
	{"python3", "python3 python3-pil", "python python-pillow", "python3 python3-pillow"},
	{"rg", "ripgrep", "ripgrep", "ripgrep"},
	{"jq", "jq", "jq", "jq"},
	{"unzip", "unzip", "unzip", "unzip"},
	{"nano", "nano", "nano", "nano"},
	{"zip", "zip", "zip", "zip"},
	{"htop", "htop", "htop", "htop"},
	{"rsync", "rsync", "rsync", "rsync"},
	{"ssh", "openssh-client", "openssh", "openssh-clients"},
	{"file", "file", "file", "file"},
	{"ping", "iputils-ping", "iputils", "iputils"},
	{"ip", "iproute2", "iproute2", "iproute"},
	{"dig", "bind9-dnsutils", "bind", "bind-utils"},
	{"nc", "netcat-openbsd", "openbsd-netcat", "nmap-ncat"},
	{"traceroute", "traceroute", "traceroute", "traceroute"},
	{"wget", "wget", "wget", "wget"},
	{"ps", "procps", "procps-ng", "procps-ng"},
	{"killall", "psmisc", "psmisc", "psmisc"},
	{"less", "less", "less", "less"},
	{"vim", "vim", "vim", "vim-enhanced"},
	{"sudo", "sudo", "sudo", "sudo"},
	{"lsof", "lsof", "lsof", "lsof"},
	{"hostname", "hostname", "inetutils", "hostname"},
	{"xz", "xz-utils", "xz", "xz"},
	{"bzip2", "bzip2", "bzip2", "bzip2"},
	{"zstd", "zstd", "zstd", "zstd"},
	{"7z", "7zip", "7zip", "7zip"},
	{"gpg", "gnupg", "gnupg", "gnupg2"},
	{"openssl", "openssl", "openssl", "openssl"},
	{"sqlite3", "sqlite3", "sqlite", "sqlite"},
	{"bc", "bc", "bc", "bc"},
	{"gcc", "build-essential", "gcc", "gcc gcc-c++"},
	{"pkg-config", "pkg-config", "pkgconf", "pkgconf"},
	{"make", "make", "make", "make"},
	{"pip3", "python3-pip python3-venv", "python-pip", "python3-pip"},
	{"/usr/share/zoneinfo/UTC", "tzdata", "tzdata", "tzdata"},
}

// hasTool: PATH has a program of this name. Our own link does not count: adb is one to the guard, which needs the real adb.
func hasTool(name string) bool {
	exe, _ := os.Executable()
	return slices.ContainsFunc(filepath.SplitList(os.Getenv("PATH")), func(dir string) bool {
		p, err := exec.LookPath(filepath.Join(dir, name))
		return err == nil && realPath(p) != realPath(exe)
	})
}

// ensureTools installs the programs that are missing, at most once a day after it worked.
func (h *Hub) ensureTools(ctx context.Context) {
	due := func(name string) bool {
		fi, err := os.Stat(filepath.Join(h.cacheDir, name+".stamp"))
		return err != nil || time.Since(fi.ModTime()) > 24*time.Hour
	}
	var packages [3][]string
	for _, t := range systemTools {
		if !hasTool(t[0]) && !(t[0][0] == '/' && pathExists(t[0])) && !(t[0] == "sl" && pathExists("/usr/games/sl")) {
			for i := range packages {
				packages[i] = append(packages[i], t[i+1])
			}
		}
	}
	if len(packages[0]) > 0 && due("tools") {
		script := "done_() { mkdir -p \"$HOME/.cache/mtty\" && touch \"$HOME/.cache/mtty/$1.stamp\"; }\n" +
			fmt.Sprintf("apt=%q; pac=%q; dnf=%q\n", strings.Join(packages[0], " "), strings.Join(packages[1], " "), strings.Join(packages[2], " "))
		h.runSetup(ctx, "tools install", time.Hour, script+toolsScript+"true")
	}
}

// A package that the system does not have must not bring all of it back at each start: with a fresh package list the day counts as
// done. ok is empty when the list did not load, or when apt has a package and could not install it now.
const toolsScript = `ok=
if command -v apt-get >/dev/null; then
  export DEBIAN_FRONTEND=noninteractive
  apt-get -o APT::Update::Error-Mode=any update >/dev/null 2>&1 && ok=1
  apt-get -y -o DPkg::Lock::Timeout=1800 install --no-install-recommends $apt && ok=1 || for p in $apt; do
    apt-get -y -o DPkg::Lock::Timeout=1800 install --no-install-recommends $p || ! apt-get -s install $p >/dev/null 2>&1 || ok=
  done
elif command -v dnf >/dev/null; then
  dnf -q makecache && ok=1
  dnf -y install $dnf && ok=1 || for p in $dnf; do dnf -y install $p || true; done
else
  pacman -Sy && ok=1
  pacman -S --noconfirm --needed $pac && ok=1 || for p in $pac; do pacman -S --noconfirm --needed $p || true; done
fi
[ -z "$ok" ] || done_ tools
`

const moduleScript = `#!/bin/sh
# mtty-module list | install <id>
dir=%s
case "$1" in
  list) for f in "$dir"/*.sh; do printf '%%s\t%%s\n' "$(basename "$f" .sh)" "$(sed -n '2s/^# *//p' "$f")"; done ;;
  install) [ -f "$dir/$2.sh" ] || { echo "no module: $2" >&2; exit 1; }; exec sh "$dir/$2.sh" ;;
  *) echo "usage: mtty-module list | install <id>"; exit 1 ;;
esac
`

const desktopShellScript = `#!/bin/sh
# Written by mttyd: the shell of a mtty window, for the terminal of the desktop.
%s
`

// openCodeScript starts OpenCode with the Go key of the key file, and installs it on the first start.
const openCodeScript = `set -e
export PATH="$HOME/.opencode/bin:$PATH"
if ! command -v opencode >/dev/null; then
  echo "Installing OpenCode."
  @INSTALL@
fi
# The installer puts OpenCode on the PATH of bash only: a link in ~/.local/bin reaches every shell.
[ -x "$HOME/.opencode/bin/opencode" ] && mkdir -p "$HOME/.local/bin" && ln -sf "$HOME/.opencode/bin/opencode" "$HOME/.local/bin/opencode"
C="$HOME/.config/mtty"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
# mttyd becomes OpenCode, with the keys of own providers from the keyring of the app.
M=@MTTYD@
if [ -x "$M" ]; then start() { exec "$M" pi-bridge run opencode opencode "$@"; }; else start() { exec opencode "$@"; }; fi
case "$(opencode --version 2>/dev/null)" in 2.*) start mini "$@" ;; *) start "$@" ;; esac
`

// codexScript only starts Codex: Settings, Agents installs it.
const codexScript = `set -e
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
`

// agyScript runs Antigravity on the Google key of the accounts page, or with a Google sign-in.
const agyScript = `#!/bin/sh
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
# Another account has a folder of its own (accounts.go). A shared server of agy would answer for the main one.
[ -n "$MTTY_AGY_DIR" ] && set -- "--gemini_dir=$MTTY_AGY_DIR" --no-server "$@"
exec agy "$@"
`

// ompScript starts Oh My Pi with the keys of mtty as variables: it keeps its own logins in agent.db.
const ompScript = `#!/bin/sh
# Written by mttyd: runs Oh My Pi with the keys of mtty.
C="@CONF@"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
[ -f "$C/omp.env" ] && { set -a; . "$C/omp.env"; set +a; }
export OMP_SKIP_SETUP=1 PI_CODING_AGENT_DIR="${MTTY_PI_AGENT_DIR:-$C/omp-agent}"
M=@MTTYD@ # it becomes the agent, with the keys of own providers from the keyring of the app
[ -x "$M" ] && exec "$M" pi-bridge run pi "$HOME/.local/bin/omp" "$@"
exec "$HOME/.local/bin/omp" "$@"
`

// pimonoScript starts pi the same way.
const pimonoScript = `#!/bin/sh
# Written by mttyd: runs pi with the keys of mtty.
C="@CONF@"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
[ -f "$C/omp.env" ] && { set -a; . "$C/omp.env"; set +a; }
export PI_CODING_AGENT_DIR="${MTTY_PI_AGENT_DIR:-$C/pi-agent}"
M=@MTTYD@ # it becomes the agent, with the keys of own providers from the keyring of the app
[ -x "$M" ] && exec "$M" pi-bridge run pimono "$HOME/.local/bin/pi" "$@"
exec "$HOME/.local/bin/pi" "$@"
`

// piInstallScript installs Oh My Pi and removes the old pi package.
const piInstallScript = `set -e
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
`
