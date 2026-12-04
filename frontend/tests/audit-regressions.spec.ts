import { expect, test } from '@playwright/test';
import type { Workspace } from '../src/types';

test('conserva los cambios de Notas al consultar el enunciado y el historial', async ({ page }) => {
  await page.goto('/#/reto/116');
  const notesButton = page.getByRole('button', { name: 'Notas', exact: true });
  const notes = page.getByRole('textbox', { name: 'Notas, razonamiento y errores' });
  await notesButton.click();
  const text = `Nota de verificación ${Date.now()}`;
  await notes.fill(text);
  await expect(page.getByText('Cambios sin guardar.')).toBeVisible();
  await page.getByRole('button', { name: 'Enunciado', exact: true }).click();
  await expect(notes).toBeHidden();
  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  await notesButton.click();
  await expect(notes).toHaveValue(text);
  await page.getByRole('button', { name: 'Guardar ficha personal' }).click();
  await expect(page.getByText('Ficha personal guardada.')).toBeVisible();
  await page.reload();
  await notesButton.click();
  await expect(notes).toHaveValue(text);
});

test('cierra el repaso con el código y lenguaje de su editor', async ({ page }) => {
  const problem = 217;
  const workspace: Workspace = await (await page.request.get('/api/v1/workspace')).json();
  const headers = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': workspace.generation };
  const draftPath = `/api/v1/problems/${problem}/draft?language=C`;
  const { version } = await (await page.request.get(draftPath)).json();
  const ordinary = await page.request.put(draftPath, {
    headers, data: { version, code: 'int main(void) { return 0; }', language: 'C' },
  });
  expect(ordinary.ok()).toBe(true);

  await page.goto('/#/plan');
  await page.getByRole('spinbutton', { name: 'ID del reto' }).fill(String(problem));
  await page.getByRole('checkbox', { name: /Empezar como repaso/ }).check();
  const started = page.waitForResponse(response => response.url().endsWith('/api/v1/sessions')
    && response.request().method() === 'POST' && response.status() === 201);
  await page.getByRole('button', { name: 'Iniciar sesión' }).click();
  const { id } = await (await started).json();
  await expect(page).toHaveURL(new RegExp(`/reto/${problem}\\?repaso=1$`));
  await page.getByRole('combobox', { name: 'Lenguaje' }).selectOption('CPP');
  const code = 'int main() { return 0; } // código del repaso';
  const editor = page.getByRole('textbox', { name: 'Código C++', exact: true });
  await editor.press('Control+End');
  await editor.press('Control+Shift+Home');
  await page.keyboard.insertText(code);

  const finishPath = `/api/v1/sessions/${id}`;
  const withoutCode = await page.request.put(finishPath, {
    headers, data: { reflection: '', autonomous: false, scheduleReview: false },
  });
  expect(withoutCode.status()).toBe(400);

  await page.goto('/#/plan');
  await expect(page.getByRole('link', { name: 'Volver al editor del repaso' })).toBeVisible();
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);
  await page.goto(`/#/reto/${problem}`);
  await expect(page.getByRole('link', { name: 'Volver al editor del repaso' })).toBeVisible();
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);
  await page.getByRole('link', { name: 'Volver al editor del repaso' }).click();
  await expect(editor).toContainText(code);
  await page.getByText('Terminar sesión y reflexionar').click();
  await page.getByRole('checkbox', { name: 'Programar el próximo repaso' }).uncheck();
  const finished = page.waitForResponse(response => response.url().endsWith(finishPath)
    && response.request().method() === 'PUT' && response.ok());
  await page.getByRole('button', { name: 'Cerrar sesión' }).click();
  const { revisionId } = await (await finished).json();
  const revision = await page.request.get(`/api/v1/problems/${problem}/revisions/${revisionId}`);
  expect(revision.ok()).toBe(true);
  expect(await revision.json()).toMatchObject({ language: 'CPP', code });
});

test('rechaza un plan obsoleto y conserva el cambio de la otra pestaña', async ({ page, context }) => {
  const second = await context.newPage();
  await Promise.all([page.goto('/#/plan'), second.goto('/#/plan')]);
  const goal = `Objetivo guardado ${Date.now()}`;
  await page.getByRole('textbox', { name: 'Objetivo' }).fill(goal);
  const minutes = second.getByRole('spinbutton', { name: 'Minutos por sesión' });
  await minutes.fill('43');
  await page.getByRole('button', { name: 'Guardar plan' }).click();
  await expect(page.getByText('Plan guardado.')).toBeVisible();
  await second.getByRole('button', { name: 'Guardar plan' }).click();
  await expect(second.getByText(/Las preferencias cambiaron en otra pestaña/)).toBeVisible();
  await expect(minutes).toHaveValue('43');
  await second.reload();
  await expect(second.getByRole('textbox', { name: 'Objetivo' })).toHaveValue(goal);
  await minutes.fill('44');
  await second.getByRole('button', { name: 'Guardar plan' }).click();
  await expect(second.getByText('Plan guardado.')).toBeVisible();
  const saved = await (await second.request.get('/api/v1/workspace')).json();
  expect(saved.preferences).toMatchObject({ goal, minutes: 44 });
});

test('una escritura obsoleta no vuelve a autorizar al proveedor de IA', async ({ request }) => {
  const path = '/api/v1/workspace/preferences';
  const workspace: Workspace = await (await request.get('/api/v1/workspace')).json();
  const headers = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': workspace.generation };
  const versionHeader = 'X-RetoLab-Preferences-Version';
  const unversioned = await request.put(path, { headers, data: workspace.preferences });
  expect(unversioned.status()).toBe(428);

  const enabled = await request.put(path, {
    headers: { ...headers, [versionHeader]: workspace.preferencesVersion },
    data: { ...workspace.preferences, allowAi: true },
  });
  expect(enabled.ok()).toBe(true);
  const previous: Workspace = await enabled.json();
  const fromSameVersion = { ...headers, [versionHeader]: previous.preferencesVersion };
  const revoked = await request.put(path, {
    headers: fromSameVersion, data: { ...previous.preferences, allowAi: false },
  });
  expect(revoked.ok()).toBe(true);
  const stale = await request.put(path, {
    headers: fromSameVersion, data: { ...previous.preferences, goal: 'Cambio desde otra pestaña' },
  });
  expect(stale.status()).toBe(409);
  expect(await stale.json()).toMatchObject({ code: 'preferencias_en_conflicto' });
  const saved = await (await request.get('/api/v1/workspace')).json();
  expect(saved.preferences).toMatchObject({ allowAi: false, goal: workspace.preferences.goal });
});
