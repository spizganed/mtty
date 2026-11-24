// The hook bridge: Claude Code runs this command for hook events and sends the event as JSON on stdin.
// A permission request waits here until mttyd writes the answer file. Claude Code stops this process when the
// user answers in the terminal first.
import { randomBytes } from 'node:crypto';
import { appendFileSync, existsSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';

const status = process.env.MTTY_STATUS;
let raw = '';
for await (const chunk of process.stdin) raw += chunk;
let input;
try { input = JSON.parse(raw); } catch { process.exit(0); }
if (!input || typeof input !== 'object') process.exit(0);
if (!status) process.exit(0);
// A short log of what Claude Code reports. The glitch report of the app includes it.
const log = (extra = {}) => { try { appendFileSync(`${status}.log`, JSON.stringify({ at: Date.now(), event: input.hook_event_name, tool: input.tool_name, ...extra }) + '\n'); } catch {} };
// Claude Code waits for the user (a permission, a question of an MCP server): mttyd shows a card, or the way to the terminal.
if (input.hook_event_name === 'Notification') {
  log({ type: input.notification_type });
  try { writeFileSync(`${status}.notify`, JSON.stringify({ at: Date.now(), type: input.notification_type, message: String(input.message || '').slice(0, 300) })); } catch {}
  process.exit(0);
}
// The plan card is not a yes or no question: the terminal screen shows it.
if (input.hook_event_name !== 'PermissionRequest' || input.tool_name === 'ExitPlanMode') { if (input.hook_event_name === 'PermissionRequest') log({ note: 'left to the screen' }); process.exit(0); }
log();

const base = `${status}.perm.${randomBytes(4).toString('hex')}`;
const clean = () => { rmSync(`${base}.json`, { force: true }); rmSync(`${base}.answer`, { force: true }); };
process.on('SIGTERM', () => { clean(); process.exit(0); });
process.on('SIGINT', () => { clean(); process.exit(0); });
writeFileSync(`${base}.tmp`, JSON.stringify({
  at: Date.now(), pid: process.pid, tool: input.tool_name, input: input.tool_input, suggestions: input.permission_suggestions || [], mode: input.permission_mode,
}));
renameSync(`${base}.tmp`, `${base}.json`);

while (!existsSync(`${base}.answer`)) await new Promise(r => setTimeout(r, 150));
let answer;
try { answer = JSON.parse(readFileSync(`${base}.answer`, 'utf8')); } catch { answer = null; }
clean();
if (!answer?.behavior) process.exit(0); // no decision: Claude Code asks in the terminal
const decision = answer.behavior === 'allow'
  ? { behavior: 'allow', ...(answer.updatedPermissions ? { updatedPermissions: answer.updatedPermissions } : {}), ...(answer.updatedInput ? { updatedInput: answer.updatedInput } : {}) }
  : { behavior: 'deny', message: answer.message || 'Denied in the app' };
process.stdout.write(JSON.stringify({ hookSpecificOutput: { hookEventName: 'PermissionRequest', decision } }));
