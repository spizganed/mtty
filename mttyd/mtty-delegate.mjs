#!/usr/bin/env node
// mtty-delegate: run another installed CLI agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a
// tracked subagent of the current mtty session ($MTTY_SESSION). mtty shows it live in the Subagents UI with its
// harness icon, model, effort and streaming steps.
// Usage: mtty-delegate <harness> [--role "Title"] [--model M] [--effort E] [--cwd DIR] [--bg] [prompt...]
import { resolve } from 'node:path';
import { readFileSync } from 'node:fs';
import { spawn } from 'node:child_process';
import { DELEGATE_HARNESSES, newDelegateId, runDelegate } from './delegates.js';

function usage() {
  process.stderr.write(
    `Usage: mtty-delegate <harness> [--role "Title"] [--model M] [--effort E] [--cwd DIR] [--bg] <prompt>\n` +
    `Harnesses: ${[...DELEGATE_HARNESSES].join(', ')}\n`,
  );
}

function parseArgs(argv) {
  const opts = { harness: null, role: '', model: null, effort: null, cwd: process.cwd(), bg: false, prompt: '' };
  const rest = [];
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '-h' || a === '--help') { usage(); process.exit(0); }
    else if (a === '--bg') opts.bg = true;
    else if (a === '--role' && i + 1 < argv.length) opts.role = argv[++i];
    else if (a.startsWith('--role=')) opts.role = a.slice(7);
    else if (a === '--model' && i + 1 < argv.length) opts.model = argv[++i];
    else if (a.startsWith('--model=')) opts.model = a.slice(8);
    else if (a === '--effort' && i + 1 < argv.length) opts.effort = argv[++i];
    else if (a.startsWith('--effort=')) opts.effort = a.slice(9);
    else if (a === '--cwd' && i + 1 < argv.length) opts.cwd = resolve(argv[++i]);
    else if (a.startsWith('--cwd=')) opts.cwd = resolve(a.slice(6));
    else if (!opts.harness && !a.startsWith('-')) opts.harness = a.toLowerCase();
    else rest.push(a);
  }
  opts.prompt = rest.join(' ').trim();
  if (!opts.prompt && !process.stdin.isTTY) {
    try { opts.prompt = readFileSync(0, 'utf8').trim(); } catch {}
  }
  return opts;
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (!opts.harness || !DELEGATE_HARNESSES.has(opts.harness) || !opts.prompt) {
    usage();
    process.exit(2);
  }

  // Background mode spawns a detached copy of itself without --bg and prints the marker immediately.
  if (opts.bg) {
    const id = newDelegateId();
    const session = process.env.MTTY_SESSION || 'standalone';
    const args = [process.argv[1], opts.harness, '--cwd', opts.cwd];
    if (opts.role) args.push('--role', opts.role);
    if (opts.model) args.push('--model', opts.model);
    if (opts.effort) args.push('--effort', opts.effort);
    args.push(opts.prompt);
    const child = spawn(process.execPath, args, {
      cwd: opts.cwd,
      env: { ...process.env, MTTY_DELEGATE_ID: id, MTTY_SESSION: session, MTTY_DELEGATE_BG: '1' },
      detached: true,
      stdio: 'ignore',
    });
    child.unref();
    process.stdout.write(`[mtty-delegate:${id}:${opts.harness}] Started in background (pid ${child.pid})\n`);
    process.exit(0);
  }

  const session = process.env.MTTY_SESSION || 'standalone';
  const id = process.env.MTTY_DELEGATE_ID || newDelegateId();
  let run;
  try {
    run = runDelegate({ session, id, harness: opts.harness, prompt: opts.prompt, role: opts.role, model: opts.model, effort: opts.effort, cwd: opts.cwd });
  } catch (e) {
    process.stderr.write(`mtty-delegate: ${e.message}\n`);
    process.exit(1);
  }

  // The agent runs in its own process group, so a signal to this process does not reach it: pass it on to the group.
  let stopped = null;
  for (const sig of ['SIGTERM', 'SIGINT', 'SIGHUP']) process.once(sig, () => { stopped ||= sig; run.stop(); });
  // A foreground run belongs to its caller (mttyd, or the Bash tool of an agent). When the caller is gone (this process got a
  // new parent), the agent ends too. A --bg run is meant to go on alone.
  if (process.env.MTTY_DELEGATE_BG !== '1') {
    const parent = process.ppid;
    setInterval(() => { if (process.ppid !== parent) { stopped ||= 'parent'; run.stop(); } }, 2000).unref();
  }

  const { code, reply, error } = await run.done;
  const marker = `[mtty-delegate:${id}:${opts.harness}]`;
  if (reply) process.stdout.write(`${marker}\n${reply}\n`);
  else if (error) process.stdout.write(`${marker}\nError: ${error}\n`);
  else process.stdout.write(`${marker}\nDone\n`);
  process.exit(stopped && !error ? 143 : code);
}

main();
