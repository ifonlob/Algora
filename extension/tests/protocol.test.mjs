import test from 'node:test';
import assert from 'node:assert/strict';

import {
  ALLOWED_BRIDGE_ORIGINS,
  MAX_CODE_UTF8_BYTES,
  isAllowedBridgeOrigin,
  isCanonicalRemoteId,
  isValidLanguage,
  isValidSha256Hex,
  isValidSourceCode,
  parseJudgeSendUrl,
  parseJudgeSubmissionUrl,
  parseVisibleVerdictLabel,
  sha256Hex,
  validateAlgoraMessage,
  validateContentMessage,
  validatePopupMessage,
  validateSender,
  validateSwToContentMessage,
} from '../src/protocol.js';

const EXT_ID = 'abcdefghijklmnopabcdefghijklmnop';
const POPUP_URL = `chrome-extension://${EXT_ID}/popup.html`;

test('ALLOWED_BRIDGE_ORIGINS admite solo 127.0.0.1:8741 y 127.0.0.1:18741', () => {
  assert.deepEqual(ALLOWED_BRIDGE_ORIGINS, [
    'http://127.0.0.1:8741',
    'http://127.0.0.1:18741',
  ]);
  assert.equal(isAllowedBridgeOrigin('http://127.0.0.1:8741'), true);
  assert.equal(isAllowedBridgeOrigin('http://127.0.0.1:18741'), true);
  assert.equal(isAllowedBridgeOrigin('http://localhost:8741'), false);
  assert.equal(isAllowedBridgeOrigin('https://127.0.0.1:8741'), false);
  assert.equal(isAllowedBridgeOrigin('http://127.0.0.1:8742'), false);
  assert.equal(isAllowedBridgeOrigin('http://127.0.0.1:8741/'), false);
});

test('isCanonicalRemoteId acepta solo cadenas decimales canónicas 1..16 dígitos y rechaza >2^53 numérico', () => {
  assert.equal(isCanonicalRemoteId('1'), true);
  assert.equal(isCanonicalRemoteId('100'), true);
  assert.equal(isCanonicalRemoteId('9007199254740993'), true);
  assert.equal(isCanonicalRemoteId('9999999999999999'), true);

  assert.equal(isCanonicalRemoteId(100), false);
  assert.equal(isCanonicalRemoteId(9007199254740993), false);
  assert.equal(isCanonicalRemoteId('0'), false);
  assert.equal(isCanonicalRemoteId('01'), false);
  assert.equal(isCanonicalRemoteId('-1'), false);
  assert.equal(isCanonicalRemoteId('+1'), false);
  assert.equal(isCanonicalRemoteId('12a'), false);
  assert.equal(isCanonicalRemoteId('99999999999999999'), false);
  assert.equal(isCanonicalRemoteId(' 123'), false);
  assert.equal(isCanonicalRemoteId('123 '), false);
  assert.equal(isCanonicalRemoteId(''), false);
});

test('parseJudgeSendUrl acepta URLs canónicas de producción y rechaza spoofing, puertos y parámetros extra', () => {
  const ok = parseJudgeSendUrl('https://aceptaelreto.com/problem/send.php?id=116');
  assert.equal(ok.ok, true);
  assert.equal(ok.remoteId, '116');

  // Puerto por defecto 443 normalizado por URL
  const okDefaultPort = parseJudgeSendUrl('https://aceptaelreto.com:443/problem/send.php?id=116');
  assert.equal(okDefaultPort.ok, true);
  assert.equal(okDefaultPort.remoteId, '116');

  const rejected = [
    'http://aceptaelreto.com/problem/send.php?id=116',
    'https://aceptaelreto.com.evil.com/problem/send.php?id=116',
    'https://www.aceptaelreto.com/problem/send.php?id=116',
    'https://user:pass@aceptaelreto.com/problem/send.php?id=116',
    'https://aceptaelreto.com:8443/problem/send.php?id=116',
    'https://aceptaelreto.com/problem/submission.php?id=116',
    'https://aceptaelreto.com/problem/send.php?id=116&extra=1',
    'https://aceptaelreto.com/problem/send.php?id=116&id=117',
    'https://aceptaelreto.com/problem/send.php?id=0116',
    'https://aceptaelreto.com/problem/send.php?id=116#fragment',
    'https://aceptaelreto.com/problem/send.php?%69d=116',
    'https://aceptaelreto.com/problem/send.php',
    'javascript:alert(1)',
  ];
  for (const url of rejected) {
    assert.equal(parseJudgeSendUrl(url).ok, false, `Debió rechazar ${url}`);
  }
});

