import { lineAmount, parsePaise, type Paise } from './money';

export interface CartLine {
  variantId: string; sku: string; name: string; unitPrice: string; mrp?: string | null; quantity: string;
  serial?: boolean; serials: string[]; promotionId?: string; discountPct?: string;
}
export type CartAction =
  | { type: 'add'; item: Omit<CartLine, 'quantity' | 'serials'> & { quantity?: string } }
  | { type: 'setQty'; variantId: string; quantity: string }
  | { type: 'addSerial'; variantId: string; serial: string }
  | { type: 'removeSerial'; variantId: string; serial: string }
  | { type: 'remove'; variantId: string }
  | { type: 'setPromotion'; variantId: string; promotionId?: string }
  | { type: 'clear' };

export function cartReducer(state: CartLine[], a: CartAction): CartLine[] {
  switch (a.type) {
    case 'add': {
      const i = state.findIndex((l) => l.variantId === a.item.variantId);
      if (i >= 0) {
        const l = state[i];
        if (l.serial) return state;   // a serial item is added unit by unit by scanning its serial number
        return state.map((x, j) => (j === i ? { ...x, quantity: String(Number(x.quantity) + Number(a.item.quantity ?? '1')) } : x));
      }
      return [...state, { ...a.item, quantity: a.item.serial ? '0' : a.item.quantity ?? '1', serials: [] }];
    }
    case 'setQty': return state.map((l) => (l.variantId === a.variantId && !l.serial ? { ...l, quantity: a.quantity } : l));
    case 'addSerial': return state.map((l) => {
      if (l.variantId !== a.variantId || !l.serial) return l;
      const s = a.serial.trim().toUpperCase();
      if (!s || l.serials.includes(s)) return l;
      const serials = [...l.serials, s];
      return { ...l, serials, quantity: String(serials.length) };
    });
    case 'removeSerial': return state.map((l) => {
      if (l.variantId !== a.variantId) return l;
      const serials = l.serials.filter((s) => s !== a.serial);
      return { ...l, serials, quantity: String(serials.length) };
    });
    case 'setPromotion': return state.map((l) => (l.variantId === a.variantId ? { ...l, promotionId: a.promotionId } : l));
    case 'remove': return state.filter((l) => l.variantId !== a.variantId);
    case 'clear': return [];
  }
}

/** Preview only: prices are tax-inclusive, so the preview is quantity x price. The server's invoice is the truth. */
export function previewTotal(lines: CartLine[]): Paise {
  return lines.reduce((sum, l) => { const q = Number(l.quantity); return q > 0 ? sum + lineAmount(parsePaise(l.unitPrice), l.quantity) : sum; }, 0n);
}

export function toSaleLines(lines: CartLine[]) {
  return lines.filter((l) => Number(l.quantity) > 0).map((l) => ({
    variantId: l.variantId, quantity: Number(l.quantity), ...(l.serial ? { serials: l.serials } : {}), ...(l.promotionId ? { promotionId: l.promotionId } : {}),
  }));
}
