// The tool names of each agent in the names that the app draws cards for (Claude Code names: Bash, Read, Edit, ...).
// One table for each agent, one place for all parsers and bridges. A tool that no table names keeps its real name.

export const TOOLS = {
  opencode: { write: 'Write', bash: 'Bash', shell: 'Bash', read: 'Read', edit: 'Edit', glob: 'Glob', grep: 'Grep', webfetch: 'WebFetch', websearch: 'WebSearch', task: 'Task', subagent: 'Task', todowrite: 'TodoWrite' },
  hermes: { terminal: 'Bash', read_file: 'Read', write_file: 'Write', patch: 'Edit', search_files: 'Grep', delegate_task: 'Task' },
  pi: { bash: 'Bash', read: 'Read', write: 'Write', edit: 'Edit', find: 'Glob', grep: 'Grep', ls: 'LS', task: 'Task' },
  // Codex: the function names of its rollout and of its app-server items.
  codex: { exec_command: 'Bash', shell: 'Bash', local_shell: 'Bash', container_exec: 'Bash', shell_command: 'Bash', view_image: 'Read', apply_patch: 'Edit', web_search: 'WebSearch', spawn_agent: 'Task' },
  // ACP: the tool kind of the protocol. DeepSeek Harness sends kind "other" and the tool name as the title: acpTitle.
  acp: { execute: 'Bash', edit: 'Edit', read: 'Read', search: 'Grep', fetch: 'WebFetch', delete: 'Bash', move: 'Bash' },
  // Antigravity: the tool names of its own transcript (brain/<id>/.system_generated/logs/transcript.jsonl).
  agy: { run_command: 'Bash', read_file: 'Read', write_file: 'Write', search_web: 'WebSearch', invoke_subagent: 'Task', ask_question: 'AskUserQuestion', schedule: 'CronCreate', manage_task: 'BashOutput' },
  acpTitle: { bash: 'Bash', read: 'Read', write: 'Write', edit: 'Edit', glob: 'Glob', grep: 'Grep' },
};

const spanText = s => (s < 60 ? `${s} s` : s < 3600 ? `${Math.round(s / 60)} min` : `${Math.floor(s / 3600)} h ${String(Math.round((s % 3600) / 60)).padStart(2, '0')} min`);

/** The CronCreate input of an Antigravity `schedule` call, for both the ACP bridge and the terminal transcript parser. */
export function agyScheduleInput(raw = {}, at = 0) {
  if (raw.CronExpression) return { prompt: String(raw.Prompt || ''), cron: String(raw.CronExpression), recurring: true };
  const s = Math.max(0, Number(raw.DurationSeconds) || 0);
  const next = at ? at + s * 1000 : 0;
  return { prompt: String(raw.Prompt || ''), recurring: false, after: spanText(s), ...(next && { next: String(next) }) };
}

/** The app name of tool [name] of [agent] (a key of TOOLS), or the real name when the table has none. */
export function toolName(agent, name) {
  const raw = String(name ?? '');
  return TOOLS[agent]?.[raw.toLowerCase()] || raw;
}

/** The input of a tool in the field names of the app cards (the Claude Code names): file_path, old_string, new_string. */
export function toolInput(appName, input = {}) {
  const out = { ...input };
  if (['Read', 'Write', 'Edit'].includes(appName) && out.file_path === undefined && out.path !== undefined) { out.file_path = out.path; delete out.path; }
  if (out.old_string === undefined && out.oldString !== undefined) { out.old_string = out.oldString; delete out.oldString; }
  if (out.new_string === undefined && out.newString !== undefined) { out.new_string = out.newString; delete out.newString; }
  return out;
}

/** True when the table of [agent] names [name]. */
export const knownTool = (agent, name) => Object.hasOwn(TOOLS[agent] || {}, String(name ?? '').toLowerCase());

/** The tools that start a subagent, by their app name. */
const SUBAGENT_TOOLS = new Set(['Agent', 'Task']);
const DELEGATE_HARNESSES = new Set(['claude', 'codex', 'opencode', 'antigravity', 'pi', 'pimono', 'hermes']);

function parseDelegateCmd(command) {
  const hit = /(?:^|[;&|(\s])mtty-delegate\s+([a-z_]+)\b([\s\S]*)/.exec(String(command || ''));
  if (!hit) return null;
  const harness = hit[1].toLowerCase();
  if (!DELEGATE_HARNESSES.has(harness)) return null;
  const rest = hit[2] || '';
  const flag = name => {
    const m = new RegExp(`--${name}(?:=|\\s+)(?:"([^"]+)"|'([^']+)'|([^\\s;|&]+))`).exec(rest);
    return m ? (m[1] ?? m[2] ?? m[3] ?? '').trim() : null;
  };
  return { harness, role: flag('role'), model: flag('model'), effort: flag('effort') };
}

function isDelegateTool(name) {
  const n = String(name || '');
  return n === 'delegate' || n === 'mcp_phone_delegate' || n.endsWith('__delegate');
}

/**
 * Marks each tool item that starts a subagent (`subagent: true`) and attaches its harness, model and effort when known
 * (native subagents inherit [parentHarness]; cross-harness `mtty-delegate` and MCP `delegate` carry their target harness).
 * Also links delegate result markers (`[mtty-delegate:<id>:<harness>]`).
 */
export function withSubagentMarks(items, parentHarness = null) {
  return items.map(i => {
    if (i.kind === 'result' && typeof i.text === 'string') {
      const m = /\[mtty-delegate:(del-[\w-]+):([a-z_]+)\]/.exec(i.text);
      if (m) return { ...i, subagent: true, delegateId: m[1], harness: m[2] };
      return i;
    }
    if (i.kind !== 'tool') return i;
    if (isDelegateTool(i.name)) {
      const inp = i.input || {};
      const h = typeof inp.harness === 'string' ? inp.harness.toLowerCase() : null;
      return {
        ...i, subagent: true,
        ...(h && { harness: h }),
        ...(inp.model && { model: String(inp.model) }),
        ...(inp.effort && { effort: String(inp.effort) }),
      };
    }
    if (i.name === 'Bash' && i.input?.command) {
      const d = parseDelegateCmd(i.input.command);
      if (d) {
        return {
          ...i, subagent: true, harness: d.harness,
          ...(d.model && { model: d.model }),
          ...(d.effort && { effort: d.effort }),
          ...(d.role && !i.input.description && { input: { ...i.input, description: d.role } }),
        };
      }
    }
    if (SUBAGENT_TOOLS.has(i.name) || i.subagent) {
      const inp = i.input || {};
      const model = i.model || (typeof inp.model === 'string' && inp.model) || (typeof inp.Model === 'string' && inp.Model) || null;
      const effort = i.effort || (typeof inp.effort === 'string' && inp.effort) || null;
      const harness = i.harness || parentHarness || null;
      return {
        ...i, subagent: true,
        ...(harness && { harness }),
        ...(model && { model }),
        ...(effort && { effort }),
      };
    }
    return i;
  });
}
