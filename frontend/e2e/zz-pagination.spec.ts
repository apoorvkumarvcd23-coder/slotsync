import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import { readFileSync, writeFileSync } from 'node:fs';

const passwords = JSON.parse(readFileSync(new URL('../../.secrets/demo-users.json', import.meta.url), 'utf8')) as Record<string, string>;
async function loginApi(client: APIRequestContext, username: string) {
  const token = await (await client.get('/api/session')).json();
  expect((await client.post('/api/login', { form: { username, password: passwords[username] }, headers: { [token.csrfHeader]: token.csrfToken } })).status()).toBe(204);
  const session = await (await client.get('/api/session')).json();
  return { [session.csrfHeader]: session.csrfToken };
}
async function login(page: Page, username: string) {
  await page.goto('/');
  await page.getByRole('button', { name: 'My bookings / Sign in' }).click();
  await page.getByLabel('Username', { exact: true }).fill(username);
  await page.getByLabel('Password', { exact: true }).fill(passwords[username]);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByText('Signed in as', { exact: false })).toContainText(username);
}

test('bounded catalogue, own bookings and approval pages use real actor-scoped queries', async ({ browser, playwright, baseURL }) => {
  test.setTimeout(120000);
  const admin = await playwright.request.newContext({ baseURL });
  const owner = await playwright.request.newContext({ baseURL });
  const stranger = await playwright.request.newContext({ baseURL });
  const contexts = await Promise.all(['requester', 'approver'].map(() => browser.newContext({ baseURL })));
  const [page, approverPage] = await Promise.all(contexts.map(context => context.newPage()));
  const adminHeaders = await loginApi(admin, 'admin');
  const ownerHeaders = await loginApi(owner, 'requester');
  const strangerHeaders = await loginApi(stranger, 'requester2');
  const originalPolicy = await (await admin.get('/api/admin/policy')).json();
  const owned: string[] = []; const foreign: string[] = [];
  const tag = 'Pagination ' + crypto.randomUUID().slice(0, 8).toUpperCase();
  try {
    expect((await admin.post('/api/admin/policy', { headers: adminHeaders, data: {
      expectedVersion: originalPolicy.version, maxDurationMinutes: 60, approvalRequired: true,
      horizonDays: 365, openingDays: [1, 2, 3, 4, 5, 6, 7], opensAt: '00:00', closesAt: '24:00',
    } })).status()).toBe(200);
    const csv = 'code,name,type,location,capacity\n' + Array.from({ length: 30 }, (_, n) =>
      `ZZPAGE-${tag.slice(-8)}-${String(n).padStart(2, '0')},${tag} ${n},ROOM,Synthetic pagination lab,1`).join('\n');
    const preview = await (await admin.post('/api/admin/imports/preview', { headers: adminHeaders, data: { csv } })).json();
    expect(preview.valid).toBe(true);
    expect((await admin.post('/api/admin/imports/' + preview.id + '/apply', { headers: adminHeaders })).status()).toBe(200);
    const resources = await (await owner.get('/api/resources', { params: { q: tag, limit: '100' } })).json() as { id: string; name: string }[];
    expect(resources).toHaveLength(30);
    const start = new Date(Date.now() + 10 * 86400000); start.setUTCHours(10, 0, 0, 0);
    const times = { startsAt: start.toISOString(), endsAt: new Date(start.getTime() + 1800000).toISOString() };
    for (const resource of resources.slice(0, 25)) {
      const result = await owner.post('/api/bookings', { headers: { ...ownerHeaders, 'Idempotency-Key': crypto.randomUUID() }, data: { resourceId: resource.id, ...times } });
      expect(result.status()).toBe(201); owned.push((await result.json()).id);
    }
    const result = await stranger.post('/api/bookings', { headers: { ...strangerHeaders, 'Idempotency-Key': crypto.randomUUID() }, data: { resourceId: resources[25].id, ...times } });
    expect(result.status()).toBe(201); foreign.push((await result.json()).id);
    const first = await owner.get('/api/bookings', { params: { q: tag, limit: '20' } });
    expect(await first.json()).toHaveLength(20);
    expect((await stranger.get('/api/bookings', { params: { q: tag, limit: '20', after: first.headers()['x-next-cursor'] } })).status()).toBe(400);
    expect((await owner.get('/api/approvals')).status()).toBe(403);
    await login(page, 'requester');
    const catalogue = page.locator('.catalogue');
    await page.getByLabel('Catalogue search').fill(tag);
    await page.getByRole('button', { name: 'Search resources', exact: true }).click();
    await expect(catalogue.locator('.resource-card')).toHaveCount(20);
    await expect(catalogue.locator('.resource-card').first()).toContainText(tag);
    await catalogue.getByRole('button', { name: 'Next page' }).click();
    await expect(catalogue.locator('.resource-card')).toHaveCount(10);
    await catalogue.getByRole('button', { name: 'Previous page' }).click();
    await expect(catalogue.locator('.resource-card')).toHaveCount(20);
    const bookings = page.getByRole('region', { name: 'Your bookings' });
    await page.getByLabel('Find a booked resource').fill(tag);
    await page.getByRole('button', { name: 'Filter bookings' }).click();
    await expect(bookings.locator('.booking-row')).toHaveCount(20);
    await bookings.getByRole('button', { name: 'Next page' }).click();
    await expect(bookings.locator('.booking-row')).toHaveCount(5);
    await page.getByLabel('Booking status', { exact: true }).selectOption('CANCELLED');
    await page.getByRole('button', { name: 'Filter bookings' }).click();
    await expect(bookings.locator('.booking-row')).toHaveCount(0);
    await expect(bookings.getByText('Page 1')).toBeVisible();
    expect((await owner.post('/api/bookings/' + owned[0] + '/cancel', { headers: ownerHeaders })).status()).toBe(200);
    await page.getByRole('button', { name: 'Refresh bookings' }).click();
    await expect(bookings.locator('.booking-row')).toHaveCount(1);
    await expect(bookings.getByText('CANCELLED', { exact: true })).toBeVisible();
    await login(approverPage, 'approver');
    const approvals = approverPage.getByRole('region', { name: 'Approval workspace' });
    await approverPage.getByLabel('Approval resource search').fill(tag);
    await approverPage.getByRole('button', { name: 'Filter approvals' }).click();
    await expect(approvals.locator('.booking-row')).toHaveCount(20);
    await approvals.getByRole('button', { name: 'Next page' }).click();
    await expect(approvals.locator('.booking-row')).toHaveCount(5);
    const ownRows = await (await owner.get('/api/bookings', { params: { q: tag, limit: '100' } })).json() as { id: string }[];
    expect(ownRows.map(row => row.id).sort()).toEqual([...owned].sort());
    const foreignRows = await (await stranger.get('/api/bookings', { params: { q: tag, limit: '100' } })).json() as { id: string }[];
    expect(foreignRows.map(row => row.id)).toEqual(foreign);
    await page.screenshot({ path: 'test-results/pagination-requester.png', fullPage: true });
    await approverPage.screenshot({ path: 'test-results/pagination-approver.png', fullPage: true });
    writeFileSync('test-results/pagination.json', JSON.stringify({ status: 'passed', resources: 30, ownBookings: 25,
      strangerBookings: 1, pageSize: 20, tiedStarts: true, actorCursorDenied: true, requesterApprovalDenied: true,
      cataloguePages: [20, 10], bookingPages: [20, 5], approvalPages: [20, 5],
      filterResetsPage: true, mutationRefreshUsesServerFilters: true, noForeignBookingsReturned: true,
      integration: 'Actual React/Spring/PostgreSQL and separate cookie sessions; no HTTP or database mocks' }, null, 2));
  } finally {
    for (const id of owned) await owner.post('/api/bookings/' + id + '/cancel', { headers: ownerHeaders });
    for (const id of foreign) await stranger.post('/api/bookings/' + id + '/cancel', { headers: strangerHeaders });
    const current = await (await admin.get('/api/admin/policy')).json();
    const { version: _version, ...settings } = originalPolicy;
    expect((await admin.post('/api/admin/policy', { headers: adminHeaders, data: { ...settings, expectedVersion: current.version } })).status()).toBe(200);
    for (const context of contexts) await context.close();
    await admin.dispose(); await owner.dispose(); await stranger.dispose();
  }
});
