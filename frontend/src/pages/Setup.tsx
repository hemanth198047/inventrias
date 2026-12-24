import { useState } from 'react';
import { get, post, qs } from '../api/client';
import { useAuth } from '../auth';
import { BusinessDetails, LocationDetails } from './Business';
import { Card, DataState, Field, Notice, Table, errText, money, useAsync } from '../components/ui';

interface Loc { id: string; code: string; name: string; }
interface Page<T> { items: T[]; total: number; }
interface Supplier { id: string; code: string; name: string; gstin?: string; phone?: string; paymentTermsDays: number; active: boolean; }
interface Customer { id: string; name: string; phone?: string; dues: number; storeCredit: number; marketingConsent: boolean; }
interface Till { id: string; code: string; name: string; }

export default function SetupPage() {
  const { can } = useAuth();
  return (<><h1>Setup</h1>
    {can('settings.manage') && <BusinessDetails />}
    {can('location.manage') && <LocationDetails />}
    {can('till.manage') && <Tills />}
    {can('supplier.manage') && <Suppliers />}
    {can('customer.manage') && <Customers />}
  </>);
}

function useForm<T extends Record<string, string>>(init: T) {
  const [v, setV] = useState(init);
  return { v, set: (k: keyof T) => (e: React.ChangeEvent<HTMLInputElement | HTMLSelectElement>) => setV({ ...v, [k]: e.target.value }), reset: () => setV(init) };
}
const blank = (s: string) => (s.trim() === '' ? undefined : s.trim());

function Tills() {
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [loc, setLoc] = useState('');
  const loc0 = loc || locs.data?.[0]?.id || '';
  const tills = useAsync(async () => (loc0 ? get<Till[]>('/api/sales/tills' + qs({ locationId: loc0 })) : []), [loc0]);
  const f = useForm({ code: '', name: '' }); const [err, setErr] = useState('');
  async function add(e: React.FormEvent) { e.preventDefault(); setErr(''); try { await post('/api/sales/tills', { locationId: loc0, code: f.v.code.trim(), name: f.v.name.trim() }); f.reset(); tills.reload(); } catch (x) { setErr(errText(x)); } }
  return (<Card title="Tills (billing counters)">
    {err && <Notice kind="error">{err}</Notice>}
    <div className="row"><Field label="Location"><select value={loc0} onChange={(e) => setLoc(e.target.value)}>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code} – {l.name}</option>)}</select></Field></div>
    <DataState s={tills}>{(r) => <Table head={['Code', 'Name']} rows={r.map((t) => [t.code, t.name])} empty="No tills at this location yet." />}</DataState>
    <form className="row" onSubmit={add}><Field label="Code" hint="Letters, digits, - and _"><input value={f.v.code} onChange={f.set('code')} required /></Field><Field label="Name"><input value={f.v.name} onChange={f.set('name')} required /></Field><button className="primary">Add till</button></form>
  </Card>);
}

function Suppliers() {
  const list = useAsync(() => get<Page<Supplier>>('/api/purchasing/suppliers' + qs({ limit: 100 })), []);
  const f = useForm({ code: '', name: '', gstin: '', stateCode: '29', phone: '', terms: '0' }); const [err, setErr] = useState('');
  async function add(e: React.FormEvent) {
    e.preventDefault(); setErr('');
    try { await post('/api/purchasing/suppliers', { code: f.v.code.trim(), name: f.v.name.trim(), gstin: blank(f.v.gstin.toUpperCase()), stateCode: f.v.stateCode.trim(), phone: blank(f.v.phone), paymentTermsDays: Number(f.v.terms) }); f.reset(); list.reload(); } catch (x) { setErr(errText(x)); }
  }
  return (<Card title="Suppliers">
    {err && <Notice kind="error">{err}</Notice>}
    <DataState s={list}>{(r) => <Table head={['Code', 'Name', 'GSTIN', 'Phone', 'Credit days']} rows={r.items.map((s) => [s.code, s.name, s.gstin ?? '—', s.phone ?? '—', s.paymentTermsDays])} empty="No suppliers yet." />}</DataState>
    <form className="row" onSubmit={add}>
      <Field label="Code"><input value={f.v.code} onChange={f.set('code')} required /></Field><Field label="Name"><input value={f.v.name} onChange={f.set('name')} required /></Field>
      <Field label="GSTIN (if registered)"><input value={f.v.gstin} onChange={f.set('gstin')} maxLength={15} /></Field>
      <Field label="State code" hint="29 = Karnataka"><input size={3} value={f.v.stateCode} onChange={f.set('stateCode')} required /></Field>
      <Field label="Phone"><input value={f.v.phone} onChange={f.set('phone')} /></Field><Field label="Credit days"><input size={4} inputMode="numeric" value={f.v.terms} onChange={f.set('terms')} /></Field>
      <button className="primary">Add supplier</button></form>
  </Card>);
}

function Customers() {
  const [q, setQ] = useState('');
  const list = useAsync(() => get<Page<Customer>>('/api/sales/customers' + qs({ q, limit: 25 })), [q]);
  const f = useForm({ name: '', phone: '' }); const [consent, setConsent] = useState(false); const [err, setErr] = useState('');
  async function add(e: React.FormEvent) {
    e.preventDefault(); setErr('');
    try { await post('/api/sales/customers', { name: f.v.name.trim(), phone: blank(f.v.phone), marketingConsent: consent }); f.reset(); setConsent(false); list.reload(); } catch (x) { setErr(errText(x)); }
  }
  return (<Card title="Customers">
    {err && <Notice kind="error">{err}</Notice>}
    <div className="row"><Field label="Search"><input value={q} onChange={(e) => setQ(e.target.value)} /></Field></div>
    <DataState s={list}>{(r) => <Table head={['Name', 'Phone', 'Owes', 'Store credit', 'Marketing OK']} rows={r.items.map((c) => [c.name, c.phone ?? '—', money(c.dues), money(c.storeCredit), c.marketingConsent ? 'yes' : 'no'])} empty="No customers." />}</DataState>
    <form className="row" onSubmit={add}><Field label="Name"><input value={f.v.name} onChange={f.set('name')} required /></Field><Field label="Phone"><input value={f.v.phone} onChange={f.set('phone')} /></Field>
      <label><input type="checkbox" checked={consent} onChange={(e) => setConsent(e.target.checked)} /> Customer agreed to marketing messages</label><button className="primary">Add customer</button></form>
  </Card>);
}
