// The PulseAudio port of the desktop is on 127.0.0.1, which every Android app reaches: it must check the cookie.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

const screen = new URL('../app/src/main/assets/desktops/screen.sh', import.meta.url);

test('the PulseAudio TCP module checks the cookie and allows no anonymous client', { skip: !existsSync(screen) }, () => {
  const s = readFileSync(screen, 'utf8');
  const tcp = s.split('\n').find(l => l.includes('module-native-protocol-tcp'));
  assert.ok(tcp, 'screen.sh loads the TCP module');
  assert.match(tcp, /listen=127\.0\.0\.1/);
  assert.match(tcp, /auth-cookie-enabled=1/);
  assert.doesNotMatch(tcp, /auth-anonymous=1/);
});
