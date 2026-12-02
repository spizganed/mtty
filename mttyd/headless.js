// Headless Claude Code: `claude -p --input-format stream-json --output-format stream-json`. Pure functions, no I/O.
// The process writes one JSON object for each line. A parser keeps the state of one session between lines.

/**
 * Pure: the readable part of a turn error. A provider error often comes as JSON after a prefix
 * ("Internal error: turn failed: 429: {"message":"Provider returned error","metadata":{"raw":"... is rate-limited ..."}}").
 * The chat shows the prefix and the most specific message of the JSON (metadata.raw, else error.message, else message).
 * Other text stays as it is.
 */
export function plainError(text) {
  const t = String(text || '');
  const at = t.indexOf('{');
  if (at < 0) return t;
  let j;
  try { j = JSON.parse(t.slice(at)); } catch { return t; }
  const pick = v => (typeof v === 'string' && v.trim() ? v.trim() : null);
  const msg = pick(j?.metadata?.raw) || pick(j?.error?.metadata?.raw) || pick(j?.error?.message) || pick(j?.message) || pick(j?.error);
  if (!msg) return t;
  const head = t.slice(0, at).replace(/[\s:]+$/, '');
  return head ? `${head}: ${msg}` : msg;
}

/**
 * Pure: why a request failed and goes again, in a few words. Claude Code sends error_status (null: no answer at all, the
 * network or the server is down) and a kind (rate_limit, server_error, ...). The bridges send a message.
 */
export function retryCause(e) {
  const status = e.error_status;
  if (status === 429 || e.error === 'rate_limit') return 'Rate limited';
  if (status === 529) return 'The service is overloaded';
  if (status >= 500) return `Server error ${status}`;
  if (status === 401 || status === 403 || e.error === 'authentication_failed') return 'Sign-in refused';
  if (status == null && (e.error == null || e.error === 'unknown' || e.error === 'server_error') && 'error_status' in e) return 'No connection to the service';
  const text = plainError(String(e.error || '')).replace(/\s+/g, ' ').trim();
  return text ? (text.length > 80 ? `${text.slice(0, 79)}…` : text) : null;
}

/** One user message for the stdin of the process. [images] are { mime, data } with base64 data. */
export function userMessage(text, images = [], uuid = null) {
  const content = [
    // An image with a path (and no bytes) goes to a bridge: it makes the agent's own input from the file.
    ...images.map(i => ({ type: 'image', source: i.path ? { type: 'path', path: i.path, media_type: i.mime } : { type: 'base64', media_type: i.mime, data: i.data } })),
    ...(text ? [{ type: 'text', text }] : []),
  ];
  // [uuid] names the message: Claude Code reports its command_lifecycle by it, and cancel_async_message withdraws it while it waits.
  return { type: 'user', ...(uuid ? { uuid } : {}), message: { role: 'user', content } };
}

/** A control request: the SDK protocol of the process (interrupt, set_model, set_permission_mode). */
/**
 * One JSON line for the input of an agent process. U+2028 and U+2029 are valid raw in JSON, but the line readers of the bridges
 * (Node readline) end a line there: they go escaped.
 */
export const jsonLine = message => JSON.stringify(message).replace(/\u2028/g, '\\u2028').replace(/\u2029/g, '\\u2029') + '\n';

export const controlRequest = (id, request) => ({ type: 'control_request', request_id: id, request });

/** The answer to a `can_use_tool` request of the process. [answer] is { behavior, updatedInput?, updatedPermissions?, message? }. */
export function permissionAnswer(requestId, answer) {
  const response = answer.behavior === 'allow'
    ? { behavior: 'allow', updatedInput: answer.updatedInput ?? {}, ...(answer.updatedPermissions ? { updatedPermissions: answer.updatedPermissions } : {}) }
    : { behavior: 'deny', message: answer.message || 'Denied in the app' };
  return { type: 'control_response', response: { subtype: 'success', request_id: requestId, response } };
}

/**
 * The state of one headless session. `feed(line)` takes a line of stdout and returns what it changes:
 * { items } chat items (a block that grows has the id "live" or "live-think"), plus the state read from `state`.
 * `chatItems` turns an assistant or user line into items (the transcript parser of mttyd: both have the same shape).
 */
/** The tool call ids of the scheduled jobs that are still due at [now]: a one-shot job that fired is gone. */
export const cronTools = (state, now = Date.now()) => [...state.crons.values()].filter(j => !j.once || j.next > now).map(j => j.tool);

