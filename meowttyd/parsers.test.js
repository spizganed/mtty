// Run: node --test meowttyd/parsers.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { queuedNotice, queuedPrompt, ghostSuggestion, SPINNER, backgroundShells, codexItems, codexUsage, durationMs, inputBox, liveReply, ocAuthState, replyCore, ocFooterModel, opencodeItems, opencodeNews, parsePrompt, spinnerStatus } from './parsers.js';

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
  const dir = mkdtempSync(join(tmpdir(), 'meowtty-parsers-'));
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

test('liveReply: a tool call heading over its "⎿" line is not an answer', () => {
  const pane = [
    '      125 +  ok(/unknown message/.test(m.',
    '           error), m.error);',
    '  ⎿  Allowed by auto mode',
    '',
    '● Capturing my own session pane · 2s',
    '  ⎿  $ tmux -L meowtty capture-pane -p -t',
    '     MeowTTY:0 | tail -32',
    '',
    '✻ Embellishing… (29m 2s · ↓ 50.7k tokens)',
    '  ⎿  Tip: Use /btw to ask a quick side question',
    '     without interrupting Claude\'s current work',
    '',
    BOX,
  ].join('\n');
  // The heading is the description of a Bash call: the chat shows the call as a tool card.
  assert.equal(liveReply(pane), null);
});

test('liveReply: a diff whose header is above the screen is not an answer', () => {
  const pane = [
    '      220 +                    Column(Modifier.padding(top = Space.',
    '           md)) { steps.forEach { StepRow(it) } }',
    '      221                  }',
    '      222              }',
    '',
    '✻ Puzzling… (1m 45s · ↓ 10.3k tokens)',
    '',
    BOX,
  ].join('\n');
  assert.equal(liveReply(pane), null);
});

test('liveReply: folded tool calls of Claude Code are not an answer', () => {
  const running = ['● Let me look.', '', '● Running 1 shell command…', '  ⎿  $ sleep 2 & tmux capture-pane -p', '     tail -25', '', '✻ Infusing… (7m 38s · thought for 1s)', '', BOX].join('\n');
  assert.equal(liveReply(running), null);
  const summary = ['● Let me look.', '', '  Searched for 2 patterns, read 1 file (ctrl+o to expand)', '', '✻ Infusing… (8s)', '', BOX].join('\n');
  assert.equal(liveReply(summary), null);
  // With no "⎿" line under it (the frame between two tool calls, or after the call ends).
  for (const l of ['● Running 1 shell command…', '  Ran 1 shell command (ctrl+o to expand)', '  Ran 2 shell commands, read 1 file'])
    assert.equal(liveReply(['● Let me look.', '', l, '', '✻ Infusing… (8s)', '', BOX].join('\n')), null, l);
  const text = ['● Read 3 files to check it, then I fix the bug.', '', '✻ Infusing… (8s)', '', BOX].join('\n');
  assert.equal(liveReply(text), 'Read 3 files to check it, then I fix the bug.');
  // The line a finished turn leaves under the answer is not text.
  const done = ['● apple', '', '✻ Cooked for 1s · done 12:43 PM', '', BOX].join('\n');
  assert.equal(liveReply(done), 'apple');
  assert.equal(liveReply(['❯ hi', '', '✻ Cooked for 1s · done 12:43 PM', '', BOX].join('\n')), null);
});

test('liveReply: wrapped text joins, a tool call and an empty screen give null', () => {
  const wrapped = ['● The parser reads the screen and joins the lines', '  that the width cut into two', '✽ Embellishing… (3s)', '', BOX].join('\n');
  assert.equal(liveReply(wrapped), 'The parser reads the screen and joins the lines that the width cut into two');
  const tool = ['● Bash(tmux -L meowtty capture-pane)', '  ⎿  output', '✻ Embellishing… (2s)', '', BOX].join('\n');
  assert.equal(liveReply(tool), null);
  assert.equal(liveReply(BOX), null);
});

