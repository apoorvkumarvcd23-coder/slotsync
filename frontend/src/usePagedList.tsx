import { useEffect, useState } from 'react';

export default function usePagedList<T>(path: string, enabled = true, identity = '') {
  const [items, setItems] = useState<T[]>([]);
  const [loadedKey, setLoadedKey] = useState('');
  const [filters, setFilters] = useState<Record<string, string>>({});
  const [history, setHistory] = useState<(string | null)[]>([null]);
  const [nextCursor, setNext] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const after = history[history.length - 1];
  const query = new URLSearchParams([['limit', '20'], ...Object.entries(filters).filter(([, value]) => value)]);
  if (after) query.set('after', after);
  const url = path + (query.size ? '?' + query.toString() : '');
  const key = identity + '\n' + url;
  useEffect(() => {
    const controller = new AbortController();
    setItems([]); setNext(null); setError('');
    if (!enabled) { setLoading(false); return () => controller.abort(); }
    setLoading(true);
    fetch(url, { credentials: 'same-origin', cache: 'no-store', signal: controller.signal })
      .then(async response => {
        if (!response.ok) throw new Error('List could not be loaded. Refresh or sign in again.');
        const data: unknown = await response.json();
        if (!Array.isArray(data)) throw new Error('Invalid list response.');
        if (!controller.signal.aborted) { setItems(data as T[]); setLoadedKey(key); setNext(response.headers?.get('X-Next-Cursor') || null); }
      }).catch(failure => { if (!controller.signal.aborted) setError((failure as Error).message); })
      .finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [url, enabled, attempt, key]);
  const reload = () => { setHistory([null]); setAttempt(value => value + 1); };
  return { items: enabled && loadedKey === key ? items : [], loading, error, page: history.length, hasNext: enabled && loadedKey === key && !!nextCursor,
    reload, filter: (values: Record<string, string>) => { setFilters(values); setHistory([null]); },
    next: () => { if (nextCursor && !loading && loadedKey === key) setHistory(previous => previous[previous.length - 1] === nextCursor ? previous : [...previous, nextCursor]); },
    previous: () => { if (!loading) setHistory(previous => previous.length > 1 ? previous.slice(0, -1) : previous); },
  };
}

export function PageButtons({ page, hasNext, loading, previous, next }: {
  page: number; hasNext: boolean; loading: boolean; previous: () => void; next: () => void;
}) {
  return <div className="actions" aria-label="List pages">
    <button disabled={loading || page === 1} onClick={previous}>Previous page</button>
    <span>Page {page}</span><button disabled={loading || !hasNext} onClick={next}>Next page</button>
  </div>;
}