export function streamParser(chatItems) {
  const state = {
    busy: false, since: 0, tokens: 0, sessionId: null, model: null, permissionMode: null,
    live: '', think: '', toolLive: null, limits: null, limitsAt: 0, effort: null, usage: null, lastUsage: null, lastUsageAt: null, modelUsage: null, cost: null, commands: [], pending: new Map(), error: null,
    bg: new Map(), tasks: new Map(), // the background shells that still run (task id -> tool use id), and every Bash task (see trackShells)
    crons: new Map(), // the scheduled jobs of this process (job id -> { tool, once, next }), see trackCrons
    turnSeen: false, // a reply of the agent came after the last user message
    retry: null, turns: 0, reply: '', // the turns that ended (a turn that the user stopped does not count), and the last text reply of the agent
    cmd: new Map(), // message uuid -> its last command_lifecycle state: queued, started, completed or cancelled
    running: new Set(), lastAt: 0, sentAt: 0, // the tool calls with no result yet, the time of the last line (see trackTools) and of the last message that mttyd sent
  };
  // The tool calls that run now: a long command sends no line, and that silence is no fault of the service.
  const trackTools = e => {
    if (e.type === 'result') { state.running.clear(); return; }
    // An ACP bridge writes its tool calls to the transcript, not to the stream: it names the calls that run in system lines.
    if (e.type === 'system' && e.subtype === 'tool_started' && e.tool_use_id) { state.running.add(String(e.tool_use_id)); return; }
    if (e.type === 'system' && e.subtype === 'tool_ended') { state.running.delete(String(e.tool_use_id)); return; }
    const c = e.message?.content;
    if (!Array.isArray(c)) return;
    for (const b of c) {
      if (e.type === 'assistant' && b?.type === 'tool_use' && b.id) state.running.add(b.id);
      if (e.type === 'user' && b?.type === 'tool_result') state.running.delete(b.tool_use_id);
    }
  };
  // Background shells (Bash with run_in_background). Claude Code counts them in its footer, which chat only has not: the stream says it
  // with system frames. task_started names the shell (is_backgrounded), task_updated and task_notification end it. A shell outlives its turn.
  const trackShells = e => {
    if (e.type !== 'system' || !e.task_id) return;
    if (e.subtype === 'task_started' && e.task_type === 'local_bash') {
      state.tasks.set(e.task_id, e.tool_use_id);
      if (e.is_backgrounded) state.bg.set(e.task_id, e.tool_use_id);
    } else if (e.subtype === 'task_updated') {
      const st = e.patch?.status;
      if (st && st !== 'running' && st !== 'pending') { state.bg.delete(e.task_id); state.tasks.delete(e.task_id); }
      else if (e.patch?.is_backgrounded && state.tasks.has(e.task_id)) state.bg.set(e.task_id, state.tasks.get(e.task_id));
    } else if (e.subtype === 'task_notification') { state.bg.delete(e.task_id); state.tasks.delete(e.task_id); }
  };
  // Scheduled jobs (CronCreate). The stream has no frame for them: the result of CronCreate names the job, CronDelete ends it.
  // A job lives only as long as this process; a one-shot job ends when it fired.
  const deleteCron = id => {
    if (!id) return;
    state.crons.delete(id);
    for (const [k, v] of state.crons) {
      if (v.taskId === id || (!v.taskId && (id.includes('/') || /^task/i.test(id)) && k === `task${id.split('/').pop().replace(/\D/g, '')}`)) state.crons.delete(k);
    }
  };
  const trackCrons = e => {
    // An ACP bridge (Antigravity `schedule`) says it with a frame: a timer that fires once at `next` (ms), or recurring.
    if (e.type === 'system' && e.subtype === 'cron_scheduled' && e.id) { state.crons.set(String(e.id), { tool: String(e.tool_use_id), ...(e.task_id && { taskId: String(e.task_id) }), once: e.once !== false, next: Number(e.next) || 0 }); return; }
    if (e.type === 'system' && e.subtype === 'cron_cancelled') { deleteCron(String(e.id || e.task_id || '')); return; }
    const c = e.message?.content;
    if (!Array.isArray(c)) return;
    for (const b of c) {
      if (e.type === 'assistant' && b?.type === 'tool_use' && b.name === 'CronDelete') deleteCron(String(b.input?.id || ''));
      if (e.type === 'assistant' && b?.type === 'tool_use' && b.name === 'KillShell') deleteCron(String(b.input?.shell_id || ''));
      const r = e.tool_use_result;
      if (e.type === 'user' && b?.type === 'tool_result' && r?.id && r.humanSchedule) {
        state.crons.set(String(r.id), { tool: b.tool_use_id, once: r.recurring === false, next: Number(r.nextFireAt) || 0 });
      }
    }
  };
  const feed = line => {
    let e;
    try { e = JSON.parse(line); } catch { return { items: [] }; }
    if (!e || typeof e !== 'object') return { items: [] };
    // The time of the last line: a turn with no line for a long time and no tool that runs shows how long the agent is silent.
    state.lastAt = Date.now();
    trackShells(e);
    trackCrons(e);
    trackTools(e);
    switch (e.type) {
      case 'command_lifecycle':
        if (e.command_uuid) { if (state.cmd.size > 200) state.cmd.clear(); state.cmd.set(e.command_uuid, e.state); }
        return { items: [] };
      case 'system':
        // A bridge signs the agent in over ACP: the link of the sign-in page (null: the sign-in ended).
        if (e.subtype === 'auth') state.auth = e.url ? { url: String(e.url), method: String(e.method || '') } : null;
        if (e.subtype === 'init') {
          state.auth = null;
          state.sessionId = e.session_id; state.model = e.model; state.permissionMode = e.permissionMode; if (e.effort) state.effort = e.effort;
          state.commands = e.slash_commands || [];
        }
        // A request that failed and goes again (Claude Code api_retry; the bridges of Codex and pi send the same): the working line
        // says so. Any later output of the turn clears it.
        if (e.subtype === 'api_retry') state.retry = { attempt: Number(e.attempt) || 1, max: Number(e.max_retries) || null, error: String(e.error || '').slice(0, 200), cause: retryCause(e), until: Number(e.retry_delay_ms) > 0 ? Date.now() + Number(e.retry_delay_ms) : null };
        // A change of the mode, model or effort (a bridge says which ones hold after a request).
        if (e.subtype === 'status') {
          if (typeof e.permissionMode === 'string') state.permissionMode = e.permissionMode;
          if (typeof e.model === 'string') state.model = e.model;
          if (typeof e.effort === 'string') state.effort = e.effort;
          else if (e.effort === null) state.effort = null;
        }
        // A bridge names the slash commands of its agent later (ACP available_commands_update): they join the hints.
        if (e.subtype === 'commands') {
          const named = new Set((e.slash_commands || []).map(c => c.name));
          state.commands = [...(state.commands || []).filter(c => !named.has(typeof c === 'string' ? c : c?.name)), ...(e.slash_commands || [])];
        }
        return { items: [] };
      // A bridge sends the output of a command that runs now (an ACP client terminal): the tool card shows it until the result.
      case 'tool_progress':
        state.toolLive = e.done ? null : { id: String(e.tool_use_id), text: String(e.output || '') };
        return { items: [] };
      case 'stream_event': {
        state.retry = null;
        const ev = e.event || {};
        if (ev.type === 'message_start') { if (!state.busy) state.reply = ''; state.busy = true; state.turnSeen = true; if (!state.since) state.since = Date.now(); state.live = ''; state.think = ''; }
        if (ev.type === 'content_block_start') { state.live = ''; state.think = ''; }
        const d = ev.delta;
        if (ev.type === 'content_block_delta' && d?.type === 'text_delta') { state.live += d.text; return { items: [{ id: 'live', kind: 'text', text: state.live }] }; }
        if (ev.type === 'content_block_delta' && d?.type === 'thinking_delta') { state.think += d.thinking; return { items: [{ id: 'live-think', kind: 'thinking', text: state.think }] }; }
        if (ev.type === 'message_delta' && ev.usage?.output_tokens) state.tokens = ev.usage.output_tokens;
        return { items: [] };
      }
      case 'assistant':
      case 'user':
        // A replayed user line (isReplay) echoes a local command, as the answer to set_model: no turn follows it.
        if (e.type === 'user' && !e.isReplay) { state.busy = true; state.turnSeen = false; if (!state.since) state.since = Date.now(); }
        if (e.type === 'assistant') { state.turnSeen = true; state.retry = null; }
        if (e.type === 'user' && !e.isReplay && !e.parent_tool_use_id) state.reply = '';
        if (e.type === 'assistant' && !e.parent_tool_use_id) {
          const c = e.message?.content;
          const t = (typeof c === 'string' ? c : (Array.isArray(c) ? c : []).filter(b => b?.type === 'text').map(b => b.text).join('\n')).trim();
          // A bridge that streams its text (OpenCode) sends an assistant line with no text: the streamed text is the reply.
          if (t) state.reply = t;
          else if (state.live.trim()) state.reply = state.live.trim();
        }
        // A subagent reply (parent_tool_use_id) has its own model, context and cache (Sonnet: 5 min): only main replies set the usage.
        if (e.type === 'assistant' && e.message?.usage && !e.parent_tool_use_id) {
          const u = e.message.usage, c = u.cache_creation;
          // A reply that only reads the cache keeps the TTL of the last write.
          if (c?.ephemeral_1h_input_tokens > 0) state.cacheTtl = '1h'; else if (c?.ephemeral_5m_input_tokens > 0) state.cacheTtl = '5m';
          state.lastUsage = u; state.lastUsageAt = Math.floor(Date.now() / 1000);
        }
        state.live = ''; state.think = '';
        return { items: chatItems(line) };
      case 'result':
        // A local command (a bridge slash command) ends with a result too, but no turn ran: busy is false then.
        if (state.busy && e.stop_reason !== 'cancelled') state.turns++;
        // The text of the result is the last reply too, when no assistant line carried it (a bridge that only streams).
        if (!state.reply && !e.is_error && typeof e.result === 'string' && e.result.trim()) state.reply = e.result.trim();
        else if (!state.reply && state.live.trim()) state.reply = state.live.trim();
        state.busy = false; state.since = 0; state.tokens = 0; state.live = ''; state.think = ''; state.retry = null; state.toolLive = null;
        // A turn that ended asks nothing more. The answers go to the input pipe, not to the stream: a mttyd restart reads the
        // stream from the start and must not show the answered questions again.
        state.pending.clear();
        state.cost = e.total_cost_usd ?? state.cost;
        state.usage = e.usage || state.usage;
        state.modelUsage = e.modelUsage || state.modelUsage;
        state.error = e.is_error ? String(e.result || 'The turn failed') : null;
        if (state.error) { state.errors = (state.errors || 0) + 1; state.errorAt = Date.now(); } // a count: the same error twice shows twice
        return { items: state.error ? [{ id: `err-${e.uuid || Date.now()}`, kind: 'error', text: plainError(state.error) }] : [], done: true };
      case 'rate_limit_event': {
        // The plan limits, as the status line gives them: used_percentage (0 to 100) and resets_at (s since 1970).
        const w = e.rate_limit_info?.unifiedWindows || {};
        const conv = x => (x ? { used_percentage: Math.round((x.utilization ?? 0) * 100), resets_at: x.resetsAt } : null);
        // A window of other length (Codex: 30 days on the free plan) keeps its own key and a label.
        const extra = Object.entries(w).filter(([k, x]) => k !== 'five_hour' && k !== 'seven_day' && x?.label).map(([, x]) => ({ label: x.label, ...conv(x) }));
        state.limits = { fiveHour: conv(w.five_hour), sevenDay: conv(w.seven_day), extra };
        state.limitsAt = Date.now(); // the time of the numbers: the event comes live with the reply
        return { items: [] };
      }
      case 'control_request':
        if (e.request?.subtype === 'can_use_tool') {
          state.pending.set(e.request_id, {
            id: e.request_id, tool: e.request.tool_name, input: e.request.input || {}, suggestions: e.request.permission_suggestions || [], at: Date.now(),
          });
        }
        return { items: [], control: e };
      case 'control_response':
        // The answer to a Stop (mttyd names it stop-<time>). With no reply started there is no turn to end, so no result comes.
        if (String(e.response?.request_id || '').startsWith('stop-') && state.busy && !state.turnSeen) { state.busy = false; state.since = 0; state.tokens = 0; }
        // The answer to a change of the model (model-<time>): the model holds from now on. The init frame names only the first one,
        // so a stream that mttyd reads again after a restart ends on the right model.
        if (String(e.response?.request_id || '').startsWith('model-') && e.response?.subtype === 'success' && e.response.response?.model) state.model = String(e.response.response.model);
        return { items: [] };
      case 'control_cancel_request':
        state.pending.delete(e.request_id);
        return { items: [] };
      default:
        return { items: [] };
    }
  };
  return { state, feed };
}
