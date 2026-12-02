// The subagents of an Antigravity chat, from the files of agy (shapes from a real agy 2026-11-17).
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { agyEndNotice, agySubagentSteps, agySubagents, io } from './agy-subagents.js';
import { agyTranscript } from './agy.js';

const brain = mkdtempSync(join(tmpdir(), 'agy-brain-'));
const put = (id, path, o) => { const f = join(brain, id, '.system_generated', path); mkdirSync(join(f, '..'), { recursive: true }); writeFileSync(f, typeof o === 'string' ? o : JSON.stringify(o)); };
put('p', 'subagents/a.json', { conversationId: 'a', subagentDescriptor: { typeName: 'self', role: 'File Counter' }, state: 'SUBAGENT_STATE_ALIVE' });
put('p', 'subagents/b.json', { conversationId: 'b', subagentDescriptor: { typeName: 'self', role: 'Timer' }, state: 'SUBAGENT_STATE_ALIVE' });
put('a', 'messages/m1.json', { sender: 'p', recipient: 'a', content: 'count', sourceMetadata: { tool: { toolCall: { id: 'call_1', name: 'invoke_subagent' } } } });
put('a', 'messages/read.json', { m1: true });
put('b', 'messages/m2.json', { sender: 'p', recipient: 'b', content: 'wait', sourceMetadata: { tool: { toolCall: { id: 'call_2' } } } });
put('p', 'messages/m3.json', { sender: 'system', recipient: 'p', content: "Subagent a has gone idle. This was the subagent's most recent response: 1520 files" });
put('a', 'logs/transcript.jsonl', [
  { step_index: 0, source: 'SYSTEM', type: 'SYSTEM_MESSAGE', created_at: '2026-11-17T22:43:17Z', content: '<SYSTEM_MESSAGE>\n[Message] sender=p content=Count the files.\n</SYSTEM_MESSAGE>' },
  { step_index: 1, source: 'SYSTEM', type: 'ERROR_MESSAGE', error: 'API error (attempt 1): 429' },
  { step_index: 2, source: 'MODEL', type: 'PLANNER_RESPONSE', thinking: 'Plan.', tool_calls: [{ name: 'run_command', args: { CommandLine: '"find /usr/include | wc -l"', toolSummary: '"Count"' } }] },
  { step_index: 3, source: 'MODEL', type: 'PLANNER_RESPONSE', content: '1520 files' },
].map(JSON.stringify).join('\n') + '\n');

test('agySubagents: the role, the tool call and the end of each subagent', () => {
  const list = agySubagents('p', brain).sort((x, y) => x.id.localeCompare(y.id));
  assert.deepEqual(list, [
    { id: 'a', role: 'File Counter', tool: 'call_1', done: true, result: '1520 files' },
    { id: 'b', role: 'Timer', tool: 'call_2', done: false, result: null },
  ]);
  assert.deepEqual(agySubagents('missing', brain), []);
  assert.deepEqual(agySubagents('../x', brain), []);
});

test('agySubagentSteps: the steps of a subagent as chat items', () => {
  const s = agySubagentSteps('p', 'call_1', brain);
  assert.equal(s.title, 'File Counter');
  assert.equal(s.done, true);
  assert.deepEqual(s.items.map(i => i.kind), ['user', 'error', 'thinking', 'tool', 'text']);
  assert.equal(s.items[0].text, 'Count the files.');
  assert.deepEqual([s.items[3].name, s.items[3].input.command], ['Bash', 'find /usr/include | wc -l']);
  assert.equal(agySubagentSteps('p', 'call_x', brain), null);
  assert.deepEqual(agyTranscript().feed('not json'), []);
});

test('agyEndNotice: a task notification that names the call', () => {
  assert.equal(agyEndNotice({ tool: 'call_1', role: 'R', result: 'a <b>\nc' }), '<task-notification><tool-use-id>call_1</tool-use-id><summary>R ended: a ‹b> c</summary></task-notification>');
  assert.equal(agyEndNotice({ tool: 'call_1', role: 'R', result: null }), '<task-notification><tool-use-id>call_1</tool-use-id><summary>R ended</summary></task-notification>');
});

