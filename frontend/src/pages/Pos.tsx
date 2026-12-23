import { useEffect, useMemo, useReducer, useRef, useState } from 'react';
import { ApiError, get, post, qs } from '../api/client';
import { lookupOne } from '../api/lookup';
import { cartReducer, previewTotal, toSaleLines } from '../lib/cart';
import { formatINR, parsePaise, toDecimal } from '../lib/money';
import { enqueueSale, newClientSaleId, queueSize, syncQueue, type SyncResponse } from '../lib/offlineQueue';
import { Card, DataState, Field, Notice, Table, errText, money, qty, useAsync, when } from '../components/ui';

interface Loc { id: string; code: string; name: string; }
interface Till { id: string; code: string; name: string; openShiftId?: string; }
interface Shift { id: string; tillCode: string; status: string; openedAt: string; openingFloat: number; expectedCash?: number; countedCash?: number; variance?: number; }
interface Customer { id: string; name: string; phone?: string; }
interface SaleOut { id: string; invoiceNo: string; soldAt: string; total: number; taxable: number; cgst: number; sgst: number; igst: number; roundOff: number; tendered: number; changeGiven: number; cashier: string; customerName?: string;
  lines: { name: string; sku: string; quantity: number; unitPrice: number; lineTotal: number }[]; payments: { method: string; amount: number; reference?: string; verification?: string }[]; }
interface Pay { method: 'CASH' | 'UPI' | 'CARD' | 'CREDIT' | 'STORE_CREDIT'; amount: string; reference: string; }

export default function PosPage() {
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [locId, setLocId] = useState('');
  useEffect(() => { if (!locId && locs.data?.length) setLocId(locs.data[0].id); }, [locs.data, locId]);
  const tills = useAsync(async () => (locId ? get<Till[]>('/api/sales/tills' + qs({ locationId: locId })) : []), [locId]);
  const [tillId, setTillId] = useState(''); const [shift, setShift] = useState<Shift | null>(null);
  const [offline, setOffline] = useState(queueSize());

  return (<>
    <h1>Counter</h1>
    <OfflineBar count={offline} onChange={setOffline} />
    <div className="row">
      <Field label="Location"><select value={locId} onChange={(e) => { setLocId(e.target.value); setTillId(''); setShift(null); }}>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code} – {l.name}</option>)}</select></Field>
      <Field label="Till"><select value={tillId} onChange={(e) => { setTillId(e.target.value); setShift(null); }}><option value="">Choose…</option>{tills.data?.map((t) => <option key={t.id} value={t.id}>{t.code}{t.openShiftId ? ' (open)' : ''}</option>)}</select></Field>
    </div>
    <DataState s={locs}>{() => null}</DataState>
    {tillId && <ShiftGate tillId={tillId} till={tills.data?.find((t) => t.id === tillId)} shift={shift} setShift={setShift} reloadTills={tills.reload} />}
    {shift && shift.status === 'OPEN' && <Register shift={shift} onQueued={() => setOffline(queueSize())} />}
  </>);
}

function OfflineBar({ count, onChange }: { count: number; onChange: (n: number) => void }) {
  const [msg, setMsg] = useState<{ kind: 'ok' | 'warn' | 'error'; text: string } | null>(null); const [busy, setBusy] = useState(false);
  const [online, setOnline] = useState(navigator.onLine);
  useEffect(() => { const on = () => setOnline(true), off = () => setOnline(false); window.addEventListener('online', on); window.addEventListener('offline', off); return () => { window.removeEventListener('online', on); window.removeEventListener('offline', off); }; }, []);
  async function sync() {
    setBusy(true);
    const r = await syncQueue((sales) => post<SyncResponse>('/api/offline/sales/sync', { sales }));
    onChange(queueSize()); setBusy(false);
    setMsg(r.error ? { kind: 'error', text: `${r.error} ${r.remaining} sale(s) are still waiting.` }
      : { kind: r.parked ? 'warn' : 'ok', text: `${r.created} billed, ${r.duplicates} already billed${r.parked ? `, ${r.parked} could not be billed and are waiting for a manager under Admin → Offline exceptions` : ''}.` });
  }
  if (online && count === 0 && !msg) return null;
  return (<div className="noprint">
    {!online && <Notice kind="warn">No connection. Sales are saved on this device only and are not billed until you are back online. Stock is not checked until then.</Notice>}
    {count > 0 && <Notice kind="warn">{count} sale(s) waiting to be sent. <button onClick={() => void sync()} disabled={busy || !online}>{busy ? 'Sending…' : 'Send now'}</button></Notice>}
    {msg && <Notice kind={msg.kind}>{msg.text}</Notice>}
  </div>);
}

