//! The ACP bridge: runs an agent over the Agent Client Protocol (JSON-RPC on stdio) and speaks the stream of `claude -p`
//! (stream-json) to mttyd on FIFOs, as acp-bridge.mjs does. Port of acp-bridge.mjs, agy.js and the presets table.
//! Owner: the ACP worker. Run as `mttyd acp-bridge <args of acp-bridge.mjs>`.
//!
//! Layout: `bridge` the runtime (the agent process, the state, the turn), `pure` the pure functions of acp-bridge.mjs, `agy` the
//! Antigravity transcript, usage and subagent files (agy.js, agy-subagents.js), `presets` the table of agents (ACP_AGENTS) and
//! the command of an agent, `jsx` the JavaScript behaviors that the port keeps.
//!
//! Env: MTTY_ACP_AGENT (the kind: a key of ACP_AGENTS, default antigravity), MTTY_AGY_MODEL (a model id), MTTY_AGY_MODE (bypass:
//! allow every action; acceptEdits, plan, auto: that mode of the agent, if it has it), MTTY_AGY_EFFORT (a thinking level),
//! MTTY_AGY_COMMAND and MTTY_AGY_ARGS (the program and its arguments instead of the ones of the row), MTTY_AGY_RESUME (a session
//! id: session/load continues it), MTTY_AGY_MODELS (a file: the bridge writes the model list there), MTTY_AGY_MCP (an MCP config
//! file: its servers go to each session), MTTY_AGY_NOTES_ONLY=1 (the agent has its own store: the transcript has only the
//! replies to the slash commands of the bridge), MTTY_AGY_REPLAY=1, MTTY_TRANSCRIPT_DIR, MTTY_SESSION, MTTY_PORT.

pub mod agy;
mod bridge;
mod jsx;
mod presets;
mod pure;

#[allow(unused_imports)]
pub use agy::{
    AgyTranscript, Subagent, SubagentSteps, TaskEnd, agy_brain, agy_end_notice, agy_subagent_steps, agy_subagents, agy_task_ends, agy_task_notice, agy_transcript,
    agy_usage_json,
};
#[allow(unused_imports)]
pub use presets::{ACP_AGENTS, agy_schedule_input, OPENER_SCRIPT, Row, SLASH, Spawn, SpawnIo, acp_sign_in, agent_spawn};

use std::io::{BufRead, Write};

/// Runs the bridge until the agent or the input ends. Returns the exit code.
pub fn run(args: &[String]) -> i32 {
    let _ = args; // the bridge takes no arguments: its settings are MTTY_* variables
    let Ok(rt) = tokio::runtime::Builder::new_current_thread().enable_all().build() else {
        eprintln!("acp-bridge: no runtime");
        return 1;
    };
    let (in_tx, in_rx) = tokio::sync::mpsc::unbounded_channel::<String>();
    let (out_tx, mut out_rx) = tokio::sync::mpsc::unbounded_channel::<String>();
    // Stdin is read on its own thread: a read that never ends must not hold the runtime.
    std::thread::spawn(move || {
        for l in std::io::stdin().lock().lines() {
            let Ok(l) = l else { break };
            if in_tx.send(l).is_err() { break; }
        }
    });
    let writer = std::thread::spawn(move || {
        let mut o = std::io::stdout().lock();
        while let Some(l) = out_rx.blocking_recv() {
            if writeln!(o, "{l}").and_then(|_| o.flush()).is_err() { break; }
        }
    });
    let env = bridge::Env { vars: std::env::vars().collect(), cwd: std::env::current_dir().unwrap_or_else(|_| "/".into()), kill_agent_on_drop: false };
    let io = bridge::Io {
        input: in_rx,
        out: out_tx,
        err: std::rc::Rc::new(|t: &str| {
            let mut e = std::io::stderr().lock();
            let _ = e.write_all(t.as_bytes());
        }),
    };
    let local = tokio::task::LocalSet::new();
    let code = local.block_on(&rt, async {
        // A signal ends the bridge as the end of the agent does, so the sign-in folder goes then too.
        let signal = async {
            use tokio::signal::unix::{SignalKind, signal};
            let (Ok(mut term), Ok(mut hup), Ok(mut int)) = (signal(SignalKind::terminate()), signal(SignalKind::hangup()), signal(SignalKind::interrupt())) else {
                return std::future::pending::<i32>().await;
            };
            tokio::select! { _ = term.recv() => 128 + 15, _ = hup.recv() => 128 + 1, _ = int.recv() => 128 + 2 }
        };
        tokio::select! { c = bridge::main(env, io) => c, c = signal => c }
    });
    drop(local);
    let _ = writer.join();
    rt.shutdown_background();
    code
}

#[cfg(test)]
mod tests;