test('agyTranscript and agySubagentSteps: a terminal subagent, from its start to its message (shapes of agy 1.5.13)', () => {
  put('a', 'messages/m1.json', { sender: 'p', recipient: 'a', content: 'count' }); // a terminal call has no ACP id
  put('p', 'logs/transcript.jsonl', [
    { step_index: 0, source: 'MODEL', type: 'PLANNER_RESPONSE', tool_calls: [{ name: 'invoke_subagent', args: { Role: '"File Counter"', Prompt: '"Count."' } }] },
    { step_index: 1, source: 'MODEL', type: 'GENERIC', status: 'DONE', content: 'Created the following subagent:\n{\n  "conversationId":  "a",\n  "logAbsoluteUri":  "file:///x"\n}' },
    { step_index: 2, source: 'SYSTEM', type: 'SYSTEM_MESSAGE', content: '<SYSTEM_MESSAGE>\n[Message] timestamp=2026-11-20T03:55:04Z sender=a priority=MESSAGE_PRIORITY_HIGH content=1520 files\n</SYSTEM_MESSAGE>' },
  ].map(JSON.stringify).join('\n') + '\n');
  const r = agyTranscript();
  const items = ['0', '1', '2'].flatMap((_, k) => r.feed(JSON.stringify([
    { step_index: 0, type: 'PLANNER_RESPONSE', tool_calls: [{ name: 'invoke_subagent', args: { Role: '"File Counter"' } }] },
    { step_index: 1, type: 'GENERIC', content: 'Created the following subagent:\n{ "conversationId":  "a" }' },
    { step_index: 2, type: 'SYSTEM_MESSAGE', content: '[Message] sender=a content=done' },
  ][k])));
  assert.equal(items[0].name, 'Task');
  assert.deepEqual([items[1].running, items[1].child, items[1].tool], [true, 'a', 'agy0.0']);
  assert.deepEqual([items[2].kind, items[2].tool], ['notice', 'agy0.0']);
  const s = agySubagentSteps('p', 'agy0.0', brain);
  assert.equal(s.title, 'File Counter');
  assert.equal(s.done, true);
  assert.equal(s.items[0].text, 'Count the files.');
  assert.equal(agySubagentSteps('p', 'agy9.0', brain), null);
});

test('agySubagents 1.5.21: direct sender message and force-cancel system notice end subagents', () => {
  const b2 = mkdtempSync(join(tmpdir(), 'agy-brain2-'));
  const w = (id, path, o) => { const f = join(b2, id, '.system_generated', path); mkdirSync(join(f, '..'), { recursive: true }); writeFileSync(f, JSON.stringify(o)); };
  w('p', 'subagents/s1.json', { conversationId: 's1', subagentDescriptor: { typeName: 'research', role: 'Inspector' }, state: 'SUBAGENT_STATE_ALIVE' });
  w('p', 'subagents/s2.json', { conversationId: 's2', subagentDescriptor: { typeName: 'research', role: 'Stopped' }, state: 'SUBAGENT_STATE_ALIVE' });
  w('s1', 'messages/m1.json', { sender: 'p', recipient: 's1', timestamp: '2026-12-01T16:18:00Z', sourceMetadata: { tool: { toolCall: { id: 'c1' } } } });
  w('s2', 'messages/m1.json', { sender: 'p', recipient: 's2', timestamp: '2026-12-01T16:18:00Z', sourceMetadata: { tool: { toolCall: { id: 'c2' } } } });
  w('p', 'messages/r1.json', { sender: 's1', recipient: 'p', timestamp: '2026-12-01T16:18:30Z', content: 'Summary ready' });
  w('p', 'messages/c1.json', { sender: 'system', recipient: 'p', timestamp: '2026-12-01T16:19:00Z', content: '[Notice] All your subagents and background tasks have been stopped due to user force cancellation.' });
  const list = agySubagents('p', b2).sort((x, y) => x.id.localeCompare(y.id));
  assert.equal(list[0].done, true);
  assert.equal(list[0].result, 'Summary ready');
  assert.equal(list[1].done, true);
});

