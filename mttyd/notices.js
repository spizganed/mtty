// The notices of an agent transcript: the queued messages and task notifications of Claude Code (also written by the ACP
// bridge), the subagent marks of a tool result, the usage limit in an error text, and the gateway notes of Hermes. Pure: no I/O.

/**
 * The text of a message that the user sent during a turn: Claude Code writes it as a "queued_command" attachment.
 * The prompt is a string, or a list of content blocks (newer versions, with no `origin`). A command of the system
 * (a task notification, a hook) has an `origin` that is not "human": it is no bubble. Returns '' for those.
 */
export function queuedPrompt(attachment) {
  const a = attachment;
  if (a?.type !== 'queued_command') return '';
  if (a.origin && a.origin.kind !== 'human') return '';
  if (a.commandMode && a.commandMode !== 'prompt' && !a.origin) return '';
  const p = a.prompt;
  const text = typeof p === 'string' ? p : Array.isArray(p) ? p.filter(b => b?.type === 'text' && typeof b.text === 'string').map(b => b.text).join('\n') : '';
  return text.trim() ? text : '';
}

/**
 * A line of status for a system message that Claude Code queues: a finished background task or monitor event
 * (`<task-notification>` with a `<summary>`), or a prompt from a schedule. It is no bubble of the user. Returns '' for a human prompt.
 */
const decodeEntities = t => t.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&');
/**
 * A `<task-notification>` of Claude Code (also written by the ACP bridge for a subagent that ended): a background task
 * ended, or a monitor sent an event. Returns null for any other text. [text] is the summary, [event] the line that a monitor
 * saw, [status] completed, failed, killed or stopped (no status: an event, the task runs on), [tool] the call that started it.
 */
export function taskNotice(raw) {
  if (typeof raw !== 'string' || !raw.includes('<task-notification>')) return null;
  const tag = n => decodeEntities(new RegExp(`<${n}>([\\s\\S]*?)</${n}>`).exec(raw)?.[1]?.trim() || '');
  const event = tag('event'), status = tag('status'), tool = tag('tool-use-id');
  return {
    text: shortSummary(tag('summary')) || 'A background task sent an update', task: true,
    ...(event ? { event: event.length > 400 ? `${event.slice(0, 397)}...` : event } : {}),
    ...(status ? { status } : {}), ...(tool ? { tool } : {}),
  };
}

// A summary in one line. A finished background command names the whole command: keep its first words.
function shortSummary(summary) {
  const task = /^Background command "([\s\S]*)" (completed|failed|was stopped)(.*)$/.exec(summary);
  if (task) { const cmd = task[1].replace(/\s+/g, ' ').trim(); return `Background command "${cmd.length > 40 ? `${cmd.slice(0, 37)}...` : cmd}" ${task[2]}${task[3]}`; }
  return summary.length > 160 ? `${summary.slice(0, 157)}...` : summary;
}

export function queuedNotice(attachment) {
  const a = attachment;
  if (a?.type !== 'queued_command' || queuedPrompt(a)) return '';
  const raw = typeof a.prompt === 'string' ? a.prompt : Array.isArray(a.prompt) ? a.prompt.map(b => b?.text || '').join('\n') : '';
  const summary = decodeEntities(/<summary>([\s\S]*?)<\/summary>/.exec(raw)?.[1]?.trim() || '');
  if (summary) return shortSummary(summary);
  if (a.commandMode === 'task-notification' || a.origin?.kind === 'task-notification') return 'A background task sent an update';
  const text = raw.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim();
  const who = a.origin?.kind && a.origin.kind !== 'human' ? a.origin.kind : (a.commandMode && a.commandMode !== 'prompt' ? a.commandMode : '');
  return text && who ? `${who}: ${text.length > 120 ? `${text.slice(0, 117)}...` : text}` : '';
}


/**
 * The Hermes gateway writes the results of background subagents into the chat as a user message, marked as an internal
 * notification. It is not the user's words: a muted notice with its first line. Null for a message of the user.
 */
export function hermesGatewayNote(text) {
  if (!/\[INTERNAL NOTIFICATION\b/.test(text)) return null;
  const first = text.split('\n').map(l => l.replace(/^[-\s]+|[-\s]+$/g, '')).find(l => l && !l.startsWith('[INTERNAL NOTIFICATION')) || 'A background task ended';
  return first.length > 160 ? `${first.slice(0, 157)}...` : first;
}


/**
 * A usage or rate limit in the error text of an agent, or null. [resetsAt] (seconds since 1970) when the text names the reset:
 * a clock time ("resets 6pm", "try again at 18:30"), a wait ("try again in 2 hours 5 minutes", "retry after 120 seconds") or a
 * date ("2026-11-24T03:00:00Z"). Null when it names none. [now]: milliseconds, for tests.
 * The words come from the agents: Claude Code, Codex, OpenCode ("Free usage limit reached"), OpenRouter (429, "rate-limited"),
 * Antigravity and Gemini ("RESOURCE_EXHAUSTED", "quota"), Grok and Cursor ("usage limit").
 */
export function limitInfo(text, now = Date.now()) {
  const t = String(text || '');
  if (!/(usage|rate|plan|session|weekly|5-hour|free usage) limit|limit (reached|exceeded)|hit your (usage )?limit|quota (exceeded|exhausted|reached)|exceeded your (current )?quota|RESOURCE_EXHAUSTED|FreeUsageLimit|too many requests|rate[- ]?limited|\b429\b/i.test(t)) return null;
  const sec = ms => Math.round(ms / 1000);
  const iso = t.match(/\b(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2}))\b/);
  if (iso) { const at = Date.parse(iso[1]); if (at > now) return { resetsAt: sec(at) }; }
  const wait = t.match(/(?:try again|retry|resets?|available again|wait)\s+(?:in|after)\s+((?:\d+\s*(?:hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b[\s,and]*)+)/i)
    || t.match(/retry-after:?\s*((\d+))\b/i);
  if (wait) {
    let ms = 0;
    for (const [, n, u] of wait[1].matchAll(/(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)?/gi)) {
      const k = (u || 's').toLowerCase()[0];
      ms += Number(n) * (k === 'h' ? 3600_000 : k === 'm' ? 60_000 : 1000);
    }
    if (ms > 0) return { resetsAt: sec(now + ms) };
  }
  const clock = t.match(/(?:resets?|try again|available again|until)\s+(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*([ap]\.?m\.?)?/i);
  if (clock && (clock[2] || clock[3])) {
    let h = Number(clock[1]) % 24;
    const m = Number(clock[2] || 0), ap = (clock[3] || '').toLowerCase()[0];
    if (ap === 'p' && h < 12) h += 12;
    if (ap === 'a' && h === 12) h = 0;
    const d = new Date(now);
    d.setHours(h, m, 0, 0);
    if (d.getTime() <= now) d.setDate(d.getDate() + 1);
    return { resetsAt: sec(d.getTime()) };
  }
  return { resetsAt: null };
}

// The subagent marks of a Claude Code tool result (D4). running: the subagent works on after this result, until a notice
// names its call: a background subagent ("Async agent launched"), or a SendMessage that resumed a subagent (its result names
// resumedAgentId). subagent: the call starts a subagent (the SendMessage).
export function subagentResult(text) {
  // The whole result is the JSON of SendMessage. A command output that only quotes the key (a grep of this file) is no subagent.
  let resumed = false;
  if (text.startsWith('{')) try { resumed = typeof JSON.parse(text)?.resumedAgentId === 'string'; } catch {}
  return resumed ? { running: true, subagent: true } : /^Async agent launched/.test(text) ? { running: true } : {};
}
