//! The ACP bridge: runs an agent over the Agent Client Protocol (JSON-RPC on stdio) and speaks the stream of `claude -p`
//! (stream-json) to mttyd on FIFOs, as acp-bridge.mjs does. Port of acp-bridge.mjs, agy.js and the presets table.
//! Owner: the ACP worker. Run as `mttyd acp-bridge <args of acp-bridge.mjs>`.

/// Runs the bridge until the agent or the input ends. Returns the exit code.
pub fn run(args: &[String]) -> i32 {
    let _ = args;
    eprintln!("acp-bridge is not in the Rust mttyd yet");
    1
}
