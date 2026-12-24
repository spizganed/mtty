//! Workspaces: folders that hold a git repo, saved in a list. A chat starts in one. This file has the list and the branch
//! work. mod.rs has the messages. Port of workspaces.js.

use super::common::{RunOpts, run, to_json_indent};
use super::skills::normalize;
use crate::util::LockExt;
use anyhow::{Context, Result, anyhow, bail};
use serde_json::{Value, json};
use std::path::Path;
use std::time::Duration;

async fn git(cwd: &str, args: &[&str]) -> Result<String> {
    git_within(Duration::from_secs(30), cwd, args).await
}

/// For a checkout: a big repo takes minutes, and a kill leaves a half tree and `.git/index.lock`.
const CHECKOUT: Duration = Duration::from_secs(15 * 60);

async fn git_within(limit: Duration, cwd: &str, args: &[&str]) -> Result<String> {
    let mut a = vec!["-C", cwd];
    a.extend_from_slice(args);
    Ok(run("git", &a, RunOpts { timeout: Some(limit), ..Default::default() }).await?.trim().to_string())
}

fn is_dir(p: &str) -> bool {
    Path::new(p).is_dir()
}

/// The saved folders that still exist. A bad file gives an empty list.
pub fn load_workspaces(file: &Path) -> Vec<String> {
    match crate::util::read_json(file) {
        Value::Array(l) => l.iter().filter_map(Value::as_str).filter(|p| is_dir(p)).map(str::to_string).collect(),
        _ => vec![],
    }
}

pub fn save_workspaces(file: &Path, list: &[String]) -> Result<()> {
    let mut seen: Vec<&String> = Vec::new();
    for p in list {
        if !seen.contains(&p) {
            seen.push(p);
        }
    }
    crate::util::write_atomic(file, to_json_indent(&seen, 1).as_bytes())?;
    Ok(())
}

/// One change at a time. A file that does not parse stays as it is: the user can mend it.
fn edit_workspaces(file: &Path, f: impl FnOnce(&mut Vec<String>)) -> Result<Vec<String>> {
    static ONE: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _one = ONE.lock_ok();
    if let Some(b) = crate::util::read_user_file(file)? {
        serde_json::from_slice::<Vec<Value>>(&b).with_context(|| file.display().to_string())?;
    }
    let mut list = load_workspaces(file);
    f(&mut list);
    save_workspaces(file, &list)?;
    Ok(list)
}

/// Adds `path` to the saved list. The path must be a folder. Returns the new list.
pub fn add_workspace(file: &Path, path: &str) -> Result<Vec<String>> {
    let full = normalize(path);
    if !is_dir(&full) {
        bail!("{path} is not a folder");
    }
    edit_workspaces(file, |list| {
        if !list.contains(&full) {
            list.push(full);
        }
    })
}

pub fn remove_workspace(file: &Path, path: &str) -> Result<Vec<String>> {
    let full = normalize(path);
    edit_workspaces(file, |list| list.retain(|p| *p != full))
}

fn dirname(p: &str) -> String {
    match p.rfind('/') {
        Some(0) => "/".into(),
        Some(i) => p[..i].to_string(),
        None => ".".into(),
    }
}

/// The repos below `home`, three levels deep, that the list and `skip` do not hold yet.
pub async fn find_repos(home: &str, known: &[String], skip: &[String]) -> Vec<String> {
    let args = ["-maxdepth", "4", "-name", ".git", "-type", "d", "-not", "-path", "*/node_modules/*", "-not", "-path", "*/.cache/*", "-not", "-path", "*/.local/*", "-not", "-path", "*/.npm/*"];
    let mut a = vec![home];
    a.extend_from_slice(&args);
    // find exits 1 when it cannot read a folder, but its list is still right.
    let out = match tokio::time::timeout(Duration::from_secs(60), tokio::process::Command::new("find").args(&a).output()).await {
        Ok(Ok(o)) => String::from_utf8_lossy(&o.stdout).into_owned(),
        _ => String::new(),
    };
    let mut list: Vec<String> = out.lines().filter(|l| !l.is_empty()).map(dirname).filter(|p| !known.contains(p) && !skip.iter().any(|s| dirname(p) == *s)).collect();
    list.sort();
    list
}

/// The local branches of the repo at `path`, the one that is checked out, and whether it has changes.
pub async fn branch_info(path: &str) -> Result<Value> {
    // symbolic-ref also works in a repo with no commit yet (rev-parse HEAD fails there).
    let current = match git(path, &["symbolic-ref", "--short", "HEAD"]).await {
        Ok(c) => c,
        Err(_) => git(path, &["rev-parse", "--abbrev-ref", "HEAD"]).await?,
    };
    let list: Vec<String> = git(path, &["for-each-ref", "--format=%(refname:short)", "--sort=-committerdate", "refs/heads"]).await?.lines().filter(|l| !l.is_empty()).map(str::to_string).collect();
    // No .git/index.lock while the user commits.
    let dirty = !git(path, &["--no-optional-locks", "status", "--porcelain"]).await?.is_empty();
    Ok(json!({ "current": current, "list": list, "dirty": dirty }))
}

fn slug(s: &str) -> String {
    let mut out = String::new();
    let mut in_run = false;
    for c in s.chars() {
        if c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '-') {
            out.push(c);
            in_run = false;
        } else if !in_run {
            out.push('-');
            in_run = true;
        }
    }
    out
}