test('agyTaskEnds reads the end messages of background tasks, agyTaskNotice names the call', async () => {
  const { agyTaskEnds, agyTaskNotice } = await import('./agy-subagents.js');
  const b = mkdtempSync(join(tmpdir(), 'agy-brain3-'));
  const dir = join(b, 'chat1', '.system_generated', 'messages');
  mkdirSync(dir, { recursive: true });
  const msg = (n, content) => writeFileSync(join(dir, `${n}.json`), JSON.stringify({ id: n, sender: 'chat1/task-1', content }));
  msg('a', 'Task id "chat1/task-1" finished with result:\nCommand exited with code 0.\n\nCommand output:\nok\nLog: file:///x/task-1.log');
  msg('b', 'Task id "chat1/task-2" finished with result:\nCommand exited with code 2.\n\nCommand output:\nboom\nLog: file:///x/task-2.log');
  msg('c', 'Task id "chat1/task-3" was canceled with result:\nTool execution was canceled\nLog: file:///x/task-3.log');
  msg('d', '[Notice] All your subagents and background tasks have been stopped due to user force cancellation.');
  const ends = agyTaskEnds('chat1', b).sort((x, y) => x.id.localeCompare(y.id));
  assert.deepEqual(ends.map(e => [e.id, e.status, e.code]), [['*', 'stopped', null], ['chat1/task-1', 'completed', 0], ['chat1/task-2', 'failed', 2], ['chat1/task-3', 'stopped', null]]);
  assert.equal(ends[2].result, 'boom');
  assert.match(agyTaskNotice({ tool: 't9', command: 'make\n-j2' }, ends[3]), /<tool-use-id>t9<\/tool-use-id><status>stopped<\/status><summary>Background command "make -j2" was stopped<\/summary>/);
  writeFileSync(join(dir, 'd.json'), JSON.stringify({ id: 'd', sender: 'system', timestamp: '2026-12-02T14:00:00Z', content: '[Notice] All your subagents and background tasks have been stopped due to user force cancellation.' }));
  assert.equal(agyTaskEnds('chat1', b).find(e => e.id === '*')?.at, Date.parse('2026-12-02T14:00:00Z'));
  assert.deepEqual(agyTaskEnds('../x', b), []);
});

test('agySubagents reads each message file once; a new file is the only new read', () => {
  const b = mkdtempSync(join(tmpdir(), 'agy-brain4-'));
  const w = (id, path, o) => { const f = join(b, id, '.system_generated', path); mkdirSync(join(f, '..'), { recursive: true }); writeFileSync(f, JSON.stringify(o)); };
  w('p', 'subagents/s1.json', { conversationId: 's1', subagentDescriptor: { role: 'R' } });
  w('s1', 'messages/m1.json', { sender: 'p', sourceMetadata: { tool: { toolCall: { id: 'c1' } } } });
  w('p', 'messages/a.json', { sender: 'system', content: 'hello' });
  const reads = [];
  const orig = io.read;
  io.read = (f, ...r) => { reads.push(f); return orig(f, ...r); };
  try {
    const first = agySubagents('p', b);
    assert.equal(reads.length, 3);
    reads.length = 0;
    assert.deepEqual(agySubagents('p', b), first);
    assert.equal(reads.length, 0);
    w('p', 'messages/z.json', { sender: 'system', content: "Subagent s1 has gone idle. This was the subagent's most recent response: ok" });
    const third = agySubagents('p', b);
    assert.equal(reads.length, 1);
    assert.match(reads[0], /z\.json$/);
    assert.deepEqual([third[0].done, third[0].result], [true, 'ok']);
  } finally { io.read = orig; }
});