test('liveReply: the prompt of the user is not an answer', () => {
  // The screen shows the user's own message above the spinner until the answer starts.
  const pane = ['● An older answer', '', '❯ my own message', '  and its wrapped part', '', '✻ Thinking… (2s)', '', BOX].join('\n');
  assert.equal(liveReply(pane), null);
});

test('liveReply: a user prompt with two paragraphs is not an answer', () => {
  // Seen on the phone (Claude Code 2.x): the second paragraph sits at indent 2 under a blank line.
  const pane = ['● ok', '', '❯ This is a long test message that', '  wraps on the screen.', '', '  This is the second paragraph.', '', '· Booping…', '', BOX].join('\n');
  assert.equal(liveReply(pane), null);
  const answer = ['❯ first', '', '  second', '', '● 89', '', '✻ Baked for 2s · done 7:22 AM', '', BOX].join('\n');
  assert.equal(liveReply(answer), '89');
});

test('liveReply: the notice row on the input box is not an answer', () => {
  for (const notice of ['           ✔ Update installed · /restart to apply', "  You've used 79% of… · ✔ Update installed · /re…"]) {
    const pane = ['❯ hi', '', '· Booping…', '  ⎿  Tip: Use /theme to change the color theme', notice, BOX].join('\n');
    assert.equal(liveReply(pane), null, notice);
    assert.equal(liveReply(['● 5', '', '✻ Baked for 2s · done 7:21 AM', notice, BOX].join('\n')), '5', notice);
  }
});

test('liveReply: no spinner frame lands in the bubble', () => {
  // The word of the spinner shows below the chat. A frame that is not in the list put it in the bubble too.
  for (const frame of ['✶', '*', '·', '✢', '✳', '✻', '✽']) {
    const pane = ['● Coalescing…', `${frame} Coalescing… (12s · ↓ 253 tokens · esc to interrupt)`, '  ⎿  Tip: one line', '', BOX].join('\n');
    assert.equal(liveReply(pane), 'Coalescing…', `frame ${frame}`);
  }
});

test('liveReply: a tip that wraps is not a reply', () => {
  const pane = ['● The real answer.', '', '✻ Coalescing… (12s · ↓ 253 tokens · esc to interrupt)', '', 'Tip: Use /btw to ask a quick side question while', '  the agent works on a long task', '', BOX].join('\n');
  assert.equal(liveReply(pane), 'The real answer.');
});

test('liveReply: a thought summary is not a reply', () => {
  for (const line of ['∴ Thought for 3s (ctrl+o to expand)', '∴ Thinking…', 'Thought for 12s)']) {
    const pane = ['● The real answer.', '', line, '', BOX].join('\n');
    assert.equal(liveReply(pane), 'The real answer.', line);
  }
});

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

test('spinnerStatus: the word, the time and the tokens of a working window', () => {
  const s = spinnerStatus(['  ⎿  Tip: something', '* Cascading… (1m 44s · ↓ 5.9k tokens)', ''].join('\n'));
  assert.deepEqual(s, { verb: 'Cascading', elapsedMs: 104_000, tokens: 5900 });
  // The frame of the spinner changes: the asterisk is one of them, and it must count as busy too.
  assert.equal(SPINNER.test('* Cascading… (1m 44s · ↓ 5.9k tokens)'), true);
  assert.equal(SPINNER.test('✢ Thinking… (4s · ↓ 253 tokens)'), true);
  // The first frames of a turn have no timer. The line that a turn leaves at its end is not busy.
  assert.equal(SPINNER.test('❯ hi\n\n✻ Considering…\n'), true);
  assert.equal(SPINNER.test('✻ Crunched for 4s · done 1:07 PM'), false);
});