/// Makes `branch` ready for a chat. Mode "checkout" switches the folder (changes that do not conflict stay). Mode "worktree"
/// makes a worktree under `wt_root` on a new branch that starts at `branch`: git does not allow one branch in two folders.
/// Returns the folder the chat uses.
pub async fn use_branch(path: &str, branch: &str, mode: &str, wt_root: &str) -> Result<String> {
    // Only the ref is needed: no working-tree scan.
    if git(path, &["rev-parse", "--verify", "--quiet", &format!("refs/heads/{branch}")]).await.is_err() {
        bail!("no branch {branch}");
    }
    if mode == "checkout" {
        git_within(CHECKOUT, path, &["checkout", branch]).await?;
        return Ok(path.to_string());
    }
    if mode != "worktree" {
        bail!("mode is checkout or worktree");
    }
    std::fs::create_dir_all(wt_root)?;
    let base = format!("{}-{}", path.trim_end_matches('/').rsplit('/').next().unwrap_or(""), slug(branch));
    for n in 1..100 {
        let dir = format!("{wt_root}/{}", if n == 1 { base.clone() } else { format!("{base}-{n}") });
        if Path::new(&dir).exists() {
            continue;
        }
        let name = if n == 1 { format!("{}-wt", slug(branch)) } else { format!("{}-wt{n}", slug(branch)) };
        // A branch of an earlier worktree can outlive its folder: take the next number.
        if git(path, &["rev-parse", "--verify", "--quiet", &format!("refs/heads/{name}")]).await.is_ok() {
            continue;
        }
        git_within(CHECKOUT, path, &["worktree", "add", "-b", &name, &dir, branch]).await?;
        return Ok(dir);
    }
    Err(anyhow!("too many worktrees"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::common::temp_dir;
    use std::fs;
    use std::process::Command;

    fn sh(cwd: &Path, args: &[&str]) {
        let mut a = vec!["-C", cwd.to_str().unwrap(), "-c", "user.name=t", "-c", "user.email=t@t"];
        a.extend_from_slice(args);
        let out = Command::new("git")
            .env("GIT_CONFIG_NOSYSTEM", "1")
            .env("GIT_CONFIG_GLOBAL", "/dev/null")
            .args(&a)
            .output()
            .unwrap();
        assert!(out.status.success(), "git {args:?}");
    }
    fn repo() -> std::path::PathBuf {
        let d = temp_dir("ws");
        sh(&d, &["init", "-q", "-b", "main"]);
        fs::write(d.join("a"), "1").unwrap();
        sh(&d, &["add", "."]);
        sh(&d, &["commit", "-qm", "one"]);
        sh(&d, &["branch", "dev"]);
        d
    }

    #[test]
    fn the_saved_list_adds_dedupes_removes_and_drops_a_folder_that_is_gone() {
        let d = repo();
        let file = temp_dir("wl").join("workspaces.json");
        let ds = d.display().to_string();
        add_workspace(&file, &ds).unwrap();
        add_workspace(&file, &ds).unwrap();
        assert_eq!(load_workspaces(&file), [ds.clone()]);
        assert!(add_workspace(&file, &d.join("nope").display().to_string()).is_err());
        assert!(remove_workspace(&file, &ds).unwrap().is_empty());
        assert!(load_workspaces(&d.join("missing.json")).is_empty());
        std::fs::write(&file, "[\"/a\",]").unwrap();
        assert!(add_workspace(&file, &ds).is_err());
        assert_eq!(std::fs::read_to_string(&file).unwrap(), "[\"/a\",]");
    }

    #[tokio::test]
    async fn branch_info_shows_the_branch_the_list_and_a_dirty_tree() {
        let d = repo();
        let ds = d.display().to_string();
        let i = branch_info(&ds).await.unwrap();
        let mut l: Vec<String> = i["list"].as_array().unwrap().iter().map(|x| x.as_str().unwrap().to_string()).collect();
        l.sort();
        assert_eq!((i["current"].as_str(), l, i["dirty"].as_bool()), (Some("main"), vec!["dev".to_string(), "main".to_string()], Some(false)));
        fs::write(d.join("a"), "2").unwrap();
        assert_eq!(branch_info(&ds).await.unwrap()["dirty"], true);
    }

    #[tokio::test]
    async fn use_branch_checks_out_and_makes_a_worktree_on_a_new_branch() {
        let d = repo();
        let ds = d.display().to_string();
        assert_eq!(use_branch(&ds, "dev", "checkout", "").await.unwrap(), ds);
        assert_eq!(branch_info(&ds).await.unwrap()["current"], "dev");
        let root = temp_dir("wt").display().to_string();
        let wt = use_branch(&ds, "dev", "worktree", &root).await.unwrap();
        assert!(Path::new(&wt).join("a").exists());
        assert!(branch_info(&wt).await.unwrap()["current"].as_str().unwrap().starts_with("dev-wt"));
        let wt2 = use_branch(&ds, "dev", "worktree", &root).await.unwrap();
        assert_ne!(wt, wt2);
        assert!(use_branch(&ds, "nope", "checkout", "").await.is_err());
    }

    #[tokio::test]
    async fn find_repos_lists_repos_that_are_not_known() {
        let d = repo();
        let home = d.parent().unwrap().display().to_string();
        let ds = d.display().to_string();
        assert!(find_repos(&home, &[], &[]).await.contains(&ds));
        assert!(!find_repos(&home, &[ds.clone()], &[]).await.contains(&ds));
    }

    #[tokio::test]
    async fn branch_info_works_in_a_repo_with_no_commit() {
        let dir = temp_dir("wsempty");
        sh(&dir, &["init", "-q", "-b", "main"]);
        assert_eq!(branch_info(&dir.display().to_string()).await.unwrap(), json!({ "current": "main", "list": [], "dirty": false }));
    }
}
