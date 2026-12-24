import { useState } from 'react';
import { get, post, qs } from '../api/client';
import { Card, DataState, Field, Notice, Table, errText, money, qty, useAsync, when } from '../components/ui';
import { amountInWords, hsnSummary, receiptText, type ReceiptSale } from '../lib/receipt';
import { useAuth } from '../auth';

interface Row { id: string; invoiceNo: string; soldAt: string; customerName?: string; customerPhone?: string; locationName: string; total: number; cashier: string; returned: number; onCredit: number; status: string; }
interface Page { items: Row[]; total: number; limit: number; offset: number; }
interface Sale extends ReceiptSale { id: string; tendered: number; cess: number; customerId?: string; locationId: string; }
interface NoteLine { sku: string; name: string; hsnSac?: string; gstRatePct?: number; quantity: number; taxable: number; tax: number; total: number; }
interface Note { id: string; creditNoteNo: string; issuedAt: string; reason: string; refundMethod: string; taxable: number; tax: number; total: number; lines: NoteLine[]; }
interface Doc { sale: Sale; recipient?: { name: string; phone?: string; gstin?: string; stateCode?: string; address?: string }; creditNotes: Note[]; onCredit: number; returned: number; status: string; }

const STATUS: Record<string, string> = { PAID: 'Paid', ON_CREDIT: 'On credit', PART_RETURNED: 'Part returned', RETURNED: 'Returned' };
const fmt = { money: (v: number) => money(v), qty: (v: number) => qty(v), when: (iso: string) => when(iso) };
const PAGE = 25;
const iso = (d: Date) => d.toISOString().slice(0, 10);

/** Invoice register: find any invoice, see it laid out for A4 (or print the 80 mm till copy), see its credit notes. Read-only: sales are made at the counter. */
export default function InvoicesPage() {
  const { can } = useAuth();
  const [q, setQ] = useState(''); const [from, setFrom] = useState(''); const [to, setTo] = useState(''); const [off, setOff] = useState(0);
  const [applied, setApplied] = useState({ q: '', from: '', to: '' });
  const list = useAsync(() => get<Page>('/api/sales/invoices' + qs({ q: applied.q, from: applied.from, to: applied.to, limit: PAGE, offset: off })), [applied, off]);
  const [openId, setOpenId] = useState('');
  const [mode, setMode] = useState<'a4' | 'till'>('a4');
  const doc = useAsync(async () => (openId ? get<Doc>(`/api/sales/invoices/${openId}/document`) : null), [openId]);
  function search(e: React.FormEvent) { e.preventDefault(); setOff(0); setApplied({ q: q.trim(), from, to }); }
  function today() { const t = iso(new Date()); setFrom(t); setTo(t); setOff(0); setApplied({ q: q.trim(), from: t, to: t }); }
  function print(m: 'a4' | 'till') { setMode(m); setTimeout(() => window.print(), 50); }

  return (<>
    <h1 className="noprint">Invoices</h1>
    <div className="noprint"><Card title="Find an invoice">
      <form className="row" onSubmit={search}>
        <Field label="Invoice number, customer name or phone"><input value={q} onChange={(e) => setQ(e.target.value)} placeholder="INV/26-27/000075" /></Field>
        <Field label="From"><input type="date" value={from} max={to || undefined} onChange={(e) => setFrom(e.target.value)} /></Field>
        <Field label="To"><input type="date" value={to} min={from || undefined} onChange={(e) => setTo(e.target.value)} /></Field>
        <button className="primary" type="submit">Search</button> <button type="button" onClick={today}>Today</button>
        <button type="button" onClick={() => { setQ(''); setFrom(''); setTo(''); setOff(0); setApplied({ q: '', from: '', to: '' }); }}>Clear</button>
      </form>
      <DataState s={list} what="invoices">{(p) => (<>
        <Table head={['Invoice', 'Date', 'Customer', 'Location', 'Total', 'Status', '']} empty="No invoices match."
          rows={p.items.map((r) => [r.invoiceNo, when(r.soldAt), r.customerName ? `${r.customerName}${r.customerPhone ? ' · ' + r.customerPhone : ''}` : 'Walk-in', r.locationName, money(r.total),
            <span className="tag" key="s">{STATUS[r.status] ?? r.status}</span>, <button key="b" aria-label={`Open ${r.invoiceNo}`} onClick={() => { setOpenId(r.id); window.scrollTo({ top: 0 }); }}>Open</button>])} />
        <div className="row">
          <button disabled={off === 0} onClick={() => setOff(Math.max(0, off - PAGE))}>Newer</button>
          <span className="muted">{p.total === 0 ? 0 : off + 1}–{Math.min(off + PAGE, p.total)} of {p.total}</span>
          <button disabled={off + PAGE >= p.total} onClick={() => setOff(off + PAGE)}>Older</button>
        </div>
      </>)}</DataState>
    </Card></div>
    {openId && <DataState s={doc} what="invoice">{(d) => d && <Sheet d={d} mode={mode} onPrint={print} onClose={() => setOpenId('')} canReturn={can('sale.return')} />}</DataState>}
  </>);
}

