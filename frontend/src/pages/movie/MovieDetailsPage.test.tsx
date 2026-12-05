import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MovieShowtimes, ShowDetails } from '../../api/catalogApi';
import { movie, MOVIE_ID, showtime, showtimes } from '../../test/catalog';
import { renderApp, withoutSessionCookie } from '../../test/render';
import { server } from '../../test/server';

// 19:00 UTC on Sat 5 Dec is already 00:30 on Sun 6 Dec in India: the cinemas' "today" is the 6th
const NOW = new Date('2026-12-05T19:00:00Z');

const PUNE = {
  id: '01937a6e-0000-7000-b000-000000000001',
  name: 'Cinema One',
  city: 'Pune',
  address: '1 FC Road',
};
const MUMBAI = {
  id: '01937a6e-0000-7000-b000-000000000002',
  name: 'Screen House',
  city: 'Mumbai',
  address: '2 Linking Rd',
};

/** Serves the movie and its showtimes, recording each showtimes request's query parameters. */
function details(response: (params: URLSearchParams) => MovieShowtimes, overrides = {}) {
  const requests: URLSearchParams[] = [];
  server.use(
    http.get(`/api/v1/movies/${MOVIE_ID}`, () =>
      HttpResponse.json(movie({ id: MOVIE_ID, title: 'Dune: Part Two', ...overrides })),
    ),
    http.get('/api/v1/movies/filters', () =>
      HttpResponse.json({ cities: ['Mumbai', 'Pune'], genres: [], languages: [] }),
    ),
    http.get(`/api/v1/movies/${MOVIE_ID}/shows`, ({ request }) => {
      const params = new URL(request.url).searchParams;
      requests.push(params);
      return HttpResponse.json(response(params));
    }),
  );
  return requests;
}

const noShows = (params: URLSearchParams) => showtimes(params.get('date')!);

