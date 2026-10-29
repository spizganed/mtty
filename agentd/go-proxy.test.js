// Run: node --test agentd/go-proxy.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { toChat, fromChat, startGoProxy } from './go-proxy.js';

test('toChat: system, tools, tool calls and results', () => {
  const out = toChat({
    model: 'deepseek-v4.1-flash', max_tokens: 100, stream: true,
    system: [{ type: 'text', text: 'Be brief.' }, { type: 'text', text: 'Use tools.' }],
    tools: [{ name: 'Read', description: 'read a file', input_schema: { type: 'object', properties: { path: { type: 'string' } } } }, { type: 'web_search_20250305', name: 'web_search' }],
    tool_choice: { type: 'any' },
    messages: [
      { role: 'user', content: 'read a.txt' },
      { role: 'assistant', content: [{ type: 'thinking', thinking: 'hm', signature: 'x' }, { type: 'text', text: 'Reading.' }, { type: 'tool_use', id: 'toolu_1', name: 'Read', input: { path: 'a.txt' } }] },
      { role: 'user', content: [{ type: 'tool_result', tool_use_id: 'toolu_1', content: [{ type: 'text', text: 'hello' }] }, { type: 'text', text: 'now summarize' }] },
    ],
  });
  assert.equal(out.messages[0].content, 'Be brief.\nUse tools.');
  assert.equal(out.tools.length, 1);
  assert.equal(out.tool_choice, 'required');
  assert.deepEqual(out.messages[2].tool_calls, [{ id: 'toolu_1', type: 'function', function: { name: 'Read', arguments: '{"path":"a.txt"}' } }]);
  assert.equal(out.messages[2].content, 'Reading.');
  assert.deepEqual(out.messages[3], { role: 'tool', tool_call_id: 'toolu_1', content: 'hello' });
  assert.deepEqual(out.messages[4], { role: 'user', content: 'now summarize' });
  assert.deepEqual(out.stream_options, { include_usage: true });
});

test('fromChat: text and tool call', () => {
  const m = fromChat({ choices: [{ message: { content: 'hi', tool_calls: [{ id: 'c1', function: { name: 'Read', arguments: '{"path":"x"}' } }] }, finish_reason: 'tool_calls' }], usage: { prompt_tokens: 5, completion_tokens: 3 } }, 'm');
  assert.deepEqual(m.content.map(b => b.type), ['text', 'tool_use']);
  assert.deepEqual(m.content[1].input, { path: 'x' });
  assert.equal(m.stop_reason, 'tool_use');
  assert.deepEqual(m.usage, { input_tokens: 5, output_tokens: 3 });
});

/** A mock upstream. `chat` answers /chat/completions, `anthropic` answers /v1/messages. */
function upstream(handler) {
  return new Promise(resolve => {
    const s = createServer(handler).listen(0, '127.0.0.1', () => resolve(s));
  });
}
const sse = (res, chunks) => {
  res.writeHead(200, { 'content-type': 'text/event-stream' });
  for (const c of chunks) res.write(`data: ${typeof c === 'string' ? c : JSON.stringify(c)}\n\n`);
  res.end();
};
const events = async res => (await res.text()).split('\n\n').filter(Boolean).map(b => ({ event: b.match(/^event: (.*)$/m)[1], data: JSON.parse(b.match(/^data: (.*)$/m)[1]) }));

