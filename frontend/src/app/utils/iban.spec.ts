import { describe, expect, it } from 'vitest';
import { isValidIban, maskIbanDisplay, normalizeIban } from './iban';

describe('iban utils', () => {
  it('validates German and EU IBANs with MOD-97', () => {
    expect(isValidIban('DE89 3704 0044 0532 0130 00')).toBe(true);
    expect(isValidIban('FR1420041010050500013M02606')).toBe(true);
    expect(isValidIban('DE00370400440532013000')).toBe(false);
    expect(isValidIban('DE8937040044053201300')).toBe(false);
  });

  it('normalizes and masks IBANs for GDPR display', () => {
    expect(normalizeIban('de89 3704 0044 0532 0130 00')).toBe('DE89370400440532013000');
    expect(maskIbanDisplay('DE89370400440532013000')).toBe('DE89 **** **** **** **30 00');
    expect(maskIbanDisplay('DE12')).toBe('****');
  });
});
