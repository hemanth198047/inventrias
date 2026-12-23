import { useState } from 'react';
import { get, qs } from '../api/client';
import { Card, DataState, Field, Table, money, qty, useAsync } from '../components/ui';

interface Overview { from: string; to: string; invoices: number; netSales: number; gstCollected: number; returns: number; averageBill: number; grossMargin: number; marginPct: number;
  receivables: number; payables: number; inventoryValue: number; cashOverShort: number;
  byLocation: { code: string; invoices: number; netSales: number; margin: number }[]; daily: { day: string; invoices: number; netSales: number }[];
  topItems: { sku: string; name: string; qty: number; netSales: number; margin: number }[]; paymentMix: { method: string; amount: number }[]; }

function iso(d: Date) { return d.toISOString().slice(0, 10); }

export default function DashboardPage() {
  const today = new Date(); const start = new Date(today.getFullYear(), today.getMonth(), 1);
  const [from, setFrom] = useState(iso(start)); const [to, setTo] = useState(iso(today));
  const s = useAsync(() => get<Overview>('/api/insights/owner' + qs({ from, to })), [from, to]);
  return (<>
    <h1>Owner overview</h1>
    <div className="row"><Field label="From"><input type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} /></Field>
      <Field label="To"><input type="date" value={to} min={from} onChange={(e) => setTo(e.target.value)} /></Field></div>
    <DataState s={s} what="overview">{(o) => (<>
      <div className="grid">
        <Stat l="Net sales" v={money(o.netSales)} /><Stat l="Invoices" v={String(o.invoices)} /><Stat l="Average bill" v={money(o.averageBill)} />
        <Stat l={`Gross margin (${qty(o.marginPct)}%)`} v={money(o.grossMargin)} /><Stat l="GST collected" v={money(o.gstCollected)} /><Stat l="Returns" v={money(o.returns)} />
        <Stat l="Stock value" v={money(o.inventoryValue)} /><Stat l="Customers owe" v={money(o.receivables)} /><Stat l="You owe suppliers" v={money(o.payables)} /><Stat l="Cash over/short" v={money(o.cashOverShort)} />
      </div>
      <Card title="By location"><Table head={['Location', 'Invoices', 'Net sales', 'Margin']} rows={o.byLocation.map((r) => [r.code, r.invoices, money(r.netSales), money(r.margin)])} /></Card>
      <Card title="Daily sales"><Table head={['Day', 'Invoices', 'Net sales']} rows={o.daily.map((r) => [r.day, r.invoices, money(r.netSales)])} empty="No sales in this period." /></Card>
      <Card title="Top items"><Table head={['SKU', 'Item', 'Qty', 'Net sales', 'Margin']} rows={o.topItems.map((r) => [r.sku, r.name, qty(r.qty), money(r.netSales), money(r.margin)])} /></Card>
      <Card title="Payment mix"><Table head={['Method', 'Amount']} rows={o.paymentMix.map((r) => [r.method, money(r.amount)])} /></Card>
    </>)}</DataState>
  </>);
}
const Stat = ({ l, v }: { l: string; v: string }) => <div className="stat"><b>{v}</b><span>{l}</span></div>;
