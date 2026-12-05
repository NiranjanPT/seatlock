import { describe, expect, it } from 'vitest';
import { daysIn, formatCompactPrice, lastDays, rangeFrom, rangeLabel, rangeProblem } from './analyticsRange';

describe('analytics range', () => {
  it('presets count today in', () => {
    expect(lastDays(7, '2026-12-05')).toEqual({ from: '2026-11-29', to: '2026-12-05' });
    expect(lastDays(30, '2026-12-05')).toEqual({ from: '2026-11-06', to: '2026-12-05' });
    expect(daysIn({ from: '2026-11-29', to: '2026-12-05' })).toBe(7);
  });

  it('applies the API rules: both dates, from <= to, at most 366 days', () => {
    expect(rangeProblem({ from: '2026-12-01', to: '2026-12-01' })).toBeNull();
    expect(rangeProblem({ from: '2026-12-02', to: '2026-12-01' })).toBe('“From” must not be after “To”.');
    expect(rangeProblem({ from: '2025-12-01', to: '2026-12-01' })).toBeNull(); // 366 days
    expect(rangeProblem({ from: '2025-11-30', to: '2026-12-01' })).toBe(
      'The period may be at most 366 days.',
    );
    expect(rangeProblem({ from: '', to: '2026-12-01' })).toBe('Enter both dates.');
  });

  it('reads the URL, falling back to the last 7 days', () => {
    expect(rangeFrom(new URLSearchParams('from=2026-11-01&to=2026-11-30'), '2026-12-05')).toEqual({
      from: '2026-11-01',
      to: '2026-11-30',
    });
    expect(rangeFrom(new URLSearchParams('from=2026-12-09&to=2026-12-01'), '2026-12-05')).toEqual({
      from: '2026-11-29',
      to: '2026-12-05',
    });
  });

  it('labels and compact rupees', () => {
    expect(rangeLabel({ from: '2026-11-29', to: '2026-12-05' })).toBe('Sun 29 Nov – Sat 5 Dec');
    expect(rangeLabel({ from: '2026-12-05', to: '2026-12-05' })).toBe('Sat 5 Dec');
    expect(formatCompactPrice(150000)).toBe('₹1.5L');
    expect(formatCompactPrice(0)).toBe('₹0');
  });
});
