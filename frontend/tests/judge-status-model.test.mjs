import assert from 'node:assert/strict';
import test from 'node:test';
import {
  deriveJudgeIntegrationStatus,
  tierLabel,
} from '../src/judgeStatusModel.ts';

const BRAVE = { id: 'brave', label: 'Brave', tier: 'CERTIFIED', available: true };

test('cubre los 12 estados honestos de integración del juez', () => {
  const s1 = deriveJudgeIntegrationStatus({ serviceError: true, bridgeEnabled: true, paired: false });
  assert.equal(s1.state, 'SERVICE_ERROR');
  assert.equal(s1.judgeAuthState, 'AUTH_UNKNOWN');

  const s2 = deriveJudgeIntegrationStatus({ bridgeEnabled: false, paired: false });
  assert.equal(s2.state, 'DISABLED_G1');

  const s3 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, browsers: [{ ...BRAVE, available: false }],
  });
  assert.equal(s3.state, 'NO_BROWSER');

  const s4 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, browsers: [BRAVE], selectedBrowserId: 'firefox', selectedMissing: true,
  });
  assert.equal(s4.state, 'BROWSER_MISSING');

  const s5 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, browsers: [BRAVE], selectedBrowserId: null,
  });
  assert.equal(s5.state, 'BROWSER_NOT_SELECTED');

  const s6 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, manuallyRevoked: true, browsers: [BRAVE], selectedBrowserId: 'brave',
  });
  assert.equal(s6.state, 'MANUALLY_REVOKED');

  const s7 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, pendingPairing: true, browsers: [BRAVE], selectedBrowserId: 'brave',
  });
  assert.equal(s7.state, 'PAIRING_PENDING');

  const s8 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, pairingExpired: true, browsers: [BRAVE], selectedBrowserId: 'brave',
  });
  assert.equal(s8.state, 'SESSION_EXPIRED');

  const s8b = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, sessionExpired: true, browsers: [BRAVE], selectedBrowserId: 'brave',
  });
  assert.equal(s8b.state, 'SESSION_EXPIRED');

  const s9 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: false, browsers: [BRAVE], selectedBrowserId: 'brave',
  });
  assert.equal(s9.state, 'NOT_PAIRED');

  const s10 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: true, verdictObserve: false, autoSubmit: false, backgroundTab: false,
  });
  assert.equal(s10.state, 'PAIRED_G2A');
  assert.equal(s10.judgeAuthState, 'AUTH_UNKNOWN');

  const s11 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: true, verdictObserve: true, autoSubmit: false, backgroundTab: false,
  });
  assert.equal(s11.state, 'PAIRED_G2A_PLUS');

  const s12 = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: true, verdictObserve: true, autoSubmit: true, backgroundTab: true, loginRequired: true,
  });
  assert.equal(s12.state, 'PAIRED_G2A_PLUS_PLUS');
  assert.equal(s12.judgeAuthState, 'LOGIN_REQUIRED');
});

test('no afirma autenticación en el juez salvo LOGIN_REQUIRED y etiqueta niveles con honestidad', () => {
  const paired = deriveJudgeIntegrationStatus({
    bridgeEnabled: true, paired: true, verdictObserve: true, autoSubmit: true, backgroundTab: true,
  });
  assert.equal(paired.judgeAuthState, 'AUTH_UNKNOWN');
  assert.match(paired.judgeAuthLabel, /no comprobada/i);

  assert.equal(tierLabel('CERTIFIED'), 'Certificado');
  assert.equal(tierLabel('COMPATIBLE'), 'Compatible (no certificado)');
  assert.equal(tierLabel('EXPERIMENTAL'), 'Experimental');
  assert.equal(tierLabel('OTHER'), 'No admitido');
});
