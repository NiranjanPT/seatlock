import { describe, expect, it } from 'vitest';
import {
  formatDayLabel,
  formatDuration,
  formatPrice,
  formatReleaseDate,
  formatShowDateTime,
  formatShowTime,
  lowestPrice,
} from './format';

describe('formatPrice', () => {
  it('uses the rupee sign, two decimals and Indian digit grouping (lakh)', () => {
    expect(formatPrice(250)).toBe('₹250.00');
    expect(formatPrice(1500.5)).toBe('₹1,500.50');
    expect(formatPrice(150000)).toBe('₹1,50,000.00');
  });
});

describe('lowestPrice', () => {
  it('is the cheapest category', () => {
    expect(lowestPrice({ RECLINER: 600, SILVER: 180, GOLD: 250 })).toBe(180);
  });

  it('is undefined without prices', () => {
    expect(lowestPrice({})).toBeUndefined();
  });
});

describe('show times are shown in IST, whatever the browser zone', () => {
  it('14:00 UTC is 7:30 pm in India', () => {
    expect(formatShowTime('2026-12-08T14:00:00Z')).toBe('7:30 pm');
  });

  it('19:00 UTC on the 7th is already 12:30 am on the 8th in India', () => {
    expect(formatShowTime('2026-12-07T19:00:00Z')).toBe('12:30 am');
    expect(formatShowDateTime('2026-12-07T19:00:00Z')).toMatch(/Tue,? 8 Dec,? 12:30 am/);
  });
});

describe('calendar dates (LocalDate) never shift by a day', () => {
  it('formats the date as written', () => {
    expect(formatReleaseDate('2026-12-05')).toBe('5 December 2026');
    expect(formatReleaseDate('2026-01-01')).toBe('1 January 2026');
    expect(formatDayLabel('2026-12-08')).toBe('Tue 8 Dec');
  });
});

describe('formatDuration', () => {
  it.each([
    [166, '2h 46m'],
    [120, '2h'],
    [45, '45m'],
  ])('%i minutes → %s', (minutes, expected) => {
    expect(formatDuration(minutes)).toBe(expected);
  });
});
