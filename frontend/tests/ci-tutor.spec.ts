import { expect, test } from '@playwright/test';

test('la pista local conserva el editor y la ayuda avanzada requiere proveedor', async ({ page }) => {
  await page.goto('/#/reto/149');
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toBeVisible();
  const original = await editor.innerText();
  await page.getByText('Tutor de práctica', { exact: true }).click();
  const ask = page.getByRole('button', { name: 'Dame una pista', exact: true });
  await ask.click();
  await expect(page.getByText(/guía por reglas · Nivel 1/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Aplicar al editor' })).toHaveCount(0);
  await expect(editor).toHaveText(original, { useInnerText: true });
  await page.getByRole('combobox', { name: 'Nivel de ayuda' }).selectOption('3');
  await expect(page.getByText(/Las pistas iniciales funcionan sin IA/)).toBeVisible();
  await expect(ask).toBeDisabled();
});

test('configura NVIDIA sin exponer la clave y rechaza el consentimiento anterior', async ({ page }) => {
  const key = 'clave-sintetica-sin-acceso';
  const model = 'nvidia/modelo-de-prueba';
  await page.goto('/#/ajustes');
  const panel = page.getByRole('region', { name: 'Tutor y privacidad' });
  const provider = panel.getByRole('combobox', { name: 'Proveedor', exact: true });
  await expect(provider).toBeVisible();
  const workspace = await (await page.request.get('/api/v1/workspace')).json();
  const headers = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': workspace.generation };
  const service = async () => (await (await page.request.get('/api/v1/services')).json()).ai;
  const initial = await service();
  try {
    await provider.selectOption('NVIDIA');
    await panel.getByLabel('Identificador del modelo').fill(model);
    await panel.getByLabel('Clave API').fill(key);
    await panel.getByRole('button', { name: 'Guardar proveedor temporal' }).click();
    await expect(panel.getByText('Proveedor temporal guardado.')).toBeVisible();
    await expect(panel.getByLabel('Clave API')).toBeEmpty();
    const saved = await service();
    expect(saved).toMatchObject({ configured: true, model, temporary: true,
      destination: 'https://integrate.api.nvidia.com/v1' });
    expect(saved.version).not.toBe(initial.version);
    expect(JSON.stringify(saved)).not.toContain(key);
    expect(await (await page.request.get('/api/v1/backup')).text()).not.toContain(key);

    const mutate = await page.request.put('/api/v1/tutor/provider', {
      headers, data: { version: initial.version, source: 'NVIDIA', model, apiKey: key },
    });
    expect(mutate.status()).toBe(409);

    const permit = panel.getByRole('checkbox', { name: 'Permitir solicitudes al proveedor después de confirmarlas' });
    await permit.click();
    await expect(permit).toBeChecked();
    await expect(panel.getByText('Preferencia de IA guardada.')).toBeVisible();
    const stale = await page.request.post('/api/v1/problems/149/tutor', {
      headers, data: { action: 'REVIEW', level: 3, instructions: '', send: true,
        code: 'class solution {}', language: 'JAVA', providerVersion: initial.version },
    });
    expect(stale.status()).toBe(409);
    expect(await stale.json()).toMatchObject({ code: 'proveedor_cambiado' });

    await permit.click();
    await expect(permit).not.toBeChecked();
    await expect(panel.getByText('Preferencia de IA guardada.')).toBeVisible();
    await panel.getByRole('button', { name: 'Quitar proveedor temporal' }).click();
    await expect(panel.getByText('Proveedor temporal retirado.')).toBeVisible();
    expect(await service()).toMatchObject({ configured: initial.configured, temporary: false });
  } finally {
    const current = await service();
    if (current.temporary) {
      await page.request.delete(`/api/v1/tutor/provider?version=${current.version}`, { headers });
    }
    const prefs = await (await page.request.get('/api/v1/workspace')).json();
    if (prefs.preferences.allowAi !== workspace.preferences.allowAi) {
      await page.request.put('/api/v1/workspace/preferences', {
        headers: { ...headers, 'X-RetoLab-Preferences-Version': prefs.preferencesVersion },
        data: { ...prefs.preferences, allowAi: workspace.preferences.allowAi },
      });
    }
  }
});
