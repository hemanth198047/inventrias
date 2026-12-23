import { afterEach, describe, expect, it, vi } from 'vitest';
import { lookupOne } from './lookup';

const reply = (body: unknown) => vi.spyOn(globalThis, 'fetch').mockImplementation(() => Promise.resolve(new Response(JSON.stringify(body), { status: 200 })));
describe('lookupOne', () => {
  afterEach(() => vi.restoreAllMocks());
  it('returns the single match from the list the server sends', async () => {
    reply([{ variantId: 'v', sku: 'A', name: 'A' }]);
    expect((await lookupOne(' 123 ')).sku).toBe('A');
  });
  it('refuses no match and ambiguous matches with a clear message', async () => {
    reply([]); await expect(lookupOne('x')).rejects.toThrow('Nothing matches');
    reply([{ sku: 'A' }, { sku: 'B' }]); await expect(lookupOne('x')).rejects.toThrow('matches 2 items');
  });
  it('does not call the server for an empty code', async () => {
    const f = reply([]); await expect(lookupOne('  ')).rejects.toThrow(); expect(f).not.toHaveBeenCalled();
  });
});