test('spinnerStatus: a short turn, an up count and the escape hint', () => {
  assert.deepEqual(spinnerStatus('✻ Pondering… (12s · esc to interrupt)'), { verb: 'Pondering', elapsedMs: 12_000, tokens: null });
  assert.deepEqual(spinnerStatus('· Noodling… (2m 5s · ↑ 1.2k tokens · esc to interrupt)'), { verb: 'Noodling', elapsedMs: 125_000, tokens: 1200 });
  assert.equal(spinnerStatus('● Bash(ls)\n  ⎿  a.txt\n\n❯ '), null);
});

test('durationMs: hours, minutes and seconds, and nothing else', () => {
  assert.equal(durationMs('12s'), 12_000);
  assert.equal(durationMs('1m 44s'), 104_000);
  assert.equal(durationMs('1h 2m'), 3_720_000);
  assert.equal(durationMs('esc to interrupt'), null);
  assert.equal(durationMs('↓ 5.9k tokens'), null);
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

test('a spinner line that wraps on a narrow screen does not leak into the chat', () => {
  const pane = [
    '● No replies on the issue yet. I fork and read the code.',
    '',
    '✻ Flibbertigibbeting… (',
    '23s · ↓ 1.0k tokens)',
    '',
    '────────────────────────────────────────',
    '❯ ',
  ].join('\n');
  assert.equal(liveReply(pane), 'No replies on the issue yet. I fork and read the code.');
  assert.deepEqual(spinnerStatus(pane), { verb: 'Flibbertigibbeting', elapsedMs: 23000, tokens: 1000 });
});

test('liveReply: a box-drawn table is no live answer (the transcript has the Markdown)', () => {
  const pane = [
    '❯ Show the table',
    '',
    '● ┌──────┬─────┐',
    '  │ Test │ VLC │',
    '  ├──────┼─────┤',
    '  │ A    │  52 │',
    '  └──────┴─────┘',
    '',
    '✻ Baking… (2s)',
    '────────────────────────────────────────',
    '❯ ',
  ].join('\n');
  assert.equal(liveReply(pane), null);
});

test('replyCore: the screen copy of a Markdown reply compares equal', () => {
  assert.equal(replyCore('**Speed** of the `glxgears` test:\n- 549 fps'), replyCore('Speed of the glxgears test: 549 fps'));
});

test('liveReply: the notice of a finished background task is not an answer', () => {
  const pane = [
    '● The build runs in the background.',
    '',
    '● Background command "sh setup/pack-meowttyd.sh && sh gradlew',
    '  assembleDebug" completed (exit code 0)',
    '',
    '✻ Honking… (17s · ↓ 410 tokens · thinking)',
    '',
    '────────────────────────────────────────',
    '❯ ',
  ].join('\n');
  assert.equal(liveReply(pane), 'The build runs in the background.');
});

test('liveReply: the handback of a background subagent is not an answer', () => {
  const pane = [
    '● The subagent runs in the background.',
    '',
    '› Message from @general-purpose (ctrl+o to expand)',
    '',
    '────────────────────────────────────────',
    '❯ ',
  ].join('\n');
  assert.equal(liveReply(pane), 'The subagent runs in the background.');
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

test('a live reply cut at the full width joins with no space; a word wrap keeps the space', () => {
  const w = 30, rule = '─'.repeat(w);
  const box = ['', rule, '❯ ', rule];
  assert.equal(liveReply(['● ' + 'a'.repeat(w - 2), 'bc and more', ...box].join('\n')), `${'a'.repeat(w - 2)}bc and more`);
  assert.equal(liveReply(['● ' + 'a'.repeat(w - 2), '  bc and more', ...box].join('\n')), `${'a'.repeat(w - 2)} bc and more`);
  assert.equal(liveReply(['● the agent waits for some', '  thing more', ...box].join('\n')), 'the agent waits for some thing more');
  // A tool output row cut at the full width: its rest at column 0 stays in the tool block.
  assert.equal(liveReply(['● An answer', '', '● Bash(grep)', '  ⎿  403  // The agent waits for t', 'he terminal', ...box].join('\n')), null);
});
