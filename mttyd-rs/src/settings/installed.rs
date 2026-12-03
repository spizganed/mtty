//! Whether an agent is installed, checked in this process with no child process. Port of installed.js.

use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};

#[derive(Default)]
pub struct Probe {
    pub exe: Vec<PathBuf>,
    pub dir: Option<PathBuf>,
    pub cmd: Option<&'static str>,
}

fn runs(f: &Path) -> bool {
    use std::os::unix::ffi::OsStrExt;
    let Ok(c) = std::ffi::CString::new(f.as_os_str().as_bytes()) else { return false };
    let ok = unsafe { libc::access(c.as_ptr(), libc::X_OK) } == 0;
    ok && std::fs::metadata(f).map(|m| m.is_file() && m.permissions().mode() & 0o111 != 0).unwrap_or(false)
}

/// An agent is installed when one of its programs (`exe`) is an executable file, its npm folder (`dir`) is there, or its
/// command (`cmd`) is a program on `path`. Checked in this process: a `sh -c test` for each agent cost a spawn each.
pub fn agent_installed(p: &Probe, path: &str) -> bool {
    if p.exe.iter().any(|f| runs(f)) {
        return true;
    }
    if p.dir.as_ref().is_some_and(|d| std::fs::metadata(d).map(|m| m.is_dir()).unwrap_or(false)) {
        return true;
    }
    p.cmd.is_some_and(|c| path.split(':').any(|d| !d.is_empty() && runs(&Path::new(d).join(c))))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::common::temp_dir;
    use std::fs;

    #[test]
    fn an_executable_program_an_npm_folder_or_a_command_on_path_and_nothing_else() {
        let d = temp_dir("inst");
        let (bin, prog, plain) = (d.join("bin"), d.join("bin/agent"), d.join("bin/notes"));
        fs::create_dir(&bin).unwrap();
        fs::write(&prog, "#!/bin/sh\n").unwrap();
        fs::set_permissions(&prog, fs::Permissions::from_mode(0o755)).unwrap();
        fs::write(&plain, "x").unwrap();
        fs::set_permissions(&plain, fs::Permissions::from_mode(0o644)).unwrap();
        let probe = |exe: Vec<PathBuf>, dir: Option<PathBuf>, cmd| Probe { exe, dir, cmd };
        assert!(agent_installed(&probe(vec![prog.clone()], None, None), ""));
        assert!(!agent_installed(&probe(vec![plain.clone()], None, None), ""), "a file that does not run");
        assert!(!agent_installed(&probe(vec![bin.clone()], None, None), ""), "a folder is no program");
        assert!(agent_installed(&probe(vec![], Some(bin.clone()), None), ""));
        assert!(!agent_installed(&probe(vec![], Some(prog.clone()), None), ""), "a file is no npm folder");
        assert!(agent_installed(&probe(vec![], None, Some("agent")), &format!("/nowhere:{}", bin.display())));
        assert!(!agent_installed(&probe(vec![], None, Some("notes")), &bin.display().to_string()));
        assert!(!agent_installed(&probe(vec![d.join("gone")], None, Some("gone")), &bin.display().to_string()));
        assert!(!agent_installed(&Probe::default(), &bin.display().to_string()));
    }
}
