import { useState } from 'react';
import { get, qs } from '../api/client';
import { Card, DataState, Field, Table, money, qty, useAsync } from '../components/ui';
import { Pager } from './Catalogue';

interface Row { locationCode: string; sku: string; productName: string; batchNo?: string; expiryDate?: string; onHand: number; reserved: number; available: number; avgCost: number; valueAvg: number; valueFifo: number; }
interface Page<T> { items: T[]; total: number; }
interface Loc { id: string; code: string; name: string; }
const LIMIT = 50;

export default function StockPage() {
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [loc, setLoc] = useState(''); const [q, setQ] = useState(''); const [applied, setApplied] = useState(''); const [zero, setZero] = useState(false); const [offset, setOffset] = useState(0);
  const s = useAsync(() => get<Page<Row>>('/api/inventory/stock' + qs({ locationId: loc, q: applied, includeZero: zero, limit: LIMIT, offset })), [loc, applied, zero, offset]);
  return (<>
    <h1>Stock</h1>
    <form className="row" onSubmit={(e) => { e.preventDefault(); setOffset(0); setApplied(q.trim()); }}>
      <Field label="Location"><select value={loc} onChange={(e) => { setOffset(0); setLoc(e.target.value); }}><option value="">All I can see</option>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code} – {l.name}</option>)}</select></Field>
      <Field label="Search"><input value={q} onChange={(e) => setQ(e.target.value)} /></Field>
      <label><input type="checkbox" checked={zero} onChange={(e) => { setOffset(0); setZero(e.target.checked); }} /> Include zero stock</label><button>Search</button>
    </form>
    <Card><DataState s={s} what="stock">{(p) => (<>
      <Table head={['Location', 'SKU', 'Item', 'Batch', 'Expiry', 'On hand', 'Reserved', 'Available', 'Avg cost', 'Value (avg)', 'Value (FIFO)']}
        rows={p.items.map((r) => [r.locationCode, r.sku, r.productName, r.batchNo ?? '—', r.expiryDate ?? '—', qty(r.onHand), qty(r.reserved), qty(r.available), money(r.avgCost), money(r.valueAvg), money(r.valueFifo)])} empty="No stock found." />
      <Pager total={p.total} offset={offset} limit={LIMIT} onOffset={setOffset} />
    </>)}</DataState></Card>
  </>);
}
