// Run: node --test mttyd/usage.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { claudeStatusUsage, codexShownUsage, headlessCache, headlessContext, headlessUsage, headlessWorking, piShownUsage, prettyModel, claudeSeedUsage, scopedWindows, seedLimits } from './usage.js';

test('prettyModel', () => {
  assert.equal(prettyModel('claude-opus-4-1-20250805'), 'Opus 4.1');
  assert.equal(prettyModel('claude-subscription-directsdk-experimental:haiku'), 'Haiku');
  assert.equal(prettyModel('qwen3:8b'), 'qwen3:8b');
  assert.equal(prettyModel('gemini-4-hydrogen-tiered-high'), 'Hydrogen 4');
  assert.equal(prettyModel('claude-haiku-5-5'), 'Haiku 5.5');
  assert.equal(prettyModel('gpt-5'), 'gpt-5');
  assert.equal(prettyModel('Claude Haiku 5.5'), 'Haiku 5.5');
  assert.equal(prettyModel('Gemini Flash'), 'Flash');
  assert.equal(prettyModel('claude-sonnet-5-5[1m]'), 'Sonnet 5.5');
  assert.equal(prettyModel('anthropic/claude-sonnet-5-5'), 'Sonnet 5.5');
  assert.equal(prettyModel('custom:DeepSeek-V4.1-Flash'), 'custom:DeepSeek-V4.1-Flash');
  assert.equal(prettyModel('opus'), 'Opus');
  assert.equal(prettyModel('amd-tokenlab/DeepSeek-V4.1-Flash'), 'DeepSeek-V4.1-Flash');
});

test('headlessContext: used tokens over the window, capped at 100', () => {
  const st = { model: 'm', lastUsage: { input_tokens: 10, cache_read_input_tokens: 80, cache_creation_input_tokens: 10 }, modelUsage: { m: { contextWindow: 200 } } };
  assert.deepEqual(headlessContext(st), { used_percentage: 50, total_input_tokens: 100, context_window_size: 200 });
  st.lastUsage.input_tokens = 1000;
  assert.equal(headlessContext(st).used_percentage, 100);
});

test('headlessContext: the model key can differ from the init model, the only entry counts', () => {
  const st = { model: 'claude-haiku-5-5', lastUsage: { input_tokens: 50 }, modelUsage: { 'claude-haiku-5-5[1m]': { contextWindow: 1000 } } };
  assert.equal(headlessContext(st).context_window_size, 1000);
  assert.equal(headlessContext({ ...st, lastUsage: null }), null);
  assert.equal(headlessContext({ ...st, modelUsage: null }), null);
});

test('headlessContext: several models and no exact key, only a key that starts like the model counts', () => {
  const lastUsage = { input_tokens: 50 };
  const two = { model: 'claude-opus-5-5', lastUsage, modelUsage: { 'claude-haiku-5-5': { contextWindow: 200 }, 'claude-opus-5-5[1m]': { contextWindow: 1000 } } };
  assert.equal(headlessContext(two).context_window_size, 1000);
  const none = { ...two, model: 'claude-sonnet-5-5' };
  assert.equal(headlessContext(none), null);
});

test('headlessCache: 5 min, or 1 h when the reply wrote the 1 h cache; none with no cache tokens', () => {
  const base = { lastUsageAt: 1000, lastUsage: { input_tokens: 5, cache_read_input_tokens: 10 } };
  assert.deepEqual(headlessCache(base), { ttl: '5m', expiresAt: 1300, hitRatio: null, coldTokens: 15 });
  const hour = { ...base, lastUsage: { ...base.lastUsage, cache_creation: { ephemeral_1h_input_tokens: 4 } } };
  assert.equal(headlessCache(hour).ttl, '1h');
  assert.equal(headlessCache({ ...base, cacheTtl: '1h' }).expiresAt, 4600); // a read-only reply keeps the 1 h TTL
  assert.equal(headlessCache(hour).expiresAt, 4600);
  assert.equal(headlessCache({ ...base, lastUsage: { input_tokens: 5 } }), null);
  assert.equal(headlessCache({ ...base, lastUsageAt: null }), null);
});

test('headlessUsage: null before a model, else the fields of the usage message', () => {
  assert.equal(headlessUsage({ model: null }), null);
  const u = headlessUsage({ model: 'claude-opus-4-1', effort: 'high', limits: { fiveHour: { used_percentage: 10 }, extra: [{ label: '30 days', used_percentage: 5, resets_at: 9, x: 1 }] } });
  assert.equal(u.model, 'Opus 4.1');
  assert.equal(u.effort, 'high');
  assert.deepEqual(u.fiveHour, { used_percentage: 10 });
  assert.deepEqual(u.windows, [{ label: '30 days', used_percentage: 5, resets_at: 9 }]);
  assert.equal(u.context, null);
});

test('headlessWorking: a row while busy, whose signature does not change with time', () => {
  assert.deepEqual(headlessWorking({ busy: false }, 5000), { working: null, sig: 'null' });
  const w = headlessWorking({ busy: true, since: 1000, tokens: 7 }, 6500);
  assert.deepEqual(w.working, { detail: null });
  assert.equal(headlessWorking({ busy: true, since: 1000, tokens: 9 }, 9500).sig, w.sig);
});

