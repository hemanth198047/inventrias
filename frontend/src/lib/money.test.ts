import { describe, expect, it } from 'vitest';
import { formatINR, lineAmount, parsePaise, toDecimal } from './money';

describe('money', () => {
  it('parses and prints without floating point error', () => {
    expect(toDecimal(parsePaise('0.1') + parsePaise('0.2'))).toBe('0.30');
    expect(toDecimal(parsePaise(19.99))).toBe('19.99');
    expect(toDecimal(parsePaise('-5'))).toBe('-5.00');
  });
  it('rejects things that are not amounts', () => {
    expect(() => parsePaise('12.345')).toThrow();
    expect(() => parsePaise('abc')).toThrow();
    expect(() => parsePaise('')).toThrow();
  });
  it('groups digits the Indian way', () => {
    expect(formatINR(parsePaise('1234567.5'))).toBe('₹12,34,567.50');
    expect(formatINR(parsePaise('999'))).toBe('₹999.00');
    expect(formatINR(parsePaise('-1000'))).toBe('-₹1,000.00');
  });
  it('multiplies price by fractional quantity and rounds half up', () => {
    expect(toDecimal(lineAmount(parsePaise('105'), '2'))).toBe('210.00');
    expect(toDecimal(lineAmount(parsePaise('33.33'), '0.5'))).toBe('16.67');
    expect(toDecimal(lineAmount(parsePaise('100'), '0.333'))).toBe('33.30');
    expect(() => lineAmount(parsePaise('1'), '1.2345')).toThrow();
  });
});
