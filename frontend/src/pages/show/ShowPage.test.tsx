import { act, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Hold } from '../../api/bookingApi';
import { resetServerClock } from '../../lib/serverClock';
import {
  MY_HOLD_ID,
  SHOW_ID,
  hold,
  problem,
  seatMap,
  seatPageHandlers,
  seatUpdate,
} from '../../test/booking';
import { renderApp, withSessionCookie, withoutSessionCookie } from '../../test/render';
import { server } from '../../test/server';

const PATH = `/shows/${SHOW_ID}`;

afterEach(() => {
  vi.useRealTimers();
  resetServerClock();
});

const seat = (name: string | RegExp) => screen.getByRole('button', { name });
/** The seat's accessible name, e.g. "Row A, seat 1, Silver, ₹150.00, available" */
const label = (seatId: string) =>
  screen
    .getAllByRole('button')
    .find((b) => b.dataset.seatId === seatId)!
    .getAttribute('aria-label');

/** Signed in, page open, connection live, snapshot drawn. */
async function openSeatPage(options: Parameters<typeof seatPageHandlers>[0] = {}) {
  withSessionCookie();
  const page = seatPageHandlers(options);
  server.use(...page.handlers);
  const app = renderApp(PATH);
  await waitFor(() => expect(app.live.isConnected()).toBe(true));
  app.live.goLive();
  await screen.findByRole('grid', { name: 'Seat map' });
  return { ...app, ...page };
}

