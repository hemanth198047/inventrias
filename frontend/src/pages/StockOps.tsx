import { useState } from 'react';
import { get, post, put, qs } from '../api/client';
import { lookupOne } from '../api/lookup';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, qty, useAsync, when } from '../components/ui';

interface Loc { id: string; code: string; name: string; }
interface TLine { id: string; sku: string; name: string; qtySent: number; qtyReceived?: number; }
interface Transfer { id: string; number: string; status: string; fromLocationId: string; toLocationId: string; sentAt?: string; lines: TLine[]; }
interface CLine { variantId: string; sku: string; name: string; batchId?: string; systemQty?: number; countedQty?: number; adjustment?: number; }
interface Count { id: string; number: string; status: string; locationId: string; startedAt: string; lines: CLine[]; }
interface Page<T> { items: T[]; total: number; }

export default function StockOpsPage() {
  return (<><h1>Transfers and stock counts</h1><Transfers /><Counts /></>);
}

function Transfers() {
  const { can } = useAuth();
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const list = useAsync(() => get<Page<Transfer>>('/api/stock-ops/transfers' + qs({ limit: 30 })), []);
  const [from, setFrom] = useState(''); const [to, setTo] = useState(''); const [lines, setLines] = useState<{ variantId: string; sku: string; name: string; quantity: string }[]>([]);
  const [code, setCode] = useState(''); const [err, setErr] = useState(''); const [recv, setRecv] = useState<Record<string, { q: string; reason: string }>>({});
  const name = (id: string) => locs.data?.find((l) => l.id === id)?.code ?? '…';
  async function add(e: React.FormEvent) { e.preventDefault(); setErr(''); try { const h = await lookupOne(code); setLines([...lines, { variantId: h.variantId, sku: h.sku, name: h.name, quantity: '1' }]); setCode(''); } catch (x) { setErr(errText(x)); } }
  async function run(fn: () => Promise<unknown>) { setErr(''); try { await fn(); list.reload(); } catch (x) { setErr(errText(x)); } }
  return (<Card title="Stock transfers">
    {err && <Notice kind="error">{err}</Notice>}
    {can('transfer.create') && <>
      <div className="row"><Field label="From"><select value={from} onChange={(e) => setFrom(e.target.value)}><option value="">Choose…</option>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select></Field>
        <Field label="To"><select value={to} onChange={(e) => setTo(e.target.value)}><option value="">Choose…</option>{locs.data?.filter((l) => l.id !== from).map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select></Field></div>
      <form className="row" onSubmit={add}><Field label="Add item"><input value={code} onChange={(e) => setCode(e.target.value)} /></Field><button>Add</button></form>
      <Table head={['SKU', 'Item', 'Qty']} rows={lines.map((l, i) => [l.sku, l.name, <input key="q" size={5} inputMode="decimal" aria-label={`Quantity of ${l.name}`} value={l.quantity} onChange={(e) => setLines(lines.map((x, j) => j === i ? { ...x, quantity: e.target.value } : x))} />])} empty="No items yet." />
      <button className="primary" disabled={!from || !to || lines.length === 0} onClick={() => void run(async () => { await post('/api/stock-ops/transfers', { fromLocationId: from, toLocationId: to, lines: lines.map((l) => ({ variantId: l.variantId, quantity: l.quantity })) }); setLines([]); })}>Create transfer</button>
    </>}
    <DataState s={list}>{(p) => p.items.length === 0 ? <p className="muted">No transfers yet.</p> : <>{p.items.map((t) => (
      <div key={t.id} className="card"><p><b>{t.number}</b> {name(t.fromLocationId)} → {name(t.toLocationId)} <span className="tag">{t.status}</span> {t.sentAt && <span className="muted">sent {when(t.sentAt)}</span>}</p>
        <Table head={['SKU', 'Item', 'Sent', 'Received', t.status === 'IN_TRANSIT' ? 'Received now / reason if short' : '']} rows={t.lines.map((l) => [l.sku, l.name, qty(l.qtySent), l.qtyReceived === undefined ? '—' : qty(l.qtyReceived),
          t.status === 'IN_TRANSIT' && can('transfer.receive') ? <span key="r"><input size={5} inputMode="decimal" aria-label={`Received ${l.name}`} value={recv[l.id]?.q ?? String(l.qtySent)} onChange={(e) => setRecv({ ...recv, [l.id]: { q: e.target.value, reason: recv[l.id]?.reason ?? '' } })} />{' '}
            {Number(recv[l.id]?.q ?? l.qtySent) < l.qtySent && <input placeholder="Reason" aria-label={`Reason short ${l.name}`} value={recv[l.id]?.reason ?? ''} onChange={(e) => setRecv({ ...recv, [l.id]: { q: recv[l.id]?.q ?? String(l.qtySent), reason: e.target.value } })} />}</span> : ''])} />
        <div className="row">
          {t.status === 'DRAFT' && can('transfer.create') && <button onClick={() => void run(() => post(`/api/stock-ops/transfers/${t.id}/send`))}>Send</button>}
          {t.status === 'IN_TRANSIT' && can('transfer.receive') && <button className="primary" onClick={() => void run(() => post(`/api/stock-ops/transfers/${t.id}/receive`, { lines: t.lines.map((l) => ({ lineId: l.id, quantityReceived: recv[l.id]?.q ?? String(l.qtySent), shortReason: recv[l.id]?.reason || undefined })) }))}>Receive</button>}
          {t.status === 'DRAFT' && <button className="danger" onClick={() => void run(() => post(`/api/stock-ops/transfers/${t.id}/cancel`))}>Cancel</button>}
        </div></div>))}</>}</DataState>
  </Card>);
}

function Counts() {
  const { can } = useAuth();
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [loc, setLoc] = useState(''); const [count, setCount] = useState<Count | null>(null); const [err, setErr] = useState(''); const [code, setCode] = useState(''); const [qtyIn, setQtyIn] = useState('1');
  async function run(fn: () => Promise<Count>) { setErr(''); try { setCount(await fn()); } catch (x) { setErr(errText(x)); } }
  async function enter(e: React.FormEvent) { e.preventDefault(); setErr(''); try { const h = await lookupOne(code); setCount(await put<Count>(`/api/stock-ops/counts/${count!.id}/entries`, { entries: [{ variantId: h.variantId, countedQty: qtyIn }] })); setCode(''); } catch (x) { setErr(errText(x)); } }
  return (<Card title="Stock count">
    {err && <Notice kind="error">{err}</Notice>}
    {!count && can('count.run') && <div className="row"><Field label="Location"><select value={loc} onChange={(e) => setLoc(e.target.value)}><option value="">Choose…</option>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select></Field>
      <button className="primary" disabled={!loc} onClick={() => void run(() => post<Count>('/api/stock-ops/counts', { locationId: loc }))}>Start count</button></div>}
    {count && <>
      <p><b>{count.number}</b> <span className="tag">{count.status}</span> · started {when(count.startedAt)}</p>
      {count.status === 'OPEN' && <form className="row" onSubmit={enter}><Field label="Scan item"><input value={code} onChange={(e) => setCode(e.target.value)} autoFocus /></Field><Field label="Counted"><input size={5} inputMode="decimal" value={qtyIn} onChange={(e) => setQtyIn(e.target.value)} /></Field><button>Record</button></form>}
      <Table head={['SKU', 'Item', 'Counted', 'System', 'Adjustment']} rows={count.lines.map((l) => [l.sku, l.name, l.countedQty === undefined ? '—' : qty(l.countedQty), l.systemQty === undefined ? 'hidden' : qty(l.systemQty), l.adjustment === undefined ? '—' : qty(l.adjustment)])} empty="Nothing counted yet." />
      <div className="row">
        {count.status === 'OPEN' && <button onClick={() => void run(() => post<Count>(`/api/stock-ops/counts/${count.id}/submit`, { zeroUncounted: false }))}>Submit for approval</button>}
        {count.status === 'SUBMITTED' && can('count.approve') && <button className="primary" onClick={() => void run(() => post<Count>(`/api/stock-ops/counts/${count.id}/approve`))}>Approve and adjust stock</button>}
        {(count.status === 'OPEN' || count.status === 'SUBMITTED') && <button className="danger" onClick={() => void run(() => post<Count>(`/api/stock-ops/counts/${count.id}/cancel`))}>Cancel count</button>}
        <button onClick={() => setCount(null)}>Close view</button>
      </div>
      <p className="muted">Items you did not scan are left unchanged unless a manager chooses to zero them.</p>
    </>}
  </Card>);
}