test('parseJudgeSubmissionUrl valida ruta exacta, ID > 2^53 y modo loopback explícito', () => {
  const prod = parseJudgeSubmissionUrl(
    'https://aceptaelreto.com/problem/submission.php?id=9007199254740993',
  );
  assert.equal(prod.ok, true);
  assert.equal(prod.remoteId, '9007199254740993');

  assert.equal(
    parseJudgeSubmissionUrl('http://127.0.0.1:41234/problem/submission.php?id=42').ok,
    false,
    'No debe aceptar loopback sin allowedOrigin explícito',
  );

  const lab = parseJudgeSubmissionUrl(
    'http://127.0.0.1:41234/problem/submission.php?id=9007199254740993',
    'http://127.0.0.1:41234',
  );
  assert.equal(lab.ok, true);
  assert.equal(lab.remoteId, '9007199254740993');

  assert.equal(
    parseJudgeSubmissionUrl(
      'http://127.0.0.1:41235/problem/submission.php?id=42',
      'http://127.0.0.1:41234',
    ).ok,
    false,
  );
  assert.equal(
    parseJudgeSubmissionUrl(
      'http://localhost:41234/problem/submission.php?id=42',
      'http://localhost:41234',
    ).ok,
    false,
  );
});

test('validación de lenguaje, tamaño UTF-8 y SHA-256 hex', async () => {
  assert.equal(isValidLanguage('JAVA'), true);
  assert.equal(isValidLanguage('C'), true);
  assert.equal(isValidLanguage('CPP'), true);
  assert.equal(isValidLanguage('PYTHON'), false);
  assert.equal(isValidLanguage('java'), false);

  assert.equal(isValidSourceCode('int main() { return 0; }'), true);
  assert.equal(isValidSourceCode(''), false);

  // Exactamente 65536 bytes UTF-8 pasa; 65537 falla (probando caracteres multibyte)
  const exact = 'a'.repeat(MAX_CODE_UTF8_BYTES);
  assert.equal(isValidSourceCode(exact), true);
  assert.equal(isValidSourceCode(`${exact}a`), false);
  const multibyteOverflow = 'é'.repeat(MAX_CODE_UTF8_BYTES / 2 + 1);
  assert.equal(isValidSourceCode(multibyteOverflow), false);

  const digest = await sha256Hex('hola');
  assert.equal(isValidSha256Hex(digest), true);
  assert.equal(isValidSha256Hex(digest.toUpperCase()), false);
  assert.equal(isValidSha256Hex('deadbeef'), false);
});

test('esquemas cerrados rechazan claves extra y términos PROBADO/JUEZ_OFICIAL', async () => {
  assert.equal(validatePopupMessage({ type: 'STATUS' }).ok, true);
  assert.equal(validatePopupMessage({ type: 'STATUS', tabId: 3 }).ok, true);
  assert.equal(validatePopupMessage({ type: 'STATUS', extra: true }).ok, false);
  assert.equal(validatePopupMessage({ type: 'PAIR', pairingCode: 'AB12-CD34' }).ok, true);
  assert.equal(validatePopupMessage({ type: 'PAIR', pairingCode: '   ' }).ok, false);
  assert.equal(
    validatePopupMessage({
      type: 'DELIVER_INTENT',
      intentId: 'intent-1',
      tabId: 1,
      acknowledgeDisclosure: true,
    }).ok,
    true,
  );
  assert.equal(
    validatePopupMessage({
      type: 'DELIVER_INTENT',
      intentId: 'intent-1',
      tabId: 1,
      acknowledgeDisclosure: false,
    }).ok,
    false,
  );

  assert.equal(
    validateContentMessage({
      type: 'SEND_PAGE_READY',
      problemId: '116',
      pageState: 'FORM_READY',
      navigationEpoch: 1,
      detectedLanguage: 'JAVA',
    }).ok,
    true,
  );
  assert.equal(
    validateContentMessage({
      type: 'SEND_CHANGE_REPORT',
      problemId: '116',
      navigationEpoch: 1,
      report: 'PROBADO',
    }).ok,
    false,
  );
  assert.equal(
    validateContentMessage({
      type: 'SUBMISSION_CANDIDATE',
      remoteId: '9007199254740993',
      navigationEpoch: 1,
    }).ok,
    true,
  );
  assert.equal(
    validateContentMessage({
      type: 'SUBMISSION_CANDIDATE',
      remoteId: '9007199254740993',
      navigationEpoch: 1,
      verdict: 'AC',
    }).ok,
    false,
  );
  assert.equal(
    validateContentMessage({
      type: 'SUBMISSION_CANDIDATE',
      remoteId: '9007199254740993',
      navigationEpoch: 1,
      evidence: 'JUEZ_OFICIAL',
    }).ok,
    false,
  );

  const code = 'public class Solution {}';
  const digest = await sha256Hex(code);
  assert.equal(
    validateSwToContentMessage({
      type: 'FILL_INTENT',
      intentId: 'intent-1',
      problemId: '116',
      language: 'JAVA',
      sourceCode: code,
      sha256: digest,
      pairEpoch: 1,
      navigationEpoch: 1,
    }).ok,
    true,
  );
  assert.equal(
    validateSwToContentMessage({
      type: 'FILL_INTENT',
      intentId: 'intent-1',
      problemId: '116',
      language: 'JAVA',
      sourceCode: code,
      sha256: digest,
      pairEpoch: 1,
      navigationEpoch: 1,
      autoSubmit: true,
    }).ok,
    false,
  );
});

