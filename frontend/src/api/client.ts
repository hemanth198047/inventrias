/** One place that talks to the backend: session cookie + CSRF header, and RFC 9457 problem responses turned into readable errors. */
export class ApiError extends Error {
  constructor(public status: number, message: string, public fields?: Record<string, string>, public code?: string) { super(message); }
}

function cookie(name: string): string | null {
  const m = document.cookie.split('; ').find((c) => c.startsWith(name + '='));
  return m ? decodeURIComponent(m.slice(name.length + 1)) : null;
}

let onUnauthorized: (() => void) | null = null;
export function setUnauthorizedHandler(fn: (() => void) | null) { onUnauthorized = fn; }

async function ensureCsrf(): Promise<void> {
  if (!cookie('XSRF-TOKEN')) await fetch('/api/auth/csrf', { credentials: 'same-origin' });
}

export async function api<T = unknown>(method: string, path: string, body?: unknown): Promise<T> {
  const unsafe = method !== 'GET' && method !== 'HEAD';
  if (unsafe) await ensureCsrf();
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (unsafe) { const t = cookie('XSRF-TOKEN'); if (t) headers['X-XSRF-TOKEN'] = t; }
  let res: Response;
  try { res = await fetch(path, { method, headers, credentials: 'same-origin', body: body === undefined ? undefined : JSON.stringify(body) }); }
  catch { throw new ApiError(0, 'Cannot reach the server. Check the connection and try again.'); }
  if (res.status === 204) return undefined as T;
  const text = await res.text();
  let data: unknown = undefined;
  if (text) { try { data = JSON.parse(text); } catch { data = undefined; } }
  if (!res.ok) {
    if (res.status === 401 && !path.startsWith('/api/auth/login')) onUnauthorized?.();
    const p = (data ?? {}) as { detail?: string; title?: string; fields?: Record<string, string>; code?: string };
    throw new ApiError(res.status, p.detail ?? p.title ?? `Request failed (${res.status})`, p.fields, p.code);
  }
  return data as T;
}

export const get = <T,>(p: string) => api<T>('GET', p);
export const post = <T,>(p: string, b?: unknown) => api<T>('POST', p, b ?? {});
export const del = <T,>(p: string) => api<T>('DELETE', p);
export const put = <T,>(p: string, b: unknown) => api<T>('PUT', p, b);

export function qs(params: Record<string, string | number | boolean | undefined | null>): string {
  const u = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== '') u.set(k, String(v));
  const s = u.toString();
  return s ? `?${s}` : '';
}

export async function download(path: string, filename: string): Promise<void> {
  const res = await fetch(path, { credentials: 'same-origin' });
  if (!res.ok) throw new ApiError(res.status, 'Download failed.');
  const url = URL.createObjectURL(await res.blob());
  const a = document.createElement('a'); a.href = url; a.download = filename; a.click();
  URL.revokeObjectURL(url);
}
