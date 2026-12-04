import { expect, test } from '@playwright/test';

test('combina búsquedas y filtros del catálogo y permite limpiarlos', async ({ page }) => {
  await page.goto('/#/catalogo');
  const search = page.getByRole('textbox', { name: 'Buscar por ID o título' });
  const volume = page.getByRole('combobox', { name: 'Volumen', exact: true });
  const concept = page.getByRole('combobox', { name: 'Concepto', exact: true });
  const level = page.getByRole('combobox', { name: 'Dificultad', exact: true });
  const problem = page.getByRole('link', { name: /#595.*En qué volumen/ });
  const empty = page.getByRole('heading', { name: 'No hay retos para esta búsqueda' });

  await search.fill('#595');
  await expect(problem).toBeVisible();
  await expect(page.getByText('1 reto en esta página')).toBeVisible();
  await search.fill('en   que volumen');
  await expect(problem).toBeVisible();
  await volume.selectOption('5');
  await concept.selectOption('Bucles');
  await level.selectOption('1');
  await expect(problem).toBeVisible();

  await level.selectOption('2');
  await expect(empty).toBeVisible();
  await page.getByRole('button', { name: 'Limpiar filtros' }).click();
  await expect(search).toHaveValue('');
  await expect(volume).toHaveValue('');
  await expect(concept).toHaveValue('');
  await expect(level).toHaveValue('');
  await expect(page.getByRole('link', { name: /#116.*Hola mundo/ })).toBeVisible();
});

test('conserva los filtros de una ruta al volver desde el editor', async ({ page }) => {
  await page.goto('/#/catalogo?tema=Bucles');
  const volume = page.getByRole('combobox', { name: 'Volumen', exact: true });
  const level = page.getByRole('combobox', { name: 'Dificultad', exact: true });
  const search = page.getByRole('textbox', { name: 'Buscar por ID o título' });

  await volume.selectOption('5');
  await level.selectOption('1');
  await search.fill('#595 ¿En qué volumen?');
  await page.getByRole('link', { name: /#595.*En qué volumen/ }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(/En qué volumen/);
  await page.getByRole('main').getByRole('link', { name: 'Catálogo', exact: true }).click();

  await expect(page).toHaveURL(/#\/catalogo\?tema=Bucles$/);
  await expect(page.getByRole('combobox', { name: 'Concepto', exact: true })).toHaveValue('Bucles');
  await expect(volume).toHaveValue('5');
  await expect(level).toHaveValue('1');
  await expect(search).toHaveValue('#595 ¿En qué volumen?');
  await expect(page.getByText('1 reto en esta página')).toBeVisible();
});

test('filtra por concepto y nivel un reto fuera de la selección inicial', async ({ page }) => {
  const response = await page.request.get('/api/v1/problems/212');
  expect(response.ok()).toBe(true);
  const { problem } = await response.json();
  expect(problem.starter).toBe(false);
  expect(problem.concepts).toContain('Grafos');
  expect(problem.provisional).toBe(true);

  await page.goto('/#/catalogo');
  await page.getByRole('combobox', { name: 'Volumen', exact: true }).selectOption('2');
  await page.getByRole('combobox', { name: 'Concepto', exact: true }).selectOption('Grafos');
  await page.getByRole('combobox', { name: 'Dificultad', exact: true }).selectOption(String(problem.classification.level));
  const row = page.getByRole('row').filter({ has: page.getByRole('link', { name: /#212.*Operación asfalto/ }) });
  await expect(row.getByText('Provisional', { exact: true })).toBeVisible();
});

test('encuentra un reto sin categoría oficial combinando sus filtros', async ({ page }) => {
  await page.goto('/#/catalogo');
  await page.getByRole('textbox', { name: 'Buscar por ID o título' }).fill('#776');
  await page.getByRole('combobox', { name: 'Volumen', exact: true }).selectOption('7');
  await page.getByRole('combobox', { name: 'Concepto', exact: true }).selectOption('Intervalos');
  const level = page.getByRole('combobox', { name: 'Dificultad', exact: true });
  await level.selectOption('3');

  const problem = page.getByRole('link', { name: /#776.*El timbalero/ });
  await expect(problem).toBeVisible();
  await expect(page.getByRole('row').filter({ has: problem }).getByText('Provisional', { exact: true })).toBeVisible();
  await level.selectOption('4');
  await expect(page.getByRole('heading', { name: 'No hay retos para esta búsqueda' })).toBeVisible();
});
