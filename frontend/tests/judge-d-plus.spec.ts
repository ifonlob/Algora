import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';

// Incremento J-05 (Issue #138): flujo D+ permanente, congelación por operación,
// comprobación real de cierre, procedencia honesta y valoración opcional de
// repaso. Dobles SOLO en la frontera HTTP (page.route) para contratos J-03.

const generation = 'gen-j05-1';
const problemId = 595;
const practiceSessionId = '33333333-3333-4333-8333-333333333333';
const reviewSessionId = '44444444-4444-4444-8444-444444444444';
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

interface MockState {
  activeSession: {
    id: string; problemId: number; goal: string; minutes: number; review: boolean;
    reflection: string | null; autonomous: boolean | null; startedAt: string;
    finishedAt: string | null; revisionId: string | null; pausedAt?: string | null;
  } | null;
  intents: Map<string, IntentStub>;
  revisions: Map<string, { id: string; code: string; name: string; kind: string; restoredFrom: string | null; createdAt: string; language: 'JAVA' | 'C' | 'CPP' }>;
  officials: Array<{
    id: string; revisionId: string; verdict: string; date: string; reference: string; provenance: 'DECLARADO';
  }>;
  officialLinks: Array<{
    officialResultId: string; judge: string; remoteId: string; accountId: string | null; problemId: number;
    revisionId: string; language: 'JAVA' | 'C' | 'CPP'; channel: string; remoteEvidence: string;
    binding: 'DECLARADO'; verdictRaw: string | null; verdict: string | null; executionMs: number | null;
    memoryKib: number | null; ranking: number | null; remoteSubmittedAt: string | null; observedAt: string;
    importedHistory: boolean;
  }>;
  preparePayloads: Array<Record<string, unknown>>;
  reconcilePayloads: Array<{ intentId: string; body: Record<string, unknown> }>;
  confirmPayloads: Array<{ intentId: string; body: Record<string, unknown> }>;
  canceledIntentIds: string[];
  confirmCloseOverride?: { closedSessionId: string | null; closeReason: string };
  nextSeq: number;
  judgeReason?: string | null;
}

function createState(overrides: Partial<MockState> = {}): MockState {
  return {
    activeSession: null,
    intents: new Map(),
    revisions: new Map(),
    officials: [],
    officialLinks: [],
    preparePayloads: [],
    reconcilePayloads: [],
    confirmPayloads: [],
    canceledIntentIds: [],
    nextSeq: 0,
    judgeReason: 'Extensión no instalada; usando flujo D+ permanente.',
    ...overrides,
  };
}

function makeIntent(id: string, revisionId: string, body: Record<string, unknown>, seq: number): IntentStub {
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
    channel: (body.channel as 'D_PLUS' | 'BRIDGE') ?? 'D_PLUS',
    expectedAccount: null,
    state: 'PREPARED',
    version: 1,
    preparedAt: now,
    expiresAt: new Date(Date.now() + 600_000).toISOString(),
    claimedAt: null,
    observedRemoteId: null,
    observedChange: 'UNKNOWN',
    observedPhase: null,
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
    sendUrl: `https://aceptaelreto.com/problem/send.php?id=${problemId}`,
  };
}

function sessionStub(id: string, review: boolean) {
  return {
    id, problemId, goal: review ? 'Repaso programado' : 'Práctica normal', minutes: 30, review,
    reflection: null, autonomous: null, startedAt: '2026-12-23T10:00:00Z', finishedAt: null, revisionId: null,
  };
}

