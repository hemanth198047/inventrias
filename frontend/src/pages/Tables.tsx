import { useEffect, useState } from 'react';
import { get, post } from '../api/client';
import { lookupOne } from '../api/lookup';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, useAsync } from '../components/ui';
import { formatINR, lineAmount, parsePaise, toDecimal } from '../lib/money';

interface Loc { id: string; code: string; name: string; }
interface DTable { id: string; code: string; seats: number; openKotId?: string; openKotIds?: string[]; }
interface Line { id: string; variantId: string; sku: string; name: string; quantity: number; note?: string; status: string; voidReason?: string; }
interface Kot { id: string; number: string; status: string; tableId: string; tableCode: string; locationId: string; saleId?: string; lines: Line[]; }
interface Till { id: string; code: string; openShiftId?: string; }
interface Board { lineId: string; kot: string; table: string; item: string; quantity: number; note?: string; status: string; }
const NEXT: Record<string, string> = { NEW: 'PREPARING', PREPARING: 'READY', READY: 'SERVED' };

export default function TablesPage() {
  const { can } = useAuth();
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [loc, setLoc] = useState(''); const [sel, setSel] = useState<DTable | null>(null); const [err, setErr] = useState('');
  useEffect(() => { if (!loc && locs.data?.length === 1) setLoc(locs.data[0].id); }, [locs.data, loc]);
  const tables = useAsync(() => (loc ? get<DTable[]>(`/api/restaurant/tables?locationId=${loc}`) : Promise.resolve([] as DTable[])), [loc]);
  const [nt, setNt] = useState({ code: '', seats: '4' });
  async function addTable(e: React.FormEvent) {
    e.preventDefault(); setErr('');
    try { await post('/api/restaurant/tables', { locationId: loc, code: nt.code.trim(), seats: Number(nt.seats) }); setNt({ code: '', seats: '4' }); tables.reload(); } catch (x) { setErr(errText(x)); }
  }
  return (<>
    <h1>Table orders</h1>
    <p className="muted">Take orders at the table, send them to the kitchen, and bill them as a normal sale at the counter's till.</p>
    {err && <Notice kind="error">{err}</Notice>}
    <Card title="Location"><DataState s={locs}>{(l) => <Field label="Location"><select value={loc} onChange={(e) => { setLoc(e.target.value); setSel(null); }}><option value="">Choose…</option>{l.map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}</select></Field>}</DataState></Card>
    {loc && <Card title="Tables">
      <DataState s={tables}>{(t) => <div className="row">{t.length === 0 && <span className="muted">No tables yet.</span>}{t.map((x) => <button key={x.id} className={sel?.id === x.id ? 'primary' : ''} onClick={() => setSel(x)}>{x.code} ({x.seats}){(x.openKotIds?.length ?? 0) > 1 ? ` • ${x.openKotIds!.length} bills` : x.openKotId ? ' • open' : ''}</button>)}</div>}</DataState>
      {can('kot.manage') && <form className="row" onSubmit={addTable}><Field label="New table code"><input size={8} value={nt.code} onChange={(e) => setNt({ ...nt, code: e.target.value })} required /></Field><Field label="Seats"><input size={3} inputMode="numeric" value={nt.seats} onChange={(e) => setNt({ ...nt, seats: e.target.value })} /></Field><button>Add table</button></form>}
    </Card>}
    {sel && <Order key={sel.id} table={tables.data?.find((x) => x.id === sel.id) ?? sel} others={tables.data ?? []} loc={loc} onChanged={tables.reload} />}
    {loc && can('kot.kitchen') && <Kitchen loc={loc} />}
  </>);
}

