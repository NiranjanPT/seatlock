import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { LayoutSeat } from '../../../api/catalogApi';
import { formatDayLabel } from '../../../lib/format';
import { todayInCinema } from '../../../lib/cinemaTime';
import { addDays } from '../../../lib/zonedTime';
import { ADMIN_MOVIE_ID, SCREEN_ID, THEATRE_ID, adminShow, adminShowsHandler } from '../../../test/admin';
import { SHOW_ID, problem, showDetails } from '../../../test/booking';
import { movieSummary, page } from '../../../test/catalog';
import { renderApp, withSessionCookie } from '../../../test/render';
import { server } from '../../../test/server';

const SCREEN_2 = '0193dddd-0000-7000-8000-0000000000a2';
const today = () => todayInCinema();
const inDays = (n: number) => addDays(today(), n);

/** Audi 1: Silver and Recliner rows only (no Gold), so the form must ask for exactly those two prices. */
const audi1Seats: LayoutSeat[] = [
  { seatId: 'A1', rowLabel: 'A', number: 1, gridRow: 1, gridCol: 1, category: 'SILVER' },
  { seatId: 'B1', rowLabel: 'B', number: 1, gridRow: 2, gridCol: 1, category: 'RECLINER' },
];

function createHandlers() {
  server.use(
    http.get('/api/v1/movies', () =>
      HttpResponse.json(
        page([movieSummary({ id: ADMIN_MOVIE_ID, title: 'Orbit Nine', durationMinutes: 130 })]),
      ),
    ),
    http.get('/api/v1/theatres', () =>
      HttpResponse.json([{ id: THEATRE_ID, name: 'Riverside Cinemas', city: 'Pune', address: '1 River Rd' }]),
    ),
    http.get(`/api/v1/theatres/${THEATRE_ID}`, () =>
      HttpResponse.json({
        id: THEATRE_ID,
        name: 'Riverside Cinemas',
        city: 'Pune',
        address: '1 River Rd',
        screens: [
          { id: SCREEN_ID, name: 'Audi 1' },
          { id: SCREEN_2, name: 'Audi 2' },
        ],
      }),
    ),
    http.get(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`, () =>
      HttpResponse.json({ rows: 2, cols: 1, seatCount: 2, seats: audi1Seats }),
    ),
    http.get(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_2}/layout`, () =>
      problem(404, 'not-found', 'none'),
    ),
    adminShowsHandler([]),
  );
}

async function pickVenue(user: ReturnType<typeof renderApp>['user'], screenName = 'Audi 1') {
  const movie = await screen.findByRole('combobox', { name: 'Movie' });
  await within(movie).findByRole('option', { name: 'Orbit Nine (2h 10m)' });
  await user.selectOptions(movie, 'Orbit Nine (2h 10m)');
  const theatre = screen.getByRole('combobox', { name: 'Theatre' });
  await within(theatre).findByRole('option', { name: 'Riverside Cinemas (Pune)' });
  await user.selectOptions(theatre, 'Riverside Cinemas (Pune)');
  const screenSelect = screen.getByRole('combobox', { name: 'Screen' });
  await within(screenSelect).findByRole('option', { name: screenName });
  await user.selectOptions(screenSelect, screenName);
}

