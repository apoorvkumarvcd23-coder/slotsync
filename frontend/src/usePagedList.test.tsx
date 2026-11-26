import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import usePagedList, { PageButtons } from './usePagedList';

const response = (items: unknown, cursor: string | null = null) => ({ ok: true, json: async () => items, headers: { get: () => cursor } });
function View({ actor = 'alice' }: { actor?: string }) {
  const page = usePagedList<{ id: string }>('/api/bookings', true, actor);
  return <><p>{page.items.map(item => item.id).join(',')}</p>{page.error && <p role="alert">{page.error}</p>}
    <button onClick={() => page.filter({ q: 'Atlas room', status: 'CANCELLED' })}>Apply</button>
    <button onClick={page.reload}>Refresh</button><PageButtons {...page} /></>;
}

it('follows server cursors, goes back and resets pages on filter/refresh', async () => {
  const fetch = vi.fn().mockImplementation(async (url: string) => url.includes('after=') ? response([{ id: 'second' }]) : response([{ id: 'first' }], 'cursor_2'));
  vi.stubGlobal('fetch', fetch);
  render(<View />);
  expect(await screen.findByText('first')).toBeVisible();
  fireEvent.click(screen.getByText('Next page'));
  expect(await screen.findByText('second')).toBeVisible();
  expect(screen.getByText('Next page')).toBeDisabled();
  expect(fetch).toHaveBeenCalledWith('/api/bookings?limit=20&after=cursor_2', expect.objectContaining({ signal: expect.any(AbortSignal) }));
  fireEvent.click(screen.getByText('Previous page'));
  expect(await screen.findByText('first')).toBeVisible();
  fireEvent.click(screen.getByText('Next page'));
  expect(await screen.findByText('second')).toBeVisible();
  fireEvent.click(screen.getByText('Apply'));
  expect(await screen.findByText('first')).toBeVisible();
  expect(screen.getByText('Page 1')).toBeVisible();
  expect(fetch).toHaveBeenLastCalledWith('/api/bookings?limit=20&q=Atlas+room&status=CANCELLED', expect.anything());
  fireEvent.click(screen.getByText('Refresh'));
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(6));
});

it('aborts and ignores a late response after actor identity changes', async () => {
  let complete: (value: unknown) => void = () => {};
  const fetch = vi.fn().mockImplementationOnce(() => new Promise(resolve => { complete = resolve; })).mockResolvedValue(response([{ id: 'bob-only' }]));
  vi.stubGlobal('fetch', fetch);
  const view = render(<View />);
  view.rerender(<View actor="bob" />);
  expect(await screen.findByText('bob-only')).toBeVisible();
  expect(fetch.mock.calls[0][1].signal.aborted).toBe(true);
  await act(async () => complete(response([{ id: 'alice-private' }], 'old-cursor')));
  expect(screen.queryByText('alice-private')).not.toBeInTheDocument();
  expect(screen.getByText('Next page')).toBeDisabled();
});

it('keeps a failed or malformed page empty and supports explicit retry', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce({ ok: false }).mockResolvedValueOnce(response({ unexpected: true })).mockResolvedValue(response([{ id: 'recovered' }])));
  render(<View />);
  expect(await screen.findByRole('alert')).toHaveTextContent('could not be loaded');
  fireEvent.click(screen.getByText('Refresh'));
  expect(await screen.findByRole('alert')).toHaveTextContent('Invalid list response');
  fireEvent.click(screen.getByText('Refresh'));
  expect(await screen.findByText('recovered')).toBeVisible();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});
