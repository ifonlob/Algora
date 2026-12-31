import assert from 'node:assert/strict';
import test from 'node:test';
import {
  isAutonomousDesktop,
  isSafeExternalHttpsUrl,
  openExternalUrl,
} from '../src/desktopRuntime.ts';

test('isSafeExternalHttpsUrl permite solo https://443 en hosts autorizados', () => {
  assert.equal(isSafeExternalHttpsUrl('https://aceptaelreto.com/problem/statement.php?id=116'), true);
  assert.equal(isSafeExternalHttpsUrl('https://www.aceptaelreto.com/doc/faq.php'), true);
  assert.equal(isSafeExternalHttpsUrl('https://aceptaelreto.com:443/problem/send.php?id=116'), true);
  assert.equal(isSafeExternalHttpsUrl('https://github.com/ifonlob/Algora'), true);
  assert.equal(isSafeExternalHttpsUrl('https://chromewebstore.google.com/'), true);
  assert.equal(isSafeExternalHttpsUrl('https://addons.mozilla.org/'), true);

  for (const bad of [
    '',
    'http://aceptaelreto.com/',
    'https://aceptaelreto.com:8443/',
    'https://user:pass@aceptaelreto.com/',
    'https://example.invalid/',
    'https://localhost./admin',
    'https://127.0.0.1/',
    'https://192.168.1.1/',
    'https://printer.local./',
    'javascript:alert(1)',
    'file:///etc/passwd',
    'data:text/html,hi',
    'https://aceptaelreto.com/a b',
    'https://aceptaelreto.com/\n',
  ]) {
    assert.equal(isSafeExternalHttpsUrl(bad), false, `debía rechazar ${bad}`);
  }
});

test('openExternalUrl delega en modo autónomo y devuelve false ante error o URL insegura', async () => {
  const originalWindow = globalThis.window;
  const calls = [];
  try {
    globalThis.window = {
      __ALGORA_DESKTOP__: {
        autonomous: true,
        engine: 'tauri2',
        appId: 'algora',
        openExternal: async (url) => {
          calls.push(url);
          if (url.includes('fail=1')) throw new Error('boom');
        },
      },
      open: () => {
        throw new Error('window.open no debe invocarse en modo autónomo');
      },
    };
    assert.equal(isAutonomousDesktop(), true);
    assert.equal(await openExternalUrl('https://aceptaelreto.com/problem/send.php?id=116'), true);
    assert.deepEqual(calls, ['https://aceptaelreto.com/problem/send.php?id=116']);

    assert.equal(await openExternalUrl('https://example.invalid/'), false);
    assert.equal(await openExternalUrl('javascript:alert(1)'), false);
    assert.equal(calls.length, 1);

    assert.equal(await openExternalUrl('https://aceptaelreto.com/doc/faq.php?fail=1'), false);
  } finally {
    globalThis.window = originalWindow;
  }
});

test('openExternalUrl conserva window.open en modo navegador web', async () => {
  const originalWindow = globalThis.window;
  const opened = [];
  try {
    globalThis.window = {
      open: (url, target, features) => {
        opened.push({ url, target, features });
        return {};
      },
    };
    assert.equal(isAutonomousDesktop(), false);
    assert.equal(await openExternalUrl('https://aceptaelreto.com/problem/statement.php?id=116'), true);
    assert.deepEqual(opened, [
      {
        url: 'https://aceptaelreto.com/problem/statement.php?id=116',
        target: '_blank',
        features: 'noopener,noreferrer',
      },
    ]);
    assert.equal(await openExternalUrl('https://localhost./'), false);
    assert.equal(opened.length, 1);
  } finally {
    globalThis.window = originalWindow;
  }
});
