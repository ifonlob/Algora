import { readFile } from 'node:fs/promises';
import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';

const generation = 'gen-bridge-ui-1';
const problemId = 595;
const EXT_ID = 'abcdefghijklmnopabcdefghijklmnop';
const shaA = 'abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789';

interface IntentStub {
  id: string;
  generation: string;
  judge: string;
  problemId: number;
  revisionId: string;
  language: 'JAVA' | 'C' | 'CPP';
  codeSha256: string;
  codeBytes: number;
  sessionId: string | null;
  clientOperationId: string;
  channel: 'D_PLUS' | 'BRIDGE';
  expectedAccount: string | null;
  state: string;
  version: number;
  preparedAt: string;
  expiresAt: string;
  claimedAt: string | null;
  observedRemoteId: string | null;
  observedChange: string;
  observedPhase: string | null;
  pollCount: number;
  nextPollAt: string | null;
  pollStartedAt: string | null;
  pollExpiresAt: string | null;
  remoteEvidence: string;
  remoteVerdictRaw: string | null;
  remoteVerdict: string | null;
  remoteExecutionMs: number | null;
  remoteMemoryKib: number | null;
  remoteRanking: number | null;
  remoteSubmittedAt: string | null;
  remoteErrorCode: string | null;
  remoteErrorMessage: string | null;
  confirmOperationId: string | null;
  confirmBaseVersion: number | null;
  officialResultId: string | null;
  closedSessionId: string | null;
  closeReason: string | null;
  updatedAt: string;
  sendUrl: string;
}

interface BridgeMockState {
  intents: Map<string, IntentStub>;
  revisions: Map<string, { id: string; code: string; name: string; kind: string; restoredFrom: string | null; createdAt: string; language: 'JAVA' | 'C' | 'CPP' }>;
  officials: Array<{ id: string; revisionId: string; verdict: string; date: string; reference: string; provenance: 'DECLARADO' }>;
  officialLinks: Array<Record<string, unknown>>;
  preparePayloads: Array<Record<string, unknown>>;
  confirmPayloads: Array<{ intentId: string; body: Record<string, unknown> }>;
  sendUrlOverride?: string;
  nextSeq: number;
}

function createState(): BridgeMockState {
  return {
    intents: new Map(),
    revisions: new Map(),
    officials: [],
    officialLinks: [],
    preparePayloads: [],
    confirmPayloads: [],
    nextSeq: 0,
  };
}

function makeIntent(id: string, revisionId: string, body: Record<string, unknown>, seq: number, sendUrlOverride?: string): IntentStub {
  const now = new Date().toISOString();
  const code = typeof body.code === 'string' ? body.code : '';
  return {
    id,
    generation,
    judge: 'ACEPTA_EL_RETO',
    problemId,
    revisionId,
    language: (body.language as 'JAVA' | 'C' | 'CPP') ?? 'JAVA',
    codeSha256: `${String(seq).padStart(8, '0')}${shaA.slice(8)}`,
    codeBytes: new TextEncoder().encode(code).length,
    sessionId: (body.sessionId as string | null) ?? null,
    clientOperationId: String(body.clientOperationId),
    channel: (body.channel as 'D_PLUS' | 'BRIDGE') ?? 'BRIDGE',
    expectedAccount: '4242',
    state: 'PREPARED',
    version: 1,
    preparedAt: now,
    expiresAt: new Date(Date.now() + 600_000).toISOString(),
    claimedAt: null,
    observedRemoteId: null,
    observedChange: 'UNKNOWN',
    observedPhase: body.autoSubmit === true ? 'AUTO_SUBMIT_PREPARED' : null,
    pollCount: 0,
    nextPollAt: null,
    pollStartedAt: null,
    pollExpiresAt: null,
    remoteEvidence: 'NONE',
    remoteVerdictRaw: null,
    remoteVerdict: null,
    remoteExecutionMs: null,
    remoteMemoryKib: null,
    remoteRanking: null,
    remoteSubmittedAt: null,
    remoteErrorCode: null,
    remoteErrorMessage: null,
    confirmOperationId: null,
    confirmBaseVersion: null,
    officialResultId: null,
    closedSessionId: null,
    closeReason: null,
    updatedAt: now,
    sendUrl: sendUrlOverride ?? `https://aceptaelreto.com/problem/send.php?id=${problemId}`,
  };
}

