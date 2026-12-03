//! mtty-help: the guides of mtty for agents. With no topic it lists the topics; `mtty-help <topic>` prints one.
//! The topics are the files help/<topic>.md in the mttyd folder ($MTTYD_DIR). The first line of each is
//! "# <topic>: <summary>". Port of mtty-help.mjs.

use std::io::Write;

pub fn run(args: &[String]) -> i32 {
    let dir = crate::delegates::engine::mttyd_dir().join("help");
    let mut topics: Vec<String> = match std::fs::read_dir(&dir) {
        Ok(d) => d.filter_map(|e| e.ok()).filter_map(|e| e.file_name().to_string_lossy().strip_suffix(".md").map(String::from)).collect(),
        Err(e) => {
            eprintln!("mtty-help: cannot read {}: {e}", dir.display());
            return 1;
        }
    };
    topics.sort();
    let topic = args.first().map(|t| t.to_lowercase()).unwrap_or_default();
    if topic.is_empty() {
        println!("mtty-help <topic> prints a guide. Topics:");
        for t in &topics {
            let text = std::fs::read_to_string(dir.join(format!("{t}.md"))).unwrap_or_default();
            let first = text.split('\n').next().unwrap_or("");
            // `replace(/^#\s*/, '')`
            println!("  {}", first.strip_prefix('#').map(str::trim_start).unwrap_or(first));
        }
        return 0;
    }
    let ok_name = topic.bytes().all(|b| b.is_ascii_lowercase() || b == b'-');
    if ok_name && dir.join(format!("{topic}.md")).exists() {
        let text = std::fs::read(dir.join(format!("{topic}.md"))).unwrap_or_default();
        let _ = std::io::stdout().write_all(&text);
        return 0;
    }
    eprintln!("mtty-help: no topic \"{topic}\". Topics: {}", topics.join(", "));
    1
}
