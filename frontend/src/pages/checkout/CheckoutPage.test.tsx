import { act, cleanup, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import {
  BOOKING_ID,
  MY_HOLD_ID,
  SHOW_ID,
  booking,
  hold,
  problem,
  seatPageHandlers,
} from '../../test/booking';
import { renderApp, withSessionCookie } from '../../test/render';
import { server } from '../../test/server';

const PATH = `/shows/${SHOW_ID}/checkout`;

interface Attempt {
  key: string | null;
  body: unknown;
}

/** Signed in with a running hold on A1 + B1; `respond` decides each checkout answer. */
async function openCheckout(respond: (attempt: Attempt, n: number) => Response | Promise<Response>) {
  withSessionCookie();
  server.use(...seatPageHandlers({ myHold: hold({ seatIds: ['A1', 'B1'], amount: 400 }) }).handlers);
  const attempts: Attempt[] = [];
  server.use(
    http.post('/api/v1/bookings', async ({ request }) => {
      const attempt = { key: request.headers.get('Idempotency-Key'), body: await request.json() };
      attempts.push(attempt);
      return respond(attempt, attempts.length);
    }),
  );
  const app = renderApp(PATH);
  await screen.findByRole('heading', { name: 'Checkout' });
  return { ...app, attempts };
}

const confirmed = (replayed = false) =>
  HttpResponse.json(booking(), {
    status: 201,
    headers: { 'Idempotent-Replayed': String(replayed), Location: `/api/v1/bookings/${BOOKING_ID}` },
  });

const payButton = () => screen.getByRole('button', { name: /simulate success/ });
const declineButton = () => screen.getByRole('button', { name: 'Decline (simulate failure)' });
const toasts = () => screen.queryAllByRole('alert').concat(screen.queryAllByRole('status'));

describe('checkout', () => {
  it('summarises the hold: show, IST time, seats with categories and prices, total and countdown', async () => {
    await openCheckout(() => confirmed());
    const summary = screen.getByRole('region', { name: 'Orbit Nine' });
    expect(summary).toHaveTextContent('Sun, 6 Dec, 7:30 pm');
    expect(summary).toHaveTextContent('Riverside Cinemas, Pune · Audi 1');
    expect(
      within(summary)
        .getAllByRole('listitem')
        .map((li) => li.textContent),
    ).toEqual(['A1 · Silver₹150.00', 'B1 · Gold₹250.00']);
    expect(summary).toHaveTextContent('Total₹400.00');
    expect(screen.getByRole('timer')).toHaveTextContent(/^(5:00|4:59)$/);
    expect(screen.getByRole('region', { name: 'Demo payment' })).toHaveTextContent('No real money moves');
    expect(payButton()).toHaveAccessibleName('Pay ₹400.00 (simulate success)');
  });

  it('201: books with one Idempotency-Key and opens the ticket', async () => {
    const { user, router, attempts } = await openCheckout(() => confirmed());
    await user.click(payButton());

    await waitFor(() => expect(router.state.location.pathname).toBe(`/bookings/${BOOKING_ID}`));
    expect(attempts).toHaveLength(1);
    expect(attempts[0]!.body).toEqual({ holdId: MY_HOLD_ID, simulate: 'SUCCESS' });
    expect(attempts[0]!.key).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('a replayed answer says it was already paid, and still opens the ticket', async () => {
    const { user, router } = await openCheckout(() => confirmed(true));
    await user.click(payButton());
    await waitFor(() => expect(router.state.location.pathname).toBe(`/bookings/${BOOKING_ID}`));
    expect(screen.getByText('Already paid')).toBeInTheDocument();
  });

  it('a double click sends one request; both buttons are disabled while paying', async () => {
    let finish: () => void = () => {};
    const { attempts } = await openCheckout(
      () => new Promise<Response>((resolve) => (finish = () => resolve(confirmed()))),
    );
    // Two clicks in the same tick, before React re-renders and disables the button: only the ref guard stops this
    act(() => {
      payButton().click();
      payButton().click();
    });
    await waitFor(() => expect(attempts).toHaveLength(1));
    expect(payButton()).toBeDisabled();
    expect(declineButton()).toBeDisabled();
    expect(screen.getByRole('region', { name: 'Demo payment' })).toHaveAttribute('aria-busy', 'true');
    act(() => finish());
    await waitFor(() => expect(attempts).toHaveLength(1));
  });

  it('402 declined: the seats were released, back to the seat map', async () => {
    const { user, router } = await openCheckout(() =>
      problem(402, 'payment-declined', 'The payment was declined', { bookingId: BOOKING_ID }),
    );
    await user.click(declineButton());
    await waitFor(() => expect(router.state.location.pathname).toBe(`/shows/${SHOW_ID}`));
    expect(screen.getByText('Payment declined')).toBeInTheDocument();
    expect(screen.getByText(/Your seats were released/)).toBeInTheDocument();
  });

  it('409 hold-lost and 502 payment-error also go back to the seat map', async () => {
    const { user, router } = await openCheckout(() => problem(409, 'hold-lost', 'The hold ended'));
    await user.click(payButton());
    await waitFor(() => expect(router.state.location.pathname).toBe(`/shows/${SHOW_ID}`));
    expect(screen.getByText('Your hold ended')).toBeInTheDocument();
    cleanup();

    const second = await openCheckout(() => problem(502, 'payment-error', 'The provider did not answer'));
    await second.user.click(payButton());
    await waitFor(() => expect(second.router.state.location.pathname).toBe(`/shows/${SHOW_ID}`));
    expect(screen.getByText('Payment provider error')).toBeInTheDocument();
  });

  it('429: says when to retry; the retry sends the same key', async () => {
    const { user, router, attempts } = await openCheckout((_, n) =>
      n === 1
        ? HttpResponse.json(
            { status: 429, title: 'Too Many Requests' },
            { status: 429, headers: { 'Retry-After': '3' } },
          )
        : confirmed(),
    );
    await user.click(payButton());
    expect(
      await screen.findByText(/Please try again in 3 seconds; you will not be charged twice/),
    ).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(PATH);

    await user.click(payButton());
    await waitFor(() => expect(router.state.location.pathname).toBe(`/bookings/${BOOKING_ID}`));
    expect(attempts.map((a) => a.key)).toEqual([attempts[0]!.key, attempts[0]!.key]);
  });

  it('after a lost response and a reload, paying again replays with the same key', async () => {
    const first = await openCheckout(() => HttpResponse.error());
    await first.user.click(payButton());
    expect(await screen.findByText(/The connection was lost/)).toBeInTheDocument();
    const lostKey = first.attempts[0]!.key;
    cleanup(); // the user reloads the tab: memory is gone, sessionStorage is not

    const second = await openCheckout(() => confirmed(true));
    await second.user.click(payButton());
    await waitFor(() => expect(second.router.state.location.pathname).toBe(`/bookings/${BOOKING_ID}`));
    expect(second.attempts[0]!.key).toBe(lostKey);
  });

  it('choosing the other outcome is a new attempt with a new key', async () => {
    const { user, attempts } = await openCheckout(() =>
      problem(409, 'checkout-in-progress', 'A checkout for this hold is in progress'),
    );
    await user.click(payButton());
    expect(await screen.findByText(/still being processed/)).toBeInTheDocument();
    await user.click(payButton());
    await user.click(declineButton());
    await waitFor(() => expect(attempts).toHaveLength(3));
    expect(attempts[1]!.key).toBe(attempts[0]!.key);
    expect(attempts[2]!.key).not.toBe(attempts[0]!.key);
  });

  it('without a running hold there is nothing to pay', async () => {
    withSessionCookie();
    server.use(...seatPageHandlers({ myHold: null }).handlers);
    renderApp(PATH);
    expect(await screen.findByRole('heading', { name: 'No seats on hold' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Choose seats' })).toHaveAttribute('href', `/shows/${SHOW_ID}`);
    expect(toasts()).toHaveLength(0);
  });
});
