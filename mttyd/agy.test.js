// Run: node --test mttyd/agy.test.js
import test from 'node:test';
import assert from 'node:assert/strict';

test('agyTranscript: an Antigravity terminal chat, results paired with their calls (real agy 1.5.13 file)', async () => {
  const { agyTranscript } = await import('./agy.js');
  const { readFileSync } = await import('node:fs');
  const r = agyTranscript();
  const items = readFileSync(new URL('./fixtures/agy/plan-transcript.jsonl', import.meta.url), 'utf8').split('\n').filter(Boolean).flatMap(r.feed);
  assert.deepEqual(items.map(i => i.kind), ['user', 'tool', 'result', 'text', 'user', 'tool', 'tool', 'tool', 'result', 'result', 'result', 'text']);
  assert.equal(items[4].text, 'I approve the plan. Go ahead.', 'the metadata of agy is cut away');
  const byId = new Map(items.filter(i => i.kind === 'tool').map(i => [i.id, i]));
  assert.deepEqual(items.filter(i => i.kind === 'result').map(i => byId.get(i.tool)?.name), ['Write', 'Write', 'Bash', 'Write']);
  assert.equal(items.find(i => i.kind === 'result' && byId.get(i.tool).name === 'Bash').text, 'hi', 'the command frame is cut away');
  assert.equal(new Set(items.map(i => i.id)).size, items.length);
});

test('agyTranscript: failed commands, errors, images, task messages and bad lines', async () => {
  const { agyTranscript } = await import('./agy.js');
  const L = o => JSON.stringify(o);
  const r = agyTranscript();
  const items = [
    'nope', L({ type: 'USER_INPUT' }),
    L({ step_index: 0, type: 'PLANNER_RESPONSE', tool_calls: [{ name: 'run_command', args: { CommandLine: '"false"', toolSummary: '"Fail"' } }, { name: 'read_file', args: { AbsolutePath: '"/a.png"' } }] }),
    L({ step_index: 1, type: 'GENERIC', status: 'DONE', content: 'Created At: x\nCompleted At: y\nCommand exited with code 1.\n\nCommand output:\nboom' }),
    L({ step_index: 2, type: 'GENERIC', status: 'DONE', content: 'Showing binary file', media: [{ uri: 'file:///a%20b.png' }, { uri: 'http://x' }] }),
    L({ step_index: 3, type: 'GENERIC', status: 'DONE', content: 'no call is open' }),
    L({ step_index: 4, type: 'ERROR_MESSAGE', error: { message: 'quota' } }),
    L({ step_index: 5, type: 'SYSTEM_MESSAGE', content: '<SYSTEM_MESSAGE>\n[Message] sender=p content=Do it.\n</SYSTEM_MESSAGE>' }),
  ].flatMap(r.feed);
  assert.deepEqual(items.map(i => i.kind), ['tool', 'tool', 'result', 'result', 'error']);
  assert.deepEqual(items[0].input, { command: 'false', description: 'Fail' });
  assert.equal(items[1].input.file_path, '/a.png');
  assert.deepEqual([items[2].error, items[2].text], [true, 'boom']);
  assert.deepEqual(items[3].images, ['/a b.png']);
  assert.equal(items[4].text, 'quota');
  assert.deepEqual(agyTranscript({ tasks: true }).feed(L({ step_index: 5, type: 'SYSTEM_MESSAGE', content: '<SYSTEM_MESSAGE>\n[Message] sender=p content=Do it.\n</SYSTEM_MESSAGE>' })).map(i => i.text), ['Do it.']);
});

test('agyTranscript maps schedule and manage_task to CronCreate, BashOutput and KillShell', async () => {
  const { agyTranscript } = await import('./agy.js');
  const r = agyTranscript();
  const created = '2026-12-02T14:00:00.000Z';
  const items = r.feed(JSON.stringify({
    step_index: 0,
    type: 'PLANNER_RESPONSE',
    created_at: created,
    tool_calls: [
      { name: 'schedule', args: { DurationSeconds: 180, Prompt: '"ping"' } },
      { name: 'schedule', args: { CronExpression: '"*/5 * * * *"', Prompt: '"poll"' } },
      { name: 'manage_task', args: { Action: '"status"', TaskId: '"c1/task-1"' } },
      { name: 'manage_task', args: { Action: '"kill"', TaskId: '"c1/task-1"' } },
    ],
  }));
  assert.deepEqual(items.map(i => [i.name, i.input]), [
    ['CronCreate', { prompt: 'ping', recurring: false, after: '3 min', next: String(Date.parse(created) + 180_000) }],
    ['CronCreate', { prompt: 'poll', cron: '*/5 * * * *', recurring: true }],
    ['BashOutput', { bash_id: 'c1/task-1' }],
    ['KillShell', { shell_id: 'c1/task-1' }],
  ]);
});
