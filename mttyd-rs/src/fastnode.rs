//! A faster node for the Linux system. Ubuntu and Debian build node with no startup snapshot, so each start compiles the
//! whole bootstrap: `node -e 0` takes 500-600 ms under fastroot, the official build 120-180 ms. Agents, their bridges and
//! hooks start node often. mttyd puts the official build of the same major version (same module ABI, so native addons
//! keep working) in /usr/local/lib/mtty-node-<version>, with a link in /usr/local/bin, which comes first in PATH.
//! The link changes with one rename, so it never dangles; older versions are removed after that.
//! The distribution's node stays installed: its packages (npm) need it, and removing the link undoes the change.

use anyhow::{Result, anyhow, bail};
use serde_json::Value;
use std::path::Path;
use std::process::Command;

const LIB: &str = "/usr/local/lib";
const PREFIX: &str = "mtty-node-";
/// The folder of an older build, before the version went into the name.
const LEGACY_DIR: &str = "/usr/local/lib/mtty-node";
const BIN: &str = "/usr/local/bin";
const SYSTEM_NODE: &str = "/usr/bin/node";

fn run(cmd: &str, args: &[&str]) -> Result<String> {
    // A dead mobile link must not hold the job for ever.
    let limits: &[&str] = if cmd == "curl" { &["--connect-timeout", "15", "--speed-limit", "1000", "--speed-time", "60"] } else { &[] };
    let out = Command::new(cmd).args(limits).args(args).output().map_err(|e| anyhow!("{cmd}: {e}"))?;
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

/// Removes the other `mtty-node-*` folders and the legacy one. `keep` is the folder in use, `old` the one before it: a program
/// that runs from it can still start itself again.
fn prune(keep: &str, old: Option<&Path>) {
    if old != Some(Path::new(LEGACY_DIR)) {
        let _ = std::fs::remove_dir_all(LEGACY_DIR);
    }
    let Ok(rd) = std::fs::read_dir(LIB) else { return };
    for e in rd.flatten() {
        let p = e.path();
        if e.file_name().to_string_lossy().starts_with(PREFIX) && p != Path::new(keep) && old != Some(p.as_path()) {
            let _ = std::fs::remove_dir_all(p);
        }
    }
}

/// Installs the official node and looks for a newer one each week (`mark` holds the version in place). A failure is only logged; the next start tries again.
pub fn ensure(mark: &Path) -> Result<Option<String>> {
    use std::os::unix::fs::MetadataExt;
    // The system node tells whether it lacks the snapshot and runs on a CPU that nodejs.org builds for.
    // Not `node` of PATH: that is our own link, which has the snapshot.
    let Ok(sys_meta) = std::fs::metadata(SYSTEM_NODE) else {
        return Ok(None);
    };
    let sys_stamp = format!("{}:{}:{}", sys_meta.mtime(), sys_meta.mtime_nsec(), sys_meta.len());
    let mark_raw = std::fs::read_to_string(mark).ok();
    let mut mark_lines = mark_raw.as_deref().map(str::lines);
    let have = mark_lines
        .as_mut()
        .and_then(|it| it.next())
        .map(|v| v.trim().to_string())
        .filter(|v| !v.is_empty() && Path::new(&format!("{LIB}/{PREFIX}{v}")).join("bin/node").exists());
    let have_stamp = mark_lines.and_then(|mut it| it.next()).map(str::trim);
    let fresh = mark.metadata().and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok()).is_some_and(|d| d.as_secs() < 7 * 86400);
    // Fast path: if mark is fresh, /usr/bin/node (mtime, size) is unchanged, and our fast node exists, skip booting slow /usr/bin/node.
    if fresh && have.is_some() && have_stamp == Some(sys_stamp.as_str()) {
        return Ok(None);
    }
    let probe = run(SYSTEM_NODE, &["-p", "process.config.variables.node_use_node_snapshot === false && ['arm64', 'x64'].includes(process.arch) ? process.versions.node.split('.')[0] + ' ' + process.arch : ''"])?;
    let probe = probe.trim();
    if probe.is_empty() {
        return Ok(None);
    }
    let (major, arch) = probe.split_once(' ').ok_or_else(|| anyhow!("bad node probe"))?;
    let mark_body = |v: &str| format!("{v}\n{sys_stamp}\n");
    // A system upgrade to another major does not wait for the week.
    if fresh && have.as_deref().is_some_and(|v| v.starts_with(&format!("v{major}."))) {
        let _ = std::fs::write(mark, mark_body(have.as_deref().unwrap()));
        return Ok(None);
    }
    let index: Value = serde_json::from_str(&run("curl", &["-fsSL", "https://nodejs.org/dist/index.json"])?)?;
    let version = newest_of(&index, major).ok_or_else(|| anyhow!("no node {major} release on nodejs.org"))?;
    if have.as_deref() == Some(version.as_str()) {
        std::fs::write(mark, mark_body(&version))?; // the look counts for a week
        return Ok(None);
    }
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
        let dir = format!("{LIB}/{PREFIX}{version}");
        let next = format!("{dir}.new");
        let _ = std::fs::remove_dir_all(&next);
        std::fs::create_dir_all(&next)?;
        std::fs::rename(format!("{work}/bin"), format!("{next}/bin"))?;
        std::fs::rename(format!("{work}/include"), format!("{next}/include"))?;
        run(&format!("{next}/bin/node"), &["-e", "0"])?; // it runs here, else the link does not change
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::rename(&next, &dir)?;
        std::fs::create_dir_all(BIN)?;
        // <folder>/bin/node of the link so far.
        let old = std::fs::read_link(format!("{BIN}/node")).ok().and_then(|p| p.parent()?.parent().map(Path::to_path_buf));
        // A new link beside the old one, then one rename over it: `node` always resolves.
        let tmp_link = format!("{BIN}/.node.tmp.{}", std::process::id());
        let _ = std::fs::remove_file(&tmp_link);
        std::os::unix::fs::symlink(format!("{dir}/bin/node"), &tmp_link)?;
        if let Err(e) = std::fs::rename(&tmp_link, format!("{BIN}/node")) {
            let _ = std::fs::remove_file(&tmp_link);
            return Err(e.into());
        }
        std::fs::write(mark, mark_body(&version))?;
        prune(&dir, old.as_deref());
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