test('the proxy: stream with text and a split tool call; passthrough; errors', async () => {
  const seen = {};
  const chat = await upstream(async (req, res) => {
    const body = JSON.parse(await new Promise(r => { let s = ''; req.on('data', c => s += c); req.on('end', () => r(s)); }));
    seen.chat = { auth: req.headers.authorization, session: req.headers['x-opencode-session'], ua: req.headers['user-agent'], body };
    if (body.model === 'bad') { res.writeHead(401); return res.end('bad key'); }
    sse(res, [
      { choices: [{ delta: { role: 'assistant', content: 'Hel' } }] },
      { choices: [{ delta: { content: 'lo' } }] },
      { choices: [{ delta: { tool_calls: [{ index: 0, id: 'call_1', function: { name: 'Read', arguments: '' } }] } }] },
      { choices: [{ delta: { tool_calls: [{ index: 0, function: { arguments: '{"path":' } }] } }] },
      { choices: [{ delta: { tool_calls: [{ index: 0, function: { arguments: '"a"}' } }] } }] },
      { choices: [{ delta: {}, finish_reason: 'tool_calls' }] },
      { choices: [], usage: { prompt_tokens: 10, completion_tokens: 4 } },
      '[DONE]',
    ]);
  });
  const anth = await upstream(async (req, res) => {
    seen.anth = { auth: req.headers.authorization, url: req.url };
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end('{"type":"message"}');
  });
  const port = 39000 + Math.floor(Math.random() * 500);
  const proxy = startGoProxy({
    port, anthropicUrl: `http://127.0.0.1:${anth.address().port}`, chatUrl: `http://127.0.0.1:${chat.address().port}`,
    routeOf: async m => (m.startsWith('claude') ? 'anthropic' : 'chat'),
  });
  await new Promise(r => proxy.on('listening', r));
  const call = (body, headers = {}) => fetch(`http://127.0.0.1:${port}/v1/messages`, { method: 'POST', headers: { 'content-type': 'application/json', 'x-api-key': 'K', 'user-agent': 'claude-cli/test', ...headers }, body: JSON.stringify(body) });
  try {
    const ev = await events(await call({ model: 'deepseek-v4.1-flash', stream: true, max_tokens: 50, messages: [{ role: 'user', content: 'hi' }] }));
    assert.deepEqual(ev.map(e => e.event), ['message_start', 'content_block_start', 'content_block_delta', 'content_block_delta', 'content_block_stop',
      'content_block_start', 'content_block_delta', 'content_block_delta', 'content_block_stop', 'message_delta', 'message_stop']);
    assert.equal(seen.chat.auth, 'Bearer K');
    assert.match(seen.chat.session, /^session_/); // the fallback: this request has no session id
    assert.equal(seen.chat.ua, 'claude-cli/test');
    assert.equal(ev[1].data.content_block.type, 'text');
    assert.equal(ev[5].data.content_block.type, 'tool_use');
    assert.equal(ev[5].data.content_block.name, 'Read');
    assert.equal(ev[6].data.delta.partial_json + ev[7].data.delta.partial_json, '{"path":"a"}');
    assert.equal(ev[9].data.delta.stop_reason, 'tool_use');
    assert.equal(ev[9].data.usage.output_tokens, 4);

    const pass = await call({ model: 'claude-haiku-5-5', max_tokens: 5, messages: [] });
    assert.equal(pass.status, 200);
    assert.equal(seen.anth.url, '/v1/messages');
    assert.equal(seen.anth.auth, 'Bearer K');

    const bad = await call({ model: 'bad', max_tokens: 5, messages: [] });
    assert.equal(bad.status, 401);
    assert.equal((await bad.json()).error.type, 'authentication_error');

    const count = await fetch(`http://127.0.0.1:${port}/v1/messages/count_tokens`, { method: 'POST', body: '{"messages":[]}' });
    assert.ok((await count.json()).input_tokens > 0);
  } finally {
    proxy.close(); chat.close(); anth.close();
  }
});

test('the session id of Claude Code goes to the route', async () => {
  let seen;
  const chat = await upstream((req, res) => { seen = req.headers['x-opencode-session']; sse(res, [{ choices: [{ delta: { content: 'x' }, finish_reason: 'stop' }] }]); });
  const port = 39600 + Math.floor(Math.random() * 300);
  const proxy = startGoProxy({ port, anthropicUrl: 'http://127.0.0.1:1', chatUrl: `http://127.0.0.1:${chat.address().port}`, routeOf: async () => 'chat' });
  await new Promise(r => proxy.on('listening', r));
  try {
    await (await fetch(`http://127.0.0.1:${port}/v1/messages`, { method: 'POST', headers: { 'x-api-key': 'K', 'x-claude-code-session-id': 'abc-123' }, body: JSON.stringify({ model: 'm', stream: true, messages: [] }) })).text();
    assert.equal(seen, 'abc-123');
    await (await fetch(`http://127.0.0.1:${port}/v1/messages`, { method: 'POST', headers: { 'x-api-key': 'K' }, body: JSON.stringify({ model: 'm', stream: true, messages: [], metadata: { user_id: '{"device_id":"d","account_uuid":"","session_id":"0b6f1c2e-4d5a-4e8f-9a1b-123456789abc"}' } }) })).text();
    assert.equal(seen, '0b6f1c2e-4d5a-4e8f-9a1b-123456789abc');
  } finally { proxy.close(); chat.close(); }
});

test('reasoning becomes a thinking block and goes back with tool calls', async () => {
  const chat = await upstream((req, res) => sse(res, [
    { choices: [{ delta: { reasoning_content: 'let me ' } }] },
    { choices: [{ delta: { reasoning_content: 'think' } }] },
    { choices: [{ delta: { content: 'done' }, finish_reason: 'stop' }] },
  ]));
  const port = 39900 + Math.floor(Math.random() * 90);
  const proxy = startGoProxy({ port, anthropicUrl: 'http://127.0.0.1:1', chatUrl: `http://127.0.0.1:${chat.address().port}`, routeOf: async () => 'chat' });
  await new Promise(r => proxy.on('listening', r));
  try {
    const ev = await events(await fetch(`http://127.0.0.1:${port}/v1/messages`, { method: 'POST', headers: { 'x-api-key': 'K' }, body: JSON.stringify({ model: 'm', stream: true, messages: [] }) }));
    assert.deepEqual(ev.map(e => e.event), ['message_start', 'content_block_start', 'content_block_delta', 'content_block_delta', 'content_block_delta', 'content_block_stop',
      'content_block_start', 'content_block_delta', 'content_block_stop', 'message_delta', 'message_stop']);
    assert.equal(ev[1].data.content_block.type, 'thinking');
    assert.equal(ev[2].data.delta.thinking + ev[3].data.delta.thinking, 'let me think');
    assert.equal(ev[4].data.delta.type, 'signature_delta');
  } finally { proxy.close(); chat.close(); }
  const out = toChat({ model: 'm', messages: [{ role: 'assistant', content: [{ type: 'thinking', thinking: 'plan', signature: 's' }, { type: 'tool_use', id: 't', name: 'N', input: {} }] }] });
  assert.equal(out.messages[0].reasoning_content, 'plan');
});
