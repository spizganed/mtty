#!/usr/bin/env node
// mtty-delegate: run another installed CLI agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a
// tracked subagent of the current mtty session ($MTTY_SESSION). mtty shows it live in the Subagents UI with its
// harness icon, model, effort and streaming steps.
// Usage: mtty-delegate <harness> [--role "Title"] [--model M] [--effort E] [--cwd DIR] [--bg] [prompt...]
import { appendFileSync, mkdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { randomUUID } from 'node:crypto';
import {
  DELEGATES_DIR, DELEGATE_HARNESSES, delegateCommand, newDelegateId, normalizeDelegateLine,
  promptHash, promptHead, saveDelegateMeta,
} from './delegates.js';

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
      env: { ...process.env, MTTY_DELEGATE_ID: id, MTTY_SESSION: session },
      detached: true,
      stdio: 'ignore',
    });
    child.unref();
    process.stdout.write(`[mtty-delegate:${id}:${opts.harness}] Started in background (pid ${child.pid})\n`);
    process.exit(0);
  }

  const session = process.env.MTTY_SESSION || 'standalone';
  const id = process.env.MTTY_DELEGATE_ID || newDelegateId();
  const dir = join(DELEGATES_DIR, session);
  mkdirSync(dir, { recursive: true });
  const logFile = join(dir, `${id}.jsonl`);

  const cmd = delegateCommand(opts.harness, { prompt: opts.prompt, model: opts.model, effort: opts.effort });
  const role = opts.role || opts.prompt.split('\n')[0].slice(0, 60);
  const meta = {
    id, session, harness: opts.harness, role,
    // Start of normalized prompt + sha1 prefix: matches parent tool_use while running or after MCP timeout.
    head: promptHead(opts.prompt),
    promptHash: promptHash(opts.prompt),
    model: opts.model || null, effort: opts.effort || null, cwd: opts.cwd,
    done: false, error: null, startedAt: Date.now(), endedAt: null, pid: process.pid, result: '',
  };
  saveDelegateMeta(session, meta);
  // First bubble in SubagentScreen is the delegated task prompt.
  appendFileSync(logFile, JSON.stringify({
    timestamp: new Date().toISOString(), isSidechain: false, type: 'user', uuid: randomUUID(), cwd: opts.cwd,
    message: { role: 'user', content: opts.prompt },
  }) + '\n');

  const child = spawn(cmd.bin, cmd.args, { cwd: opts.cwd, env: cmd.env, stdio: ['pipe', 'pipe', 'pipe'] });
  meta.pid = child.pid || process.pid;
  saveDelegateMeta(session, meta);
  if (cmd.stdin != null) {
    child.stdin.write(cmd.stdin);
    child.stdin.end();
  } else {
    child.stdin.end();
  }

  let lastReply = '';
  let stderr = '';
  child.stderr.on('data', d => { stderr = (stderr + d).slice(-4000); });
  createInterface({ input: child.stdout }).on('line', line => {
    const parsed = normalizeDelegateLine(opts.harness, line, opts.cwd);
    if (parsed.model && parsed.model !== meta.model) {
      meta.model = parsed.model;
      saveDelegateMeta(session, meta);
    }
    if (parsed.reply) lastReply = parsed.reply;
    for (const l of parsed.lines) appendFileSync(logFile, JSON.stringify(l) + '\n');
  });

  const finish = (code, signal) => {
    if (meta.done) return;
    meta.done = true;
    meta.endedAt = Date.now();
    meta.result = lastReply.slice(0, 4000);
    if (code !== 0) meta.error = signal ? `Killed (${signal})` : (stderr.trim().split('\n').pop() || `Exit ${code}`);
    saveDelegateMeta(session, meta);
    const marker = `[mtty-delegate:${id}:${opts.harness}]`;
    if (lastReply) process.stdout.write(`${marker}\n${lastReply}\n`);
    else if (meta.error) process.stdout.write(`${marker}\nError: ${meta.error}\n`);
    else process.stdout.write(`${marker}\nDone\n`);
    process.exit(code ?? 0);
  };

  for (const sig of ['SIGTERM', 'SIGINT', 'SIGHUP']) {
    process.once(sig, () => {
      try { child.kill('SIGTERM'); } catch {}
      finish(143, sig);
    });
  }
  child.on('error', e => {
    meta.done = true;
    meta.endedAt = Date.now();
    meta.error = e.message;
    saveDelegateMeta(session, meta);
    process.stderr.write(`mtty-delegate: ${e.message}\n`);
    process.exit(1);
  });
  child.on('close', (code, signal) => finish(code, signal));
}

main();