test('validateSender diferencia estrictamente popup, content script, iframe, extensión ajena y URL no autorizada', () => {
  // Popup válido
  assert.equal(
    validateSender({
      sender: { id: EXT_ID, url: POPUP_URL },
      messageType: 'PAIR',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    true,
  );

  // Content script intentando acción privilegiada
  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'https://aceptaelreto.com/problem/send.php?id=116',
        tab: { id: 2 },
        frameId: 0,
        documentId: 'DOC-1',
      },
      messageType: 'PAIR',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    false,
  );

  // ID de extensión ajena
  assert.equal(
    validateSender({
      sender: { id: 'zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz', url: POPUP_URL },
      messageType: 'STATUS',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    false,
  );

  // URL no autorizada en contexto sin tab
  assert.equal(
    validateSender({
      sender: { id: EXT_ID, url: `chrome-extension://${EXT_ID}/other.html` },
      messageType: 'DELIVER_INTENT',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    false,
  );

  // Content script válido en frameId 0
  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'https://aceptaelreto.com/problem/send.php?id=116',
        tab: { id: 5 },
        frameId: 0,
        documentId: 'DOC-5',
      },
      messageType: 'SEND_PAGE_READY',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    true,
  );

  // Iframe (frameId !== 0) rechazado
  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'https://aceptaelreto.com/problem/send.php?id=116',
        tab: { id: 5 },
        frameId: 1,
        documentId: 'DOC-5',
      },
      messageType: 'SEND_PAGE_READY',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    false,
  );

  // Falta documentId rechazado
  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'https://aceptaelreto.com/problem/submission.php?id=999',
        tab: { id: 5 },
        frameId: 0,
      },
      messageType: 'SUBMISSION_CANDIDATE',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    false,
  );
});

test('S8: el candidato solo admite una referencia opaca junto a su entrada', () => {
  const candidate = { type: 'SUBMISSION_CANDIDATE', remoteId: '123', navigationEpoch: 1 };
  const entryId = '742d8001-dc5c-47bf-b79d-04658834c48d';
  const receipt = '12346012-bc5c-47bf-b79d-04658834c48d';
  assert.equal(validateContentMessage({ ...candidate, entryId, receipt }).ok, true);
  for (const extra of [{ entryId }, { receipt }, { entryId, receipt: 'UNCHANGED' },
    { entryId, receipt, report: 'CHANGED' }, { entryId, receipt: [receipt] }]) {
    assert.equal(validateContentMessage({ ...candidate, ...extra }).ok, false);
  }
});

