import { useState } from 'react';
import { get, post, qs } from '../api/client';
import { Card, Field, Notice, Table, errText, money, qty } from '../components/ui';

interface Line { id: string; sku: string; name: string; quantity: number; returnedQty: number; unitPrice: number; lineTotal: number; }
interface Sale { id: string; invoiceNo: string; locationId: string; total: number; customerName?: string; lines: Line[]; }
interface Till { id: string; code: string; openShiftId?: string; }
interface Sel { qty: string; disposition: 'RESTOCK' | 'DAMAGED'; serials: string; }

export default function ReturnsPage() {
  const [no, setNo] = useState(''); const [sale, setSale] = useState<Sale | null>(null); const [sel, setSel] = useState<Record<string, Sel>>({});
  const [reason, setReason] = useState(''); const [method, setMethod] = useState('CASH'); const [ref, setRef] = useState('');
  const [tills, setTills] = useState<Till[]>([]); const [shiftId, setShiftId] = useState(''); const [err, setErr] = useState(''); const [done, setDone] = useState('');
  async function find(e: React.FormEvent) {
    e.preventDefault(); setErr(''); setDone(''); setSale(null); setSel({});
    try {
      const s = await get<Sale>('/api/sales/invoices/by-number' + qs({ number: no.trim() })); setSale(s);
      const t = await get<Till[]>('/api/sales/tills' + qs({ locationId: s.locationId })); setTills(t.filter((x) => x.openShiftId)); setShiftId(t.find((x) => x.openShiftId)?.openShiftId ?? '');
    } catch (x) { setErr(errText(x)); }
  }
  const upd = (id: string, patch: Partial<Sel>) => setSel({ ...sel, [id]: { ...({ qty: '', disposition: 'RESTOCK', serials: '' } as Sel), ...sel[id], ...patch } });
  const chosen = sale ? sale.lines.filter((l) => Number(sel[l.id]?.qty) > 0) : [];
  async function submit() {
    if (!sale) return; setErr('');
    try {
      const r = await post<{ creditNoteNo: string; total: number }>('/api/sales/returns', {
        saleId: sale.id, shiftId: method === 'CASH' ? shiftId || undefined : undefined, reason: reason.trim(), refundMethod: method, refundReference: ref.trim() || undefined,
        lines: chosen.map((l) => ({ saleLineId: l.id, quantity: sel[l.id].qty, disposition: sel[l.id].disposition, ...(sel[l.id].serials.trim() ? { serials: sel[l.id].serials.split(/[\s,]+/).filter(Boolean).map((x) => x.toUpperCase()) } : {}) })) });
      setDone(`Credit note ${r.creditNoteNo} for ${money(r.total)} issued.`); setSale(null); setSel({}); setReason(''); setNo('');
    } catch (x) { setErr(errText(x)); }
  }
  return (<>
    <h1>Returns</h1>
    <form className="row" onSubmit={find}><Field label="Invoice number"><input value={no} onChange={(e) => setNo(e.target.value)} placeholder="INV/2026-27/000001" required /></Field><button>Find invoice</button></form>
    {err && <Notice kind="error">{err}</Notice>}{done && <Notice kind="ok">{done}</Notice>}
    {sale && <Card title={`${sale.invoiceNo} · ${money(sale.total)}${sale.customerName ? ` · ${sale.customerName}` : ''}`}>
      <Table head={['SKU', 'Item', 'Sold', 'Already returned', 'Price', 'Return qty', 'Condition', 'Serial numbers (if any)']} rows={sale.lines.map((l) => [l.sku, l.name, qty(l.quantity), qty(l.returnedQty), money(l.unitPrice),
        <input key="q" size={5} inputMode="decimal" aria-label={`Return quantity of ${l.name}`} value={sel[l.id]?.qty ?? ''} onChange={(e) => upd(l.id, { qty: e.target.value })} />,
        <select key="d" aria-label={`Condition of ${l.name}`} value={sel[l.id]?.disposition ?? 'RESTOCK'} onChange={(e) => upd(l.id, { disposition: e.target.value as Sel['disposition'] })}><option value="RESTOCK">Resellable</option><option value="DAMAGED">Damaged</option></select>,
        <input key="s" aria-label={`Serials of ${l.name}`} value={sel[l.id]?.serials ?? ''} onChange={(e) => upd(l.id, { serials: e.target.value })} />])} />
      <div className="row">
        <Field label="Reason"><input value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <Field label="Refund by"><select value={method} onChange={(e) => setMethod(e.target.value)}><option value="CASH">Cash</option><option value="UPI">UPI</option><option value="CARD">Card</option><option value="STORE_CREDIT">Store credit</option></select></Field>
        {method === 'CASH' && <Field label="Till paying the cash"><select value={shiftId} onChange={(e) => setShiftId(e.target.value)}><option value="">No till open</option>{tills.map((t) => <option key={t.id} value={t.openShiftId}>{t.code}</option>)}</select></Field>}
        {(method === 'UPI' || method === 'CARD') && <Field label="Refund reference"><input value={ref} onChange={(e) => setRef(e.target.value)} /></Field>}
        <button className="primary" disabled={chosen.length === 0 || reason.trim().length < 3 || (method === 'CASH' && !shiftId)} onClick={() => void submit()}>Issue credit note</button>
      </div>
    </Card>}
  </>);
}