describe('anonymous visitors', () => {
  it('see the show and a login link, but no seat map and no connection', async () => {
    withoutSessionCookie();
    const page = seatPageHandlers();
    server.use(...page.handlers);
    const { live } = renderApp(PATH);

    expect(await screen.findByRole('heading', { name: 'Orbit Nine' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Log in to choose your seats' })).toHaveAttribute(
      'href',
      `/login?next=${encodeURIComponent(PATH)}`,
    );
    expect(screen.queryByRole('grid')).not.toBeInTheDocument();
    expect(live.isConnected()).toBe(false);
    expect(page.seatRequests()).toBe(0);
  });
});

describe('seat map', () => {
  it('subscribes first, then loads the snapshot; seats are labelled for screen readers', async () => {
    withSessionCookie();
    const page = seatPageHandlers({ seats: () => seatMap({ B2: 'BOOKED', B3: 'HELD' }) });
    server.use(...page.handlers);
    const { live } = renderApp(PATH);
    await waitFor(() => expect(live.isConnected()).toBe(true));
    expect(page.seatRequests()).toBe(0); // not before the subscription is live
    live.goLive();
    await screen.findByRole('grid', { name: 'Seat map' });
    expect(page.seatRequests()).toBe(1);

    expect(seat('Row A, seat 1, Silver, ₹150.00, available')).toHaveAttribute('aria-pressed', 'false');
    expect(seat('Row B, seat 2, Gold, ₹250.00, booked')).toHaveAttribute('aria-disabled', 'true');
    expect(seat('Row B, seat 3, Gold, ₹250.00, held by someone else')).toHaveAttribute(
      'aria-disabled',
      'true',
    );
    expect(seat('Row C, seat 2, Recliner, ₹500.00, available')).toBeInTheDocument();
    expect(screen.getAllByRole('rowheader').map((h) => h.textContent)).toEqual(['A', 'B', 'C']);
    const legend = screen.getByRole('list', { name: 'Seat status legend' });
    expect(
      within(legend)
        .getAllByRole('listitem')
        .map((li) => li.textContent),
    ).toEqual(['Available', '✓Selected', '★Your hold', 'Held by others', '✕Booked']);
    expect(screen.getByRole('list', { name: 'Seat categories' })).toHaveTextContent(
      'Silver ₹150.00Gold ₹250.00Recliner ₹500.00',
    );
    expect(screen.getByRole('status', { name: 'Seat updates: Live' })).toBeInTheDocument();
  });

  it('arrow keys move between seats with one tab stop, skipping aisles and empty rows', async () => {
    const { user } = await openSeatPage();
    const focusable = () => screen.getAllByRole('button').filter((b) => b.dataset.seatId && b.tabIndex === 0);
    expect(focusable().map((b) => b.dataset.seatId)).toEqual(['A1']);

    seat(/Row A, seat 1,/).focus();
    await user.keyboard('{ArrowRight}{ArrowRight}{ArrowRight}');
    expect(document.activeElement).toBe(seat(/Row A, seat 4,/)); // across the aisle
    await user.keyboard('{End}{ArrowDown}{ArrowDown}');
    expect(document.activeElement).toBe(seat(/Row C, seat 2,/)); // past the empty row
    await user.keyboard('{Home}{ArrowUp}');
    expect(document.activeElement).toBe(seat(/Row B, seat 2,/));
    expect(focusable().map((b) => b.dataset.seatId)).toEqual(['B2']);

    await user.keyboard('{Enter}');
    expect(seat(/Row B, seat 2,/)).toHaveAttribute('aria-pressed', 'true');
    await user.keyboard(' ');
    expect(seat(/Row B, seat 2,/)).toHaveAttribute('aria-pressed', 'false');
  });

  it('adds up the selection and stops at the server’s limit', async () => {
    const { user } = await openSeatPage({ seats: () => seatMap({}, 2) });
    expect(screen.getByText(/Pick seats on the map \(up to 2\)/)).toBeInTheDocument();

    await user.click(seat(/Row A, seat 1,/));
    await user.click(seat(/Row C, seat 1,/));
    expect(seat('Row A, seat 1, Silver, ₹150.00, selected')).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByTestId('selection-total')).toHaveTextContent('₹650.00');
    expect(screen.getByRole('button', { name: 'Hold 2 seats' })).toBeEnabled();

    await user.click(seat(/Row B, seat 1,/));
    expect(screen.getByText('You can hold up to 2 seats at a time.')).toBeInTheDocument();
    expect(seat(/Row B, seat 1,/)).toHaveAttribute('aria-pressed', 'false');

    await user.click(seat(/Row A, seat 1,/));
    expect(screen.getByTestId('selection-total')).toHaveTextContent('₹500.00');
  });
});

describe('live updates', () => {
  it('applies held, booked and released updates as they arrive', async () => {
    const { live } = await openSeatPage();
    live.emit(seatUpdate({ status: 'HELD', seatIds: ['A2', 'A3'] }));
    expect(label('A2')).toMatch(/held by someone else$/);
    live.emit(seatUpdate({ status: 'BOOKED', seatIds: ['A2'] }));
    live.emit(seatUpdate({ status: 'RELEASED', seatIds: ['A3'] }));
    expect(label('A2')).toMatch(/booked$/);
    expect(label('A3')).toMatch(/available$/);
  });

  it('a seat you selected that someone else takes is deselected, with a notice', async () => {
    const { user, live } = await openSeatPage();
    await user.click(seat(/Row A, seat 1,/));
    await user.click(seat(/Row A, seat 2,/));

    live.emit(seatUpdate({ status: 'HELD', seatIds: ['A1'] }));

    expect(label('A1')).toMatch(/held by someone else$/);
    expect(label('A2')).toMatch(/selected$/);
    expect(
      screen.getByText('A1 was just taken by someone else and removed from your selection.'),
    ).toBeInTheDocument();
    expect(screen.getByTestId('selection-total')).toHaveTextContent('₹150.00');
  });

  it('updates that arrive while the snapshot loads are applied on top of it', async () => {
    withSessionCookie();
    let respond: () => void = () => {};
    const page = seatPageHandlers({
      seats: () => new Promise((resolve) => (respond = () => resolve(seatMap()))),
    });
    server.use(...page.handlers);
    const { live } = renderApp(PATH);
    await waitFor(() => expect(live.isConnected()).toBe(true));
    live.goLive();
    await waitFor(() => expect(page.seatRequests()).toBe(1));

    // The snapshot was read before this hold: it says A1 is free
    live.emit(seatUpdate({ status: 'HELD', seatIds: ['A1'] }));
    act(() => respond());

    await screen.findByRole('grid');
    expect(label('A1')).toMatch(/held by someone else$/);
  });

  it('a reconnect fetches a fresh snapshot, and the badge says so meanwhile', async () => {
    let snapshot = seatMap();
    const { live, seatRequests } = await openSeatPage({ seats: () => snapshot });

    live.drop();
    expect(screen.getByRole('status', { name: 'Seat updates: Reconnecting…' })).toHaveTextContent(
      'seats may be out of date',
    );

    snapshot = seatMap({ A3: 'BOOKED' }); // booked while we were away: that update never reached us
    live.goLive();
    await waitFor(() => expect(label('A3')).toMatch(/booked$/));
    expect(seatRequests()).toBe(2);
    expect(screen.getByRole('status', { name: 'Seat updates: Live' })).toBeInTheDocument();
  });
});

describe('holding seats', () => {
  it('holds the selection; our own HELD update arriving first is not mistaken for someone else', async () => {
    let respond: (hold: Hold) => void = () => {};
    const { user, live } = await openSeatPage();
    server.use(
      http.post(`/api/v1/shows/${SHOW_ID}/holds`, async ({ request }) => {
        expect(await request.json()).toEqual({ seatIds: ['A1', 'A2'] }); // layout order
        const created = await new Promise<Hold>((resolve) => (respond = resolve));
        return HttpResponse.json(created, { status: 201 });
      }),
    );
    await user.click(seat(/Row A, seat 2,/));
    await user.click(seat(/Row A, seat 1,/));
    await user.click(screen.getByRole('button', { name: 'Hold 2 seats' }));

    // The broker is faster than the HTTP response
    live.emit(seatUpdate({ status: 'HELD', seatIds: ['A1', 'A2'], holdId: MY_HOLD_ID }));
    expect(screen.queryByText(/just taken/)).not.toBeInTheDocument();
    act(() => respond(hold()));

    expect(await screen.findByRole('heading', { name: 'Your hold' })).toBeInTheDocument();
    expect(label('A1')).toMatch(/held by you$/);
    expect(label('A2')).toMatch(/held by you$/);
    expect(screen.queryByText(/just taken/)).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Continue to checkout' })).toHaveAttribute(
      'href',
      `/shows/${SHOW_ID}/checkout`,
    );
  });

  it('restores a running hold after a reload and locks the selection', async () => {
    const { user } = await openSeatPage({
      seats: () => seatMap({ A1: 'HELD', A2: 'HELD' }),
      myHold: hold(),
    });
    expect(await screen.findByRole('heading', { name: 'Your hold' })).toBeInTheDocument();
    expect(label('A1')).toMatch(/held by you$/); // the snapshot has no holdId: the hold's seat list decides
    expect(screen.getByText('₹300.00')).toBeInTheDocument();

    await user.click(seat(/Row A, seat 3,/));
    expect(screen.getByText(/Release them to choose different seats/)).toBeInTheDocument();
    expect(seat(/Row A, seat 3,/)).toHaveAttribute('aria-pressed', 'false');
  });

  it('409 seats-unavailable: marks the taken seats, keeps the rest and refreshes the map', async () => {
    const { user, seatRequests } = await openSeatPage();
    server.use(
      http.post(`/api/v1/shows/${SHOW_ID}/holds`, () =>
        problem(409, 'seats-unavailable', 'Seats are no longer available: A2', { seatIds: ['A2'] }),
      ),
    );
    await user.click(seat(/Row A, seat 1,/));
    await user.click(seat(/Row A, seat 2,/));
    await user.click(screen.getByRole('button', { name: 'Hold 2 seats' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Sorry, A2 was just taken. Please pick other seats.',
    );
    expect(label('A2')).toMatch(/just taken$/);
    expect(label('A1')).toMatch(/selected$/);
    await waitFor(() => expect(seatRequests()).toBe(2));
  });

  it('429 says when to try again; 400 shows the server’s reason', async () => {
    const { user } = await openSeatPage();
    server.use(
      http.post(`/api/v1/shows/${SHOW_ID}/holds`, () =>
        HttpResponse.json(
          { status: 429, title: 'Too Many Requests' },
          { status: 429, headers: { 'Retry-After': '7' } },
        ),
      ),
    );
    await user.click(seat(/Row A, seat 1,/));
    await user.click(screen.getByRole('button', { name: 'Hold 1 seat' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Too many attempts. Please try again in 7 seconds.',
    );

    server.use(
      http.post(`/api/v1/shows/${SHOW_ID}/holds`, () =>
        problem(400, 'validation-failed', 'One or more fields are invalid.', {
          errors: { seatIds: 'At most 4 seats can be held at once' },
        }),
      ),
    );
    await user.click(screen.getByRole('button', { name: 'Hold 1 seat' }));
    await waitFor(() =>
      expect(screen.getByRole('alert')).toHaveTextContent('At most 4 seats can be held at once'),
    );
  });

  it('release frees the seats and unlocks the selection', async () => {
    let released = false;
    const { user } = await openSeatPage({ myHold: hold() });
    server.use(
      http.delete(`/api/v1/shows/${SHOW_ID}/holds/${MY_HOLD_ID}`, () => {
        released = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await user.click(await screen.findByRole('button', { name: 'Release seats' }));
    expect(await screen.findByText('Your seats were released.')).toBeInTheDocument();
    expect(released).toBe(true);
    expect(screen.queryByRole('heading', { name: 'Your hold' })).not.toBeInTheDocument();
  });
});

describe('countdown', () => {
  it('runs on the server’s clock, not the browser’s, and expires at 0', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true, now: Date.parse('2026-12-05T10:00:00Z') });
    // This browser's clock is 3 minutes behind the server
    const serverTime = Date.now() + 180_000;
    let snapshot = seatMap({ A1: 'HELD', A2: 'HELD' });
    const { seatRequests } = await openSeatPage({
      seats: () => snapshot,
      myHold: hold({ expiresAt: new Date(serverTime + 300_000).toISOString() }),
      myHoldHeaders: { Date: new Date(serverTime).toUTCString() },
    });
    const timer = await screen.findByRole('timer');
    // Without the skew correction this would read 8:00
    await waitFor(() => expect(timer).toHaveTextContent(/^(5:00|4:59)$/));
    expect(screen.getByText('5 minutes left on your hold.')).toBeInTheDocument();

    act(() => {
      vi.advanceTimersByTime(250_000);
    });
    expect(screen.getByRole('timer')).toHaveTextContent(/^0:(49|50)$/);
    expect(screen.getByText('1 minute left on your hold.')).toBeInTheDocument();

    snapshot = seatMap(); // the server released them
    act(() => {
      vi.advanceTimersByTime(51_000);
    });
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Your hold expired and the seats were released.',
    );
    expect(screen.queryByRole('timer')).not.toBeInTheDocument();
    await waitFor(() => expect(seatRequests()).toBe(2));
    await waitFor(() => expect(label('A1')).toMatch(/available$/));
  });
});

describe('expired but not yet swept', () => {
  it('the holder’s seats are offered again within a second of expiry, before the sweeper runs', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true, now: Date.parse('2026-12-05T10:00:00Z') });
    // 32 s: between two ticks of a 5 s re-check, so only a 1 s re-check passes
    const expiresAt = new Date(Date.now() + 32_000).toISOString();
    // The sweeper runs every 10 s: right after expiry the server still reports the seats HELD until expiresAt
    await openSeatPage({
      seats: () => seatMap({ A1: { status: 'HELD', heldUntil: expiresAt } }),
      myHold: hold({ seatIds: ['A1'], amount: 150, expiresAt }),
    });
    expect(label('A1')).toMatch(/held by you$/);

    act(() => {
      vi.advanceTimersByTime(32_000);
    });
    expect(await screen.findByRole('alert')).toHaveTextContent('Your hold expired');
    await act(() => vi.advanceTimersByTimeAsync(1_100));
    expect(label('A1')).toMatch(/available$/);
  });
});

