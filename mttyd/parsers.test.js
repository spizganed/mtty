// Run: node --test mttyd/parsers.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { plainTitle, queuedNotice, queuedPrompt, subagentResult, taskNotice, ghostSuggestion, SPINNER, backgroundShells, codexItems, codexUsage, inputBox, ocAuthState, ocFooterModel, opencodeItems, opencodeNews, parsePrompt } from './parsers.js';

const line = (o) => JSON.stringify(o);
const codex = (payload, type = 'response_item') => line({ timestamp: '2026-01-01T00:00:00Z', type, payload });

test('parsePrompt: a Claude Code choice', () => {
  const p = parsePrompt([
    ' Do you want to create a.txt?',
    '',
    ' ❯ 1. Yes',
    '   2. Yes, and do not ask again',
    '   3. No, and tell Claude what to do differently',
    '',
    ' Esc to cancel',
  ].join('\n'));
  assert.equal(p.question, 'Do you want to create a.txt?');
  assert.deepEqual(p.options, ['Yes', 'Yes, and do not ask again', 'No, and tell Claude what to do differently']);
  assert.equal(p.selected, 0);
});

test('parsePrompt: a Codex choice with numbers and ›', () => {
  const p = parsePrompt([
    '  Would you like to run the following command?',
    '',
    '  › 1. Yes, proceed',
    '    2. Yes, and do not ask again',
    '    3. No, and tell Codex what to do differently',
    '',
    '  Press enter to confirm or esc to cancel',
  ].join('\n'));
  assert.equal(p.question, 'Would you like to run the following command?');
  assert.deepEqual(p.options, ['Yes, proceed', 'Yes, and do not ask again', 'No, and tell Codex what to do differently']);
  assert.equal(p.selected, 0);
});

test('parsePrompt: a screen that waits for Enter, and plain text', () => {
  const p = parsePrompt(' Login successful.\n Press Enter to continue');
  assert.deepEqual(p, { question: '', detail: 'Login successful.', options: ['Continue'], selected: 0 });
  assert.equal(parsePrompt('just an answer\nand more'), null);
});

test('codexItems: messages, reasoning, a command and its output', () => {
  assert.deepEqual(codexItems(codex({ type: 'message', role: 'user', content: [{ type: 'input_text', text: 'hello' }] })).map(i => [i.kind, i.text]), [['user', 'hello']]);
  // The instructions of the environment are not a chat message.
  assert.deepEqual(codexItems(codex({ type: 'message', role: 'user', content: [{ type: 'input_text', text: '<environment_context>phone</environment_context>' }] })), []);
  assert.deepEqual(codexItems(codex({ type: 'message', role: 'assistant', content: [{ type: 'output_text', text: 'hi' }] })).map(i => [i.kind, i.text]), [['text', 'hi']]);
  assert.deepEqual(codexItems(codex({ type: 'reasoning', summary: [{ type: 'summary_text', text: 'think' }] })).map(i => [i.kind, i.text]), [['thinking', 'think']]);
  assert.deepEqual(codexItems(codex({ type: 'function_call', name: 'exec_command', arguments: line({ cmd: ['bash', '-lc', 'ls -l'] }), call_id: 'c1' })).map(i => [i.kind, i.name, i.input.command]), [['tool', 'Bash', 'ls -l']]);
  const out = codexItems(codex({ type: 'function_call_output', call_id: 'c1', output: 'Script completed\nWall time 0.1 seconds\nOutput:\nfile.txt' }));
  assert.deepEqual(out.map(i => [i.kind, i.text, i.error]), [['result', 'file.txt', false]]);
  const bad = codexItems(codex({ type: 'function_call_output', call_id: 'c2', output: 'error: no such file' }));
  assert.equal(bad[0].error, true);
  const json = codexItems(codex({ type: 'function_call_output', call_id: 'c3', output: line({ output: 'bye' }) }));
  assert.equal(json[0].text, 'bye');
});

test('codexItems: an apply_patch becomes one Edit', () => {
  const patch = '*** Begin Patch\n*** Update File: a.txt\n-old\n+new\n*** End Patch';
  const items = codexItems(codex({ type: 'custom_tool_call', name: 'apply_patch', input: patch, call_id: 'p1' }));
  assert.equal(items[0].kind, 'tool');
  assert.equal(items[0].name, 'Edit');
  assert.equal(items[0].input.file_path, 'a.txt');
  assert.equal(items[0].input.old_string, 'old');
  assert.equal(items[0].input.new_string, 'new');
});

test('codexItems: an error event and a broken line', () => {
  assert.deepEqual(codexItems(codex({ type: 'error', message: 'stream error' }, 'event_msg')).map(i => [i.kind, i.text]), [['error', 'stream error']]);
  assert.deepEqual(codexItems('{not json'), []);
});

