// A local proxy that lets Claude Code use the OpenCode Go models that only speak the OpenAI format (DeepSeek, GLM, Kimi, MiMo ...).
// Claude Code sends Anthropic requests (POST /v1/messages) to this proxy. For a model on the Anthropic route the proxy passes the
// request on as it is. For any other model it turns the request into OpenAI chat completions, and turns the answer, also a
// stream, back into Anthropic events. The reasoning of a model (`reasoning_content`) becomes a thinking block. The proxy keeps no key: it passes on the key that Claude Code sends.
import { createServer } from 'node:http';
import { randomBytes } from 'node:crypto';

const MAX_BODY = 64 * 1024 * 1024;
const id = prefix => `${prefix}_${randomBytes(12).toString('hex')}`;

const textOf = content => typeof content === 'string' ? content : (content || []).filter(b => b.type === 'text').map(b => b.text).join('\n');

/** An Anthropic request body as an OpenAI chat completions body. */
export function toChat(body) {
  const messages = [];
  // The ids of the tool calls that are in the list. A result for any other id has no call before it, and OpenAI rejects it.
  const called = new Set();
  const system = textOf(body.system);
  if (system) messages.push({ role: 'system', content: system });
  for (const m of body.messages || []) {
    if (typeof m.content === 'string') messages.push({ role: m.role, content: m.content });
    else {
      const blocks = m.content || [];
      if (m.role === 'assistant') {
        const calls = blocks.filter(b => b.type === 'tool_use').map(b => ({
          id: b.id, type: 'function', function: { name: b.name, arguments: JSON.stringify(b.input ?? {}) },
        }));
        const text = textOf(blocks);
        // A turn with nothing in it gives nothing. It is in a history that was cut or resumed, and OpenAI rejects it.
        if (text || calls.length) {
          calls.forEach(c => called.add(c.id));
          const msg = { role: 'assistant', content: text || (calls.length ? null : '') };
          if (calls.length) {
            msg.tool_calls = calls;
            // DeepSeek wants its own reasoning back in a turn that has tool calls. Other turns do not need it.
            const thinking = blocks.filter(b => b.type === 'thinking' && b.thinking).map(b => b.thinking).join('\n');
            if (thinking) msg.reasoning_content = thinking;
          }
          messages.push(msg);
        }
        continue;
      }
      // A tool result is a message of its own and must follow the assistant message with the call, so it goes first.
      // A result whose call is gone (a resumed or cut history) is left out: OpenAI answers 400 for an unknown id.
      for (const b of blocks.filter(b => b.type === 'tool_result' && called.has(b.tool_use_id))) {
        messages.push({ role: 'tool', tool_call_id: b.tool_use_id, content: (b.is_error ? 'Error: ' : '') + textOf(b.content) });
      }
      const parts = blocks.flatMap(b => {
        if (b.type === 'text') return [{ type: 'text', text: b.text }];
        if (b.type === 'image' && b.source?.type === 'base64') return [{ type: 'image_url', image_url: { url: `data:${b.source.media_type};base64,${b.source.data}` } }];
        return [];
      });
      if (parts.length) messages.push({ role: 'user', content: parts.every(p => p.type === 'text') ? parts.map(p => p.text).join('\n') : parts });
    }
  }
  const out = { model: body.model, messages };
  if (body.max_tokens) out.max_tokens = body.max_tokens;
  if (body.temperature != null) out.temperature = body.temperature;
  if (body.top_p != null) out.top_p = body.top_p;
  if (body.stop_sequences?.length) out.stop = body.stop_sequences;
  const tools = (body.tools || []).filter(t => t.input_schema); // server tools (web search) have no schema: the other models cannot run them
  if (tools.length) {
    out.tools = tools.map(t => ({ type: 'function', function: { name: t.name, description: t.description || '', parameters: t.input_schema } }));
    const c = body.tool_choice;
    if (c?.type === 'any') out.tool_choice = 'required';
    else if (c?.type === 'tool') out.tool_choice = { type: 'function', function: { name: c.name } };
    else if (c?.type === 'none') out.tool_choice = 'none';
    if (c?.disable_parallel_tool_use) out.parallel_tool_calls = false;
  }
  if (body.stream) { out.stream = true; out.stream_options = { include_usage: true }; }
  return out;
}

const STOP = { stop: 'end_turn', length: 'max_tokens', tool_calls: 'tool_use', function_call: 'tool_use', content_filter: 'end_turn' };