describe('movie details page', () => {
  beforeEach(() => {
    // Only Date is faked: MSW, user-event and React's scheduling keep real timers
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(NOW);
    withoutSessionCookie();
  });
  afterEach(() => vi.useRealTimers());

  it('shows the movie: poster, title, genres, language, duration, release date, description', async () => {
    details(noShows, {
      genres: ['Sci-Fi', 'Adventure'],
      language: 'English',
      durationMinutes: 166,
      releaseDate: '2024-03-01',
      description: 'Paul Atreides unites with the Fremen.',
    });

    renderApp(`/movies/${MOVIE_ID}`);

    expect(await screen.findByRole('heading', { level: 1, name: 'Dune: Part Two' })).toBeInTheDocument();
    const genres = screen.getByRole('list', { name: 'Genres' });
    expect(
      within(genres)
        .getAllByRole('listitem')
        .map((li) => li.textContent),
    ).toEqual(['Sci-Fi', 'Adventure']);
    expect(screen.getByText('2h 46m')).toBeInTheDocument();
    expect(screen.getByText('Released 1 March 2024')).toBeInTheDocument();
    expect(screen.getByText('Paul Atreides unites with the Fremen.')).toBeInTheDocument();
    const poster = screen.getByRole('img', { name: 'Dune: Part Two poster' });
    expect(poster).toHaveAttribute('src', `/api/v1/movies/${MOVIE_ID}/poster`);
    expect(poster).toHaveAttribute('loading', 'eager');
  });

  it('a movie without a poster shows the placeholder', async () => {
    details(noShows, { posterUrl: null });

    renderApp(`/movies/${MOVIE_ID}`);

    expect(await screen.findByRole('img', { name: 'Dune: Part Two: no poster' })).toBeInTheDocument();
  });

  it('the date strip covers 7 days from today in IST, and asks for today first', async () => {
    const requests = details(noShows);

    renderApp(`/movies/${MOVIE_ID}`);

    const strip = await screen.findByRole('group', { name: 'Show date' });
    const days = within(strip).getAllByRole('button');
    expect(days.map((button) => button.getAttribute('aria-label'))).toEqual([
      'Today, Sun 6 Dec',
      'Tomorrow, Mon 7 Dec',
      'Tue 8 Dec',
      'Wed 9 Dec',
      'Thu 10 Dec',
      'Fri 11 Dec',
      'Sat 12 Dec',
    ]);
    expect(days[0]).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => expect(requests[0]?.get('date')).toBe('2026-12-06'));
    expect(await screen.findByRole('heading', { name: 'No shows on Sun 6 Dec' })).toBeInTheDocument();
  });

  it('picking a date puts it in the URL and asks for that day', async () => {
    const requests = details(noShows);
    const { router, user } = renderApp(`/movies/${MOVIE_ID}`);

    await user.click(await screen.findByRole('button', { name: 'Tue 8 Dec' }));

    expect(router.state.location.search).toBe('?date=2026-12-08');
    expect(screen.getByRole('button', { name: 'Tue 8 Dec' })).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => expect(requests.at(-1)?.get('date')).toBe('2026-12-08'));
  });

  it('a date in the URL outside the 7 days falls back to today', async () => {
    const requests = details(noShows);

    renderApp(`/movies/${MOVIE_ID}?date=2027-01-30`);

    await waitFor(() => expect(requests[0]?.get('date')).toBe('2026-12-06'));
  });

  it('groups showtimes by theatre and screen, hides started shows and prices "from" the cheapest seat', async () => {
    details((params) =>
      showtimes(params.get('date')!, [
        {
          theatre: PUNE,
          shows: [
            showtime({
              id: '01937a6e-0000-7000-9000-000000000003',
              screenId: 'audi-2',
              screenName: 'Audi 2',
              startTime: '2026-12-06T13:30:00Z',
              prices: { GOLD: 1250 },
            }),
            showtime({
              id: '01937a6e-0000-7000-9000-000000000002',
              screenId: 'audi-1',
              screenName: 'Audi 1',
              startTime: '2026-12-06T14:00:00Z',
              prices: { RECLINER: 600, SILVER: 180, GOLD: 250 },
            }),
            showtime({
              id: '01937a6e-0000-7000-9000-000000000001',
              screenId: 'audi-1',
              screenName: 'Audi 1',
              startTime: '2026-12-06T04:30:00Z',
              prices: { SILVER: 150 },
            }),
            // Started already (00:15 IST, before "now" = 00:30 IST): the cached answer may still contain it
            showtime({
              id: '01937a6e-0000-7000-9000-000000000009',
              screenId: 'audi-1',
              screenName: 'Audi 1',
              startTime: '2026-12-05T18:45:00Z',
            }),
          ],
        },
        {
          theatre: MUMBAI,
          shows: [showtime({ id: '01937a6e-0000-7000-9000-000000000004', screenName: 'Screen 1' })],
        },
      ]),
    );

    renderApp(`/movies/${MOVIE_ID}`);

    const pune = await screen.findByRole('region', { name: 'Cinema One' });
    expect(within(pune).getByText('1 FC Road, Pune')).toBeInTheDocument();
    const audi1 = within(pune).getByRole('group', { name: 'Audi 1' });
    // Sorted by start, in IST: 10:00 am before 7:30 pm; the 12:15 am show has started
    expect(
      within(audi1)
        .getAllByRole('link')
        .map((link) => link.textContent),
    ).toEqual(['10:00 am from ₹150.00', '7:30 pm from ₹180.00']);
    expect(within(audi1).getByRole('link', { name: '7:30 pm from ₹180.00' })).toHaveAttribute(
      'href',
      '/shows/01937a6e-0000-7000-9000-000000000002',
    );
    const audi2 = within(pune).getByRole('group', { name: 'Audi 2' });
    expect(within(audi2).getByRole('link')).toHaveTextContent('7:00 pm from ₹1,250.00');
    expect(screen.queryByText(/12:15 am/)).not.toBeInTheDocument();

    const mumbai = screen.getByRole('region', { name: 'Screen House' });
    expect(within(mumbai).getByRole('group', { name: 'Screen 1' })).toBeInTheDocument();
  });

  it('the city comes from the URL; with no shows there, "Show all cities" drops it', async () => {
    const requests = details(noShows);
    const { router, user } = renderApp(`/movies/${MOVIE_ID}?city=Pune`);

    expect(await screen.findByRole('heading', { name: 'No shows on Sun 6 Dec in Pune' })).toBeInTheDocument();
    expect(requests[0]?.get('city')).toBe('Pune');
    await waitFor(() => expect(screen.getByLabelText('City')).toHaveValue('Pune'));

    await user.click(screen.getByRole('button', { name: 'Show all cities' }));

    expect(router.state.location.search).toBe('');
    await waitFor(() => expect(requests.at(-1)?.has('city')).toBe(false));
  });

  it('a showtime leads to the show page, which asks anonymous users to log in', async () => {
    const showId = '01937a6e-0000-7000-9000-000000000002';
    details((params) =>
      showtimes(params.get('date')!, [{ theatre: PUNE, shows: [showtime({ id: showId })] }]),
    );
    server.use(
      http.get(`/api/v1/shows/${showId}`, () =>
        HttpResponse.json({
          id: showId,
          startTime: '2026-12-06T14:00:00Z',
          endTime: '2026-12-06T16:46:00Z',
          movie: movie({ id: MOVIE_ID, title: 'Dune: Part Two' }),
          theatre: PUNE,
          screen: { id: 'audi-1', name: 'Audi 1' },
          layout: { rows: 0, cols: 0, seatCount: 0, seats: [] },
          prices: { GOLD: 250, SILVER: 180 },
        } satisfies ShowDetails),
      ),
    );
    const { router, user } = renderApp(`/movies/${MOVIE_ID}`);

    await user.click(await screen.findByRole('link', { name: '7:30 pm from ₹180.00' }));

    expect(router.state.location.pathname).toBe(`/shows/${showId}`);
    expect(await screen.findByRole('heading', { name: 'Dune: Part Two' })).toBeInTheDocument();
    expect(screen.getByText('Cinema One, Pune · Audi 1')).toBeInTheDocument();
    const prices = screen.getByRole('list', { name: 'Prices' });
    expect(
      within(prices)
        .getAllByRole('listitem')
        .map((li) => li.textContent),
    ).toEqual(['Silver ₹180.00', 'Gold ₹250.00']);
    expect(
      within(screen.getByRole('main')).getByRole('link', { name: 'Log in to choose your seats' }),
    ).toHaveAttribute('href', `/login?next=${encodeURIComponent(`/shows/${showId}`)}`);
  });
});

