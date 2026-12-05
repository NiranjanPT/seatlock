import { useQuery } from '@tanstack/react-query';
import axios from 'axios';
import { QRCodeSVG } from 'qrcode.react';
import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import { bookingKeys, getBooking, type Booking } from '../../api/bookingApi';
import { useAuthStore } from '../../auth/authStore';
import { QueryError } from '../../components/QueryError';
import { Button, Skeleton, Spinner } from '../../components/ui';
import { formatPrice, formatShowDateTime } from '../../lib/format';
import { isUuid } from '../../lib/ids';
import { NotFoundPage } from '../NotFoundPage';
import { FAILURE_TEXT, REFUND_TEXT, ticketQrValue } from './bookingLabels';
import { StatusBadge } from './StatusBadge';

/** While a booking is PENDING_PAYMENT, ask again every 2 s… */
export const PENDING_POLL_MS = 2_000;
/**
 * …for at most 60 s. A checkout normally settles in under a second; one still pending after a minute is stuck (e.g.
 * the instance crashed mid-saga) and booking's recovery job resolves it within about 2 minutes. Polling forever would
 * only load the server; the user gets a "Check again" button instead.
 */
export const PENDING_POLL_LIMIT_MS = 60_000;

function BookingNotFound() {
  return <NotFoundPage title="Booking not found" message="This booking does not exist or is not yours." />;
}

/** `/bookings/:bookingId`: the ticket (QR code + code) of a confirmed booking, or what happened to it. */
export function BookingPage() {
  const { bookingId } = useParams();
  if (!isUuid(bookingId)) return <BookingNotFound />;
  return <BookingDetails bookingId={bookingId} />;
}

function BookingDetails({ bookingId }: { bookingId: string }) {
  const [pollTimedOut, setPollTimedOut] = useState(false);
  const [pollRound, setPollRound] = useState(0);
  const query = useQuery({
    queryKey: bookingKeys.booking(bookingId),
    queryFn: () => getBooking(bookingId),
    // The page shows its own errors (inline, with Ref); a 403 or 404 is "not found"
    meta: { silent: true },
    refetchInterval: (q) =>
      q.state.data?.status === 'PENDING_PAYMENT' && !pollTimedOut ? PENDING_POLL_MS : false,
  });
  const pending = query.data?.status === 'PENDING_PAYMENT';

  useEffect(() => {
    if (!pending || pollTimedOut) return;
    const stop = setTimeout(() => setPollTimedOut(true), PENDING_POLL_LIMIT_MS);
    return () => clearTimeout(stop);
  }, [pending, pollTimedOut, pollRound]);

  const checkAgain = () => {
    setPollTimedOut(false);
    setPollRound((round) => round + 1); // a fresh 60 s window
    void query.refetch();
  };

  if (query.isError) {
    const status = axios.isAxiosError(query.error) ? query.error.response?.status : undefined;
    if (status === 404 || status === 403) return <BookingNotFound />;
    return <QueryError error={query.error} onRetry={() => void query.refetch()} />;
  }
  if (query.isPending) {
    return (
      <div aria-busy="true" aria-label="Loading booking" className="mx-auto max-w-lg space-y-3">
        <Skeleton className="h-8 w-2/3" />
        <Skeleton className="h-64 w-full" />
      </div>
    );
  }

  const booking = query.data;
  return (
    <section className="mx-auto max-w-lg">
      <Link to="/bookings" className="text-brand-700 mb-4 inline-block text-sm font-semibold hover:underline">
        ← My bookings
      </Link>
      <article
        aria-labelledby="booking-title"
        className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm"
      >
        <header className="flex items-start justify-between gap-3 border-b border-dashed border-slate-300 p-5">
          <div>
            <h1 id="booking-title" className="text-xl font-bold tracking-tight">
              {booking.movieTitle}
            </h1>
            <p className="mt-1 text-slate-700">{formatShowDateTime(booking.showStartTime)}</p>
            <p className="text-sm text-slate-600">
              {booking.theatreName}, {booking.city} · {booking.screenName}
            </p>
          </div>
          <StatusBadge status={booking.status} />
        </header>
        <div className="p-5">
          {booking.status === 'CONFIRMED' && booking.ticketCode && (
            <Ticket booking={booking} code={booking.ticketCode} />
          )}
          {pending && (
            <Pending timedOut={pollTimedOut} onCheckAgain={checkAgain} checking={query.isFetching} />
          )}
          {booking.status === 'FAILED' && (
            <p className="text-sm text-red-800">
              {booking.failureReason
                ? FAILURE_TEXT[booking.failureReason]
                : 'This booking did not go through.'}
            </p>
          )}
          {booking.status === 'CANCELLED' && (
            <p className="text-sm text-slate-700">This booking was cancelled; the seats went back on sale.</p>
          )}
          {REFUND_TEXT[booking.refundStatus] && (
            <p className="mt-2 text-sm text-slate-700">{REFUND_TEXT[booking.refundStatus]}</p>
          )}
          <dl className="mt-5 grid grid-cols-2 gap-3 text-sm">
            <div>
              <dt className="text-slate-500">Seats</dt>
              <dd className="font-semibold">{booking.seatIds.join(', ')}</dd>
            </div>
            <div>
              <dt className="text-slate-500">Amount</dt>
              <dd className="font-semibold">{formatPrice(booking.amount)}</dd>
            </div>
          </dl>
        </div>
      </article>
    </section>
  );
}

function Ticket({ booking, code }: { booking: Booking; code: string }) {
  const email = useAuthStore((s) => s.user?.email);
  return (
    <div className="text-center">
      <QRCodeSVG
        value={ticketQrValue(code, booking.bookingId)}
        size={184}
        level="M"
        marginSize={2}
        title={`QR code for ticket ${code}`}
        role="img"
        aria-label={`QR code for ticket ${code}`}
        className="mx-auto"
      />
      <p className="mt-3 text-xs tracking-widest text-slate-500 uppercase">Ticket code</p>
      <p data-testid="ticket-code" className="font-mono text-2xl font-bold tracking-wider break-all">
        {code}
      </p>
      <p className="mt-3 text-sm text-slate-600">
        A confirmation email has been sent{email ? ` to ${email}` : ''}.
      </p>
    </div>
  );
}

function Pending({
  timedOut,
  onCheckAgain,
  checking,
}: {
  timedOut: boolean;
  onCheckAgain: () => void;
  checking: boolean;
}) {
  if (!timedOut) {
    return (
      <p role="status" className="flex items-center gap-2 text-sm text-slate-700">
        <Spinner className="size-4" /> Confirming your payment…
      </p>
    );
  }
  return (
    <div role="status" className="text-sm text-slate-700">
      <p>Still processing. This can take a couple of minutes; you will not be charged twice.</p>
      <Button variant="secondary" className="mt-3" loading={checking} onClick={onCheckAgain}>
        Check again
      </Button>
    </div>
  );
}
