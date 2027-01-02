import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EXTENSION_DIR = path.resolve(__dirname, '..');
const SRC_DIR = path.join(EXTENSION_DIR, 'src');

const BASE_FORBIDDEN_PERMISSIONS = [
  'cookies',
  'tabs',
  'activeTab',
  'webRequest',
  'webRequestBlocking',
  'declarativeNetRequest',
  'debugger',
  'clipboardRead',
  'clipboardWrite',
  'scripting',
  'history',
  'downloads',
  'management',
];

const FORBIDDEN_PATTERNS = [
  { name: '.submit(', regex: /\.submit\s*\(/ },
  { name: '.click(', regex: /\.click\s*\(/ },
  { name: 'document.cookie', regex: /\bdocument\.cookie\b/ },
  { name: 'window.postMessage', regex: /\bwindow\.postMessage\b/ },
  { name: 'onMessageExternal', regex: /\bonMessageExternal\b/ },
  { name: 'innerHTML', regex: /\binnerHTML\b/ },
  { name: 'location.reload(', regex: /\blocation\.reload\s*\(/ },
  { name: 'eval(', regex: /\beval\s*\(/ },
  { name: 'new Function', regex: /\bnew\s+Function\b/ },
];

const REQUEST_SUBMIT_RE = /\.requestSubmit\s*\(/g;

function readManifest(filename) {
  const fullPath = path.join(EXTENSION_DIR, filename);
  return JSON.parse(fs.readFileSync(fullPath, 'utf8'));
}

function assertStrictManifest(manifest, expectedPort) {
  const expectedOrigin = `http://127.0.0.1:${expectedPort}`;
  assert.equal(manifest.manifest_version, 3);
  assert.equal(manifest.name, 'Algora Judge Bridge');
  assert.equal(manifest.version, '0.1.0');

  // Permisos mínimos: native (8741) solo storage; portable/Desktop (18741) añade nativeMessaging
  const expectedPerms = expectedPort === 18741 ? ['storage', 'nativeMessaging'] : ['storage'];
  assert.deepEqual(manifest.permissions, expectedPerms);
  const forbidden = expectedPort === 18741
    ? BASE_FORBIDDEN_PERMISSIONS
    : [...BASE_FORBIDDEN_PERMISSIONS, 'nativeMessaging'];
  for (const perm of forbidden) {
    assert.equal(
      manifest.permissions.includes(perm),
      false,
      `Permiso prohibido detectado: ${perm}`,
    );
  }

  // Solo origen loopback exacto del puente
  assert.deepEqual(manifest.host_permissions, [`${expectedOrigin}/*`]);
  assert.equal(
    JSON.stringify(manifest.host_permissions).includes('aceptaelreto.com'),
    false,
  );
  assert.equal(
    JSON.stringify(manifest.host_permissions).includes('localhost'),
    false,
  );

  // Sin superficies externas ni recursos web accesibles
  assert.equal('externally_connectable' in manifest, false);
  assert.equal('web_accessible_resources' in manifest, false);
  assert.equal('optional_permissions' in manifest, false);
  assert.equal('optional_host_permissions' in manifest, false);

  // CSP estricta
  const expectedCsp =
    `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; ` +
    `connect-src ${expectedOrigin}; base-uri 'none'; form-action 'none'; ` +
    `frame-ancestors 'none'; object-src 'none'`;
  assert.deepEqual(manifest.content_security_policy, {
    extension_pages: expectedCsp,
  });

  // Service worker y popup
  assert.deepEqual(manifest.background, {
    service_worker: 'src/service_worker.js',
    type: 'module',
  });
  assert.deepEqual(manifest.action, {
    default_popup: 'popup.html',
    default_title: 'Algora Judge Bridge',
  });

  // Content scripts aislados, idle, solo marco principal
  assert.ok(Array.isArray(manifest.content_scripts));
  assert.equal(manifest.content_scripts.length, 3);

  const [sendScript, submissionScript, algoraScript] = manifest.content_scripts;
  assert.deepEqual(sendScript, {
    matches: ['https://aceptaelreto.com/problem/send.php*'],
    js: ['src/content_send.js'],
    world: 'ISOLATED',
    run_at: 'document_idle',
    all_frames: false,
  });
  assert.deepEqual(submissionScript, {
    matches: ['https://aceptaelreto.com/problem/submission.php*'],
    js: ['src/content_submission.js'],
    world: 'ISOLATED',
    run_at: 'document_idle',
    all_frames: false,
  });
  assert.deepEqual(algoraScript, {
    matches: expectedPort === 8741 ? ['http://127.0.0.1:5173/*', `${expectedOrigin}/*`] : [`${expectedOrigin}/*`],
    js: ['src/content_algora.js'],
    world: 'ISOLATED',
    run_at: 'document_idle',
    all_frames: false,
  });
  // Los content scripts del juez nunca deben incluir orígenes loopback ni localhost;
  // el content script de Algora nunca debe incluir localhost ni dominios externos.
  const judgeCsJson = JSON.stringify([sendScript, submissionScript]);
  assert.equal(judgeCsJson.includes('127.0.0.1'), false, 'content_scripts del juez no debe incluir 127.0.0.1');
  assert.equal(judgeCsJson.includes('localhost'), false, 'content_scripts del juez no debe incluir localhost');
  const algoraCsJson = JSON.stringify(algoraScript);
  assert.equal(algoraCsJson.includes('localhost'), false, 'content_algora no debe incluir localhost');
  assert.equal(algoraCsJson.includes('aceptaelreto.com'), false, 'content_algora no debe incluir aceptaelreto.com');
}

test('manifest.json cumple permisos mínimos, CSP estricta y puerto nativo 8741', () => {
  const manifest = readManifest('manifest.json');
  assertStrictManifest(manifest, 8741);
});

test('manifest.portable.json cumple permisos mínimos, CSP estricta y puerto portátil 18741', () => {
  const manifest = readManifest('manifest.portable.json');
  assertStrictManifest(manifest, 18741);
});

test('escaneo estático de extension/src/ y popup.js rechaza APIs peligrosas y autoenvío', () => {
  assert.equal(fs.existsSync(SRC_DIR), true, 'extension/src/ no existe');
  const srcFiles = fs
    .readdirSync(SRC_DIR)
    .filter((file) => file.endsWith('.js') || file.endsWith('.mjs'))
    .map((file) => path.join(SRC_DIR, file));

  assert.ok(srcFiles.length >= 4, 'Faltan módulos esperados en extension/src/');
  const popupJs = path.join(EXTENSION_DIR, 'popup.js');
  assert.equal(fs.existsSync(popupJs), true, 'extension/popup.js no existe');

  for (const filePath of [...srcFiles, popupJs]) {
    const rel = path.relative(EXTENSION_DIR, filePath);
    const content = fs.readFileSync(filePath, 'utf8');
    for (const pattern of FORBIDDEN_PATTERNS) {
      assert.equal(
        pattern.regex.test(content),
        false,
        `Patrón prohibido "${pattern.name}" detectado en ${rel}`,
      );
    }
    const reqSubmitMatches = content.match(REQUEST_SUBMIT_RE) || [];
    if (rel === path.join('src', 'content_send.js')) {
      assert.equal(
        reqSubmitMatches.length,
        1,
        'content_send.js debe contener exactamente una invocación autorizada de .requestSubmit(',
      );
      assert.match(content, /event\.preventDefault\(\)/, 'content_send.js debe conservar compuerta bubble preventDefault()');
      assert.match(content, /autoSubmitConsumed/, 'content_send.js debe conservar bloqueo de un solo disparo');
    } else {
      assert.equal(
        reqSubmitMatches.length,
        0,
        `Patrón prohibido ".requestSubmit(" detectado fuera de content_send.js en ${rel}`,
      );
    }
  }
});

test('popup.html no contiene scripts ni estilos inline y enlaza popup.js/popup.css', () => {
  const popupHtmlPath = path.join(EXTENSION_DIR, 'popup.html');
  assert.equal(fs.existsSync(popupHtmlPath), true, 'extension/popup.html no existe');
  const html = fs.readFileSync(popupHtmlPath, 'utf8');

  assert.match(html, /<html[^>]*lang="es"/i);
  assert.match(html, /<link[^>]*rel="stylesheet"[^>]*href="popup\.css"/i);
  assert.match(html, /<script[^>]*type="module"[^>]*src="popup\.js"[^>]*><\/script>/i);
  assert.equal(/<script(?![^>]*\bsrc=)[^>]*>/i.test(html), false, 'Script inline prohibido');
  assert.equal(/<style\b/i.test(html), false, 'Etiqueta <style> inline prohibida');
  assert.equal(/\sstyle\s*=/i.test(html), false, 'Atributo style inline prohibido');
  assert.equal(/\son[a-z]+\s*=/i.test(html), false, 'Manejador on* inline prohibido');
});

test('service_worker.js no guarda secretos en chrome.storage.local y aplica TRUSTED_CONTEXTS', () => {
  const swPath = path.join(SRC_DIR, 'service_worker.js');
  const sw = fs.readFileSync(swPath, 'utf8');
  assert.match(sw, /chrome\.storage\.session\.setAccessLevel/);
  assert.match(sw, /chrome\.storage\.local\.setAccessLevel/);
  assert.match(sw, /TRUSTED_CONTEXTS/);
  assert.equal(
    /chrome\.storage\.local\.(?:set|get|remove|clear)\b/.test(sw),
    false,
    'service_worker.js no debe leer ni escribir datos en chrome.storage.local',
  );
  assert.match(sw, /credentials:\s*['"]omit['"]/);
  assert.match(sw, /redirect:\s*['"]error['"]/);
  assert.match(sw, /X-RetoLab-Bridge/);
  // Regresiones H-01..H-05
  assert.match(sw, /function\s+readMatchingPairing\s*\(/);
  assert.match(sw, /chrome\.tabs\.onRemoved\.addListener/);
  assert.match(sw, /PENDING_INTENT_MISMATCH/);
  assert.match(sw, /PAIR_EPOCH_MISMATCH/);
  assert.match(sw, /RESPONSE_TOO_LARGE/);
});

test('profile.js usa chrome.storage.local solo con la allowlist de identidad y sin sync', () => {
  const profilePath = path.join(SRC_DIR, 'profile.js');
  const profile = fs.readFileSync(profilePath, 'utf8');
  // Claves permitidas exactas: identidad opaca y bloqueo por desvinculación.
  assert.match(profile, /PROFILE_IDENTITY_KEY = 'profile:v1'/);
  assert.match(profile, /PROFILE_LOCKED_KEY = 'profile:locked:v1'/);
  // Ninguna clave de sesión/token/credencial llega al almacén persistente.
  assert.doesNotMatch(profile, /bearerToken|session:pairing|accessToken|refreshToken|cookie|password/i);
  // Sin sincronización entre dispositivos ni fingerprinting.
  assert.doesNotMatch(profile, /storage\.sync|navigator\.userAgent|hardwareConcurrency|deviceMemory/);
  // Las claves privadas nunca se exportan: solo generateKey no extractable y sign.
  assert.match(profile, /generateKey\('Ed25519', false, \['sign', 'verify'\]\)/);
  assert.doesNotMatch(profile, /exportKey\('raw',\s*(?:state\.)?privateKey\)|exportKey\([^)]*privateKey/);
  // Toda la extensión respeta la misma prohibición de sync.
  for (const file of fs.readdirSync(SRC_DIR).filter((f) => f.endsWith('.js'))) {
    assert.doesNotMatch(fs.readFileSync(path.join(SRC_DIR, file), 'utf8'), /storage\.sync/, `${file} no debe usar storage.sync`);
  }
});
