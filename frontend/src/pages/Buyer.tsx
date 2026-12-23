import { useState } from 'react';
import { get, qs } from '../api/client';
import { Card, DataState, Field, Table, money, qty, useAsync } from '../components/ui';

interface Loc { id: string; code: string; }
interface Supplier { id: string; name: string; }
interface Cover { sku: string; name: string; available: number; soldLast30: number; avgDaily: number; daysOfCover?: number; }
interface Prev { supplierName: string; poNumber?: string; orderDate?: string; minOrderValue?: number; leadTimeDays?: number; lines: { sku: string; name: string; lastQty: number; lastUnitCost: number }[]; }
interface Suggestion { sku: string; name: string; locationCode: string; available: number; onOrder: number; minQty: number; targetQty: number; suggestedQty: number; }
interface Executive { locations: { code: string; netSales: number; previousNetSales: number; changePct?: number; margin: number; inventoryValue: number }[]; ageing: { bucket: string; value: number; qty: number }[]; deadStock: { sku: string; name: string; qty: number; value: number }[]; }

export default function BuyerPage() {
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const sups = useAsync(() => get<{ items: Supplier[] }>('/api/purchasing/suppliers' + qs({ limit: 100 })), []);
  const [loc, setLoc] = useState(''); const [sup, setSup] = useState('');
  const loc0 = loc || locs.data?.[0]?.id || '';
  const cover = useAsync(async () => (loc0 ? get<Cover[]>('/api/insights/buyer/cover' + qs({ locationId: loc0 })) : []), [loc0]);
  const prev = useAsync(async () => (sup ? get<Prev>('/api/insights/buyer/previous-order' + qs({ supplierId: sup })) : null), [sup]);
  const sugg = useAsync(() => get<Suggestion[]>('/api/planning/suggestions'), []);
  const exec = useAsync(() => get<Executive>('/api/insights/executive'), []);
  return (<>
    <h1>Buyer view</h1>
    <Card title="Reorder suggestions"><p className="muted">Suggestions only. Nothing is ordered until a person creates and approves a purchase order.</p>
      <DataState s={sugg}>{(r) => <Table head={['Location', 'SKU', 'Item', 'Available', 'On order', 'Min', 'Target', 'Suggested']} rows={r.map((x) => [x.locationCode, x.sku, x.name, qty(x.available), qty(x.onOrder), qty(x.minQty), qty(x.targetQty), <b key="s">{qty(x.suggestedQty)}</b>])} empty="Nothing is below its reorder level." />}</DataState></Card>
    <Card title="Days of cover (last 30 days of sales)">
      <div className="row"><Field label="Location"><select value={loc0} onChange={(e) => setLoc(e.target.value)}>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select></Field></div>
      <DataState s={cover}>{(r) => <Table head={['SKU', 'Item', 'Available', 'Sold (30d)', 'Per day', 'Days of cover']} rows={r.map((x) => [x.sku, x.name, qty(x.available), qty(x.soldLast30), qty(x.avgDaily), x.daysOfCover === undefined ? 'no sales' : qty(x.daysOfCover)])} empty="No stock here." />}</DataState></Card>
    <Card title="Previous order from a supplier">
      <div className="row"><Field label="Supplier"><select value={sup} onChange={(e) => setSup(e.target.value)}><option value="">Choose…</option>{sups.data?.items.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</select></Field></div>
      <DataState s={prev}>{(p) => !p ? null : <>
        <p>{p.poNumber ? `${p.poNumber} on ${p.orderDate}` : 'No earlier order.'} {p.minOrderValue !== undefined && <> · minimum order {money(p.minOrderValue)}</>} {p.leadTimeDays !== undefined && <> · lead time {p.leadTimeDays} days</>}</p>
        <Table head={['SKU', 'Item', 'Last qty', 'Last cost']} rows={p.lines.map((l) => [l.sku, l.name, qty(l.lastQty), money(l.lastUnitCost)])} /></>}</DataState></Card>
    <Card title="Locations compared"><DataState s={exec}>{(e) => <>
      <Table head={['Location', 'Net sales', 'Previous period', 'Change', 'Margin', 'Stock value']} rows={e.locations.map((l) => [l.code, money(l.netSales), money(l.previousNetSales), l.changePct === undefined ? '—' : `${qty(l.changePct)}%`, money(l.margin), money(l.inventoryValue)])} />
      <h2>Stock age</h2><Table head={['Age', 'Value', 'Qty']} rows={e.ageing.map((a) => [a.bucket, money(a.value), qty(a.qty)])} />
      <h2>Dead stock (no sale in 90 days)</h2><Table head={['SKU', 'Item', 'Qty', 'Value']} rows={e.deadStock.map((d) => [d.sku, d.name, qty(d.qty), money(d.value)])} empty="None." /></>}</DataState></Card>
  </>);
}
