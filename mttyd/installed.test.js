import test from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { agentInstalled } from './installed.js';

test('agentInstalled: an executable program, an npm folder or a command on PATH; nothing else', () => {
  const d = mkdtempSync(join(tmpdir(), 'mtty-inst-'));
  try {
    const bin = join(d, 'bin'), prog = join(bin, 'agent'), plain = join(bin, 'notes');
    mkdirSync(bin);
    writeFileSync(prog, '#!/bin/sh\n'); chmodSync(prog, 0o755);
    writeFileSync(plain, 'x'); chmodSync(plain, 0o644);
    assert.equal(agentInstalled({ exe: [prog] }, ''), true);
    assert.equal(agentInstalled({ exe: [plain] }, ''), false, 'a file that does not run');
    assert.equal(agentInstalled({ exe: [bin] }, ''), false, 'a folder is no program');
    assert.equal(agentInstalled({ dir: bin }, ''), true);
    assert.equal(agentInstalled({ dir: prog }, ''), false, 'a file is no npm folder');
    assert.equal(agentInstalled({ cmd: 'agent' }, `/nowhere:${bin}`), true);
    assert.equal(agentInstalled({ cmd: 'notes' }, bin), false);
    assert.equal(agentInstalled({ exe: [join(d, 'gone')], cmd: 'gone' }, bin), false);
    assert.equal(agentInstalled(undefined, bin), false);
  } finally { rmSync(d, { recursive: true, force: true }); }
});
