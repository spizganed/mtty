#!/usr/bin/env node
// A fake `agy acp` for the tests: it answers like the real one (docs/ANTIGRAVITY.md): a thought, a command that asks, a reply.
import { createInterface } from 'node:readline';
import { spawnSync } from 'node:child_process';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = (u) => w({ method: 'session/update', params: { sessionId: 's1', update: u } });
let promptId = null;
let terminal = false, termId = null, signedIn = false;
const MODES = {
  modes: { currentModeId: 'default', availableModes: [{ id: 'default', name: 'Default' }, { id: 'accept-edits', name: 'Accept edits' }, { id: 'auto', name: 'Auto' }, { id: 'plan', name: 'Plan' }] },
  configOptions: [{ id: 'thought_level', name: 'Thinking Level', category: 'thought_level', type: 'select', currentValue: 'high', options: [{ value: 'low', name: 'Low' }, { value: 'medium', name: 'Medium' }, { value: 'high', name: 'High' }] }],
};
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') { terminal = !!m.params?.clientCapabilities?.terminal; w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'fake' }, agentCapabilities: { loadSession: true, sessionCapabilities: { close: {}, ...(process.env.FAKE_ACP_DIRS && { additionalDirectories: {} }) } }, ...(process.env.FAKE_ACP_AUTH && { authMethods: [{ id: 'setup', name: 'Setup', type: 'terminal' }, { id: 'cached', name: 'Cached' }, { id: 'web', name: 'Web' }] }) } }); }
  // Sign-in (FAKE_ACP_AUTH=1): no session until signed in; "cached" fails, "web" opens the page with xdg-open, then works.
  else if (m.method === 'session/new' && process.env.FAKE_ACP_AUTH && !signedIn) w({ id: m.id, error: { code: -32000, message: 'Authentication required' } });
  else if (m.method === 'authenticate') {
    process.stderr.write(`AUTH ${m.params.methodId}\n`);
    if (m.params.methodId !== 'web') w({ id: m.id, error: { code: -32000, message: 'no cached token' } });
    else { spawnSync('xdg-open', ['https://example.com/login?code=1']); setTimeout(() => { signedIn = true; w({ id: m.id, result: {} }); }, 1200); }
  }
  // A turn that Hermes lost in a restart: every prompt fails with Internal error, and the reason is only in data.details.
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('lost turn')) w({ id: m.id, error: { code: -32603, message: 'Internal error', data: { details: 'unknown_execution: a turn in this session was lost. Send `/discard abc` here, then continue.' } } });
  // A checklist (as Grok sends it): two plan updates in one turn.
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('plan it')) {
    upd({ sessionUpdate: 'plan', entries: [{ content: 'A', priority: 'medium', status: 'in_progress' }, { content: 'B', priority: 'medium', status: 'pending' }] });
    upd({ sessionUpdate: 'plan', entries: [{ content: 'A', priority: 'medium', status: 'completed' }, { content: 'B', priority: 'medium', status: 'odd' }] });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  }
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('name it')) {
    upd({ sessionUpdate: 'session_info_update', title: 'A fine name' });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  }
  else if (m.method === 'session/close') { process.stderr.write(`CLOSE ${m.params.sessionId}\n`); w({ id: m.id, result: {} }); }
  // A command in a client terminal, as Grok runs it: terminal/create, the tool call with the terminal, wait, output, release.
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('in a terminal')) {
    if (!terminal) { upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'No terminal.' } }); w({ id: m.id, result: { stopReason: 'end_turn' } }); return; }
    promptId = m.id;
    // Grok: the call comes first, with its command and no terminal; the output comes back as text at the end.
    if (process.env.FAKE_ACP_GROK) upd({ sessionUpdate: 'tool_call', toolCallId: 'tt', kind: 'execute', title: 'Run Command', status: 'in_progress', _meta: { 'x.ai/tool': { input: { command: "printf 'one\\n'" } } } });
    w({ id: 'tc', method: 'terminal/create', params: { sessionId: 's1', command: "printf 'one\\n'; sleep 0.8; printf 'two\\n'", outputByteLimit: 1000 } });
  } else if (m.id === 'tc') {
    termId = m.result.terminalId;
    if (!process.env.FAKE_ACP_GROK) upd({ sessionUpdate: 'tool_call', toolCallId: 'tt', kind: 'execute', title: 'printf', rawInput: { command: 'printf' }, status: 'in_progress', content: [{ type: 'terminal', terminalId: termId }] });
    w({ id: 'tw', method: 'terminal/wait_for_exit', params: { sessionId: 's1', terminalId: termId } });
  } else if (m.id === 'tw') {
    process.stderr.write(`EXIT ${JSON.stringify(m.result)}\n`);
    w({ id: 'to', method: 'terminal/output', params: { sessionId: 's1', terminalId: termId } });
  } else if (m.id === 'to') {
    process.stderr.write(`OUTPUT ${JSON.stringify(m.result)}\n`);
    // Grok releases the terminal first and sends the output as text with the done mark.
    if (!process.env.FAKE_ACP_GROK) upd({ sessionUpdate: 'tool_call_update', toolCallId: 'tt', status: 'completed', content: [{ type: 'terminal', terminalId: termId }] });
    w({ id: 'tr', method: 'terminal/release', params: { sessionId: 's1', terminalId: termId } });
  } else if (m.id === 'tr') {
    if (process.env.FAKE_ACP_GROK) upd({ sessionUpdate: 'tool_call_update', toolCallId: 'tt', status: 'completed', content: [{ type: 'content', content: { type: 'text', text: 'one\ntwo\n' } }] });
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Ran.' } });
    w({ id: promptId, result: { stopReason: 'end_turn' } });
  }
  // session/load replays the old chat as updates before it answers (the bridge must skip them).
  else if (m.method === 'session/load') {
    process.stderr.write(`LOAD ${JSON.stringify(m.params.additionalDirectories || [])}\n`);
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'old reply' } });
    w({ id: m.id, result: { models: { currentModelId: 'm-low', availableModels: [{ modelId: 'm-low', name: 'M Low' }, { modelId: 'm-high', name: 'M High' }] } } });
  } else if (m.method === 'session/new') { process.stderr.write(`NEW ${JSON.stringify(m.params.additionalDirectories || [])}\n`); w({ id: m.id, result: { sessionId: 's1', models: { currentModelId: 'm-low', availableModels: [{ modelId: 'm-low', name: 'M Low' }] }, ...(process.env.FAKE_ACP_MODES && MODES) } }); }
  // The modes and the thinking level of agy 1.5.13 (FAKE_ACP_MODES=1). Each change is answered and written to stderr for the test.
  else if (m.method === 'session/set_model') { process.stderr.write(`MODEL ${m.params.modelId}\n`); w({ id: m.id, result: {} }); }
  else if (m.method === 'session/set_mode' || m.method === 'session/set_config_option') { process.stderr.write(`SET ${JSON.stringify(m.params)}\n`); w({ id: m.id, result: {} }); }
  // agy 1.5.13: ask_question stays pending, the question comes again as text, and the turn ends.
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('ask me')) {
    const q = { questions: [{ is_multi_select: false, options: ['(Recommended) Red', 'Green'], question: 'Which color?' }] };
    upd({ sessionUpdate: 'tool_call', toolCallId: 'call_q', name: 'ask_question', args: q, status: 'pending', kind: 'other', title: 'Run ask_question', rawInput: q });
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Which color?' } });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  } else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('Which color?')) {
    process.stderr.write(`ANSWER ${JSON.stringify(m.params.prompt)}\n`);
    upd({ sessionUpdate: 'tool_call_update', toolCallId: 'call_q', name: 'ask_question', kind: 'other', title: 'Run ask_question', status: 'completed' }); // as agy does
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Nice.' } });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  }
  // Plan mode of agy 1.5.13: plan.md with RequestFeedback, then a request in text. The approval goes on as a message.
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('make a plan')) {
    const raw = { ArtifactMetadata: { RequestFeedback: true, Summary: 'Plan' }, Content: '# Plan\n\nCreate hello.txt.', Path: '/brain/plan.md' };
    upd({ sessionUpdate: 'tool_call', toolCallId: 'call_p', name: 'write_file', args: raw, rawInput: raw, kind: 'edit', title: 'File plan.md', status: 'in_progress' });
    upd({ sessionUpdate: 'tool_call_update', toolCallId: 'call_p', name: 'write_file', args: raw, rawInput: raw, kind: 'edit', title: 'File plan.md', status: 'completed' });
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Please approve the plan.' } });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  } else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('approve the plan')) {
    process.stderr.write(`APPROVED ${JSON.stringify(m.params.prompt)}\n`);
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  }
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('leave plan')) {
    upd({ sessionUpdate: 'current_mode_update', currentModeId: 'default' });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  }
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('schedule recurring')) {
    const call = { toolCallId: 's_rec', name: 'schedule', kind: 'other', title: 'Run schedule', rawInput: { CronExpression: '*/5 * * * *', Prompt: 'ping' } };
    upd({ sessionUpdate: 'tool_call', ...call, status: 'in_progress' });
    upd({ sessionUpdate: 'tool_call_update', ...call, status: 'completed', rawOutput: { output: 'Tool is running as a background task with task id: c1/task-264\nTask Description: Cron' } });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  }
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('kill task')) {
    const call = { toolCallId: 'k_1', name: 'manage_task', kind: 'other', title: 'Run manage_task', rawInput: { Action: 'kill', TaskId: 'c1/task-264' } };
    upd({ sessionUpdate: 'tool_call', ...call, status: 'in_progress' });
    upd({ sessionUpdate: 'tool_call_update', ...call, status: 'completed', rawOutput: { output: 'Task "c1/task-264" cancelled.' } });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  }
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('slow turn')) {
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'first' } });
    setTimeout(() => w({ id: m.id, result: { stopReason: 'end_turn' } }), 150);
  }
  else if (m.method === 'session/prompt' && JSON.stringify(m.params.prompt).includes('steer me')) {
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'steered' } });
    setTimeout(() => w({ id: m.id, result: { stopReason: 'end_turn' } }), 200);
  }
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