/** An OpenAI chat completion as an Anthropic message. */
export function fromChat(res, model) {
  const msg = res.choices?.[0]?.message || {};
  const content = [];
  const reasoning = msg.reasoning_content || msg.reasoning;
  if (reasoning) content.push({ type: 'thinking', thinking: reasoning, signature: 'meowtty' });
  if (msg.content) content.push({ type: 'text', text: msg.content });
  for (const c of msg.tool_calls || []) {
    let input = {};
    try { input = JSON.parse(c.function?.arguments || '{}'); } catch {}
    content.push({ type: 'tool_use', id: c.id || id('toolu'), name: c.function?.name, input });
  }
  if (!content.length) content.push({ type: 'text', text: '' });
  return {
    id: id('msg'), type: 'message', role: 'assistant', model, content,
    stop_reason: STOP[res.choices?.[0]?.finish_reason] || 'end_turn', stop_sequence: null,
    usage: { input_tokens: res.usage?.prompt_tokens || 0, output_tokens: res.usage?.completion_tokens || 0 },
  };
}

/**
 * Turns the OpenAI stream into Anthropic events. `emit(event, data)` writes one event. Call `chunk(json)` per chunk and `end()` once.
 * `inputTokens` is the estimate of the request: OpenAI reports the real count only in its last chunk, and Claude Code reads
 * the input tokens of a stream from message_start. Without it the context of a Go model shows 0.
 */
export function streamConverter(model, emit, inputTokens = 0) {
  let started = false;
  let open = null; // { index, kind }
  let next = 0;
  const tools = new Map(); // OpenAI tool call index -> block index
  let finish = null;
  let usage = { input_tokens: inputTokens, output_tokens: 0 };

  const start = () => {
    if (started) return;
    started = true;
    emit('message_start', { type: 'message_start', message: { id: id('msg'), type: 'message', role: 'assistant', model, content: [], stop_reason: null, stop_sequence: null, usage } });
  };
  const close = () => {
    // The Anthropic format ends a thinking block with a signature. The other models have none: a fixed text stands in.
    if (open?.kind === 'thinking') emit('content_block_delta', { type: 'content_block_delta', index: open.index, delta: { type: 'signature_delta', signature: 'meowtty' } });
    if (open) emit('content_block_stop', { type: 'content_block_stop', index: open.index });
    open = null;
  };
  const think = s => {
    start();
    if (open?.kind !== 'thinking') {
      close();
      open = { index: next++, kind: 'thinking' };
      emit('content_block_start', { type: 'content_block_start', index: open.index, content_block: { type: 'thinking', thinking: '', signature: '' } });
    }
    emit('content_block_delta', { type: 'content_block_delta', index: open.index, delta: { type: 'thinking_delta', thinking: s } });
  };
  const text = s => {
    start();
    if (open?.kind !== 'text') {
      close();
      open = { index: next++, kind: 'text' };
      emit('content_block_start', { type: 'content_block_start', index: open.index, content_block: { type: 'text', text: '' } });
    }
    emit('content_block_delta', { type: 'content_block_delta', index: open.index, delta: { type: 'text_delta', text: s } });
  };
  const tool = tc => {
    start();
    const key = tc.index ?? 0;
    if (!tools.has(key)) {
      close();
      const index = next++;
      tools.set(key, index);
      open = { index, kind: 'tool', key };
      emit('content_block_start', { type: 'content_block_start', index, content_block: { type: 'tool_use', id: tc.id || id('toolu'), name: tc.function?.name || '', input: {} } });
    }
    const args = tc.function?.arguments;
    if (args) emit('content_block_delta', { type: 'content_block_delta', index: tools.get(key), delta: { type: 'input_json_delta', partial_json: args } });
  };

  return {
    chunk(j) {
      if (j.usage) usage = { input_tokens: j.usage.prompt_tokens || usage.input_tokens, output_tokens: j.usage.completion_tokens || 0 };
      const choice = j.choices?.[0];
      if (!choice) return;
      const d = choice.delta || {};
      if (d.reasoning_content || d.reasoning) think(d.reasoning_content || d.reasoning);
      if (d.content) text(d.content);
      for (const tc of d.tool_calls || []) tool(tc);
      if (choice.finish_reason) finish = choice.finish_reason;
    },
    end() {
      start();
      if (!next) text(''); // an empty answer still has one block
      close();
      emit('message_delta', { type: 'message_delta', delta: { stop_reason: STOP[finish] || 'end_turn', stop_sequence: null }, usage: { input_tokens: usage.input_tokens, output_tokens: usage.output_tokens } });
      emit('message_stop', { type: 'message_stop' });
    },
  };
}

const errorType = status => ({ 400: 'invalid_request_error', 401: 'authentication_error', 403: 'permission_error', 404: 'not_found_error', 429: 'rate_limit_error' }[status] || (status >= 500 ? 'api_error' : 'invalid_request_error'));
const sendError = (res, status, message) => {
  if (res.headersSent) { res.end(); return; }
  res.writeHead(status, { 'content-type': 'application/json' });
  res.end(JSON.stringify({ type: 'error', error: { type: errorType(status), message } }));
};

/**
 * OpenCode Go asks for a stable session id in `x-opencode-session` (to route and cache) and for the user agent of the real client.
 * Claude Code sends its own session id in a header, and in the user id of the request.
 */
