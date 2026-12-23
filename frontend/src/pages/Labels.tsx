import { useState } from 'react';
import { get, post } from '../api/client';
import { lookupOne } from '../api/lookup';
import { Card, Field, Notice, Table, errText, money, useAsync } from '../components/ui';

interface Loc { id: string; code: string; }
interface Label { sku: string; name: string; barcode: string; mrp?: number; price?: number; copies: number; }
interface Render { labels: Label[]; zpl: string; totalLabels: number; }

export default function LabelsPage() {
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [loc, setLoc] = useState(''); const [code, setCode] = useState(''); const [items, setItems] = useState<{ variantId: string; sku: string; name: string; copies: string }[]>([]);
  const [out, setOut] = useState<Render | null>(null); const [err, setErr] = useState('');
  async function add(e: React.FormEvent) { e.preventDefault(); setErr(''); try { const h = await lookupOne(code); setItems([...items, { variantId: h.variantId, sku: h.sku, name: h.name, copies: '1' }]); setCode(''); } catch (x) { setErr(errText(x)); } }
  async function render() { setErr(''); try { setOut(await post<Render>('/api/labels/render', { locationId: loc || locs.data?.[0]?.id, items: items.map((i) => ({ variantId: i.variantId, copies: Number(i.copies) })) })); } catch (x) { setErr(errText(x)); } }
  function save() { if (!out) return; const url = URL.createObjectURL(new Blob([out.zpl], { type: 'text/plain' })); const a = document.createElement('a'); a.href = url; a.download = 'labels.zpl'; a.click(); URL.revokeObjectURL(url); }
  return (<>
    <h1>Barcode labels</h1>
    <Notice kind="info">Makes a ZPL file for Zebra-style 50 × 25 mm label printers. Send the file to your printer with its own tool. Printing from this screen directly is not supported, and the layout has not been tested on a physical printer.</Notice>
    {err && <Notice kind="error">{err}</Notice>}
    <Card>
      <div className="row"><Field label="Location (for batch prices)"><select value={loc} onChange={(e) => setLoc(e.target.value)}>{locs.data?.map((l) => <option key={l.id} value={l.id}>{l.code}</option>)}</select></Field></div>
      <form className="row" onSubmit={add}><Field label="Add item by barcode or SKU"><input value={code} onChange={(e) => setCode(e.target.value)} /></Field><button>Add</button></form>
      <Table head={['SKU', 'Item', 'Copies', '']} rows={items.map((i, k) => [i.sku, i.name, <input key="c" size={4} inputMode="numeric" aria-label={`Copies of ${i.name}`} value={i.copies} onChange={(e) => setItems(items.map((x, j) => j === k ? { ...x, copies: e.target.value } : x))} />, <button key="r" onClick={() => setItems(items.filter((_, j) => j !== k))}>Remove</button>])} empty="No items yet." />
      <button className="primary" disabled={items.length === 0} onClick={() => void render()}>Make labels</button>
    </Card>
    {out && <Card title={`${out.totalLabels} label(s)`} actions={<button className="primary" onClick={save}>Download ZPL</button>}>
      <Table head={['SKU', 'Item', 'Barcode', 'MRP', 'Price', 'Copies']} rows={out.labels.map((l) => [l.sku, l.name, l.barcode, money(l.mrp), money(l.price), l.copies])} />
    </Card>}
  </>);
}