async function installBridgeMocks(
  page: Page,
  state: BridgeMockState,
  opts: { autoSubmit?: boolean; backgroundTab?: boolean; lookup?: boolean } = {},
) {
  const autoSubmit = opts.autoSubmit ?? false;
  const backgroundTab = opts.backgroundTab ?? false;
  const lookup = opts.lookup ?? true;
  const fulfill = (route: Route, body: unknown, status = 200) => route.fulfill({
    status, contentType: 'application/json', body: JSON.stringify(body),
  });
  await page.route('**/api/v1/**', async route => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname.replace('/api/v1', '');
    const method = request.method();

    if (path === '/workspace') {
      return fulfill(route, {
        generation, preferencesVersion: 'pref-v1',
        preferences: { goal: '', minutes: 30, concepts: [], intervals: [1, 3, 7], allowAi: false, dismissed: [], recommender: 'hibrido-v2' },
        skills: [],
      });
    }
    if (path === '/services') {
      return fulfill(route, {
        runner: { available: false, profiles: {}, message: null },
        ai: { configured: false, provider: '', model: '', destination: null, local: true, version: 'v0', temporary: false, serverDestination: null },
        judge: {
          manual: true, lookup, assist: true, receipt: false, verdictObserve: true,
          autoSubmit, backgroundTab,
          reviewRatingSupported: true, reason: null,
          pollScope: { stopped: false, httpStatus: null, blockedUntil: null, reason: null },
        },
      });
    }
    if (path === '/judge/bridge/pair' && method === 'GET') {
      return fulfill(route, {
        enabled: true, paired: true, verdictObserve: true, autoSubmit, backgroundTab, extensionId: EXT_ID,
        expiresAt: '2026-12-25T12:00:00Z', idleExpiresAt: '2026-12-25T10:10:00Z',
        instanceId: '11111111-1111-1111-1111-111111111111',
        allowedExtensionIds: [EXT_ID],
      });
    }
    if (path === '/imports/latest') return fulfill(route, null);
    if (path === '/dashboard' || path === '/learning/experiment/dashboard/main') {
      return fulfill(route, {
        resume: null, reviews: [], suggestions: [], skills: [], observations: [], active: null,
        week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
        recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: null,
      });
    }
    if (path === '/sessions' && method === 'GET') return fulfill(route, []);
    if (path === `/problems/${problemId}` && method === 'GET') {
      const draft = (language: string, code: string) => ({ version: `v-${language}`, code, updatedAt: null, language });
      return fulfill(route, {
        problem: {
          id: problemId, title: '¿En qué volumen?', volume: 5, url: `https://aceptaelreto.com/problem/statement.php?id=${problemId}`,
          state: 'IMPORTED', starter: false, hasSample: true, concepts: ['División'], classification: null,
          classificationSource: null, provisional: false, needsReview: false, scheme: 'COUNT',
          favorite: false, work: 'ACTIVE', reviewDue: false, stats: null,
        },
        source: null, reading: null, topicSource: null, sourceVersion: 'v-stub', checkedAt: null,
        drafts: {
          JAVA: draft('JAVA', 'public class solution { /* bridge ui */ }'),
          C: draft('C', '#include <stdio.h>\nint main(void) { return 0; }'),
          CPP: draft('CPP', '#include <iostream>\nint main() { return 0; }'),
        },
        study: {
          version: 'v1', work: 'ACTIVE', favorite: false, notes: '', personalLevel: null, reviewAt: null,
          inputScheme: null, classification: null, privateStatement: '',
        },
        tests: [{
          id: 'test-1', origin: 'PUBLIC', name: 'Muestra', stdin: '1\n306\n', expected: '3\n', sourceVersion: 'v-stub',
          validation: null, validatedFor: null, createdAt: '2026-12-23T10:00:00Z',
        }],
      });
    }
    if (path === `/problems/${problemId}/draft` && method === 'PUT') {
      const body = request.postDataJSON() as { code: string; language: string };
      return fulfill(route, { version: `v-${Date.now()}`, code: body.code, updatedAt: new Date().toISOString(), language: body.language });
    }
    if (path === `/problems/${problemId}/runs` && method === 'GET') return fulfill(route, []);
    if (path === `/problems/${problemId}/official` && method === 'GET') return fulfill(route, state.officials);
    if (path === `/problems/${problemId}/official-links` && method === 'GET') return fulfill(route, state.officialLinks);
    if (path === `/problems/${problemId}/revisions` && method === 'GET') return fulfill(route, [...state.revisions.values()]);
    const revMatch = new RegExp(`^/problems/${problemId}/revisions/([^/]+)$`).exec(path);
    if (revMatch && method === 'GET') {
      const rev = state.revisions.get(revMatch[1]!);
      return rev ? fulfill(route, rev) : fulfill(route, { detail: 'No encontrada.' }, 404);
    }
    if (path === `/problems/${problemId}/judge-submissions` && method === 'GET') {
      if (new URL(request.url()).searchParams.get('blockingAutoSubmit') === 'true') {
        return fulfill(route, [...state.intents.values()]
          .filter(intent => intent.state === 'RECONCILE' && intent.observedPhase === 'AUTO_SUBMIT_UNCERTAIN'));
      }
      return fulfill(route, [...state.intents.values()]);
    }
    if (path === `/problems/${problemId}/judge-submissions` && method === 'POST') {
      const body = request.postDataJSON() as Record<string, unknown>;
      state.preparePayloads.push(body);
      if (body.autoSubmit === true && [...state.intents.values()]
        .some(intent => intent.state === 'RECONCILE' && intent.observedPhase === 'AUTO_SUBMIT_UNCERTAIN')) {
        return fulfill(route, { code: 'envio_auto_en_curso', detail: 'Concilia el intento existente.' }, 409);
      }
      state.nextSeq += 1;
      const seq = state.nextSeq;
      const intentId = `30000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
      const revId = `40000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
      state.revisions.set(revId, {
        id: revId,
        code: String(body.code ?? ''),
        name: 'Envío al juez',
        kind: 'MANUAL',
        restoredFrom: null,
        createdAt: new Date().toISOString(),
        language: (body.language as 'JAVA' | 'C' | 'CPP') ?? 'JAVA',
      });
      const intent = makeIntent(intentId, revId, body, seq, state.sendUrlOverride);
      state.intents.set(intentId, intent);
      return fulfill(route, intent, 201);
    }
    const intentMatch = /^\/judge-submissions\/([^/]+)$/.exec(path);
    if (intentMatch && method === 'GET') {
      const intent = state.intents.get(intentMatch[1]!);
      return intent ? fulfill(route, intent) : fulfill(route, { detail: 'No existe.' }, 404);
    }
    if (intentMatch && method === 'DELETE') {
      const intent = state.intents.get(intentMatch[1]!);
      if (!intent) return fulfill(route, { detail: 'No existe.' }, 404);
      intent.version += 1;
      intent.state = 'CANCELED';
      return fulfill(route, intent, 200);
    }
    if (path === '/judge/profile' && method === 'GET') {
      return fulfill(route, { configured: false, judge: 'ACEPTA_EL_RETO', accountId: null, epoch: 0, lookupEnabled: false, updatedAt: null });
    }
    const reconcileMatch = /^\/judge-submissions\/([^/]+)\/reconcile$/.exec(path);
    if (reconcileMatch && method === 'POST') {
      const intent = state.intents.get(reconcileMatch[1]!);
      if (!intent) return fulfill(route, { detail: 'No existe.' }, 404);
      const body = request.postDataJSON() as { version: number; remoteId?: string; noSubmission?: boolean };
      if (body.version !== intent.version) {
        return fulfill(route, { code: 'conflicto_version', detail: 'El intento cambió en otra pestaña. Actualizando.' }, 409);
      }
      intent.version += 1;
      if (body.noSubmission) {
        // Paridad con JudgeSubmissions.java: CANCELED, remoteErrorCode='no_submission_attested', remoteErrorMessage=null.
        intent.state = 'CANCELED';
        intent.remoteErrorCode = 'no_submission_attested';
        intent.remoteErrorMessage = null;
        return fulfill(route, intent, 200);
      }
      intent.observedRemoteId = body.remoteId ?? null;
      intent.state = 'POLLING';
      intent.remoteEvidence = 'OBSERVED_ID';
      return fulfill(route, intent, 200);
    }
    const confirmMatch = /^\/judge-submissions\/([^/]+)\/confirm$/.exec(path);
    if (confirmMatch && method === 'POST') {
      const intent = state.intents.get(confirmMatch[1]!);
      if (!intent) return fulfill(route, { detail: 'No existe.' }, 404);
      const body = request.postDataJSON() as {
        version: number; clientOperationId: string; attested: boolean; remoteId: string | null;
        verdict: string; date: string; reference: string;
      };
      if (body.version !== intent.version) {
        return fulfill(route, { code: 'conflicto_version', detail: 'El intento cambió en otra pestaña.' }, 409);
      }
      state.confirmPayloads.push({ intentId: intent.id, body });
      intent.version += 1;
      intent.state = 'DECLARED';
      intent.officialResultId = `50000000-0000-4000-8000-${String(state.officials.length + 1).padStart(12, '0')}`;
      const official = {
        id: intent.officialResultId,
        revisionId: intent.revisionId,
        verdict: body.verdict,
        date: body.date,
        reference: body.reference,
        provenance: 'DECLARADO' as const,
      };
      state.officials.push(official);
      return fulfill(route, {
        intent,
        official,
        judgeLink: body.remoteId ? { remoteId: body.remoteId, binding: 'DECLARADO' } : null,
        closedSessionId: null,
        closeReason: 'NO_SESSION',
      }, 201);
    }
    return fulfill(route, null);
  });
}