describe('when things fail', () => {
  it('a snapshot that keeps failing shows an error with a retry (after 3 attempts)', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let failures = 3;
    withSessionCookie();
    const page = seatPageHandlers();
    server.use(
      // First match wins: fail three times, then fall through to the normal snapshot
      http.get(`/api/v1/shows/${SHOW_ID}/seats`, () =>
        failures-- > 0 ? problem(503, 'catalog-unavailable', 'Catalog is not responding') : undefined,
      ),
      ...page.handlers,
    );
    const { live, user } = renderApp(PATH, { advanceTimers: vi.advanceTimersByTime });
    await waitFor(() => expect(live.isConnected()).toBe(true));
    live.goLive();
    // Retries after 1 s and 2 s, each scheduled once the previous failure has arrived. (Not waitFor: its own
    // timeout is a fake timer too.)
    for (let i = 0; i < 40 && !screen.queryByRole('alert'); i++) {
      await act(() => vi.advanceTimersByTimeAsync(250));
    }
    expect(failures).toBe(0);
    const error = screen.getByRole('alert');
    expect(error).toHaveTextContent('Catalog is not responding');
    await user.click(within(error).getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('grid', { name: 'Seat map' })).toBeInTheDocument();
  });

  it('if the live connection never comes up, the seats still appear, marked as not live', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    withSessionCookie();
    const page = seatPageHandlers();
    server.use(...page.handlers);
    renderApp(PATH);
    await screen.findByRole('heading', { name: 'Orbit Nine' });
    expect(page.seatRequests()).toBe(0);

    await act(() => vi.advanceTimersByTimeAsync(4_100));
    expect(await screen.findByRole('grid', { name: 'Seat map' })).toBeInTheDocument();
    expect(screen.getByRole('status', { name: 'Seat updates: Connecting…' })).toHaveTextContent(
      'seats may be out of date',
    );
  });
});
