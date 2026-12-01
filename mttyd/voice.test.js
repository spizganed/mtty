import test from 'node:test';
import assert from 'node:assert/strict';
import { createTurn, dooshaFrames, floatToPcm, pcmToFloat, sentences, ttsFiles } from './voice.js';

test('sentences: no Markdown marks or code blocks, split at sentence ends and lines', () => {
  assert.deepEqual(sentences('Done. See **file.kt**!\n```js\nx()\n```\n- [link](http://a) next'), ['Done.', 'See file.kt!', 'link next']);
  assert.deepEqual(sentences('```only code```'), []);
});

test('ttsFiles: one .onnx and tokens.txt; espeak-ng-data when there', () => {
  assert.deepEqual(ttsFiles('/v', ['me.onnx', 'tokens.txt', 'espeak-ng-data', 'me.onnx.json']), { model: '/v/me.onnx', tokens: '/v/tokens.txt', dataDir: '/v/espeak-ng-data' });
  assert.ok(ttsFiles('/v', ['tokens.txt']).error);
  assert.ok(ttsFiles('/v', ['a.onnx', 'b.onnx', 'tokens.txt']).error);
  assert.ok(ttsFiles('/v', ['a.onnx']).error);
});

test('PCM and floats convert both ways', () => {
  const f = pcmToFloat(floatToPcm(Float32Array.from([0, 0.5, -0.5, 1, -1])));
  assert.deepEqual(Array.from(f, x => Math.round(x * 100) / 100), [0, 0.5, -0.5, 1, -1]);
});

test('dooshaFrames reads whole frames and keeps the rest', () => {
  const frame = (kind, payload) => { const h = Buffer.alloc(5); h[0] = kind; h.writeUInt32LE(payload.length, 1); return Buffer.concat([h, payload]); };
  const a = frame(2, Buffer.from('{"ev":"ready"}')), b = frame(1, Buffer.from([1, 0, 0, 0, 9, 9]));
  const all = Buffer.concat([a, b]);
  const r = dooshaFrames(all.subarray(0, a.length + 3));
  assert.equal(r.frames.length, 1);
  assert.equal(r.frames[0].kind, 2);
  assert.equal(r.rest.length, 3);
  const r2 = dooshaFrames(Buffer.concat([r.rest, all.subarray(a.length + 3)]));
  assert.equal(r2.frames.length, 1);
  assert.deepEqual([...r2.frames[0].payload], [1, 0, 0, 0, 9, 9]);
});

test('createTurn: a sentence end sends at once; else it waits, and new speech holds the wait', () => {
  const sent = [], timers = []; let id = 0;
  const fake = { set: (fn, ms) => { timers.push({ fn, ms, id: ++id }); return id; }, clear: t => { const i = timers.findIndex(x => x.id === t); if (i >= 0) timers.splice(i, 1); } };
  const turn = createTurn(t => sent.push(t), 700, fake);
  turn.part('Hello there.');
  assert.deepEqual(sent, ['Hello there.']);
  turn.part('so I was thinking');
  assert.equal(sent.length, 1);
  assert.equal(timers.length, 1);
  turn.speech(); // the user speaks again: no send yet
  assert.equal(timers.length, 0);
  turn.part('about the plan');
  timers[0].fn();
  assert.deepEqual(sent, ['Hello there.', 'so I was thinking about the plan']);
});
