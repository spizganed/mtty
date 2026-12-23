#!/usr/bin/env node
// A fake `pi --mode rpc` for the tests, shaped as in docs/rpc.md, rpc-commands.md and json.md of pi 1.6.0. It writes each command
// and its arguments to stderr ("CMD <json>", "ARGS <json>") for the test to check.
const w = o => process.stdout.write(JSON.stringify(o) + '\n');
process.stderr.write(`ARGS ${JSON.stringify(process.argv.slice(2))}\n`);
// A model it cannot find: omp 19 prints this and waits (FAKE_PI_HANG=1).
if (process.env.FAKE_PI_HANG) { process.stderr.write('Model "x/y" not found\n\nDid you mean:\n  zen/y\n'); setInterval(() => {}, 1000); }
const model = { id: 'm1', provider: 'prov', contextWindow: 1000 };
let level = 'medium', session = 's1', turn = null, uiAsk = null;
const usage = { input: 10, output: 2, cacheRead: 1, cacheWrite: 0, totalTokens: 13, cost: { total: 0.25 } };
const ok = (m, data) => w({ id: m.id, type: 'response', command: m.type, success: true, ...(data !== undefined && { data }) });
const reply = text => {
  w({ type: 'message_update', usage, assistantMessageEvent: { type: 'text_start', contentIndex: 0 } });
  w({ type: 'message_update', usage, assistantMessageEvent: { type: 'text_delta', contentIndex: 0, delta: text } });
  w({ type: 'message_end', message: { role: 'assistant', content: [{ type: 'text', text }], usage, stopReason: 'stop' } });
};
const settle = (aborted = false) => { w({ type: 'agent_end', messages: [], willRetry: false }); w({ type: 'agent_settled', aborted }); turn = null; };
let rest = '';
process.stdin.on('end', () => process.exit(0)); // the bridge ended
if (!process.env.FAKE_PI_HANG) process.stdin.on('data', d => {
  rest += d;
  let i;
  while ((i = rest.indexOf('\n')) >= 0) {
    const line = rest.slice(0, i); rest = rest.slice(i + 1);
    const m = JSON.parse(line);
    process.stderr.write(`CMD ${line}\n`);
    if (m.type === 'get_state') ok(m, { model, thinkingLevel: level, isStreaming: !!turn, sessionId: session, sessionFile: `/x/${session}.jsonl` });
    else if (m.type === 'get_commands') ok(m, { commands: [{ name: 'skill:review', description: 'Review', source: 'skill' }, { name: 'model', description: 'clash', source: 'extension' }] });
    else if (m.type === 'set_model') { model.provider = m.provider; model.id = m.modelId; ok(m, { ...model }); }
    else if (m.type === 'set_thinking_level') { level = m.level; ok(m); w({ type: 'thinking_level_changed', level }); }
    else if (m.type === 'new_session') { session = 's2'; ok(m, { cancelled: false }); }
    else if (m.type === 'get_available_models') ok(m, { models: [model, { id: 'm2', provider: 'prov' }] });
    else if (m.type === 'abort') { ok(m); if (turn && !turn.includes('deaf')) settle(true); }
    else if (m.type === 'extension_ui_response' && uiAsk) { const v = m.value ?? (m.confirmed ? 'yes' : 'cancelled'); uiAsk = null; reply(`picked ${v}`); settle(); }
    else if (m.type === 'prompt') {
      if (turn && m.streamingBehavior !== 'steer') { w({ id: m.id, type: 'response', command: 'prompt', success: false, error: 'busy' }); continue; }
      ok(m, { disposition: turn ? 'queued' : 'started' });
      if (turn) continue;
      turn = m.message;
      w({ type: 'agent_start' }); w({ type: 'turn_start' });
      w({ type: 'message_start', message: { role: 'user', content: m.message } }); w({ type: 'message_end', message: { role: 'user', content: m.message } });
      if (m.message.includes('wait')) continue; // a long turn: the test stops or steers it
      if (m.message.includes('ask')) { uiAsk = { type: 'extension_ui_request', id: 'u1', method: 'select', title: 'Pick one', options: ['A', 'B'] }; w(uiAsk); continue; }
      if (m.message.includes('fail')) { w({ type: 'message_end', message: { role: 'assistant', content: [], usage, stopReason: 'error', errorMessage: '429: limit' } }); settle(); continue; }
      w({ type: 'message_update', usage, assistantMessageEvent: { type: 'thinking_delta', contentIndex: 0, delta: 'hm' } });
      reply(`echo ${m.message} ${m.images ? `${m.images.length} image` : ''}\u2028end`);
      settle();
    }
  }
});