const fallbackSession = id('session');
function goHeaders(req, body, key) {
  const fromUser = JSON.stringify(body.metadata?.user_id ?? '').match(/session.{0,16}?([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/i)?.[1];
  return {
    authorization: `Bearer ${key}`,
    'x-opencode-session': req.headers['x-claude-code-session-id'] || fromUser || fallbackSession,
    'user-agent': req.headers['user-agent'] || 'meowtty-agentd/1.0',
  };
}

const readBody = req => new Promise((resolve, reject) => {
  const parts = [];
  let size = 0;
  req.on('data', c => { size += c.length; if (size > MAX_BODY) { reject(new Error('request too large')); req.destroy(); } else parts.push(c); });
  req.on('end', () => resolve(Buffer.concat(parts)));
  req.on('error', reject);
});

/**
 * Starts the proxy on 127.0.0.1:[port].
 * `anthropicUrl`: the Anthropic route (Claude Code adds /v1/messages). `chatUrl`: the OpenAI base (/chat/completions is added).
 * `routeOf(model)`: resolves to 'anthropic' or 'chat'.
 */
export function startGoProxy({ port, anthropicUrl, chatUrl, routeOf, log = () => {} }) {
  const server = createServer(async (req, res) => {
    const abort = new AbortController();
    res.on('close', () => { if (!res.writableEnded) abort.abort(); });
    try {
      const url = req.url.split('?')[0];
      if (req.method !== 'POST' || !['/v1/messages', '/v1/messages/count_tokens'].includes(url)) return sendError(res, 404, `No route for ${req.method} ${url}`);
      const raw = await readBody(req);
      const body = JSON.parse(raw.toString() || '{}');
      const key = req.headers['x-api-key'] || (req.headers.authorization || '').replace(/^Bearer\s+/i, '');
      if (url.endsWith('/count_tokens')) {
        res.writeHead(200, { 'content-type': 'application/json' });
        return res.end(JSON.stringify({ input_tokens: Math.ceil(raw.length / 4) })); // a rough count: the other models have no counter
      }
      const route = await routeOf(body.model);
      if (route === 'anthropic') {
        const headers = { ...goHeaders(req, body, key), 'content-type': 'application/json', 'anthropic-version': req.headers['anthropic-version'] || '2023-06-01' };
        if (req.headers['anthropic-beta']) headers['anthropic-beta'] = req.headers['anthropic-beta'];
        const up = await fetch(`${anthropicUrl}/v1/messages`, { method: 'POST', headers, body: raw, signal: abort.signal });
        res.writeHead(up.status, { 'content-type': up.headers.get('content-type') || 'application/json', 'cache-control': 'no-cache' });
        if (up.body) for await (const c of up.body) res.write(c);
        return res.end();
      }
      const sent = toChat(body);
      const up = await fetch(`${chatUrl}/chat/completions`, {
        method: 'POST', headers: { ...goHeaders(req, body, key), 'content-type': 'application/json' },
        body: JSON.stringify(sent), signal: abort.signal,
      });
      if (!up.ok) {
        const text = await up.text();
        // The rejected request goes in the log too: its shape says what the provider did not accept.
        const shape = sent.messages.map(m => m.role + (m.tool_calls ? `(${m.tool_calls.length})` : '') + (typeof m.content === 'string' && m.content ? '' : '[]')).join(' ');
        log(`chat ${body.model}: ${up.status} ${text.slice(0, 2000)}\n  request: ${shape}`);
        return sendError(res, up.status, text.slice(0, 2000) || `The model route answered ${up.status}`);
      }
      if (!body.stream) {
        res.writeHead(200, { 'content-type': 'application/json' });
        return res.end(JSON.stringify(fromChat(await up.json(), body.model)));
      }
      res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-cache', connection: 'keep-alive' });
      // The other models report the input count only at the end: a rough count from the request body fills message_start.
      const conv = streamConverter(body.model, (event, data) => res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`), Math.ceil(raw.length / 4));
      let buf = '';
      const decoder = new TextDecoder();
      for await (const c of up.body) {
        buf += decoder.decode(c, { stream: true });
        let nl;
        while ((nl = buf.indexOf('\n')) >= 0) {
          const line = buf.slice(0, nl).trim();
          buf = buf.slice(nl + 1);
          if (!line.startsWith('data:')) continue;
          const data = line.slice(5).trim();
          if (data === '[DONE]') continue;
          try { conv.chunk(JSON.parse(data)); } catch (e) { log(`bad chunk: ${e.message}`); }
        }
      }
      conv.end();
      res.end();
    } catch (e) {
      if (e.name !== 'AbortError') { log(`proxy: ${e.message}`); sendError(res, 502, e.message); }
    }
  });
  server.on('error', e => log(`go proxy: ${e.message}`));
  server.listen(port, '127.0.0.1');
  return server;
}