async function installJudgeMocks(page: Page, state: MockState) {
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
        judge: { manual: true, lookup: false, assist: false, receipt: false, reviewRatingSupported: true, reason: state.judgeReason ?? null },
      });
    }
    if (path === '/imports/latest') return fulfill(route, null);
    if (path === '/dashboard' || path === '/learning/experiment/dashboard/main') {
      return fulfill(route, {
        resume: null, reviews: [], suggestions: [], skills: [], observations: [], active: state.activeSession,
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
          JAVA: draft('JAVA', 'public class solution { /* java j05 */ }'),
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
      return fulfill(route, [...state.intents.values()]);
    }
    if (path === `/problems/${problemId}/judge-submissions` && method === 'POST') {
      const body = request.postDataJSON() as Record<string, unknown>;
      state.preparePayloads.push(body);
      const existing = [...state.intents.values()].find(item => item.clientOperationId === body.clientOperationId);
      if (existing) return fulfill(route, existing, 200);
      state.nextSeq += 1;
      const seq = state.nextSeq;
      const intentId = `10000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
      const revId = `20000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
      state.revisions.set(revId, {
        id: revId,
        code: String(body.code ?? ''),
        name: 'Envío al juez',
        kind: 'MANUAL',
        restoredFrom: null,
        createdAt: new Date().toISOString(),
        language: (body.language as 'JAVA' | 'C' | 'CPP') ?? 'JAVA',
      });
      const intent = makeIntent(intentId, revId, body, seq);
      state.intents.set(intentId, intent);
      return fulfill(route, intent, 201);
    }

    const intentMatch = /^\/judge-submissions\/([^/]+)$/.exec(path);
    if (intentMatch && method === 'GET') {
      const intent = state.intents.get(intentMatch[1]!);
      return intent ? fulfill(route, intent) : fulfill(route, { detail: 'No existe ese intento.' }, 404);
    }
    if (intentMatch && method === 'DELETE') {
      const intent = state.intents.get(intentMatch[1]!);
      if (!intent) return fulfill(route, { detail: 'No existe ese intento.' }, 404);
      const updated = { ...intent, state: 'CANCELED', version: intent.version + 1, updatedAt: new Date().toISOString() };
      state.intents.set(intent.id, updated);
      state.canceledIntentIds.push(intent.id);
      return fulfill(route, updated);
    }

    const reconcileMatch = /^\/judge-submissions\/([^/]+)\/reconcile$/.exec(path);
    if (reconcileMatch && method === 'POST') {
      const intent = state.intents.get(reconcileMatch[1]!);
      if (!intent) return fulfill(route, { detail: 'No existe ese intento.' }, 404);
      const body = request.postDataJSON() as { version: number; remoteId: string };
      state.reconcilePayloads.push({ intentId: intent.id, body });
      if (body.version !== intent.version) {
        return fulfill(route, { detail: 'El intento cambió en otra pestaña.', code: 'conflicto' }, 409);
      }
      const updated = {
        ...intent,
        state: 'CANDIDATE',
        observedRemoteId: body.remoteId,
        remoteEvidence: 'OBSERVED_ID',
        version: intent.version + 1,
        updatedAt: new Date().toISOString(),
      };
      state.intents.set(intent.id, updated);
      return fulfill(route, updated);
    }

    const confirmMatch = /^\/judge-submissions\/([^/]+)\/confirm$/.exec(path);
    if (confirmMatch && method === 'POST') {
      const intent = state.intents.get(confirmMatch[1]!);
      if (!intent) return fulfill(route, { detail: 'No existe ese intento.' }, 404);
      const body = request.postDataJSON() as Record<string, unknown>;
      state.confirmPayloads.push({ intentId: intent.id, body });
      if (body.attested !== true) {
        return fulfill(route, { detail: 'Debes confirmar que revisaste el veredicto en Acepta el Reto.' }, 400);
      }
      const officialId = `50000000-0000-4000-8000-${String(state.officials.length + 1).padStart(12, '0')}`;
      const official = {
        id: officialId,
        revisionId: intent.revisionId,
        verdict: String(body.verdict),
        date: String(body.date),
        reference: String(body.reference),
        provenance: 'DECLARADO' as const,
      };
      state.officials.unshift(official);
      const remoteId = typeof body.remoteId === 'string' && body.remoteId ? body.remoteId : null;
      const judgeLink = remoteId ? {
        officialResultId: officialId,
        judge: 'ACEPTA_EL_RETO',
        remoteId,
        accountId: null,
        problemId,
        revisionId: intent.revisionId,
        language: intent.language,
        channel: intent.channel,
        remoteEvidence: 'OBSERVED_ID',
        binding: 'DECLARADO' as const,
        verdictRaw: null,
        verdict: String(body.verdict),
        executionMs: null,
        memoryKib: null,
        ranking: null,
        remoteSubmittedAt: null,
        observedAt: new Date().toISOString(),
        importedHistory: false,
      } : null;
      if (judgeLink) state.officialLinks.unshift(judgeLink);

      let closedSessionId: string | null = null;
      let closeReason = 'NO_SESSION';
      if (state.confirmCloseOverride) {
        closedSessionId = state.confirmCloseOverride.closedSessionId;
        closeReason = state.confirmCloseOverride.closeReason;
      } else if (body.verdict !== 'AC') {
        closeReason = 'NOT_AC';
      } else if (state.activeSession && body.sessionId === state.activeSession.id) {
        closedSessionId = state.activeSession.id;
        closeReason = 'CLOSED';
        state.activeSession = null;
      }

      state.intents.set(intent.id, {
        ...intent,
        state: 'DECLARED',
        version: intent.version + 1,
        officialResultId: officialId,
        closedSessionId,
        closeReason,
        updatedAt: new Date().toISOString(),
      });
      return fulfill(route, { official, judgeLink, closedSessionId, closeReason });
    }

    return fulfill(route, []);
  });
}

