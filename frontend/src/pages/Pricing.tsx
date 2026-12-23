import { useState } from 'react';
import { get, post, qs } from '../api/client';
import { lookupOne } from '../api/lookup';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, money, useAsync, when } from '../components/ui';

interface Promo { id: string; name: string; kind: string; value: number; variantId?: string; minQty?: number; validFrom: string; validTo: string; active: boolean; version: number; }
interface Account { balance: number; rupeeValue: number; history: { kind: string; points: number; note?: string; at?: string }[]; }
interface Customer { id: string; name: string; phone?: string; }
const iso = (d: Date) => d.toISOString().slice(0, 10);

export default function PricingPage() {
  const { can } = useAuth();
  const list = useAsync(() => get<Promo[]>('/api/pricing/promotions'), []);
  const [err, setErr] = useState('');
  const today = new Date(); const [v, setV] = useState({ name: '', kind: 'PERCENT_OFF', value: '', code: '', from: iso(today), to: iso(new Date(today.getTime() + 30 * 864e5)) });
  async function create(e: React.FormEvent) {
    e.preventDefault(); setErr('');
    try { const hit = v.code.trim() ? await lookupOne(v.code) : null; await post('/api/pricing/promotions', { name: v.name.trim(), kind: v.kind, value: v.value, variantId: hit?.variantId, validFrom: v.from, validTo: v.to }); setV({ ...v, name: '', value: '', code: '' }); list.reload(); } catch (x) { setErr(errText(x)); }
  }
  async function toggle(p: Promo) { setErr(''); try { await post(`/api/pricing/promotions/${p.id}/${p.active ? 'disable' : 'enable'}?version=${p.version}`); list.reload(); } catch (x) { setErr(errText(x)); } }
  return (<>
    <h1>Offers and loyalty</h1>
    {err && <Notice kind="error">{err}</Notice>}
    {can('pricing.manage') && <Card title="New offer">
      <form onSubmit={create}><div className="row">
        <Field label="Name"><input value={v.name} onChange={(e) => setV({ ...v, name: e.target.value })} required /></Field>
        <Field label="Type"><select value={v.kind} onChange={(e) => setV({ ...v, kind: e.target.value })}><option value="PERCENT_OFF">Percent off</option><option value="AMOUNT_OFF">Rupees off each unit</option></select></Field>
        <Field label={v.kind === 'PERCENT_OFF' ? 'Percent' : 'Rupees'}><input size={6} inputMode="decimal" value={v.value} onChange={(e) => setV({ ...v, value: e.target.value })} required /></Field>
        <Field label="Item (barcode or SKU)" hint="Empty = every item"><input value={v.code} onChange={(e) => setV({ ...v, code: e.target.value })} /></Field>
        <Field label="From"><input type="date" value={v.from} onChange={(e) => setV({ ...v, from: e.target.value })} /></Field>
        <Field label="To"><input type="date" value={v.to} onChange={(e) => setV({ ...v, to: e.target.value })} /></Field>
        <button className="primary">Add offer</button></div></form>
    </Card>}
    <Card title="Offers"><DataState s={list}>{(r) => <Table head={['Name', 'Offer', 'Applies to', 'Dates', 'Status', '']} rows={r.map((p) => [p.name, p.kind === 'PERCENT_OFF' ? `${p.value}% off` : `${money(p.value)} off`, p.variantId ? 'one item' : 'all items', `${p.validFrom} to ${p.validTo}`, p.active ? 'on' : 'off',
      can('pricing.manage') ? <button key="t" onClick={() => void toggle(p)}>{p.active ? 'Turn off' : 'Turn on'}</button> : ''])} empty="No offers yet." />}</DataState></Card>
    {can('loyalty.read') && <Loyalty />}
  </>);
}

function Loyalty() {
  const { can } = useAuth();
  const [q, setQ] = useState(''); const [found, setFound] = useState<Customer[]>([]); const [acct, setAcct] = useState<{ c: Customer; a: Account } | null>(null); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const [pts, setPts] = useState(''); const [reason, setReason] = useState('');
  async function act(kind: 'redeem' | 'adjust') {
    if (!acct) return; setErr(''); setOk('');
    const n = Number.parseInt(pts, 10);
    if (!Number.isInteger(n) || n === 0 || (kind === 'redeem' && n < 0)) { setErr(kind === 'redeem' ? 'Enter a whole number of points above zero.' : 'Enter a whole number of points (negative to remove).'); return; }
    if (kind === 'adjust' && !reason.trim()) { setErr('A reason is needed for every adjustment.'); return; }
    try {
      if (kind === 'redeem') { const r = await post<{ pointsRedeemed: number; storeCreditAdded: number }>('/api/loyalty/redeem', { customerId: acct.c.id, points: n }); setOk(`${r.pointsRedeemed} points redeemed into ${money(r.storeCreditAdded)} store credit.`); }
      else { await post('/api/loyalty/adjust', { customerId: acct.c.id, points: n, reason: reason.trim() }); setOk('Points adjusted.'); }
      setPts(''); setReason(''); setAcct({ c: acct.c, a: await get<Account>(`/api/loyalty/customers/${acct.c.id}`) });
    } catch (x) { setErr(errText(x)); }
  }
  async function find(e: React.FormEvent) { e.preventDefault(); setErr(''); try { setFound((await get<{ items: Customer[] }>('/api/sales/customers' + qs({ q, limit: 5 }))).items); } catch (x) { setErr(errText(x)); } }
  async function open(c: Customer) { setErr(''); try { setAcct({ c, a: await get<Account>(`/api/loyalty/customers/${c.id}`) }); setFound([]); } catch (x) { setErr(errText(x)); } }
  return (<Card title="Customer loyalty points">
    {err && <Notice kind="error">{err}</Notice>}
    <form className="row" onSubmit={find}><Field label="Customer name or phone"><input value={q} onChange={(e) => setQ(e.target.value)} /></Field><button>Find</button></form>
    {found.map((c) => <div key={c.id}><button onClick={() => void open(c)}>{c.name} {c.phone}</button></div>)}
    {acct && <><p><b>{acct.c.name}</b>: {acct.a.balance} points, worth {money(acct.a.rupeeValue)}.</p>
      {ok && <Notice kind="ok">{ok}</Notice>}
      <div className="row">
        <Field label="Points"><input size={6} inputMode="numeric" value={pts} onChange={(e) => setPts(e.target.value)} /></Field>
        {can('loyalty.redeem') && <button onClick={() => void act('redeem')}>Redeem to store credit</button>}
        {can('loyalty.manage') && <><Field label="Reason (adjustments)"><input value={reason} onChange={(e) => setReason(e.target.value)} /></Field><button onClick={() => void act('adjust')}>Adjust points</button></>}
      </div>
      <Table head={['When', 'Type', 'Points', 'Note']} rows={acct.a.history.map((h) => [h.at ? when(h.at) : '', h.kind, h.points, h.note ?? ''])} empty="No history." /></>}
  </Card>);
}
