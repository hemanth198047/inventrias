/** Mirrors the server: digits of EAN-8 / UPC-A / EAN-13 / GTIN-14 length are manufacturer numbers and must pass the check digit; anything else is the shop's or supplier's own code. */
export function gtinValid(code: string): boolean {
  if (!/^\d+$/.test(code) || ![8, 12, 13, 14].includes(code.length)) return false;
  const digits = code.split('').map(Number); const check = digits.pop()!;
  const sum = digits.reverse().reduce((s, d, i) => s + d * (i % 2 === 0 ? 3 : 1), 0);
  return (10 - (sum % 10)) % 10 === check;
}
export function looksLikeGtin(code: string): boolean { return /^\d+$/.test(code) && [8, 12, 13, 14].includes(code.length); }

export type BarcodeInput = { code?: string; origin: string; symbology?: string; primary: true };
export function barcodeFor(raw: string): BarcodeInput {
  const code = raw.trim();
  if (!code) return { origin: 'INTERNAL_GENERATED', symbology: 'EAN13', primary: true };
  if (looksLikeGtin(code)) {
    if (!gtinValid(code)) throw new Error(`${code} looks like a standard barcode number but its last (check) digit is wrong. Check for a typo.`);
    return { code, origin: 'EXTERNAL_MANUFACTURER', symbology: { 8: 'EAN8', 12: 'UPCA', 13: 'EAN13', 14: 'GTIN14' }[code.length], primary: true };
  }
  return { code, origin: 'SUPPLIER_ASSIGNED', symbology: 'CODE128', primary: true };
}
