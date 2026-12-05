import { describe, expect, it } from 'vitest';
import { checkoutKeyFor, forgetCheckoutKey } from './checkoutKeys';

describe('checkoutKeys', () => {
  it('reuses the key for the same hold and choice, and makes a new one for another choice or hold', () => {
    const pay = checkoutKeyFor('hold-1', 'SUCCESS');
    expect(checkoutKeyFor('hold-1', 'SUCCESS')).toBe(pay);
    const decline = checkoutKeyFor('hold-1', 'FAILURE');
    expect(decline).not.toBe(pay);
    expect(checkoutKeyFor('hold-2', 'FAILURE')).not.toBe(decline);
    expect(sessionStorage.getItem('seatlock.checkout.hold-1')).toContain(decline);
  });

  it('forget starts a clean attempt; entries older than the server keeps keys (24 h) are pruned', () => {
    const now = Date.now();
    const first = checkoutKeyFor('hold-1', 'SUCCESS', now);
    forgetCheckoutKey('hold-1');
    expect(checkoutKeyFor('hold-1', 'SUCCESS', now)).not.toBe(first);

    checkoutKeyFor('old-hold', 'SUCCESS', now);
    checkoutKeyFor('hold-3', 'SUCCESS', now + 25 * 60 * 60 * 1000);
    expect(sessionStorage.getItem('seatlock.checkout.old-hold')).toBeNull();
  });
});
