// Run: node --test mttyd/models.test.js
import test from 'node:test';
import assert from 'node:assert/strict';

test('parsePiModelTable reads the model table of pi', async () => {
  const { parsePiModelTable } = await import('./models.js');
  const out = 'provider   model        context  max-out\nlocal-lfm3 lfm3         32.8K    4.1K\nopencode   big-pickle   200K     32K\n';
  assert.deepEqual(parsePiModelTable(out), [
    { provider: 'local-lfm3', model: 'lfm3', context: '32.8K' },
    { provider: 'opencode', model: 'big-pickle', context: '200K' },
  ]);
  assert.deepEqual(parsePiModelTable('error: no models'), []);
});

test('acpModelLabel turns Hermes model names into names people use', async () => {
  const { acpModelLabel } = await import('./models.js');
  assert.deepEqual(acpModelLabel('Anthropic · claude-fable-5-2', 'Hermes'), { name: 'Fable 5.2', group: 'Anthropic', note: '' });
  assert.deepEqual(acpModelLabel('Anthropic · claude-fable-5.1', 'Hermes'), { name: 'Fable 5.1', group: 'Anthropic', note: '' });
  assert.deepEqual(acpModelLabel('Anthropic · claude-opus-5', 'Hermes'), { name: 'Opus 5', group: 'Anthropic', note: '' });
  assert.deepEqual(acpModelLabel('Sub · claude-sonnet-5-5[1m]', 'Hermes'), { name: 'Sonnet 5.5', group: 'Sub', note: '1M context' });
  assert.deepEqual(acpModelLabel('Sub · claude-haiku-4-5-20251001', 'Hermes'), { name: 'Haiku 4.5', group: 'Sub', note: '' });
  assert.deepEqual(acpModelLabel('Sub · haiku', 'Hermes'), { name: 'Haiku', group: 'Sub', note: '' });
  assert.deepEqual(acpModelLabel('Gemini 3 Pro (High)', 'Antigravity'), { name: 'Gemini 3 Pro (High)', group: 'Antigravity', note: '' });
});
