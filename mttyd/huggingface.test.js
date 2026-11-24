// Run: node --test mttyd/huggingface.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { createHuggingFace, hfEntry, hfModelId, hfParse } from './huggingface.js';

test('hfParse reads a repo, a file link and a bare owner/repo', () => {
  assert.deepEqual(hfParse('https://huggingface.co/unsloth/Qwen3-GGUF'), { repo: 'unsloth/Qwen3-GGUF', file: null });
  assert.deepEqual(hfParse('hf.co/unsloth/Qwen3-GGUF'), { repo: 'unsloth/Qwen3-GGUF', file: null });
  assert.deepEqual(hfParse('unsloth/Qwen3-GGUF'), { repo: 'unsloth/Qwen3-GGUF', file: null });
  assert.deepEqual(
    hfParse('https://huggingface.co/unsloth/Qwen3-GGUF/resolve/main/Qwen3-Q4_K_M.gguf?download=true'),
    { repo: 'unsloth/Qwen3-GGUF', file: 'Qwen3-Q4_K_M.gguf' },
  );
  assert.equal(hfParse('not a link'), null);
});

test('hfModelId makes a short id from the file name', () => {
  assert.equal(hfModelId('dir/Qwen3-4B-Q4_K_M.gguf'), 'qwen3-4b-q4-k-m');
  assert.equal(hfModelId('!!!.gguf'), 'model');
  assert.equal(hfModelId(`${'a'.repeat(80)}.gguf`).length, 48);
});

test('hfEntry names the file, the url and the size', () => {
  const e = hfEntry('o/r', 'sub dir/M.gguf', 2_500_000_000, 8091);
  assert.equal(e.name, 'M');
  assert.equal(e.file, 'M.gguf');
  assert.equal(e.size, '2.5 GB');
  assert.equal(e.port, 8091);
  assert.equal(e.url, 'https://huggingface.co/o/r/resolve/main/sub%20dir/M.gguf');
  assert.equal(hfEntry('o/r', 'M.gguf', 0, 1).size, '?');
});

test('files keeps only whole GGUF models, smallest first', async () => {
  const tree = [
    { type: 'file', path: 'b.gguf', size: 300 },
    { type: 'file', path: 'a.gguf', lfs: { size: 100 } },
    { type: 'file', path: 'mmproj-x.gguf', size: 1 },
    { type: 'file', path: 'big-00001-of-00003.gguf', size: 9 },
    { type: 'file', path: 'readme.md', size: 5 },
    { type: 'directory', path: 'd.gguf' },
  ];
  const hf = createHuggingFace(async () => ({ ok: true, status: 200, json: async () => tree }));
  assert.deepEqual(await hf.files('o/r'), [{ name: 'a.gguf', size: 100 }, { name: 'b.gguf', size: 300 }]);
});

test('files says what went wrong', async () => {
  const miss = createHuggingFace(async () => ({ ok: false, status: 404 }));
  await assert.rejects(miss.files('o/r'), /No such model/);
  const down = createHuggingFace(async () => ({ ok: false, status: 503 }));
  await assert.rejects(down.files('o/r'), /answered 503/);
});

test('search maps the list', async () => {
  const hf = createHuggingFace(async () => ({ json: async () => [{ id: 'o/r', downloads: 5 }] }));
  assert.deepEqual(await hf.search('q'), [{ repo: 'o/r', downloads: 5, likes: 0 }]);
});

test('hfEntry and files refuse a bad repo or a file that is not GGUF', async () => {
  assert.throws(() => hfEntry('../x', 'M.gguf', 0, 1));
  assert.throws(() => hfEntry('o/r', 'run.sh', 0, 1));
  await assert.rejects(createHuggingFace(async () => { throw new Error('no network'); }).files('a/b/../c'), /owner\/name/);
});
