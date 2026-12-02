// Slash commands for a chat-only (headless) Claude Code window. `claude -p` answers some of them as text (/context, /cost, /usage, /model,
// /config, /mcp, /agents, /output-style, /effort) and says "isn't available in this environment" for the rest. mttyd answers those
// here, from files and its own state, and shows the answer as a reply in the chat. The command never reaches Claude Code.
import { existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { execFile } from 'node:child_process';
import { join } from 'node:path';

const read = f => { try { return readFileSync(f, 'utf8'); } catch { return null; } };
const json = f => { try { return JSON.parse(read(f)); } catch { return null; } };
const list = d => { try { return readdirSync(d); } catch { return []; } };
const size = f => { try { return statSync(f).size; } catch { return 0; } };
const kb = n => (n < 1024 ? `${n} B` : `${(n / 1024).toFixed(1)} KB`);
const sh = (cmd, args, cwd) => new Promise(done => execFile(cmd, args, { cwd, timeout: 8000, maxBuffer: 1 << 20 }, (e, out, err) => done((out || err || e?.message || '').trim())));
const clip = (s, n = 4000) => (s.length > n ? `${s.slice(0, n)}\n… (${s.length - n} more characters)` : s);

/** The settings files that Claude Code merges, from the broadest to the narrowest. */
const settingsFiles = ctx => [
  ['User', join(ctx.configDir, 'settings.json')],
  ['Project', join(ctx.cwd, '.claude', 'settings.json')],
  ['Local', join(ctx.cwd, '.claude', 'settings.local.json')],
];

/** The commands that only the terminal of Claude Code can do. The answer names the way: a button of the app, or the terminal. */
const NOTE = {
  rewind: 'Rewind of files needs the terminal. Tap the terminal button at the top, then use /rewind there. The chat stays.',
  theme: 'The theme of the app is in Settings, Appearance. Chat only has no terminal colors.',
  ide: 'No IDE runs on this phone, so there is nothing to connect.',
  'terminal-setup': 'The terminal keys of mtty need no setup.',
  'remote-control': 'Remote Control is not supported in mtty.',
  resume: 'Open History in the drawer to resume an earlier chat.',
  'add-dir': 'A working folder is set when the session starts. Start a new session in the folder that you need.',
  exit: 'Close the session from the drawer.',
  quit: 'Close the session from the drawer.',
  logout: 'Sign out in Settings, Claude Code accounts.',
  tasks: 'Chat only has no background task panel. A task that Claude Code starts shows as a tool card in the chat.',
};

const frontmatter = (path, key) => read(path)?.match(/^---\n([\s\S]*?)\n---/)?.[1].match(new RegExp(`^${key}:\\s*(.*)$`, 'm'))?.[1].replace(/^["']|["']$/g, '') || '';

const HANDLERS = {
  help: ctx => {
    const lines = ctx.commands.map(c => `- \`/${c.name}\`${c.description ? `: ${c.description}` : ''}`);
    return `**Commands**\n\n${lines.join('\n')}`;
  },

  status: ctx => {
    const s = ctx.state;
    const account = json(join(ctx.configDir, '.claude.json'))?.oauthAccount;
    return [
      '**Status**', '',
      `- Version: ${ctx.version || 'unknown'}`,
      `- Model: ${s.model || 'unknown'}${s.effort ? `, effort ${s.effort}` : ''}`,
      `- Permission mode: ${s.permissionMode || 'default'}`,
      `- Session: \`${s.sessionId || 'none yet'}\``,
      `- Folder: \`${ctx.cwd}\``,
      `- Account: ${account?.emailAddress || ctx.configDir}`,
      `- Settings: ${settingsFiles(ctx).filter(([, f]) => existsSync(f)).map(([n]) => n).join(', ') || 'none'}`,
    ].join('\n');
  },

  memory: ctx => {
    const slug = ctx.cwd.replace(/[^a-zA-Z0-9]/g, '-');
    const files = [
      ['User', join(ctx.configDir, 'CLAUDE.md')],
      ['Project', join(ctx.cwd, 'CLAUDE.md')],
      ['Project (in .claude)', join(ctx.cwd, '.claude', 'CLAUDE.md')],
      ['Local', join(ctx.cwd, 'CLAUDE.local.md')],
    ].filter(([, f]) => existsSync(f));
    const dir = join(ctx.configDir, 'projects', slug, 'memory');
    const notes = list(dir).filter(f => f.endsWith('.md'));
    const out = ['**Memory**', ''];
    for (const [name, f] of files) out.push(`- ${name}: \`${f}\` (${kb(size(f))})`);
    if (!files.length) out.push('- No CLAUDE.md file. `/init` writes one.');
    if (notes.length) { out.push('', `Memory notes of this project (\`${dir}\`):`); for (const f of notes) out.push(`- ${f} (${kb(size(join(dir, f)))})`); }
    out.push('', 'Ask Claude to change a memory file, or open it in the file viewer.');
    return out.join('\n');
  },

  permissions: ctx => {
    const out = ['**Permissions**', '', `Mode now: **${ctx.state.permissionMode || 'default'}**. The mode pill changes it.`];
    for (const [name, f] of settingsFiles(ctx)) {
      const p = json(f)?.permissions;
      if (!p) continue;
      for (const kind of ['allow', 'ask', 'deny']) {
        if (Array.isArray(p[kind]) && p[kind].length) out.push('', `${name}, ${kind}:`, ...p[kind].map(r => `- \`${r}\``));
      }
    }
    if (out.length === 3) out.push('', 'No allow, ask or deny rules in the settings files.');
    return out.join('\n');
  },

  hooks: ctx => {
    const out = ['**Hooks**', ''];
    let n = 0;
    for (const [name, f] of settingsFiles(ctx)) {
      const hooks = json(f)?.hooks || {};
      for (const [event, groups] of Object.entries(hooks)) {
        for (const g of Array.isArray(groups) ? groups : []) for (const h of Array.isArray(g?.hooks) ? g.hooks : []) {
          n++;
          out.push(`- ${event}${g.matcher ? ` (${g.matcher})` : ''}, ${name}: \`${clip(String(h.command || h.type), 120)}\``);
        }
      }
    }
    if (!n) out.push('No hooks in the settings files.');
    return out.join('\n');
  },

  skills: ctx => {
    const dirs = [ctx.configDir, join(ctx.cwd, '.claude')];
    const out = ['**Skills**', ''];
    for (const d of dirs) for (const name of list(join(d, 'skills'))) {
      const f = join(d, 'skills', name, 'SKILL.md');
      if (existsSync(f)) out.push(`- \`${name}\`${frontmatter(f, 'description') ? `: ${clip(frontmatter(f, 'description'), 140)}` : ''}`);
    }
    if (out.length === 2) out.push('No skills found.');
    return out.join('\n');
  },

  plugin: ctx => {
    const installed = json(join(ctx.configDir, 'plugins', 'installed_plugins.json'))?.plugins || {};
    const names = Object.keys(installed);
    return ['**Plugins**', '', ...(names.length ? names.map(n => `- ${n}`) : ['No plugins installed.']), '', 'Install or remove plugins in the terminal: `claude plugin`.'].join('\n');
  },

  diff: async ctx => {
    const status = await sh('git', ['status', '-sb'], ctx.cwd);
    const stat = await sh('git', ['diff', '--stat', 'HEAD'], ctx.cwd);
    if (/not a git repository/i.test(status)) return 'This folder is not a git repository.';
    return `**Changes**\n\n\`\`\`\n${clip(status)}\n\n${clip(stat || 'No change since the last commit.')}\n\`\`\``;
  },

  export: ctx => {
    if (!ctx.transcript) return 'Nothing to export yet: send a message first.';
    const out = ['# Claude Code chat', ''];
    for (const item of ctx.items) {
      if (item.kind === 'user') out.push('## You', '', item.text, '');
      else if (item.kind === 'text') out.push('## Claude', '', item.text, '');
    }
    const file = join(ctx.cwd, `claude-export-${new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19)}.md`);
    writeFileSync(file, out.join('\n'));
    return `Exported to \`${file}\``;
  },

  doctor: async ctx => {
    const checks = [];
    const ok = (name, good, detail) => checks.push(`- ${good ? 'OK' : 'Problem'}: ${name}${detail ? `, ${detail}` : ''}`);
    ok('Claude Code', !!ctx.version, ctx.version || 'no version found');
    ok('Config folder', existsSync(ctx.configDir), ctx.configDir);
    for (const [name, f] of settingsFiles(ctx)) if (existsSync(f)) ok(`${name} settings`, json(f) !== null, json(f) === null ? 'the JSON does not parse' : f);
    ok('Sign-in', !!json(join(ctx.configDir, '.claude.json'))?.oauthAccount, 'account file');
    ok('Node', true, process.version);
    ok('Git', !/not found|ENOENT/i.test(await sh('git', ['--version'], ctx.cwd)), await sh('git', ['--version'], ctx.cwd));
    return `**Doctor**\n\n${checks.join('\n')}`;
  },
};

/**
 * The answer for a slash command of a chat-only window, as markdown, or null when Claude Code takes the command.
 * [ctx] has cwd, configDir, version, state (the stream parser state), commands, items and transcript (for /export).
 * `/plan` has no text of its own: it sets the plan mode through ctx.setMode and says so.
 */
export async function localCommand(text, ctx) {
  const m = text.trim().match(/^\/([\w:-]+)(?:\s+([\s\S]*))?$/);
  if (!m) return null;
  const name = m[1].toLowerCase();
  if (name === 'plan') { await ctx.setMode('plan'); return 'Plan mode is on. Claude Code will plan and ask before it changes files.'; }
  if (Object.hasOwn(HANDLERS, name)) return HANDLERS[name](ctx, m[2] || '');
  return Object.hasOwn(NOTE, name) ? NOTE[name] : null; // not the names of Object.prototype
}

export const LOCAL_COMMANDS = [...Object.keys(HANDLERS), ...Object.keys(NOTE), 'plan', 'login'];
