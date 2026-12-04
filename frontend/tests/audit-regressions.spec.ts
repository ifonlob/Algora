import { expect, test } from '@playwright/test';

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
