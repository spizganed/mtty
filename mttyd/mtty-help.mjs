#!/usr/bin/env node
// mtty-help: the guides of mtty for agents. With no topic it lists the topics; `mtty-help <topic>` prints one.
// The topics are the files help/<topic>.md next to this script. The first line of each is "# <topic>: <summary>".
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = join(dirname(fileURLToPath(import.meta.url)), 'help');
const topics = readdirSync(dir).filter(f => f.endsWith('.md')).map(f => f.slice(0, -3)).sort();
const topic = (process.argv[2] || '').toLowerCase();
if (!topic) {
  console.log('mtty-help <topic> prints a guide. Topics:');
  for (const t of topics) console.log(`  ${readFileSync(join(dir, `${t}.md`), 'utf8').split('\n')[0].replace(/^#\s*/, '')}`);
} else if (/^[a-z-]+$/.test(topic) && existsSync(join(dir, `${topic}.md`))) {
  process.stdout.write(readFileSync(join(dir, `${topic}.md`), 'utf8'));
} else {
  console.error(`mtty-help: no topic "${topic}". Topics: ${topics.join(', ')}`);
  process.exit(1);
}
