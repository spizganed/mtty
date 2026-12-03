//! The script that updates everything in the Linux system: the distro packages, then each installed agent. Pure: it builds text
//! from the list of installed agents. mod.rs runs it. Port of system-update.js.

use std::collections::HashSet;

pub struct Installs<'a> {
    pub opencode_install: &'a str,
    pub omp_install: &'a str,
    pub npm: &'a str,
    pub pi_pkg: &'a str,
}

/// `have` lists the ids of the installed agents. Each step prints its label first: the label moves the progress one step.
/// Returns the script and the set of labels.
pub fn update_script(have: &[&str], i: &Installs) -> (String, HashSet<String>) {
    let mut labels = HashSet::new();
    let mut step = |label: &str, cmd: &str| {
        labels.insert(label.to_string());
        format!("echo \"{label}\"\n{cmd} || FAILED=\"$FAILED {label}\"")
    };
    let has = |id: &str| have.contains(&id);
    let parts: Vec<String> = vec![
        "export DEBIAN_FRONTEND=noninteractive PATH=\"$HOME/.local/bin:$HOME/.opencode/bin:$PATH\"".into(),
        "if command -v pacman >/dev/null; then".into(),
        step("Updating the packages", "pacman -Syu --noconfirm"),
        "elif command -v dnf >/dev/null; then".into(),
        step("Updating the packages", "dnf -y upgrade && dnf clean all"),
        "else".into(),
        step("Updating the package list", "dpkg --configure -a && apt-get update"),
        step("Upgrading the packages", "apt-get -y -o Dpkg::Options::=--force-confold full-upgrade"),
        "apt-get clean".into(),
        "fi".into(),
        if has("claude") { step("Updating Claude Code", "claude update") } else { String::new() },
        if has("opencode") { step("Updating OpenCode", i.opencode_install) } else { String::new() },
        if has("pi") { step("Updating Oh My Pi", i.omp_install) } else { String::new() },
        if has("pimono") { step("Updating pi", &format!("{} install -g {}@latest", i.npm, i.pi_pkg)) } else { String::new() },
        if has("cursor") { step("Updating Cursor", "cursor-agent update") } else { String::new() },
        if has("codex") { step("Updating Codex", &format!("{} install -g @openai/codex@latest", i.npm)) } else { String::new() },
        "[ -z \"$FAILED\" ] || { echo \"Failed:$FAILED\"; exit 1; }".into(),
    ];
    (parts.into_iter().filter(|p| !p.is_empty()).collect::<Vec<_>>().join("\n"), labels)
}

/// pacman and dnf have one step, apt two: the steps of the package manager in use. `apt` says apt-get is there.
pub fn step_count(labels: &HashSet<String>, apt: bool) -> i64 {
    labels.len() as i64 - if apt { 1 } else { 2 }
}

/// How many of the output `lines` are step labels.
pub fn labels_in(labels: &HashSet<String>, lines: &[String]) -> usize {
    lines.iter().filter(|l| labels.contains(l.trim())).count()
}

/// The output of a command as a terminal shows it. "\r" starts the line again, so a progress bar written again and again stays
/// one line. Port of outputLog of text.js.
pub struct OutputLog {
    max: usize,
    done: Vec<String>,
    cur: String,
    cr: bool,
}

impl OutputLog {
    pub fn new(max: usize) -> OutputLog {
        OutputLog { max, done: vec![], cur: String::new(), cr: false }
    }

    /// The lines that ended in this chunk.
    pub fn push(&mut self, chunk: &str) -> Vec<String> {
        let mut ended = Vec::new();
        for ch in chunk.chars() {
            if self.cr {
                self.cr = false;
                if ch == '\n' {
                    ended.push(std::mem::take(&mut self.cur));
                    continue;
                }
                self.cur.clear();
            }
            if ch == '\r' {
                self.cr = true;
            } else if ch == '\n' {
                ended.push(std::mem::take(&mut self.cur));
            } else {
                self.cur.push(ch);
            }
        }
        let kept: Vec<String> = ended.into_iter().map(|l| l.trim_end().to_string()).filter(|l| !l.trim().is_empty()).collect();
        self.done.extend(kept.iter().cloned());
        if self.done.len() > self.max {
            let n = self.done.len() - self.max;
            self.done.drain(..n);
        }
        kept
    }

    /// The last `max` lines, with the open line last.
    pub fn lines(&self) -> Vec<String> {
        let mut all = self.done.clone();
        if !self.cur.trim().is_empty() {
            all.push(self.cur.trim_end().to_string());
        }
        let skip = all.len().saturating_sub(self.max);
        all.into_iter().skip(skip).map(|l| l.chars().take(200).collect()).collect()
    }

    pub fn last(&self) -> String {
        self.lines().last().map(|l| l.trim().to_string()).unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const I: Installs = Installs { opencode_install: "oc-install", omp_install: "omp-install", npm: "/n/npm", pi_pkg: "" };

    #[test]
    fn the_script_updates_the_packages_for_every_package_manager_and_adds_a_step_for_each_installed_agent() {
        let (script, labels) = update_script(&["claude", "codex"], &I);
        for pm in ["pacman -Syu", "dnf -y upgrade", "apt-get update", "full-upgrade"] {
            assert!(script.contains(pm), "{pm}");
        }
        assert!(script.contains("claude update"));
        assert!(script.contains("/n/npm install -g @openai/codex@latest"));
        assert!(!script.contains("oc-install") && !script.contains("omp-install"));
        assert!(labels.contains("Updating Claude Code") && labels.contains("Updating Codex"));
        assert!(!labels.contains("Updating OpenCode"));
        assert!(script.contains("exit 1"));
    }

    #[test]
    fn step_count_apt_has_two_steps_of_packages_the_others_one() {
        let (_, labels) = update_script(&["claude"], &I);
        assert_eq!(labels.len(), 4);
        assert_eq!(step_count(&labels, true), 3);
        assert_eq!(step_count(&labels, false), 2);
    }

    #[test]
    fn labels_in_counts_only_the_lines_that_are_labels() {
        let (_, labels) = update_script(&["claude"], &I);
        let l: Vec<String> = ["Updating Claude Code", "Hit:1 http://x", "  Upgrading the packages  "].iter().map(|s| s.to_string()).collect();
        assert_eq!(labels_in(&labels, &l), 2);
    }

    #[test]
    fn output_log_keeps_a_progress_bar_on_one_line() {
        let mut o = OutputLog::new(10);
        o.push("a\n#  10%\r##  50%\r###  100%\nb");
        assert_eq!(o.lines(), ["a", "###  100%", "b"]);
    }
}