function Order({ table, others, loc, onChanged }: { table: DTable; others: DTable[]; loc: string; onChanged: () => void }) {
  const { can } = useAuth();
  const [kot, setKot] = useState<Kot | null>(null); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const [code, setCode] = useState(''); const [qty, setQty] = useState('1'); const [note, setNote] = useState('');
  const [prices, setPrices] = useState<Record<string, string>>({});
  const [billing, setBilling] = useState(false); const [method, setMethod] = useState('CASH'); const [amount, setAmount] = useState(''); const [ref, setRef] = useState('');
  const ids = table.openKotIds && table.openKotIds.length ? table.openKotIds : table.openKotId ? [table.openKotId] : [];
  const [kotId, setKotId] = useState<string | undefined>(ids[0]);
  useEffect(() => { if (!kotId || !ids.includes(kotId)) setKotId(ids[0]); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [ids.join(',')]);
  const [pick, setPick] = useState<Record<string, string>>({}); const [dest, setDest] = useState(''); const [mvTo, setMvTo] = useState(''); const [merge, setMerge] = useState(false);
  const tills = useAsync(() => get<Till[]>(`/api/sales/tills?locationId=${loc}`), [loc]);
  async function load() { if (kotId) { try { setKot(await get<Kot>(`/api/restaurant/orders/${kotId}`)); } catch (x) { setErr(errText(x)); } } else setKot(null); }
  useEffect(() => { void load(); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [kotId]);
  const run = async (f: () => Promise<unknown>) => { setErr(''); setOk(''); try { await f(); } catch (x) { setErr(errText(x)); } };
  const open = () => run(async () => { const k = await post<Kot>('/api/restaurant/orders', { tableId: table.id }); setKot(k); onChanged(); });
  const add = () => run(async () => {
    const h = await lookupOne(code);
    if (h.standardSellingPrice === undefined || h.standardSellingPrice === null) throw new Error(`${h.name} has no selling price set.`);
    const n = Number(qty); if (!(n > 0)) throw new Error('Quantity must be above zero.');
    setPrices((p) => ({ ...p, [h.variantId]: toDecimal(parsePaise(h.standardSellingPrice!)) }));
    setKot(await post<Kot>(`/api/restaurant/orders/${kot!.id}/lines`, { variantId: h.variantId, quantity: n, note: note.trim() || undefined })); setCode(''); setNote(''); setQty('1');
  });
  const setStatus = (l: Line, status: string) => run(async () => setKot(await post<Kot>(`/api/restaurant/lines/${l.id}/status`, { status })));
  const voidLine = (l: Line) => { const reason = window.prompt(`Why is "${l.name}" being voided? (at least 3 characters)`); if (reason) void run(async () => setKot(await post<Kot>(`/api/restaurant/lines/${l.id}/void`, { reason }))); };
  const cancel = () => { const reason = window.prompt('Why is this whole order being cancelled?'); if (reason) void run(async () => { setKot(await post<Kot>(`/api/restaurant/orders/${kot!.id}/cancel`, { reason })); onChanged(); }); };
  const split = () => run(async () => {
    const items = Object.entries(pick).filter(([, q]) => Number(q) > 0).map(([lineId, q]) => ({ lineId, quantity: Number(q) }));
    if (items.length === 0) throw new Error('Enter how many of each item to move to the new bill.');
    const r = await post<{ source: Kot; created: Kot }>(`/api/restaurant/orders/${kot!.id}/split`, { ...(dest ? { toTableId: dest } : {}), items });
    setKot(r.source); setPick({}); setDest(''); onChanged(); setOk(`Moved ${items.length} item${items.length === 1 ? '' : 's'} to a new bill (${r.created.number}).`);
  });
  const moveTable = () => run(async () => {
    if (!mvTo) throw new Error('Choose the table to move this order to.');
    const k = await post<Kot>(`/api/restaurant/orders/${kot!.id}/move`, { toTableId: mvTo, merge });
    setMvTo(''); setMerge(false); setKot(k); onChanged(); setOk(`Order is now on table ${k.tableCode}.`);
  });
  const shift = tills.data?.find((t) => t.openShiftId)?.openShiftId;
  // Estimate only: current selling prices (tax-inclusive). Offers and rounding are applied by the server's invoice.
  const live = (kot?.lines ?? []).filter((l) => l.status !== 'VOID');
  const known = live.every((l) => prices[l.variantId] !== undefined);
  const est = live.reduce((s, l) => s + (prices[l.variantId] ? lineAmount(parsePaise(prices[l.variantId]), String(l.quantity)) : 0n), 0n);
  async function startBilling() {
    setErr(''); setBilling(true);
    const missing = live.filter((l) => prices[l.variantId] === undefined);
    try { const p: Record<string, string> = {}; for (const l of missing) { const h = await lookupOne(l.sku); if (h.standardSellingPrice != null) p[l.variantId] = toDecimal(parsePaise(h.standardSellingPrice)); } setPrices((x) => ({ ...x, ...p })); } catch (x) { setErr(errText(x)); }
  }
  useEffect(() => { if (billing && known) setAmount(toDecimal(est)); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [billing, known]);
  const bill = () => run(async () => {
    if (!shift) throw new Error('No till is open at this location. Open a shift on the Counter page first.');
    const k = await post<Kot>(`/api/restaurant/orders/${kot!.id}/bill`, { shiftId: shift, payments: [{ method, amount: toDecimal(parsePaise(amount)), ...(ref.trim() ? { reference: ref.trim() } : {}) }] });
    setKot(k); setBilling(false); setOk("Billed as an ordinary sale: stock, tax and till cash are updated like any counter sale."); onChanged();
  });
  return (<Card title={`Table ${table.code}`}>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    {!kot && <button className="primary" onClick={() => void open()}>Open an order</button>}
    {kot && <>
      {ids.length > 1 && <div className="row">{ids.map((id, i) => <button key={id} className={id === kotId ? 'primary' : ''} onClick={() => setKotId(id)}>Bill {i + 1}</button>)}</div>}
      <p>Order <b>{kot.number}</b> <span className="tag">{kot.status}</span></p>
      <Table head={['Item', 'Qty', 'Note', 'Status', '']} rows={kot.lines.map((l) => [l.name, l.quantity, l.note ?? '', l.status === 'VOID' ? `VOID: ${l.voidReason ?? ''}` : l.status,
        kot.status === 'OPEN' && l.status !== 'VOID' ? <span key="a">{can('kot.kitchen') && NEXT[l.status] && <button onClick={() => void setStatus(l, NEXT[l.status])}>Mark {NEXT[l.status].toLowerCase()}</button>}{' '}{(l.status === 'NEW' || can('kot.void')) && <button onClick={() => voidLine(l)}>Void</button>}</span> : ''])} empty="No items yet." />
      {kot.status === 'OPEN' && <>
        <div className="row">
          <Field label="Item (barcode or SKU)"><input value={code} onChange={(e) => setCode(e.target.value)} /></Field>
          <Field label="Qty"><input size={4} inputMode="decimal" value={qty} onChange={(e) => setQty(e.target.value)} /></Field>
          <Field label="Note"><input value={note} onChange={(e) => setNote(e.target.value)} /></Field>
          <button onClick={() => void add()}>Add to order</button></div>
        {!billing && <div className="row"><button className="primary" disabled={live.length === 0} onClick={() => void startBilling()}>Bill this table</button>{can('kot.void') && <button onClick={cancel}>Cancel order</button>}</div>}
        {billing && <div className="row">
          <p>Estimated bill: <b>{known ? formatINR(est) : 'checking prices…'}</b>. <span className="muted">Offers are applied when billed; the invoice is the final amount.</span></p>
          <Field label="Paid by"><select value={method} onChange={(e) => setMethod(e.target.value)}><option>CASH</option><option>UPI</option><option>CARD</option></select></Field>
          <Field label="Amount (₹)"><input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
          {method !== 'CASH' && <Field label="Reference" hint="From the UPI app or card slip"><input value={ref} onChange={(e) => setRef(e.target.value)} /></Field>}
          <button className="primary" onClick={() => void bill()} disabled={!amount}>Confirm payment received and bill</button><button onClick={() => setBilling(false)}>Back</button></div>}
        {!billing && live.length > 0 && <details><summary>Split this bill or move the table</summary>
          <p className="muted">Enter how many of each item go on a new bill. It can stay on this table (guests paying separately) or go to another table.</p>
          <Table head={['Item', 'On order', 'Move']} rows={live.map((l) => [l.name, l.quantity, <input key={l.id} size={4} inputMode="decimal" aria-label={`Move quantity of ${l.name}`} value={pick[l.id] ?? ''} onChange={(e) => setPick({ ...pick, [l.id]: e.target.value })} />])} />
          <div className="row"><Field label="New bill goes to"><select value={dest} onChange={(e) => setDest(e.target.value)}><option value="">Same table (separate bill)</option>{others.filter((o) => o.id !== table.id).map((o) => <option key={o.id} value={o.id}>Table {o.code}</option>)}</select></Field><button onClick={() => void split()}>Split off</button></div>
          <div className="row"><Field label="Move whole order to table"><select value={mvTo} onChange={(e) => setMvTo(e.target.value)}><option value="">Choose…</option>{others.filter((o) => o.id !== table.id).map((o) => <option key={o.id} value={o.id}>Table {o.code}{o.openKotId ? ' (busy)' : ''}</option>)}</select></Field>
            <label><input type="checkbox" checked={merge} onChange={(e) => setMerge(e.target.checked)} /> Merge if that table already has an order</label><button onClick={() => void moveTable()}>Move order</button></div>
        </details>}
        {billing && !shift && !tills.loading && <Notice kind="warn">No till shift is open here. Open one on the Counter page before billing.</Notice>}
      </>}
      {kot.status === 'BILLED' && <p>This order has been billed as an ordinary sale.</p>}
    </>}
  </Card>);
}

function Kitchen({ loc }: { loc: string }) {
  const b = useAsync(() => get<Board[]>(`/api/restaurant/kitchen?locationId=${loc}`), [loc]);
  const [err, setErr] = useState('');
  useEffect(() => { const t = window.setInterval(() => b.reload(), 15000); return () => window.clearInterval(t); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [loc]);
  async function step(l: Board) { setErr(''); try { await post(`/api/restaurant/lines/${l.lineId}/status`, { status: NEXT[l.status] }); b.reload(); } catch (x) { setErr(errText(x)); } }
  return (<Card title="Kitchen" actions={<button onClick={b.reload}>Refresh</button>}>
    {err && <Notice kind="error">{err}</Notice>}
    <DataState s={b}>{(r) => <Table head={['Order', 'Table', 'Item', 'Qty', 'Note', 'Status', '']} rows={r.map((l) => [l.kot, l.table, l.item, l.quantity, l.note ?? '', l.status, NEXT[l.status] ? <button key="n" onClick={() => void step(l)}>Mark {NEXT[l.status].toLowerCase()}</button> : ''])} empty="Nothing waiting in the kitchen." />}</DataState>
  </Card>);
}
