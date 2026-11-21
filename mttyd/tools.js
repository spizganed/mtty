// The tool names of each agent in the names that the app draws cards for (Claude Code names: Bash, Read, Edit, ...).
// One table for each agent, one place for all parsers and bridges. A tool that no table names keeps its real name.
// Was: six tables in four files; an unknown tool became "Bash" in one place, "mcp__opencode__x" or "Tool" in others.

export const TOOLS = {
  opencode: { write: 'Write', bash: 'Bash', shell: 'Bash', read: 'Read', edit: 'Edit', glob: 'Glob', grep: 'Grep', webfetch: 'WebFetch', websearch: 'WebSearch', task: 'Task', subagent: 'Task', todowrite: 'TodoWrite' },
  hermes: { terminal: 'Bash', read_file: 'Read', write_file: 'Write', patch: 'Edit', search_files: 'Grep', delegate_task: 'Task' },
  pi: { bash: 'Bash', read: 'Read', write: 'Write', edit: 'Edit', find: 'Glob', grep: 'Grep', ls: 'LS', task: 'Task' },
  // Codex: the function names of its rollout and of its app-server items.
  codex: { exec_command: 'Bash', shell: 'Bash', local_shell: 'Bash', container_exec: 'Bash', shell_command: 'Bash', apply_patch: 'Edit', web_search: 'WebSearch', spawn_agent: 'Task' },
  // ACP: the tool kind of the protocol. DeepSeek Harness sends kind "other" and the tool name as the title: acpTitle.
  acp: { execute: 'Bash', edit: 'Edit', read: 'Read', search: 'Grep', fetch: 'WebFetch', delete: 'Bash', move: 'Bash' },
  // Antigravity: the tool names of its own transcript (brain/<id>/.system_generated/logs/transcript.jsonl).
  agy: { run_command: 'Bash', read_file: 'Read', write_file: 'Write', search_web: 'WebSearch', invoke_subagent: 'Task', ask_question: 'AskUserQuestion' },
  acpTitle: { bash: 'Bash', read: 'Read', write: 'Write', edit: 'Edit', glob: 'Glob', grep: 'Grep' },
};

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

/** Marks each tool item that starts a subagent (`subagent: true`). The app opens a tab from this field, not from the tool name. */
export const withSubagentMarks = items => items.map(i => (i.kind === 'tool' && SUBAGENT_TOOLS.has(i.name) && !i.subagent ? { ...i, subagent: true } : i));
