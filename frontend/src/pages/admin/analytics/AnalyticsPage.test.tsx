import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { beforeAll, describe, expect, it } from 'vitest';
import type { DailyRevenue, MovieRevenue, ShowOccupancy } from '../../../api/adminApi';
import { todayInCinema } from '../../../lib/cinemaTime';
import { addDays } from '../../../lib/zonedTime';
import { problem, showDetails } from '../../../test/booking';
import { movieSummary } from '../../../test/catalog';
import { renderApp, withSessionCookie } from '../../../test/render';
import { server } from '../../../test/server';

const SHOW_A = '0193aaaa-0000-7000-8000-000000000001';
const SHOW_B = '0193aaaa-0000-7000-8000-000000000002';
const SHOW_GONE = '0193aaaa-0000-7000-8000-000000000003';

function days(from: string, count: number, revenueOn: Record<number, number> = {}): DailyRevenue[] {
  return Array.from({ length: count }, (_, i) => ({
    date: addDays(from, i),
    bookings: revenueOn[i] ? 2 : 0,
    seats: revenueOn[i] ? 3 : 0,
    revenue: revenueOn[i] ?? 0,
  }));
}

const movieRows: MovieRevenue[] = [
  { movieId: 'm1', movieTitle: 'Orbit Nine', bookings: 3, seats: 5, revenue: 1250 },
  { movieId: 'm2', movieTitle: 'The Long Monsoon', bookings: 1, seats: 2, revenue: 300 },
];

