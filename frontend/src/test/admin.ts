import { http, HttpResponse } from 'msw';
import type { AdminOverview, AdminShow } from '../api/adminApi';
import { page } from './catalog';

/** Admin test data and MSW handlers. */

export function overview(overrides: Partial<AdminOverview> = {}): AdminOverview {
  return {
    theatres: 0,
    screens: 0,
    screensWithLayout: 0,
    movies: 0,
    moviesWithPoster: 0,
    shows: 0,
    upcomingShows: 0,
    ...overrides,
  };
}

/** A system where every first-run step is done. */
export const setUpOverview = overview({
  theatres: 2,
  screens: 3,
  screensWithLayout: 3,
  movies: 4,
  moviesWithPoster: 4,
  shows: 12,
  upcomingShows: 9,
});

export function overviewHandler(value: AdminOverview = overview()) {
  return http.get('/api/v1/admin/overview', () => HttpResponse.json(value));
}

export const THEATRE_ID = '0193dddd-0000-7000-8000-000000000001';
export const SCREEN_ID = '0193dddd-0000-7000-8000-0000000000a1';
export const ADMIN_MOVIE_ID = '0193eeee-0000-7000-8000-000000000001';
export const ADMIN_SHOW_ID = '0193ffff-0000-7000-8000-000000000001';

export function adminShow(overrides: Partial<AdminShow> = {}): AdminShow {
  return {
    id: ADMIN_SHOW_ID,
    movieId: ADMIN_MOVIE_ID,
    movieTitle: 'Orbit Nine',
    theatreId: THEATRE_ID,
    theatreName: 'Riverside Cinemas',
    city: 'Pune',
    screenId: SCREEN_ID,
    screenName: 'Audi 1',
    startTime: '2026-12-06T08:30:00Z',
    endTime: '2026-12-06T10:40:00Z',
    prices: { SILVER: 150, GOLD: 250 },
    ...overrides,
  };
}

/** `GET /admin/shows`: `shows` for any filter, or a function of the request's query. */
export function adminShowsHandler(shows: AdminShow[] | ((params: URLSearchParams) => AdminShow[]) = []) {
  return http.get('/api/v1/admin/shows', ({ request }) => {
    const params = new URL(request.url).searchParams;
    const all = typeof shows === 'function' ? shows(params) : shows;
    const size = Number(params.get('size') ?? 20);
    return HttpResponse.json(page(all.slice(0, size), { size, totalElements: all.length }));
  });
}
