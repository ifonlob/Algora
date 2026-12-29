import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

const generation = 'gen-rem-d-wcag';
const problemId = 595;
const EXT_ID = 'abcdefghijklmnopabcdefghijklmnop';
const shaA = 'abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789';

function parseRgb(color: string): [number, number, number] {
  const m = color.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
  if (!m) throw new Error(`Color inesperado: ${color}`);
  if (m[4] !== undefined && Number(m[4]) === 0) {
    throw new Error(`Color transparente inesperado para contraste de borde: ${color}`);
  }
  return [Number(m[1]), Number(m[2]), Number(m[3])];
}

function relLum([r, g, b]: [number, number, number]): number {
  const f = (v: number) => {
    const s = v / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
}

function contrastRatio(a: string, b: string): number {
  const la = relLum(parseRgb(a));
  const lb = relLum(parseRgb(b));
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

interface MockOpts {
  autoSubmit?: boolean;
  backgroundTab?: boolean;
  verdictObserve?: boolean;
  bridgeEnabled?: boolean;
  paired?: boolean;
  stateOverride?: Record<string, unknown>;
}

async function installMocks(page: Page, opts: MockOpts = {}) {
  const intents = new Map<string, Record<string, unknown>>();
  const revisions = new Map<string, Record<string, unknown>>();
  const reconcilePayloads: Array<Record<string, unknown>> = [];
  let pendingChallengeId: string | null = null;
  let prepareCalls = 0;
  let chooseGetCalls = 0;
  let seq = 0;

  await page.route('**/api/v1/**', async route => {
    const req = route.request();
    const url = new URL(req.url());
    const p = url.pathname.replace(/^\/api\/v1/, '');
    const method = req.method();
    const fulfill = (body: unknown, status = 200) => route.fulfill({
      status, contentType: 'application/json', body: JSON.stringify(body),
    });

    if (p === '/workspace') {
      return fulfill({
        generation, preferencesVersion: 'pref-1',
        preferences: { goal: 'Práctica', minutes: 25, preferredLanguage: 'JAVA', allowAi: false },
      });
    }
    if (p === '/services') {
      return fulfill({
        runner: { available: false, profiles: {}, message: null },
        ai: { configured: false, provider: '', model: '', destination: null, local: true, version: 'v0', temporary: false, serverDestination: null },
        judge: {
          manual: true, lookup: false,
          assist: opts.bridgeEnabled ?? true,
          receipt: false,
          verdictObserve: opts.verdictObserve ?? true,
          autoSubmit: opts.autoSubmit ?? true,
          backgroundTab: opts.backgroundTab ?? true,
          reviewRatingSupported: true, reason: null,
          pollScope: { stopped: false, httpStatus: null, blockedUntil: null, reason: null },
        },
      });
    }
    if (p === '/judge/profile') {
      return fulfill({ judge: 'ACEPTA_EL_RETO', configured: false, accountId: null, epoch: 0, lookupEnabled: false, updatedAt: null });
    }
    if (p === '/judge/bridge/pair' && method === 'GET') {
      return fulfill({
        enabled: opts.bridgeEnabled ?? true,
        paired: opts.paired ?? true,
        verdictObserve: opts.verdictObserve ?? true,
        autoSubmit: opts.autoSubmit ?? true,
        backgroundTab: opts.backgroundTab ?? true,
        extensionId: (opts.paired ?? true) ? EXT_ID : null,
        pendingChallengeId,
        expiresAt: '2026-12-29T12:00:00Z',
        idleExpiresAt: '2026-12-29T10:10:00Z',
        instanceId: '11111111-1111-1111-1111-111111111111',
        allowedExtensionIds: [EXT_ID],
      });
    }
    if (p === '/judge/bridge/pair' && method === 'POST') {
      pendingChallengeId = 'ch-1';
      return fulfill({
        challengeId: 'ch-1',
        code: 'ABCD-EFGH-1234',
        expiresAt: new Date(Date.now() + 90_000).toISOString(),
        port: 8741,
        instanceId: '11111111-1111-1111-1111-111111111111',
      });
    }
    if (p === '/imports/latest') return fulfill(null);
    if (p === '/dashboard' || p === '/learning/experiment/dashboard/main') {
      return fulfill({
        resume: null, reviews: [], suggestions: [], skills: [], observations: [], active: null,
        week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
        recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: null,
      });
    }
    if (p === '/sessions' && method === 'GET') return fulfill([]);
    if (p === `/problems/${problemId}` && method === 'GET') {
      const draft = (language: string, code: string) => ({ version: `v-${language}`, code, updatedAt: null, language });
      return fulfill({
        problem: {
          id: problemId, title: 'Reto WCAG', volume: 5,
          url: `https://aceptaelreto.com/problem/statement.php?id=${problemId}`,
          state: 'IMPORTED', starter: false, hasSample: true, concepts: ['División'],
          classification: null, classificationSource: null, provisional: false, needsReview: false,
          scheme: 'COUNT', favorite: false, work: 'ACTIVE', reviewDue: false, stats: null,
        },
        source: null, reading: null, topicSource: null, sourceVersion: 'v-stub', checkedAt: null,
        drafts: {
          JAVA: draft('JAVA', 'public class solution { /* wcag */ }'),
          C: draft('C', '#include <stdio.h>\nint main(void) { return 0; }'),
          CPP: draft('CPP', '#include <iostream>\nint main() { return 0; }'),
        },
        study: {
          version: 'v1', work: 'ACTIVE', favorite: false, notes: '', personalLevel: null,
          reviewAt: null, inputScheme: null, classification: null, privateStatement: '',
        },
        tests: [{
          id: 'test-1', origin: 'PUBLIC', name: 'Muestra', stdin: '1\n306\n', expected: '3\n',
          sourceVersion: 'v-stub', validation: null, validatedFor: null, createdAt: '2026-12-23T10:00:00Z',
        }],
      });
    }
    if (p === `/problems/${problemId}/draft` && method === 'PUT') {
      const body = req.postDataJSON() as { code: string; language: string };
      return fulfill({ version: `v-${Date.now()}`, code: body.code, updatedAt: new Date().toISOString(), language: body.language });
    }
    if (p === `/problems/${problemId}/runs` && method === 'GET') return fulfill([]);
    if (p === `/problems/${problemId}/official` && method === 'GET') return fulfill([]);
    if (p === `/problems/${problemId}/official-links` && method === 'GET') return fulfill([]);
    if (p === `/problems/${problemId}/revisions` && method === 'GET') return fulfill([...revisions.values()]);
    const revMatch = new RegExp(`^/problems/${problemId}/revisions/([^/]+)$`).exec(p);
    if (revMatch && method === 'GET') {
      const rev = revisions.get(revMatch[1]!);
      return rev ? fulfill(rev) : fulfill({ detail: 'No encontrada.' }, 404);
    }
    if (p === `/problems/${problemId}/judge-submissions` && method === 'GET') {
      if (url.searchParams.get('blockingAutoSubmit') === 'true') {
        return fulfill([...intents.values()].filter(i => i.state === 'RECONCILE' && i.observedPhase === 'AUTO_SUBMIT_UNCERTAIN'));
      }
      return fulfill([...intents.values()]);
    }
    if (p === `/problems/${problemId}/judge-submissions` && method === 'POST') {
      prepareCalls += 1;
      await new Promise(r => setTimeout(r, 120));
      const body = req.postDataJSON() as Record<string, unknown>;
      seq += 1;
      const revId = `40000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
      const id = `30000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
      revisions.set(revId, {
        id: revId, code: String(body.code ?? ''), name: 'Envío al juez', kind: 'MANUAL',
        restoredFrom: null, createdAt: new Date().toISOString(), language: 'JAVA',
      });
      const intent = {
        id, generation, judge: 'ACEPTA_EL_RETO', problemId, revisionId: revId,
        language: 'JAVA', codeSha256: shaA, codeBytes: 36,
        sessionId: null, clientOperationId: String(body.clientOperationId),
        channel: String(body.channel ?? 'BRIDGE'), expectedAccount: null,
        state: 'PREPARED', version: 1,
        preparedAt: new Date().toISOString(),
        expiresAt: new Date(Date.now() + 600_000).toISOString(),
        claimedAt: null, observedRemoteId: null, observedChange: 'UNKNOWN',
        observedPhase: body.autoSubmit === true ? 'AUTO_SUBMIT_PREPARED' : null,
        pollCount: 0, nextPollAt: null, pollStartedAt: null, pollExpiresAt: null,
        remoteEvidence: 'NONE', remoteVerdictRaw: null, remoteVerdict: null,
        remoteExecutionMs: null, remoteMemoryKib: null, remoteRanking: null,
        remoteSubmittedAt: null, remoteErrorCode: null, remoteErrorMessage: null,
        confirmOperationId: null, confirmBaseVersion: null, officialResultId: null,
        closedSessionId: null, closeReason: null, updatedAt: new Date().toISOString(),
        sendUrl: `https://aceptaelreto.com/problem/send.php?id=${problemId}`,
        ...(opts.stateOverride ?? {}),
      };
      intents.set(id, intent);
      return fulfill(intent, 201);
    }
    const intentMatch = /^\/judge-submissions\/([^/]+)$/.exec(p);
    if (intentMatch && method === 'GET') {
      chooseGetCalls += 1;
      await new Promise(r => setTimeout(r, 80));
      const found = intents.get(intentMatch[1]!);
      return found ? fulfill(found) : fulfill({ detail: 'No existe.' }, 404);
    }
    const reconcileMatch = /^\/judge-submissions\/([^/]+)\/reconcile$/.exec(p);
    if (reconcileMatch && method === 'POST') {
      const found = intents.get(reconcileMatch[1]!)!;
      const body = req.postDataJSON() as Record<string, unknown>;
      reconcilePayloads.push(body);
      if (body.noSubmission === true) {
        found.state = 'CANCELED';
        found.version = Number(found.version) + 1;
        found.remoteErrorCode = 'no_submission_attested';
        found.remoteErrorMessage = null;
        return fulfill(found);
      }
      return fulfill(found);
    }
    return fulfill(null, 200);
  });

  return {
    intents,
    reconcilePayloads,
    getPrepareCalls: () => prepareCalls,
    getChooseGetCalls: () => chooseGetCalls,
  };
}

async function countNestedLiveRegions(page: Page): Promise<number> {
  return page.evaluate(() => {
    const lives = [...document.querySelectorAll('[role="status"], [role="alert"], [aria-live="polite"], [aria-live="assertive"]')];
    return lives.filter(el => lives.some(other => other !== el && other.contains(el))).length;
  });
}

test('H-10 + live regions anidadas + ui.tsx aria-hidden', async ({ page }) => {
  await page.addInitScript(() => {
    window.open = () => null;
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: async () => {} },
    });
  });
  const state = await installMocks(page, {
    stateOverride: {
      state: 'CANDIDATE',
      observedRemoteId: '99123',
      observedPhase: 'PAGE_VERDICT_OBSERVED',
      remoteEvidence: 'OBSERVED_ID',
      remoteVerdictRaw: 'AC',
      remoteVerdict: 'AC',
    },
  });
  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Enviar al juez' }).click();
  await expect.poll(() => state.intents.size).toBe(1);
  await expect(page.getByText(/Veredicto observado en la página/)).toBeVisible();

  // 0 live regions anidadas antes de copiar
  expect(await countNestedLiveRegions(page), '0 live regions anidadas en banner PAGE_VERDICT_OBSERVED').toBe(0);

  // H-10: copiar código muestra status transitorio SIN ocultar el banner persistente ni sus acciones
  await page.getByRole('button', { name: /Copiar código/ }).click();
  await expect(page.getByText(/Código.*copiad/i)).toBeVisible();
  await expect(page.getByText(/Veredicto observado en la página/)).toBeVisible();
  await expect(page.getByText('Envío #99123', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Confirmar resultado' })).toBeVisible();
  expect(await countNestedLiveRegions(page), '0 live regions anidadas tras status transitorio').toBe(0);

  // Iconos decorativos de Notice/Chip/External/ProblemLink en ui.tsx deben tener aria-hidden="true"
  const unhiddenSvgs = await page.evaluate(() => {
    const selectors = '.notice > svg, .chip > svg, .inline-link > svg, .empty > svg, .pagination svg';
    return [...document.querySelectorAll(selectors)].filter(svg => svg.getAttribute('aria-hidden') !== 'true').length;
  });
  expect(unhiddenSvgs, 'Todos los SVG decorativos de ui.tsx deben tener aria-hidden="true"').toBe(0);
});

test('window.confirm reemplazado + foco + code-diff (dialog y plantilla) + guards síncronos prepare/choose', async ({ page }) => {
  let windowOpenCalls = 0;
  await page.addInitScript(() => {
    (window as unknown as { __openCount: number }).__openCount = 0;
    window.open = () => { (window as unknown as { __openCount: number }).__openCount += 1; return null; };
    window.confirm = () => { throw new Error('window.confirm está prohibido (PR D)'); };
  });
  const state = await installMocks(page, {
    autoSubmit: false,
    backgroundTab: false,
    stateOverride: {
      state: 'RECONCILE',
      observedPhase: 'AUTO_SUBMIT_UNCERTAIN',
      remoteErrorCode: 'CODE_DESYNC_ON_SUBMIT',
      remoteErrorMessage: 'Incertidumbre simulada',
    },
  });
  await page.goto(`/#/reto/${problemId}`);

  // Doble clic síncrono sobre prepare('D_PLUS') dispara solo 1 POST y 1 window.open
  const sendBtn = page.getByRole('button', { name: 'Enviar al juez', exact: true });
  await sendBtn.evaluate((el) => {
    (el as HTMLButtonElement).click();
    (el as HTMLButtonElement).click();
  });
  await expect.poll(() => state.intents.size).toBe(1);
  expect(state.getPrepareCalls(), 'prepare() debe ignorar doble clic síncrono').toBe(1);
  windowOpenCalls = await page.evaluate(() => (window as unknown as { __openCount: number }).__openCount);
  expect(windowOpenCalls, 'prepare() debe llamar window.open una sola vez').toBe(1);

  // Doble clic síncrono sobre choose() dispara solo 1 GET
  const reconcileBtn = page.getByRole('button', { name: 'Conciliar envío' });
  await reconcileBtn.evaluate((el) => {
    (el as HTMLButtonElement).click();
    (el as HTMLButtonElement).click();
  });
  const dlg = page.locator('dialog.practice-dialog');
  await expect(dlg).toBeVisible();
  expect(state.getChooseGetCalls(), 'choose() debe ignorar doble clic síncrono').toBe(1);

  // <pre class="code-diff"> dentro del diálogo con tabindex=0, role=region, nombre accesible y foco real
  const codeDiff = dlg.locator('pre.code-diff');
  await expect(codeDiff).toBeVisible();
  await expect(codeDiff).toHaveAttribute('tabindex', '0');
  await expect(codeDiff).toHaveAttribute('role', 'region');
  const label = await codeDiff.getAttribute('aria-label');
  expect((label ?? '').trim().length).toBeGreaterThan(8);
  await codeDiff.focus();
  await expect(codeDiff).toBeFocused();

  // Confirmación en-app sin window.confirm, con cancelación y envío real { noSubmission: true }
  const notSentBtn = dlg.getByRole('button', { name: 'He comprobado que no se envió' });
  await notSentBtn.click();
  const confirmNoSub = dlg.getByRole('button', { name: 'Confirmar que no se envió' });
  const cancelNoSub = dlg.getByRole('button', { name: 'Volver' });
  await expect(confirmNoSub).toBeVisible();
  await expect(cancelNoSub).toBeFocused();
  await cancelNoSub.click();
  await expect(notSentBtn).toBeFocused();
  await notSentBtn.click();
  await confirmNoSub.click();
  await expect(dlg).not.toBeVisible();
  expect(state.reconcilePayloads.at(-1)?.noSubmission).toBe(true);
});

test('JudgeSettings: countdown fuera de aria-live + reflow 320px', async ({ page }) => {
  await installMocks(page, { paired: true });
  await page.goto('/#/ajustes');
  await page.getByLabel('ID de la extensión instalada (32 letras a–p)').fill(EXT_ID);
  await page.getByRole('button', { name: /Generar código de emparejamiento/i }).click();
  await expect(page.getByText(/ABCD-EFGH-1234/)).toBeVisible();

  const countdownInLive = await page.evaluate(() => {
    const notice = [...document.querySelectorAll('.notice')].find(n => n.textContent?.includes('ABCD-EFGH-1234'));
    if (!notice) return { found: false, inLive: true };
    const timer = notice.querySelector('strong.tabular');
    if (!timer) return { found: false, inLive: true };
    let node: Element | null = timer;
    while (node) {
      if (node.getAttribute('aria-live') === 'off') return { found: true, inLive: false };
      if (node.getAttribute('aria-live') === 'polite' || node.getAttribute('aria-live') === 'assertive' || node.getAttribute('role') === 'status' || node.getAttribute('role') === 'alert') {
        return { found: true, inLive: true };
      }
      node = node.parentElement;
    }
    return { found: true, inLive: false };
  });
  expect(countdownInLive).toEqual({ found: true, inLive: false });

  await page.setViewportSize({ width: 320, height: 640 });
  const settingsOverflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(settingsOverflow, 'Reflow 320px en /#/ajustes sin overflow horizontal').toBe(0);
});

test('H-15 (WCAG 1.4.11) contraste borde .button >= 3:1 en claro/oscuro + reflow 320px reto + popup.html', async ({ page }) => {
  await installMocks(page);
  await page.goto(`/#/reto/${problemId}`);
  const sendBtn = page.getByRole('button', { name: 'Enviar al juez' });
  await expect(sendBtn).toBeVisible();

  for (const theme of ['light', 'dark'] as const) {
    await page.evaluate((t) => { document.documentElement.dataset.theme = t; }, theme);
    const { border, outerBg } = await page.evaluate(() => {
      const btn = [...document.querySelectorAll('button.button')].find(el => !el.classList.contains('primary') && !el.classList.contains('danger'))!;
      const bs = getComputedStyle(btn);
      let bg = 'rgba(0, 0, 0, 0)';
      let node: Element | null = btn.parentElement;
      while (node) {
        const c = getComputedStyle(node).backgroundColor;
        if (c && !c.endsWith(', 0)') && c !== 'transparent') { bg = c; break; }
        node = node.parentElement;
      }
      return { border: bs.borderTopColor, outerBg: bg };
    });
    const ratio = contrastRatio(border, outerBg);
    expect(ratio, `Contraste borde .button en ${theme} (${border} vs ${outerBg}) >= 3:1`).toBeGreaterThanOrEqual(3);
  }

  await page.setViewportSize({ width: 320, height: 640 });
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow, 'Reflow 320px en /#/reto/:id sin overflow horizontal').toBe(0);

  const popupHtml = await readFile(resolve(process.cwd(), '../extension/popup.html'), 'utf8');
  expect(popupHtml).not.toContain('La extensión nunca pulsa Enviar por ti.');
});