test('BRIDGE: preparar, transición POLLING -> WS_CONTRASTED (AC con métricas y OL sin métricas) y safeSendUrl estricto', async ({ page }) => {
  const state = createState();
  // URL maliciosa con parámetros extra: safeSendUrl debe ignorarla y volver al enlace canónico
  state.sendUrlOverride = `https://aceptaelreto.com/problem/send.php?id=${problemId}&evil=1`;
  await installBridgeMocks(page, state);
  await page.addInitScript(() => {
    window.open = () => null;
  });

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Preparar con extensión' }).click();
  await expect.poll(() => state.preparePayloads.length).toBe(1);
  expect(state.preparePayloads[0]?.channel).toBe('BRIDGE');

  // P3-3: enlace «Abrir juez» debe descartar &evil=1
  await expect(page.getByRole('link', { name: 'Abrir juez' })).toHaveAttribute(
    'href',
    `https://aceptaelreto.com/problem/send.php?id=${problemId}`,
  );

  const intent = [...state.intents.values()][0]!;
  // Simular CLAIMED -> POLLING -> WS_CONTRASTED (AC con métricas)
  intent.version = 2;
  intent.state = 'CLAIMED';
  intent.observedRemoteId = '7654321';
  intent.remoteEvidence = 'OBSERVED_ID';
  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  const dialog = page.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  await expect(dialog).toBeVisible();
  await expect(dialog.getByText('Declarado por mí · Canal Bridge')).toBeVisible();
  await expect(dialog.getByText(/Envío #7654321 observado/)).toBeVisible();
  await dialog.getByRole('button', { name: 'Cancelar', exact: true }).click();

  // Avanzar a POLLING y luego a WS_CONTRASTED con AC + métricas (el polling de 2,5 s lo recoge automáticamente)
  intent.version = 3;
  intent.state = 'POLLING';
  intent.remoteEvidence = 'OBSERVED_ID';
  await page.waitForTimeout(2800);

  intent.version = 4;
  intent.state = 'OBSERVED';
  intent.remoteEvidence = 'WS_CONTRASTED';
  intent.remoteVerdictRaw = 'AC';
  intent.remoteVerdict = 'AC';
  intent.remoteExecutionMs = 120;
  intent.remoteMemoryKib = 4096;
  intent.remoteRanking = 7;

  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  await expect(dialog.getByText(/Resultado consultado · código sin confirmar/)).toBeVisible();
  await expect(dialog.getByText('120 ms')).toBeVisible();
  await expect(dialog.getByText('4096 KiB')).toBeVisible();
  await expect(dialog.getByText('Puesto #7')).toBeVisible();
  await expect(dialog.getByRole('button', { name: 'Sí, registrar AC de hoy' })).toBeDisabled();
  await expect(dialog.getByRole('link', { name: 'Ver envío oficial' })).toHaveAttribute(
    'href',
    'https://aceptaelreto.com/problem/submission.php?id=7654321',
  );
  await dialog.getByRole('button', { name: 'Cancelar', exact: true }).click();

  // Caso OL: sin métricas y etiqueta OLE
  intent.version = 5;
  intent.remoteVerdictRaw = 'OL';
  intent.remoteVerdict = 'OTRO';
  intent.remoteExecutionMs = 999;
  intent.remoteMemoryKib = 8192;
  intent.remoteRanking = 3;
  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  await expect(dialog.getByText('OLE')).toBeVisible();
  await expect(dialog.getByText('999 ms')).toHaveCount(0);
  await expect(dialog.getByText('8192 KiB')).toHaveCount(0);
  await expect(dialog.getByText('Puesto #3')).toHaveCount(0);

  // Veredicto editable y attestation obligatoria
  await dialog.getByRole('combobox', { name: 'Veredicto' }).selectOption('WA');
  await expect(dialog.getByRole('button', { name: 'Confirmar WA' })).toBeDisabled();
  await dialog.getByRole('checkbox', { name: /Confirmo que revisé el veredicto/ }).check();
  await expect(dialog.getByRole('button', { name: 'Confirmar WA' })).toBeEnabled();
  await dialog.getByRole('button', { name: 'Confirmar WA' }).click();
  await expect(dialog).not.toBeVisible();
  expect(state.officials).toHaveLength(1);
  expect(state.officials[0]?.verdict).toBe('WA');
});

test('BRIDGE: advertencia error en CHANGED y estado EXPIRED bloquea confirmación', async ({ page }) => {
  const state = createState();
  await installBridgeMocks(page, state);
  await page.addInitScript(() => {
    window.open = () => null;
  });

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Preparar con extensión' }).click();
  await expect.poll(() => state.intents.size).toBe(1);
  const intent = [...state.intents.values()][0]!;
  intent.version = 2;
  intent.state = 'RECONCILE';
  intent.observedChange = 'CHANGED';
  intent.observedRemoteId = '7654322';

  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  const dialog = page.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  await expect(dialog.getByText(/Se detectó un cambio en el formulario antes del envío/)).toBeVisible();
  await expect(dialog.getByText('Pendiente de conciliar')).toBeVisible();
  await dialog.getByRole('button', { name: 'Cancelar', exact: true }).click();

  intent.version = 3;
  intent.state = 'EXPIRED';
  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  await expect(dialog.getByText('Expirado')).toBeVisible();
  await expect(dialog.getByRole('button', { name: 'Sí, registrar AC de hoy' })).toBeDisabled();
  await expect(dialog.getByRole('button', { name: 'Vincular ID de envío' })).toHaveCount(0);
});

test('BRIDGE: concurrencia de dos pestañas sobre el mismo intentId (409 sin duplicado oficial)', async ({ context }) => {
  const state = createState();
  const pageA = await context.newPage();
  const pageB = await context.newPage();
  await installBridgeMocks(pageA, state);
  await installBridgeMocks(pageB, state);
  await pageA.addInitScript(() => { window.open = () => null; });
  await pageB.addInitScript(() => { window.open = () => null; });

  await pageA.goto(`/#/reto/${problemId}`);
  await pageA.getByRole('button', { name: 'Preparar con extensión' }).click();
  await expect.poll(() => state.intents.size).toBe(1);
  const intent = [...state.intents.values()][0]!;

  // Compartir el puntero local del mismo intentId con pageB (simula pestaña duplicada en la misma sesión)
  const storageSnapshot = await pageA.evaluate(() => ({ ...localStorage }));
  await pageB.goto(`/#/reto/${problemId}`);
  await pageB.evaluate(data => {
    for (const [k, v] of Object.entries(data)) localStorage.setItem(k, v);
  }, storageSnapshot);
  await pageB.reload();

  // Ambas pestañas abren el diálogo con v1 antes de que ninguna confirme
  await pageA.getByRole('button', { name: 'Confirmar AC' }).click();
  await pageB.getByRole('button', { name: 'Confirmar AC' }).click();
  const dialogA = pageA.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  const dialogB = pageB.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  await expect(dialogA).toBeVisible();
  await expect(dialogB).toBeVisible();

  // pageA concilia v1 -> v2
  await dialogA.getByLabel(/ID de envío en Acepta el Reto/).fill('7654399');
  await dialogA.getByRole('button', { name: 'Vincular ID de envío' }).click();
  await expect(dialogA.getByText(/Envío #7654399 observado/)).toBeVisible();
  expect(intent.version).toBe(2);

  // pageB aún tiene v1 en memoria y al conciliar recibe 409 -> refresca a v2 sin duplicar
  await dialogB.getByLabel(/ID de envío en Acepta el Reto/).fill('7654398');
  await dialogB.getByRole('button', { name: 'Vincular ID de envío' }).click();
  await expect(dialogB.getByText(/El intento cambió en otra pestaña/)).toBeVisible();
  await expect(dialogB.getByText(/Envío #7654399 observado/)).toBeVisible();

  // pageA confirma v2 -> v3
  await dialogA.getByRole('checkbox', { name: /Confirmo que revisé el veredicto/ }).check();
  await dialogA.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect(dialogA).not.toBeVisible();
  expect(state.officials).toHaveLength(1);

  // pageB intenta confirmar con v2 obsoleto -> 409, no duplica official_result
  await dialogB.getByRole('checkbox', { name: /Confirmo que revisé el veredicto/ }).check();
  await dialogB.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect(dialogB.getByText(/El intento cambió en otra pestaña/)).toBeVisible();
  expect(state.officials).toHaveLength(1);
});

test('G2-B UI: actualización en vivo POLLING (IQ) -> OBSERVED (AC con métricas), WA preseleccionado y CE con enlace directo', async ({ page }) => {
  const state = createState();
  await installBridgeMocks(page, state);
  await page.addInitScript(() => {
    window.open = () => null;
  });

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Preparar con extensión' }).click();
  await expect.poll(() => state.intents.size).toBe(1);
  const intent = [...state.intents.values()][0]!;

  // Simular transición en vivo sin recargar la página: PREPARED -> POLLING (IQ) -> OBSERVED (AC)
  intent.version = 2;
  intent.state = 'POLLING';
  intent.observedRemoteId = '95001';
  intent.remoteVerdictRaw = 'IQ';
  intent.pollCount = 1;
  await expect(page.getByText(/En cola de evaluación \(IQ\)/)).toBeVisible({ timeout: 6000 });

  intent.version = 3;
  intent.state = 'OBSERVED';
  intent.remoteEvidence = 'WS_CONTRASTED';
  intent.remoteVerdictRaw = 'AC';
  intent.remoteVerdict = 'AC';
  intent.remoteExecutionMs = 142;
  intent.remoteMemoryKib = 32768;
  intent.remoteRanking = 7;
  await expect(page.getByText(/142 ms/)).toBeVisible({ timeout: 6000 });
  await expect(page.getByText(/32768 KiB/)).toBeVisible();
  await expect(page.getByText(/Puesto #7/)).toBeVisible();

  // Al abrir el diálogo con WA consultado, preselecciona WA (no resetea a AC)
  intent.version = 4;
  intent.remoteVerdictRaw = 'WA';
  intent.remoteVerdict = 'WA';
  intent.remoteRanking = null;
  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  const dialog = page.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  await expect(dialog.getByRole('combobox', { name: 'Veredicto' })).toHaveValue('WA');
  await dialog.getByRole('button', { name: 'Cancelar', exact: true }).click();

  // En CE muestra enlace directo al juez y oculta métricas
  intent.version = 5;
  intent.remoteVerdictRaw = 'CE';
  intent.remoteVerdict = 'CE';
  intent.remoteExecutionMs = null;
  intent.remoteMemoryKib = null;
  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  await expect(dialog.getByRole('link', { name: /Ver error de compilación en Acepta el Reto/ })).toBeVisible();
  await expect(dialog.getByText('142 ms')).toHaveCount(0);
  await dialog.getByRole('button', { name: 'Cancelar', exact: true }).click();

  // En RECONCILE con parada 429 muestra remoteErrorMessage en el aviso
  intent.version = 6;
  intent.state = 'RECONCILE';
  intent.remoteErrorCode = 'http_429';
  intent.remoteErrorMessage = 'El juez detuvo las consultas automáticas (HTTP 429).';
  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  await expect(dialog.getByText(/HTTP 429/)).toBeVisible();
});

test('G2-A+ UI: observación pasiva en página (IQ -> WA -> CE -> AC) diferenciada de WS, sin métricas y con confirmación humana', async ({ page }) => {
  const state = createState();
  await installBridgeMocks(page, state);
  await page.addInitScript(() => {
    window.open = () => null;
  });

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Preparar con extensión' }).click();
  await expect.poll(() => state.intents.size).toBe(1);
  const intent = [...state.intents.values()][0]!;

  // CANDIDATE -> IQ pendiente (sin consulta WS)
  intent.version = 2;
  intent.state = 'CANDIDATE';
  intent.observedRemoteId = '96001';
  intent.observedPhase = 'PAGE_VERDICT_PENDING';
  intent.remoteEvidence = 'OBSERVED_ID';
  intent.remoteVerdictRaw = 'IQ';
  intent.remoteVerdict = null;
  await expect(page.getByText(/En cola en la página \(IQ\) · observación pasiva sin consulta WS/)).toBeVisible({ timeout: 6000 });

  // Transición en vivo a WA observado en página (sin WS, sin métricas)
  intent.version = 3;
  intent.state = 'OBSERVED';
  intent.observedPhase = 'PAGE_VERDICT_OBSERVED';
  intent.remoteEvidence = 'OBSERVED_ID';
  intent.remoteVerdictRaw = 'WA';
  intent.remoteVerdict = 'WA';
  await expect(page.getByText(/Veredicto observado en la página \(sin verificación WS ni criptográfica\)/)).toBeVisible({ timeout: 6000 });
  await expect(page.getByText(/Resultado consultado · código sin confirmar/)).toHaveCount(0);

  // Transición en vivo a AC observado en página debe usar chip neutral (NO chip ok verde reservado a WS/confirmado)
  intent.version = 4;
  intent.remoteVerdictRaw = 'AC';
  intent.remoteVerdict = 'AC';
  const pageObservedChip = page.locator('.chip', { hasText: /Veredicto observado en la página \(sin verificación WS ni criptográfica\)/ });
  await expect(pageObservedChip).toBeVisible({ timeout: 6000 });
  await expect(pageObservedChip).toHaveClass(/\bneutral\b/);
  await expect(pageObservedChip).not.toHaveClass(/\bok\b/);

  // Diálogo precarga AC, mantiene attested desmarcado, chip neutral y aviso manual
  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  const dialog = page.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  const dialogObservedChip = dialog.locator('.chip', { hasText: /sin verificación WS ni criptográfica/ });
  await expect(dialogObservedChip).toBeVisible();
  await expect(dialogObservedChip).toHaveClass(/\bneutral\b/);
  await expect(dialogObservedChip).not.toHaveClass(/\bok\b/);
  await expect(dialog.getByRole('combobox', { name: 'Veredicto' })).toHaveValue('AC');
  await expect(dialog.getByRole('checkbox', { name: /Confirmo que revisé el veredicto/ })).not.toBeChecked();

  // Confirmar manualmente guarda binding=DECLARADO y remoteEvidence=OBSERVED_ID
  await dialog.getByRole('checkbox', { name: /Confirmo que revisé el veredicto/ }).check();
  await dialog.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect(dialog).not.toBeVisible();
  expect(state.confirmPayloads).toHaveLength(1);
  expect(state.confirmPayloads[0]!.body.verdict).toBe('AC');
  expect(state.confirmPayloads[0]!.body.attested).toBe(true);
});

test('G2-A++ UI: envío en 1 clic sin abandonar Algora, progreso en vivo, bloqueo post-autorización y confirmación humana', async ({ page }) => {
  const state = createState();
  await installBridgeMocks(page, state, { autoSubmit: true, backgroundTab: true, lookup: false });
  await page.addInitScript(() => {
    const win = window as unknown as { __windowOpenCalls: number; __wakeEvents: number; __wakeHadPayload: boolean };
    win.__windowOpenCalls = 0;
    win.__wakeEvents = 0;
    win.__wakeHadPayload = false;
    window.open = () => {
      win.__windowOpenCalls += 1;
      return null;
    };
    document.addEventListener('algora:judge-bridge-wake', (ev) => {
      win.__wakeEvents += 1;
      if (ev instanceof CustomEvent || 'detail' in ev) {
        win.__wakeHadPayload = true;
      }
    });
  });

  await page.goto(`/#/reto/${problemId}`);
  const sendBtn = page.getByRole('button', { name: 'Enviar al juez' });
  const manualBtn = page.getByRole('button', { name: 'Envío manual (D+)' });
  await expect(sendBtn).toBeVisible();
  await expect(manualBtn).toBeVisible();

  await sendBtn.click();
  await expect(page.getByText(/Preparando envío/)).toBeVisible();
  await expect.poll(() => state.preparePayloads.length).toBe(1);
  expect(state.preparePayloads[0]!.channel).toBe('BRIDGE');
  expect(state.preparePayloads[0]!.autoSubmit).toBe(true);
  await expect.poll(() => page.evaluate(() => (window as unknown as { __wakeEvents: number }).__wakeEvents)).toBe(1);
  const counters = await page.evaluate(() => {
    const win = window as unknown as { __windowOpenCalls: number; __wakeHadPayload: boolean };
    return { opens: win.__windowOpenCalls, hadPayload: win.__wakeHadPayload };
  });
  expect(counters.opens).toBe(0);
  expect(counters.hadPayload).toBe(false);

  const intent = [...state.intents.values()][0]!;
  await expect(page.getByRole('button', { name: 'Cancelar seguimiento', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: /Enviando al juez/ })).toBeDisabled();
  // P2-2: Envío manual (D+) queda deshabilitado mientras hay autoenvío activo en vuelo
  await expect(manualBtn).toBeDisabled();

  // Fases en vivo sin recargar la página
  intent.version = 2;
  intent.state = 'CLAIMED';
  intent.observedPhase = 'BG_TAB_OPENING';
  await expect(page.getByText(/Conectando con el juez en segundo plano/)).toBeVisible({ timeout: 4000 });

  intent.version = 3;
  intent.observedPhase = 'FORM_RECOGNIZED';
  await expect(page.getByText(/Formulario reconocido en ¡Acepta el reto!/)).toBeVisible({ timeout: 4000 });

  intent.version = 4;
  intent.observedPhase = 'INTEGRITY_VERIFIED';
  await expect(page.getByText(/Verificando solución e integridad SHA-256/)).toBeVisible({ timeout: 4000 });

  // Tras AUTO_SUBMIT_AUTHORIZED desaparece el botón Cancelar seguimiento (inline y en el diálogo)
  intent.version = 5;
  intent.observedPhase = 'AUTO_SUBMIT_AUTHORIZED';
  await expect(page.getByText(/Enviando solución autorizada al juez/)).toBeVisible({ timeout: 4000 });
  await expect(page.getByRole('button', { name: 'Cancelar seguimiento', exact: true })).toHaveCount(0);
  await expect(manualBtn).toBeDisabled();

  await page.getByRole('button', { name: 'Confirmar AC' }).click();
  const authDialog = page.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  await expect(authDialog).toBeVisible();
  await expect(authDialog.getByRole('button', { name: 'Cancelar seguimiento' })).toHaveCount(0);
  await expect(authDialog.getByText(/no se permite cancelar silenciosamente/)).toBeVisible();
  await authDialog.getByRole('button', { name: 'Cancelar', exact: true }).click();
  await expect(authDialog).not.toBeVisible();

  intent.version = 6;
  intent.observedPhase = 'AUTO_SUBMIT_DISPATCHED';
  await expect(page.getByText(/Enviando solución autorizada al juez/)).toBeVisible({ timeout: 4000 });
  await expect(page.getByRole('button', { name: 'Cancelar seguimiento', exact: true })).toHaveCount(0);

  // CANDIDATE -> IQ -> OBSERVED AC
  intent.version = 7;
  intent.state = 'CANDIDATE';
  intent.observedRemoteId = '98001';
  intent.observedPhase = 'PAGE_VERDICT_PENDING';
  intent.remoteEvidence = 'OBSERVED_ID';
  intent.remoteVerdictRaw = 'IQ';
  await expect(page.getByText(/En cola en la página \(IQ\)/)).toBeVisible({ timeout: 4000 });

  intent.version = 8;
  intent.state = 'OBSERVED';
  intent.observedPhase = 'PAGE_VERDICT_OBSERVED';
  intent.remoteVerdictRaw = 'AC';
  intent.remoteVerdict = 'AC';
  await expect(page.getByRole('button', { name: 'Confirmar resultado' })).toBeVisible({ timeout: 4000 });
  await page.getByRole('button', { name: 'Confirmar resultado' }).click();

  const dialog = page.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  await expect(dialog.getByRole('combobox', { name: 'Veredicto' })).toHaveValue('AC');
  await expect(dialog.getByRole('checkbox', { name: /Confirmo que revisé el veredicto/ })).not.toBeChecked();
  await dialog.getByRole('checkbox', { name: /Confirmo que revisé el veredicto/ }).check();
  await dialog.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect(dialog).not.toBeVisible();
  expect(state.confirmPayloads).toHaveLength(1);
  expect(state.confirmPayloads[0]!.body.attested).toBe(true);
});

test('G2-A++ UI: cancelación pre-autorización, intervención requerida, envío incierto, capacidades parciales y Ajustes', async ({ page }) => {
  const state = createState();
  await installBridgeMocks(page, state, { autoSubmit: true, backgroundTab: true, lookup: false });
  await page.addInitScript(() => { window.open = () => null; });

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Enviar al juez' }).click();
  await expect.poll(() => state.intents.size).toBe(1);
  const intent1 = [...state.intents.values()][0]!;

  // Intervención requerida (ej. login) -> muestra mensaje claro y enlace al juez
  intent1.version = 2;
  intent1.state = 'RECONCILE';
  intent1.observedPhase = 'INTERVENTION_REQUIRED';
  intent1.remoteErrorCode = 'LOGIN_REQUIRED';
  intent1.remoteErrorMessage = 'Inicia sesión manualmente en ¡Acepta el reto! en tu navegador.';
  await expect(page.getByText(/Intervención requerida \(no se realizó ningún envío\)/)).toBeVisible({ timeout: 4000 });
  await expect(page.getByRole('link', { name: /Abrir en ¡Acepta el reto!/ })).toBeVisible();

  // Cancelación segura pre-autorización limpia el seguimiento
  await page.getByRole('button', { name: 'Cancelar seguimiento', exact: true }).click();
  await expect(page.getByText(/Seguimiento cancelado/)).toBeVisible();

  // Envío incierto post-autorización avisa explícitamente de ausencia de reintento automático
  await page.getByRole('button', { name: 'Enviar al juez' }).click();
  await expect.poll(() => state.intents.size).toBe(2);
  const intent2 = [...state.intents.values()][1]!;
  intent2.version = 2;
  intent2.state = 'RECONCILE';
  intent2.observedPhase = 'AUTO_SUBMIT_UNCERTAIN';
  intent2.remoteErrorCode = 'BG_TAB_CLOSED_AFTER_AUTH';
  intent2.remoteErrorMessage = 'La pestaña secundaria se cerró tras autorizar el envío.';
  await expect(page.getByText(/Resultado incierto tras autorizar el envío \(sin reintento automático\)/)).toBeVisible({ timeout: 4000 });

  await page.getByRole('button', { name: 'Envío manual (D+)' }).click();
  await expect(page.getByRole('button', { name: 'Enviar al juez', exact: true })).toBeEnabled();
  await expect.poll(() => state.intents.size).toBe(3);
  await page.reload();
  await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await page.getByRole('button', { name: 'Conciliar envío' }).click();
  await expect(page.getByRole('dialog').getByRole('textbox', { name: /ID de envío/ }))
    .toHaveAttribute('id', `remote-id-${intent2.id}`);
  expect(state.intents.size).toBe(3);
  await page.getByRole('dialog').getByRole('button', { name: 'Cancelar', exact: true }).click();
  await page.getByRole('button', { name: 'Envío manual (D+)' }).click();
  await expect(page.getByRole('button', { name: 'Enviar al juez', exact: true })).toBeEnabled();
  await page.unroute('**/api/v1/**');
  await installBridgeMocks(page, state, { autoSubmit: false, backgroundTab: false, lookup: false });
  await page.reload();
  await page.getByRole('textbox', { name: 'Código Java' }).fill('class NuevaRevisionManual {}');
  await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await expect.poll(() => state.intents.size).toBe(5);
  await page.getByRole('button', { name: 'Conciliar envío anterior' }).click();
  await expect(page.getByRole('dialog').getByRole('textbox', { name: /ID de envío/ }))
    .toHaveAttribute('id', `remote-id-${intent2.id}`);
  await page.getByRole('dialog').getByRole('button', { name: 'Cancelar', exact: true }).click();
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: /Descargar .*\.java/ }).click();
  expect(await readFile(await (await download).path(), 'utf8'))
    .toBe(state.revisions.get(intent2.revisionId)!.code);

  // Ajustes refleja las capacidades reales G2-A+ / G2-A++ y lookup=false
  await page.unroute('**/api/v1/**');
  await installBridgeMocks(page, state, { autoSubmit: true, backgroundTab: true, lookup: false });
  await page.goto('/#/ajustes');
  await page.reload();
  await expect(page.getByText('Manual D+: disponible')).toBeVisible();
  await expect(page.getByText('Puente MV3: habilitado')).toBeVisible();
  await expect(page.getByText('Veredicto en página (G2-A+): habilitado')).toBeVisible();
  await expect(page.getByText('Envío en 1 clic (G2-A++): habilitado')).toBeVisible();
  await expect(page.getByText('Consulta WS: desactivada (G1)')).toBeVisible();

  // Capacidad parcial (autoSubmit=true pero backgroundTab=false) NO activa 1-clic
  const partialState = createState();
  await page.unroute('**/api/v1/**');
  await installBridgeMocks(page, partialState, { autoSubmit: true, backgroundTab: false, lookup: false });
  await page.goto(`/#/reto/${problemId}`);
  await expect(page.getByRole('button', { name: 'Preparar con extensión' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Envío manual (D+)' })).toHaveCount(0);
});

test('H-03 (WCAG 2.1.2): conciliar sin envío cierra <dialog>, limpia operación, restaura foco y evita duplicados', async ({ page }) => {
  const state = createState();
  let reconcileCalls = 0;
  await installBridgeMocks(page, state, { autoSubmit: true, backgroundTab: true, lookup: false });
  await page.route('**/api/v1/judge-submissions/*/reconcile', async (route) => {
    reconcileCalls += 1;
    await new Promise((r) => setTimeout(r, 120));
    await route.fallback();
  });
  await page.addInitScript(() => { window.open = () => null; });

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Enviar al juez' }).click();
  await expect.poll(() => state.intents.size).toBe(1);
  const intent = [...state.intents.values()][0]!;
  intent.version = 2;
  intent.state = 'RECONCILE';
  intent.observedPhase = 'AUTO_SUBMIT_UNCERTAIN';
  intent.remoteErrorCode = 'CODE_DESYNC_ON_SUBMIT';
  intent.remoteErrorMessage = 'Incertidumbre simulada';

  const openReconcileBtn = page.getByRole('button', { name: 'Conciliar envío' });
  await expect(openReconcileBtn).toBeVisible({ timeout: 4000 });
  await openReconcileBtn.click();

  const dialog = page.getByRole('dialog', { name: 'Declarar veredicto del juez' });
  await expect(dialog).toBeVisible();
  const noSubBtn = dialog.getByRole('button', { name: 'He comprobado que no se envió' });
  await expect(noSubBtn).toBeVisible();
  await noSubBtn.click();
  const confirmNoSubBtn = dialog.getByRole('button', { name: 'Confirmar que no se envió' });
  await expect(confirmNoSubBtn).toBeVisible();
  // Activar dos veces rápidamente para verificar protección contra duplicados.
  await confirmNoSubBtn.evaluate((el) => {
    (el as HTMLButtonElement).click();
    (el as HTMLButtonElement).click();
  });

  await expect.poll(() => reconcileCalls).toBe(1);
  const statusAnnouncement = page.getByRole('status').filter({ hasText: /Conciliación cerrada: confirmaste que el envío no figura/ });
  await expect(statusAnnouncement).toHaveCount(1);
  await expect(statusAnnouncement).toBeVisible();

  const dialogState = await page.evaluate(() => {
    const dlg = document.querySelector('dialog.practice-dialog') as HTMLDialogElement | null;
    const focusables = dlg ? dlg.querySelectorAll('a, button, input, select, textarea, [tabindex]').length : -1;
    const active = document.activeElement;
    const storedLocal = Object.keys(localStorage).filter(
      (k) => k.startsWith('algora:judge-op:') || k.startsWith('algora:judge-last:') || k.startsWith('algora:submission:'),
    );
    const storedSession = Object.keys(sessionStorage).filter((k) => k.startsWith('algora:judge-tab:'));
    return {
      open: !!dlg?.open,
      focusables,
      activeInsideDialog: dlg ? dlg.contains(active) : false,
      storedLocal,
      storedSession,
    };
  });
  expect(dialogState.open).toBe(false);
  expect(dialogState.focusables).toBe(0);
  expect(dialogState.activeInsideDialog).toBe(false);
  expect(dialogState.storedLocal).toHaveLength(0);
  expect(dialogState.storedSession).toHaveLength(0);
  const confirmBtn = page.getByRole('button', { name: 'Confirmar AC' });
  await expect(confirmBtn).toBeFocused();

  // Tras recargar, el intento cancelado no debe resucitar.
  await page.reload();
  await expect(page.getByRole('button', { name: 'Conciliar envío' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Enviar al juez' })).toBeEnabled();

  // Además, comprobar cierre accesible con Escape y restauración exacta del foco.
  const confirmBtnAfterReload = page.getByRole('button', { name: 'Confirmar AC' });
  await confirmBtnAfterReload.click();
  await expect(dialog).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dialog).not.toBeVisible();
  await expect(confirmBtnAfterReload).toBeFocused();
  expect(await page.evaluate(() => {
    const dlg = document.querySelector('dialog.practice-dialog') as HTMLDialogElement | null;
    return !dlg?.open;
  })).toBe(true);
});
