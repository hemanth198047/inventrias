import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { ApiError } from '../api/client';

export function errText(e: unknown): string { return e instanceof ApiError ? e.message : e instanceof Error ? e.message : 'Something went wrong.'; }

export function useAsync<T>(fn: () => Promise<T>, deps: unknown[]) {
  const [data, setData] = useState<T | undefined>(undefined);
  const [error, setError] = useState<string | undefined>(undefined);
  const [loading, setLoading] = useState(true);
  const [tick, setTick] = useState(0);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const run = useCallback(fn, deps);
  useEffect(() => {
    let live = true; setLoading(true); setError(undefined);
    run().then((d) => { if (live) { setData(d); setLoading(false); } }).catch((e) => { if (live) { setError(errText(e)); setLoading(false); } });
    return () => { live = false; };
  }, [run, tick]);
  return { data, error, loading, reload: () => setTick((t) => t + 1) };
}

export function Notice({ kind = 'info', children }: { kind?: 'info' | 'error' | 'ok' | 'warn'; children: ReactNode }) {
  return <div className={`notice ${kind}`} role={kind === 'error' ? 'alert' : 'status'}>{children}</div>;
}
export function Loading({ what }: { what?: string }) { return <p className="muted" aria-busy="true">Loading{what ? ` ${what}` : ''}…</p>; }

export function Field({ label, children, hint }: { label: string; children: ReactNode; hint?: string }) {
  return <label className="field"><span>{label}</span>{children}{hint && <small className="muted">{hint}</small>}</label>;
}

export function Card({ title, children, actions, className }: { title?: string; children: ReactNode; actions?: ReactNode; className?: string }) {
  return <section className={className ? `card ${className}` : 'card'}>{(title || actions) && <header><h2>{title}</h2><div>{actions}</div></header>}{children}</section>;
}

export function Table({ head, rows, empty = 'Nothing to show.' }: { head: string[]; rows: ReactNode[][]; empty?: string }) {
  if (rows.length === 0) return <p className="muted">{empty}</p>;
  return (<div className="tablewrap"><table><thead><tr>{head.map((h) => <th key={h}>{h}</th>)}</tr></thead>
    <tbody>{rows.map((r, i) => <tr key={i}>{r.map((c, j) => <td key={j}>{c}</td>)}</tr>)}</tbody></table></div>);
}

export function DataState<T>({ s, children, what }: { s: { data?: T; error?: string; loading: boolean }; children: (d: T) => ReactNode; what?: string }) {
  if (s.loading && !s.data) return <Loading what={what} />;
  if (s.error) return <Notice kind="error">{s.error}</Notice>;
  if (s.data === undefined) return null;
  return <>{children(s.data)}</>;
}

export const money = (v: number | string | null | undefined) => v === null || v === undefined ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(Number(v));
export const qty = (v: number | string | null | undefined) => v === null || v === undefined ? '—' : String(Number(v));
export const when = (iso?: string | null) => iso ? new Date(iso).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' }) : '—';