test('G2-A+: parseVisibleVerdictLabel y SUBMISSION_VERDICT aplican vocabulario cerrado estricto', () => {
  for (const raw of ['IQ', 'In Queue', 'En cola', 'Pendiente', 'Juzgando', 'Compiling', 'Running']) {
    assert.equal(parseVisibleVerdictLabel(raw), 'IQ', `Debió mapear ${raw} -> IQ`);
  }
  assert.equal(parseVisibleVerdictLabel('AC'), 'AC');
  assert.equal(parseVisibleVerdictLabel('Accepted'), 'AC');
  assert.equal(parseVisibleVerdictLabel('AC (Aceptado)'), 'AC');
  assert.equal(parseVisibleVerdictLabel('WA (Respuesta incorrecta)'), 'WA');
  assert.equal(parseVisibleVerdictLabel('Accepted (AC)'), 'AC');
  assert.equal(parseVisibleVerdictLabel('Wrong Answer (WA)'), 'WA');
  assert.equal(parseVisibleVerdictLabel('In Queue (IQ)'), 'IQ');
  assert.equal(parseVisibleVerdictLabel('En cola (IQ)'), 'IQ');
  assert.equal(parseVisibleVerdictLabel('Time Limit (TL)'), 'TL');
  assert.equal(parseVisibleVerdictLabel('Time Limit Exceeded (TLE)'), 'TL');
  assert.equal(parseVisibleVerdictLabel('Run-Time Error (RTE)'), 'RTE');
  assert.equal(parseVisibleVerdictLabel('Compilation Error (CE)'), 'CE');
  assert.equal(parseVisibleVerdictLabel('Presentation Error (PE)'), 'PE');
  assert.equal(parseVisibleVerdictLabel('Memory Limit (ML)'), 'ML');
  assert.equal(parseVisibleVerdictLabel('Output Limit (OL)'), 'OL');
  assert.equal(parseVisibleVerdictLabel('Restricted Function (RF)'), 'RF');
  assert.equal(parseVisibleVerdictLabel('Internal Error (IR)'), 'IR');
  assert.equal(parseVisibleVerdictLabel('Error de compilación'), 'CE');
  assert.equal(parseVisibleVerdictLabel('TLE'), 'TL');
  assert.equal(parseVisibleVerdictLabel('Límite de memoria excedido'), 'ML');
  assert.equal(parseVisibleVerdictLabel('OLE'), 'OL');
  assert.equal(parseVisibleVerdictLabel('Función restringida'), 'RF');
  assert.equal(parseVisibleVerdictLabel('IE'), 'IR');
  assert.equal(parseVisibleVerdictLabel('AC (Wrong Answer)'), null);
  assert.equal(parseVisibleVerdictLabel('Wrong Answer (AC)'), null);
  assert.equal(parseVisibleVerdictLabel('Accepted (WA)'), null);
  assert.equal(parseVisibleVerdictLabel('Aceptado por el equipo (AC)'), null);
  assert.equal(parseVisibleVerdictLabel('AC\nWA'), null);
  assert.equal(parseVisibleVerdictLabel('Aceptado por el equipo'), null);
  assert.equal(parseVisibleVerdictLabel('A'.repeat(81)), null);
  assert.equal(parseVisibleVerdictLabel(''), null);

  const valid = {
    type: 'SUBMISSION_VERDICT',
    intentId: '11111111-1111-4111-8111-111111111111',
    remoteId: '9007199254740993',
    navigationEpoch: 1,
    verdictRaw: 'AC',
  };
  assert.equal(validateContentMessage(valid).ok, true);
  assert.equal(validateContentMessage({ ...valid, extra: 1 }).ok, false);
  assert.equal(validateContentMessage({ ...valid, verdictRaw: 'UNKNOWN' }).ok, false);
  assert.equal(validateContentMessage({ ...valid, remoteId: '0123' }).ok, false);
  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'https://aceptaelreto.com/problem/submission.php?id=9007199254740993',
        tab: { id: 7 },
        frameId: 0,
        documentId: 'DOC-7',
      },
      messageType: 'SUBMISSION_VERDICT',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    true,
  );
  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'https://aceptaelreto.com/problem/send.php?id=116',
        tab: { id: 7 },
        frameId: 0,
        documentId: 'DOC-7',
      },
      messageType: 'SUBMISSION_VERDICT',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    false,
  );
});

