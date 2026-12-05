import { describe, expect, it } from 'vitest';
import { isIsoDate, nextDays, todayInCinema } from './cinemaTime';

describe('todayInCinema', () => {
  it('is the date in India, not in UTC', () => {
    // 19:00 UTC on 5 Dec = 00:30 IST on 6 Dec
    expect(todayInCinema(new Date('2026-12-05T19:00:00Z'))).toBe('2026-12-06');
    // 18:29 UTC = 23:59 IST, still the 5th
    expect(todayInCinema(new Date('2026-12-05T18:29:00Z'))).toBe('2026-12-05');
  });
});

describe('nextDays', () => {
  it('counts calendar days across month and year ends', () => {
    expect(nextDays('2026-12-29', 7)).toEqual([
      '2026-12-29',
      '2026-12-30',
      '2026-12-31',
      '2027-01-01',
      '2027-01-02',
      '2027-01-03',
      '2027-01-04',
    ]);
  });
});

describe('isIsoDate', () => {
  it('accepts real YYYY-MM-DD dates only', () => {
    expect(isIsoDate('2026-12-08')).toBe(true);
    expect(isIsoDate('2028-02-29')).toBe(true);
    expect(isIsoDate('2026-02-30')).toBe(false);
    expect(isIsoDate('2026-12-8')).toBe(false);
    expect(isIsoDate('tomorrow')).toBe(false);
    expect(isIsoDate('')).toBe(false);
    expect(isIsoDate(null)).toBe(false);
  });
});
