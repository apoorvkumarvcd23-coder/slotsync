import { useEffect, useState } from 'react';
import BookingPanel from './BookingPanel';
import { PageButtons } from './usePagedList';

export type Resource = {
  id: string;
  code: string;
  name: string;
  type: 'ROOM' | 'EQUIPMENT';
  location: string;
  capacity: number;
};

function isResource(value: unknown): value is Resource {
  if (value === null || typeof value !== 'object') return false;
  const row = value as Record<string, unknown>;
  return ['id', 'code', 'name', 'location'].every(key => typeof row[key] === 'string')
    && (row.type === 'ROOM' || row.type === 'EQUIPMENT')
    && typeof row.capacity === 'number' && Number.isInteger(row.capacity) && row.capacity > 0;
}

export default function App() {
  const [resources, setResources] = useState<Resource[]>([]);
  const [state, setState] = useState<'loading' | 'ready' | 'error'>('loading');
  const [filter, setFilter] = useState('ALL');
  const [attempt, setAttempt] = useState(0);
  const [bookingOpen, setBookingOpen] = useState(false);
  const [selectedResource, setSelectedResource] = useState('');
  const [selectedOption, setSelectedOption] = useState<Resource | null>(null);
  const [search, setSearch] = useState('');
  const [draftSearch, setDraftSearch] = useState('');
  const [history, setHistory] = useState<(string | null)[]>([null]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const after = history[history.length - 1];

  useEffect(() => {
    const controller = new AbortController();
    setState('loading');
    setNextCursor(null);
    const query = new URLSearchParams({ limit: '20' });
    if (filter !== 'ALL') query.set('type', filter);
    if (search) query.set('q', search);
    if (after) query.set('after', after);
    fetch('/api/resources' + (query.size ? '?' + query.toString() : ''), { signal: controller.signal, headers: { Accept: 'application/json' } })
      .then(async response => {
        if (!response.ok) throw new Error('Resource service unavailable');
        const data: unknown = await response.json();
        if (!Array.isArray(data) || !data.every(isResource)) throw new Error('Invalid resource response');
        return { data, next: response.headers?.get('X-Next-Cursor') || null };
      })
      .then(({ data, next }) => {
        if (!controller.signal.aborted) {
          setResources(data);
          setNextCursor(next);
          setState('ready');
        }
      })
      .catch(() => { if (!controller.signal.aborted) setState('error'); });
    return () => controller.abort();
  }, [attempt, filter, search, after]);

  const visible = resources.filter(resource => filter === 'ALL' || resource.type === filter);
  return <>
    <header className="masthead">
      <a className="brand" href="/" aria-label="SlotSync home"><span className="brand-icon" aria-hidden="true">S</span>SlotSync</a>
      <button onClick={() => setBookingOpen(value => !value)}>{bookingOpen ? 'Hide bookings' : 'My bookings / Sign in'}</button>
    </header>
    <main>
      <section className="intro" aria-labelledby="page-title">
        <p className="eyebrow">CAMPUS RESOURCE CATALOGUE</p>
        <h1 id="page-title">Space for your<br /><span>next good idea.</span></h1>
        <p className="description">Find a room to bring people together, or the equipment to make it happen.</p>
        <div className="milestone"><span className="status-dot" aria-hidden="true" />Session-based booking · Approvals · Policy settings · Resource imports</div>
      </section>
      {bookingOpen && <BookingPanel resources={selectedOption ? [selectedOption, ...resources.filter(item => item.id !== selectedOption.id)] : resources} selectedId={selectedResource} onResourcesChanged={() => { setHistory([null]); setAttempt(value => value + 1); }} />}
      <section className="catalogue" aria-labelledby="resources-title">
        <div className="catalogue-heading">
          <div><p className="eyebrow">EXPLORE THE CAMPUS</p><h2 id="resources-title">Resources <span className="count">{state === 'ready' ? visible.length : '—'}</span></h2></div>
          <label className="filter">Show
            <select value={filter} onChange={event => { setFilter(event.target.value); setHistory([null]); }} aria-label="Resource type">
              <option value="ALL">All resources</option><option value="ROOM">Rooms</option><option value="EQUIPMENT">Equipment</option>
            </select>
          </label>
        </div>
        <p>Showing up to 20 resources per page. Search by code, name or location.</p>
        <form className="actions" onSubmit={event => { event.preventDefault(); setSearch(draftSearch); setHistory([null]); setAttempt(value => value + 1); }}>
          <label>Catalogue search<input maxLength={100} value={draftSearch} onChange={event => setDraftSearch(event.target.value)} /></label>
          <button disabled={state === 'loading'}>Search resources</button>
        </form>
        {state === 'loading' && <p role="status" className="notice">Loading campus resources…</p>}
        {state === 'error' && <div role="alert" className="notice error"><h3>Resources could not be loaded</h3><p>Please check the service and try again.</p><button onClick={() => setAttempt(value => value + 1)}>Try again</button></div>}
        {state === 'ready' && visible.length === 0 && <p role="status" className="notice">No resources match this view.</p>}
        {state === 'ready' && <div className="resource-grid">{visible.map(resource => <article className="resource-card" key={resource.id}>
          <div className={`resource-art ${resource.type.toLowerCase()}`} aria-hidden="true"><span>{resource.type === 'ROOM' ? '▦' : '◈'}</span><span className="art-code">{resource.code}</span></div>
          <div className="card-body"><span className="type-label">{resource.type === 'ROOM' ? 'ROOM' : 'EQUIPMENT'}</span>
            <h3>{resource.name}</h3><p className="location">{resource.location}</p>
            <div className="card-footer"><span>{resource.type === 'ROOM' ? `${resource.capacity} people` : `${resource.capacity} kit`}</span><button onClick={() => { setSelectedOption(resource); setSelectedResource(resource.id); setBookingOpen(true); }}>Book resource</button></div>
          </div>
        </article>)}</div>}
        <PageButtons page={history.length} hasNext={!!nextCursor} loading={state === 'loading'} previous={() => setHistory(previous => previous.length > 1 ? previous.slice(0, -1) : previous)} next={() => { if (nextCursor) setHistory(previous => [...previous, nextCursor]); }} />
      </section>
      <footer><span>SlotSync / A place for shared resources.</span><span>Synthetic demonstration data</span></footer>
    </main>
  </>;
}
