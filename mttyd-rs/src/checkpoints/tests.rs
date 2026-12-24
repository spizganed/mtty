use super::*;
use std::process::Command;

struct Repo {
    dir: PathBuf,
    top: PathBuf,
    p: Project,
}

impl Drop for Repo {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

fn user_git(top: &Path, args: &[&str]) -> String {
    let id = ["-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null"];
    let o = Command::new("git").args(id).args(args).current_dir(top).output().unwrap();
    assert!(o.status.success(), "git {args:?}: {}", String::from_utf8_lossy(&o.stderr));
    String::from_utf8_lossy(&o.stdout).into_owned()
}

/// A home with a project in it: a repo of the user with one commit, and an ignored file.
fn repo(name: &str) -> Repo {
    let dir = crate::settings::common::temp_dir(name).canonicalize().unwrap();
    let top = dir.join("projects/p");
    std::fs::create_dir_all(top.join("src")).unwrap();
    user_git(&top, &["init", "-q"]);
    put(&top, ".gitignore", "*.log\nbuild/\n");
    put(&top, ".gitattributes", "* text eol=crlf filter=lfs\n");
    put(&top, "a.txt", "one\n");
    put(&top, "src/b.txt", "bee\r\n");
    put(&top, "x.log", "log 1");
    user_git(&top, &["-c", "filter.lfs.clean=cat", "add", "."]);
    user_git(&top, &["commit", "-qm", "first"]);
    let p = Project::open(&dir, top.clone());
    Repo { dir, top, p }
}

fn put(top: &Path, name: &str, text: &str) {
    std::fs::create_dir_all(top.join(name).parent().unwrap()).unwrap();
    std::fs::write(top.join(name), text).unwrap();
}

impl Repo {
    fn put(&self, name: &str, text: &str) {
        put(&self.top, name, text);
    }
    fn text(&self, name: &str) -> Option<String> {
        std::fs::read_to_string(self.top.join(name)).ok()
    }
    async fn take(&self, at: u64) -> String {
        let (tree, left) = self.p.snapshot(b"").await.unwrap();
        self.p.keep(&tree, &left, at, "chat", "words").await.unwrap()
    }
}

#[tokio::test]
async fn a_rewind_sets_back_what_differs_and_undo_brings_it_back() {
    let r = repo("cp-rewind");
    std::os::unix::fs::symlink("a.txt", r.top.join("link")).unwrap();
    r.put("new before.txt", "not in git");
    let id = r.take(now_ms()).await;
    let keep = std::fs::metadata(r.top.join(".gitignore")).unwrap().modified().unwrap();

    r.put("a.txt", "two\n");
    std::fs::remove_file(r.top.join("src/b.txt")).unwrap();
    std::fs::remove_file(r.top.join("link")).unwrap();
    std::os::unix::fs::symlink("nowhere", r.top.join("link")).unwrap();
    r.put("made/after.txt", "after");
    r.put("x.log", "log 2");
    r.put("y.log", "new log");

    let (now, _, plan) = r.p.look(&id).await.unwrap();
    assert_eq!((plan.back, plan.change, plan.gone), (vec!["src/b.txt".to_string()], vec!["a.txt".to_string(), "link".into()], vec!["made/after.txt".to_string()]));
    let (undo, count) = r.p.restore(&id, Some(&now)).await.unwrap();
    assert_eq!(count, 4);
    assert_eq!(r.text("a.txt").as_deref(), Some("one\n"));
    assert_eq!(r.text("src/b.txt").as_deref(), Some("bee\r\n"), "the bytes come back as they were");
    assert_eq!(std::fs::read_link(r.top.join("link")).unwrap(), Path::new("a.txt"));
    assert!(!r.top.join("made").exists());
    assert_eq!((r.text("x.log").as_deref(), r.text("y.log").as_deref()), (Some("log 2"), Some("new log")), "ignored files stay");
    assert_eq!(r.text("new before.txt").as_deref(), Some("not in git"));
    assert_eq!(std::fs::metadata(r.top.join(".gitignore")).unwrap().modified().unwrap(), keep, "an equal file is not written");

    r.p.restore(&undo, None).await.unwrap();
    assert_eq!((r.text("a.txt").as_deref(), r.text("made/after.txt").as_deref(), r.text("src/b.txt")), (Some("two\n"), Some("after"), None));
    assert_eq!(std::fs::read_link(r.top.join("link")).unwrap(), Path::new("nowhere"));
}

#[tokio::test]
async fn the_repo_of_the_user_stays_as_it_is() {
    let r = repo("cp-own");
    r.put("a.txt", "staged\n");
    user_git(&r.top, &["-c", "filter.lfs.clean=cat", "add", "a.txt"]);
    r.put("a.txt", "work\n");
    // A hook of the user that leaves a mark when it runs.
    for h in ["post-checkout", "post-index-change", "reference-transaction"] {
        use std::os::unix::fs::PermissionsExt;
        let f = r.top.join(".git/hooks").join(h);
        put(&r.top, &format!(".git/hooks/{h}"), &format!("#!/bin/sh\ntouch {}/hook-ran\n", r.dir.display()));
        std::fs::set_permissions(f, std::fs::Permissions::from_mode(0o755)).unwrap();
    }
    fn all(d: &Path, out: &mut Vec<(PathBuf, Vec<u8>, std::time::SystemTime)>) {
        for n in crate::util::safe_list(d) {
            let f = d.join(n);
            if f.is_dir() { all(&f, out) } else { out.push((f.clone(), std::fs::read(&f).unwrap(), std::fs::metadata(&f).unwrap().modified().unwrap())) }
        }
        out.sort();
    }
    let (mut before, mut after) = (vec![], vec![]);
    all(&r.top.join(".git"), &mut before);
    let id = r.take(now_ms()).await;
    r.put("a.txt", "later\n");
    r.p.restore(&id, None).await.unwrap();
    all(&r.top.join(".git"), &mut after);
    assert!(before == after, "a file in .git changed");
    assert_eq!(r.text("a.txt").as_deref(), Some("work\n"));
    assert!(!r.dir.join("hook-ran").exists());
    // No identity in the store.
    let conf = std::fs::read_to_string(r.p.store.join("config")).unwrap();
    assert!(!conf.contains("user") && !conf.contains("email"), "{conf}");
}

#[tokio::test]
async fn what_a_checkpoint_leaves_out_is_never_removed() {
    let r = repo("cp-left");
    let big = std::fs::File::create(r.top.join("big.bin")).unwrap();
    big.set_len(MAX_FILE + 1).unwrap();
    r.put("sub/file.txt", "other repo");
    user_git(&r.top.join("sub"), &["init", "-q"]);
    r.put("x.log", "ignored now");
    r.put("build/out.txt", "ignored now");
    let id = r.take(now_ms()).await;
    let names = String::from_utf8(r.p.own(&["ls-tree", "-r", "--name-only", &format!("refs/cp/{id}")], b"").await.unwrap()).unwrap();
    assert_eq!(names.lines().collect::<Vec<_>>(), [".gitattributes", ".gitignore", "a.txt", "src/b.txt"]);
    // The agent makes the big file small and drops the ignore rules: these files were there, so they stay.
    r.put("big.bin", "small now");
    r.put(".gitignore", "");
    r.put("really new.txt", "x");
    let (.., plan) = r.p.look(&id).await.unwrap();
    assert_eq!(plan.gone, ["really new.txt"]);
    r.p.restore(&id, None).await.unwrap();
    assert_eq!((r.text("big.bin").as_deref(), r.text("x.log").as_deref(), r.text("build/out.txt").as_deref()), (Some("small now"), Some("ignored now"), Some("ignored now")));
    assert_eq!(r.text("sub/file.txt").as_deref(), Some("other repo"));
    assert_eq!(r.text("really new.txt"), None);
}

#[tokio::test]
async fn a_file_in_the_way_or_a_change_after_the_preview_stops_the_rewind() {
    let r = repo("cp-way");
    let id = r.take(now_ms()).await;
    let (now, ..) = r.p.look(&id).await.unwrap();
    r.put("a.txt", "changed since\n");
    assert!(r.p.restore(&id, Some(&now)).await.is_err());
    assert_eq!(r.text("a.txt").as_deref(), Some("changed since\n"));
    // The path holds a file that no checkpoint can keep.
    std::fs::File::create(r.top.join("a.txt")).unwrap().set_len(MAX_FILE + 1).unwrap();
    r.put("src/b.txt", "new");
    assert!(r.p.restore(&id, None).await.is_err());
    assert_eq!(std::fs::metadata(r.top.join("a.txt")).unwrap().len(), MAX_FILE + 1);
    assert_eq!(r.text("src/b.txt").as_deref(), Some("new"), "nothing changed at all");
}

#[tokio::test]
async fn a_folder_becomes_a_file_and_back() {
    let r = repo("cp-kind");
    let id = r.take(now_ms()).await;
    std::fs::remove_dir_all(r.top.join("src")).unwrap();
    r.put("src", "a file now");
    let (undo, _) = r.p.restore(&id, None).await.unwrap();
    assert_eq!(r.text("src/b.txt").as_deref(), Some("bee\r\n"));
    r.p.restore(&undo, None).await.unwrap();
    assert_eq!(r.text("src").as_deref(), Some("a file now"));
    // A link to a folder outside in the place of the folder: nothing is written behind it.
    std::fs::remove_file(r.top.join("src")).unwrap();
    std::fs::create_dir_all(r.dir.join("outside")).unwrap();
    std::os::unix::fs::symlink(r.dir.join("outside"), r.top.join("src")).unwrap();
    r.p.restore(&id, None).await.unwrap();
    assert_eq!(r.text("src/b.txt").as_deref(), Some("bee\r\n"));
    assert!(!r.dir.join("outside/b.txt").exists());
}

#[tokio::test]
async fn the_newest_30_stay_and_none_older_than_14_days() {
    let r = repo("cp-prune");
    let now = now_ms();
    let old = r.take(now - KEEP_MS - 1000).await;
    assert!(!r.p.has(&old));
    let first = r.take(now).await;
    let (tree, left) = r.p.snapshot(b"").await.unwrap();
    for i in 1..=KEEP as u64 {
        r.p.keep(&tree, &left, now + i, "chat", "words").await.unwrap();
    }
    assert!(!r.p.has(&first));
    let refs = String::from_utf8(r.p.own(&["for-each-ref", "refs/cp"], b"").await.unwrap()).unwrap();
    assert_eq!((refs.lines().count(), r.p.list.lock_ok().len(), std::fs::read_dir(r.p.store.join("mtty-left")).unwrap().count()), (KEEP, KEEP, KEEP));
    // The list comes back after a restart, and the objects of a dropped checkpoint go with the daily clean.
    r.put("a.txt", "only in one checkpoint\n");
    let (gone, _) = r.p.snapshot(b"").await.unwrap();
    r.put("a.txt", "one\n");
    r.take(now + 100).await;
    assert!(r.p.own(&["cat-file", "-e", &gone], b"").await.is_ok());
    let again = Project::open(&r.dir, r.top.clone());
    assert_eq!(*again.list.lock_ok(), *r.p.list.lock_ok());
    again.prune(now + DAY_MS + 1000).await.unwrap();
    assert!(r.p.own(&["cat-file", "-e", &gone], b"").await.is_err());
    // A store with only old checkpoints goes.
    clean(&again, now + 2 * KEEP_MS).await.unwrap();
    assert!(!again.store.exists());
    r.take(now).await;
}

#[test]
fn only_a_folder_in_a_repo_of_the_user_has_checkpoints() {
    let d = crate::settings::common::temp_dir("cp-top").canonicalize().unwrap();
    std::fs::create_dir_all(d.join("projects/p/.git")).unwrap();
    std::fs::create_dir_all(d.join("projects/p/deep")).unwrap();
    std::fs::create_dir_all(d.join("notes")).unwrap();
    assert_eq!(top_of(&d, &d.join("projects/p/deep")), Some(d.join("projects/p")));
    assert_eq!(top_of(&d, &d.join("notes")), None);
    std::fs::create_dir_all(d.join(".git")).unwrap();
    assert_eq!(top_of(&d, &d.join("notes")), None, "a repo of the whole home does not count");
    let _ = std::fs::remove_dir_all(&d);
}

#[test]
fn a_user_item_gets_the_checkpoint_before_it() {
    let rec = |id: &str, at: u64, chat: &str, text: &str| Record { id: id.into(), at, chat: chat.into(), text: text.into() };
    let list = [rec("a", 100_000, "c", "go on"), rec("b", 200_000, "c", "go on"), rec("u", 210_000, "", ""), rec("x", 220_000, "other", "fix it"), rec("late", 900_000, "c", "old words")];
    let item = |id: &str, text: &str, ts: i64| (id.to_string(), text.to_string(), ts);
    let users = [item("1", "go on", 100_200), item("2", "go on", 200_300), item("3", "fix it", 220_100), item("4", "old words", 1000)];
    assert_eq!(Value::Object(marks(&list, &["c", "w"], &users)), json!({ "1": "a", "2": "b" }));
    assert_eq!(Value::Object(marks(&list[1..], &["c"], &users)), json!({ "2": "b" }), "an item before its checkpoint gets none");
}

#[test]
fn the_note_for_the_agent_stays_out_of_the_chat() {
    let t = with_note("Fix the build");
    assert!(t.contains("set the files of this project back"));
    assert_eq!(without_note(&t).as_deref(), Some("Fix the build"));
    assert_eq!(without_note("Fix the build"), None);
}

#[test]
fn a_rewind_waits_for_every_agent_in_the_folder() {
    let d = crate::settings::common::temp_dir("cp-busy").canonicalize().unwrap();
    std::fs::create_dir_all(d.join("p/sub")).unwrap();
    std::fs::create_dir_all(d.join("q")).unwrap();
    let row = |name: &str, dir: &str, busy: bool, helpers: u64| json!({ "name": name, "path": d.join(dir), "busy": busy, "helpers": helpers });
    let top = d.join("p");
    assert!(works_in(&[row("a", "p/sub", true, 0)], &top, None));
    assert!(!works_in(&[row("a", "p/sub", true, 0)], &top, Some("a")));
    assert!(works_in(&[row("a", "p", false, 1)], &top, Some("a")), "a helper works after the turn");
    assert!(!works_in(&[row("a", "q", true, 0), row("b", "p", false, 0)], &top, None));
    let _ = std::fs::remove_dir_all(&d);
}

/// A chat-only run with a pipe: the message goes in at once, and its checkpoint is there with it.
#[tokio::test]
async fn a_message_gets_a_checkpoint_before_it_goes_in() {
    let r = repo("cp-before");
    let hub = Hub::for_test(&r.dir);
    let sf = r.dir.join("s.codex.json");
    std::fs::write(crate::chat::side(&sf, "headless"), "{}").unwrap();
    {
        let mut g = lock(&hub);
        g.rows.insert("s".into(), crate::chat::RowInfo { window: "codex".into(), cwd: r.top.display().to_string(), created: 7 });
        g.run_for(&sf).unwrap();
    }
    let items = [("u1".to_string(), "do it".to_string(), now_ms() as i64 + 100)];
    let marks = |hub: &Hub| hub.chat.checkpoints.marks(&r.dir, &r.top, &["s.codex.7"], &items);
    drop(before(&hub, "s", &sf, "a note of mttyd", false).await.unwrap());
    lock(&hub).prefs = json!({ "checkpoints": false });
    drop(before(&hub, "s", &sf, "do it", true).await.unwrap());
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert!(marks(&hub).is_empty());
    lock(&hub).prefs = json!({});
    let start = std::time::Instant::now();
    let gate = before(&hub, "s", &sf, "do it", true).await.unwrap();
    assert!(start.elapsed() < Duration::from_millis(1000), "{:?}", start.elapsed());
    for _ in 0..50 {
        if !marks(&hub).is_empty() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    let id = marks(&hub)["u1"].as_str().unwrap().to_string();
    let look = json!({ "t": "rewind-look", "id": id });
    assert!(handle(&hub, "s", &look).await.unwrap_err().to_string().starts_with("Wait until"), "the message is on its way");
    drop(gate);
    r.put("a.txt", "two\n");
    let seen = handle(&hub, "s", &look).await.unwrap();
    assert_eq!((&seen["change"], &seen["gone"]["count"]), (&json!({ "count": 1, "names": ["a.txt"] }), &json!(0)));
    let done = handle(&hub, "s", &json!({ "t": "rewind", "id": id, "now": seen["now"] })).await.unwrap();
    assert_eq!((r.text("a.txt").as_deref(), &done["count"]), (Some("one\n"), &json!(1)));
    assert_eq!(lock(&hub).durable.get("rewound", "s"), Some(&done["undo"]), "the agent hears of it");
    handle(&hub, "s", &json!({ "t": "rewind", "id": done["undo"] })).await.unwrap();
    assert_eq!(r.text("a.txt").as_deref(), Some("two\n"));
    assert!(!lock(&hub).durable.has("rewound", "s"), "nothing to tell after an undo");
    assert_eq!(handle(&hub, "s", &json!({ "t": "rewind-look", "id": "none" })).await.unwrap_err().to_string(), "This checkpoint is gone.");
}

#[test]
fn the_checkpoint_before_the_first_message_moves_to_the_conversation_id() {
    let rec = |chat: &str| Record { id: format!("1-{chat}"), at: 1, chat: chat.into(), text: if chat.is_empty() { String::new() } else { "do it".into() } };
    let mut list = vec![rec("start-uuid"), rec("other-chat"), rec("")];
    // No conversation id yet: nothing moves.
    assert!(!adopt(&mut list, &["", "window", "start-uuid"]));
    let keys = ["ses_1", "window", "start-uuid"];
    let users = [("m1".to_string(), "do it".to_string(), 2i64)];
    assert_eq!(marks(&list, &keys, &users)["m1"], "1-start-uuid");
    assert!(adopt(&mut list, &keys) && !adopt(&mut list, &keys));
    assert_eq!(list.iter().map(|r| r.chat.as_str()).collect::<Vec<_>>(), ["ses_1", "other-chat", ""]);
    // A new window of the same chat knows only the conversation id.
    assert_eq!(marks(&list, &["ses_1", "window-2", ""], &users)["m1"], "1-start-uuid");
}
