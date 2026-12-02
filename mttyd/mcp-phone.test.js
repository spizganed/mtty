import test from 'node:test';
import assert from 'node:assert/strict';
import { handle, agentName, TOOLS } from './mcp-phone.mjs';

test('initialize names the agent; tools/list has every tool with a description', async () => {
  const state = {};
  const init = await handle({ jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '2025-06-18', clientInfo: { name: 'claude-code' } } }, null, state);
  assert.equal(init.result.serverInfo.name, 'mtty-phone');
  assert.equal(state.agent, 'Claude Code');
  const list = await handle({ jsonrpc: '2.0', id: 2, method: 'tools/list' }, null, state);
  assert.equal(list.result.tools.length, TOOLS.length);
  for (const t of list.result.tools) assert.ok(t.description.length > 20, t.name);
  assert.equal(await handle({ jsonrpc: '2.0', method: 'notifications/initialized' }, null, state), null);
});

test('tools/call maps arguments to the mtty-api call and passes the agent name', async () => {
  const calls = [];
  const api = async (cmd, text, from) => { calls.push([cmd, text, from]); return cmd === 'location' ? { ok: false, error: 'no access' } : { ok: true, text: 'yes' }; };
  const state = { agent: 'Codex' };
  const r = await handle({ jsonrpc: '2.0', id: 3, method: 'tools/call', params: { name: 'ask_user', arguments: { question: 'Go?' } } }, api, state);
  assert.deepEqual(r.result.content, [{ type: 'text', text: 'yes' }]);
  assert.deepEqual(JSON.parse(calls[0][1]), { kind: 'confirm', question: 'Go?', options: [] });
  assert.equal(calls[0][2], 'Codex');
  const loc = await handle({ jsonrpc: '2.0', id: 4, method: 'tools/call', params: { name: 'location' } }, api, state);
  assert.equal(loc.result.isError, true);
  const n = await handle({ jsonrpc: '2.0', id: 5, method: 'tools/call', params: { name: 'notify', arguments: { title: 'a\nb', text: 'c' } } }, api, state);
  assert.ok(n.result);
  assert.equal(calls[2][1], 'a b\nc');
  const bad = await handle({ jsonrpc: '2.0', id: 6, method: 'tools/call', params: { name: 'nope' } }, api, state);
  assert.equal(bad.error.code, -32602);
  assert.equal(agentName('codex-mcp-client'), 'Codex');
});

test('delegate maps to the delegate call that mttyd runs itself', async () => {
  const calls = [];
  const api = async (cmd, text) => { calls.push([cmd, text]); return { ok: true, text: 'ok' }; };
  await handle({ jsonrpc: '2.0', id: 7, method: 'tools/call', params: { name: 'delegate', arguments: { harness: 'codex', prompt: 'hi', role: 'R' } } }, api, {});
  assert.equal(calls[0][0], 'delegate');
  assert.deepEqual(JSON.parse(calls[0][1]), { harness: 'codex', prompt: 'hi', role: 'R' });
});

test('Codex and OpenCode get the MCP servers of mtty in their own config form', async () => {
  const { codexMcpArgs } = await import('./codex-bridge.mjs');
  const { opencodeMcpEnv } = await import('./opencode-bridge.mjs');
  const cfg = { mcpServers: { phone: { command: 'mtty-api', args: ['mcp'] }, 'bad name': { command: 'x' } } };
  assert.deepEqual(codexMcpArgs(cfg), ['-c', 'mcp_servers.phone.command="mtty-api"', '-c', 'mcp_servers.phone.args=["mcp"]', '-c', 'mcp_servers.phone.env_vars=["MTTY_SESSION","MTTY_PORT"]']);
  assert.deepEqual(codexMcpArgs(null), []);
  const env = JSON.parse(opencodeMcpEnv({ mcpServers: { phone: cfg.mcpServers.phone } }, '{"model":"m","mcp":{"phone":{"type":"remote"}}}').OPENCODE_CONFIG_CONTENT);
  assert.equal(env.model, 'm');
  assert.equal(env.mcp.phone.type, 'remote'); // the user's own server wins
  assert.deepEqual(JSON.parse(opencodeMcpEnv(cfg, '').OPENCODE_CONFIG_CONTENT).mcp.phone, { type: 'local', command: ['mtty-api', 'mcp'], enabled: true });
  assert.deepEqual(opencodeMcpEnv(null, ''), {});
  const phone = { url: 'http://127.0.0.1:8767/mcp', headers: { 'X-Mtty-Token': 't', 'X-Mtty-Session': 's' } };
  assert.deepEqual(JSON.parse(opencodeMcpEnv(cfg, '', phone).OPENCODE_CONFIG_CONTENT).mcp.phone, { type: 'remote', ...phone, enabled: true });
});
