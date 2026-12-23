import { useState } from 'react';
import { get, post, put, qs } from '../api/client';
import { useAuth } from '../auth';
import { barcodeFor } from '../lib/barcode';
import { Card, DataState, Field, Notice, Table, errText, useAsync } from '../components/ui';

interface Product { id: string; name: string; lifecycleState: string; itemType: string; trackingMode: string; category?: string; brand?: string; variantCount: number; primaryBarcode?: string; version: number; }
interface Page<T> { items: T[]; total: number; limit: number; offset: number; }
interface BarcodeD { id: string; code?: string; symbology?: string; origin: string; primary: boolean; }
interface VariantD { id: string; sku: string; variantName?: string; standardMrp?: number; standardCost?: number; standardSellingPrice?: number; version: number; barcodes?: BarcodeD[]; }
interface Detail { id: string; name: string; description?: string; categoryId?: string; hsnSac?: string; taxClassId?: string; warrantyMonths?: number; ownershipModel?: string; lifecycleState: string; version: number; variants: VariantD[]; }
interface Category { id: string; name: string; }
interface Unit { code: string; name: string; }
interface TaxClass { id: string; code: string; name: string; gstRatePct: number; sourceReference?: string; }
const LIMIT = 25;

export default function CataloguePage() {
  const { can } = useAuth();
  const [q, setQ] = useState(''); const [applied, setApplied] = useState(''); const [offset, setOffset] = useState(0); const [err, setErr] = useState(''); const [editing, setEditing] = useState('');
  const s = useAsync(() => get<Page<Product>>('/api/catalogue/products' + qs({ q: applied, limit: LIMIT, offset })), [applied, offset]);
  async function lifecycle(p: Product, to: string) { setErr(''); try { await post(`/api/catalogue/products/${p.id}/lifecycle`, { to, version: p.version }); s.reload(); } catch (e) { setErr(errText(e)); } }
  return (<>
    <h1>Catalogue</h1>
    {can('catalogue.write') && <NewProduct onCreated={s.reload} />}
    <form className="row" onSubmit={(e) => { e.preventDefault(); setOffset(0); setApplied(q.trim()); }}>
      <Field label="Search name, SKU or barcode"><input value={q} onChange={(e) => setQ(e.target.value)} /></Field><button>Search</button>
    </form>
    {err && <Notice kind="error">{err}</Notice>}
    <Card><DataState s={s} what="products">{(p) => (<>
      <Table head={['Name', 'Category', 'Brand', 'Type', 'Tracking', 'Variants', 'Barcode', 'State', '']}
        rows={p.items.map((r) => [r.name, r.category ?? '—', r.brand ?? '—', r.itemType, r.trackingMode, r.variantCount, r.primaryBarcode ?? '—', <span className="tag" key="s">{r.lifecycleState}</span>,
          can('catalogue.write') ? <span key="x"><button onClick={() => setEditing(editing === r.id ? '' : r.id)}>Edit</button>{' '}{r.lifecycleState === 'DRAFT' ? <button key="a" onClick={() => void lifecycle(r, 'ACTIVE')}>Activate</button> : r.lifecycleState === 'ACTIVE' ? <button key="d" onClick={() => void lifecycle(r, 'DISCONTINUED')}>Discontinue</button> : ''}</span> : ''])} empty="No products match." />
      {editing && <><DetailsEditor key={'d' + editing} id={editing} onSaved={s.reload} /><PriceEditor key={'p' + editing} id={editing} onDone={() => { setEditing(''); s.reload(); }} /></>}
      <Pager total={p.total} offset={offset} limit={LIMIT} onOffset={setOffset} />
    </>)}</DataState></Card>
  </>);
}

