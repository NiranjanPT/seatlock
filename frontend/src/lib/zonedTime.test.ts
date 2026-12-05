import { describe, expect, it } from 'vitest';
import { addDays, cinemaLocalToInstant, instantToCinemaLocal, isTime } from './zonedTime';

describe('IST wall clock ↔ UTC instant', () => {
  it('2:00 pm IST is 08:30 UTC the same day', () => {
    expect(cinemaLocalToInstant('2026-12-06', '14:00')).toBe('2026-12-06T08:30:00Z');
  });

  it('00:30 IST is 19:00 UTC the day before', () => {
    expect(cinemaLocalToInstant('2026-12-07', '00:30')).toBe('2026-12-06T19:00:00Z');
  });

  it('23:59 IST stays on its IST date', () => {
    expect(cinemaLocalToInstant('2026-12-31', '23:59')).toBe('2026-12-31T18:29:00Z');
    expect(instantToCinemaLocal('2026-12-31T18:29:00Z')).toEqual({ date: '2026-12-31', time: '23:59' });
  });

  it('round-trips, across a year end', () => {
    for (const [date, time] of [
      ['2027-01-01', '00:00'],
      ['2026-12-06', '19:45'],
      ['2026-02-28', '05:29'],
    ] as const) {
      expect(instantToCinemaLocal(cinemaLocalToInstant(date, time))).toEqual({ date, time });
    }
  });

  it('reads an instant as IST whatever its own offset notation', () => {
    expect(instantToCinemaLocal('2026-12-06T19:00:00.000Z')).toEqual({ date: '2026-12-07', time: '00:30' });
  });
});

describe('helpers', () => {
  it('isTime accepts 00:00 to 23:59 only', () => {
    expect(['00:00', '09:05', '23:59'].every(isTime)).toBe(true);
    expect(['24:00', '9:05', '12:60', ''].some(isTime)).toBe(false);
  });

  it('addDays crosses month and year ends', () => {
    expect(addDays('2026-12-30', 3)).toBe('2027-01-02');
    expect(addDays('2026-03-01', -1)).toBe('2026-02-28');
  });
});
