import { describe, expect, it } from 'vitest';
import { cartReducer, previewTotal, toSaleLines, type CartLine } from './cart';
import { toDecimal } from './money';

const tea = { variantId: 'v1', sku: 'TEA', name: 'Tea', unitPrice: '105.00' };
const phone = { variantId: 'v2', sku: 'PH', name: 'Phone', unitPrice: '1000.00', serial: true };

describe('cart', () => {
  it('merges repeated scans of a normal item into one line', () => {
    let s: CartLine[] = [];
    s = cartReducer(s, { type: 'add', item: tea }); s = cartReducer(s, { type: 'add', item: tea });
    expect(s).toHaveLength(1); expect(s[0].quantity).toBe('2');
    expect(toDecimal(previewTotal(s))).toBe('210.00');
  });
  it('a serial item gets its quantity from the scanned serial numbers, never from typing', () => {
    let s = cartReducer([], { type: 'add', item: phone });
    expect(s[0].quantity).toBe('0');
    s = cartReducer(s, { type: 'addSerial', variantId: 'v2', serial: ' 490154203237518 ' });
    s = cartReducer(s, { type: 'addSerial', variantId: 'v2', serial: '490154203237518' });   // same unit scanned twice
    s = cartReducer(s, { type: 'setQty', variantId: 'v2', quantity: '9' });
    expect(s[0].serials).toEqual(['490154203237518']); expect(s[0].quantity).toBe('1');
    s = cartReducer(s, { type: 'removeSerial', variantId: 'v2', serial: '490154203237518' });
    expect(s[0].quantity).toBe('0');
  });
  it('builds sale lines without empty serial lines and with promotions attached', () => {
    let s = cartReducer([], { type: 'add', item: phone });
    s = cartReducer(s, { type: 'add', item: tea }); s = cartReducer(s, { type: 'setPromotion', variantId: 'v1', promotionId: 'p9' });
    expect(toSaleLines(s)).toEqual([{ variantId: 'v1', quantity: 1, promotionId: 'p9' }]);
    s = cartReducer(s, { type: 'addSerial', variantId: 'v2', serial: 'abc123' });
    expect(toSaleLines(s)[0]).toEqual({ variantId: 'v2', quantity: 1, serials: ['ABC123'] });
  });
  it('removes and clears', () => {
    let s = cartReducer([], { type: 'add', item: tea });
    s = cartReducer(s, { type: 'remove', variantId: 'v1' }); expect(s).toEqual([]);
    s = cartReducer(cartReducer(s, { type: 'add', item: tea }), { type: 'clear' }); expect(s).toEqual([]);
  });
});
