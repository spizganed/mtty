// The skills and commands of Claude Code (~/.claude/skills/<name>/SKILL.md, ~/.claude/commands/<name>.md) for the other agents.
// Codex and OpenCode have their own skill loaders and do not see these. The bridges list them as slash hints, and a "/name args"
// goes to the agent as the text of the skill. The chat shows what the user typed.
import { existsSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join, resolve, sep } from 'node:path';

const list = d => { try { return readdirSync(d); } catch { return []; } };

/** Pure-ish: name to { file, kind } for the skills and commands in the config folders and the project. A later folder wins. */
export function personalSkills(cwd, env = process.env, home = homedir()) {
  const out = new Map();
  const dirs = [env.CLAUDE_CONFIG_DIR, join(home, '.claude'), cwd && join(cwd, '.claude')].filter(Boolean);
  for (const d of dirs) {
    for (const name of list(join(d, 'skills'))) { const file = join(d, 'skills', name, 'SKILL.md'); if (existsSync(file)) out.set(name, { file, kind: 'skill' }); }
    for (const f of list(join(d, 'commands')).filter(f => f.endsWith('.md'))) out.set(f.slice(0, -3), { file: join(d, 'commands', f), kind: 'command' });
  }
  return out;
}

/** The description line of the front matter of a skill file. */
export function describe(file) {
  try {
    const m = readFileSync(file, 'utf8').match(/^---\n([\s\S]*?)\n---/);
    return (m?.[1].match(/^description:\s*(.*)$/m)?.[1] || '').replace(/^["']|["']$/g, '').replace(/\s+/g, ' ').slice(0, 160);
  } catch { return ''; }
}

/** Pure: the text that the agent gets for a skill or a command file. */
export function skillPrompt(name, entry, body, args) {
  const text = body.replace(/^---\n[\s\S]*?\n---\n?/, '').trim();
  if (entry.kind === 'command') return text.includes('$ARGUMENTS') ? text.replace(/\$ARGUMENTS/g, args) : `${text}${args ? `\n\n${args}` : ''}`;
  return `Follow the skill "${name}" below. Its folder is ${dirname(entry.file)}: the scripts and files that it names are there.${args ? `\n\nArguments: ${args}` : ''}\n\n${text}`;
}

/** "/name args" for a personal skill that the agent does not have itself: the text for the agent, else null. `own` holds the names of the agent. */
export function expandSlash(text, skills, own = new Set()) {
  const m = text.trim().match(/^\/([\w:.-]+)(?:\s+([\s\S]*))?$/);
  const entry = m && !own.has(m[1]) && skills.get(m[1]);
  if (!entry) return null;
  try { return skillPrompt(m[1], entry, readFileSync(entry.file, 'utf8'), (m[2] || '').trim()); } catch { return null; }
}

/** The hints for the personal skills: { name, description }, without the names in `skip`. */
export function personalHints(skills, skip = new Set()) {
  return [...skills].filter(([name]) => !skip.has(name)).map(([name, e]) => ({ name, description: describe(e.file) }));
}

// The skills page of each agent (Settings, Agents, an agent, Skills): the folders it reads, the SKILL.md files in them, and the
// switch "only by /name". Claude Code reads `disable-model-invocation: true`: the agent never loads the skill on its own.

/** The skill folders of each agent, under HOME. Hermes keeps skills in category folders (one level more). */
export const SKILL_DIRS = {
  claude: ['.claude/skills'],
  codex: ['.codex/skills', '.agents/skills'],
  opencode: ['.config/opencode/skills', '.config/opencode/skill'],
  pi: ['.pi/agent/skills'],
  pimono: ['.omp/agent/skills'],
  hermes: ['.hermes/skills'],
  antigravity: ['.gemini/config/skills', '.agents/skills', '.gemini/antigravity-cli/skills', '.gemini/skills'],
};
/** The agents that read the "only by /name" key. */
export const COMMAND_ONLY_AGENTS = new Set(['claude']);
const KEY = 'disable-model-invocation';

/** Pure: the front matter of a SKILL.md: { fields, lines, end } (end: the index of the closing "---" line), or null. */
export function frontMatter(text) {
  const lines = String(text).split('\n');
  if (lines[0].trim() !== '---') return null;
  const end = lines.findIndex((l, i) => i > 0 && l.trim() === '---');
  if (end < 0) return null;
  const fields = {};
  for (const l of lines.slice(1, end)) {
    const m = l.match(/^([A-Za-z][\w-]*):\s*(.*)$/);
    if (m) fields[m[1]] = m[2].replace(/^["']|["']$/g, '').trim();
  }
  return { fields, lines, end };
}

/** Pure: the text with the "only by /name" key set ([on]) or removed. Null when the file has no front matter. */
export function withCommandOnly(text, on) {
  const fm = frontMatter(text);
  if (!fm) return null;
  const head = fm.lines.slice(1, fm.end).filter(l => !l.startsWith(`${KEY}:`));
  if (on) head.push(`${KEY}: true`);
  return ['---', ...head, ...fm.lines.slice(fm.end)].join('\n');
}

function skillOf(dir, group) {
  const file = join(dir, 'SKILL.md');
  let text;
  try { text = readFileSync(file, 'utf8'); } catch { return null; }
  const f = frontMatter(text)?.fields || {};
  return {
    name: f.name || dir.split(sep).pop(), description: f.description || '', path: file, group: group || null,
    commandOnly: /^true$/i.test(f[KEY] || ''), modified: statSync(file).mtimeMs,
  };
}

const subdirs = d => { try { return readdirSync(d, { withFileTypes: true }).filter(e => (e.isDirectory() || e.isSymbolicLink()) && !e.name.startsWith('.')).map(e => join(d, e.name)); } catch { return []; } };

/** The skills of [harness] (a Claude account harness "claude_x" counts as claude), sorted by name. Each skill once. */
export function listSkills(home, harness) {
  const dirs = SKILL_DIRS[harness.startsWith('claude') ? 'claude' : harness] || [];
  const out = new Map();
  for (const rel of dirs) {
    for (const d of subdirs(join(home, rel))) {
      const s = skillOf(d);
      if (s) { if (!out.has(s.name)) out.set(s.name, s); continue; }
      // A category folder (Hermes): its folders hold the skills.
      for (const inner of subdirs(d)) { const t = skillOf(inner, d.split(sep).pop()); if (t && !out.has(t.name)) out.set(t.name, t); }
    }
  }
  return [...out.values()].sort((a, b) => a.name.localeCompare(b.name));
}

/** True when [file] is a SKILL.md inside a skill folder of any agent: the only files the switch may write. */
export function isSkillFile(home, file) {
  const abs = resolve(file);
  return abs.endsWith(`${sep}SKILL.md`) && Object.values(SKILL_DIRS).flat().some(rel => abs.startsWith(join(home, rel) + sep));
}

/** Sets "only by /name" on the SKILL.md [file]. Throws when the file has no front matter. */
export function setCommandOnly(file, on) {
  const text = readFileSync(file, 'utf8');
  const next = withCommandOnly(text, on);
  if (next == null) throw new Error('The SKILL.md has no front matter (the lines between two ---).');
  if (next !== text) writeFileSync(file, next);
}