test('flujo D+ completo sin extensión: preparar, descargar, reconciliar ID y confirmar con atestación', async ({ page, context }) => {
  const state = createState({ activeSession: sessionStub(practiceSessionId, false) });
  await installJudgeMocks(page, state);
  await context.route('https://aceptaelreto.com/**', route => route.fulfill({ body: 'Juez simulado' }));

  await page.goto(`/#/reto/${problemId}`);
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeVisible();

  const popupPromise = context.waitForEvent('page');
  await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  const popup = await popupPromise;
  await expect(popup).toHaveURL(/aceptaelreto\.com\/problem\/send\.php\?id=595/);
  await popup.close();

  expect(state.preparePayloads).toHaveLength(1);
  expect(state.preparePayloads[0]).toMatchObject({ channel: 'D_PLUS', language: 'JAVA', sessionId: practiceSessionId });
  expect(state.preparePayloads[0]!.clientOperationId).toBeTruthy();

  // Descargar archivo exacto del envío preparado
  const downloadPromise = page.waitForEvent('download');
  await page.getByRole('button', { name: /Descargar solution\.java/i }).click();
  const downloaded = await downloadPromise;
  expect(downloaded.suggestedFilename()).toBe('solution.java');

  // Abrir diálogo de confirmación, reconciliar remoteId y confirmar con atestación
  await page.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  await expect(dialog.getByText(/el juez no certifica qué código recibió/i)).toBeVisible();
  await expect(dialog).not.toContainText('PROBADO');
  await expect(dialog).not.toContainText(/Verificado por el juez/i);

  // Reconciliar remoteId inválido debe mostrar error y no llamar al servidor
  const remoteInput = dialog.getByLabel(/ID de envío/i);
  await remoteInput.fill('00123');
  await dialog.getByRole('button', { name: /Vincular ID/i }).click();
  await expect(dialog.getByRole('alert')).toBeVisible();
  expect(state.reconcilePayloads).toHaveLength(0);

  // Reconciliar remoteId válido
  await remoteInput.fill('7654321');
  await dialog.getByRole('button', { name: /Vincular ID/i }).click();
  await expect.poll(() => state.reconcilePayloads.length).toBe(1);
  expect(state.reconcilePayloads[0]!.body).toMatchObject({ version: 1, remoteId: '7654321' });
  await expect(dialog.getByText(/#7654321/)).toBeVisible();

  // Botón confirmar deshabilitado sin atestación explícita
  const confirmButton = dialog.getByRole('button', { name: 'Sí, registrar AC de hoy' });
  await expect(confirmButton).toBeDisabled();
  await dialog.getByLabel(/revisé el veredicto en Acepta el Reto/i).check();
  await expect(confirmButton).toBeEnabled();
  await confirmButton.click();

  await expect.poll(() => state.confirmPayloads.length).toBe(1);
  expect(state.confirmPayloads[0]!.body).toMatchObject({
    version: 2,
    attested: true,
    remoteId: '7654321',
    verdict: 'AC',
    sessionId: practiceSessionId,
  });
  expect(state.confirmPayloads[0]!.body).not.toHaveProperty('reviewRating');
  await expect(page.getByText(/La sesión actual se ha cerrado/i)).toBeVisible();
});

test('cierre real: si backend devuelve closedSessionId=null y closeReason=PAUSED informa que NO se cerró', async ({ page, context }) => {
  const state = createState({
    activeSession: sessionStub(practiceSessionId, false),
    confirmCloseOverride: { closedSessionId: null, closeReason: 'PAUSED' },
  });
  await installJudgeMocks(page, state);
  await context.route('https://aceptaelreto.com/**', route => route.fulfill({ body: 'Juez simulado' }));

  await page.goto(`/#/reto/${problemId}`);
  const popup = context.waitForEvent('page');
  await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await (await popup).close();

  await page.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel(/revisé el veredicto en Acepta el Reto/i).check();
  await dialog.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();

  await expect(page.getByText(/pausada y NO se ha cerrado/i)).toBeVisible();
  await expect(page.getByText(/La sesión actual se ha cerrado/i)).toHaveCount(0);
});

test('dos pestañas preparando operaciones distintas en el mismo reto/lenguaje no se sobrescriben', async ({ context }) => {
  const state = createState();
  const pageA = await context.newPage();
  const pageB = await context.newPage();
  await installJudgeMocks(pageA, state);
  await installJudgeMocks(pageB, state);
  await context.route('https://aceptaelreto.com/**', route => route.fulfill({ body: 'Juez simulado' }));

  await pageA.goto(`/#/reto/${problemId}`);
  await pageB.goto(`/#/reto/${problemId}`);
  await expect(pageA.getByRole('textbox', { name: 'Código Java' })).toBeVisible();
  await expect(pageB.getByRole('textbox', { name: 'Código Java' })).toBeVisible();

  const popupA = context.waitForEvent('page');
  await pageA.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await (await popupA).close();

  const popupB = context.waitForEvent('page');
  await pageB.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await (await popupB).close();

  expect(state.preparePayloads).toHaveLength(2);
  const opA = String(state.preparePayloads[0]!.clientOperationId);
  const opB = String(state.preparePayloads[1]!.clientOperationId);
  expect(opA).not.toBe(opB);

  const intentIds = [...state.intents.keys()];
  expect(intentIds).toHaveLength(2);

  // Abrir Confirmar AC en pestaña A debe apuntar a la operación A, no a la B
  await pageA.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
  await pageA.getByRole('dialog').getByLabel(/revisé el veredicto en Acepta el Reto/i).check();
  await pageA.getByRole('dialog').getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect.poll(() => state.confirmPayloads.length).toBe(1);
  expect(state.confirmPayloads[0]!.intentId).toBe(intentIds[0]);

  // Abrir Confirmar AC en pestaña B debe apuntar a la operación B
  await pageB.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
  await pageB.getByRole('dialog').getByLabel(/revisé el veredicto en Acepta el Reto/i).check();
  await pageB.getByRole('dialog').getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect.poll(() => state.confirmPayloads.length).toBe(2);
  expect(state.confirmPayloads[1]!.intentId).toBe(intentIds[1]);

  await pageA.close();
  await pageB.close();
});

test('reviewRating NO aparece en práctica normal y SÍ opcional sin preselección en repaso', async ({ page, context }) => {
  await context.route('https://aceptaelreto.com/**', route => route.fulfill({ body: 'Juez simulado' }));

  // 1) Sesión normal: reviewRating ausente
  const practiceState = createState({ activeSession: sessionStub(practiceSessionId, false) });
  await installJudgeMocks(page, practiceState);
  await page.goto(`/#/reto/${problemId}`);
  const p1 = context.waitForEvent('page');
  await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await (await p1).close();
  await page.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
  await expect(page.getByRole('dialog').getByLabel(/Valoración de recuerdo/i)).toHaveCount(0);
  await page.getByRole('dialog').getByRole('button', { name: 'Cancelar', exact: true }).click();

  // 2) Sesión de repaso: aparece opcional sin preselección y solo se envía al elegir
  const reviewState = createState({ activeSession: sessionStub(reviewSessionId, true) });
  await page.unroute('**/api/v1/**');
  await installJudgeMocks(page, reviewState);
  await page.goto(`/#/reto/${problemId}?repaso=1`);
  const p2 = context.waitForEvent('page');
  await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await (await p2).close();
  await page.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
  const dialog = page.getByRole('dialog');
  const ratingSelect = dialog.getByLabel(/Valoración de recuerdo/i);
  await expect(ratingSelect).toBeVisible();
  await expect(ratingSelect).toHaveValue('');
  await ratingSelect.selectOption('GOOD');
  await dialog.getByLabel(/revisé el veredicto en Acepta el Reto/i).check();
  await dialog.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();

  await expect.poll(() => reviewState.confirmPayloads.length).toBe(1);
  expect(reviewState.confirmPayloads[0]!.body.reviewRating).toBe('GOOD');
});

test('procedencia honesta en Historial: Declarado por mí, Resultado consultado, histórico importado y OLE/IE', async ({ page }) => {
  const revId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const state = createState({
    officials: [
      { id: 'off-1', revisionId: revId, verdict: 'AC', date: '2026-12-20', reference: 'Envío AC', provenance: 'DECLARADO' },
      { id: 'off-2', revisionId: revId, verdict: 'OTRO', date: '2026-12-19', reference: 'Envío OL', provenance: 'DECLARADO' },
      { id: 'off-3', revisionId: revId, verdict: 'OTRO', date: '2026-12-18', reference: 'Envío IR', provenance: 'DECLARADO' },
      { id: 'off-4', revisionId: revId, verdict: 'WA', date: '2026-12-17', reference: 'Envío observado', provenance: 'DECLARADO' },
    ],
    officialLinks: [
      {
        officialResultId: 'off-1', judge: 'ACEPTA_EL_RETO', remoteId: '1001', accountId: '42', problemId,
        revisionId: revId, language: 'JAVA', channel: 'BRIDGE', remoteEvidence: 'WS_CONTRASTED',
        binding: 'DECLARADO', verdictRaw: 'AC', verdict: 'AC', executionMs: 120, memoryKib: 2048, ranking: 15,
        remoteSubmittedAt: '2026-12-20T10:00:00Z', observedAt: '2026-12-20T10:01:00Z', importedHistory: true,
      },
      {
        officialResultId: 'off-2', judge: 'ACEPTA_EL_RETO', remoteId: '1002', accountId: '42', problemId,
        revisionId: revId, language: 'JAVA', channel: 'BRIDGE', remoteEvidence: 'WS_CONTRASTED',
        binding: 'DECLARADO', verdictRaw: 'OL', verdict: 'OTRO', executionMs: 999, memoryKib: 999, ranking: 99,
        remoteSubmittedAt: '2026-12-19T10:00:00Z', observedAt: '2026-12-19T10:01:00Z', importedHistory: false,
      },
      {
        officialResultId: 'off-3', judge: 'ACEPTA_EL_RETO', remoteId: '1003', accountId: '42', problemId,
        revisionId: revId, language: 'JAVA', channel: 'BRIDGE', remoteEvidence: 'WS_CONTRASTED',
        binding: 'DECLARADO', verdictRaw: 'IR', verdict: 'OTRO', executionMs: 888, memoryKib: 888, ranking: 88,
        remoteSubmittedAt: '2026-12-18T10:00:00Z', observedAt: '2026-12-18T10:01:00Z', importedHistory: false,
      },
      {
        officialResultId: 'off-4', judge: 'ACEPTA_EL_RETO', remoteId: '1004', accountId: null, problemId,
        revisionId: revId, language: 'JAVA', channel: 'D_PLUS', remoteEvidence: 'OBSERVED_ID',
        binding: 'DECLARADO', verdictRaw: null, verdict: 'WA', executionMs: null, memoryKib: null, ranking: null,
        remoteSubmittedAt: null, observedAt: '2026-12-17T10:01:00Z', importedHistory: false,
      },
    ],
  });
  await installJudgeMocks(page, state);
  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Historial', exact: true }).click();

  const history = page.locator('.history');
  await expect(history.getByText('AC · Declarado por mí')).toBeVisible();
  await expect(history.getByText('Resultado consultado · código sin confirmar')).toHaveCount(3);
  await expect(history.getByText('histórico importado')).toBeVisible();
  await expect(history.getByText(/Envío #1001/)).toBeVisible();
  await expect(history.getByText(/120 ms/)).toBeVisible();
  await expect(history.getByText(/#15/)).toBeVisible();
  await expect(history.getByText(/OLE/)).toBeVisible();
  await expect(history.getByText(/IE/)).toBeVisible();
  // Métricas NO se muestran en OL/IR aunque vinieran en el payload
  await expect(history.getByText(/999 ms/)).toHaveCount(0);
  await expect(history.getByText(/888 ms/)).toHaveCount(0);
  await expect(history.getByText(/Envío #1004 observado · código sin confirmar/)).toBeVisible();
  await expect(history).not.toContainText('PROBADO');
  await expect(history).not.toContainText(/Verificado por el juez/i);
});

test('accesibilidad y temas claro/oscuro en 360px y 1280px sin desbordamiento horizontal', async ({ page, context }) => {
  const state = createState({ activeSession: sessionStub(reviewSessionId, true) });
  await installJudgeMocks(page, state);
  await context.route('https://aceptaelreto.com/**', route => route.fulfill({ body: 'Juez simulado' }));

  for (const width of [1280, 360]) {
    await page.setViewportSize({ width, height: 844 });
    await page.goto(`/#/reto/${problemId}?repaso=1`);
    await expect(page.getByRole('button', { name: 'Enviar al juez', exact: true })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);

    for (const theme of ['light', 'dark']) {
      await page.evaluate(t => { document.documentElement.dataset.theme = t; }, theme);
      const popup = context.waitForEvent('page');
      await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
      await (await popup).close();
      await page.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
      const dialog = page.getByRole('dialog');
      await expect(dialog).toBeVisible();
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
      // Teclado: Escape cierra el diálogo cuando no está ocupado
      await page.keyboard.press('Escape');
      await expect(dialog).toBeHidden();
    }
  }
});
