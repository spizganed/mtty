//! A faster node for the Linux system. Ubuntu and Debian build node with no startup snapshot, so each start compiles the
//! whole bootstrap: `node -e 0` takes 500-600 ms under fastroot, the official build 120-180 ms. Agents, their bridges and
//! hooks start node often. mttyd puts the official build of the same major version (same module ABI, so native addons
//! keep working) in /usr/local/lib/mtty-node, with a link in /usr/local/bin, which comes first in PATH.
//! The distribution's node stays installed: its packages (npm) need it, and removing the link undoes the change.

use anyhow::{Result, anyhow, bail};
use serde_json::Value;
use std::path::Path;
use std::process::Command;

const DIR: &str = "/usr/local/lib/mtty-node";
const BIN: &str = "/usr/local/bin";

fn run(cmd: &str, args: &[&str]) -> Result<String> {
    let out = Command::new(cmd).args(args).output().map_err(|e| anyhow!("{cmd}: {e}"))?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr);
        bail!("{}", err.trim().lines().last().unwrap_or(&format!("{cmd} failed")).to_string());
    }
    Ok(String::from_utf8_lossy(&out.stdout).into_owned())
}

/// The newest release of `major` in the nodejs.org index (an array of {version}).
pub fn newest_of(index: &Value, major: &str) -> Option<String> {
    let p = format!("v{major}.");
    index.as_array()?.iter().filter_map(|r| r.get("version").and_then(Value::as_str)).find(|v| v.starts_with(&p)).map(str::to_string)
}

/// The SHA-256 of `file` in a SHASUMS256.txt text.
pub fn sha_of(sums: &str, file: &str) -> Option<String> {
    let end = format!("  {file}");
    sums.lines().find(|l| l.trim().ends_with(&end)).and_then(|l| l.split_whitespace().next()).map(str::to_string)
}

/// Installs the official node once (`mark` holds the version in place). A failure is only logged; the next start tries again.
pub fn ensure(mark: &Path) -> Result<Option<String>> {
    // The system node tells whether it lacks the snapshot and runs on a CPU that nodejs.org builds for.
    let probe = run("node", &["-p", "process.config.variables.node_use_node_snapshot === false && ['arm64', 'x64'].includes(process.arch) ? process.versions.node.split('.')[0] + ' ' + process.arch : ''"])?;
    let probe = probe.trim();
    if probe.is_empty() {
        return Ok(None);
    }
    if mark.exists() && Path::new(DIR).join("bin/node").exists() {
        return Ok(None);
    }
    let (major, arch) = probe.split_once(' ').ok_or_else(|| anyhow!("bad node probe"))?;
    let index: Value = serde_json::from_str(&run("curl", &["-fsSL", "https://nodejs.org/dist/index.json"])?)?;
    let version = newest_of(&index, major).ok_or_else(|| anyhow!("no node {major} release on nodejs.org"))?;
    let file = format!("node-{version}-linux-{arch}.tar.xz");
    let base = format!("https://nodejs.org/dist/{version}");
    let sum = sha_of(&run("curl", &["-fsSL", &format!("{base}/SHASUMS256.txt")])?, &file).ok_or_else(|| anyhow!("no checksum for {file}"))?;
    let work = format!("/tmp/mtty-node-{}", std::process::id());
    let _ = std::fs::remove_dir_all(&work);
    std::fs::create_dir_all(&work)?;
    let result = (|| -> Result<String> {
        let tar = format!("{work}/{file}");
        run("curl", &["-fsSL", "-o", &tar, &format!("{base}/{file}")])?;
        let got = run("sha256sum", &[&tar])?;
        if got.split_whitespace().next() != Some(sum.as_str()) {
            bail!("checksum of {file} does not match");
        }
        // Only the program and its headers (node-gyp builds addons against them): npm comes from the system.
        let top = format!("node-{version}-linux-{arch}");
        run("tar", &["-xJf", &tar, "-C", &work, "--strip-components=1", &format!("{top}/bin/node"), &format!("{top}/include")])?;
        let next = format!("{DIR}.new");
        let _ = std::fs::remove_dir_all(&next);
        std::fs::create_dir_all(&next)?;
        std::fs::rename(format!("{work}/bin"), format!("{next}/bin"))?;
        std::fs::rename(format!("{work}/include"), format!("{next}/include"))?;
        run(&format!("{next}/bin/node"), &["-e", "0"])?; // it runs here, else the link does not change
        let _ = std::fs::remove_dir_all(DIR);
        std::fs::rename(&next, DIR)?;
        std::fs::create_dir_all(BIN)?;
        let link = format!("{BIN}/node");
        let _ = std::fs::remove_file(&link);
        std::os::unix::fs::symlink(format!("{DIR}/bin/node"), &link)?;
        std::fs::write(mark, &version)?;
        Ok(version)
    })();
    let _ = std::fs::remove_dir_all(&work);
    result.map(Some)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn picks_the_newest_of_the_major_and_its_sum() {
        let index = json!([{ "version": "v24.1.0" }, { "version": "v22.9.0" }, { "version": "v22.8.0" }]);
        assert_eq!(newest_of(&index, "22").as_deref(), Some("v22.9.0"));
        assert_eq!(newest_of(&index, "20"), None);
        let sums = "abc  node-v22.9.0-linux-arm64.tar.xz\ndef  node-v22.9.0-linux-x64.tar.xz\n";
        assert_eq!(sha_of(sums, "node-v22.9.0-linux-x64.tar.xz").as_deref(), Some("def"));
    }
}
