import { http, HttpResponse } from 'msw';
import type { Movie, MovieFilters, MovieShowtimes, MovieSummary, Page, Showtime } from '../api/catalogApi';

/** Catalog test data and MSW handlers. Ids are fixed, valid UUIDs, so routes and assertions can name them. */

export const MOVIE_ID = '01937a6e-0000-7000-8000-000000000001';

let counter = 0;

export function movieSummary(overrides: Partial<MovieSummary> = {}): MovieSummary {
  counter += 1;
  const id = overrides.id ?? `01937a6e-0000-7000-8000-${String(counter).padStart(12, '0')}`;
  return {
    id,
    title: `Movie ${counter}`,
    language: 'English',
    genres: ['Drama'],
    durationMinutes: 120,
    rating: 'UA',
    releaseDate: '2026-11-01',
    posterUrl: `/api/v1/movies/${id}/poster`,
    ...overrides,
  };
}

export function movie(overrides: Partial<Movie> = {}): Movie {
  return { ...movieSummary(overrides), description: 'A test movie.', ...overrides };
}

export function page<T>(content: T[], { page = 0, size = 24, totalElements = content.length } = {}): Page<T> {
  return { content, page, size, totalElements, totalPages: Math.ceil(totalElements / size) };
}

export const noFilters: MovieFilters = { cities: [], genres: [], languages: [] };

export function showtime(overrides: Partial<Showtime> = {}): Showtime {
  return {
    id: '01937a6e-0000-7000-9000-000000000001',
    screenId: '01937a6e-0000-7000-a000-000000000001',
    screenName: 'Audi 1',
    startTime: '2026-12-06T14:00:00Z',
    endTime: '2026-12-06T16:00:00Z',
    prices: { SILVER: 180, GOLD: 250 },
    ...overrides,
  };
}

export function showtimes(date: string, theatres: MovieShowtimes['theatres'] = []): MovieShowtimes {
  return { movieId: MOVIE_ID, date, theatres };
}

/** A new system: no movies, no theatres. */
export const emptyCatalogHandlers = [
  http.get('/api/v1/movies', ({ request }) => {
    const url = new URL(request.url);
    return HttpResponse.json(page([], { size: Number(url.searchParams.get('size') ?? 24) }));
  }),
  http.get('/api/v1/movies/filters', () => HttpResponse.json(noFilters)),
];
