import test from 'node:test';
import assert from 'node:assert/strict';
import { floatToPcm, pcmToFloat, sentences, ttsFiles } from './voice.js';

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
