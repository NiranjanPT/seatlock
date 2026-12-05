import { act, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Booking } from '../../api/bookingApi';
import { BOOKING_ID, booking, problem } from '../../test/booking';
import { renderApp, withSessionCookie } from '../../test/render';
import { server } from '../../test/server';
import { ticketQrValue } from './bookingLabels';

const PATH = `/bookings/${BOOKING_ID}`;

afterEach(() => vi.useRealTimers());

const OTHER_ID = '0193cccc-0000-7000-8000-000000000999';

function serveBooking(answer: (n: number) => Booking | Response, id = BOOKING_ID) {
  let requests = 0;
  server.use(
    http.get(`/api/v1/bookings/${id}`, () => {
      requests += 1;
      const result = answer(requests);
      return result instanceof Response ? result : HttpResponse.json(result);
    }),
  );
  return () => requests;
}

describe('booking confirmation', () => {
  it('shows the ticket code, a QR code and the booking, and mentions the email', async () => {
    withSessionCookie();
    serveBooking(() => booking());
    renderApp(PATH);

    expect(await screen.findByRole('heading', { name: 'Orbit Nine' })).toBeInTheDocument();
    expect(screen.getByTestId('ticket-code')).toHaveTextContent('JQB8-DMBC-E50E-R11V');
    const qr = screen.getByRole('img', { name: 'QR code for ticket JQB8-DMBC-E50E-R11V' });
    expect(qr.tagName.toLowerCase()).toBe('svg');
    expect(ticketQrValue('JQB8-DMBC-E50E-R11V', BOOKING_ID)).toBe(
      `seatlock:ticket:JQB8-DMBC-E50E-R11V:${BOOKING_ID}`,
    );
    expect(screen.getByText('Confirmed')).toBeInTheDocument();
    expect(screen.getByText('Sun, 6 Dec, 7:30 pm')).toBeInTheDocument();
    expect(screen.getByText('Riverside Cinemas, Pune · Audi 1')).toBeInTheDocument();
    expect(screen.getByText('A1, A2')).toBeInTheDocument();
    expect(screen.getByText('₹300.00')).toBeInTheDocument();
    expect(screen.getByText('A confirmation email has been sent to asha@example.com.')).toBeInTheDocument();
  });

  it('a pending booking is polled every 2 s until it is confirmed', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    withSessionCookie();
    const requests = serveBooking((n) =>
      n < 3 ? booking({ status: 'PENDING_PAYMENT', ticketCode: null, confirmedAt: null }) : booking(),
    );
    renderApp(PATH);
    expect(await screen.findByText('Confirming your payment…')).toBeInTheDocument();
    expect(screen.queryByRole('img', { name: /QR code/ })).not.toBeInTheDocument();

    await act(() => vi.advanceTimersByTimeAsync(4_100));
    expect(await screen.findByRole('img', { name: /QR code/ })).toBeInTheDocument();
    expect(requests()).toBe(3);
  });

  it('polling stops after 60 s with "Still processing"; Check again starts a new round', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    withSessionCookie();
    let confirmedNow = false;
    const requests = serveBooking(() =>
      confirmedNow ? booking() : booking({ status: 'PENDING_PAYMENT', ticketCode: null, confirmedAt: null }),
    );
    const { user } = renderApp(PATH, { advanceTimers: vi.advanceTimersByTime });
    await screen.findByText('Confirming your payment…');

    await act(() => vi.advanceTimersByTimeAsync(60_500));
    expect(screen.getByText(/Still processing/)).toBeInTheDocument();
    const afterLimit = requests();
    expect(afterLimit).toBeGreaterThanOrEqual(29);
    expect(afterLimit).toBeLessThanOrEqual(32);

    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(requests()).toBe(afterLimit); // no more polling

    confirmedNow = true; // recovery settled it meanwhile
    await user.click(screen.getByRole('button', { name: 'Check again' }));
    expect(await screen.findByRole('img', { name: /QR code/ })).toBeInTheDocument();
    expect(requests()).toBe(afterLimit + 1);
  });

  it('failed and cancelled bookings explain what happened and show no QR code', async () => {
    withSessionCookie();
    serveBooking(() =>
      booking({ status: 'FAILED', failureReason: 'PAYMENT_DECLINED', ticketCode: null, confirmedAt: null }),
    );
    const first = renderApp(PATH);
    expect(await screen.findByText(/The payment was declined/)).toBeInTheDocument();
    expect(screen.getByText('Failed')).toBeInTheDocument();
    expect(screen.queryByRole('img', { name: /QR code/ })).not.toBeInTheDocument();

    serveBooking(
      () => booking({ bookingId: OTHER_ID, status: 'CANCELLED', refundStatus: 'REFUNDED' }),
      OTHER_ID,
    );
    await first.router.navigate(`/bookings/${OTHER_ID}`);
    expect(await screen.findByText(/This booking was cancelled/)).toBeInTheDocument();
    expect(screen.getByText('The amount has been refunded.')).toBeInTheDocument();
    expect(screen.queryByRole('img', { name: /QR code/ })).not.toBeInTheDocument();
  });

  it('someone else’s booking (403), an unknown one (404) and a malformed id are "not found", without a toast', async () => {
    withSessionCookie();
    serveBooking(() => problem(403, 'forbidden', 'Not your booking'));
    const { router } = renderApp(PATH);
    expect(await screen.findByRole('heading', { name: 'Booking not found' })).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    const unknownRequests = serveBooking(() => problem(404, 'not-found', 'No booking'), OTHER_ID);
    await router.navigate(`/bookings/${OTHER_ID}`);
    // Not just findByRole: the previous page's identical heading is still there until the new one renders
    await waitFor(() => expect(unknownRequests()).toBe(1));
    await waitFor(() =>
      expect(screen.getByRole('heading', { name: 'Booking not found' })).toBeInTheDocument(),
    );
    await router.navigate('/bookings/nope');
    await waitFor(() =>
      expect(screen.getByRole('heading', { name: 'Booking not found' })).toBeInTheDocument(),
    );
    expect(router.state.location.pathname).toBe('/bookings/nope');
  });
});
