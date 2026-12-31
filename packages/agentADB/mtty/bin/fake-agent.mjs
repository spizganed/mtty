#!/usr/bin/env node
// fake-agent.mjs: an agent with no model, for tests of the app. It speaks ACP on stdio, as `grok agent stdio` does.
// Install it as `grok` in the Linux system of the dev app (see README.md), then start a chat only session of Grok.
// The words of a message say what it does, in order:
//   ask        an approval to delete files (each "ask" one more)       askedit   an approval to change a file
//   slow N     a command that runs N seconds                            quiet N   N seconds with no sign of life
//   edit       an edit with a diff                                      fail      the turn ends with an error
//   write N    N seconds of a streamed answer: text, lists, code
//   plan N     a checklist of four steps, N seconds for each
//   help N     N real helpers at once: `mtty-delegate opencode`, on the free default model
// Every turn ends with a reply that names the answers.
import readline from 'node:readline';
import { exec } from 'node:child_process';

if (process.argv.includes('--version')) { console.log('0.0.0-fake'); process.exit(0); }

const out = (m) => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...m }) + '\n');
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const waiting = new Map();
let nextId = 1000, nextCall = 1, stopped = false;
const request = (method, params) => new Promise((resolve) => { const id = nextId++; waiting.set(id, resolve); out({ id, method, params }); });

async function turn(sessionId, text) {
  const update = (u) => out({ method: 'session/update', params: { sessionId, update: u } });
  const say = (t) => update({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: t } });
  const call = (title, kind, rawInput) => {
    const toolCallId = `fake-${process.pid}-${Date.now()}-${nextCall++}`;
    const toolCall = { toolCallId, title, kind, rawInput, status: 'pending' };
    update({ sessionUpdate: 'tool_call', ...toolCall });
    return { toolCall, end: (status, result) => update({ sessionUpdate: 'tool_call_update', toolCallId, status, content: [{ type: 'content', content: { type: 'text', text: result } }] }) };
  };
  const words = text.trim().split(/\s+/), did = [];
  stopped = false;
  for (let i = 0; i < words.length && !stopped; i++) {
    const n = Number(words[i + 1]) || 5;
    if (words[i] === 'ask' || words[i] === 'askedit') {
      const c = words[i] === 'ask' ? call('rm -rf build', 'execute', { command: 'rm -rf build && npm install left-pad' }) : call('Edit notes.txt', 'edit', { file_path: '/root/projects/sandbox/notes.txt' });
      const r = await request('session/request_permission', { sessionId, toolCall: c.toolCall, options: [
        { optionId: 'yes', name: 'Yes', kind: 'allow_once' }, { optionId: 'always', name: 'Yes, always allow this', kind: 'allow_always' }, { optionId: 'no', name: 'No', kind: 'reject_once' }] });
      const answer = r?.outcome?.optionId ?? 'cancelled';
      c.end(answer === 'no' || answer === 'cancelled' ? 'failed' : 'completed', answer);
      did.push(`answer: ${answer}`);
    } else if (words[i] === 'slow') {
      const c = call(`make all (${n} s)`, 'execute', { command: `make all # ${n} s` });
      for (let s = 0; s < n && !stopped; s++) await wait(1000);
      c.end('completed', 'ok');
      did.push(`worked ${n} s`);
    } else if (words[i] === 'quiet') {
      for (let s = 0; s < n && !stopped; s++) await wait(1000);
      did.push(`was quiet ${n} s`);
    } else if (words[i] === 'write') {
      const part = (k) => `## Part ${k}\n\nSome **bold** words and a \`name\` in a line that is long enough to wrap on a phone screen, again and again.\n\n- first point of ${k}\n- second point\n\n\`\`\`js\nconst a${k} = [1, 2, 3].map((x) => x * ${k}) // code\nconsole.log(a${k}.join(', '))\n\`\`\`\n\n`;
      const text = Array.from({ length: n }, (_, k) => part(k + 1)).join('');
      const size = Math.ceil(text.length / (n * 20));
      for (let at = 0; at < text.length && !stopped; at += size) { say(text.slice(at, at + size)); await wait(50); }
      did.push(`wrote ${n} s`);
    } else if (words[i] === 'edit') {
      const c = call('Edit notes.txt', 'edit', { file_path: '/root/projects/sandbox/notes.txt', old_string: 'one\ntwo', new_string: 'one\n2\nthree' });
      await wait(400);
      c.end('completed', 'ok');
      did.push('edited notes.txt');
    } else if (words[i] === 'plan') {
      const steps = ['Read the code', 'Change the card', 'Build the app and run every test that belongs to it', 'Put it on the phone'];
      for (let at = 0; at <= steps.length && !stopped; at++) {
        update({ sessionUpdate: 'plan', entries: steps.map((content, k) => ({ content, priority: 'medium', status: k < at ? 'completed' : k === at ? 'in_progress' : 'pending' })) });
        if (at < steps.length) await wait(n * 1000);
      }
      did.push('did the plan');
    } else if (words[i] === 'help') {
      await Promise.all(Array.from({ length: Number(words[i + 1]) || 1 }, (_, k) => new Promise((done) => {
        const command = `mtty-delegate opencode --role "Check the design ${k + 1}" "Run sleep 5 in a shell, then reply with one short sentence about the colour of the sky."`;
        const c = call(command, 'execute', { command });
        exec(command, (e, stdout, stderr) => { c.end(e ? 'failed' : 'completed', stdout || stderr); done(); });
      })));
      did.push('got help');
    } else if (words[i] === 'fail') throw new Error('The fake agent failed, as you asked.');
  }
  for (const part of `Done. ${did.join(', ') || `You said: ${text}`}.`.match(/\S+\s*/g)) { say(part); await wait(40); }
  return { stopReason: stopped ? 'cancelled' : 'end_turn' };
}

readline.createInterface({ input: process.stdin }).on('line', async (line) => {
  let m;
  try { m = JSON.parse(line); } catch { return; }
  if (!m.method) { waiting.get(m.id)?.(m.result); waiting.delete(m.id); return; }
  if (m.method === 'session/cancel') { stopped = true; for (const [id, f] of waiting) { f(null); waiting.delete(id); } return; }
  if (m.id === undefined) return;
  try {
    const result = m.method === 'initialize' ? { protocolVersion: 1, agentCapabilities: { loadSession: false }, authMethods: [] }
      : m.method === 'session/new' ? { sessionId: `fake-${process.pid}` }
        : m.method === 'session/prompt' ? await turn(m.params.sessionId, m.params.prompt.map((p) => p.text ?? '').join(' ')) : {};
    out({ id: m.id, result });
  } catch (e) { out({ id: m.id, error: { code: -32000, message: e.message } }); }
}).on('close', () => process.exit(0));
