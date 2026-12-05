import { describe, expect, it } from 'vitest';
import { showtime, showtimes } from '../../test/catalog';
import { groupShowtimes } from './showtimes';

const theatre = (id: string, name: string) => ({ id, name, city: 'Pune', address: '1 Main Road' });

describe('groupShowtimes', () => {
  const now = Date.parse('2026-12-06T10:00:00Z');

  it('groups theatre → screen (first-appearance order), sorts by start and drops started shows', () => {
    const response = showtimes('2026-12-06', [
      {
        theatre: theatre('t1', 'Cinema One'),
        shows: [
          showtime({ id: 's3', screenId: 'a2', screenName: 'Audi 2', startTime: '2026-12-06T12:00:00Z' }),
          showtime({ id: 's2', screenId: 'a1', screenName: 'Audi 1', startTime: '2026-12-06T15:00:00Z' }),
          showtime({ id: 's1', screenId: 'a1', screenName: 'Audi 1', startTime: '2026-12-06T11:00:00Z' }),
          showtime({ id: 'past', screenId: 'a1', screenName: 'Audi 1', startTime: '2026-12-06T10:00:00Z' }),
        ],
      },
    ]);

    const [group] = groupShowtimes(response, now);

    expect(group!.screens.map((s) => [s.screenName, s.shows.map((show) => show.id)])).toEqual([
      ['Audi 1', ['s1', 's2']],
      ['Audi 2', ['s3']],
    ]);
  });

  it('drops a theatre whose shows have all started', () => {
    const response = showtimes('2026-12-06', [
      { theatre: theatre('t1', 'Old'), shows: [showtime({ startTime: '2026-12-06T09:00:00Z' })] },
      { theatre: theatre('t2', 'New'), shows: [showtime({ startTime: '2026-12-06T18:00:00Z' })] },
    ]);

    expect(groupShowtimes(response, now).map((group) => group.theatre.name)).toEqual(['New']);
  });
});