describe('not found and errors', () => {
  beforeEach(() => withoutSessionCookie());

  it('an unknown movie id shows "Movie not found"', async () => {
    server.use(
      http.get(`/api/v1/movies/${MOVIE_ID}`, () =>
        HttpResponse.json({ title: 'Not found', status: 404 }, { status: 404 }),
      ),
      http.get(`/api/v1/movies/${MOVIE_ID}/shows`, () =>
        HttpResponse.json({ title: 'Not found', status: 404 }, { status: 404 }),
      ),
    );

    renderApp(`/movies/${MOVIE_ID}`);

    expect(await screen.findByRole('heading', { name: 'Movie not found' })).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument(); // a 404 is not an error toast
  });

  it('a malformed id shows "Movie not found" without asking the API', async () => {
    // No handler for it: a request would fail the test (onUnhandledFrame: 'error')
    renderApp('/movies/not-a-uuid');

    expect(await screen.findByRole('heading', { name: 'Movie not found' })).toBeInTheDocument();
  });

  it('a failing showtimes request shows a toast with the Ref', async () => {
    details(noShows);
    server.use(
      http.get(`/api/v1/movies/${MOVIE_ID}/shows`, () =>
        HttpResponse.json(
          { title: 'Service unavailable', status: 503, detail: 'Try later.', correlationId: 'corr-503' },
          { status: 503 },
        ),
      ),
    );

    renderApp(`/movies/${MOVIE_ID}`);

    const toast = (await screen.findByRole('button', { name: 'Copy' })).closest('[role="alert"]')!;
    expect(toast).toHaveTextContent('Service unavailable');
    expect(toast).toHaveTextContent('Ref: corr-503');
    expect(screen.getByRole('button', { name: 'Try again' })).toBeInTheDocument();
  });

  it('an unknown show id shows "Show not found"', async () => {
    renderApp('/shows/nope');

    expect(await screen.findByRole('heading', { name: 'Show not found' })).toBeInTheDocument();
  });
});
