// Run: node --test meowttyd/external.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { externalChats, idsInArgs, isAgent, procStart } from './external.js';

// A fake /proc: each process has a stat line (pid, name, state, ppid, ..., field 22 the start time) and a cmdline.
function fakeProc() {
  const dir = mkdtempSync(join(tmpdir(), 'proc-test-'));
  const proc = join(dir, 'proc');
  const add = (pid, ppid, args, start = 1000 + pid) => {
    mkdirSync(join(proc, String(pid)), { recursive: true });
    const rest = ['S', ppid, ...Array(17).fill(0), start].join(' '); // fields 3 to 22
    writeFileSync(join(proc, String(pid), 'stat'), `${pid} (${args[0].split('/').pop()} x) ${rest} 0 0\n`);
    writeFileSync(join(proc, String(pid), 'cmdline'), args.join('\0') + '\0');
  };
  const config = join(dir, '.claude-b');
  mkdirSync(join(config, 'sessions'), { recursive: true });
  const registry = (pid, id, procStart) => writeFileSync(join(config, 'sessions', `${pid}.json`), JSON.stringify({ pid, sessionId: id, cwd: '/root/p', procStart: String(procStart), startedAt: 5000 + pid }));
  return { proc, config, add, registry, done: () => rmSync(dir, { recursive: true, force: true }) };
}

test('procStart reads field 22, also with a space and a parenthesis in the name', () => {
  const f = fakeProc();
  f.add(10, 1, ['claude']);
  assert.equal(procStart(10, f.proc), '1010');
  assert.equal(procStart(99, f.proc), null);
  f.done();
});

test('idsInArgs finds the ids of each agent CLI', () => {
  assert.deepEqual(idsInArgs(['claude', '--resume', '0b9aceee-a4ad-4d1b-b139-61137e0ca0a6', '--model', 'x']), ['0b9aceee-a4ad-4d1b-b139-61137e0ca0a6']);
  assert.deepEqual(idsInArgs(['claude', '-p', 'hi', '--session-id', 'aaaaaaaa-1111']), ['aaaaaaaa-1111']);
  assert.deepEqual(idsInArgs(['codex', 'resume', '-m', 'gpt', '01a1d204-5dd2-7c63-855a-6a324945fb07']), ['01a1d204-5dd2-7c63-855a-6a324945fb07']); // flags between
  assert.deepEqual(idsInArgs(['codex', 'resume', '01a1d204-5dd2-7c63-855a-6a324945fb07']), ['01a1d204-5dd2-7c63-855a-6a324945fb07']);
  assert.deepEqual(idsInArgs(['opencode', '--session', 'ses_abcdefgh12']), ['ses_abcdefgh12']);
  assert.deepEqual(idsInArgs(['hermes', 'chat', '-r', 'local-3f9a1fab']), ['local-3f9a1fab']);
  assert.deepEqual(idsInArgs(['claude', '--resume=abcdefgh-12']), ['abcdefgh-12']);
  assert.deepEqual(idsInArgs(['ls', '-r', 'x']), []); // too short for an id
});

test('isAgent knows the agent programs, also behind an interpreter', () => {
  assert.equal(isAgent(['/root/.local/bin/claude', '-p']), true);
  assert.equal(isAgent(['python3', '/root/.local/bin/hermes', 'chat']), true);
  assert.equal(isAgent(['node', '--no-warnings', '/usr/bin/codex']), true);
  assert.equal(isAgent(['/bin/bash', '-c', 'claude -p hi']), false);
  assert.equal(isAgent(['sh', '/root/.config/meowtty/codex.sh', 'resume']), false);
});

test('externalChats: a live job outside MeowTTY counts, a stale file and the windows of MeowTTY do not', () => {
  const f = fakeProc();
  f.add(100, 1, ['/opt/ptyhost']); // the PTY host
  f.add(200, 100, ['/bin/sh', '-c', 'claude --settings x; exec fish']); // the root of a MeowTTY window
  f.add(201, 200, ['claude', '--settings', 'x', '--resume', 'own-chat-0001']); // the agent of that window
  f.add(300, 201, ['/bin/bash', '-c', 'claude -p job']); // the Bash tool of that agent
  f.add(301, 300, ['claude', '-p', 'job']); // a job that the agent started: not MeowTTY's own
  f.add(400, 1, ['claude', '--resume', 'other-term-0001']); // a claude in another terminal
  f.registry(201, 'own-chat-0001', 1201);
  f.registry(301, 'job-chat-0001', 1301);
  f.registry(500, 'gone-chat-0001', 1500); // the process ended: no /proc/500
  f.registry(400, 'reused-pid-0001', 9999); // pid 400 now runs another process: the start time differs
  const found = externalChats({ configDirs: [f.config], roots: new Set([200]), proc: f.proc });
  assert.deepEqual([...found.keys()].sort(), ['job-chat-0001', 'other-term-0001']);
  assert.deepEqual(found.get('job-chat-0001'), { pid: 301, since: 5301 });
  assert.equal(found.get('other-term-0001').pid, 400);
  f.done();
});

test('externalChats: a wrapper script between the window root and the agent is still MeowTTY\'s own', () => {
  const f = fakeProc();
  f.add(200, 1, ['/bin/sh', '-c', 'sh codex.sh resume abc; exec fish']);
  f.add(201, 200, ['sh', '/root/.config/meowtty/codex.sh', 'resume', '01a1d204-5dd2-7c63-855a-6a324945fb07']);
  f.add(202, 201, ['codex', 'resume', '01a1d204-5dd2-7c63-855a-6a324945fb07']);
  assert.equal(externalChats({ roots: new Set([200]), proc: f.proc }).size, 0);
  assert.equal(externalChats({ roots: new Set(), proc: f.proc }).size, 1);
  f.done();
});

test('externalChats: a claude -p in a shell window runs outside MeowTTY, also with meowttyd above the pty host (T-27)', () => {
  const f = fakeProc();
  f.add(100, 1, ['node', 'server.js']); // meowttyd: a root for its own probes
  f.add(110, 100, ['meowtty-ptyhost']); // the pty host, a child of meowttyd
  f.add(120, 110, ['fish']); // the shell of a shell window
  f.add(130, 120, ['claude', '-p', 'hi']);
  f.registry(130, 'job-1', 1130);
  f.add(140, 110, ['/bin/sh', '-c', 'claude']); // the root of an agent window
  f.add(150, 140, ['claude']);
  f.registry(150, 'win-1', 1150);
  const map = externalChats({ configDirs: [f.config], roots: new Set([100, 140]), shells: new Set([120]), proc: f.proc });
  assert.deepEqual([...map.keys()], ['job-1']);
  f.done();
});
