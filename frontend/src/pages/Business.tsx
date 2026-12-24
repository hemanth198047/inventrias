import { useState } from 'react';
import { get, put } from '../api/client';
import { useAuth } from '../auth';
import { Card, DataState, Field, Notice, Table, errText, useAsync } from '../components/ui';

interface Entity { name: string; legalName?: string; pan?: string; gstin?: string; stateCode?: string; version: number; }
interface Loc { id: string; code: string; name: string; type: string; addressLine1?: string; addressLine2?: string; city?: string; stateCode?: string; postalCode?: string; gstin?: string; active: boolean; version: number; }
const n = (s: string) => (s.trim() === '' ? undefined : s.trim());

export function BusinessDetails() {
  const e = useAsync(() => get<Entity>('/api/entity'), []);
  const [f, setF] = useState<Record<string, string> | null>(null); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  const cur = e.data; const v = f ?? (cur ? { name: cur.name, legalName: cur.legalName ?? '', pan: cur.pan ?? '', gstin: cur.gstin ?? '', stateCode: cur.stateCode ?? '' } : null);
  const set = (k: string) => (ev: React.ChangeEvent<HTMLInputElement>) => setF({ ...v!, [k]: k === 'pan' || k === 'gstin' ? ev.target.value.toUpperCase() : ev.target.value });
  async function save(ev: React.FormEvent) {
    ev.preventDefault(); if (!cur || !v) return; setErr(''); setOk('');
    try { await put('/api/entity', { name: v.name.trim(), legalName: n(v.legalName), pan: n(v.pan), gstin: n(v.gstin), stateCode: n(v.stateCode), version: cur.version }); setOk('Business details saved.'); setF(null); e.reload(); } catch (x) { setErr(errText(x)); }
  }
  return (<Card title="Business details">
    <Notice kind="info">These appear at the top of every invoice. Only the format of the GSTIN and PAN is checked here, and that they agree with each other; whether the number is registered is not verified.</Notice>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <DataState s={e}>{() => v && (<form onSubmit={save}><div className="row">
      <Field label="Shop name"><input value={v.name} onChange={set('name')} required /></Field>
      <Field label="Legal name on invoices"><input value={v.legalName} onChange={set('legalName')} /></Field>
      <Field label="PAN"><input size={11} maxLength={10} value={v.pan} onChange={set('pan')} /></Field>
      <Field label="GSTIN"><input size={17} maxLength={15} value={v.gstin} onChange={set('gstin')} /></Field>
      <Field label="State code" hint="29 = Karnataka"><input size={3} maxLength={2} value={v.stateCode} onChange={set('stateCode')} /></Field>
      <button className="primary">Save</button></div></form>)}</DataState>
  </Card>);
}

export function LocationDetails() {
  const { can } = useAuth();
  const locs = useAsync(() => get<Loc[]>('/api/locations'), []);
  const [edit, setEdit] = useState<Loc | null>(null); const [f, setF] = useState<Record<string, string>>({}); const [err, setErr] = useState(''); const [ok, setOk] = useState('');
  function start(l: Loc) { setEdit(l); setOk(''); setErr(''); setF({ addressLine1: l.addressLine1 ?? '', addressLine2: l.addressLine2 ?? '', city: l.city ?? '', postalCode: l.postalCode ?? '', stateCode: l.stateCode ?? '', gstin: l.gstin ?? '' }); }
  const set = (k: string) => (ev: React.ChangeEvent<HTMLInputElement>) => setF({ ...f, [k]: k === 'gstin' ? ev.target.value.toUpperCase() : ev.target.value });
  async function save(ev: React.FormEvent) {
    ev.preventDefault(); if (!edit) return; setErr(''); setOk('');
    try { await put(`/api/locations/${edit.id}`, { code: edit.code, name: edit.name, type: edit.type, addressLine1: n(f.addressLine1), addressLine2: n(f.addressLine2), city: n(f.city), postalCode: n(f.postalCode), stateCode: n(f.stateCode), gstin: n(f.gstin), version: edit.version }); setOk(`${edit.name} saved.`); setEdit(null); locs.reload(); } catch (x) { setErr(errText(x)); }
  }
  return (<Card title="Locations: address and GSTIN">
    <Notice kind="info">A location's address and GSTIN print on its invoices. Leave the GSTIN empty to use the business GSTIN above; fill it only for a place of business registered separately.</Notice>
    {err && <Notice kind="error">{err}</Notice>}{ok && <Notice kind="ok">{ok}</Notice>}
    <DataState s={locs}>{(l) => <Table head={['Code', 'Name', 'Address', 'State', 'GSTIN', '']} rows={l.map((x) => [x.code, x.name, [x.addressLine1, x.addressLine2, x.city, x.postalCode].filter(Boolean).join(', ') || '—', x.stateCode ?? '—', x.gstin ?? 'business GSTIN', can('location.manage') ? <button key="e" onClick={() => start(x)}>Edit</button> : ''])} />}</DataState>
    {edit && <form onSubmit={save}><h3>{edit.name}</h3><div className="row">
      <Field label="Address line 1"><input value={f.addressLine1} onChange={set('addressLine1')} /></Field>
      <Field label="Address line 2"><input value={f.addressLine2} onChange={set('addressLine2')} /></Field>
      <Field label="City"><input value={f.city} onChange={set('city')} /></Field>
      <Field label="Postal code"><input size={8} value={f.postalCode} onChange={set('postalCode')} /></Field>
      <Field label="State code"><input size={3} maxLength={2} value={f.stateCode} onChange={set('stateCode')} /></Field>
      <Field label="GSTIN (optional)"><input size={17} maxLength={15} value={f.gstin} onChange={set('gstin')} /></Field>
      <button className="primary">Save location</button><button type="button" onClick={() => setEdit(null)}>Cancel</button></div></form>}
  </Card>);
}
