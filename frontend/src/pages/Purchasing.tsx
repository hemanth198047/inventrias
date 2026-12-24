import { useEffect, useRef, useState } from 'react';
import { get, post, qs } from '../api/client';
import { lookupOne } from '../api/lookup';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, money, qty, useAsync } from '../components/ui';

interface Supplier { id: string; code: string; name: string; paymentTermsDays: number; active: boolean; }
interface Loc { id: string; code: string; name: string; }
interface PoSummary { id: string; poNumber: string; status: string; supplierName: string; orderDate: string; grandTotal: number; }
interface PoLine { id: string; variantId: string; sku: string; name: string; orderedQty: number; receivedQty: number; unitCost: number; trackingMode?: string; expiryTracked?: boolean; }
interface Po { id: string; poNumber: string; status: string; locationId: string; supplierId: string; supplierName: string; grandTotal: number; lines: PoLine[]; version: number; }
interface Page<T> { items: T[]; total: number; }
interface DraftLine { variantId: string; sku: string; name: string; quantity: string; unitCost: string; }

export default function PurchasingPage() {
  const { can } = useAuth();
  const orders = useAsync(() => get<Page<PoSummary>>('/api/purchasing/orders' + qs({ limit: 50 })), []);
  const [open, setOpen] = useState<string>('');
  return (<>
    <h1>Purchasing</h1>
    {can('purchase.create') && <NewOrder onCreated={(id) => { orders.reload(); setOpen(id); }} />}
    <Card title="Purchase orders"><DataState s={orders} what="orders">{(p) =>
      <Table head={['PO', 'Supplier', 'Date', 'Total', 'Status', '']} rows={p.items.map((o) => [o.poNumber, o.supplierName, o.orderDate, money(o.grandTotal), <span className="tag" key="s">{o.status}</span>, <button key="b" onClick={() => setOpen(o.id)}>Open</button>])} empty="No purchase orders yet." />}
    </DataState></Card>
    {open && <OrderDetail id={open} onChanged={orders.reload} />}
  </>);
}

