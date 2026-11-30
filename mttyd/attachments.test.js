// Run: node --test mttyd/attachments.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createSentStore, plainText, withSentImages } from './attachments.js';
import { promptOf } from './acp-bridge.mjs';
import { filesOf } from './opencode-bridge.mjs';
import { userMessage } from './headless.js';

const st = () => ({ used: new Set(), prevImage: false });
const rec = (over = {}) => ({ id: 'r1', cwd: '/p', text: 'look at this', images: ['/k/a.png'], at: 100000, ...over });

test('plain text drops terminal image marks and @path words', () => {
  assert.equal(plainText('[Image #1] @/tmp/x.txt  look  at this'), 'look at this');
});

test('a user item that matches a record gets the images before it', () => {
  const items = [{ id: 'u', kind: 'user', text: 'look at this', ts: 101000 }, { id: 't', kind: 'text', text: 'a cat', ts: 102000 }];
  const out = withSentImages(items, [rec()], '/p', st());
  assert.deepEqual(out.map(x => x.kind), ['image', 'user', 'text']);
  assert.equal(out[0].src, '/k/a.png');
});

test('the agent stored the picture: no second copy (before or after the user item)', () => {
  const before = [{ id: 'i', kind: 'image', src: 'tx:1', ts: 101000 }, { id: 'u', kind: 'user', text: 'look at this', ts: 101000 }];
  assert.equal(withSentImages(before, [rec()], '/p', st()).filter(x => x.kind === 'image').length, 1);
  const after = [{ id: 'u', kind: 'user', text: '[Image #1] look at this', ts: 101000 }, { id: 'i', kind: 'image', src: 'tx:1', ts: 101000 }];
  assert.equal(withSentImages(after, [rec()], '/p', st()).filter(x => x.kind === 'image').length, 1);
});

test('a record matches once for each stream, only in its folder and in its time', () => {
  const s = st();
  const u = { id: 'u', kind: 'user', text: 'look at this', ts: 101000 };
  assert.equal(withSentImages([u], [rec()], '/p', s).length, 2);
  assert.equal(withSentImages([{ ...u, id: 'u2' }], [rec()], '/p', s).length, 1);
  assert.equal(withSentImages([u], [rec()], '/other', st()).length, 1);
  assert.equal(withSentImages([{ ...u, ts: 10 }], [rec()], '/p', st()).length, 1, 'an older message with the same words');
});

test('an image with no words goes before the first user item after it was sent', () => {
  const items = [{ id: 'old', kind: 'text', text: 'before', ts: 50000 }, { id: 'u', kind: 'user', text: '@/k/a.png', ts: 100500 }, { id: 't', kind: 'text', text: 'I see a cat', ts: 101000 }];
  const out = withSentImages(items, [rec({ text: '' })], '/p', st());
  assert.deepEqual(out.map(x => x.id), ['old', 'u.sent0', 'u', 't']);
});

test('an image with no words sent during a turn: the reply of that turn gets no copy, the stored picture shows once', () => {
  // Claude Code queues the message: the reply of the running turn comes after the send, then the image item.
  const items = [{ id: 'r', kind: 'text', text: 'The run is alive', ts: 103000 }, { id: 'i', kind: 'image', src: 'tx:1', ts: 103100 }, { id: 't', kind: 'text', text: 'I see', ts: 110000 }];
  const s = st();
  const out = withSentImages(items, [rec({ text: '' })], '/p', s);
  assert.deepEqual(out.map(x => x.id), ['r', 'i', 't']);
  assert.equal(withSentImages([{ id: 'u2', kind: 'user', text: 'next', ts: 120000 }], [rec({ text: '' })], '/p', s).length, 1, 'the record is used');
});

test('the store keeps one copy for the same bytes and names it in the record', () => {
  const dir = mkdtempSync(join(tmpdir(), 'sent-'));
  const f = join(dir, 'up.png');
  writeFileSync(f, 'PNG');
  const store = createSentStore(join(dir, 'store'), () => 5);
  const a = store.keep(f), b = store.keep(f);
  assert.equal(a, b);
  assert.ok(existsSync(a));
  store.record('/p', 'hi', [a]);
  assert.deepEqual(createSentStore(join(dir, 'store')).records().map(r => r.images), [[a]]);
});

test('each agent gets its native image input from the path', () => {
  const m = userMessage('hi', [{ path: '/k/a.png', mime: 'image/png' }]).message.content;
  assert.deepEqual(m[0].source, { type: 'path', path: '/k/a.png', media_type: 'image/png' });
  // ACP: an image block only when the agent takes images, else a resource link.
  assert.equal(promptOf(m, { image: true }, () => 'AA')[0].type, 'image');
  assert.equal(promptOf(m, {}, () => 'AA')[0].type, 'resource_link');
  assert.equal(promptOf(m, {}, () => 'AA')[0].uri, 'file:///k/a.png');
  // OpenCode: a file part in the shape that it stores.
  assert.deepEqual(filesOf(m), [{ mime: 'image/png', name: 'a.png', source: { type: 'uri', uri: 'file:///k/a.png' } }]);
});