test('codexUsage: the model, the context and the limits by window', () => {
  const dir = mkdtempSync(join(tmpdir(), 'mtty-parsers-'));
  try {
    const file = join(dir, 'rollout-x.jsonl');
    writeFileSync(file, [
      line({ type: 'turn_context', payload: { model: 'gpt-5-codex', effort: 'medium' } }),
      line({ type: 'event_msg', payload: {
        type: 'token_count',
        info: { model_context_window: 200000, last_token_usage: { total_tokens: 50000 } },
        rate_limits: {
          primary: { used_percent: 12.5, window_minutes: 300, resets_at: 100 },
          secondary: { used_percent: 40, window_minutes: 10080, resets_at: 200 },
        },
      } }),
    ].join('\n'));
    const u = codexUsage(file);
    assert.equal(u.model, 'gpt-5-codex');
    assert.equal(u.modelId, 'gpt-5-codex');
    assert.equal(u.effort, 'medium');
    assert.equal(u.context.used_percentage, 25);
    assert.deepEqual(u.fiveHour, { used_percentage: 12.5, resets_at: 100 });
    assert.deepEqual(u.sevenDay, { used_percentage: 40, resets_at: 200 });
    assert.deepEqual(u.windows, []);

    // A plan with another window (30 days on the free plan) gets its own row.
    writeFileSync(file, line({ type: 'turn_context', payload: { model: 'm' } }) + '\n' + line({ type: 'event_msg', payload: {
      type: 'token_count', info: { model_context_window: 100, last_token_usage: { total_tokens: 10 } },
      rate_limits: { primary: { used_percent: 5, window_minutes: 43200, resets_at: 300 } },
    } }));
    assert.deepEqual(codexUsage(file).windows, [{ label: '30 days', used_percentage: 5, resets_at: 300 }]);

    assert.equal(codexUsage(join(dir, 'missing.jsonl')), null);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test('ocFooterModel: the model of the prompt footer', () => {
  const names = new Map([['opencode-go/deepseek-v4.1-flash', 'DeepSeek V4.1 Flash']]);
  const text = 'a line\n┃ Build · DeepSeek V4.1 Flash OpenCode Go\nanother line';
  assert.deepEqual(ocFooterModel(text, names), { modelId: 'opencode-go/deepseek-v4.1-flash', model: 'DeepSeek V4.1 Flash', effort: null });
  // With an effort set the footer reads "Claude Haiku 5.5 · high".
  assert.deepEqual(ocFooterModel('┃ Build · Claude Haiku 5.5 · high'), { modelId: null, model: 'Claude Haiku 5.5', effort: 'high' });
  assert.equal(ocFooterModel('no footer here'), null);
});

test('opencodeNews: the "What is new" dialog closes with Esc', () => {
  const pane = ["What's new in 2.2.1  esc", '', 'Faster sessions', 'A new model list', '', '┃ Build · DeepSeek V4.1 Flash'].join('\n');
  assert.deepEqual(opencodeNews(pane), { question: "What's new in 2.2.1", detail: 'Faster sessions\nA new model list', options: ['Close'], selected: 0, escape: true });
  assert.equal(opencodeNews('┃ Build · DeepSeek V4.1 Flash\n❯ '), null);
});

test('ocAuthState: a choice, a key, a link, the end and a wait', () => {
  assert.deepEqual(ocAuthState('◆ How do you want to sign in?\n│ ● API key\n│ ○ Device code'), { kind: 'choice', title: 'How do you want to sign in?', options: ['API key', 'Device code'], selected: 0 });
  assert.deepEqual(ocAuthState('◆ Paste your API key'), { kind: 'text', title: 'Paste your API key', secret: true });
  const link = ocAuthState('Open https://opencode.ai/auth and enter the code\nEnter code: ABCD-1234\n● Waiting for authorization');
  assert.equal(link.kind, 'link');
  assert.equal(link.url, 'https://opencode.ai/auth');
  assert.equal(link.code, 'ABCD-1234');
  assert.equal(link.hint, 'Waiting for authorization');
  assert.deepEqual(ocAuthState('Connected\n[exit 0]'), { kind: 'done', text: 'Connected' });
  assert.deepEqual(ocAuthState('[exit 1]\n■ That key is not valid'), { kind: 'error', text: 'That key is not valid' });
  assert.deepEqual(ocAuthState(''), { kind: 'wait' });
});

// The screens below are copies of a real Claude Code pane at 48 columns.
const BOX = ['────────────────────────────────────────────────', '❯ ', '────────────────────────────────────────────────', '', '  ⏵⏵ auto mode on (shift+tab to cycle)'].join('\n');

test('inputBox: the prompt that Claude Code put back', () => {
  assert.equal(inputBox(BOX), null);
  const rule = '─'.repeat(40);
  assert.equal(inputBox([rule, '❯ hello there', rule, '', '  ⏵⏵ auto mode on'].join('\n')), 'hello there');
  // A wrapped prompt comes back as lines.
  assert.equal(inputBox([rule, '❯ one two', '  three', rule].join('\n')), 'one two\nthree');
  assert.equal(inputBox('no box here'), null);
});

test('opencodeItems: a chat, a tool and its result', () => {
  const items = opencodeItems({ messages: [
    { type: 'user', id: 'u1', text: '"hi"', time: { created: 1 } },
    { type: 'assistant', id: 'a1', time: { created: 2 }, content: [
      { type: 'text', id: 't1', text: 'hello' },
      { type: 'tool', id: 'c1', name: 'bash', state: { input: { command: 'ls' }, status: 'completed', content: [{ type: 'text', text: 'file.txt' }] }, time: { created: 3, completed: 4 } },
    ] },
  ] });
  assert.deepEqual(items.map(i => [i.kind, i.text ?? i.name]), [['user', 'hi'], ['text', 'hello'], ['tool', 'Bash'], ['result', 'file.txt']]);
  assert.equal(items[3].tool, 'c1');
  assert.equal(items[3].error, false);
});

test('SPINNER: every frame of a working window counts as busy', () => {
  // The frame of the spinner changes: the asterisk is one of them, and it must count as busy too.
  assert.equal(SPINNER.test('* Cascading… (1m 44s · ↓ 5.9k tokens)'), true);
  assert.equal(SPINNER.test('✢ Thinking… (4s · ↓ 253 tokens)'), true);
  // The first frames of a turn have no timer. The line that a turn leaves at its end is not busy.
  assert.equal(SPINNER.test('❯ hi\n\n✻ Considering…\n'), true);
  assert.equal(SPINNER.test('✻ Crunched for 4s · done 1:07 PM'), false);
});

test('codexItems: an attached image is an image item, not tag text', () => {
  const line = JSON.stringify({ timestamp: '2026-10-31T12:52:26.017Z', type: 'response_item', payload: { type: 'message', id: 'm1', role: 'user', content: [
    { type: 'input_text', text: '<image name=[Image #1] path="/root/projects/cat.png">' },
    { type: 'input_image', image_url: 'data:image/png;base64,AAAA' },
    { type: 'input_text', text: '</image>' },
    { type: 'input_text', text: '[Image #1] What animal is this?' },
  ] } });
  const items = codexItems(line);
  assert.deepEqual(items.map(i => [i.kind, i.src || i.text]), [['image', '/root/projects/cat.png'], ['user', '[Image #1] What animal is this?']]);
});

test('opencodeItems: with done, a reply that still grows has no text or thinking, its tools stay', () => {
  const data = { messages: [
    { id: 'm1', type: 'assistant', time: { created: 1, completed: 2 }, content: [{ type: 'reasoning', text: 'think' }, { type: 'text', text: 'one' }] },
    { id: 'm2', type: 'assistant', time: { created: 3 }, content: [{ type: 'text', text: 'half' }, { type: 'tool', id: 't1', name: 'bash', state: { status: 'running', input: { command: 'ls' } } }] },
  ] };
  assert.deepEqual(opencodeItems(data, { done: true }).map(i => [i.kind, i.text || i.name]), [['thinking', 'think'], ['text', 'one'], ['tool', 'Bash']]);
  assert.deepEqual(opencodeItems(data).map(i => i.kind), ['thinking', 'text', 'text', 'tool']);
});

test('opencodeItems: an attached image is an image item', () => {
  const data = { messages: [{ id: 'msg_1', type: 'user', time: { created: 1 }, text: '[Image 1] What animal?', files: [
    { mime: 'image/png', source: { type: 'uri', uri: 'file:///root/projects/cat.png' }, name: 'cat.png' },
    { mime: 'text/plain', source: { type: 'uri', uri: 'file:///root/projects/a.txt' }, name: 'a.txt' },
  ] }] };
  assert.deepEqual(opencodeItems(data).map(i => [i.kind, i.src || i.text]), [['image', '/root/projects/cat.png'], ['user', '[Image 1] What animal?']]);
});

test('backgroundShells: the count in the footer of Claude Code', () => {
  const foot = n => ['● done', '', BOX, '', `  ⏵⏵ bypass permissions on${n}`].join('\n');
  assert.equal(backgroundShells(foot(' · 1 shell')), 1);
  assert.equal(backgroundShells(foot(' · 5 shells')), 5);
  assert.equal(backgroundShells(foot(' (shift+tab to cycle)')), 0);
  // A count in the chat above the box is not the footer.
  assert.equal(backgroundShells(['I start 2 shells now.', BOX, '  ⏵⏵ auto mode on'].join('\n')), 0);
});

test('ghostSuggestion: dim text after the prompt mark is a suggestion', () => {
  const dim = { dim: true };
  assert.equal(ghostSuggestion([[{ text: '❯ ' }, { text: 'run the tests', ...dim }]]), 'run the tests');
  assert.equal(ghostSuggestion([[{ text: ' ❯ ' }, { text: 'commit', ...dim }, { text: ' this', ...dim }]]), 'commit this');
  // Typed text is not dim.
  assert.equal(ghostSuggestion([[{ text: '❯ hello' }]]), null);
  assert.equal(ghostSuggestion([[{ text: '❯ ' }, { text: 'hel' }, { text: 'lo', ...dim }]]), null);
  // The example prompt of an empty window is a hint.
  assert.equal(ghostSuggestion([[{ text: '❯ ' }, { text: 'Try "fix typecheck errors"', ...dim }]]), null);
  // A box with queued messages shows a hint in the same place.
  assert.equal(ghostSuggestion([[{ text: '❯ ' }, { text: 'Press up to edit queued messages', ...dim }]]), null);
  assert.equal(ghostSuggestion([[{ text: '❯ ' }]]), null);
  assert.equal(ghostSuggestion([[{ text: 'no prompt' }]]), null);
  // The last prompt line counts.
  assert.equal(ghostSuggestion([[{ text: '❯ old' }], [{ text: '❯ ' }, { text: 'next step', ...dim }]]), 'next step');
});

test('a spinner line that wraps on a narrow screen still gives the spinner', () => {
  const pane = [
    '● No replies on the issue yet. I fork and read the code.',
    '',
    '✻ Flibbertigibbeting… (',
    '23s · ↓ 1.0k tokens)',
    '',
    '────────────────────────────────────────',
    '❯ ',
  ].join('\n');
  assert.equal(SPINNER.test(pane), true);
});

test('queuedPrompt: a message sent during a turn', () => {
  // Newer Claude Code: a list of blocks, no origin.
  assert.equal(queuedPrompt({ type: 'queued_command', commandMode: 'prompt', prompt: [{ type: 'text', text: 'hello' }, { type: 'text', text: 'world' }] }), 'hello\nworld');
  // Older: a string with a human origin.
  assert.equal(queuedPrompt({ type: 'queued_command', origin: { kind: 'human' }, prompt: 'hi' }), 'hi');
  // A system command is no bubble.
  assert.equal(queuedPrompt({ type: 'queued_command', commandMode: 'task-notification', origin: { kind: 'task-notification' }, prompt: '<task-notification/>' }), '');
  assert.equal(queuedPrompt({ type: 'queued_command', commandMode: 'task-notification', prompt: 'x' }), '');
  assert.equal(queuedPrompt({ type: 'other' }), '');
  assert.equal(queuedPrompt({ type: 'queued_command', prompt: [{ type: 'image' }] }), '');
});

test('queuedNotice: a system message becomes one line', () => {
  const tn = '<task-notification>\n<task-id>x</task-id>\n<summary>Background command "sleep 6" completed (exit code 0)</summary>\n</task-notification>';
  assert.equal(queuedNotice({ type: 'queued_command', commandMode: 'task-notification', origin: { kind: 'task-notification' }, prompt: tn }), 'Background command "sleep 6" completed (exit code 0)');
  assert.equal(queuedNotice({ type: 'queued_command', commandMode: 'task-notification', prompt: '<task-notification/>' }), 'A background task sent an update');
  assert.equal(queuedNotice({ type: 'queued_command', origin: { kind: 'schedule' }, prompt: 'check the build' }), 'schedule: check the build');
  assert.equal(queuedNotice({ type: 'queued_command', commandMode: 'prompt', prompt: [{ type: 'text', text: 'hi' }] }), ''); // a human prompt is a bubble, not a notice
  assert.equal(queuedNotice({ type: 'other' }), '');
});

test('queuedNotice: a long background command is cut and its entities are decoded', () => {
  const cmd = 'export A=1 &amp;&amp; (sh tools/fetch-xvfb.sh; sh gradlew assembleDebug --max-workers=2)';
  const out = queuedNotice({ type: 'queued_command', commandMode: 'task-notification', prompt: `<summary>Background command "${cmd}" completed (exit code 0)</summary>` });
  assert.equal(out, 'Background command "export A=1 && (sh tools/fetch-xvfb.sh..." completed (exit code 0)');
});

test('agyQuotaState reads the groups of the /usage panel', async () => {
  const { agyQuotaState } = await import('./parsers.js');
  const text = `└ Models & Quota\n\n  Account: a@b.c\n\nGEMINI MODELS\n  Models within this group: Gemini Flash, Gemini Pro\n\n  Weekly Limit Remaining\n    [███████████████████] 99.79%\n    Refreshes in 167h 58m\n\nCLAUDE AND GPT MODELS\n  Weekly Limit Remaining\n    [███████████████████] 100.0%\n    Quota available\n`;
  const s = agyQuotaState(text);
  assert.equal(s.account, 'a@b.c');
  assert.deepEqual(s.groups.map(g => g.name), ['GEMINI MODELS', 'CLAUDE AND GPT MODELS']);
  assert.deepEqual(s.groups[0].limits, [{ label: 'Weekly Limit', pct: 99.79, note: 'Refreshes in 167h 58m' }]);
  assert.equal(s.groups[1].limits[0].pct, 100);
});

test('parsePiModelTable reads the model table of pi', async () => {
  const { parsePiModelTable } = await import('./parsers.js');
  const out = 'provider   model        context  max-out\nlocal-lfm3 lfm3         32.8K    4.1K\nopencode   big-pickle   200K     32K\n';
  assert.deepEqual(parsePiModelTable(out), [
    { provider: 'local-lfm3', model: 'lfm3', context: '32.8K' },
    { provider: 'opencode', model: 'big-pickle', context: '200K' },
  ]);
  assert.deepEqual(parsePiModelTable('error: no models'), []);
});

test('acpModelLabel turns Hermes model names into names people use', async () => {
  const { acpModelLabel } = await import('./parsers.js');
  assert.deepEqual(acpModelLabel('Anthropic · claude-fable-5-2', 'Hermes'), { name: 'Fable 5.2', group: 'Anthropic', note: '' });
  assert.deepEqual(acpModelLabel('Anthropic · claude-fable-5.1', 'Hermes'), { name: 'Fable 5.1', group: 'Anthropic', note: '' });
  assert.deepEqual(acpModelLabel('Anthropic · claude-opus-5', 'Hermes'), { name: 'Opus 5', group: 'Anthropic', note: '' });
  assert.deepEqual(acpModelLabel('Sub · claude-sonnet-5-5[1m]', 'Hermes'), { name: 'Sonnet 5.5', group: 'Sub', note: '1M context' });
  assert.deepEqual(acpModelLabel('Sub · claude-haiku-4-5-20251001', 'Hermes'), { name: 'Haiku 4.5', group: 'Sub', note: '' });
  assert.deepEqual(acpModelLabel('Sub · haiku', 'Hermes'), { name: 'Haiku', group: 'Sub', note: '' });
  assert.deepEqual(acpModelLabel('Gemini 3 Pro (High)', 'Antigravity'), { name: 'Gemini 3 Pro (High)', group: 'Antigravity', note: '' });
});


test('hermesGatewayNote: a gateway notice is not the user\'s words (T-18)', async () => {
  const { hermesGatewayNote } = await import('./parsers.js');
  assert.equal(hermesGatewayNote('--- ✓ TASK 2/2 done ---\nout\n[INTERNAL NOTIFICATION — generated by the Hermes gateway, not written by a human user]'), '✓ TASK 2/2 done');
  assert.equal(hermesGatewayNote('count the files'), null);
});

test('agyTranscript: an Antigravity terminal chat, results paired with their calls (real agy 1.5.13 file)', async () => {
  const { agyTranscript } = await import('./parsers.js');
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
  const { agyTranscript } = await import('./parsers.js');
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

test('Codex subagents: spawn_agent is a Task card; its output names the child thread; codexDone reads the last turn', async () => {
  const { codexItems, codexSpawnId, codexDone } = await import('./parsers.js');
  const L = o => JSON.stringify(o);
  const call = L({ type: 'response_item', payload: { type: 'function_call', name: 'multi_agent_v1.spawn_agent', call_id: 'call_s', arguments: '{"message":"Count the files","agent_type":"explorer"}' } });
  assert.deepEqual(codexItems(call)[0], { id: 'call_s', kind: 'tool', name: 'Task', input: { description: 'explorer', prompt: 'Count the files' }, ts: undefined });
  const out = L({ type: 'response_item', payload: { type: 'function_call_output', call_id: 'call_s', output: '{"agent_id":"0199-child","nickname":"Ada"}' } });
  assert.deepEqual(codexSpawnId(['junk', call, out], 'call_s'), { id: '0199-child', nickname: 'Ada' });
  assert.equal(codexSpawnId([call], 'call_s'), null, 'no output yet');
  assert.equal(codexSpawnId([L({ type: 'response_item', payload: { type: 'function_call_output', call_id: 'call_s', output: '{"agent_id":"../x"}' } })], 'call_s'), null, 'a bad id');
  const ev = t => L({ type: 'event_msg', payload: { type: t } });
  assert.equal(codexDone([ev('task_started'), ev('task_complete')]), true);
  assert.equal(codexDone([ev('task_started'), ev('task_complete'), ev('task_started')]), false);
  assert.equal(codexDone([ev('task_started'), ev('turn_aborted')]), true);
  assert.equal(codexDone([]), false);
});

test('deviceLoginState: the link and code of Codex, Grok and Cursor, the end and an error', async () => {
  const { deviceLoginState: l } = await import('./parsers.js');
  const codex = l('Follow these steps to sign in with ChatGPT using device code authorization:\n\n1. Open this link in your browser and sign in to your account\n   https://auth.openai.com/codex/device\n\n2. Enter this one-time code (expires in 15 minutes)\n   Z0Y7-SBW7S');
  assert.deepEqual(codex, { kind: 'link', url: 'https://auth.openai.com/codex/device', code: 'Z0Y7-SBW7S', input: null });
  // agy breaks the link into lines of its own and asks for the code of the Google page.
  const agy = l(' Your browser should open automatically. If not:      \n https://accounts.google.com/o/oauth2/auth?a=1&client_id=10\n 71cre&state=Nu2B\n ZQgu_h\n If you aren\'t automatically redirected, paste the authorization code below:\n authorization code...');
  assert.equal(agy.url, 'https://accounts.google.com/o/oauth2/auth?a=1&client_id=1071cre&state=Nu2BZQgu_h');
  assert.equal(agy.input, 'code');
  assert.equal(l('Open https://accounts.x.ai/oauth2/device?user_code=F9PZ-Q85K to sign in (device-code).').code, 'F9PZ-Q85K');
  const cursor = l('Open the link: https://cursor.com/loginDeepControl?challenge=TMroUePSNLHpqq71xx4VF2PaOywFc98c-jpTu6lfmVw&uuid=c7c5');
  assert.equal(cursor.kind, 'link');
  assert.equal(cursor.code, null);
  assert.deepEqual(l('Starting'), { kind: 'wait' });
  assert.deepEqual(l('Logged in\n[exit 0]'), { kind: 'done', text: 'Signed in' });
  assert.equal(l('Error: the code expired\n[exit 1]').kind, 'error');
});

test('outputLog: a progress bar that redraws with \\r stays one line; \\r\\n is a line end', async () => {
  const { outputLog } = await import('./parsers.js');
  const o = outputLog(5);
  assert.deepEqual(o.push('Downloading\n#### 10%'), ['Downloading']);
  o.push('\r######## 50%');
  o.push('\r'); o.push('############ 90%');
  assert.deepEqual(o.lines(), ['Downloading', '############ 90%']);
  assert.deepEqual(o.push('\r\nDone\r\n'), ['############ 90%', 'Done']);
  assert.deepEqual(o.lines(), ['Downloading', '############ 90%', 'Done']);
  assert.equal(o.last(), 'Done');
});

test('loginScreenState: the lists of pi, Oh My Pi, Hermes; a link in a box; a key prompt', async () => {
  const { loginScreenState: l } = await import('./parsers.js');
  assert.deepEqual(l(' Select authentication method:\n → Sign in with an account\n   Sign in with an API key\n ↑↓ navigate  enter select'),
    { kind: 'choice', title: 'Select authentication method', options: ['Sign in with an account', 'Sign in with an API key'], selected: 0, more: false });
  // A list that scrolls says so: pi counts its rows, the box of Oh My Pi has a scroll bar.
  assert.equal(l(' Select provider to configure:\n → Radius\n   OpenRouter\n   (1/9)').more, true);
  const omp = l('╭─ Select provider to login ───╮\n│ ❯ ChatGPT Plus/Pro (Codex Subscription)      █ │\n│   Anthropic (Claude Pro/Max)                 │ │\n│ Type to search                                 │\n╰──╯');
  assert.deepEqual(omp.options, ['ChatGPT Plus/Pro (Codex Subscription)', 'Anthropic (Claude Pro/Max)']);
  assert.equal(omp.more, true);
  const hermes = l('Select provider:\n  ↑↓ navigate\n   (○) Nous Portal (Everything)\n → (●) OpenRouter (Pay-per-use)  ← currently active\n   (○) Fireworks AI');
  assert.equal(hermes.selected, 1);
  assert.equal(hermes.options[1], 'OpenRouter (Pay-per-use)');
  const box = l('╭─ Login to ChatGPT ─╮\n│ https://auth.openai.com/oauth/authorize?client_id=app │\n│ e&redirect_uri=x │\n│ Ctrl+click to open │\n│ Paste the authorization code (or full redirect URL), then press ⏎: │\n╰─╯');
  assert.deepEqual([box.kind, box.url, box.input], ['link', 'https://auth.openai.com/oauth/authorize?client_id=appe&redirect_uri=x', 'code']);
  assert.deepEqual(l(' Enter API key for Anthropic:\n > '), { kind: 'text', title: 'Enter API key for Anthropic', secret: true });
  assert.equal(l('Login successful.').kind, 'done');
  assert.equal(l('loading').kind, 'wait');
});

test('limitInfo: limit errors of the agents, with the reset when they name one', async () => {
  const { limitInfo } = await import('./parsers.js');
  const now = new Date(2026, 10, 23, 14, 0, 0).getTime(); // 14:00 local
  const at = (h, m = 0, day = 23) => Math.round(new Date(2026, 10, day, h, m, 0).getTime() / 1000);
  assert.deepEqual(limitInfo("You've hit your limit · resets 6pm", now), { resetsAt: at(18) });
  assert.deepEqual(limitInfo('Usage limit reached. Try again at 1:30 PM.', now), { resetsAt: at(13, 30, 24) }); // past today: tomorrow
  assert.deepEqual(limitInfo('You have hit your usage limit. Try again in 2 hours 5 minutes.', now), { resetsAt: Math.round((now + 7500_000) / 1000) });
  assert.deepEqual(limitInfo('429 Too Many Requests. Retry after 120 seconds', now), { resetsAt: Math.round((now + 120_000) / 1000) });
  assert.deepEqual(limitInfo('RESOURCE_EXHAUSTED: quota exceeded until 2026-11-24T03:00:00Z', now), { resetsAt: Date.parse('2026-11-24T03:00:00Z') / 1000 });
  assert.deepEqual(limitInfo('{"type":"FreeUsageLimitError","message":"Free usage limit reached."}', now), { resetsAt: null });
  assert.deepEqual(limitInfo('google/gemma is temporarily rate-limited upstream. Please retry shortly', now), { resetsAt: null });
  assert.equal(limitInfo('Model not found', now), null);
  assert.equal(limitInfo('', now), null);
});

test('codexItems: update_plan is a TodoWrite checklist', () => {
  const line = JSON.stringify({ type: 'response_item', timestamp: '2026-11-24T00:00:00Z', payload: { type: 'function_call', name: 'update_plan', call_id: 'c1', arguments: JSON.stringify({ explanation: 'x', plan: [{ step: 'Read', status: 'completed' }, { step: 'Write', status: 'in_progress' }] }) } });
  const [item] = codexItems(line);
  assert.equal(item.name, 'TodoWrite');
  assert.deepEqual(item.input.todos, [{ content: 'Read', status: 'completed' }, { content: 'Write', status: 'in_progress' }]);
});

test('codexItems: a line that is not an object gives no items', () => {
  for (const line of ['null', '7', '"x"', 'true']) assert.deepEqual(codexItems(line), []);
});

// The screens of `hermes model` (Hermes Agent 0.23.4), captured in the sign-in window of the Dev app on 2026-11-25. Before
// this, a key prompt and a typed choice showed as "Working" for ever (user report: the Hermes sign-in had issues).
test('loginScreenState: the line prompts of the Hermes wizard', async () => {
  const { loginScreenState: l } = await import('./parsers.js');
  const head = '  Current model:    inclusionai/ling-3.2-flash:free\n  Active provider:  OpenRouter\n';
  assert.deepEqual(l(`${head}No DeepSeek API key configured.\nDEEPSEEK_API_KEY (or Enter to cancel):\n\n`),
    { kind: 'text', title: 'DEEPSEEK_API_KEY (or Enter to cancel)', secret: true, optional: false });
  // A default in brackets: an empty answer keeps it. Its link is no sign-in page.
  assert.deepEqual(l(`${head}API key saved.\nBase URL [https://api.deepseek.com/v1]: `),
    { kind: 'text', title: 'Base URL [https://api.deepseek.com/v1]', secret: false, optional: true });
  // A key prompt under a "get a key" link: the key field, not the link.
  assert.equal(l('  Get an API key at: https://platform.claude.com/settings/keys\n\n  API key (sk-ant-...): ').secret, true);
  // Numbered rows and "Choice [1/2/3]": a choice that types the number of the row.
  assert.deepEqual(l('\n  Choose authentication method:\n\n    1. Claude Pro/Max subscription (OAuth login)\n    2. Anthropic API key (pay-per-token)\n    3. Cancel\n\n  Choice [1/2/3]: '),
    { kind: 'choice', title: 'Choose authentication method', options: ['Claude Pro/Max subscription (OAuth login)', 'Anthropic API key (pay-per-token)', 'Cancel'], keys: ['1', '2', '3'], selected: 0 });
  assert.deepEqual(l('  DeepSeek API key: sk-test-... ✓\n  [K]eep / [R]eplace / [C]lear (default K): '),
    { kind: 'choice', title: '[K]eep / [R]eplace / [C]lear (default K)', options: ['Keep', 'Replace', 'Clear'], keys: ['k', 'r', 'c'], selected: 0 });
  assert.deepEqual(l('  Add /v1? [Y/n]: '), { kind: 'choice', title: 'Add /v1?', options: ['Yes', 'No'], keys: ['y', 'n'], selected: 0 });
  // The radio list of credentials names the login that "Use existing credentials" takes.
  const cc = l('  Claude Code credentials: ✓ (auto-detected)\n\nAnthropic credentials:\n  ↑↓ navigate\n → (●) Use existing credentials\n   (○) Reauthenticate (new OAuth login)\n   (○) Cancel');
  assert.equal(cc.title, 'Anthropic credentials. Claude Code credentials: ✓ (auto-detected)');
  assert.equal(cc.keys, undefined);
  // The device code of Nous Portal: the link of the code, with the code.
  const nous = l('Portal: https://portal.nousresearch.com\nTo continue:\n  1. Open: https://portal.nousresearch.com/manage-subscription?user_code=YT84-APMZ\n  2. If prompted, enter code: YT84-APMZ\nWaiting for approval (polling every 1s)...');
  assert.equal(nous.kind, 'link');
  assert.equal(nous.code, 'YT84-APMZ');
  // The end names the model and the provider that Hermes uses now. A wizard that the user left is no sign-in.
  assert.deepEqual(l(`${head}  Found 4 model(s) from models.dev registry\nDefault model set to: deepseek-flash (via DeepSeek)\n[exit 0]`),
    { kind: 'done', text: 'Hermes uses deepseek-flash through DeepSeek', input: null });
  assert.deepEqual(l(`${head}No DeepSeek API key configured.\nDEEPSEEK_API_KEY (or Enter to cancel):\nCancelled.\n[exit 0]`),
    { kind: 'error', text: 'Cancelled. Nothing changed.', input: null });
  assert.deepEqual(l('  [K]eep / [R]eplace / [C]lear (default K): c\n  API key cleared.  Re-run `hermes setup` to configure DeepSeek again.\n[exit 0]'),
    { kind: 'error', text: 'The API key is removed. Sign in again to pick a provider.', input: null });
  // A model list that fills the 70 rows of the window scrolls: mttyd walks it, so "Skip" and the custom model row can be picked.
  const rows = Array.from({ length: 66 }, (_, i) => `${i ? '   (○)' : ' → (●)'} vendor/model-${i}${i % 2 ? '                 $0.20      $1.15' : ''}`);
  const long = l(['Select default model:', '  ↑↓ navigate  ENTER/SPACE select', '', ...rows, ''].join('\n'));
  assert.equal(long.more, true);
  assert.equal(l(['Select default model:', '  ↑↓ navigate', '', ...rows, '', ''].join('\n')).more, true); // tmux adds an empty line
  assert.equal(long.options[1], 'vendor/model-1 · $0.20 · $1.15');
  assert.equal(l('Select provider:\n  ↑↓ navigate\n → (●) A\n   (○) B\n\n\n\n').more, false);
  // Not a prompt: progress lines and a line that only names a link.
  assert.equal(l('Starting Hermes login via Nous Portal...').kind, 'wait');
  assert.equal(l('Portal: https://portal.nousresearch.com').kind, 'link');
});

test('taskNotice: a monitor event and a task that ended, from Claude Code 2.1 transcripts', () => {
  const ev = '<task-notification>\n<task-id>b2yacu3ou</task-id>\n<summary>Monitor event: "droplet ready + upload to amd"</summary>\n<event>READY</event>\n</task-notification>';
  assert.deepEqual(taskNotice(ev), { text: 'Monitor event: "droplet ready + upload to amd"', task: true, event: 'READY' });
  const end = '<task-notification>\n<task-id>b2yacu3ou</task-id>\n<tool-use-id>toolu_1</tool-use-id>\n<status>stopped</status>\n<summary>Background command "tail -F x &amp;&amp; y" was stopped</summary>\n</task-notification>';
  assert.deepEqual(taskNotice(end), { text: 'Background command "tail -F x && y" was stopped', task: true, status: 'stopped', tool: 'toolu_1' });
  assert.equal(taskNotice('hello'), null);
});

test('subagentResult: only the JSON of SendMessage resumes a subagent, not a command output that quotes the key (2026-11-28)', () => {
  assert.deepEqual(subagentResult('{"success":true,"message":"Resuming agent a4cd6be","resumedAgentId":"a4cd6be4b11deb936"}'), { running: true, subagent: true });
  assert.deepEqual(subagentResult('function subagentResult(text) {\n  const resumed = text.includes(\'"resumedAgentId"\');'), {});
  assert.deepEqual(subagentResult('Async agent launched successfully.'), { running: true });
});

test('plainTitle: no spinner glyph, no "OC | " of OpenCode', () => {
  assert.equal(plainTitle('✳ Fix the bug'), 'Fix the bug');
  assert.equal(plainTitle('OC | Pear reply'), 'Pear reply');
  assert.equal(plainTitle('~/p/x'), '~/p/x');
  assert.equal(plainTitle(undefined), '');
});

test('agyTranscript maps schedule and manage_task to CronCreate, BashOutput and KillShell', async () => {
  const { agyTranscript } = await import('./parsers.js');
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
