/**
 * Sales rung up while the connection is down are kept on this device and sent later. Each carries a client-generated id, which the server uses as the
 * idempotency key, so sending twice can never bill twice. A sale is only removed from the queue once the server has answered for it (created, duplicate or parked for a manager).
 * If the browser cannot store a sale (storage full or blocked) enqueue THROWS: the cashier must be told it was NOT saved.
 */
export interface QueuedSale { clientSaleId: string; sale: unknown; queuedAt: string; }
export interface SyncResult { clientSaleId: string; outcome: 'CREATED' | 'DUPLICATE' | 'PARKED'; invoiceNo?: string; reason?: string; }
export interface SyncResponse { results: SyncResult[]; created: number; duplicates: number; parked: number; }

const KEY = 'retail.offlineSales.v1';
export const MAX_QUEUED = 200;

export class QueueError extends Error {}

export function loadQueue(): QueuedSale[] {
  try { const raw = localStorage.getItem(KEY); return raw ? (JSON.parse(raw) as QueuedSale[]) : []; } catch { return []; }
}
function save(q: QueuedSale[]) {
  try { localStorage.setItem(KEY, JSON.stringify(q)); } catch { throw new QueueError('This device could not store the sale. Do not hand over the goods as paid until it is saved or billed online.'); }
}
export function newClientSaleId(): string {
  return (globalThis.crypto?.randomUUID?.() ?? `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`).slice(0, 60);
}
export function enqueueSale(sale: unknown): QueuedSale {
  const q = loadQueue();
  if (q.length >= MAX_QUEUED) throw new QueueError(`${MAX_QUEUED} sales are already waiting to sync. Connect to the network before selling more.`);
  const item: QueuedSale = { clientSaleId: newClientSaleId(), sale, queuedAt: new Date().toISOString() };
  save([...q, item]);
  return item;
}
export function queueSize(): number { return loadQueue().length; }

/** Sends everything waiting, 100 at a time. Network or server failures leave the queue untouched. */
export async function syncQueue(send: (items: { clientSaleId: string; sale: unknown }[]) => Promise<SyncResponse>): Promise<{ sent: number; created: number; duplicates: number; parked: number; remaining: number; error?: string }> {
  let created = 0, duplicates = 0, parked = 0, sent = 0;
  for (;;) {
    const q = loadQueue();
    if (q.length === 0) break;
    const batch = q.slice(0, 100);
    let res: SyncResponse;
    try { res = await send(batch.map(({ clientSaleId, sale }) => ({ clientSaleId, sale }))); }
    catch (e) { return { sent, created, duplicates, parked, remaining: q.length, error: e instanceof Error ? e.message : 'Sync failed' }; }
    const answered = new Set(res.results.map((r) => r.clientSaleId));
    save(loadQueue().filter((x) => !answered.has(x.clientSaleId)));
    created += res.created; duplicates += res.duplicates; parked += res.parked; sent += answered.size;
    if (answered.size === 0) return { sent, created, duplicates, parked, remaining: loadQueue().length, error: 'The server did not confirm any sale.' };
  }
  return { sent, created, duplicates, parked, remaining: 0 };
}