/** Analytics handlers that record each request's query. Daily rows follow the requested range. */
function analyticsHandlers({
  revenueOn = { 6: 1550 },
  movies = movieRows,
  occupancy = [],
}: { revenueOn?: Record<number, number>; movies?: MovieRevenue[]; occupancy?: ShowOccupancy[] } = {}) {
  const requests: Record<string, URLSearchParams[]> = { daily: [], movies: [], occupancy: [] };
  server.use(
    http.get('/api/v1/analytics/revenue/daily', ({ request }) => {
      const params = new URL(request.url).searchParams;
      requests.daily!.push(params);
      const from = params.get('from') ?? '';
      const count =
        (Date.parse(`${params.get('to')}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000 + 1;
      return HttpResponse.json(days(from, count, revenueOn));
    }),
    http.get('/api/v1/analytics/revenue/movies', ({ request }) => {
      requests.movies!.push(new URL(request.url).searchParams);
      return HttpResponse.json(movies);
    }),
    http.get('/api/v1/analytics/occupancy', ({ request }) => {
      requests.occupancy!.push(new URL(request.url).searchParams);
      return HttpResponse.json(occupancy);
    }),
  );
  return requests;
}

// The analytics route lazy-loads Recharts, the heaviest module in the app to transform. Load it once here, so that
// cost is not paid inside the first test's findBy wait (which timed out under load); the route's lazy import still
// runs in every test, it just finds the module ready. Lazy loading itself is covered in AdminHomePage.test.tsx.
beforeAll(async () => {
  await import('./AnalyticsPage');
});

describe('analytics', () => {
  it('opens on the last 7 IST days; all three requests carry the same from/to', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const requests = analyticsHandlers();
    const today = todayInCinema();

    renderApp('/admin/analytics');

    expect(await screen.findByRole('figure', { name: 'Revenue per day' })).toBeInTheDocument();
    for (const name of ['daily', 'movies', 'occupancy']) {
      expect(requests[name]![0]?.get('from')).toBe(addDays(today, -6));
      expect(requests[name]![0]?.get('to')).toBe(today);
    }
    expect(requests.occupancy![0]?.get('limit')).toBe('200');
    expect(screen.getByRole('button', { name: 'Last 7 days' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('each chart is a figure with a summary and a data table in ₹', async () => {
    withSessionCookie({ role: 'ADMIN' });
    analyticsHandlers();
    const { user } = renderApp('/admin/analytics');

    const daily = await screen.findByRole('figure', { name: 'Revenue per day' });
    expect(daily).toHaveAccessibleDescription(/₹1,550.00 from 2 confirmed bookings over 7 days; best day/);
    expect(daily.querySelector('svg')).not.toBeNull();

    await user.click(within(daily).getByText('Show data table'));
    const table = within(daily).getByRole('table', { name: 'Revenue per day' });
    expect(within(table).getAllByRole('row')).toHaveLength(8); // header + 7 days, zeros included
    expect(table).toHaveTextContent('₹1,550.00');

    const perMovie = screen.getByRole('figure', { name: 'Revenue per movie' });
    expect(perMovie).toHaveAccessibleDescription('2 movies earned revenue; Orbit Nine leads with ₹1,250.00.');
    await user.click(within(perMovie).getByText('Show data table'));
    expect(within(perMovie).getByRole('row', { name: /The Long Monsoon/ })).toHaveTextContent('₹300.00');
  });

  it('presets and a custom range drive the URL and the requests; a bad range is refused', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const requests = analyticsHandlers();
    const today = todayInCinema();
    const { user, router } = renderApp('/admin/analytics');
    await screen.findByRole('figure', { name: 'Revenue per day' });

    await user.click(screen.getByRole('button', { name: 'Last 30 days' }));
    await waitFor(() => expect(requests.daily!.at(-1)?.get('from')).toBe(addDays(today, -29)));
    expect(new URLSearchParams(router.state.location.search).get('from')).toBe(addDays(today, -29));
    expect(screen.getByRole('button', { name: 'Last 30 days' })).toHaveAttribute('aria-pressed', 'true');

    const from = screen.getByLabelText('From');
    await user.clear(from);
    await user.type(from, addDays(today, 1));
    await user.click(screen.getByRole('button', { name: 'Apply' }));
    expect(screen.getByRole('alert')).toHaveTextContent('“From” must not be after “To”.');

    await user.clear(from);
    await user.type(from, addDays(today, -2));
    await user.click(screen.getByRole('button', { name: 'Apply' }));
    await waitFor(() => expect(requests.occupancy!.at(-1)?.get('from')).toBe(addDays(today, -2)));
    expect(await screen.findByRole('heading', { name: /^Occupancy for / })).toBeInTheDocument();
  });

  it('empty states: no confirmed bookings, no shows with seat activity', async () => {
    withSessionCookie({ role: 'ADMIN' });
    analyticsHandlers({ revenueOn: {}, movies: [], occupancy: [] });

    renderApp('/admin/analytics');

    expect(
      await screen.findByRole('heading', { name: 'No confirmed bookings in this range' }),
    ).toBeInTheDocument();
    expect(
      screen.getByRole('heading', { name: 'No shows with seat activity in this range' }),
    ).toBeInTheDocument();
    expect(screen.queryByRole('figure')).not.toBeInTheDocument();
  });

  it('occupancy per show, with titles from the catalog when booking has none, or "Deleted show"', async () => {
    withSessionCookie({ role: 'ADMIN' });
    analyticsHandlers({
      occupancy: [
        {
          showId: SHOW_A,
          movieTitle: 'Orbit Nine',
          showStartTime: '2026-12-05T13:30:00Z',
          totalSeats: 59,
          bookedSeats: 6,
          heldSeats: 2,
          occupancyPercent: 10.2,
        },
        {
          showId: SHOW_B,
          movieTitle: null,
          showStartTime: null,
          totalSeats: 10,
          bookedSeats: 0,
          heldSeats: 0,
          occupancyPercent: 0,
        },
        {
          showId: SHOW_GONE,
          movieTitle: null,
          showStartTime: null,
          totalSeats: 10,
          bookedSeats: 0,
          heldSeats: 1,
          occupancyPercent: 0,
        },
      ],
    });
    const details = showDetails({
      id: SHOW_B,
      startTime: '2026-12-06T14:00:00Z',
      movie: movieSummary({ title: 'Kitchen Kings' }),
    });
    server.use(
      http.get(`/api/v1/shows/${SHOW_B}`, () => HttpResponse.json(details)),
      http.get(`/api/v1/shows/${SHOW_GONE}`, () => problem(404, 'not-found', 'Show not found')),
    );

    renderApp('/admin/analytics');

    const table = await screen.findByRole('table', { name: /^Occupancy for / });
    const first = within(table).getByRole('row', { name: /Orbit Nine/ });
    expect(first).toHaveTextContent('6 / 59');
    expect(first).toHaveTextContent('10.2 %');
    expect(within(first).getByRole('link', { name: 'Orbit Nine' })).toHaveAttribute(
      'href',
      `/admin/shows/${SHOW_A}`,
    );
    expect(await within(table).findByRole('link', { name: 'Kitchen Kings' })).toHaveAttribute(
      'href',
      `/admin/shows/${SHOW_B}`,
    );
    expect(await within(table).findByText('Deleted show')).toBeInTheDocument();
  });

  it('a failed request shows its error with a retry, per section', async () => {
    withSessionCookie({ role: 'ADMIN' });
    analyticsHandlers();
    server.use(
      http.get('/api/v1/analytics/occupancy', () =>
        HttpResponse.json({ title: 'Forbidden', detail: 'Admins only.' }, { status: 403 }),
      ),
    );

    renderApp('/admin/analytics');

    expect(await screen.findByText('Admins only.', { selector: 'section p' })).toBeInTheDocument();
    expect(screen.getByRole('figure', { name: 'Revenue per day' })).toBeInTheDocument();
  });
});