describe('scheduling a show', () => {
  it('asks for exactly the layout’s categories and sends the IST time as a UTC instant', async () => {
    withSessionCookie({ role: 'ADMIN' });
    createHandlers();
    let body: unknown;
    server.use(
      http.post('/api/v1/shows', async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(
          { id: SHOW_ID, movieId: ADMIN_MOVIE_ID, screenId: SCREEN_ID, startTime: `${inDays(9)}T19:00:00Z` },
          { status: 201 },
        );
      }),
    );
    const { user, router } = renderApp('/admin/shows/new');

    await pickVenue(user);
    expect(await screen.findByLabelText('Silver')).toBeInTheDocument();
    expect(screen.getByLabelText('Recliner')).toBeInTheDocument();
    expect(screen.queryByLabelText('Gold')).not.toBeInTheDocument();

    // 00:30 IST on day 10 is 19:00 UTC on day 9
    await user.type(screen.getByLabelText('Date'), inDays(10));
    await user.type(screen.getByLabelText('Start time'), '00:30');
    expect(screen.getByText(`${inDays(9)}T19:00:00Z`)).toBeInTheDocument();
    expect(screen.getByText(/Ends at 2:40 am \(IST\), 2h 10m/)).toBeInTheDocument();
    await user.type(screen.getByLabelText('Silver'), '150');
    await user.type(screen.getByLabelText('Recliner'), '499.5');
    await user.click(screen.getByRole('button', { name: 'Schedule show' }));

    await waitFor(() => expect(router.state.location.pathname).toBe('/admin/shows'));
    expect(body).toEqual({
      movieId: ADMIN_MOVIE_ID,
      screenId: SCREEN_ID,
      startTime: `${inDays(9)}T19:00:00Z`,
      prices: { SILVER: 150, RECLINER: 499.5 },
    });
    // The list opens on the show's own IST date
    expect(router.state.location.search).toBe(`?from=${inDays(10)}`);
  });

  it('a screen without a layout cannot get a show: it links to the builder instead', async () => {
    withSessionCookie({ role: 'ADMIN' });
    createHandlers();
    const { user } = renderApp('/admin/shows/new');

    await pickVenue(user, 'Audi 2');

    const note = await screen.findByText(/Audi 2 has no seat layout yet/);
    expect(within(note).getByRole('link', { name: 'Build its seat layout' })).toHaveAttribute(
      'href',
      `/admin/theatres/${THEATRE_ID}/screens/${SCREEN_2}/layout`,
    );
    expect(screen.getByRole('button', { name: 'Schedule show' })).toBeDisabled();
  });

  it('changing the theatre clears the screen', async () => {
    withSessionCookie({ role: 'ADMIN' });
    createHandlers();
    const { user } = renderApp('/admin/shows/new');
    await pickVenue(user);

    await user.selectOptions(screen.getByRole('combobox', { name: 'Theatre' }), 'Choose a theatre');

    expect(screen.getByRole('combobox', { name: 'Screen' })).toHaveValue('');
    expect(screen.getByRole('combobox', { name: 'Screen' })).toBeDisabled();
  });

  it('validates like the server: a future start, a price per category, two decimals', async () => {
    withSessionCookie({ role: 'ADMIN' });
    createHandlers();
    let posts = 0;
    server.use(http.post('/api/v1/shows', () => (posts++, HttpResponse.json({}))));
    const { user } = renderApp('/admin/shows/new');
    await pickVenue(user);
    await screen.findByLabelText('Silver');

    await user.type(screen.getByLabelText('Date'), inDays(-1));
    await user.type(screen.getByLabelText('Start time'), '10:00');
    await user.type(screen.getByLabelText('Silver'), '12.345');
    await user.click(screen.getByRole('button', { name: 'Schedule show' }));

    expect(await screen.findByText('The show must start in the future.')).toBeInTheDocument();
    expect(screen.getByText('Use rupees with at most two decimals, e.g. 250 or 199.50.')).toBeInTheDocument();
    expect(screen.getByText('Enter a price.')).toBeInTheDocument(); // Recliner left empty
    expect(posts).toBe(0);
  });

  it('an overlap names the show in the way, in IST', async () => {
    withSessionCookie({ role: 'ADMIN' });
    createHandlers();
    const day = inDays(5);
    server.use(
      http.post('/api/v1/shows', () =>
        problem(409, 'show-overlap', 'Screen already has a show during that time.', {
          conflictingShow: {
            id: 's-9',
            movieTitle: 'The Long Monsoon',
            startTime: `${day}T08:30:00Z`,
            endTime: `${day}T10:40:00Z`,
          },
        }),
      ),
    );
    const { user } = renderApp('/admin/shows/new');
    await pickVenue(user);
    await user.type(await screen.findByLabelText('Silver'), '150');
    await user.type(screen.getByLabelText('Recliner'), '400');
    await user.type(screen.getByLabelText('Date'), day);
    await user.type(screen.getByLabelText('Start time'), '15:00');
    await user.click(screen.getByRole('button', { name: 'Schedule show' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      `Audi 1 already has The Long Monsoon on ${formatDayLabel(day)}, 2:00 pm – 4:10 pm (IST).`,
    );
  });
});

describe('editing a show', () => {
  /** Serves one show and returns it (fixture ids are generated per call, so tests compare against this one). */
  function detailsHandler(startTime: string) {
    const details = showDetails({
      startTime,
      endTime: startTime,
      prices: { SILVER: 150, GOLD: 250, RECLINER: 500 },
    });
    server.use(http.get(`/api/v1/shows/${SHOW_ID}`, () => HttpResponse.json(details)));
    return details;
  }

  it('only time and prices change; movie and screen are fixed and sent unchanged', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const details = detailsHandler(`${inDays(3)}T13:30:00Z`); // 7:00 pm IST
    let body: { startTime?: string; prices?: unknown; movieId?: string; screenId?: string } = {};
    server.use(
      http.put(`/api/v1/shows/${SHOW_ID}`, async ({ request }) => {
        body = (await request.json()) as typeof body;
        return HttpResponse.json({ id: SHOW_ID, ...body });
      }),
    );
    const { user } = renderApp(`/admin/shows/${SHOW_ID}`);

    const time = await screen.findByLabelText('Start time');
    expect(time).toHaveValue('19:00');
    expect(screen.getByLabelText('Date')).toHaveValue(inDays(3));
    expect(screen.getByLabelText('Gold')).toHaveValue('250.00');
    expect(screen.queryByRole('combobox', { name: 'Movie' })).not.toBeInTheDocument();
    expect(screen.getByText(/A show keeps its movie and screen/)).toBeInTheDocument();

    await user.clear(time);
    await user.type(time, '21:15');
    await user.clear(screen.getByLabelText('Gold'));
    await user.type(screen.getByLabelText('Gold'), '275');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    await screen.findByText('Show saved');
    expect(body).toEqual({
      movieId: details.movie.id,
      screenId: details.screen.id,
      startTime: `${inDays(3)}T15:45:00Z`,
      prices: { SILVER: 150, GOLD: 275, RECLINER: 500 },
    });
  });

  it('a started show is read-only and cannot be deleted', async () => {
    withSessionCookie({ role: 'ADMIN' });
    detailsHandler(new Date(Date.now() - 60_000).toISOString());
    renderApp(`/admin/shows/${SHOW_ID}`);

    expect(await screen.findByRole('note')).toHaveTextContent('This show has started');
    expect(screen.getByLabelText('Start time')).toBeDisabled();
    expect(screen.getByLabelText('Silver')).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete show' })).not.toBeInTheDocument();
  });

  it('deleting a show that started meanwhile is refused inside the dialog', async () => {
    withSessionCookie({ role: 'ADMIN' });
    detailsHandler(`${inDays(2)}T13:30:00Z`);
    server.use(
      http.delete(`/api/v1/shows/${SHOW_ID}`, () => problem(409, 'show-started', 'Show has started')),
    );
    const { user } = renderApp(`/admin/shows/${SHOW_ID}`);

    await user.click(await screen.findByRole('button', { name: 'Delete show' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete this show?' });
    await user.click(within(dialog).getByRole('button', { name: 'Delete show' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('This show has started');
  });

  it('deletes an upcoming show and returns to the list', async () => {
    withSessionCookie({ role: 'ADMIN' });
    detailsHandler(`${inDays(2)}T13:30:00Z`);
    server.use(
      http.delete(`/api/v1/shows/${SHOW_ID}`, () => new HttpResponse(null, { status: 204 })),
      adminShowsHandler([]),
      http.get('/api/v1/theatres', () => HttpResponse.json([])),
    );
    const { user, router } = renderApp(`/admin/shows/${SHOW_ID}`);

    await user.click(await screen.findByRole('button', { name: 'Delete show' }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete show' }));

    expect(await screen.findByRole('heading', { name: 'No shows match these filters' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/admin/shows');
  });
});

describe('show list', () => {
  it('starts at today (IST), marks started shows, and filters through the URL', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const requests: URLSearchParams[] = [];
    server.use(
      adminShowsHandler((params) => {
        requests.push(params);
        return [
          adminShow({
            id: 's-past',
            movieTitle: 'Old Film',
            startTime: new Date(Date.now() - 3_600_000).toISOString(),
          }),
          adminShow({ id: 's-next', movieTitle: 'Orbit Nine', startTime: `${inDays(1)}T13:30:00Z` }),
        ];
      }),
      http.get('/api/v1/theatres', () =>
        HttpResponse.json([{ id: THEATRE_ID, name: 'Riverside Cinemas', city: 'Pune', address: 'A' }]),
      ),
    );
    const { user, router } = renderApp('/admin/shows');

    const table = await screen.findByRole('table', { name: 'Shows' });
    expect(requests[0]?.get('from')).toBe(today());
    expect(within(table).getByRole('row', { name: /Old Film/ })).toHaveTextContent('Started');
    expect(within(table).getByRole('row', { name: /Orbit Nine/ })).toHaveTextContent('Upcoming');
    expect(within(table).getByRole('row', { name: /Orbit Nine/ })).toHaveTextContent('Silver ₹150.00');

    await user.clear(screen.getByLabelText('From')); // every date, past ones included
    await waitFor(() => expect(requests.at(-1)?.has('from')).toBe(false));
    expect(router.state.location.search).toBe('?from=');

    await user.selectOptions(screen.getByRole('combobox', { name: 'Theatre' }), 'Riverside Cinemas (Pune)');
    await waitFor(() => expect(requests.at(-1)?.get('theatreId')).toBe(THEATRE_ID));
  });
});