test('G2-A++: ALGORA_WAKE (señal pura loopback) y EXECUTE_AUTO_SUBMIT validan contrato cerrado', async () => {
  assert.equal(validateAlgoraMessage({ type: 'ALGORA_WAKE' }).ok, true);
  assert.equal(validateAlgoraMessage({ type: 'ALGORA_AUTO_PAIR' }).ok, true);
  assert.equal(validateAlgoraMessage({ type: 'ALGORA_WAKE', intentId: 'x' }).ok, false);
  assert.equal(validateAlgoraMessage({ type: 'ALGORA_AUTO_PAIR', token: 'x' }).ok, false);
  assert.equal(validateAlgoraMessage({ type: 'OTHER' }).ok, false);

  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'http://127.0.0.1:5173/problems/116',
        tab: { id: 9 },
        frameId: 0,
        documentId: 'DOC-ALGORA',
      },
      messageType: 'ALGORA_WAKE',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
      allowedAlgoraOrigins: ['http://127.0.0.1:5173', 'http://127.0.0.1:8741'],
    }).ok,
    true,
  );

  // Rechaza orígenes externos, localhost, iframes y falta de lista permitida
  for (const badSender of [
    { id: EXT_ID, url: 'https://aceptaelreto.com/problem/send.php?id=116', tab: { id: 9 }, frameId: 0, documentId: 'D' },
    { id: EXT_ID, url: 'http://localhost:5173/', tab: { id: 9 }, frameId: 0, documentId: 'D' },
    { id: EXT_ID, url: 'http://127.0.0.1:9999/', tab: { id: 9 }, frameId: 0, documentId: 'D' },
    { id: EXT_ID, url: 'http://127.0.0.1:5173/', tab: { id: 9 }, frameId: 1, documentId: 'D' },
    { id: EXT_ID, url: 'http://127.0.0.1:5173/', tab: { id: 9 }, frameId: 0 },
  ]) {
    assert.equal(
      validateSender({
        sender: badSender,
        messageType: 'ALGORA_WAKE',
        extensionId: EXT_ID,
        popupUrl: POPUP_URL,
        allowedAlgoraOrigins: ['http://127.0.0.1:5173', 'http://127.0.0.1:8741'],
      }).ok,
      false,
    );
  }

  const digest = await sha256Hex('class Main {}');
  const validExec = {
    type: 'EXECUTE_AUTO_SUBMIT',
    intentId: 'intent-1',
    problemId: '116',
    language: 'JAVA',
    sha256: digest,
    pairEpoch: 1,
    navigationEpoch: 1,
    deadlineMs: Date.now() + 5000,
  };
  assert.equal(validateSwToContentMessage(validExec).ok, true);
  assert.equal(validateSwToContentMessage({ ...validExec, extra: 1 }).ok, false);
  assert.equal(validateSwToContentMessage({ ...validExec, sha256: 'bad' }).ok, false);
  assert.equal(validateSwToContentMessage({ ...validExec, language: 'PYTHON' }).ok, false);
  assert.equal(validateSwToContentMessage({ ...validExec, deadlineMs: undefined }).ok, false);
});

test('H-12: VERDICT_OBSERVE_STOPPED aplica esquema cerrado y solo acepta submission.php', () => {
  const valid = {
    type: 'VERDICT_OBSERVE_STOPPED',
    intentId: 'intent-1',
    remoteId: '1157081',
    navigationEpoch: 1,
    reason: 'TIMEOUT',
  };
  assert.equal(validateContentMessage(valid).ok, true);
  assert.equal(validateContentMessage({ ...valid, reason: 'MISMATCH' }).ok, true);
  assert.equal(validateContentMessage({ ...valid, reason: 'OTHER' }).ok, false);
  assert.equal(validateContentMessage({ ...valid, extra: true }).ok, false);
  assert.equal(validateContentMessage({ ...valid, intentId: '' }).ok, false);
  assert.equal(validateContentMessage({ ...valid, intentId: 'PROBADO-1' }).ok, false);
  assert.equal(validateContentMessage({ ...valid, remoteId: '0123' }).ok, false);
  assert.equal(validateContentMessage({ ...valid, navigationEpoch: -1 }).ok, false);
  assert.equal(
    validateSender({
      sender: {
        id: EXT_ID,
        url: 'https://aceptaelreto.com/problem/submission.php?id=1157081',
        tab: { id: 5 },
        frameId: 0,
        documentId: 'doc-1',
      },
      messageType: 'VERDICT_OBSERVE_STOPPED',
      extensionId: EXT_ID,
      popupUrl: POPUP_URL,
    }).ok,
    true,
  );
  for (const bad of [
    { id: EXT_ID, url: 'https://aceptaelreto.com/problem/send.php?id=116', tab: { id: 5 }, frameId: 0, documentId: 'doc-1' },
    { id: EXT_ID, url: 'https://aceptaelreto.com/problem/submission.php?id=1157081&extra=1', tab: { id: 5 }, frameId: 0, documentId: 'doc-1' },
    { id: EXT_ID, url: 'https://aceptaelreto.com/problem/submission.php?id=1157081', tab: { id: 5 }, frameId: 1, documentId: 'doc-1' },
    { id: EXT_ID, url: 'https://aceptaelreto.com/problem/submission.php?id=1157081', tab: { id: 5 }, frameId: 0 },
    { id: 'z'.repeat(32), url: 'https://aceptaelreto.com/problem/submission.php?id=1157081', tab: { id: 5 }, frameId: 0, documentId: 'doc-1' },
  ]) {
    assert.equal(
      validateSender({
        sender: bad,
        messageType: 'VERDICT_OBSERVE_STOPPED',
        extensionId: EXT_ID,
        popupUrl: POPUP_URL,
      }).ok,
      false,
    );
  }
});
