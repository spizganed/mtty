// Run: node --test mttyd/protocol.test.js
// The protocol has no single definition yet (docs/PROTOCOL.md, the handlers in server.js, the `when` in Mttyd.kt).
// This test keeps the three from drifting apart: a new message must be handled and documented.
// The lists below are the gaps that exist today. A gap that gets closed must leave its list (the test says so).
import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const repo = join(here, '..');
const appDir = join(repo, 'app/src/main/kotlin/com/spizganed/mtty');
const files = {
  server: join(here, 'server.js'),
  app: join(appDir, 'daemon/Mttyd.kt'),
  doc: join(repo, 'docs/PROTOCOL.md'),
  more: join(repo, 'docs/PROTOCOL-SETTINGS.md'),
  chat: join(repo, 'docs/PROTOCOL-CHAT.md'),
};
const inRepo = Object.values(files).every(existsSync);
const ktFiles = () => readdirSync(appDir, { recursive: true }).filter(f => String(f).endsWith('.kt')).map(f => join(appDir, String(f)));
// Mttyd.kt, ChatMerge.kt (the kinds of chat rows) and the feature clients (StorageClient.kt, ...) read the messages.
const appFiles = () => [files.app, join(appDir, 'ui/glass/ChatMerge.kt'), ...ktFiles().filter(f => /Client\.kt$/.test(f))];

// Messages that mttyd sends to its command line tools, not to the app.
const FOR_TOOLS = ['api', 'api-res', 'capture', 'cpu-profile', 'detached', 'run', 'run-res', 'screen', 'shell-commands', 'svc', 'svc-res'];
// Gaps in docs/PROTOCOL.md today. Close one by documenting it and removing it here.
const UNDOCUMENTED_HANDLERS = [];
const UNDOCUMENTED_SENT = [];

function read() {
  const server = readFileSync(files.server, 'utf8');
  const app = appFiles().map(f => readFileSync(f, 'utf8')).join('\n');
  const doc = [files.doc, files.more, files.chat].map(f => readFileSync(f, 'utf8')).join('\n'); // PROTOCOL.md, PROTOCOL-SETTINGS.md and PROTOCOL-CHAT.md
  const sent = [...new Set([...server.matchAll(/\bt: '([a-z][a-z0-9-]*)'/g)].map(m => m[1]))];
  const handled = new Set([...app.matchAll(/^\s+"([a-z][a-z0-9-]*)"(?:, "[a-z0-9-]+")* ->/gm)].map(m => m[1]));
  const from = server.indexOf('const handlers = {');
  const handlers = [...new Set([...server.slice(from, from + 60000).matchAll(/^ {6}'?([a-z][a-z0-9-]*)'?: /gm)].map(m => m[1]))];
  // Every send of the app, in all its Kotlin files: mttyd.send("type", ...).
  const appAll = ktFiles().map(f => readFileSync(f, 'utf8')).join('\n');
  const asked = [...new Set([...appAll.matchAll(/\bsend\("([a-z][a-z0-9-]*)"/g)].map(m => m[1]))];
  return { sent, handled, handlers, doc, asked };
}

test('every message that mttyd sends to the app is handled in Mttyd.kt or a feature client', { skip: !inRepo }, () => {
  const { sent, handled } = read();
  const missing = sent.filter(t => !handled.has(t) && !FOR_TOOLS.includes(t));
  assert.deepEqual(missing, [], `The app has no branch for: ${missing.join(', ')}`);
});

test('every handler of mttyd is in docs/PROTOCOL.md, except the known gaps', { skip: !inRepo }, () => {
  const { handlers, doc } = read();
  const missing = handlers.filter(h => !doc.includes(h) && !UNDOCUMENTED_HANDLERS.includes(h));
  assert.deepEqual(missing, [], `Document in docs/PROTOCOL.md: ${missing.join(', ')}`);
  const closed = UNDOCUMENTED_HANDLERS.filter(h => doc.includes(h));
  assert.deepEqual(closed, [], `Now documented: remove from UNDOCUMENTED_HANDLERS: ${closed.join(', ')}`);
});

test('every message to the app is in docs/PROTOCOL.md, except the known gaps', { skip: !inRepo }, () => {
  const { sent, doc } = read();
  const missing = sent.filter(t => !FOR_TOOLS.includes(t) && !doc.includes(t) && !UNDOCUMENTED_SENT.includes(t));
  assert.deepEqual(missing, [], `Document in docs/PROTOCOL.md: ${missing.join(', ')}`);
  const closed = UNDOCUMENTED_SENT.filter(t => doc.includes(t));
  assert.deepEqual(closed, [], `Now documented: remove from UNDOCUMENTED_SENT: ${closed.join(', ')}`);
});

test('every message that the app sends has a handler in mttyd', { skip: !inRepo }, () => {
  const { handlers, asked } = read();
  const missing = asked.filter(t => !handlers.includes(t));
  assert.deepEqual(missing, [], `mttyd has no handler for: ${missing.join(', ')}`);
});
