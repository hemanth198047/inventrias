import { ApiError, get, qs } from './client';

export interface LookupHit {
  variantId: string; productId: string; name: string; variantName?: string; sku: string; matchedBy: string; packQuantity?: number;
  trackingMode: string; expiryTracked: boolean; standardMrp?: number; standardSellingPrice?: number; lifecycleState?: string;
}

/** The server returns every item the code could mean (a barcode is unique, a SKU or name fragment may not be). Exactly one is needed to proceed. */
export async function lookupOne(code: string): Promise<LookupHit> {
  const c = code.trim();
  if (!c) throw new ApiError(0, 'Enter or scan a code first.');
  const hits = await get<LookupHit[]>('/api/catalogue/lookup' + qs({ code: c }));
  if (!Array.isArray(hits) || hits.length === 0) throw new ApiError(404, `Nothing matches "${c}".`);
  if (hits.length > 1) throw new ApiError(409, `"${c}" matches ${hits.length} items (${hits.slice(0, 3).map((h) => h.sku).join(', ')}…). Scan the barcode or type the full SKU.`);
  return hits[0];
}
