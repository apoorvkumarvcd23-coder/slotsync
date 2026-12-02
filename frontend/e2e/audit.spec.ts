import { expect, test } from '@playwright/test';
import { readFileSync, writeFileSync } from 'node:fs';
const passwords = JSON.parse(readFileSync(new URL('../../.secrets/demo-users.json', import.meta.url), 'utf8')) as Record<string, string>;

test('admin downloads structured policy diffs while requester and anonymous exports are denied', async ({ page, browser, baseURL }) => {
  await page.goto('/');
  await page.getByRole('button', { name: 'My bookings / Sign in' }).click();
  await page.getByLabel('Username', { exact: true }).fill('admin');
  await page.getByLabel('Password', { exact: true }).fill(passwords.admin);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByText('Signed in as', { exact: false })).toContainText('admin');
  const original = await (await page.request.get('/api/admin/policy')).json();
  const session = await (await page.request.get('/api/session')).json();
  const { version: _version, ...settings } = original;
  const changed = await page.request.post('/api/admin/policy', { data: { ...settings, expectedVersion: original.version,
    maxDurationMinutes: original.maxDurationMinutes === 180 ? 240 : 180 }, headers: { [session.csrfHeader]: session.csrfToken } });
  expect(changed.status()).toBe(200);
  const saved = await changed.json();
  try {
    const pending = page.waitForEvent('download');
    await page.getByRole('link', { name: 'Download audit JSON' }).click();
    const download = await pending;
    expect(download.suggestedFilename()).toBe('slotsync-audit.json');
    const text = readFileSync((await download.path())!, 'utf8');
    const report = JSON.parse(text);
    expect(report.schemaVersion).toBe(1);
    expect(report.returned).toBe(report.events.length);
    expect(report.limit).toBe(1000);
    const event = report.events.find((e: { action: string; entityId: string }) => e.action === 'POLICY_CHANGED' && e.entityId === String(saved.version));
    expect(event.details.before).toEqual(original);
    expect(event.details.after).toEqual(saved);
    expect(event.details.changes.maxDurationMinutes).toEqual({ from: original.maxDurationMinutes, to: saved.maxDurationMinutes });
    expect(text).not.toContain(passwords.admin);
    expect(text).not.toContain(session.csrfToken);
    const scoped = await (await page.request.get('/api/admin/audit/export?entityId=' + saved.version + '&limit=1')).json();
    expect(scoped.returned).toBe(1);
    expect(scoped.truncated).toBe(false);
    expect(scoped.events[0]).toEqual(event);
    const other = await browser.newContext({ baseURL });
    let requesterDenied = false, anonymousDenied = false;
    try {
      anonymousDenied = (await other.request.get('/api/admin/audit/export')).status() === 401;
      const csrf = await (await other.request.get('/api/session')).json();
      expect((await other.request.post('/api/login', { form: { username: 'requester', password: passwords.requester }, headers: { [csrf.csrfHeader]: csrf.csrfToken } })).status()).toBe(204);
      requesterDenied = (await other.request.get('/api/admin/audit/export')).status() === 403;
      expect(requesterDenied && anonymousDenied).toBe(true);
    } finally { await other.close(); }
    await page.getByRole('region', { name: 'Audit history' }).screenshot({ path: 'test-results/audit-export.png' });
    writeFileSync('test-results/audit-export.json', JSON.stringify({ status: 'passed', schemaVersion: report.schemaVersion,
      returned: report.returned, limit: report.limit, truncated: report.truncated,
      policyEntity: event.entityId, before: event.details.before, after: event.details.after, changes: event.details.changes,
      entityFilterMatched: true, requesterDenied, anonymousDenied, credentialsExcluded: true,
      limits: 'Bounded latest events; generatedAt is not a cross-request snapshot or complete-history export.' }, null, 2));
  } finally {
    const latest = await (await page.request.get('/api/admin/policy')).json();
    expect((await page.request.post('/api/admin/policy', { data: { ...settings, expectedVersion: latest.version },
      headers: { [session.csrfHeader]: session.csrfToken } })).status()).toBe(200);
  }
});
