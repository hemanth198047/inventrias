import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, ApiError, qs, setUnauthorizedHandler } from './client';

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } }));
}

describe('api client', () => {
  beforeEach(() => { document.cookie = 'XSRF-TOKEN=tok123; path=/'; });
  afterEach(() => { vi.restoreAllMocks(); setUnauthorizedHandler(null); document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/'; });

  it('sends the CSRF header on writes but not on reads', async () => {
    const f = vi.spyOn(globalThis, 'fetch').mockImplementation(() => respond(200, { ok: true }));
    await api('GET', '/api/x'); await api('POST', '/api/x', { a: 1 });
    expect((f.mock.calls[0][1]!.headers as Record<string, string>)['X-XSRF-TOKEN']).toBeUndefined();
    expect((f.mock.calls[1][1]!.headers as Record<string, string>)['X-XSRF-TOKEN']).toBe('tok123');
    expect(f.mock.calls[1][1]!.body).toBe('{"a":1}');
  });

  it('fetches a CSRF token first when none is present', async () => {
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/';
    const f = vi.spyOn(globalThis, 'fetch').mockImplementation(() => respond(204));
    await api('POST', '/api/x', {});
    expect(f.mock.calls[0][0]).toBe('/api/auth/csrf');
  });

  it('turns problem responses into readable errors with field messages', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => respond(422, { detail: 'Some fields need attention.', fields: { name: 'must not be blank' } }));
    const err = (await api('POST', '/api/x', {}).catch((e) => e)) as ApiError;
    expect(err).toBeInstanceOf(ApiError);
    expect(err.status).toBe(422); expect(err.message).toBe('Some fields need attention.'); expect(err.fields).toEqual({ name: 'must not be blank' });
  });

  it('reports a network failure as status 0 and never throws a raw TypeError', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => Promise.reject(new TypeError('Failed to fetch')));
    const err = (await api('GET', '/api/x').catch((e) => e)) as ApiError;
    expect(err).toBeInstanceOf(ApiError); expect(err.status).toBe(0);
  });

  it('signals an expired session, but not for a wrong password', async () => {
    const handler = vi.fn(); setUnauthorizedHandler(handler);
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => respond(401, { detail: 'nope' }));
    await api('GET', '/api/inventory/stock').catch(() => undefined);
    expect(handler).toHaveBeenCalledTimes(1);
    await api('POST', '/api/auth/login', {}).catch(() => undefined);
    expect(handler).toHaveBeenCalledTimes(1);
  });

  it('builds query strings without empty values', () => {
    expect(qs({ a: 1, b: '', c: undefined, d: 'x y' })).toBe('?a=1&d=x+y');
    expect(qs({})).toBe('');
  });
});