function NewOrder({ onCreated }: { onCreated: (id: string) => void }) {
  const suppliers = useAsync(() => get<Page<Supplier>>('/api/purchasing/suppliers' + qs({ limit: 100 })), []);
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [sup, setSup] = useState(''); const [loc, setLoc] = useState(''); const [lines, setLines] = useState<DraftLine[]>([]);
  const [code, setCode] = useState(''); const [err, setErr] = useState('');
  async function add(e: React.FormEvent) { e.preventDefault(); setErr(''); try { const h = await lookupOne(code); setLines([...lines, { variantId: h.variantId, sku: h.sku, name: h.name, quantity: '1', unitCost: '' }]); setCode(''); } catch (x) { setErr(errText(x)); } }
  async function create() {
    setErr('');
    try {
      const po = await post<Po>('/api/purchasing/orders', { supplierId: sup, locationId: loc || locs.data?.[0]?.id, lines: lines.map((l) => ({ variantId: l.variantId, quantity: l.quantity, unitCost: l.unitCost })) });
      setLines([]); onCreated(po.id);
    } catch (x) { setErr(errText(x)); }
  }
  return (<Card title="New purchase order">
    {err && <Notice kind="error">{err}</Notice>}
    <div className="row">
      <Field label="Supplier"><select value={sup} onChange={(e) => setSup(e.target.value)}><option value="">Choose…</option>{suppliers.data?.items.filter((s) => s.active).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</select></Field>
      <Field label="Deliver to"><select value={loc} onChange={(e) => setLoc(e.target.value)}>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select></Field>
    </div>
    <form className="row" onSubmit={add}><Field label="Add item by barcode or SKU"><input value={code} onChange={(e) => setCode(e.target.value)} /></Field><button>Add</button></form>
    <Table head={['SKU', 'Item', 'Qty', 'Cost per unit, before GST (₹)', '']} rows={lines.map((l, i) => [l.sku, l.name,
      <input key="q" size={5} inputMode="decimal" aria-label={`Quantity of ${l.name}`} value={l.quantity} onChange={(e) => setLines(lines.map((x, j) => j === i ? { ...x, quantity: e.target.value } : x))} />,
      <input key="c" size={8} inputMode="decimal" aria-label={`Cost of ${l.name}`} value={l.unitCost} onChange={(e) => setLines(lines.map((x, j) => j === i ? { ...x, unitCost: e.target.value } : x))} />,
      <button key="r" onClick={() => setLines(lines.filter((_, j) => j !== i))}>Remove</button>])} empty="No items yet." />
    <button className="primary" disabled={!sup || lines.length === 0 || lines.some((l) => !l.unitCost || !(Number(l.quantity) > 0))} onClick={() => void create()}>Save as draft</button>
  </Card>);
}

function OrderDetail({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { can } = useAuth();
  const s = useAsync(() => get<Po>(`/api/purchasing/orders/${id}`), [id]);
  const [bat, setBat] = useState<Record<string, { no: string; mfg?: string; exp?: string }>>({});
  // One key per attempt: a retry of the same click is safe, but changing any entry starts a new receipt.
  const attempt = useRef<string | null>(null);
  const [recv, setRecv] = useState<Record<string, string>>({});
  const [ser, setSer] = useState<Record<string, string>>({});
  useEffect(() => { attempt.current = null; }, [recv, bat, ser]); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  async function act(fn: () => Promise<unknown>, done: string) { setErr(''); setOk(''); try { await fn(); setOk(done); s.reload(); onChanged(); } catch (x) { setErr(errText(x)); } }
  return (<Card title="Order details"><DataState s={s}>{(po) => (<>
    <p><b>{po.poNumber}</b> · {po.supplierName} · <span className="tag">{po.status}</span> · {money(po.grandTotal)}</p>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <Table head={['SKU', 'Item', 'Ordered', 'Received', 'Cost', po.status === 'APPROVED' || po.status === 'PARTIALLY_RECEIVED' ? 'Receive now' : '']} rows={po.lines.map((l) => [l.sku, l.name, qty(l.orderedQty), qty(l.receivedQty), money(l.unitCost),
      (po.status === 'APPROVED' || po.status === 'PARTIALLY_RECEIVED') && can('purchase.receive')
        ? <span key="i"><input size={6} inputMode="decimal" aria-label={`Receive ${l.name}`} value={recv[l.id] ?? ''} onChange={(e) => setRecv({ ...recv, [l.id]: e.target.value })} />
            {l.trackingMode === 'SERIAL' && <textarea rows={3} placeholder="One serial / IMEI per line" aria-label={`Serial numbers for ${l.name}`} value={ser[l.id] ?? ''} onChange={(e) => setSer({ ...ser, [l.id]: e.target.value })} />}
            {l.trackingMode === 'BATCH' && <span className="row"><input size={10} placeholder="Batch no." aria-label={`Batch number for ${l.name}`} value={bat[l.id]?.no ?? ''} onChange={(e) => setBat({ ...bat, [l.id]: { ...bat[l.id], no: e.target.value } })} />
              <label>Made <input type="date" aria-label={`Manufacture date for ${l.name}`} value={bat[l.id]?.mfg ?? ''} onChange={(e) => setBat({ ...bat, [l.id]: { ...bat[l.id], mfg: e.target.value } })} /></label>
              <label>Expires{l.expiryTracked ? ' *' : ''} <input type="date" aria-label={`Expiry date for ${l.name}`} value={bat[l.id]?.exp ?? ''} onChange={(e) => setBat({ ...bat, [l.id]: { ...bat[l.id], exp: e.target.value } })} /></label></span>}</span> : ''])} />
    <div className="row">
      {po.status === 'DRAFT' && can('purchase.approve') && <button className="primary" onClick={() => void act(() => post(`/api/purchasing/orders/${po.id}/approve`, { version: po.version }), 'Order approved.')}>Approve</button>}
      {(po.status === 'APPROVED' || po.status === 'PARTIALLY_RECEIVED') && can('purchase.receive') && <button className="primary" disabled={!po.lines.some((l) => Number(recv[l.id]) > 0)} onClick={() => void act(async () => {
        const chosen = po.lines.filter((l) => Number(recv[l.id]) > 0);
        const serialsOf = (id: string) => (ser[id] ?? '').split(/[\n,;]+/).map((x) => x.trim()).filter(Boolean);
        for (const l of chosen) {
          if (l.trackingMode === 'SERIAL') {
            const n = serialsOf(l.id).length;
            if (!Number.isInteger(Number(recv[l.id]))) throw new Error(`${l.name} is received in whole units.`);
            if (n !== Number(recv[l.id])) throw new Error(`${l.name}: you entered ${n} serial number${n === 1 ? '' : 's'} for ${recv[l.id]} unit${Number(recv[l.id]) === 1 ? '' : 's'}. They must match.`);
          }
          if (l.trackingMode === 'BATCH' && !(bat[l.id]?.no ?? '').trim()) throw new Error(`Enter the batch number for ${l.name}.`);
          if (l.trackingMode === 'BATCH' && l.expiryTracked && !bat[l.id]?.exp) throw new Error(`${l.name} expires, so enter the expiry date from the pack.`);
          if (l.trackingMode === 'BATCH' && bat[l.id]?.mfg && bat[l.id]?.exp && bat[l.id].exp! < bat[l.id].mfg!) throw new Error(`The expiry date for ${l.name} is before its manufacture date.`);
        }
        await post('/api/purchasing/receipts', { locationId: po.locationId, supplierId: po.supplierId, poId: po.id,
          idempotencyKey: (attempt.current ??= `ui-${crypto.randomUUID()}`),
          lines: chosen.map((l) => ({ poLineId: l.id, variantId: l.variantId, quantity: recv[l.id],
            ...(l.trackingMode === 'SERIAL' ? { serials: serialsOf(l.id) } : {}),
            ...(l.trackingMode === 'BATCH' ? { newBatch: { batchNo: bat[l.id].no.trim(), ...(bat[l.id].mfg ? { mfgDate: bat[l.id].mfg } : {}), ...(bat[l.id].exp ? { expiryDate: bat[l.id].exp } : {}) } } : {}) })) });
        setRecv({}); setBat({}); setSer({});
      }, 'Goods received into stock.')}>Receive goods</button>}
      {(po.status === 'DRAFT' || po.status === 'APPROVED') && <button className="danger" onClick={() => { const reason = window.prompt('Why is this order being cancelled?'); if (reason && reason.trim().length >= 3) void act(() => post(`/api/purchasing/orders/${po.id}/cancel`, { reason: reason.trim() }), 'Order cancelled.'); }}>Cancel order</button>}
    </div>
    <p className="muted">Batch items need the batch number from the pack; items that expire also need the expiry date. Serial-numbered items need one serial number (IMEI for phones) per unit, one per line.</p>
  </>)}</DataState></Card>);
}
