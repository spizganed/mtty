// mtty-browser: a web browser for agents. Headless Chromium through Playwright, in ~/.local/share/mtty/browser.
//   mtty-browser install          install Playwright MCP, its Chromium and the libraries Chromium needs (about 150 MB)
//   mtty-browser status           "installed" or "not installed"
//   mtty-browser text <url>       print the title and the visible text of a page (after its scripts ran)
//   mtty-browser shot <url> <png> save a screenshot of a page
//   mtty-browser mcp              run the Playwright MCP server on stdio (mttyd gives it to Claude Code)
// Chromium, because agents expect it. It needs fastroot with the /proc/self/exe exec fix (2026-11-12): Chromium starts its
// zygote with it. Playwright knows no Ubuntu 26.04 or Debian 13 build: the Ubuntu 24.04
// arm64 build runs on them. No Chromium sandbox: it needs namespaces that Android does not give; the app is the sandbox.
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const DIR = join(process.env.HOME, '.local', 'share', 'mtty', 'browser');
const MCP_VERSION = '0.0.40'; // Playwright 1.56: tested under fastroot
const MCP_CLI = join(DIR, 'node_modules', '@playwright', 'mcp', 'cli.js');
const PW_CLI = join(DIR, 'node_modules', 'playwright', 'cli.js');
const MCP_CONFIG = join(DIR, 'mcp-config.json');
const env = {
  ...process.env,
  PLAYWRIGHT_BROWSERS_PATH: join(DIR, 'browsers'),
  PLAYWRIGHT_HOST_PLATFORM_OVERRIDE: process.arch === 'arm64' ? 'ubuntu24.04-arm64' : 'ubuntu24.04-x64',
};
Object.assign(process.env, env); // playwright in this process reads them too
// The libraries of Chromium (the list that Playwright asks for) and one font. Debian 13 and Ubuntu 26.04 use these names.
const CHROMIUM_LIBS = ['libasound2t64', 'libatk-bridge2.0-0t64', 'libatk1.0-0t64', 'libatspi2.0-0t64', 'libcairo2', 'libcups2t64',
  'libdbus-1-3', 'libdrm2', 'libgbm1', 'libglib2.0-0t64', 'libnspr4', 'libnss3', 'libpango-1.0-0', 'libx11-6', 'libxcb1',
  'libxcomposite1', 'libxdamage1', 'libxext6', 'libxfixes3', 'libxkbcommon0', 'libxrandr2', 'fonts-dejavu-core'];

const installed = () => existsSync(MCP_CLI) && existsSync(join(DIR, 'browsers'));
const die = (text, code = 1) => { console.error(text); process.exit(code); };

async function page(url, use) {
  if (!installed()) die('The browser is not installed. Run: mtty-browser install');
  if (!/^(https?|file|data):/.test(url || '')) die('Give a URL that starts with http://, https://, file: or data:');
  const { chromium } = createRequire(join(DIR, 'package.json'))('playwright');
  const browser = await chromium.launch({ headless: true });
  try {
    const p = await browser.newPage();
    await p.goto(url, { timeout: 45000, waitUntil: 'load' });
    await use(p);
  } finally { await browser.close(); }
}

const [cmd, ...args] = process.argv.slice(2);
if (cmd === 'install') {
  mkdirSync(DIR, { recursive: true });
  const run = (c, a) => { const r = spawnSync(c, a, { cwd: DIR, env, stdio: 'inherit' }); if (r.status !== 0) die(`Failed: ${c} ${a.join(' ')}`); };
  // Old package lists point to removed files: update first. Fedora and Arch: not done yet; Playwright names what is missing.
  if (spawnSync('sh', ['-c', 'command -v apt-get']).status === 0) {
    const apt = a => spawnSync('apt-get', a, { env, stdio: 'inherit' }).status === 0;
    if (!apt(['update']) || !apt(['install', '-y', '--no-install-recommends', ...CHROMIUM_LIBS])) console.error('apt-get failed: the browser can miss a library.');
  }
  if (!existsSync(join(DIR, 'package.json'))) run('npm', ['init', '-y', '--silent']);
  run('npm', ['install', '--silent', `@playwright/mcp@${MCP_VERSION}`]);
  run('node', [PW_CLI, 'install', 'chromium-headless-shell']);
  console.log('The browser is installed.');
} else if (cmd === 'status') {
  console.log(installed() ? 'installed' : 'not installed');
} else if (cmd === 'text') {
  await page(args[0], async p => {
    console.log(`Title: ${await p.title()}\nURL: ${p.url()}\n`);
    console.log(await p.evaluate(() => (document.body ? document.body.innerText : '')));
  });
} else if (cmd === 'shot') {
  if (!args[1]) die('usage: mtty-browser shot <url> <file.png>', 2);
  await page(args[0], async p => { await p.screenshot({ path: args[1], fullPage: true }); console.log(args[1]); });
} else if (cmd === 'mcp') {
  if (!installed()) die('The browser is not installed. Run: mtty-browser install');
  writeFileSync(MCP_CONFIG, JSON.stringify({ browser: { browserName: 'chromium', isolated: true, launchOptions: { headless: true, channel: 'chromium-headless-shell', chromiumSandbox: false, args: ['--no-sandbox'] } } }));
  // The server runs in this process: a second node for it cost 47 MB in every chat of every agent. process.env has the
  // Playwright paths already (above); the CLI reads its arguments from process.argv.
  process.argv = [process.argv[0], MCP_CLI, '--config', MCP_CONFIG];
  await import(pathToFileURL(MCP_CLI).href);
} else {
  die('usage: mtty-browser install | status | text <url> | shot <url> <file.png> | mcp', 2);
}
