// meowtty-browser: a web browser for agents. Headless Firefox through Playwright, in ~/.local/share/meowtty/browser.
//   meowtty-browser install          install Playwright MCP and its Firefox (about 100 MB)
//   meowtty-browser status           "installed" or "not installed"
//   meowtty-browser text <url>       print the title and the visible text of a page (after its scripts ran)
//   meowtty-browser shot <url> <png> save a screenshot of a page
//   meowtty-browser mcp              run the Playwright MCP server on stdio (meowttyd gives it to Claude Code)
// Why Firefox: Chromium hangs under fastroot; Firefox runs with its sandboxes off (the app is the sandbox).
// Playwright knows no Ubuntu 26.04 or Debian 13 build: the Ubuntu 24.04 arm64 build runs on them.
import { spawnSync, spawn } from 'node:child_process';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';

const DIR = join(process.env.HOME, '.local', 'share', 'meowtty', 'browser');
const MCP_VERSION = '0.0.40'; // Playwright 1.56 and Firefox 142: the Firefox of newer builds crashes under fastroot
const MCP_CLI = join(DIR, 'node_modules', '@playwright', 'mcp', 'cli.js');
const PW_CLI = join(DIR, 'node_modules', 'playwright', 'cli.js');
const env = {
  ...process.env,
  PLAYWRIGHT_BROWSERS_PATH: join(DIR, 'browsers'),
  PLAYWRIGHT_HOST_PLATFORM_OVERRIDE: process.arch === 'arm64' ? 'ubuntu24.04-arm64' : 'ubuntu24.04-x64',
  MOZ_DISABLE_CONTENT_SANDBOX: '1', MOZ_DISABLE_GMP_SANDBOX: '1', MOZ_DISABLE_SOCKET_PROCESS_SANDBOX: '1',
  MOZ_DISABLE_RDD_SANDBOX: '1', MOZ_DISABLE_UTILITY_SANDBOX: '1',
};
Object.assign(process.env, env); // playwright-core in this process reads them too
// Without these the content process of Firefox crashes under fastroot: no content sandbox, no site isolation (fission).
const PREFS = { 'security.sandbox.content.level': 0, 'fission.autostart': false };
const MCP_CONFIG = join(DIR, 'mcp-config.json');

const FIREFOX_LIBS = ['libxcb-shm0', 'libx11-xcb1', 'libx11-6', 'libxcb1', 'libxext6', 'libxrandr2', 'libxcomposite1', 'libxcursor1',
  'libxdamage1', 'libxfixes3', 'libxi6', 'libgtk-3-0t64', 'libpangocairo-1.0-0', 'libpango-1.0-0', 'libatk1.0-0t64', 'libcairo-gobject2',
  'libcairo2', 'libgdk-pixbuf-2.0-0', 'libglib2.0-0t64', 'libxrender1', 'libasound2t64', 'libfreetype6', 'libfontconfig1', 'libdbus-1-3',
  'fonts-dejavu-core'];
const installed = () => existsSync(MCP_CLI) && existsSync(join(DIR, 'browsers'));
const die = (text, code = 1) => { console.error(text); process.exit(code); };

async function page(url, use) {
  if (!installed()) die('The browser is not installed. Run: meowtty-browser install');
  if (!/^(https?|file|data):/.test(url || '')) die('Give a URL that starts with http://, https://, file: or data:');
  const { firefox } = createRequire(join(DIR, 'package.json'))('playwright');
  const browser = await firefox.launch({ headless: true, firefoxUserPrefs: PREFS });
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
  // The libraries of Firefox (the list that Playwright asks for) and one font. Debian 13 and Ubuntu 26.04 use these names.
  // Fedora and Arch: not done yet; Playwright names what is missing.
  if (spawnSync('sh', ['-c', 'command -v apt-get']).status === 0) {
    // Old package lists point to removed files. A broken package of the system (often systemd, which cannot set itself up
    // here) makes apt fail after it unpacked the libraries: warn and go on.
    const apt = a => spawnSync('apt-get', a, { env, stdio: 'inherit' }).status === 0;
    if (!apt(['update']) || !apt(['install', '-y', '--no-install-recommends', ...FIREFOX_LIBS])) console.error('apt-get failed: the browser can miss a library.');
  }
  if (!existsSync(join(DIR, 'package.json'))) run('npm', ['init', '-y', '--silent']);
  run('npm', ['install', '--silent', `@playwright/mcp@${MCP_VERSION}`]);
  run('node', [PW_CLI, 'install', 'firefox']);
  console.log('The browser is installed.');
} else if (cmd === 'status') {
  console.log(installed() ? 'installed' : 'not installed');
} else if (cmd === 'text') {
  await page(args[0], async p => {
    console.log(`Title: ${await p.title()}\nURL: ${p.url()}\n`);
    console.log(await p.evaluate(() => (document.body ? document.body.innerText : '')));
  });
} else if (cmd === 'shot') {
  if (!args[1]) die('usage: meowtty-browser shot <url> <file.png>', 2);
  await page(args[0], async p => { await p.screenshot({ path: args[1], fullPage: true }); console.log(args[1]); });
} else if (cmd === 'mcp') {
  if (!installed()) die('The browser is not installed. Run: meowtty-browser install');
  writeFileSync(MCP_CONFIG, JSON.stringify({ browser: { browserName: 'firefox', isolated: true, launchOptions: { headless: true, firefoxUserPrefs: PREFS } } }));
  const c = spawn('node', [MCP_CLI, '--config', MCP_CONFIG], { env, stdio: 'inherit' });
  c.on('exit', code => process.exit(code ?? 1));
} else {
  die('usage: meowtty-browser install | status | text <url> | shot <url> <file.png> | mcp', 2);
}
