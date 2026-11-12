// The skills and commands of Claude Code (~/.claude/skills/<name>/SKILL.md, ~/.claude/commands/<name>.md) for the other agents.
// Codex and OpenCode have their own skill loaders and do not see these. The bridges list them as slash hints, and a "/name args"
// goes to the agent as the text of the skill. The chat shows what the user typed.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';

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