function Sheet({ d, mode, onPrint, onClose, canReturn }: { d: Doc; mode: 'a4' | 'till'; onPrint: (m: 'a4' | 'till') => void; onClose: () => void; canReturn: boolean }) {
  const s = d.sale; const seller = s.seller; const hs = hsnSummary(s.lines);
  const [copied, setCopied] = useState('');
  const till = receiptText({ ...s, customerName: d.recipient?.name ?? s.customerName }, fmt);
  async function copy() { try { await navigator.clipboard.writeText(till); setCopied('Copied.'); } catch { setCopied('Copy was blocked by the browser.'); } }
  return (<div className={mode === 'a4' ? 'a4-sheet' : 'receipt-sheet'}>
    <Card title={`Invoice ${s.invoiceNo}`} actions={<span className="noprint">
      <button className="primary" onClick={() => onPrint('a4')}>Print A4</button> <button onClick={() => onPrint('till')}>Print 80 mm copy</button> <button onClick={() => void copy()}>Copy text</button> <button onClick={onClose}>Close</button></span>}>
      {copied && <Notice kind="info">{copied}</Notice>}
      {mode === 'till' ? <pre className="receipt" aria-label={`Till copy of ${s.invoiceNo}`}>{till}</pre> : (<>
        <div className="invoice-head">
          <div>
            <strong>{seller?.legalName}</strong>{seller?.locationName && seller.locationName !== seller.legalName ? <div>{seller.locationName}</div> : null}
            {seller?.address && <div>{seller.address}</div>}{seller?.gstin && <div>GSTIN {seller.gstin}</div>}
          </div>
          <div className="invoice-meta">
            <div><strong>Invoice no.</strong> {s.invoiceNo}</div><div><strong>Date</strong> {when(s.soldAt)}</div>
            <div><span className="tag">{STATUS[d.status] ?? d.status}</span></div>
          </div>
        </div>
        <div className="invoice-to"><strong>Bill to</strong>{d.recipient ? (<>
          <div>{d.recipient.name}{d.recipient.phone ? ` · ${d.recipient.phone}` : ''}</div>{d.recipient.address && <div>{d.recipient.address}</div>}
          {d.recipient.gstin && <div>GSTIN {d.recipient.gstin}</div>}{d.recipient.gstin && <div>Place of supply: state code {d.recipient.gstin.slice(0, 2)}</div>}</>) : <div>Walk-in customer</div>}</div>
        <table className="table"><thead><tr><th>#</th><th>Item</th><th>HSN/SAC</th><th>Qty</th><th>Rate</th><th>Taxable</th><th>GST %</th><th>Amount</th></tr></thead><tbody>
          {s.lines.map((l, i) => <tr key={i}><td>{i + 1}</td><td>{l.name}<div className="muted">{l.sku}</div></td><td>{l.hsnSac ?? '—'}</td><td>{qty(l.quantity)}</td><td>{money(l.unitPrice)}</td><td>{l.taxable === undefined ? '—' : money(l.taxable)}</td><td>{l.gstRatePct ?? '—'}</td><td>{money(l.lineTotal)}</td></tr>)}
        </tbody></table>
        <table className="table invoice-totals"><tbody>
          <tr><td>Taxable value</td><td>{money(s.taxable)}</td></tr>
          {(s.cgst > 0 || s.sgst > 0) && <><tr><td>CGST</td><td>{money(s.cgst)}</td></tr><tr><td>SGST</td><td>{money(s.sgst)}</td></tr></>}
          {s.igst > 0 && <tr><td>IGST</td><td>{money(s.igst)}</td></tr>}{s.cess > 0 && <tr><td>Cess</td><td>{money(s.cess)}</td></tr>}
          {s.roundOff !== 0 && <tr><td>Round-off</td><td>{money(s.roundOff)}</td></tr>}
          <tr><th>Total</th><th>{money(s.total)}</th></tr>
        </tbody></table>
        <p><strong>In words:</strong> {amountInWords(s.total)}</p>
        {hs && <><h3>HSN/SAC summary</h3><Table head={['HSN/SAC', 'GST %', 'Taxable', 'Tax']} rows={hs.map((g) => [g.hsn, g.rate, money(g.taxable), money(g.tax)])} /></>}
        <h3>Payment</h3>
        <Table head={['Method', 'Amount', 'Reference']} rows={s.payments.map((p) => [p.method, money(p.amount), p.reference ? `${p.reference}${p.verification === 'MANUAL_CONFIRMED_BY_CASHIER' ? ' (confirmed by cashier)' : ''}` : '—'])} />
        {d.onCredit > 0 && <Notice kind="warn">{money(d.onCredit)} of this invoice was left on credit. Collect it below; dues are tracked per customer, not per invoice.</Notice>}
        {d.creditNotes.length > 0 && <><h3>Credit notes</h3>{d.creditNotes.map((n) => (
          <div key={n.id} className="credit-note"><p><strong>{n.creditNoteNo}</strong> · {when(n.issuedAt)} · refunded by {n.refundMethod.replace('_', ' ').toLowerCase()} · “{n.reason}”</p>
            <Table head={['Item', 'HSN/SAC', 'Qty', 'Taxable', 'Tax', 'Total']} rows={[...n.lines.map((l) => [`${l.name} (${l.sku})`, l.hsnSac ?? '—', qty(l.quantity), money(l.taxable), money(l.tax), money(l.total)]), ['Credit note total', '', '', money(n.taxable), money(n.tax), money(n.total)]]} />
          </div>))}</>}
        <p className="muted">Cashier {s.cashier}. This is an invoice generated by the shop's system; its layout has not been reviewed by a tax professional.</p>
        {s.customerId && <div className="noprint"><CollectPanel customerId={s.customerId} locationId={s.locationId} /></div>}
        {canReturn && <p className="noprint muted">To take items back, use Returns and enter {s.invoiceNo}.</p>}
      </>)}
    </Card>
  </div>);
}