function PriceEditor({ id, onDone }: { id: string; onDone: () => void }) {
  const d = useAsync(() => get<Detail>(`/api/catalogue/products/${id}`), [id]);
  const [vals, setVals] = useState<Record<string, { mrp: string; cost: string; price: string }>>({}); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const cur = (v: VariantD) => vals[v.id] ?? { mrp: v.standardMrp?.toString() ?? '', cost: v.standardCost?.toString() ?? '', price: v.standardSellingPrice?.toString() ?? '' };
  const n = (x: string) => (x.trim() === '' ? null : x.trim());
  async function save(v: VariantD) {
    setErr(''); setOk(''); const c = cur(v);
    try { await put(`/api/catalogue/variants/${v.id}/prices`, { standardMrp: n(c.mrp), standardCost: n(c.cost), standardSellingPrice: n(c.price), version: v.version }); setOk(`Prices saved for ${v.sku}.`); setVals({}); d.reload(); } catch (e) { setErr(errText(e)); }
  }
  return (<Card title="Change prices" actions={<button onClick={onDone}>Close</button>}>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <p className="muted">New prices apply to future sales only. Selling price includes GST and cannot be above MRP.</p>
    <DataState s={d}>{(p) => <Table head={['SKU', 'MRP (₹)', 'Cost (₹)', 'Selling price (₹)', '']} rows={p.variants.map((v) => [v.sku,
      <input key="m" size={8} inputMode="decimal" aria-label={`MRP of ${v.sku}`} value={cur(v).mrp} onChange={(e) => setVals({ ...vals, [v.id]: { ...cur(v), mrp: e.target.value } })} />,
      <input key="c" size={8} inputMode="decimal" aria-label={`Cost of ${v.sku}`} value={cur(v).cost} onChange={(e) => setVals({ ...vals, [v.id]: { ...cur(v), cost: e.target.value } })} />,
      <input key="p" size={8} inputMode="decimal" aria-label={`Selling price of ${v.sku}`} value={cur(v).price} onChange={(e) => setVals({ ...vals, [v.id]: { ...cur(v), price: e.target.value } })} />,
      <button key="s" className="primary" onClick={() => void save(v)}>Save</button>])} />}</DataState>
  </Card>);
}

