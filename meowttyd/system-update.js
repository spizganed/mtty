// The script that updates everything in the Linux system: the distro packages, then each installed agent.
// Pure: it builds text from the list of installed agents. meowttyd runs it (server.js, systemUpdate).

/**
 * [have] lists the ids of the installed agents. [installs] has the install commands of OpenCode and Oh My Pi and the npm path.
 * Each step prints its label first: the label moves the progress one step. Returns the script and the set of labels.
 */
export function updateScript(have, { opencodeInstall, ompInstall, npm, piPkg }) {
  const labels = new Set();
  const step = (label, cmd) => { labels.add(label); return `echo "${label}"\n${cmd} || FAILED="$FAILED ${label}"`; };
  const script = [
    'export DEBIAN_FRONTEND=noninteractive PATH="$HOME/.local/bin:$HOME/.opencode/bin:$PATH"',
    'if command -v pacman >/dev/null; then',
    step('Updating the packages', 'pacman -Syu --noconfirm'),
    'elif command -v dnf >/dev/null; then',
    step('Updating the packages', 'dnf -y upgrade && dnf clean all'),
    'else',
    step('Updating the package list', 'dpkg --configure -a && apt-get update'),
    step('Upgrading the packages', 'apt-get -y -o Dpkg::Options::=--force-confold full-upgrade'),
    'apt-get clean',
    'fi',
    have.includes('claude') ? step('Updating Claude Code', 'claude update') : '',
    have.includes('opencode') ? step('Updating OpenCode', opencodeInstall) : '',
    have.includes('pi') ? step('Updating Oh My Pi', ompInstall) : '',
    have.includes('pimono') ? step('Updating pi', `${npm} install -g ${piPkg}@latest`) : '',
    have.includes('cursor') ? step('Updating Cursor', 'cursor-agent update') : '',
    have.includes('codex') ? step('Updating Codex', `${npm} install -g @openai/codex@latest`) : '',
    '[ -z "$FAILED" ] || { echo "Failed:$FAILED"; exit 1; }',
  ].filter(Boolean).join('\n');
  return { script, labels };
}

/** pacman and dnf have one step, apt two: the steps of the package manager in use. [apt] says apt-get is there. */
export const stepCount = (labels, apt) => labels.size - (apt ? 1 : 2);

/** How many of the output [lines] are step labels. */
export const labelsIn = (labels, lines) => lines.filter(l => labels.has(l.trim())).length;