test('claudeStatusUsage: limits, model, effort for Claude models only, and the cache', () => {
  const u = claudeStatusUsage({
    rate_limits: { five_hour: { used_percentage: 12 }, seven_day: { used_percentage: 40 } },
    context_window: { used_percentage: 25 },
    model: { id: 'claude-opus-4-1', display_name: 'Opus 4.1' },
    effort: { level: 'high' },
    prompt_cache: { ttl: '1h', expires_at: 500, hit_ratio: 0.9, recache_tokens_if_cold: 1234 },
  });
  assert.deepEqual(u.fiveHour, { used_percentage: 12 });
  assert.equal(u.model, 'Opus 4.1');
  assert.equal(u.effort, 'high');
  assert.deepEqual(u.cache, { ttl: '1h', expiresAt: 500, hitRatio: 0.9, coldTokens: 1234 });
  const other = claudeStatusUsage({ model: { id: 'glm-5', display_name: 'GLM' }, effort: { level: 'high' } });
  assert.equal(other.effort, null);
  assert.equal(other.cache, null);
  assert.equal(other.fiveHour, null);
});

test('codexShownUsage: the name of the model, not its id', () => {
  const r = codexShownUsage({ modelId: 'luna-6', model: 'luna-6', effort: 'low' }, undefined, [{ id: 'luna-6', name: 'Luna 6.0' }]);
  assert.equal(r.usage.model, 'Luna 6.0');
  assert.equal(r.dropChosen, false);
  assert.deepEqual(codexShownUsage(null, undefined, []), { usage: null, dropChosen: false });
});

test('codexShownUsage: the pick of the app shows until a turn reports another model', () => {
  const models = [{ id: 'a', name: 'A' }, { id: 'b', name: 'B' }];
  const chosen = { modelId: 'b', effort: 'high' };
  const first = codexShownUsage({ modelId: 'a', model: 'a', effort: 'low' }, chosen, models);
  assert.equal(chosen.base, 'a|low');
  assert.equal(first.usage.model, 'B');
  assert.equal(first.usage.effort, 'high');
  assert.equal(first.dropChosen, false);
  const next = codexShownUsage({ modelId: 'b', model: 'b', effort: 'high' }, chosen, models);
  assert.equal(next.dropChosen, true);
  assert.equal(next.usage.model, 'B');
});

test('piShownUsage adds the cost of the chat file', () => {
  assert.deepEqual(piShownUsage({ model: 'm' }, { cost: 1.5, tokens: 20 }), { model: 'm', cost: 1.5, tokens: 20 });
  assert.deepEqual(piShownUsage({ model: 'm' }, undefined), { model: 'm' });
  assert.equal(piShownUsage(undefined, { cost: 1 }), undefined);
});

test('a new chat shows the plan limits of an earlier chat until its own come', () => {
  const limits = { fiveHour: { used_percentage: 40, resets_at: 2000 }, sevenDay: { used_percentage: 70, resets_at: 900 } };
  const u = claudeSeedUsage('claude-haiku-5-5', limits, 1000);
  assert.equal(u.model, 'Haiku 5.5');
  assert.equal(u.fiveHour.used_percentage, 40);
  assert.equal(u.sevenDay, null); // reset since: left out
  assert.equal(claudeSeedUsage(undefined, null, 1000), null);
  const own = { fiveHour: { used_percentage: 5, resets_at: 3000 }, sevenDay: null };
  assert.equal(seedLimits(own, limits, 1000).fiveHour.used_percentage, 5);
});

test('usage: the model windows of get_usage', () => {
  const rl = { model_scoped: [{ display_name: 'Fable', utilization: 10, resets_at: '2026-11-21T03:00:00.3+00:00' }] };
  assert.deepEqual(scopedWindows(rl), [{ label: 'Fable (7 days)', used_percentage: 10, resets_at: 1795230000 }]);
  assert.deepEqual(scopedWindows(null), []);
});

test('headlessWorking: a retry shows its count', async () => {
  const { headlessWorking } = await import('./usage.js');
  assert.equal(headlessWorking({ busy: true, since: 0, retry: { attempt: 2, max: 3 } }, 5000).working.detail, 'Retry 2/3');
  assert.equal(headlessWorking({ busy: true, since: 0, retry: { attempt: 1, max: null } }, 5000).working.detail, 'Retry 1');
  assert.equal(headlessWorking({ busy: true, since: 0, retry: null }, 5000).working.detail, null);
  assert.equal(headlessWorking({ busy: false, retry: { attempt: 1 } }, 5000).working, null);
});

test('headlessWorking: a silent agent that reports its own retries gets no "No answer" line (a long think)', () => {
  const st = { busy: true, lastAt: 1000, sentAt: 500, pending: new Map(), running: new Set() };
  assert.match(headlessWorking(st, 40_000).working.detail, /No answer from the service/);
  assert.equal(headlessWorking(st, 40_000, { retries: true }).working.detail, null);
});