function DetailsEditor({ id, onSaved }: { id: string; onSaved: () => void }) {
  const d = useAsync(() => get<Detail>(`/api/catalogue/products/${id}`), [id]);
  const cats = useAsync(() => get<Category[]>('/api/catalogue/categories'), []);
  const taxes = useAsync(() => get<TaxClass[]>('/api/catalogue/tax-classes'), []);
  const [f, setF] = useState<{ name: string; description: string; categoryId: string; hsnSac: string; taxClassId: string; warrantyMonths: string } | null>(null);
  const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const [nv, setNv] = useState({ sku: '', name: '', mrp: '', cost: '', price: '', barcode: '' }); const [bc, setBc] = useState<Record<string, string>>({});
  const p = d.data;
  const form = f ?? (p ? { name: p.name, description: p.description ?? '', categoryId: p.categoryId ?? '', hsnSac: p.hsnSac ?? '', taxClassId: p.taxClassId ?? '', warrantyMonths: p.warrantyMonths?.toString() ?? '' } : null);
  const n = (x: string) => (x.trim() === '' ? undefined : x.trim());
  async function save(e: React.FormEvent) {
    e.preventDefault(); if (!p || !form) return; setErr(''); setOk('');
    const w = form.warrantyMonths.trim() === '' ? undefined : Number(form.warrantyMonths);
    if (w !== undefined && (!Number.isInteger(w) || w < 0)) { setErr('Warranty must be a whole number of months.'); return; }
    try { await put(`/api/catalogue/products/${p.id}`, { name: form.name.trim(), description: n(form.description), categoryId: form.categoryId || undefined, hsnSac: n(form.hsnSac), taxClassId: form.taxClassId || undefined, ownershipModel: p.ownershipModel, warrantyMonths: w, version: p.version }); setOk('Product saved.'); setF(null); d.reload(); onSaved(); } catch (x) { setErr(errText(x)); }
  }
  async function addVariant(e: React.FormEvent) {
    e.preventDefault(); if (!p) return; setErr(''); setOk('');
    try { await post(`/api/catalogue/products/${p.id}/variants`, { sku: nv.sku.trim(), variantName: n(nv.name), standardMrp: n(nv.mrp), standardCost: n(nv.cost), standardSellingPrice: n(nv.price), isDefault: false, barcodes: [barcodeFor(nv.barcode)] }); setOk(`Variant ${nv.sku.trim()} added.`); setNv({ sku: '', name: '', mrp: '', cost: '', price: '', barcode: '' }); d.reload(); onSaved(); } catch (x) { setErr(errText(x)); }
  }
  async function addBarcode(v: VariantD) {
    const raw = (bc[v.id] ?? '').trim(); if (!raw) { setErr('Type the barcode to add.'); return; } setErr(''); setOk('');
    try { await post(`/api/catalogue/variants/${v.id}/barcodes`, { ...barcodeFor(raw), primary: false }); setOk(`Barcode added to ${v.sku}.`); setBc({ ...bc, [v.id]: '' }); d.reload(); } catch (x) { setErr(errText(x)); }
  }
  return (<Card title="Product details">
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <DataState s={d}>{(prod) => form && (<>
      <form onSubmit={save}><div className="row">
        <Field label="Name"><input value={form.name} onChange={(e) => setF({ ...form, name: e.target.value })} required /></Field>
        <Field label="Description"><input value={form.description} onChange={(e) => setF({ ...form, description: e.target.value })} /></Field>
        <Field label="Category"><select value={form.categoryId} onChange={(e) => setF({ ...form, categoryId: e.target.value })}><option value="">None</option>{(cats.data ?? []).map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</select></Field>
        <Field label="HSN / SAC"><input size={10} value={form.hsnSac} onChange={(e) => setF({ ...form, hsnSac: e.target.value })} /></Field>
        <Field label="GST class"><select value={form.taxClassId} onChange={(e) => setF({ ...form, taxClassId: e.target.value })}><option value="">None</option>{(taxes.data ?? []).map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select></Field>
        <Field label="Warranty (months)"><input size={4} inputMode="numeric" value={form.warrantyMonths} onChange={(e) => setF({ ...form, warrantyMonths: e.target.value })} /></Field>
        <button className="primary">Save details</button></div></form>
      <p className="muted">Item type, tracking mode and unit cannot be changed after creation because stock history depends on them.</p>
      <Table head={['SKU', 'Name', 'Barcodes', 'Add barcode']} rows={prod.variants.map((v) => [v.sku, v.variantName ?? '—', (v.barcodes ?? []).map((b) => b.code ?? '(pending)').join(', ') || '—',
        <span key="b"><input size={14} aria-label={`New barcode for ${v.sku}`} value={bc[v.id] ?? ''} onChange={(e) => setBc({ ...bc, [v.id]: e.target.value })} /> <button type="button" onClick={() => void addBarcode(v)}>Add</button></span>])} />
      <form onSubmit={addVariant}><div className="row">
        <Field label="New variant SKU"><input value={nv.sku} onChange={(e) => setNv({ ...nv, sku: e.target.value })} required /></Field>
        <Field label="Variant name"><input value={nv.name} onChange={(e) => setNv({ ...nv, name: e.target.value })} /></Field>
        <Field label="MRP"><input size={7} inputMode="decimal" value={nv.mrp} onChange={(e) => setNv({ ...nv, mrp: e.target.value })} /></Field>
        <Field label="Cost"><input size={7} inputMode="decimal" value={nv.cost} onChange={(e) => setNv({ ...nv, cost: e.target.value })} /></Field>
        <Field label="Price"><input size={7} inputMode="decimal" value={nv.price} onChange={(e) => setNv({ ...nv, price: e.target.value })} /></Field>
        <Field label="Barcode" hint="Empty = generate one"><input value={nv.barcode} onChange={(e) => setNv({ ...nv, barcode: e.target.value })} /></Field>
        <button>Add variant</button></div></form>
    </>)}</DataState>
  </Card>);
}

function NewProduct({ onCreated }: { onCreated: () => void }) {
  const cats = useAsync(() => get<Category[]>('/api/catalogue/categories'), []);
  const units = useAsync(() => get<Unit[]>('/api/catalogue/units'), []);
  const taxes = useAsync(() => get<TaxClass[]>('/api/catalogue/tax-classes'), []);
  const init = { name: '', sku: '', category: '', tracking: 'NONE', uom: 'PCS', hsn: '', tax: '', mrp: '', cost: '', price: '', barcode: '' };
  const [v, setV] = useState(init); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const set = (k: keyof typeof init) => (e: React.ChangeEvent<HTMLInputElement | HTMLSelectElement>) => setV({ ...v, [k]: e.target.value });
  const num = (s: string) => (s.trim() === '' ? undefined : s.trim());
  async function submit(e: React.FormEvent) {
    e.preventDefault(); setErr(''); setOk('');
    try {
      const barcode = barcodeFor(v.barcode);
      await post('/api/catalogue/products', {
        name: v.name.trim(), itemType: 'STOCKED', trackingMode: v.tracking, baseUom: v.uom, categoryId: v.category || undefined, hsnSac: num(v.hsn), taxClassId: v.tax || undefined,
        variants: [{ sku: v.sku.trim(), standardMrp: num(v.mrp), standardCost: num(v.cost), standardSellingPrice: num(v.price), isDefault: true, barcodes: [barcode] }],
      });
      setOk(`"${v.name.trim()}" saved as a draft. Activate it in the list below before it can be sold.`); setV(init); onCreated();
    } catch (x) { setErr(errText(x)); }
  }
  return (<Card title="New product">
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <form onSubmit={submit}>
      <div className="row">
        <Field label="Name"><input value={v.name} onChange={set('name')} required /></Field><Field label="SKU"><input value={v.sku} onChange={set('sku')} required /></Field>
        <Field label="Category"><select value={v.category} onChange={set('category')}><option value="">None</option>{cats.data?.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</select></Field>
        <Field label="Unit"><select value={v.uom} onChange={set('uom')}>{units.data?.map((u) => <option key={u.code} value={u.code}>{u.name}</option>)}</select></Field>
        <Field label="Tracking"><select value={v.tracking} onChange={set('tracking')}><option value="NONE">None</option><option value="BATCH">Batch / expiry</option><option value="SERIAL">Serial / IMEI</option></select></Field>
      </div>
      <div className="row">
        <Field label="GST class" hint="Required before it can be billed"><select value={v.tax} onChange={set('tax')}><option value="">Choose…</option>{taxes.data?.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select></Field>
        <Field label="HSN / SAC"><input value={v.hsn} onChange={set('hsn')} /></Field>
        <Field label="MRP (₹)"><input inputMode="decimal" size={8} value={v.mrp} onChange={set('mrp')} /></Field>
        <Field label="Cost (₹)"><input inputMode="decimal" size={8} value={v.cost} onChange={set('cost')} /></Field>
        <Field label="Selling price (₹)" hint="Including GST; not above MRP"><input inputMode="decimal" size={8} value={v.price} onChange={set('price')} /></Field>
        <Field label="Barcode on the pack" hint="Leave empty to generate a shop barcode"><input value={v.barcode} onChange={set('barcode')} /></Field>
      </div>
      <button className="primary">Save product</button>
    </form>
    {taxes.data?.some((t) => (t.sourceReference ?? '').includes('DEMO')) && <Notice kind="warn">These GST classes are demo samples, not legal references. Replace them with rates your accountant has confirmed before real use.</Notice>}
  </Card>);
}

export function Pager({ total, offset, limit, onOffset }: { total: number; offset: number; limit: number; onOffset: (n: number) => void }) {
  if (total <= limit) return <p className="muted">{total} shown</p>;
  return <div className="row"><button disabled={offset === 0} onClick={() => onOffset(Math.max(0, offset - limit))}>Previous</button>
    <span className="muted">{offset + 1}–{Math.min(total, offset + limit)} of {total}</span>
    <button disabled={offset + limit >= total} onClick={() => onOffset(offset + limit)}>Next</button></div>;
}
