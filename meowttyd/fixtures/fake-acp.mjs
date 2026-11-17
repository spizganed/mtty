#!/usr/bin/env node
// A fake `agy acp` for the tests: it answers like the real one (docs/ANTIGRAVITY.md): a thought, a command that asks, a reply.
import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = (u) => w({ method: 'session/update', params: { sessionId: 's1', update: u } });
let promptId = null;
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'fake' } } });
  // session/load replays the old chat as updates before it answers (the bridge must skip them).
  else if (m.method === 'session/load') {
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'old reply' } });
    w({ id: m.id, result: { models: { currentModelId: 'm-low', availableModels: [{ modelId: 'm-low', name: 'M Low' }, { modelId: 'm-high', name: 'M High' }] } } });
  } else if (m.method === 'session/new') w({ id: m.id, result: { sessionId: 's1', models: { currentModelId: 'm-low', availableModels: [{ modelId: 'm-low', name: 'M Low' }] } } });
  // A prompt about subagents starts one in the background (invoke_subagent) and ends the turn at once, as agy does.
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('subagent')) {
    const call = { toolCallId: 'call_9', name: 'invoke_subagent', kind: 'other', title: 'Run invoke_subagent', rawInput: { Role: 'Counter', Prompt: 'count', TypeName: 'self' } };
    upd({ sessionUpdate: 'tool_call', ...call, status: 'in_progress' });
    upd({ sessionUpdate: 'tool_call_update', ...call, status: 'completed' });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
    // Later agy answers on its own, with no turn: text, then a usage_update.
    setTimeout(() => { upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Sub done.' } }); upd({ sessionUpdate: 'usage_update', used: 5, size: 100 }); }, 300);
  } else if (m.method === 'session/prompt') {
    promptId = m.id;
    upd({ sessionUpdate: 'agent_thought_chunk', content: { type: 'text', text: 'thinking' } });
    const call = { toolCallId: 't1', name: 'run_command', kind: 'execute', title: 'ls', rawInput: { CommandLine: 'ls' }, status: 'pending' };
    upd({ sessionUpdate: 'tool_call', ...call });
    w({ id: 'p1', method: 'session/request_permission', params: { sessionId: 's1', toolCall: call, options: [{ optionId: 'allow', name: 'Allow', kind: 'allow_once' }, { optionId: 'deny', name: 'Deny', kind: 'reject_once' }] } });
  } else if (m.id === 'p1') {
    const ok = m.result?.outcome?.optionId === 'allow';
    upd({ sessionUpdate: 'tool_call_update', toolCallId: 't1', kind: 'execute', status: ok ? 'completed' : 'failed', rawOutput: { output: 'Command exited with code 0.\n\nCommand output:\nfile.txt' } });
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: ok ? 'Done.' : 'Denied.' } });
    w({ id: promptId, result: { stopReason: 'end_turn', usage: { inputTokens: 10, outputTokens: 2 } } });
  }
});