function ShiftGate({ tillId, till, shift, setShift, reloadTills }: { tillId: string; till?: Till; shift: Shift | null; setShift: (s: Shift | null) => void; reloadTills: () => void }) {
  const [float, setFloat] = useState('0'); const [err, setErr] = useState(''); const [counted, setCounted] = useState(''); const [note, setNote] = useState(''); const [closing, setClosing] = useState(false);
  const [closed, setClosed] = useState<Shift | null>(null);
  useEffect(() => { setClosed(null); setErr(''); }, [tillId]);
  useEffect(() => { if (till?.openShiftId) get<Shift>(`/api/sales/shifts/${till.openShiftId}`).then(setShift).catch((e) => setErr(errText(e))); }, [till?.openShiftId, setShift]);
  async function open() { setErr(''); try { setShift(await post<Shift>('/api/sales/shifts', { tillId, openingFloat: toDecimal(parsePaise(float)) })); reloadTills(); } catch (e) { setErr(errText(e)); } }
  async function close() {
    if (!shift) return; setErr('');
    try { const c = await post<Shift>(`/api/sales/shifts/${shift.id}/close`, { countedCash: toDecimal(parsePaise(counted)), ...(note.trim() ? { note: note.trim() } : {}) }); setClosed(c); setShift(null); setClosing(false); reloadTills(); } catch (e) { setErr(errText(e)); }
  }
  return (<div className="noprint">
    {err && <Notice kind="error">{err}</Notice>}
    {closed && <Notice kind="ok">Shift closed. Counted {money(closed.countedCash)}; expected {money(closed.expectedCash)}; difference {money(closed.variance)}.</Notice>}
    {!shift && !closed && <Card title="Open the till"><div className="row"><Field label="Cash in the drawer (₹)"><input inputMode="decimal" value={float} onChange={(e) => setFloat(e.target.value)} /></Field><button className="primary" onClick={() => void open()}>Open shift</button></div></Card>}
    {shift && <Card title={`Shift on ${shift.tillCode}`} actions={!closing && <button onClick={() => setClosing(true)}>Close shift</button>}>
      <p className="muted">Opened {when(shift.openedAt)} with {money(shift.openingFloat)}.</p>
      {closing && <div className="row"><Field label="Cash counted in the drawer (₹)" hint="Count the cash first; the expected amount is shown after closing."><input aria-label="Cash counted" inputMode="decimal" value={counted} onChange={(e) => setCounted(e.target.value)} autoFocus /></Field>
        <Field label="Note" hint="Needed if the count differs from what the system expects."><input aria-label="Closing note" value={note} onChange={(e) => setNote(e.target.value)} /></Field>
        <button className="primary" disabled={!counted} onClick={() => void close()}>Close shift</button><button onClick={() => setClosing(false)}>Cancel</button></div>}
    </Card>}
  </div>);
}

