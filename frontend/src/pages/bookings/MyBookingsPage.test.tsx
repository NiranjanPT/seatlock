import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { Booking } from '../../api/bookingApi';
import { formatShowDateTime } from '../../lib/format';
import { booking, problem } from '../../test/booking';
import { page } from '../../test/catalog';
import { renderApp, withSessionCookie } from '../../test/render';
import { server } from '../../test/server';

const inDays = (days: number) => new Date(Date.now() + days * 86_400_000).toISOString();

const upcoming = booking({
  bookingId: '0193cccc-0000-7000-8000-00000000000a',
  movieTitle: 'Orbit Nine',
  showStartTime: inDays(2),
});
const failed = booking({
  bookingId: '0193cccc-0000-7000-8000-00000000000b',
  movieTitle: 'The Long Monsoon',
  status: 'FAILED',
  failureReason: 'PAYMENT_DECLINED',
  ticketCode: null,
  showStartTime: inDays(2),
});
const past = booking({
  bookingId: '0193cccc-0000-7000-8000-00000000000c',
  movieTitle: 'Kitchen Kings',
  showStartTime: inDays(-1),
});

function serveBookings(pages: Booking[][], totalPages = pages.length) {
  const requested: string[] = [];
  server.use(
    http.get('/api/v1/bookings/me', ({ request }) => {
      const url = new URL(request.url);
      requested.push(url.search);
      const n = Number(url.searchParams.get('page'));
      const content = pages[n] ?? [];
      return HttpResponse.json({ ...page(content, { page: n, size: 10 }), totalPages, totalElements: 99 });
    }),
  );
  return requested;
}

const card = (title: string) => screen.getByRole('article', { name: title });

describe('my bookings', () => {
  it('an empty history points to the movies', async () => {
    withSessionCookie();
    serveBookings([[]]);
    renderApp('/bookings');
    expect(await screen.findByRole('heading', { name: 'No bookings yet' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Find a movie' })).toHaveAttribute('href', '/');
  });

  it('lists bookings with status badges, a past marker and links; cancel only for upcoming confirmed ones', async () => {
    withSessionCookie();
    serveBookings([[upcoming, failed, past]]);
    renderApp('/bookings');

    await screen.findByRole('list', { name: 'Bookings' });
    expect(within(card('Orbit Nine')).getByText('Confirmed')).toBeInTheDocument();
    expect(
      within(card('Orbit Nine')).getByRole('link', { name: /^View ticket: Orbit Nine, / }),
    ).toHaveAttribute('href', `/bookings/${upcoming.bookingId}`);
    expect(within(card('Orbit Nine')).getByText(/Seats A1, A2 · ₹300.00/)).toBeInTheDocument();
    expect(within(card('The Long Monsoon')).getByText('Failed')).toBeInTheDocument();
    expect(within(card('The Long Monsoon')).getByRole('link', { name: /View details/ })).toBeInTheDocument();
    expect(within(card('Kitchen Kings')).getByText('Past')).toBeInTheDocument();
    expect(
      screen.getAllByRole('button', { name: /^Cancel booking/ }).map((b) => b.getAttribute('aria-label')),
    ).toEqual([`Cancel booking: Orbit Nine, ${formatShowDateTime(upcoming.showStartTime)}`]);
  });

  it('pages through with the page in the URL', async () => {
    withSessionCookie();
    const requested = serveBookings([[upcoming], [past]], 2);
    const { user, router } = renderApp('/bookings');
    await screen.findByText('Page 1 of 2');
    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(await screen.findByRole('article', { name: 'Kitchen Kings' })).toBeInTheDocument();
    expect(router.state.location.search).toBe('?page=2');
    expect(requested).toEqual(['?page=0&size=10', '?page=1&size=10']);
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
  });

  it('cancel asks first; Escape keeps the booking and returns focus; confirming cancels it', async () => {
    withSessionCookie();
    let cancelled = false;
    serveBookings([[upcoming]]);
    server.use(
      http.post(`/api/v1/bookings/${upcoming.bookingId}/cancel`, () => {
        cancelled = true;
        return HttpResponse.json({ ...upcoming, status: 'CANCELLED', refundStatus: 'REFUNDED' });
      }),
    );
    const { user } = renderApp('/bookings');
    const cancelButton = await screen.findByRole('button', { name: /^Cancel booking: Orbit Nine, / });

    await user.click(cancelButton);
    const dialog = screen.getByRole('dialog', { name: 'Cancel this booking?' });
    expect(dialog).toHaveTextContent('seats A1, A2');
    expect(within(dialog).getByRole('button', { name: 'Keep it' })).toHaveFocus();
    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(cancelButton).toHaveFocus();
    expect(cancelled).toBe(false);

    await user.click(cancelButton);
    serveBookings([[{ ...upcoming, status: 'CANCELLED' }]]);
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel booking' }));
    expect(await screen.findByText('Booking cancelled')).toBeInTheDocument();
    expect(cancelled).toBe(true);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    await waitFor(() => expect(within(card('Orbit Nine')).getByText('Cancelled')).toBeInTheDocument());
  });

  it('409 cancellation-closed shows the cut-off rule; booking-not-cancellable its reason', async () => {
    withSessionCookie();
    serveBookings([[upcoming]]);
    server.use(
      http.post(`/api/v1/bookings/${upcoming.bookingId}/cancel`, () =>
        problem(
          409,
          'cancellation-closed',
          `Booking ${upcoming.bookingId} can no longer be cancelled: cancellation closes 120 minutes before the show starts`,
        ),
      ),
    );
    const { user } = renderApp('/bookings');
    await user.click(await screen.findByRole('button', { name: /^Cancel booking: Orbit Nine, / }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel booking' }));
    const dialog = screen.getByRole('dialog');
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'cancellation closes 120 minutes before the show starts',
    );
    await user.click(within(dialog).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

    server.use(
      http.post(`/api/v1/bookings/${upcoming.bookingId}/cancel`, () =>
        problem(409, 'booking-not-cancellable', 'Only a confirmed booking can be cancelled'),
      ),
    );
    await user.click(screen.getByRole('button', { name: /^Cancel booking: Orbit Nine, / }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel booking' }));
    expect(await within(screen.getByRole('dialog')).findByRole('alert')).toHaveTextContent(
      'Only a confirmed booking can be cancelled',
    );
  });
});
