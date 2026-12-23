import { describe, expect, it, vi } from 'vitest';
import { enqueueSale, loadQueue, MAX_QUEUED, QueueError, syncQueue, type SyncResponse } from './offlineQueue';

const ok = (ids: string[], outcome: 'CREATED' | 'DUPLICATE' | 'PARKED' = 'CREATED'): SyncResponse => ({
  results: ids.map((clientSaleId) => ({ clientSaleId, outcome })), created: outcome === 'CREATED' ? ids.length : 0, duplicates: outcome === 'DUPLICATE' ? ids.length : 0, parked: outcome === 'PARKED' ? ids.length : 0,
});

describe('offline sale queue', () => {
  it('keeps sales across reloads and gives each a unique id', () => {
    const a = enqueueSale({ n: 1 }), b = enqueueSale({ n: 2 });
    expect(a.clientSaleId).not.toBe(b.clientSaleId);
    expect(loadQueue().map((x) => x.clientSaleId)).toEqual([a.clientSaleId, b.clientSaleId]);
  });

  it('removes sales only after the server has answered for them', async () => {
    enqueueSale({ n: 1 }); enqueueSale({ n: 2 });
    const r = await syncQueue(async (items) => ok(items.map((i) => i.clientSaleId)));
    expect(r).toMatchObject({ sent: 2, created: 2, remaining: 0 });
    expect(loadQueue()).toHaveLength(0);
  });

  it('keeps everything when the network is down, so a retry resends the same ids', async () => {
    const q1 = enqueueSale({ n: 1 });
    const r = await syncQueue(async () => { throw new Error('Cannot reach the server.'); });
    expect(r.remaining).toBe(1); expect(r.error).toContain('Cannot reach');
    expect(loadQueue()[0].clientSaleId).toBe(q1.clientSaleId);
  });

  it('treats parked sales as answered (a manager now owns them) and duplicates as done', async () => {
    const a = enqueueSale({ n: 1 }), b = enqueueSale({ n: 2 });
    const r = await syncQueue(async () => ({ results: [{ clientSaleId: a.clientSaleId, outcome: 'DUPLICATE' }, { clientSaleId: b.clientSaleId, outcome: 'PARKED', reason: 'Only 0 available' }], created: 0, duplicates: 1, parked: 1 }));
    expect(r).toMatchObject({ duplicates: 1, parked: 1, remaining: 0 });
  });

  it('does not loop forever if the server confirms nothing', async () => {
    enqueueSale({ n: 1 });
    const send = vi.fn(async () => ({ results: [], created: 0, duplicates: 0, parked: 0 }) as SyncResponse);
    const r = await syncQueue(send);
    expect(send).toHaveBeenCalledTimes(1); expect(r.remaining).toBe(1); expect(r.error).toBeTruthy();
  });

  it('sends in batches of 100', async () => {
    for (let i = 0; i < 130; i++) enqueueSale({ i });
    const sizes: number[] = [];
    await syncQueue(async (items) => { sizes.push(items.length); return ok(items.map((x) => x.clientSaleId)); });
    expect(sizes).toEqual([100, 30]);
  });

  it('refuses to queue past the limit and says so', () => {
    for (let i = 0; i < MAX_QUEUED; i++) enqueueSale({ i });
    expect(() => enqueueSale({ extra: true })).toThrow(QueueError);
  });

  it('throws, rather than silently dropping the sale, when storage fails', () => {
    const spy = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new DOMException('full', 'QuotaExceededError'); });
    expect(() => enqueueSale({ n: 1 })).toThrow(QueueError);
    spy.mockRestore();
  });
});