function Register({ shift, onQueued }: { shift: Shift; onQueued: () => void }) {
  const [cart, dispatch] = useReducer(cartReducer, []);
  const [code, setCode] = useState(''); const [msg, setMsg] = useState<string>(''); const [err, setErr] = useState('');
  const [pays, setPays] = useState<Pay[]>([{ method: 'CASH', amount: '', reference: '' }]);
  const [customer, setCustomer] = useState<Customer | null>(null); const [custQ, setCustQ] = useState(''); const [matches, setMatches] = useState<Customer[]>([]);
  const [serialIn, setSerialIn] = useState<Record<string, string>>({});
  const [sale, setSale] = useState<SaleOut | null>(null); const [busy, setBusy] = useState(false);
  const attemptKey = useRef(newClientSaleId());
  const total = useMemo(() => previewTotal(cart), [cart]);
  const paid = pays.reduce((s, p) => { try { return p.amount ? s + parsePaise(p.amount) : s; } catch { return s; } }, 0n);

  async function scan(e: React.FormEvent) {
    e.preventDefault(); const c = code.trim(); if (!c) return; setErr(''); setMsg('');
    try {
      const h = await lookupOne(c);
      if (h.standardSellingPrice === undefined || h.standardSellingPrice === null) { setErr(`${h.name} has no selling price set. It cannot be sold until a price is set.`); return; }
      dispatch({ type: 'add', item: { variantId: h.variantId, sku: h.sku, name: h.variantName ? `${h.name} – ${h.variantName}` : h.name, unitPrice: toDecimal(parsePaise(h.standardSellingPrice)), mrp: h.standardMrp?.toString(), serial: h.trackingMode === 'SERIAL' } });
      setCode('');
    } catch (x) { setErr(errText(x)); }
  }
  async function findCustomer(e: React.FormEvent) { e.preventDefault(); try { setMatches((await get<{ items: Customer[] }>('/api/sales/customers' + qs({ q: custQ, limit: 5 }))).items); } catch (x) { setErr(errText(x)); } }

  const due = total - paid;
  const cashOnly = pays.length === 1 && pays[0].method === 'CASH';
  function buildSale() {
    return { shiftId: shift.id, customerId: customer?.id, lines: toSaleLines(cart),
      payments: pays.filter((p) => p.amount).map((p) => ({ method: p.method, amount: toDecimal(parsePaise(p.amount)), ...(p.reference ? { reference: p.reference.trim() } : {}) })),
      idempotencyKey: attemptKey.current };
  }
  async function finish() {
    setErr(''); setBusy(true);
    try {
      const body = buildSale();
      if (body.lines.length === 0) throw new Error('Add at least one item.');
      for (const p of pays) if (p.method === 'UPI' && p.amount && !p.reference.trim()) throw new Error('Enter the UPI reference only after the money has been received in your account.');
      const s = await post<SaleOut>('/api/sales/invoices', body);
      setSale(s); dispatch({ type: 'clear' }); setPays([{ method: 'CASH', amount: '', reference: '' }]); setCustomer(null); attemptKey.current = newClientSaleId();
    } catch (x) {
      if (x instanceof ApiError && x.status === 0) {
        try {
          const body = buildSale(); enqueueSale(body); onQueued(); dispatch({ type: 'clear' }); setPays([{ method: 'CASH', amount: '', reference: '' }]); attemptKey.current = newClientSaleId();
          setMsg('No connection: the sale is saved on this device and will be billed when you are online. No invoice number yet.');
        } catch (q) { setErr(errText(q)); }
      } else setErr(errText(x));
    }
    setBusy(false);
  }

  if (sale) return <Receipt sale={sale} onDone={() => setSale(null)} />;
  return (<div className="pos">
    <div>
      <Card title="Add items">
        <form className="row" onSubmit={scan}><Field label="Scan barcode or type SKU"><input value={code} onChange={(e) => setCode(e.target.value)} autoFocus /></Field><button className="primary">Add</button></form>
        {err && <Notice kind="error">{err}</Notice>}{msg && <Notice kind="warn">{msg}</Notice>}
        <Table head={['Item', 'Price', 'Qty', 'Amount', '']} rows={cart.map((l) => [
          <>{l.name}<br /><small className="muted">{l.sku}</small></>, formatINR(parsePaise(l.unitPrice)),
          l.serial ? <div key="s"><small>{l.serials.length} unit(s)</small>{l.serials.map((s) => <div key={s}>{s} <button onClick={() => dispatch({ type: 'removeSerial', variantId: l.variantId, serial: s })} aria-label={`Remove ${s}`}>✕</button></div>)}
            <form onSubmit={(e) => { e.preventDefault(); dispatch({ type: 'addSerial', variantId: l.variantId, serial: serialIn[l.variantId] ?? '' }); setSerialIn({ ...serialIn, [l.variantId]: '' }); }}><input placeholder="Scan IMEI / serial" value={serialIn[l.variantId] ?? ''} onChange={(e) => setSerialIn({ ...serialIn, [l.variantId]: e.target.value })} /></form></div>
            : <input aria-label={`Quantity of ${l.name}`} size={4} inputMode="decimal" value={l.quantity} onChange={(e) => dispatch({ type: 'setQty', variantId: l.variantId, quantity: e.target.value })} />,
          Number(l.quantity) > 0 && /^\d+(\.\d{1,3})?$/.test(l.quantity) ? formatINR(previewTotal([l])) : '—',
          <button key="r" onClick={() => dispatch({ type: 'remove', variantId: l.variantId })} aria-label={`Remove ${l.name}`}>✕</button>])} empty="Scan an item to start." />
      </Card>
    </div>
    <div>
      <Card title="Customer">
        {customer ? <p>{customer.name} {customer.phone && <span className="muted">{customer.phone}</span>} <button onClick={() => setCustomer(null)}>Change</button></p>
          : <form className="row" onSubmit={findCustomer}><Field label="Name or phone (optional)"><input value={custQ} onChange={(e) => setCustQ(e.target.value)} /></Field><button>Find</button></form>}
        {!customer && matches.map((m) => <div key={m.id}><button onClick={() => { setCustomer(m); setMatches([]); }}>{m.name} {m.phone}</button></div>)}
      </Card>
      <Card title="Payment">
        <div className="total" aria-live="polite">{formatINR(total)}</div>
        <p className="muted">Shown before round-off. The invoice total is set by the server.</p>
        {pays.map((p, i) => (<div className="row" key={i}>
          <Field label="Method"><select value={p.method} onChange={(e) => setPays(pays.map((x, j) => j === i ? { ...x, method: e.target.value as Pay['method'] } : x))}><option>CASH</option><option>UPI</option><option>CARD</option><option>CREDIT</option><option>STORE_CREDIT</option></select></Field>
          <Field label="Amount (₹)"><input inputMode="decimal" size={8} value={p.amount} onChange={(e) => setPays(pays.map((x, j) => j === i ? { ...x, amount: e.target.value } : x))} /></Field>
          {(p.method === 'UPI' || p.method === 'CARD') && <Field label={p.method === 'UPI' ? 'UPI ref (after money arrives)' : 'Card slip ref'}><input value={p.reference} onChange={(e) => setPays(pays.map((x, j) => j === i ? { ...x, reference: e.target.value } : x))} /></Field>}
          {pays.length > 1 && <button onClick={() => setPays(pays.filter((_, j) => j !== i))}>Remove</button>}
        </div>))}
        <div className="row"><button onClick={() => setPays([...pays, { method: 'UPI', amount: toDecimal(due > 0n ? due : 0n), reference: '' }])}>Split payment</button>
          {cashOnly && total > 0n && <button onClick={() => setPays([{ ...pays[0], amount: toDecimal(total) }])}>Exact cash</button>}</div>
        <UpiHelper pays={pays} />
        <p>{cart.length === 0 ? 'Add items to see what is due.' : <>Entered {formatINR(paid)} · {due > 0n ? `still due ${formatINR(due)}` : due < 0n && cashOnly ? `change ${formatINR(-due)}` : due < 0n ? 'more than the bill' : 'matches'}</>}</p>
        <button className="primary" disabled={busy || cart.length === 0 || paid <= 0n || (due > 0n)} onClick={() => void finish()}>{busy ? 'Billing…' : 'Complete sale'}</button>
      </Card>
    </div>
  </div>);
}

