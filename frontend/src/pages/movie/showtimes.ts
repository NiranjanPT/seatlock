import type { MovieShowtimes, Showtime, Theatre } from '../../api/catalogApi';

export interface ScreenShowtimes {
  screenId: string;
  screenName: string;
  shows: Showtime[];
}

export interface TheatreShowtimes {
  theatre: Theatre;
  screens: ScreenShowtimes[];
}

/**
 * Theatre → screen → showtimes, for display. The API groups by theatre only; screens keep the order in which they
 * first appear and shows are sorted by start. Shows that have started by `now` are dropped: the server already leaves
 * them out, but its answer may be cached for a couple of minutes (Redis, then TanStack Query), and the page stays open
 * longer than that. Theatres left without a show are dropped too.
 */
export function groupShowtimes(response: MovieShowtimes, now: number): TheatreShowtimes[] {
  return response.theatres
    .map(({ theatre, shows }) => {
      const upcoming = shows
        .filter((show) => Date.parse(show.startTime) > now)
        .sort((a, b) => Date.parse(a.startTime) - Date.parse(b.startTime));
      const screens = new Map<string, ScreenShowtimes>();
      for (const show of upcoming) {
        const screen = screens.get(show.screenId) ?? {
          screenId: show.screenId,
          screenName: show.screenName,
          shows: [],
        };
        screen.shows.push(show);
        screens.set(show.screenId, screen);
      }
      return { theatre, screens: [...screens.values()] };
    })
    .filter((group) => group.screens.length > 0);
}
