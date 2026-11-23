import { expect, test } from '@playwright/test';
import { readFileSync, writeFileSync } from 'node:fs';

const passwords = JSON.parse(readFileSync(new URL('../../.secrets/demo-users.json', import.meta.url), 'utf8')) as Record<string, string>;
test('mapped CSV rejects source-cell errors then applies and replays exactly once', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('button', { name: 'My bookings / Sign in' }).click();
  await page.getByLabel('Username', { exact: true }).fill('admin');
  await page.getByLabel('Password', { exact: true }).fill(passwords.admin);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  const adminWorkspace = page.getByRole('region', { name: 'Administration workspace' });
  await page.getByLabel('Map source columns').check();
  const columns = { code: 'Identifier', name: 'Label', type: 'Kind', location: 'Place', capacity: 'Seats' };
  for (const [field, header] of Object.entries(columns)) await page.getByLabel('Source column for ' + field).fill(header);
  const header = 'Seats,Label,Identifier,Kind,Place,Ignored\n';
  await page.getByLabel('Resource CSV', { exact: true }).fill(header + '0,Invalid,ROOM-CSV-INVALID,ROOM,East,ignored');
  await page.getByRole('button', { name: 'Preview CSV' }).click();
  const preview = page.getByRole('region', { name: 'Import preview' });
  await expect(preview).toContainText('1 input · 0 accepted · 1 rejected');
  await expect(preview).toContainText('Row 2: Capacity');
  await expect(preview).toContainText('(Column: Seats)');
  await expect(preview.getByRole('button', { name: 'Confirm import' })).toBeDisabled();
  const csv = header + '12,"Mapped, studio",ROOM-CSV-MAPPED,ROOM,East,ignored\n1,Mapped camera,KIT-CSV-MAPPED,EQUIPMENT,Desk,ignored';
  await page.getByLabel('Resource CSV', { exact: true }).fill(csv);
  await page.getByRole('button', { name: 'Preview CSV' }).click();
  await expect(preview).toContainText('2 input · 2 accepted · 0 rejected');
  await expect(preview).toContainText('Mapped, studio');
  await expect(preview).toContainText('capacity ← Seats');
  await preview.getByRole('button', { name: 'Confirm import' }).click();
  await expect(adminWorkspace.getByRole('status')).toContainText('2 resources inserted');
  await preview.getByRole('button', { name: 'Retry applied import' }).click();
  await expect(adminWorkspace.getByRole('status')).toContainText('no duplicate resources');
  const resources = await (await page.request.get('/api/resources')).json();
  expect(resources.filter((r: { code: string }) => r.code === 'ROOM-CSV-MAPPED')).toHaveLength(1);
  expect(resources.filter((r: { code: string }) => r.code === 'KIT-CSV-MAPPED')).toHaveLength(1);
  expect(resources.some((r: { code: string }) => r.code === 'ROOM-CSV-INVALID')).toBe(false);
  await page.setViewportSize({ width: 1440, height: 1100 });
  await page.screenshot({ path: 'test-results/csv-mapping.png', fullPage: true });
  await page.getByLabel('Source column for capacity').fill('Count');
  await expect(preview).toHaveCount(0);
  writeFileSync('test-results/csv-mapping.json', JSON.stringify({
    status: 'passed', integration: 'Actual React/Spring/PostgreSQL; no API/browser mocks',
    columns, input: 2, accepted: 2, rejected: 0, inserted: 2,
    invalidSourceCellDenied: true, replayCreatedNoDuplicates: true, editedMappingInvalidatedPreview: true
  }, null, 2));
});