function UpiHelper({ pays }: { pays: Pay[] }) {
  const upi = pays.find((p) => p.method === 'UPI' && p.amount);
  const [payload, setPayload] = useState<{ payload: string; warning?: string } | null>(null); const [err, setErr] = useState('');
  async function show() { setErr(''); try { setPayload(await get('/api/sales/upi-payload' + qs({ amount: toDecimal(parsePaise(upi!.amount)) }))); } catch (e) { setErr(errText(e)); } }
  if (!upi) return null;
  return (<div>
    <button onClick={() => void show()}>Show UPI payment link</button>{err && <Notice kind="error">{err}</Notice>}
    {payload && <Notice kind="warn"><code style={{ wordBreak: 'break-all' }}>{payload.payload}</code><br />{payload.warning ?? 'Showing this does not mean the customer paid. Check your bank app and enter the reference when the money arrives.'}</Notice>}
  </div>);
}

function Receipt({ sale, onDone }: { sale: SaleOut; onDone: () => void }) {
  return (<Card title={`Invoice ${sale.invoiceNo}`} actions={<span className="noprint"><button onClick={() => window.print()}>Print</button> <button className="primary" onClick={onDone}>Next customer</button></span>}>
    <div className="receipt">
      {`${when(sale.soldAt)}  ·  ${sale.cashier}${sale.customerName ? `  ·  ${sale.customerName}` : ''}\n\n`}
      {sale.lines.map((l) => `${l.name} (${l.sku})\n   ${qty(l.quantity)} × ${money(l.unitPrice)} = ${money(l.lineTotal)}\n`).join('')}
      {`\nTaxable ${money(sale.taxable)}   CGST ${money(sale.cgst)}   SGST ${money(sale.sgst)}   IGST ${money(sale.igst)}\nRound-off ${money(sale.roundOff)}\nTOTAL ${money(sale.total)}\n\n`}
      {sale.payments.map((p) => `${p.method} ${money(p.amount)}${p.reference ? ` ref ${p.reference}` : ''}${p.verification === 'MANUAL_CONFIRMED_BY_CASHIER' ? ' (confirmed by cashier)' : ''}\n`).join('')}
      {sale.changeGiven > 0 ? `Change ${money(sale.changeGiven)}\n` : ''}
    </div>
  </Card>);
}
