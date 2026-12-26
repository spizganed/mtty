//! The commands for agents and the user, as subcommands of this one binary: `mttyd <name> ...` or a link named
//! `mtty-<name>`. Port of mtty-api.mjs (with its stdio MCP mode), mtty-delegate.mjs, mtty-svc.mjs, mtty-screen.mjs,
//! mtty-run.mjs, mtty-help.mjs, mtty-browser.mjs and mtty-systemctl.mjs.
//! Owner: the CLI worker.

mod api;
mod browser;
mod delegate;
mod help;
mod helperguard;
mod net;
mod phone_tools;
mod run;
mod screen;
mod svc;
mod systemctl;

/// The subcommand that `argv` names, if any: `mtty-svc ...` (by the link name) or `mttyd svc ...`.
pub fn which(argv: &[String]) -> Option<(String, Vec<String>)> {
    let base = argv.first().map(|a| a.rsplit('/').next().unwrap_or(a).to_string()).unwrap_or_default();
    if let Some(name) = base.strip_prefix("mtty-") {
        return Some((name.to_string(), argv[1..].to_vec()));
    }
    // The links of the systemd stand-ins: /usr/local/bin/systemctl and /usr/local/bin/journalctl.
    if matches!(base.as_str(), "systemctl" | "journalctl") {
        return Some((base, argv[1..].to_vec()));
    }
    let sub = argv.get(1)?;
    if sub.starts_with('-') {
        return None;
    }
    Some((sub.clone(), argv[2..].to_vec()))
}

/// Runs a subcommand. Returns the exit code. An unknown name prints the list and returns 2.
pub fn run(name: &str, args: &[String]) -> i32 {
    // The commands that only print end quietly in a closed pipe (`| head`), as other tools do: `println!` would panic.
    // Not the bridges and not `delegate`: they write to a child that can end first.
    if matches!(name, "svc" | "screen" | "run" | "help" | "systemctl" | "journalctl") {
        unsafe { libc::signal(libc::SIGPIPE, libc::SIG_DFL) };
    }
    match name {
        "acp-bridge" => crate::acp_bridge::run(args),
        "pi-bridge" => crate::pi_bridge::run(args),
        "api" => api::run(args),
        "delegate" => delegate::run(args),
        "helper-guard" => helperguard::run(),
        "svc" => svc::run(args),
        "screen" => screen::run(args),
        "run" => run::run(args),
        "help" => help::run(args),
        "browser" => browser::run(args),
        "systemctl" | "journalctl" => systemctl::run(name, args),
        _ => {
            eprintln!("mttyd: unknown command {name}. Commands: api, delegate, helper-guard, svc, screen, run, help, browser, systemctl, journalctl, acp-bridge, pi-bridge");
            let _ = args;
            2
        }
    }
}
