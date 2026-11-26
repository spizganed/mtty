// server.js imports with no daemon start (MAIN is false): these tests run its functions in a HOME of their own.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const home = mkdtempSync(join(tmpdir(), 'mtty-server-'));
process.env.HOME = home;
process.env.MTTY_SOCK = `test-${process.pid}`;
const { headlessFor, headlessSync } = await import('./server.js');

test('a big stream of a chat-only run is read in parts, and all of it comes in', () => {
  const dir = join(home, 'status'); mkdirSync(dir, { recursive: true });
  const sf = join(dir, 'big.claude.json');
  writeFileSync(`${sf}.headless`, JSON.stringify({ sessionId: 'first' }));
  const filler = JSON.stringify({ type: 'stream_event', event: { type: 'ping' }, pad: 'é'.repeat(5000) });
  const lines = Array.from({ length: 1500 }, () => filler); // about 15 MB, with two-byte characters across the parts
  lines.push(JSON.stringify({ type: 'system', subtype: 'init', session_id: 'from-stream' }));
  writeFileSync(`${sf}.stream`, lines.join('\n') + '\n');
  const run = headlessFor(sf);
  let calls = 0;
  for (let last = -1; run.offset !== last; calls++) { last = run.offset; headlessSync(run); }
  assert.ok(calls > 3, `read in ${calls} calls`);
  assert.equal(run.rest, '');
  assert.equal(run.parser.state.sessionId, 'from-stream');
});
