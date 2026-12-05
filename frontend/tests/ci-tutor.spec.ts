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