interface Cust { dues: number; storeCredit: number; name: string; }
interface Till { id: string; code: string; openShiftId?: string; }

/** Takes money against what the customer owes (all invoices together). Cash goes into an open till shift; UPI and card need the reference after the money has arrived. */
function CollectPanel({ customerId, locationId }: { customerId: string; locationId: string }) {
  const cust = useAsync(() => get<Cust>(`/api/sales/customers/${customerId}`), [customerId]);
  const tills = useAsync(() => get<Till[]>('/api/sales/tills' + qs({ locationId })), [locationId]);
  const [amount, setAmount] = useState(''); const [method, setMethod] = useState('CASH'); const [ref, setRef] = useState(''); const [shift, setShift] = useState('');
  const [msg, setMsg] = useState(''); const [err, setErr] = useState(''); const [busy, setBusy] = useState(false);
  async function submit(e: React.FormEvent) {
    e.preventDefault(); setErr(''); setMsg(''); setBusy(true);
    try {
      const r = await post<{ receiptNo: string; amount: number }>('/api/sales/receipts', { customerId, locationId, amount, method, reference: method === 'CASH' ? undefined : ref, shiftId: method === 'CASH' ? shift : undefined });
      setMsg(`Receipt ${r.receiptNo} recorded for ${money(r.amount)}.`); setAmount(''); setRef(''); cust.reload();
    } catch (x) { setErr(errText(x)); } finally { setBusy(false); }
  }
  const open = (tills.data ?? []).filter((t) => t.openShiftId);
  return (<DataState s={cust} what="customer">{(c) => (<>
    <h3>Customer dues</h3>
    <p>{c.name} owes <strong>{money(c.dues)}</strong> in total{c.storeCredit > 0 ? ` and holds ${money(c.storeCredit)} store credit` : ''}.</p>
    {msg && <Notice kind="ok">{msg}</Notice>}{err && <Notice kind="error">{err}</Notice>}
    {c.dues > 0 && <form className="row" onSubmit={(e) => void submit(e)}>
      <Field label="Amount received (₹)"><input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder={String(c.dues)} /></Field>
      <Field label="Method"><select value={method} onChange={(e) => setMethod(e.target.value)}><option>CASH</option><option>UPI</option><option>CARD</option></select></Field>
      {method === 'CASH' ? <Field label="Into till" hint={open.length ? undefined : 'No till has an open shift here.'}><select value={shift} onChange={(e) => setShift(e.target.value)}><option value="">Choose…</option>{open.map((t) => <option key={t.id} value={t.openShiftId}>{t.code}</option>)}</select></Field>
        : <Field label="Payment reference" hint="Enter it after confirming the money arrived."><input value={ref} onChange={(e) => setRef(e.target.value)} /></Field>}
      <button className="primary" disabled={busy || !amount || (method === 'CASH' ? !shift : ref.trim().length < 4)}>Record payment</button>
    </form>}
  </>)}</DataState>);
}
