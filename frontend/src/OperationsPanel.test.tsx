import { fireEvent, render, screen, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import OperationsPanel from './OperationsPanel';
const schedule = { horizonDays: 365, openingDays: [1, 2, 3, 4, 5, 6, 7], opensAt: '00:00', closesAt: '24:00' };
const policy = { version: 4, maxDurationMinutes: 60, approvalRequired: true, ...schedule };
const invalid = { id: 'batch-1', valid: false, applied: false, inserted: 0, replayed: false,
  preview: { inputRows: 2, acceptedRows: 1, rejectedRows: 1, rows: [], errors: [{ row: 3, message: 'Duplicate code in this CSV.' }] } };
const ok = (value: unknown) => ({ ok: true, json: async () => value });

describe('operations workspace', () => {
  it('offers a bounded audit JSON download in the administration workspace', async () => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async (url: string) => ok(url.endsWith('/policy') ? policy : [])));
    render(<OperationsPanel role="ADMIN" mutate={vi.fn()} onResourcesChanged={() => {}} />);
    const link = await screen.findByRole('link', { name: 'Download audit JSON' });
    expect(link).toHaveAttribute('href', '/api/admin/audit/export');
    expect(link).toHaveAttribute('download');
    expect(screen.getByRole('region', { name: 'Audit history' })).toHaveTextContent('latest 1,000 events');
  });
  it('submits source mapping, labels source-column errors and invalidates previews after mapping edits', async () => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async (url: string) => ok(url.endsWith('/policy') ? policy : [])));
    const mutate = vi.fn().mockResolvedValue(ok({ ...invalid, preview: { ...invalid.preview,
      columns: { code: 'Identifier', name: 'Label', type: 'Kind', location: 'Place', capacity: 'Seats' },
      errors: [{ row: 3, column: 'Seats', message: 'Capacity must be 1–999999.' }] } }));
    render(<OperationsPanel role="ADMIN" mutate={mutate} onResourcesChanged={() => {}} />);
    fireEvent.click(await screen.findByLabelText('Map source columns'));
    for (const [field, header] of Object.entries({ code: 'Identifier', name: 'Label', type: 'Kind', location: 'Place', capacity: 'Seats' }))
      fireEvent.change(screen.getByLabelText('Source column for ' + field), { target: { value: header } });
    fireEvent.click(screen.getByRole('button', { name: 'Preview CSV' }));
    const preview = await screen.findByRole('region', { name: 'Import preview' });
    expect(preview).toHaveTextContent('Row 3: Capacity must be 1–999999. (Column: Seats)');
    expect(preview).toHaveTextContent('capacity ← Seats');
    expect(JSON.parse(mutate.mock.calls[0][1]).columns.capacity).toBe('Seats');
    fireEvent.change(screen.getByLabelText('Source column for capacity'), { target: { value: 'Count' } });
    expect(screen.queryByRole('region', { name: 'Import preview' })).not.toBeInTheDocument();
    expect(mutate).toHaveBeenCalledTimes(1);
  });
  it('waits for initial policy metadata and preserves the first user edit through a pending save', async () => {
    let finishInitial!: (value: ReturnType<typeof ok>) => void;
    let finishSave!: (value: ReturnType<typeof ok>) => void;
    let loading = true;
    let current = policy;
    const initial = new Promise<ReturnType<typeof ok>>(resolve => { finishInitial = resolve; });
    const pendingSave = new Promise<ReturnType<typeof ok>>(resolve => { finishSave = resolve; });
    vi.stubGlobal('fetch', vi.fn().mockImplementation((url: string) =>
      url.endsWith('/policy') ? (loading ? initial : Promise.resolve(ok(current))) : Promise.resolve(ok([]))));
    const mutate = vi.fn().mockReturnValue(pendingSave);
    render(<OperationsPanel role="ADMIN" mutate={mutate} onResourcesChanged={() => {}} />);
    const minutes = screen.getByLabelText('Maximum duration (minutes)');
    const approval = screen.getByLabelText('Require approval');
    expect(minutes).toBeDisabled();
    expect(approval).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Save policy' })).toBeDisabled();
    loading = false; finishInitial(ok(policy));
    await vi.waitFor(() => expect(minutes).toBeEnabled());
    expect(minutes).toHaveValue(60);
    fireEvent.change(minutes, { target: { value: '30' } });
    fireEvent.click(approval);
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));
    expect(minutes).toBeDisabled();
    expect(approval).toBeDisabled();
    expect(JSON.parse(mutate.mock.calls[0][1])).toEqual({ expectedVersion: 4, maxDurationMinutes: 30, approvalRequired: false, ...schedule });
    current = { version: 5, maxDurationMinutes: 30, approvalRequired: false, ...schedule };
    finishSave(ok(current));
    expect(await screen.findByRole('status')).toHaveTextContent('Policy v5 saved');
    expect(minutes).toHaveValue(30);
    expect(minutes).toBeEnabled();
    expect(approval).not.toBeChecked();
  });

  it('submits weekly hours and horizon and blocks an empty week without losing edits', async () => {
    let current = policy;
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async (url: string) => ok(url.endsWith('/policy') ? current : [])));
    const mutate = vi.fn().mockImplementation(async (_url: string, body: string) => {
      const { expectedVersion, ...changes } = JSON.parse(body);
      current = { ...changes, version: expectedVersion + 1 };
      return ok(current);
    });
    render(<OperationsPanel role="ADMIN" mutate={mutate} onResourcesChanged={() => {}} />);
    await screen.findByText('v4');
    fireEvent.change(screen.getByLabelText('Booking horizon (days)'), { target: { value: '14' } });
    fireEvent.change(screen.getByLabelText('Opening time (UTC)'), { target: { value: '09:00' } });
    fireEvent.change(screen.getByLabelText('Closing time (UTC)'), { target: { value: '17:00' } });
    for (const day of ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday']) fireEvent.click(screen.getByLabelText(day));
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('at least one opening day');
    expect(mutate).not.toHaveBeenCalled();
    fireEvent.click(screen.getByLabelText('Monday'));
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Policy v5 saved');
    expect(JSON.parse(mutate.mock.calls[0][1])).toEqual({ expectedVersion: 4, maxDurationMinutes: 60, approvalRequired: true,
      horizonDays: 14, openingDays: [1], opensAt: '09:00', closesAt: '17:00' });
    expect(screen.getByLabelText('Booking horizon (days)')).toHaveValue(14);
    expect(screen.getByLabelText('Monday')).toBeChecked();
    expect(screen.getByLabelText('Tuesday')).not.toBeChecked();
  });

  it('keeps policy edits visible when a stale save is rejected and refreshes only on request', async () => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async (url: string) => ok(url.endsWith('/policy') ? policy : [])));
    const mutate = vi.fn().mockRejectedValue(new Error('Policy changed. Refresh before saving.'));
    render(<OperationsPanel role="ADMIN" mutate={mutate} onResourcesChanged={() => {}} />);
    const minutes = await screen.findByLabelText('Maximum duration (minutes)');
    await screen.findByText('v4');
    fireEvent.change(minutes, { target: { value: '30' } });
    fireEvent.click(screen.getByLabelText('Require approval'));
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Policy changed');
    expect(minutes).toHaveValue(30);
    expect(JSON.parse(mutate.mock.calls[0][1])).toEqual({ expectedVersion: 4, maxDurationMinutes: 30, approvalRequired: false, ...schedule });
    fireEvent.click(screen.getByRole('button', { name: 'Refresh workspace' }));
    await vi.waitFor(() => expect(minutes).toHaveValue(60));
  });

  it('shows reconciled row errors and cannot apply an invalid batch', async () => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async (url: string) => ok(url.endsWith('/policy') ? policy : [])));
    const mutate = vi.fn().mockResolvedValue(ok(invalid));
    render(<OperationsPanel role="ADMIN" mutate={mutate} onResourcesChanged={() => {}} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Preview CSV' }));
    const preview = await screen.findByRole('region', { name: 'Import preview' });
    expect(preview).toHaveTextContent('2 input · 1 accepted · 1 rejected');
    expect(preview).toHaveTextContent('Row 3: Duplicate code');
    expect(within(preview).getByRole('button', { name: 'Confirm import' })).toBeDisabled();
    expect(mutate).toHaveBeenCalledTimes(1);
    fireEvent.change(screen.getByLabelText('Resource CSV'), { target: { value: 'revised CSV' } });
    expect(screen.queryByRole('region', { name: 'Import preview' })).not.toBeInTheDocument();
  });

  it('a failed decision keeps the pending request visible for refresh/retry', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(ok([{ owner: 'requester', policyVersion: 1,
      booking: { id: 'booking-1', resourceName: 'Cedar studio', startsAt: '2027-01-01T10:00:00Z', endsAt: '2027-01-01T11:00:00Z' } }])));
    const mutate = vi.fn().mockRejectedValue(new Error('Connection lost. Check the service and try again.'));
    render(<OperationsPanel role="APPROVER" mutate={mutate} onResourcesChanged={() => {}} />);
    fireEvent.click(await screen.findByRole('button', { name: /^Approve$/ }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Connection lost');
    expect(screen.getByText('Cedar studio')).toBeVisible();
    expect(mutate).toHaveBeenCalledWith('/api/approvals/booking-1/decision', JSON.stringify({ decision: 'APPROVED' }));
  });
});
